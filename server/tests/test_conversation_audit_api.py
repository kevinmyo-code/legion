"""`POST /api/memory/conversation_audit/batch/` and its count (#162).

The phone's audit upload went to Supabase's PostgREST until this route
existed, and it failed on every batch after the tenancy migration: no
`household_id` on the row, and a bare `on_conflict=client_uuid` that could no
longer be inferred once the index became `(household_id, client_uuid)`. These
tests exercise the exact write against the re-keyed schema the suite builds
(`tests/legacy_test_schema.py` folds the four Supabase migrations together and
`household/tenancy_sql.py` re-keys it, the same path the live database took) -
the check `memory/library/lessons.md` L-2026-09-07 asked for.

**The upload is turned off** (`CONVERSATION_AUDIT_UPLOAD_ENABLED`, #162
review). The first tests below pin the off state as it ships: every body is
refused and the table stays empty. The write tests after them run with the
switch flipped on (`upload_on`), so the insert stays tested for the day it is
turned back on; they go with the switch.
"""
from __future__ import annotations

import pytest
from django.db import connection

from api import conversation_audit

pytestmark = pytest.mark.django_db

BATCH = "/api/memory/conversation_audit/batch/"
COUNT = "/api/memory/conversation_audit/count/"


@pytest.fixture
def upload_on(monkeypatch):
    monkeypatch.setattr(conversation_audit, "CONVERSATION_AUDIT_UPLOAD_ENABLED", True)


def rows_in_table() -> int:
    with connection.cursor() as cursor:
        cursor.execute("select count(*) from public.conversation_audit")
        return cursor.fetchone()[0]


def a_row(n: int, **overrides) -> dict:
    row = {
        "device_id": "a25",
        "local_id": n,
        "client_uuid": f"00000000-0000-4000-8000-{n:012d}",
        "turn_seq": n,
        "kind": "tool_result",
        "tool_name": "read_calendar",
        "args": '{"day": "today"}',
        "content": f"turn {n}",
        "redacted": False,
        "vehicle_id": "",
        "recorded_at": "2026-09-08T12:00:00Z",
    }
    row.update(overrides)
    return row


def test_the_upload_ships_turned_off():
    assert conversation_audit.CONVERSATION_AUDIT_UPLOAD_ENABLED is False


@pytest.mark.parametrize(
    "body",
    [
        [a_row(1), a_row(2)],
        [a_row(1, kind="user", tool_name="", args="", content="a spoken line")],
        [],
        {"not": "a list"},
        [{"device_id": "a25"}],
        [a_row(n) for n in range(1001)],
    ],
    ids=["valid", "user-row", "empty", "not-a-list", "malformed", "oversized"],
)
def test_every_upload_is_refused_and_nothing_is_stored(token_a, body):
    response = token_a.post(BATCH, body, format="json")

    assert response.status_code == 410, response.data
    assert response.data == {"detail": conversation_audit.UPLOAD_OFF_DETAIL}
    assert "Nothing was written" in response.data["detail"]
    # No count the phone could advance its watermark by.
    assert "held" not in response.data
    assert rows_in_table() == 0
    assert token_a.get(COUNT).data == {"count": 0}


def test_a_second_household_is_refused_too(token_a, token_b):
    for token in (token_a, token_b):
        assert token.post(BATCH, [a_row(1)], format="json").status_code == 410
    assert rows_in_table() == 0


@pytest.mark.usefixtures("upload_on")
def test_a_batch_is_written_and_counted(token_a):
    response = token_a.post(BATCH, [a_row(1), a_row(2)], format="json")
    assert response.status_code == 201, response.data
    assert response.data == {
        "received": 2,
        "inserted": 2,
        "already_present": 0,
        "duplicates_in_batch": 0,
        "held": 2,
    }
    assert token_a.get(COUNT).data == {"count": 2}

    with connection.cursor() as cursor:
        cursor.execute(
            "select client_uuid, kind, content from public.conversation_audit order by local_id"
        )
        assert cursor.fetchall() == [
            ("00000000-0000-4000-8000-000000000001", "tool_result", "turn 1"),
            ("00000000-0000-4000-8000-000000000002", "tool_result", "turn 2"),
        ]


