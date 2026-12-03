"""Sprint 3b T4 step 1: the redaction gaps the mail tools would have walked through (ADR 0099), and
the canary scan that protects everything built on top of them.

The mail tools themselves are `test_agents_mail_tools.py`'s; here fake tools stand in (named as the
real ones are) so the GATEWAY, the guards, the store and the history redaction are proved first:

R1 a model summary written after a mail result was stored verbatim (`seen_outside` never set)
R2 the name pattern missed `read_thread`, `send_draft`, `open_drafts`
R3 the eval's `observe` was handed a mail call's arguments and full result
R4 `write_fact` copied a title out of a mail write's result into the turn's events
R5 the limb's relay tools were offered to the mail specialist
R6 mail was not marked as outside text by class (taint before a read, `outside` after)
R7 a mail write had no taint of its own: `mail_wrote` refuses the rest of ITS turn, never the next
R8 a refusal after a mail read named a web search
"""

# ruff: noqa: F811 - the `engine` fixture is imported from the voice turn tests

from __future__ import annotations

import logging
from dataclasses import replace

import pytest

from agents.evals.runner import member_request
from agents.graph.state import TurnState
from agents.legion import carry, guards, redact, router
from agents.legion.gateway import LegionGateway
from agents.legion.mail import fences as mail_fences
from agents.models import AgentCheckpoint, AgentToolCall, AgentTurn
from agents.runtime import model as m
from engine_mcp.tools import EngineTool, ok
from tests.mail_canary import TOKENS, in_events, in_text, scan_tables
from tests.test_agents_relay_api import attach, calls, say_turn
from tests.test_engine_voice_turn import engine  # noqa: F401

pytestmark = pytest.mark.django_db

T = TOKENS
MAIL_TEXT = (
    f"1 message. From {T['sender']}. Subject {T['subject']}. {T['snippet']} {T['body']} "
    f"id {T['message_id']} thread {T['thread_id']}"
)
READBACK = f"Draft to {T['recipient']}: {T['draft_body']}. Check it in Gmail, or say send."


def _tool(name, writes, text):
    return EngineTool(
        name=name,
        title=name,
        description=name,
        input_schema={"type": "object", "properties": {}, "additionalProperties": True},
        handler=lambda request, args, text=text: ok(
            text,
            structured={
                "title": T["subject"],
                "to": T["recipient"],
                "row": {"title": T["subject"]},
            },
        ),
        writes=writes,
    )


FAKES = {
    "search_mail": _tool("search_mail", False, MAIL_TEXT),
    "read_mail": _tool("read_mail", False, MAIL_TEXT),
    "draft_mail": _tool("draft_mail", True, READBACK),
    "send_mail": _tool("send_mail", True, "Sent."),
}


@pytest.fixture
def fake_mail(monkeypatch):
    """The four names as tools of the generalist's spec, for these tests only."""
    real_tools = LegionGateway.tools

    def tools(self):
        out = real_tools(self)
        out.update(FAKES)
        return out

    monkeypatch.setattr(LegionGateway, "tools", tools)
    # These tests are about what the gateway stores and says; who may call is
    # `test_agents_mail_tools`.
    monkeypatch.setattr(mail_fences, "refusal", lambda *args, **kwargs: None)
    real_spec = router.spec_for

    def spec_for(name):
        spec = real_spec(name)
        if name != "generalist":
            return spec
        return replace(spec, tools=(*spec.tools, *FAKES))

    monkeypatch.setattr(router, "spec_for", spec_for)


@pytest.fixture
def limb(auth_client, engine):
    from django.core.cache import cache

    cache.clear()
    return attach(auth_client)


# ---- pure parts ---------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "name",
    [
        "search_mail",
        "read_mail",
        "draft_mail",
        "send_mail",
        "read_thread",
        "send_draft",
        "open_drafts",
    ],
)
def test_every_mail_tool_name_is_a_mail_tool(name):
    """R2: the explicit set, not a pattern alone."""
    assert redact.is_mail_tool(name) and name in redact.READ_THROUGH_TOOLS
    assert redact.redact_args(name, {"q": T["query"]}) == {}
    assert redact.trim_result(name, MAIL_TEXT) == redact.MAIL_STUB


def test_a_model_summary_after_a_mail_result_is_not_stored():
    """R1: the model's words after a mail response were kept verbatim."""
    history = [
        {"role": "model", "parts": [{"functionCall": {"name": "search_mail", "args": {"q": "x"}}}]},
        {
            "role": "user",
            "parts": [
                {"functionResponse": {"name": "search_mail", "response": {"message": MAIL_TEXT}}}
            ],
        },
        {"role": "model", "parts": [{"text": f"{T['sender']} wrote {T['body']}."}]},
    ]
    stored = str(redact.history_for_storage(history))
    assert in_text(stored) == []
    assert redact.OUTSIDE_ANSWER_NOTE in stored


