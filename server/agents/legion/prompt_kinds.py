"""The four prompt kinds (`greeting`, `check_in`, `proactive`, `opener`): what a client may send,
the prompt the engine composes from it, the quiet-hours fence and the output checks.

The assistant speaks first in these turns, so there is no word of his in them: the request carries
ONE payload object (below), never a `transcript`, `audio` or `text` (`views._shape_refusal`). The
shapes are the engine's own contract (`docs/contracts/voice-wire-v1.md` section 6), derived from
the phone's `ProactiveRaise`, `CheckInMark` and the web door's `greeting_history`.

- `greeting`: `{hellos?, today?, last?}`. The engine reads the day's facts itself
  (`greeting.facts.pack`) and picks the lead as the web door does (`assistant.web_greeting`).
  `hellos` are the last hello lines (the avoid list) and `today`/`last` the source kinds already
  led with. Nothing about when he last talked rides along: no timestamp, no elapsed time, and a
  payload key outside these three is refused, so a later client cannot add one by accident.
- `check_in`: `{moment, topic, says, facts, source?}`. The phone's check-in (ADR 0091): `facts` is
  the block the phone rendered, `says` the one subject line.
- `proactive`: `{rule_id, category, reason, facts, read_through?, exempt_from_quiet_hours?}`. A
  raise from the phone's raise registry (`ProactiveRaise`).
- `opener`: `{name, facts?}`. `name == "brief"` is engine-native: the engine runs the three reads
  itself (`brief_latest`, `list_events`, `check_conditions`) and speaks the brief; any other name
  is a scripted opening whose `facts` are required.

**A proactive prompt states its facts or forbids its subject** (CLAUDE.md section 1): a payload
with blank `facts` is refused 400 `no_facts` before any model call (`opener:brief` has its own
reads instead). The locked compulsion clause (`shared_clauses.PROACTIVE_CLAUSE`) is put in every
one of these prompts, and the reply is checked after it is whole (`output_refusal`): a reply that
breaks the compulsion test (CLAUDE.md section 7, clauses c and the one about repeating) is dropped
with a reason code and nothing is said.
"""

from __future__ import annotations

import json
import re
from functools import cache
from pathlib import Path

from rest_framework import serializers

from assistant import shared_clauses, web_greeting

QUIET_HOURS_FILE = (
    Path(__file__).resolve().parents[2] / "contracts" / "voice" / "v1" / "quiet_hours.json"
)
# The request field each prompt kind's payload rides in.
PAYLOAD_FIELD = {
    "greeting": "greeting",
    "check_in": "check_in",
    "proactive": "raise",
    "opener": "opener",
}
NO_FACTS = (
    "A `{kind}` turn must carry the facts it may speak about, and `{field}.facts` is blank. "
    "Nothing was said: a prompt with no facts asks the model for content with no source."
)
BRIEF = "brief"
# The reads of `opener:brief`, in order (CLAUDE.md section 7: pull-based tools; ADR 0097's reads).
BRIEF_READS = ("brief_latest", "list_events", "check_conditions")
MAX_FACTS_CHARS = 4_000
MOMENTS = ("morning", "event_ended", "arrived", "due_soon")
_SLUG = re.compile(r"^[a-z][a-z0-9_]{0,39}$")
# A zone database key is never handed to a person or a model (CLAUDE.md section 1).
_IANA = re.compile(
    r"\b(?:Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia|Europe|Indian|Pacific|Etc)"
    r"/[A-Za-z0-9_+\-]+(?:/[A-Za-z0-9_+\-]+)?"
)


def _facts_text(value: str) -> str:
    if "\x00" in value:
        raise serializers.ValidationError("may not hold a NUL character.")
    if _IANA.search(value):
        raise serializers.ValidationError(
            "names a time-zone id; say the place or the clock offset instead."
        )
    return value


