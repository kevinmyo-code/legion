"""LAB-517 T1b: a tool's screen card rides the engine turn's `tool` event.

- The card is on the event for a member, and only the kinds /try had for a recruiter.
- It is never in what the model is sent, and never in a checkpoint.
- A tool event with no card has no `card` field, so an older phone sees today's shape.
"""

from __future__ import annotations

import json

import pytest

from agents.evals.runner import member_request
from agents.legion import guards, specs
from agents.legion.flags import TURN_ENV
from agents.legion.gateway import LegionGateway
from agents.models import AgentCheckpoint
from agents.runtime import events as ev
from agents.runtime import model as m
from agents.runtime.tools import ToolCall
from engine_mcp.tools import ToolResult

pytestmark = pytest.mark.django_db


def _events(response) -> list[tuple[str, dict]]:
    body = b"".join(response.streaming_content).decode()
    out = []
    for block in body.strip().split("\n\n"):
        lines = dict(line.split(": ", 1) for line in block.splitlines())
        out.append((lines["event"], json.loads(lines["data"])))
    return out


def _state(user):
    from agents.graph.state import TurnState

    return TurnState(
        turn_id="t",
        conversation_id="c",
        seq=1,
        household_id=str(user.household.id),
        member_id=str(user.pk),
        client="test",
        transcript="x",
    )


def test_a_tool_event_has_a_card_field_only_when_there_is_a_card():
    assert "card" not in ev.tool_ended("a", True, "ok", None).data
    card = {"card": "bars", "title": "T"}
    assert ev.tool_ended("a", True, "ok", None, card).data["card"] == card


def test_a_tool_card_rides_the_event_and_never_the_model_or_a_checkpoint(auth_client, monkeypatch):
    monkeypatch.setenv(TURN_ENV, "on")
    monkeypatch.setenv("LEGION_AGENTS_BRAIN_DEFAULT", "engine")
    monkeypatch.setenv("LEGION_GEMINI_KEY", "test-key-not-real")
    holder = {}

    def factory(key):
        holder["model"] = m.FakeModel([m.call("read_list", {}), m.say("You have two reminders.")])
        return holder["model"]

    monkeypatch.setattr("agents.views.GeminiClient", factory)
    card = {"card": "bars", "title": "CARDMARK", "key": "k1"}
    monkeypatch.setattr(
        "agents.legion.gateway.run_engine_tool",
        lambda request, tool, args: ToolResult(text="two reminders", card=card),
    )
    response = auth_client.post("/api/agents/turn", {"transcript": "my reminders"}, format="json")
    tool = [d for k, d in _events(response) if k == "tool"]
    assert tool and tool[0]["card"] == card
    # Not to the model: no request carries the card.
    sent = [r.contents for r in holder["model"].requests]
    assert "CARDMARK" not in json.dumps(sent, default=str)
    # Not to storage: no checkpoint (state or events) holds it.
    rows = list(AgentCheckpoint.objects.all())
    assert rows and "CARDMARK" not in json.dumps([[r.state, r.events] for r in rows], default=str)


@pytest.mark.parametrize("kind", ["board", "readings", "status_list", "trend"])
def test_a_recruiter_gets_no_general_kind_on_a_tool_card(household_a, monkeypatch, kind):
    from household.models import HouseholdMember, User

    household_a.is_demo_visit = True
    household_a.save(update_fields=["is_demo_visit"])
    visitor = User.objects.create_user(email="visitor-cards@example.com", password=None)
    HouseholdMember.objects.create(
        user=visitor, household=household_a, role=HouseholdMember.RECRUITER
    )
    cards = iter([{"card": kind, "title": "T"}, {"card": "bars", "title": "T"}])
    monkeypatch.setattr(
        "agents.legion.gateway.run_engine_tool",
        lambda request, tool, args: ToolResult(text="x", card=next(cards)),
    )
    # The gateway's recruiter fence runs first, so it is lifted to reach the card seam.
    monkeypatch.setattr("agents.legion.gateway.guards.check_call", lambda *a, **k: guards.ALLOW)
    gateway = LegionGateway(member_request(visitor))
    spec = specs.spec("generalist")
    general = gateway.call(_state(visitor), spec, ToolCall("1", "read_list", {}), 6)
    allowed = gateway.call(_state(visitor), spec, ToolCall("2", "read_list", {}), 6)
    assert general.card is None
    assert allowed.card == {"card": "bars", "title": "T"}
    assert "card" not in json.dumps(allowed.response)


def test_a_member_card_reaches_the_outcome(household_user, household_a, monkeypatch):
    card = {"card": "board", "title": "T", "key": "board"}
    monkeypatch.setattr(
        "agents.legion.gateway.run_engine_tool",
        lambda request, tool, args: ToolResult(text="x", card=card),
    )
    gateway = LegionGateway(member_request(household_user))
    out = gateway.call(
        _state(household_user), specs.spec("generalist"), ToolCall("1", "read_list", {}), 6
    )
    assert out.card == card and "card" not in json.dumps(out.response)
