"""The off-cloud copy (ADR 0106): no database, no network, no AWS account.

Where each signature vector comes from, case by case:
- `test_sigv4_get_vanilla` and `test_sigv4_post_form_body`: AWS's own SigV4 test suite
  (`aws4_testsuite`, as vendored in botocore's tests/unit/auth/aws4_testsuite, Apache-2.0). They
  prove the algorithm, not S3's use of it.
- `test_sigv4_s3_put_object_example`: the "Example: PUT Object" of the S3 API Reference page
  "Signature Calculations for the Authorization Header: Transferring Payload in a Single Chunk"
  (read 2026-12-05 from the Wayback Machine copy of
  docs.aws.amazon.com/AmazonS3/latest/API/sig-v4-header-based-auth.html; the live URL no longer
  serves it). It proves the S3 specifics: the key's path encoded once, and the payload hash.
- `test_sigv4_with_session_token` and `test_the_engines_put_is_signed_as_botocore_signs_it`: not
  published by AWS. Their expected values were computed with botocore 1.44.19 (`SigV4Auth` and
  `S3SigV4Auth`, clock pinned) on 2026-12-05, so they pin the engine to the SDK's own signer for
  exactly the headers the engine sends, If-None-Match and the storage class included.

The `age` round trip runs only where the stock `age` CLI is installed (aws.yml installs it), so the
format the restore runbook decrypts is proven against the real tool.
"""

from __future__ import annotations

import base64
import datetime as dt
import hashlib
import os
import re
import shutil
import subprocess
from pathlib import Path

import pytest
import requests

from ingest import offsite

SUITE_KEY = "AKIDEXAMPLE"
SUITE_SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"
SUITE_DATE = "20150830T123600Z"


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


