"""`/api/agents/*`: the engine's agent turn (ADR 0095), DARK, and ticket 01's SSE probe.

- `POST /api/agents/turn`: one turn, answered as Server-Sent Events (`agents/runtime/events.py`):
  `turn`, then `sentence`s as they are ready, `working` and `tool` as tools run, and `done`. One
  utterance: a `transcript` (JSON or form) or an `audio` clip (multipart: a 16 kHz 16-bit mono WAV
  of at most 28 s), heard and answered aloud through the engine's speech stage
  (`agents/voice/pipeline.py`, which lists every event and field). `kind` is `user` (the default),
  `say` (`text` spoken as it is) or one of the four prompt kinds the engine speaks first
  (`greeting`, `check_in`, `proactive`, `opener`; `agents/prompt_door.py`: no words of his, never a
  head unit or a recruiter, its own rate, a second night fence). Every refusal before the stream
  costs nothing: no speech-to-text, no model.
  **Refused unless `LEGION_AGENTS_TURN=on`** (`agents/legion/flags.py`): right after
  authentication and the household fence, before anything else, so with the switch off (the
  default) a member gets 404 "switched off" and nothing is read, written or sent to a model.
  Never for a recruiter (`household.recruiter_routes` denies the route; the turn's own route
  refuses again).
  Device token or session, as the member: every tool runs under their `visible()`.
- `POST /api/agents/turn/<id>/cancel`: marks the member's own turn cancelled; the loop checks it
  between rounds and before every tool call (plan section 4.2).
- `POST /api/agents/limb`: a device attaches on the limb contract (ADR 0098,
  `agents/legion/limbs.py`): its manifest is upserted on the row keyed by its device token, and the
  answer names the brain that answers its member's turns. Same switch as the turn: 404 while off,
  nothing stored. A browser session is not a limb (403). A recruiter is denied the route.
- `HEAD /api/agents/warm`: an empty 204, sent by a limb at wake so a cold instance starts while
  he is still speaking (plan 1116 section 4.5). Reads and writes nothing past authentication.
  NOT behind the switch (issue 10, 2026-12-01): the cascade phone sends it at wake today, and the
  switch is unset on prod, so a 404 there would warm nothing. It starts an instance and nothing
  else; a recruiter is still denied by the route list.
- `GET /api/agents/probe/sse`: five events 200 ms apart, each with the server's clock, for
  measuring whether Cloud Run delivers a stream unbuffered (ticket 01). Reads and writes nothing.

The household's key goes from the environment into one header per Gemini request in this process
(ADR 0056); no answer here carries it.
"""

from __future__ import annotations

import io
import logging
import time
import uuid
import wave
from collections.abc import Callable

from django.db import DatabaseError
from django.http import StreamingHttpResponse
from drf_spectacular.types import OpenApiTypes
from drf_spectacular.utils import OpenApiResponse, extend_schema, extend_schema_field
from rest_framework import exceptions, serializers, status
from rest_framework.authentication import SessionAuthentication
from rest_framework.parsers import BaseParser, FormParser, JSONParser, MultiPartParser
from rest_framework.response import Response
from rest_framework.throttling import SimpleRateThrottle
from rest_framework.views import APIView

from agents import prompt_door, turn_locks, turn_options
from agents.legion import flags, kinds, limbs, preempt
from agents.legion.turn import cancel, existing_conversation, open_conversation
from agents.runtime import events as ev
from agents.runtime.model import GeminiClient, shared_keepalive
from agents.voice import allowance, pipeline, stage, streaming
from agents.voice.hedge import HedgedSpeech
from agents.voice.speech import INPUT_RATE, MAX_AUDIO_BYTES, MAX_UTTERANCE_SECONDS, GeminiSpeech
from api.schema import DetailSerializer
from assistant import voice_engine
from headunit_signin import scope as headunit_scope
from headunit_signin import spend as unit_spend
from headunit_signin.authentication import HeadUnitTokenAuthentication
from household.authentication import DeviceTokenAuthentication
from household.models import DeviceToken
from household.permissions import IsHouseholdMember
from ingest.statements import gemini_key
from llm import cap as member_cap

log = logging.getLogger(__name__)

AGENTS_TAGS = ["agents"]
OFF_WORDS = (
    "Nothing was answered: the engine's agent turn is switched off on this server "
    "(LEGION_AGENTS_TURN is not on)."
)
NOT_A_DEVICE = (
    "Nothing was stored. A limb is a device: it attaches with its own device token, not a browser "
    "session."
)
KEY_ABSENT = "Nothing was answered: the engine has no Gemini key (LEGION_GEMINI_KEY is not set)."
FAILED_WORDS = "The engine hit an error answering that, so the turn stopped."
UNIT_NO_SAY = "A head unit cannot have the engine say a line of its own; only `user` turns."
PROBE_EVENTS = 5
PROBE_GAP_S = 0.2


