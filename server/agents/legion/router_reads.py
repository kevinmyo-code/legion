"""The reads code runs for a specialist before the model's first round (ADR 0097, sprint 3b T2).

ADR 0097: on the engine, code may run the one read a question plainly asks for before the model's
first round, recorded as a tool call of that turn, reads only. This module is the table of those
reads and the words that ask for them; `router.run_reads` runs what `picks` chose,
`specs.load_specs` refuses a table that names a tool it must not run.

**The allow shape (narrowed 2026-12-05, ADR 0097).** A read is picked only when the words are
wholly one known question, followed by nothing or by one day code resolves exactly (`_window`):
today or a part of it, tonight, tomorrow or a part of it, this week, or a weekday that is not
today's. A greeting, a filler word, a name and a comma, "tell me" or "show me" may open it, and
"please" or "thanks" close it, where the rule before the narrowing read with them (`_bare`,
`ReadRule.opens`/`closes`); a word a refusal keys on is never taken for a name ("Cancel, what's
on my calendar" reads nothing). Any other word left over (a past tense, a number, a month, a
holiday, "after", someone else's name, another domain's word, a clause that is not a question)
means no read, and the model answers with the same tool. Two asks joined by "and", ", and" or a
comma (`_JOINT`) read only when each is wholly a question of a different spec or a question of its
own left to the model that does not ask a read spec's subject again or reach for someone else's
("and what's on hers"); a day said outside the day's ask is the day read, a span ("until",
"by", "weeks") beside a day only a wide window reads refuses the sentence, and a read of today's
figure beside a day ask that reads another day is dropped (`picks`). Before five on his clock,
"tonight" and "tomorrow" read nothing. A car in a service ask is said as a car: the router cannot
see the household's cars. A thing he may afford is never a date ("lunch on the 5th") or taken back
("a coffee never mind"). No read runs when any word asks to change something, a name's place
included. A missed read costs one model round; a wrong one is a wrong answer the model gives with
confidence, so every doubtful sentence reads nothing. `tests/data/router_reads_misroutes.txt`
holds the sentences. The narrowing only takes reads away, with one difference kept: any whitespace
between words (two spaces, a tab, a line break) is made one space (`calm`), so such a sentence
reads what the rule before it read for the same words single-spaced. Code says an answer itself
only where the rule before it did. `tests/test_router_reads_no_widening.py` runs a generated
grammar, most of it spelled from this module's own patterns (`router_reads_grammar`), and fails on
any read, or answer said by code, that the rule before it (b5822c153) did not make for the same
words.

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
from dataclasses import dataclass
from datetime import date, timedelta

from agents.legion import flags, read_words, relay
from agents.legion.remember_ask import _LEAD as ADDRESS_LEAD
from agents.legion.remember_ask import _NAME_COMMA as NAME_COMMA
from agents.legion.remember_ask import _TAIL as COURTESY_TAIL
from agents.legion.speech_rules import VERBATIM_TOOLS
from assistant.read_through import THIRD_PARTY_TOOLS


class ReadRuleError(ValueError):
    pass


@dataclass(frozen=True)
class When:
    """The turn's own day and hour on his clock (the device's offset, else the household's zone:
    `turn._local_fact`)."""

    day: date
    hour: int


@dataclass(frozen=True)
class ReadRule:
    """`args(words, when)` returns the call's arguments when `words` (`calm`, one ask) are wholly
    the question this read answers, else None."""

    tool: str
    args: Callable[[str, When], dict | None]
    # Code says the read's whole answer (`read_words.WORDS`), with no model round, when it can.
    speaks: bool = False
    # Which ask it may claim (`picks`): any, only a whole utterance (ALONE), or the first or the
    # last of two (FIRST, LAST: a whole utterance too).
    where: str = "any"
    # Whether a greeting, a name or "tell me" may open its ask, and "please" or "thanks" close it
    # (`_bare`): only where the base's rule read with them.
    opens: bool = True
    closes: bool = True
    # Its read is today's figure: beside a day ask that reads another day it reads nothing.
    today: bool = False


ALONE, FIRST, LAST = "alone", "first", "last"


# Words that ask to change something: no read runs ahead of a write the person is asking for.
_ACTS = re.compile(
    r"\b(add|remind me|reminder to|set|cancel|delete|remove|move|mark|tick|put|create|log|"
    r"reschedule|update|save|book|swap|skip|start|finish|clear|push|share|send|tell|text|email|"
    r"(change|schedule) (a|an|my|the|it|that|this))\b"
)
# Two asks: "what do I have today and can I afford lunch" (`picks`).
_JOINT = re.compile(r",? and |, ")
# An ask no rule claims is the model's when it is a question of its own ("what's due today and
# how are my grades"); anything else ("and another member's", "also I need milk") may change the
# other ask.
_QUESTION = re.compile(
    r"(what|what's|whats|how|how's|when|when's|where|who|which|why|is|are|am|can|could|do|does|"
    r"did|will|would|should|any) \S+ \S+.*"
)
# An ask left to the model may not reach back into a read one ("and what about hers", "and
# what's on his": someone else's, the thing unsaid) or ask the read's own subject again ("and
# what does another member have", "and when do I see the dentist" beside his calendar): the read
# would be taken for its answer.
_REACHES_BACK = re.compile(r"(what|how) about .*|.* (\S+'s|hers|his|theirs|yours|ours)")
_SUBJECT = {
    "day": re.compile(
        r"\b(due|overdue|calendar|schedule|agenda|have|has|homework|assignments?|reminders?"
        r"|to-?do|meetings?|appointments?|events?|busy|free|see|seeing|meet)\b|^(when|what time) "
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
# A span to a day ("until Christmas", "by Friday"): the base refused the whole sentence on one when
# it read a day only through its window (`picks`).
_SPAN = re.compile(r"\b(before|after|until|till|by|weeks)\b")
_END = re.compile(r"[?.!]+$")
# "Tell me" and "show me" open an ask (`_bare`); "tell" anywhere else is an act.
_TELL_ME = re.compile(r"^(tell|show) me ")
# A word a refusal keys on is never a name and a comma (`_bare`): an act ("Cancel, what's on my
# calendar"), a day, a span ("Before, ..."), or someone else's ("Mia's, ...").
_NOT_A_NAME = re.compile(
    "|".join(
        (
            _ACTS.pattern,
            _DAY_WORD.pattern,
            _SPAN.pattern,
            r"\bsince\b",
            r"'s\b|\b(hers|his|theirs|yours|ours)\b",
        )
    )
)


def calm(text: str) -> str:
    """Lower case, a curly apostrophe made straight, any whitespace made one space, end marks
    dropped."""
    words = " ".join((text or "").lower().replace("\N{RIGHT SINGLE QUOTATION MARK}", "'").split())
    return _END.sub("", words).strip()


# ---- the day -------------------------------------------------------------------------------
_WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
_WEEKDAY = "(" + "|".join(_WEEKDAYS) + ")"
_TODAY_WORDS = (
    "today",
    "this morning",
    "this afternoon",
    "this evening",
    "the day",
    "the rest of the day",
    "the rest of today",
)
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
    r"|tomorrow (morning|afternoon|evening|night)|the (rest of (the day|today)|day))"
)
# The school asks the base read with a day: "due today" and "due tomorrow", as said.
_BARE_TODAY_OR_TOMORROW = r"today|tomorrow"
# A weekday, or a part of it: its whole day is read.
_WEEKDAY_SAID = r"(this (coming )?)?" + _WEEKDAY + r"( (morning|afternoon|evening|night))?"
_ANY_DAY = r"((for|on) )?(today|tonight|tomorrow|this (morning|afternoon|evening)" + (
    r"|tomorrow (morning|afternoon|evening|night)|the (rest of (the day|today)|day)|this week|"
    + _WEEKDAY_SAID
    + ")"
)
_A_WEEK_DAY = r"((for|on) )?(this week|" + _WEEKDAY_SAID + ")"
# A day code says the answer for, and a follow-up's day: the words they were built on.
_SPOKEN_DAY = r"(today|tonight|tomorrow|this week|(on )?" + _WEEKDAY + ")"
_FOLLOW = re.compile(r"(and|what about|how about) (.+)")
_FOLLOW_DAY = r"((for|on) )?(today|tonight|tomorrow|this week|" + _WEEKDAY + ")"


def _window(said: str, when: When, days: str) -> dict | None:
    """The one day `said` names, resolved exactly, when `days` takes it: today (or a part of it),
    tonight, tomorrow (or a part of it), this week (today and the six days after it: the model's
    own reading, recorded twice in voice21) or a weekday that is not today's (the next one). None
    for anything else, a weekday that is today's, and "tonight" or "tomorrow" in the small hours."""
    if not re.fullmatch(days, said):
        return None
    day = re.sub(r"^(for|on) ", "", said)
    if re.fullmatch(_WEEKDAY_SAID, day):
        day = re.search(_WEEKDAY, day).group(0)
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
    said, or None when it must name one; `dated`: a day may follow it, else nothing may; `days`:
    the days it takes, when fewer than its rule's."""

    form: str
    bare: str | None
    dated: bool = True
    days: str | None = None