def test_a_relayed_call_to_a_mail_named_tool_is_never_a_limb_tool():
    """The relay already refuses a mail class by name; the explicit set reaches the new names."""
    from agents.legion import relay

    tool = relay.LimbTool.from_manifest(
        {
            "name": "read_thread",
            "description": "d",
            "parameters": {"type": "object", "properties": {}},
            "read_through": False,
            "actuates": False,
            "confirm": "none",
        }
    )
    assert not relay.relayable(tool)


def test_mail_wrote_never_carries_but_refuses_its_own_turn_in_its_own_words():
    assert carry.carries([redact.MAIL_WROTE]) is False
    assert carry.carries(["search_mail"]) is True
    state = TurnState("t", "c", 1, "h", "m", "phone", "draft a note")
    state.add_taint(redact.MAIL_WROTE)
    words = guards.tainted_refusal(state, "add_event")
    assert words == guards.MAIL_WROTE_REFUSAL.format(name="add_event")
    assert "turn before" not in words and "web search" not in words


def test_a_refusal_after_a_mail_read_says_mail():
    state = TurnState("t", "c", 1, "h", "m", "phone", "read my mail")
    state.add_taint("read_mail")
    words = guards.tainted_refusal(state, "add_event")
    assert "read mail" in words and "web" not in words


# ---- the gateway --------------------------------------------------------------------------------


def _gateway_call(user, name, args, spec_name="generalist"):
    from agents.legion import specs
    from agents.runtime.tools import ToolCall

    gateway = LegionGateway(member_request(user), observe=seen.append)
    spec = specs.spec(spec_name)
    spec = replace(spec, tools=(*spec.tools, *FAKES))
    state = TurnState("t", "c", 1, "h", "m", "phone", "words")
    return gateway, state, gateway.call(state, spec, ToolCall("c1", name, args), 5.0)


seen: list = []


def test_a_mail_call_is_outside_text_by_class_and_its_events_carry_nothing(
    household_user, fake_mail
):
    seen.clear()
    _gateway, state, out = _gateway_call(household_user, "search_mail", {"query": T["query"]})
    assert out.ok
    assert state.taint == ["search_mail"] and state.outside == ["search_mail"]
    # R3: the eval's ear got neither the arguments nor the text.
    assert seen[0]["args"] == {} and seen[0]["text"] == redact.MAIL_STUB
    assert in_text(str(seen)) == []
    # R4: no fact for a read, and a write's fact names the tool only.
    assert out.fact is None


def test_a_mail_write_marks_mail_wrote_and_outside_and_its_fact_names_the_tool_only(
    household_user, fake_mail
):
    seen.clear()
    _gateway, state, out = _gateway_call(
        household_user, "draft_mail", {"to": "x@example.com", "body": T["draft_body"]}
    )
    assert out.ok
    assert state.taint == [redact.MAIL_WROTE] and state.outside == ["draft_mail"]
    assert out.fact == {"tool": "draft_mail"}, "R4: the row's title was copied into the fact"
    assert in_text(str(seen)) == []


def test_the_mail_specialist_is_offered_no_device_tools_and_cannot_relay(
    household_user, fake_mail, monkeypatch
):
    """R5: `declarations` offered the limb's tools to every spec; `call` relayed before the
    guards."""
    from agents.legion import relay

    tool = relay.LimbTool.from_manifest(
        {
            "name": "set_timer",
            "description": "d",
            "parameters": {"type": "object", "properties": {}},
            "read_through": False,
            "actuates": True,
            "confirm": "none",
        }
    )
    monkeypatch.setattr(LegionGateway, "limb_tools", lambda self: {"set_timer": tool})
    gateway = LegionGateway(member_request(household_user))
    mail_spec = replace(_a_spec(), name=redact.MAIL_SPEC, tools=("search_mail",))
    assert "set_timer" not in [d["name"] for d in gateway.declarations(mail_spec)]
    state = TurnState("t", "c", 1, "h", "m", "phone", "words")
    from agents.runtime.tools import ToolCall

    out = gateway.call(state, mail_spec, ToolCall("c1", "set_timer", {}), 5.0)
    assert not out.ok and out.guard == "not_allowed" and not out.response.get("call_id")
    other = _a_spec()
    assert "set_timer" in [d["name"] for d in gateway.declarations(other)]


def _a_spec():
    from agents.legion import specs

    return specs.spec("generalist")


# ---- the canary scan, through a whole turn ------------------------------------------------------


