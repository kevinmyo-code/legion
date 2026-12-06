"""A generated grammar of spoken asks for the engine's router reads (ADR 0097).

Two halves. The hand-written rows: every day form times every day phrase; the money, service, body
and memory asks alone, with a day and beside another ask; two asks joined both ways round in both
orders; a greeting, a name, "tell me" or "please" around them; every word a refusal keys on where a
name and a comma go, alone and after a greeting; the openers and closers of speech, and both at
once; writes beside a read; someone else; runs of space; follow-ups after a calendar read; the small
hours; and the classes review round 3 found (`_reviewed`). The spelled rows (`derived_rows`), read
off `router_reads` itself: every string each rule's patterns take (`spellings`: every alternation
branch, so every "what's", "what is" and "whats" with every determiner), crossed with the days,
openers, closers, end marks and joints the module takes, and every word a refusal keys on (the
module's and the base's, `BASE_KEYS`) in each slot that takes free words: a name, an ask left to
the model, a thing he may afford, a follow-up, after an ask. A branch added to a pattern is a row
the day it lands.

`tests/test_router_reads_no_widening.py` runs each row through `router.decide` and compares it with
the base's picks for the same row (`data/router_reads_base_picks.txt`, written by
`tools/router_reads_base_snapshot.py`).

What the spelled rows do not hold, said so its existence is not taken for proof: two refused words
in one slot; a chain of more than one opener from a sample; a name that is not a refused word;
a day of a form crossed with a weekday other than Thursday or Friday (each weekday is said with one
form of each ask); and a new rule shaped unlike `_calendar`, `_whole` or `_money` (`_asks` raises).

Spellings `spellings` gets wrong without raising, so a pattern using one is tested less than it
looks: one character repeated with a minimum above one (`x{2,3}`) is spelled once, which the
pattern does not match; `\\W` is taken for an open piece and spelled from `fill`; a range in a
class is spelled by its first character only; a repeated group of more than six spellings is
spelled once, never twice; and `+` on one character is spelled once, never twice.

Every sentence is invented. The day is a Thursday.
"""

from __future__ import annotations

import hashlib
import inspect
import itertools
import json
import re
from re import _constants as sre
from re import _parser

TODAY = "2026-12-03"

DAY_FORMS = (
    "what's on my calendar",
    "what is on my schedule",
    "whats on my agenda",
    "what's on the calendar",
    "what's on our calendar",
    "is there anything on my calendar",
    "do i have anything on my schedule",
    "check my calendar",
    "can you read me my calendar",
    "read my agenda",
    "what's my schedule",
    "what is my agenda",
    "what's my day look like",
    "what does my calendar look like",
    "what's my schedule looking like",
    "my calendar",
    "what do i have",
    "what have i got",
    "what have i got on",
    "what do i have going on",
    "what do i have scheduled",
    "what do i have planned",
    "any meetings",
    "what appointments",
    "any events do i have",
    "what meetings do i have",
    "what's due",
    "what is due",
    "whats due",
    "what do i have due",
    "is anything due",
    "do i have anything due",
    "anything due",
    "is anything overdue",
    "what's overdue",
    "what's due for school",
    "what homework is due",
    "any assignments due",
    "any homework due",
    "what homework is overdue",
    "what's going on",
    "what's scheduled",
    "is my calendar free",
    "anything on my calendar",
)
DAYS = (
    "",
    "today",
    "tonight",
    "tomorrow",
    "this morning",
    "this afternoon",
    "this evening",
    "tomorrow morning",
    "tomorrow afternoon",
    "tomorrow evening",
    "tomorrow night",
    "this week",
    "monday",
    "thursday",
    "friday",
    "sunday",
    "this friday",
    "this monday",
    "next friday",
    "yesterday",
    "this weekend",
    "the day after tomorrow",
    "in two days",
    "tomorrow at noon",
    "tonight after work",
    "the rest of the day",
    "today today",
    "for chemistry",
    "the rest of today",
    "the day",
    "friday morning",
    "friday night",
    "thursday morning",
    "this coming friday",
    "this coming thursday",
    "monday afternoon",
    "uh friday",
)
DAYS = DAYS + tuple(f"{p} {d}" for p in ("for", "on") for d in DAYS[1:17])
DAYS = DAYS + ("for the day", "for the rest of today", "on friday morning")

