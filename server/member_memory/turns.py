"""Each conversation turn, saved the moment it ends (issue #450).

`POST /api/member-memories/turns` takes one finished turn from a client (the phone today): the
person's words, the reply that was spoken, and the names of the tools the turn called. It is the
raw recent record a new chat can read straight away, where the conversation record reaches the
engine every three minutes and memory only after the hourly job.

## What is kept, and what never is (CLAUDE.md section 7)

The client decides first and this module decides again, so a client that forgot a rule still
stores nothing it should not. A turn is **not kept** when:

- the client marked it read-through (`read_through`), it named a read-through tool
  (`consolidate.READ_THROUGH_TOOLS`), or either text carries the redaction marker: it is stored as
  a **stub** (`read_topics`), never as itself. The stub is one code-written sentence naming the
  topic ("Asked about the weather."), built from the tool names alone: not his words, not the
  reply, not a tool argument or result. The turn right after it is stored as a stub too (the
  one-turn carry of ADR 0090: the model still holds what it read, so that reply may repeat it),
  then the carry clears and later turns are kept in full (#549, Kevin 2026-12-01,
  ADR 0075 amended). The stub row's `tools` holds a marker (`READ_STUB`, `CARRY_STUB`), so
  everything that reads a turn can tell a stub from a turn he said;
- either text has a crisis phrase (`agents.voice.crisis.detect`): nothing of that conversation is
  kept, so every turn already saved under the same session is deleted too, the ones said before
  the phrase included (the head unit's `CrisisMemoryGate.forgetsSession`, the same rule);
- the turn is a gentle-check turn (`agents.voice.distress_phrases.in_turn`: his words hold a hit,
  or the reply is the caring line): that turn alone is not kept, reason `crisis`; the session is
  not forgotten (Kevin, 2026-12-02);
- the conversation was forgotten (a crisis the client heard, `DELETE ?session=`, or one found
  here): its `forgotten` mark refuses every turn of it that arrives later, so a turn queued
  offline cannot bring it back to be summarized, loaded or searched;
- either text looks like a vault identifier (`sensitive.looks_sensitive`);
- it does not say whose it is (`member`), or says another member's: a phone queues turns while
  offline, and a queue made under one sign-in must never become another's turns. Builds before
  this rule send no `member` and never told the engine about a read or a typed crisis, so nothing
  here could tell their safe turns from unsafe ones: they are refused whole.

Tool arguments and results never arrive here: the request has no field for them.

A refusal is an ordinary answer (`kept: false` with the reason in words), never an error, so a
client does not retry it. Nothing here logs turn text.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime

from django.utils import timezone

from agents.legion.redact import is_mail_tool
from agents.voice import distress_phrases
from agents.voice.crisis import detect as is_crisis
from devicelogs import voice_audit
from household.tenancy import household_of, visible
from member_memory import read_topics
from member_memory.consolidate import READ_THROUGH_TOOLS, REDACTION_MARK
from member_memory.models import (
    CONVERSATION_MARK_FORGOTTEN,
    TURN_TEXT_MAX_CHARS,
    ConversationMark,
    ConversationSummary,
    ConversationTurn,
)
from member_memory.sensitive import looks_sensitive

NOT_KEPT_READ_THROUGH = "read_through"  # with `kept: true` it means "kept as a stub"
NOT_KEPT_CRISIS = "crisis"
NOT_KEPT_SENSITIVE = "sensitive"
NOT_KEPT_EMPTY = "empty"
NOT_KEPT_UNCLAIMED = "unclaimed"
NOT_KEPT_WRONG_MEMBER = "wrong_member"

REASONS: dict[str, str] = {
    NOT_KEPT_READ_THROUGH: (
        "Not kept as said: the turn read third-party text (or followed one that did). "
        "Only its topic is stored."
    ),
    NOT_KEPT_CRISIS: "Not kept: nothing of a conversation about distress is stored.",
    NOT_KEPT_SENSITIVE: "Not kept: the turn looks like it holds an identity or bank number.",
    NOT_KEPT_EMPTY: "Not kept: the turn had no words.",
    NOT_KEPT_UNCLAIMED: (
        "Not kept: the turn does not say whose it is. Update the app; "
        "earlier versions cannot say whether a turn followed third-party text or distress."
    ),
    NOT_KEPT_WRONG_MEMBER: "Not kept: the turn was made under another sign-in.",
}

# What a stub row's `tools` holds instead of tool names. `READ_STUB`: the turn read outside text.
# `CARRY_STUB`: the one turn after it. A carry stub never carries on, so the chain ends there.
READ_STUB = "read_through"
CARRY_STUB = "read_through_carry"

RECENT_LIMIT_DEFAULT = 50
RECENT_LIMIT_MAX = 200


@dataclass(frozen=True)
class Saved:
    kept: bool
    reason: str | None = None
    row: ConversationTurn | None = None
    created: bool = False

    @property
    def sentence(self) -> str | None:
        return REASONS.get(self.reason) if self.reason else None


def _clean(text: str | None) -> str:
    text = " ".join((text or "").split())
    return text[-TURN_TEXT_MAX_CHARS:] if len(text) > TURN_TEXT_MAX_CHARS else text


def _redacted(text: str) -> bool:
    return voice_audit.REDACTED in text or REDACTION_MARK in text


def own_turns(request):
    """The caller's own turns. Every read goes through `visible()`, so another member's are
    never in it."""
    return visible(ConversationTurn, request).filter(member=request.user)


def own_summaries(request):
    """The caller's own conversation summaries (issue #451), through `visible()` like turns."""
    return visible(ConversationSummary, request).filter(member=request.user)


