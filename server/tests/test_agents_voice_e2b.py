"""engine-brain slice E2b (dark): the phone client's gaps G1-G6.

- G1 the hold: a turn opened with `go: false` thinks and reads at once but acts only after the
  phone's `POST .../go`; `.../take` keeps the turn on the phone with nothing acted or recorded as
  said; silence is a cancel.
- G2 `speak: false`: no speech requested, no `audio` events, `done` at once.
- G3 `client_facts`: language, carry, prior line, test mode, the device's UTC offset, and what
  he heard of an earlier answer before he cut in.
- The brain enforced at the turn doors; `working` with a kind; `write_fact` on a write.

Google is never called (`FakeModel`, `FakeSpeech`). Every word, list and device is invented.
"""

# ruff: noqa: F811 - fixtures are imported from the voice and relay tests

from __future__ import annotations

import json
import time

import pytest
from django.core.cache import cache

from agents.legion import hold
from agents.models import AgentConversation, AgentToolCall, AgentTurn
from agents.runtime import model as m
from tests.test_agents_relay_api import (  # noqa: F401
    TOOLS,
    attach,
    device_client,
    events_of,
    limb,
    manifest,
    of,
    post_result,
)
from tests.test_engine_voice_turn import engine  # noqa: F401

pytestmark = pytest.mark.django_db

WRITE = ("create_checklist", {"name": "Invented errands"})


def turn(client, text="make me an errands list", **fields):
    body = {"transcript": text, **fields}
    if "client_facts" in body:
        body["client_facts"] = json.dumps(body["client_facts"])
    return client.post("/api/agents/turn", body, format="multipart")


def _wrote() -> int:
    return AgentToolCall.objects.filter(tool="create_checklist", outcome="ok").count()


@pytest.fixture
def phone(monkeypatch):
    """Stands in for the phone at each poll of the hold: set `phone.decision` ("go", "take"),
    and the poll it lands on (`phone.at`, 1 = the first wait)."""

    class Phone:
        decision = None
        at = 1
        polls = 0

    def pause(seconds):
        Phone.polls += 1
        if Phone.decision and Phone.polls >= Phone.at:
            turn_row = AgentTurn.objects.filter(status="running").first()
            fields = {"pending_relay": {"go": Phone.decision}}
            if Phone.decision == hold.TAKE:
                fields["cancel_requested"] = True
            if turn_row is not None:
                AgentTurn.objects.filter(pk=turn_row.pk).update(**fields)

    monkeypatch.setattr(hold, "_pause", pause)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 2.0)
    return Phone


# ---- G1: the hold -------------------------------------------------------------------------------


def test_a_held_read_streams_its_first_sentence_before_any_wait(auth_client, engine, phone):
    phone.decision = hold.GO
    engine.rounds = [m.call("read_list", {}), m.say("Nothing is on your lists.")]
    response = turn(auth_client, "what is on my lists", go=False)
    polls_at_first_sentence = None
    for chunk in response.streaming_content:
        if b"event: sentence" in chunk and polls_at_first_sentence is None:
            polls_at_first_sentence = phone.polls
    # Reads never wait: the first sentence went out before the hold polled once.
    assert polls_at_first_sentence == 0
    assert AgentTurn.objects.get().status == "done"


def test_a_write_the_model_wants_before_the_go_runs_once_after_it(auth_client, engine, phone):
    phone.decision = hold.GO
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events = events_of(turn(auth_client, go=False))
    assert phone.polls >= 1  # it waited
    made = [t for t in of(events, "tool") if t["name"] == "create_checklist"]
    assert [t["ok"] for t in made] == [True]
    assert made[0]["write_fact"]["tool"] == "create_checklist"
    assert made[0]["write_fact"]["title"] == "Invented errands"
    assert _wrote() == 1


def test_take_after_a_read_cancels_and_records_nothing_as_said(auth_client, engine, phone):
    phone.decision = hold.TAKE
    engine.rounds = [m.say("You have nothing on today.")]
    events_of(turn(auth_client, "and check my mail", go=False))
    row = AgentTurn.objects.get()
    assert row.status == "cancelled" and row.final_text == "" and row.history == []
    assert AgentConversation.objects.get().pending_confirm is None


def test_take_before_a_write_runs_nothing(auth_client, engine, phone):
    phone.decision = hold.TAKE
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events = events_of(turn(auth_client, "add milk and check my mail", go=False))
    assert _wrote() == 0
    assert of(events, "tool")[0]["guard"] == "cancelled"
    assert AgentTurn.objects.get().status == "cancelled"


def test_a_lost_go_is_a_cancel_and_nothing_acts(auth_client, engine, phone, monkeypatch):
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events = events_of(turn(auth_client, go=False))
    assert _wrote() == 0
    assert of(events, "tool")[0]["guard"] == "cancelled"
    assert events[-1][1]["status"] == "cancelled"


def test_the_default_is_go_and_never_waits(auth_client, engine, phone):
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events_of(turn(auth_client))
    assert phone.polls == 0 and _wrote() == 1


def test_no_relay_request_leaves_before_the_go(auth_client, limb, engine, phone, monkeypatch):
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call("car_status", {}), m.say("I can't check now.")]
    events = events_of(turn(auth_client, "how is the car", go=False))
    assert not of(events, "tool_request")


def _running_turn(user) -> AgentTurn:
    conversation = AgentConversation.objects.create(
        household=user.household, owner_user=user, client="phone"
    )
    return AgentTurn.objects.create(
        household=user.household,
        owner_user=user,
        conversation=conversation,
        seq=1,
        transcript="invented",
    )


