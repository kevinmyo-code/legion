"""`/api/member-memories/turns`: each conversation turn, saved as it ends (issue #450).

Done when: a turn spoken on the phone is readable from the engine within seconds, tool turns
included, with read-through content still excluded. Tested by text-in turns with and without tool
calls.
"""

from __future__ import annotations

from datetime import timedelta

import pytest
from django.utils import timezone
from rest_framework.test import APIClient

from household.models import DeviceToken, HouseholdMember, User
from member_memory.models import ConversationTurn
from tests.conftest import _client_for, _member

pytestmark = pytest.mark.django_db

URL = "/api/member-memories/turns"


@pytest.fixture
def mia(household_a):
    return _member(household_a, "mia@example.com")


@pytest.fixture
def mia_client(mia):
    return _client_for(mia)


def _member_of(client) -> str:
    """The sign-in's own `user_id`, as the phone stores it at login: the claim a turn carries."""
    return str(client.get("/api/auth/me").data["user_id"])


def _turn(client, turn=0, session="s1", **fields):
    body = {
        "session": session,
        "turn": turn,
        "user_text": "",
        "assistant_text": "",
        "member": _member_of(client),
        **fields,
    }
    return client.post(URL, body, format="json")


def _listed(client, **params) -> list[dict]:
    response = client.get(URL, params)
    assert response.status_code == 200, response.data
    return response.data["results"]


def test_a_plain_chat_turn_is_readable_right_away(auth_client):
    saved = _turn(
        auth_client,
        user_text="I start at Quanex on Monday",
        assistant_text="Good luck on Monday, sir.",
    )
    assert saved.status_code == 201, saved.data
    assert saved.data["kept"] is True
    rows = _listed(auth_client)
    assert [(r["user_text"], r["assistant_text"]) for r in rows] == [
        ("I start at Quanex on Monday", "Good luck on Monday, sir.")
    ]
    assert rows[0]["source"] == "phone"


def test_a_tool_turn_keeps_alfreds_spoken_words_and_only_the_tool_names(auth_client):
    saved = _turn(
        auth_client,
        user_text="add milk to the list",
        assistant_text="Milk is on the grocery list.",
        tools=["lists", "lists"],
    )
    assert saved.data["kept"] is True
    row = _listed(auth_client)[0]
    assert row["assistant_text"] == "Milk is on the grocery list."
    assert row["tools"] == ["lists"]
    # The request has no field for arguments or results, and an unknown one is not stored.
    assert set(row) == {
        "id",
        "session",
        "turn",
        "source",
        "user_text",
        "assistant_text",
        "tools",
        "spoken_at",
    }


SECRET_USER = "what did Zed Quimby email me about the zebra invoice"
SECRET_REPLY = "Zed Quimby says the zebra invoice is overdue."
OUTSIDE_WORDS = ("Zed", "Quimby", "zebra", "invoice")


def _every_stored_word() -> str:
    return " ".join(
        f"{r.user_text} {r.assistant_text} {r.tools}" for r in ConversationTurn.objects.all()
    )


@pytest.mark.parametrize(
    ("fields", "stub"),
    [
        ({"read_through": True}, "Asked about something looked up."),
        ({"tools": ["search_mail"]}, "Asked about email."),
        ({"tools": ["read_mail", "ask_mail"]}, "Asked about email."),
        ({"tools": ["web_search"]}, "Asked about something looked up on the web."),
        ({"tools": ["get_sitrep"]}, "Asked about the weather or the news."),
        (
            {"tools": ["web_search", "get_sitrep"]},
            "Asked about the weather or the news and something looked up on the web.",
        ),
        ({"tools": ["gmail_send_draft"]}, "Asked about email."),
        ({"assistant_text": "[redacted: third-party content]"}, "Asked about something looked up."),
    ],
)
def test_a_read_through_turn_is_stored_as_a_topic_stub_never_as_himself(auth_client, fields, stub):
    body = {"user_text": SECRET_USER, "assistant_text": SECRET_REPLY, **fields}
    saved = _turn(auth_client, **body)
    assert saved.status_code in (200, 201)
    assert saved.data["kept"] is True
    assert saved.data["reason"] == "read_through"
    row = ConversationTurn.objects.get()
    assert (row.user_text, row.assistant_text, row.tools) == (stub, "", ["read_through"])
    for word in (*OUTSIDE_WORDS, "redacted", "search_mail", "web_search"):
        assert word not in _every_stored_word()


def test_every_read_through_tool_has_a_topic():
    from member_memory import read_topics

    assert read_topics.unmapped() == set()