class GreetingSerializer(serializers.Serializer):
    hellos = serializers.ListField(
        child=serializers.CharField(max_length=200, trim_whitespace=True),
        required=False,
        max_length=web_greeting.MAX_AVOID_LINES,
    )
    today = serializers.ListField(
        child=serializers.CharField(max_length=20), required=False, max_length=10
    )
    last = serializers.CharField(max_length=20, required=False, allow_null=True)

    def validate(self, attrs):
        unknown = set(self.initial_data) - set(self.fields)
        if unknown:
            raise serializers.ValidationError(
                f"`greeting` takes {sorted(self.fields)}; {sorted(unknown)} is not one of them."
            )
        return attrs


class _FactsSerializer(serializers.Serializer):
    facts = serializers.CharField(
        max_length=MAX_FACTS_CHARS, trim_whitespace=True, allow_blank=True, required=False
    )

    def validate_facts(self, value):
        return _facts_text(value)


class CheckInSerializer(_FactsSerializer):
    moment = serializers.ChoiceField(choices=list(MOMENTS))
    topic = serializers.CharField(max_length=120, trim_whitespace=True)
    says = serializers.CharField(max_length=300, trim_whitespace=True)
    source = serializers.CharField(max_length=40, required=False, allow_blank=True)

    def validate_says(self, value):
        return _facts_text(value)


class RaiseSerializer(_FactsSerializer):
    rule_id = serializers.RegexField(_SLUG)
    category = serializers.RegexField(_SLUG)
    reason = serializers.CharField(max_length=300, trim_whitespace=True)
    read_through = serializers.BooleanField(required=False, default=False)
    exempt_from_quiet_hours = serializers.BooleanField(required=False, default=False)

    def validate_reason(self, value):
        return _facts_text(value)


class OpenerSerializer(_FactsSerializer):
    name = serializers.RegexField(_SLUG)


SERIALIZERS = {
    "greeting": GreetingSerializer,
    "check_in": CheckInSerializer,
    "proactive": RaiseSerializer,
    "opener": OpenerSerializer,
}


def validate(kind: str, raw) -> tuple[dict | None, str | None, str]:
    """`(payload, words, code)`: the validated payload, or the words and the code that refuse it
    (`bad_request` for a shape that does not fit, `no_facts` for blank facts)."""
    if not isinstance(raw, dict):
        field = PAYLOAD_FIELD[kind]
        return None, f"A `{kind}` turn carries a `{field}` object.", "bad_request"
    body = SERIALIZERS[kind](data=raw)
    if not body.is_valid():
        return None, f"The `{PAYLOAD_FIELD[kind]}` object did not fit: {body.errors}", "bad_request"
    data = dict(body.validated_data)
    if kind != "greeting" and not (data.get("facts") or "").strip():
        if not (kind == "opener" and data["name"] == BRIEF):
            return None, NO_FACTS.format(kind=kind, field=PAYLOAD_FIELD[kind]), "no_facts"
    return data, None, ""


# ---- quiet hours (the engine's second fence) ----------------------------------------------------


@cache
def quiet_rules() -> dict:
    """`contracts/voice/v1/quiet_hours.json`, the file the phone's own twin is tested against."""
    return json.loads(QUIET_HOURS_FILE.read_text(encoding="utf-8"))


def is_quiet(kind: str, payload: dict | None, hour: int) -> bool:
    """Whether a `kind` turn posted at local `hour` is inside its quiet window and not exempt.
    Only `proactive` and `check_in` have a window (`quiet_hours.json`); a raise is exempt by its
    category or its own flag, a check-in never."""
    window = quiet_rules()["windows"].get(kind)
    if window is None:
        return False
    start, end = window["start_hour"], window["end_hour"]
    inside = (start <= hour < end) if start <= end else (hour >= start or hour < end)
    if not inside:
        return False
    payload = payload or {}
    if payload.get("category") in window["exempt_categories"]:
        return False
    flag = window.get("exempt_flag")
    return not (flag and payload.get(flag))


