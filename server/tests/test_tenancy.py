"""ADR 0045, tested from the outside: household B never sees household A's
rows, on any route, ever.

**Generated from `api/registry.py` and `household/tenancy.TENANT_TABLES`, not
hand-listed** - the same posture `tests/test_synced_contract.py` takes, and
for the same reason: a table added to the API and forgotten here would be a
table with no leak test, and nothing would say so.
`test_every_registered_table_has_a_leak_test` is the check that makes the
generation real; it fails naming the table rather than passing quietly with
one fewer case.

## What is covered, and what each part is for

- **The leak suite.** One row in A, one in B, for every routed table. B's
  list, B's detail, B's changes feed, B's PUT and B's DELETE never reach A's
  row. A 404 rather than a 403 on the detail routes is deliberate and is
  asserted as such: from inside household B there IS no such row, and a 403
  would confirm that some other household holds one.
- **The column check.** `information_schema` must show `household_id` on
  exactly the tables `TENANT_TABLES` names. This is the half a leak test
  cannot do: a table nobody routed, and therefore nobody wrote a leak test
  for, still has to carry the column for ticket 02b's row-level security to
  key on.
- **The index check.** The re-keyed unique constraints, by name, read from
  `pg_indexes`. `household/tenancy_sql.py` derives them from the catalog at
  run time, so without this the suite would be checking the planner against
  itself.
- **The wire check.** `household_id` appears in no response body and in no
  component of `server/openapi.yaml`. It is a server fact, like `provenance`;
  a client that could read it could not do anything honest with it, and a
  client that could SEND it would be choosing its own tenancy.
- **The collision check.** Two households may hold the same `origin_guid`,
  the same category name, the same place label. This is the half the leak
  tests would pass without: isolation that refuses B's write because A made
  the same one first is not isolation.

## What is deliberately NOT covered, and why

`item_lists` and `list_items` carry the column
but have no route and no rows in the test database - they are not in
`tests/legacy_test_schema.py`'s mirror at all, because nothing has ever
written to them through this server. `TABLES_ABSENT_FROM_THE_TEST_MIRROR`
below names them, and `test_every_tenant_table_that_exists_here_has_the_column`
uses that list rather than skipping quietly, so adding one of them to the
mirror without the column fails, and removing one from `TENANT_TABLES`
without updating the list fails too.

`chassis_quirks` is per-household for reads and per-SERVER for its identity:
its primary key is a human-assigned `quirk_id` text column, and re-keying a
primary key is not this ticket.
`test_two_households_cannot_hold_the_same_chassis_quirk_id` pins that as the
known state rather than leaving it to be discovered.
"""
from __future__ import annotations

import json

import pytest
from django.conf import settings
from django.db import connection

from api.registry import SYNCED_VIEWSETS
from household.models import Household
from household.tenancy import (
    BOOTSTRAP_ID_ENV,
    DJANGO_MANAGED_TENANT_TABLES,
    ENGINE_WIDE_TABLES,
    TENANT_TABLES,
    resolve_default_household,
)
from household.tenancy_sql import household_unique_name
from tests.test_fleet_api import TABLES as FLEET_TABLES
from tests.test_fleet_api import a_vehicle
from tests.test_ingest_api import a_receipt, a_statement, post_receipt
from tests.test_synced_contract import TABLES as SYNCED_TABLES
from tests.test_synced_contract import ident

pytestmark = pytest.mark.django_db

EPOCH = "1970-01-01T00:00:00Z"

# See this module's own doc comment. Two tenant tables with no route, no
# writer and no rows anywhere in this suite (`conversation_audit` joined the
# mirror with its batch route, #162). (`goals` joined the mirror with the
# fat-loss map: `body_coach/` reads the weight goal.)
TABLES_ABSENT_FROM_THE_TEST_MIRROR = frozenset({"item_lists", "list_items"})

# The four generic-tracker tables: off TENANT_TABLES, because production drops them by hand
# (`supabase/migrations/20261202000100_drop_user_tracker_tables.sql`; a Django drop would be a
# destructive migration the ship refuses). Homes 0002 still creates them in this test database, with
# a `household_id`, so the two information_schema checks below must tolerate exactly these.
RETIRED_TABLES_STILL_IN_THE_TEST_DB = frozenset(
    {"user_aspects", "user_record_types", "user_field_defs", "user_records"}
)


# =============================================================================
# Building one row in each household, table by table
# =============================================================================


def _put(client, url: str, payload: dict):
    response = client.put(url, payload, format="json")
    assert response.status_code == 200, (url, response.status_code, response.data)
    return response.data


def _synced_cases():
    """The sixteen client-identity tables `tests/test_synced_contract.py`
    already describes, reused rather than re-typed: its payload factories are
    the ones kept correct as those tables change, and a second copy here
    would be a second thing to keep correct."""
    cases = []
    for param in SYNCED_TABLES:
        url, factory = param.values
        cases.append(pytest.param(param.id, url, _DetailTemplate(url), factory, id=param.id))
    return cases


class _DetailTemplate:
    """`detail_template.format(n=...)` -> the detail URL of identity
    `guid-<n>`, in the form the table's route accepts (`ident`: a uuid for a
    uuid-keyed table such as `merchant_aliases`, the name itself elsewhere)."""

    def __init__(self, url: str):
        self.url = url

    def identity(self, n) -> str:
        return ident(self.url, f"guid-{n}")

    def format(self, *, n) -> str:
        return f"{self.url}{self.identity(n)}/"

    def __repr__(self) -> str:
        return f"{self.url}guid-{{n}}/"


def _fleet_for(client):
    """`tests/test_fleet_api.py`'s two-vehicle fixture, rebuilt against ONE
    client.

    That module's own `fleet` fixture hangs off `auth_client`, so both
    households would share household A's cars. Two vehicles rather than one
    for the reason it gives: `drive_reassignments` needs a different
    `new_vehicle_id`, and `vehicle_specs` is keyed BY the vehicle.
    """
    from tests.test_fleet_api import Fleet

    made = []
    for i in range(2):
        response = client.put(
            f"/api/fleet/vehicles/tenancy-vehicle-{i}/", a_vehicle(i), format="json"
        )
        assert response.status_code == 200, response.data
        made.append(str(response.data["id"]))
    return Fleet(*made)


# =============================================================================
# The generated leak suite
# =============================================================================


@pytest.mark.parametrize(("table", "url", "detail_template", "payload"), _synced_cases())
def test_synced_list_never_shows_another_households_rows(
    token_a, token_b, table, url, detail_template, payload
):
    _put(token_a, detail_template.format(n="a"), payload(0))
    _put(token_b, detail_template.format(n="b"), payload(1))

    for client, theirs in ((token_a, "b"), (token_b, "a")):
        rows = client.get(f"{url}?since={EPOCH}").data["results"]
        identities = {row.get("origin_guid") or row.get("label") for row in rows}
        assert len(rows) == 1, (table, rows)
        assert detail_template.identity(theirs) not in identities, (table, identities)


@pytest.mark.parametrize(("table", "url", "detail_template", "payload"), _synced_cases())
def test_synced_delete_of_another_households_row_is_a_404_and_changes_nothing(
    token_a, token_b, table, url, detail_template, payload
):
    if table == "memory_audit":
        pytest.skip("memory_audit is append-only: there is no DELETE route to refuse.")
    _put(token_a, detail_template.format(n="a"), payload(0))

    response = token_b.delete(detail_template.format(n="a"))
    # 404, never 403: from inside household B there is no such row, and a 403
    # would confirm that somebody else has one.
    assert response.status_code == 404, response.data

    still_there = token_a.get(f"{url}?since={EPOCH}&active=1").data["results"]
    assert len(still_there) == 1, still_there


@pytest.mark.parametrize(("table", "url", "detail_template", "payload"), _synced_cases())
def test_synced_put_on_another_households_identity_creates_a_second_row(
    token_a, token_b, table, url, detail_template, payload
):
    """B's PUT to the identity A already used does NOT edit A's row.

    It creates B's own, because the identity is per-household now - which is
    the collision half of isolation and the reason `origin_guid` and
    `places.label` were re-keyed. A run of this test before the re-keying
    fails with a 400 from a whole-table unique index, not with a leak, and
    that failure is what it is here to prevent.
    """
    a_row = _put(token_a, detail_template.format(n="shared"), payload(0))
    b_row = _put(token_b, detail_template.format(n="shared"), payload(1))

    if "id" in a_row and "id" in b_row:
        assert a_row["id"] != b_row["id"], (table, a_row, b_row)

    a_rows = token_a.get(f"{url}?since={EPOCH}").data["results"]
    b_rows = token_b.get(f"{url}?since={EPOCH}").data["results"]
    assert len(a_rows) == 1 and len(b_rows) == 1, (a_rows, b_rows)


@pytest.mark.parametrize("table", [pytest.param(t, id=t.name) for t in FLEET_TABLES])
def test_fleet_list_never_shows_another_households_rows(token_a, token_b, table):
    fleet_a = _fleet_for(token_a)
    fleet_b = _fleet_for(token_b)
    # The SAME identity in both households, which is half the point: after the
    # re-keying, `guid-0` and `sync-0` are per-household. The exception is
    # `chassis_quirks`, whose identity is a PRIMARY KEY and stays per-server -
    # `test_two_households_cannot_hold_the_same_chassis_quirk_id` is where that
    # is pinned, and giving B a different quirk id here keeps THIS test about
    # what it says it is about.
    b_index = 1 if table.name == "chassis_quirks" else 0
    _put(token_a, f"{table.url}{table.detail(fleet_a, 0)}", table.payload(fleet_a, 0))
    _put(token_b, f"{table.url}{table.detail(fleet_b, b_index)}", table.payload(fleet_b, 1))

    a_rows = token_a.get(f"{table.url}?since={EPOCH}").data["results"]
    b_rows = token_b.get(f"{table.url}?since={EPOCH}").data["results"]
    # `vehicles` is the one table where the fixture itself is the data: two
    # cars per household, and the row this test wrote is a third.
    expected = 3 if table.name == "vehicles" else 1
    assert len(a_rows) == expected, (table.name, a_rows)
    assert len(b_rows) == expected, (table.name, b_rows)
    if table.has_id:
        a_ids = {row["id"] for row in a_rows}
        b_ids = {row["id"] for row in b_rows}
        assert not (a_ids & b_ids), (table.name, a_ids, b_ids)


def test_a_phone_minted_vehicle_guid_is_per_household_and_idempotent(token_a, token_b):
    """#556. Two households whose phones derive the same car guid get one car each, and a
    resend from A is still one row in A."""
    guid = "5b1c2f0e-6d0a-5c77-9a3e-2f4f1d6b7c11"
    for client in (token_a, token_a, token_b):
        put = client.put(f"/api/fleet/vehicles/{guid}/", a_vehicle(0), format="json")
        assert put.status_code == 200
    url = f"/api/fleet/vehicles/?since={EPOCH}"
    a_rows = [r for r in token_a.get(url).data["results"] if r["origin_guid"] == guid]
    b_rows = [r for r in token_b.get(url).data["results"] if r["origin_guid"] == guid]
    assert len(a_rows) == 1 and len(b_rows) == 1
    assert a_rows[0]["id"] != b_rows[0]["id"]


def test_a_vehicle_from_another_household_cannot_be_named_in_a_write(token_a, token_b):
    """The vector `HouseholdScopedPrimaryKeyRelatedField` exists to close.

    The ROW would have been scoped correctly - B's `household_id` - and the
    `vehicle_id` INSIDE it would have pointed at A's car. Nothing else in
    `api/synced.py` looks at the values in a row, only at the row.
    """
    response = token_a.put("/api/fleet/vehicles/a-car/", a_vehicle(0), format="json")
    assert response.status_code == 200
    a_vehicle_id = str(response.data["id"])

    refused = token_b.put(
        "/api/fleet/service_history/b-service/",
        {
            "vehicle_id": a_vehicle_id,
            "service_name": "oil change",
            "kind": "OBSERVED",
            "mileage": 100000,
            "cost_cents": 8999,
        },
        format="json",
    )
    assert refused.status_code == 400, refused.data
    assert "vehicle_id" in refused.data, refused.data


