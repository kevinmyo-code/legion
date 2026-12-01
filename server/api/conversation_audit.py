"""`conversation_audit` on the engine: the batch upload and its count (#162).

**The upload is OFF (`CONVERSATION_AUDIT_UPLOAD_ENABLED`).** A RED review of
#162 found this route a second, weaker door beside the #450 turn log: web,
brief and GitHub text reached it in clear, the phone's backlog holds clear
third-party text no gate pairs, and it has no crisis check and no session id.
Until the upload is redesigned on top of the #450 turn log, `POST .../batch/`
refuses every body with 410 Gone and writes nothing. The insert below stays,
unreachable, so turning it back on is one line; the switch and this paragraph
go when that redesign lands. The count route still reads.

The phone's turn-by-turn audit log used to go straight to Supabase's
PostgREST, the last write path that did. It stopped working on 2026-09-08 for
two reasons that each break it alone: ADR 0045's tenancy migration put
`household_id NOT NULL` with no default on the table, which the phone does not
know about, and it re-keyed the `client_uuid` unique index to
`(household_id, client_uuid)`, so the phone's bare `on_conflict=client_uuid`
could no longer be inferred. Every upload since was refused and the rows have
queued on the phone. ADR 0044 (its "Supabase retires" line was overruled on
2026-11-28; the rest stands) makes Django the only writer, so the fix is this
route rather than a repaired PostgREST call: the household comes from the
device token, and the conflict target is named here, once, server-side.

Two routes, literal like `obd_samples`' and for the same reason: an
append-only log with no addressable single-row identity on the wire.

    POST /api/memory/conversation_audit/batch/
    GET  /api/memory/conversation_audit/count/

**What "held" means, and why the phone reads it rather than `inserted`.** The
phone advances its upload watermark only past rows the server confirms it has
(`ConversationAuditReconcile.run`). A row whose `client_uuid` is already in this
household IS the same row - the phone mints the uuid once, when it records the
turn - so it is held just as surely as one inserted now. Counting only
`inserted` would leave a batch that half-landed before a dropped response stuck
forever: every re-post would come back short, and the watermark would never
move. `held` is `inserted + already_present`, and it is always the whole
deduplicated batch on a 2xx, because the one conflict this statement swallows is
on `client_uuid` and every other failure refuses the batch whole.
"""
from __future__ import annotations

import uuid

from django.db import DatabaseError, connection, transaction
from django.urls import path
from drf_spectacular.utils import OpenApiResponse, extend_schema
from rest_framework import serializers, status
from rest_framework.response import Response
from rest_framework.views import APIView

from api.schema import DetailSerializer
from household.tenancy import household_of, scoped
from legacy.models.memory import ConversationAudit

# The phone posts at most 500 rows at a time (`ConversationAuditReconcile`'s
# BATCH_SIZE) and its engine client splits further to stay under Django's
# request-size limit; this cap is the server's own bound, refused whole rather
# than truncated so a short batch can never be reported as a full one.
CONVERSATION_AUDIT_BATCH_MAX = 1000

# The off switch (#162 review). A code constant on purpose, never a setting or
# an env var: turning this back on is a reviewed change, not a deploy knob.
# Goes when the upload is redesigned on the #450 turn log.
CONVERSATION_AUDIT_UPLOAD_ENABLED = False

UPLOAD_OFF_DETAIL = (
    "Nothing was written. The conversation audit upload is turned off on this engine while it "
    "is redesigned: it stored outside text in clear and had no crisis check. Keep the rows on "
    "the device; nothing here will accept them."
)

KINDS = ("user", "companion", "tool_result")


class ConversationAuditUploadSerializer(serializers.Serializer):
    """One row in a `POST .../batch/` body - the phone's
    `ConversationAuditUpload`, field for field. A plain `Serializer` because
    the insert is one raw statement with a named conflict target (see
    `ConversationAuditBatchView`)."""

    device_id = serializers.CharField(max_length=200)
    local_id = serializers.IntegerField()
    client_uuid = serializers.CharField(max_length=100)
    turn_seq = serializers.IntegerField()
    kind = serializers.ChoiceField(choices=KINDS)
    tool_name = serializers.CharField(allow_blank=True, trim_whitespace=False, default="")
    args = serializers.CharField(allow_blank=True, trim_whitespace=False, default="")
    content = serializers.CharField(allow_blank=True, trim_whitespace=False)
    redacted = serializers.BooleanField(default=False)
    vehicle_id = serializers.CharField(allow_blank=True, trim_whitespace=False, default="")
    recorded_at = serializers.DateTimeField()


class ConversationAuditBatchResultSerializer(serializers.Serializer):
    received = serializers.IntegerField(help_text="How many rows were in the request body.")
    inserted = serializers.IntegerField(help_text="How many rows this request wrote.")
    already_present = serializers.IntegerField(
        help_text=(
            "How many rows this household already held under the same `client_uuid`. Not an "
            "error: the phone mints that uuid once per turn, so it is the same row, re-posted "
            "after an interrupted upload."
        )
    )
    duplicates_in_batch = serializers.IntegerField(
        help_text=(
            "Rows that repeated an earlier row's `client_uuid` in the same body; the first "
            "was kept."
        )
    )
    held = serializers.IntegerField(
        help_text=(
            "`inserted + already_present`: rows of this batch the server now holds. What the "
            "phone advances its upload watermark by."
        )
    )


class ConversationAuditCountSerializer(serializers.Serializer):
    count = serializers.IntegerField(
        help_text="How many `conversation_audit` rows this household has."
    )


def _refuse(detail: str) -> Response:
    return Response({"detail": detail}, status=status.HTTP_400_BAD_REQUEST)


