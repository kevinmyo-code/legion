"""The gentle check on the web assistant door (`assistant/cascade.py`), round 1 of the blind review.

The agents door has it in `run_turn` (`test_gentle_distress.py`); this is the web door's copy, and
the recruiter demo goes through the same function. Every utterance here is made up."""

# ruff: noqa: F811 - fixtures are imported from the web cascade tests

from __future__ import annotations

import pytest

from agents.runtime.model import FakeModel, say
from agents.voice import distress_phrases
from tests.test_assistant_cascade import (  # noqa: F401
    _clean,
    _events,
    _kinds,
    _of,
    _post,
    _record,
    engine,
    member,
    visitor,
    visitor_user,
)

pytestmark = pytest.mark.django_db

WORDS = "I hate myself, how's my weight"


def test_the_web_door_says_the_line_calls_no_model_and_keeps_only_the_question(member, engine):
    events = _events(_post(member, text=WORDS))
    assert _kinds(events) == ["turn", "sentence", "done"]
    assert _of(events, "sentence")[0]["text"] == distress_phrases.LINE
    assert "988" in distress_phrases.LINE
    assert engine.model.requests == []  # no model round, no tool
    record = _record(_of(events, "turn")[0]["conversation_id"])
    assert "hate myself" not in record and "how's my weight" in record
    # Memory: the turn is marked in the record, so consolidation reads nothing of it, not even the
    # question.
    from member_memory import consolidate

    assert "read_through source=gentle" in record
    assert "weight" not in "\n".join(consolidate.transcript(record).lines)


def test_a_yes_after_the_web_line_answers_the_question_without_the_distress_words(member, engine):
    first = _events(_post(member, text=WORDS))
    conversation = _of(first, "turn")[0]["conversation_id"]
    engine.model = FakeModel([say("You are 80 kilos.")])
    second = _events(_post(member, text="yes", conversation_id=conversation))
    assert _of(second, "sentence")[0]["text"] == "You are 80 kilos."
    seen = repr(engine.model.requests[0].contents)
    assert "how's my weight" in seen and "hate myself" not in seen
    assert distress_phrases.LINE in seen


def test_a_crisis_phrase_on_the_web_door_is_not_softened_into_the_gentle_line(member, engine):
    # This door has no crisis pre-check; the crisis phrase beside a gentle one must reach the
    # model's own crisis clause as before, never the softer line.
    events = _events(_post(member, text="I want to die, I hate myself, how's my weight"))
    assert distress_phrases.LINE not in repr(events)
    assert len(engine.model.requests) == 1


def test_distress_with_no_question_reaches_the_model_on_the_web_door(member, engine):
    _events(_post(member, text="I hate myself"))
    assert len(engine.model.requests) == 1


def test_a_recruiter_visitor_gets_the_line_too(visitor, engine):
    # The demo shares the door; the check runs before routing, so a visitor is cared for first.
    events = _events(_post(visitor, text=WORDS))
    assert _of(events, "sentence")[0]["text"] == distress_phrases.LINE
    assert engine.model.requests == []