def test_go_and_take_routes(auth_client, engine, household_user, household_a):
    from household.models import HouseholdMember, User

    row = _running_turn(household_user)
    go = auth_client.post(f"/api/agents/turn/{row.pk}/go")
    assert go.status_code == 200 and go.data["decision"] == "go"
    again = auth_client.post(f"/api/agents/turn/{row.pk}/go")
    assert again.status_code == 200  # a duplicate go is idempotent
    taken = auth_client.post(f"/api/agents/turn/{row.pk}/take")
    assert taken.status_code == 409 and taken.data["code"] == "already_go"
    stranger = User.objects.create_user(email="other-e2b@example.invalid", first_name="Sam")
    HouseholdMember.objects.create(user=stranger, household=household_a)
    other = device_client(stranger).post(f"/api/agents/turn/{row.pk}/go")
    assert other.status_code == 404
    row2 = _running_turn(household_user)
    AgentTurn.objects.filter(pk=row2.pk).update(seq=2)
    assert auth_client.post(f"/api/agents/turn/{row2.pk}/take").status_code == 200
    row2.refresh_from_db()
    assert row2.cancel_requested
    assert auth_client.post(f"/api/agents/turn/{row2.pk}/go").data["code"] == "taken"


def test_the_go_routes_are_dark_and_recruiter_denied(auth_client, monkeypatch):
    from household.recruiter_routes import RECRUITER_DENIED

    monkeypatch.delenv("LEGION_AGENTS_TURN", raising=False)
    url = "/api/agents/turn/00000000-0000-0000-0000-000000000001/go"
    assert auth_client.post(url).status_code == 404
    assert "agents.relay_views.AgentTurnGoView" in RECRUITER_DENIED
    assert "agents.relay_views.AgentTurnTakeView" in RECRUITER_DENIED


def test_no_late_answer_starts_before_the_go(auth_client, engine, phone, monkeypatch):
    from agents.legion import late
    from agents.legion.flags import LATE_ANSWERS_ENV
    from agents.models import LateTask

    monkeypatch.setenv(LATE_ANSWERS_ENV, "on")
    late.saw_tick()
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.say("Sure.")]
    events_of(turn(auth_client, "look into the invented ferry times and tell me later", go=False))
    assert not LateTask.objects.exists()
    phone.decision = hold.GO
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 2.0)
    events_of(turn(auth_client, "look into the invented ferry times and tell me later", go=False))
    assert LateTask.objects.count() == 1


# ---- G2: speak false ----------------------------------------------------------------------------


def _no_speech_at_all(events, engine) -> None:
    """`speak:false` (what the phone sends on both routes): no audio, filler or `speech_*` event,
    no synthesis request and no text-to-speech cost row (3b T6)."""
    from llm.models import LlmUsage

    kinds = {k for k, _ in events}
    assert not {k for k in kinds if k in ("audio", "filler") or k.startswith("speech_")}
    assert engine.speech.spoken == []
    assert not LlmUsage.objects.filter(model="tts").exists()


def test_an_audio_turn_with_speak_false_makes_no_speech(auth_client, engine, monkeypatch):
    from django.core.files.uploadedfile import SimpleUploadedFile

    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    from tests.test_engine_voice_turn import _wav

    engine.rounds = [m.say("Nothing is on today. Enjoy it.")]
    response = auth_client.post(
        "/api/agents/turn",
        {"audio": SimpleUploadedFile("u.wav", _wav(), "audio/wav"), "speak": "false", "go": "true"},
        format="multipart",
    )
    events = events_of(response)
    _no_speech_at_all(events, engine)
    assert [s["text"] for s in of(events, "sentence")] == ["Nothing is on today.", "Enjoy it."]
    assert events[-1][0] == "done"


def test_the_stream_route_takes_speak_false(auth_client, engine, monkeypatch):
    from agents.legion.flags import STREAM_STT_ENV
    from tests.test_engine_voice_live_stt import DONE, FakeSocket, _final
    from tests.test_engine_voice_stream import utterance

    monkeypatch.setenv(STREAM_STT_ENV, "on")
    socket = FakeSocket(after_end=[_final("What is on today?"), DONE])
    monkeypatch.setattr("agents.voice.streaming.socket_for", lambda key: socket)
    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    cache.clear()
    engine.rounds = [m.say("Nothing is on today.")]
    body = utterance(speak=False)
    events = events_of(
        auth_client.post("/api/agents/turn/stream", body, content_type="application/octet-stream")
    )
    _no_speech_at_all(events, engine)
    assert of(events, "heard") and events[-1][0] == "done"


# ---- G3: client facts ---------------------------------------------------------------------------


def _contents(engine) -> str:
    return json.dumps(engine.models[-1].requests[0].contents)


def test_language_and_the_prior_line_reach_his_turn(auth_client, engine):
    engine.rounds = [m.say("Bien.")]
    facts = {"language": "Spanish", "prior_line": "How did the invented exam go?"}
    events_of(turn(auth_client, "muy bien", client_facts=facts))
    sent = _contents(engine)
    assert "This conversation is in Spanish: reply in Spanish." in sent
    assert "How did the invented exam go?" in sent


def test_a_carried_turn_refuses_writes(auth_client, engine):
    engine.rounds = [m.call(*WRITE), m.say("Ask me again.")]
    events = events_of(turn(auth_client, client_facts={"carry_tainted": True}))
    assert _wrote() == 0 and of(events, "tool")[0]["guard"] == "tainted"
    assert AgentTurn.objects.get().tainted


def test_test_mode_refuses_writes_and_never_bypasses_the_brain(auth_client, engine, limb):
    from agents.models import MemberBrain

    # Test mode never opens the engine to a device the server sends to the phone (review H5).
    MemberBrain.objects.update(asked="phone")
    assert turn(auth_client, "hello").status_code == 409
    refused = turn(auth_client, "hello", client_facts={"test_mode": True})
    assert refused.status_code == 409 and refused.data["code"] == "brain_phone"
    MemberBrain.objects.update(asked="engine")
    engine.rounds = [m.call(*WRITE), m.call("set_timer", {"seconds": 5}), m.say("Test only.")]
    events = events_of(turn(auth_client, client_facts={"test_mode": True}))
    assert _wrote() == 0 and not of(events, "tool_request")
    assert [t["guard"] for t in of(events, "tool")] == ["not_allowed", "not_allowed"]