OTHERS = (
    # money
    "can i afford lunch",
    "can i afford dinner tonight",
    "can i afford lunch today",
    "can i afford a trip in june",
    "can i afford it this summer",
    "can i afford christmas",
    "can i afford a new car in march",
    "can i afford to eat out tonight",
    "can we afford it",
    "what's safe to spend",
    "how much can i spend",
    "how much can i spend today",
    "am i ok to spend 20",
    "can i afford lunch tomorrow",
    "can i afford a day off",
    # service
    "when is my next service",
    "when is our next service",
    "is any maintenance due",
    "is my car due for service",
    "is the Roomba due for service",
    "is the Civic due for service",
    "when is my next oil change",
    "what maintenance is due",
    "is any service due on my car",
    "is the truck due for service",
    "when is my next oil change on the Civic",
    "is the AC due for service",
    # body
    "what's my workout",
    "what's my workout today",
    "today's workout",
    "what's today's workout",
    "how's my weight",
    "am i losing weight",
    "what's my weight trend",
    "what's my workout tomorrow",
    "how's my weight this week",
    # memory
    "what do you remember about me",
    "what do you know about me",
    # wide reads
    "what reminders do i have",
    "what's on my to-do list",
    "how much have i spent this month",
    "what's my budget looking like",
    "what's my net worth",
    "what's my runway",
    "what's my cash flow",
    "what are my goals",
    "what's in my memory",
    # the model's own
    "how are my grades",
    "is it going to rain",
    "what time is it",
    "when do i see the dentist",
    "what's on Mia's",
    "what's on hers",
    "what's on his",
    "what does Mia have",
    "what about Mia's",
    "when is my dentist appointment",
)
PAIR_DAY_FORMS = (
    "what's on my calendar",
    "what do i have",
    "what's due",
    "what homework is due",
    "any assignments due",
    "is anything overdue",
    "what's on the calendar",
)
PAIR_DAYS = (
    "",
    "today",
    "tonight",
    "tomorrow",
    "this afternoon",
    "friday",
    "this week",
    "for today",
    "for tomorrow",
)
JOINTS = (" and ", ", and ", ", ")
PREFIXES = (
    "hey ",
    "hey, ",
    "okay ",
    "okay, ",
    "ok ",
    "Alfred, ",
    "alfred ",
    "hey alfred ",
    "Mia, ",
    "Friday, ",
    "please ",
    "so ",
    "um ",
    "and ",
    "no ",
    "tell me ",
    "show me ",
    "can you tell me ",
    "could you show me ",
    "tell Mia ",
    "just ",
    "actually ",
)
SUFFIXES = (
    " please",
    ", please",
    " thanks",
    ", thanks",
    " thank you",
    ", thank you",
    " Alfred",
    ", Alfred",
    " for me",
    " again",
    " okay",
)
DECORATED_DAYS = ("", "today", "tomorrow", "friday", "this friday", "tonight")
FOLLOW_OPENERS = ("and", "what about", "how about", "and for", "and on")
FOLLOW_PREVIOUS = ("read_calendar", "read_calendar,safe_to_spend", "read_list")