class AgentTurnThrottle(SimpleRateThrottle):
    scope = "agents_turn"

    def get_cache_key(self, request, view):
        user = getattr(request, "user", None)
        if user is None or not user.is_authenticated:
            return None
        return self.cache_format % {"scope": self.scope, "ident": user.pk}


class AgentSayThrottle(AgentTurnThrottle):
    # `kind=say` speaks a client's own line with no model: its own, lower rate (review C4).
    scope = "agents_say"


class AgentPromptThrottle(AgentTurnThrottle):
    # A prompt kind (a greeting, a raise, a check-in, an opener) costs a model call and speech and
    # is never his: its own, lower rate, so a client in a loop cannot talk at him.
    scope = "agents_prompt"
    # Set here, not in `settings.py` (a frozen live path, `deploy/ship_checks.py`): DRF reads the
    # class `rate` before it looks the scope up.
    rate = "12/min"


class _AgentsView(APIView):
    authentication_classes = [DeviceTokenAuthentication, SessionAuthentication]
    permission_classes = [IsHouseholdMember]
    # Every tool's write fence is applied per call (`run_engine_tool`), as on `/mcp`.
    scope_checked_per_call = True


class _SwitchedAgentsView(_AgentsView):
    # A route that answers only while `LEGION_AGENTS_TURN=on`. (A comment, not a docstring: the
    # schema generator would publish a docstring as every subclass's description.)

    def initial(self, request, *args, **kwargs):
        # Authentication and the household fence first (a recruiter gets the fence's own 403, a
        # stranger 401/403, as every route does), then the switch: nothing below runs while off.
        super().initial(request, *args, **kwargs)
        if not flags.turn_enabled():
            raise exceptions.NotFound(OFF_WORDS)


# Voice contract versions this door serves: N and N-1, as the wire doc says, floored at 1 because
# no version 0 was ever published or spoken by a client. Today that is 1 alone.
SERVED_VERSIONS = range(max(1, limbs.CONTRACT_VERSION - 1), limbs.CONTRACT_VERSION + 1)

# A multipart body's most: the clip, its WAV header and a few form fields.
MAX_BODY_BYTES = MAX_AUDIO_BYTES + 64 * 1024


@extend_schema_field(OpenApiTypes.BINARY)
class _AudioField(serializers.FileField):
    """A file field the schema types as binary (the clip's bytes), not as a link."""


class _TurnThrottled(exceptions.APIException):
    """DRF's `Throttled`, with wire v1's `code` in its body. `wait` keeps the `Retry-After` header:
    DRF's exception handler sets it from this attribute."""

    status_code = status.HTTP_429_TOO_MANY_REQUESTS

    def __init__(self, wait=None):
        self.wait = None if wait is None else max(int(wait), 1)
        super().__init__(
            detail={
                "detail": "Nothing was answered: too many turns in a short time.",
                "code": "throttled",
            }
        )


class TurnRequestSerializer(serializers.Serializer):
    transcript = serializers.CharField(
        max_length=4000,
        trim_whitespace=True,
        required=False,
        help_text="What was said, as text. Send this OR `audio`.",
    )
    audio = _AudioField(
        required=False,
        allow_empty_file=False,
        help_text=(
            f"One utterance: a WAV of 16 kHz 16-bit mono PCM, at most {MAX_UTTERANCE_SECONDS} "
            "seconds (multipart). Transcribed and answered aloud. The audio is never stored; the "
            "transcript is kept on the turn row, like every text turn."
        ),
    )
    kind = serializers.ChoiceField(
        choices=list(pipeline.KINDS),
        default="user",
        help_text=(
            "`user` (his words), `say` (`text` spoken as it is), or a prompt kind the engine "
            "speaks first: `greeting`, `check_in`, `proactive`, `opener`, each with its one "
            "payload object (`greeting`, `check_in`, `raise`, `opener`) and no words of his."
        ),
    )
    greeting = serializers.JSONField(
        required=False,
        help_text="`kind=greeting`: `{hellos?, today?, last?}` (`agents/legion/prompt_kinds.py`).",
    )
    check_in = serializers.JSONField(
        required=False,
        help_text="`kind=check_in`: `{moment, topic, says, facts, source?}`.",
    )
    opener = serializers.JSONField(
        required=False,
        help_text="`kind=opener`: `{name, facts?}`; `name` `brief` is read by the engine itself.",
    )
    text = serializers.CharField(
        max_length=pipeline.MAX_SAY_CHARS,
        trim_whitespace=True,
        required=False,
        help_text="With `kind=say`: the line to speak.",
    )
    speak = serializers.BooleanField(
        required=False,
        allow_null=True,
        default=None,
        help_text="With `transcript`: answer aloud too (`audio` events).",
    )
    conversation_id = serializers.UUIDField(required=False, allow_null=True)
    client = serializers.ChoiceField(choices=["phone", "web", "headunit"], default="phone")
    go = serializers.BooleanField(
        required=False,
        allow_null=True,
        default=None,
        help_text=(
            "False: hold the turn until `POST .../go` (`agents/legion/hold.py`). Absent: go "
            "for a `transcript`, hold for an `audio` clip."
        ),
    )
    client_facts = serializers.JSONField(
        required=False, help_text="What the limb says about the turn (`client_facts.py`)."
    )
    turn_id = serializers.UUIDField(
        required=False,
        help_text="The client's own id for this turn: a re-post of it answers 409 `duplicate`.",
    )
    contract_version = serializers.IntegerField(
        required=False,
        help_text=(
            "The voice contract the client speaks (wire v1: 1). Another version is refused with "
            "`contract_unsupported`."
        ),
    )

    def get_fields(self):
        # `raise` is a Python keyword, so the field cannot be a class attribute.
        fields = super().get_fields()
        fields["raise"] = serializers.JSONField(
            required=False,
            help_text=(
                "`kind=proactive`: `{rule_id, category, reason, facts, read_through?, "
                "exempt_from_quiet_hours?}`; blank `facts` is refused 400 `no_facts`."
            ),
        )
        return fields