def test_sigv4_s3_put_object_example():
    body = b"Welcome to Amazon S3."
    sha = hashlib.sha256(body).hexdigest()
    assert sha == "44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072"
    path = "/" + offsite.quote("test$file.text", safe="/~")
    assert path == "/test%24file.text"
    auth = offsite.authorization(
        method="PUT",
        host="examplebucket.s3.amazonaws.com",
        path=path,
        headers={
            "Date": "Fri, 24 May 2013 00:00:00 GMT",
            "x-amz-date": "20130524T000000Z",
            "x-amz-storage-class": "REDUCED_REDUNDANCY",
            "x-amz-content-sha256": sha,
        },
        payload_sha256=sha,
        access_key="AKIAIOSFODNN7EXAMPLE",
        secret_key="wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
        region="us-east-1",
        service="s3",
        amz_date="20130524T000000Z",
    )
    assert "SignedHeaders=date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class" in auth
    assert auth.endswith(
        "Signature=98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd"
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
SUFFIX = "0123456789ab"
KEY = f"legion/2026-12-01/legion-2026-12-01-{SUFFIX}.dump.age"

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


def _s3_error(code: str, message: str) -> str:
    return (
        f'<?xml version="1.0" encoding="UTF-8"?><Error><Code>{code}</Code>'
        f"<Message>{message}</Message><RequestId>R</RequestId></Error>"
    )


S3_DENIED = _s3_error("AccessDenied", "Access Denied")
S3_EXISTS = _s3_error(
    "PreconditionFailed", "At least one of the pre-conditions you specified did not hold"
)
S3_SLOW = _s3_error("SlowDown", "Please reduce your request rate.")


class _Response:
    def __init__(self, status: int, text: str = ""):
        self.status_code, self.text = status, text


class Clock:
    """A monotonic clock the test moves by hand."""

    def __init__(self, now: float = 0.0):
        self.now = now

    def __call__(self) -> float:
        return self.now


class FakeHttp:
    """STS answers `sts`; each PUT takes the next of `s3`. A PUT reads its body the way
    http.client does, in pieces, so the deadline check inside the body runs."""

    def __init__(self, sts=(200, STS_OK), s3=((200, ""),), on_read=None):
        self.sts, self.s3 = sts, list(s3)
        self.on_read = on_read or (lambda: None)
        self.posts: list[tuple[str, dict, object]] = []
        self.puts: list[tuple[str, dict, bytes, object]] = []

    def post(self, url, data, timeout):
        self.posts.append((url, data, timeout))
        return _Response(*self.sts)

    def put(self, url, data, headers, timeout):
        assert len(data) == int(headers["Content-Length"])
        body = b""
        while chunk := data.read(16):
            body += chunk
            self.on_read()
        self.puts.append((url, dict(headers), body, timeout))
        return _Response(*self.s3.pop(0))


def _fake_encrypt(plain: Path, recipient: str, *, timeout: float) -> Path:
    out = plain.with_name(plain.name + ".age")
    out.write_bytes(offsite.AGE_HEADER + recipient.encode() + plain.read_bytes())
    return out


def _dump(tmp_path: Path) -> Path:
    path = tmp_path / "legion-2026-12-01.dump"
    path.write_bytes(b"PGDMP" + b"\x00" * 64)
    return path


def _push(tmp_path, http, *, clock=None, started=0.0, **kwargs):
    defaults = {
        "env": FULL,
        "http": http,
        "encryptor": _fake_encrypt,
        "token": lambda: "google-id-token",
        "clock": clock or Clock(),
        "suffix": lambda: SUFFIX,
    }
    defaults.update(kwargs)
    return offsite.push(_dump(tmp_path), "2026-12-01", started, **defaults)


def test_off_when_nothing_is_set(tmp_path):
    http = FakeHttp()
    assert offsite.push(_dump(tmp_path), "2026-12-01", 0.0, env={}, http=http) == ""
    assert http.posts == [] and http.puts == []


def test_partly_set_names_what_is_missing(tmp_path):
    env = {offsite.BUCKET_ENV: "household-backups"}
    line = offsite.push(_dump(tmp_path), "2026-12-01", 0.0, env=env, http=FakeHttp())
    assert line.startswith("Off-cloud copy: NOT sent")
    for name in (offsite.REGION_ENV, offsite.ROLE_ENV, offsite.RECIPIENT_ENV):
        assert name in line


def test_sends_only_the_encrypted_file_signed_checksummed_and_never_replacing(tmp_path):
    http = FakeHttp()
    plain = _dump(tmp_path)
    line = offsite.push(
        plain,
        "2026-12-01",
        0.0,
        env=FULL,
        http=http,
        encryptor=_fake_encrypt,
        token=lambda: "google-id-token",
        clock=Clock(),
        suffix=lambda: SUFFIX,
    )
    ((sts_url, form, sts_timeout),) = http.posts
    assert sts_url == "https://sts.us-east-2.amazonaws.com/"
    assert form["Action"] == "AssumeRoleWithWebIdentity"
    assert form["RoleArn"] == FULL[offsite.ROLE_ENV]
    assert form["WebIdentityToken"] == "google-id-token"
    assert sts_timeout == (offsite.CONNECT_SECONDS, offsite.READ_SECONDS)

    ((url, headers, body, put_timeout),) = http.puts
    assert url == f"https://household-backups.s3.us-east-2.amazonaws.com/{KEY}"
    assert body.startswith(offsite.AGE_HEADER)
    assert headers["if-none-match"] == "*"
    assert headers["x-amz-storage-class"] == "STANDARD"
    assert headers["x-amz-security-token"] == "session-example"
    assert headers["x-amz-content-sha256"] == hashlib.sha256(body).hexdigest()
    assert headers["content-md5"] == base64.b64encode(hashlib.md5(body).digest()).decode()
    assert headers["Content-Length"] == str(len(body))
    assert put_timeout == (offsite.CONNECT_SECONDS, offsite.READ_SECONDS)
    auth = headers["Authorization"]
    assert auth.startswith("AWS4-HMAC-SHA256 Credential=ASIAEXAMPLE/")
    assert "/us-east-2/s3/aws4_request" in auth
    assert (
        "SignedHeaders=content-md5;host;if-none-match;x-amz-content-sha256;x-amz-date;"
        "x-amz-security-token;x-amz-storage-class"
    ) in auth
    assert line == (
        f"Off-cloud copy: s3://household-backups/{KEY}, {len(body)} bytes, age-encrypted."
    )
    assert not plain.exists(), "the plaintext is deleted once it is sealed"


def test_each_copy_gets_a_key_no_earlier_copy_had():
    keys = {offsite.object_key("2026-12-01", offsite.new_suffix()) for _ in range(50)}
    assert len(keys) == 50
    for key in keys:
        assert re.fullmatch(r"legion/2026-12-01/legion-2026-12-01-[0-9a-f]{12}\.dump\.age", key)


def test_the_engines_put_is_signed_as_botocore_signs_it(tmp_path):
    sealed = tmp_path / "copy.dump.age"
    sealed.write_bytes(b"age-encryption.org/v1\nexample ciphertext")
    http = FakeHttp()
    offsite.put_object(
        offsite.config_from(FULL),
        offsite.Credentials("ASIAEXAMPLE", "secret-example", "session-example"),
        KEY,
        sealed,
        budget=offsite.Budget.for_task(0.0, Clock()),
        http=http,
        now=lambda: dt.datetime(2026, 12, 1, 3, 0, 5, tzinfo=dt.UTC),
    )
    ((_url, headers, _body, _timeout),) = http.puts
    assert headers["content-md5"] == "bPgjg3d748dOrrvdG23DMw=="
    assert headers["Authorization"] == (
        "AWS4-HMAC-SHA256 Credential=ASIAEXAMPLE/20261201/us-east-2/s3/aws4_request, "
        "SignedHeaders=content-md5;host;if-none-match;x-amz-content-sha256;x-amz-date;"
        "x-amz-security-token;x-amz-storage-class, "
        "Signature=b75e705b0e887663f816f6ba3f41bb019dfdc1a82b33e0fd4a15a655b6f76744"
    )


def test_a_second_put_to_an_existing_key_is_refused_in_words(tmp_path):
    http = FakeHttp(s3=[(412, S3_EXISTS)])
    line = _push(tmp_path, http)
    assert line.startswith(f"Off-cloud copy: NOT sent to s3://household-backups/{KEY}.")
    assert "an object already exists at this key" in line
    assert "Nothing in the bucket changed" in line
    assert len(http.puts) == 1, "a refusal to replace is never retried"


def test_s3_refusal_is_said_and_never_raised(tmp_path):
    http = FakeHttp(s3=[(403, S3_DENIED)])
    line = _push(tmp_path, http)
    assert line.startswith("Off-cloud copy: NOT sent to s3://household-backups/")
    assert "HTTP 403" in line and "AccessDenied" in line
    assert "secret-example" not in line and "session-example" not in line
    assert len(http.puts) == 1, "a 403 is not transient"


def test_a_transient_5xx_is_retried_once(tmp_path):
    http = FakeHttp(s3=[(503, S3_SLOW), (200, "")])
    line = _push(tmp_path, http)
    assert len(http.puts) == 2
    assert line.endswith("age-encrypted after one retry.")
    first, second = http.puts
    assert first[0] == second[0], "the retry uses the same key"


def test_only_one_retry(tmp_path):
    http = FakeHttp(s3=[(500, _s3_error("InternalError", "x")), (503, S3_SLOW)])
    line = _push(tmp_path, http)
    assert len(http.puts) == 2
    assert line.startswith("Off-cloud copy: NOT sent") and "HTTP 503" in line


def test_a_retry_that_finds_the_key_taken_is_said_as_unconfirmed(tmp_path):
    http = FakeHttp(s3=[(503, S3_SLOW), (412, S3_EXISTS)])
    line = _push(tmp_path, http)
    assert line.startswith(f"Off-cloud copy: NOT CONFIRMED at s3://household-backups/{KEY}.")
    assert "may have landed" in line


def test_no_retry_when_the_time_left_would_not_fit_one(tmp_path):
    clock = Clock()
    # The first attempt takes 80 s of the step's 130 s of work time, leaving 50 s.
    http = FakeHttp(s3=[(503, S3_SLOW), (200, "")], on_read=lambda: setattr(clock, "now", 80))
    line = _push(tmp_path, http, clock=clock)
    assert len(http.puts) == 1
    assert "Not retried: too little time left" in line


def test_sts_refusal_sends_nothing(tmp_path):
    http = FakeHttp(
        sts=(
            403,
            "<ErrorResponse><Error><Code>AccessDenied</Code>"
            "<Message>Not authorized</Message></Error></ErrorResponse>",
        )
    )
    line = _push(tmp_path, http)
    assert "STS refused the role (HTTP 403): AccessDenied: Not authorized" in line
    assert http.puts == []


def test_no_google_identity_sends_nothing(tmp_path):
    def no_identity() -> str:
        raise offsite.OffsiteError("no Google service-account identity here")

    http = FakeHttp()
    line = _push(tmp_path, http, token=no_identity)
    assert "NOT sent" in line and "identity" in line
    assert http.posts == [] and http.puts == []


def test_switched_on_without_age_in_the_image_says_nothing_was_sent_and_why(tmp_path):
    def no_age(*args, **kwargs):
        raise FileNotFoundError("age")

    http = FakeHttp()
    line = _push(
        tmp_path,
        http,
        encryptor=lambda plain, recipient, *, timeout: offsite.encrypt(
            plain, recipient, timeout=timeout, run=no_age
        ),
    )
    assert line.startswith(f"Off-cloud copy: NOT sent to s3://household-backups/{KEY}.")
    assert "age is not installed in the engine image" in line
    assert "owner's ruling" in line
    assert http.posts == [] and http.puts == []


def test_age_that_overruns_the_budget_is_stopped(tmp_path):
    def slow(*args, timeout, **kwargs):
        raise subprocess.TimeoutExpired(args[0], timeout)

    with pytest.raises(offsite.OffsiteError, match="did not finish within 12 s"):
        offsite.encrypt(_dump(tmp_path), "age1x", timeout=12, run=slow)


def test_a_file_without_the_age_header_is_never_sent(tmp_path):
    def leaks_plaintext(plain: Path, recipient: str, *, timeout: float) -> Path:
        return plain

    http = FakeHttp()
    line = _push(tmp_path, http, encryptor=leaks_plaintext)
    assert "NOT sent" in line and "does not begin with the age header" in line
    assert http.posts == [] and http.puts == []


def test_nothing_starts_when_the_drive_part_used_the_time(tmp_path):
    # The backup started 440 s ago; the step must end 120 s before the 600 s limit, less the
    # 50 s tail, so it may not start.
    http = FakeHttp()
    called = []
    line = _push(
        tmp_path,
        http,
        clock=Clock(440.0),
        started=0.0,
        encryptor=lambda *a, **k: called.append(a),
    )
    assert line.startswith("Off-cloud copy: NOT sent") and "out of time before encrypting" in line
    assert "task has time to save the Drive backup's record" in line
    assert called == [] and http.posts == [] and http.puts == []


def test_the_upload_stops_at_the_deadline(tmp_path):
    clock = Clock()

    def stall():
        clock.now += 100

    http = FakeHttp(on_read=stall)
    with pytest.raises(offsite.OffsiteError, match="out of time before the rest of the upload"):
        sealed = _fake_encrypt(_dump(tmp_path), "r", timeout=1)
        offsite.put_object(
            offsite.config_from(FULL),
            offsite.Credentials("ASIAEXAMPLE", "s", "t"),
            KEY,
            sealed,
            budget=offsite.Budget.for_task(0.0, clock),
            http=http,
        )
    clock.now = 0.0
    line = _push(tmp_path, FakeHttp(on_read=stall), clock=clock)
    assert line.startswith("Off-cloud copy: NOT sent") and "out of time" in line


def test_the_deadline_is_hard_and_inside_the_task():
    budget = offsite.Budget.for_task(0.0, Clock(0.0))
    assert budget.deadline == offsite.STEP_SECONDS - offsite.TAIL_SECONDS
    late = offsite.Budget.for_task(0.0, Clock(400.0))
    assert (
        late.deadline + offsite.TAIL_SECONDS == offsite.TASK_SECONDS - offsite.TASK_MARGIN_SECONDS
    )
    assert offsite.TAIL_SECONDS >= offsite.CONNECT_SECONDS + 2 * offsite.READ_SECONDS


def test_task_seconds_is_the_jobs_task_timeout():
    deploy_job = Path(__file__).resolve().parents[2] / "deploy" / "cloudrun" / "deploy_job.py"
    match = re.search(r'^TASK_TIMEOUT = "(\d+)s"$', deploy_job.read_text(), re.MULTILINE)
    assert match, "deploy_job.py no longer states TASK_TIMEOUT as seconds"
    assert int(match.group(1)) == offsite.TASK_SECONDS


def test_the_timed_body_goes_out_with_a_length_never_chunked(tmp_path):
    sealed = _fake_encrypt(_dump(tmp_path), "r", timeout=1)
    with sealed.open("rb") as handle:
        body = offsite.TimedBody(
            handle, sealed.stat().st_size, offsite.Budget.for_task(0.0, Clock())
        )
        prepared = requests.Request("PUT", "https://example.invalid/k", data=body).prepare()
    assert prepared.headers["Content-Length"] == str(sealed.stat().st_size)
    assert "Transfer-Encoding" not in prepared.headers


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
    sealed = offsite.encrypt(plain, recipient, timeout=60)
    offsite.require_sealed(sealed)
    assert b"PGDMP" not in sealed.read_bytes()
    opened = subprocess.run(
        ["age", "--decrypt", "--identity", str(identity), str(sealed)],
        check=True,
        capture_output=True,
    ).stdout
    assert opened == plain.read_bytes()


def test_a_malformed_sts_answer_is_said_and_never_raised(tmp_path):
    http = FakeHttp(sts=(200, "<not-xml"))
    line = _push(tmp_path, http)
    assert line.startswith("Off-cloud copy: NOT sent") and "ParseError" in line
    assert http.puts == []


class _Metadata:
    def __init__(self, response=None, error=None):
        self.response, self.error = response, error
        self.gets: list[tuple[str, dict, dict, object]] = []

    def get(self, url, params, headers, timeout):
        self.gets.append((url, params, headers, timeout))
        if self.error:
            raise self.error
        return self.response


def test_the_identity_token_is_one_bounded_request_to_the_metadata_server():
    metadata = _Metadata(_Response(200, "header.payload.signature\n"))
    assert offsite.google_id_token(http=metadata) == "header.payload.signature"
    ((url, params, headers, timeout),) = metadata.gets
    assert url == offsite.METADATA_IDENTITY
    assert params == {"audience": offsite.GOOGLE_AUDIENCE}
    assert headers == {"Metadata-Flavor": "Google"}
    assert timeout == (offsite.CONNECT_SECONDS, offsite.READ_SECONDS)


def test_off_google_there_is_no_identity_and_it_says_so():
    metadata = _Metadata(error=requests.ConnectionError("no route"))
    with pytest.raises(offsite.OffsiteError, match="no Google metadata server here"):
        offsite.google_id_token(http=metadata)
    with pytest.raises(offsite.OffsiteError, match="HTTP 404"):
        offsite.google_id_token(http=_Metadata(_Response(404, "")))


class _NoAnswer(FakeHttp):
    """Reads `read_all` of the body or only a piece of it, then the connection fails."""

    def __init__(self, read_all: bool):
        super().__init__()
        self.read_all = read_all

    def put(self, url, data, headers, timeout):
        if self.read_all:
            while data.read(16):
                pass
        else:
            data.read(16)
        self.puts.append((url, dict(headers), b"", timeout))
        raise requests.ReadTimeout("read timed out")


def test_no_answer_after_the_whole_body_went_out_is_unconfirmed(tmp_path):
    line = _push(tmp_path, _NoAnswer(read_all=True))
    assert line.startswith(f"Off-cloud copy: NOT CONFIRMED at s3://household-backups/{KEY}.")
    assert "the whole body went out" in line and "ReadTimeout" in line


class _LastByteAtTheDeadline(FakeHttp):
    """Sends the body the way http.client does, reading until the end of the file. The clock
    passes the deadline as the last byte goes out, so the final, empty read comes after it."""

    def __init__(self, clock: Clock, answer: tuple[int, str] | None):
        super().__init__()
        self.clock, self.answer = clock, answer

    def put(self, url, data, headers, timeout):
        while data.read(16):
            if data.sent == len(data):
                self.clock.now += 10_000
        self.puts.append((url, dict(headers), b"", timeout))
        if self.answer is None:
            raise requests.ReadTimeout("read timed out")
        return _Response(*self.answer)


def test_a_body_sent_whole_before_the_deadline_hit_is_never_said_as_not_sent(tmp_path):
    clock = Clock()
    line = _push(tmp_path, _LastByteAtTheDeadline(clock, None), clock=clock)
    assert line.startswith(f"Off-cloud copy: NOT CONFIRMED at s3://household-backups/{KEY}.")
    assert "the whole body went out" in line


def test_a_body_sent_whole_before_the_deadline_hit_and_answered_is_sent(tmp_path):
    clock = Clock()
    line = _push(tmp_path, _LastByteAtTheDeadline(clock, (200, "")), clock=clock)
    assert line.startswith(f"Off-cloud copy: s3://household-backups/{KEY}, ")
    assert "age-encrypted" in line


def test_a_failure_part_way_through_the_body_is_not_sent(tmp_path):
    line = _push(tmp_path, _NoAnswer(read_all=False))
    assert line.startswith(f"Off-cloud copy: NOT sent to s3://household-backups/{KEY}.")
    assert "ReadTimeout" in line
