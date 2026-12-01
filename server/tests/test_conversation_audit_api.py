"""The conversation audit upload is retired (#538, Kevin 2026-12-01).

#162 gave the phone's audit trail a batch upload and a count route on the
engine. A RED review found it a second, weaker door beside the #450 turn log
(outside text in clear, no crisis check, no session id), it was switched off,
and then retired for good: the #450 turn log carries conversations to the
engine. Both routes are gone, so no body, from any caller, can reach
`public.conversation_audit`. The table itself stays (schema changes are
additive only); nothing writes it.
"""
from __future__ import annotations

import pytest
from django.db import connection
from django.urls import Resolver404, resolve

pytestmark = pytest.mark.django_db

BATCH = "/api/memory/conversation_audit/batch/"
COUNT = "/api/memory/conversation_audit/count/"


def rows_in_table() -> int:
    with connection.cursor() as cursor:
        cursor.execute("select count(*) from public.conversation_audit")
        return cursor.fetchone()[0]


def a_row(n: int) -> dict:
    return {
        "device_id": "a25",
        "local_id": n,
        "client_uuid": f"00000000-0000-4000-8000-{n:012d}",
        "turn_seq": n,
        "kind": "user",
        "tool_name": "",
        "args": "",
        "content": f"an invented line {n}",
        "redacted": False,
        "vehicle_id": "",
        "recorded_at": "2026-09-08T12:00:00Z",
    }


@pytest.mark.parametrize("path", [BATCH, COUNT])
def test_neither_route_resolves(path):
    with pytest.raises(Resolver404):
        resolve(path)


@pytest.mark.parametrize("method", ["post", "put", "patch", "delete"])
def test_an_upload_from_a_member_is_not_found_and_nothing_is_stored(token_a, method):
    response = getattr(token_a, method)(BATCH, [a_row(1), a_row(2)], format="json")

    assert response.status_code == 404
    assert rows_in_table() == 0


def test_the_count_route_is_gone(token_a):
    assert token_a.get(COUNT).status_code == 404


def test_a_second_household_gets_the_same_answer(token_b):
    assert token_b.post(BATCH, [a_row(1)], format="json").status_code == 404
    assert rows_in_table() == 0


def test_anonymous_gets_nothing_either(client):
    response = client.post(BATCH, [a_row(1)], content_type="application/json")
    assert response.status_code in (401, 403, 404)
    assert rows_in_table() == 0
