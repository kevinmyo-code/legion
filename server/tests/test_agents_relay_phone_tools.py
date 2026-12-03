"""Sprint 3b T7 census: the phone-only voice capabilities the engine brain relays to the phone
(calls, voice notes, the garage, a place reminder, books), classified by the engine, and the
`watch` tool, which is the engine's own (`agents/legion/watch_twins.py`).

The rows are the ones the phone's manifest test pins (`contracts/limb/v1/phone_only_tools.json`,
read by both suites). Every device, contact and word is invented. Google is never called.
"""

# ruff: noqa: F811 - the `engine` fixture is imported from the voice turn tests

from __future__ import annotations

import json

import pytest
from django.core.cache import cache

from agents.graph.state import TurnState
from agents.legion import relay
from agents.legion.relay import LimbTool
from agents.legion.specs import spec as load_spec
from agents.legion.twins import TWINS
from agents.runtime import model as m
from agents.runtime.spec import AgentSpec
from tests.test_agents_relay_api import (
    attach,
    events_of,
    of,
    paused,
    post_result,
    say_turn,
)
from tests.test_engine_voice_turn import engine  # noqa: F401

pytestmark = pytest.mark.django_db

CENSUS = json.loads(
    (relay.CLASSES_FILE.parent / "phone_only_tools.json").read_text(encoding="utf-8")
)
ROWS = {row["name"]: row for row in CENSUS["tools"]}

# What each phone tool takes, in the phone's own argument names (its declarations).
PARAMS = {
    "answer_call": {"speaker": {"type": "boolean"}},
    "decline_call": {},
    "place_call": {
        "contact": {"type": "string"},
        "number": {"type": "string"},
        "confirmed": {"type": "boolean"},
    },
    "activate_garage": {"door": {"type": "string"}, "confirmed": {"type": "boolean"}},
    "set_reminder": {"place": {"type": "string"}, "text": {"type": "string"}},
    "start_voice_note": {"kind": {"type": "string"}, "title": {"type": "string"}},
    "stop_voice_note": {},
    "read_voice_note": {"title": {"type": "string"}},
    "list_voice_notes": {"limit": {"type": "integer"}, "kind": {"type": "string"}},
    "books": {
        "action": {"type": "string", "enum": ["status", "open", "continue"]},
        "title": {"type": "string"},
        "listen": {"type": "boolean"},
    },
}


def manifest_row(name: str) -> dict:
    row = dict(ROWS[name])
    return {
        **row,
        "description": f"The phone's {name}.",
        "parameters": {"type": "object", "properties": PARAMS[name]},
        "deadline_ms": 20_000,
    }


def tool(name: str) -> LimbTool:
    return LimbTool.from_manifest(manifest_row(name))


def fresh_state(**extra) -> TurnState:
    return TurnState("t", "c", 1, "h", "m", "phone", "x", **extra)


SPEC = AgentSpec("t", 1, "x", "p", ())


def test_the_census_names_every_tool_once_and_the_params_cover_them():
    assert len(ROWS) == len(CENSUS["tools"]) == len(PARAMS)
    assert set(ROWS) == set(PARAMS)
    assert set(CENSUS["not_relayed"]) == {"look", "watch"}


@pytest.mark.parametrize("name", sorted(ROWS))
def test_the_engine_offers_each_phone_only_tool_untainted(name):
    t = tool(name)
    assert relay.drop_reason(t) is None and relay.relayable(t)
    assert not relay.is_mail_class(t, {})
    # Plain class: none of these reads text other people wrote, so none marks the turn.
    assert t.tool_class in relay.PLAIN_CLASSES and not relay.reads_outside(t, {})
    # And none has the name of an engine tool: the engine's own tool would win and hide it.
    assert name not in TWINS


@pytest.mark.parametrize("name", sorted(ROWS))
def test_a_clean_turn_sends_each_limb_confirmed_call_and_each_read_at_once(name):
    t = tool(name)
    args = {"confirmed": True} if "confirmed" in PARAMS[name] else {}
    decision = relay.decide(fresh_state(), SPEC, t, args)
    assert decision.go, (name, decision.verdict)
    assert t.confirm == ROWS[name]["confirm"]


@pytest.mark.parametrize("name", sorted(n for n, r in ROWS.items() if r["writes"] or r["actuates"]))
def test_a_turn_that_read_outside_text_refuses_each_acting_phone_tool(name):
    """ADR 0090 through the one guard. Includes `answer_call`: the phone lets it run after a read,
    the engine does not until K1 names it (`relay.AFTER_OUTSIDE_TEXT`, empty): a known
    difference."""
    decision = relay.decide(
        fresh_state(taint=["web_search"]), SPEC, tool(name), {"confirmed": True}
    )
    assert not decision.go and decision.verdict.guard == "tainted", name


@pytest.mark.parametrize("name", ["read_voice_note", "list_voice_notes"])
def test_a_voice_note_read_is_not_refused_after_outside_text(name):
    assert relay.decide(fresh_state(taint=["web_search"]), SPEC, tool(name), {}).go


