"""`POST /api/device-logs/`: a device uploads its own log (Kevin, 2026-10-15).

Token-authenticated like every other device call (`DeviceTokenAuthentication`
plus `IsHouseholdMember` are the project defaults) and scoped to the caller's
household at `household_of`, the one choke point (ADR 0045). A `read`-scoped
token is refused by `IsHouseholdMember` on this POST like any other write.

The request is `multipart/form-data`: one gzip file part plus form fields for
the metadata. Multipart rather than a raw gzip body for a reason that costs
nothing to know: Django refuses a raw non-file body over
`DATA_UPLOAD_MAX_MEMORY_SIZE` (2.5 MB) before any view runs, and a file part
is exempt, so the cap here is the one this file states and enforces.

**The cap is enforced twice.** On the compressed size, and on the
DECOMPRESSED size by reading through `GzipFile` with a ceiling, so a small
gzip bomb is refused in words instead of inflating in memory.

Nothing here logs or echoes the body: it is the household's own device log, and
the only place it is ever shown is `manage.py device_logs`.
"""

from __future__ import annotations

import datetime
import gzip
import io
import re
import zlib

from django.db import IntegrityError, transaction
from django.db.models import F
from django.db.models.functions import Length
from django.utils import timezone
from drf_spectacular.utils import OpenApiResponse, extend_schema
from rest_framework import serializers, status
from rest_framework.authentication import SessionAuthentication
from rest_framework.parsers import FormParser, MultiPartParser
from rest_framework.response import Response
from rest_framework.views import APIView

from api.schema import DetailSerializer
from devicelogs import records
from devicelogs.models import (
    MAX_UPLOAD_BYTES,
    NAV_AUDIT_RETENTION_DAYS,
    REASONS,
    RETENTION_DAYS,
    RETENTION_DAYS_BY_REASON,
    UPLOADER_HEAD_UNIT,
    UPLOADER_MEMBER,
    DeviceLog,
    max_raw_bytes,
    retention_days,
)
from headunit_signin import scope as headunit_scope
from headunit_signin.authentication import HeadUnitTokenAuthentication
from headunit_signin.views import UploadThrottle
from household.authentication import DeviceTokenAuthentication
from household.tenancy import household_of, scoped

TAGS = ["device-logs"]
_LABEL_MAX = 200


class UploadSerializer(serializers.Serializer):
    batch_id = serializers.UUIDField(
        help_text="The device's idempotency key. A retry of the same batch is answered 200, once."
    )
    device_label = serializers.CharField(max_length=_LABEL_MAX)
    app_version_name = serializers.CharField(
        required=False, allow_blank=True, default="", max_length=64
    )
    app_version_code = serializers.IntegerField(required=False, allow_null=True, default=None)
    reason = serializers.ChoiceField(choices=list(REASONS))
    window_start_ms = serializers.IntegerField(
        required=False, allow_null=True, default=None,
        help_text="Epoch milliseconds on the DEVICE's clock, which is not trusted.",
    )
    window_end_ms = serializers.IntegerField(
        required=False, allow_null=True, default=None,
        help_text="Epoch milliseconds on the DEVICE's clock, which is not trusted.",
    )
    run_id = serializers.CharField(
        required=False, allow_blank=True, default="", max_length=64,
        help_text="The phone's process run (one per app start), so batches of one run join up.",
    )
    file = serializers.FileField(help_text="The log text, gzip-compressed.")


class StoredSerializer(serializers.Serializer):
    id = serializers.UUIDField()
    received_at = serializers.DateTimeField()
    stored_bytes = serializers.IntegerField(help_text="The compressed size kept.")
    detail = serializers.CharField()


def _from_ms(value: int | None) -> datetime.datetime | None:
    if value is None:
        return None
    try:
        return datetime.datetime.fromtimestamp(value / 1000, tz=datetime.UTC)
    except (OverflowError, OSError, ValueError):
        # A garbage device clock is stored as unknown, not as a refusal: the
        # batch is still worth keeping.
        return None


def inflate_capped(blob: bytes, cap: int | None = None) -> bytes:
    """Decompress `blob`, refusing past `cap` bytes (default: the module cap, read at
    call time). Raises ValueError in words."""
    cap = MAX_UPLOAD_BYTES if cap is None else cap
    try:
        with gzip.GzipFile(fileobj=io.BytesIO(blob)) as handle:
            raw = handle.read(cap + 1)
    except (OSError, EOFError, zlib.error) as exc:
        raise ValueError("The file is not valid gzip data.") from exc
    if len(raw) > cap:
        raise ValueError(f"The log is larger than {cap // (1024 * 1024)} MB once decompressed.")
    return raw


