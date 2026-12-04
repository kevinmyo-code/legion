"""The agents doors' locks (Postgres advisory locks, held while an answer streams and released
when its response closes, however it ends):

- the member's one open STREAM (`POST /api/agents/turn/stream`, review 1120 finding 4);
- one turn at a time per CONVERSATION on the form route (`POST /api/agents/turn`, E2b): two
  turns of one conversation at once would race on its history and turn numbers.

**Wait, then refuse** (E2b, the phone's barge-in): after a barge-in the phone cancels the old
turn, closes its stream and opens a new one at once; the old response may take a moment to
notice the hang-up. So a taker waits up to `WAIT_S` for the lock before it refuses
(`stream_busy` / `conversation_busy`). No advisory locks on a local SQLite run: nothing is
limited there.

**A taken turn frees its conversation** (12-04: a merged turn met 409 `conversation_busy` 0.1 s
before the taken turn's stream closed, and his words were lost). Once the phone takes a held
turn (`agents/legion/hold.py`), that turn acts on nothing and writes nothing the conversation's
next turn reads, so it lets the conversation go when it reads the take (`release_taken`), not when
its stream closes. A taker that still finds the lock held while every running turn of the
conversation is taken waits up to `TAKEN_WAIT_S` instead: a taken turn reads the take only between
rounds. Only for the member's own conversation, and **one such waiter per conversation** (r1 F5):
a newer post asks the one waiting to leave and takes its seat (the phone posts a turn only once it
has given up the last one, so the older waiter is a post it abandoned, a merge's first half); a
post that finds another newer one already taking the seat is refused at once.

The member's one open STREAM has no such wait (r1 F4): it is taken before a byte is read, while the
phone is still uploading, and a `stream_busy` refusal is sent again on the form route, which has it.
"""

from __future__ import annotations

import logging
import time
from datetime import timedelta

from django.db import connection
from django.utils import timezone

from agents.voice import streaming
from assistant import turn_slots

log = logging.getLogger(__name__)

WAIT_S = 1.5
TAKEN_WAIT_S = 8.0
POLL_S = 0.05
# How long a newer post waits for the older waiter to leave its seat (it looks every `POLL_S`).
SEAT_WAIT_S = 1.0
# The one waiter on a taken turn, per conversation, and a newer post asking it to leave.
_NS_TAKEN_WAITER = 0x5457  # "TW"
_NS_TAKEN_LEAVE = 0x544C  # "TL"
# A running row older than this is not a taken turn still finishing its round.
TAKEN_FRESH_S = 120
_HELD_ATTR = "legion_conversation_held"


def _hold(key_text: str, wait_s: float, taken=None) -> turn_slots.Held | None:
    """`taken`: asked once the wait runs out; True waits on as the one waiter, to `TAKEN_WAIT_S`
    in all."""
    if connection.vendor != "postgresql":
        return turn_slots.Held()
    key = turn_slots._key(key_text)
    started = time.monotonic()
    deadline = started + wait_s
    while not turn_slots._try(streaming.STREAM_LOCK_NS, key):
        if time.monotonic() >= deadline:
            if taken is None or not taken():
                return None
            return _wait_on_taken(key, started + TAKEN_WAIT_S)
        time.sleep(POLL_S)
    return turn_slots.Held(locks=[(streaming.STREAM_LOCK_NS, key)])


def _wait_on_taken(key: int, deadline: float) -> turn_slots.Held | None:
    """As the conversation's one waiter: the lock once it frees, or None at `deadline` or when a
    newer post asks for the seat (module docstring)."""
    if not _take_seat(key):
        return None
    try:
        while time.monotonic() < deadline:
            if turn_slots._try(streaming.STREAM_LOCK_NS, key):
                return turn_slots.Held(locks=[(streaming.STREAM_LOCK_NS, key)])
            if _asked_to_leave(key):
                return None
            time.sleep(POLL_S)
        return None
    finally:
        _unlock(_NS_TAKEN_WAITER, key)


def _take_seat(key: int) -> bool:
    """The one waiter's seat: free, or given up by the older waiter once asked. False at once when
    another newer post is already asking."""
    if turn_slots._try(_NS_TAKEN_WAITER, key):
        return True
    if not turn_slots._try(_NS_TAKEN_LEAVE, key):
        return False
    try:
        deadline = time.monotonic() + SEAT_WAIT_S
        while time.monotonic() < deadline:
            time.sleep(POLL_S)
            if turn_slots._try(_NS_TAKEN_WAITER, key):
                return True
        return False
    finally:
        _unlock(_NS_TAKEN_LEAVE, key)


def _asked_to_leave(key: int) -> bool:
    """A newer post holds the leave lock while it waits for this waiter's seat. Read from
    `pg_locks`, never taken: a probe that took it, even for a moment, would make a newer post's one
    try fail, and that post, the live one, would be refused as a third. A two-int advisory lock
    shows its keys as unsigned `classid` and `objid`, with `objsubid` 2."""
    with connection.cursor() as cur:
        cur.execute(
            "SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype = 'advisory' AND granted"
            " AND database = (SELECT oid FROM pg_database WHERE datname = current_database())"
            " AND classid = %s::bigint::oid AND objid = %s::bigint::oid AND objsubid = 2)",
            [_NS_TAKEN_LEAVE, key & 0xFFFFFFFF],
        )
        return bool(cur.fetchone()[0])


def _unlock(ns: int, key: int) -> None:
    # A session lock outlives its request on a kept connection (`CONN_MAX_AGE`): always released.
    try:
        turn_slots._unlock(ns, key)
    except Exception:  # noqa: BLE001 - a dropped connection already released it
        log.warning("turn locks: unlock failed", exc_info=True)


def _only_taken(conversation_id, user) -> bool:
    """The member's own conversation, its running turns each taken (or cancelled), and at least
    one. Ownership first: another member's conversation id never buys the longer wait."""
    from agents.models import TURN_AWAITING_LIMB, TURN_RUNNING, AgentConversation, AgentTurn

    mine = AgentConversation.objects.filter(pk=conversation_id, owner_user=user)
    if user is None or not mine.exists():
        return False
    running = AgentTurn.objects.filter(
        conversation_id=conversation_id,
        status__in=(TURN_RUNNING, TURN_AWAITING_LIMB),
        created_at__gte=timezone.now() - timedelta(seconds=TAKEN_FRESH_S),
    )
    return running.exists() and not running.filter(cancel_requested=False).exists()


def hold_stream(user) -> turn_slots.Held | None:
    """The member's one open stream, or None while another stays open past the wait."""
    return _hold(f"stream:{user.pk}", WAIT_S)


def hold_conversation(conversation_id, request=None) -> turn_slots.Held | None:
    """One turn at a time in this conversation, or None while another stays open past the wait.
    A turn with no conversation id starts a new conversation: nothing to hold. Kept on `request`
    for `release_taken`."""
    if not conversation_id:
        return turn_slots.Held()
    user = getattr(request, "user", None)
    held = _hold(
        f"conversation:{conversation_id}", WAIT_S, taken=lambda: _only_taken(conversation_id, user)
    )
    if held is not None and request is not None:
        setattr(request, _HELD_ATTR, held)
    return held


def release_taken(request) -> None:
    """The phone took this request's turn: the conversation is free now (module docstring). The
    response's close releases it again, a no-op (`Held.release` is idempotent)."""
    held = getattr(request, _HELD_ATTR, None)
    if held is not None:
        held.release()
