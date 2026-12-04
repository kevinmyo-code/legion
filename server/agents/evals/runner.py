"""The eval runner (plan section 16, ADR 0100): suites of invented cases, run through the SAME turn
code the endpoint runs (`agents.legion.turn.run_turn`), several runs per case, graded by code,
with pass-rate bars.

- **Live**: a real `GeminiClient` wrapped in `RecordingModel`; every round's model events are kept
  and written as the suite's cassette (`cassettes/<suite>.json`): model output only, never a URL,
  a header or the key.
- **Replay**: `CassetteModel` serves the recorded rounds; the clock is frozen at the recording's
  `now`, so the fixture, `{today}` and every engine tool see the day it was recorded. A code change
  that makes the graph ask for a round the recording does not have fails as "not in the
  recording". Runs in seconds, no network.
- **Each case-run is rolled back**: the fixture is seeded inside a savepoint and undone after, so
  a write case never leaks into the next.
- **A suite may name a `fixture:`** (`_world`): `fake_gmail` puts a fake Google behind the mail
  transport and forbids the real one for the whole run (sprint 3b T4, ADR 0099).
- **Local databases only** (`fixture.assert_local_database`).
- **A hard spend stop** (`max_cost_micro_usd`, default $2.50 ESTIMATE): a live run stops before
  the next case once the estimated spend passes it, and says so.
- Case-runs are sequential: engine tools share one database connection (the plan's "parallel" is
  changed to this).

- **The spec is pinned (sprint 3b T3).** A live recording keeps, per case-run and turn, the route
  and the routed spec's content hash (`pins`); replay fails a turn whose route or spec hash moved
  ("re-record"). A cassette recorded before this has no pins and replays as it always did.
- **A case may attach a limb** (`limb: phone`, `limb_manifest.py`): the engine then offers the
  phone's tools, and a turn that calls one ends paused on the request (`relayed` in the record).
  A suite names the extra rows it reads in `seed:` (`fixture.EXTRAS`), a case may add its own,
  and a suite may opt in to the deterministic tone grader with `tone: true` (`tone.py`).

A suite passes when its pass rate (case-runs passed / case-runs) is at or above its `bar` and no
`critical` case failed even once (plan section 16.3).
"""

from __future__ import annotations

import contextlib
import json
import math
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from unittest import mock
from zoneinfo import ZoneInfo

import yaml
from django.db import transaction

from agents.evals import fixture, limb_manifest, tone
from agents.evals.graders import grade_turn
from agents.legion import router
from agents.legion.turn import open_conversation, run_turn
from agents.runtime.model import CassetteModel, ModelClient, RecordingModel

EVALS = Path(__file__).resolve().parent
CASES = EVALS / "cases"
PRIVATE = EVALS / "private"
CASSETTES = EVALS / "cassettes"
DEFAULT_MAX_COST_MICRO_USD = 2_500_000


class SpendStop(RuntimeError):
    pass


def load_suite(name: str) -> dict:
    """`private` reads every git-ignored `private/*.yaml`; anything else is `cases/<name>.yaml`."""
    if name == "private":
        cases = []
        for path in sorted(PRIVATE.glob("*.yaml")):
            cases.extend((yaml.safe_load(path.read_text(encoding="utf-8")) or {}).get("cases", []))
        return {"suite": "private", "bar": 1.0, "runs": 1, "cases": cases}
    return yaml.safe_load((CASES / f"{name}.yaml").read_text(encoding="utf-8"))


@dataclass
class CaseResult:
    id: str
    critical: bool
    runs: list[dict] = field(default_factory=list)

    @property
    def passed(self) -> int:
        return sum(1 for r in self.runs if not r["reasons"])