def test_a_confirm_engine_write_would_be_held_so_limb_is_what_keeps_the_two_step_whole():
    """Why `place_call` and `activate_garage` are `confirm: limb`: held on the engine, the preview
    (confirmed=false) and the dial (confirmed=true) are two different argument sets, each a write,
    so he would be asked twice. This pins that the hold is by exact arguments."""
    held = LimbTool.from_manifest({**manifest_row("place_call"), "confirm": "engine"})
    first = relay.decide(fresh_state(), SPEC, held, {"contact": "Sam", "confirmed": False})
    assert not first.go and first.verdict.guard == "needs_confirm"
    second = relay.decide(fresh_state(), SPEC, held, {"contact": "Sam", "confirmed": True})
    assert not second.go and second.verdict.guard == "needs_confirm"


def test_a_look_declared_as_a_plain_tool_is_dropped_so_it_cannot_be_offered_by_mistake():
    look = LimbTool.from_manifest(
        {"name": "look", "tool_class": "device", "description": "Opens the camera."}
    )
    assert relay.drop_reason(look) == "outside_name_plain_class"
    seen = LimbTool.from_manifest({"name": "look", "tool_class": "camera", "writes": False})
    assert relay.relayable(seen) and relay.reads_outside(seen, {})


def test_the_calls_names_do_not_look_like_mail_or_outside_text():
    for name in ("answer_call", "decline_call", "place_call"):
        assert not relay.is_mail_class(LimbTool(name=name, tool_class="device"))
        assert relay.drop_reason(LimbTool(name=name, tool_class="device")) is None


# ---- a relayed call round-trips through the dark agents door -----------------------------------


@pytest.fixture
def limb(auth_client, engine):
    cache.clear()
    return attach(auth_client, [manifest_row(name) for name in ROWS])


def test_a_ringing_call_is_answered_through_the_relay(auth_client, limb, engine):
    _e, turn_id, requests = paused(
        engine, auth_client, m.call("answer_call", {"speaker": True}), text="pick it up"
    )
    req = requests[0]
    assert req["name"] == "answer_call" and req["args"] == {"speaker": True}
    assert req["actuates"] is True and req["writes"] is False and req["read_through"] is False
    assert req["confirm"] == "limb" and req["needs"] == [] and req["tainted"] is False
    engine.rounds = [m.say("You are on the call, on speaker.")]
    rest = events_of(
        post_result(
            auth_client, turn_id, req["call_id"], words="The call is answered and connected."
        )
    )
    assert of(rest, "tool")[0]["name"] == "answer_call" and of(rest, "tool")[0]["ok"]
    assert rest[-1][1]["status"] == "done"


def test_place_call_is_two_relayed_calls_and_neither_is_held_for_a_yes(auth_client, limb, engine):
    first, turn_id, requests = paused(
        engine,
        auth_client,
        m.call("place_call", {"contact": "Sam Test", "confirmed": False}),
        text="call Sam",
    )
    preview = requests[0]
    conversation = first[0][1]["conversation_id"]
    assert preview["confirm"] == "limb" and preview["writes"] is True
    engine.rounds = [m.say("Call Sam Test?")]
    said = events_of(
        post_result(
            auth_client,
            turn_id,
            preview["call_id"],
            outcome="ok",
            words="Before I dial, say Sam Test back and get a yes.",
        )
    )
    assert said[-1][1]["status"] == "done"
    engine.rounds = [m.call("place_call", {"contact": "Sam Test", "confirmed": True})]
    events = say_turn(auth_client, "yes", conversation_id=conversation)
    dial = of(events, "tool_request")
    assert [r["name"] for r in dial] == ["place_call"] and dial[0]["args"]["confirmed"] is True
    assert not any(t.get("guard") == "needs_confirm" for t in of(events, "tool"))


def test_the_garage_and_a_voice_note_start_are_relayed_as_writes(auth_client, limb, engine):
    _e, _t, requests = paused(
        engine, auth_client, m.call("activate_garage", {"confirmed": True}), text="hit the door"
    )
    assert requests[0]["writes"] is True and requests[0]["confirm"] == "limb"
    cache.clear()
    _e, _t, requests = paused(
        engine, auth_client, m.call("start_voice_note", {"kind": "meeting"}), text="record this"
    )
    assert requests[0]["name"] == "start_voice_note" and requests[0]["writes"] is True


def test_a_voice_note_read_and_a_book_are_offered_and_relayed(auth_client, limb, engine):
    paused(engine, auth_client, m.say("Hello."))
    offered = {d["name"] for d in engine.models[-1].requests[0].declarations}
    assert set(ROWS) <= offered
    cache.clear()
    _e, _t, requests = paused(
        engine, auth_client, m.call("read_voice_note", {"title": "standup"}), text="read my note"
    )
    assert requests[0]["writes"] is False and requests[0]["actuates"] is False
    cache.clear()
    _e, _t, requests = paused(
        engine, auth_client, m.call("books", {"action": "continue"}), text="keep reading"
    )
    assert requests[0]["actuates"] is True and requests[0]["read_through"] is False


# ---- watch: the engine's own tools -------------------------------------------------------------


def test_watch_is_four_engine_tools_in_the_generalist_and_never_a_relay_row():
    assert set(CENSUS["engine_tools"]) <= set(TWINS)
    generalist = load_spec("generalist")
    assert set(CENSUS["engine_tools"]) <= set(generalist.tools)
    assert "watch" not in ROWS
    reads = {n for n in CENSUS["engine_tools"] if not TWINS[n].writes}
    assert reads == {"list_watches"}
