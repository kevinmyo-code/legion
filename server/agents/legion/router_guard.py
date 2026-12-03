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
asks for, plus the families of tools that live on the phone (time, mail, music, phone actions),
which no engine spec lists (the phone answers them), so they have no tool name to pin.
`tests/test_agents_router.py` fails when a generalist-only tool is in no family (so a new tool
must say which words belong to it), when a family has no terms, and when a family's own example
sentence is not caught.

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
    Family(
        "memory",
        ("recall_memory", "search_past_chats", "list_memories", "remember", "forget_memory"),
        (
            "remember",
            "remembered",
            "forget",
            "forgot",
            "memory",
            "memories",
            "recall what",
            "do you recall",
            "can you recall",
            "you recall",
            "told you",
            "i told",
            "did i tell",
            "what do you know about",
            "we talk",
            "we talked",
            "we discuss",
            "we discussed",
            "we spoke",
            "last time we",
            "past chats",
            "our chat",
            "our conversation",
        ),
        "do you recall what I told you about my sister",
    ),
    Family(
        "goals",
        ("list_goals", "set_goal", "close_goal"),
        (
            "goal",
            "goals",
            "objective",
            "objectives",
            "target",
            "targets",
            "spend less",
            "save more",
            "cut back",
            "aim to",
        ),
        "set a goal to spend less on food",
    ),
    Family(
        "body",
        (
            "get_energy_estimate",
            "get_weight_trend",
            "list_saved_meals",
            "set_body_profile",
            "log_waist",
            "save_meal",
            "delete_saved_meal",
            "log_saved_meal",
            "accept_energy_proposal",
            "dismiss_energy_proposal",
            "get_todays_workout",
            "start_workout",
            "tick_workout_set",
            "swap_exercise",
            "finish_workout",
            "get_exercise_alternatives",
            "propose_programme_change",
            "accept_programme_change",
            "dismiss_programme_change",
            "suggest_meal",
            "log_meal_option",
            "get_body_plan",
            "draft_body_plan",
            "lock_body_plan",
            "discard_body_plan",
        ),
        (
            "workout",
            "workouts",
            "exercise",
            "exercises",
            "gym",
            "lift",
            "lifting",
            "training",
            "reps",
            "calorie",
            "calories",
            "protein",
            "carbs",
            "macro",
            "macros",
            "meal",
            "meals",
            "diet",
            "weight",
            "weigh",
            "weighed",
            "waist",
            "sleep",
            "slept",
            "body",
            "programme",
            "energy",
            "hungry",
            "snack",
        ),
        "what is my workout schedule",
    ),
    Family(
        "weather",
        ("check_conditions",),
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
    Family(
        "places",
        ("rename_place",),
        (
            "place",
            "places",
            "rename",
            "directions",
            "navigate",
            "navigation",
            "route",
            "take me",
            "drive to",
            "how far",
            "map",
            "maps",
            "nearby",
            "near me",
            "where am i",
            "address",
            "traffic",
            "hours",
            "holiday",
            "holidays",
            "closes",
            "parked",
            "parking",
        ),
        "how do I get directions to the airport",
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
        ("board_status", "add_backlog_idea"),
        ("backlog", "board", "idea", "ideas", "feature request", "ticket", "tickets"),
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
            "alarm",
            "timer",
            "stopwatch",
            "countdown",
        ),
        "what time is it",
    ),
    Family(
        "mail",
        (),
        ("email", "emails", "e-mail", "mail", "inbox", "gmail", "message", "messages", "text"),
        "read my latest email",
    ),
    Family(
        "music",
        (),
        (
            "play",
            "music",
            "song",
            "songs",
            "track",
            "album",
            "playlist",
            "spotify",
            "volume",
            "pause",
        ),
        "play that song",
    ),
    Family(
        "phone",
        (),
        (
            "dial",
            "call",
            "calls",
            "phone",
            "sms",
            "flashlight",
            "brightness",
            "bluetooth",
            "wifi",
            "turn on",
            "turn off",
            "open",
            "launch",
        ),
        "turn on the flashlight",
    ),
)

_PATTERNS = tuple(
    (f.name, re.compile(r"\b(" + "|".join(re.escape(t) for t in f.terms) + r")\b"))
    for f in FAMILIES
)


# "remind me to call the dentist": the reminder is the day specialist's own write, the call is not
# made now, so the phone family's "call" does not see it (only the "to call" goes: the words
# between, "remind me to check the weather and to call mom", still count).
_REMINDER_TO_CALL = re.compile(r"(\b(?:remind|reminder)\b[^.?!]*?)\bto call\b")


def hit(words: str) -> str | None:
    """The first family whose words are in `words` (already lower-cased and calmed), else None."""
    words = _REMINDER_TO_CALL.sub(r"\1", words)
    for name, pattern in _PATTERNS:
        if pattern.search(words):
            return name
    return None


def classified_tools() -> frozenset[str]:
    return frozenset(t for f in FAMILIES for t in f.tools)