_ask = _Ask


_WHATS = r"what('s| is|s)"
_CAL = r"(calendar|schedule|agenda)"
# His calendar, and nothing but a day after it (no day: today).
# "Whats on" with no apostrophe only before "my": the base read "my calendar", not "the calendar".
_CALENDAR = _ask(
    r"(what('s| is) on (my|our|the)|whats on my) "
    + _CAL
    + r"|(is there |do i have )?anything on my "
    + _CAL
    + r"|is my "
    + _CAL
    + r" free"
    + r"|(can you )?(check|read me|read) my "
    + _CAL
    + r"|"
    + _WHATS
    + r" my (schedule|agenda)"
    + r"|my "
    + _CAL
    + r"|("
    + _WHATS
    + r"|what does) my (day|schedule|calendar|agenda) look(ing)? like",
    "today",
)
# "What do I have" alone could be dinner or the pantry: the day must be named.
_HAVE = _ask(
    r"what do i have( going on| scheduled| planned)?|what have i got( on| going on)?", None
)
_MEETINGS = _ask(r"(any|what) (meetings|appointments|events)( do i have)?", None)
_DUE = _ask(_WHATS + r" due|what do i have due|(is |do i have )?anything due", "today")
# The due asks code says the answer to: the words that rule was built on.
_SAID_DUE = _ask(_WHATS + r" due|what do i have due|(is )?anything due", "today")
# Overdue work, and nothing after it but "today".
_OVERDUE = _ask(r"(is )?anything overdue|" + _WHATS + r" overdue", "today", days="today")
# The overdue asks code says the answer to: the base's, with no "whats".
_SAID_OVERDUE = _ask(r"(is )?anything overdue|what('s| is) overdue", "today", days="today")
# An ask that names school: read, never said by code; the day must be named.
_SCHOOL = _ask(
    _WHATS + r" due for school|what homework is due|any (assignments|homework) due", None
)
# The same, read without wide reads: "what's due for school" with today or tomorrow; the homework
# and assignment asks with "today" or "tomorrow" bare after them (the base's "due today").
_SCHOOL_NARROW = (
    _ask(_WHATS + r" due for school", None),
    _ask(
        r"what homework is due|any (assignments|homework) due", None, days=_BARE_TODAY_OR_TOMORROW
    ),
)
_HOMEWORK_OVERDUE = _ask(r"what homework is overdue", "today", dated=False)


