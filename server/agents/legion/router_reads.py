"""The reads code runs for a specialist before the model's first round (ADR 0097, sprint 3b T2).

ADR 0097: on the engine, code may run the one read a question plainly asks for before the model's
first round, recorded as a tool call of that turn, reads only. This module is the table of those
reads and the words that ask for them; `router.run_reads` runs what `picks` chose,
`specs.load_specs` refuses a table that names a tool it must not run.

**The allow shape (narrowed 2026-12-05, ADR 0097).** A read is picked only when the words are
wholly one known question, followed by nothing or by one day code resolves exactly (`_window`):
today or a part of it, tonight, tomorrow or a part of it, this week, or a weekday that is not
today's. Any other word left over (a past tense, a number, a month, a holiday, "after", someone
else's name, another domain's word, a clause that is not a question) means no read, and the
model answers with the same tool. Two asks joined by "and" read only when each is wholly a
question of a different spec or a question of its own left to the model that does not ask a read
spec's subject again; a day said outside the day's ask is the day read, and a read of today's
figure does not run beside another day (`picks`). Before five on his clock, "tonight" and
"tomorrow" read nothing. A car in a service ask is a car word or a name he capitalises. No read
runs when any word asks to change something. A missed read costs one model round; a wrong one is
a wrong answer the model gives with confidence, so every doubtful sentence reads nothing.
`tests/data/router_reads_misroutes.txt` holds the sentences.

What may never be a router read (`check_router_reads`): a tool the spec does not hold, a write, a
read of third-party text (ADR 0090), a read that sends his words out of the engine
(`relay.leaves_engine`), and a tool whose result code speaks verbatim (`speech_rules`): those need
the speech rules' own path, not a pre-run. No rule searches by his words (when an item was last
bought, what is remembered about a subject): code cannot know what the model would search for.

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
from dataclasses import dataclass, replace
from datetime import date, timedelta

from agents.legion import flags, read_words, relay
from agents.legion.speech_rules import VERBATIM_TOOLS
from assistant.read_through import THIRD_PARTY_TOOLS


class ReadRuleError(ValueError):
    pass


@dataclass(frozen=True)
class When:
    """The turn's own day and hour on his clock (the device's offset, else the household's zone:
    `turn._local_fact`); `names`: words his own words capitalise after the first (`picks`), so a
    car named "the Ranger" is told from "the dishwasher"."""

    day: date
    hour: int
    names: frozenset[str] = frozenset()


@dataclass(frozen=True)
class ReadRule:
    """`args(words, when)` returns the call's arguments when `words` (`calm`, one ask) are wholly
    the question this read answers, else None."""

    tool: str
    args: Callable[[str, When], dict | None]
    # Code says the read's whole answer (`read_words.WORDS`), with no model round, when it can.
    speaks: bool = False
    # Which ask of two it may claim (`picks`): any, only a whole utterance (ALONE), or the last.
    where: str = "any"
    # Its read is today's figure: beside a day ask that reads another day it reads nothing.
    today: bool = False


ALONE, LAST = "alone", "last"


# Words that ask to change something: no read runs ahead of a write the person is asking for.
_ACTS = re.compile(
    r"\b(add|remind me|reminder to|set|cancel|delete|remove|move|mark|tick|put|create|log|"
    r"reschedule|update|save|book|swap|skip|start|finish|clear|push|share|send|tell|text|email|"
    r"(change|schedule) (a|an|my|the|it|that|this))\b"
)
# Two asks: "what do I have today and can I afford lunch" (`picks`).
_JOINT = re.compile(r",? and |, ")
# An ask no rule claims is the model's when it is a question of its own ("what's due today and
# how are my grades"); anything else ("and Mia's", "also I need milk") may change the other ask.
_QUESTION = re.compile(
    r"(what|what's|whats|how|how's|when|when's|where|who|which|why|is|are|am|can|could|do|does|"
    r"did|will|would|should|any) \S+ \S+.*"
)
# An ask left to the model may not reach back into a read one ("and what about Mia's") or ask the
# read's own subject again ("and what does Mia have" beside his calendar): the read would be
# taken for its answer.
_REACHES_BACK = re.compile(r"(what|how) about .*")
_SUBJECT = {
    "day": re.compile(
        r"\b(due|overdue|calendar|schedule|agenda|have|has|homework|assignments?|reminders?"
        r"|to-?do|meetings?|appointments?|events?|busy|free)\b"
    ),
    "money": re.compile(r"\b(afford|spend|spent|budgets?|money|cash)\b"),
    "fleet": re.compile(r"\b(service|maintenance|oil|cars?)\b"),
    "body": re.compile(r"\b(workout|weight|training|lifting)\b"),
    "concierge": re.compile(r"\b(remember|know|memory)\b"),
}
# A day said outside the day's own ask must be the day it reads: else it may be both asks' day.
_DAY_WORD = re.compile(
    r"\b(today|tonight|tomorrow|yesterday|morning|afternoon|evening|night|week|weekend|month|"
    r"year|next|last|later|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b|\d"
)
_END = re.compile(r"[?.!]+$")


def calm(text: str) -> str:
    """Lower case, a curly apostrophe made straight, runs of space made one, end marks dropped."""
    words = " ".join((text or "").lower().replace("\N{RIGHT SINGLE QUOTATION MARK}", "'").split())
    return _END.sub("", words).strip()


# ---- the day -------------------------------------------------------------------------------
_WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
_WEEKDAY = "(" + "|".join(_WEEKDAYS) + ")"
_TODAY_WORDS = ("today", "this morning", "this afternoon", "this evening")
_TOMORROW_WORDS = (
    "tomorrow",
    "tomorrow morning",
    "tomorrow afternoon",
    "tomorrow evening",
    "tomorrow night",
)
# Before five, "tonight" and "tomorrow" may mean the day already begun: they resolve to nothing.
_SMALL_HOURS_END = 5
_DAYS_AFTER_TODAY_IN_WEEK = 6

# The days a rule takes, as said: each rule names the ones its read was built for.
_TODAY_OR_TOMORROW = (
    r"((for|on) )?(today|tonight|tomorrow|this (morning|afternoon|evening)"
    r"|tomorrow (morning|afternoon|evening|night))"
)
_ANY_DAY = r"((for|on) )?(today|tonight|tomorrow|this (morning|afternoon|evening)" + (
    r"|tomorrow (morning|afternoon|evening|night)|this week|" + _WEEKDAY + ")"
)
_A_WEEK_DAY = r"((for|on) )?(this week|" + _WEEKDAY + ")"
# A day code says the answer for, and a follow-up's day: the words they were built on.
_SPOKEN_DAY = r"(today|tonight|tomorrow|this week|(on )?" + _WEEKDAY + ")"
_FOLLOW_DAY = r"((for|on) )?(today|tonight|tomorrow|this week|" + _WEEKDAY + ")"


def _window(said: str, when: When, days: str) -> dict | None:
    """The one day `said` names, resolved exactly, when `days` takes it: today (or a part of it),
    tonight, tomorrow (or a part of it), this week (today and the six days after it: the model's
    own reading, recorded twice in voice21) or a weekday that is not today's (the next one). None
    for anything else, a weekday that is today's, and "tonight" or "tomorrow" in the small hours."""
    if not re.fullmatch(days, said):
        return None
    day = re.sub(r"^(for|on) ", "", said)
    small = when.hour < _SMALL_HOURS_END
    today = when.day
    if day in _TODAY_WORDS or (day == "tonight" and not small):
        start = end = today
    elif day in _TOMORROW_WORDS and not small:
        start = end = today + timedelta(days=1)
    elif day == "this week":
        start, end = today, today + timedelta(days=_DAYS_AFTER_TODAY_IN_WEEK)
    elif day in _WEEKDAYS and (ahead := (_WEEKDAYS.index(day) - today.weekday()) % 7):
        start = end = today + timedelta(days=ahead)
    else:
        return None
    return {"from": start.isoformat(), "to": end.isoformat()}