def _mark(request, session: str, kind: str) -> None:
    user = request.user
    ConversationMark.objects.get_or_create(
        member=user,
        session=session,
        kind=kind,
        defaults={"household": household_of(request), "owner_user": user},
    )


def _stub(
    request, *, session: str, turn: int, source: str, text: str, marker: str, spoken_at
) -> ConversationTurn:
    """Writes (or rewrites) `turn` as a stub: `text` is code-written, there is no reply, and
    `tools` holds only the marker."""
    user = request.user
    row, _created = ConversationTurn.objects.update_or_create(
        member=user,
        session=session,
        turn=turn,
        defaults={
            "household": household_of(request),
            "owner_user": user,
            "source": source,
            "user_text": text,
            "assistant_text": "",
            "tools": [marker],
            "spoken_at": spoken_at or timezone.now(),
        },
    )
    return row


def _carry_over(request, session: str, turn: int) -> None:
    """A read landed at `turn`: a turn after it that arrived first (a queue flushed out of order)
    and was saved as himself becomes a carry stub, and the summary written from it goes, so the
    next one is written from the stub (`summaries.summarize` skips a same-count rewrite)."""
    row = own_turns(request).filter(session=session, turn=turn + 1).first()
    if row is None or row.tools in ([READ_STUB], [CARRY_STUB]):
        return
    _stub(
        request,
        session=session,
        turn=turn + 1,
        source=row.source,
        text=read_topics.CARRY_TEXT,
        marker=CARRY_STUB,
        spoken_at=row.spoken_at,
    )
    own_summaries(request).filter(session=session).delete()


def _follows_read(request, session: str, turn: int) -> bool:
    """Whether the turn before `turn` is a read stub: the one-turn carry."""
    return own_turns(request).filter(session=session, turn=turn - 1, tools=[READ_STUB]).exists()


def marks(request, session: str) -> set[str]:
    """The caller's marks on `session`. Only `forgotten` is written now; a `read_through` mark an
    older build left is ignored (#549): a read is a stub row, not a mark on the call."""
    return set(
        visible(ConversationMark, request)
        .filter(member=request.user, session=session)
        .values_list("kind", flat=True)
    )


def forget_session(request, session: str) -> int:
    """Deletes every turn the caller saved under `session`, and that conversation's summary
    (issue #451): forgetting a conversation forgets what was written about it. Leaves a
    `forgotten` mark first, so no turn of it is kept again. Returns how many turns went."""
    _mark(request, session, CONVERSATION_MARK_FORGOTTEN)
    own_summaries(request).filter(session=session).delete()
    deleted, _ = own_turns(request).filter(session=session).delete()
    return deleted