def _refuse(detail: str, code: str, http: int) -> Response:
    return Response({"detail": f"Nothing was answered. {detail}", "code": code}, status=http)


def _shape_refusal(data) -> Response | None:
    """One utterance per turn, of a kind that is built."""
    kind, has_audio = data["kind"], data.get("audio") is not None
    if kind not in pipeline.BUILT_KINDS:
        return _refuse(
            f"The `{kind}` turn kind is not built on the engine.",
            "kind_not_built",
            status.HTTP_400_BAD_REQUEST,
        )
    if kind in kinds.PROMPT_KINDS:
        return None  # its own shape: `prompt_door.refusal`
    if kind == "say":
        if not data.get("text") or has_audio or data.get("transcript"):
            return _refuse(
                "A `say` turn carries `text` only.", "bad_request", status.HTTP_400_BAD_REQUEST
            )
        return None
    if has_audio == bool(data.get("transcript")):
        return _refuse(
            "Send one utterance as `audio` or one `transcript`.",
            "bad_request",
            status.HTTP_400_BAD_REQUEST,
        )
    return None


def _pcm_of(upload) -> tuple[bytes | None, Response | None]:
    """The clip's samples, or the refusal: 16 kHz, 16-bit, mono, uncompressed WAV, at most
    `MAX_UTTERANCE_SECONDS`, judged on its frames (the web door judges raw PCM on its bytes)."""
    if upload.size > MAX_AUDIO_BYTES + 4096:
        return None, _too_long()
    try:
        with wave.open(io.BytesIO(upload.read(MAX_AUDIO_BYTES + 4097)), "rb") as clip:
            shape = (clip.getnchannels(), clip.getsampwidth(), clip.getframerate())
            frames = clip.getnframes()
            if clip.getcomptype() != "NONE" or shape != (1, 2, INPUT_RATE):
                return None, _bad_audio()
            if frames > MAX_UTTERANCE_SECONDS * INPUT_RATE:
                return None, _too_long()
            pcm = clip.readframes(frames)
    except (wave.Error, EOFError):
        return None, _bad_audio()
    return pcm[: len(pcm) - len(pcm) % 2], None


def _too_long() -> Response:
    return _refuse(
        f"An utterance may last at most {MAX_UTTERANCE_SECONDS} seconds.",
        "too_long",
        status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
    )


def _bad_audio() -> Response:
    return _refuse(
        "`audio` must be a WAV of 16 kHz 16-bit mono PCM.",
        "bad_audio",
        status.HTTP_400_BAD_REQUEST,
    )


def _voice_model(earlier_turn: bool = False):
    """The model client of one voice turn (or draft, or the rest of a relayed turn). Both flags
    off, it is the bare `GeminiClient(key=gemini_key)` of before. `LEGION_AGENTS_KEEPALIVE` gives it
    the reused connection; `LEGION_AGENTS_PROMPT_CACHE` wraps it in the web assistant's
    `CachingModel`, whose cache is keyed by model, system and tool declarations, so it falls back
    inline on its own. `earlier_turn` is the web door's rule (`cascade.py`, `allow_create`): on a
    conversation's first turn the cache is read but never made, so a lone turn pays no create."""
    client = (
        GeminiClient(key=gemini_key, transport=shared_keepalive())
        if flags.keepalive_enabled()
        else GeminiClient(key=gemini_key)
    )
    if not flags.prompt_cache_enabled():
        return client
    from assistant.prompt_cache import CachingModel

    model = CachingModel(client)
    model.allow_create = earlier_turn
    return model