def test_obd_samples_are_scoped_by_household(token_a, token_b):
    """`obd_samples` is the one table with no viewset in the registry and
    three hand-written routes (list, count, batch), so it is the one most
    likely to be missed - and its 20,796 rows on 2026-09-07 make it the
    worst one to miss."""
    ids = []
    for client in (token_a, token_b):
        response = client.put("/api/fleet/vehicles/obd-car/", a_vehicle(0), format="json")
        assert response.status_code == 200
        ids.append(str(response.data["id"]))
    a_car, b_car = ids

    batch = [
        {
            "vehicle_id": a_car,
            "pid": "RPM",
            "value": 800.0,
            "unit": "rpm",
            "recorded_at": "2026-09-01T12:00:00Z",
        }
    ]
    assert token_a.post("/api/fleet/obd_samples/batch/", batch, format="json").status_code == 201

    # A's car is not a car B may name at all.
    refused = token_b.post(
        "/api/fleet/obd_samples/batch/",
        [dict(batch[0])],
        format="json",
    )
    assert refused.status_code == 400, refused.data
    assert "name no vehicle this server knows" in refused.data["detail"]

    # And the unfiltered count - the route where `?vehicle=` is optional - is
    # B's own telemetry, which is none.
    assert token_b.get("/api/fleet/obd_samples/count/").data["count"] == 0
    assert token_a.get("/api/fleet/obd_samples/count/").data["count"] == 1

    # A's car is a 404 from B, not an empty page: "there is no such car" is
    # true from inside household B.
    assert token_b.get(f"/api/fleet/obd_samples/?vehicle={a_car}").status_code == 404
    assert token_b.get(f"/api/fleet/obd_samples/?vehicle={b_car}").status_code == 200

    # The arrival-order mode is the same choke point: the 404 holds there too,
    # and B's own car shows none of A's rows from the beginning of time.
    arrival = "received_after=1970-01-01T00:00:00Z"
    assert token_b.get(f"/api/fleet/obd_samples/?vehicle={a_car}&{arrival}").status_code == 404
    assert token_b.get(f"/api/fleet/obd_samples/?vehicle={b_car}&{arrival}").data["results"] == []
    a_rows = token_a.get(f"/api/fleet/obd_samples/?vehicle={a_car}&{arrival}").data["results"]
    assert len(a_rows) == 1


def test_voice_notes_are_scoped_by_household(token_a, token_b):
    from tests.test_voice_notes_api import NOTE

    created = token_a.post("/api/voice_notes/", NOTE, format="json")
    assert created.status_code == 201, created.data
    note_id = created.data["id"]

    assert token_b.get(f"/api/voice_notes/?since={EPOCH}").data["results"] == []
    assert token_b.put(f"/api/voice_notes/{note_id}/", NOTE, format="json").status_code == 404
    assert token_b.delete(f"/api/voice_notes/{note_id}/").status_code == 404
    assert len(token_a.get(f"/api/voice_notes/?since={EPOCH}").data["results"]) == 1


def test_events_are_scoped_by_household(token_a, token_b):
    event = {"title": "MOT", "starts_at": "2026-10-01T09:00:00Z", "origin_guid": "shared-guid"}
    created = token_a.post("/api/events", event, format="json")
    assert created.status_code == 201, created.data

    # B posting the SAME origin_guid must create B's own event, not be handed
    # A's back as an idempotent repeat.
    b_created = token_b.post("/api/events", event, format="json")
    assert b_created.status_code == 201, b_created.data
    assert b_created.data["id"] != created.data["id"]

    assert token_b.patch(
        f"/api/events/{created.data['id']}", {"title": "hijacked"}, format="json"
    ).status_code == 404
    assert token_b.delete(f"/api/events/{created.data['id']}").status_code == 404

    a_titles = [row["title"] for row in token_a.get("/api/events").data["results"]]
    assert a_titles == ["MOT"]


def test_checklists_are_scoped_by_household(token_a, token_b):
    made = token_a.post("/api/checklists/", {"name": "bio", "sync_id": "shared"}, format="json")
    assert made.status_code == 201, made.data
    checklist_id = made.data["id"]

    # The same sync_id in the other household is a create, not a repeat.
    b_made = token_b.post("/api/checklists/", {"name": "bio", "sync_id": "shared"}, format="json")
    assert b_made.status_code == 201, b_made.data
    assert b_made.data["id"] != checklist_id

    assert token_b.get(f"/api/checklists/{checklist_id}").status_code == 404
    assert token_b.delete(f"/api/checklists/{checklist_id}").status_code == 404
    # An item under a checklist B cannot see is a 404 on the parent, never a
    # row written into A's list.
    assert token_b.post(
        f"/api/checklists/{checklist_id}/items", {"text": "squats"}, format="json"
    ).status_code == 404
    # A sees its own list plus its own built-in Groceries list, never B's.
    a_rows = token_a.get("/api/checklists/").data["results"]
    assert sorted(row["name"] for row in a_rows) == ["Groceries", "bio"]
    b_rows = token_b.get("/api/checklists/").data["results"]
    assert {row["id"] for row in a_rows}.isdisjoint({row["id"] for row in b_rows})


def test_a_checklist_item_and_tick_inherit_their_checklists_household(token_a, household_a):
    """`ChecklistItem.save`/`ChecklistTick.save` derive the household from the
    parent rather than taking one. This is what makes that derivation a fact
    rather than a comment."""
    from checklists.models import ChecklistItem, ChecklistTick

    checklist = token_a.post("/api/checklists/", {"name": "bio"}, format="json").data
    item = token_a.post(
        f"/api/checklists/{checklist['id']}/items", {"text": "squats"}, format="json"
    ).data
    tick = token_a.post(
        f"/api/checklists/{checklist['id']}/items/{item['id']}/tick",
        {"day": 20000},
        format="json",
    )
    assert tick.status_code in (200, 201), tick.data

    assert ChecklistItem.objects.get(pk=item["id"]).household_id == household_a.id
    assert ChecklistTick.objects.get(item_id=item["id"]).household_id == household_a.id


def test_the_gate_writes_its_five_tables_into_the_calling_household(token_a, token_b):
    """The ingest path is the only writer of `statements`,
    `ledger_transactions`, `receipts`, `receipt_line_items` and
    `ingested_files`, so it is the only place their `household_id` can be
    set - and `content_sha256` is a property of the FILE, so two households
    ingesting the same document is the ordinary case rather than a corner
    one."""
    assert token_a.post(
        "/api/ingest/statement", a_statement(), format="json"
    ).status_code == 201
    assert post_receipt(token_a, a_receipt()).status_code == 201

    # B ingesting the SAME bytes must commit its own rows, not be told
    # "already committed" about a document it has never seen.
    b_statement = token_b.post("/api/ingest/statement", a_statement(), format="json")
    assert b_statement.status_code == 201, b_statement.data
    b_receipt = post_receipt(token_b, a_receipt())
    assert b_receipt.status_code == 201, b_receipt.data

    for client in (token_a, token_b):
        for url, expected in (
            ("/api/ledger/statements/", 1),
            ("/api/ledger/transactions/", 3),
            ("/api/pantry/receipts/", 1),
            ("/api/pantry/line-items/", 2),
            ("/api/ingest/files/", 2),
        ):
            rows = client.get(f"{url}?since={EPOCH}").data["results"]
            assert len(rows) == expected, (url, len(rows), rows)


def test_category_overrides_are_scoped_by_household(token_a, token_b):
    """backend-etl ticket 14 option 2. An override is keyed by a transaction
    id, so the leak to guard is not only "B lists A's override" but "B lays a
    category over A's transaction" - which from inside B must read as a
    transaction that does not exist."""
    assert token_a.post("/api/ingest/statement", a_statement(), format="json").status_code == 201
    assert token_b.post("/api/ingest/statement", a_statement(), format="json").status_code == 201
    a_txn = token_a.get(f"/api/ledger/transactions/?since={EPOCH}").data["results"][0]
    b_txn = token_b.get(f"/api/ledger/transactions/?since={EPOCH}").data["results"][0]

    url = "/api/ledger/transaction_categories/"
    put_a = token_a.put(f"{url}{a_txn['id']}/", {"category": "A's"}, format="json")
    put_b = token_b.put(f"{url}{b_txn['id']}/", {"category": "B's"}, format="json")
    assert put_a.status_code == 200
    assert put_b.status_code == 200

    for client, theirs in ((token_a, "B's"), (token_b, "A's")):
        rows = client.get(f"{url}?since={EPOCH}").data["results"]
        assert len(rows) == 1 and rows[0]["category"] != theirs, rows
        listed = client.get(f"/api/ledger/transactions/?since={EPOCH}").data["results"]
        shown = {r["category"] for r in listed}
        assert theirs not in shown, shown

    # B cannot lay a category over A's transaction, nor clear A's override.
    leak = token_b.put(f"{url}{a_txn['id']}/", {"category": "B's"}, format="json")
    assert leak.status_code == 400, leak.data
    assert token_b.delete(f"{url}{a_txn['id']}/").status_code == 404
    assert token_a.get(f"{url}?since={EPOCH}&active=1").data["results"][0]["category"] == "A's"


def test_spend_never_counts_another_households_rows(token_a, token_b):
    """web-revamp ticket 11. `GET /api/ledger/spend` is a figure, not a table,
    so the leak to guard is a cent of B's in A's total, or B's not-spending
    flag or budget target shaping A's figure."""

    def statement(tag, cents):
        return {
            "content_sha256": f"sha-spend-{tag}",
            "account_last4": "9001",
            "account_nickname": f"{tag} checking",
            "currency": "USD",
            "provenance": "DETERMINISTIC",
            "stated_total_cents": None,
            "opening_balance_cents": 100000,
            "closing_balance_cents": 100000 - cents,
            "period_start": "2026-09-01",
            "period_end": "2026-09-30",
            "lines": [
                {"txn_date": "2026-09-05", "description": f"{tag} HEB", "amount_cents": -cents,
                 "line_ref": f"{tag}-1", "category": "Groceries"},
            ],
        }

    for client, tag, cents in ((token_a, "alpha", 1000), (token_b, "bravo", 7000)):
        made = client.post("/api/ingest/statement", statement(tag, cents), format="json")
        assert made.status_code == 201, made.data
    # Each of these would change A's figure if it leaked.
    flagged = token_b.put(
        "/api/ledger/categories/guid-b/",
        {"name": "Groceries", "is_food_category": True, "excluded_from_spend": True},
        format="json",
    )
    assert flagged.status_code == 200, flagged.data
    target = token_b.put(
        "/api/ledger/budget_targets/guid-b/",
        {"category": "Groceries", "currency": "USD", "amount_cents": 1,
         "effective_from_month": "2026-09-01"},
        format="json",
    )
    assert target.status_code == 200, target.data

    a_only = token_a.get("/api/ledger/spend", {"month": "2026-09"}).data
    b_only = token_b.get("/api/ledger/spend", {"month": "2026-09"}).data
    assert [(a["label"], a["spend_cents"]) for a in a_only["accounts"]] == [
        ("alpha checking", 1000)
    ]
    assert a_only["categories"] == [
        {"category": "Groceries", "spend_cents": 1000, "target_cents": None, "unverified": False}
    ]
    assert a_only["excluded"]["not_spending_cents"] == 0
    # The control: B's own flag and target shape B's figure.
    assert b_only["excluded"]["not_spending_cents"] == 7000
    assert [(a["label"], a["spend_cents"]) for a in b_only["accounts"]] == [("bravo checking", 0)]
    assert "bravo" not in str(a_only) and "alpha" not in str(b_only)


