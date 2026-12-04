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
rounds.
"""

from __future__ import annotations

import time
from datetime import timedelta

from django.db import connection
from django.utils import timezone

from agents.voice import streaming
from assistant import turn_slots

WAIT_S = 1.5
TAKEN_WAIT_S = 8.0
POLL_S = 0.05
# A running row older than this is not a taken turn still finishing its round.
TAKEN_FRESH_S = 120
_HELD_ATTR = "legion_conversation_held"


def _hold(key_text: str, wait_s: float, taken=None) -> turn_slots.Held | None:
    """`taken`: asked once the wait runs out; True waits on, to `TAKEN_WAIT_S` in all."""
    if connection.vendor != "postgresql":
        return turn_slots.Held()
    key = turn_slots._key(key_text)
    started = time.monotonic()
    deadline = started + wait_s
    while not turn_slots._try(streaming.STREAM_LOCK_NS, key):
        if time.monotonic() >= deadline:
            if taken is None or not taken():
                return None
            deadline, taken = started + TAKEN_WAIT_S, None
        time.sleep(POLL_S)
    return turn_slots.Held(locks=[(streaming.STREAM_LOCK_NS, key)])


def _only_taken(conversation_id) -> bool:
    """The conversation's running turns, each of them taken (or cancelled), and at least one."""
    from agents.models import TURN_AWAITING_LIMB, TURN_RUNNING, AgentTurn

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
    held = _hold(
        f"conversation:{conversation_id}", WAIT_S, taken=lambda: _only_taken(conversation_id)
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
