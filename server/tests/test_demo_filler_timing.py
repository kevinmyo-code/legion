# ruff: noqa: F811 - fixtures imported from the cascade tests
"""Filler timing on the /try demo doors (ticket #524), tuned from stage timings.

Numbers and where they come from (measured = earlier tickets' own measurements on the engine,
quoted in `cascade.py` / `wait_lines.py`, not re-taken here; reasoned = chosen here):
- measured: a quick lookup's answer round takes 0.9 to 1.1 s; a first audio takes about 0.8 s after
  its sentence (`wait_lines.FIRST_AUDIO_MS`, the phone's measure); web_search 1.4 to 2.3 s.
- reasoned: dead air starts to feel dead at about 1.2 s (the ticket's number), and a line may never
  be the thing that leaves more than about 1.5 s (`DEMO_NEXT_GAP_MS`).

The model is `FakeModel` with paced delays; Google is never called. Everything is invented.
"""

from __future__ import annotations

import json
import time

import pytest

from agents.runtime import model as m
from agents.runtime.model import FakeModel, call, say
from agents.voice import wait_lines
from assistant import filler_timing
from tests.test_assistant_cascade import (  # noqa: F401 - fixtures
    PCM,
    _clean,
    _events,
    _of,
    _post,
    engine,
    member,
    visitor,
    visitor_user,
)
from tests.test_demo_voice_first import _warm
from tests.test_filler_every_turn import SlowModel, _fillers, _waits

pytestmark = pytest.mark.django_db


@pytest.fixture(autouse=True)
def _fake_clips(monkeypatch):
    # `FakeSpeech` returns a 20 ms clip, under the 200 ms floor no real line has; the gaps under
    # test stay the real ones.
    monkeypatch.setattr(wait_lines, "MIN_CLIP_MS", 0)


def _first_wait_s(client, engine, model, heard="Calendar today?") -> float | None:
    """Seconds from the post to the first holding line, read off the stream as it arrives."""
    engine.speech.heard = heard
    engine.model = model
    started = time.monotonic()
    response = _post(client, audio=PCM)
    assert response.status_code == 200
    raw = ""
    at = None
    for chunk in response.streaming_content:
        raw += chunk.decode()
        while "\n\n" in raw:
            block, raw = raw.split("\n\n", 1)
            kind, _, data = block.partition("\n")
            said = json.loads(data.removeprefix("data: ")).get("text") if "filler" in kind else ""
            if at is None and said in wait_lines.LINES:
                at = time.monotonic() - started
    # The whole stream is read, so the turn ends cleanly and nothing outlives the test.
    return at


def _ask(client, engine, model, heard="Calendar today?"):
    engine.speech.heard = heard
    engine.model = model
    return _events(_post(client, audio=PCM))


# ---- the pure rule ----------------------------------------------------------------------------


def test_a_fast_first_round_predicts_an_answer_before_the_gap_goes_dead():
    # Tool back at 0.4 s, first round took 0.3 s: audio expected at 0.4 + 0.3 + 0.8 = 1.5 s, which
    # is inside a 1.2 s budget from a sound that ended at 0.5 s (deadline 1.7 s): no task line.
    assert filler_timing.lookup_line_due(last_end=0.5, tool_end=0.4, first_round_ms=300) is None


def test_a_slow_first_round_gets_its_line_when_the_silence_reaches_the_budget():
    # Audio expected at 1.0 + 2.0 + 0.8 = 3.8 s; the budget runs out at 0.5 + 1.2 = 1.7 s.
    due = filler_timing.lookup_line_due(last_end=0.5, tool_end=1.0, first_round_ms=2000)
    assert due == pytest.approx(1.7)


def test_a_line_is_never_due_before_its_tool_has_returned():
    due = filler_timing.lookup_line_due(last_end=0.0, tool_end=3.0, first_round_ms=2500)
    assert due == pytest.approx(3.0)


def test_an_unmeasured_first_round_is_treated_as_slow():
    due = filler_timing.lookup_line_due(last_end=0.0, tool_end=0.2, first_round_ms=None)
    assert due == pytest.approx(1.2)