def test_the_device_offset_sets_today(auth_client, engine, monkeypatch):
    import datetime as dt

    from django.utils import timezone

    # 03:00 UTC on a Wednesday is still Tuesday at UTC-6.
    monkeypatch.setattr(timezone, "now", lambda: dt.datetime(2026, 3, 11, 3, 0, tzinfo=dt.UTC))
    engine.rounds = [m.say("It is Tuesday.")]
    events_of(turn(auth_client, "what day is it", client_facts={"utc_offset_minutes": -360}))
    assert "Today is Tuesday 2026-03-10" in _contents(engine)


def test_what_he_heard_before_cutting_in_is_what_the_next_turn_remembers(auth_client, engine):
    engine.rounds = [m.say("The first part. The second part he never heard.")]
    first = events_of(turn(auth_client, "tell me two things"))
    turn_id = first[0][1]["turn_id"]
    conversation = first[0][1]["conversation_id"]
    engine.rounds = [m.say("Go on.")]
    facts = {"heard_until": {"turn_id": turn_id, "chars": len("The first part.")}}
    events_of(turn(auth_client, "wait", conversation_id=conversation, client_facts=facts))
    sent = _contents(engine)
    assert "The first part." in sent and "never heard" not in sent
    assert "He cut in here" in sent


def _answer_he_cut(auth_client, engine):
    """An engine answer, and the `heard_until` for a cut after its first sentence."""
    engine.rounds = [m.say("The first part. The second part he never heard.")]
    first = events_of(turn(auth_client, "tell me two things"))
    turn_id = first[0][1]["turn_id"]
    facts = {"heard_until": {"turn_id": turn_id, "chars": len("The first part.")}}
    return turn_id, first[0][1]["conversation_id"], facts


@pytest.mark.parametrize("decision", [hold.TAKE, None], ids=["take", "timeout"])
def test_a_held_turn_reads_what_he_heard_but_a_take_leaves_the_answer_whole(
    auth_client, engine, phone, monkeypatch, decision
):
    """Review r1 M3: the phone held a suspected barge-in, heard nothing, played the reply on and
    took its turn back. He heard all of that answer, so its stored history is never marked cut."""
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    before = AgentTurn.objects.get(pk=turn_id).history
    phone.decision = decision
    if decision is None:
        monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.say("Go on.")]
    events_of(turn(auth_client, "mm", conversation_id=conversation, client_facts=facts, go=False))
    sent = _contents(engine)
    assert "He cut in here" in sent and "never heard" not in sent, "the held turn read it cut"
    assert AgentTurn.objects.get(pk=turn_id).history == before


def test_a_held_turn_stores_the_cut_at_its_go(auth_client, engine, phone):
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    phone.decision = hold.GO
    engine.rounds = [m.say("Go on.")]
    events_of(turn(auth_client, "wait", conversation_id=conversation, client_facts=facts, go=False))
    history = json.dumps(AgentTurn.objects.get(pk=turn_id).history)
    assert "He cut in here" in history and "never heard" not in history
    # The next turn reads the stored cut.
    engine.rounds = [m.say("Sure.")]
    events_of(turn(auth_client, "and then", conversation_id=conversation))
    assert "never heard" not in _contents(engine)


# Review r2 L4: a held turn that never becomes the engine's still leaves the earlier answer cut
# where he cut in, because the phone's decision carries `heard_until` and keeps sending it.


def _cut_stored(turn_id) -> bool:
    history = json.dumps(AgentTurn.objects.get(pk=turn_id).history)
    assert "The first part." in history
    return "He cut in here" in history and "never heard" not in history


def _held_row(turn_id, conversation) -> AgentTurn:
    """A held turn still running after the answer `turn_id`, as the phone's decision finds it."""
    earlier = AgentTurn.objects.get(pk=turn_id)
    return AgentTurn.objects.create(
        household_id=earlier.household_id,
        owner_user_id=earlier.owner_user_id,
        conversation_id=conversation,
        seq=2,
    )


def test_a_stops_take_that_carries_what_he_heard_stores_the_cut(auth_client, engine):
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    held = _held_row(turn_id, conversation)
    taken = auth_client.post(f"/api/agents/turn/{held.pk}/take", facts, format="json")
    assert taken.status_code == 200 and taken.data["decision"] == "take"
    assert _cut_stored(turn_id), "the conversation ended on the stop: the take was its last word"


def test_a_take_that_carries_nothing_leaves_the_answer_whole(auth_client, engine):
    """A resume: the phone took its cut back before the take, so nothing goes as heard."""
    turn_id, conversation, _ = _answer_he_cut(auth_client, engine)
    before = AgentTurn.objects.get(pk=turn_id).history
    held = _held_row(turn_id, conversation)
    taken = auth_client.post(f"/api/agents/turn/{held.pk}/take", {}, format="json")
    assert taken.status_code == 200
    assert AgentTurn.objects.get(pk=turn_id).history == before


def test_a_go_after_the_hold_ran_out_still_stores_what_he_heard(auth_client, engine, monkeypatch):
    """The 5 s timeout, then the phone's go answered 409 `turn_over`: the go carried the cut."""
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.say("Go on.")]
    events = events_of(
        turn(auth_client, "wait", conversation_id=conversation, client_facts=facts, go=False)
    )
    assert not _cut_stored(turn_id), "a timeout alone stores nothing"
    late = auth_client.post(f"/api/agents/turn/{events[0][1]['turn_id']}/go", facts, format="json")
    assert late.status_code == 409 and late.data["code"] == "turn_over"
    assert _cut_stored(turn_id)


