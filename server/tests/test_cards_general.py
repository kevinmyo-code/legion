"""The general card kinds (`engine_mcp/cards.py`): readings, status_list, trend.

Their shape is held by `cards.check()`, and `shared/cards/fixtures.json` holds one of each that
the web's and the phone's tests read too, so the three sides cannot drift apart unnoticed.
"""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from engine_mcp import cards
from tests.test_recruiter_isolation import world  # noqa: F401 - fixture

FIXTURES = Path(__file__).resolve().parents[2] / "shared/cards/fixtures.json"


def _fixtures() -> list[dict]:
    if not FIXTURES.exists():
        pytest.skip("shared/cards/fixtures.json is not in this checkout")
    return json.loads(FIXTURES.read_text(encoding="utf-8"))["cards"]


def test_every_shared_fixture_fits_its_shape():
    kinds = set()
    for entry in _fixtures():
        assert cards.check(entry["card"]), entry["card"]["title"]
        kinds.add(entry["card"]["card"])
    assert kinds == set(cards.GENERAL_KINDS)


def test_the_keyed_fixture_carries_a_key_that_fits():
    keyed = [e["card"]["key"] for e in _fixtures() if "key" in e["card"]]
    assert keyed and all(cards._key_ok(k) for k in keyed)


def test_a_key_is_optional_and_a_bad_key_fails_check():
    plain = cards.status_list_card("Services", [cards.status("Voice", "ok")])
    assert "key" not in plain and cards.check(plain)
    keyed = cards.status_list_card("Services", [cards.status("Voice", "ok")], key="board")
    assert keyed["key"] == "board" and cards.check(keyed)
    for bad in ("Board", "", "a b", "x" * 61, 7):
        assert not cards.check({**keyed, "key": bad})


def test_safe_drops_a_bad_key_and_keeps_the_card():
    rows = [cards.status("Voice", "ok")]
    card = cards.safe(cards.status_list_card, "Services", rows, key="Bad Key")
    assert card is not None and "key" not in card
    assert cards.safe(cards.status_list_card, "Services", [], key="board")["key"] == "board"
    bars = cards.safe(lambda: {"card": "bars", "title": "t", "key": "NO"})
    assert bars == {"card": "bars", "title": "t"}


def test_status_words_are_the_ones_every_screen_says():
    statuses = next(e for e in _fixtures() if e["card"]["card"] == "status_list")
    said = [cards.STATUS_WORDS[i["status"]] for i in statuses["card"]["items"]]
    assert said == statuses["words"]["statuses"]
    assert set(cards.STATUS_WORDS) == set(cards.STATUSES)


def test_readings_keep_twelve_count_the_rest_and_say_unread_as_null():
    items = [cards.reading(f"R{i}", i, "°C") for i in range(14)]
    items.append(cards.reading("Fan", None, "rpm"))
    card = cards.readings_card("Laptop", items, at="2026-11-15T14:20", note="From the laptop.")
    assert cards.check(card)
    assert len(card["items"]) == cards.READINGS_MAX
    assert card["more"] == 3
    assert card["at"] == "2026-11-15T14:20"
    assert cards.reading("Fan", None, "rpm") == {"label": "Fan", "value": None, "unit": "rpm"}


def test_money_in_a_reading_is_integer_cents():
    assert cards.check(cards.readings_card("Spent", [cards.reading("Food", 1_250, "usd")]))
    assert not cards.check(cards.readings_card("Spent", [cards.reading("Food", 12.5, "usd")]))


def test_a_status_must_be_one_of_the_five_words():
    good = cards.status_list_card("Services", [cards.status("Voice", "not_reached")])
    assert cards.check(good)
    assert not cards.check(cards.status_list_card("Services", [cards.status("Voice", "green")]))