def _voice_model_for(request, data):
    """`_voice_model` as the door's zero-argument factory. Whether the conversation already has a
    turn is read here, on the request's thread (a draft calls the factory from its own), and only
    when the cache is on: flag off, the door makes no extra query."""

    def exists() -> bool:
        found = existing_conversation(request, data.get("conversation_id"), data["client"])
        return found is not None and found.turns.exists()

    earlier = _earlier_turn(exists)
    return lambda: _voice_model(earlier)


def _earlier_turn(exists: Callable[[], bool]) -> bool:
    """`exists()` when the cache is on, else False with no query. The cache is a speed-up, so a
    database fault here reads as a first turn (no create) and never costs the turn."""
    if not flags.prompt_cache_enabled():
        return False
    try:
        return exists()
    except DatabaseError as exc:
        log.warning(
            "agents: earlier-turn check failed (%s), read as a first turn", type(exc).__name__
        )
        return False


def _speech_client():
    speech = GeminiSpeech(gemini_key, stt_model=voice_engine.text_model())
    return HedgedSpeech(speech) if flags.stt_hedge_enabled() else speech


def _stream(request, data, utterance, arrived_at=None):
    unit = request.auth if headunit_scope.is_headunit(request) else None
    before = unit_spend.member_spent(request.user) if unit is not None else 0
    # Speech-to-text needs it for any clip, spoken answer or not (`speak: false`).
    speech = _speech_client() if utterance.spoken or utterance.audio is not None else None
    turn = pipeline.voice_turn(
        request,
        utterance,
        _voice_model_for(request, data),
        speech,
        conversation_for=lambda: open_conversation(
            request, data.get("conversation_id"), data["client"]
        ),
        voice=voice_engine.voice_for(request.user),
        arrived_at=arrived_at,
    )
    try:
        for event in turn:
            yield event.sse()
    except Exception:  # noqa: BLE001 - the stream must end in words, always
        log.warning("agents: turn failed", exc_info=True)
        yield ev.error(FAILED_WORDS).sse()
    finally:
        # A hang-up closes this stream: the turn's speech stops and is metered now, on this
        # request, not whenever the generator is collected (review C3).
        turn.close()
        if unit is not None:
            unit_spend.charge(unit, unit_spend.member_spent(request.user) - before)


def _sse(body) -> StreamingHttpResponse:
    response = StreamingHttpResponse(body, content_type="text/event-stream")
    response["Cache-Control"] = "no-cache, no-store"
    response["X-Accel-Buffering"] = "no"
    return response