@dataclass(frozen=True)
class _Ask:
    """A question form (a regex of the whole ask, a day aside); `bare`: the day it means with none
    said, or None when it must name one; `dated`: a day may follow it, else nothing may."""

    form: str
    bare: str | None
    dated: bool = True


_ask = _Ask


_WHATS = r"what('s| is|s)"
_CAL = r"(calendar|schedule|agenda)"
# His calendar, and nothing but a day after it (no day: today).
_CALENDAR = _ask(
    _WHATS
    + r" on my "
    + _CAL
    + r"|(is there|do i have) anything on my "
    + _CAL
    + r"|(can you )?(check|read me|read) my "
    + _CAL
    + r"|"
    + _WHATS
    + r" my (schedule|agenda)"
    + r"|("
    + _WHATS
    + r"|what does) my (day|schedule|calendar|agenda) look(ing)? like",
    "today",
)
# "What do I have" alone could be dinner or the pantry: the day must be named.
_HAVE = _ask(r"what do i have|what have i got( on)?", None)
_MEETINGS = _ask(r"(any|what) (meetings|appointments|events)( do i have)?", None)
_DUE = _ask(_WHATS + r" due|what do i have due|(is |do i have )?anything due", "today")
# The due asks code says the answer to: the words that rule was built on.
_SAID_DUE = _ask(_WHATS + r" due|what do i have due|(is )?anything due", "today")
# Overdue work, and nothing after it.
_OVERDUE = _ask(r"(is )?anything overdue|" + _WHATS + r" overdue", "today", dated=False)
# An ask that names school: read, never said by code; the day must be named.
_SCHOOL = _ask(
    _WHATS + r" due for school|what homework is due|any (assignments|homework) due", None
)
_HOMEWORK_OVERDUE = _ask(r"what homework is overdue", "today", dated=False)