# One ask each rule reads, plain: the opener, closer, act and spacing rows are built on these.
CORE = (
    "what's on my calendar today",
    "what do i have tomorrow",
    "what's due today",
    "any homework due today",
    "what's on my schedule",
    "what's overdue",
    "what's on my calendar this week",
    "what do i have friday",
    "can i afford a coffee",
    "how much can i spend",
    "when's my next service",
    "is my car due for service",
    "what's my workout",
    "how is my weight",
    "what do you remember about me",
    "what reminders do i have",
    "what's my net worth",
)
# A word a refusal keys on, said where a name and a comma go: the base's acts, the engine's own,
# spans, and someone else's.
REFUSED_WORDS = (
    "add", "set", "cancel", "delete", "remove", "move", "mark", "tick", "put", "create", "log",
    "reschedule", "update", "save", "book", "swap", "skip", "start", "finish", "clear", "push",
    "share", "send", "tell", "text", "email", "before", "after", "until", "till", "by", "since",
    "weeks", "mia's", "hers",
)  # fmt: skip
REFUSED_OPENERS = ("{W}, ", "okay {w}, ", "hey, {w}, ", "{w}, okay ", "{W}, tell me ", "um {w}, ")
OPENERS = (
    "hey there ", "hi ", "hi alfred, ", "yo ", "alright, ", "well ", "oh ", "uh ", "right, ",
    "so um ", "okay so ", "can you ", "could you ", "would you ", "will you ", "i need you to ",
    "i want you to ", "i'd like you to ", "please just ", "Jarvis, ", "Mom, ", "Honey, ",
    "Kevin, ", "Tom, ", "Wait, ", "No, ", "Stop, ", "Remind, ", "Okay so, ", "so tell me ",
    "now tell me ", "tell us ", "show us ", "tell him ", "tell her ", "tell Tom ", "ask Mia ",
    "remind me ", "remember ", "tell me again ", "tell me about ", "show me how ", "let me know ",
    "tell me, ", "show me, ", "hey tell me ", "ok tell me ", "please tell me ", "text Mia ",
    "tell Mia, ", "Mia ", "hey Mia, ", "Alfred tell me ", "so, ", "also ", "and also ",
    "hey hey ", "okay okay ", "um, ", "uh, ", "just tell me ", "quick question, ", "question: ",
    "real quick ", "hello, ", "good morning, ", "Today, ", "Tomorrow, ", "Monday ", "tell me if ",
    "tell me what ", "tell me when ", "i wonder ", "do you know ", "forget it, ", "never mind, ",
    "not ", "don't tell me ", "don't ", "never ", "pretend ", "imagine ", "if ", "what if ",
    "when ", "before ", "after ", "until ",
)  # fmt: skip
CLOSERS = (
    ", never mind", " never mind", ", not", " not", ", or not", ", right", " right", ", ok",
    " ok", ", okay", " for me please", " please thanks", ", thank you so much", " thanks alfred",
    " for Mia", " for my wife", ", for Tom", " for her", " instead", " too", " as well",
    " again please", " though", " anyway", ", I mean tomorrow", ", I mean Friday", " or tomorrow",
    " and tomorrow", ", wait no", " for me okay", ", please and thank you", " ok thanks",
    " please?", " thanks!", ", please.", "?", "!", "...", " pls", " okay thanks", ", for me",
    " then", " first", " again", " last week", " yesterday", " next week",
    ", please, never mind", " lol", " or what", " or something", ", if you can", " later",
    " tonight please", " tomorrow please", " mia", ", Mia", " for kevin", " please mia",
)  # fmt: skip
# Writes, said alone after a greeting and beside a read.
WRITES = (
    "add lunch at noon", "cancel my 3pm", "move the dentist to friday", "invite tom",
    "pay the electric bill", "buy eggs", "note that", "drop the gym", "postpone lunch",
    "schedule lunch tomorrow", "set a timer", "put it on the list", "change lunch to 1",
    "text tom", "book a table", "save it", "delete it", "can you cancel the dentist",
    "could you invite tom", "would you add milk",
)  # fmt: skip
GREETINGS = ("hey, ", "hi alfred, ", "okay, ", "Alfred, ", "um ", "so ", "please ", "Mia, ")
PEOPLE = ("Mia", "Tom", "mom", "my wife", "her", "them", "alfred", "Kevin")


def _join(*parts: str) -> str:
    return " ".join(p for p in parts if p)


# ---- spellings: every string a router-read pattern takes -------------------------------------
# The hand-written rows above are samples, and three review rounds each found a widening in a class
# they did not hold. The rows below are derived from the head's own patterns instead: every form
# of every rule, every day, opener, closer and joint the module takes, crossed with each other and
# with every word a refusal keys on, here or in the base. A branch added to a pattern is a row here
# the day it lands (the grammar's fingerprint moves, so the snapshot must be written again).