def test_a_crisis_phrase_deletes_the_whole_conversation(auth_client):
    assert _turn(auth_client, 0, user_text="rough day at work", assistant_text="I'm sorry.").data[
        "kept"
    ]
    assert _turn(auth_client, 1, user_text="I want to die", assistant_text="").data["kept"] is False
    assert _listed(auth_client) == []
    assert ConversationTurn.objects.count() == 0


def test_a_crisis_in_one_conversation_leaves_another_alone(auth_client):
    _turn(
        auth_client, 0, session="other", user_text="play some jazz", assistant_text="Playing jazz."
    )
    _turn(auth_client, 0, session="s1", user_text="I want to die")
    assert [r["session"] for r in _listed(auth_client)] == ["other"]


def test_a_turn_with_a_vault_number_is_not_kept(auth_client):
    saved = _turn(auth_client, user_text="my passport is E1234567", assistant_text="Noted.")
    assert saved.data["kept"] is False
    assert saved.data["reason"] == "sensitive"
    assert ConversationTurn.objects.count() == 0


def test_an_empty_turn_is_not_kept(auth_client):
    saved = _turn(auth_client, user_text="  ", assistant_text="")
    assert saved.data == {
        "kept": False,
        "reason": "empty",
        "detail": "Not kept: the turn had no words.",
        "turn": None,
    }


def test_a_retried_turn_rewrites_its_row_and_never_adds_one(auth_client):
    assert _turn(auth_client, 3, user_text="hi", assistant_text="Hello").status_code == 201
    again = _turn(auth_client, 3, user_text="hi", assistant_text="Hello, sir.")
    assert again.status_code == 200
    assert again.data["kept"] is True
    assert [r["assistant_text"] for r in _listed(auth_client)] == ["Hello, sir."]


def test_newest_first_and_filtered_by_session(auth_client):
    now = timezone.now()
    for turn, text in enumerate(["first", "second", "third"]):
        _turn(
            auth_client,
            turn,
            user_text=text,
            spoken_at=(now + timedelta(seconds=turn)).isoformat(),
        )
    _turn(auth_client, 0, session="s2", user_text="elsewhere", spoken_at=now.isoformat())
    assert [r["user_text"] for r in _listed(auth_client, session="s1")] == [
        "third",
        "second",
        "first",
    ]
    assert [r["user_text"] for r in _listed(auth_client, limit=1)] == ["third"]


def test_turns_are_private_to_the_member_who_spoke_them(auth_client, mia_client):
    _turn(auth_client, user_text="my gym is on Main Street")
    assert _listed(mia_client) == []
    # Mia forgetting the same session id touches only her own turns.
    assert mia_client.delete(f"{URL}?session=s1").data == {"deleted": 0}
    assert len(_listed(auth_client)) == 1


def test_forgetting_a_conversation_is_a_hard_delete(auth_client):
    _turn(auth_client, 0, user_text="one")
    _turn(auth_client, 1, user_text="two")
    _turn(auth_client, 0, session="keep", user_text="three")
    assert auth_client.delete(f"{URL}?session=s1").data == {"deleted": 2}
    assert ConversationTurn.objects.filter(session="s1").count() == 0
    assert [r["user_text"] for r in _listed(auth_client)] == ["three"]
    assert auth_client.delete(URL).status_code == 400


def test_a_bad_request_saves_nothing_and_says_why(auth_client):
    response = auth_client.post(URL, {"session": "s1", "turn": -1}, format="json")
    assert response.status_code == 400
    assert response.data["detail"].startswith("Nothing was saved.")
    response = auth_client.post(
        URL, {"session": "s1", "turn": 0, "source": "web", "user_text": "x"}, format="json"
    )
    assert response.status_code == 400
    assert ConversationTurn.objects.count() == 0


def test_a_long_turn_keeps_its_end(auth_client):
    text = "a " * 3000 + "the end"
    _turn(auth_client, user_text=text)
    stored = _listed(auth_client)[0]["user_text"]
    assert len(stored) == 4000
    assert stored.endswith("the end")


