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

from agents.legion import turn as turn_module
from agents.voice import stage
from llm import client as llm_client

pytestmark = pytest.mark.django_db

PIPELINE_LOG = "agents.voice.pipeline"


def _line(caplog) -> dict[str, str]:
    """The last `agents_voice_turn` line's `key=value` pairs."""
    lines = [r.getMessage() for r in caplog.records if "agents_voice_turn" in r.getMessage()]
    assert lines, "no agents_voice_turn line was logged"
    return dict(re.findall(r"(?<![\w])(\w+)=(\S+)", lines[-1]))


def test_a_streamed_session_is_one_figure_in_both_places():
    timings = {"stt_prompt_tokens": 40, "stt_output_tokens": 6, "stt_stream_prompt_tokens": 100}
    prompt, out, cost = stage.stt_usage(timings)
    assert (prompt, out) == (140, 6)
    expected = 40 * stage.PRICE_TEXT_IN + 6 * stage.PRICE_TEXT_OUT + 100 * stage.PRICE_LIVE_STT_IN
    assert cost == int(expected) + 1
    assert stage.stt_usage({}) == (0, 0, 0)


def test_the_path_is_sorted_and_keeps_only_the_wire_ms_marks():
    own = [("pipeline", 5), ("done", 40)]
    wire = {"heard_ms": 20, "x": "no", "stt_fallback": True}
    assert stage.path(own, wire, [("node.agent", 30)], ("end", 50)) == (
        "pipeline:5|heard:20|node.agent:30|done:40|end:50"
    )


def _db_down(*args, **kwargs):
    from django.db import DatabaseError

    raise DatabaseError("down")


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