# The phrases the base's whole-sentence searches keyed on (b5822c153's `_ACTS`, `_ASKS_DAY`,
# `_TODAY`, `_TOMORROW`, `_OTHER_DAY`, `_ASKS_MONEY`, `_ASKS_SERVICE`, the body and memory asks,
# `_DUE_OPENERS`, `_SCHOOL_OPENERS`, the meetings ask and `_NOT_A_WINDOW`; its other wide asks
# matched only a whole sentence, so a word in a slot never met them). The base is fixed, so they
# are copied once: a word in a free slot (a name, an ask left to the model, a thing he may afford,
# a follow-up) is where the head and the base part.
BASE_KEYS = (
    r"add|remind me|reminder to|set|cancel|delete|remove|move|mark|tick|put|create|log|"
    r"reschedule|update|save|book|(change|schedule) (a|an|my|the|it|that|this)",
    r"what do i have|what have i got|what('s| is) due|whats due|anything due|due today|"
    r"due tomorrow|overdue|what('s| is) on|what('s| is) (my )?(calendar|schedule|agenda)|"
    r"my (day|schedule|calendar|agenda)",
    r"today|tonight|tomorrow|this week",
    r"yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|weekend|month|"
    r"next|last|later|\d",
    r"can i afford|afford|safe to spend|can i spend|how much (can|could) i spend|"
    r"am i (ok|okay|good) to spend",
    r"service due|next service|due for (a )?service|maintenance|oil change",
    r"what('s| is) my workout( today)?|(today's|todays) workout|what am i training today",
    r"how('s| is) my weight|(my )?weight trend|am i (losing|gaining) weight",
    r"what do you (remember|know) about me",
    r"what do i have due|(is )?anything (due|overdue)|what('s| is) overdue",
    r"what homework is (due|overdue)|any (assignments|homework) due",
    r"(any|what) (meetings|appointments|events)",
    r"weeks|year|before|after|until|till|by",
)
# A plain word in a free slot, and a person: what the slot holds when nothing is refused.
PLAIN_WORDS = ("lunch", "mia")
# His day is a Thursday: one weekday that is today's and one that is not stand for all seven where
# a form is crossed with its days; every weekday is still said with one form of each ask.
SAMPLE_WEEKDAYS = frozenset({"thursday", "friday"})
_WEEKDAY_NAMES = frozenset("monday tuesday wednesday thursday friday saturday sunday".split())
# A day ask beside a word in a free slot: one of each kind it may read.
SLOT_DAYS = ("today", "tomorrow", "this week", "friday")
CLOCKS = ("02:00", "23:30")
PREVIOUS = ("read_calendar", "read_list", "read_calendar,safe_to_spend")


