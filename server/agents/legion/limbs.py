"""The limb contract (ADR 0098; engine-brain ticket 04, slice E1): what a device declares when it
attaches, and which brain answers its member's turns.

**Contract version N only.** `CONTRACT_VERSION` is the one version this engine serves. The ADR
asks for N and N-1; no N-1 client exists yet (the head unit brings one, ticket 14), so a manifest
naming any other version is refused in words and nothing is stored (plan 1119, "Deviation from the
ticket").

**The manifest** (one upload per conversation open, upserted by device):
- `kind`: phone or headunit; `app_version`: the client's own version string.
- `tools`: what the limb runs for the agents. Each has a `name`, a `description`, a JSON-schema
  `parameters` object, and the four flags the guards key on: `writes`, `read_through` (its result
  is outside text, ADR 0090), `actuates` (acts in the physical world) and `confirm` (`engine`: the
  engine's own confirm-before-write applies; `limb`: the limb runs its own confirm gate, as the
  phone's clear-codes yes rule does). `needs` names what the call needs on the device.
- `streams`: the data streams the limb can send (unused until ticket 11).
The relay (E2, `agents/legion/relay.py`) offers a turn the tools of the limb that made it.

**Which brain** (plan 1119 section 4, flag precedence), first that is set wins:
1. `LEGION_AGENTS_BRAIN_FORCE` (phone or engine): every member, whatever he chose. Read here, but no
   ship can carry it today (not in `OPTIONAL_PLAIN_ENV_VARS`): it is not a usable rollback in prod.
2. `MemberBrain.override`: the server's per-member override, set by an operator, never by a
   client route.
3. `MemberBrain.asked`: the member's own Settings choice, stored on the engine
   (`PUT /api/agents/brain`), so every device he uses reads the same one (ticket 04, debt (g),
   closed 2026-11-30).
4. `LEGION_AGENTS_BRAIN_DEFAULT`, else `phone`. So with neither environment switch set, the
   engine brain is off for every member until he turns it on.
An unset or unknown value at any step falls through to the next. All four are per member, never
per device: the same answer for every device a member attaches.

`brain_asked` in an upload is still accepted (an older phone sends it) and is NOT read: the
member's stored choice is the one source. `Limb.brain_choice` is not read either; migration 0004
moved any value it held into `MemberBrain.override`.

Device identity is the authenticated device token, never a body field: a household can only ever
upsert the row keyed by its own token.
"""

from __future__ import annotations

import json
import os

from django.utils import timezone
from rest_framework import serializers

from agents.legion import kinds
from agents.models import BRAINS, LIMB_KINDS, Limb, MemberBrain
from household.tenancy import household_of

CONTRACT_VERSION = 1
BRAIN_DEFAULT_ENV = "LEGION_AGENTS_BRAIN_DEFAULT"
BRAIN_FORCE_ENV = "LEGION_AGENTS_BRAIN_FORCE"
FALLBACK_BRAIN = "phone"

MAX_TOOLS = 128
MAX_STREAMS = 32
# The whole manifest as stored, so one device cannot park megabytes in a member's row. Sized from
# the phone's whole Live tool surface, ~74 KB of declarations (`LiveSetupPayloadSizeTest`, 11-19),
# with room to grow: a relayed subset is smaller.
MAX_MANIFEST_BYTES = 256 * 1024
# The phone's longest declaration is ~2,300 chars (`manage_checklist`, same test).
MAX_DESCRIPTION_CHARS = 4000
# A tool's `parameters` object, counting itself as 1. Function declarations are shallow; this
# also keeps the walk below far from Python's recursion limit.
MAX_PARAMETER_DEPTH = 16
NAME_PATTERN = r"^[a-z][a-z0-9_]{0,63}$"
NEEDS = ("screen", "unlock", "parked")
# A relayed call's time on the device (E2). The default is the client contract's 20 s tool hold
# (`docs/contracts/voice-client-v1.md`); a person reading a confirm screen needs the long end.
DEFAULT_DEADLINE_MS = 20_000
MIN_DEADLINE_MS = 500
MAX_DEADLINE_MS = 120_000
CONFIRMS = ("engine", "limb")
BRAIN_REASONS = ("forced", "override", "asked", "default")
DROP_REASONS = ("engine_tool", "mail_like", "unknown_class", "outside_name_plain_class")
# The `code` beside every refusal's `detail`, so a client can branch without parsing words.
CODE_INVALID = "manifest_invalid"
CODE_UNSUPPORTED = "contract_unsupported"
CODE_NOT_A_DEVICE = "not_a_device"
CODE_TOO_LARGE = "manifest_too_large"
CODE_LENGTH_REQUIRED = "length_required"