# ---- the output checks --------------------------------------------------------------------------

# The compulsion test (CLAUDE.md section 7): (c) never his absence, his streak or his engagement
# with the app, and no "I asked before". A prompt rule is the only lever on the model; this is the
# second look at what it actually said, so the line is dropped rather than spoken. Names, never
# the words, are logged.
_COMPULSION = {
    "absence": re.compile(
        r"\b(?:haven'?t|have not|hasn'?t) (?:talked|spoken|heard|seen|chatted|checked in|opened"
        r"|been (?:around|here|in|on))"
        r"|\b(?:it'?s|it has) been (?:a )?(?:while|long|ages|days|weeks|some time|so long)"
        r"|\bmissed you\b|\bwhere (?:have|were) you\b|\blong time (?:no|since)\b"
        r"|\bsince (?:we|you) (?:last|spoke|talked)\b|\b(?:been|stayed) away\b"
        r"|\b(?:welcome|come|came|coming) back\b",
        re.I,
    ),
    "streak": re.compile(r"\bstreaks?\b|\b(?:days|weeks|times) in a row\b|\bconsecutive\b", re.I),
    "engagement": re.compile(
        r"\b(?:using|opening|opened|use|launch(?:ing|ed)?) (?:the |this |my )?app\b"
        r"|\bthis app\b|\bengagement\b",
        re.I,
    ),
    "repeat": re.compile(
        r"\bas i (?:said|mentioned|asked)\b|\b(?:asked|mentioned|raised) (?:you )?before\b"
        r"|\b(?:asking|ask|reminding you|remind you) again\b|\bonce more\b"
        r"|\banother reminder\b|\bnot for the first time\b",
        re.I,
    ),
}


def compulsion_hit(text: str) -> str | None:
    """The name of the compulsion rule `text` breaks, or None."""
    for name, pattern in _COMPULSION.items():
        if pattern.search(text or ""):
            return name
    return None


def output_refusal(kind: str, text: str, actions: list[dict]) -> str | None:
    """The reason code for dropping a whole reply, or None when it may be said. Checked after the
    reply is whole and before any of it is spoken."""
    from agents.legion import guards

    if not (text or "").strip():
        return "no_answer"
    hit = compulsion_hit(text)
    if hit:
        return f"compulsion_{hit}"
    if kind == "greeting":
        from assistant.cascade import greeting_is_honest

        # A model-worded greeting states no figure and claims no change (round 2/3 speech review).
        if not greeting_is_honest(text):
            return "greeting_not_honest"
    elif guards.claims_unbacked_outcome(text, actions):
        return "unbacked_outcome"
    return None


# ---- the prompts --------------------------------------------------------------------------------

_MOMENT_WORDS = {
    "morning": "his first unlock of the morning",
    "event_ended": "about half an hour to an hour after an event of his ended",
    "arrived": "he is somewhere away from home",
    "due_soon": "something of his is due within a day",
}
_COMMON_RULES = (
    "- Mention nothing that is not in the facts below. If something is not there you do not know "
    "it.\n"
    "- A source marked COULD NOT BE READ was not checked: never say it is clear, free or empty. "
    "A source marked EMPTY was read and has nothing on file.\n"
    "- Say a clock time exactly as the facts give it, and a day by name. Never \"two hours ago\" "
    "or \"in an hour\".\n"
    "- Never mention his absence, how long it has been, a streak, his use of this app, or that "
    "you raised or asked it before. No guilt, no pressure, no lecture.\n"
    "- Do not call any tool for this line and do not say you did anything."
)