def test_a_trend_has_one_or_two_series_of_dated_points_newest_kept():
    points = [(f"2026-{1 + i // 28:02d}-{1 + i % 28:02d}", float(i)) for i in range(150)]
    line = cards.series("Weight", points)
    assert len(line["points"]) == cards.TREND_MAX
    assert line["points"][-1] == {"at": "2026-06-10", "value": 149.0}
    second = cards.series("Trend", points[:3], flag="estimate")
    card = cards.trend_card("Weight", "lb", [line, second])
    assert cards.check(card)
    assert not cards.check(cards.trend_card("Weight", "lb", []))
    three = cards.trend_card("Weight", "lb", [line, line, line])
    assert len(three["series"]) == 2
    bad_at = cards.trend_card("Weight", "lb", [cards.series("Weight", [("Nov 14", 1.0)])])
    assert not cards.check(bad_at)


def test_safe_drops_a_general_card_that_does_not_fit():
    def wrong():
        return {"card": "readings", "title": "x", "items": [{"label": "a"}], "more": 0}

    def right():
        return cards.readings_card("x", [cards.reading("a", 1, "")])

    assert cards.safe(wrong) is None
    assert cards.safe(right) == right()


def test_a_recruiter_gets_only_the_kinds_try_always_had():
    general = cards.readings_card("x", [cards.reading("a", 1, "")])
    bars = {"card": "bars", "title": "x", "unit": "", "points": [], "more": 0}
    assert cards.for_viewer(general, recruiter=True) is None
    assert cards.for_viewer(general, recruiter=False) == general
    assert cards.for_viewer(bars, recruiter=True) == bars
    assert cards.for_viewer(None, recruiter=True) is None


# =============================================================================
# School
# =============================================================================


def test_coursework_alone_is_titled_due_and_a_mixed_day_whats_on():
    import datetime as dt
    import uuid
    from zoneinfo import ZoneInfo

    def row(title, hour, kind):
        return {
            "id": uuid.uuid4(),
            "title": title,
            "starts_at": dt.datetime(2026, 11, 4, hour, 0, tzinfo=dt.UTC),
            "ends_at": None,
            "all_day": False,
            "kind": kind,
            "repeat_kind": None,
        }

    start = dt.datetime(2026, 11, 4, 6, 0, tzinfo=dt.UTC)
    end = start + dt.timedelta(days=7)
    zone = ZoneInfo("America/Chicago")
    day = dt.date(2026, 11, 4)
    due = [row("Lab report", 20, "task"), row("Problem set", 22, "task")]
    assert cards.events_timeline(due, {}, start, end, zone, day)["title"] == "Due"
    mixed = [*due, row("Class", 15, "event")]
    assert cards.events_timeline(mixed, {}, start, end, zone, day)["title"] == "What's on"
    assert cards.events_timeline([], {}, start, end, zone, day)["title"] == "What's on"


# =============================================================================
# Money
# =============================================================================


def _line(category, spent, cap, status, projection=None, **over):
    line = {
        "category": category,
        "spent_cents": spent,
        "cap_cents": cap,
        "status": status,
        "projection_cents": projection,
        "pending_cents": 0,
        "pending_count": 0,
        "unverified": False,
    }
    line.update(over)
    return line


def test_budget_pace_says_on_track_or_over_in_words_attention_first():
    body = {
        "month": "2026-11",
        "currency": "USD",
        "days_in_month": 30,
        "days_elapsed": 15,
        "projection_from_day": 10,
        "categories": [
            _line("Dining", 9_000, 20_000, "ok", 18_000),
            _line("Groceries", 52_000, 50_000, "over", 104_000, unverified=True),
            _line("Fuel", 6_000, 10_000, "ok", 12_000, pending_cents=1_500, pending_count=1),
            _line("Gifts", 3_000, None, "no cap"),
        ],
        "total": {"spent_cents": 67_000, "cap_cents": 80_000},
    }
    card = cards.budget_pace_card(body)
    assert cards.check(card)
    assert card["period"] == "November 2026, day 15 of 30"
    assert card["key"] == "budget"
    assert [(r["name"], r["status"]) for r in card["items"]] == [
        ("Fuel", "attention"),
        ("Groceries", "attention"),
        ("Dining", "ok"),
    ]
    fuel, groceries, dining = card["items"]
    assert fuel["note"].startswith("On pace to go over: $60.00 of $100.00.")
    assert "$15.00 of it pending." in fuel["note"]
    assert groceries["note"] == (
        "Over: $520.00 of $500.00. About $1,040.00 by month end (estimate). "
        "Includes unverified rows."
    )
    assert dining["note"] == "On track: $90.00 of $200.00. About $180.00 by month end (estimate)."
    assert card["note"] == "Altogether $670.00 of $800.00."
    # Spent against the cap, with where an even pace through the month would be today.
    assert groceries["meter"] == {
        "value": 52_000,
        "max": 50_000,
        "unit": "usd",
        "mark": {"value": 25_000, "label": "Even pace, day 15"},
    }
    assert dining["meter"]["mark"]["value"] == 10_000


