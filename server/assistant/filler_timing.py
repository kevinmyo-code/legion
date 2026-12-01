"""When the /try demo's fillers play (ticket #524): chosen from the turn's own stage timings.

The demo's two doors (the recruiter guide and the store rep) say a filler only when the answer is
really going to be slow, and never leave a gap that feels dead. Members and the phone keep
`agents/voice/wait_lines.py` and `cascade.FILLER_WAIT_S` as they were (the phone's numbers).

Numbers. MEASURED on the engine by earlier tickets (quoted in `cascade.py` and `wait_lines.py`, not
re-taken here): a quick lookup's answer round takes 0.9 to 1.1 s, a first audio about 0.8 s after
its sentence (`wait_lines.FIRST_AUDIO_MS`). REASONED here, for want of recorded per-turn data (the
#522 debug panel has produced no kept turn_debug lines yet): a gap starts to feel dead at about
1.2 s (the ticket's number) and must not run past about 1.5 s; the answer round takes about as long
to its first token as the turn's first round did (the same model, a prompt a tool result longer).
Re-tune the three constants below from real `turn_debug` lines once a batch of visits exists.

Pure: no clock, no audio. The door passes its own clock readings in.
"""

from __future__ import annotations

from agents.voice import wait_lines

# A sound must start before this much silence has passed since the last one ended.
SILENCE_BUDGET_S = 1.2
# The chained holding lines on the demo: the first after the budget, the rest close enough that no
# gap passes about 1.5 s (the phone's are 1.5 s and 2.5 s).
DEMO_FIRST_GAP_MS = 1_200
DEMO_NEXT_GAP_MS = 1_500
# Text that arrived this recently means the model is talking, and a line would only be in its way.
STREAM_FRESH_S = 0.5


def lookup_line_due(
    *, last_end: float, tool_end: float, first_round_ms: int | None
) -> float | None:
    """When a lookup's own line ("Checking the calendar.") is due, on the door's clock, or None
    when the answer is expected before the gap goes dead (a fast turn gets no line).

    `last_end`: when the last sound of the turn ends. `tool_end`: when the lookup returned.
    `first_round_ms`: the first model round's time to first token, the stage timing that says how
    quick this turn's model is running; None when it was not measured, read as slow.

    The answer's first audio is expected at the tool's return, plus the second round (taken to be
    as long as the first), plus the voice's first audio. If that is inside the silence budget
    there is nothing to cover; if not, the line is due when the budget runs out, and never before
    the tool has returned.
    """
    deadline = last_end + SILENCE_BUDGET_S
    if first_round_ms is not None:
        expected = tool_end + first_round_ms / 1000 + wait_lines.FIRST_AUDIO_MS / 1000
        if expected <= deadline:
            return None
    return max(deadline, tool_end)