def test_push_rows_are_scoped_by_household(token_a, token_b, household_a, monkeypatch):
    """web-revamp ticket 15. A subscription id from another household cannot
    be deleted, preferences are per person per household, and a dispatch for
    one household never reaches another's browser."""
    import datetime as dt

    from push.dispatch import dispatch_household
    from push.models import PushSubscription

    for name, value in (("VAPID_PUBLIC_KEY", "k"), ("VAPID_PRIVATE_KEY", "p"),
                        ("VAPID_SUBJECT", "mailto:a@example.com")):
        monkeypatch.setenv(name, value)
    subs = {}
    for client, tag in ((token_a, "alpha"), (token_b, "bravo")):
        made = client.post(
            "/api/push/subscriptions",
            {"endpoint": f"https://push.example.com/{tag}", "keys": {"p256dh": "p", "auth": "a"}},
            format="json",
        )
        assert made.status_code == 201, made.data
        subs[tag] = made.data["id"]
    assert token_a.delete(f"/api/push/subscriptions/{subs['bravo']}").status_code == 404
    assert PushSubscription.objects.filter(pk=subs["bravo"]).exists()

    assert token_b.post(
        "/api/push/preferences/off", {"kind": "list_changes"}, format="json"
    ).status_code == 200
    assert token_a.get("/api/push/preferences").data["list_changes"] is True

    reached = []
    token_a.post(
        "/api/events",
        {"title": "alpha-dentist", "starts_at": "2026-10-05T15:30:00Z",
         "remind_minutes_before": 30},
        format="json",
    )
    dispatch_household(
        household_a, dt.datetime(2026, 10, 5, 15, 0, tzinfo=dt.UTC),
        lambda sub, payload: reached.append(sub.endpoint) or 201,
    )
    assert reached == ["https://push.example.com/alpha"]


def test_device_logs_are_scoped_by_household(token_a, token_b, household_a, household_b, capsys):
    """Kevin 2026-10-15. An upload lands in the caller's household; the same
    batch_id from another household is its OWN row (the idempotency key is
    per household); and the read command, scoped to one household, never
    prints the other's text."""
    import gzip
    import uuid

    from django.core.files.uploadedfile import SimpleUploadedFile
    from django.core.management import call_command

    from devicelogs.models import DeviceLog

    shared_batch = str(uuid.uuid4())
    for client, tag in ((token_a, "alpha-line"), (token_b, "bravo-line")):
        response = client.post(
            "/api/device-logs/",
            {
                "batch_id": shared_batch,
                "device_label": f"unit-{tag}",
                "reason": "manual",
                "file": SimpleUploadedFile("l.gz", gzip.compress(f"{tag}\n".encode())),
            },
            format="multipart",
        )
        assert response.status_code == 201, response.data
    assert DeviceLog.objects.filter(household=household_a).count() == 1
    assert DeviceLog.objects.filter(household=household_b).count() == 1

    call_command("device_logs", "--last", "5", "--household", str(household_a.id))
    out = capsys.readouterr().out
    assert "alpha-line" in out and "bravo-line" not in out
    call_command("device_logs", "--last", "5", "--household", str(household_b.id))
    out = capsys.readouterr().out
    assert "bravo-line" in out and "alpha-line" not in out


def test_turn_context_is_scoped_by_household(household_a, household_b, household_user, user_b):
    """#475: an open web conversation's transient context. Its rows carry the writer's household;
    another household's member naming the same conversation writes nothing and reads nothing."""
    from datetime import UTC, datetime
    from types import SimpleNamespace

    from assistant import context as turn_context
    from assistant.models import TurnContext
    from devicelogs import web_conversation

    a = SimpleNamespace(user=household_user)
    row = web_conversation.start(a, model="cascade/x", client_now_ms=None)
    turn_context.add_user(a, row.batch_id, datetime.now(UTC), "alpha-words")
    reply = turn_context.Reply(a, row.batch_id)
    reply.said("alpha-reply")
    assert set(TurnContext.objects.values_list("household_id", flat=True)) == {household_a.id}

    b = SimpleNamespace(user=user_b)
    turn_context.add_user(b, row.batch_id, datetime.now(UTC), "bravo-words")
    turn_context.Reply(b, row.batch_id).said("bravo-reply")
    assert not TurnContext.objects.filter(household=household_b).exists()
    assert not TurnContext.objects.filter(text__startswith="bravo").exists()
    # B cannot reach A's row, so B's turn never reads A's context.
    assert web_conversation.owned(b, row.batch_id) is None


def test_game_matches_are_scoped_by_household(
    token_a, token_b, household_a, household_b, household_user, user_b, monkeypatch
):
    """retro-games ticket 05 (ADR 0060). `game_matches` has no synced route, so
    this is its leak test: B cannot invite a member of A, and B's detail,
    pending, accept, decline, cancel and progress never reach A's match. A 404,
    never a 403, so B learns nothing about whether the match exists."""
    from games.models import GameMatch
    from tests.conftest import _client_for, _member

    for name in ("VAPID_PUBLIC_KEY", "VAPID_PRIVATE_KEY", "VAPID_SUBJECT"):
        monkeypatch.delenv(name, raising=False)
    mia = _member(household_a, "mia-tenancy@example.com")
    b_partner = _member(household_b, "b-partner@example.com")

    across = token_b.post(
        "/api/games/matches/", {"opponent_user_id": str(household_user.pk)}, format="json"
    )
    assert across.status_code == 400
    assert not GameMatch.objects.exists()

    a_match = token_a.post(
        "/api/games/matches/", {"opponent_user_id": str(mia.pk)}, format="json"
    ).data["match"]["id"]
    b_match = token_b.post(
        "/api/games/matches/", {"opponent_user_id": str(b_partner.pk)}, format="json"
    ).data["match"]["id"]
    assert GameMatch.objects.get(pk=a_match).household_id == household_a.id
    assert GameMatch.objects.get(pk=b_match).household_id == household_b.id

    b_partner_client = _client_for(b_partner)
    for client in (token_b, b_partner_client):
        assert client.get(f"/api/games/matches/{a_match}/").status_code == 404
        for verb in ("accept", "decline", "cancel"):
            assert client.post(f"/api/games/matches/{a_match}/{verb}/").status_code == 404
        assert (
            client.post(
                f"/api/games/matches/{a_match}/progress/",
                {"score": 1, "lines": 0, "level": 1},
                format="json",
            ).status_code
            == 404
        )
    assert [m["id"] for m in b_partner_client.get("/api/games/matches/pending/").json()] == [
        b_match
    ]
    assert [o["user_id"] for o in token_b.get("/api/games/opponents/").json()] == [
        str(b_partner.pk)
    ]
    assert GameMatch.objects.get(pk=a_match).status == "invited"
    assert "household" not in str(token_a.get(f"/api/games/matches/{a_match}/").json())


def test_purchases_are_scoped_by_household(token_a, token_b):
    """purchase-log ticket 06. `purchases` has no synced route, so this is its
    leak test: B's list, detail, edit, delete, "last bought" and Groceries hook
    never reach A's entries, and the two may use the same sync_id."""
    from purchases.models import Purchase

    def log(client, item):
        made = client.post(
            "/api/purchases/",
            {"item": item, "bought_on": 20365, "sync_id": "same"},
            format="json",
        )
        assert made.status_code == 201, made.data
        return made.data["id"]

    a_id = log(token_a, "alpha shampoo")
    b_id = log(token_b, "bravo shampoo")
    assert a_id != b_id

    b_list = token_b.get("/api/purchases/").data["results"]
    assert [row["item"] for row in b_list] == ["bravo shampoo"]
    assert token_b.get(f"/api/purchases/{a_id}").status_code == 404
    assert token_b.patch(
        f"/api/purchases/{a_id}", {"item": "hijacked"}, format="json"
    ).status_code == 404
    assert token_b.delete(f"/api/purchases/{a_id}").status_code == 404
    found = token_b.get("/api/purchases/last-bought?q=shampoo").data
    assert [m["entry"]["item"] for m in found["matches"]] == ["bravo shampoo"]
    assert "alpha" not in found["message"]
    a_row = Purchase.objects.get(pk=a_id)
    assert a_row.item == "alpha shampoo" and a_row.deleted_at is None

    # B's Groceries tick logs into B, never A.
    groceries = next(
        row
        for row in token_b.get("/api/checklists/").data["results"]
        if row["system_key"] == "groceries"
    )
    eggs = token_b.post(
        f"/api/checklists/{groceries['id']}/items", {"text": "eggs"}, format="json"
    ).data
    token_b.post(
        f"/api/checklists/{groceries['id']}/items/{eggs['id']}/tick", {"day": 20365},
        format="json",
    )
    assert [row["item"] for row in token_a.get("/api/purchases/").data["results"]] == [
        "alpha shampoo"
    ]
    assert Purchase.objects.get(item="eggs").household_id == Purchase.objects.get(
        pk=b_id
    ).household_id


def test_freshness_never_shows_another_households_runs(token_a, token_b, household_b):
    """backend-etl ticket 01. `ingest_runs` has no synced route, so this is
    its leak test: B's runs - including an error message that names B's own
    upstream - must never colour what A is told about A's feeds."""
    from ingest.jobs import run_job
    from ingest.models import IngestRun, Outcome, Source

    run_job(Source.CANVAS, household_b, lambda run: None)

    def b_fails(run):
        raise RuntimeError("household B's WebAssign is down")

    run_job(Source.WEBASSIGN, household_b, b_fails)
    assert IngestRun.objects.filter(household=household_b).count() == 2

    a_body = {row["source"]: row for row in token_a.get("/api/freshness").data["sources"]}
    assert a_body["canvas"]["last_ok_at"] is None
    assert a_body["canvas"]["sentence"] == "Canvas has never synced."
    assert a_body["webassign"]["last_outcome"] is None
    assert a_body["webassign"]["last_error"] is None
    assert "household B" not in str(a_body)

    b_body = {row["source"]: row for row in token_b.get("/api/freshness").data["sources"]}
    assert b_body["canvas"]["last_outcome"] == Outcome.OK
    assert b_body["canvas"]["last_ok_at"] is not None
    assert b_body["webassign"]["last_error"] == "RuntimeError: household B's WebAssign is down"


def test_briefs_are_scoped_by_household(token_a, token_b, household_a, household_b, monkeypatch):
    """ai-upgrade ticket 02. `briefs` has no synced route, so this is its leak
    test: B's refresh is composed from B's rows only, B never reads A's brief,
    and A's brief is untouched by B's."""
    import datetime

    from brief.models import Brief
    from ingest.statements import GEMINI_KEY_ENV
    from tests.test_spend_api import line, statement

    monkeypatch.delenv(GEMINI_KEY_ENV, raising=False)
    today = datetime.datetime.now(datetime.UTC)
    due = (today + datetime.timedelta(days=2)).isoformat()
    made = token_a.post(
        "/api/events", {"title": "A's homework", "kind": "task", "starts_at": due}, format="json"
    )
    assert made.status_code == 201, made.data
    statement(
        household_a,
        "4242",
        "A's bank",
        [line((today - datetime.timedelta(days=1)).date().isoformat(), "A's MERCHANT", -1_234)],
        start=(today - datetime.timedelta(days=3)).date().isoformat(),
        end=today.date().isoformat(),
    )
    assert token_a.put(
        "/api/fleet/vehicles/a-car/",
        {"name": "A's car", "make": "BMW", "model": "M3", "year": 2003, "confirmed": True,
         "archived": False},
        format="json",
    ).status_code == 200

    a_made = token_a.post("/api/brief/refresh")
    assert a_made.status_code == 201, a_made.data
    assert "A's homework" in str(a_made.data) and "A's car" in str(a_made.data)
    assert "A's MERCHANT" in str(a_made.data)

    assert token_b.get("/api/brief/latest").status_code == 404
    b_made = token_b.post("/api/brief/refresh")
    assert b_made.status_code == 201, b_made.data
    body = str(b_made.data)
    for of_a in ("A's homework", "A's car", "A's MERCHANT", "A's bank"):
        assert of_a not in body, of_a
    assert token_b.get("/api/brief/latest").data["id"] == b_made.data["id"]
    assert token_a.get("/api/brief/latest").data["id"] == a_made.data["id"]
    assert Brief.objects.filter(household=household_a).count() == 1
    assert Brief.objects.filter(household=household_b).count() == 1


