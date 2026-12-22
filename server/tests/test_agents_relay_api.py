"""engine-brain ticket 04, slice E2: the relay through the dark agents door, with a fake limb.

A turn whose model calls a limb tool ends its stream with `tool_request` and `done
{status: awaiting_limb}`; `POST /api/agents/turn/<id>/tool_result` records the limb's result and
the round's last one streams the rest of the turn. Every refusal case of the brief has a test here.
Google is never called (`FakeModel`, `FakeSpeech`). Every device, tool and word is invented.
"""

# ruff: noqa: F811 - the `engine` fixture is imported from the voice turn tests

from __future__ import annotations

import json

import pytest
from rest_framework.test import APIClient

from agents.graph.state import TurnState, write_key
from agents.legion import relay, relay_turn
from agents.legion.limbs import CONTRACT_VERSION
from agents.runtime import model as m

pytestmark = pytest.mark.django_db

# ---- the fake limb ------------------------------------------------------------------------------

TOOLS = [
    {
        "name": "car_status",
        "tool_class": "vehicle",
        "description": "Read the connected car's live status.",
        "parameters": {"type": "object", "properties": {}},
        "writes": False,
        "read_through": False,
        "actuates": False,
    },
    {
        "name": "set_timer",
        "tool_class": "device",
        "description": "Start a countdown on the device.",
        "parameters": {
            "type": "object",
            "properties": {"seconds": {"type": "integer"}, "label": {"type": "string"}},
        },
        "writes": True,
        "read_through": False,
        "actuates": False,
        "confirm": "limb",
        "deadline_ms": 2000,
    },
    {
        "name": "navigate",
        "tool_class": "place",
        "description": "Start navigation to a place.",
        "parameters": {"type": "object", "properties": {"to": {"type": "string"}}},
        "writes": False,
        "read_through": False,
        "actuates": True,
        "needs": ["screen"],
        "confirm": "limb",
        "deadline_ms": 60_000,
    },
    {
        "name": "garage_door",
        "tool_class": "device",
        "description": "Open or close the garage door.",
        "parameters": {"type": "object", "properties": {"open": {"type": "boolean"}}},
        "writes": True,
        "read_through": False,
        "actuates": True,
        "confirm": "engine",
    },
    {
        "name": "browser",
        "tool_class": "web",
        "description": "Read or open a web page on the device.",
        "parameters": {
            "type": "object",
            "properties": {"action": {"type": "string", "enum": ["read", "open"]}},
        },
        "writes": False,
        "read_through": False,
        "actuates": False,
        "read_through_when": {"action": ["read"]},
    },
    {
        "name": "look_up",
        "tool_class": "web",
        "description": "Look something up on the device.",
        "parameters": {
            "type": "object",
            "properties": {"domain": {"type": "string", "enum": ["places", "ask_mail"]}},
        },
        "writes": False,
        "read_through": False,
        "actuates": False,
        "mail_when": {"domain": ["ask_mail"]},
    },
    {
        "name": "ask_mail",
        "tool_class": "mail",
        "description": "Ask about mail.",
        "parameters": {"type": "object", "properties": {}},
        "writes": False,
        "read_through": True,
        "actuates": False,
    },
    {
        "name": "control_music",
        "tool_class": "device",
        "description": "Play, pause or skip music.",
        "parameters": {"type": "object", "properties": {"action": {"type": "string"}}},
        "writes": False,
        "read_through": False,
        "actuates": True,
        "confirm": "limb",
    },
    {
        "name": "control_volume",
        "tool_class": "device",
        "description": "Set the volume.",
        "parameters": {"type": "object", "properties": {"level": {"type": "integer"}}},
        "writes": False,
        "read_through": False,
        "actuates": True,
        "confirm": "limb",
    },
    {
        "name": "save_parking_spot",
        "tool_class": "place",
        "description": "Save where the car is parked.",
        "parameters": {"type": "object", "properties": {"note": {"type": "string"}}},
        "writes": True,
        "read_through": False,
        "actuates": False,
    },
    {
        "name": "switch_vehicle",
        "tool_class": "vehicle",
        "description": "Switch the active car.",
        "parameters": {"type": "object", "properties": {"name": {"type": "string"}}},
        "writes": True,
        "read_through": False,
        "actuates": False,
        "confirm": "limb",
    },
]


def manifest(tools=None) -> dict:
    return {
        "contract_version": CONTRACT_VERSION,
        "kind": "phone",
        "app_version": "2026-01-01-test000",
        "tools": tools if tools is not None else TOOLS,
        "streams": [],
    }


def device_client(user) -> APIClient:
    from household.models import DeviceToken

    _token, raw = DeviceToken.issue(user, "Second test device")
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    return client


