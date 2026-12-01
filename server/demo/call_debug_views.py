"""`GET /api/demo/call-debug`: the live debug and audit panel's feed (ticket 522).

A recruiter's visit only, like every demo route: `RecruiterOnly` refuses a member, a token for
anyone else and a signed-out caller, and `allows_recruiter` is what lets the recruiter fence in
(ADR 0068: a view not named is refused). It takes NO conversation id: it reads the caller's own
latest conversation, so there is nothing to point at someone else's. Reads only.

It is a poll, not a stream: Cloud Run runs several workers and instances, so a held-open
connection could land on a process that cannot see the turn. The page polls with the `cursor` it
last got and an unchanged record reads one record head and writes nothing
(`demo.call_debug.build`; the request's own session, visit-token and membership lookups are on
top).
"""

from __future__ import annotations

from drf_spectacular.utils import OpenApiParameter, OpenApiResponse, extend_schema
from rest_framework import serializers
from rest_framework.response import Response
from rest_framework.throttling import SimpleRateThrottle
from rest_framework.views import APIView

from demo import call_debug
from demo.content_views import DEMO_TAGS, DemoRefusalSerializer, RecruiterOnly
from legion.client_ip import ClientIpThrottleMixin

NO_STORE = {"Cache-Control": "private, no-store"}


class DebugIpThrottle(ClientIpThrottleMixin, SimpleRateThrottle):
    scope = "demo_debug_ip"

    def get_cache_key(self, request, view):
        return self.cache_format % {"scope": self.scope, "ident": self.get_ident(request)}


class DebugToolSerializer(serializers.Serializer):
    id = serializers.CharField()
    name = serializers.CharField()
    args = serializers.JSONField(help_text="The arguments the model sent (invented demo data).")
    at = serializers.CharField()
    ok = serializers.BooleanField(allow_null=True)
    outcome = serializers.CharField(allow_null=True, help_text="`ok`, `refused`, `failed`...")
    ms = serializers.IntegerField(allow_null=True)
    result = serializers.CharField(allow_null=True, help_text="The engine's words, trimmed.")
    refused = serializers.BooleanField()
    source = serializers.CharField(help_text="`shop`, `profile` or `household`.")
    source_words = serializers.CharField(help_text="Where this result comes from, in words.")


class DebugRoundSerializer(serializers.Serializer):
    model = serializers.CharField(required=False)
    first_token_ms = serializers.IntegerField(required=False)
    total_ms = serializers.IntegerField(required=False)
    prompt_tokens = serializers.IntegerField(required=False)
    cached_tokens = serializers.IntegerField(required=False)
    output_tokens = serializers.IntegerField(required=False)
    finish_reason = serializers.CharField(required=False)


class DebugStagesSerializer(serializers.Serializer):
    audio_ms = serializers.IntegerField(allow_null=True, help_text="Length of the audio heard.")
    stt_ms = serializers.IntegerField(allow_null=True, help_text="Speech-to-text, whole utterance.")
    model_first_token_ms = serializers.IntegerField(allow_null=True)
    model_total_ms = serializers.IntegerField(allow_null=True)
    first_sentence_ms = serializers.IntegerField(allow_null=True)
    tts_first_audio_ms = serializers.IntegerField(allow_null=True)
    first_sound_ms = serializers.IntegerField(
        allow_null=True, help_text="Engine side: the words reaching the engine to the first sound."
    )
    turn_ms = serializers.IntegerField(allow_null=True)


class DebugBrowserSerializer(serializers.Serializer):
    reply_ms = serializers.IntegerField(allow_null=True)
    first_audio_ms = serializers.IntegerField(allow_null=True)


class DebugTokensSerializer(serializers.Serializer):
    prompt = serializers.IntegerField(allow_null=True)
    cached = serializers.IntegerField(allow_null=True)
    output = serializers.IntegerField(allow_null=True)


class DebugGuardSerializer(serializers.Serializer):
    name = serializers.CharField(help_text="The rule that fired. Never the sentence it blocked.")
    count = serializers.IntegerField()