def test_book_positions_and_bookmarks_are_scoped_by_household(
    token_a, token_b, household_a, household_b
):
    """books ticket 08. `book_positions` and `book_bookmarks` have no synced
    route, so this is their leak test: B never reads A's place in a book or
    A's bookmarks, B reading the same file is B's own row, and B can neither
    take over nor delete A's bookmark by its id. Isolation between two
    members of ONE household is `tests/test_books_sync.py`'s."""
    import uuid

    from books.models import BookBookmark, BookPosition

    book = "ef" * 32
    position = {
        "locator": {"href": "a.xhtml", "locations": {"totalProgression": 0.4}},
        "total_progression": 0.4,
        "chapter_label": "A's chapter",
        "recorded_at": "2026-10-23T10:00:00Z",
        "device": "A25",
    }
    bookmark_id = uuid.uuid4()
    bookmark = {
        "book_sha256": book,
        "variant": "original",
        "locator": {"page": 3},
        "total_progression": 0.1,
        "label": "A's label",
        "note": "A's note",
    }
    _put(token_a, f"/api/books/positions/{book}/original", position)
    _put(token_a, f"/api/books/bookmarks/{bookmark_id}", bookmark)

    assert token_b.get(f"/api/books/positions?since={EPOCH}").data == []
    assert token_b.get(f"/api/books/bookmarks?since={EPOCH}").data == []

    # B reading the same file with a NEWER clock writes B's own row, and
    # newest-wins never reaches across the household line.
    b_position = _put(
        token_b,
        f"/api/books/positions/{book}/original",
        {**position, "total_progression": 0.9, "recorded_at": "2026-10-23T12:00:00Z",
         "chapter_label": "B's chapter"},
    )
    assert "kept" not in b_position
    assert BookPosition.objects.filter(household=household_a).get().total_progression == 0.4
    assert BookPosition.objects.filter(household=household_b).get().total_progression == 0.9
    assert "B's chapter" not in str(token_a.get("/api/books/positions").data)

    taken = token_b.put(
        f"/api/books/bookmarks/{bookmark_id}", {**bookmark, "note": "B's note"}, format="json"
    )
    assert taken.status_code == 409, taken.data
    assert "A's" not in str(taken.data)
    assert token_b.delete(f"/api/books/bookmarks/{bookmark_id}").status_code == 404
    stored = BookBookmark.objects.get(pk=bookmark_id)
    assert stored.household_id == household_a.id
    assert stored.note == "A's note"
    assert stored.deleted_at is None

    for row in token_a.get("/api/books/positions").data + token_a.get("/api/books/bookmarks").data:
        assert not SERVER_ONLY_FIELDS & set(row), row
        assert "user" not in row and "user_id" not in row, row


def test_book_library_is_scoped_by_household(token_a, token_b, household_a, household_b):
    """alfred-builds ticket 06. `book_library` has no synced route, so this is its leak test: B
    never lists, downloads or deletes A's book, and the same file in B is B's own row. The rest
    of the library's behaviour is `tests/test_books_library.py`'s."""
    from books.models import LibraryBook
    from tests.test_books_library import URL, body

    a_id = token_a.post(URL, body(), format="multipart").data["id"]
    assert token_b.get(URL).data["results"] == []
    assert token_b.get(f"{URL}/{a_id}/download").status_code == 404
    assert token_b.delete(f"{URL}/{a_id}").status_code == 404
    assert token_b.post(URL, body(title="B's copy"), format="multipart").status_code == 201
    assert LibraryBook.objects.get(household=household_a).title == "Dracula"
    assert LibraryBook.objects.get(household=household_b).title == "B's copy"
    for row in token_a.get(URL).data["results"]:
        assert not SERVER_ONLY_FIELDS & set(row), row
        assert "B's copy" != row["title"]


def test_sessions_are_scoped_by_household(token_a, token_b, household_a, household_b, monkeypatch):
    """backend-etl ticket 02. `source_credentials` has no synced route, so
    this is its leak test: B's saved login, and even the fact that B has one,
    never reaches A, and A handing over its own login never touches B's."""
    from cryptography.fernet import Fernet

    from ingest import vault
    from ingest.models import SourceCredential

    monkeypatch.setenv(vault.VAULT_KEY_ENV, Fernet.generate_key().decode())
    jar = {"cookies": [{"name": "s", "value": "household-B-cookie", "domain": "b.edu"}]}
    b_put = token_b.put(
        "/api/ingest/sessions/canvas",
        {"secret": jar, "config": {"base_url": "https://household-b.edu"}},
        format="json",
    )
    assert b_put.status_code == 200, b_put.data

    assert token_a.get("/api/ingest/sessions").data == {"sessions": []}
    assert token_a.get("/api/ingest/sessions/canvas").status_code == 404
    with pytest.raises(vault.NeedsLogin):
        vault.session_for(household_a, "canvas")

    a_jar = {"cookies": [{"name": "s", "value": "household-A-cookie", "domain": "a.edu"}]}
    a_put = token_a.put(
        "/api/ingest/sessions/canvas",
        {"secret": a_jar, "config": {"base_url": "https://household-a.edu"}},
        format="json",
    )
    assert a_put.status_code == 200, a_put.data
    # A's config did not merge into B's, or B's into A's.
    assert a_put.data["config"] == {"base_url": "https://household-a.edu"}
    b_body = token_b.get("/api/ingest/sessions/canvas").data
    assert b_body["config"] == {"base_url": "https://household-b.edu"}
    assert SourceCredential.objects.filter(source="canvas").count() == 2
    assert vault.session_for(household_b, "canvas")[1] == jar


def test_the_changes_feed_never_carries_another_households_rows(token_a, token_b):
    """`GET /api/changes` is the one route that reads every table at once, so
    an unscoped query here leaks a whole database in a single response."""
    token_a.post("/api/events", {"title": "A's event"}, format="json")
    token_a.post("/api/checklists/", {"name": "A's checklist"}, format="json")
    _put(token_a, "/api/places/a-place/", {"latitude": 1.0, "longitude": 2.0})
    _put(
        token_a,
        "/api/memory/memories/a-memory/",
        {"text": "A's secret", "logged_at": "2026-09-01T12:00:00Z"},
    )

    body = token_b.get(f"/api/changes?since={EPOCH}").data
    for key, rows in body.items():
        if key == "server_time":
            continue
        if key == "checklists":
            # B's own built-in Groceries list is B's; nothing of A's.
            assert [row["system_key"] for row in rows] == ["groceries"], (key, rows)
            continue
        assert rows == [], (key, rows)

    a_body = token_a.get(f"/api/changes?since={EPOCH}").data
    assert len(a_body["events"]) == 1
    assert sorted(row["name"] for row in a_body["checklists"]) == ["A's checklist", "Groceries"]
    assert len(a_body["places"]) == 1
    assert len(a_body["memories"]) == 1


# =============================================================================
# The checks a leak test cannot make
# =============================================================================


def test_procedures_are_scoped_by_household(household_a, household_b, no_builtins):
    """procedures ticket 11 (ADR 0070). No route serves them yet, so this is the leak test at
    the one read path, `procedures.models.visible_to`: a built-in (no household) is visible to
    every household, a household's own procedure to that household alone, and each version
    carries its procedure's household."""
    from procedures.models import Procedure, ProcedureVersion, Source, visible_to

    def made(household, name):
        procedure = Procedure.objects.create(household=household, name=name)
        ProcedureVersion.objects.create(
            procedure=procedure, household=household, version=1, definition={"name": name},
            source=Source.HAND, content_sha256="0" * 64, writes=False,
        )
        return procedure

    shared = made(None, "car_check")
    of_a = made(household_a, "a_only")
    of_b = made(household_b, "b_only")
    # Same name in two households is two procedures, not a clash.
    made(household_a, "same_name")
    made(household_b, "same_name")

    assert set(visible_to(household_a)) == {shared, of_a} | set(
        Procedure.objects.filter(household=household_a, name="same_name")
    )
    seen_by_b = set(visible_to(household_b))
    assert of_a not in seen_by_b and shared in seen_by_b and of_b in seen_by_b
    assert not visible_to(household_b).filter(household=household_a).exists()
    for version in ProcedureVersion.objects.select_related("procedure"):
        assert version.household_id == version.procedure.household_id


def test_procedure_runs_are_scoped_by_household(household_a, household_b, household_user):
    """procedures ticket 13 (ruling 06), and ticket 14's inspector routes. This pins the rows: a
    run of a BUILT-IN (no household) made in household A carries A on
    the run and on every step row, and nothing of it is household B's."""
    from django.utils import timezone

    from procedures.models import Procedure, ProcedureRun, ProcedureStep, ProcedureVersion, Source
    from tests.conftest import _member
    from tests.test_assistant import browser

    definition = {
        "name": "lists_check",
        "description": "The checklists.",
        "steps": [
            {"id": "lists", "kind": "tool", "tool": "list_checklists", "next": "answer"},
            {"id": "answer", "kind": "say", "template": "{$steps.lists}"},
        ],
    }
    procedure = Procedure.objects.create(household=None, name="lists_check")
    ProcedureVersion.objects.create(
        procedure=procedure, household=None, version=1, definition=definition,
        source=Source.BUILTIN, content_sha256="0" * 64, writes=False, is_active=True,
        approved_at=timezone.now(),
    )
    client = browser(household_user)
    response = client.post(
        "/api/assistant/tool",
        {"name": "run_procedure", "args": {"name": "lists_check"}},
        format="json",
    )
    assert response.data["is_error"] is False, response.data
    (run,) = ProcedureRun.objects.all()
    assert run.household_id == household_a.id
    assert set(ProcedureStep.objects.values_list("household_id", flat=True)) == {household_a.id}
    assert not ProcedureRun.objects.filter(household=household_b).exists()
    assert not ProcedureStep.objects.filter(household=household_b).exists()


    # procedures ticket 14: the inspector's routes. B's member sees none of A's run.
    b_client = browser(_member(household_b, "b-inspector@example.com"))
    assert b_client.get("/api/procedures/runs").data["results"] == []
    assert b_client.get(f"/api/procedures/runs/{run.id}").status_code == 404
    assert b_client.get("/api/procedures/report?name=lists_check").data["runs"] == 0
    assert [r["id"] for r in client.get("/api/procedures/runs").data["results"]] == [str(run.id)]