def test_the_demo_gaps_stay_inside_the_budget_and_never_pass_the_phones():
    assert filler_timing.DEMO_FIRST_GAP_MS <= filler_timing.SILENCE_BUDGET_S * 1000
    assert filler_timing.DEMO_FIRST_GAP_MS < wait_lines.FIRST_GAP_MS
    assert filler_timing.DEMO_NEXT_GAP_MS <= 1_500 < wait_lines.NEXT_GAP_MS


def test_turn_fillers_default_to_the_phones_gaps_and_take_their_own():
    phone = wait_lines.TurnFillers(last_end=10.0)
    assert phone.due_at() == pytest.approx(10.0 + wait_lines.FIRST_GAP_MS / 1000)
    demo = wait_lines.TurnFillers(last_end=10.0, first_gap_ms=1200, next_gap_ms=1500)
    assert demo.due_at() == pytest.approx(11.2)
    demo.note("Still on it.", 1000, 11.2, wait=True)
    assert demo.due_at() == pytest.approx(11.2 + 1.0 + 1.5)


# ---- the doors ---------------------------------------------------------------------------------


def test_a_demo_turns_first_holding_line_comes_before_the_phones_gap(
    visitor, visitor_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, visitor_user)
    at = _first_wait_s(visitor, engine, SlowModel([say("It is clear.")], [1.9]))
    # Phone rule: no earlier than 1.5 s. The demo's: 1.2 s plus a tick.
    assert at is not None and 1.1 < at < 1.45, at


def test_a_member_turns_holding_line_keeps_the_phones_gap(
    member, household_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, household_user)
    at = _first_wait_s(member, engine, SlowModel([say("It is clear.")], [1.9]))
    assert at is not None and at >= 1.45, at


def test_a_lookup_the_model_will_answer_quickly_gets_no_task_line_on_the_demo(
    visitor, visitor_user, engine, monkeypatch
):
    # First round about 0 ms, so the answer is expected inside the budget: no line naming the
    # lookup, even though this answer round happens to run a full second (the old rule said one
    # 0.7 s after the tool started).
    _warm(monkeypatch, engine, visitor_user)
    model = SlowModel([call("list_events", {}), say("Your day is clear.")], [0.0, 1.0])
    events = _ask(visitor, engine, model)
    assert _fillers(events) == []


def test_a_lookup_after_a_slow_first_round_still_gets_its_task_line_on_the_demo(
    visitor, visitor_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, visitor_user)
    monkeypatch.setattr(filler_timing, "SILENCE_BUDGET_S", 0.4)
    model = SlowModel([call("list_events", {}), say("Your day is clear.")], [1.0, 2.0])
    events = _ask(visitor, engine, model)
    assert _fillers(events) == ["list_events"]


class Streaming(FakeModel):
    """Streams one word every 0.2 s, slower than the 0.1 s tick so the turn does tick, with no
    sentence end until `run` seconds in: the model is talking while no sentence is ready."""

    def __init__(self, run: float):
        super().__init__([])
        self.run = run

    def stream(self, req):
        self.requests.append(req)
        yield m.PartEvent({"text": "words"})
        end = time.monotonic() + self.run
        while time.monotonic() < end:
            yield m.TextDelta("word ")
            time.sleep(0.2)
        yield m.TextDelta("done.")
        yield m.Usage(100, 0, 10, 110)
        yield m.Finish("STOP")


def test_a_demo_turn_says_no_holding_line_over_a_model_that_is_already_streaming(
    visitor, visitor_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, visitor_user)
    events = _ask(visitor, engine, Streaming(run=1.8))
    assert _waits(events) == []


def test_a_member_turn_is_unchanged_over_a_streaming_model(
    member, household_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, household_user)
    events = _ask(member, engine, Streaming(run=2.2))
    assert len(_waits(events)) >= 1


def test_a_stream_that_stalls_is_not_streaming_and_gets_its_line(
    visitor, visitor_user, engine, monkeypatch
):
    _warm(monkeypatch, engine, visitor_user)
    monkeypatch.setattr(filler_timing, "STREAM_FRESH_S", 0.3)

    class Stalls(FakeModel):
        def stream(self, req):
            self.requests.append(req)
            yield m.PartEvent({"text": "words"})
            yield m.TextDelta("A start")
            time.sleep(2.0)
            yield m.TextDelta(" and an end.")
            yield m.Usage(100, 0, 10, 110)
            yield m.Finish("STOP")

    events = _ask(visitor, engine, Stalls([]))
    assert len(_waits(events)) >= 1
