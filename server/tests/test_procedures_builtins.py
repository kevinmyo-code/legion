"""procedures ticket 15: the built-ins `car_check` and `money_check` (`morning_briefing` left in the
demo-only prune, 2026-12-16).

Rulings: ticket 09 (their steps), ADR 0070, CLAUDE.md sections 4 and 7. Each runs on the demo
seed and on a Kevin-like household (three cars, trouble codes with and without a freeze frame
and a clear, a statement, the bank's own feed and balance, an unverified card, receipts in two
currencies, a brief, events, checklists) through a real door, with exact text expected. The
recruiter half runs on a real visit (`tests/test_recruiter_isolation.world`).

No test reaches NHTSA: `tests/conftest.py` fails the recall lookup in words unless a test hands
it an answer, so a plain run here IS the "lookup failed" path.
"""

from __future__ import annotations

import datetime as dt
import json
import uuid
from zoneinfo import ZoneInfo

import pytest
from django.db.models.functions import Now

from engine_mcp import recalls
from household import demo_seed
from procedures import steps
from procedures.loader import BUILTIN_DIR, load_builtins
from procedures.models import Procedure, ProcedureRun, Source
from tests.test_engine_mcp import call, client_with
from tests.test_parity_tools import NHTSA_ANSWER, _ok
from tests.test_recruiter_isolation import _leaks, _run, world  # noqa: F401 - fixture

pytestmark = pytest.mark.django_db

# `morning_briefing` left with `brief/` in the demo-only prune (2026-12-16); a visit keeps its own
# (`demo/procedures/morning_briefing.yaml`).
BUILTINS = ("car_check", "money_check")
ZONE = "America/Chicago"
# Ticket 04's engine-side budget, p95, with no decide step (none of these has one).
BUDGET_MS = 1500
ENGINE_MS: dict[str, list[int]] = {}


@pytest.fixture
def mcp(settings, household_user):
    settings.LEGION_MCP = True
    return client_with(household_user)


@pytest.fixture
def demo(household_a):
    return demo_seed.seed_household(household_a, today=dt.date.today())


def run(client, name, **inputs):
    """`run_procedure` over `/mcp`, returning `(is_error, text, structured, run)`; the run's
    engine time is kept for the latency report."""
    args = {"name": name}
    if inputs:
        args["inputs"] = inputs
    is_error, text, structured = call(client, "run_procedure", args)
    row = ProcedureRun.objects.order_by("-started_at").first()
    if row is not None:
        ENGINE_MS.setdefault(name, []).append(row.ms)
    return is_error, text, structured, row


def fake_recalls(monkeypatch, answer=None):
    asked = []

    def fake(make, model, year):
        asked.append((make, model, year))
        if answer is None:
            return recalls.parse_recalls(json.dumps(NHTSA_ANSWER))
        return answer

    monkeypatch.setattr(recalls, "fetch_recalls", fake)
    return asked


# =============================================================================
# A Kevin-like household
# =============================================================================


def _today_local() -> dt.date:
    return dt.datetime.now(ZoneInfo(ZONE)).date()


def _code(auth_client, sync_id, vehicle, when, codes, frame):
    _ok(
        auth_client.put(
            f"/api/fleet/code_events/{sync_id}/",
            {
                "vehicle_id": vehicle,
                "occurred_at": when.isoformat(),
                "mileage": 120_000,
                "codes": codes,
                "freeze_frame": frame,
            },
            format="json",
        )
    )


def _clear(auth_client, sync_id, vehicle, when):
    _ok(
        auth_client.put(
            f"/api/fleet/code_clear_events/{sync_id}/",
            {
                "vehicle_id": vehicle,
                "occurred_at": when.isoformat(),
                "mileage": 119_000,
                "codes_before": ["P0300"],
                "freeze_frame": None,
                "codes_after": [],
                "outcome": "CLEARED",
                "ack_raw": "44",
            },
            format="json",
        )
    )


