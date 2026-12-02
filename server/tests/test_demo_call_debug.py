"""The live debug and audit panel's feed (ticket 522, `demo/call_debug.py`,
`demo/call_debug_views.py`): the record parsed into turns, the one extra record line a turn writes,
and the door's fence. A recruiter's visit runs in its own throwaway household, so what the panel
shows is what the record still holds after #475: tool names, outcomes, times, the visitor's own
words and the turn numbers. Every fixture below is the real post-#475 shape, written by the
record's own writers where there is one."""

# ruff: noqa: F811 - the fixtures are imported from the cascade tests
from __future__ import annotations

import gzip
import json
import uuid
from datetime import UTC, datetime, timedelta

import pytest
from django.utils import timezone

from agents.runtime.model import FakeModel, call, say
from demo import call_debug
from demo.models import DemoVisit
from devicelogs import web_conversation
from devicelogs.models import DEVICE_LABEL_WEB, REASON_CONVERSATION, DeviceLog
from household.models import Household, HouseholdMember, User
from tests.test_assistant_cascade import (  # noqa: F401 - fixtures
    _clean,
    _events,
    _of,
    _post,
    engine,
    member,
    visitor,
    visitor_user,
)
from tests.test_recruiter import _recruiter_browser, _visitor_token

URL = "/api/demo/call-debug"
NOW = datetime(2026, 12, 1, 9, 0, 0, tzinfo=UTC)


def _at(seconds: float) -> datetime:
    return NOW + timedelta(seconds=seconds)


def _l(seconds: float, tid: int, tag: str, msg: str) -> str:
    return web_conversation.line(_at(seconds), tid, tag, msg)


TIMING = (
    "cascade_turn status=done spoken=true audio_ms=2100 stt_ms=410 stt_prompt_tokens=40 "
    "stt_output_tokens=6 rounds=2 tools=1 model_ms=1500 prompt_tokens=900 cached_tokens=600 "
    "output_tokens=60 first_sentence_ms=1200 sentences=2 verbatim=0 money_dropped=1 unbacked=1 "
    "filler=1 tts_first_audio_ms=1700 tts_ms=900 tts_audio_ms=3000 tts_prompt_tokens=20 "
    "tts_output_tokens=90 tts_failed=0 turn_ms=2600 ack=1 filler_ms=300 first_sound_ms=350"
)
DEBUG = {
    "model": "gemini-x",
    "rounds": [
        {"model": "gemini-x", "first_token_ms": 520, "total_ms": 800, "prompt_tokens": 450},
        {"model": "gemini-x", "first_token_ms": 300, "total_ms": 700, "prompt_tokens": 450},
    ],
    "guards": {"money_dropped": 1, "unbacked": 1},
    "fillers": {"ack": 1, "ack_ms": 120, "filler_ms": 300, "filler_line": "One moment."},
    "tokens": {"prompt": 900, "cached": 600, "output": 60},
    "model_ms": 1500,
}


def _record() -> str:
    tool_args = {"sku": "LP-PK40"}
    tool = web_conversation.tool_lines(
        call_id="c1",
        name="shop_find",
        args=tool_args,
        started=_at(2.0),
        ended=_at(2.4),
        success=True,
        outcome="ok",
        text="The daypack is $89.00.",
    )
    refused = web_conversation.tool_lines(
        call_id="c2",
        name="read_records",
        args={"table": "vehicles"},
        started=_at(2.5),
        ended=_at(2.51),
        success=False,
        outcome="refused",
        text="Not available here.",
    )
    lines = [
        _l(0, 2, "LIVE_AUDIT", "session_start model=gemini-x async_set=none"),
        _l(1, 2, "LIVE_AUDIT", 'user final=true text="Do you have a daypack?"'),
        *[text for _, text in tool],
        *[text for _, text in refused],
        _l(2.6, 1, "LIVE_LATENCY", "reply_ms=1300"),
        _l(2.7, 1, "LIVE_LATENCY", "first_audio_ms=900"),
        web_conversation.engine_assistant_line(_at(3), "We have the 40 litre pack.")[1],
        _l(3, 2, "LIVE_AUDIT", "turn_debug json=" + json.dumps(DEBUG, separators=(",", ":"))),
        _l(3, 2, "LIVE_LATENCY", TIMING),
        _l(4, 1, "LIVE_AUDIT", "interrupted source=tap"),
        _l(5, 2, "LIVE_AUDIT", 'user final=true typed=true text="And a stove?"'),
        _l(5.5, 2, "LIVE_AUDIT", "tool_call id=c3 name=shop_find async=false"),
    ]
    return "\n".join(lines) + "\n"


