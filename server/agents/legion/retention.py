"""How long an agent turn's rows live (ruling 6, plan sections 5 and 15.2).

- Turns, conversations and tool calls: `TURN_RETENTION_DAYS` (30).
- Checkpoints (full state, for resume and replay): `CHECKPOINT_RETENTION_DAYS` (7).
- Late-answer tasks and owed lines (`late.py`): `TURN_RETENTION_DAYS` (30), deleted
  whole; an owed line's text and a task's answer are blanked as soon as it is said or expires,
  switch on or off (`late.blank_expired`).
- A conversation's mail draft id (`mail_draft`, sprint 3b T4): 15 minutes, nulled by `prune`.
- A voice test conversation's words (`test_scrub.py`, sprint 3b T5 PR3): scrubbed once it has
  idled 30 minutes without the phone closing it, so it is the first thing `prune` does.
- Model-call numbers: `METRIC_RETENTION_DAYS` (90). A model-call row belongs to its turn, so a
  turn past 30 days whose numbers are still inside 90 is kept as a shell: its words are blanked
  (transcript, final text, history) and its tool calls deleted, and the row itself goes at 90.

Pruned the way `procedures/retention.py` prunes: inline at the start of every turn and by the
hourly `manage.py prune_demo_visitors`, so no new schedule is installed. Server-wide, by age.
A demo visit's rows go with the visit household (`demo.visit_cleanup`).
"""

from __future__ import annotations

import datetime

from django.utils import timezone

from agents.legion import flags, test_scrub
from agents.legion.mail import send_gate
from agents.models import (
    CHECKPOINT_RETENTION_DAYS,
    METRIC_RETENTION_DAYS,
    TURN_RETENTION_DAYS,
    AgentCheckpoint,
    AgentConversation,
    AgentToolCall,
    AgentTurn,
    LateTask,
    OwedLine,
)


def prune(now: datetime.datetime | None = None) -> dict[str, int]:
    now = now or timezone.now()
    content_cutoff = now - datetime.timedelta(days=TURN_RETENTION_DAYS)
    checkpoint_cutoff = now - datetime.timedelta(days=CHECKPOINT_RETENTION_DAYS)
    metric_cutoff = now - datetime.timedelta(days=METRIC_RETENTION_DAYS)
    out = {}
    out["test_scrubbed"] = test_scrub.sweep_idle(now)
    out["checkpoints"] = AgentCheckpoint.objects.filter(created_at__lt=checkpoint_cutoff).delete()[
        0
    ]
    out["tool_calls"] = AgentToolCall.objects.filter(created_at__lt=content_cutoff).delete()[0]
    out["blanked"] = (
        AgentTurn.objects.filter(created_at__lt=content_cutoff)
        .exclude(transcript="", final_text="", history=[], pending_relay__isnull=True)
        # A turn still paused on a limb holds its state (its words) in `pending_relay`.
        .update(transcript="", final_text="", history=[], pending_relay=None)
    )
    # Everything else of a turn past 90 days (its model calls go with it, CASCADE).
    out["turns"] = (
        AgentTurn.objects.filter(created_at__lt=metric_cutoff)
        .delete()[1]
        .get("agents.AgentTurn", 0)
    )
    from agents.legion import late

    # Lines that ran out unsaid lose their text now, not at the 30-day delete, and with the switch
    # off too: rows left from a time it was on must not hold outside text until the delete (#479).
    out["late_blanked"] = late.blank_expired(now)
    if flags.late_answers_enabled():
        # Switched off, the deletes below wait for the next prune with it on.
        out["late_tasks"] = LateTask.objects.filter(created_at__lt=content_cutoff).delete()[0]
        out["owed_lines"] = OwedLine.objects.filter(created_at__lt=content_cutoff).delete()[0]
    out["conversations"] = AgentConversation.objects.filter(
        last_turn_at__lt=content_cutoff, turns__isnull=True
    ).delete()[0]
    # A mail draft id past its 15 minutes (D-M2) is dropped: nothing may send it any more, so
    # nothing should keep it. (`mail/tools.send_mail` clears a stale one it meets too.)
    out["mail_drafts"] = AgentConversation.objects.filter(
        mail_draft__isnull=False, mail_draft__at__lt=now.timestamp() - send_gate.TTL_S
    ).update(mail_draft=None)
    return out