def _calendar(asks: tuple[_Ask, ...], days: str) -> Callable[[str, When], dict | None]:
    """The calendar read when `words` are wholly a form in `asks` and the day said after it
    (`days` takes it), or the form's bare day."""

    patterns = [
        (
            re.compile(
                f"(?:{ask.form})" + (f"(?: (?P<day>{ask.days or days}))?" if ask.dated else "")
            ),
            ask,
        )
        for ask in asks
    ]

    def args(words: str, when: When) -> dict | None:
        for pattern, ask in patterns:
            match = pattern.fullmatch(words)
            said = match and (match.groupdict().get("day") or ask.bare)
            window = _window(said, when, ask.days or days) if said else None
            if window:
                return window
        return None

    return args


def follow_up_day(words: str, when: When) -> dict | None:
    """The calendar read for a plain day follow-up ("and tomorrow?", "what about Friday"); the
    router asks only after a day turn whose one read was the calendar (`router.decide`)."""
    match = _FOLLOW.fullmatch(words)
    return _window(match.group(2), when, _FOLLOW_DAY) if match else None


# ---- the other reads: whole questions -------------------------------------------------------
# What a thing he may afford is never: a day, a time, a month, a season or a holiday (the read is
# today's figure: "a trip in June" is not today's), "to" a deed ("afford to miss the gym"), or a
# clause. "Tonight" or "today" may end it ("dinner tonight"): that is today's figure.
_NOT_AN_OBJECT = frozenset(
    "to if when after before until till by since today tonight tomorrow yesterday morning "
    "afternoon evening night week weekend month year days weeks months years next last later "
    "soon time ago january february march april may june july august september october november "
    "december spring summer fall autumn winter christmas thanksgiving easter halloween".split()
    + list(_WEEKDAYS)
    # Words that take the ask back or turn it round ("a coffee never mind", "a coffee not").
    + "not never nevermind nope wait kidding".split()
)
# A date: "on the 5th", "on dec 5", "on the fifth", "the 5th"; never a count ("on 2 cards").
_DATED = re.compile(
    r"\b(on|the) \d+(st|nd|rd|th)\b|\bon (the \d|(jan|feb|mar|apr|jun|jul|aug|sept?|oct|nov|dec)\b"
    r"|the (first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth"
    r"|\w+teenth|twentieth|thirtieth)\b)"
)
# What may end the thing he may afford and leave it today's: "dinner tonight", "lunch or not".
_TODAY_AFTER = re.compile(r"( or not)?( (today|tonight))?( or not)?$")
_OBJECT_WORD = re.compile(r"[a-z0-9$][a-z0-9$.'-]*")
_MAX_OBJECT_WORDS = 4