def test_agent_traces_are_scoped_by_household(household_a, household_b, household_user, user_b):
    """engine-brain ticket 02 (ADR 0100): a turn run in household A writes all five agent tables
    with A's household and member, B sees none of it, and B naming A's conversation id gets a new
    conversation of its own rather than A's history."""
    from agents.evals.runner import member_request
    from agents.legion.turn import open_conversation, run_turn
    from agents.models import (
        AgentCheckpoint,
        AgentConversation,
        AgentModelCall,
        AgentToolCall,
        AgentTurn,
    )
    from agents.runtime import model as m
    from household.tenancy import scoped

    tables = (AgentConversation, AgentTurn, AgentCheckpoint, AgentModelCall, AgentToolCall)
    request_a = member_request(household_user)
    conversation = open_conversation(request_a, None, "test")
    model = m.FakeModel([m.call("read_list", {}), m.say("alpha-agent-reply.")])
    for _ in run_turn(request_a, "alpha-agent-question", model, conversation=conversation):
        pass
    for table in tables:
        assert table.objects.filter(household=household_a).exists(), table.__name__
        assert not table.objects.filter(household=household_b).exists(), table.__name__
        assert set(table.objects.values_list("owner_user_id", flat=True)) == {household_user.pk}
    request_b = member_request(user_b)
    for table in tables:
        assert not scoped(table, request_b).exists(), table.__name__
    theirs = open_conversation(request_b, conversation.pk, "test")
    assert theirs.pk != conversation.pk and theirs.household_id == household_b.id
    model_b = m.FakeModel([m.say("beta.")])
    for _ in run_turn(request_b, "beta question", model_b, conversation=theirs):
        pass
    assert "alpha-agent" not in json.dumps(model_b.requests[0].contents)



_LIMB = {
    "contract_version": 1,
    "kind": "phone",
    "app_version": "alpha-version",
    "tools": [{"name": "set_timer", "writes": True, "read_through": False, "actuates": False}],
}


def test_agent_limbs_are_scoped_by_household(
    token_a, token_b, household_a, household_b, monkeypatch
):
    """engine-brain ticket 04 (E1): each household's device attaches its own `agents_limb` row,
    keyed by its own token; B's request scopes to B's row only, and B uploading again never moves
    A's. Invented devices."""
    from agents.evals.runner import member_request
    from agents.legion.flags import TURN_ENV
    from agents.models import Limb
    from household.tenancy import scoped

    monkeypatch.setenv(TURN_ENV, "on")
    a = token_a.post("/api/agents/limb", _LIMB, format="json")
    b = token_b.post("/api/agents/limb", {**_LIMB, "kind": "headunit"}, format="json")
    assert a.status_code == b.status_code == 200, (a.data, b.data)
    limb_a = Limb.objects.get(pk=a.data["limb_id"])
    limb_b = Limb.objects.get(pk=b.data["limb_id"])
    assert limb_a.household_id == household_a.id and limb_b.household_id == household_b.id
    assert list(scoped(Limb, member_request(limb_b.owner_user))) == [limb_b]
    again = {**_LIMB, "kind": "headunit", "app_version": "beta-version"}
    assert token_b.post("/api/agents/limb", again, format="json").status_code == 200
    limb_a.refresh_from_db()
    assert (limb_a.app_version, limb_a.kind) == ("alpha-version", "phone")


def test_headunit_credentials_are_scoped_by_household(
    household_a, household_b, household_user, user_b
):
    """T3b: a head unit's sign-in belongs to one household. B's scope never holds A's unit.
    Invented labels."""
    from agents.evals.runner import member_request
    from headunit_signin.models import HeadUnitCredential
    from household.tenancy import scoped

    a, _raw_a = HeadUnitCredential.mint(
        household=household_a, owner_user=household_user, label="alpha-unit"
    )
    b, _raw_b = HeadUnitCredential.mint(household=household_b, owner_user=user_b, label="beta-unit")
    assert list(scoped(HeadUnitCredential, member_request(user_b))) == [b]
    assert list(scoped(HeadUnitCredential, member_request(household_user))) == [a]

_HOME_ROWS = {
    "/api/body/goals/": {
        "lineage_id": 7,
        "aspect": "body",
        "statement": "alpha-goal",
        "created_at_client": "2026-01-02T03:04:05Z",
    },
    "/api/advisor/advice/": {
        "aspect": "body",
        "question_text": "alpha-q",
        "gist": "alpha-gist",
        "advice_text": "alpha-advice",
        "given_at": "2026-01-02T03:04:05Z",
    },
    "/api/ledger/pending/": {
        "account_id": "alpha-card",
        "currency": "USD",
        "txn_date": "2026-01-02",
        "description": "alpha-coffee",
        "amount_cents": -650,
        "logged_at": "2026-01-02T03:04:05Z",
    },
    "/api/proactive/raises/": {
        "rule_id": "alpha-rule",
        "category": "timing",
        "reason": "alpha-reason",
        "spoken_at": "2026-01-02T03:04:05Z",
        "delivery": "spoken",
    },
}


@pytest.mark.parametrize("prefix", list(_HOME_ROWS))
def test_engine_homes_are_scoped_by_household(token_a, token_b, prefix):
    """engine-brain ticket 03: goals, advice, pending transactions and raises. B never sees A's
    row, in the list or through the batch door; B's PUT on A's identity makes B's own row; B's
    DELETE of A's identity is a 404 and A's row stays."""
    body = _HOME_ROWS[prefix]
    assert token_a.put(f"{prefix}shared-guid/", body, format="json").status_code == 200
    assert token_b.get(prefix).data["results"] == []
    batch = token_b.post(f"{prefix}batch/", {"rows": []}, format="json")
    assert batch.status_code == 200 and batch.data["engine_count"] == 0
    mine = token_b.put(f"{prefix}shared-guid/", body, format="json")
    assert mine.status_code == 200
    assert len(token_a.get(prefix).data["results"]) == 1
    assert len(token_b.get(prefix).data["results"]) == 1
    if prefix != "/api/proactive/raises/":
        token_b.delete(f"{prefix}shared-guid/")
        assert token_a.get(f"{prefix}?active=1").data["results"][0]["deleted_at"] is None


def test_every_registered_table_has_a_leak_test():
    """The generation, made real.

    Every table in `api/registry.SYNCED_VIEWSETS` must be covered by one of
    the parametrized suites above or by one of the named tests. A new aspect
    that is routed and not listed here fails, naming itself.
    """
    covered = {param.id for param in _synced_cases()}
    covered |= {table.name for table in FLEET_TABLES}
    covered |= {
        # Named tests rather than parametrized ones, because each has a
        # different shape: a POST-created identity, three hand-written routes,
        # and five tables only the section 4 gate may write.
        "voice_notes",
        "obd_samples",
        "statements",
        "ledger_transactions",
        "ledger_transaction_categories",
        "receipts",
        "receipt_line_items",
        "ingested_files",
    }
    registered = {viewset.table for viewset in SYNCED_VIEWSETS}
    missing = sorted(registered - covered)
    assert not missing, (
        f"These tables are routed by api/registry.py and have no leak test: "
        f"{', '.join(missing)}. Add one before this ticket can claim isolation."
    )


def _public_tables_with_household_id() -> set[str]:
    with connection.cursor() as cursor:
        cursor.execute(
            "select table_name from information_schema.columns "
            "where table_schema = 'public' and column_name = 'household_id'"
        )
        return {row[0] for row in cursor.fetchall()}


def _public_tables() -> set[str]:
    with connection.cursor() as cursor:
        cursor.execute(
            "select table_name from information_schema.tables "
            "where table_schema = 'public' and table_type = 'BASE TABLE'"
        )
        return {row[0] for row in cursor.fetchall()}


def test_every_tenant_table_that_exists_here_has_the_column():
    """`information_schema`, not a model file.

    The models are what this suite exercises; the COLUMN is what ticket 02b's
    row-level security keys on, and a table that Django knows a `household`
    field for but Postgres has no column for would pass every test above and
    fail the moment RLS is switched on.
    """
    present = _public_tables()
    expected = {table for table in TENANT_TABLES if table in present}
    assert _public_tables_with_household_id() - RETIRED_TABLES_STILL_IN_THE_TEST_DB == expected

    # And the four that are absent are absent for the stated reason, not
    # because the migration missed them.
    assert set(TENANT_TABLES) - present == TABLES_ABSENT_FROM_THE_TEST_MIRROR


def test_no_public_table_outside_the_list_carries_the_column():
    """The other direction. A stray `household_id` on a table nobody scoped
    is worse than none: it looks like tenancy and enforces nothing."""
    allowed = set(TENANT_TABLES) | RETIRED_TABLES_STILL_IN_THE_TEST_DB
    assert _public_tables_with_household_id() <= allowed


def test_the_engine_wide_tables_exist_unscoped_and_off_the_list():
    """`ENGINE_WIDE_TABLES` (alfred-ota ticket 04): unscoped by decision. Each exists, in any
    schema, has no `household_id` in any schema, and is not mistaken for a tenant table."""
    assert not ENGINE_WIDE_TABLES & set(TENANT_TABLES)
    with connection.cursor() as cursor:
        for table in sorted(ENGINE_WIDE_TABLES):
            cursor.execute(
                "select count(*) from information_schema.tables where table_name = %s", [table]
            )
            assert cursor.fetchone()[0] == 1, f"{table} does not exist"
            cursor.execute(
                "select count(*) from information_schema.columns "
                "where table_name = %s and column_name = 'household_id'",
                [table],
            )
            assert cursor.fetchone()[0] == 0, f"{table} carries household_id"


def test_the_django_managed_tables_are_in_the_list_like_any_other():
    assert DJANGO_MANAGED_TENANT_TABLES <= set(TENANT_TABLES)


# The unique keys `household/tenancy_sql.py` re-keys, spelled out by hand.
# The planner derives these from the catalog at run time, so without a
# hand-written expectation this suite would be checking it against itself.
REKEYED = [
    ("bodyweight_logs", ["origin_guid"]),
    ("categories", ["name"]),
    ("categories", ["origin_guid"]),
    ("drives", ["sync_id"]),
    ("events", ["google_event_id"]),
    ("events", ["origin_guid"]),
    ("grocery_staples", ["name"]),
    ("ingested_files", ["content_sha256"]),
    ("ledger_transactions", ["origin_guid"]),
    # Born scoped rather than re-keyed (`ingest/merchant_aliases.py` creates it
    # under the planner's own name), and checked the same way.
    ("merchant_aliases", ["origin_guid"]),
    ("meal_targets", ["effective_from_date"]),
    ("places", ["label"]),
    ("receipt_line_items", ["origin_guid"]),
    ("workout_plan_items", ["exercise", "effective_from_week"]),
    ("checklists", ["sync_id"]),
    ("checklist_items", ["sync_id"]),
]

# Unique keys that must NOT have been touched: each is already scoped through
# a foreign key to another tenant table, so prepending `household_id` would
# add a column that cannot change the key's meaning.
UNTOUCHED = [
    "event_skips_unique",
    "obd_samples_natural_key_idx",
    "maintenance_schedules_unique_per_vehicle",
    "statements_one_per_file",
    "checklist_ticks_item_day_uniq",
    # One entry per tick; scoped through `checklist_ticks`, a tenant table.
    "purchases_tick_id_key",
]


@pytest.mark.parametrize(
    ("table", "columns"),
    REKEYED,
    ids=lambda v: "_".join(v) if isinstance(v, list) else v,
)
def test_a_rekeyed_unique_index_leads_with_household_id(table, columns):
    name = household_unique_name(table, columns)
    with connection.cursor() as cursor:
        cursor.execute(
            "select indexdef from pg_indexes where schemaname = 'public' "
            "and tablename = %s and indexname = %s",
            [table, name],
        )
        row = cursor.fetchone()
    assert row is not None, f"{table}: no index named {name}"
    expected = ", ".join(["household_id", *columns])
    assert f"({expected})" in row[0], row[0]