# The conflict target is the re-keyed index, named in full. A bare
# `(client_uuid)` is exactly what stopped inferring on 2026-09-08
# (memory/library/lessons.md L-2026-09-07 and the entry after it).
_INSERT_HEAD = (
    "insert into public.conversation_audit "
    "(id, household_id, device_id, local_id, client_uuid, turn_seq, kind, tool_name, args, "
    "content, redacted, vehicle_id, recorded_at, created_at) values "
)
_INSERT_TAIL = " on conflict (household_id, client_uuid) do nothing returning id"
_ROW_PLACEHOLDERS = "(%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, statement_timestamp())"


class ConversationAuditBatchView(APIView):
    """`POST /api/memory/conversation_audit/batch/` -
    `ConversationAuditBackend.uploadConversationAuditBatch` on the engine.

    OFF while `CONVERSATION_AUDIT_UPLOAD_ENABLED` is false: every body,
    valid or not, gets 410 Gone and nothing is written (#162 review).

    Idempotent on `(household_id, client_uuid)`: a re-posted batch writes
    nothing and answers 200 with `inserted: 0` and `held` equal to the batch.
    There is no PUT, PATCH or DELETE: an audit trail with rows edited or
    removed is not an audit trail.
    """

    @extend_schema(
        operation_id="api_memory_conversation_audit_batch_create",
        tags=["memory"],
        request=ConversationAuditUploadSerializer(many=True),
        responses={
            201: OpenApiResponse(
                response=ConversationAuditBatchResultSerializer,
                description="At least one row was written.",
            ),
            200: OpenApiResponse(
                response=ConversationAuditBatchResultSerializer,
                description=(
                    "Nothing was written, and that is a normal answer: every row was already "
                    "held under the same `client_uuid`, or the batch was empty."
                ),
            ),
            400: OpenApiResponse(
                response=DetailSerializer,
                description=(
                    "Nothing was written. The body was not a JSON array, a row was malformed, "
                    "the batch was over the size cap, or the database refused it."
                ),
            ),
            410: OpenApiResponse(
                response=DetailSerializer,
                description=(
                    "Nothing was written. The upload is turned off on this engine; every body "
                    "gets this answer."
                ),
            ),
        },
    )
    def post(self, request):
        # First, before the body is looked at: an empty, malformed or oversized
        # body gets the same refusal as a valid one, and no count the phone
        # could advance its watermark by.
        if not CONVERSATION_AUDIT_UPLOAD_ENABLED:
            return Response({"detail": UPLOAD_OFF_DETAIL}, status=status.HTTP_410_GONE)
        payload = request.data
        if not isinstance(payload, list):
            return _refuse(
                "Nothing was written. The body of this endpoint is a JSON ARRAY of "
                "conversation audit rows."
            )
        if len(payload) > CONVERSATION_AUDIT_BATCH_MAX:
            return _refuse(
                f"Nothing was written. That batch has {len(payload)} rows and the limit is "
                f"{CONVERSATION_AUDIT_BATCH_MAX}. Split it and post it again; it is refused "
                f"whole rather than truncated."
            )

        serializer = ConversationAuditUploadSerializer(data=payload, many=True)
        serializer.is_valid(raise_exception=True)
        rows = serializer.validated_data

        seen: set[str] = set()
        deduped = []
        for row in rows:
            if row["client_uuid"] in seen:
                continue
            seen.add(row["client_uuid"])
            deduped.append(row)

        household = household_of(request)
        inserted = 0
        if deduped:
            params: list = []
            for row in deduped:
                params.extend(
                    [
                        # Minted here: a `managed = False` model captures no
                        # column default, and this is raw SQL anyway.
                        uuid.uuid4(),
                        household.id,
                        row["device_id"],
                        row["local_id"],
                        row["client_uuid"],
                        row["turn_seq"],
                        row["kind"],
                        row["tool_name"],
                        row["args"],
                        row["content"],
                        row["redacted"],
                        row["vehicle_id"],
                        row["recorded_at"],
                    ]
                )
            sql = _INSERT_HEAD + ", ".join([_ROW_PLACEHOLDERS] * len(deduped)) + _INSERT_TAIL
            try:
                # SAVEPOINT for the reason `api/fleet.ObdSampleBatchView` gives.
                with transaction.atomic(), connection.cursor() as cursor:
                    cursor.execute(sql, params)
                    inserted = len(cursor.fetchall())
            except DatabaseError as exc:
                return _refuse(f"Nothing was written. The database refused the batch: {exc}")

        already_present = len(deduped) - inserted
        body = {
            "received": len(rows),
            "inserted": inserted,
            "already_present": already_present,
            "duplicates_in_batch": len(rows) - len(deduped),
            "held": inserted + already_present,
        }
        code = status.HTTP_201_CREATED if inserted else status.HTTP_200_OK
        return Response(body, status=code)


class ConversationAuditCountView(APIView):
    """`GET /api/memory/conversation_audit/count/` -
    `ConversationAuditBackend.countConversationAudit`. This household's rows,
    one integer, no rows downloaded."""

    @extend_schema(
        operation_id="api_memory_conversation_audit_count",
        tags=["memory"],
        responses={200: ConversationAuditCountSerializer},
    )
    def get(self, request):
        return Response({"count": scoped(ConversationAudit, request).count()})


CONVERSATION_AUDIT_PATHS = [
    path(
        "memory/conversation_audit/batch/",
        ConversationAuditBatchView.as_view(),
        name="memory-conversation-audit-batch",
    ),
    path(
        "memory/conversation_audit/count/",
        ConversationAuditCountView.as_view(),
        name="memory-conversation-audit-count",
    ),
]