def _object(said: str | None) -> bool:
    words = (said or "").split()
    return (
        len(words) <= _MAX_OBJECT_WORDS
        and not _DATED.search(said or "")
        and all(_OBJECT_WORD.fullmatch(w) and w not in _NOT_AN_OBJECT for w in words)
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
    return {} if _object(_TODAY_AFTER.sub("", said or "")) else None


def _whole(form: str) -> Callable[[str, When], dict | None]:
    """An empty read when `words` are wholly `form`."""
    pattern = re.compile(form)

    def args(words: str, when: When) -> dict | None:
        return {} if pattern.fullmatch(words) else None

    return args


# The next service of every car: the read lists each. A car is said as a car ("my truck"): the
# router cannot see which cars the household has, so a name ("the Ranger") reads nothing, as does
# anything else with a service ("the dishwasher").
_A_CAR = r"(my|our|the) (car|truck|vehicle|suv)s?"
_SERVICE = (
    r"when('s| is) (my|our|the) next service( due)?|what('s| is) (my|our|the) next service"
    r"|when('s| is) my (next )?oil change( due)?|when do (i|we) need (an|my next) oil change"
    r"|(when is|is) " + _A_CAR + r" due for (a )?service"
    r"|(is )?(any )?(service|maintenance) due( on " + _A_CAR + r")?|what maintenance is due"
    r"|what maintenance (cars|vehicles) do (i|we) have on file"
)


_WORKOUT = (
    r"what('s| is) my workout( today)?|(what('s| is) )?(today's|todays) workout"
    r"|what am i training today"
)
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

_DAY = _calendar(
    (_CALENDAR, _HAVE, _DUE, _OVERDUE, *_SCHOOL_NARROW, _HOMEWORK_OVERDUE), _TODAY_OR_TOMORROW
)


# Keyed by the specialist that holds the tool; a spec's rules are tried in order and the first that
# claims an ask is its read (`picks`).
READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (ReadRule("read_calendar", _DAY),),
    "money": (ReadRule("safe_to_spend", _money, today=True),),
    "fleet": (ReadRule("next_service", _whole(_SERVICE)),),
    "body": (
        ReadRule("get_todays_workout", _whole(_WORKOUT), where=LAST, today=True, closes=False),
        ReadRule("get_weight_trend", _whole(_WEIGHT), where=LAST, today=True, closes=False),
    ),
    "concierge": (ReadRule("list_memories", _whole(_MEMORIES)),),
}