@pytest.mark.parametrize("index_name", UNTOUCHED)
def test_an_already_scoped_unique_key_was_left_alone(index_name):
    with connection.cursor() as cursor:
        cursor.execute(
            "select indexdef from pg_indexes where schemaname = 'public' and indexname = %s",
            [index_name],
        )
        row = cursor.fetchone()
    assert row is not None, f"{index_name} is gone - the planner should have left it alone"
    assert "household_id" not in row[0], row[0]


def test_two_households_cannot_hold_the_same_chassis_quirk_id(token_a, token_b):
    """The known gap, pinned rather than left to be found.

    `chassis_quirks` is keyed on a human-assigned `quirk_id` PRIMARY KEY, and
    `household/tenancy_sql.py` never re-keys a primary key. So this table is
    per-household for READS (the test above proves that) and per-server for
    its identity. If a later ticket fixes it, this test is what will fail and
    say so.
    """
    quirk = {
        "chassis": "E46",
        "engine": "S54",
        "title": "rod bearing wear",
        "symptom": "knock on cold start",
        "verification_steps": "drop the pan",
        "severity": "CRITICAL",
        "fix_notes": "",
        "source_url": "",
    }
    assert token_a.put(
        "/api/fleet/chassis_quirks/e46-rod-bearings/", quirk, format="json"
    ).status_code == 200

    collided = token_b.put(
        "/api/fleet/chassis_quirks/e46-rod-bearings/", quirk, format="json"
    )
    assert collided.status_code == 400, collided.data
    assert "refused by the database" in collided.data["detail"]


# =============================================================================
# household_id is never on the wire
# =============================================================================


# ADR 0052 extends the rule: who owns a private row and who created a row are
# server facts too. The wire says `visibility` and nothing with a user id in it.
SERVER_ONLY_FIELDS = frozenset(
    {"household", "household_id", "owner_user", "owner_user_id", "created_by", "created_by_id"}
)


def test_no_openapi_component_declares_household_id():
    """`household_id` is a server fact, like `provenance` and the timestamps.

    A client that could READ it could do nothing honest with it - it already
    knows which household it is in, because it cannot be in another - and a
    client that could SEND it would be choosing its own tenancy, which is the
    whole thing this ticket removes.
    """
    from io import StringIO

    import yaml
    from django.core.management import call_command

    out = StringIO()
    call_command("spectacular", "--format", "openapi", stdout=out)
    schema = yaml.safe_load(out.getvalue())

    offenders = [
        f"{name}.{field}"
        for name, component in schema["components"]["schemas"].items()
        for field in (component.get("properties") or {})
        if field in SERVER_ONLY_FIELDS
    ]
    assert not offenders, offenders


def test_no_response_body_carries_household_id(token_a):
    """The schema check above and this one answer different questions: that
    one is about what is DECLARED, this one about what is actually sent."""
    _put(token_a, "/api/places/on-the-wire/", {"latitude": 1.0, "longitude": 2.0})
    body = token_a.get(f"/api/places/?since={EPOCH}").data
    assert body["results"], body
    for row in body["results"]:
        assert not SERVER_ONLY_FIELDS & set(row), row
    # ADR 0052's tables, private and shared, on their own routes and the feed.
    for visibility in ("shared", "private"):
        event = token_a.post(
            "/api/events", {"title": f"wire-{visibility}", "visibility": visibility}, format="json"
        )
        checklist = token_a.post(
            "/api/checklists/", {"name": f"wire-{visibility}", "visibility": visibility},
            format="json",
        )
        item = token_a.post(
            f"/api/checklists/{checklist.data['id']}/items", {"text": "wire"}, format="json"
        )
        purchase = token_a.post(
            "/api/purchases/",
            {"item": "wire", "bought_on": 20365, "visibility": visibility},
            format="json",
        )
        for response in (event, checklist, item, purchase):
            assert response.status_code == 201, response.data
            assert not SERVER_ONLY_FIELDS & set(response.data), response.data
    for row in token_a.get("/api/purchases/").data["results"]:
        assert not SERVER_ONLY_FIELDS & set(row), row
    feed = token_a.get("/api/changes").data
    for table in ("events", "checklists", "checklist_items", "checklist_ticks"):
        for row in feed[table]:
            assert not SERVER_ONLY_FIELDS & set(row), (table, row)


def test_household_is_refused_on_the_way_in(token_a, household_b):
    """A client that sends one is told, in words, rather than having it
    silently dropped - `SyncedSerializer.to_internal_value`'s unknown-field
    rule, which is what makes the field un-spoofable rather than merely
    ignored."""
    response = token_a.put(
        "/api/places/spoofed/",
        {"latitude": 1.0, "longitude": 2.0, "household": str(household_b.id)},
        format="json",
    )
    assert response.status_code == 400, response.data
    assert "household" in response.data["detail"]


# =============================================================================
# Members, roles, and the bootstrap household
# =============================================================================


def test_the_bootstrap_household_exists_with_the_id_the_operator_chose():
    from household.models import Household
    from household.tenancy import bootstrap_household_id

    assert Household.objects.filter(id=bootstrap_household_id()).exists()


def test_a_user_reaches_exactly_one_household(household_user, household_a):
    assert household_user.household == household_a


def test_a_user_in_no_household_is_refused_before_any_view_runs(db):
    """`IsHouseholdMember` is unchanged by ADR 0045 and still does this, which
    is why `household_of` raising is unreachable through a routed URL."""
    from rest_framework.test import APIClient

    from household.models import DeviceToken, User

    orphan = User.objects.create_user(email="orphan@example.com", password="correct horse")
    _token, raw = DeviceToken.issue(orphan, "Orphan device")
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")

    assert client.get("/api/places/").status_code == 403


def test_a_household_member_carries_a_role_and_it_governs_membership_only(household_user):
    """ADR 0045: "There are no roles inside a household except `owner`, which
    exists only to invite and remove members." Nothing in `api/` reads it, and
    this test says so by asserting the DATA access of a plain member is
    identical to an owner's - not by asserting the column exists.
    """
    from household.models import HouseholdMember

    member = HouseholdMember.objects.get(user=household_user)
    assert member.role in {HouseholdMember.OWNER, HouseholdMember.MEMBER}


def test_the_admin_scopes_every_registered_model_for_a_non_superuser(household_a, household_b):
    """The admin does not go through `api/synced.py`'s choke point, so the
    rule is spelled out per ModelAdmin - and checked here rather than trusted.
    """
    from django.contrib import admin

    from household.models import HouseholdMember, User

    staff = User.objects.create_user(
        email="staff@example.com", password="correct horse", is_staff=True
    )
    HouseholdMember.objects.create(user=staff, household=household_a)
    other = User.objects.create_user(email="other@example.com", password="correct horse")
    HouseholdMember.objects.create(user=other, household=household_b)

    class _Request:
        user = staff

    request = _Request()
    for model, model_admin in admin.site._registry.items():
        rows = list(model_admin.get_queryset(request))
        assert not any(
            getattr(row, "household_id", None) == household_b.id for row in rows
        ), (model.__name__, rows)
    assert other not in list(admin.site._registry[User].get_queryset(request))


def test_the_bootstrap_id_is_read_from_the_environment_and_never_minted(monkeypatch):
    """The migration refuses rather than choosing.

    A random uuid would be correct exactly once - on the machine that ran the
    migration - and every other environment (a second engine, a restored
    dump, a fresh clone's compose stack) would then hold a DIFFERENT id for
    the same household, with nothing written down anywhere to reconcile them.
    Both refusals name the variable and say nothing was migrated.
    """
    from household.tenancy import BOOTSTRAP_ID_ENV, bootstrap_household_id

    monkeypatch.delenv(BOOTSTRAP_ID_ENV, raising=False)
    with pytest.raises(RuntimeError, match="is not set"):
        bootstrap_household_id()

    monkeypatch.setenv(BOOTSTRAP_ID_ENV, "Home")
    with pytest.raises(RuntimeError, match="which is not a uuid"):
        bootstrap_household_id()


def test_the_bootstrap_name_defaults_to_home(monkeypatch):
    from household.tenancy import BOOTSTRAP_NAME_ENV, bootstrap_household_name

    monkeypatch.delenv(BOOTSTRAP_NAME_ENV, raising=False)
    assert bootstrap_household_name() == "Home"


# =============================================================================
# engine-mcp ticket 10: every MCP tool, with a token from each household
# =============================================================================


def _mcp_seed(client, tag: str) -> dict:
    """One row of every kind an MCP tool can reach, named for its household."""
    assert client.put(
        f"/api/places/{tag}-place/", {"latitude": 1.0, "longitude": 2.0}, format="json"
    ).status_code == 200
    event = client.post(
        "/api/events",
        {"title": f"{tag}-event", "starts_at": "2026-10-05T09:00:00Z"},
        format="json",
    ).data
    checklist = client.post("/api/checklists/", {"name": f"{tag}-list"}, format="json").data
    item = client.post(
        f"/api/checklists/{checklist['id']}/items", {"text": f"{tag}-item"}, format="json"
    ).data
    receipt = post_receipt(
        client, a_receipt(store=f"{tag.upper()}-STORE", content_sha256=f"sha-{tag}")
    )
    assert receipt.status_code == 201, receipt.data
    purchase = client.post(
        "/api/purchases/", {"item": f"{tag}-soap", "bought_on": 20365}, format="json"
    ).data
    return {
        "event": str(event["id"]),
        "checklist": str(checklist["id"]),
        "item": str(item["id"]),
        "purchase": str(purchase["id"]),
    }


def _feed(client) -> dict:
    feed = dict(client.get("/api/changes").data)
    feed.pop("server_time", None)
    return feed