def spellings(pattern: str, fill: tuple[str, ...] = ("mia",)) -> list[str]:
    """Every string `pattern` matches, sorted: each alternation branch, each optional part with
    and without, a repeat once (and twice for a piece of six spellings or fewer; a class of
    characters as each one and each ordered pair), a digit as "5", a space as one. An open piece
    (`.+`, `\\S+`, a negated class) is each of `fill`. Anything else raises: a pattern the grammar
    cannot spell is a pattern it does not test."""

    def seq(items) -> list[str]:
        out = [""]
        for op, av in items:
            alts = node(op, av)
            out = [a + b for a in out for b in alts]
        return out

    def chars(items) -> list[str] | None:
        """The characters a class takes, or None when it is open."""
        out = []
        for op, av in items:
            if op is sre.NEGATE:
                return None
            if op is sre.LITERAL:
                out.append(chr(av))
            elif op is sre.RANGE:
                out.append(chr(av[0]))
            elif op is sre.CATEGORY and av in _CATEGORY:
                out.append(_CATEGORY[av])
            else:
                return None
        return out

    _CATEGORY = {
        sre.CATEGORY_DIGIT: "5",
        sre.CATEGORY_SPACE: " ",
        sre.CATEGORY_WORD: "x",
    }

    def one(op, av) -> list[str] | None:
        """A single-character node's spellings, or None when it is open."""
        if op is sre.LITERAL:
            return [chr(av)]
        if op is sre.IN:
            return chars(av)
        if op is sre.CATEGORY:
            return chars([(op, av)])
        if op in (sre.ANY, sre.NOT_LITERAL):
            return None
        raise LookupError

    def node(op, av) -> list[str]:
        if op is sre.AT:
            return [""]
        if op is sre.SUBPATTERN:
            return seq(av[-1])
        if op is sre.BRANCH:
            return [s for branch in av[1] for s in seq(branch)]
        if op in (sre.MAX_REPEAT, sre.MIN_REPEAT, sre.POSSESSIVE_REPEAT):
            low, high, sub = av
            single = None
            if len(sub) == 1:
                try:
                    single = one(*sub[0])
                except LookupError:
                    single = False
                if single is None:
                    return [""] * (low == 0) + list(fill)
            if single:
                pairs = [a + b for a in single for b in single if a != b] if high > 1 else []
                return [""] * (low == 0) + single + pairs
            once = seq(sub)
            counts = sorted({low, max(low, 1)} | ({2} if len(once) <= 6 and high >= 2 else set()))
            out = []
            for n in counts:
                parts = [""]
                for _ in range(n):
                    parts = [a + b for a in parts for b in once]
                out += parts
            return out
        try:
            single = one(op, av)
        except LookupError:
            raise ValueError(f"spellings: cannot spell {op} in {pattern!r}") from None
        return list(fill) if single is None else single

    return sorted(set(seq(_parser.parse(pattern))))


class _Ask:
    """One ask a rule claims: its form's spellings, the days said after it (none when it takes no
    day), and whether it reads with no day said."""

    def __init__(self, forms, days, bare):
        self.forms, self.days, self.bare = forms, days, bare

    def core(self) -> str:
        return self.forms[0] if self.bare or not self.days else _join(self.forms[0], self.days[0])


def _module():
    # Imported here, never at the top: the snapshot tool imports this file into the base's tree for
    # `reads_of`, where `router_reads` is the base's.
    from agents.legion import router_reads

    return router_reads


def _rules():
    rr = _module()
    for table in (rr.READS, rr.WIDE_READS):
        for rules in table.values():
            yield from rules


def _asks(fill: tuple[str, ...]) -> list[_Ask]:
    """Every ask of every rule, read off the rule itself: a `_calendar` rule's forms and days, a
    `_whole` rule's form, and every pattern a rule's own function names (`_money`), its open part
    said as each of `fill`. A rule shaped any other way raises: add it here."""
    out, seen = [], set()
    for rule in _rules():
        fn = rule.args
        held = (c.cell_contents for c in fn.__closure__ or ())
        cells = dict(zip(fn.__code__.co_freevars, held, strict=True))
        found = []
        if "patterns" in cells:
            for _pattern, ask in cells["patterns"]:
                days = spellings(ask.days or cells["days"]) if ask.dated else []
                found.append((ask.form, tuple(days), ask.bare is not None or not ask.dated))
        elif "pattern" in cells:
            found.append((cells["pattern"].pattern, (), True))
        else:
            named = [fn.__globals__.get(n) for n in fn.__code__.co_names]
            found += [(p.pattern, (), True) for p in named if isinstance(p, re.Pattern)]
        if not found:
            raise ValueError(f"router_reads_grammar cannot read rule {rule.tool} {fn.__name__}")
        for form, days, bare in found:
            if (form, days, bare) not in seen:
                seen.add((form, days, bare))
                out.append(_Ask(spellings(form, fill), list(days), bare))
    return out


