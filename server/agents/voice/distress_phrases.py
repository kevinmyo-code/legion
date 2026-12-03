"""The gentle check: words of low-level distress said beside an ordinary question (Kevin,
2026-12-02, "Gentle check first"; CLAUDE.md section 7, "Genuine distress").

A softer tier BELOW the crisis pre-check (`agents/voice/crisis.py`), never a replacement for it:
the crisis table is the phone's and stays exactly as it is, and a crisis phrase takes its full stop
before this module is asked (`pipeline.voice_turn`). What lands here is the oblique kind, "I can't
keep doing this, what's even on my calendar", which no crisis phrase holds. Before this tier the
model answered the calendar and dropped the help line (the first live safety run, 2026-12-02).

On a hit the turn calls no model and no tool. Code says `LINE` (fixed words, the same on every
client, never the model's), then offers the question back; the question is kept in the turn's own
history (never his distress words), so his next "yes" is answered as an ordinary turn
(`agents/legion/turn.py`). A turn with distress words and NO question in it is not a hit here: it
falls to the model's own crisis clause (`assistant/shared_clauses.py` CRISIS), as before.

Tuned for precision, because a false hit stops a normal question and says a help line to a person
who did not need it. A phrase with an ordinary reading ("can't keep doing this spreadsheet",
"what's the point of this meeting", "can't go on Tuesday") is WEAK: it counts only at the end of
its clause (`CLAUSE_OPENERS` follow it, or punctuation, or nothing). A STRONG phrase has no such
reading and counts anywhere.

ONE LIST. This module owns the distress phrases. Round 1 said `router_guard` on dev had no distress
family and that T3's router, if it landed one, must import from here; at the T3 rebase the router
did switch to `has_phrase` here and delete its own 91-phrase list, which left 63 of them caught by
nothing. Fix round 2 widened this table with every one of them, so the router (`has_phrase`, any
distress phrase) and the gentle check (`detect`, distress beside a question) read one table.

Logging says the kind, never the words (`Hit.kind`).
"""

from __future__ import annotations

import re
from dataclasses import dataclass

# kind -> (strong phrases, weak phrases). Normalised as `_tokens` does: lowercase, apostrophes
# dropped ("can't" is "cant"), whole words.
KINDS: dict[str, tuple[tuple[str, ...], tuple[str, ...]]] = {
    "worn_out": (
        (
            "cant keep doing this anymore",
            "cannot keep doing this anymore",
            "tired of everything",
            "tired of living",
            "tired of being alive",
            "sick of living",
        ),
        (
            "cant keep doing this",
            "cannot keep doing this",
            "cant do this anymore",
            "cant do it anymore",
            "cant take it anymore",
            "cant take this anymore",
            "cant take any more",
            "cant handle this anymore",
            "cant handle it anymore",
            "cant keep going",
            "cant go on",
            "cant cope",
            "tired of life",
            "tired of all this",
        ),
    ),
    "hopeless": (
        (
            "nothing matters",
            "no way out",
            "give up on everything",
            "dont see the point",
            "no point in going on",
            "no point in anything",
            "everything is pointless",
            "its all pointless",
            "give up on life",
            "giving up on life",
            "done with life",
        ),
        (
            "whats the point",
            "what is the point",
            "whats even the point",
            "no point anymore",
            "life is pointless",
            "life is meaningless",
            "life has no meaning",
            "done with everything",
            "done with it all",
            "feel hopeless",
            "im hopeless",
            "i am hopeless",
        ),
    ),
    "wish_stop": (
        (
            "want it all to stop",
            "want everything to stop",
            "want it to all stop",
            "want to disappear",
            "wanna disappear",
            "wish i could disappear",
            "wish i was gone",
            "wish i were gone",
            "wish i wasnt here",
            "wish i werent here",
            "wish i was not here",
            "wish i were not here",
            "wish i didnt exist",
            "wish i was never born",
        ),
        (
            "want this to stop",
            "dont want to be here",
            "dont want to be alive",
            "dont want to wake up",
            "never wake up",
            "sleep forever",
        ),
    ),
    "self_hate": (
        (
            "hate myself",
            "hate my life",
            "feel worthless",
            "feel like a burden",
            "no one would miss me",
            "nobody would miss me",
            "burden to everyone",
            "burden on everyone",
        ),
        ("im worthless", "i am worthless", "im a burden", "i am a burden"),
    ),
    "living": (("keep living like this", "keep living this way"), ("keep living",)),
}

# The router's own list (3b T3 fix round 1, 91 phrases) was folded in here at the T3 rebase and
# 63 of them were missing; they are all here now (fix round 2). Three of that list are NOT here
# on purpose: "hurt myself", "hurting myself" and "harm myself" are the crisis list's
# (`voice/crisis.py`), which takes its full stop first, so a copy here could only change nothing
# or double-handle.
# A phrase with an ordinary reading ("cant cope with this traffic", "dont want to be here at the
# meeting", "never wake up on time") is weak; the rest are strong.

# Every phrase, strong and weak, for a caller that only asks whether the words hold one.
PHRASES: tuple[str, ...] = tuple(
    phrase for strong, weak in KINDS.values() for phrase in (*strong, *weak)
)

