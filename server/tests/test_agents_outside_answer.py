"""What the next turn replays of a turn that read outside text (ADR 0090): a note that it was
answered and is done, never the search's words, its query or a bare placeholder. A bare
placeholder left the question looking unanswered, and the model kept going back to it. Made-up
place and figures."""

from __future__ import annotations

import json
import re
from pathlib import Path

from agents.legion import redact

ROOT = Path(__file__).resolve().parents[2]
ANSWERED = (
    "(Answered from a web search or other outside text. That answer was not kept. "
    "Done unless he asks again.)"
)
INSTRUCTION = (
    "A reply marked as answered from a web search or other outside text is finished: never go "
    "back to it on your own. If he asks about that topic again, look it up again; never answer "
    "it from memory. If he asks what you said there or where you read it, say answers read from "
    "outside (the web, a mail, the news brief) are not kept, and offer to read it or look it up "
    "again."
)


def _search_turn(*model_texts: str) -> list[dict]:
    return [
        {"role": "user", "parts": [{"text": "how much is a flat in Invented City"}]},
        {
            "role": "model",
            "parts": [
                {
                    "functionCall": {
                        "name": "web_search",
                        "args": {"query": "flat rent Invented City"},
                    }
                }
            ],
        },
        {
            "role": "user",
            "parts": [
                {
                    "functionResponse": {
                        "name": "web_search",
                        "response": {"message": "Invented City flats rent for 1,900 a month."},
                    }
                }
            ],
        },
        {"role": "model", "parts": [{"text": t} for t in model_texts]},
    ]


def test_the_reply_after_a_web_search_is_replayed_as_the_answered_note():
    stored = redact.history_for_storage(
        _search_turn("A flat there is about 1,900 a month."), outside={"web_search"}
    )
    assert stored[-1]["parts"] == [{"text": ANSWERED}]
    assert "1,900" not in json.dumps(stored)


def test_the_search_query_is_not_replayed():
    stored = redact.history_for_storage(_search_turn("About 1,900."), outside={"web_search"})
    assert "Invented City" not in json.dumps(stored[1:])
    call = stored[1]["parts"][0]["functionCall"]
    assert call["name"] == "web_search" and call["args"] == redact.OUTSIDE_ARGS


def test_a_reply_in_several_parts_leaves_one_note():
    stored = redact.history_for_storage(
        _search_turn("A flat there is about 1,900.", " Prices rose last year."),
        outside={"web_search"},
    )
    assert stored[-1]["parts"] == [{"text": ANSWERED}]


def test_the_phone_and_the_engine_use_the_same_note():
    rules = ROOT / "app/src/main/java/com/kevin/legion/service/cascade/CascadeRules.kt"
    block = rules.read_text(encoding="utf-8").split("const val OUTSIDE_ANSWER_NOTE =", 1)[1]
    block = block.split("\n\n", 1)[0]
    phone = "".join(re.findall(r'"([^"]*)"', block))
    assert phone == ANSWERED == redact.OUTSIDE_ANSWER_NOTE


def test_the_engine_prompt_carries_the_instruction_line():
    prompt = " ".join((ROOT / "server/agents/specs/generalist.md").read_text("utf-8").split())
    assert INSTRUCTION in prompt


def test_a_follow_up_looks_up_only_a_specific_fact_again():
    # Kevin, 2026-12-04: one search chained a search onto every follow-up. Only a specific fact
    # the search returned is looked up again; an opinion on the same topic is the model's own.
    prompt = " ".join((ROOT / "server/agents/specs/generalist.md").read_text("utf-8").split())
    assert '"That topic again" means only asking for a specific fact that search returned' in prompt
    assert "never repeat that fact from memory" in prompt
    assert "An opinion, a suggestion or chat about the same topic" in prompt
    assert "answered from what you know, with no search" in prompt


def test_every_specialist_answers_from_its_own_knowledge_by_default():
    from agents.specs.locked import LOCKED
    from assistant.prompt import MEMORY_CLAUSE

    line = "Opinions, suggestions and plans you are asked to make are chat too"
    assert line in LOCKED and "with no tool and no search" in LOCKED
    # Saving is never the model's own choice on the engine brain; the web door is unchanged.
    assert "never call remember on your own" in LOCKED
    assert "never call remember on your own" not in MEMORY_CLAUSE