class AgentTurnView(_SwitchedAgentsView):
    # T3b: the head unit's own token too (`headunit_signin.scope`); its turn reaches only the
    # unit's tools (`agents.legion.gateway`) and its own conversations (`agents.legion.turn`).
    authentication_classes = [
        HeadUnitTokenAuthentication,
        DeviceTokenAuthentication,
        SessionAuthentication,
    ]
    throttle_classes = [AgentTurnThrottle]
    parser_classes = [JSONParser, MultiPartParser, FormParser]

    def throttled(self, request, wait):
        raise _TurnThrottled(wait)

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_turn_create",
        summary="One agent turn, answered as Server-Sent Events (dark: off unless switched on)",
        request={
            "application/json": TurnRequestSerializer,
            "multipart/form-data": TurnRequestSerializer,
            "application/x-www-form-urlencoded": TurnRequestSerializer,
        },
        responses={
            200: OpenApiResponse(
                description=(
                    "text/event-stream: turn, heard, crisis, working, filler, tool, sentence, "
                    "audio, speech_failed, speech_stopped, done, error "
                    "(`agents/voice/pipeline.py`)"
                )
            ),
            400: DetailSerializer,
            404: OpenApiResponse(DetailSerializer, description="The agent turn is switched off."),
            413: OpenApiResponse(DetailSerializer, description="The utterance is too long."),
            429: OpenApiResponse(DetailSerializer, description="The member's daily cap is spent."),
            503: OpenApiResponse(DetailSerializer, description="No Gemini key on this engine."),
        },
    )
    def post(self, request):
        # `done.timing` counts from here (wire v1: offsets from the request).
        arrived = time.monotonic()
        try:
            length = int(request.META.get("CONTENT_LENGTH") or 0)
        except ValueError:
            length = 0
        if length > MAX_BODY_BYTES:
            return _too_long()
        body = TurnRequestSerializer(data=request.data)
        if not body.is_valid():
            return _refuse(
                f"The request did not fit: {body.errors}",
                "bad_request",
                status.HTTP_400_BAD_REQUEST,
            )
        data = body.validated_data
        version = data.get("contract_version")
        if version is not None and version not in SERVED_VERSIONS:
            return _refuse(
                f"This engine serves voice contract {limbs.CONTRACT_VERSION}; this client speaks "
                f"{version}. Update the app.",
                limbs.CODE_UNSUPPORTED,
                status.HTTP_409_CONFLICT,
            )
        refusal = _shape_refusal(data)
        if refusal is not None:
            return refusal
        prompt = None
        if data["kind"] in kinds.PROMPT_KINDS:
            prompt, refusal = prompt_door.refusal(request, data)
            if refusal is not None:
                return refusal
        options, refusal = turn_options.read(
            {
                "go": data.get("go"),
                "speak": data.get("speak"),
                "client_facts": data.get("client_facts"),
                "turn_id": data.get("turn_id"),
            },
            default_go=data.get("audio") is None,
        )
        if refusal is None:
            refusal = turn_options.headunit_refusal(request, options)
        if refusal is None:
            refusal = turn_options.brain_refusal(request, options)
        if refusal is None:
            refusal = turn_options.duplicate_refusal(request, options)
        if refusal is not None:
            return refusal
        if not gemini_key():
            return Response(
                {"detail": KEY_ABSENT, "code": "no_key"},
                status=status.HTTP_503_SERVICE_UNAVAILABLE,
            )
        unit = request.auth if headunit_scope.is_headunit(request) else None
        if unit is not None:
            # T3b review B6: a head unit never has the engine say a line of its choosing, and
            # spends its own daily cap inside the member's.
            if data["kind"] == "say":
                return _refuse(UNIT_NO_SAY, "headunit_say", status.HTTP_403_FORBIDDEN)
            if unit_spend.over_cap(unit):
                return _refuse(
                    unit_spend.USED_UP, "headunit_cap", status.HTTP_429_TOO_MANY_REQUESTS
                )
        if data["kind"] == "say" and not AgentSayThrottle().allow_request(request, self):
            return _refuse(
                "Too many spoken lines in a short time.",
                "throttled",
                status.HTTP_429_TOO_MANY_REQUESTS,
            )
        if prompt is not None:
            if not AgentPromptThrottle().allow_request(request, self):
                return _refuse(
                    "Too many unprompted lines in a short time.",
                    "throttled",
                    status.HTTP_429_TOO_MANY_REQUESTS,
                )
            refusal = prompt_door.quiet_refusal(
                request, data["kind"], prompt, options["client_facts"] or {}
            )
            if refusal is not None:
                return refusal
        if allowance.over_cap(request.user):
            # Before any paid speech-to-text (the route's own cap check runs after it).
            return _refuse(member_cap.USED_UP, "member_cap", status.HTTP_429_TOO_MANY_REQUESTS)
        pcm = None
        if data.get("audio") is not None:
            pcm, refusal = _pcm_of(data["audio"])
            if refusal is not None:
                return refusal
        utterance = pipeline.Utterance(
            kind=data["kind"],
            audio=pcm,
            transcript=data.get("transcript"),
            text=data.get("text"),
            speak=options["speak"],
            go=options["go"],
            client_facts=options["client_facts"],
            turn_id=options["turn_id"],
            prompt=prompt,
        )
        # One turn at a time in a conversation (`agents/turn_locks.py`), held while it streams.
        held = turn_locks.hold_conversation(data.get("conversation_id"), request)
        if held is None:
            return _refuse(
                "Another turn of this conversation is still answering.",
                "conversation_busy",
                status.HTTP_409_CONFLICT,
            )
        response = _sse(_stream(request, data, utterance, arrived))
        response._resource_closers.append(held.release)
        return response


STREAM_OFF_WORDS = (
    "Nothing was answered: streamed speech-to-text is switched off on this server "
    "(LEGION_AGENTS_STREAM_STT is not on)."
)


class _UnreadBody(BaseParser):
    # Accepts any body and reads none of it: the stream door reads its own frames.
    media_type = "*/*"

    def parse(self, stream, media_type=None, parser_context=None):
        return {}