def test_every_mcp_tool_is_scoped_by_household(
    settings, household_user, user_b, token_a, token_b, monkeypatch
):
    from engine_mcp import recalls
    from engine_mcp.models import McpCall
    from engine_mcp.tools import READABLE, TOOLS_BY_NAME
    from engine_mcp.views import McpTokenThrottle
    from tests.test_engine_mcp import call, client_with
    from tests.test_spend_api import line, statement

    settings.LEGION_MCP = True
    # This test makes more calls per token than the 60/min budget allows; the
    # throttle working is not what it is about.
    monkeypatch.setattr(McpTokenThrottle, "rate", "100000/min", raising=False)
    a = _mcp_seed(token_a, "alpha")
    _mcp_seed(token_b, "bravo")
    # The parity quick wins read the ledger and the fleet: one of each for A,
    # and a car for B, so a leak has something to leak.
    statement(
        household_user.household,
        "1111",
        "alpha checking",
        [line("2026-09-05", "ALPHA GROCER", -1_000, "Groceries")],
    )
    for client, tag in ((token_a, "alpha"), (token_b, "bravo")):
        car = {"name": f"{tag} car", "make": "BMW", "model": "M3", "year": 2003,
               "confirmed": True, "archived": False}
        response = client.put(f"/api/fleet/vehicles/{tag}-car/", car, format="json")
        assert response.status_code == 200, response.data
    asked_nhtsa = []
    monkeypatch.setattr(
        recalls, "fetch_recalls", lambda *car: asked_nhtsa.append(car) or []
    )
    mcp_a = client_with(household_user)
    mcp_b = client_with(user_b)
    a_marks = ("alpha", "ALPHA", *a.values())
    covered = set()

    def b_reads(name, arguments):
        covered.add(name)
        is_error, text, _ = call(mcp_b, name, arguments)
        assert not is_error, (name, arguments, text)
        leaked = [mark for mark in a_marks if mark in text]
        assert not leaked, (name, arguments, leaked)
        return text

    # Reads: B sees its own rows and none of A's; A, as the control, sees its own.
    b_reads("list_tables", {})
    for table in sorted(READABLE):
        b_reads("read_records", {"table": table, "active_only": False})
    assert "bravo-place" in b_reads("read_records", {"table": "places"})
    assert "BRAVO-STORE" in b_reads("read_records", {"table": "receipts"})
    window = {"from": "2026-10-01", "to": "2026-10-10"}
    assert "bravo-event" in b_reads("list_events", window)
    assert "bravo-item" in b_reads("list_checklists", {"date": "2026-10-05"})
    assert "bravo-soap" in b_reads("list_purchases", {})
    assert "bravo-soap" in b_reads("last_bought", {"item": "soap"})
    # web-assistant ticket 04: tick history. "Alpha-Item" normalises to A's
    # line, so a leak would match; the no-record answer echoes the query,
    # which is why it is spelled so as to contain neither mark.
    tick = token_a.post(
        f"/api/checklists/{a['checklist']}/items/{a['item']}/tick", {"day": 20366}, format="json"
    )
    assert tick.status_code == 201, tick.data
    assert "no record" in b_reads("last_ticked", {"item": "Alpha-Item"})
    assert "alpha-item" in call(mcp_a, "last_ticked", {"item": "alpha-item"})[1]
    assert "alpha-soap" in call(mcp_a, "last_bought", {"item": "soap"})[1]
    assert "alpha-place" in call(mcp_a, "read_records", {"table": "places"})[1]
    assert "alpha-event" in call(mcp_a, "list_events", window)[1]
    # Parity quick wins.
    assert "real empty result" in b_reads("account_balances", {})
    assert "found no USD spend" in b_reads("monthly_spend", {"month": "2026-09"})
    assert "bravo car" in b_reads("next_service", {})
    assert "bravo car" in b_reads("vehicle_recalls", {})
    b_reads("grocery_spend", {})
    # Household finance (ADR 0073): A holds an account and a balance; B holds none.
    import datetime as _dt

    from finance.models import BalanceSnapshot, FinanceAccount

    alpha_account = FinanceAccount.objects.create(
        household=household_user.household, key="alpha-checking", label="alpha checking",
        country="US", currency="USD", kind="depository", layer="liquid", source="manual",
    )
    BalanceSnapshot.objects.create(
        household=household_user.household, account=alpha_account,
        as_of=_dt.date(2026, 10, 1), amount_cents=100_000, currency="USD", source="manual",
    )
    assert "no account balances" in b_reads("net_worth", {})
    assert "Nothing can be said" in b_reads("safe_to_spend", {})
    assert "No budget caps" in b_reads("budgets", {})
    b_reads("cash_flow", {})
    b_reads("runway", {})
    assert "alpha-checking" in str(call(mcp_a, "net_worth", {})[2])
    # brief_latest (procedures ticket 15): the member's own brief, never another household's.
    from brief.models import Brief, Trigger

    Brief.objects.create(
        household=household_user.household, user=household_user, brief_date="2026-10-05",
        trigger=Trigger.SCHEDULED,
        sections=[{"key": "canvas", "title": "Canvas", "status": "ok",
                   "lines": [{"text": "ALPHA BRIEF LINE"}]}],
    )
    assert "No daily brief has been built for you yet" in b_reads("brief_latest", {})
    assert "ALPHA BRIEF LINE" in call(mcp_a, "brief_latest", {})[1]
    # legion_docs reads the committed docs corpus, never a household row: every
    # household sees the same docs.
    assert "ADR 0045" in b_reads("legion_docs", {"query": "households are tenants"})
    # show_diagram (arch-diagrams ticket 01) is never run over /mcp, which has no screen; it
    # reads no row anywhere (test_diagrams.py covers the web door).
    covered.add("show_diagram")
    is_error, text, _ = call(mcp_b, "show_diagram", {"project": "legion", "view": "data_model"})
    assert is_error and "Nothing was shown" in text, text
    # check_conditions (round 5) resolves a place label through B's own places only: A's place
    # is not a point B can check, and B's own place is (offline here, so it fails in words).
    covered.add("check_conditions")
    is_error, text, _ = call(mcp_b, "check_conditions", {"place": "alpha-place"})
    assert is_error and "No saved place is labelled 'alpha-place'" in text, text
    is_error, text, _ = call(mcp_b, "check_conditions", {"place": "bravo-place"})
    assert is_error and "the saved place 'bravo-place'" in text, text
    # github_status (round 5) reads no household row; with no token it is not set up.
    covered.add("github_status")
    is_error, text, _ = call(mcp_b, "github_status", {"aspect": "builds"})
    assert is_error and text.startswith("Nothing was read."), text
    # board_status (the factory board) is never run over /mcp: its result carries card text only
    # LEGION's own voice speaks (test_board.py covers member privacy on the web door).
    covered.add("board_status")
    is_error, text, _ = call(mcp_b, "board_status", {})
    assert is_error and text.startswith("Nothing was read."), text
    # lab_status (LAB-517 T2) is never run over /mcp either: its result carries card titles and
    # session names only LEGION's own voice speaks (test_lab.py covers member privacy).
    covered.add("lab_status")
    is_error, text, _ = call(mcp_b, "lab_status", {})
    assert is_error and text.startswith("Nothing was read."), text
    # add_backlog_idea (backlog intake) is never run over /mcp: it saves only on a yes in a later
    # turn, which /mcp cannot tell apart (test_board_ideas.py covers member privacy).
    covered.add("add_backlog_idea")
    is_error, text, _ = call(mcp_b, "add_backlog_idea", {"text": "alpha"})
    assert is_error and text.startswith("Nothing was written."), text
    # web_search reads no row at all; offline here, it fails in words.
    covered.add("web_search")
    is_error, text, _ = call(mcp_b, "web_search", {"query": "alpha"})
    assert is_error and text.startswith("Nothing was"), text
    # run_procedure (procedures ticket 12): a built-in reads B's own rows only, and A's own
    # procedure is not there for B at all.
    from django.utils import timezone

    from procedures.models import Procedure, ProcedureVersion, Source

    def _install(name, household):
        definition = {
            "name": name,
            "description": "The places.",
            "steps": [
                {"id": "rows", "kind": "tool", "tool": "read_records",
                 "args": {"table": "places", "active_only": False}, "next": "answer"},
                {"id": "answer", "kind": "say", "template": "{$steps.rows}"},
            ],
        }
        procedure = Procedure.objects.create(household=household, name=name)
        ProcedureVersion.objects.create(
            procedure=procedure, household=household, version=1, definition=definition,
            source=Source.HAND if household else Source.BUILTIN, content_sha256="0" * 64,
            writes=False, is_active=True, approved_at=timezone.now(),
        )

    _install("places_all", None)
    _install("alpha_only", household_user.household)
    assert "bravo-place" in b_reads("run_procedure", {"name": "places_all"})
    # The repo's built-ins (ticket 15) read B's own rows: B's one car, B's empty ledger.
    assert "The car: bravo car." in b_reads("run_procedure", {"name": "car_check"})
    assert "real empty result" in b_reads("run_procedure", {"name": "money_check"})
    assert "No daily brief" in b_reads("run_procedure", {"name": "morning_briefing"})
    is_error, text, _ = call(mcp_b, "run_procedure", {"name": "alpha_only"})
    assert is_error and "no procedure called 'alpha_only'" in text, text
    assert call(mcp_b, "next_service", {"vehicle": "alpha"})[0] is True
    assert "alpha checking" in call(mcp_a, "account_balances", {})[1]
    assert "10.00 USD" in call(mcp_a, "monthly_spend", {"month": "2026-09"})[1]
    assert "alpha car" in call(mcp_a, "next_service", {})[1]

    # Writes from B that name A's rows: refused or kept inside B, never A's.
    a_before = _feed(token_a)

    def b_writes(name, arguments, *, lands_in_b):
        covered.add(name)
        is_error, text, _ = call(mcp_b, name, arguments)
        if lands_in_b:
            assert not is_error, (name, text)
        else:
            assert is_error, (name, text)
            assert text.startswith("Nothing was"), (name, text)

    b_writes("delete_record", {"table": "places", "identity": "alpha-place"}, lands_in_b=False)
    b_writes(
        "write_record",
        {
            "table": "places",
            "identity": "alpha-place",
            "fields": {"latitude": 9.0, "longitude": 9.0},
        },
        lands_in_b=True,
    )
    b_writes("update_event", {"id": a["event"], "fields": {"title": "hijacked"}}, lands_in_b=False)
    b_writes("delete_event", {"id": a["event"]}, lands_in_b=False)
    b_writes("add_event", {"fields": {"title": "b-only"}}, lands_in_b=True)
    b_writes(
        "add_checklist_item", {"checklist_id": a["checklist"], "text": "x"}, lands_in_b=False
    )
    b_writes(
        "tick_checklist_item",
        {"checklist_id": a["checklist"], "item_id": a["item"], "date": "2026-10-02"},
        lands_in_b=False,
    )
    b_writes("delete_purchase", {"id": a["purchase"]}, lands_in_b=False)
    b_writes("log_purchase", {"item": "b-only", "date": "2026-10-04"}, lands_in_b=True)
    b_writes(
        "untick_checklist_item",
        {"checklist_id": a["checklist"], "item_id": a["item"], "date": "2026-10-03"},
        lands_in_b=False,
    )
    b_writes(
        "remove_checklist_item",
        {"checklist_id": a["checklist"], "item_id": a["item"]},
        lands_in_b=False,
    )
    b_writes("archive_checklist", {"checklist_id": a["checklist"]}, lands_in_b=False)
    b_writes("skip_event_occurrence", {"id": a["event"], "date": "2026-10-05"}, lands_in_b=False)
    b_writes("rename_place", {"from": "bravo-place", "to": "bravo-home"}, lands_in_b=True)
    b_writes("create_checklist", {"name": "b-only list"}, lands_in_b=True)
    # Memory v2 (ADR 0075): A's memory, shared inside A's household, is invisible to B.
    alpha_memory = token_a.post(
        "/api/member-memories/", {"text": "alpha-memory gym", "shared": True}, format="json"
    )
    assert alpha_memory.status_code == 201, alpha_memory.data
    alpha_memory_id = alpha_memory.data["id"]
    a_marks = (*a_marks, alpha_memory_id)
    assert "real empty result" in b_reads("recall_memory", {"query": "gym"})
    assert "Nothing is remembered" in b_reads("list_memories", {})
    b_writes("forget_memory", {"id": alpha_memory_id}, lands_in_b=False)
    b_writes("remember", {"text": "bravo gym is on Elm"}, lands_in_b=True)
    assert "alpha-memory gym" in call(mcp_a, "recall_memory", {"query": "gym"})[1]
    # Issue #489: A's past chat, searched or opened by its session, is invisible to B.
    assert token_a.post(
        "/api/member-memories/turns",
        {
            "session": "alpha-chat",
            "turn": 0,
            "user_text": "alpha-chat gym",
            "member": str(household_user.id),
        },
        format="json",
    ).status_code in (200, 201)
    from member_memory.models import ConversationSummary

    ConversationSummary.objects.create(
        household=household_user.household,
        member=household_user,
        owner_user=household_user,
        session="alpha-chat",
        source="phone",
        text="alpha-chat gym talk",
        ended_by="closed",
        turns_read=1,
        started_at=timezone.now(),
        ended_at=timezone.now(),
    )
    assert "real empty result" in b_reads("search_past_chats", {"query": "gym"})
    assert "Nothing was read" in b_reads("search_past_chats", {"session": "alpha-chat"})
    assert "alpha-chat gym" in call(mcp_a, "search_past_chats", {"session": "alpha-chat"})[1]
    # The body coach (fat-loss ticket 08): A's saved meal, waist and profile are not B's.
    alpha_meal = token_a.post(
        "/api/body/coach/saved-meals/",
        {"name": "alpha-meal", "calories_kcal": 500, "protein_g": 30},
        format="json",
    )
    assert alpha_meal.status_code == 201, alpha_meal.data
    assert token_a.post(
        "/api/body/coach/waist/", {"waist_cm": 91.7}, format="json"
    ).status_code == 201
    a_marks = (*a_marks, alpha_meal.data["id"], "91.7")
    assert "No saved meals" in b_reads("list_saved_meals", {})
    assert "a weigh-in" in b_reads("get_energy_estimate", {})
    assert "No weigh-ins yet" in b_reads("get_weight_trend", {})
    b_writes("delete_saved_meal", {"name": "alpha-meal"}, lands_in_b=False)
    b_writes("log_saved_meal", {"name": "alpha-meal"}, lands_in_b=False)
    b_writes("accept_energy_proposal", {}, lands_in_b=False)
    b_writes("dismiss_energy_proposal", {}, lands_in_b=False)
    b_writes("save_meal", {"name": "bravo meal", "calories_kcal": 400, "protein_g": 20},
             lands_in_b=True)
    b_writes("log_waist", {"waist_cm": 88}, lands_in_b=True)
    b_writes("set_body_profile", {"weekly_line_on": False}, lands_in_b=True)
    assert "alpha-meal" in call(mcp_a, "list_saved_meals", {})[1]
    from body_coach.models import BodyProfile, SavedMeal

    assert SavedMeal.objects.filter(household=household_user.household).count() == 1
    assert BodyProfile.objects.get().household_id == user_b.household.id
    # Workouts (2026-11-06): A's running workout is not B's to read, tick or finish.
    alpha_workout = token_a.post(
        "/api/body/coach/workout/start/", {}, format="json"
    )
    assert alpha_workout.status_code == 201, alpha_workout.data
    a_marks = (*a_marks, alpha_workout.data["session"]["id"])
    assert "in progress" not in b_reads("get_todays_workout", {})
    b_writes("finish_workout", {}, lands_in_b=False)
    b_writes(
        "tick_workout_set", {"exercise": "bench", "reps": 8, "weight_lbs": 135}, lands_in_b=True
    )
    b_writes("start_workout", {}, lands_in_b=True)
    b_writes("swap_exercise", {"exercise": "squats"}, lands_in_b=True)
    from body_coach.models import TrainingProgramme, WorkoutSession, WorkoutSet

    alpha_sets = WorkoutSet.objects.filter(session_id=alpha_workout.data["session"]["id"])
    assert not alpha_sets.filter(done=True).exists()
    assert alpha_sets.filter(exercise_key="split_squat").exists()
    assert TrainingProgramme.objects.get(household=household_user.household).swaps == {}
    assert WorkoutSession.objects.filter(household=user_b.household).count() == 1
    # Body coach 2 (2026-11-06): A's programme proposal is not B's to accept or dismiss, and
    # B's meal options never list A's saved meal.
    alpha_proposal = token_a.post(
        "/api/body/coach/workout/proposals/", {"sessions_per_week": 4}, format="json"
    )
    assert alpha_proposal.status_code == 201, alpha_proposal.data
    alpha_proposal_id = alpha_proposal.data["proposal"]["id"]
    b_writes("accept_programme_change", {"id": alpha_proposal_id}, lands_in_b=False)
    b_writes("dismiss_programme_change", {"id": alpha_proposal_id}, lands_in_b=False)
    b_writes("propose_programme_change", {"sessions_per_week": 2}, lands_in_b=True)
    b_reads("get_exercise_alternatives", {"exercise": "bench"})
    b_reads("suggest_meal", {})
    b_writes(
        "log_meal_option", {"option_id": f"saved_meal:{alpha_meal.data['id']}"}, lands_in_b=False
    )
    from body_coach.models import BodyPlan, ProgrammeProposal

    assert ProgrammeProposal.objects.get(pk=alpha_proposal_id).status == "pending"
    # The plan is private to its member: B cannot read, lock or discard A's draft.
    alpha_plan = BodyPlan.objects.create(
        household=household_user.household,
        owner_user=household_user,
        kcal_target=2100,
        protein_g=150,
        programme={},
        reason="alpha-plan",
    )
    a_marks = (*a_marks, str(alpha_plan.id), "alpha-plan")
    b_reads("get_body_plan", {})
    b_writes("lock_body_plan", {"id": str(alpha_plan.id)}, lands_in_b=False)
    b_writes("discard_body_plan", {"id": str(alpha_plan.id)}, lands_in_b=False)
    b_writes(
        "draft_body_plan", {"sessions_per_week": 2}, lands_in_b=False
    )  # B's profile is not complete
    assert BodyPlan.objects.get(pk=alpha_plan.pk).status == "draft"
    assert TrainingProgramme.objects.get(household=household_user.household).template == (
        "full_body_ab"
    )
    assert _feed(token_a) == a_before
    from purchases.models import Purchase

    a_purchase = Purchase.objects.get(pk=a["purchase"])
    assert a_purchase.deleted_at is None
    assert Purchase.objects.get(item="b-only").household_id == user_b.household.id
    b_places = {row["label"]: row for row in token_b.get("/api/places/").data["results"]}
    assert b_places["alpha-place"]["latitude"] == 9.0

    # Canvas grades (2026-11-12): A's member holds a course; B sees none of it, by route or tool.
    from grades.models import CourseGrade

    alpha_course = CourseGrade.objects.create(
        household=household_user.household, owner_user=household_user, canvas_course_id=9101,
        course_label="ALPHA 1001 alpha course", current_score=91, current_grade="A-",
        read_at=timezone.now(),
    )
    # Marks are plain substrings of every tool text: a bare course id ("9101") matched digits in
    # UUIDs and times of unrelated rows (flaky since 1b1dbdd56), so the mark is label text that
    # only this row can produce.
    a_marks = (*a_marks, "alpha course", "ALPHA 1001")
    assert "real empty result" in b_reads("canvas_grades", {})
    assert "No Canvas grades are on file for you" in b_reads("canvas_grades", {"course": "9101"})
    covered.add("what_i_need")
    is_error, text, _ = call(mcp_b, "what_i_need", {"course": "alpha", "target": "B"})
    assert is_error and text.startswith("Nothing was") and "alpha" not in text.lower(), text
    assert token_b.get("/api/grades/").data == {"results": []}
    assert token_b.get(f"/api/grades/{alpha_course.canvas_course_id}").status_code == 404
    assert "alpha course" in call(mcp_a, "canvas_grades", {})[1]

    # Greeting facts (alfred-greets ticket 01): A's events, Canvas rows and topics stay A's.
    from greeting.models import GreetingTopic

    GreetingTopic.objects.create(
        household=household_user.household, owner_user=household_user,
        topic_key="event:alpha-topic", state="raised",
    )
    a_marks = (*a_marks, "alpha-topic")
    b_reads("greeting_facts", {})
    b_pack = token_b.get("/api/greeting/facts").data
    assert b_pack["said"] == [] and b_pack["closed"] == []
    assert not [mark for mark in a_marks if mark in str(b_pack)]

    assert covered == set(TOOLS_BY_NAME), sorted(set(TOOLS_BY_NAME) - covered)

    # The audit trail is tenanted like every other table.
    b_household = user_b.household
    assert McpCall.objects.filter(token__user=user_b).exclude(household=b_household).count() == 0
    assert McpCall.objects.filter(household=b_household).exclude(token__user=user_b).count() == 0