class DeviceLogUploadView(APIView):
    """`POST` uploads a batch; `GET` lists the household's recent batches (alfred-builds ticket 02,
    `devicelogs/records.py`), so the Claude worker can find a conversation to read."""

    # T3b: a head unit's own token may POST its log here; its GET (the household's list) is
    # refused by the route list (`headunit_signin.scope`). The rest are the project defaults.
    authentication_classes = [
        HeadUnitTokenAuthentication,
        DeviceTokenAuthentication,
        SessionAuthentication,
    ]
    parser_classes = [MultiPartParser, FormParser]
    # A head unit's uploads per unit (review B2); no throttle for anyone else, as before.
    throttle_classes = [UploadThrottle]

    @extend_schema(
        operation_id="api_device_logs_list",
        tags=TAGS,
        parameters=records.LIST_PARAMETERS,
        responses={
            200: OpenApiResponse(
                response=records.RecordListSerializer, description="Newest first."
            ),
            400: OpenApiResponse(response=DetailSerializer, description="A filter was malformed."),
        },
    )
    def get(self, request):
        return records.list_records(request)

    @extend_schema(
        operation_id="api_device_logs_create",
        tags=TAGS,
        request={"multipart/form-data": UploadSerializer},
        responses={
            201: OpenApiResponse(response=StoredSerializer, description="Stored."),
            200: OpenApiResponse(
                response=StoredSerializer,
                description="This batch_id was already stored; nothing new.",
            ),
            400: OpenApiResponse(response=DetailSerializer, description="Refused, nothing stored."),
            413: OpenApiResponse(
                response=DetailSerializer, description="Over the size cap, nothing stored."
            ),
        },
    )
    def post(self, request):
        household = household_of(request)
        serializer = UploadSerializer(data=request.data)
        if not serializer.is_valid():
            return Response(
                {"detail": f"Nothing was stored. {serializer.errors}"},
                status=status.HTTP_400_BAD_REQUEST,
            )
        data = serializer.validated_data
        unit = request.auth if headunit_scope.is_headunit(request) else None
        if unit is not None and data["reason"] not in headunit_scope.LOG_REASONS:
            return Response({"detail": UNIT_REASON_REFUSAL}, status=status.HTTP_403_FORBIDDEN)
        upload = data["file"]
        cap = min(MAX_UPLOAD_BYTES, max_raw_bytes(data["reason"]))
        if unit is not None:
            cap = min(cap, headunit_scope.LOG_MAX_RAW_BYTES)
        if upload.size > (cap if unit is not None else MAX_UPLOAD_BYTES):
            return _too_large(cap if unit is not None else MAX_UPLOAD_BYTES)
        blob = upload.read()
        try:
            raw = inflate_capped(blob, cap)
        except ValueError as exc:
            if "larger" in str(exc):
                return _too_large(cap)
            return Response(
                {"detail": f"Nothing was stored. {exc}"}, status=status.HTTP_400_BAD_REQUEST
            )

        existing = _stored_batch(request, data["batch_id"]).first()
        if existing is not None:
            return _already(existing, unit)
        try:
            with transaction.atomic():
                row = DeviceLog.objects.create(
                    household=household,
                    user=request.user,
                    batch_id=data["batch_id"],
                    device_label=data["device_label"],
                    app_version_name=data["app_version_name"],
                    app_version_code=data["app_version_code"],
                    reason=data["reason"],
                    window_start=_from_ms(data["window_start_ms"]),
                    window_end=_from_ms(data["window_end_ms"]),
                    line_count=raw.count(b"\n"),
                    raw_bytes=len(raw),
                    body_gz=blob,
                    run_id=data["run_id"],
                    nav_audit_lines=len(nav_audit_lines(raw)),
                    uploader_kind=UPLOADER_HEAD_UNIT if unit is not None else UPLOADER_MEMBER,
                    headunit=unit,
                )
        except IntegrityError:
            # A concurrent retry of the same batch won the race: same answer.
            return _already(_stored_batch(request, data["batch_id"]).get(), unit)
        prune(household)
        return Response(_stored(row, "Stored."), status=status.HTTP_201_CREATED)


UNIT_REASON_REFUSAL = (
    "Nothing was stored. A head unit's token uploads its own drive logs only (drive_end, startup, "
    "manual, periodic), never a conversation or a phone's logs."
)
UNIT_BATCH_TAKEN = "Nothing was stored. That batch_id is already taken by another device."


