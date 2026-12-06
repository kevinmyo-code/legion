"""The off-cloud copy of the monthly dump: encrypted on the engine, put in an S3 bucket (ADR 0106).

**Off unless all four settings are set.** A stranger's clone, the compose stack and today's engine
set none of them and nothing here runs. Partly set, the backup's watermark names what is missing
rather than staying silent about a copy someone meant to switch on.

**No long-lived key anywhere.** The Cloud Run job's own Google service account mints a short-lived
ID token from the metadata server; AWS STS trades it for fifteen-minute credentials on a role that
may only PUT under one prefix of one bucket (`deploy/aws/iam_writer.tf`). The token audience below
must equal `local.google_audience` in `deploy/aws/main.tf`.

**Encrypted before it leaves.** The dump is encrypted with `age` to the household's public key
(`LEGION_BACKUP_AGE_RECIPIENT`), and nothing is sent unless the result begins with age's header.
The private key never reaches the engine, Google Drive or AWS, so neither cloud can read the copy.
The Drive copy is NOT encrypted this way; ADR 0106 says so. The engine image does not carry `age`
until the owner rules on adding it (docs/aws-setup.md); until then the step says so and sends
nothing.

**A copy is never replaced.** Each copy gets a key no earlier copy had, and the PUT carries
`If-None-Match: *`, which the bucket policy requires: S3 refuses a write to a key that exists.

**No AWS SDK.** `requirements.txt` changes only by ruling, so the one STS call (unsigned) and the
one S3 PUT (Signature Version 4, checked against AWS's published vectors in `tests/test_offsite.py`)
are written here on `requests`.

**What it guards, and what it cannot.** The step runs after the Drive upload, never raises (`push`
returns the sentence the watermark carries), and stops by a deadline that leaves the task time to
save its run row: at most `STEP_SECONDS` after it starts, and `TASK_MARGIN_SECONDS` before the
Cloud Run task's own limit counted from the start of the backup. That covers an error and the task
timeout: a run killed at the task limit would be retried with a second `pg_dump`, and this deadline
keeps the S3 step from causing that. It does not cover the process dying: the run row is saved
only after this step returns (`ingest/jobs.py`), so a kill or an out-of-memory end during the step
loses the record of a Drive upload that did happen. The AWS side alarms when no new copy arrives
(`deploy/aws/monitoring.tf`).

**Memory.** The job's /tmp is in memory. While `age` runs, the plaintext dump and its encrypted
copy are both there, so the peak is about twice the dump plus the process; the plaintext is
deleted as soon as it is sealed. docs/aws-setup.md makes raising the job's memory a step before
the copy is switched on.
"""

from __future__ import annotations

import base64
import datetime as dt
import hashlib
import hmac
import os
import secrets
import subprocess
import time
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
STORAGE_CLASS = "STANDARD"
# Every age file begins with this line (age-encryption.org/v1 format).
AGE_HEADER = b"age-encryption.org/v1\n"

# The deadline. TASK_SECONDS must equal TASK_TIMEOUT in deploy/cloudrun/deploy_job.py (a test reads
# it). Nothing new starts, and no further byte of the upload is read, after the work deadline; past
# it, at most one connect and two stalled socket operations remain, which TAIL_SECONDS covers.
TASK_SECONDS = 600
TASK_MARGIN_SECONDS = 120
STEP_SECONDS = 180
CONNECT_SECONDS = 10
READ_SECONDS = 20
TAIL_SECONDS = CONNECT_SECONDS + 2 * READ_SECONDS
TIMEOUTS = (CONNECT_SECONDS, READ_SECONDS)
# S3 answers these when it may succeed on a second try: an internal error, SlowDown, a busy service,
# or a conditional write racing another.
TRANSIENT = frozenset({409, 500, 502, 503, 504})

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


class Unconfirmed(OffsiteError):
    """S3's answers leave open whether the copy landed. Said as that, never as sent or not sent."""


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


def new_suffix() -> str:
    return secrets.token_hex(6)


def object_key(day: str, suffix: str) -> str:
    """A key no earlier copy had: a rerun on the same day adds a copy beside the first."""
    return f"{KEY_PREFIX}/{day}/legion-{day}-{suffix}.dump.age"


# =============================================================================
# The deadline
# =============================================================================


