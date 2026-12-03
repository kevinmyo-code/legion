"""Engine twins of the phone's car history reads (Sprint 3b T7 prerequisite, Kevin 2026-12-02):
`get_code_history`, `get_trend`, `get_mpg` and `check_cold_start`.

**Why these four are twins and four others are relayed.** The phone's eight car diagnosis tools
split by what they read:

| Phone tool | Reads | Engine |
|---|---|---|
| `get_code_history` | its stored `code_events` rows | twin here |
| `get_trend` | stored `obd_samples` | twin here |
| `get_mpg` | nothing: the figure is withheld (`MpgTrust.SHOW_MPG` false) | twin: the reason |
| `check_cold_start` | stored `COLD_START` bursts, then a phone sub-agent | twin: the bursts |
| `get_health`, `check_readiness` | the LIVE OBD link only | relayed (phone manifest) |
| `diagnose_codes`, `triage_symptom` | the live link, then a phone sub-agent | relayed |

The engine's own model reasons over a twin's rows, where the phone ran a sub-agent. A relay keeps
the phone's one tested path for the two that need the live link and a second model call.

Like `agents/legion/twins.py` and `homes/tools.py` these are `EngineTool`s **kept out of
`engine_mcp.tools.TOOLS`**: the registry feeds `/mcp`, the web assistant and the recruiter list,
and this changes none of them. The gateway runs them through `run_engine_tool`.

Every read goes through `scoped()` (the household, the one choke point): these tables carry no
owner, a car is the household's, so `visible()` has no owner column to narrow by.

Nothing here is an estimate the document states: mileage on a code event is the phone's own
estimate (the phone says "about N mi (estimated)", so does this), and a trend is an average of
what the dongle recorded, said as such (CLAUDE.md section 4 rule 5).
"""

from __future__ import annotations

import json
from datetime import UTC, timedelta

from django.db.models import Avg, Count, Max, Min

from engine_mcp import tools as reg
from engine_mcp.cards import dtc_titles
from engine_mcp.tools import EngineTool, ok, refused
from household.models import is_recruiter
from household.tenancy import scoped

# The phone's `MpgTrust.SHOW_MPG` (Kevin, 2026-08-16): the on-board estimate reads about twice
# what the engine gets. Both sides withhold the figure until a fill-up calibrates it; flipping
# one without the other would have the phone's screens and the engine's voice disagree.
SHOW_MPG = False
MPG_REFUSAL = (
    "I'm not reporting mpg on this car right now - the on-board estimate reads almost twice "
    "what this engine actually gets, and it needs a real fill-up to calibrate before I'll trust it."
)
NO_SNAPSHOT = "No snapshot was saved for this code."

# metric -> (pid, label). `mpg` is deliberately absent: it is refused ahead of the map.
TREND_PIDS = {
    "coolant": "0105",
    "rpm": "010C",
    "voltage": "ATRV",
    "load": "0104",
    "fuel_trim": "0107",
}
TREND_MIN_SAMPLES = 5
TREND_DEFAULT_DAYS = 30
CODE_LIMIT_DEFAULT = 5
CODE_LIMIT_MAX = 25
COLD_START_BURST_S = 90
COLD_START_LIMIT = 5
# The warm-up PIDs the phone's `coldStartReport` reads, in its order.
BURST_PIDS = (
    ("010C", "rpm"),
    ("0105", "coolant_c"),
    ("0106", "stft"),
    ("0107", "ltft"),
    ("010F", "iat_c"),
)
_VEHICLE_ARG = {
    "type": "string",
    "description": "Optional. A car's name, or words in its make or model. Left out: every car "
    "on file.",
}
_RECRUITER = "Nothing was read. Car history is not part of a demo visit."


def _num(value: float) -> str:
    return str(int(value)) if value % 1 == 0 else f"{value:.1f}"


def _both_temps(celsius: float) -> str:
    """The engine does not know the member's unit, so a temperature says both."""
    return f"{_num(celsius)} C ({_num(celsius * 9 / 5 + 32)} F)"


def _dumps(value) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


def _guard(request):
    """The refusal for a caller that may not read car history at all, or None."""
    if is_recruiter(request.user):
        return refused(_RECRUITER)
    return None


# -- freeze frames -------------------------------------------------------------------------------