# ---- the parser (no database) ------------------------------------------------------------


def test_the_record_parses_into_turns_with_stages_tools_guards_and_fillers():
    parsed = call_debug.parse(_record())
    assert parsed["model"] == "gemini-x"
    (turn,) = parsed["turns"]
    assert turn["heard"] == "Do you have a daypack?" and turn["heard_typed"] is False
    assert turn["said_chars"] == len("We have the 40 litre pack.") and "said" not in turn
    stages = turn["stages"]
    assert stages["stt_ms"] == 410 and stages["first_sound_ms"] == 350
    assert stages["model_first_token_ms"] == 520 and stages["model_total_ms"] == 1500
    assert stages["tts_first_audio_ms"] == 1700 and stages["turn_ms"] == 2600
    assert turn["browser"] == {"reply_ms": 1300, "first_audio_ms": 900}
    assert turn["tokens"] == {"prompt": 900, "cached": 600, "output": 60}
    assert len(turn["rounds"]) == 2 and "est_cost_usd" not in turn
    first, second = turn["tools"]
    assert first["name"] == "shop_find"
    assert "args" not in first and "result" not in first
    assert first["ok"] is True and first["outcome"] == "ok" and first["ms"] == 400
    assert first["source"] == "shop" and "invented" in first["source_words"]
    assert second["refused"] is True and second["ok"] is False and second["outcome"] == "refused"
    assert {g["name"] for g in turn["guards"]} == {"money_dropped", "unbacked"}
    assert [f["kind"] for f in turn["fillers"]] == ["acknowledgement", "lookup line"]


def test_a_turn_still_running_is_shown_as_in_flight_and_an_end_is_a_reason():
    parsed = call_debug.parse(_record())
    flight = parsed["in_flight"]
    assert flight["heard"] == "And a stove?" and flight["heard_typed"] is True
    assert [t["name"] for t in flight["tools"]] == ["shop_find"] and flight["tools"][0][
        "ok"
    ] is None
    assert parsed["end_reason"] is None
    ended = call_debug.parse(
        _record() + _l(9, 1, "LIVE_AUDIT", 'session_end reason="visitor_closed"') + "\n"
    )
    assert ended["end_reason"] == "visitor_closed"
    assert any(e["kind"] == "interrupted" and "tap" in e["detail"] for e in ended["events"])


def test_the_debug_line_is_numbers_and_names_and_cannot_be_read_as_another_line():
    timings = {
        "_rounds": [{"model": "m", "first_token_ms": 5, "total_ms": 9, "prompt_tokens": 3}],
        "money_dropped": 2,
        "ack": 1,
        "ack_ms": 80,
        "prompt_tokens": 1000,
        "output_tokens": 50,
    }
    _, text = call_debug.debug_line(NOW, timings, model="m")
    # The record's own readers key on these substrings: a debug line must trip neither.
    assert "cascade_turn status=" not in text and "interrupted source=" not in text
    assert " tool_result id=" not in text
    payload = json.loads(text.split("turn_debug json=", 1)[1])
    assert payload["guards"] == {"money_dropped": 2}
    assert payload["rounds"] == [
        {"model": "m", "first_token_ms": 5, "total_ms": 9, "prompt_tokens": 3}
    ]
    assert "est_cost_usd" not in payload
    # Counted from the rounds, so a round asked after the loop (ask-again) is in the totals.
    assert payload["tokens"] == {"prompt": 3, "cached": 0, "output": 0}
    # It is not a history line and does not count as an utterance.
    assert web_conversation._ENGINE_USER.match(text) is None


