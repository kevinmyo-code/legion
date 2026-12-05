"""The off-cloud copy (ADR 0106): no database, no network, no AWS account.

The SigV4 cases are AWS's own test suite (`aws4_testsuite`, as vendored in botocore's
tests/unit/auth/aws4_testsuite, Apache-2.0): a signer that reproduces them signs the S3 PUT the
same way. The `age` round trip runs only where the stock `age` CLI is installed (aws.yml installs
it), so the format the restore runbook decrypts is proven against the real tool.
"""

from __future__ import annotations

import base64
import datetime as dt
import hashlib
import os
import shutil
import subprocess
from pathlib import Path

import pytest

from ingest import offsite

SUITE_KEY = "AKIDEXAMPLE"
SUITE_SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"
SUITE_DATE = "20150830T123600Z"
EMPTY_SHA = hashlib.sha256(b"").hexdigest()


def _suite(method: str, headers: dict[str, str], payload: bytes = b"") -> str:
    return offsite.authorization(
        method=method,
        host="example.amazonaws.com",
        path="/",
        headers={"x-amz-date": SUITE_DATE, **headers},
        payload_sha256=hashlib.sha256(payload).hexdigest(),
        access_key=SUITE_KEY,
        secret_key=SUITE_SECRET,
        region="us-east-1",
        service="service",
        amz_date=SUITE_DATE,
    )


def test_sigv4_get_vanilla():
    assert _suite("GET", {}) == (
        "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
        "SignedHeaders=host;x-amz-date, "
        "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31"
    )


def test_sigv4_post_form_body():
    assert _suite(
        "POST", {"Content-Type": "application/x-www-form-urlencoded"}, b"Param1=value1"
    ) == (
        "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
        "SignedHeaders=content-type;host;x-amz-date, "
        "Signature=ff11897932ad3f4e8b18135d722051e5ac45fc38421b1da7b9d196a0fe09473a"
    )


def test_sigv4_with_session_token():
    token = "6e86291e8372ff2a2260956d9b8aae1d763fbf315fa00fa31553b73ebf194267"
    assert _suite("GET", {"X-Amz-Security-Token": token}) == (
        "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
        "SignedHeaders=host;x-amz-date;x-amz-security-token, "
        "Signature=07ec1639c89043aa0e3e2de82b96708f198cceab042d4a97044c66dd9f74e7f8"
    )


FULL = {
    offsite.BUCKET_ENV: "household-backups",
    offsite.REGION_ENV: "us-east-2",
    offsite.ROLE_ENV: "arn:aws:iam::000000000000:role/legion-backup/legion-backup-writer",
    offsite.RECIPIENT_ENV: "age1examplerecipient",
}

STS_OK = """<AssumeRoleWithWebIdentityResponse xmlns="https://sts.amazonaws.com/doc/2011-06-15/">
  <AssumeRoleWithWebIdentityResult>
    <Credentials>
      <AccessKeyId>ASIAEXAMPLE</AccessKeyId>
      <SecretAccessKey>secret-example</SecretAccessKey>
      <SessionToken>session-example</SessionToken>
      <Expiration>2026-12-05T00:15:00Z</Expiration>
    </Credentials>
  </AssumeRoleWithWebIdentityResult>
</AssumeRoleWithWebIdentityResponse>"""

S3_DENIED = """<?xml version="1.0" encoding="UTF-8"?>
<Error><Code>AccessDenied</Code><Message>Access Denied</Message><RequestId>R</RequestId></Error>"""


class _Response:
    def __init__(self, status: int, text: str = ""):
        self.status_code, self.text = status, text


class FakeHttp:
    def __init__(self, sts=(200, STS_OK), s3=(200, "")):
        self.sts, self.s3 = sts, s3
        self.posts: list[tuple[str, dict]] = []
        self.puts: list[tuple[str, dict, bytes]] = []

    def post(self, url, data, timeout):
        self.posts.append((url, data))
        return _Response(*self.sts)

    def put(self, url, data, headers, timeout):
        self.puts.append((url, dict(headers), data.read()))
        return _Response(*self.s3)


def _fake_encrypt(plain: Path, recipient: str) -> Path:
    out = plain.with_name(plain.name + ".age")
    out.write_bytes(b"age-encryption.org/v1\n" + recipient.encode() + plain.read_bytes())
    return out


def _dump(tmp_path: Path) -> Path:
    path = tmp_path / "legion-2026-12-01.dump"
    path.write_bytes(b"PGDMP" + b"\x00" * 64)
    return path


def test_off_when_nothing_is_set(tmp_path):
    http = FakeHttp()
    assert offsite.push(_dump(tmp_path), "2026-12-01", env={}, http=http) == ""
    assert http.posts == [] and http.puts == []


def test_partly_set_names_what_is_missing(tmp_path):
    env = {offsite.BUCKET_ENV: "household-backups"}
    line = offsite.push(_dump(tmp_path), "2026-12-01", env=env, http=FakeHttp())
    assert line.startswith("Off-cloud copy: NOT sent")
    for name in (offsite.REGION_ENV, offsite.ROLE_ENV, offsite.RECIPIENT_ENV):
        assert name in line