def storable_problem(value, max_depth: int) -> str | None:
    """What makes `value` unstorable, or None. Walked with a stack, not recursion, so a deep value
    is measured rather than crashing the walk.

    - U+0000 in any key or string: Postgres jsonb cannot store it, so it is refused here in words
      rather than surfacing as a database error after validation.
    - Containers nested deeper than `max_depth` (the value itself is depth 1).
    """
    stack = [(value, 1)]
    while stack:
        item, depth = stack.pop()
        if isinstance(item, str):
            if "\x00" in item:
                return "A NUL character (U+0000) cannot be stored."
        elif isinstance(item, dict | list):
            if depth > max_depth:
                return f"Nested deeper than {max_depth} levels."
            children = list(item.items()) if isinstance(item, dict) else [(None, v) for v in item]
            for key, child in children:
                stack.append((key, depth))
                stack.append((child, depth + 1))
    return None


class LimbToolSerializer(serializers.Serializer):
    name = serializers.RegexField(NAME_PATTERN)
    description = serializers.CharField(
        max_length=MAX_DESCRIPTION_CHARS, allow_blank=True, default=""
    )
    parameters = serializers.DictField(default=dict)
    writes = serializers.BooleanField()
    read_through = serializers.BooleanField()
    actuates = serializers.BooleanField()
    needs = serializers.ListField(
        child=serializers.ChoiceField(choices=NEEDS), max_length=len(NEEDS), default=list
    )
    confirm = serializers.ChoiceField(choices=CONFIRMS, default="engine")
    # E2 (the relay), optional, so an E1 manifest still fits (contract version unchanged):
    # - `read_through_when`: a folded tool's calls whose arguments make them outside text, as
    #   {argument: [values]} (the phone's `look_up` with `domain: ask_mail`, `browser` `read`);
    # - `mail` / `mail_when`: the tool, or those calls, read mail: never relayed by the engine
    #   (`relay.is_mail_class` also checks names itself, so an undeclared mail tool is still
    #   caught by its name);
    # - `deadline_ms`: how long the limb may take (the engine waits that plus a grace).
    read_through_when = serializers.DictField(
        child=serializers.ListField(child=serializers.CharField(max_length=64), max_length=32),
        default=dict,
    )
    mail = serializers.BooleanField(default=False)
    mail_when = serializers.DictField(
        child=serializers.ListField(child=serializers.CharField(max_length=64), max_length=32),
        default=dict,
    )
    # - `tool_class`: what its results are (`relay.PLAIN_CLASSES`, `relay.OUTSIDE_CLASSES`). Stored
    #   as sent: the engine offers only a tool whose class it knows (deny by default), so an
    #   unknown class drops that tool, never the manifest.
    tool_class = serializers.CharField(max_length=32, required=False, default="", allow_blank=True)
    deadline_ms = serializers.IntegerField(
        min_value=MIN_DEADLINE_MS, max_value=MAX_DEADLINE_MS, default=DEFAULT_DEADLINE_MS
    )


class LimbManifestSerializer(serializers.Serializer):
    contract_version = serializers.IntegerField()
    kind = serializers.ChoiceField(choices=LIMB_KINDS)
    app_version = serializers.CharField(max_length=64)
    # Accepted from an older phone and not read: the member's stored choice decides (docstring).
    brain_asked = serializers.ChoiceField(choices=BRAINS, required=False, allow_null=True)
    tools = LimbToolSerializer(many=True, max_length=MAX_TOOLS)
    streams = serializers.ListField(
        child=serializers.RegexField(NAME_PATTERN), max_length=MAX_STREAMS, default=list
    )

    def validate_tools(self, tools):
        names = [t["name"] for t in tools]
        twice = sorted({n for n in names if names.count(n) > 1})
        if twice:
            raise serializers.ValidationError(f"Each tool is declared once; twice: {twice}.")
        return tools

    def validate(self, attrs):
        for tool in attrs["tools"]:
            problem = storable_problem(tool["parameters"], MAX_PARAMETER_DEPTH)
            if problem:
                raise serializers.ValidationError(f"Tool {tool['name']}'s parameters: {problem}")
        # Everything else is at most three levels deep; the walk is for U+0000.
        problem = storable_problem(_manifest(attrs), MAX_PARAMETER_DEPTH + 4)
        if problem:
            raise serializers.ValidationError(problem)
        size = len(json.dumps(_manifest(attrs)).encode())
        if size > MAX_MANIFEST_BYTES:
            raise serializers.ValidationError(
                f"The manifest is {size} bytes; the limit is {MAX_MANIFEST_BYTES}."
            )
        return attrs


