"""The send gate (ADR 0086, ADR 0099 rule 3), ported from the phone's `gmail/EmailSendGate.kt` and
its tests. Pure: no clock, no database; `tools.send_mail` holds the state.

A send goes ahead only when ALL of these hold:
1. the conversation made a draft (`AgentConversation.mail_draft`) and it is fresh (`TTL_S`), so a
   made-up id, or a draft he wrote himself in Gmail, can never be sent by voice;
2. the sending turn is LATER than the drafting turn (`seq`): the read-back has to come between
   (the phone compared the two turns' words; the engine keeps no words, so the sequence number
   stands in);
3. his own words of this turn are an explicit send (`is_explicit_send`): the word "send", no hedge,
   no negation, not a question. **A bare "yes" is not a send** (the offer was "check it in Gmail,
   or say send"; Kevin, 2026-12-02 ruled it again);
4. those words have not already tried (`tried_sha256`, a hash: the words themselves are not kept).

Words that cannot be heard (an empty transcript) are not a send. A send that went through consumes
the draft; a failed one keeps it, so another "send" (other words) can retry. That the sending turn
is untainted is `guards.check_call`'s (a write in a tainted turn never runs).
"""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

TTL_S = 15 * 60

NO_DRAFT = (
    "Not sent: there is no draft from this conversation to send (it may be older than 15 "
    "minutes). Nothing was sent. Draft it again, or the person can send it from Gmail."
)
UNHEARD = (
    "Not sent: I could not hear the person's answer. The draft is still in Drafts. Ask whether "
    "to send it, and wait for the word send."
)
NOT_OFFERED_YET = (
    "Not sent: the person has not heard the draft yet. Read back who it is to, the subject and "
    "the gist, offer check it in Gmail or say send, and wait."
)
SAY_SEND_AGAIN = (
    "Not sent: those words already tried once. The draft is still in Drafts. Ask the person to "
    "say send again if they still want it sent."
)


def not_a_send(words: str) -> str:
    return (
        f'Not sent: "{words}" is not the word send. The draft is still in Drafts, unchanged. '
        "Only the person saying send sends it."
    )


_SEND_WORDS = {"send"}
_NOT_SEND_WORDS = {
    "no", "nope", "nah", "not", "don't", "dont", "never", "stop", "wait", "hold", "cancel",
    "later", "actually", "maybe", "check", "look", "before", "change", "edit", "instead",
    "unless", "after", "first", "why", "what", "how", "if",
}  # fmt: skip
_QUESTION_OPENERS = {"can", "could", "would", "will", "should", "is", "are", "did", "does"}


def tokens(text: str) -> list[str]:
    cleaned = re.sub(r"[^a-z' ]", " ", (text or "").lower().replace("’", "'"))
    return [t for t in (w.strip("'") for w in cleaned.split(" ")) if t]


def normalise(text: str | None) -> str:
    return " ".join(tokens(text or ""))


def words_sha(text: str | None) -> str:
    return hashlib.sha256(normalise(text).encode()).hexdigest()


def is_explicit_send(text: str) -> bool:
    """True only for an explicit send: the word "send", nothing that hedges, negates or asks for
    something else, no question mark, not phrased as a question. Errs to false: a refused send
    costs one more "send", a wrong one sends mail he did not mean to."""
    found = tokens(text)
    first = found[0] if found else None
    asked_back = first in _QUESTION_OPENERS or (
        first == "do" and (found[1] if len(found) > 1 else None) in {"you", "we", "i"}
    )
    hedged = "?" in text or asked_back or any(t in _NOT_SEND_WORDS for t in found)
    return any(t in _SEND_WORDS for t in found) and not hedged


@dataclass(frozen=True)
class Decision:
    go: bool
    words: str = ""


def check(draft: dict | None, words: str | None, seq: int, now: float) -> Decision:
    """Whether `words` (this turn's transcript, number `seq`) send `draft` (the conversation's
    `mail_draft`) at time `now` (epoch seconds)."""
    if not draft or not draft.get("draft_id") or now - float(draft.get("at") or 0) > TTL_S:
        return Decision(False, NO_DRAFT)
    said = normalise(words)
    if not said:
        return Decision(False, UNHEARD)
    if seq <= int(draft.get("seq") or 0):
        return Decision(False, NOT_OFFERED_YET)
    if draft.get("tried_sha256") and words_sha(words) == draft["tried_sha256"]:
        return Decision(False, SAY_SEND_AGAIN)
    if not is_explicit_send(words or ""):
        return Decision(False, not_a_send((words or "").strip()))
    return Decision(True)