class AgentTurnStreamView(_SwitchedAgentsView):
    # One utterance as one long request (`agents/voice/streaming.py`): the body is framed audio,
    # sent while he speaks; the answer streams back as Server-Sent Events after the end frame.
    throttle_classes = [AgentTurnThrottle]
    # The body is read raw, frame by frame (`streaming.FrameReader`); DRF never parses it.
    parser_classes = [_UnreadBody]

    def throttled(self, request, wait):
        raise _TurnThrottled(wait)

    def initial(self, request, *args, **kwargs):
        super().initial(request, *args, **kwargs)
        if flags.stream_stt_mode() == "off":
            raise exceptions.NotFound(STREAM_OFF_WORDS)

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_turn_stream_create",
        summary=(
            "One spoken turn streamed in while it is spoken, answered as Server-Sent Events "
            "(dark: off unless both switches are on)"
        ),
        description=(
            "The body is frames, `<type: 1 byte><length: 4 bytes big-endian><payload>`: `M` "
            "metadata JSON first (conversation_id, client, contract_version, probe), then `A` "
            "audio (16 kHz 16-bit mono PCM) as it is spoken, then `E` the client's end of turn, "
            'JSON {"bytes": audio total}. The events are those of `POST /api/agents/turn`. With '
            '`probe: true` (and `T` frames, JSON {"client_ms"}) the answer is JSON listing when '
            "each audio frame arrived: no model, no cost. The audio is never stored; the "
            "transcript is kept on the turn row."
        ),
        request={"application/octet-stream": OpenApiTypes.BINARY},
        responses={
            200: OpenApiResponse(description="text/event-stream, or the probe's JSON."),
            400: DetailSerializer,
            404: OpenApiResponse(DetailSerializer, description="A switch is off."),
            408: DetailSerializer,
            409: DetailSerializer,
            413: DetailSerializer,
            429: DetailSerializer,
            503: DetailSerializer,
        },
    )
    def post(self, request):
        arrived = time.monotonic()
        try:
            length = int(request.META.get("CONTENT_LENGTH") or "")
        except ValueError:
            length = None
        reader = streaming.FrameReader(
            request.META.get("wsgi.input"), length, sock=request.META.get("gunicorn.socket")
        )
        # One open stream per member, taken before a byte is read (review 1120, finding 4).
        held = turn_locks.hold_stream(request.user)
        if held is None:
            response = _refuse(streaming.STREAM_BUSY, "stream_busy", status.HTTP_409_CONFLICT)
            response._resource_closers.append(reader.abandon)
            return response
        self._conversation_held = None
        try:
            response = self._take(request, reader, arrived)
        except BaseException:
            held.release()
            if self._conversation_held is not None:
                self._conversation_held.release()
            raise
        finally:
            # The body is read: the socket's own timeout again before anything is written.
            reader.release()
        locks = [held] + ([self._conversation_held] if self._conversation_held else [])
        if not isinstance(response, StreamingHttpResponse) and not reader.done:
            # Refused before the end frame (or the read was cut off: a stall, the wall): the rest
            # of the body is not wanted. Once the refusal is written, the connection's read side
            # is shut, so the server does not hold a worker draining an upload that may still
            # run for seconds.
            response._resource_closers.append(reader.abandon)
        if isinstance(response, StreamingHttpResponse):
            # The answer's stream holds the locks until it closes, however it ends.
            for lock in locks:
                response._resource_closers.append(lock.release)
        else:
            for lock in locks:
                lock.release()
        return response

    def _take(self, request, reader, arrived):
        try:
            first = reader.next()
            if first is None or first[0] != b"M":
                return _refuse("The first frame must be the metadata.", "bad_request", 400)
            meta = streaming.json_payload(first[1])
        except streaming.FrameError as exc:
            return _refuse(exc.detail, exc.code, _FRAME_STATUS.get(exc.code, 400))
        if flags.stream_stt_mode() == "probe" and meta.get("probe") is not True:
            # Probe mode: a real turn is refused as switched off, before the allowance, the key or
            # any session, so the phone's turns go the batch way as with the switch off. The rest of
            # the body is read first and dropped: the phone reads an answer only once its upload
            # has ended, and shutting the read side mid-upload can reset the connection before
            # then, so the phone never sees this 404 and streams again on every turn.
            try:
                while not reader.ended and reader.next() is not None:
                    pass
            except streaming.FrameError:
                pass  # Cut off: the read side is shut once this is sent (`reader.done` is false).
            return Response(
                {"detail": STREAM_OFF_WORDS, "code": "stream_off"},
                status=status.HTTP_404_NOT_FOUND,
            )
        version = meta.get("contract_version")
        if version is not None and version not in SERVED_VERSIONS:
            return _refuse(
                f"This engine serves voice contract {limbs.CONTRACT_VERSION}; this client speaks "
                f"{version}. Update the app.",
                limbs.CODE_UNSUPPORTED,
                status.HTTP_409_CONFLICT,
            )
        if allowance.over_cap(request.user):
            # Before the probe or any session reads on (review 1120, finding 2).
            return _refuse(member_cap.USED_UP, "member_cap", status.HTTP_429_TOO_MANY_REQUESTS)
        if meta.get("probe") is True:
            try:
                return Response(
                    streaming.probe(reader, arrived_at=arrived, max_audio_bytes=MAX_AUDIO_BYTES)
                )
            except streaming.FrameError as exc:
                return _refuse(exc.detail, exc.code, _FRAME_STATUS.get(exc.code, 400))
        data, refusal = _stream_meta(meta)
        if refusal is not None:
            return refusal
        # The engine hears these words itself: an absent `go` holds (review 1121, H3).
        options, refusal = turn_options.read(meta, default_go=False)
        if refusal is None:
            refusal = turn_options.headunit_refusal(request, options)
        if refusal is None:
            refusal = turn_options.brain_refusal(request, options)
        if refusal is None:
            refusal = turn_options.duplicate_refusal(request, options)
        if refusal is not None:
            return refusal
        key = gemini_key()
        if not key:
            return Response(
                {"detail": KEY_ABSENT, "code": "no_key"},
                status=status.HTTP_503_SERVICE_UNAVAILABLE,
            )
        # Draft-start (dark, `preempt.py`): the model's first round on the running guess.
        drafter = preempt.drafter_for(request, data, options, _voice_model_for(request, data))
        try:
            streamed = streaming.take_utterance(
                reader,
                key=key,
                max_audio_bytes=MAX_AUDIO_BYTES,
                arrived_at=arrived,
                on_interim=drafter.heard if drafter is not None else None,
            )
        except streaming.FrameError as exc:
            if drafter is not None:
                drafter.close()
            prompt, output = getattr(exc, "spent", (0, 0))
            if prompt or output:
                stage.meter_speech(
                    request,
                    {"stt_stream_prompt_tokens": prompt, "stt_stream_output_tokens": output},
                    pipeline.FEATURE,
                )
            return _refuse(exc.detail, exc.code, _FRAME_STATUS.get(exc.code, 400))
        # One turn at a time in a conversation, on this route too (review 1121, H6); held, with
        # the member's stream lock, until the answer's response closes.
        conversation_held = turn_locks.hold_conversation(data.get("conversation_id"), request)
        if conversation_held is None:
            if drafter is not None:
                drafter.close()
            return _refuse(streaming.STREAM_BUSY, "stream_busy", status.HTTP_409_CONFLICT)
        self._conversation_held = conversation_held
        utterance = pipeline.Utterance(
            kind="user",
            audio=streamed.pcm,
            streamed=streamed,
            drafter=drafter,
            speak=options["speak"],
            go=options["go"],
            client_facts=options["client_facts"],
            turn_id=options["turn_id"],
        )
        return _sse(_stream(request, data, utterance, arrived))


