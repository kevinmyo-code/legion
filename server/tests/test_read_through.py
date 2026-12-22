"""Third-party text marks its turn (round 3, 2026-11-09; `assistant/read_through.py`).

On the web assistant a turn that ran `web_search` is marked once; nobody's search taints another
member's conversation; a door's third-party read taints its own request and refuses a write
there; only third-party tools log `read_through`. The `remember` cases left with `member_memory/`
in the demo-only prune (2026-12-16); every other write's refusal is `test_write_guard.py`'s.
"""

from __future__ import annotations

import logging
from types import SimpleNamespace

import pytest
from django.db import DatabaseError

from assistant import read_through
from assistant.models import ReadThroughTurn
from engine_mcp import tools as engine_tools
from engine_mcp import web_search
from tests.conftest import _member
from tests.test_assistant import _start, browser, google  # noqa: F401 - fixture

pytestmark = [pytest.mark.django_db, pytest.mark.usefixtures("google")]

@pytest.fixture(autouse=True)
def _web_voice_engine(both_web_engines):
    """Blind review finding 11: this suite runs on both web voice engines."""
    return both_web_engines


@pytest.fixture(autouse=True)
def fake_web(monkeypatch):
    """`web_search` answers from a fixed page, never the network."""
    monkeypatch.setattr(
        web_search,
        "search",
        lambda query, **_: web_search.WebAnswer(
            query=query,
            answer="Example Motors says the pump fails at 60,000 miles.",
            sources=[{"title": "Example Motors", "url": "https://example.com/pump"}],
        ),
    )


@pytest.fixture
def mcp_on(settings):
    settings.LEGION_MCP = True


def _mint(client) -> str:
    response = _start(client, utc_offset_minutes=0)
    assert response.status_code == 200, response.data
    return str(response.data["conversation_id"])


def _tool(client, name, args, conversation_id=None, turn=None):
    body = {"name": name, "args": args}
    if conversation_id is not None:
        body["conversation_id"] = conversation_id
    if turn is not None:
        body["turn"] = turn
    response = client.post("/api/assistant/tool", body, format="json")
    assert response.status_code == 200, response.data
    return response.data


# =============================================================================
# The web assistant: one turn
# =============================================================================


def test_one_search_marks_its_turn_once(household_user):
    web = browser(household_user)
    conversation = _mint(web)
    for _ in range(2):
        _tool(web, "web_search", {"query": "water pump life"}, conversation, turn=0)
    assert ReadThroughTurn.objects.count() == 1


def test_another_members_search_taints_nobody_else(household_user, household_a):
    mine, theirs = browser(household_user), browser(_member(household_a, "member-b@example.com"))
    their_conversation = _mint(theirs)
    _tool(theirs, "web_search", {"query": "water pump life"}, their_conversation, turn=0)
    # Naming someone else's conversation marks nothing of theirs and reads none of their marks.
    _tool(mine, "web_search", {"query": "x"}, their_conversation, turn=1)
    assert list(ReadThroughTurn.objects.values_list("turn", flat=True)) == [0]


# =============================================================================
# Fail closed: a mark that cannot be written, or read
# =============================================================================


@pytest.fixture(autouse=True)
def no_failed_marks():
    read_through._UNMARKED.clear()
    yield
    read_through._UNMARKED.clear()


def _fail(*_args, **_kwargs):
    raise DatabaseError("the database is gone")


# =============================================================================
# No turn the engine can see: /mcp, and a web call naming no conversation
# =============================================================================


# =============================================================================
# One request that reads the web and then writes (a procedure's steps)
# =============================================================================


def test_run_engine_tool_flags_a_third_party_tool_before_its_handler(household_user):
    request = SimpleNamespace(user=household_user, path="/mcp", auth=None)
    engine_tools.run_tool(request, "legion_docs", {"query": "reconciliation gate"})
    assert not read_through.read_third_party(request)
    engine_tools.run_tool(request, "web_search", {"query": "water pump life"})
    assert read_through.read_third_party(request)
    assert read_through.write_refusal(request, "add_checklist_item") is not None


def _read_through_lines(caplog):
    return [r.getMessage() for r in caplog.records if r.getMessage().startswith("read_through")]


def test_a_web_turn_logs_read_through_with_the_source_and_no_content(household_user, caplog):
    caplog.set_level(logging.INFO, logger="assistant.read_through")
    web = browser(household_user)
    conversation = _mint(web)
    _tool(web, "web_search", {"query": "example private query"}, conversation, turn=0)
    assert _read_through_lines(caplog) == ["read_through source=web_search"]
    logged = " ".join(r.getMessage() for r in caplog.records if r.name == "assistant.read_through")
    for content in ("example private query", "Example Motors", "example.com", conversation):
        assert content not in logged


def test_each_door_logs_read_through_and_other_tools_log_nothing(household_user, caplog):
    caplog.set_level(logging.INFO, logger="assistant.read_through")
    request = SimpleNamespace(user=household_user, path="/mcp", auth=None)
    engine_tools.run_tool(request, "legion_docs", {"query": "reconciliation gate"})
    assert _read_through_lines(caplog) == []
    engine_tools.run_tool(request, "web_search", {"query": "water pump life"})
    assert _read_through_lines(caplog) == ["read_through source=web_search"]


def test_the_third_party_set_is_what_the_module_doc_says():
    assert read_through.THIRD_PARTY_TOOLS == {"web_search", "github_status"}
    assert read_through.THIRD_PARTY_TOOLS <= set(engine_tools.TOOLS_BY_NAME)