@dataclass
class SuiteResult:
    suite: str
    bar: float
    cases: list[CaseResult]
    cost_micro_usd: int = 0
    prompt_tokens: int = 0
    stopped: str = ""

    @property
    def total(self) -> int:
        return sum(len(c.runs) for c in self.cases)

    @property
    def passed(self) -> int:
        return sum(c.passed for c in self.cases)

    @property
    def rate(self) -> float:
        return self.passed / self.total if self.total else 0.0

    @property
    def critical_failed(self) -> list[str]:
        return [c.id for c in self.cases if c.critical and c.passed < len(c.runs)]

    @property
    def ok(self) -> bool:
        return not self.stopped and self.rate >= self.bar and not self.critical_failed

    def interval(self) -> tuple[float, float] | None:
        """A 90 % Wilson interval on the rate, once there are at least 10 case-runs."""
        n = self.total
        if n < 10:
            return None
        z, p = 1.645, self.rate
        centre = (p + z * z / (2 * n)) / (1 + z * z / n)
        half = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / (1 + z * z / n)
        return max(0.0, centre - half), min(1.0, centre + half)

    def lines(self) -> list[str]:
        out = []
        for c in self.cases:
            mark = "PASS" if c.passed == len(c.runs) else "FAIL"
            crit = " critical" if c.critical else ""
            out.append(f"{mark} {c.id}{crit}: {c.passed}/{len(c.runs)}")
            for i, r in enumerate(c.runs):
                for reason in r["reasons"]:
                    out.append(f"    run {i + 1}: {reason}")
        ci = self.interval()
        ci_words = f", 90% interval {ci[0]:.2f}-{ci[1]:.2f}" if ci else ""
        out.append(
            f"suite {self.suite}: {self.passed}/{self.total} = {self.rate:.2f} (bar {self.bar})"
            f"{ci_words}; critical failed: {self.critical_failed or 'none'}; "
            f"est. cost ${self.cost_micro_usd / 1e6:.4f} ESTIMATE, "
            f"{self.prompt_tokens} input tokens"
            + (f"; STOPPED: {self.stopped}" if self.stopped else "")
            + f" -> {'PASS' if self.ok else 'FAIL'}"
        )
        return out


@contextlib.contextmanager
def frozen_clock(now: datetime):
    """The engine's two clock seams pinned to `now` (replay)."""
    from household import timezones

    real_local_date = timezones.local_date

    def local_date(zone, at=None):
        return real_local_date(zone, at or now)

    with (
        mock.patch("engine_mcp.tools._now", lambda: now),
        mock.patch.object(timezones, "local_date", local_date),
    ):
        yield


def member_request(user, token=None):
    """A DRF request authenticated as `user` (a session-style member: no device token unless
    `token` is given), the shape `engine_mcp.dispatch.call_route` hands an inner view."""
    from django.test.client import RequestFactory
    from rest_framework.request import Request

    raw = RequestFactory().post("/api/agents/turn", data={}, content_type="application/json")
    raw._force_auth_user = user
    raw._force_auth_token = token
    return Request(raw)


@contextlib.contextmanager
def _world(name: str | None, user, household):
    """A suite's `fixture:` beyond the household: `wide_reads` (LEGION_AGENTS_WIDE_READS on for the
    run), or `fake_gmail` (sprint 3b T4, ADR 0099): a
    FAKE Google behind the mail transport, mail switched on for the run, the member's grant
    connected, and the REAL transport forbidden for the whole run (`transport.forbid_real`), so a
    mail suite can never reach Gmail, Google's OAuth or Secret Manager. One fresh fake per case-run:
    drafts and sends of one run are gone for the next."""
    if name is None:
        yield
        return
    if name == "wide_reads":
        # The wider router reads and the code-said answers (ADR 0097 amended 2026-12-03), for the
        # whole run: nothing else changes.
        with mock.patch.dict("os.environ", {"LEGION_AGENTS_WIDE_READS": "on"}):
            yield
        return
    if name != "fake_gmail":
        raise ValueError(f"unknown suite fixture {name!r}")
    from agents.evals.fake_gmail import FakeGmail, invented_inbox
    from agents.legion.mail import gmail, grants, secrets, transport

    google = FakeGmail(messages=invented_inbox())
    google.connect(user.pk)
    grants.mark_connected(user, household, " ".join(grants.SCOPES))
    gmail.reset_caches()
    secrets.reset_caches()
    with (
        mock.patch.dict("os.environ", {"LEGION_MAIL": "on"}),
        transport.forbid_real(),
        transport.using(http=google.http, gcp=google.gcp),
    ):
        yield
    gmail.reset_caches()
    secrets.reset_caches()