def _bank_feed(household, last4, nickname, rows):
    from legacy.models.ledger import LedgerTransaction

    for index, (day, cents) in enumerate(rows):
        LedgerTransaction.objects.create(
            id=uuid.uuid4(),
            household=household,
            account_last4=last4,
            account_nickname=nickname,
            currency="USD",
            txn_date=day,
            description=f"FEED {last4} {index}",
            amount_cents=cents,
            line_ref=f"plaid:{last4}:{index}",
            category_pending=False,
            provenance="BANK_API",
            bank_transaction_id=f"txn-{last4}-{index}",
            created_at=Now(),
        )


def _checklist(mcp, today):
    _, _, made = call(mcp, "create_checklist", {"name": "morning", "schedule": "daily"})
    checklist = made["row"]["id"]
    items = []
    for text in ("meds", "water", "stretch"):
        _, _, added = call(mcp, "add_checklist_item", {"checklist_id": checklist, "text": text})
        items.append(added["row"]["id"])
    call(
        mcp,
        "tick_checklist_item",
        {"checklist_id": checklist, "item_id": items[0], "date": today.isoformat()},
    )


def footer(name: str, ran: str) -> str:
    return f"(Procedure {name} v1; ran {ran}. Nothing was written.)"


# =============================================================================
# 1. The loader picks them up
# =============================================================================


def test_migrate_loaded_the_two_built_ins_active_and_read_only():
    found = {
        p.name: p.active_version()
        for p in Procedure.objects.filter(household__isnull=True, name__in=BUILTINS)
    }
    assert sorted(found) == sorted(BUILTINS)
    assert sorted(p.stem for p in BUILTIN_DIR.glob("*.yaml")) == sorted(BUILTINS)
    for name, version in found.items():
        assert version is not None and version.source == Source.BUILTIN, name
        assert version.writes is False, name
        assert version.approved_at is not None, name
        # Ruling 02 and ticket 09: none of the first procedures has a model in it.
        assert not [s for s in version.definition["steps"] if s["kind"] == "decide"], name
        assert version.definition["steps"][-1]["kind"] == "say", name


def test_a_second_load_writes_nothing():
    report = load_builtins()
    assert sorted(report.unchanged) == sorted(BUILTINS)
    assert report.created == report.updated == report.deactivated == []


def test_the_steps_are_ticket_09s():
    def kinds(name):
        version = Procedure.objects.get(household__isnull=True, name=name).active_version()
        return [
            (s["id"], s["kind"], s.get("tool") or s.get("function"))
            for s in version.definition["steps"]
        ]

    assert kinds("car_check") == [
        ("service", "tool", "next_service"),
        ("codes", "tool", "read_records"),
        ("clears", "tool", "read_records"),
        ("lead", "compute", "car_lead"),
        ("trouble", "compute", "trouble_codes"),
        ("which_car", "check", "one_car"),
        ("recalls", "tool", "vehicle_recalls"),
        ("answer", "say", None),
    ]
    assert kinds("money_check") == [
        ("spend", "tool", "monthly_spend"),
        ("month", "compute", "month_window"),
        ("balances", "tool", "account_balances"),
        ("groceries", "tool", "grocery_spend"),
        ("answer", "say", None),
    ]


# =============================================================================
# 2. The step functions, pure
# =============================================================================


def test_car_lead_names_the_car_and_what_is_past_due():
    assert steps.car_lead([]) == "No vehicle is on file."
    assert steps.car_lead([{"name": "Bucky", "overdue": []}]) == (
        "The car: Bucky. Nothing is past due by the records on file."
    )
    several = [
        {"name": "Bucky", "overdue": [{"service_name": "Oil change", "due_on": "2025-07-10"}]},
        {"name": "M3", "overdue": [{"service_name": "Spark plugs", "due_at_miles": 90000}]},
    ]
    assert steps.car_lead(several) == (
        "2 vehicles are on file: Bucky and M3. Past due by the records on file: Oil change on "
        "Bucky (due Thu Jul 10, 2025); Spark plugs on M3 (due at 90,000 mi)."
    )


def _event(vid, when, codes, frame=None, **extra):
    return {
        "vehicle_id": vid,
        "occurred_at": when,
        "codes": codes,
        "freeze_frame": frame,
        "deleted_at": None,
        **extra,
    }


