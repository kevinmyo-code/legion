"""3b T6: what a spoken turn cost is the same number in the trace, the member's `llm_usage` rows
and the `agents_voice_turn` log line, and the price copies in code are the repo's price file.

Google is never called (the fakes of `test_engine_voice_turn.py`); every word is invented."""

# ruff: noqa: F811 - the `engine` fixture is imported from the voice tests

from __future__ import annotations

import io
import json
import re
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path

import pytest
from django.core.management import call_command
from django.core.management.base import CommandError
from django.db.models import Sum
from django.utils import timezone

from agents.legion import turn as turn_module
from agents.models import AgentModelCall, AgentTurn
from agents.runtime import model as m
from agents.voice import stage
from agents.voice.speech import Heard
from llm import client as llm_client
from llm.models import LlmUsage
from tests.test_agents_relay_api import (  # noqa: F401
    attach,
    events_of,
    of,
    post_result,
)
from tests.test_engine_voice_turn import _post, _wav, engine  # noqa: F401

pytestmark = pytest.mark.django_db

PIPELINE_LOG = "agents.voice.pipeline"


def _line(caplog) -> dict[str, str]:
    """The last `agents_voice_turn` line's `key=value` pairs."""
    lines = [r.getMessage() for r in caplog.records if "agents_voice_turn" in r.getMessage()]
    assert lines, "no agents_voice_turn line was logged"
    return dict(re.findall(r"(?<![\w])(\w+)=(\S+)", lines[-1]))


def _spoken_turn(client, engine, **fields):
    return events_of(_post(client, audio=_wav(1.0), **fields))


def test_the_stt_row_in_the_trace_is_the_llm_usage_row(auth_client, engine):
    _spoken_turn(auth_client, engine)
    turn = AgentTurn.objects.get()
    stt = AgentModelCall.objects.get(turn=turn, node="stt")
    usage = LlmUsage.objects.get(feature="agent_turn", model="stt")
    assert stt.cost_micro_usd == usage.cost_estimate_micro_usd > 0
    assert (stt.prompt_tokens, stt.output_tokens) == (usage.prompt_tokens, usage.output_tokens)
    assert (stt.prompt_tokens, stt.output_tokens) == (40, 6)
    assert stt.round == -1 and stt.total_ms == 7


def test_a_streamed_session_is_one_figure_in_both_places():
    timings = {"stt_prompt_tokens": 40, "stt_output_tokens": 6, "stt_stream_prompt_tokens": 100}
    prompt, out, cost = stage.stt_usage(timings)
    assert (prompt, out) == (140, 6)
    expected = 40 * stage.PRICE_TEXT_IN + 6 * stage.PRICE_TEXT_OUT + 100 * stage.PRICE_LIVE_STT_IN
    assert cost == int(expected) + 1
    assert stage.stt_usage({}) == (0, 0, 0)


def test_the_log_line_agrees_with_the_trace(auth_client, engine, caplog):
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    engine.rounds = [m.say("It is noon.", 200, 12)]
    _spoken_turn(auth_client, engine)
    turn = AgentTurn.objects.get()
    rows = AgentModelCall.objects.filter(turn=turn)
    agent = rows.filter(node="agent")
    line = _line(caplog)
    assert line["turn"] == str(turn.pk)
    assert int(line["cost_micro_usd"]) == rows.aggregate(s=Sum("cost_micro_usd"))["s"]
    # The turn's own figure stays the model rounds only: the stt row is the difference.
    stt = rows.get(node="stt")
    assert turn.cost_micro_usd == agent.aggregate(s=Sum("cost_micro_usd"))["s"]
    assert int(line["cost_micro_usd"]) == turn.cost_micro_usd + stt.cost_micro_usd
    assert int(line["rounds"]) == agent.count() >= 1
    assert int(line["prompt_tokens"]) == agent.aggregate(s=Sum("prompt_tokens"))["s"]
    assert int(line["output_tokens"]) == agent.aggregate(s=Sum("output_tokens"))["s"]
    assert int(line["model_ms"]) == (agent.aggregate(s=Sum("total_ms"))["s"] or 0)
    assert line["spoken"] == "true"