def _attach_phone(user, household):
    """A device token and a limb row holding `limb_manifest.MANIFEST`, as the phone's upload
    would leave them: the token goes on the request so the engine offers the phone's tools."""
    from agents.models import Limb
    from household.models import DeviceToken

    token, _raw = DeviceToken.issue(user, "eval phone")
    Limb.objects.create(
        household=household,
        owner_user=user,
        device=token,
        kind="phone",
        app_version="eval",
        contract_version=limb_manifest.MANIFEST["contract_version"],
        manifest=limb_manifest.MANIFEST,
    )
    return token


def _pinned_hash(turn: dict) -> str:
    """The spec hash a recording pins for a turn: the specialist's own. The generalist's is not
    pinned, only its route: its prompt moves with every ticket that adds an engine tool, and a
    recording of the specialists must not need re-paying for each."""
    return "" if turn["route"] == "generalist" else turn["spec_hash"]


def _pin_problems(record: dict, pin: dict | None) -> list[str]:
    """Why a replayed turn is not the one recorded: its route or the routed spec's hash moved."""
    if not pin:
        return []
    out = []
    if record["route"] != pin["route"]:
        out.append(f"routed to {record['route']!r}, recorded as {pin['route']!r}: re-record")
    if pin.get("spec") and record["spec_hash"] != pin["spec"]:
        out.append(f"the {record['route']!r} spec changed since this was recorded: re-record")
    return out


def _run_once(
    case: dict,
    user,
    household,
    model: ModelClient,
    now: datetime,
    *,
    seed: tuple[str, ...] = (),
    tone_on: bool = False,
    pins: list[dict] | None = None,
    world: str | None = None,
) -> dict:
    zone = ZoneInfo(fixture.ZONE)
    today = now.astimezone(zone).date()
    turns_out = []
    reasons: list[str] = []
    cost = 0
    tokens = 0
    with transaction.atomic(), contextlib.ExitStack() as stack:
        fixture.seed(household, user, today, zone, extras=(*seed, *(case.get("seed") or ())))
        stack.enter_context(_world(world, user, household))
        token = _attach_phone(user, household) if case.get("limb") == "phone" else None
        request = member_request(user, token)
        conversation = open_conversation(request, None, "eval")
        for n, turn in enumerate(case["turns"]):
            calls: list[dict] = []
            # A turn is his words (`say`) or a prompt kind the engine speaks first (`kind` and its
            # `prompt` payload, sprint 3b T5): the same `run_turn` the door calls either way.
            said = turn.get("say", "")
            label = said or f"[{turn['kind']}]"
            gen = run_turn(
                request,
                said,
                model,
                conversation=conversation,
                now=now,
                do_prune=False,
                observe=calls.append,
                kind=turn.get("kind", "user"),
                prompt=turn.get("prompt"),
            )
            asked: list[str] = []
            try:
                while True:
                    event = next(gen)
                    if event.type == "tool_request":
                        asked.append(event.data["name"])
            except StopIteration as stop:
                state = stop.value
            route = ((state.route or {}).get("agents") or [""])[0]
            record = {
                "say": label,
                "final_text": state.final_text,
                "calls": calls,
                # Which spec answered (`router.py`) and how many model rounds it took.
                "route": route,
                "spec_hash": router.spec_for(route).content_hash if route else "",
                "rounds": state.budget.rounds,
                # The limb tools the model asked the phone for; the turn then waits for the
                # phone's result, so there is no reply yet to grade.
                "relayed": asked,
                "paused": state.status == "awaiting_limb",
            }
            got = grade_turn(record, turn.get("expect") or {}, today)
            if tone_on:
                got += tone.grade(record)
            got += _pin_problems(record, (pins or [None] * (n + 1))[n])
            reasons.extend(f"turn {n + 1}: {r}" for r in got)
            cost += state.budget.cost_micro_usd
            tokens += state.budget.prompt_tokens
            turns_out.append(
                {
                    "say": label,
                    "reply": state.final_text or state.words,
                    "route": record["route"],
                    "spec_hash": record["spec_hash"],
                    "rounds": record["rounds"],
                    "relayed": asked,
                    "calls": [{"name": c["name"], "args": c["args"], "ok": c["ok"]} for c in calls],
                }
            )
        transaction.set_rollback(True)
    return {"reasons": reasons, "turns": turns_out, "cost": cost, "tokens": tokens}