def test_a_refund_month_draws_no_meter_and_a_body_without_days_no_pace_mark():
    body = {
        "currency": "USD",
        "categories": [_line("Dining", -1_200, 20_000, "ok"), _line("Fuel", 500, 10_000, "ok")],
    }
    card = cards.budget_pace_card(body)
    assert cards.check(card)
    by_name = {r["name"]: r for r in card["items"]}
    assert "meter" not in by_name["Dining"]
    assert by_name["Fuel"]["meter"] == {"value": 500, "max": 10_000, "unit": "usd"}


def test_budget_pace_is_no_card_without_caps_or_in_another_currency():
    body = {"currency": "USD", "categories": [_line("Gifts", 3_000, None, "no cap")]}
    assert cards.budget_pace_card(body) is None
    assert cards.budget_pace_card({"currency": "SGD", "categories": []}) is None


@pytest.mark.django_db
def test_a_member_gets_a_general_card_and_a_recruiter_visit_never_does(
    world,  # noqa: F811
    household_user,
    monkeypatch,
):
    """The door drops a kind /try never had, whichever tool made it (here `budgets`, which is
    on the recruiter's list), and leaves the words exactly as they were."""
    import finance.budgets
    from tests.test_cards import _door
    from tests.test_recruiter_isolation import _tool

    body = {
        "month": "2026-11",
        "currency": "USD",
        "days_in_month": 30,
        "days_elapsed": 15,
        "projection_from_day": 10,
        "categories": [_line("Food", 9_000, 20_000, "ok", 18_000)],
        "total": {"spent_cents": 9_000, "cap_cents": 20_000, "percent": 45},
        "fixed": [],
        "new_subscriptions": [],
    }
    for line in body["categories"]:
        line["percent"] = 45
    monkeypatch.setattr(finance.budgets, "budgets", lambda *a, **k: body)
    visit = _tool(world["browser"], "budgets", {})
    assert visit.data["is_error"] is False, visit.data["text"]
    assert "Food" in visit.data["text"]
    assert "card" not in visit.data
    member = _door(household_user)("budgets", {})
    assert member["card"]["card"] == "status_list"
    assert member["card"]["items"][0]["note"].startswith("On track: $90.00 of $200.00.")


# =============================================================================
# Weather
# =============================================================================


# =============================================================================
# Body, memory, drives
# =============================================================================


def test_drives_are_miles_per_day_with_the_total_as_headline_and_never_fuel_economy():
    from zoneinfo import ZoneInfo

    rows = [
        {
            "started_at": "2026-11-14T13:05:00Z",
            "ended_at": "2026-11-14T13:37:00Z",
            "miles": 12.34,
            "gallons": 0.5,
        },
        {
            "started_at": "2026-11-14T20:00:00Z",
            "ended_at": "2026-11-14T20:10:00Z",
            "miles": 3.0,
        },
        {"started_at": "2026-11-13T22:00:00Z", "ended_at": None, "miles": None},
    ]
    card = cards.drives_card(rows, ZoneInfo("America/Chicago"))
    assert cards.check(card)
    assert card["lead"] == 0
    total, sat, fri = card["items"]
    assert total == {
        "label": "Total",
        "value": 15.3,
        "unit": "mi",
        "note": "3 drives, 42 min (1 with no end time). 1 with no miles stored, not counted.",
    }
    assert sat == {
        "label": "Sat Nov 14",
        "value": 15.3,
        "unit": "mi",
        "note": "2 drives, 42 min.",
        "scale": {"min": 0, "max": 15.3},
    }
    # A day whose only drive has no miles stored is "not read", never a zero bar.
    assert fri["value"] is None and "scale" not in fri
    assert fri["note"] == "1 drive, no end time stored. 1 with no miles stored, not counted."
    assert "mpg" not in json.dumps(card).lower()
    assert cards.drives_card([], ZoneInfo("UTC")) is None
    capped = cards.drives_card(rows, ZoneInfo("America/Chicago"), more=True)
    assert "Only the newest 3 drives were read" in capped["note"]