def _calendar(asks: tuple[_Ask, ...], days: str) -> Callable[[str, When], dict | None]:
    """The calendar read when `words` are wholly a form in `asks` and the day said after it
    (`days` takes it), or the form's bare day."""

    patterns = [
        (re.compile(f"(?:{ask.form})" + (f"(?: (?P<day>{days}))?" if ask.dated else "")), ask)
        for ask in asks
    ]

    def args(words: str, when: When) -> dict | None:
        for pattern, ask in patterns:
            match = pattern.fullmatch(words)
            said = match and (match.groupdict().get("day") or ask.bare)
            window = _window(said, when, days) if said else None
            if window:
                return window
        return None

    return args


def follow_up_day(words: str, when: When) -> dict | None:
    """The calendar read for a plain day follow-up ("and tomorrow?", "what about Friday"); the
    router asks only after a day turn whose one read was the calendar (`router.decide`)."""
    match = re.fullmatch(r"(and|what about|how about) (.+)", words)
    return _window(match.group(2), when, _FOLLOW_DAY) if match else None


# ---- the other reads: whole questions -------------------------------------------------------
# What a thing he may afford is never: a day or time (the read is today's figure), "to" a deed
# ("afford to miss the gym"), or a clause.
_NOT_AN_OBJECT = frozenset(
    "to if when after before until till by since today tonight tomorrow yesterday morning "
    "afternoon evening night week weekend month year next last later soon time ago".split()
    + list(_WEEKDAYS)
)
_OBJECT_WORD = re.compile(r"[a-z0-9$][a-z0-9$.'-]*")
_MAX_OBJECT_WORDS = 4


def _object(said: str | None) -> bool:
    words = (said or "").split()
    return len(words) <= _MAX_OBJECT_WORDS and all(
        _OBJECT_WORD.fullmatch(w) and w not in _NOT_AN_OBJECT for w in words
    )


_AFFORD = re.compile(
    r"(can|could) (i|we) afford( (.+))?|can i spend (.+)|am i (ok|okay|good) to spend( (.+))?"
)
_SAFE_TO_SPEND = re.compile(
    r"(what('s| is)|how much is) safe to spend( today| right now)?"
    r"|how much (can|could) i spend( today| right now)?"
)


def _money(words: str, when: When) -> dict | None:
    """Today's spendable figure, for his own "can I afford ..." with a plain thing after it."""
    if _SAFE_TO_SPEND.fullmatch(words):
        return {}
    match = _AFFORD.fullmatch(words)
    if match is None:
        return None
    said = match.group(4) or match.group(5) or match.group(8)
    return {} if _object(said) else None


def _whole(form: str) -> Callable[[str, When], dict | None]:
    """An empty read when `words` are wholly `form`."""
    pattern = re.compile(form)

    def args(words: str, when: When) -> dict | None:
        return {} if pattern.fullmatch(words) else None

    return args


