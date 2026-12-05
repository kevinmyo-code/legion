"""A generated grammar of spoken asks for the engine's router reads (ADR 0097).

Every day form (the calendar, school, due, overdue) times every day phrase; the money, service,
body and memory asks alone, with a day and beside another ask; two asks joined both ways round in
both orders; a greeting, a name, "tell me" or "please" around them; every word the base refused
where a name and a comma go, alone and after a greeting; the openers and closers of speech, and
both at once; writes beside a read; someone else; runs of space; follow-ups after a calendar read;
and the small hours. `tests/test_router_reads_no_widening.py` runs each row through
`router.decide` and compares it with the base's picks for the same row
(`data/router_reads_base_picks.txt`, written by `tools/router_reads_base_snapshot.py`).

Every sentence is invented. The day is a Thursday.
"""

from __future__ import annotations

import hashlib
import inspect
import itertools
import json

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
# A word the base refused anywhere in the sentence, said where a name and a comma go: its acts,
# the engine's own, the spans its window refused, and someone else's.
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
    seen, unique = set(), []
    for said, flags in out:
        key = key_of(said, flags)
        if key not in seen:
            seen.add(key)
            unique.append((said, flags))
    return unique


def _framed() -> list[tuple[str, dict]]:
    """The core asks in the frames the narrowing strips or refuses: a word the base refused where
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


def reads_of(router, said: str, flags: dict) -> str:
    """What `router.decide` reads for the row, as text ("read_calendar D1..D2 + safe_to_spend",
    or "none"). Runs against the base's router too, whose `decide` takes no clock."""
    prev = tuple(p for p in flags.get("prev", "").split(",") if p)
    kw = {"local_day": TODAY, "previous_reads": prev}
    if "local_time" in inspect.signature(router.decide).parameters:
        kw["local_time"] = flags.get("at", "12:00")
    decision = router.decide(said, "day" if prev else router.GENERALIST, False, False, **kw)
    out = []
    for read in decision.reads:
        args = read["args"]
        if "from" in args:
            span = args["from"] if args["from"] == args["to"] else f"{args['from']}..{args['to']}"
            out.append(f"{read['name']} {span}")
        else:
            out.append(read["name"] + (" " + json.dumps(args, sort_keys=True) if args else ""))
    return " + ".join(out) or "none"
