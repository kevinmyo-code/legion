"""A retried log batch is answered from its size, never its body (#503, egress)."""

from __future__ import annotations

import gzip
import uuid

import pytest
from django.core.files.uploadedfile import SimpleUploadedFile
from django.db import connection
from django.test.utils import CaptureQueriesContext

pytestmark = pytest.mark.django_db


def _upload(batch: str, text: bytes) -> dict:
    return {
        "batch_id": batch,
        "device_label": "Invented unit",
        "reason": "manual",
        "file": SimpleUploadedFile("log.gz", gzip.compress(text), content_type="application/gzip"),
    }


def test_a_retry_reports_the_stored_size_without_reading_the_body(auth_client):
    batch = str(uuid.uuid4())
    first = auth_client.post(
        "/api/device-logs/", _upload(batch, b"invented line\n" * 50), format="multipart"
    )
    assert first.status_code == 201
    with CaptureQueriesContext(connection) as queries:
        retry = auth_client.post(
            "/api/device-logs/", _upload(batch, b"invented line\n" * 50), format="multipart"
        )
    assert retry.status_code == 200
    assert retry.data["detail"] == "Already stored; nothing new was added."
    assert retry.data["stored_bytes"] == first.data["stored_bytes"]
    selects = [
        q["sql"] for q in queries if q["sql"].startswith("SELECT") and "device_logs" in q["sql"]
    ]
    assert selects
    for sql in selects:
        select_list = sql.split(" FROM ")[0]
        assert '"body_gz"' not in select_list.replace('LENGTH("device_logs"."body_gz")', "")
