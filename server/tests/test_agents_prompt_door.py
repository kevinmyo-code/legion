"""Sprint 3b T5 PR1: `POST /api/agents/turn` with a prompt kind (`greeting`, `check_in`,
`proactive`, `opener`): who may post one, its shape, its rate, the night fence, what comes back,
and the attach answer's `kinds`. Google is never called (`FakeModel`, a fake speech). Invented."""

# ruff: noqa: F811 - a fixture imported from another module is named again as the test's argument
from __future__ import annotations

import pytest
from django.core.cache import cache
from django.core.files.uploadedfile import SimpleUploadedFile
from django.utils import timezone

from agents import views
from agents.legion import kinds
from agents.models import AgentTurn
from agents.runtime import model as m
from tests.test_agents_prompt_kinds import CHECK_IN, QUESTION, RAISE
from tests.test_engine_voice_turn import FakeSpeech, _events, _wav, engine  # noqa: F401
from tests.test_headunit_signin import UNIT, _mint, unit_client

pytestmark = pytest.mark.django_db


@pytest.fixture(autouse=True)
def _fresh_throttles():
    cache.clear()
    yield
    cache.clear()


def _offset_for_local_hour(hour: int) -> int:
    """A UTC offset (minutes) under which it is `hour` o'clock now."""
    now = timezone.now()
    minutes = ((hour - now.hour) * 60 - now.minute) % 1440
    return minutes if minutes <= 840 else minutes - 1440


def _post(client, kind, **fields):
    return client.post("/api/agents/turn", {"kind": kind, **fields}, format="json")


def _noon():
    return {"utc_offset_minutes": _offset_for_local_hour(12)}


def _untouched(engine):
    assert engine.models == [] and engine.speech.transcribed == []
    assert not AgentTurn.objects.exists()


# ---- each kind is answered, and spoken --------------------------------------------------------


def test_a_check_in_is_composed_said_and_spoken(auth_client, engine):
    engine.rounds = [m.say(QUESTION)]
    engine.speech = FakeSpeech()
    events = _events(_post(auth_client, "check_in", check_in=CHECK_IN, client_facts=_noon()))
    kinds_seen = [k for k, _ in events]
    assert kinds_seen[0] == "turn" and "heard" not in kinds_seen and kinds_seen[-1] == "done"
    assert [d["text"] for k, d in events if k == "sentence"] == [QUESTION]
    assert any(k == "audio" for k in kinds_seen)  # a prompt kind is spoken by default
    done = events[-1][1]
    assert done["status"] == "done" and done["kind"] == "check_in" and done["question"] is True
    turn = AgentTurn.objects.get()
    assert turn.transcript == "" and turn.route_reason == "check_in"
    assert engine.speech.transcribed == []  # there was no clip


def test_a_proactive_raise_with_speak_false_is_text_only(auth_client, engine):
    engine.rounds = [m.say("The plumber reminder is due.")]
    events = _events(
        _post(auth_client, "proactive", **{"raise": RAISE}, speak=False, client_facts=_noon())
    )
    assert not any(k == "audio" for k, _ in events) and events[-1][1]["kind"] == "proactive"


def test_a_dropped_line_is_a_done_with_a_reason_and_nothing_said(auth_client, engine):
    engine.rounds = [m.say("Welcome back, it has been a while.")]
    events = _events(_post(auth_client, "check_in", check_in=CHECK_IN, client_facts=_noon()))
    assert not any(k in ("sentence", "audio") for k, _ in events)
    done = events[-1][1]
    assert done["status"] == "dropped" and done["reason"] == "compulsion_absence"
    assert engine.speech.spoken == []


def test_a_brief_opener_needs_no_facts_and_runs_its_reads(auth_client, engine):
    engine.rounds = [m.say("A quiz on Friday.")]
    events = _events(_post(auth_client, "opener", opener={"name": "brief"}, client_facts=_noon()))
    tools = [d["name"] for k, d in events if k == "tool"]
    assert tools == ["brief_latest", "list_events", "check_conditions"]
    assert events[-1][1]["status"] == "done"


# ---- shape ---------------------------------------------------------------------------------


@pytest.mark.parametrize("kind", kinds.PROMPT_KINDS)
def test_a_prompt_kind_never_carries_his_words(auth_client, engine, kind):
    for fields in (
        {"transcript": "i feel hopeless"},
        {"text": "say this"},
        {"audio": SimpleUploadedFile("u.wav", _wav(), "audio/wav")},
    ):
        response = auth_client.post(
            "/api/agents/turn", {"kind": kind, **fields}, format="multipart"
        )
        assert response.status_code == 400 and response.data["code"] == "bad_request", fields
        assert "no `audio`, `transcript` or `text`" in response.data["detail"]
    _untouched(engine)


def test_a_prompt_kind_takes_only_its_own_payload(auth_client, engine):
    response = _post(auth_client, "check_in", check_in=CHECK_IN, **{"raise": RAISE})
    assert response.status_code == 400 and response.data["code"] == "bad_request"
    _untouched(engine)