def test_trouble_codes_since_the_clear_with_the_freeze_frame_said():
    cars = [
        {"vehicle_id": "a", "name": "Bucky"},
        {"vehicle_id": "b", "name": "M3"},
        {"vehicle_id": "c", "name": "Daily"},
        {"vehicle_id": "d", "name": "Wagon"},
    ]
    events = [
        _event("a", "2026-10-01T12:00:00Z", ["P0300"], {"rpm": 1}),
        _event("a", "2026-10-20T12:00:00Z", ["P0128"]),
        # 03:00 UTC on Nov 2 is still Nov 1 in Chicago (UTC-6).
        _event("a", "2026-11-02T03:00:00Z", ["P0420", "P0128"], {"rpm": 2100}),
        _event("b", "2026-10-31T12:00:00Z", ["P0171"], {}),
        _event("d", "2026-10-31T12:00:00Z", []),
        _event("d", "2026-10-30T12:00:00Z", ["P0999"], deleted_at="2026-10-31T00:00:00Z"),
    ]
    clears = [{"vehicle_id": "a", "occurred_at": "2026-10-10T12:00:00Z", "deleted_at": None}]
    assert steps.trouble_codes(cars, events, clears, utc_offset_minutes=-360) == (
        "Trouble codes, as the OBD dongle logged them when it last connected (not read from the "
        "car now): Bucky: trouble codes since the last clear (Sat Oct 10, 2026): P0128, P0420. "
        "The latest read with codes was Sun Nov 1, 2026, and a freeze frame was stored with "
        "it. M3: trouble codes on record: P0171. The latest read with codes was Sat Oct 31, "
        "2026, and its freeze frame came back empty. Daily: no trouble-code reads are on file. "
        "Wagon: no trouble codes on record."
    )


def test_trouble_codes_says_when_only_the_newest_reads_were_looked_at():
    cars = [{"vehicle_id": "a", "name": "Bucky"}]
    events = [_event("a", f"2026-10-0{i}T12:00:00Z", ["P0128"]) for i in range(1, 3)]
    text = steps.trouble_codes(cars, events, [], limit=2)
    assert text.endswith("Only the newest 2 code reads on file were looked at.")
    assert "no freeze frame came back with it" in text
    assert steps.trouble_codes([], [], []) == ""


def test_month_window_is_the_whole_month():
    assert steps.month_window("2026-11") == {"from": "2026-11-01", "to": "2026-11-30"}
    assert steps.month_window("2028-02") == {"from": "2028-02-01", "to": "2028-02-29"}
    with pytest.raises(ValueError):
        steps.month_window(None)


def test_day_events_lists_today_and_never_expands_a_repeat():
    assert steps.day_events({}) == "No one-off events are on file for today."
    events = {
        "in_window": [
            {"title": "Dentist", "starts_at": "2026-11-03T15:30:00Z", "kind": "event"},
            {"title": "Holiday", "starts_at": "2026-11-03T06:00:00Z", "all_day": True},
            {"title": "File taxes", "starts_at": "2026-11-03T23:00:00Z", "kind": "task"},
        ],
        "repeating": [{"title": "Run club"}],
        "undated": [{"title": "Fix gate"}],
        "suggestions": [{"title": "Farmers market"}],
    }
    assert steps.day_events(events, utc_offset_minutes=-360) == (
        "Today on file: Dentist at 9:30 AM; Holiday (all day). Tasks dated today: File taxes at "
        "5:00 PM. 1 repeating event(s) are on file (Run club); whether each falls today is not "
        "worked out here, so check the calendar before saying one is on. 1 task(s) with no date "
        "are open. 1 suggestion(s) for today are things the household could do, not plans: "
        "Farmers market."
    )


