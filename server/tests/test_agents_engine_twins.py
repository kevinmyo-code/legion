"""Engine twins of the phone's car history reads and Claude session tool (Sprint 3b T7
prerequisite): `agents/legion/car_twins.py` and `agents/legion/claude_twins.py`.

Every row is invented. Which phone tool is a twin and which is relayed is in `car_twins.py`'s
docstring; the phone side of the relay (`EngineLimbManifest.RELAYED`) is pinned by the phone's own
`EngineLimbManifestTest`, and the two lists are checked against each other here.
"""

from __future__ import annotations

import re
import uuid
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

from agents.legion import car_twins, guards, router, specs
from agents.legion.relay import LimbTool, relayable
from agents.legion.twins import TWINS
from engine_mcp.tools import run_engine_tool
from household.models import DeviceToken
from legacy.models.fleet import CodeClearEvent, CodeEvent, ObdSample, Vehicle

pytestmark = pytest.mark.django_db

NOW = datetime(2026, 3, 10, 15, 0, tzinfo=UTC)

# The phone's relayed car tools, as `EngineLimbManifest.RELAYED` names them.
RELAYED_CAR_TOOLS = (
    "get_codes",
    "read_vehicle_sensor",
    "get_vehicle_data",
    "clear_codes",
    "get_health",
    "check_readiness",
    "diagnose_codes",
    "triage_symptom",
)
EVERY_PHONE_CAR_TOOL = {
    "get_codes",
    "diagnose_codes",
    "get_code_history",
    "triage_symptom",
    "get_health",
    "get_trend",
    "get_mpg",
    "check_readiness",
    "check_cold_start",
}


@pytest.fixture(autouse=True)
def pinned_clock(monkeypatch):
    from engine_mcp import tools as reg

    monkeypatch.setattr(reg, "_now", lambda: NOW)


def _request(user):
    """A DRF request carrying a real device token, the shape the agent door hands a tool."""
    from django.test.client import RequestFactory
    from rest_framework.request import Request

    token, _raw = DeviceToken.issue(user, "Test phone")
    raw = RequestFactory().post("/api/assistant/turn", data={}, content_type="application/json")
    raw._force_auth_user = user
    raw._force_auth_token = token
    return Request(raw)


@pytest.fixture
def req(household_user):
    return _request(household_user)


def _run(request, name, args=None):
    return run_engine_tool(request, TWINS[name], args or {})


def _vehicle(household, name="Test Wagon"):
    return Vehicle.objects.create(
        id=uuid.uuid4(),
        household=household,
        name=name,
        make="Test",
        model="Wagon",
        year=2004,
        confirmed=True,
        provenance="USER",
        created_at=NOW,
        updated_at=NOW,
        archived=False,
    )


def _event(household, vehicle, codes, at, frame=None, mileage=None):
    return CodeEvent.objects.create(
        id=uuid.uuid4(),
        sync_id=str(uuid.uuid4()),
        household=household,
        vehicle=vehicle,
        occurred_at=at,
        mileage=mileage,
        codes=codes,
        freeze_frame=frame,
        provenance="DETERMINISTIC",
        created_at=at,
        updated_at=at,
    )


def _sample(household, vehicle, pid, value, at, unit=""):
    return ObdSample.objects.create(
        id=uuid.uuid4(),
        household=household,
        vehicle=vehicle,
        pid=pid,
        value=value,
        unit=unit,
        recorded_at=at,
        created_at=at,
    )


# -- classification ------------------------------------------------------------------------------


def test_the_car_tools_are_reads_in_the_fleet_and_generalist_specs_and_stay_out_of_the_registry():
    from engine_mcp.tools import TOOLS_BY_NAME

    fleet, generalist = specs.spec("fleet"), specs.spec("generalist")
    for tool in car_twins.CAR_TOOLS:
        assert TWINS[tool.name] is tool and not tool.writes
        assert tool.name in fleet.tools and tool.name in generalist.tools
        assert tool.name not in TOOLS_BY_NAME


def test_every_phone_car_tool_is_a_twin_or_relayed_and_never_both():
    twinned = {t.name for t in car_twins.CAR_TOOLS}
    relayed = set(RELAYED_CAR_TOOLS)
    assert not twinned & relayed, "a name cannot be both: the engine tool would shadow the relay"
    assert EVERY_PHONE_CAR_TOOL <= twinned | relayed


def test_the_relayed_car_tools_are_offered_by_the_relay_and_no_engine_tool_has_their_name():
    for name in RELAYED_CAR_TOOLS:
        assert name not in TWINS
        tool = LimbTool(name=name, tool_class="vehicle", confirm="engine")
        assert relayable(tool), name


