"""When the /try demo's fillers play (ticket #524), from a silence budget.

The demo's two doors (the recruiter guide and the store rep) say a filler only when the answer
is still not in hand as the gap goes dead, and never leave a gap past about 1.5 s. Members and
the phone keep `agents/voice/wait_lines.py` and `cascade.FILLER_WAIT_S` (the phone's numbers).

Numbers. MEASURED on the engine by earlier tickets (quoted in `cascade.py` and `wait_lines.py`,
not re-taken here): a quick lookup's answer round takes 0.9 to 1.1 s, a first audio about 0.8 s
after its sentence (`wait_lines.FIRST_AUDIO_MS`). REASONED here, for want of recorded per-turn
data (the #522 debug panel has produced no kept turn_debug lines yet): a gap starts to feel dead
at about 1.2 s (the ticket's number) and must not run past about 1.5 s; 0.5 s is how recent text
must be to count as a model that is streaming. Re-tune the constants below from real
`turn_debug` lines once a batch of visits exists.

Pure: no clock, no audio. The door passes its own clock readings in.
"""

from __future__ import annotations

# A sound must start before this much silence has passed since the last one ended.
SILENCE_BUDGET_S = 1.2
# The chained holding lines on the demo: the first after the budget, the rest close enough that no
# gap passes about 1.5 s (the phone's are 1.5 s and 2.5 s).
DEMO_FIRST_GAP_MS = 1_200
DEMO_NEXT_GAP_MS = 1_500
# Text that arrived this recently means the model is talking, and a line would only be in its way.
STREAM_FRESH_S = 0.5


def lookup_line_due(*, last_end: float, tool_end: float) -> float:
    """When a lookup's own line ("Checking the calendar.") is due, on the door's clock: when the
    silence since the last sound reaches the budget, and never before the tool has returned.

    `last_end`: when the last sound of the turn ends. `tool_end`: when the lookup returned. An
    answer that lands before then finds the line not yet due and drops it (`lookup_line`), so a
    fast answer gets none. There is deliberately no prediction of the answer from the first
    round's speed: round 1 precedes its tool, so a skip needed a first round of about 0.3 s, which
    no real round is, and "round 2 takes as long as round 1" failed on its own test (#524 review).
    """
    return max(last_end + SILENCE_BUDGET_S, tool_end)
