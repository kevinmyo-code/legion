"""The off-cloud copy of the monthly dump: encrypted on the engine, put in an S3 bucket (ADR 0106).

**Off unless all four settings are set.** A stranger's clone, the compose stack and today's engine
set none of them and nothing here runs. Partly set, the backup's watermark names what is missing
rather than staying silent about a copy someone meant to switch on.

**No long-lived key anywhere.** The Cloud Run job's own Google service account mints a short-lived
ID token from the metadata server; AWS STS trades it for fifteen-minute credentials on a role that
may only PUT under one prefix of one bucket (`deploy/aws/iam_writer.tf`). The token audience below
must equal `local.google_audience` in `deploy/aws/main.tf`.

**Encrypted before it leaves.** The dump is encrypted with `age` to the household's public key
(`LEGION_BACKUP_AGE_RECIPIENT`). The private key never reaches Google or AWS, so neither can read
the copy. The Drive copy is NOT encrypted this way; ADR 0106 says so.

**No AWS SDK.** `requirements.txt` changes only by ruling, so the one STS call (unsigned) and the
one S3 PUT (Signature Version 4, checked against AWS's published test vectors in
`tests/test_offsite.py`) are written here on `requests`.

A failure never fails the Drive backup: `push` returns the sentence the watermark carries, and
the AWS side alarms when no new copy arrives (`deploy/aws/monitoring.tf`).
"""

from __future__ import annotations

import base64
import datetime as dt
import hashlib
import hmac
import os
import subprocess
import xml.etree.ElementTree as ET
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import quote

import requests

BUCKET_ENV = "LEGION_BACKUP_S3_BUCKET"
REGION_ENV = "LEGION_BACKUP_S3_REGION"
ROLE_ENV = "LEGION_BACKUP_S3_ROLE_ARN"
RECIPIENT_ENV = "LEGION_BACKUP_AGE_RECIPIENT"
SETTINGS = (BUCKET_ENV, REGION_ENV, ROLE_ENV, RECIPIENT_ENV)

GOOGLE_AUDIENCE = "legion-backup-s3"
KEY_PREFIX = "legion"
SESSION_SECONDS = 900
TIMEOUT_SECONDS = 300
_CHUNK = 1024 * 1024
_STS_NS = {"sts": "https://sts.amazonaws.com/doc/2011-06-15/"}


@dataclass(frozen=True)
class Config:
    bucket: str
    region: str
    role_arn: str
    recipient: str


@dataclass(frozen=True)
class Credentials:
    access_key: str
    secret_key: str
    session_token: str


class OffsiteError(Exception):
    """The copy was not made. The message says why and carries no credential."""


def config_from(env: Mapping[str, str]) -> Config | None | list[str]:
    """Config when all four are set, None when none is, else the names that are missing."""
    values = {name: env.get(name, "").strip() for name in SETTINGS}
    missing = [name for name, value in values.items() if not value]
    if len(missing) == len(SETTINGS):
        return None
    if missing:
        return missing
    return Config(
        bucket=values[BUCKET_ENV],
        region=values[REGION_ENV],
        role_arn=values[ROLE_ENV],
        recipient=values[RECIPIENT_ENV],
    )


def object_key(day: str) -> str:
    return f"{KEY_PREFIX}/{day}/legion-{day}.dump.age"


# =============================================================================
# Encryption
# =============================================================================


def encrypt(plain: Path, recipient: str, *, run=subprocess.run) -> Path:
    """`age -r <recipient>`: the stock tool, so the restore is the stock `age -d`."""
    out = plain.with_name(plain.name + ".age")
    try:
        completed = run(
            ["age", "--encrypt", "--recipient", recipient, "--output", str(out), str(plain)],
            capture_output=True,
            text=True,
            check=False,
        )
    except FileNotFoundError as exc:
        raise OffsiteError("age is not installed (server/Dockerfile installs it).") from exc
    if completed.returncode != 0 or not out.exists() or out.stat().st_size == 0:
        raise OffsiteError(
            f"age exited {completed.returncode}: {(completed.stderr or '').strip()[-300:]}"
        )
    return out


# =============================================================================
# Identity: Google ID token in, AWS session credentials out
# =============================================================================


def google_id_token(audience: str = GOOGLE_AUDIENCE) -> str:
    """The job's service account's ID token, from the metadata server. Off Google there is none."""
    import google.auth.exceptions
    import google.auth.transport.requests
    import google.oauth2.id_token

    try:
        return google.oauth2.id_token.fetch_id_token(
            google.auth.transport.requests.Request(), audience
        )
    except google.auth.exceptions.GoogleAuthError as exc:
        raise OffsiteError(
            f"no Google service-account identity here ({type(exc).__name__}); the copy runs "
            f"only on Cloud Run."
        ) from exc


def assume_role(config: Config, token: str, *, http=requests) -> Credentials:
    """STS AssumeRoleWithWebIdentity. Unsigned: the Google token is the proof."""
    response = http.post(
        f"https://sts.{config.region}.amazonaws.com/",
        data={
            "Action": "AssumeRoleWithWebIdentity",
            "Version": "2011-06-15",
            "RoleArn": config.role_arn,
            "RoleSessionName": "legion-backup",
            "WebIdentityToken": token,
            "DurationSeconds": str(SESSION_SECONDS),
        },
        timeout=30,
    )
    if response.status_code != 200:
        raise OffsiteError(
            f"STS refused the role (HTTP {response.status_code}): {_aws_error(response.text)}"
        )
    return parse_credentials(response.text)