class DebugFillerSerializer(serializers.Serializer):
    kind = serializers.CharField()
    at_ms = serializers.IntegerField(allow_null=True, help_text="Ms into the turn.")
    line = serializers.CharField(allow_null=True)


class DebugTurnSerializer(serializers.Serializer):
    n = serializers.IntegerField()
    kind = serializers.CharField(help_text="`greeting` or `turn`.")
    status = serializers.CharField()
    status_words = serializers.CharField()
    at = serializers.CharField()
    spoken = serializers.BooleanField()
    heard = serializers.CharField(allow_null=True, help_text="The final transcript.")
    heard_typed = serializers.BooleanField()
    said = serializers.CharField(allow_null=True)
    stages = DebugStagesSerializer()
    browser = DebugBrowserSerializer()
    model = serializers.CharField(allow_null=True)
    rounds = DebugRoundSerializer(many=True)
    tokens = DebugTokensSerializer()
    tools = DebugToolSerializer(many=True)
    guards = DebugGuardSerializer(many=True)
    fillers = DebugFillerSerializer(many=True)
    interrupted = serializers.BooleanField()
    addressed = serializers.CharField(allow_null=True)


class DebugEventSerializer(serializers.Serializer):
    at = serializers.CharField()
    kind = serializers.CharField()
    detail = serializers.CharField()


class DebugInFlightSerializer(serializers.Serializer):
    heard = serializers.CharField(allow_null=True)
    heard_typed = serializers.BooleanField()
    tools = DebugToolSerializer(many=True)
    guards = DebugGuardSerializer(many=True)


class DebugTotalsSerializer(serializers.Serializer):
    turns = serializers.IntegerField()
    tool_calls = serializers.IntegerField()
    refusals = serializers.IntegerField()
    guards_fired = serializers.IntegerField()
    median_first_sound_ms = serializers.IntegerField(allow_null=True)


class CallDebugSerializer(serializers.Serializer):
    state = serializers.CharField(
        help_text="`none`: no conversation on this visit yet. `unchanged`: the record has not "
        "grown since `since`; nothing else is sent. `ok`: the whole parsed log.",
    )
    cursor = serializers.CharField(help_text="Send back as `since` to skip an unchanged log.")
    conversation_id = serializers.CharField(required=False)
    started_at = serializers.CharField(required=False)
    updated_at = serializers.CharField(required=False, allow_null=True)
    open = serializers.BooleanField(required=False, help_text="No end has been recorded yet.")
    route = serializers.CharField(required=False)
    model = serializers.CharField(required=False, allow_null=True)
    end_reason = serializers.CharField(required=False, allow_null=True)
    source_words = serializers.ListField(
        child=serializers.CharField(),
        required=False,
        help_text="Where tool results come from: which are invented and which are Kevin's own.",
    )
    not_measured = serializers.ListField(
        child=serializers.CharField(), required=False, help_text="What this path does not measure."
    )
    totals = DebugTotalsSerializer(required=False)
    turns = DebugTurnSerializer(many=True, required=False)
    events = DebugEventSerializer(many=True, required=False)
    in_flight = DebugInFlightSerializer(required=False, allow_null=True)
    opened_at = serializers.CharField(required=False, allow_null=True)


class CallDebugView(APIView):
    permission_classes = [RecruiterOnly]
    allows_recruiter = True
    throttle_classes = [DebugIpThrottle]

    @extend_schema(
        tags=DEMO_TAGS,
        operation_id="api_demo_call_debug_retrieve",
        summary="The debug and audit log of this visit's latest conversation (reads only)",
        parameters=[
            OpenApiParameter(
                "since",
                str,
                description="The `cursor` the last answer carried; an unchanged log answers "
                "`unchanged` without its body.",
            )
        ],
        responses={
            200: CallDebugSerializer,
            403: OpenApiResponse(DemoRefusalSerializer, description="Not a recruiter's visit."),
        },
    )
    def get(self, request):
        return Response(
            call_debug.build(request.user, request.query_params.get("since")), headers=NO_STORE
        )