def test_checklist_day_says_ticked_never_done():
    assert steps.checklist_day([]) == "No checklists are on file."
    lists = [
        {
            "name": "morning",
            "items": [
                {"text": "meds", "ticked_on_date": True},
                {"text": "water", "ticked_on_date": False},
            ],
        },
        {"name": "gym", "items": [{"text": "squat", "ticked_on_date": True}]},
        {"name": "empty", "items": []},
    ]
    text = steps.checklist_day(lists, "2026-11-03")
    assert text == (
        "Checklists: morning: 1 of 2 ticked Tue Nov 3, 2026; not ticked: water. gym: all 1 "
        "ticked Tue Nov 3, 2026. empty: no items."
    )
    assert "done" not in text


# =============================================================================
# 3. car_check
# =============================================================================


def test_car_check_on_the_demo_seed_is_the_same_text_every_run(mcp, demo, monkeypatch):
    asked = fake_recalls(monkeypatch)
    is_error, text, structured, row = run(mcp, "car_check")
    assert not is_error, text
    assert asked == [("Subaru", "Outback", 2019)]
    _, service, _ = call(mcp, "next_service", {})
    _, recall_text, _ = call(mcp, "vehicle_recalls", {})
    assert text == (
        "The car: The Wagon. Nothing is past due by the records on file.\n\n"
        f"{service}\n\n"
        "Trouble codes, as the OBD dongle logged them when it last connected (not read from the "
        "car now): The Wagon: no trouble-code reads are on file.\n\n"
        f"Recalls: {recall_text}\n\n"
        + footer(
            "car_check", "service, codes, clears, lead, trouble, which_car, recalls, answer"
        )
    )
    # Every caveat the tools state rides along: the estimate, the scope of the recall list.
    assert "about 670 mi to go. That distance is an ESTIMATE" in text
    assert "not read off the car today" in text
    assert "NHTSA lists 2 recall(s) for the 2019 Subaru Outback (The Wagon)" in text
    assert "not a check of this car's VIN" in text and "is not known here" in text
    assert row.status == "ok" and structured["status"] == "ok"
    assert run(mcp, "car_check")[1] == text


def test_a_failed_recall_lookup_is_not_known_never_no_recalls(mcp, demo):
    """Ticket 15's verify: conftest's NHTSA is down. The household reads already ran and are
    said; the recall line is the tool's own "NOT known"."""
    is_error, text, structured, row = run(mcp, "car_check")
    assert is_error and row.status == "partial"
    assert text.startswith(
        "The procedure car_check did not finish. Step 'recalls' (vehicle_recalls) failed: "
        "Nothing was read. The lookup of NHTSA's recall list for the 2019 Subaru Outback did "
        "not complete (the network is off in tests), so it is NOT known whether it has recalls. "
        "This is not a finding of none; try again later."
    )
    assert "no recalls" not in text.lower()
    assert "did not run: answer. Nothing was written." in text
    assert "lead: The car: The Wagon. Nothing is past due by the records on file." in text
    assert "trouble: Trouble codes, as the OBD dongle logged them" in text
    assert "about 670 mi to go. That distance is an ESTIMATE" in text
    # The raw code rows were put into words by `trouble`; their JSON is not repeated.
    assert '"sync_id"' not in text and "| codes: " not in text
    assert structured["not_run"] == ["answer"]


def test_one_car_passes_with_one_or_none_and_fails_with_several():
    assert steps.one_car([{"vehicle_id": "a"}]) is True
    assert steps.one_car([]) is True and steps.one_car(None) is True
    assert steps.one_car([{"vehicle_id": "a"}, {"vehicle_id": "b"}]) is False


# =============================================================================
# 4. money_check
# =============================================================================


def _money_by_hand(mcp) -> str:
    _, spend, body = call(mcp, "monthly_spend", {})
    window = steps.month_window(body["month"])
    _, balances, _ = call(mcp, "account_balances", {})
    _, groceries, _ = call(mcp, "grocery_spend", window)
    return f"Spending: {spend}\n\n{balances}\n\nGroceries: {groceries}"