def test_sends_only_the_encrypted_file_signed_and_checksummed(tmp_path):
    http = FakeHttp()
    line = offsite.push(
        _dump(tmp_path),
        "2026-12-01",
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=lambda: "google-id-token",
    )
    ((sts_url, form),) = http.posts
    assert sts_url == "https://sts.us-east-2.amazonaws.com/"
    assert form["Action"] == "AssumeRoleWithWebIdentity"
    assert form["RoleArn"] == FULL[offsite.ROLE_ENV]
    assert form["WebIdentityToken"] == "google-id-token"

    ((url, headers, body),) = http.puts
    assert url == (
        "https://household-backups.s3.us-east-2.amazonaws.com/"
        "legion/2026-12-01/legion-2026-12-01.dump.age"
    )
    assert body.startswith(b"age-encryption.org/v1")
    assert headers["x-amz-security-token"] == "session-example"
    assert headers["x-amz-content-sha256"] == hashlib.sha256(body).hexdigest()
    assert headers["content-md5"] == base64.b64encode(hashlib.md5(body).digest()).decode()
    assert headers["Content-Length"] == str(len(body))
    auth = headers["Authorization"]
    assert auth.startswith("AWS4-HMAC-SHA256 Credential=ASIAEXAMPLE/")
    assert "/us-east-2/s3/aws4_request" in auth
    assert (
        "SignedHeaders=content-md5;host;x-amz-content-sha256;x-amz-date;x-amz-security-token"
    ) in auth
    assert line == (
        f"Off-cloud copy: s3://household-backups/legion/2026-12-01/legion-2026-12-01.dump.age, "
        f"{len(body)} bytes, age-encrypted."
    )


def test_s3_refusal_is_said_and_never_raised(tmp_path):
    http = FakeHttp(s3=(403, S3_DENIED))
    line = offsite.push(
        _dump(tmp_path),
        "2026-12-01",
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=lambda: "t",
    )
    assert line.startswith("Off-cloud copy: NOT sent to s3://household-backups/")
    assert "HTTP 403" in line and "AccessDenied" in line
    assert "secret-example" not in line and "session-example" not in line


def test_sts_refusal_sends_nothing(tmp_path):
    http = FakeHttp(
        sts=(
            403,
            "<ErrorResponse><Error><Code>AccessDenied</Code>"
            "<Message>Not authorized</Message></Error></ErrorResponse>",
        )
    )
    line = offsite.push(
        _dump(tmp_path),
        "2026-12-01",
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=lambda: "t",
    )
    assert "STS refused the role (HTTP 403): AccessDenied: Not authorized" in line
    assert http.puts == []


def test_no_google_identity_sends_nothing(tmp_path):
    def no_identity() -> str:
        raise offsite.OffsiteError("no Google service-account identity here")

    http = FakeHttp()
    line = offsite.push(
        _dump(tmp_path),
        "2026-12-01",
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=no_identity,
    )
    assert "NOT sent" in line and "identity" in line
    assert http.posts == [] and http.puts == []


def test_missing_age_is_said(tmp_path):
    def run(*args, **kwargs):
        raise FileNotFoundError("age")

    with pytest.raises(offsite.OffsiteError, match="age is not installed"):
        offsite.encrypt(_dump(tmp_path), "age1x", run=run)


def test_put_signs_with_the_clock_it_is_given(tmp_path):
    config = offsite.config_from(FULL)
    sealed = _fake_encrypt(_dump(tmp_path), "r")
    http = FakeHttp()
    offsite.put_object(
        config,
        offsite.Credentials("ASIAEXAMPLE", "s", "t"),
        "legion/k",
        sealed,
        http=http,
        now=lambda: dt.datetime(2026, 12, 1, 3, 0, 5, tzinfo=dt.UTC),
    )
    ((_url, headers, _body),) = http.puts
    assert headers["x-amz-date"] == "20261201T030005Z"
    assert "Credential=ASIAEXAMPLE/20261201/us-east-2/s3/aws4_request" in headers["Authorization"]


# aws.yml sets LEGION_REQUIRE_AGE=1 and installs age, so there this can only pass or fail.
AGE_PRESENT = bool(shutil.which("age") and shutil.which("age-keygen"))


@pytest.mark.skipif(
    not (AGE_PRESENT or os.environ.get("LEGION_REQUIRE_AGE")), reason="age CLI not installed"
)
def test_encrypt_round_trips_through_the_stock_age_cli(tmp_path):
    identity = tmp_path / "household.key"
    subprocess.run(["age-keygen", "-o", str(identity)], check=True, capture_output=True)
    recipient = subprocess.run(
        ["age-keygen", "-y", str(identity)], check=True, capture_output=True, text=True
    ).stdout.strip()
    plain = _dump(tmp_path)
    sealed = offsite.encrypt(plain, recipient)
    assert sealed.read_bytes().startswith(b"age-encryption.org/v1")
    assert b"PGDMP" not in sealed.read_bytes()
    opened = subprocess.run(
        ["age", "--decrypt", "--identity", str(identity), str(sealed)],
        check=True,
        capture_output=True,
    ).stdout
    assert opened == plain.read_bytes()


def test_a_malformed_sts_answer_is_said_and_never_raised(tmp_path):
    http = FakeHttp(sts=(200, "<not-xml"))
    line = offsite.push(
        _dump(tmp_path),
        "2026-12-01",
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=lambda: "t",
    )
    assert line.startswith("Off-cloud copy: NOT sent") and "ParseError" in line
    assert http.puts == []