def test_a_take_then_a_repost_stores_the_cut_once(auth_client, engine, phone):
    """The phone took the stream turn and posted his words again as a transcript: both carry it."""
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    phone.decision = hold.TAKE
    engine.rounds = [m.say("Go on.")]
    held = events_of(
        turn(auth_client, "wait", conversation_id=conversation, client_facts=facts, go=False)
    )
    auth_client.post(f"/api/agents/turn/{held[0][1]['turn_id']}/take", facts, format="json")
    engine.rounds = [m.say("Sure.")]
    events_of(turn(auth_client, "wait", conversation_id=conversation, client_facts=facts))
    assert _cut_stored(turn_id)
    assert json.dumps(AgentTurn.objects.get(pk=turn_id).history).count("He cut in here") == 1


def test_the_cut_at_the_go_keeps_a_late_result_patched_in_meanwhile(
    auth_client, engine, monkeypatch
):
    """The cut is recomputed at the go, never written from the turn's start: a late limb result
    patched into that answer's history while the hold waited (`relay_turn._patch_history`) stays."""
    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)

    def phone_goes(seconds):
        earlier = AgentTurn.objects.get(pk=turn_id)
        history = [dict(c) for c in earlier.history]
        history[0] = {**history[0], "parts": [*history[0]["parts"], {"text": "late-patch"}]}
        AgentTurn.objects.filter(pk=turn_id).update(history=history)
        AgentTurn.objects.filter(status="running").update(pending_relay={"go": hold.GO})

    monkeypatch.setattr(hold, "_pause", phone_goes)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 2.0)
    engine.rounds = [m.say("Go on.")]
    events_of(turn(auth_client, "wait", conversation_id=conversation, client_facts=facts, go=False))
    assert _cut_stored(turn_id)
    assert "late-patch" in json.dumps(AgentTurn.objects.get(pk=turn_id).history)


def test_a_cut_that_cannot_be_stored_costs_the_turn_nothing(
    auth_client, engine, phone, monkeypatch
):
    """`store.save_cut` is `_safe`: a failed write at the go neither fails the turn nor drops what
    waited for the go after it (its checkpoints)."""
    from django.db import DatabaseError

    from agents.legion import client_facts
    from agents.models import AgentCheckpoint

    turn_id, conversation, facts = _answer_he_cut(auth_client, engine)
    read = client_facts.heard_cut

    def failing(conversation, facts, *, lock=False):
        if lock:
            raise DatabaseError("invented")
        return read(conversation, facts, lock=lock)

    monkeypatch.setattr(client_facts, "heard_cut", failing)
    phone.decision = hold.GO
    engine.rounds = [m.say("Go on.")]
    events = events_of(
        turn(auth_client, "wait", conversation_id=conversation, client_facts=facts, go=False)
    )
    row = AgentTurn.objects.get(pk=events[0][1]["turn_id"])
    assert row.status == "done" and row.transcript == "wait"
    assert AgentCheckpoint.objects.filter(turn=row).exists()
    assert not _cut_stored(turn_id)


def test_a_decision_whose_heard_until_does_not_fit_is_refused(auth_client, engine):
    turn_id, conversation, _ = _answer_he_cut(auth_client, engine)
    held = _held_row(turn_id, conversation)
    bad = {"heard_until": {"turn_id": "not-a-turn", "chars": -1}}
    response = auth_client.post(f"/api/agents/turn/{held.pk}/take", bad, format="json")
    assert response.status_code == 400 and response.data["code"] == "bad_request"
    held.refresh_from_db()
    assert not held.cancel_requested, "nothing decided"


def test_client_facts_that_do_not_fit_are_refused(auth_client, engine):
    response = turn(auth_client, client_facts={"utc_offset_minutes": 9999})
    assert response.status_code == 400 and response.data["code"] == "bad_request"


# ---- the brain, working kinds -------------------------------------------------------------------


def test_a_device_whose_brain_is_phone_gets_409(auth_client, engine):
    attach(auth_client, [])
    from agents.models import MemberBrain

    MemberBrain.objects.update(asked="phone")
    response = turn(auth_client, "hello")
    assert response.status_code == 409 and response.data["code"] == "brain_phone"
    assert not AgentTurn.objects.exists()


def test_working_names_every_calls_kind(auth_client, limb, engine):
    engine.rounds = [m.call("read_list", {}), m.say("Empty.")]
    events = events_of(turn(auth_client, "what is on my lists"))
    assert {"tool": "read_list", "kind": "local"} in of(events, "working")
    _ = manifest  # the relay tests' `attach` sets the member's choice to the engine
    _ = TOOLS
    _ = post_result


# ---- contract v2 additions (review of the phone client, 1121) ---------------------------------


def test_a_client_turn_id_runs_once_and_is_readable_by_that_id(auth_client, engine):
    import uuid

    turn_id = str(uuid.uuid4())
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events = events_of(turn(auth_client, turn_id=turn_id))
    assert events[0][1]["turn_id"] == turn_id and _wrote() == 1
    again = turn(auth_client, turn_id=turn_id)
    assert again.status_code == 409 and again.data["code"] == "duplicate"
    assert again.data["status"] == "done" and _wrote() == 1
    got = auth_client.get(f"/api/agents/turn/{turn_id}")
    assert got.status_code == 200 and got.data["status"] == "done"


def test_another_members_turn_id_is_a_duplicate_with_no_status(auth_client, engine, household_a):
    import uuid

    from household.models import HouseholdMember, User

    turn_id = str(uuid.uuid4())
    engine.rounds = [m.say("Hello.")]
    events_of(turn(auth_client, "hello", turn_id=turn_id))
    stranger = User.objects.create_user(email="other-e2b2@example.invalid", first_name="Sam")
    HouseholdMember.objects.create(user=stranger, household=household_a)
    response = turn(device_client(stranger), "hello", turn_id=turn_id)
    assert response.status_code == 409 and response.data["code"] == "duplicate"
    assert "status" not in response.data


