"""The gentle check (Kevin, 2026-12-02): distress words beside an ordinary question get a fixed
caring line and 988 from code, no model call, and the question offered back.

Every utterance here is made up."""

# ruff: noqa: F811 - the phone fixture is imported from the hold tests

from __future__ import annotations

import pytest

from agents.legion import hold
from agents.models import AgentTurn
from agents.runtime import model as m
from agents.voice import crisis, distress_phrases
from tests import test_engine_voice_turn as turn_rig
from tests.test_agents_relay_api import events_of
from tests.test_agents_voice_e2b import phone  # noqa: F401 - the phone's go/take fixture
from tests.test_agents_voice_e2b import turn as held_turn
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


def test_consolidation_drops_a_gentle_turn_and_keeps_the_ones_around_it():
    from member_memory import consolidate

    events = [
        'user final=true text="I moved my dentist to Thursdays."',
        'assistant text="Thursdays, noted."',
        "turn_complete",
        # his words in the phone's own log, beside the line
        f'user final=true text="{GENTLE_WORDS}"',
        f'assistant text="{distress_phrases.LINE}"',
        "turn_complete",
        # a door that logs only the question: the line alone marks the turn
        'user final=true text="how\'s my weight"',
        f'assistant text="{distress_phrases.LINE}"',
        "turn_complete",
        'user final=true text="My bike is the green one."',
        'assistant text="Got it."',
        "turn_complete",
    ]
    raw = "\n".join(f"11-10 08:00:{i:02d}.000  1 2 I LIVE_AUDIT: {e}" for i, e in enumerate(events))
    words = consolidate.transcript(raw)
    assert words.lines == [
        "User: I moved my dentist to Thursdays.",
        "Assistant: Thursdays, noted.",
        "User: My bike is the green one.",
        "Assistant: Got it.",
    ]
    assert words.dropped_turns == 2
    text = "\n".join(words.lines)
    assert "hate" not in text and "weight" not in text and "988" not in text


@db
def test_memory_does_not_keep_a_gentle_turn_and_does_not_forget_the_session(auth_client):
    from member_memory.models import ConversationTurn
    from tests.test_member_turns import URL, _member_of

    member = _member_of(auth_client)

    def post(turn, user, assistant):
        return auth_client.post(
            URL,
            {
                "session": "s1",
                "turn": turn,
                "user_text": user,
                "assistant_text": assistant,
                "member": member,
            },
            format="json",
        )

    assert post(0, "I moved my dentist to Thursdays.", "Noted.").data["kept"] is True
    for turn, user in ((1, GENTLE_WORDS), (2, "how's my weight")):
        saved = post(turn, user, distress_phrases.LINE)
        assert (saved.data["kept"], saved.data["reason"]) == (False, "crisis")
    # Only the turn: the earlier one stands and a later ordinary turn is kept (no `forgotten`).
    assert post(3, "yes", "You are 80 kilos.").data["kept"] is True
    assert sorted(ConversationTurn.objects.values_list("turn", flat=True)) == [0, 3]


@db
def test_a_gentle_turn_keeps_none_of_his_words_in_the_turn_row(auth_client, engine):
    from agents.models import AgentCheckpoint

    _typed(auth_client, GENTLE_WORDS)
    row = AgentTurn.objects.get()
    assert row.transcript == "how's my weight"
    assert "hate" not in repr(list(row.history))
    for checkpoint in AgentCheckpoint.objects.filter(turn=row):
        assert "hate myself" not in repr(checkpoint.state)


# ---- the hold: a held turn is answered only once the phone says go ------------------------------


@db
def test_a_held_hit_waits_for_the_go_then_says_the_line(auth_client, engine, phone):
    phone.decision = hold.GO
    events = events_of(held_turn(auth_client, GENTLE_WORDS, go=False))
    assert phone.polls >= 1  # it waited before answering
    assert [d["text"] for k, d in events if k == "sentence"] == [distress_phrases.LINE]
    assert _model_calls(engine) == 0
    row = AgentTurn.objects.get()
    assert row.status == "done" and row.transcript == "how's my weight"


@db
@pytest.mark.parametrize("decision", [hold.TAKE, None], ids=["take", "timeout"])
def test_a_held_hit_the_phone_takes_is_never_answered(
    auth_client, engine, phone, monkeypatch, decision
):
    phone.decision = decision
    if decision is None:
        monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    events = events_of(held_turn(auth_client, GENTLE_WORDS, go=False))
    assert [k for k, _ in events if k == "sentence"] == []
    assert distress_phrases.LINE not in repr(events)
    assert _model_calls(engine) == 0
    row = AgentTurn.objects.get()
    assert row.status == "cancelled" and row.transcript == "" and row.final_text == ""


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


@db
def test_a_save_ask_beside_distress_is_not_spoken_of_and_the_phone_keeps_none(auth_client, engine):
    # No-double-save r1 F1: nothing of a gentle turn's words is kept, so the ask is not saved; the
    # line says nothing about it, and `done` tells the phone not to keep its own copy.
    words = "I hate myself, how's my weight. Remember that I weighed 80 today."
    events = _typed(auth_client, words)
    assert [d["text"] for k, d in events if k == "sentence"] == [distress_phrases.LINE]
    assert events[-1][0] == "done" and events[-1][1]["save_ask_unsaved"] is True
    assert _model_calls(engine) == 0