# The phone's `FreezeFrame.fields` labels, for the keys it knows; any other key is kept as given.
_FRAME_LABELS = {
    "rpm": ("Engine speed", "rpm"),
    "speed_kmh": ("Vehicle speed", "km/h"),
    "load_pct": ("Engine load", "%"),
    "maf_gs": ("Mass air flow", "g/s"),
    "stft_pct": ("Short-term fuel trim", "%"),
    "ltft_pct": ("Long-term fuel trim", "%"),
    "map_kpa": ("Manifold pressure", "kPa"),
}
_FRAME_TEMPS = {"coolant_c": "Coolant temp", "iat_c": "Intake air temp"}
_FUEL_SYSTEM = {
    0: "Not reported",
    1: "Open loop, not warm yet",
    2: "Closed loop",
    4: "Open loop, load or decel",
    8: "Open loop, system fault",
    16: "Closed loop, sensor fault",
}


def frame_fields(frame) -> list[dict]:
    """A freeze frame as `[{parameter, value, unit}]`. A frame that is not an object, or has no
    keys, is no fields: the caller says `NO_SNAPSHOT`, never a value it was not given."""
    if not isinstance(frame, dict):
        return []
    out = []
    for key, raw in frame.items():
        if key in _FRAME_TEMPS and isinstance(raw, int | float):
            out.append({"parameter": _FRAME_TEMPS[key], "value": _both_temps(raw), "unit": ""})
        elif key in _FRAME_LABELS and isinstance(raw, int | float):
            label, unit = _FRAME_LABELS[key]
            out.append({"parameter": label, "value": _num(raw), "unit": unit})
        elif key == "fuel_sys" and isinstance(raw, int | float):
            words = _FUEL_SYSTEM.get(int(raw), f"Raw state {int(raw)}")
            out.append({"parameter": "Fuel system", "value": words, "unit": ""})
        else:
            out.append({"parameter": key, "value": str(raw), "unit": ""})
    return out


# -- get_code_history ----------------------------------------------------------------------------


def _event_row(event, titles: dict, cleared_after: bool, zone) -> dict:
    codes = event.codes if isinstance(event.codes, list) else [str(event.codes)]
    local = event.occurred_at.astimezone(zone)
    row = {
        "date": f"{local:%b} {local.day}, {local.year}",
        "codes": [
            {"code": c, **({"meaning": titles[c]} if c in titles else {})} for c in map(str, codes)
        ],
        "cleared": cleared_after,
    }
    if event.mileage is not None:
        row["mileage"] = f"about {event.mileage:,} mi (estimated)"
    fields = frame_fields(event.freeze_frame)
    if fields:
        row["freezeFrame"] = fields
    else:
        row["freezeFrame"] = None
        row["snapshot"] = NO_SNAPSHOT
    return row


def _get_code_history(request, args) -> object:
    from legacy.models.fleet import CodeClearEvent, CodeEvent

    blocked = _guard(request)
    if blocked is not None:
        return blocked
    vehicles, refusal = reg._vehicles(request, args, "read")
    if refusal:
        return refused(refusal)
    limit = min(max(int(args.get("limit") or CODE_LIMIT_DEFAULT), 1), CODE_LIMIT_MAX)
    zone = reg._household_zone(request)
    titles = dtc_titles()
    cars = []
    for vehicle in vehicles:
        events = list(
            scoped(CodeEvent, request)
            .filter(vehicle=vehicle, deleted_at__isnull=True)
            .order_by("-occurred_at")[:limit]
        )
        clears = list(
            scoped(CodeClearEvent, request)
            .filter(vehicle=vehicle, deleted_at__isnull=True, outcome="CLEARED")
            .values_list("occurred_at", flat=True)
        )
        rows = [
            _event_row(e, titles, any(at > e.occurred_at for at in clears), zone) for e in events
        ]
        car = {"vehicle": reg._vehicle_name(vehicle), "count": len(rows), "events": rows}
        if not rows:
            car["message"] = "No trouble-code events are recorded for this car."
        cars.append(car)
    out = {"vehicles": cars}
    if not any(c["count"] for c in cars):
        out["message"] = "No trouble-code events are recorded. That is a real empty result."
    return ok(_dumps(out), structured=out)


# -- get_trend and get_mpg -----------------------------------------------------------------------