_FRAME_STATUS = {
    "too_long": status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
    "stalled": status.HTTP_408_REQUEST_TIMEOUT,
}


def _stream_meta(meta: dict) -> tuple[dict, Response | None]:
    """The metadata frame's fields, checked as the form door checks them."""
    client = meta.get("client", "phone")
    if client not in ("phone", "web", "headunit"):
        return {}, _refuse("`client` is phone, web or headunit.", "bad_request", 400)
    conversation = meta.get("conversation_id")
    if conversation is not None:
        try:
            conversation = uuid.UUID(str(conversation))
        except ValueError:
            return {}, _refuse("`conversation_id` is not an id.", "bad_request", 400)
    return {"client": client, "conversation_id": conversation}, None


class AgentCancelView(_SwitchedAgentsView):
    authentication_classes = AgentTurnView.authentication_classes

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_turn_cancel",
        summary="Cancel the member's own running turn",
        request=None,
        responses={200: DetailSerializer, 404: DetailSerializer},
    )
    def post(self, request, turn_id):
        if not cancel(request, turn_id):
            return Response(
                {"detail": "No turn of yours with that id; nothing was cancelled."},
                status=status.HTTP_404_NOT_FOUND,
            )
        return Response({"detail": "Cancelled: no further round or tool call will start."})


def _body_refusal(request) -> Response | None:
    """The body's size, from its declared length, before anything parses it. Django does not bound
    a body DRF's parser reads from the stream, so this is the cap."""
    try:
        length = int(request.META.get("CONTENT_LENGTH") or "")
    except ValueError:
        return Response(
            {
                "detail": "Nothing was stored. Send the manifest with its Content-Length.",
                "code": limbs.CODE_LENGTH_REQUIRED,
            },
            status=status.HTTP_411_LENGTH_REQUIRED,
        )
    if length > limbs.MAX_MANIFEST_BYTES:
        return Response(
            {
                "detail": (
                    f"Nothing was stored. The manifest is {length} bytes; the limit is "
                    f"{limbs.MAX_MANIFEST_BYTES}."
                ),
                "code": limbs.CODE_TOO_LARGE,
            },
            status=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
        )
    return None


def _contract_version(data) -> int | None:
    try:
        return serializers.IntegerField().run_validation(data.get("contract_version"))
    except (AttributeError, serializers.ValidationError):
        return None  # missing or not a number: the manifest's own validation says so


