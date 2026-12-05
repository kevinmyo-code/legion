"""Is there a fresh, encrypted LEGION backup copy in S3? (ADR 0106)

EventBridge Scheduler runs this once a day. It lists the backup prefix, takes the newest object,
reads its first bytes, and reports BackupOk (1 or 0) and the newest copy's age as an Embedded Metric
Format log line, which CloudWatch turns into metrics with no PutMetricData permission. The alarm in
deploy/aws/monitoring.tf fires on BackupOk below 1, or on a day with no datapoint at all.

`judge` is pure and is what the tests exercise; `handler` is the boto3 wiring (boto3 ships in the
Lambda Python runtime, so the package is this one file).
"""

from __future__ import annotations

import datetime as dt
import json
import os
from dataclasses import dataclass

AGE_MAGIC = b"age-encryption.org/v1"
PG_DUMP_MAGIC = b"PGDMP"
HEAD_BYTES = 64


@dataclass(frozen=True)
class Copy:
    key: str
    size: int
    last_modified: dt.datetime


@dataclass(frozen=True)
class Verdict:
    ok: bool
    newest_key: str | None
    age_hours: float | None
    problems: tuple[str, ...]


def newest(copies: list[Copy]) -> Copy | None:
    return max(copies, key=lambda c: c.last_modified, default=None)


def judge(
    copy: Copy | None, head: bytes, *, now: dt.datetime, max_age_hours: float, min_bytes: int
) -> Verdict:
    if copy is None:
        return Verdict(False, None, None, ("no backup copy under the prefix",))
    age_hours = (now - copy.last_modified).total_seconds() / 3600
    problems = []
    if age_hours > max_age_hours:
        problems.append(f"newest copy is {age_hours:.0f} h old (limit {max_age_hours:.0f} h)")
    if copy.size < min_bytes:
        problems.append(f"newest copy is {copy.size} bytes (minimum {min_bytes})")
    if head.startswith(PG_DUMP_MAGIC):
        problems.append("newest copy is a PLAINTEXT pg_dump, not age-encrypted")
    elif not head.startswith(AGE_MAGIC):
        problems.append("newest copy does not start with the age header")
    return Verdict(not problems, copy.key, round(age_hours, 1), tuple(problems))


def emf_line(verdict: Verdict, *, bucket: str, namespace: str, now: dt.datetime) -> str:
    """One CloudWatch Embedded Metric Format record: BackupOk always, the age when known."""
    metrics = [{"Name": "BackupOk", "Unit": "Count"}]
    record: dict = {"Bucket": bucket, "BackupOk": 1 if verdict.ok else 0}
    if verdict.age_hours is not None:
        metrics.append({"Name": "NewestBackupAgeHours", "Unit": "None"})
        record["NewestBackupAgeHours"] = verdict.age_hours
    record["_aws"] = {
        "Timestamp": int(now.timestamp() * 1000),
        "CloudWatchMetrics": [
            {"Namespace": namespace, "Dimensions": [["Bucket"]], "Metrics": metrics}
        ],
    }
    record["newest_key"] = verdict.newest_key
    record["problems"] = list(verdict.problems)
    return json.dumps(record)


def list_copies(s3, bucket: str, prefix: str) -> list[Copy]:
    copies = []
    for page in s3.get_paginator("list_objects_v2").paginate(Bucket=bucket, Prefix=prefix):
        for item in page.get("Contents", []):
            copies.append(Copy(item["Key"], int(item["Size"]), item["LastModified"]))
    return copies


def read_head(s3, bucket: str, key: str) -> bytes:
    response = s3.get_object(Bucket=bucket, Key=key, Range=f"bytes=0-{HEAD_BYTES - 1}")
    return response["Body"].read()


def handler(event, context, *, s3=None, now: dt.datetime | None = None) -> dict:
    if s3 is None:
        import boto3

        s3 = boto3.client("s3")
    now = now or dt.datetime.now(dt.timezone.utc)
    bucket = os.environ["BACKUP_BUCKET"]
    copy = newest(list_copies(s3, bucket, os.environ["BACKUP_PREFIX"]))
    head = read_head(s3, bucket, copy.key) if copy else b""
    verdict = judge(
        copy,
        head,
        now=now,
        max_age_hours=float(os.environ["MAX_BACKUP_AGE_HOURS"]),
        min_bytes=int(os.environ["MIN_BACKUP_BYTES"]),
    )
    print(emf_line(verdict, bucket=bucket, namespace=os.environ["METRIC_NAMESPACE"], now=now))
    return {"ok": verdict.ok, "newest_key": verdict.newest_key, "problems": list(verdict.problems)}