@pytest.mark.usefixtures("upload_on")
def test_a_repost_writes_nothing_and_still_reports_every_row_held(token_a):
    """The re-post after an interrupted upload is the normal case. `held` is
    what the phone advances its watermark by, so it must be the whole batch
    here - counting only `inserted` would leave the phone re-offering these
    rows forever."""
    assert token_a.post(BATCH, [a_row(1)], format="json").status_code == 201

    again = token_a.post(BATCH, [a_row(1), a_row(2)], format="json")
    assert again.status_code == 201, again.data
    assert again.data["inserted"] == 1
    assert again.data["already_present"] == 1
    assert again.data["held"] == 2

    replay = token_a.post(BATCH, [a_row(1), a_row(2)], format="json")
    assert replay.status_code == 200, replay.data
    assert replay.data["inserted"] == 0
    assert replay.data["held"] == 2
    assert token_a.get(COUNT).data["count"] == 2


@pytest.mark.usefixtures("upload_on")
def test_a_repeated_uuid_inside_one_body_is_folded(token_a):
    response = token_a.post(BATCH, [a_row(1), a_row(1, content="again")], format="json")
    assert response.status_code == 201, response.data
    assert response.data["duplicates_in_batch"] == 1
    assert response.data["held"] == 1


@pytest.mark.usefixtures("upload_on")
def test_a_reused_local_id_does_not_collide_once_the_row_carries_a_uuid(token_a):
    """The 2026-09-03 failure: the phone's rowid restarted and new rows came up
    with local ids the server already held. Keyed on `client_uuid`, they are
    different rows and both land."""
    first = a_row(1)
    after_reset = a_row(1, client_uuid="00000000-0000-4000-8000-0000000000ff", content="new")
    assert token_a.post(BATCH, [first], format="json").status_code == 201
    response = token_a.post(BATCH, [after_reset], format="json")
    assert response.status_code == 201, response.data
    assert response.data["inserted"] == 1
    assert token_a.get(COUNT).data["count"] == 2


@pytest.mark.usefixtures("upload_on")
def test_households_are_isolated(token_a, token_b):
    """The same uuid in two households is two rows, and each household counts
    only its own."""
    assert token_a.post(BATCH, [a_row(1)], format="json").status_code == 201
    response = token_b.post(BATCH, [a_row(1)], format="json")
    assert response.status_code == 201, response.data
    assert response.data["inserted"] == 1
    assert token_a.get(COUNT).data["count"] == 1
    assert token_b.get(COUNT).data["count"] == 1


@pytest.mark.usefixtures("upload_on")
def test_an_empty_batch_is_a_normal_answer(token_a):
    response = token_a.post(BATCH, [], format="json")
    assert response.status_code == 200
    assert response.data["held"] == 0


@pytest.mark.parametrize(
    "body",
    [
        {"not": "a list"},
        [a_row(1, kind="USER")],
        [a_row(1, device_id="")],
        [{"device_id": "a25"}],
    ],
)
@pytest.mark.usefixtures("upload_on")
def test_a_bad_body_writes_nothing(token_a, body):
    response = token_a.post(BATCH, body, format="json")
    assert response.status_code == 400, response.data
    assert token_a.get(COUNT).data["count"] == 0


@pytest.mark.usefixtures("upload_on")
def test_an_oversized_batch_is_refused_whole(token_a):
    response = token_a.post(BATCH, [a_row(n) for n in range(1001)], format="json")
    assert response.status_code == 400
    assert "refused whole" in response.data["detail"]
    assert token_a.get(COUNT).data["count"] == 0


def test_anonymous_is_refused(client):
    assert client.post(BATCH, [], content_type="application/json").status_code in (401, 403)
    assert client.get(COUNT).status_code in (401, 403)