def test_the_stream_route_takes_a_client_turn_id(auth_client, engine, monkeypatch):
    import uuid

    from agents.legion.flags import STREAM_STT_ENV
    from tests.test_engine_voice_live_stt import DONE, FakeSocket, _final
    from tests.test_engine_voice_stream import utterance

    monkeypatch.setenv(STREAM_STT_ENV, "on")
    monkeypatch.setattr(
        "agents.voice.streaming.socket_for",
        lambda key: FakeSocket(after_end=[_final("What is on today?"), DONE]),
    )
    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    cache.clear()
    turn_id = str(uuid.uuid4())
    engine.rounds = [m.say("Nothing today.")]
    url = "/api/agents/turn/stream"
    body = utterance(turn_id=turn_id, speak=False)
    events = events_of(auth_client.post(url, body, content_type="application/octet-stream"))
    assert of(events, "turn")[0]["turn_id"] == turn_id
    again = auth_client.post(url, body, content_type="application/octet-stream")
    assert again.status_code == 409 and again.data["code"] == "duplicate"


@pytest.fixture
def other_session():
    from django.db import connections

    conn = connections.create_connection("default")
    yield conn
    conn.close()


def test_the_form_route_holds_one_turn_per_conversation(
    auth_client, engine, other_session, monkeypatch
):
    from agents import turn_locks
    from agents.voice import streaming
    from assistant import turn_slots

    engine.rounds = [m.say("Hello.")]
    first = events_of(turn(auth_client, "hello"))
    conversation = first[0][1]["conversation_id"]
    monkeypatch.setattr(turn_locks, "WAIT_S", 0.1)
    key = turn_slots._key(f"conversation:{conversation}")
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_try_advisory_lock(%s, %s)", [streaming.STREAM_LOCK_NS, key])
        assert cur.fetchone()[0]
    busy = turn(auth_client, "again", conversation_id=conversation)
    assert busy.status_code == 409 and busy.data["code"] == "conversation_busy"
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_advisory_unlock(%s, %s)", [streaming.STREAM_LOCK_NS, key])
    engine.rounds = [m.say("Again.")]
    assert turn(auth_client, "again", conversation_id=conversation).status_code == 200


def test_a_taker_waits_for_the_previous_stream_to_release(other_session, household_user):
    """Cancel, then open: the old stream's lock is released while the new one waits."""
    import threading

    from agents import turn_locks
    from agents.voice import streaming
    from assistant import turn_slots

    key = turn_slots._key(f"stream:{household_user.pk}")
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_try_advisory_lock(%s, %s)", [streaming.STREAM_LOCK_NS, key])

    def release():
        with other_session.cursor() as cur:
            cur.execute("SELECT pg_advisory_unlock(%s, %s)", [streaming.STREAM_LOCK_NS, key])

    other_session.inc_thread_sharing()  # the release runs on the timer's thread
    timer = threading.Timer(0.3, release)
    timer.start()
    held = turn_locks.hold_stream(household_user)
    timer.join()
    other_session.dec_thread_sharing()
    assert held is not None
    held.release()


def _lock_is_free(session, conversation) -> bool:
    from agents.voice import streaming
    from assistant import turn_slots

    key = turn_slots._key(f"conversation:{conversation}")
    with session.cursor() as cur:
        cur.execute("SELECT pg_try_advisory_lock(%s, %s)", [streaming.STREAM_LOCK_NS, key])
        free = cur.fetchone()[0]
        if free:
            cur.execute("SELECT pg_advisory_unlock(%s, %s)", [streaming.STREAM_LOCK_NS, key])
    return free


def test_a_taken_turn_lets_its_conversation_go_before_its_stream_closes(
    auth_client, engine, phone, other_session, monkeypatch
):
    # 12-04: the merged turn met 409 conversation_busy 0.1 s before the taken turn closed.
    from agents.legion.store import TurnStore

    engine.rounds = [m.say("Hello.")]
    conversation = events_of(turn(auth_client, "hello"))[0][1]["conversation_id"]
    free_at_finish = []
    real = TurnStore.finish

    def finish(self, state, **timings):
        free_at_finish.append(_lock_is_free(other_session, conversation))
        return real(self, state, **timings)

    monkeypatch.setattr(TurnStore, "finish", finish)
    for decision in (hold.GO, hold.TAKE):
        phone.decision, phone.polls = decision, 0
        engine.rounds = [m.say("Something.")]
        events_of(turn(auth_client, "wait", conversation_id=conversation, go=False))
    assert free_at_finish == [False, True]


@pytest.mark.parametrize("taken", [True, False])
def test_a_taker_waits_on_only_for_a_taken_turn(
    auth_client, engine, other_session, monkeypatch, taken
):
    import threading

    from agents import turn_locks
    from agents.voice import streaming
    from assistant import turn_slots

    engine.rounds = [m.say("Hello.")]
    conversation = events_of(turn(auth_client, "hello"))[0][1]["conversation_id"]
    AgentTurn.objects.update(status="running", cancel_requested=taken)
    monkeypatch.setattr(turn_locks, "WAIT_S", 0.1)
    key = turn_slots._key(f"conversation:{conversation}")
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_try_advisory_lock(%s, %s)", [streaming.STREAM_LOCK_NS, key])

    def release():
        with other_session.cursor() as cur:
            cur.execute("SELECT pg_advisory_unlock(%s, %s)", [streaming.STREAM_LOCK_NS, key])

    other_session.inc_thread_sharing()  # the release runs on the timer's thread
    timer = threading.Timer(0.5, release)
    timer.start()
    held = turn_locks.hold_conversation(conversation, _his(conversation))
    timer.join()
    other_session.dec_thread_sharing()
    assert (held is not None) is taken
    if held is not None:
        held.release()


def _his(conversation):
    from types import SimpleNamespace

    return SimpleNamespace(user=AgentConversation.objects.get(pk=conversation).owner_user)


def _advisory(session, ns, key, take=True) -> bool:
    call = "pg_try_advisory_lock" if take else "pg_advisory_unlock"
    with session.cursor() as cur:
        cur.execute(f"SELECT {call}(%s, %s)", [ns, key])
        return bool(cur.fetchone()[0])