class DroppedToolSerializer(serializers.Serializer):
    name = serializers.CharField()
    reason = serializers.ChoiceField(choices=DROP_REASONS)


class LimbAnswerSerializer(serializers.Serializer):
    """What the upload answers (documented in `openapi.yaml`)."""

    limb_id = serializers.UUIDField()
    contract_version = serializers.IntegerField()
    brain = serializers.ChoiceField(choices=BRAINS)
    brain_reason = serializers.ChoiceField(choices=BRAIN_REASONS)
    mail = serializers.ChoiceField(
        choices=BRAINS,
        help_text=(
            "Who answers mail (sprint 3b T4, ADR 0099): `engine` when mail is switched on here and "
            "the member has connected Gmail, else `phone`. A phone that does not read this field "
            "keeps mail on its own loop, as before."
        ),
    )
    kinds = serializers.ListField(
        child=serializers.CharField(),
        help_text=(
            "The turn kinds this engine builds (sprint 3b T5): `user`, `say` and the four prompt "
            "kinds it speaks first (`greeting`, `check_in`, `proactive`, `opener`). A client that "
            "does not read it composes those kinds itself, as before."
        ),
    )
    dropped = DroppedToolSerializer(
        many=True,
        help_text=(
            "Manifest tools the engine will not offer, and why: engine_tool, mail_like, "
            "unknown_class, outside_name_plain_class "
            "(`server/contracts/limb/v1/tool_classes.json`)."
        ),
    )


class LimbRefusalSerializer(serializers.Serializer):
    """A refusal on the limb route: words for a person, a code for the client."""

    detail = serializers.CharField()
    code = serializers.ChoiceField(
        choices=[
            CODE_INVALID,
            CODE_UNSUPPORTED,
            CODE_NOT_A_DEVICE,
            CODE_TOO_LARGE,
            CODE_LENGTH_REQUIRED,
        ]
    )


def _manifest(attrs) -> dict:
    return {"tools": attrs["tools"], "streams": attrs["streams"]}


def _env_brain(name: str) -> str | None:
    value = os.environ.get(name, "").strip().lower()
    return value if value in BRAINS else None


def member_brain(household, user) -> MemberBrain | None:
    """The member's brain row, or None (never chosen, no override): one query."""
    return MemberBrain.objects.filter(household=household, owner_user=user).first()


def resolve_brain(row: MemberBrain | None) -> tuple[str, str]:
    """(brain, why) for one member: the precedence in this module's docstring."""
    forced = _env_brain(BRAIN_FORCE_ENV)
    if forced:
        return forced, "forced"
    if row is not None and row.override in BRAINS:
        return row.override, "override"
    if row is not None and row.asked in BRAINS:
        return row.asked, "asked"
    return _env_brain(BRAIN_DEFAULT_ENV) or FALLBACK_BRAIN, "default"


def brain_for(request) -> tuple[str, str]:
    """(brain, why) for the member making this request."""
    return resolve_brain(member_brain(household_of(request), request.user))


# ---- the member's own setting (`GET` / `PUT /api/agents/brain`) ---------------------------------

ON_WORDS = (
    "Your conversations are answered on the engine from the next one. Your voice is sent to the "
    "engine and it keeps the transcript. If the engine cannot be reached, the phone answers."
)
OFF_WORDS = "Your conversations are answered on the phone from the next one."
NOT_ANSWERING_WORDS = (
    "Saved, but the engine is not answering turns yet, so the phone still answers. It switches "
    "over once the engine is turned on."
)
OVERRIDE_WORDS = {
    "phone": "The engine's operator has set your turns to be answered on the phone for now.",
    "engine": "The engine's operator has set your turns to be answered on the engine for now.",
}
FORCED_WORDS = {
    "phone": "The engine is set to answer every member's turns on the phone for now.",
    "engine": "The engine is set to answer every member's turns on the engine for now.",
}
CODE_NOT_A_CHOICE = "brain_invalid"


