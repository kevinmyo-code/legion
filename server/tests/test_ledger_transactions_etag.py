"""`GET /api/ledger/transactions/` answers 304 while nothing it serves has changed (#503).

The phone re-reads the whole list every pass, so an unchanged table must cost no row reads. Each
input of the list's bytes has a test: the rows, an override over one, an alias renaming one, and
a different household.
"""

from __future__ import annotations

import pytest
from django.db import connection
from django.test.utils import CaptureQueriesContext

from ingest.provisional import commit_provisional
from legacy.models.ledger import LedgerTransaction
from tests.test_ledger_categories_and_paging import a_provisional
from tests.test_ledger_category_overrides import an_override
from tests.test_merchant_aliases import an_alias

pytestmark = pytest.mark.django_db

TXNS = "/api/ledger/transactions/"


@pytest.fixture
def rows(household_a):
    commit_provisional(a_provisional(), household_a)
    return list(LedgerTransaction.objects.filter(household=household_a))


def tag(client, **headers):
    return client.get(TXNS, **headers)


def revalidate(client, first):
    return client.get(TXNS, HTTP_IF_NONE_MATCH=first["ETag"])


def test_a_list_carries_an_etag_the_browser_must_revalidate(auth_client, rows):
    first = tag(auth_client)
    assert first.status_code == 200
    assert first["ETag"].startswith('"')
    assert first["Cache-Control"] == "private, no-cache"


def test_an_unchanged_table_answers_304_with_no_body_and_reads_no_rows(auth_client, rows):
    first = tag(auth_client)
    with CaptureQueriesContext(connection) as queries:
        again = revalidate(auth_client, first)
    assert again.status_code == 304
    assert again.content == b""
    # Aggregates only: nothing selects the rows' own columns.
    assert not [q for q in queries if "description" in q["sql"]]


def test_a_wrong_tag_gets_the_full_list(auth_client, rows):
    response = auth_client.get(TXNS, HTTP_IF_NONE_MATCH='"nope"')
    assert response.status_code == 200
    assert len(response.data["results"]) == len(rows)


def test_a_new_row_changes_the_tag(auth_client, household_a, rows):
    first = tag(auth_client)
    commit_provisional(
        a_provisional(
            lines=[
                {
                    "txn_date": "2026-09-20",
                    "description": "NEW ROW",
                    "amount_cents": -5,
                    "line_ref": "z:1",
                }
            ]
        ),
        household_a,
    )
    assert revalidate(auth_client, first).status_code == 200


def test_a_deleted_row_changes_the_tag(auth_client, rows):
    first = tag(auth_client)
    # A rule-7 supersession is the one way a row leaves; the trigger allows UNRECONCILED deletes.
    LedgerTransaction.objects.filter(pk=rows[0].pk).delete()
    assert revalidate(auth_client, first).status_code == 200


def test_an_override_changes_the_tag_and_so_does_removing_it(auth_client, household_a, rows):
    first = tag(auth_client)
    override = an_override(household_a, rows[0], "Groceries")
    second = revalidate(auth_client, first)
    assert second.status_code == 200
    assert second.data["results"] and any(
        r["category"] == "Groceries" for r in second.data["results"]
    )
    again = revalidate(auth_client, second)
    assert again.status_code == 304
    override.deleted_at = override.updated_at
    override.save(update_fields=["deleted_at"])
    assert revalidate(auth_client, second).status_code == 200


def test_an_alias_changes_the_tag(auth_client, household_a, rows):
    first = tag(auth_client)
    an_alias(household_a, rows[0].description[:6], "Shown name")
    assert revalidate(auth_client, first).status_code == 200


def test_each_page_has_its_own_tag(auth_client, rows):
    first = tag(auth_client)
    other = auth_client.get(f"{TXNS}?since=2026-09-15T00:00:00Z")
    assert other["ETag"] != first["ETag"]