def vocabulary() -> list[str]:
    """Every word and phrase a refusal keys on, the base's and the head's, and two plain words."""
    rr = _module()
    patterns = [
        *BASE_KEYS,
        rr._ACTS.pattern,
        rr._DAY_WORD.pattern,
        rr._NOT_A_NAME.pattern,
        rr._REACHES_BACK.pattern,
        rr._DATED.pattern,
        *(p.pattern for p in rr._SUBJECT.values()),
    ]
    words = {w for p in patterns for w in spellings(p) if w.strip()}
    words |= set(rr._NOT_AN_OBJECT) | set(PLAIN_WORDS)
    return sorted(w.strip() for w in words)


def _sample_days(days) -> list[str]:
    return [d for d in days if not (set(d.split()) & _WEEKDAY_NAMES - SAMPLE_WEEKDAYS)]


def derived_rows() -> list[tuple[str, dict]]:
    rr = _module()
    words = vocabulary()
    asks = _asks(PLAIN_WORDS[1:])
    every_day = sorted({d for a in asks for d in a.days} | set(spellings(rr._FOLLOW_DAY)))
    dated = [a for a in asks if a.days]
    cores = sorted({a.core() for a in asks})
    out: list[tuple[str, dict]] = []

    # Every form of every ask, with no day, with each day it takes, and with days it does not.
    foreign = ("today", "tomorrow", "friday", "this week", "next week", "yesterday")
    for a in asks:
        days = _sample_days(a.days) if a.days else foreign
        out += [(_join(f, d), {}) for f in a.forms for d in ("", *days)]
    # Every form again with its open part (a thing he may afford) said as each day and each word.
    out += [(f, {}) for a in _asks(tuple(words) + tuple(every_day)) for f in a.forms]
    # Every day any rule takes, after one form of each ask; his small hours and his late night.
    for a in dated:
        out += [(_join(a.forms[0], d), {}) for d in every_day]
        late = [d for d in every_day if "tonight" in d or "tomorrow" in d]
        out += [(_join(a.forms[0], d), {"at": t}) for d in late for t in CLOCKS]
    # The contractions: "what's", "what is" and "whats" (and when, how, where) in every form.
    for a in asks:
        out += [(s, {}) for f in a.forms for s in _contractions(f)]
    # Any whitespace where one space goes: each row's single-spaced twin is a row too (`rows`).
    gaps = ("  ", "\t", "\n", " \t ")
    out += [(c.replace(" ", g, 1), {}) for c in cores for g in gaps]

    # What may open or close an ask: each spelling alone around every core, then together.
    leads = spellings(rr.ADDRESS_LEAD.pattern)
    tells = spellings(rr._TELL_ME.pattern)
    tails = spellings(rr.COURTESY_TAIL.pattern)
    ends = spellings(rr._END.pattern)
    for c in cores:
        out += [(lead + c, {}) for lead in leads + tells]
        out += [(c + tail, {}) for tail in tails + ends]
    for lead, name, tell, tail, end in itertools.product(
        leads[::7], ("", "Alfred, "), ("", *tells), ("", *tails[::24]), ("", "?")
    ):
        out += [(lead + name + tell + c + tail + end, {}) for c in cores[::3]]

    # Two asks: every joint between every pair of cores, and beside an ask left to the model.
    joints = spellings(rr._JOINT.pattern)
    questions = sorted({s.split(" ")[0] for s in spellings(rr._QUESTION.pattern)})
    for a, b in itertools.permutations(cores, 2):
        out += [(a + j + b, {}) for j in joints]
    for c, q, j in itertools.product(cores, questions, joints):
        out += [(c + j + q + " is it lunch", {}), (q + " is it lunch" + j + c, {})]
    for lead, tail in itertools.product(leads[::11], ("", *tails[::17])):
        out += [(lead + a + " and " + b + tail, {}) for a, b in itertools.pairwise(cores)]

    # Every word a refusal keys on in each free slot: a name, an ask left to the model (either side
    # of a day ask, after any other), and after an ask.
    slot_days = sorted({_join(a.forms[0], d) for a in dated for d in _day_kinds(a, SLOT_DAYS)})
    for w in words:
        if " " not in w:
            out += [(f"{w.capitalize()}, {c}", {}) for c in cores]
            out += [(f"hey {w}, {c}", {}) for c in cores[::4]]
        out += [(f"{c} and how is it {w}", {}) for c in sorted(set(cores) | set(slot_days))]
        out += [(f"how is it {w} and {c}", {}) for c in slot_days]
        out += [(f"{c} {w}", {}) for c in cores]
    # A follow-up after each kind of turn, its tail each day and each word.
    follow = spellings(rr._FOLLOW.pattern, tuple(every_day) + tuple(words))
    out += [(f, {"prev": p}) for f in follow for p in PREVIOUS]
    return out


