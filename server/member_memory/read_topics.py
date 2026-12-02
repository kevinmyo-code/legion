"""The one-line topic a read-through turn is stored as (issue #549, ADR 0075 amended 2026-12-01).

A turn that read outside text is not kept (CLAUDE.md section 7), and until #549 that dropped its
topic too: a call about assignments, then the weather, then something else was later recalled
without the weather. Now such a turn is stored as a stub the code writes: "Asked about the
weather." The phrase comes from the NAMES of the tools the turn called, through the fixed map
below, and from nothing else: never the person's words (they may quote or react to the outside
text), never a tool argument, never a result. A name the map does not know adds no phrase.

The request carries tool names only, never arguments, so a tool that can read several things gets
a phrase that is true for all of them (`get_sitrep` brings the weather, the news or both).
"""

from __future__ import annotations

from agents.legion.redact import READ_THROUGH_TOOLS, is_mail_tool

TOPICS: dict[str, str] = {
    "search_mail": "email",
    "read_mail": "email",
    "ask_mail": "email",
    "email": "email",
    "get_sitrep": "the weather or the news",
    "brief_latest": "the news",
    "web_search": "something looked up on the web",
    "browser": "a web page",
    "github_status": "GitHub",
    "track_package": "a package",
    "flight_status": "a flight",
}

# A read the client flagged (a look, a grounding, a redacted line) with no tool name to go by.
UNNAMED_TOPIC = "something looked up"
# The turn right after a read: it may echo the outside text (ADR 0090), so only its place is kept.
CARRY_TEXT = "Followed up after a lookup. What was said is not kept."


def topic(tool_names: list[str]) -> str:
    """The stub's one sentence, from tool names alone."""
    phrases: list[str] = []
    for name in tool_names:
        phrase = TOPICS.get(name) or ("email" if is_mail_tool(name) else None)
        if phrase and phrase not in phrases:
            phrases.append(phrase)
    if not phrases:
        phrases = [UNNAMED_TOPIC]
    return "Asked about " + " and ".join(phrases) + "."


def unmapped() -> set[str]:
    """Read-through tool names with no phrase: a drift guard for the test."""
    return {name for name in READ_THROUGH_TOOLS if name not in TOPICS and not is_mail_tool(name)}
