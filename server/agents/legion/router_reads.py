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

**Wide reads (ADR 0097 amended 2026-12-03), only with LEGION_AGENTS_WIDE_READS on** (`rules_for`):
`WIDE_READS` replaces a spec's rules with a longer list that holds every rule above, plus more
reads asked in so many words (the to-do list and reminders, a day window of this week or a named
weekday, the month's spend, the budget, pending charges, net worth, runway, cash flow, goals)
and the day read for a plain follow-up ("and tomorrow?", `follow_up_day`, only
after a turn whose one read was the calendar). A rule that `speaks` is one whose answer code says
whole from the read's own result (`read_words.py`), with no model round. Its result must be the
person's own data, so the same limits bind, and `check_router_reads` checks this table too.
`get_energy_estimate` is not in it: its read can store a proposal, so only the model calls it.
"""

from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass
from datetime import date, timedelta

from agents.legion import flags, read_words, relay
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
    # Code says the read's whole answer (`read_words.WORDS`), with no model round, when it can.
    speaks: bool = False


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


# ---- the wide reads (module docstring) ------------------------------------------------------
# A rule that `speaks`, and most others, match the whole utterance: the words are the question and
# nothing else. `_ASKS_DUE` and `_ASKS_WINDOW` match its start or a phrase in it: their reads are
# never said by code, as more may follow ("what's due today and how are my grades").
_WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
_ASKS_LIST = re.compile(
    r"^\W*(what reminders do i have|do i have any reminders|"
    r"(what('s| is| are)|read( me)?) (on )?my (reminders|to-?do list|to do list|todo list))\W*$"
)
# Code says everything due, reminders included, so an ask that names school (homework,
# assignments, "for school") is read but never said by code: the model answers it.
_DUE_OPENERS = (
    r"what('s| is) due|whats due|what do i have due|(is )?anything (due|overdue)|"
    r"what('s| is) overdue"
)
_SCHOOL_OPENERS = r"what homework is (due|overdue)|any (assignments|homework) due"
_ASKS_DUE = re.compile(r"^\W*(" + _DUE_OPENERS + "|" + _SCHOOL_OPENERS + r")\b")
# The whole utterance is the due ask: an opener and one window at most.
_SAYS_DUE = re.compile(
    r"^\W*("
    + _DUE_OPENERS
    + r")( (today|tonight|tomorrow|this week|(on )?("
    + "|".join(_WEEKDAYS)
    + r")))?\W*$"
)
_ASKS_WINDOW = re.compile(_ASKS_DAY.pattern + r"|\b(any|what) (meetings|appointments|events)\b")
_THIS_WEEK = re.compile(r"\bthis week\b")
_WEEKDAY = re.compile(r"\b(" + "|".join(_WEEKDAYS) + r")\b")
# What a window may not hold: another day he could mean, said some other way, or a span to one.
_NOT_A_WINDOW = re.compile(
    r"\b(yesterday|next|last|later|weekend|week|weeks|month|year|before|after|until|till|by)\b|\d"
)
_FOLLOW_UP_DAY = re.compile(
    r"^\W*(and|what about|how about)( for| on)? (today|tonight|tomorrow|this week|"
    + "|".join(_WEEKDAYS)
    + r")\W*$"
)
_ASKS_MONTH_SPEND = re.compile(
    r"^\W*(how much (have i|did i|i've|i have) spent|what have i spent)( so far)? this month\W*$"
)
_ASKS_BUDGETS = re.compile(
    r"^\W*(how am i doing (against|on|with) my budgets?|how('s| is) my budget( doing| looking)?|"
    r"what('s| is) my budget looking like)\W*$"
)
_ASKS_PENDING = re.compile(
    r"^\W*(what|which|any|list|show me)( are)?( my)? pending charges( have i logged| do i have)?"
    r"\W*$"
)
_ASKS_NET_WORTH = re.compile(r"^\W*what('s| is) my net worth\W*$")
_ASKS_RUNWAY = re.compile(r"^\W*what('s| is) my runway\W*$")
_ASKS_CASH_FLOW = re.compile(r"^\W*(what('s| is) )?my cash flow( this month)?\W*$")
_ASKS_GOALS = re.compile(
    r"^\W*(what are my goals|what goals do i have|how am i doing on my goals)\W*$"
)
_ASKS_MEMORY = re.compile(r"^\W*what('s| is) in (your|my) memory\W*$")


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


def _window(words: str, local_day: str) -> dict | None:
    """The one day window `words` name: today (the default), tomorrow, this week (today and the six
    days after it: the model's own reading, recorded twice in voice21) or a weekday (the next one,
    today when it is today). None for two of them, or any other day ("next Friday", "the 3rd")."""
    if _NOT_A_WINDOW.search(_THIS_WEEK.sub(" ", words)):
        return None
    today = date.fromisoformat(local_day)
    found = []
    if _TODAY.search(words):
        found.append((today, today))
    if _TOMORROW.search(words):
        found.append((today + timedelta(days=1),) * 2)
    if _THIS_WEEK.search(words):
        found.append((today, today + timedelta(days=6)))
    for name in set(_WEEKDAY.findall(words)):
        day = today + timedelta(days=(_WEEKDAYS.index(name) - today.weekday()) % 7)
        found.append((day, day))
    if len(found) > 1:
        return None
    start, end = found[0] if found else (today, today)
    return {"from": start.isoformat(), "to": end.isoformat()}


def _asked(pattern: re.Pattern, window: bool) -> Callable[[str, str], dict | None]:
    """A day read: the words plainly ask (`pattern`), ask to change nothing, and name one window
    (`_window`); `window`: only when that window is this week or a weekday (today and tomorrow are
    `_day`'s)."""

    def args(text: str, local_day: str) -> dict | None:
        words = _calm(text)
        if not pattern.search(words) or _ACTS.search(words):
            return None
        if window and not (_THIS_WEEK.search(words) or _WEEKDAY.search(words)):
            return None
        return _window(words, local_day)

    return args


def _not_dated(pattern: re.Pattern) -> Callable[[str, str], dict | None]:
    """`_plain`, and no day at all: "do I have any reminders today" is the model's to window."""
    plain = _plain(pattern)

    def args(text: str, local_day: str) -> dict | None:
        words = _calm(text)
        if _TODAY.search(words) or _TOMORROW.search(words) or _OTHER_DAY.search(words):
            return None
        return plain(text, local_day)

    return args


def follow_up_day(text: str, local_day: str) -> dict | None:
    """The calendar read for a plain day follow-up ("and tomorrow?", "what about Friday"); the
    router asks only after a day turn whose one read was the calendar (`router.decide`)."""
    words = _calm(text)
    return _window(words, local_day) if _FOLLOW_UP_DAY.match(words) else None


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


# With LEGION_AGENTS_WIDE_READS on, a spec's rules are these (each list holds the spec's `READS`
# rules, so nothing it picked before is lost). Order is the choice: the to-do list and a "what's
# due" ask come before `_day`, which would read the calendar for "what's on my to-do list".
FOLLOW_UP = ReadRule("read_calendar", follow_up_day)
WIDE_READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (
        ReadRule("read_list", _not_dated(_ASKS_LIST), speaks=True),
        ReadRule("read_calendar", _asked(_SAYS_DUE, window=False), speaks=True),
        ReadRule("read_calendar", _asked(_ASKS_DUE, window=False)),
        *READS["day"],
        ReadRule("read_calendar", _asked(_ASKS_WINDOW, window=True)),
    ),
    "money": (
        *READS["money"],
        ReadRule("monthly_spend", _plain(_ASKS_MONTH_SPEND)),
        ReadRule("budgets", _plain(_ASKS_BUDGETS)),
        ReadRule("list_pending_transactions", _plain(_ASKS_PENDING)),
        ReadRule("net_worth", _plain(_ASKS_NET_WORTH)),
        ReadRule("runway", _plain(_ASKS_RUNWAY)),
        ReadRule("cash_flow", _plain(_ASKS_CASH_FLOW)),
    ),
    "fleet": READS["fleet"],
    "body": (
        *READS["body"],
        ReadRule("list_goals", _plain(_ASKS_GOALS)),
    ),
    "concierge": (*READS["concierge"], ReadRule("list_memories", _plain(_ASKS_MEMORY))),
}


def rules_for(name: str) -> tuple[ReadRule, ...]:
    """The spec's read rules: `WIDE_READS` with the switch on, else `READS`. Read at call time."""
    table = WIDE_READS if flags.wide_reads_enabled() else READS
    return table.get(name, ())


def check_router_reads(specs: dict, registry: dict) -> None:
    """Refuses a read table that names what code may not run ahead of the model (module
    docstring), the wide table and the follow-up read included, and a rule that `speaks` for a
    tool no word-maker covers. `registry`: tool name to `EngineTool` (the engine's plus the
    twins)."""
    tables = [READS, WIDE_READS, {"day": (FOLLOW_UP,)}]
    for table in tables:
        for name, rules in table.items():
            spec = specs.get(name)
            if spec is None:
                raise ReadRuleError(f"router read for {name}: no such spec")
            for rule in rules:
                _check(name, spec, rule, registry)
                if rule.speaks and rule.tool not in read_words.WORDS:
                    raise ReadRuleError(f"{name}: router read {rule.tool} speaks with no words")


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
