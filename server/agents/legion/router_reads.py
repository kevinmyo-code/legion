"""The reads code runs for a specialist before the model's first round (ADR 0097, sprint 3b T2).

ADR 0097: on the engine, code may run the one read a question plainly asks for before the model's
first round, recorded as a tool call of that turn, reads only. This module is the table of those
reads and the words that ask for them; `router.run_reads` runs what it picks, `specs.load_specs`
refuses a table that names a tool it must not run.

A read is picked only when the question plainly asks for it: the words say it ("what's due", "can
I afford", "service due"), no word asks to change anything ("add", "remind me", "cancel"), and for
the day, no other day is named. Anything less sure is left to the model, which has the same tool.

What may never be a router read (`check_router_reads`): a tool the spec does not hold, a write, a
read of third-party text (ADR 0090), a read that sends his words out of the engine
(`relay.leaves_engine`), and a tool whose result code speaks verbatim (`speech_rules`): those need
the speech rules' own path, not a pre-run.
"""

from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass
from datetime import date, timedelta

from agents.legion import relay
from agents.legion.speech_rules import VERBATIM_TOOLS
from assistant.read_through import THIRD_PARTY_TOOLS


class ReadRuleError(ValueError):
    pass


@dataclass(frozen=True)
class ReadRule:
    """`args(text, local_day)` returns the call's arguments, or None when this question does not
    plainly ask for the read."""

    tool: str
    args: Callable[[str, str], dict | None]


# Words that ask to change something: no read runs ahead of a write the person is asking for.
_ACTS = re.compile(
    r"\b(add|remind me|reminder to|set|cancel|delete|remove|move|mark|tick|put|create|log|"
    r"reschedule|update|save|book|(change|schedule) (a|an|my|the|it|that|this))\b"
)
_ASKS_DAY = re.compile(
    r"\b(what do i have|what have i got|what('s| is) due|whats due|anything due|due today|"
    r"due tomorrow|overdue|what('s| is) on|what('s| is) (my )?(calendar|schedule|agenda)|"
    r"my (day|schedule|calendar|agenda))\b"
)
_TOMORROW = re.compile(r"\btomorrow\b")
_TODAY = re.compile(r"\b(today|tonight)\b")
# Any other day he could mean: the model picks that window.
_OTHER_DAY = re.compile(
    r"\b(yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|weekend|month|"
    r"next|last|later)\b|\d"
)
_ASKS_MONEY = re.compile(
    r"\b(can i afford|afford|safe to spend|can i spend|how much (can|could) i spend|"
    r"am i (ok|okay|good) to spend)\b"
)
_ASKS_SERVICE = re.compile(
    r"\b(service due|next service|due for (a )?service|maintenance|oil change)\b"
)
# Sprint 3b T3. Body: today's workout and the weight trend, asked in so many words, for today only
# (a workout "tomorrow" or a weight "last week" is the model's to window). Concierge: the list of
# what he has told it, asked for by "what do you remember / know about me".
# Each ends the sentence: "what is my workout schedule" is a different question.
_ASKS_WORKOUT = re.compile(
    r"\b(what('s| is) my workout( today)?|(today's|todays) workout|what am i training today)\W*$"
)
_ASKS_WEIGHT = re.compile(
    r"\b(how('s| is) my weight|(my )?weight trend|am i (losing|gaining) weight)\W*$"
)
_ASKS_MEMORIES = re.compile(r"\bwhat do you (remember|know) about me\b")


def _calm(text: str) -> str:
    return text.lower().replace("\N{RIGHT SINGLE QUOTATION MARK}", "'")


def _day(text: str, local_day: str) -> dict | None:
    words = _calm(text)
    if _ACTS.search(words) or not _ASKS_DAY.search(words) or _OTHER_DAY.search(words):
        return None
    tomorrow, today = _TOMORROW.search(words), _TODAY.search(words)
    if tomorrow and today:
        return None
    day = date.fromisoformat(local_day) + timedelta(days=1 if tomorrow else 0)
    return {"from": day.isoformat(), "to": day.isoformat()}


def _plain(pattern: re.Pattern, *, today_only: bool = False) -> Callable[[str, str], dict | None]:
    def args(text: str, local_day: str) -> dict | None:
        words = _calm(text)
        if not pattern.search(words) or _ACTS.search(words):
            return None
        if today_only and (_OTHER_DAY.search(words) or _TOMORROW.search(words)):
            return None
        return {}

    return args


# Keyed by the specialist that holds the tool; a spec's rules are tried in order and the first that
# plainly asks is the one read (`router._reads_for`).
READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (ReadRule("read_calendar", _day),),
    "money": (ReadRule("safe_to_spend", _plain(_ASKS_MONEY)),),
    "fleet": (ReadRule("next_service", _plain(_ASKS_SERVICE)),),
    "body": (
        ReadRule("get_todays_workout", _plain(_ASKS_WORKOUT, today_only=True)),
        ReadRule("get_weight_trend", _plain(_ASKS_WEIGHT, today_only=True)),
    ),
    "concierge": (ReadRule("list_memories", _plain(_ASKS_MEMORIES)),),
}


def check_router_reads(specs: dict, registry: dict) -> None:
    """Refuses a read table that names what code may not run ahead of the model (module
    docstring). `registry`: tool name to `EngineTool` (the engine's plus the twins)."""
    for name, rules in READS.items():
        spec = specs.get(name)
        if spec is None:
            raise ReadRuleError(f"router read for {name}: no such spec")
        for rule in rules:
            _check(name, spec, rule, registry)


def _check(name: str, spec, rule: ReadRule, registry: dict) -> None:
    tool = registry.get(rule.tool)
    if rule.tool not in spec.tools or tool is None:
        raise ReadRuleError(f"{name}: router read {rule.tool} is not one of its tools")
    if tool.writes:
        raise ReadRuleError(f"{name}: router read {rule.tool} writes")
    if rule.tool in THIRD_PARTY_TOOLS:
        raise ReadRuleError(f"{name}: router read {rule.tool} reads third-party text")
    if relay.leaves_engine(rule.tool):
        raise ReadRuleError(f"{name}: router read {rule.tool} leaves the engine")
    if rule.tool in VERBATIM_TOOLS:
        raise ReadRuleError(f"{name}: router read {rule.tool} is spoken verbatim by code")