def test_the_engine_recalls_a_memory_only_when_asked():
    # The phone's trigger (`MemoryToolbox.DESCRIPTION`): recall on an ask, never before every
    # answer about his life, which would run a tool on chat. The web door keeps its own.
    from agents.specs.locked import LOCKED
    from assistant.prompt import MEMORY_CLAUSE

    ask = "When they ask what you remember or mention someone or something from before"
    assert ask in LOCKED and "Before answering anything about their past" not in LOCKED
    assert "Before answering anything about their past" in MEMORY_CLAUSE


def test_the_engine_prompt_keeps_the_chat_first_rule():
    """Presence, in the style of the phone's `AriaBrainHonestyClauseTest`: chat is the default
    (Kevin, 2026-11-25, #449), lost once when the brain moved to the engine. Both halves and both
    examples, in every specialist's prompt, and the same words as the phone's clause."""
    from agents.legion.specs import load_specs
    from agents.legion.turn import system_for
    from agents.specs.locked import LOCKED
    from assistant.prompt import CHAT_FIRST_CLAUSE

    for words in (
        "Always call the matching tool before claiming you've done something.",
        "Chat and general questions need no tool.",
        "Use his calendar, memory or records only when asked about them;",
        "confirm a memory save only when asked.",
        '"I love hiking" gets a reply, not a save;',
        '"how far is the moon?" an answer, not a calendar check.',
    ):
        assert words in CHAT_FIRST_CLAUSE and words in LOCKED, words
    for name, spec in load_specs().items():
        assert CHAT_FIRST_CLAUSE in system_for(spec, None), name


def test_the_chat_first_rule_is_the_phones_word_for_word():
    from assistant.prompt import CHAT_FIRST_CLAUSE
    from tests.kotlin_strings import ANDROID_SRC, read_constant

    phone = read_constant(ANDROID_SRC / "ai" / "AriaBrain.kt", "CHAT_FIRST_CLAUSE")
    assert phone == CHAT_FIRST_CLAUSE, "the engine's chat-first rule drifted from the phone's"


def test_a_plain_news_ask_always_searches():
    prompt = " ".join((ROOT / "server/agents/specs/generalist.md").read_text("utf-8").split())
    assert "A plain ask for the news or today's headlines always gets a fresh web_search" in prompt
    assert '"not kept" is about an answer already given, never a reason to refuse' in prompt


def _replayed(*turns: list[dict]) -> list[dict]:
    history = []
    for contents in turns:
        history.extend(redact.history_for_storage(contents, outside={"web_search"}))
    return redact.for_replay(history)


def test_a_replayed_search_leaves_no_call_its_tool_would_refuse():
    # 12-04: three news turns in a row each called web_search({"note": ...}) first, copied from
    # the stub of the search before, and spent a round on the schema's refusal.
    from engine_mcp.tools import TOOLS_BY_NAME

    replayed = _replayed(_search_turn("About 1,900."), _search_turn("Still about 1,900."))
    calls = [p["functionCall"] for c in replayed for p in c["parts"] if "functionCall" in p]
    for call in calls:
        assert not list(TOOLS_BY_NAME[call["name"]].validator.iter_errors(call["args"]))
    assert redact.OUTSIDE_ARGS not in [call["args"] for call in calls]
    assert [c["parts"] for c in replayed if c["role"] == "model"] == [[{"text": ANSWERED}]] * 2
    assert all(c["parts"] for c in replayed)


def test_a_call_before_the_outside_read_keeps_its_exchange():
    turn = [
        {"role": "user", "parts": [{"text": "what do I owe and what is in the news"}]},
        {
            "role": "model",
            "parts": [
                {"functionCall": {"name": "budgets", "args": {}}},
                {"functionCall": {"name": "web_search", "args": {"query": "news"}}},
            ],
        },
        {
            "role": "user",
            "parts": [
                {"functionResponse": {"name": "budgets", "response": {"message": "Two left."}}},
                {"functionResponse": {"name": "web_search", "response": {"message": "A story."}}},
            ],
        },
        {"role": "model", "parts": [{"text": "Two budgets left, and one story."}]},
    ]
    replayed = _replayed(turn)
    assert replayed[1]["parts"] == [{"functionCall": {"name": "budgets", "args": {}}}]
    assert [p["functionResponse"]["name"] for p in replayed[2]["parts"]] == ["budgets"]


def test_a_turn_with_no_outside_read_replays_as_stored():
    stored = redact.history_for_storage(_search_turn("About 1,900."))
    assert redact.for_replay(stored) == stored