@pytest.mark.parametrize(
    "words, want",
    [
        ("is the check engine light a problem", "fleet"),
        ("any trouble codes on the Ranger", "fleet"),
        ("has it thrown codes before, show the code history", "fleet"),
        ("how was the last cold start", "fleet"),
        ("what did the freeze frame say", "fleet"),
        # Broad words stay the generalist's: no term, so no specialist.
        ("what are the codes", "generalist"),
        ("how is my health", "generalist"),
        ("is the engine running", "generalist"),
        ("ask Claude to check the engine", "generalist"),
    ],
)
def test_the_car_terms_route_narrowly(words, want):
    assert router.decide(words, "generalist", False, False, "2026-03-10").name == want


# -- get_code_history ----------------------------------------------------------------------------


def test_code_history_reads_events_with_meanings_clears_mileage_and_frames(req, household_a):
    car = _vehicle(household_a)
    _event(
        household_a, car, ["P0420"], NOW - timedelta(days=9),
        frame={"rpm": 2100, "coolant_c": 90, "fuel_sys": 2}, mileage=123456,
    )
    _event(household_a, car, ["P9999"], NOW - timedelta(days=2))
    CodeClearEvent.objects.create(
        id=uuid.uuid4(), sync_id="c1", household=household_a, vehicle=car,
        occurred_at=NOW - timedelta(days=5), codes_before=["P0420"], codes_after=[],
        outcome="CLEARED",
        ack_raw="44", provenance="DETERMINISTIC", created_at=NOW, updated_at=NOW,
    )
    result = _run(req, "get_code_history")
    assert not result.is_error
    [one] = result.structured["vehicles"]
    newest, older = one["events"]
    # Newest first; an unknown code carries no invented meaning; no frame says so in words.
    assert newest["codes"] == [{"code": "P9999"}] and newest["cleared"] is False
    assert newest["freezeFrame"] is None and newest["snapshot"] == car_twins.NO_SNAPSHOT
    assert older["codes"][0]["code"] == "P0420" and older["codes"][0]["meaning"]
    assert older["cleared"] is True
    assert older["mileage"] == "about 123,456 mi (estimated)"
    by_name = {f["parameter"]: f for f in older["freezeFrame"]}
    assert by_name["Engine speed"] == {"parameter": "Engine speed", "value": "2100", "unit": "rpm"}
    assert by_name["Coolant temp"]["value"] == "90 C (194 F)"
    assert by_name["Fuel system"]["value"] == "Closed loop"


def test_code_history_empty_says_it_is_a_real_empty_and_a_limit_applies(req, household_a):
    car = _vehicle(household_a)
    assert "real empty result" in _run(req, "get_code_history").text
    for n in range(4):
        _event(household_a, car, ["P0301"], NOW - timedelta(days=n))
    [one] = _run(req, "get_code_history", {"limit": 2}).structured["vehicles"]
    assert one["count"] == 2


def test_code_history_names_the_car_it_cannot_find_and_the_ones_there_are(req, household_a):
    _vehicle(household_a, "Test Wagon")
    refused = _run(req, "get_code_history", {"vehicle": "nonexistent"})
    assert refused.is_error and "Nothing was read" in refused.text and "Test Wagon" in refused.text


def test_another_households_codes_samples_and_cars_are_never_read(req, household_a, household_b):
    mine = _vehicle(household_a, "Mine")
    theirs = _vehicle(household_b, "Theirs")
    _event(household_b, theirs, ["P0171"], NOW - timedelta(days=1))
    _event(household_a, mine, ["P0420"], NOW - timedelta(days=1))
    for n in range(6):
        _sample(household_b, theirs, "0105", 150.0, NOW - timedelta(hours=n), "C")
    _sample(household_b, theirs, "COLD_START", 12.0, NOW - timedelta(days=1), "C")

    out = _run(req, "get_code_history")
    assert "P0171" not in out.text and "Theirs" not in out.text and "P0420" in out.text
    assert _run(req, "get_code_history", {"vehicle": "Theirs"}).is_error
    trend = _run(req, "get_trend", {"metric": "coolant", "vehicle": "Mine"})
    assert "Not enough history" in trend.text and "150" not in trend.text
    cold = _run(req, "check_cold_start")
    assert cold.structured["vehicles"][0]["captured"] is False


# -- get_trend and get_mpg -----------------------------------------------------------------------


def test_a_trend_averages_the_window_and_says_recent_against_earlier(req, household_a):
    car = _vehicle(household_a)
    for n in range(10):  # ten days of readings, rising 80 -> 89 C
        _sample(household_a, car, "0105", 80.0 + n, NOW - timedelta(days=10 - n), "C")
    _sample(household_a, car, "0105", 300.0, NOW - timedelta(days=60), "C")  # outside 30 days
    out = _run(req, "get_trend", {"metric": "coolant", "days": 30})
    [one] = out.structured["vehicles"]
    assert one["has_data"] is True
    assert "10 samples" in one["text"] and "300" not in one["text"]
    assert "avg 84.5 C (184.1 F)" in one["text"] or "84.5 C" in one["text"]
    assert "Recent average" in one["text"] and "earlier" in one["text"]