# ---- the door ----------------------------------------------------------------------------


def _row(user, body: str, *, visitor_row=True) -> DeviceLog:
    raw = body.encode()
    return DeviceLog.objects.create(
        user=user,
        household=None if visitor_row else Household.objects.filter(members__user=user).first(),
        demo_visitor=visitor_row,
        batch_id=uuid.uuid4(),
        device_label=DEVICE_LABEL_WEB,
        reason=REASON_CONVERSATION,
        window_start=_at(0),
        window_end=_at(5),
        line_count=len(body.splitlines()),
        raw_bytes=len(raw),
        body_gz=gzip.compress(raw),
    )


@pytest.fixture
def other_visitor(db):
    demo = Household.objects.create(name="Demo visit other", is_demo_visit=True)
    user = User.objects.create_user(email="visitor-other@demo.invalid", first_name="Lee")
    user.set_unusable_password()
    user.save()
    HouseholdMember.objects.create(user=user, household=demo, role=HouseholdMember.RECRUITER)
    token, _raw = _visitor_token(user)
    return user, _recruiter_browser(user, token)


@pytest.mark.django_db
def test_no_conversation_yet_says_none(visitor):
    response = visitor.get(URL)
    assert response.status_code == 200 and response.data["state"] == "none"


@pytest.mark.django_db
def test_a_visitor_reads_its_own_conversation_parsed(visitor, visitor_user):
    row = _row(visitor_user, _record())
    data = visitor.get(URL).data
    assert data["state"] == "ok" and data["conversation_id"] == str(row.batch_id)
    assert data["open"] is True and data["route"] and data["not_measured"]
    assert data["totals"]["tool_calls"] == 2 and data["totals"]["refusals"] == 1
    assert data["turns"][0]["tools"][1]["refused"] is True
    assert "cost_note" not in data and "est_cost_usd" not in data["totals"]
    assert "est_cost_usd" not in json.dumps(data)


@pytest.mark.django_db
def test_an_unchanged_record_answers_unchanged_without_its_body(visitor, visitor_user):
    _row(visitor_user, _record())
    cursor = visitor.get(URL).data["cursor"]
    again = visitor.get(URL, {"since": cursor}).data
    assert again == {"state": "unchanged", "cursor": cursor}
    # A grown record is read again.
    DeviceLog.objects.filter(user=visitor_user).update(line_count=99)
    assert visitor.get(URL, {"since": cursor}).data["state"] == "ok"


@pytest.mark.django_db
def test_another_visits_events_are_never_returned(visitor, visitor_user, other_visitor):
    other_user, other_client = other_visitor
    mine = _row(visitor_user, _record())
    theirs_body = _record().replace("Do you have a daypack?", "Secret other visitor words")
    theirs = _row(other_user, theirs_body)
    mine_data = visitor.get(URL).data
    assert mine_data["conversation_id"] == str(mine.batch_id)
    assert "Secret other visitor words" not in json.dumps(mine_data)
    their_data = other_client.get(URL).data
    assert their_data["conversation_id"] == str(theirs.batch_id)
    assert "Do you have a daypack?" not in json.dumps(their_data)
    # There is no id to ask for: a conversation id in the query changes nothing.
    pointed = visitor.get(
        URL, {"conversation_id": str(theirs.batch_id), "id": str(theirs.batch_id)}
    )
    assert pointed.data["conversation_id"] == str(mine.batch_id)


@pytest.mark.django_db
def test_a_member_and_a_signed_out_caller_are_refused(member, visitor_user, client):
    _row(visitor_user, _record())
    assert member.get(URL).status_code == 403
    assert client.get(URL).status_code in (401, 403)