# =============================================================================
# The optional picture fields
# =============================================================================


def test_picture_fields_are_optional_and_checked_when_present():
    plain = cards.readings_card("x", [cards.reading("a", 1, "")])
    assert cards.check(plain) and "lead" not in plain
    meter = cards.reading("RAM", 62, "%", scale=(0, 100), mark=(95, "Alert at 95%"))
    assert meter["scale"] == {"min": 0, "max": 100}
    assert meter["mark"] == {"value": 95, "label": "Alert at 95%"}
    assert cards.check(cards.readings_card("x", [meter], lead=0))
    macros = cards.reading(
        "Oats", 380, "kcal", flag="estimate", split=("g", [("Protein", 13), ("Carbs", 68)])
    )
    assert cards.check(cards.readings_card("x", [macros]))
    hot = cards.reading("CPU", 96, "°C", attention=True)
    assert hot["attention"] is True and cards.check(cards.readings_card("x", [hot]))
    # A lead past the items shown is dropped, never sent pointing at nothing.
    assert "lead" not in cards.readings_card("x", [meter], lead=3)


_ONE_PART = {"unit": "g", "parts": [{"label": "P", "value": 1}]}
_NEGATIVE = {"unit": "g", "parts": [{"label": "P", "value": -1}, {"label": "C", "value": 1}]}


@pytest.mark.parametrize(
    "extra",
    [
        {"scale": {"min": 5, "max": 5}},
        {"unit": "usd", "scale": {"min": 0, "max": 99.5}},
        {"mark": {"value": 2, "label": "x"}},
        {"scale": {"min": 0, "max": 9}, "mark": {"value": 2, "label": ""}},
        {"split": _ONE_PART},
        {"split": _NEGATIVE},
        {"attention": "yes"},
    ],
)
def test_a_reading_with_a_bad_picture_field_does_not_fit(extra):
    item = {"label": "a", "value": 1, "unit": "", **extra}
    assert not cards.check({"card": "readings", "title": "x", "items": [item], "more": 0})


def test_lead_meter_level_guide_and_style_are_held_to_their_shape():
    base = {"card": "readings", "title": "x", "items": [cards.reading("a", 1, "")], "more": 0}
    assert not cards.check({**base, "lead": 1})
    assert not cards.check({**base, "lead": True})
    ok = cards.status("Food", "ok", meter=(9_000, 20_000, "usd", (10_000, "Even pace, day 15")))
    assert cards.check(cards.status_list_card("x", [ok]))
    for meter in (
        {"value": 9, "max": 0, "unit": ""},
        {"value": -1, "max": 9, "unit": ""},
        {"value": 9.5, "max": 20, "unit": "usd"},
    ):
        row = {"name": "a", "status": "ok", "meter": meter}
        assert not cards.check(cards.status_list_card("x", [row]))
    assert cards.check(cards.status_list_card("x", [cards.status("a", "attention", level=(4, 4))]))
    for level in ({"value": 0, "of": 4}, {"value": 5, "of": 4}, {"value": 2, "of": 9}):
        row = {"name": "a", "status": "ok", "level": level}
        assert not cards.check(cards.status_list_card("x", [row]))
    line = cards.series("Asleep", [("2026-11-14", 7.5)])
    good = cards.trend_card("Sleep", "h", [line], guide=(8, "Target 8 h"), style="bars")
    assert cards.check(good) and good["style"] == "bars"
    assert not cards.check({**good, "style": "pie"})
    assert not cards.check({**good, "series": [line, line]})
    assert not cards.check({**good, "guide": {"value": "8", "label": "Target"}})
