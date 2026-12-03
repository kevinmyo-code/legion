"""The router's guard: words that say a turn needs a tool only the generalist holds (ADR 0096,
sprint 3b T2 fix round 1).

A specialist declares only its own tools, so a question it cannot serve gets an apology where the
generalist would have answered. The reviewer's examples ("do you recall what I told you" went to
fleet on the word `recall`; "remember my budget is X" to money; "weather for my meeting" to day)
were all one shape: a domain word present, and a word for another tool family present too. So a
domain hit alone does not route. `decide` routes to a specialist only when the words hit that
domain AND `hit` finds nothing here; when in doubt the generalist answers, which costs a model
round, never a wrong answer.

`FAMILIES` is every tool the generalist holds that no specialist does, grouped by what the person
asks for, plus the tool-less families: words that ask for a tool no engine spec lists (the phone
answers time and mail) or that are too broad to name a specialist's tool. Sprint 3b T3 made
memory, goals, body, places, music and the phone's actions specialists (`concierge`, `body`,
`places`, `phone`), each with NARROW phrases of its own; what is left here for them is their broad
words (`memory_vague`, `body_vague`, `lookup`, `phone_vague`), and a family may name no tool a
specialist holds. `router.guarded` takes a specialist's own phrase out of the words before this
module looks, so "my weight" is body's though "weight" is a guard word.
`tests/test_agents_router.py` fails when a generalist-only tool is in no family (so a new tool
must say which words belong to it), when a family has no terms, and when a family's own example
sentence is not caught; `tests/test_agents_router_corpus.py` fails when a specialist's phrase
alone does not route to it, or a guard word alone does not go to the generalist.

Terms are plain phrases matched on word boundaries over the lower-cased words. Deliberately
absent: `lunch`, `dinner`, `food` (spending words: "can I afford lunch" is the money specialist's
own case), `remind` (the day lexicon's own) and `schedule`.
"""

from __future__ import annotations

import re
from dataclasses import dataclass


@dataclass(frozen=True)
class Family:
    name: str
    tools: tuple[str, ...]  # generalist-only engine tools this family's words ask for
    terms: tuple[str, ...]
    example: str  # a sentence the family must catch (a test)