def test_the_log_line_splits_the_brain_step(auth_client, engine, caplog):
    """Names and numbers only: the router's time, the speech path, and one entry per model round
    and per tool call. Two rounds: a tool call, then the answer."""
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    engine.rounds = [m.call("read_calendar", {}), m.say("Nothing on today.", 300, 8)]
    _spoken_turn(auth_client, engine)
    turn = AgentTurn.objects.get()
    line = _line(caplog)
    assert int(line["router_ms"]) >= 0
    assert line["stt_mode"] in ("batch", "live")
    rounds = line["round_detail"].split("|")
    agent = AgentModelCall.objects.filter(turn=turn, node="agent").order_by("round")
    assert len(rounds) == agent.count() == int(line["rounds"])
    assert rounds[0].startswith("0:ft") and "/in100/c0" in rounds[0]
    assert "/in300/c0" in rounds[-1]
    tools = line["tool_detail"].split("|") if line["tool_detail"] else []
    assert len(tools) == int(line["tools"])
    # Nothing said or heard rides the line.
    assert "Nothing on today" not in " ".join(line.values())


def test_the_log_line_carries_one_timeline_through_every_node(auth_client, engine, caplog):
    """`path`: ms from the request's arrival, in order, from the view's own time (`pipeline`)
    through the router, each tool's start and end, each graph node's end and the `done` (Kevin,
    2026-12-04: two gaps of about a second each had no name). Names and numbers only."""
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    engine.rounds = [m.call("read_calendar", {}), m.say("Nothing on today.", 300, 8)]
    _spoken_turn(auth_client, engine)
    path = [step.rsplit(":", 1) for step in _line(caplog)["path"].split("|")]
    names = [name for name, _ in path]
    times = [int(ms) for _, ms in path]
    assert times == sorted(times) and times[0] >= 0
    for name in ("pipeline", "stt_done", "opened", "heard", "router", "working.read_calendar",
                 "tool.read_calendar", "first_sentence", "node.route", "node.agent", "done",
                 "drained", "node.finish", "end"):
        assert name in names, (name, names)
    assert names.index("router") < names.index("working.read_calendar")
    assert names.index("tool.read_calendar") < names.index("node.agent")
    assert names[-1] == "end"
    assert "Nothing on today" not in _line(caplog)["path"]


def test_the_path_is_sorted_and_keeps_only_the_wire_ms_marks():
    own = [("pipeline", 5), ("done", 40)]
    wire = {"heard_ms": 20, "x": "no", "stt_fallback": True}
    assert stage.path(own, wire, [("node.agent", 30)], ("end", 50)) == (
        "pipeline:5|heard:20|node.agent:30|done:40|end:50"
    )


def test_a_turn_with_no_row_logs_no_turn_and_keeps_llm_usage_only(
    auth_client, engine, caplog, monkeypatch
):
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    monkeypatch.setattr(engine.speech, "heard", "")
    _spoken_turn(auth_client, engine)
    assert not AgentTurn.objects.exists() and not AgentModelCall.objects.exists()
    line = _line(caplog)
    assert "turn" not in line and "cost_micro_usd" not in line
    assert line["rounds"] == "-1"


def _db_down(*args, **kwargs):
    from django.db import DatabaseError

    raise DatabaseError("down")