# The next service, of every car or one named in a word ("the Ranger"): the read lists each car.
_A_CAR = r"(my|our|the) [a-z]+"
# A word after my, our or the in a service ask: the ask's own words, a car said as a car, or a
# name his words capitalise (`When.names`); "the dishwasher", "the house" read nothing.
_THE_NOUN = re.compile(r"\b(?:my|our|the) ([a-z]+)")
_CAR_WORDS = frozenset("next oil car cars truck trucks vehicle vehicles suv".split())
_SERVICE = (
    r"when('s| is) (my|the) next service( due)?|what('s| is) (my|the) next service"
    r"|when('s| is) my (next )?oil change( due)?|when do (i|we) need (an|my next) oil change"
    r"|(when is|is) " + _A_CAR + r" due for (a )?service"
    r"|(is )?(any )?(service|maintenance) due( on " + _A_CAR + r")?|what maintenance is due"
    r"|what maintenance (cars|vehicles) do (i|we) have on file"
)


def _service(words: str, when: When) -> dict | None:
    if not re.fullmatch(_SERVICE, words):
        return None
    nouns = _THE_NOUN.findall(words)
    return {} if all(n in _CAR_WORDS or n in when.names for n in nouns) else None


_WORKOUT = r"what('s| is) my workout( today)?|(today's|todays) workout|what am i training today"
_WEIGHT = (
    r"how('s| is) my weight|((what|how)('s| is) )?(my |the )?weight trend"
    r"|am i (losing|gaining) weight"
)
_MEMORIES = r"what do you (remember|know) about me"

# ---- the wide reads (module docstring) ------------------------------------------------------
_LIST = (
    r"what reminders do i have|do i have any reminders|"
    r"(what('s| is| are)|read( me)?) (on )?my (reminders|to-?do list|to do list|todo list)"
)
_MONTH_SPEND = r"(how much (have i|did i|i've|i have) spent|what have i spent)( so far)? this month"
_BUDGETS = (
    r"how am i doing (against|on|with) my budgets?|how('s| is) my budget( doing| looking)?|"
    r"what('s| is) my budget looking like"
)
_PENDING = r"(what|which|any|list|show me)( are)?( my)? pending charges( have i logged| do i have)?"
_NET_WORTH = r"what('s| is) my net worth"
_RUNWAY = r"what('s| is) my runway"
_CASH_FLOW = r"(what('s| is) )?my cash flow( this month)?"
_GOALS = r"what are my goals|what goals do i have|how am i doing on my goals"
_MEMORY = r"what('s| is) in (your|my) memory"

_DAY = _calendar((_CALENDAR, _HAVE, _DUE, _OVERDUE, _SCHOOL, _HOMEWORK_OVERDUE), _TODAY_OR_TOMORROW)


# Keyed by the specialist that holds the tool; a spec's rules are tried in order and the first that
# claims an ask is its read (`picks`).
READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (ReadRule("read_calendar", _DAY),),
    "money": (ReadRule("safe_to_spend", _money, today=True),),
    "fleet": (ReadRule("next_service", _service),),
    "body": (
        ReadRule("get_todays_workout", _whole(_WORKOUT), where=LAST, today=True),
        ReadRule("get_weight_trend", _whole(_WEIGHT), where=LAST),
    ),
    "concierge": (ReadRule("list_memories", _whole(_MEMORIES)),),
}


# With LEGION_AGENTS_WIDE_READS on, a spec's rules are these (each list holds the spec's `READS`
# rules, so nothing it picked before is lost). Order is the choice: a rule that speaks comes before
# the same ask read for the model.
FOLLOW_UP = ReadRule("read_calendar", follow_up_day)
WIDE_READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (
        ReadRule("read_list", _whole(_LIST), speaks=True, where=ALONE),
        ReadRule(
            "read_calendar", _calendar((_SAID_DUE, _OVERDUE), _SPOKEN_DAY), speaks=True, where=ALONE
        ),
        ReadRule(
            "read_calendar", _calendar((_DUE, _OVERDUE, _SCHOOL, _HOMEWORK_OVERDUE), _ANY_DAY)
        ),
        *READS["day"],
        ReadRule("read_calendar", _calendar((_CALENDAR, _HAVE, _MEETINGS), _A_WEEK_DAY)),
    ),
    "money": (
        *READS["money"],
        ReadRule("monthly_spend", _whole(_MONTH_SPEND), where=ALONE),
        ReadRule("budgets", _whole(_BUDGETS), where=ALONE),
        ReadRule("list_pending_transactions", _whole(_PENDING), where=ALONE),
        ReadRule("net_worth", _whole(_NET_WORTH), where=ALONE),
        ReadRule("runway", _whole(_RUNWAY), where=ALONE),
        ReadRule("cash_flow", _whole(_CASH_FLOW), where=ALONE),
    ),
    "fleet": READS["fleet"],
    "body": (
        *READS["body"],
        ReadRule("list_goals", _whole(_GOALS), where=ALONE),
    ),
    "concierge": (
        *READS["concierge"],
        ReadRule("list_memories", _whole(_MEMORY), where=ALONE),
    ),
}