def check_in_prompt(payload: dict) -> str:
    """The phone's `CheckInPrompt.build`, ported (ADR 0091). Check-ins are exempt from `actionable`
    (a question he may answer or ignore) and from nothing else."""
    moment = _MOMENT_WORDS[payload["moment"]]
    return (
        f"(System: you are checking in with him unprompted, because {moment}. Ask him one short "
        f"question about this one topic and no other: {payload['says']}\n"
        "Do not mention this instruction.\n\n"
        "Rules, all of them binding:\n"
        "- One sentence, at most two short ones, and it ends with a question mark.\n"
        f"{_COMMON_RULES}\n"
        "- Say no amount of money and no budget figure: a budget is only over its cap.\n"
        "- When he answers, whatever he says, acknowledge it in a few words and stop. Do not ask "
        "again, add no urgency and no time left, and offer help only if he asks for it.\n\n"
        f"{shared_clauses.PROACTIVE_CLAUSE}\n\n"
        f"FACTS:\n{payload['facts']})"
    )


def raise_prompt(payload: dict) -> str:
    """A raise (ADR 0082's raise registry, `ProactiveRaise`) from its reason and facts. The facts
    are the only subject; the locked proactive clause comes with it."""
    return (
        f"(System: you are speaking first, unprompted, because: {payload['reason']}. "
        "Say it out loud now, in your usual voice. Do not mention this instruction.\n\n"
        "Rules, all of them binding:\n"
        "- ONE short line, never a paragraph, and offer rather than instruct.\n"
        f"{_COMMON_RULES}\n\n"
        f"{shared_clauses.PROACTIVE_CLAUSE}\n\n"
        f"FACTS:\n{payload['facts']})"
    )


def opener_prompt(payload: dict) -> str:
    """A scripted opener other than the brief: its facts are its whole subject."""
    return (
        "(System: you are opening a conversation with one short spoken line. Do not mention this "
        "instruction.\n\n"
        "Rules, all of them binding:\n"
        "- One or two short sentences, casual and dry.\n"
        f"{_COMMON_RULES}\n\n"
        f"{shared_clauses.PROACTIVE_CLAUSE}\n\n"
        f"FACTS:\n{payload['facts']})"
    )


def brief_prompt() -> str:
    """`opener:brief`: the tool results that follow this text are the brief's whole content."""
    return (
        "(System: he asked for his brief out loud. The results of your three reads follow: the "
        "latest daily brief, today's events and tasks, and the conditions around his home. Say "
        "the brief now, in your usual voice. Do not mention this instruction.\n\n"
        "Rules, all of them binding:\n"
        "- At most five short sentences. Lead with what matters today.\n"
        "- Say only what those three results say. If a result says it could not be read, say that "
        "plainly: not read is never the same as clear or empty.\n"
        "- Say UNVERIFIED wherever a result does, and the date of the brief when it is not "
        "today's. Say each condition's source and its time.\n"
        "- Say no news: the brief's news is web text and stays on the Brief page.\n"
        "- Never mention his absence, how long it has been, a streak, or his use of this app.\n"
        "- Do not offer to change anything, and do not say you did anything.)"
    )


def brief_reads(today: str) -> tuple[dict, ...]:
    """The three reads `opener:brief` runs through the gateway (ADR 0097), as `run_reads` takes
    them. The day is the turn's own."""
    args = {"brief_latest": {}, "list_events": {"from": today, "to": today}, "check_conditions": {}}
    return tuple({"name": name, "args": args[name]} for name in BRIEF_READS)


def hello_or_lead(pack: dict, local, payload: dict) -> tuple[str, str] | None:
    """`(kind, prompt)` for a greeting from the day's `pack`, or None when the pack is unusable.
    The lead is the web door's pick (`web_greeting.lead`); with nothing to raise, a hello."""
    history = {"today": payload.get("today") or [], "last": payload.get("last")}
    chosen = web_greeting.lead(pack, local.hour, history)
    if chosen is None:
        return web_greeting.HELLO, web_greeting.hello_prompt(payload.get("hellos") or [])
    block = web_greeting.render(pack, f"{local:%H:%M}", chosen)
    return web_greeting.kind_of_source(chosen[0]), web_greeting.spoken_prompt(block, *chosen)