def calls(*pairs) -> list:
    """One model round calling several tools, in order."""
    out = []
    for name, args in pairs:
        out += [m.PartEvent({"functionCall": {"name": name, "args": args}})]
        out += [m.ToolCallEvent("", name, args)]
    return out + [m.Usage(100, 0, 5, 105), m.Finish("STOP")]


def events_of(response) -> list[tuple[str, dict]]:
    assert response.status_code == 200, (response.status_code, getattr(response, "data", None))
    body = b"".join(response.streaming_content).decode()
    out = []
    for block in body.strip().split("\n\n"):
        lines = dict(line.split(": ", 1) for line in block.splitlines())
        out.append((lines["event"], json.loads(lines["data"])))
    return out


def kinds(events) -> list[str]:
    return [k for k, _ in events]


def of(events, kind) -> list[dict]:
    return [d for k, d in events if k == kind]


# ---- dark ---------------------------------------------------------------------------------------


# ---- the relay, end to end ----------------------------------------------------------------------


def test_a_relayed_write_is_not_sent_twice_in_one_turn():
    from agents.runtime.spec import AgentSpec

    spec = AgentSpec("t", 1, "x", "p", ("manage_checklist",))
    state = TurnState("t", "c", 1, "h", "m", "phone", "x")
    add = relay.LimbTool("manage_checklist", writes=True, confirm="limb", tool_class="device")
    item = {"list": "Groceries", "item": "Tums"}
    assert relay.decide(state, spec, add, item).go
    # Asked in this stream, no result yet: not sent again, and the words claim no outcome.
    asked = frozenset({write_key("manage_checklist", item)})
    pending = relay.decide(state, spec, add, {"list": "Groceries", "item": "  Tums "}, asked)
    assert pending.verdict.words.startswith("Not sent again") and not pending.go
    # The phone's ok result, as the loop notes it, bars the same call; other arguments go.
    req = {"call_id": "c1", "name": "manage_checklist", "writes": True}
    done = relay_turn.outcome_of(req, {"outcome": "ok"})
    assert done.ok and done.writes
    state.note_write("manage_checklist", item)
    assert relay.decide(state, spec, add, item).verdict.words.startswith("Not done again")
    assert relay.decide(state, spec, add, {"list": "Groceries", "item": "Eggs"}).go


def test_k1_strict_and_permissive_differ_only_on_the_named_tool(monkeypatch):
    from agents.graph.state import TurnState
    from agents.runtime.spec import AgentSpec

    spec = AgentSpec("t", 1, "x", "p", ())
    state = TurnState("t", "c", 1, "h", "m", "phone", "x", taint=["web_search"])
    timer = relay.LimbTool("set_timer", writes=True, confirm="limb", tool_class="device")
    assert relay.decide(state, spec, timer, {}).verdict.guard == "tainted"
    monkeypatch.setattr(relay, "AFTER_OUTSIDE_TEXT", frozenset({"set_timer"}))
    # Tainted (say, carried from the last turn) but no outside text in this state: relayed.
    assert relay.decide(state, spec, timer, {}).go
    state.outside.append("web_search")
    assert relay.decide(state, spec, timer, {}).after_turn
    music = relay.LimbTool("control_music", actuates=True, confirm="limb", tool_class="device")
    assert relay.decide(state, spec, music, {}).verdict.guard == "tainted"


# ---- composition with the streamed door and the late-answer path --------------------------------


# ---- nothing changes where no limb is -----------------------------------------------------------


def test_the_late_runner_and_a_browser_have_no_limb_and_ask_nothing_for_one(household_user):
    from django.db import connection
    from django.test.utils import CaptureQueriesContext

    from agents.evals.runner import member_request
    from agents.legion.gateway import LegionGateway

    gateway = LegionGateway(member_request(household_user))
    with CaptureQueriesContext(connection) as queries:
        assert gateway.limb_tools() == {}
    assert not any("agents_limb" in q["sql"] for q in queries.captured_queries)


# ---- review fixes: a spent yes, the request flag across hops, the resume claim ------------------


def test_a_continuation_arms_the_request_flag_from_the_turns_taint(household_user):
    """A procedure's steps check the request's own flag, not the turn's state: a relay's
    continuation is a new request, so the gateway arms it before any engine tool runs."""
    from agents.evals.runner import member_request
    from agents.graph.state import TurnState
    from agents.legion import specs
    from agents.legion.gateway import LegionGateway
    from agents.runtime.tools import ToolCall
    from assistant import read_through

    request = member_request(household_user)
    state = TurnState("t", "c", 1, "h", "m", "phone", "x", taint=["browser"])
    assert not read_through.read_third_party(request)
    LegionGateway(request).call(state, specs.spec("generalist"), ToolCall("", "read_list", {}), 6)
    assert read_through.read_third_party(request)