@pytest.fixture
def taken_conversation(auth_client, engine, other_session, monkeypatch):
    """A conversation whose one running turn is taken, its lock held by another session; yields
    (conversation, key) and frees every lock that session still holds."""
    from agents import turn_locks
    from agents.voice import streaming
    from assistant import turn_slots

    engine.rounds = [m.say("Hello.")]
    conversation = events_of(turn(auth_client, "hello"))[0][1]["conversation_id"]
    AgentTurn.objects.update(status="running", cancel_requested=True)
    monkeypatch.setattr(turn_locks, "WAIT_S", 0.1)
    monkeypatch.setattr(turn_locks, "TAKEN_WAIT_S", 3.0)
    key = turn_slots._key(f"conversation:{conversation}")
    assert _advisory(other_session, streaming.STREAM_LOCK_NS, key)
    other_session.inc_thread_sharing()  # timers act for it on their own threads
    yield conversation, key
    other_session.dec_thread_sharing()
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_advisory_unlock_all()")


def test_another_members_conversation_never_buys_the_taken_wait(taken_conversation, user_b):
    # r1 F5: ownership before the taken check.
    from types import SimpleNamespace

    from agents import turn_locks

    conversation, _key = taken_conversation
    started = time.monotonic()
    assert turn_locks.hold_conversation(conversation, SimpleNamespace(user=user_b)) is None
    assert time.monotonic() - started < 1.0


def test_a_third_post_while_a_newer_one_takes_the_seat_is_refused_at_once(
    taken_conversation, other_session
):
    # r1 F5: one waiter per conversation on the taken wait.
    from agents import turn_locks

    conversation, key = taken_conversation
    assert _advisory(other_session, turn_locks._NS_TAKEN_WAITER, key)
    assert _advisory(other_session, turn_locks._NS_TAKEN_LEAVE, key)
    started = time.monotonic()
    assert turn_locks.hold_conversation(conversation, _his(conversation)) is None
    assert time.monotonic() - started < 1.0


def test_the_waiter_leaves_its_seat_when_a_newer_post_asks(taken_conversation, other_session):
    import threading

    from agents import turn_locks

    conversation, key = taken_conversation
    asking = threading.Timer(0.4, _advisory, [other_session, turn_locks._NS_TAKEN_LEAVE, key])
    asking.start()
    started = time.monotonic()
    assert turn_locks.hold_conversation(conversation, _his(conversation)) is None
    asking.join()
    assert time.monotonic() - started < 1.5, "left when asked, not at the 3 s wait's end"
    assert _advisory(other_session, turn_locks._NS_TAKEN_WAITER, key), "the seat is free"


def test_a_newer_post_takes_the_seat_and_then_the_conversation(taken_conversation, other_session):
    import threading

    from agents import turn_locks
    from agents.voice import streaming

    conversation, key = taken_conversation
    assert _advisory(other_session, turn_locks._NS_TAKEN_WAITER, key)  # the older waiter
    asked = []

    def older_sees_the_ask_and_leaves():
        asked.append(not _advisory(other_session, turn_locks._NS_TAKEN_LEAVE, key))
        _advisory(other_session, turn_locks._NS_TAKEN_WAITER, key, take=False)

    leaves = threading.Timer(0.4, older_sees_the_ask_and_leaves)
    frees = threading.Timer(
        0.8, _advisory, [other_session, streaming.STREAM_LOCK_NS, key], {"take": False}
    )
    leaves.start()
    frees.start()
    held = turn_locks.hold_conversation(conversation, _his(conversation))
    leaves.join()
    frees.join()
    assert asked == [True], "the newer post asked while it waited for the seat"
    assert held is not None
    held.release()


def test_the_attach_answer_names_what_the_engine_dropped_and_why(auth_client, engine):
    cache.clear()
    extra = [
        {"name": "read_sms", "tool_class": "device"},
        {"name": "phone_widget", "tool_class": "gizmo"},
        {"name": "read_notifications", "tool_class": "device"},
        {"name": "read_list", "tool_class": "household"},
    ]
    tools = [*TOOLS] + [
        {
            "description": "Invented.",
            "parameters": {"type": "object", "properties": {}},
            "writes": False,
            "read_through": False,
            "actuates": False,
            **e,
        }
        for e in extra
    ]
    response = auth_client.post("/api/agents/limb", manifest(tools), format="json")
    reasons = {d["name"]: d["reason"] for d in response.data["dropped"]}
    assert reasons == {
        "ask_mail": "mail_like",
        "read_sms": "mail_like",
        "phone_widget": "unknown_class",
        "read_notifications": "outside_name_plain_class",
        "read_list": "engine_tool",
    }


def test_the_lists_file_is_the_engines_rule():
    from agents.legion import relay

    lists = json.loads(relay.CLASSES_FILE.read_text(encoding="utf-8"))
    assert relay.PLAIN_CLASSES == frozenset(lists["plain_classes"])
    assert relay.OUTSIDE_CLASSES == frozenset(lists["outside_classes"])
    assert relay.OUTSIDE_ACTIONS == frozenset(lists["outside_actions"])
    assert relay.MAIL_CLASS == frozenset(lists["mail_class_names"])
    assert relay.MAX_CALLS_PER_ROUND == lists["max_calls_per_round"]
    for word in lists["mail_name_words"]:
        assert relay.is_mail_class(relay.LimbTool(f"read_{word}", tool_class="device"))
    for word in lists["outside_name_words"]:
        tool = relay.LimbTool(f"get_{word}", tool_class="device")
        assert relay.drop_reason(tool) in ("outside_name_plain_class", "mail_like")


def test_turns_the_phone_answered_reach_the_engine_marked_and_tainted_ones_blanked(
    auth_client, engine
):
    engine.rounds = [m.say("Noted.")]
    facts = {
        "phone_turns": [
            {"said": "set a timer for the invented pasta", "answer": "Timer set for ten."},
            {"said": "read me that page", "answer": "It says CANARY-3b1c.", "tainted": True},
        ]
    }
    events_of(turn(auth_client, "and how long is left", client_facts=facts))
    sent = _contents(engine)
    assert "not verified by the engine" in sent and "Timer set for ten." in sent
    assert "CANARY-3b1c" not in sent and "blanked" in sent
    assert "CANARY-3b1c" not in json.dumps(AgentTurn.objects.get().history)