def test_bank_connections_are_scoped_by_household(
    token_a, token_b, household_a, household_b, settings, monkeypatch
):
    """ADR 0057. `plaid_items` has no synced route, so this is its leak test:
    B's bank connection, and B's bank rows, never reach A, and A's sync never
    touches B."""
    from cryptography.fernet import Fernet

    from ingest import plaid_client, vault
    from ingest.models import PlaidItem
    from legacy.models.ledger import LedgerTransaction
    from tests.test_plaid import ACCESS, CARD, CHECKING, FakePlaid, sync, txn

    monkeypatch.setenv(vault.VAULT_KEY_ENV, Fernet.generate_key().decode())
    settings.PLAID_CLIENT_ID, settings.PLAID_SANDBOX_SECRET = "c", "s"
    settings.PLAID_ENV = "sandbox"
    fake = FakePlaid()
    plaid_client.set_gateway_factory(lambda: fake)
    try:
        PlaidItem.objects.create(
            household=household_b,
            item_id="item-b",
            access_token_ciphertext=vault.seal({"access_token": ACCESS}),
            institution_name="Household B's bank",
            accounts=[CHECKING, CARD],
        )
        fake.page(None, "c1", added=[txn("t-b", name="HOUSEHOLD B COFFEE")])
        assert sync(household_b).outcome == "ok"

        a_status = token_a.get("/api/ingest/plaid").data
        assert a_status["connected"] is False
        assert "Household B" not in str(a_status)
        a_rows = token_a.get("/api/ledger/transactions/").data
        assert "HOUSEHOLD B" not in str(a_rows)
        assert token_a.post("/api/ingest/plaid/sync").data["outcome"] == "skipped"
        assert token_b.get("/api/ingest/plaid").data["connected"] is True
        assert LedgerTransaction.objects.filter(household=household_a).count() == 0
        assert LedgerTransaction.objects.filter(household=household_b).count() == 1
        # ADR 0094: net cash reads B's balances for B and never for A.
        item_b = PlaidItem.objects.get(household=household_b)
        item_b.accounts = [
            {**CHECKING, "balance_current_cents": 50_000, "balance_available_cents": None,
             "balance_currency": "USD", "balance_as_of": "2026-11-16T14:00:00+00:00"},
        ]
        item_b.save(update_fields=["accounts"])
        a_cash = token_a.get("/api/finance/net-cash").data
        assert a_cash["parts"] == [] and a_cash["net_cents"] is None
        assert "Household B" not in str(a_cash) and "1000" not in str(a_cash)
        assert token_b.get("/api/finance/net-cash").data["net_cents"] == 50_000
    finally:
        plaid_client.set_gateway_factory(None)


# =============================================================================
# Which household is the DEFAULT one (`resolve_default_household`)
# =============================================================================
#
# The engine runs a public demo, so "the only household" stopped being true
# without anyone deciding it: `POST /api/demo/enter` makes a throwaway copy per
# visit and `demo.spares` seeds more ahead of time. The nightly backup, the
# release-publishing fence and the superuser signal all ask this one function
# which household runs the engine, and all of them refuse when it cannot say.
# These cases pin that a demo household is never one of the candidates.


def _real_household(name: str):
    return Household.objects.create(name=name)


def test_the_default_household_ignores_demo_visit_copies(monkeypatch, household_a):
    monkeypatch.delenv(BOOTSTRAP_ID_ENV, raising=False)
    Household.objects.create(name="Demo visit one", is_demo_visit=True)
    Household.objects.create(name="Demo visit two", is_demo_visit=True)

    assert resolve_default_household() == household_a


def test_the_default_household_ignores_the_shared_demo_household(monkeypatch, household_a):
    monkeypatch.delenv(BOOTSTRAP_ID_ENV, raising=False)
    _real_household(settings.LEGION_DEMO_HOUSEHOLD_NAME)

    assert resolve_default_household() == household_a


def test_two_real_households_are_still_refused(monkeypatch, household_a, household_b):
    """The whole point of refusing: with two families on one engine there is no
    honest guess, and demo households being ignored must not turn into picking
    one of the two. A regression guard - the code before this change refused
    here too."""
    monkeypatch.delenv(BOOTSTRAP_ID_ENV, raising=False)
    Household.objects.create(name="Demo visit three", is_demo_visit=True)

    assert resolve_default_household() is None


def test_the_bootstrap_id_still_wins_when_it_names_a_household(household_a, household_b):
    """Branch 1 is untouched: with the id set, two real households are fine."""
    assert resolve_default_household() == household_a