@pytest.mark.django_db
def test_a_members_conversation_is_never_shown_even_to_a_visitor(visitor, member, household_user):
    _row(household_user, _record(), visitor_row=False)
    assert visitor.get(URL).data["state"] == "none"


@pytest.fixture
def visit(visitor_user):
    return DemoVisit.objects.create(
        user=visitor_user,
        household=visitor_user.household,
        ref="acme",
        expires_at=timezone.now() + timedelta(hours=2),
    )


@pytest.mark.django_db
def test_a_real_turn_writes_the_debug_line_and_the_panel_reads_it(visitor, visit, engine):
    visit.scenario = "shop"
    visit.save(update_fields=["scenario"])
    engine.model = FakeModel(
        [call("read_records", {"table": "vehicles"}), say("Sorry about that.")]
    )
    events = _events(_post(visitor, text="Show my cars"))
    conversation = _of(events, "turn")[0]["conversation_id"]
    data = visitor.get(URL).data
    assert data["conversation_id"] == conversation
    turn = data["turns"][-1]
    assert turn["model"] and turn["rounds"], "the turn_debug line carried the model rounds"
    assert turn["tools"][0]["name"] == "read_records" and turn["tools"][0]["refused"] is True
    assert "est_cost_usd" not in turn


@pytest.mark.django_db
def test_a_members_turn_writes_no_debug_line(member, engine):
    engine.model = FakeModel([say("Nothing is on today.")])
    events = _events(_post(member, text="What's on today?"))
    conversation = _of(events, "turn")[0]["conversation_id"]
    body = gzip.decompress(bytes(DeviceLog.objects.get(batch_id=conversation).body_gz)).decode()
    assert "turn_debug" not in body and "cascade_turn status=" in body


def test_a_tool_is_labelled_by_where_its_data_comes_from():
    assert call_debug._source("shop_find") == "shop"
    assert call_debug._source("read_records") == "household"
    assert call_debug._source("about_kevin") == "profile"
    assert call_debug._source("vehicle_recalls") == "public"
    assert "real, not invented" in call_debug.SOURCE_WORDS["public"]
    assert call_debug._source("show_resume") == "profile"
    assert "not invented" in call_debug.SOURCE_WORDS["profile"]
    assert "invented" in call_debug.SOURCE_WORDS["shop"]


@pytest.mark.django_db
def test_an_unchanged_poll_never_reads_the_body(visitor, visitor_user, monkeypatch):
    from django.db import connection
    from django.test.utils import CaptureQueriesContext

    _row(visitor_user, _record())
    cursor = visitor.get(URL).data["cursor"]

    def boom(*args, **kwargs):
        raise AssertionError("the body was inflated on an unchanged poll")

    monkeypatch.setattr("devicelogs.views.inflate_capped", boom)
    with CaptureQueriesContext(connection) as queries:
        data = visitor.get(URL, {"since": cursor}).data
    assert data["state"] == "unchanged"
    assert not [q for q in queries if "body_gz" in q["sql"]]
    assert not [q for q in queries if q["sql"].lstrip().upper().startswith(("UPDATE", "INSERT"))]


def test_the_fixture_is_the_real_post_475_shape():
    """The record's own writers drop arguments, replies and the assistant's words; the fixture is
    made from them, so the parser is tested against what is stored, not against an old format."""
    body = _record()
    assert "args=" not in body and "response=" not in body
    assert "We have the 40 litre pack" not in body and "$89.00" not in body
    assert "kept=false chars=" in body and "outcome=refused" in body


def test_a_barge_in_cut_is_listed_with_its_source_and_no_reaction_time_is_invented():
    body = _record() + _l(6, 1, "LIVE_AUDIT", "interrupted source=barge_in") + "\n"
    parsed = call_debug.parse(body)
    assert {"at": "12-01 09:00:06.000", "kind": "interrupted", "detail": "source: barge_in"} in (
        parsed["events"]
    )
    assert not any("switched off" in note for note in call_debug.NOT_MEASURED)
    assert not any("reaction" in note for note in call_debug.NOT_MEASURED)