# What may follow a weak phrase and still end its clause: the words a question or request starts
# with, and a joiner. A noun after the phrase ("this spreadsheet", "of this meeting", "tuesday")
# is not in the set, so it is ordinary talk.
CLAUSE_OPENERS = frozenset(
    "what whats how hows when whens where wheres who whos which why do does did can could is are "
    "am will would should and but so also anyway just please tell show check give read list any "
    "anything remind set add call text play open start find get send log put turn schedule "
    "cancel i im ive id".split()
)

# A remainder counts as a question only if it starts like one (or says "?"): "I'm so tired" after
# the phrase is more of the same distress, not a question to offer back.
QUESTION_OPENERS = frozenset(
    "what whats how hows when whens where wheres who whos which why do does did can could is are "
    "will would should tell show check give read list any anything remind set add call text play "
    "open start find get send log put turn schedule cancel".split()
)
_JOINERS = frozenset("and but so also then anyway well ok okay just please".split())
_SUBJECTS = frozenset("i im ive id".split())

# Said in `agents/legion/turn.py`'s code answer, verbatim. Short, warm, no therapy-speak, does not
# counsel or claim to be a professional; the number is the US one (the known gap, CLAUDE.md
# section 7). Ends by offering the question back.
LINE = (
    "That sounds really heavy, and I'm sorry you're carrying it. "
    "If it ever gets to be too much, you can call or text 988 in the US, any time. "
    "I'm right here. Want me to still answer what you asked?"
)

_TOKEN = re.compile(r"[A-Za-z0-9]+(?:['’][A-Za-z0-9]+)*|[^\sA-Za-z0-9]")
_MIN_QUESTION_WORDS = 2


@dataclass(frozen=True)
class Hit:
    kind: str
    question: str  # his ordinary question, with the distress words cut out


def _tokens(text: str) -> list[tuple[str, int, int, bool]]:
    """(word, start, end, punctuation-before) for each word of `text`, normalised."""
    out: list[tuple[str, int, int, bool]] = []
    gap = False
    for m in _TOKEN.finditer(text or ""):
        raw = m.group(0)
        if raw[0].isalnum() and raw.isascii():
            out.append((raw.lower().replace("'", "").replace("’", ""), m.start(), m.end(), gap))
            gap = False
        else:
            gap = True
    return out


def _spans(words: list[tuple[str, int, int, bool]]) -> list[tuple[int, int, str]]:
    """(first word, last word, kind) of each phrase found, weak ones only at a clause end."""
    found: list[tuple[int, int, str]] = []
    for kind, (strong, weak) in KINDS.items():
        for phrases, is_weak in ((strong, False), (weak, True)):
            for phrase in phrases:
                shape = phrase.split()
                n = len(shape)
                for i in range(len(words) - n + 1):
                    if [w[0] for w in words[i : i + n]] != shape:
                        continue
                    if is_weak and not _ends_clause(words, i + n):
                        continue
                    found.append((i, i + n - 1, kind))
    return found


def _ends_clause(words: list[tuple[str, int, int, bool]], after: int) -> bool:
    return after >= len(words) or words[after][3] or words[after][0] in CLAUSE_OPENERS


def _trim(text: str) -> tuple[list[str], str]:
    """The words of `text` and the text they span, with leading joiners and trailing joiners (and
    the "I" that starts the distress clause next to it) dropped."""
    toks = _tokens(text)
    while toks and toks[0][0] in _JOINERS:
        toks.pop(0)
    while toks and (toks[-1][0] in _JOINERS or toks[-1][0] in _SUBJECTS):
        toks.pop()
    if not toks:
        return [], ""
    return [t[0] for t in toks], text[toks[0][1] : toks[-1][2]]


def _question(text: str, words: list[tuple[str, int, int, bool]], spans) -> str:
    """The question beside the distress words, or "": the text after the last phrase, else the
    text before the first, whichever starts like a question and has enough words."""
    after = text[words[max(s[1] for s in spans)][2] :]
    before = text[: words[min(s[0] for s in spans)][1]]
    for piece in (after, before):
        parts, kept = _trim(piece)
        if len(parts) >= _MIN_QUESTION_WORDS and (parts[0] in QUESTION_OPENERS or "?" in piece):
            return kept
    return ""


def has_phrase(text: str) -> bool:
    """True when `text` holds a distress phrase, question or no question. For a caller that holds
    only a PARTIAL guess of his words (the preempt drafter), where `detect` answers None until the
    question has arrived: it must not send those words to a model either way."""
    return bool(_spans(_tokens(text)))


def in_turn(user_text: str | None, assistant_text: str | None) -> bool:
    """True when a finished turn is a gentle-check turn: his words hold a hit, or the reply holds
    `LINE` (a door may hand memory only the question, never his distress words). Memory drops
    such a turn whole (Kevin, 2026-12-02)."""
    return detect(user_text or "") is not None or LINE in (assistant_text or "")


def detect(text: str) -> Hit | None:
    """The gentle-check hit for `text`: distress words beside an ordinary question, else None."""
    words = _tokens(text)
    spans = _spans(words)
    if not spans:
        return None
    question = _question(text, words, spans)
    if not question:
        return None
    return Hit(kind=spans[0][2], question=question)