def _trend_for(request, vehicle, pid: str, metric: str, days: int) -> dict:
    from legacy.models.fleet import ObdSample

    since = reg._now() - timedelta(days=days)
    rows = scoped(ObdSample, request).filter(vehicle=vehicle, pid=pid, recorded_at__gte=since)
    stats = rows.aggregate(n=Count("id"), avg=Avg("value"), lo=Min("value"), hi=Max("value"))
    car = reg._vehicle_name(vehicle)
    if stats["n"] < TREND_MIN_SAMPLES:
        return {
            "vehicle": car,
            "has_data": False,
            "text": f"Not enough history yet for {metric} on {car} - keep driving and it builds "
            "up.",
        }
    middle = rows.order_by("recorded_at").values_list("recorded_at", flat=True)[stats["n"] // 2]
    earlier = rows.filter(recorded_at__lt=middle).aggregate(avg=Avg("value"))["avg"]
    recent = rows.filter(recorded_at__gte=middle).aggregate(avg=Avg("value"))["avg"]
    unit = rows.values_list("unit", flat=True).first() or ""
    temp = pid == "0105"

    def f(v: float) -> str:
        shown = _both_temps(v) if temp else f"{v:.0f}" if abs(v) >= 100 else f"{v:.1f}"
        return shown if temp else f"{shown}{unit}"

    text = (
        f"{metric} over {days} days on {car}: {stats['n']} samples the dongle recorded, avg "
        f"{f(stats['avg'])} (min {f(stats['lo'])}, max {f(stats['hi'])}). Recent average "
        f"{f(recent)} vs {f(earlier)} earlier."
    )
    return {"vehicle": car, "has_data": True, "text": text}


def _get_trend(request, args) -> object:
    blocked = _guard(request)
    if blocked is not None:
        return blocked
    metric = str(args.get("metric") or "")
    if metric == "mpg":
        # Ahead of the map, as on the phone: the refusal needs no read at all.
        return refused(MPG_REFUSAL)
    pid = TREND_PIDS.get(metric)
    if pid is None:
        return refused(f"Nothing was read. Unknown metric {metric!r}: {', '.join(TREND_PIDS)}.")
    vehicles, refusal = reg._vehicles(request, args, "read")
    if refusal:
        return refused(refusal)
    days = min(max(int(args.get("days") or TREND_DEFAULT_DAYS), 1), 365)
    cars = [_trend_for(request, v, pid, metric, days) for v in vehicles]
    out = {"metric": metric, "days": days, "vehicles": cars}
    return ok(" ".join(c["text"] for c in cars), structured=out)


def _get_mpg(request, args) -> object:
    blocked = _guard(request)
    if blocked is not None:
        return blocked
    if not SHOW_MPG:
        return refused(MPG_REFUSAL)
    return refused("Nothing was read. mpg is not available from the engine's records.")


# -- check_cold_start ----------------------------------------------------------------------------


def _burst(request, vehicle, marker_at) -> list[str]:
    from legacy.models.fleet import ObdSample

    end = marker_at + timedelta(seconds=COLD_START_BURST_S)
    by_time: dict = {}
    pids = {pid: label for pid, label in BURST_PIDS}
    order = {pid: n for n, (pid, _label) in enumerate(BURST_PIDS)}
    for s in (
        scoped(ObdSample, request)
        .filter(vehicle=vehicle, pid__in=pids, recorded_at__gte=marker_at, recorded_at__lte=end)
        .order_by("recorded_at")
    ):
        by_time.setdefault(s.recorded_at, []).append((order[s.pid], pids[s.pid], s.value))
    # Each moment lists its readings in the phone's own order (rpm, coolant, trims, intake air).
    return [
        f"t+{int((at - marker_at).total_seconds())}s: "
        + ", ".join(f"{label} {_num(value)}" for _n, label, value in sorted(readings))
        for at, readings in by_time.items()
    ]


def _prior_line(request, vehicle, marker) -> str:
    from legacy.models.fleet import ObdSample

    end = marker.recorded_at + timedelta(seconds=COLD_START_BURST_S)
    window = scoped(ObdSample, request).filter(
        vehicle=vehicle, recorded_at__gte=marker.recorded_at, recorded_at__lte=end
    )
    line = f"Start at {_num(marker.value)}C"
    rpm = window.filter(pid="010C").aggregate(a=Avg("value"))["a"]
    stft = window.filter(pid="0106").aggregate(a=Avg("value"))["a"]
    if rpm is not None:
        line += f", avg rpm {int(rpm)}"
    if stft is not None:
        line += f", avg stft {stft:.1f}%"
    return line


def _cold_start_for(request, vehicle) -> dict:
    from legacy.models.fleet import ObdSample

    car = reg._vehicle_name(vehicle)
    markers = list(
        scoped(ObdSample, request)
        .filter(vehicle=vehicle, pid="COLD_START")
        .order_by("-recorded_at")[:COLD_START_LIMIT]
    )
    if not markers:
        return {
            "vehicle": car,
            "captured": False,
            "message": "No cold start captured yet - the first minute after a cold morning start "
            "hasn't been recorded.",
        }
    newest = markers[0]
    return {
        "vehicle": car,
        "captured": True,
        "latest": {
            "started_at_coolant": _both_temps(newest.value),
            "recorded_on": newest.recorded_at.astimezone(UTC).strftime("%Y-%m-%d"),
            "samples": _burst(request, vehicle, newest.recorded_at),
        },
        "earlier": [_prior_line(request, vehicle, m) for m in markers[1:]],
    }


def _check_cold_start(request, args) -> object:
    blocked = _guard(request)
    if blocked is not None:
        return blocked
    vehicles, refusal = reg._vehicles(request, args, "read")
    if refusal:
        return refused(refusal)
    out = {
        "vehicles": [_cold_start_for(request, v) for v in vehicles],
        "note": "These are the readings the dongle recorded in the first minute after a cold "
        "start. What they suggest is an observation to say plainly, never a prediction or a "
        "diagnosis.",
    }
    return ok(_dumps(out), structured=out)


# -- the tools -----------------------------------------------------------------------------------

GET_CODE_HISTORY = EngineTool(
    name="get_code_history",
    title="Past trouble codes",
    description=(
        "Recent trouble-code events recorded for the car, newest first, each with what the code "
        "means, whether it was cleared since, the mileage (an estimate, say 'about') and the "
        "freeze frame latched when it set. For 'has it thrown codes before', 'what codes did it "
        "have last month'. Reads what the dongle recorded; the live codes right now are "
        "get_codes. Read-only."
    ),
    input_schema={
        "type": "object",
        "properties": {
            "vehicle": _VEHICLE_ARG,
            "limit": {"type": "integer", "minimum": 1, "maximum": CODE_LIMIT_MAX},
        },
        "additionalProperties": False,
    },
    handler=_get_code_history,
    writes=False,
)

GET_TREND = EngineTool(
    name="get_trend",
    title="A sensor's trend over time",
    description=(
        "How one recorded sensor has trended: average, min, max, and the recent half against "
        "the earlier half, from the dongle's history. Metrics: coolant, rpm, voltage, load, "
        "fuel_trim. Needs at least 5 samples, else it says there is not enough history. mpg is "
        "not offered: that figure is withheld. Averages of recordings, not a diagnosis. "
        "Read-only."
    ),
    input_schema={
        "type": "object",
        "properties": {
            "metric": {"type": "string", "enum": [*TREND_PIDS, "mpg"]},
            "days": {"type": "integer", "minimum": 1, "maximum": 365},
            "vehicle": _VEHICLE_ARG,
        },
        "required": ["metric"],
        "additionalProperties": False,
    },
    handler=_get_trend,
    writes=False,
)

GET_MPG = EngineTool(
    name="get_mpg",
    title="Fuel economy",
    description=(
        "Fuel economy. LEGION is not reporting mpg right now: the on-board estimate is known to "
        "read about twice the real figure, so this answers with the reason and never a number. "
        "Say that plainly; do not guess an mpg. Read-only."
    ),
    input_schema={
        "type": "object",
        "properties": {"vehicle": _VEHICLE_ARG},
        "additionalProperties": False,
    },
    handler=_get_mpg,
    writes=False,
)

CHECK_COLD_START = EngineTool(
    name="check_cold_start",
    title="How the last cold starts looked",
    description=(
        "The recorded first minute after a cold engine start: the newest sample by sample (rpm, "
        "coolant, fuel trims, intake air temperature) and a line per earlier start. Say in two to "
        "four plain sentences how the warm-up looked and whether anything drifts, as something "
        "you noticed, never a prediction. If none was captured it says so. Read-only."
    ),
    input_schema={
        "type": "object",
        "properties": {"vehicle": _VEHICLE_ARG},
        "additionalProperties": False,
    },
    handler=_check_cold_start,
    writes=False,
)

CAR_TOOLS = (GET_CODE_HISTORY, GET_TREND, GET_MPG, CHECK_COLD_START)