def rules_for(name: str) -> tuple[ReadRule, ...]:
    """The spec's read rules: `WIDE_READS` with the switch on, else `READS`. Read at call time."""
    table = WIDE_READS if flags.wide_reads_enabled() else READS
    return table.get(name, ())


def picks(
    domains: tuple[str, ...], transcript: str, when: When
) -> tuple[tuple[ReadRule, dict], ...]:
    """The reads `transcript` plainly asks for (module docstring): the words are one ask wholly
    claimed by the first rule of a spec in `domains` that may claim it, or two joined by "and",
    each claimed by a different spec or a question of its own left to the model, one claimed at
    least. Nothing when a word asks to change something, a part is neither, or a day said outside
    the day's own ask is not the day it reads."""
    words = calm(transcript)
    when = replace(when, names=_names(transcript))
    if _ACTS.search(words):
        return ()
    asks = _JOINT.split(words)
    if len(asks) > 2:
        return ()
    claimed: dict[str, tuple[ReadRule, dict, str]] = {}
    left: list[str] = []
    for i, ask in enumerate(asks):
        where = ALONE if len(asks) == 1 else LAST if i == len(asks) - 1 else "any"
        found = _claim(domains, ask, when, where)
        if found is None:
            if len(asks) == 1 or not _QUESTION.fullmatch(ask) or _REACHES_BACK.fullmatch(ask):
                return ()
            left.append(ask)
        elif found[0] in claimed:
            return ()
        else:
            claimed[found[0]] = (*found[1:], ask)
    if any(_SUBJECT[name].search(ask) for name in claimed for ask in left):
        return ()
    if len(asks) == 2:
        day = claimed.get("day")
        same = _same_day(day[1], when) if day else frozenset()
        others = left + [ask for name, (_r, _a, ask) in claimed.items() if name != "day"]
        if any(w.group(0) not in same for ask in others for w in _DAY_WORD.finditer(ask)):
            return ()
        today = when.day.isoformat()
        if day and day[1] != {"from": today, "to": today}:
            if any(rule.today for name, (rule, _a, _ask) in claimed.items() if name != "day"):
                return ()
    return tuple(claimed[name][:2] for name in domains if name in claimed)


def _names(transcript: str) -> frozenset[str]:
    """The words after the first that `transcript` capitalises ("the Ranger"), lower-cased."""
    words = re.findall(
        r"[A-Za-z]+", (transcript or "").replace("\N{RIGHT SINGLE QUOTATION MARK}", "'")
    )
    return frozenset(w.lower() for w in words[1:] if w[0].isupper() and w != "I")


def _claim(domains, ask: str, when: When, where: str):
    """The first rule of a spec in `domains` that may claim `ask` at `where` and does."""
    for name in domains:
        for rule in rules_for(name):
            if rule.where not in ("any", where) and (rule.where, where) != (LAST, ALONE):
                continue
            args = rule.args(ask, when)
            if args is not None:
                return name, rule, args
    return None


def _same_day(args: dict, when: When) -> frozenset[str]:
    """The day words that name the one day `args` reads (today's or tomorrow's), else none."""
    if "from" not in args or args["from"] != args["to"]:
        return frozenset()
    parts = {"morning", "afternoon", "evening", "night"}
    if args["from"] == when.day.isoformat():
        return frozenset({"today", "tonight", *parts})
    if args["from"] == (when.day + timedelta(days=1)).isoformat():
        return frozenset({"tomorrow", *parts})
    return frozenset()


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
