"""A voice test conversation keeps none of its words once it is over (T5 PR3, fix round 1).

The phone's test door (`TestTurnPolicy`) says `client_facts.test_mode` on every turn of a test
conversation. While the conversation runs its turns are stored like any other (a confirm needs the
turn before it, a follow-up needs the history), so a multi-turn case works on the engine as it does
on the phone. **When it is over, nothing it said stays**: the conversation row carries the mark
(`AgentConversation.test_mode`, set before the first turn row is written, never lowered), and the
scrub works from the conversation, so every path that stored words is covered by one function: the
first stream, a relay resume, a turn that dies mid-way.

Two triggers, neither a new schedule:
- the phone closes the conversation (`POST /api/agents/conversation/<id>/close`, `scrub`);
- a backstop for a phone that never closed it (killed, offline): any test conversation idle for
  `IDLE` is scrubbed by `sweep_idle`, which `retention.prune` runs at the start of every turn and
  in the hourly `prune_demo_visitors`.

What goes: every turn's transcript, final text, history and pause (`pending_relay`); every
checkpoint; every tool call's arguments and result; the conversation's waiting write
(`pending_confirm`, which holds the read-back) and mail draft id. What stays: ids, times, route,
status, the numbers (`agents_model_call`, `llm_usage`).

Nothing else reads a live test conversation's words: memory consolidation reads the phone's spooled
`DeviceLog` (a test conversation's audit goes to the phone's logcat only), and the eval-candidate
export is not built. A late-answer task never runs for a test turn (`turn.run_turn`), and the
board's turn marker lives on the request.
"""

from __future__ import annotations

import datetime
import logging

from django.db import DatabaseError, transaction
from django.utils import timezone

from agents.legion import relay_turn
from agents.models import (
    TURN_AWAITING_LIMB,
    TURN_FAILED,
    TURN_RUNNING,
    AgentCheckpoint,
    AgentConversation,
    AgentToolCall,
    AgentTurn,
)

log = logging.getLogger(__name__)

# How long a test conversation may sit with no turn before the backstop scrubs it.
IDLE = datetime.timedelta(minutes=30)
# Conversations the sweep scrubs in one call: the sweep runs inline at a turn's start.
BATCH = 20
_LAST_SEQ = 2**31 - 1


def scrub(conversation_id, *, force: bool = False) -> bool:
    """Blanks every word of the test conversation `conversation_id` and stamps it scrubbed. True
    when it was scrubbed and stamped. A turn still running at a close is asked to cancel and the
    conversation is left unstamped, so the idle sweep takes it again once that turn has ended
    (`force`, the sweep's: a turn running past `IDLE` is dead, so it is marked failed). Nothing
    happens to a conversation that is not a test."""
    with transaction.atomic():
        conversation = (
            AgentConversation.objects.select_for_update()
            .filter(pk=conversation_id, test_mode=True)
            .first()
        )
        if conversation is None:
            return False
        turns = AgentTurn.objects.filter(conversation=conversation)
        # A turn paused on a limb ends first (failed, calls timed out), then its words go with the
        # rest: its pause holds the whole state, messages included.
        relay_turn.close_paused(conversation, _LAST_SEQ)
        running = turns.filter(status__in=(TURN_RUNNING, TURN_AWAITING_LIMB))
        if force:
            running.update(status=TURN_FAILED, cancel_requested=True)
        else:
            running.update(cancel_requested=True)
        turns.update(transcript="", final_text="", history=[], pending_relay=None)
        AgentCheckpoint.objects.filter(turn__conversation=conversation).delete()
        AgentToolCall.objects.filter(turn__conversation=conversation).update(
            args_redacted={}, result_trimmed=""
        )
        still_running = turns.filter(status__in=(TURN_RUNNING, TURN_AWAITING_LIMB)).exists()
        conversation.pending_confirm = None
        conversation.mail_draft = None
        conversation.test_scrubbed_at = None if still_running else timezone.now()
        conversation.save(update_fields=["pending_confirm", "mail_draft", "test_scrubbed_at"])
        return not still_running


def sweep_idle(now: datetime.datetime | None = None) -> int:
    """The backstop: scrubs up to `BATCH` live test conversations idle for `IDLE`, oldest first.
    Never raises into the turn that called it. Returns how many were scrubbed."""
    now = now or timezone.now()
    try:
        due = list(
            AgentConversation.objects.filter(
                test_mode=True, test_scrubbed_at__isnull=True, last_turn_at__lt=now - IDLE
            )
            .order_by("last_turn_at")
            .values_list("pk", flat=True)[:BATCH]
        )
        return sum(1 for pk in due if scrub(pk, force=True))
    except DatabaseError:
        log.warning("agents: the idle test-conversation sweep failed", exc_info=True)
        return 0