@pytest.mark.parametrize(
    "kind, field, payload",
    [
        ("check_in", "check_in", {**CHECK_IN, "facts": " "}),
        ("proactive", "raise", {**RAISE, "facts": ""}),
        ("opener", "opener", {"name": "startup"}),
    ],
)
def test_blank_facts_are_400_no_facts_before_any_model(auth_client, engine, kind, field, payload):
    response = _post(auth_client, kind, **{field: payload}, client_facts=_noon())
    assert response.status_code == 400 and response.data["code"] == "no_facts"
    assert "Nothing was said" in response.data["detail"]
    _untouched(engine)


def test_a_prompt_kind_with_no_payload_is_a_bad_request(auth_client, engine):
    for kind in ("check_in", "proactive", "opener"):
        response = _post(auth_client, kind)
        assert response.status_code == 400 and response.data["code"] == "bad_request", kind
    _untouched(engine)


# ---- who ----------------------------------------------------------------------------------


def test_a_head_unit_is_refused_every_prompt_kind(auth_client, engine):
    paired = _mint(auth_client, UNIT)
    unit = unit_client(paired.data["token"])
    for kind, field, payload in (
        ("greeting", "greeting", {}),
        ("check_in", "check_in", CHECK_IN),
        ("proactive", "raise", RAISE),
        ("opener", "opener", {"name": "brief"}),
    ):
        response = _post(unit, kind, **{field: payload})
        assert response.status_code == 403 and response.data["code"] == "headunit_prompt", kind
    _untouched(engine)


def test_a_recruiter_visit_is_refused_every_prompt_kind(auth_client, engine, monkeypatch):
    from agents import prompt_door

    monkeypatch.setattr(prompt_door, "is_recruiter", lambda user: True)
    response = _post(auth_client, "greeting", greeting={})
    assert response.status_code == 403 and response.data["code"] == "recruiter_prompt"
    _untouched(engine)


# ---- rate and night ------------------------------------------------------------------------


def test_prompt_kinds_have_their_own_rate(auth_client, engine, monkeypatch):
    monkeypatch.setattr(views.AgentPromptThrottle, "rate", "1/min")
    engine.rounds = [m.say(QUESTION)]
    first = _post(auth_client, "check_in", check_in=CHECK_IN, client_facts=_noon())
    _events(first)
    second = _post(auth_client, "check_in", check_in=CHECK_IN, client_facts=_noon())
    assert second.status_code == 429 and second.data["code"] == "throttled"
    # A throttled post answers at the door: no row, so nothing a reader could mistake for a turn.
    assert AgentTurn.objects.count() == 1
    # A turn of his is not counted against it.
    engine.rounds = [m.say("Nothing on today.")]
    assert _post(auth_client, "user", transcript="what is on today").status_code == 200


def test_the_night_fence_is_409_for_a_raise_and_a_check_in(auth_client, engine):
    night = {"utc_offset_minutes": _offset_for_local_hour(23)}
    for kind, field, payload in (
        ("proactive", "raise", RAISE),
        ("check_in", "check_in", CHECK_IN),
    ):
        response = _post(auth_client, kind, **{field: payload}, client_facts=night)
        assert response.status_code == 409 and response.data["code"] == "quiet_hours", kind
    _untouched(engine)


def test_a_safety_raise_a_flagged_raise_and_a_greeting_pass_the_night_fence(auth_client, engine):
    night = {"utc_offset_minutes": _offset_for_local_hour(3)}
    sends = (
        ("proactive", "raise", {**RAISE, "category": "safety"}),
        ("proactive", "raise", {**RAISE, "exempt_from_quiet_hours": True}),
        ("greeting", "greeting", {}),
    )
    for kind, field, payload in sends:
        engine.rounds = [m.say("Plumber.")] if kind != "greeting" else [m.say("Hello, quiet one.")]
        response = _post(auth_client, kind, **{field: payload}, client_facts=night)
        assert _events(response)[-1][1]["status"] in ("done", "dropped"), (kind, payload)


def test_with_no_clock_known_the_engine_does_not_fence(auth_client, engine, household_a):
    household_a.timezone = None
    household_a.save(update_fields=["timezone"])
    engine.rounds = [m.say(QUESTION)]
    response = _post(auth_client, "check_in", check_in=CHECK_IN)
    assert _events(response)[-1][1]["status"] == "done"


def test_the_household_zone_is_the_clock_when_the_device_sent_none(
    auth_client, engine, household_a
):
    # An hour in the household's own zone, whatever zone that is: pick the zone's night.
    from household import timezones

    household_a.timezone = "America/Chicago"
    household_a.save(update_fields=["timezone"])
    local_hour = timezone.now().astimezone(timezones.zone_named("America/Chicago")).hour
    night = local_hour >= 22 or local_hour < 7
    engine.rounds = [m.say("Plumber.")]
    response = _post(auth_client, "proactive", **{"raise": RAISE})
    if night:
        assert response.status_code == 409
    else:
        assert _events(response)[-1][1]["status"] in ("done", "dropped")


# ---- the attach answer -----------------------------------------------------------------------


def test_the_attach_answer_lists_the_kinds_the_engine_builds(auth_client, monkeypatch):
    from tests.test_agents_limb_api import _manifest

    monkeypatch.setenv("LEGION_AGENTS_TURN", "on")
    response = auth_client.post("/api/agents/limb", _manifest(), format="json")
    assert response.status_code == 200, response.data
    assert response.data["kinds"] == ["user", "say", "greeting", "check_in", "proactive", "opener"]
