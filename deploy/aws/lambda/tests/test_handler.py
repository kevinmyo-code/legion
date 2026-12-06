"""The backup checker, with a fake S3: stdlib and pytest only, no AWS account, no boto3."""

from __future__ import annotations

import datetime as dt
import io
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backup_check"))

import handler  # noqa: E402

NOW = dt.datetime(2026, 12, 20, 12, 0, tzinfo=dt.timezone.utc)
SEALED = b"age-encryption.org/v1\n-> X25519 ..."
ENV = {
    "BACKUP_BUCKET": "household-backups",
    "BACKUP_PREFIX": "legion/",
    "MAX_BACKUP_AGE_HOURS": "816",
    "MIN_BACKUP_BYTES": "5000000",
    "METRIC_NAMESPACE": "LEGION/Backup",
}


class FakeS3:
    """list_objects_v2 in pages of two, and ranged get_object, over an in-memory bucket."""

    def __init__(self, objects: dict[str, tuple[int, dt.datetime, bytes]]):
        self.objects = objects
        self.ranges: list[str] = []

    def get_paginator(self, name):
        assert name == "list_objects_v2"
        fake = self

        class Paginator:
            def paginate(self, Bucket, Prefix):
                keys = sorted(k for k in fake.objects if k.startswith(Prefix))
                for start in range(0, max(len(keys), 1), 2):
                    page = keys[start : start + 2]
                    yield (
                        {
                            "Contents": [
                                {
                                    "Key": k,
                                    "Size": fake.objects[k][0],
                                    "LastModified": fake.objects[k][1],
                                }
                                for k in page
                            ]
                        }
                        if page
                        else {}
                    )

        return Paginator()

    def get_object(self, Bucket, Key, Range):
        self.ranges.append(Range)
        return {"Body": io.BytesIO(self.objects[Key][2][:64])}


@pytest.fixture(autouse=True)
def env(monkeypatch):
    for name, value in ENV.items():
        monkeypatch.setenv(name, value)


def _run(objects, capsys):
    s3 = FakeS3(objects)
    result = handler.handler({}, None, s3=s3, now=NOW)
    record = json.loads(capsys.readouterr().out.strip())
    return result, record, s3


def test_a_fresh_encrypted_copy_is_ok(capsys):
    result, record, s3 = _run(
        {
            "legion/2026-11-01/legion-2026-11-01-0123456789ab.dump.age": (
                56_000_000,
                NOW - dt.timedelta(days=49),
                SEALED,
            ),
            "legion/2026-12-01/legion-2026-12-01-0123456789ab.dump.age": (
                56_750_826,
                NOW - dt.timedelta(days=19),
                SEALED,
            ),
            "legion/2026-10-01/legion-2026-10-01-0123456789ab.dump.age": (
                55_000_000,
                NOW - dt.timedelta(days=80),
                SEALED,
            ),
        },
        capsys,
    )
    assert result == {
        "ok": True,
        "newest_key": "legion/2026-12-01/legion-2026-12-01-0123456789ab.dump.age",
        "problems": [],
    }
    assert record["BackupOk"] == 1 and record["NewestBackupAgeHours"] == 456.0
    assert record["_aws"]["CloudWatchMetrics"][0]["Namespace"] == "LEGION/Backup"
    assert record["_aws"]["CloudWatchMetrics"][0]["Dimensions"] == [["Bucket"]]
    assert record["Bucket"] == "household-backups"
    assert s3.ranges == ["bytes=0-63"]


def test_no_copy_at_all_is_a_failure(capsys):
    result, record, s3 = _run({}, capsys)
    assert result["ok"] is False and result["problems"] == ["no backup copy under the prefix"]
    assert record["BackupOk"] == 0 and "NewestBackupAgeHours" not in record
    assert s3.ranges == []


def test_a_stale_copy_fails(capsys):
    result, record, _ = _run(
        {"legion/2026-10-01/x.dump.age": (56_000_000, NOW - dt.timedelta(days=40), SEALED)}, capsys
    )
    assert result["ok"] is False
    assert result["problems"] == ["newest copy is 960 h old (limit 816 h)"]
    assert record["BackupOk"] == 0


def test_a_plaintext_dump_is_named_as_such(capsys):
    result, _, _ = _run(
        {"legion/2026-12-01/x.dump": (56_000_000, NOW - dt.timedelta(days=1), b"PGDMP\x01\x0e")},
        capsys,
    )
    assert result["problems"] == ["newest copy is a PLAINTEXT pg_dump, not age-encrypted"]


def test_a_tiny_unknown_file_fails_twice(capsys):
    result, _, _ = _run({"legion/junk": (12, NOW - dt.timedelta(hours=1), b"hello")}, capsys)
    assert result["problems"] == [
        "newest copy is 12 bytes (minimum 5000000)",
        "newest copy does not start with the age header",
    ]


def test_objects_outside_the_prefix_are_not_counted(capsys):
    result, _, _ = _run({"elsewhere/new.age": (56_000_000, NOW, SEALED)}, capsys)
    assert result["problems"] == ["no backup copy under the prefix"]
