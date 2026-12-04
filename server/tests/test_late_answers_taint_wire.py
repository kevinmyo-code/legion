"""A late line's taint on the wire (`agents/legion/late.py`, board card late-phone): the phone
speaks an engine turn's sentences on its own voice, so it must know a line was built on web pages
when the sentence arrives. A reply cut off before `done` is otherwise kept as clean words (ADR 0090,
CLAUDE.md section 7 read-through). Made-up questions and answers only.
"""

# ruff: noqa: F811 - the fixtures are imported and named in each test

from __future__ import annotations

import pytest

from agents.legion.flags import LATE_ANSWERS_ENV
from agents.runtime import model as m
from tests.test_agents_late import (  # noqa: F401
    ASK,
    PLANTED,
    _owe,
    _tainted_line,
    _turn,
    door_on,
    fake_model,
    late_on,
)

pytestmark = pytest.mark.django_db


def _late(events) -> dict:
    return next(d for k, d in events if k == "sentence" and d.get("role") == "late")


def _done(events) -> dict:
    return next(d for k, d in events if k == "done")


def test_a_web_built_line_says_so_on_its_own_sentence(
    auth_client, household_user, door_on, late_on, fake_model
):
    _tainted_line(household_user)
    fake_model["rounds"] = [m.say("Hello again.")]
    events = _turn(auth_client, "hello")
    assert _late(events)["text"] == PLANTED
    assert _late(events)["tainted"] is True
    assert _done(events)["tainted"] is True


def test_a_clean_line_carries_no_taint(auth_client, household_user, door_on, late_on, fake_model):
    _owe(household_user)
    fake_model["rounds"] = [m.say("Hello again.")]
    events = _turn(auth_client, "hello")
    assert "tainted" not in _late(events)
    assert _done(events)["tainted"] is False


def test_anything_pending_reads_a_web_built_line_back_as_a_tainted_late_line(
    auth_client, household_user, door_on, late_on, fake_model
):
    line = _tainted_line(household_user)
    events = _turn(auth_client, "anything pending?")
    said = _late(events)
    assert (said["text"], said["owed_id"], said["tainted"]) == (PLANTED, str(line.pk), True)
    # The code-answered turn's `done` carries the taint as every other turn's does.
    assert _done(events)["tainted"] is True


def test_a_plain_code_answer_still_says_it_is_clean(
    auth_client, household_user, door_on, late_on, fake_model
):
    events = _turn(auth_client, ASK)
    assert [d.get("role") for k, d in events if k == "sentence"] == ["answer"]
    assert _done(events)["tainted"] is False


def test_the_gentle_line_done_is_unchanged_whatever_the_switch(
    auth_client, household_user, door_on, fake_model, monkeypatch
):
    # The gentle check shares the code-answer path and runs with the switch off: its `done` gains
    # no `tainted` field from the late-answer path (switch on and off alike).
    from agents.voice import distress_phrases

    for switch in ("off", "on"):
        monkeypatch.setenv(LATE_ANSWERS_ENV, switch)
        events = _turn(auth_client, "I can't keep doing this, what's even on my calendar")
        assert [d["text"] for k, d in events if k == "sentence"] == [distress_phrases.LINE]
        assert "tainted" not in _done(events)