def test_phone_turns_are_bounded(auth_client, engine):
    many = [{"said": "x", "answer": "y"}] * 7
    assert turn(auth_client, client_facts={"phone_turns": many}).status_code == 400
    big = [{"said": "x" * 500, "answer": "y" * 1000}] * 3
    assert turn(auth_client, client_facts={"phone_turns": big}).status_code == 400


# ---- review 1121 (H1-H8) -------------------------------------------------------------------------

MARKER = "MARKER-91f2"


def _no_marker_anywhere(caplog) -> None:
    from django.db import connection

    with connection.cursor() as cursor:
        cursor.execute(
            """
            select table_name, column_name from information_schema.columns
            where table_schema = 'public' and table_name like 'agents\\_%%'
              and data_type in ('text', 'jsonb', 'json', 'character varying')
            """
        )
        for table, column in cursor.fetchall():
            cursor.execute(
                f'select count(*) from "{table}" where "{column}"::text like %s',  # noqa: S608
                [f"%{MARKER}%"],
            )
            assert cursor.fetchone()[0] == 0, f"{table}.{column}"
    assert MARKER not in caplog.text


@pytest.mark.parametrize("decision", [hold.TAKE, None], ids=["take", "timeout"])
def test_a_taken_or_silent_turn_leaves_none_of_his_words(
    auth_client, engine, phone, monkeypatch, caplog, decision
):
    import logging

    caplog.set_level(logging.DEBUG)
    seen = {}

    def watch(seconds):
        # While held and undecided, nothing holding his words is written yet.
        row = AgentTurn.objects.filter(status="running").first()
        if row is not None and "transcript" not in seen:
            from agents.models import AgentCheckpoint

            seen["transcript"] = row.transcript
            seen["checkpoints"] = AgentCheckpoint.objects.filter(turn=row).count()
            seen["tool_calls"] = AgentToolCall.objects.filter(turn=row).count()
        if decision is not None:
            AgentTurn.objects.filter(pk=row.pk).update(
                pending_relay={"go": decision}, cancel_requested=True
            )

    monkeypatch.setattr(hold, "_pause", watch)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0 if decision is None else 2.0)
    engine.rounds = [
        m.call("read_list", {"name": MARKER}),
        m.say(f"Your list {MARKER} is empty."),
    ]
    events = events_of(turn(auth_client, f"read my {MARKER} list", go=False))
    assert MARKER in str(of(events, "sentence")), "the live answer streamed"
    if decision is not None:
        assert seen == {"transcript": "", "checkpoints": 0, "tool_calls": 0}
    row = AgentTurn.objects.get()
    assert row.status == "cancelled" and row.transcript == "" and row.history == []
    from agents.models import AgentCheckpoint

    assert not AgentCheckpoint.objects.filter(turn=row).exists()
    _no_marker_anywhere(caplog)


def test_a_go_writes_what_waited(auth_client, engine, phone):
    from agents.models import AgentCheckpoint

    phone.decision = hold.GO
    engine.rounds = [m.call("read_list", {}), m.call(*WRITE), m.say("Made it.")]
    events_of(turn(auth_client, "make me an errands list", go=False))
    row = AgentTurn.objects.get()
    assert row.transcript == "make me an errands list" and row.status == "done"
    assert AgentCheckpoint.objects.filter(turn=row).exists()
    assert AgentToolCall.objects.filter(turn=row, tool="read_list").exists()


def test_a_read_that_leaves_the_engine_waits_for_the_go(auth_client, engine, phone, monkeypatch):
    from agents.legion import gateway
    from engine_mcp.tools import ok

    ran = []

    def fake(request, tool, args):
        ran.append(tool.name)
        return ok("Invented result.")

    monkeypatch.setattr(gateway, "run_engine_tool", fake)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call("web_search", {"query": "invented ferry"}), m.say("Ask again.")]
    events = events_of(turn(auth_client, "search the invented ferry", go=False))
    assert ran == [] and of(events, "tool")[0]["guard"] == "cancelled"
    phone.decision = hold.GO
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 2.0)
    engine.rounds = [m.call("web_search", {"query": "invented ferry"}), m.say("Noon.")]
    events_of(turn(auth_client, "search the invented ferry", go=False))
    assert ran == ["web_search"]


def test_an_engine_local_read_never_waits(auth_client, engine, phone, monkeypatch):
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call("read_list", {}), m.say("Empty.")]
    events = events_of(turn(auth_client, "what is on my lists", go=False))
    assert of(events, "tool")[0]["ok"] is True


def _stream_setup(monkeypatch):
    from agents.legion.flags import STREAM_STT_ENV
    from tests.test_engine_voice_live_stt import DONE, FakeSocket, _final

    monkeypatch.setenv(STREAM_STT_ENV, "on")
    monkeypatch.setattr(
        "agents.voice.streaming.socket_for",
        lambda key: FakeSocket(after_end=[_final("Make me an errands list."), DONE]),
    )
    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    cache.clear()


def test_on_the_stream_route_an_absent_go_holds(auth_client, engine, monkeypatch):
    from tests.test_engine_voice_stream import SECOND, audio, end, meta

    _stream_setup(monkeypatch)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    body = meta(speak=False) + audio(SECOND) + end(len(SECOND))
    url = "/api/agents/turn/stream"
    events = events_of(auth_client.post(url, body, content_type="application/octet-stream"))
    assert _wrote() == 0 and of(events, "tool")[0]["guard"] == "cancelled"


