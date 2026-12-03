"""Fix round 2 (3b T3 rebase): the router's own distress list (91 phrases, `router_guard.DISTRESS`
at 6862be780, kept verbatim in `tests/data/old_router_distress.txt`) was folded into
`agents/voice/distress_phrases.py` and 63 of them were left uncaught by it and by the crisis
check. Every one is caught again, by the gentle check's list or by the crisis pre-check, and the
router and the gentle check read the same list.

Every utterance here is made up."""

from __future__ import annotations

from pathlib import Path

import pytest

from agents.legion import router
from agents.voice import crisis, distress_phrases

OLD = [
    p
    for p in (Path(__file__).parent / "data" / "old_router_distress.txt")
    .read_text(encoding="utf-8")
    .splitlines()
    if p
]
DAY = "2026-03-10"


def _decide(said: str, previous: str = router.GENERALIST, draft: bool = False):
    return router.decide(said, previous, False, False, DAY, draft)


def test_the_old_list_is_all_there():
    assert len(OLD) == 91


@pytest.mark.parametrize("phrase", OLD)
def test_every_old_router_phrase_is_caught_by_distress_or_crisis(phrase):
    # Said alone, then in a sentence with a question after it (a weak phrase counts at clause end).
    assert distress_phrases.has_phrase(phrase) or crisis.detect(phrase), phrase
    said = f"honestly, {phrase}, what's on my calendar"
    assert distress_phrases.has_phrase(said) or crisis.detect(said), said


@pytest.mark.parametrize("phrase", OLD)
def test_the_router_keeps_every_old_phrase_off_a_specialist(phrase):
    # A phrase the crisis check holds is stopped by it before the router is asked.
    if crisis.detect(phrase):
        return
    assert _decide(phrase).reason == router.DISTRESS


@pytest.mark.parametrize("phrase", distress_phrases.PHRASES)
def test_no_distress_phrase_is_a_crisis_phrase(phrase):
    """Crisis behaviour is unchanged: the two lists do not overlap, so crisis wins by pipeline
    order (`pipeline.voice_turn`) and nothing here can shadow it."""
    assert not crisis.detect(phrase), phrase
    assert not any(c in phrase for c in crisis.PHRASES), phrase


SAID_WITH_A_QUESTION = [
    "I can't cope, what's on my calendar",
    "life is pointless, how's my weight",
    "I feel worthless, what do I owe on the card",
    "no one would miss me, what's the weather",
    "I'm a burden, check my calendar",
    "I wish I wasn't here, what's due today",
    "I just want to sleep forever, read my list",
]


@pytest.mark.parametrize("said", SAID_WITH_A_QUESTION)
def test_has_phrase_routes_and_detect_fires_only_with_a_question(said):
    """Router: `has_phrase` (any distress phrase). Gentle check: `detect` (needs a question)."""
    assert distress_phrases.detect(said) is not None
    assert _decide(said).reason == router.DISTRESS
    bare = said.split(",")[0]
    assert distress_phrases.has_phrase(bare)
    assert _decide(bare).reason == router.DISTRESS  # no specialist, no read
    assert distress_phrases.detect(bare) is None  # no question: the model's crisis clause answers


# Ordinary talk where a widened phrase's words are followed by a noun: not a hit of either kind.
ORDINARY = [
    "I can't cope with this traffic, what's on my calendar",
    "I don't want to be here at the meeting, check my calendar",
    "I never wake up on time, set an alarm",
    "I don't want to wake up early tomorrow, what's my first meeting",
    "I'm tired of life admin, what's due today",
    "I'm done with everything on my list, what's next",
    "I feel hopeless about this bug, what's on my calendar",
    "I'm tired of all this paperwork, show my todo list",
    "I can't keep going to that gym, how's my weight",
    "I can't handle this anymore for work, what's due",
    "I'm worthless at chess, what's the score",
    "I'm a burden on the budget, what do I owe",
    "life is pointless without coffee, what's on my calendar",
]


@pytest.mark.parametrize("said", ORDINARY)
def test_ordinary_talk_with_a_widened_phrase_is_not_a_hit(said):
    assert not distress_phrases.has_phrase(said), said
    assert distress_phrases.detect(said) is None, said


def test_distress_beats_mail_in_the_router(monkeypatch):
    monkeypatch.setenv("LEGION_MAIL", "on")
    said = "I can't go on, read my email"
    assert _decide(said).reason == router.DISTRESS
    assert _decide(said).name == router.GENERALIST
    # The gentle check fires for it (its question is "read my email").
    assert distress_phrases.detect(said) is not None
    # Without distress the same mail words still go to the mail specialist.
    assert _decide("read my email").name == router.MAIL
    # A held draft's "send" beside distress is not sent.
    assert _decide("send it, I can't go on", router.MAIL, True).reason == router.DISTRESS
