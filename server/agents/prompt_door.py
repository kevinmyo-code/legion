"""The agents door's side of the four prompt kinds (`agents/legion/kinds.py`): who may post one,
what shape it is, how often, and whether it is the night.

Kept out of `views.py` (it is long already). Every refusal here is made before any model, speech
or key is touched, and says in words that nothing was said.

- **Who:** never a head unit (403 `headunit_prompt`: the unit's engine speech is its own door) and
  never a recruiter's visit (403 `recruiter_prompt`: the demo has its own opening).
- **Shape:** one payload object under the kind's own field, and nothing of his: a `transcript`,
  `audio` or `text` on a prompt kind is 400 `bad_request`, so his words can never ride a turn that
  skips the crisis check. Blank facts are 400 `no_facts` (`prompt_kinds.validate`).
- **Rate:** `AgentPromptThrottle`, its own scope beside `AgentSayThrottle`.
- **Night:** a second fence behind the phone's own gate (409 `quiet_hours`), read from the shared
  `contracts/voice/v1/quiet_hours.json`.
"""

from __future__ import annotations

from django.utils import timezone
from rest_framework import status
from rest_framework.response import Response

from agents.legion import prompt_kinds
from agents.legion.turn import local_now
from headunit_signin import scope as headunit_scope
from household.models import is_recruiter
from household.tenancy import household_of
from household.timezones import zone_named

UNIT_NO_PROMPT = (
    "A head unit cannot have the engine speak first; only `user` turns. Nothing was said."
)
RECRUITER_NO_PROMPT = (
    "The demo visit has its own opening; the engine does not speak first here. Nothing was said."
)
QUIET_WORDS = (
    "It is the night here, and this line is not one that speaks at night. Nothing was said."
)


def _refuse(detail: str, code: str, http: int) -> Response:
    return Response({"detail": detail, "code": code}, status=http)


def shape_refusal(data) -> Response | None:
    """A prompt kind carries its one payload and none of his words."""
    kind = data["kind"]
    field = prompt_kinds.PAYLOAD_FIELD[kind]
    if data.get("audio") is not None or data.get("transcript") or data.get("text"):
        return _refuse(
            f"A `{kind}` turn carries a `{field}` object and no `audio`, `transcript` or `text`: "
            "the engine speaks first and has no words of his to check. Nothing was said.",
            "bad_request",
            status.HTTP_400_BAD_REQUEST,
        )
    others = [f for f in prompt_kinds.PAYLOAD_FIELD.values() if f != field and data.get(f)]
    if others:
        return _refuse(
            f"A `{kind}` turn carries only its `{field}` object, not {others}. Nothing was said.",
            "bad_request",
            status.HTTP_400_BAD_REQUEST,
        )
    return None


def refusal(request, data) -> tuple[dict | None, Response | None]:
    """`(payload, refusal)` for a prompt-kind request: who may post it, then its shape."""
    kind = data["kind"]
    if headunit_scope.is_headunit(request):
        return None, _refuse(UNIT_NO_PROMPT, "headunit_prompt", status.HTTP_403_FORBIDDEN)
    if is_recruiter(request.user):
        return None, _refuse(RECRUITER_NO_PROMPT, "recruiter_prompt", status.HTTP_403_FORBIDDEN)
    shaped = shape_refusal(data)
    if shaped is not None:
        return None, shaped
    payload, words, code = prompt_kinds.validate(kind, data.get(prompt_kinds.PAYLOAD_FIELD[kind]))
    if words is not None:
        return None, _refuse(f"Nothing was said. {words}", code, status.HTTP_400_BAD_REQUEST)
    return payload, None


def quiet_refusal(
    request, kind: str, payload: dict | None, facts: dict, now=None
) -> Response | None:
    """The night fence (module docstring). With neither the device's own offset nor a household
    zone the engine cannot tell what hour it is for him and does not fence: the phone's gate
    stands, and a guessed hour would block a safety line or let a nag through."""
    offset = facts.get("utc_offset_minutes")
    if offset is None and zone_named(getattr(household_of(request), "timezone", None)) is None:
        return None
    local = local_now(request, now or timezone.now(), offset)[0]
    if prompt_kinds.is_quiet(kind, payload, local.hour):
        return _refuse(QUIET_WORDS, "quiet_hours", status.HTTP_409_CONFLICT)
    return None
