"""Search past chats: summaries first, then one chat's saved lines (issue #489).

Done when: both voices can find and quote from a chat older than the two loaded at start, within
the privacy rules (member-only, forgotten chats gone, recruiter and work laptop refused, the
transcript rule of #451). The phone and the head unit have their own tests; this is the engine.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest
from django.utils import timezone

from claude_session.models import SCOPE_LISTED
from household.models import HouseholdMember
from member_memory import past_chats
from member_memory.models import ConversationSummary, ConversationTurn
from tests.conftest import _client_for, _member
from tests.test_engine_mcp import call, client_with
from tests.test_member_memory import _worker

pytestmark = pytest.mark.django_db

SUMMARIES = "/api/member-memories/summaries"
TURNS = "/api/member-memories/turns"


@pytest.fixture
def mcp_on(settings):
    settings.LEGION_MCP = True


@pytest.fixture
def mia(household_a):
    return _member(household_a, "mia@example.com")


def _summary(user, session, text, ended_at, minutes=5):
    household_id = HouseholdMember.objects.get(user=user).household_id
    return ConversationSummary.objects.create(
        household_id=household_id,
        member=user,
        owner_user=user,
        session=session,
        source="phone",
        text=text,
        ended_by="closed",
        turns_read=2,
        started_at=ended_at - timedelta(minutes=minutes),
        ended_at=ended_at,
    )


def _turn(client, session, turn, user_text, assistant_text="", tools=()):
    response = client.post(
        TURNS,
        {
            "session": session,
            "turn": turn,
            "member": str(client.get("/api/auth/me").data["user_id"]),
            "user_text": user_text,
            "assistant_text": assistant_text,
            "tools": list(tools),
        },
        format="json",
    )
    assert response.status_code in (200, 201), response.data
    assert response.data["kept"] is True, response.data


def _search(client, **params):
    response = client.get(SUMMARIES, params)
    assert response.status_code == 200, response.data
    return response.data["results"]


def test_four_chats_today_all_come_back_not_only_the_two_loaded_at_start(
    auth_client, household_user
):
    now = timezone.now()
    for i, text in enumerate(
        [
            "They planned the RV checklist for January.",
            "Kevin asked about the gym on Elm Street.",
            "They talked about the Quanex AP report.",
            "Kevin asked for milk on the grocery list.",
        ]
    ):
        _summary(household_user, f"s{i}", text, now - timedelta(hours=4 - i))
    found = [r["text"] for r in _search(auth_client, since=(now - timedelta(hours=5)).isoformat())]
    assert len(found) == 4
    # The third-newest chat, which #452's start-of-chat note does not carry.
    assert "Kevin asked about the gym on Elm Street." in found
    assert found[0] == "Kevin asked for milk on the grocery list."


def test_a_topic_and_a_date_range_find_the_right_chat(auth_client, household_user):
    now = timezone.now()
    _summary(
        household_user, "old", "They compared Class C RVs and a rental.", now - timedelta(days=21)
    )
    _summary(
        household_user,
        "week",
        "Kevin decided the RV leaves Katy in January.",
        now - timedelta(days=5),
    )
    _summary(household_user, "srv", "Kevin restarted the home server.", now - timedelta(days=4))
    _summary(household_user, "gym", "Kevin asked about the gym.", now - timedelta(days=3))
    since = (timezone.localdate() - timedelta(days=7)).isoformat()
    hits = _search(auth_client, q="what did we say about the RV last week", since=since)
    # "rv" matches "RV" and "RVs" but never the "rv" inside "server"; the old chat is out of range.
    assert [h["session"] for h in hits] == ["week"]
    assert hits[0]["matched_words"] == 1
    # Without the range, the older RV chat comes back too, newest first among equal matches.
    assert [h["session"] for h in _search(auth_client, q="RV")] == ["week", "old"]


def test_more_matched_words_rank_first(auth_client, household_user):
    now = timezone.now()
    _summary(household_user, "a", "Kevin asked about the gym.", now - timedelta(hours=1))
    _summary(household_user, "b", "Kevin moved his gym to Elm Street.", now - timedelta(days=2))
    assert [h["session"] for h in _search(auth_client, q="gym elm")] == ["b", "a"]


def test_a_chat_is_in_range_when_it_was_going_on_then(household_user):
    zone = UTC
    day = datetime(2026, 11, 24, tzinfo=zone)
    until = past_chats.bound("2026-11-24", zone, end=True)
    since = past_chats.bound("2026-11-24", zone, end=False)
    assert since == day and until == day + timedelta(days=1)
    assert past_chats.bound("2026-11-24T10:00:00-06:00", zone, end=False).utcoffset() == timedelta(
        hours=-6
    )
    with pytest.raises(ValueError):
        past_chats.bound("last tuesday", zone, end=False)


def test_a_bad_date_says_nothing_was_searched(auth_client):
    response = auth_client.get(SUMMARIES, {"since": "last tuesday"})
    assert response.status_code == 400
    assert response.data["detail"].startswith("Nothing was searched.")


def test_the_plain_list_is_unchanged_without_search_params(auth_client, household_user):
    now = timezone.now()
    _summary(household_user, "a", "One.", now - timedelta(hours=2))
    _summary(household_user, "b", "Two.", now - timedelta(hours=1))
    rows = _search(auth_client, limit=1)
    assert [r["session"] for r in rows] == ["b"] and "matched_words" not in rows[0]


def test_a_forgotten_chat_never_comes_back(auth_client, household_user):
    _turn(auth_client, "rv", 0, "Book the RV inspection.")
    _summary(household_user, "rv", "Kevin asked to book the RV inspection.", timezone.now())
    assert [h["session"] for h in _search(auth_client, q="rv")] == ["rv"]
    assert auth_client.delete(f"{TURNS}?session=rv").status_code == 200
    assert _search(auth_client, q="rv") == []
    assert ConversationSummary.objects.count() == 0 and ConversationTurn.objects.count() == 0


def test_another_members_chat_never_comes_back(auth_client, household_user, mia, mcp_on):
    _summary(household_user, "kevin-rv", "Kevin planned the RV trip.", timezone.now())
    mia_client = _client_for(mia)
    assert _search(mia_client, q="rv") == []
    assert _search(mia_client) == []
    is_error, text, structured = call(
        client_with(mia), "search_past_chats", {"session": "kevin-rv"}
    )
    assert not is_error and structured["chat"] is None and "Nothing was read" in text
    is_error, text, structured = call(client_with(mia), "search_past_chats", {"query": "rv"})
    assert not is_error and structured["chats"] == [] and "real empty result" in text


def test_opening_a_chat_gives_his_words_and_only_tool_free_replies(auth_client, household_user):
    _turn(auth_client, "s1", 0, "My gym moved to Elm Street.", "Noted, Elm Street.")
    _turn(
        auth_client,
        "s1",
        1,
        "Add milk to the list.",
        "Milk is on the list, and the store closes at nine.",
        tools=["lists"],
    )
    _summary(household_user, "s1", "Kevin's gym moved and he added milk.", timezone.now())
    from rest_framework.test import APIRequestFactory

    request = APIRequestFactory().get("/")
    request.user = household_user
    chat = past_chats.open_chat(request, "s1")
    assert chat.summary.text == "Kevin's gym moved and he added milk."
    assert chat.lines == [
        "User: My gym moved to Elm Street.",
        "Assistant: Noted, Elm Street.",
        "User: Add milk to the list.",
    ]
    assert chat.clipped is False


def test_a_long_chat_keeps_the_matching_lines_first():
    filler = [f"User: line {i} " + "x" * 200 for i in range(40)]
    lines = (
        filler[:10] + ["User: the RV leaves in January", "Assistant: January it is"] + filler[10:]
    )
    kept, clipped = past_chats._fit(lines, ["rv"])
    assert clipped
    assert "User: the RV leaves in January" in kept and "Assistant: January it is" in kept
    assert sum(len(line) + 1 for line in kept) <= past_chats.OPEN_CHARS_MAX
    # In their original order, the newest filling the rest.
    assert kept.index("User: the RV leaves in January") < kept.index("Assistant: January it is")
    assert kept[-1] == filler[-1]


def test_the_engine_tool_searches_then_opens(auth_client, household_user, mcp_on):
    _turn(auth_client, "rv", 0, "The RV leaves Katy on January 4.", "January 4 it is.")
    _summary(household_user, "rv", "Kevin set the RV departure from Katy.", timezone.now())
    claude = client_with(household_user)
    is_error, text, structured = call(claude, "search_past_chats", {"query": "rv"})
    assert not is_error, text
    assert "[rv]" in text and "not facts from the record" in text
    assert structured["chats"][0]["session"] == "rv"
    is_error, text, structured = call(claude, "search_past_chats", {"session": "rv"})
    assert not is_error, text
    assert "User: The RV leaves Katy on January 4." in text
    assert structured["chat"]["lines"][1] == "Assistant: January 4 it is."
    is_error, text, _ = call(claude, "search_past_chats", {"since": "last week"})
    assert is_error and text.startswith("Nothing was searched.")


def test_the_work_laptop_is_refused_the_tool(household_user, mcp_on):
    from rest_framework.test import APIClient

    _summary(household_user, "rv", "Kevin planned the RV trip.", timezone.now())
    _token, raw, _client = _worker(household_user, "work laptop", SCOPE_LISTED)
    mcp = APIClient()
    mcp.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    is_error, text, _ = call(mcp, "search_past_chats", {"query": "rv"})
    assert is_error and "work laptop" in text


def test_a_recruiter_is_refused_the_search(db):
    from rest_framework.test import APIClient

    from household.models import DeviceToken, Household, User
    from household.permissions import DEMO_TOKEN_SESSION_KEY

    visit = Household.objects.create(name="Visit", is_demo_visit=True)
    visitor = User.objects.create_user(email="visitor-z@demo.invalid")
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
    assert client.get(SUMMARIES, {"q": "rv"}).status_code == 403


def test_topic_words_drop_stopwords_and_repeats():
    assert past_chats.words("What did we say about the RV last week, the RV?") == ["rv"]
    assert past_chats.words("Quanex AP report") == ["quanex", "ap", "report"]
    assert past_chats.words("") == []


def test_filler_of_the_other_day_question_is_not_a_topic(auth_client, household_user):
    now = timezone.now()
    _summary(
        household_user, "trip", "They compared campsites for a spring trip.", now - timedelta(days=3)
    )
    q = "we were talking about something the other day, it slipped my mind, what was it?"
    assert past_chats.words(q) == []
    since = (timezone.localdate() - timedelta(days=7)).isoformat()
    assert [h["session"] for h in _search(auth_client, q=q, since=since)] == ["trip"]


def test_the_prompt_and_the_tool_steer_the_other_day_question_to_a_recent_range():
    from assistant.prompt import MEMORY_CLAUSE
    from engine_mcp.tools import TOOLS_BY_NAME

    assert "the other day" in MEMORY_CLAUSE and "no query" in MEMORY_CLAUSE
    description = TOOLS_BY_NAME["search_past_chats"].description
    assert "the other day" in description and "7 days" in description