def save_turn(
    request,
    *,
    session: str,
    turn: int,
    source: str,
    user_text: str | None,
    assistant_text: str | None,
    tools: list[str],
    read_through: bool,
    member: str = "",
    spoken_at: datetime | None = None,
) -> Saved:
    """Saves one finished turn for the caller, or says in `reason` why it was not kept.

    `member` is the client's claim of whose turn it is (the sign-in it was made under)."""
    user_text = _clean(user_text)
    assistant_text = _clean(assistant_text)
    tool_names = sorted({str(name) for name in tools if str(name).strip()})

    if is_crisis(user_text) or is_crisis(assistant_text):
        forget_session(request, session)
        return Saved(kept=False, reason=NOT_KEPT_CRISIS)
    if distress_phrases.in_turn(user_text, assistant_text):
        # A gentle-check turn (Kevin, 2026-12-02): THIS turn is not kept, as a crisis turn is not.
        # Only the turn, not the session: no crisis was heard, so earlier turns stand. Same reason
        # word as a crisis, so no new value reaches the API schema.
        return Saved(kept=False, reason=NOT_KEPT_CRISIS)
    if not member:
        return Saved(kept=False, reason=NOT_KEPT_UNCLAIMED)
    if member != str(request.user.pk):
        return Saved(kept=False, reason=NOT_KEPT_WRONG_MEMBER)
    if CONVERSATION_MARK_FORGOTTEN in marks(request, session):
        return Saved(kept=False, reason=NOT_KEPT_CRISIS)
    if (
        read_through
        or any(name in READ_THROUGH_TOOLS or is_mail_tool(name) for name in tool_names)
        or _redacted(user_text)
        or _redacted(assistant_text)
    ):
        # Only the tool names pick the words. A turn flagged with no words and no tool (a bare
        # mark from a build before #549) names no topic: its row has no words at all.
        bare = not (user_text or assistant_text or tool_names)
        row = _stub(
            request,
            session=session,
            turn=turn,
            source=source,
            text="" if bare else read_topics.topic(tool_names),
            marker=READ_STUB,
            spoken_at=spoken_at,
        )
        _carry_over(request, session, turn)
        return Saved(kept=True, reason=NOT_KEPT_READ_THROUGH, row=row, created=False)
    if _follows_read(request, session, turn):
        row = _stub(
            request,
            session=session,
            turn=turn,
            source=source,
            text=read_topics.CARRY_TEXT,
            marker=CARRY_STUB,
            spoken_at=spoken_at,
        )
        return Saved(kept=True, reason=NOT_KEPT_READ_THROUGH, row=row, created=False)
    if looks_sensitive(user_text) or looks_sensitive(assistant_text):
        return Saved(kept=False, reason=NOT_KEPT_SENSITIVE)
    if not user_text and not assistant_text:
        return Saved(kept=False, reason=NOT_KEPT_EMPTY)

    user = request.user
    row, created = ConversationTurn.objects.update_or_create(
        member=user,
        session=session,
        turn=turn,
        defaults={
            "household": household_of(request),
            "owner_user": user,
            "source": source,
            "user_text": user_text,
            "assistant_text": assistant_text,
            "tools": tool_names,
            "spoken_at": spoken_at or timezone.now(),
        },
    )
    # A forget or a read that landed while this turn was written: it is not kept as said after all.
    if CONVERSATION_MARK_FORGOTTEN in marks(request, session):
        row.delete()
        return Saved(kept=False, reason=NOT_KEPT_CRISIS)
    if _follows_read(request, session, turn):
        _carry_over(request, session, turn - 1)
        row.refresh_from_db()
        return Saved(kept=True, reason=NOT_KEPT_READ_THROUGH, row=row, created=created)
    return Saved(kept=True, row=row, created=created)


def recent(request, *, session: str | None = None, limit: int = RECENT_LIMIT_DEFAULT):
    """The caller's newest turns, newest first."""
    rows = own_turns(request)
    if session:
        rows = rows.filter(session=session)
    return list(rows.order_by("-spoken_at", "-turn")[: max(1, min(limit, RECENT_LIMIT_MAX))])


def as_dict(row: ConversationTurn) -> dict:
    return {
        "id": str(row.id),
        "session": row.session,
        "turn": row.turn,
        "source": row.source,
        "user_text": row.user_text,
        "assistant_text": row.assistant_text,
        "tools": list(row.tools or []),
        "spoken_at": row.spoken_at.isoformat(),
    }