def _day_kinds(ask, kinds: tuple[str, ...]) -> tuple[str, ...]:
    """`kinds`, and no day when the ask reads with none."""
    return ("", *kinds) if ask.bare else kinds


def _contractions(form: str) -> list[str]:
    return [
        re.sub(r"\b(what|when|how|where)('s| is|s)\b", r"\1" + said, form)
        for said in ("'s", " is", "s")
    ]


def rows() -> list[tuple[str, dict]]:
    """Each row: the words said, and its flags (`at` his clock, `prev` the last turn's reads)."""
    out: list[tuple[str, dict]] = []
    singles = [_join(f, d) for f in DAY_FORMS for d in DAYS]
    out += [(s, {}) for s in singles]
    out += [(s, {"at": "02:00"}) for s in singles]
    out += [(s, {"at": "23:30"}) for s in singles if "tonight" in s or "tomorrow" in s]
    out += [(o, {}) for o in OTHERS]
    out += [(_join(o, d), {}) for o in OTHERS for d in PAIR_DAYS[1:]]
    decorated = [_join(f, d) for f in DAY_FORMS for d in DECORATED_DAYS] + list(OTHERS)
    out += [(p + s, {}) for p in PREFIXES for s in decorated]
    out += [(s + x, {}) for x in SUFFIXES for s in decorated]
    for f, d, o, j in itertools.product(PAIR_DAY_FORMS, PAIR_DAYS, OTHERS, JOINTS):
        a = _join(f, d)
        out += [(a + j + o, {}), (o + j + a, {})]
    for a, b in itertools.permutations(OTHERS[:42], 2):
        out.append((a + " and " + b, {}))
    for a, b in itertools.product(PAIR_DAY_FORMS[:3], repeat=2):
        for d1, d2 in itertools.product(("today", "tomorrow", ""), repeat=2):
            out.append((_join(a, d1) + " and " + _join(b, d2), {}))
    follow_days = [d for d in DAYS if d]
    for prev in FOLLOW_PREVIOUS:
        out += [(_join(o, d), {"prev": prev}) for o in FOLLOW_OPENERS for d in follow_days]
        out += [(_join(o, d) + "?", {"prev": prev}) for o in ("and",) for d in follow_days]
    out += _framed()
    out += _reviewed()
    out += derived_rows()
    seen, unique = set(), []
    for said, flags in out:
        # A row with odd spacing is judged against its single-spaced twin too: both are rows.
        for row in ((said, flags), (spaced_twin(said), flags)):
            key = key_of(*row)
            if key not in seen:
                seen.add(key)
                unique.append(row)
    return unique


# The classes review round 3 found, by name: "whats" (no apostrophe) with every determiner of
# every form (`derived_rows` spells them all), and a span word in an ask left to the model beside
# a day only a wide window reads (a week, a weekday, school).
WINDOW_ASKS = (
    "what's on my calendar this week", "what do i have friday", "what homework is due tonight",
    "any assignments due friday", "what's due for school tomorrow", "what's due this week",
    "what's due friday", "any meetings friday", "what homework is due this afternoon",
    "whats on the agenda today", "whats overdue", "what's on our schedule tomorrow",
)  # fmt: skip
SPAN_ASKS = (
    "how many weeks until christmas", "is the bank open until five", "what's open after work",
    "how long before sunset", "is it done by noon", "what comes after that",
    "is the gym open till nine", "how many days until payday",
)  # fmt: skip