@dataclass(frozen=True)
class Budget:
    clock: Callable[[], float]
    deadline: float

    @classmethod
    def for_task(cls, started: float, clock: Callable[[], float]) -> Budget:
        """`started` is the backup's start on the same clock. The step ends by whichever comes
        first: STEP_SECONDS from now, or TASK_MARGIN_SECONDS before the task's limit."""
        hard_end = min(clock() + STEP_SECONDS, started + TASK_SECONDS - TASK_MARGIN_SECONDS)
        return cls(clock, hard_end - TAIL_SECONDS)

    def left(self) -> float:
        return self.deadline - self.clock()

    def check(self, stage: str) -> None:
        if self.left() <= 0:
            raise OffsiteError(
                f"out of time before {stage}. The step stops {STEP_SECONDS} s after it starts "
                f"and {TASK_MARGIN_SECONDS} s before the task's {TASK_SECONDS} s limit, so the "
                f"task has time to save the Drive backup's record."
            )


# =============================================================================
# Encryption
# =============================================================================


def encrypt(plain: Path, recipient: str, *, timeout: float, run=subprocess.run) -> Path:
    """`age -r <recipient>`: the stock tool, so the restore is the stock `age -d`."""
    out = plain.with_name(plain.name + ".age")
    try:
        completed = run(
            ["age", "--encrypt", "--recipient", recipient, "--output", str(out), str(plain)],
            capture_output=True,
            text=True,
            check=False,
            timeout=max(timeout, 0.001),
        )
    except FileNotFoundError as exc:
        raise OffsiteError(
            "age is not installed in the engine image. Adding it needs the owner's ruling "
            "(docs/aws-setup.md, 'Add age to the engine image')."
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise OffsiteError(f"age did not finish within {timeout:.0f} s.") from exc
    if completed.returncode != 0 or not out.exists() or out.stat().st_size == 0:
        raise OffsiteError(
            f"age exited {completed.returncode}: {(completed.stderr or '').strip()[-300:]}"
        )
    return out


def require_sealed(path: Path) -> None:
    """Refuse to send anything that does not begin with age's header."""
    with path.open("rb") as handle:
        head = handle.read(len(AGE_HEADER))
    if head != AGE_HEADER:
        raise OffsiteError(
            "the file to send does not begin with the age header, so it may be plaintext. "
            "Refused before any request to AWS."
        )


# =============================================================================
# Identity: Google ID token in, AWS session credentials out
# =============================================================================


METADATA_IDENTITY = (
    "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/identity"
)


def google_id_token(audience: str = GOOGLE_AUDIENCE, *, http=requests) -> str:
    """The job's service account's ID token, from the metadata server. Off Google there is none.

    One request under this module's timeouts rather than google-auth's `fetch_id_token`, whose
    detection and retries can outlast the step's deadline."""
    try:
        response = http.get(
            METADATA_IDENTITY,
            params={"audience": audience},
            headers={"Metadata-Flavor": "Google"},
            timeout=TIMEOUTS,
        )
    except requests.RequestException as exc:
        raise OffsiteError(
            f"no Google metadata server here ({type(exc).__name__}); the copy runs only on "
            f"Cloud Run."
        ) from exc
    if response.status_code != 200 or not response.text.strip():
        raise OffsiteError(
            f"the metadata server gave no identity token (HTTP {response.status_code})."
        )
    return response.text.strip()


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
        timeout=TIMEOUTS,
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


def digests(path: Path) -> tuple[str, str]:
    """(sha256 hex, md5 base64) in one read. The SHA-256 is the signed payload hash S3 checks;
    Content-MD5 is the integrity header S3 requires on a PUT into an Object Lock bucket."""
    sha, md5 = hashlib.sha256(), hashlib.md5(usedforsecurity=False)
    with path.open("rb") as handle:
        while chunk := handle.read(_CHUNK):
            sha.update(chunk)
            md5.update(chunk)
    return sha.hexdigest(), base64.b64encode(md5.digest()).decode()


class TimedBody:
    """The upload's body: a file read in pieces, refusing each piece once the deadline passes.
    It has a length, so `requests` sends Content-Length and never chunked encoding, which a
    single S3 PUT refuses. Once every byte has gone out, the sender's last read (which finds the
    end of the file) is never refused: S3 may already hold the copy, so what follows is said as
    sent or not confirmed, never as not sent."""

    def __init__(self, handle, size: int, budget: Budget):
        self._handle, self._size, self._budget = handle, size, budget
        self.sent = 0

    def __len__(self) -> int:
        return self._size

    def read(self, size: int = -1) -> bytes:
        if self.sent < self._size:
            self._budget.check("the rest of the upload")
        chunk = self._handle.read(size)
        self.sent += len(chunk)
        return chunk


def put_object(
    config: Config,
    credentials: Credentials,
    key: str,
    path: Path,
    *,
    budget: Budget,
    http=requests,
    now: Callable[[], dt.datetime] = lambda: dt.datetime.now(dt.UTC),
) -> tuple[int, int]:
    """One signed PUT that may never replace an object, the body streamed from disk, retried
    once on a transient answer when the time left fits another attempt as long as the first.
    Returns (bytes sent, attempts)."""
    host = f"{config.bucket}.s3.{config.region}.amazonaws.com"
    url_path = "/" + quote(key, safe="/~")
    sha_hex, md5_b64 = digests(path)
    size = path.stat().st_size
    first: int | None = None
    for attempt in (1, 2):
        began = budget.clock()
        budget.check("the upload")
        amz_date = now().strftime("%Y%m%dT%H%M%SZ")
        headers = {
            "content-md5": md5_b64,
            "if-none-match": "*",
            "x-amz-content-sha256": sha_hex,
            "x-amz-date": amz_date,
            "x-amz-security-token": credentials.session_token,
            "x-amz-storage-class": STORAGE_CLASS,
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
        headers["Content-Length"] = str(size)
        with path.open("rb") as handle:
            body = TimedBody(handle, size, budget)
            try:
                response = http.put(
                    f"https://{host}{url_path}", data=body, headers=headers, timeout=TIMEOUTS
                )
            except requests.RequestException as exc:
                if body.sent < size:
                    raise
                raise Unconfirmed(
                    f"the whole body went out, then no answer from S3 ({type(exc).__name__}), "
                    f"so the copy may exist. The daily check reads the bucket."
                ) from exc
        status = response.status_code
        if status == 200:
            return size, attempt
        if status == 412 and first is not None:
            raise Unconfirmed(
                f"S3 answered HTTP {first} to the first attempt, then on the one retry said an "
                f"object already exists at this key, so the first attempt may have landed. The "
                f"daily check reads the bucket."
            )
        if status == 412:
            raise OffsiteError(
                "S3 refused the PUT: an object already exists at this key, and a copy is never "
                "replaced (If-None-Match). Nothing in the bucket changed."
            )
        detail = f"HTTP {status}: {_aws_error(response.text)}"
        if status not in TRANSIENT or first is not None:
            raise OffsiteError(f"S3 refused the PUT ({detail}).")
        if budget.left() < budget.clock() - began:
            raise OffsiteError(
                f"S3 refused the PUT ({detail}). Not retried: too little time left for a "
                f"second attempt."
            )
        first = status
    raise AssertionError("unreachable")  # pragma: no cover


# =============================================================================
# The step the backup calls
# =============================================================================


def push(
    path: Path,
    day: str,
    started: float,
    *,
    env: Mapping[str, str] = os.environ,
    encryptor: Callable[..., Path] = encrypt,
    token: Callable[[], str] = google_id_token,
    http=requests,
    clock: Callable[[], float] = time.monotonic,
    suffix: Callable[[], str] = new_suffix,
) -> str:
    """Encrypt the dump at `path` and put it in S3. Returns the watermark sentence ("" when off).

    `started` is when the backup began, on `clock`. Never raises: the Drive backup has already
    succeeded, and nothing here may undo that. Deletes the plaintext once it is sealed, so the
    upload holds one copy in the job's in-memory /tmp."""
    config = config_from(env)
    if config is None:
        return ""
    if isinstance(config, list):
        return f"Off-cloud copy: NOT sent, {', '.join(config)} not set (ADR 0106)."
    key = object_key(day, suffix())
    where = f"s3://{config.bucket}/{key}"
    budget = Budget.for_task(started, clock)
    try:
        budget.check("encrypting")
        sealed = encryptor(path, config.recipient, timeout=budget.left())
        require_sealed(sealed)
        path.unlink(missing_ok=True)
        budget.check("asking Google for an identity token")
        web_identity = token()
        budget.check("asking AWS for a session")
        credentials = assume_role(config, web_identity, http=http)
        size, attempts = put_object(config, credentials, key, sealed, budget=budget, http=http)
    except Unconfirmed as exc:
        return f"Off-cloud copy: NOT CONFIRMED at {where}. {exc}"
    except Exception as exc:  # noqa: BLE001 - said in the watermark; never fails the Drive run
        return f"Off-cloud copy: NOT sent to {where}. {type(exc).__name__}: {exc}"
    retried = " after one retry" if attempts > 1 else ""
    return f"Off-cloud copy: {where}, {size} bytes, age-encrypted{retried}."