def test_a_trend_with_too_few_samples_says_not_enough_history_and_is_not_an_error(req, household_a):
    car = _vehicle(household_a)
    for n in range(4):
        _sample(household_a, car, "010C", 800.0, NOW - timedelta(hours=n), "rpm")
    out = _run(req, "get_trend", {"metric": "rpm"})
    assert not out.is_error
    assert out.structured["vehicles"][0]["has_data"] is False
    assert "Not enough history" in out.text


def test_mpg_is_withheld_everywhere_it_could_come_out_and_no_number_is_given(req, household_a):
    car = _vehicle(household_a)
    for n in range(8):
        _sample(household_a, car, "MPG_TRIP", 29.4, NOW - timedelta(days=n), "mpg")
    for out in (
        _run(req, "get_trend", {"metric": "mpg"}),
        _run(req, "get_mpg"),
    ):
        assert out.is_error and out.text == car_twins.MPG_REFUSAL
        assert not re.search(r"\d\d\.\d", out.text)
    assert car_twins.SHOW_MPG is False


def test_the_engine_and_the_phone_agree_mpg_is_withheld_and_say_it_in_the_same_words():
    """The phone's `MpgTrust` is the other half: flipping one without the other would have its
    screens and the engine's voice disagree. Skipped where the app source is not checked out."""
    source = Path(__file__).resolve().parents[2] / (
        "app/src/main/java/com/kevin/legion/vehicle/MpgTrust.kt"
    )
    if not source.exists():
        pytest.skip("the phone source is not in this checkout")
    text = source.read_text(encoding="utf-8")
    shown = re.search(r"const val SHOW_MPG: Boolean = (true|false)", text).group(1) == "true"
    assert shown == car_twins.SHOW_MPG
    words = "".join(re.findall(r'"([^"\n]*)"', text.split("val VOICE_REFUSAL")[1].split("}")[0]))
    assert words.replace("\\", "") == car_twins.MPG_REFUSAL


def test_an_unknown_metric_is_refused_in_words(req):
    out = _run(req, "get_trend", {"metric": "boost"})
    assert out.is_error and "Nothing was read" in out.text


# -- check_cold_start ----------------------------------------------------------------------------


def test_cold_start_with_nothing_captured_says_so(req, household_a):
    _vehicle(household_a)
    [one] = _run(req, "check_cold_start").structured["vehicles"]
    assert one["captured"] is False and "No cold start captured" in one["message"]


def test_cold_start_returns_the_newest_burst_and_a_line_per_earlier_start(req, household_a):
    car = _vehicle(household_a)
    first = NOW - timedelta(days=2)
    _sample(household_a, car, "COLD_START", 12.0, first, "C")
    for step, (rpm, coolant) in enumerate([(1400, 12), (1100, 20), (900, 30)]):
        at = first + timedelta(seconds=10 * step)
        _sample(household_a, car, "010C", float(rpm), at, "rpm")
        _sample(household_a, car, "0105", float(coolant), at, "C")
        _sample(household_a, car, "0106", 2.5, at, "%")
    older = NOW - timedelta(days=20)
    _sample(household_a, car, "COLD_START", 8.0, older, "C")
    _sample(household_a, car, "010C", 1000.0, older + timedelta(seconds=10), "rpm")
    [one] = _run(req, "check_cold_start").structured["vehicles"]
    assert one["captured"] is True
    assert one["latest"]["started_at_coolant"] == "12 C (53.6 F)"
    assert one["latest"]["samples"][0] == "t+0s: rpm 1400, coolant_c 12, stft 2.5"
    assert len(one["latest"]["samples"]) == 3
    assert one["earlier"] == ["Start at 8C, avg rpm 1000"]


# -- the Claude session --------------------------------------------------------------------------


def test_a_repeated_identical_send_in_one_turn_is_refused_by_the_guard():
    class State:
        tainted = False

        def did_write(self, name, args):
            return True

    # The Claude twins left in the demo-only prune (2026-12-16); any engine write shows the guard.
    from engine_mcp.tools import TOOLS_BY_NAME

    tool = TOOLS_BY_NAME["add_checklist_item"]
    verdict = guards.repeat_refusal(State(), "add_checklist_item", {"text": "x"}, tool)
    assert verdict is not None and "add_checklist_item" in verdict


def test_the_phones_relayed_car_tools_are_the_ones_this_file_claims():
    """`EngineLimbManifest.RELAYED` is the phone's list; the engine's twins must not shadow it."""
    source = (
        Path(__file__).resolve().parents[2]
        / "app/src/main/java/com/kevin/legion/service/cascade/EngineLimbManifest.kt"
    )
    if not source.exists():
        pytest.skip("the phone source is not in this checkout")
    block = source.read_text(encoding="utf-8").split("val RELAYED")[1].split("\n    )\n")[0]
    names = set(re.findall(r'"(\w+)" to Relay\(', block))
    assert set(RELAYED_CAR_TOOLS) <= names, sorted(set(RELAYED_CAR_TOOLS) - names)
    assert not names & set(TWINS), sorted(names & set(TWINS))