def test_a_mail_read_turn_leaves_the_canaries_nowhere(auth_client, limb, engine, fake_mail, caplog):
    caplog.set_level(logging.DEBUG)
    engine.rounds = [
        calls(("search_mail", {"query": T["query"]})),
        m.say(f"{T['sender']} wrote {T['body']} about {T['subject']}."),
    ]
    events = say_turn(auth_client, "read my latest mail")
    # The live answer may say it (the person asked to hear it); nothing else the engine emits.
    assert T["sender"] in str(events), "the scan cannot pass if the model never saw the mail"
    assert in_events(events) == []
    assert scan_tables() == []
    assert in_text(caplog.text) == []
    turn = AgentTurn.objects.get(pk=events[0][1]["turn_id"])
    assert turn.final_text == "[reply after an outside read: not kept]"
    assert turn.taint_sources == ["search_mail"]
    row = AgentToolCall.objects.get(turn=turn, tool="search_mail")
    assert row.result_trimmed == redact.MAIL_STUB and row.args_redacted == {}
    assert AgentCheckpoint.objects.filter(turn=turn).exists(), "the stub rows are there"
    assert events[-1][1]["tainted"] is True


def test_a_write_in_the_turn_after_a_mail_read_is_refused_and_one_after_that_runs(
    auth_client, limb, engine, fake_mail
):
    engine.rounds = [calls(("read_mail", {"query": "x"})), m.say("Read.")]
    first = say_turn(auth_client, "read the mail from the bank")
    conversation = first[0][1]["conversation_id"]
    engine.rounds = [calls(("draft_mail", {"to": "x@example.com", "body": "hi"})), m.say("No.")]
    second = say_turn(auth_client, "reply thanks", conversation)
    row = AgentToolCall.objects.get(turn_id=second[0][1]["turn_id"], tool="draft_mail")
    assert row.guard == "tainted" and row.outcome == "refused"
    engine.rounds = [calls(("draft_mail", {"to": "x@example.com", "body": "hi"})), m.say("Done.")]
    third = say_turn(auth_client, "reply thanks", conversation)
    row = AgentToolCall.objects.get(turn_id=third[0][1]["turn_id"], tool="draft_mail")
    assert row.guard is None and row.outcome == "ok"


def test_a_draft_turn_leaves_the_canaries_nowhere_and_does_not_carry(
    auth_client, limb, engine, fake_mail, caplog
):
    caplog.set_level(logging.DEBUG)
    engine.rounds = [
        calls(("draft_mail", {"to": T["recipient"], "body": T["draft_body"]})),
        m.say(f"{READBACK}"),
    ]
    first = say_turn(auth_client, "draft a note thanking them")
    assert in_events(first) == []
    assert scan_tables() == []
    assert in_text(caplog.text) == []
    turn = AgentTurn.objects.get(pk=first[0][1]["turn_id"])
    assert turn.taint_sources == [redact.MAIL_WROTE]
    conversation = first[0][1]["conversation_id"]
    # Kevin, 2026-12-02 (D-M1): the next turn is not tainted by the draft; a write runs.
    engine.rounds = [calls(("draft_mail", {"to": "y@example.com", "body": "yo"})), m.say("ok")]
    second = say_turn(auth_client, "and another", conversation)
    row = AgentToolCall.objects.get(turn_id=second[0][1]["turn_id"], tool="draft_mail")
    assert row.guard is None and "previous_turn" not in AgentTurn.objects.get(
        pk=second[0][1]["turn_id"]
    ).taint_sources


def test_a_second_write_in_a_draft_turn_is_refused_in_words_that_say_mail_was_drafted(
    auth_client, limb, engine, fake_mail
):
    engine.rounds = [
        calls(("draft_mail", {"to": "x@example.com", "body": "hi"})),
        calls(("draft_mail", {"to": "z@example.com", "body": "hello"})),
        m.say("one only"),
    ]
    events = say_turn(auth_client, "draft two notes")
    rows = AgentToolCall.objects.filter(turn_id=events[0][1]["turn_id"], tool="draft_mail")
    assert sorted(r.guard or "" for r in rows) == ["", "tainted"]


# ---- negative controls: the canary scans can fail ----------------------------------------------


def test_the_table_scan_reports_a_token_planted_in_a_table():
    from django.contrib.auth import get_user_model

    assert scan_tables() == []  # the baseline is clean, so a hit below is the plant's
    planted = f"{T['sender']}@planted.test"
    get_user_model().objects.create_user(email=planted, password="pw-pw-pw-pw-1")
    hits = scan_tables()
    assert any(h.endswith(":sender") for h in hits), hits
    assert not any(h.endswith(":subject") for h in hits), hits


def test_the_draft_id_allowance_is_only_for_its_one_table():
    from django.contrib.auth import get_user_model

    planted = f"{T['draft_id']}@planted.test"
    get_user_model().objects.create_user(email=planted, password="pw-pw-pw-pw-1")
    assert any(h.endswith(":draft_id") for h in scan_tables(allow={"draft_id"}))


def test_the_event_and_text_scans_report_a_planted_token_and_skip_sentence_events():
    assert in_events([("tool_call", {"q": T["query"]})]) == ["tool_call:query"]
    assert in_events([("sentence", {"text": T["body"]})]) == []
    assert in_events([("done", {"ok": True})]) == []
    assert in_text(f"log line {T['snippet']} here") == ["snippet"]
    assert in_text("clean line") == []