class AgentBrainView(_AgentsView):
    # The member's own engine-brain switch (ticket 04, debt (g)): which brain answers his turns,
    # stored per member, so every device he uses reads one answer. NOT switched off with the turn
    # route, so he can set it before the engine answers turns; the answer says whether it does.
    # A head unit reads it (`headunit_signin.scope.ROUTES`, GET only) and never changes it: whoever
    # holds the unit may not be him. A plain write, so a read-scoped token is refused at the fence.
    authentication_classes = [
        HeadUnitTokenAuthentication,
        DeviceTokenAuthentication,
        SessionAuthentication,
    ]
    scope_checked_per_call = False

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_brain_read",
        summary="Which brain answers this member's turns, and why",
        responses={200: limbs.BrainSettingSerializer},
    )
    def get(self, request):
        return Response(limbs.setting(request))

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_brain_choose",
        summary="The member's own choice: answer on the phone or on the engine",
        request=limbs.BrainChoiceSerializer,
        responses={
            200: limbs.BrainSettingSerializer,
            400: OpenApiResponse(DetailSerializer, description="Not phone or engine."),
        },
    )
    def put(self, request):
        body = limbs.BrainChoiceSerializer(data=request.data)
        if not body.is_valid():
            return Response(
                {
                    "detail": "Nothing was changed. Choose `phone` or `engine`.",
                    "code": limbs.CODE_NOT_A_CHOICE,
                },
                status=status.HTTP_400_BAD_REQUEST,
            )
        return Response(limbs.choose(request, body.validated_data["brain"]))


class AgentLimbView(_SwitchedAgentsView):
    # The manifest upload is one plain write: a read-scoped token is refused at the household
    # fence like any REST write (the base opts out only because the turn checks per tool call).
    scope_checked_per_call = False

    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_limb_attach",
        summary="Attach this device as a limb: upload its manifest, learn which brain answers",
        request=limbs.LimbManifestSerializer,
        responses={
            200: limbs.LimbAnswerSerializer,
            400: limbs.LimbRefusalSerializer,
            403: limbs.LimbRefusalSerializer,
            404: OpenApiResponse(DetailSerializer, description="The agent turn is switched off."),
            409: OpenApiResponse(
                limbs.LimbRefusalSerializer,
                description="A contract version this engine does not serve.",
            ),
            411: OpenApiResponse(limbs.LimbRefusalSerializer, description="No Content-Length."),
            413: OpenApiResponse(
                limbs.LimbRefusalSerializer, description="A body over the manifest cap."
            ),
        },
    )
    def post(self, request):
        if not isinstance(request.auth, DeviceToken):
            return Response(
                {"detail": NOT_A_DEVICE, "code": limbs.CODE_NOT_A_DEVICE},
                status=status.HTTP_403_FORBIDDEN,
            )
        refusal = _body_refusal(request)
        if refusal is not None:
            return refusal
        try:
            data = request.data
        except RecursionError:  # JSON nested past Python's limit: the parser does not catch it
            return Response(
                {
                    "detail": "Nothing was stored. The manifest is nested too deep to read.",
                    "code": limbs.CODE_INVALID,
                },
                status=status.HTTP_400_BAD_REQUEST,
            )
        # The version is read first: another version's manifest may have another shape, and the
        # client needs "update the app", not a list of field errors.
        version = _contract_version(data)
        if version is not None and version not in SERVED_VERSIONS:
            return Response(
                {
                    "detail": (
                        f"Nothing was stored. This engine serves limb contract "
                        f"{limbs.CONTRACT_VERSION}; this app speaks {version}. Update the app."
                    ),
                    "code": limbs.CODE_UNSUPPORTED,
                    "contract_version": limbs.CONTRACT_VERSION,
                },
                status=status.HTTP_409_CONFLICT,
            )
        body = limbs.LimbManifestSerializer(data=data)
        if not body.is_valid():
            return Response(
                {
                    "detail": f"Nothing was stored. The manifest did not fit: {body.errors}",
                    "code": limbs.CODE_INVALID,
                },
                status=status.HTTP_400_BAD_REQUEST,
            )
        return Response(limbs.attach(request, body.validated_data))


class AgentWarmView(_AgentsView):
    # Not `_SwitchedAgentsView`: see the module docstring. HEAD only, and drf-spectacular
    # leaves HEAD out of `openapi.yaml`; the route is described in this module's docstring.
    def head(self, request):
        return Response(status=status.HTTP_204_NO_CONTENT)


def _probe():
    start = time.monotonic()
    for i in range(PROBE_EVENTS):
        if i:
            time.sleep(PROBE_GAP_S)
        yield ev.Event("probe", {"i": i, "server_ms": int((time.monotonic() - start) * 1000)}).sse()


class AgentProbeSseView(_AgentsView):
    @extend_schema(
        tags=AGENTS_TAGS,
        operation_id="api_agents_probe_sse",
        summary="Five events 200 ms apart, to measure streaming through Cloud Run",
        responses={200: OpenApiResponse(description="text/event-stream: probe x5")},
    )
    def get(self, request):
        return _sse(_probe())