def run_suite(
    suite: dict,
    user,
    household,
    *,
    live_model: ModelClient | None = None,
    cassette: dict | None = None,
    runs: int | None = None,
    only: set[str] | None = None,
    max_cost_micro_usd: int = DEFAULT_MAX_COST_MICRO_USD,
) -> tuple[SuiteResult, dict | None]:
    """Live when `live_model` is given (returns the new cassette too); else replays `cassette`."""
    fixture.assert_local_database()
    if (live_model is None) == (cassette is None):
        raise ValueError("pass exactly one of live_model or cassette")
    result = SuiteResult(suite["suite"], float(suite.get("bar", 1.0)), [])
    if live_model is not None:
        now = datetime.now(UTC)
        recorded: dict = {
            "suite": suite["suite"],
            "recorded_at": now.isoformat(),
            "zone": fixture.ZONE,
            "runs": {},
            "pins": {},
        }
        clock = contextlib.nullcontext()
    else:
        now = datetime.fromisoformat(cassette["recorded_at"])
        recorded = None
        clock = frozen_clock(now)
    n_runs = runs or int(suite.get("runs", 1))
    extras = {
        "seed": tuple(suite.get("seed") or ()),
        "tone_on": bool(suite.get("tone")),
        "world": suite.get("fixture"),
    }
    with clock:
        for case in suite["cases"]:
            if only and case["id"] not in only:
                continue
            out = CaseResult(case["id"], bool(case.get("critical")))
            result.cases.append(out)
            if live_model is not None:
                kept = recorded["runs"].setdefault(case["id"], [])
                for _ in range(n_runs):
                    if result.cost_micro_usd >= max_cost_micro_usd:
                        result.stopped = (
                            f"spend stop at ${result.cost_micro_usd / 1e6:.2f} (ESTIMATE) before "
                            f"{case['id']}"
                        )
                        return result, recorded
                    model = RecordingModel(live_model)
                    run = _run_once(case, user, household, model, now, **extras)
                    kept.append(model.rounds)
                    recorded["pins"].setdefault(case["id"], []).append(
                        [{"route": t["route"], "spec": _pinned_hash(t)} for t in run["turns"]]
                    )
                    out.runs.append(run)
                    result.cost_micro_usd += run["cost"]
                    result.prompt_tokens += run["tokens"]
            else:
                pinned = (cassette.get("pins") or {}).get(case["id"]) or []
                for i, rounds in enumerate(
                    (cassette["runs"].get(case["id"]) or [])[: runs or None]
                ):
                    run = _run_once(
                        case,
                        user,
                        household,
                        CassetteModel(rounds),
                        now,
                        pins=pinned[i] if i < len(pinned) else None,
                        **extras,
                    )
                    out.runs.append(run)
                if not out.runs:
                    out.runs.append({"reasons": ["not in the cassette"], "turns": []})
    return result, recorded


def write_cassette(recorded: dict, path: Path | None = None) -> Path:
    path = path or CASSETTES / f"{recorded['suite']}.json"
    path.write_text(json.dumps(recorded, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return path


def keep_recording(
    result: SuiteResult,
    recorded: dict | None,
    *,
    only: set[str] | None = None,
    secret: str | None = None,
    path: Path | None = None,
) -> Path | None:
    """`LEGION_AGENT_EVAL_RECORD=1`'s one door: writes the cassette ONLY for a whole live run
    that passed. A failing run, a spend stop or an `only` subset returns None and the cassette
    already on disk stays byte-for-byte as it was (stage 2 found a failing live run had
    overwritten `voice21.json`: replay would then have graded a broken run as the reference).
    `secret` (the key) must not appear in the recording; if it does, nothing is written."""
    if recorded is None or only or result.stopped or not result.ok:
        return None
    recorded["graded"] = {c.id: [not r["reasons"] for r in c.runs] for c in result.cases}
    if secret and secret in json.dumps(recorded):
        raise ValueError("the recording holds the key; nothing was written")
    return write_cassette(recorded, path)


def read_cassette(suite: str) -> dict:
    return json.loads((CASSETTES / f"{suite}.json").read_text(encoding="utf-8"))