def setting(request) -> dict:
    """What the member chose, what answers, and why, in words."""
    from agents.legion.flags import turn_enabled

    row = member_brain(household_of(request), request.user)
    brain, why = resolve_brain(row)
    engine_on = turn_enabled()
    asked = row.asked if row is not None and row.asked in BRAINS else None
    if why == "forced":
        words = FORCED_WORDS[brain]
    elif why == "override":
        words = OVERRIDE_WORDS[brain]
    elif brain == "engine" and not engine_on:
        words = NOT_ANSWERING_WORDS
    elif brain == "engine":
        words = ON_WORDS
    else:
        words = OFF_WORDS
    return {
        "asked": asked,
        "brain": brain,
        "brain_reason": why,
        "engine_answering": engine_on,
        # What the device acts on: the engine answers only when it is the brain AND the engine
        # answers turns at all. Anything else, the phone's own loop answers.
        "answer_on_engine": brain == "engine" and engine_on,
        "words": words,
    }


def choose(request, asked: str) -> dict:
    """Store the member's own choice (phone or engine) and answer as `setting` does."""
    MemberBrain.objects.update_or_create(
        household=household_of(request),
        owner_user=request.user,
        defaults={"asked": asked, "updated_at": timezone.now()},
    )
    return setting(request)


class BrainChoiceSerializer(serializers.Serializer):
    brain = serializers.ChoiceField(
        choices=BRAINS, help_text="Who answers this member's turns: phone (the default) or engine."
    )


class BrainSettingSerializer(serializers.Serializer):
    """What `GET` and `PUT /api/agents/brain` answer."""

    asked = serializers.ChoiceField(
        choices=BRAINS, allow_null=True, help_text="The member's own choice; null if never made."
    )
    brain = serializers.ChoiceField(choices=BRAINS)
    brain_reason = serializers.ChoiceField(choices=BRAIN_REASONS)
    engine_answering = serializers.BooleanField(
        help_text="False while `LEGION_AGENTS_TURN` is off: no turn is answered on the engine."
    )
    answer_on_engine = serializers.BooleanField(
        help_text="True only when the brain is the engine and the engine answers turns."
    )
    words = serializers.CharField()


def mail_brain(user) -> str:
    """`engine` when the engine answers this member's mail: LEGION_MAIL is on and he has connected
    Gmail (a lapsed grant counts: the engine then says in words that it lapsed, which a phone that
    silently took the mail back would not). Else `phone`: the phone's own mail path answers."""
    from agents.legion import flags
    from agents.legion.mail import grants

    return "engine" if flags.mail_enabled() and grants.get(user) is not None else "phone"


def attach(request, attrs) -> dict:
    """Upsert the calling device's `Limb` row from a validated manifest; answer the brain.

    Keyed by `request.auth` (the device token the request authenticated with). Which brain answers
    is the member's (`MemberBrain`), never the upload's: an upload cannot set or clear it."""
    limb, _created = Limb.objects.update_or_create(
        household=household_of(request),
        device=request.auth,
        defaults={
            "owner_user": request.user,
            "kind": attrs["kind"],
            "app_version": attrs["app_version"],
            "contract_version": attrs["contract_version"],
            "manifest": _manifest(attrs),
            "last_seen_at": timezone.now(),
        },
    )
    brain, why = brain_for(request)
    # What the engine will not offer, so word-list drift shows at attach, not as a missing tool.
    from agents.legion.gateway import LegionGateway
    from agents.legion.relay import dropped

    refused = dropped(limb.manifest, set(LegionGateway(request).tools()))
    return {
        "limb_id": limb.pk,
        "contract_version": CONTRACT_VERSION,
        "brain": brain,
        "brain_reason": why,
        "mail": mail_brain(request.user),
        # The turn kinds this engine builds, so a client that wants a greeting or a raise composed
        # here asks first rather than learning from a 400 `kind_not_built`.
        "kinds": list(kinds.BUILT_KINDS),
        "dropped": refused,
    }
