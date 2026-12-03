"""The turn kinds, in one place below `limbs` and the voice pipeline (both import it).

`user` is his words (typed or spoken). `say` speaks a client's own line, no model. The four PROMPT
kinds are turns the ENGINE composes from facts the client (or the engine's own reads) hands over:
the assistant speaks first, so there are no words of his in them. That is the line the whole
engine draws: a prompt turn carries no `transcript` and no `audio`, and so it skips everything
that reads his words (the crisis pre-check, the gentle-distress check, the router, the late-answer
path, the board's turn marker). Every path that DOES carry his words keeps those checks.

A prompt turn's row is told apart by `route_reason` (set when the row is made, so a turn that
crashed before it finished is still known for what it was); nothing else about `AgentTurn` changed.
"""

from __future__ import annotations

# Order is the order the attach answer lists them in.
PROMPT_KINDS = ("greeting", "check_in", "proactive", "opener")
BUILT_KINDS = ("user", "say", *PROMPT_KINDS)
ALL_KINDS = ("user", "greeting", "opener", "check_in", "proactive", "say")


def is_prompt_row(route_reason: str | None) -> bool:
    """Whether a stored turn's `route_reason` marks a prompt-kind turn."""
    return route_reason in PROMPT_KINDS
