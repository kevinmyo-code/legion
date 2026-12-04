"""Wide router reads (ADR 0097 amended 2026-12-03) through the real door: a code-said answer on a
held turn (`hold.py`) and the turn-cost trace of a turn that asked the model no round.

Google is never called (the fakes of `test_engine_voice_turn.py`); every word is invented.
"""

# ruff: noqa: F811 - fixtures are imported from the voice and hold tests

from __future__ import annotations

import pytest

from agents.legion import hold
from agents.legion.flags import WIDE_READS_ENV
from agents.models import AgentModelCall, AgentToolCall, AgentTurn
from tests.test_agents_relay_api import events_of, of
from tests.test_agents_turn_cost import PIPELINE_LOG, _line, _spoken_turn
from tests.test_agents_voice_e2b import phone, turn  # noqa: F401
from tests.test_engine_voice_turn import engine  # noqa: F401

pytestmark = pytest.mark.django_db

EMPTY_LIST = ["No open reminders.", "Nothing is open on your to-do list."]


@pytest.fixture
def on(monkeypatch):
    monkeypatch.setenv(WIDE_READS_ENV, "on")


def _asked_the_model(engine) -> int:
    return sum(len(model.requests) for model in engine.models)


def test_a_held_code_said_answer_streams_at_once_like_any_read(auth_client, engine, phone, on):
    phone.decision = hold.GO
    engine.rounds = []
    response = turn(auth_client, "what reminders do I have", go=False)
    polls_at_first_sentence = None
    chunks = []
    for chunk in response.streaming_content:
        chunks.append(chunk)
        if b"event: sentence" in chunk and polls_at_first_sentence is None:
            polls_at_first_sentence = phone.polls
    # A read never waits for the go, and neither do the words code makes from it (`hold.py`).
    assert polls_at_first_sentence == 0
    row = AgentTurn.objects.get()
    assert row.status == "done" and row.final_text == " ".join(EMPTY_LIST)
    assert _asked_the_model(engine) == 0


def test_a_held_code_said_answer_the_phone_takes_keeps_nothing(auth_client, engine, phone, on):
    phone.decision = hold.TAKE
    engine.rounds = []
    events_of(turn(auth_client, "what reminders do I have", go=False))
    row = AgentTurn.objects.get()
    assert row.status == "cancelled" and row.final_text == "" and row.history == []
    # A held turn's trace waits for the go (`store.py`): taken, the read leaves no row at all.
    assert not AgentToolCall.objects.filter(turn=row).exists()
    assert _asked_the_model(engine) == 0


def test_a_turn_with_no_model_round_is_traced_with_zero_rounds(auth_client, engine, caplog, on):
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    engine.rounds = []
    engine.speech.heard = "What reminders do I have?"
    events = _spoken_turn(auth_client, engine)
    assert [s["text"] for s in of(events, "sentence")] == EMPTY_LIST
    assert events[-1][0] == "done"
    row = AgentTurn.objects.get()
    assert row.status == "done" and row.cost_micro_usd == 0
    assert not AgentModelCall.objects.filter(turn=row, node="agent").exists()
    line = _line(caplog)
    assert line["turn"] == str(row.pk)
    assert line["rounds"] == "0" and line["spoken"] == "true"
    # The speech-to-text row is the whole cost of the turn.
    stt = AgentModelCall.objects.get(turn=row, node="stt")
    assert int(line["cost_micro_usd"]) == stt.cost_micro_usd