def _pin_the_day(monkeypatch, day: dt.date) -> None:
    """The engine reads "this month" from the database clock (`statement_timestamp()`) and hands
    it to `api.spend.resolve_month`; there is no clock seam above that, so pin the instant it
    is handed. The demo is seeded for the same `day`, so the two always agree."""
    from api import spend

    real = spend.resolve_month
    noon = dt.datetime.combine(day, dt.time(12, 0), tzinfo=dt.UTC)
    monkeypatch.setattr(spend, "resolve_month", lambda raw, tz, _now: real(raw, tz, noon))


# The day the month turns is the day the demo has nothing in the new month yet: statements
# exist only for months that have ended and the card feed covers the 30 days BEFORE today.
# 2026-12-01 failed CI on the real calendar (run 46583101403) for exactly that reason.
@pytest.mark.parametrize(
    "day",
    [dt.date(2026, 11, 15), dt.date(2026, 11, 30), dt.date(2026, 12, 31), dt.date(2027, 1, 31)],
)
def test_money_check_on_the_demo_seed_is_the_three_tools_words(mcp, household_a, monkeypatch, day):
    _pin_the_day(monkeypatch, day)
    demo_seed.seed_household(household_a, today=day)
    is_error, text, _, row = run(mcp, "money_check")
    assert not is_error, text
    assert text == _money_by_hand(mcp) + "\n\n" + footer(
        "money_check", "spend, month, balances, groceries, answer"
    )
    assert "Against the household's budget: Dining" in text
    assert "Demo Everyday Checking (ending 4821, USD): Now: $" in text
    assert "Demo Rewards Card (ending 0917, USD): no statement on file" in text
    assert "UNVERIFIED transaction(s)" in text
    assert run(mcp, "money_check")[1] == text


@pytest.mark.parametrize("day", [dt.date(2026, 12, 1), dt.date(2027, 1, 1)])
def test_money_check_on_the_first_of_the_month_says_the_month_is_empty(
    mcp, household_a, monkeypatch, day
):
    """On the 1st the new month has no rows on file. The tool says so in words, still reads the
    balances, and names the (same) month for the grocery window: no budget line is invented."""
    _pin_the_day(monkeypatch, day)
    demo_seed.seed_household(household_a, today=day)
    is_error, text, structured, _ = run(mcp, "money_check")
    assert not is_error, text
    assert text == _money_by_hand(mcp) + "\n\n" + footer(
        "money_check", "spend, month, balances, groceries, answer"
    )
    month = day.strftime("%Y-%m")
    assert f"found no USD spend for {month}. That is an empty month on file" in text
    assert "Against the household's budget" not in text
    assert "Demo Everyday Checking (ending 4821, USD): Now: $" in text
    window = steps.month_window(month)
    assert window == {"from": day.isoformat(), "to": window["to"]}


# =============================================================================
# 6. Recruiters
# =============================================================================


def test_a_visit_runs_car_check_and_money_check_on_its_own_copy(world, monkeypatch):  # noqa: F811
    fake_recalls(monkeypatch, answer=[])
    for name in ("car_check", "money_check"):
        data = _run(world, name).data
        assert data["is_error"] is False, data["text"]
        assert _leaks(world, data["text"]) == [], name
        run_row = ProcedureRun.objects.order_by("-started_at").first()
        assert run_row.household_id == world["demo"].id and run_row.caller_kind == "recruiter"
    car = _run(world, "car_check").data["text"]
    assert car.startswith("The car: The Wagon.")
    assert "shows no recalls for the 2019 Subaru Outback (The Wagon)" in car


def test_a_visit_runs_its_own_morning_briefing(world):  # noqa: F811
    """A visit runs its own `morning_briefing`, seeded into its household from `demo/procedures/`
    and made only of RECRUITER_TOOLS (audit of conversation 512699a2). The built-in it once
    shadowed left with `brief/` in the demo-only prune."""
    data = _run(world, "morning_briefing").data
    assert data["is_error"] is False, data["text"]
    (run,) = ProcedureRun.objects.filter(household=world["demo"])
    assert run.version.procedure.household_id == world["demo"].id
    assert "brief_latest" not in [s.tool for s in run.steps.all()]


# =============================================================================
# 7. Engine time against ticket 04's budget
# =============================================================================


RUNS = 20