@pytest.mark.parametrize("failing", ["_write_stt", "_fill_rounds"])
def test_a_failure_writing_the_trace_never_breaks_the_turn(
    auth_client, engine, caplog, monkeypatch, failing
):
    """Both seams: `_write_stt` fails before anything is written; `_fill_rounds` fails AFTER the
    stt row was created, so the rollback is what leaves nothing half-written. The turn still ends
    in `done`, the failure is warned about, and the log line is written without the cost tail."""
    caplog.set_level("WARNING")
    monkeypatch.setattr(f"agents.voice.turn_cost.{failing}", _db_down)
    events = _spoken_turn(auth_client, engine)
    assert events[-1][0] == "done"
    assert any(
        r.levelname == "WARNING" and "turn cost not written" in r.getMessage()
        for r in caplog.records
    )
    line = _line(caplog)
    assert "turn" not in line and "cost_micro_usd" not in line
    assert not AgentModelCall.objects.filter(node="stt").exists()
    # The member's own meter is a separate write and still lands.
    assert LlmUsage.objects.filter(model="stt").exists()


def test_a_relay_turn_across_two_streams_sums_both(auth_client, engine, caplog):
    caplog.set_level("WARNING", logger=PIPELINE_LOG)
    attach(auth_client)
    engine.rounds = [m.call("car_status", {})]
    first = _spoken_turn(auth_client, engine, speak="false")
    turn_id = of(first, "turn")[0]["turn_id"]
    first_line = _line(caplog)
    first_cost = int(first_line["cost_micro_usd"])
    engine.rounds = [m.say("The car is fine.", 300, 9)]
    call_id = of(first, "tool_request")[0]["call_id"]
    events_of(post_result(auth_client, turn_id, call_id))
    rows = AgentModelCall.objects.filter(turn_id=turn_id)
    second_line = _line(caplog)
    assert second_line["turn"] == turn_id == first_line["turn"]
    assert int(second_line["cost_micro_usd"]) == rows.aggregate(s=Sum("cost_micro_usd"))["s"]
    assert int(second_line["cost_micro_usd"]) > first_cost
    assert int(second_line["rounds"]) == rows.filter(node="agent").count() == 2
    # The clip was heard once, on the first stream: one stt row, not two.
    assert rows.filter(node="stt").count() == 1


def test_speak_false_makes_no_audio_filler_or_speech_events_and_no_tts_row(auth_client, engine):
    events = _spoken_turn(auth_client, engine, speak="false")
    names = {k for k, _ in events}
    assert not {k for k in names if k in ("audio", "filler") or k.startswith("speech_")}
    assert engine.speech.spoken == []
    assert not LlmUsage.objects.filter(model="tts").exists()
    assert LlmUsage.objects.filter(model="stt").exists()


# ---- price parity -------------------------------------------------------------------------------

PRICES = Path(__file__).resolve().parents[2] / "tools" / "voice_prices.json"


def _price(model: str, kind: str, on: date | None = None) -> Decimal:
    day = (on or date.today()).isoformat()
    for row in json.loads(PRICES.read_text(encoding="utf-8"))["prices"]:
        if row["model"] == model and row["kind"] == kind:
            if (row["from"] or "0000") <= day <= (row["to"] or "9999"):
                return Decimal(row["usd_per_mtok"])
    raise AssertionError(f"no price on file on {day} for {model} {kind}")


def _effective_dates(model: str) -> list[date]:
    """Today, and every date the FILE says this model's price changes on: each row's `from`, and
    the day after each `to`, plus the day before each. Read from the file, never from the code's
    table, so a change the code does not know about still gets a date here."""
    days = {date.today()}
    for row in json.loads(PRICES.read_text(encoding="utf-8"))["prices"]:
        if row["model"] != model:
            continue
        for key, offsets in (("from", (-1, 0)), ("to", (0, 1))):
            if row[key]:
                edge = date.fromisoformat(row[key])
                days.update(edge + timedelta(days=n) for n in offsets)
    return sorted(days)