def parse_credentials(xml_text: str) -> Credentials:
    node = ET.fromstring(xml_text).find(".//sts:Credentials", _STS_NS)
    if node is None:
        raise OffsiteError("STS answered without credentials.")

    def field(name: str) -> str:
        value = node.findtext(f"sts:{name}", default="", namespaces=_STS_NS)
        if not value:
            raise OffsiteError(f"STS credentials lack {name}.")
        return value

    return Credentials(field("AccessKeyId"), field("SecretAccessKey"), field("SessionToken"))


def _aws_error(body: str) -> str:
    """The <Code> and <Message> of an AWS error document; neither carries a credential."""
    try:
        root = ET.fromstring(body)
    except ET.ParseError:
        return "unreadable error body"
    code = next((el.text for el in root.iter() if el.tag.endswith("Code")), None)
    message = next((el.text for el in root.iter() if el.tag.endswith("Message")), None)
    return f"{code}: {message}" if code else "no error code"


# =============================================================================
# Signature Version 4
# =============================================================================


def _hmac(key: bytes, text: str) -> bytes:
    return hmac.new(key, text.encode(), hashlib.sha256).digest()


def authorization(
    *,
    method: str,
    host: str,
    path: str,
    headers: Mapping[str, str],
    payload_sha256: str,
    access_key: str,
    secret_key: str,
    region: str,
    service: str,
    amz_date: str,
) -> str:
    """The SigV4 Authorization header for a request with no query string. `headers` are the
    signed headers other than `host`, which is always signed. `path` is already URI-encoded."""
    signed = {"host": host, **{k.lower(): " ".join(v.split()) for k, v in headers.items()}}
    names = sorted(signed)
    canonical = "\n".join(
        [
            method,
            path,
            "",
            *(f"{n}:{signed[n]}" for n in names),
            "",
            ";".join(names),
            payload_sha256,
        ]
    )
    scope = f"{amz_date[:8]}/{region}/{service}/aws4_request"
    to_sign = "\n".join(
        ["AWS4-HMAC-SHA256", amz_date, scope, hashlib.sha256(canonical.encode()).hexdigest()]
    )
    key = _hmac(f"AWS4{secret_key}".encode(), amz_date[:8])
    for part in (region, service, "aws4_request"):
        key = _hmac(key, part)
    signature = hmac.new(key, to_sign.encode(), hashlib.sha256).hexdigest()
    return (
        f"AWS4-HMAC-SHA256 Credential={access_key}/{scope}, "
        f"SignedHeaders={';'.join(names)}, Signature={signature}"
    )


def digests(path: Path) -> tuple[str, str, str]:
    """(sha256 hex, sha256 base64, md5 base64) in one read. Object Lock refuses a PUT that
    carries no integrity header, so both kinds are sent."""
    sha, md5 = hashlib.sha256(), hashlib.md5(usedforsecurity=False)
    with path.open("rb") as handle:
        while chunk := handle.read(_CHUNK):
            sha.update(chunk)
            md5.update(chunk)
    return (
        sha.hexdigest(),
        base64.b64encode(sha.digest()).decode(),
        base64.b64encode(md5.digest()).decode(),
    )


def put_object(
    config: Config,
    credentials: Credentials,
    key: str,
    path: Path,
    *,
    http=requests,
    now: Callable[[], dt.datetime] = lambda: dt.datetime.now(dt.UTC),
) -> int:
    """One signed PUT, the body streamed from disk. Returns the bytes sent."""
    host = f"{config.bucket}.s3.{config.region}.amazonaws.com"
    url_path = "/" + quote(key, safe="/~")
    sha_hex, sha_b64, md5_b64 = digests(path)
    amz_date = now().strftime("%Y%m%dT%H%M%SZ")
    headers = {
        "content-md5": md5_b64,
        "x-amz-checksum-sha256": sha_b64,
        "x-amz-content-sha256": sha_hex,
        "x-amz-date": amz_date,
        "x-amz-security-token": credentials.session_token,
    }
    headers["Authorization"] = authorization(
        method="PUT",
        host=host,
        path=url_path,
        headers=headers,
        payload_sha256=sha_hex,
        access_key=credentials.access_key,
        secret_key=credentials.secret_key,
        region=config.region,
        service="s3",
        amz_date=amz_date,
    )
    size = path.stat().st_size
    headers["Content-Length"] = str(size)
    with path.open("rb") as body:
        response = http.put(
            f"https://{host}{url_path}", data=body, headers=headers, timeout=TIMEOUT_SECONDS
        )
    if response.status_code != 200:
        raise OffsiteError(
            f"S3 refused the PUT (HTTP {response.status_code}): {_aws_error(response.text)}"
        )
    return size


# =============================================================================
# The step the backup calls
# =============================================================================


def push(
    path: Path,
    day: str,
    *,
    env: Mapping[str, str] = os.environ,
    encryptor: Callable[[Path, str], Path] = encrypt,
    token: Callable[[], str] = google_id_token,
    http=requests,
) -> str:
    """Encrypt the dump at `path` and put it in S3. Returns the watermark sentence ("" when off).
    Never raises for a copy that did not happen: the Drive backup has already succeeded."""
    config = config_from(env)
    if config is None:
        return ""
    if isinstance(config, list):
        return f"Off-cloud copy: NOT sent, {', '.join(config)} not set (ADR 0106)."
    key = object_key(day)
    try:
        sealed = encryptor(path, config.recipient)
        credentials = assume_role(config, token(), http=http)
        size = put_object(config, credentials, key, sealed, http=http)
    except (OffsiteError, requests.RequestException, OSError) as exc:
        return (
            f"Off-cloud copy: NOT sent to s3://{config.bucket}/{key}. {type(exc).__name__}: {exc}"
        )
    return f"Off-cloud copy: s3://{config.bucket}/{key}, {size} bytes, age-encrypted."