def _stored_batch(request, batch_id):
    """A stored batch as a retry needs it: its size, never its body. A retrying head unit used to
    download its own gzipped batch (up to megabytes) from the database just to be told "already
    stored" (egress, #503); `stored_bytes` is the blob's length, taken by Postgres."""
    return (
        scoped(DeviceLog, request)
        .filter(batch_id=batch_id)
        .defer("body_gz")
        .annotate(stored_bytes=Length("body_gz"))
    )


def _already(row: DeviceLog, unit) -> Response:
    """A retry of a stored batch. A head unit is told only about its own batches, so a batch id
    cannot be used to probe another device's rows (review B2)."""
    if unit is not None and row.headunit_id != unit.pk:
        return Response({"detail": UNIT_BATCH_TAKEN}, status=status.HTTP_409_CONFLICT)
    return Response(_stored(row, "Already stored; nothing new was added."))


def _too_large(cap: int = MAX_UPLOAD_BYTES) -> Response:
    return Response(
        {
            "detail": "Nothing was stored. A log upload of this kind is capped at "
            f"{cap // (1024 * 1024)} MB."
        },
        status=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
    )


def _stored(row: DeviceLog, detail: str) -> dict:
    # A row read back by `_stored_batch` carries its size; a row just created still holds its blob.
    size = getattr(row, "stored_bytes", None)
    return {
        "id": row.id,
        "received_at": row.received_at,
        "stored_bytes": len(bytes(row.body_gz)) if size is None else size,
        "detail": detail,
    }


# One NAV_AUDIT line in a logcat `threadtime` batch:
# `MM-dd HH:mm:ss.SSS  pid  tid I NAV_AUDIT: ...`.
_NAV_AUDIT_LINE = re.compile(rb"^\S+ \S+\s+\d+\s+\d+ [VDIWEF] NAV_AUDIT: ")


def nav_audit_lines(raw: bytes) -> list[bytes]:
    """The batch's NAV_AUDIT lines, each with its own line ending."""
    return [line for line in raw.splitlines(keepends=True) if _NAV_AUDIT_LINE.match(line)]


def prune(household) -> int:
    """Apply this household's log retention. Returns how many rows were deleted.

    - A row with no NAV_AUDIT lines: deleted after its reason's retention (`models.retention_days`:
      60 days, `logcat` 30).
    - A row with NAV_AUDIT lines (nav-quality decision D7): after its reason's retention its body is
      cut to those lines, everything else in it (the conversation's LIVE_AUDIT lines) dropped on the
      same day as a batch without them; the row itself is deleted after NAV_AUDIT_RETENTION_DAYS.

    Run inline on upload rather than from its own cron line: Cloud Scheduler
    bills per job and the crontab already has six, and a household that never
    uploads has nothing growing.
    """
    now = timezone.now()
    rows = DeviceLog.objects.filter(household=household)
    special = set(RETENTION_DAYS_BY_REASON)
    # (reason filter, cutoff): each special reason at its own retention, every other at the default.
    groups = [
        (rows.filter(reason=reason), now - datetime.timedelta(days=retention_days(reason)))
        for reason in special
    ]
    groups.append((rows.exclude(reason__in=special), now - datetime.timedelta(days=RETENTION_DAYS)))
    deleted = 0
    for group, cutoff in groups:
        count, _ = group.filter(received_at__lt=cutoff, nav_audit_lines=0).delete()
        deleted += count
    nav_cutoff = now - datetime.timedelta(days=NAV_AUDIT_RETENTION_DAYS)
    nav_deleted, _ = rows.filter(received_at__lt=nav_cutoff).delete()
    # Cut once: a cut row's line_count equals its nav_audit_lines, so it never matches again.
    for group, cutoff in groups:
        for row in group.filter(
            received_at__lt=cutoff, nav_audit_lines__gt=0, line_count__gt=F("nav_audit_lines")
        ):
            _keep_nav_audit_only(row)
    return deleted + nav_deleted


def _keep_nav_audit_only(row: DeviceLog) -> None:
    kept = b"".join(nav_audit_lines(inflate_capped(bytes(row.body_gz))))
    row.body_gz = gzip.compress(kept)
    row.raw_bytes = len(kept)
    row.line_count = kept.count(b"\n")
    row.nav_audit_lines = row.line_count
    row.save(update_fields=["body_gz", "raw_bytes", "line_count", "nav_audit_lines"])