FAMILIES: tuple[Family, ...] = (
    # First, so "ask Claude to remember ..." is the Claude session's, not memory's.
    Family(
        "claude",
        ("claude_check", "claude_send", "claude_answer", "claude_assign"),
        (
            "claude",
            "claude session",
            "alienware",
            "work laptop",
            "my laptop",
            "my laptops",
        ),
        "send that to my Claude session",
    ),
    # Sprint 3b T3: memory, goals, body, places, music and phone became specialists (concierge,
    # body, places, phone: their narrow phrases are THEIR `router.terms`). What stays here is the
    # broad words each family used to hold, with no tool to pin: said alone they are not a reason
    # to leave the generalist, and a specialist's own phrase that contains one is taken out of the
    # words before this looks (`router.guarded`), so "how's my weight" still reaches body.
    Family(
        "memory_vague",
        (),
        ("remember", "remembered", "forget", "forgot"),
        "remember to buy milk",
    ),
    Family(
        "body_vague",
        (),
        (
            "body",
            "energy",
            "lift",
            "lifting",
            "training",
            "sleep",
            "slept",
            "weight",
            "target",
            "targets",
            "objective",
            "objectives",
            "aim to",
            # Fix round 1 (the T3 review): words said about food, a scale and a log, whose tool
            # the body specialist does not hold. "how many calories in an egg" is the web's,
            # "I weigh 180 pounds" and "how much protein did I eat" are record tools' (no body
            # tool logs a weigh-in or reads what was eaten). Body's own phrases that hold them
            # ("my calories", "my macros", "saved meal") are taken out first (`router.guarded`).
            "calorie",
            "calories",
            "protein",
            "carbs",
            "macro",
            "macros",
            "meal",
            "meals",
            "diet",
            "weigh",
            "weighed",
            "weighing",
            # "how much have I saved toward my goals" needs the ledger as well as the goals: the
            # generalist holds both, and no read of savings is a body tool.
            "saved toward",
            "saving toward",
        ),
        "how many calories are in an egg",
    ),
    Family(
        "weather",
        (),
        (
            "weather",
            "rain",
            "raining",
            "rainy",
            "forecast",
            "temperature",
            "snow",
            "snowing",
            "storm",
            "umbrella",
            "humid",
            "windy",
            "conditions",
        ),
        "is it going to rain",
    ),
    Family(
        "web",
        ("web_search", "brief_latest", "github_status"),
        (
            "web",
            "internet",
            "online",
            "google",
            "search",
            "look up",
            "lookup",
            "news",
            "headline",
            "headlines",
            "brief",
            "briefing",
            "github",
            "find out",
            "game",
            "games",
            "score",
            "scores",
            "scored",
            "scoring",
            "sports",
            "who won",
            "who wins",
        ),
        "search the web for car maintenance tips",
    ),
    Family(
        "greeting",
        ("greeting_facts",),
        (
            "hello",
            "good morning",
            "good afternoon",
            "good evening",
            "good night",
            "how are you",
            "who are you",
            "who am i",
        ),
        "good morning",
    ),
    Family(
        "catalog",
        ("list_tables",),
        ("what can you do", "what do you track", "tables", "capabilities"),
        "what can you do",
    ),
    # Looking something up about a place (hours, traffic, an address): the web's or the phone's
    # job, no places tool answers it. The places specialist's own phrases (`places.yaml`:
    # directions, navigate, take me to, how far, where i parked) are not here.
    Family(
        "lookup",
        (),
        (
            "hours",
            "holiday",
            "holidays",
            "open now",
            "closes",
            "close",
            "closing",
            "nearby",
            "near me",
            "traffic",
            "address",
            "map",
            "maps",
            "route",
            "parked",
            "parking",
            "rename",
            "place",
            "places",
        ),
        "what are the hours for the pharmacy",
    ),
    Family(
        "docs",
        ("legion_docs", "show_diagram"),
        (
            "docs",
            "documentation",
            "diagram",
            "architecture",
            "adr",
            "how do you work",
            "how does legion",
        ),
        "show me a diagram of how you work",
    ),
    Family(
        "board",
        ("board_status", "lab_status", "add_backlog_idea"),
        (
            "backlog",
            "board",
            "idea",
            "ideas",
            "feature request",
            "ticket",
            "tickets",
            # Never a bare "lab": a student's "physics lab due tomorrow" or "chem lab report" is
            # coursework, and the word would take it from the day specialist (LAB-517 T2 review).
            # Only a phrase no class says names the workbench Lab.
            "lab status",
        ),
        "add an idea to the backlog",
    ),
    Family(
        "procedures",
        ("run_procedure",),
        ("procedure", "procedures", "routine", "routines", "playbook"),
        "run my evening routine",
    ),
    # What is in the house and what to eat: `read_records` (pantry rows) and `suggest_meal` are
    # held by the generalist; day and money hold neither. No tool name to pin here, `read_records`
    # is not generalist-only (round 2 residuals). Bare "groceries" is absent: "how much have I
    # spent on groceries" is the money specialist's own case (`grocery_spend`).
    Family(
        "pantry",
        (),
        (
            "fridge",
            "freezer",
            "cupboard",
            "pantry",
            "in groceries",
            "groceries left",
            "leftovers",
            "what should i eat",
            "what to eat",
            "something to eat",
            "recipe",
            "recipes",
            "cook",
            "cooking",
        ),
        "what do I have in the fridge",
    ),
    # Sprint 3b T7: standing watches (the phone's `watch` tool, now engine tools). "Tell me when my
    # balance drops" holds a money word and this family's: the money specialist has no watch tool.
    Family(
        "watches",
        ("list_watches", "set_watch", "pause_watch", "remove_watch"),
        (
            "watch",
            "watches",
            "watching",
            "stop watching",
            "alert me",
            "notify me",
            "tell me when",
            "let me know when",
            "keep an eye on",
        ),
        "set a watch for any charge over 200",
    ),
    # Phone-side tools, reached through the relay: no engine tool name to list.
    Family(
        "time",
        (),
        (
            "what time",
            "the time",
            "time is it",
            "current time",
            "how much time",
            "clock",
        ),
        "what time is it",
    ),
    Family(
        "mail",
        (),
        (
            "email",
            "emails",
            "e-mail",
            "mail",
            "inbox",
            "gmail",
            "message",
            "messages",
            "text",
            "sms",
        ),
        "read my latest email",
    ),
    # The phone's own actions (timers, music, the flashlight) are the phone specialist's, by its
    # narrow phrases (`phone.yaml`). Bare, these words could mean much else (a phone call, a
    # track of the day, pause the plan): the generalist keeps them.
    Family(
        "phone_vague",
        (),
        (
            "play",
            "open",
            "launch",
            "track",
            "pause",
            "phone",
            "dial",
            "call",
            "calls",
        ),
        "play that",
    ),
)

# Oblique distress has no family here. Its phrases live in ONE place,
# `agents/voice/distress_phrases.py` (strong phrases anywhere, weak ones only at the end of their
# clause), and `router.decide` imports it, so the router and the gentle check cannot
# disagree on what counts. This module held its own wider list (3b T3 fix round 1) until the two
# met; that list is deleted, not mirrored.


_PATTERNS = tuple(
    (f.name, re.compile(r"\b(" + "|".join(re.escape(t) for t in f.terms) + r")\b"))
    for f in FAMILIES
)


# "remind me to call the dentist": the reminder is the day specialist's own write, the call is not
# made now, so the phone family's "call" does not see it (only the "to call" goes: the words
# between, "remind me to check the weather and to call mom", still count).
_REMINDER_TO_CALL = re.compile(r"(\b(?:remind|reminder)\b[^.?!]*?)\bto call\b")


def without_reminder_calls(words: str) -> str:
    """`words` without the "to call" of a reminder (see `_REMINDER_TO_CALL`). The router takes it
    out BEFORE it removes the specialists' phrases, because "reminder" is one of them."""
    return _REMINDER_TO_CALL.sub(r"\1", words)


def hit(words: str) -> str | None:
    """The first family whose words are in `words` (already lower-cased and calmed), else None."""
    words = without_reminder_calls(words)
    for name, pattern in _PATTERNS:
        if pattern.search(words):
            return name
    return None


def classified_tools() -> frozenset[str]:
    return frozenset(t for f in FAMILIES for t in f.tools)