def test_on_the_form_route_an_absent_go_holds_a_clip_but_not_a_transcript(
    auth_client, engine, monkeypatch
):
    from django.core.files.uploadedfile import SimpleUploadedFile

    from tests.test_engine_voice_turn import _wav

    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    clip = {"audio": SimpleUploadedFile("u.wav", _wav(), "audio/wav"), "speak": "false"}
    events_of(auth_client.post("/api/agents/turn", clip, format="multipart"))
    assert _wrote() == 0
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events_of(turn(auth_client))
    assert _wrote() == 1


def test_a_go_after_the_timeout_is_turn_over(auth_client, engine, phone, monkeypatch):
    monkeypatch.setattr(hold, "HOLD_TIMEOUT_S", 0.0)
    engine.rounds = [m.call(*WRITE), m.say("Made it.")]
    events = events_of(turn(auth_client, go=False))
    late = auth_client.post(f"/api/agents/turn/{events[0][1]['turn_id']}/go")
    assert late.status_code == 409 and late.data["code"] == "turn_over"


def test_the_stream_route_holds_the_conversation_too(
    auth_client, engine, other_session, monkeypatch
):
    from agents import turn_locks
    from agents.voice import streaming
    from assistant import turn_slots
    from tests.test_engine_voice_stream import utterance

    _stream_setup(monkeypatch)
    engine.rounds = [m.say("Hello.")]
    first = events_of(turn(auth_client, "hello"))
    conversation = first[0][1]["conversation_id"]
    monkeypatch.setattr(turn_locks, "WAIT_S", 0.1)
    key = turn_slots._key(f"conversation:{conversation}")
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_try_advisory_lock(%s, %s)", [streaming.STREAM_LOCK_NS, key])
    body = utterance(conversation_id=conversation, speak=False)
    busy = auth_client.post(
        "/api/agents/turn/stream", body, content_type="application/octet-stream"
    )
    assert busy.status_code == 409 and busy.data["code"] == "stream_busy"
    with other_session.cursor() as cur:
        cur.execute("SELECT pg_advisory_unlock(%s, %s)", [streaming.STREAM_LOCK_NS, key])


def test_the_lists_hold_at_least_todays_words_and_classes():
    """A snapshot of the MINIMUM set: removing a word or class from tool_classes.json fails here;
    adding one is a deliberate edit of this test too."""
    lists = json.loads(relay_module().CLASSES_FILE.read_text(encoding="utf-8"))
    minimum = {
        "plain_classes": {"device", "household", "place", "vehicle"},
        "outside_classes": {
            "calendar",
            "camera",
            "clipboard",
            "contacts",
            "files",
            "notifications",
            "screen_text",
            "web",
        },
        "mail_class_names": {
            "ask_mail",
            "email",
            "flight_status",
            "get_sitrep",
            "gmail",
            "read_mail",
            "search_mail",
            "track_package",
        },
        "mail_name_words": {
            "chat",
            "dm",
            "dms",
            "email",
            "gmail",
            "imessage",
            "inbox",
            "mail",
            "message",
            "messages",
            "mms",
            "signal",
            "sms",
            "telegram",
            "whatsapp",
        },
        "outside_name_words": {
            "agenda",
            "browser",
            "calendar",
            "call_log",
            "caller",
            "callers",
            "camera",
            "clipboard",
            "contact",
            "contacts",
            "feed",
            "file",
            "files",
            "invite",
            "invites",
            "look",
            "news",
            "notification",
            "notifications",
            "ocr",
            "page",
            "pages",
            "photo",
            "photos",
            "screen_text",
            "search",
            "web",
        },
        "outside_actions": {
            "agenda",
            "call_log",
            "calendar",
            "caller_id",
            "get_agenda",
            "invites",
            "nearby",
            "place_search",
            "read_calendar",
            "recent_calls",
            "search_places",
            "who_called",
        },
        "engine_tools_leaving_engine": {
            "check_conditions",
            "github_status",
            "vehicle_recalls",
            "web_search",
        },
    }
    for key, words in minimum.items():
        assert words <= set(lists[key]), (key, sorted(words - set(lists[key])))
    # The plain classes must not grow into outside ones by accident.
    assert set(lists["plain_classes"]) <= minimum["plain_classes"]
    assert lists["max_calls_per_round"] <= 4


def relay_module():
    from agents.legion import relay

    return relay


def test_a_missing_or_broken_lists_file_fails_closed_for_the_relay_only(tmp_path, monkeypatch):
    relay = relay_module()
    for content in (None, "{not json", json.dumps({"plain_classes": []})):
        path = tmp_path / "tool_classes.json"
        if content is None:
            path.unlink(missing_ok=True)
        else:
            path.write_text(content, encoding="utf-8")
        monkeypatch.setattr(relay, "CLASSES_FILE", path)
        closed = relay._load()
        assert closed["plain_classes"] == [] and closed["outside_classes"] == []
        assert closed["engine_tools_leaving_engine"] is None


def test_a_head_unit_sends_no_client_facts(auth_client, engine):
    from tests.test_headunit_signin import _paired, unit_client

    _id, raw = _paired(auth_client)
    body = {"transcript": "hello", "client_facts": {"language": "Spanish"}}
    response = unit_client(raw).post("/api/agents/turn", body, format="json")
    assert response.status_code == 403 and response.data["code"] == "headunit_client_facts"


def test_a_repeated_heard_until_changes_nothing_more(auth_client, engine):
    engine.rounds = [m.say("The first part. The second part he never heard.")]
    first = events_of(turn(auth_client, "tell me two things"))
    turn_id = first[0][1]["turn_id"]
    conversation = first[0][1]["conversation_id"]
    facts = {"heard_until": {"turn_id": turn_id, "chars": len("The first part.")}}
    for _ in range(2):
        engine.rounds = [m.say("Go on.")]
        events_of(turn(auth_client, "wait", conversation_id=conversation, client_facts=facts))
    history = json.dumps(AgentTurn.objects.get(pk=turn_id).history)
    assert history.count("He cut in here") == 1 and "The first part." in history