def test_the_prices_in_code_are_the_price_file():
    """Three code copies (`llm/client.py`, `agents/legion/turn.py`, `agents/voice/stage.py`) of
    `tools/voice_prices.json`. A page change that updates only the file, or one copy, fails here.
    The speech rows are dated and the code's table is dated the same way (`stage.TTS_PRICES`), so
    this holds on each effective date, not only today. (It used to say the test fails when a `from`
    date comes until the code follows; that was the 2027-01-01 date bomb, T6 review finding 1.)"""
    from agents.voice.speech import TTS_MODEL

    text = "gemini-3.5-flash-lite"
    assert Decimal(str(stage.PRICE_TEXT_IN)) == _price(text, "input")
    assert Decimal(str(stage.PRICE_TEXT_CACHED)) == _price(text, "cached_input")
    assert Decimal(str(stage.PRICE_TEXT_OUT)) == _price(text, "output")
    assert Decimal(llm_client.INPUT_MICRO_USD_PER_TOKEN_X100) / 100 == _price(text, "input")
    assert Decimal(llm_client.OUTPUT_MICRO_USD_PER_TOKEN_X100) / 100 == _price(text, "output")
    assert Decimal(turn_module.CACHED_MICRO_USD_PER_TOKEN_X100) / 100 == _price(
        text, "cached_input"
    )
    days = _effective_dates(TTS_MODEL)
    assert len(days) > 1, "the file has no dated speech row, so there is no edge to check"
    for day in days:
        tts_in, tts_out = stage.tts_prices(day)
        assert Decimal(str(tts_in)) == _price(TTS_MODEL, "input", day), day
        assert Decimal(str(tts_out)) == _price(TTS_MODEL, "output_audio", day), day


def test_speech_is_metered_at_the_price_of_its_day():
    """The price is chosen per call, not frozen at import: the same speech costs twice as much on
    either side of the file's change date."""
    timings = {"tts_prompt_tokens": 1_000_000, "tts_output_tokens": 1_000_000}
    before = stage.turn_cost_usd(timings, day=date(2026, 12, 31))
    after = stage.turn_cost_usd(timings, day=date(2027, 1, 1))
    assert (before, after) == (pytest.approx(9.50), pytest.approx(19.00))


# ---- manage.py agent_costs ----------------------------------------------------------------------


def _run(*args) -> str:
    out = io.StringIO()
    call_command("agent_costs", *args, stdout=out)
    return out.getvalue()


def test_agent_costs_prints_each_turn_and_the_footer(auth_client, engine):
    engine.rounds = [m.say("One.", 100, 5)]
    _spoken_turn(auth_client, engine)
    engine.rounds = [m.say("Two.", 400, 5)]
    _spoken_turn(auth_client, engine)
    text = _run("--since", "1h")
    turns = list(AgentTurn.objects.order_by("created_at"))
    for turn in turns:
        assert f"turn={turn.pk}" in text
    totals = [
        AgentModelCall.objects.filter(turn=t).aggregate(s=Sum("cost_micro_usd"))["s"] for t in turns
    ]
    assert f"2 turns: total ${sum(totals) / 1e6:.4f}" in text
    assert f"p50 ${min(totals) / 1e6:.4f}" in text
    # Numbers only: none of his words are printed.
    assert "calendar" not in text


def test_agent_costs_since_filters_and_rejects_nonsense(auth_client, engine):
    _spoken_turn(auth_client, engine)
    AgentTurn.objects.update(created_at=timezone.now() - timedelta(hours=3))
    assert "No engine turns" in _run("--since", "1h")
    assert "1 turns" in _run("--since", "1d")
    with pytest.raises(CommandError):
        _run("--since", "soon")


def test_the_trace_row_uses_the_same_heard_numbers(auth_client, engine, monkeypatch):
    monkeypatch.setattr(
        engine.speech, "transcribe", lambda pcm: Heard("Hello there.", 1000, 55, 12, 3)
    )
    _spoken_turn(auth_client, engine)
    stt = AgentModelCall.objects.get(node="stt")
    assert (stt.prompt_tokens, stt.output_tokens, stt.total_ms) == (12, 3, 55)