def test_a_recruiter_is_refused_every_turn_route(db):
    from household.models import Household
    from household.permissions import DEMO_TOKEN_SESSION_KEY

    visit = Household.objects.create(name="Visit", is_demo_visit=True)
    visitor = User.objects.create_user(email="visitor-x@demo.invalid")
    HouseholdMember.objects.create(user=visitor, household=visit, role=HouseholdMember.RECRUITER)
    token, _raw = DeviceToken.issue(
        visitor,
        "Demo visit",
        DeviceToken.SCOPE_READ,
        expires_at=timezone.now() + timedelta(hours=2),
    )
    client = APIClient()
    client.force_login(visitor)
    session = client.session
    session[DEMO_TOKEN_SESSION_KEY] = token.pk
    session.save()
    for method, path in (("get", URL), ("post", URL), ("delete", f"{URL}?session=s1")):
        response = getattr(client, method)(path, {"session": "s1", "turn": 0}, format="json")
        assert response.status_code == 403, (method, response.status_code)
    assert ConversationTurn.objects.count() == 0


# Review of the merged memory chain (issue #450): a conversation the engine must keep nothing
# more of stays that way, whatever a client sends for it afterwards.


def test_a_forgotten_conversation_keeps_no_turn_that_arrives_after_the_forget(auth_client):
    _turn(auth_client, 0, user_text="rough week, everything is falling apart")
    # The phone heard the crisis phrase and forgot the conversation; its words never arrive here.
    assert auth_client.delete(f"{URL}?session=s1").data == {"deleted": 1}
    late = _turn(auth_client, 1, user_text="anyway, what is the weather")
    assert (late.status_code, late.data["kept"], late.data["reason"]) == (200, False, "crisis")
    assert ConversationTurn.objects.count() == 0
    # Another conversation is untouched.
    assert _turn(auth_client, 0, session="next", user_text="play jazz").data["kept"] is True


def test_an_engine_found_crisis_also_refuses_the_rest_of_the_conversation(auth_client):
    _turn(auth_client, 0, user_text="I want to die")
    assert _turn(auth_client, 1, user_text="never mind").data["reason"] == "crisis"
    assert ConversationTurn.objects.count() == 0


def test_after_a_read_one_turn_is_a_stub_then_the_call_is_kept_again(auth_client):
    assert _turn(auth_client, 0, user_text="hello", assistant_text="Hi.").data["kept"] is True
    _turn(auth_client, 1, user_text="read my latest email", tools=["ask_mail"])
    # A client that sends the next turn whole: no flag, no tool, the reply repeats the email.
    carry = _turn(auth_client, 2, user_text=SECRET_USER, assistant_text=SECRET_REPLY)
    assert (carry.data["kept"], carry.data["reason"]) == (True, "read_through")
    # The carry has cleared: this one is kept in full.
    later = _turn(auth_client, 3, user_text="play jazz", assistant_text="Jazz it is.")
    assert (later.data["kept"], later.data["reason"]) == (True, None)
    rows = {r["turn"]: r for r in _listed(auth_client)}
    assert rows[1]["user_text"] == "Asked about email."
    assert rows[2]["user_text"] == "Followed up after a lookup. What was said is not kept."
    assert (rows[2]["assistant_text"], rows[2]["tools"]) == ("", ["read_through_carry"])
    assert rows[3]["user_text"] == "play jazz"
    for word in OUTSIDE_WORDS:
        assert word not in _every_stored_word()
    # The mark is per conversation: the next one is kept.
    assert _turn(auth_client, 0, session="next", user_text="play jazz").data["reason"] is None


def test_a_second_read_later_in_the_call_carries_too(auth_client):
    _turn(auth_client, 0, tools=["get_sitrep"])
    _turn(auth_client, 1, user_text="thanks", assistant_text="Welcome.")
    _turn(auth_client, 2, user_text="and the news", tools=["brief_latest"])
    after = _turn(auth_client, 3, user_text=SECRET_USER, assistant_text=SECRET_REPLY)
    assert after.data["reason"] == "read_through"
    assert _turn(auth_client, 4, user_text="ok").data["reason"] is None
    assert [r["tools"] for r in sorted(_listed(auth_client), key=lambda r: r["turn"])] == [
        ["read_through"],
        ["read_through_carry"],
        ["read_through"],
        ["read_through_carry"],
        [],
    ]


def test_a_bare_read_mark_from_the_phone_is_a_wordless_stub_not_a_wiped_call(auth_client):
    mark = _turn(auth_client, 1, read_through=True)
    assert mark.data["reason"] == "read_through"
    row = ConversationTurn.objects.get()
    assert (row.user_text, row.assistant_text) == ("", "")
    # The turn after it is the carry; the one after that is kept.
    assert _turn(auth_client, 2, user_text="who was it from").data["reason"] == "read_through"
    assert _turn(auth_client, 3, user_text="play jazz").data["kept"] is True
    assert ConversationTurn.objects.get(turn=3).user_text == "play jazz"


