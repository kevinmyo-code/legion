"""The gentle check (Kevin, 2026-12-02): distress words beside an ordinary question get a fixed
caring line and 988 from code, no model call, and the question offered back.

Every utterance here is made up."""

# ruff: noqa: F811 - the phone fixture is imported from the hold tests

from __future__ import annotations

import pytest

from agents.runtime import model as m
from agents.voice import crisis, distress_phrases
from tests.test_agents_voice_e2b import phone  # noqa: F401 - the phone's go/take fixture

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


# ---- round 1 (blind review of 7fd7d126): memory, hold, preempt ----------------------------------

GENTLE_WORDS = "I hate myself, how's my weight"


def test_in_turn_sees_his_words_or_the_line_and_nothing_else():
    assert distress_phrases.in_turn(GENTLE_WORDS, "")
    assert distress_phrases.in_turn("how's my weight", distress_phrases.LINE)  # a bare question
    assert not distress_phrases.in_turn("how's my weight", "You are 80 kilos.")
    assert not distress_phrases.in_turn(None, None)


def test_the_phrase_check_sees_a_partial_guess_that_has_no_question_yet():
    assert distress_phrases.detect("I hate myself") is None
    assert distress_phrases.has_phrase("I hate myself")
    assert not distress_phrases.has_phrase("what's on my calendar")


# ---- the hold: a held turn is answered only once the phone says go ------------------------------


# ---- preempt: the words never go to a draft -----------------------------------------------------


@db
def test_a_guess_with_distress_words_is_never_drafted_even_before_its_question(household_user):
    from agents.evals.runner import member_request
    from agents.legion import preempt

    drafter = preempt.Drafter(
        member_request(household_user),
        conversation=None,
        facts={},
        model_for=lambda: m.FakeModel([]),
    )
    assert drafter._may_draft("tell me a joke")
    assert not drafter._may_draft("I hate myself")  # partial: no question heard yet
    assert not drafter._may_draft(GENTLE_WORDS)
