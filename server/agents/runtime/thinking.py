"""How hard the model thinks before it answers: `LEGION_AGENTS_THINKING` (Kevin, 2026-12-03).

The agent turn only: `agents/legion/turn.py` hands `level_for` to the loop as `LoopHooks.thinking`.
The web door runs the same loop with hooks of its own and never sends a level.

Unset (the default), no `thinkingConfig` is sent and every request is byte-for-byte what it was:
the model thinks at its own default. Set, it names a level for the first round and, after a comma,
one for every round that follows a tool result:

    LEGION_AGENTS_THINKING=minimal          every round at minimal
    LEGION_AGENTS_THINKING=minimal,low      minimal first; low once a tool result is in the turn
    LEGION_AGENTS_THINKING=,low             the model's default first; low after a tool result

"After a tool result" is read off the request itself: the last content holds a function response.
So a first round that follows the router's own reads (ADR 0097) counts as one.

The levels are Gemini's `thinkingLevel` for gemini-3.5-flash-lite, from Google's thinking guide
(https://ai.google.dev/gemini-api/docs/thinking, served at aistudio.google.com/docs/thinking, read
2026-12-03): minimal (the model's default there), low, medium, high. That model refuses
`thinkingBudget` (HTTP 400, probed 2026-12-03). A word that is not a level sends nothing for that
round, as unset does: a typo must never turn every turn into an HTTP 400.
"""

from __future__ import annotations

import os

ENV = "LEGION_AGENTS_THINKING"
LEVELS = ("minimal", "low", "medium", "high")


def _level(word: str) -> str | None:
    word = word.strip().lower()
    return word.upper() if word in LEVELS else None


def levels() -> tuple[str | None, str | None]:
    """(first round, after a tool result); None sends no `thinkingConfig`."""
    first, _, after = os.environ.get(ENV, "").partition(",")
    return _level(first), _level(after if after else first)


def after_tool(contents: list[dict]) -> bool:
    last = contents[-1] if contents else {}
    return any("functionResponse" in part for part in last.get("parts") or ())


def level_for(contents: list[dict]) -> str | None:
    first, after = levels()
    return after if after_tool(contents) else first
