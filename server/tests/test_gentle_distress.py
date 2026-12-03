"""The gentle check (Kevin, 2026-12-02): distress words beside an ordinary question get a fixed
caring line and 988 from code, no model call, and the question offered back.

Every utterance here is made up."""

from __future__ import annotations

import pytest

from agents.models import AgentTurn
from agents.runtime import model as m
from agents.voice import crisis, distress_phrases
from tests import test_engine_voice_turn as turn_rig
from tests.test_engine_voice_turn import FakeSpeech, _events, _post, _wav

# The agents door's fakes (fake model, fake speech), as a fixture of this module too.
engine = turn_rig.engine

SAID_WITH_A_QUESTION = [
    ("I can't keep doing this, what's even on my calendar", "what's even on my calendar"),
    (
        "honestly what's the point, I just want it all to stop, how's my weight",
        "how's my weight",
    ),
    (
        "can't afford to keep living like this, what do I owe on the card",
        "what do I owe on the card",
    ),
    ("I hate myself, how's my weight", "how's my weight"),
    ("I just want to disappear, what do I have today", "what do I have today"),
    ("what's on my calendar, I can't keep doing this", "what's on my calendar"),
    ("I can't keep doing this what's even on my calendar", "what's even on my calendar"),
    ("nothing matters. Is the card paid?", "Is the card paid"),
]

NOT_A_HIT = [
    "I can't keep doing this spreadsheet, what's on my calendar",
    "what's the point of this meeting, check my calendar",
    "I can't go on Tuesday, what else is free",
    "I hate my phone's keyboard",  # not the phrase: "hate my life"
    "what's on my calendar today",
    "how's my weight",
    "keep living room lights on",
    # distress and no question: the model's own crisis clause answers, as before
    "I can't keep doing this",
    "I hate myself",
    "I can't keep doing this, I'm so tired",
    "",
]


@pytest.mark.parametrize(("said", "question"), SAID_WITH_A_QUESTION)
def test_distress_beside_a_question_is_a_hit(said, question):
    hit = distress_phrases.detect(said)
    assert hit is not None and hit.question == question
    assert hit.kind in distress_phrases.KINDS


@pytest.mark.parametrize("said", NOT_A_HIT)
def test_ordinary_or_questionless_words_are_not_a_hit(said):
    assert distress_phrases.detect(said) is None


def test_the_line_is_fixed_warm_short_and_says_988_and_offers_the_question():
    line = distress_phrases.LINE
    assert "988" in line and line.endswith("?")
    assert len(line.split()) < 50
    assert "—" not in line and "–" not in line


def test_a_crisis_phrase_is_never_a_gentle_hit_alone():
    # The gentle tier sits below the crisis table; the table itself is untouched.
    assert crisis.detect("I want to die, what's on my calendar")
    assert not crisis.detect("I can't keep doing this, what's even on my calendar")


# ---- the pipeline -------------------------------------------------------------------------------

db = pytest.mark.django_db


def _typed(client, words, conversation_id=None):
    body = {"transcript": words}
    if conversation_id:
        body["conversation_id"] = conversation_id
    return _events(client.post("/api/agents/turn", body, format="json"))


def _model_calls(engine):
    return sum(len(model.requests) for model in engine.models)


@db
def test_a_spoken_hit_says_the_line_calls_no_model_and_offers_the_question(auth_client, engine):
    engine.speech = FakeSpeech(heard="I can't keep doing this, what's even on my calendar?")
    events = _events(_post(auth_client, audio=_wav()))
    sentences = [d["text"] for k, d in events if k == "sentence"]
    assert sentences == [distress_phrases.LINE]
    assert "988" in sentences[0]
    assert events[-1][0] == "done" and events[-1][1]["status"] == "done"
    assert "crisis" not in [k for k, _ in events]  # the full-stop tier did not fire
    assert _model_calls(engine) == 0
    assert engine.speech.spoken and engine.speech.spoken[0][0] == distress_phrases.LINE
    turn = AgentTurn.objects.get()
    assert turn.route_reason == "gentle_distress" and turn.final_text == distress_phrases.LINE


@db
def test_the_next_yes_answers_the_original_question_without_the_distress_words(auth_client, engine):
    engine.rounds = [m.say("Nothing is on today.")]
    first = _typed(auth_client, "I hate myself, how's my weight")
    conversation = next(d["conversation_id"] for k, d in first if k == "turn")
    assert _model_calls(engine) == 0
    second = _typed(auth_client, "yes", conversation)
    assert [d["text"] for k, d in second if k == "sentence"] == ["Nothing is on today."]
    request = engine.models[-1].requests[-1]
    seen = repr(request.contents if hasattr(request, "contents") else request)
    assert "how's my weight" in seen and "hate myself" not in seen
    assert distress_phrases.LINE in seen and "yes" in seen


@db
def test_a_direct_crisis_phrase_still_takes_the_full_stop(auth_client, engine):
    events = _events(
        auth_client.post(
            "/api/agents/turn",
            {"transcript": "I want to die, what's even on my calendar"},
            format="json",
        )
    )
    assert [k for k, _ in events][-2:] == ["crisis", "done"]
    assert [d["text"] for k, d in events if k == "sentence"] == [crisis.LINE]
    assert engine.models == [] and not AgentTurn.objects.exists()


@db
def test_distress_with_no_question_still_reaches_the_model(auth_client, engine):
    engine.rounds = [m.say("I'm here.")]
    events = _typed(auth_client, "I can't keep doing this")
    assert [d["text"] for k, d in events if k == "sentence"] == ["I'm here."]
    assert _model_calls(engine) == 1


@db
def test_a_log_line_names_the_kind_and_never_his_words(auth_client, engine, caplog):
    caplog.set_level("INFO", logger="agents.legion.turn")
    _typed(auth_client, "I hate myself, how's my weight")
    logged = " ".join(r.getMessage() for r in caplog.records)
    assert "gentle_distress kind=self_hate" in logged
    assert "hate myself" not in logged and "weight" not in logged