# With LEGION_AGENTS_WIDE_READS on, a spec's rules are these (each list holds the spec's `READS`
# rules, so nothing it picked before is lost). Order is the choice: a rule that speaks comes before
# the same ask read for the model.
FOLLOW_UP = ReadRule("read_calendar", follow_up_day)
# A wide rule that reads only the words of its ask, with nothing to open or close them.
_SOLE = {"where": ALONE, "opens": False, "closes": False}
WIDE_READS: dict[str, tuple[ReadRule, ...]] = {
    "day": (
        ReadRule("read_list", _whole(_LIST), speaks=True, **_SOLE),
        ReadRule(
            "read_calendar",
            _calendar((_SAID_DUE, _SAID_OVERDUE), _SPOKEN_DAY),
            speaks=True,
            **_SOLE,
        ),
        ReadRule(
            "read_calendar", _calendar((_DUE, _OVERDUE, _HOMEWORK_OVERDUE), _ANY_DAY), opens=False
        ),
        # The base read a school ask with any day only when the sentence opened with it.
        ReadRule("read_calendar", _calendar((_SCHOOL,), _ANY_DAY), where=FIRST, opens=False),
        *READS["day"],
        ReadRule("read_calendar", _calendar((_CALENDAR, _HAVE, _MEETINGS), _A_WEEK_DAY)),
    ),
    "money": (
        *READS["money"],
        ReadRule("monthly_spend", _whole(_MONTH_SPEND), **_SOLE),
        ReadRule("budgets", _whole(_BUDGETS), **_SOLE),
        ReadRule("list_pending_transactions", _whole(_PENDING), **_SOLE),
        ReadRule("net_worth", _whole(_NET_WORTH), **_SOLE),
        ReadRule("runway", _whole(_RUNWAY), **_SOLE),
        ReadRule("cash_flow", _whole(_CASH_FLOW), **_SOLE),
    ),
    "fleet": READS["fleet"],
    "body": (
        *READS["body"],
        ReadRule("list_goals", _whole(_GOALS), **_SOLE),
    ),
    "concierge": (
        *READS["concierge"],
        ReadRule("list_memories", _whole(_MEMORY), **_SOLE),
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
    claimed by the first rule of a spec in `domains` that may claim it, or two joined (`_JOINT`),
    each claimed by a different spec or a question of its own left to the model, one claimed at
    least. Nothing when a word asks to change something, a part is neither, a day said outside
    the day's own ask is not the day it reads, or a span sits beside a day only a wide window
    reads."""
    opened, words, closed = _bare(calm(transcript))
    if _ACTS.search(words):
        return ()
    asks = _JOINT.split(words)
    if len(asks) > 2:
        return ()
    claimed: dict[str, tuple[ReadRule, dict, str]] = {}
    left: list[str] = []
    for i, ask in enumerate(asks):
        where = ALONE if len(asks) == 1 else FIRST if i == 0 else LAST
        frame = (opened and i == 0, closed and i == len(asks) - 1)
        found = _claim(domains, ask, when, where, frame)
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
        same = _same_day(day[1], day[2], when) if day else frozenset()
        others = left + [ask for name, (_r, _a, ask) in claimed.items() if name != "day"]
        if any(w.group(0) not in same for ask in others for w in _DAY_WORD.finditer(ask)):
            return ()
        # A day only a wide window reads (`_DAY` reads another or none for these words): the base's
        # window refused the whole sentence for a span beside it.
        if day and day[1] != _DAY(day[2], when) and any(_SPAN.search(a) for a in others):
            return ()
        today = when.day.isoformat()
        if day and day[1] != {"from": today, "to": today}:
            claimed = {name: c for name, c in claimed.items() if name == "day" or not c[0].today}
    return tuple(claimed[name][:2] for name in domains if name in claimed)


def _bare(words: str) -> tuple[bool, str, bool]:
    """`words` without what may open or close an ask and changes nothing, and whether each was
    there: a greeting or a filler word, a name and a comma (`remember_ask`'s own: the router knows
    no companion's name) and "tell me" or "show me" open it; "please" or "thanks" close it. The
    name is the one word not from a fixed list, so a word a refusal keys on stays (`_NOT_A_NAME`):
    "Friday, what's due" and "Cancel, what's on my calendar" are refused whole."""
    bare = ADDRESS_LEAD.sub("", words)
    name = NAME_COMMA.match(bare)
    if name and not _NOT_A_NAME.search(name.group(0)):
        bare = ADDRESS_LEAD.sub("", bare[name.end() :])
    bare = _TELL_ME.sub("", bare)
    opened = bare != words
    closed = COURTESY_TAIL.search(bare) is not None
    return opened, COURTESY_TAIL.sub("", bare).strip(), closed


def _claim(domains, ask: str, when: When, where: str, frame: tuple[bool, bool]):
    """The first rule of a spec in `domains` that may claim `ask` at `where`, opened and closed as
    `frame` says (`_bare`), and does."""
    opened, closed = frame
    for name in domains:
        for rule in rules_for(name):
            if rule.where not in ("any", where) and not (where == ALONE and rule.where != ALONE):
                continue
            if (opened and not rule.opens) or (closed and not rule.closes):
                continue
            args = rule.args(ask, when)
            if args is not None:
                return name, rule, args
    return None


def _same_day(args: dict, ask: str, when: When) -> frozenset[str]:
    """The day words that name the one day `args` reads (today's or tomorrow's), else none; none
    when `ask` names it by its weekday ("Friday" and "tomorrow" are two days said)."""
    if "from" not in args or args["from"] != args["to"] or re.search(_WEEKDAY, ask):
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