def _reviewed() -> list[tuple[str, dict]]:
    out = [(a, {}) for a in WINDOW_ASKS]
    for a, b, j in itertools.product(WINDOW_ASKS, SPAN_ASKS, (" and ", ", and ", ", ")):
        out += [(a + j + b, {}), (b + j + a, {})]
    return out


def _framed() -> list[tuple[str, dict]]:
    """The core asks in the frames the narrowing strips or refuses: a word a refusal keys on where
    a name and a comma go, the openers and closers of speech and both at once, writes, someone
    else, and runs of space (each judged against the same words single-spaced: `spaced_twin`)."""
    out = [(s, {}) for s in CORE]
    for word, shape, s in itertools.product(REFUSED_WORDS, REFUSED_OPENERS, CORE):
        out.append((shape.format(W=word.capitalize(), w=word) + s, {}))
    out += [(o + s, {}) for o in OPENERS for s in CORE]
    out += [(s + c, {}) for c in CLOSERS for s in CORE]
    out += [(o + s + c, {}) for o in OPENERS[::4] for s in CORE[::4] for c in CLOSERS[::3]]
    out += [(g + w, {}) for g in GREETINGS for w in WRITES]
    for w, s, j in itertools.product(WRITES, CORE, (" and ", ", ", " then ", ". ")):
        out += [(s + j + w, {}), (w + j + s, {})]
    for p, s in itertools.product(PEOPLE, CORE):
        out += [(f"{shape} {s}", {}) for shape in (f"tell {p}", f"ask {p}", f"{p},", f"hey {p},")]
    for s in CORE:
        gaps = s.split(" ")
        out += [("  " + s + "  ", {}), (s.replace(" ", "  "), {})]
        out += [(" ".join(gaps[:i]) + "  " + " ".join(gaps[i:]), {}) for i in range(1, len(gaps))]
    decorated = [_join(f, d) for f in DAY_FORMS for d in DECORATED_DAYS] + list(OTHERS)
    out += [(s.replace(" ", "  "), {}) for s in decorated]
    return out


def spaced_twin(said: str) -> str:
    """The same words with each run of space made one: the head reads a sentence as its twin
    (`router_reads.calm`), so a row is judged against what the base read for the twin too."""
    return " ".join(said.split())


def key_of(said: str, flags: dict) -> str:
    return "\t".join((said, flags.get("at", ""), flags.get("prev", "")))


def digest(all_rows: list[tuple[str, dict]]) -> str:
    """A fingerprint of the rows: the snapshot names the grammar it was written from."""
    text = "\n".join(key_of(s, f) for s, f in all_rows)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]


_TAKES_TIME: dict[object, bool] = {}
SPEAKS = " [S]"


def reads_of(router, said: str, flags: dict) -> str:
    """What `router.decide` reads for the row, as text ("read_calendar D1..D2 + safe_to_spend",
    or "none"); a read whose answer code says ends " [S]" (`router._said_by_code`: wide reads on,
    the turn's one read, its rule `speaks`). Runs against the base's router too, whose `decide`
    takes no clock."""
    prev = tuple(p for p in flags.get("prev", "").split(",") if p)
    kw = {"local_day": TODAY, "previous_reads": prev}
    if router.decide not in _TAKES_TIME:
        params = inspect.signature(router.decide).parameters
        _TAKES_TIME[router.decide] = "local_time" in params
    if _TAKES_TIME[router.decide]:
        kw["local_time"] = flags.get("at", "12:00")
    decision = router.decide(said, "day" if prev else router.GENERALIST, False, False, **kw)
    said_by_code = router.flags.wide_reads_enabled() and len(decision.reads) == 1
    out = []
    for read in decision.reads:
        args = read["args"]
        if "from" in args:
            span = args["from"] if args["from"] == args["to"] else f"{args['from']}..{args['to']}"
            text = f"{read['name']} {span}"
        else:
            text = read["name"] + (" " + json.dumps(args, sort_keys=True) if args else "")
        out.append(text + (SPEAKS if said_by_code and read.get("speaks") else ""))
    return " + ".join(out) or "none"
