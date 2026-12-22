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

import pytest
from django.core.cache import cache

from agents.legion import hold
from agents.models import AgentConversation, AgentToolCall, AgentTurn

pytestmark = pytest.mark.django_db

WRITE = ("create_checklist", {"name": "Invented errands"})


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


# ---- G2: speak false ----------------------------------------------------------------------------


# ---- G3: client facts ---------------------------------------------------------------------------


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


# ---- the brain, working kinds -------------------------------------------------------------------


# ---- contract v2 additions (review of the phone client, 1121) ---------------------------------


@pytest.fixture
def other_session():
    from django.db import connections

    conn = connections.create_connection("default")
    yield conn
    conn.close()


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


def _his(conversation):
    from types import SimpleNamespace

    return SimpleNamespace(user=AgentConversation.objects.get(pk=conversation).owner_user)


def _advisory(session, ns, key, take=True) -> bool:
    call = "pg_try_advisory_lock" if take else "pg_advisory_unlock"
    with session.cursor() as cur:
        cur.execute(f"SELECT {call}(%s, %s)", [ns, key])
        return bool(cur.fetchone()[0])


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