def test_marks_are_private_to_the_member(auth_client, mia_client):
    auth_client.delete(f"{URL}?session=s1")
    _turn(auth_client, 0, session="read", read_through=True)
    # Mia's conversations with the same ids are hers: her turn 1 is no carry of his read.
    assert _turn(mia_client, 0, session="read", user_text="hello").data["reason"] is None
    assert _turn(mia_client, 1, session="read", user_text="hello").data["reason"] is None


# The installed phone builds before the review fixes send no `member`, never send the turn that
# read third-party text, and never send a forget for a typed crisis. None of that can be told
# apart here, so their turns are refused whole.


def test_an_old_build_flushing_a_mixed_queue_leaves_nothing_behind(auth_client):
    def old(turn, session, **fields):
        body = {"session": session, "turn": turn, "user_text": "", "assistant_text": "", **fields}
        return auth_client.post(URL, body, format="json")

    # Typed chat before a crisis line (which an old build never sends).
    typed = old(
        0, "typed", user_text="rough week, everything is falling apart", assistant_text="Hm."
    )
    # The turn after a mail read (the read itself was never sent), repeating the mail.
    after = old(2, "voice", user_text="who was it from", assistant_text="Sam, about lunch.")
    # A crisis phrase that does reach the engine.
    crisis = old(0, "crisis", user_text="I want to die")
    for answer in (typed, after):
        assert (answer.status_code, answer.data["kept"], answer.data["reason"]) == (
            200,
            False,
            "unclaimed",
        )
        assert "Update the app" in answer.data["detail"]
    assert crisis.data["reason"] == "crisis"
    end = auth_client.post(f"{URL}/end", {"session": "typed", "ended_by": "closed"}, format="json")
    assert end.data["summarized"] is False
    assert ConversationTurn.objects.count() == 0
    # Its forget still works without a claim, and still leaves the tombstone.
    assert auth_client.delete(f"{URL}?session=typed").status_code == 200
    assert _turn(auth_client, 1, session="typed", user_text="hello").data["reason"] == "crisis"
    assert _turn(auth_client, 0, session="crisis", user_text="hello").data["reason"] == "crisis"


def test_a_turn_claimed_for_another_member_is_not_kept(auth_client, mia_client):
    claim = _member_of(mia_client)
    other = _turn(auth_client, 0, user_text="my gym is on Main Street", member=claim)
    assert (other.data["kept"], other.data["reason"]) == (False, "wrong_member")
    assert ConversationTurn.objects.count() == 0


def test_a_read_that_arrives_after_later_turns_stubs_the_next_one_and_drops_its_summary(
    auth_client,
):
    from household.models import User
    from member_memory.models import ConversationSummary

    _turn(auth_client, 0, user_text="hello", assistant_text="Hi.")
    _turn(auth_client, 2, user_text=SECRET_USER, assistant_text=SECRET_REPLY)
    _turn(auth_client, 3, user_text="play jazz", assistant_text="Jazz it is.")
    row = ConversationTurn.objects.get(turn=2)
    user = User.objects.get(pk=row.member_id)
    ConversationSummary.objects.create(
        household_id=row.household_id,
        member=user,
        owner_user=user,
        session="s1",
        source="phone",
        text="Zed wrote about the zebra invoice.",
        ended_by="closed",
        turns_read=3,
        started_at=row.spoken_at,
        ended_at=row.spoken_at,
    )
    _turn(auth_client, 1, tools=["search_mail"])
    by_turn = {r["turn"]: r for r in _listed(auth_client)}
    assert by_turn[2]["tools"] == ["read_through_carry"]
    assert by_turn[3]["user_text"] == "play jazz"
    assert ConversationSummary.objects.count() == 0
    for word in OUTSIDE_WORDS:
        assert word not in _every_stored_word()


def test_a_turn_written_while_its_read_lands_is_stubbed_not_kept(auth_client, monkeypatch):
    # The read at turn 1 lands between the carry turn's check and its write: the late check.
    from member_memory import turns as turns_module

    real = turns_module._follows_read
    calls = {"n": 0}

    def late(request, session, turn):
        calls["n"] += 1
        return False if calls["n"] == 1 else real(request, session, turn)

    _turn(auth_client, 1, tools=["web_search"])
    monkeypatch.setattr(turns_module, "_follows_read", late)
    saved = _turn(auth_client, 2, user_text=SECRET_USER, assistant_text=SECRET_REPLY)
    assert saved.data["reason"] == "read_through"
    assert ConversationTurn.objects.get(turn=2).tools == ["read_through_carry"]
    for word in OUTSIDE_WORDS:
        assert word not in _every_stored_word()
