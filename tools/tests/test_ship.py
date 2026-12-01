# ruff: noqa: E501  (operator-facing messages read better unbroken)
"""deploy/ship.py: the pure parts, and flags.yaml against what the server actually reads.

No gcloud, no git, no network. Run from the repo root:

    python -m pytest tools/tests/test_ship.py -p no:cacheprovider
"""

from __future__ import annotations

import datetime as dt
import importlib.util
import re
import sys
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]
SERVER = REPO / "server"
CLOUD = REPO / "deploy" / "cloudrun"

spec = importlib.util.spec_from_file_location("ship_under_test", REPO / "deploy" / "ship.py")
ship = importlib.util.module_from_spec(spec)
sys.modules["ship_under_test"] = ship
spec.loader.exec_module(ship)

sys.path.insert(0, str(CLOUD))
import _common  # noqa: E402

FLAGS = ship.load_flags((CLOUD / "flags.yaml").read_text(encoding="utf-8"))


def _server_reads() -> set[str]:
    """Every environment variable name the server reads: os.environ.get("X") / os.environ["X"] /
    os.getenv("X") anywhere under server/ (tests excluded), a NAME_ENV = "X" style constant handed
    to os.environ elsewhere, and ${X} in entrypoint.sh."""
    names: set[str] = set()
    pat = re.compile(r"""(?:environ(?:\.get)?\(|environ\[|getenv\()\s*["']([A-Z][A-Z0-9_]+)["']""")
    const = re.compile(r"""^[A-Z_]*ENV[A-Z_]*\s*=\s*["']([A-Z][A-Z0-9_]+)["']""", re.M)
    for path in SERVER.rglob("*.py"):
        if "tests" in path.parts or ".venv" in path.parts or "node_modules" in path.parts:
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        names.update(pat.findall(text))
        names.update(const.findall(text))
    names.update(
        re.findall(r"\$\{([A-Z][A-Z0-9_]+)", (SERVER / "entrypoint.sh").read_text(encoding="utf-8"))
    )
    return names


SERVER_READS = _server_reads()


@pytest.mark.parametrize("name", sorted(FLAGS))
def test_every_flag_is_read_by_the_server(name):
    spec_ = FLAGS[name]
    if name in SERVER_READS:
        return
    # A pure deploy switch (LEGION_FIRMS) mounts a secret; the server reads the SECRET.
    assert spec_ and spec_.get("secret") in SERVER_READS, (
        f"flags.yaml sets {name} but nothing under server/ reads it (settings.py, the owning module "
        f"or entrypoint.sh): a flag that changes nothing"
    )


@pytest.mark.parametrize("name", sorted(FLAGS))
def test_every_flag_reaches_cloud_run(name):
    passed = set(_common.OPTIONAL_PLAIN_ENV_VARS) | set(_common.PLAIN_ENV_VARS)
    assert name in passed, f"{name} is in flags.yaml but _common.py never passes it to Cloud Run"


def test_secret_flags_mount_their_secret():
    for name, spec_ in FLAGS.items():
        if spec_ and spec_.get("secret"):
            assert _common.OPTIONAL_SECRET_ENV_VARS.get(spec_["secret"]) == name


def test_every_passed_switch_is_read_by_the_server():
    """The other direction: each optional name _common.py passes to Cloud Run is read by the
    server, or is a deploy switch that mounts a secret the server reads. A name nothing reads is a
    knob that does nothing."""
    switches = set(_common.OPTIONAL_SECRET_ENV_VARS.values())
    for name in _common.OPTIONAL_PLAIN_ENV_VARS:
        assert name in SERVER_READS or name in switches, f"{name} is passed but nothing reads it"


def test_the_web_voice_switch_is_passed_only_when_set():
    """ADR 0102: the web assistant's engine is a code default (cascade); the rollback to Live is one
    `.env` line per role, passed to Cloud Run only when it is set."""
    for name in ("LEGION_WEB_VOICE", "LEGION_WEB_VOICE_RECRUITER"):
        assert name in _common.OPTIONAL_PLAIN_ENV_VARS
        assert name in SERVER_READS
        assert name not in _common.PLAIN_ENV_VARS


def test_flags_yaml_rejects_unquoted_booleans():
    with pytest.raises(ship.Stop):
        ship.load_flags("flags:\n  LEGION_X: on\n")


def test_decide_flags_merges_and_refuses_clashes():
    flags = ship.load_flags(
        'flags:\n  A: "on"\n  B: null\n  C: {value: "x", secret: S, readme: R}\n'
    )
    plan = ship.decide_flags({"SITE": "1"}, flags, lambda s: True)
    assert plan.values == {"SITE": "1", "A": "on", "C": "x"}
    assert plan.off == ["B"] and not plan.owed
    plan = ship.decide_flags({}, flags, lambda s: False)
    assert "C" not in plan.values and plan.owed and "S" in plan.owed[0]
    with pytest.raises(ship.Stop):
        ship.decide_flags({"A": "off"}, flags, lambda s: True)
    with pytest.raises(ship.Stop):
        ship.decide_flags({"B": "on"}, flags, lambda s: True)


def test_env_drop():
    assert ship.env_drop({"A", "B"}, {"A"}) == {"B"}
    assert ship.env_drop({"A"}, {"A", "C"}) == set()


# Every env NAME the live engine carried on 2026-12-01 (the `legion` service and the `legion-worker`
# job together; names only, read with `gcloud run services|jobs describe ... env[].name`). ship.yml's
# guard (deploy/ship_engine_deploy.sh) stops a deploy that would drop any live name, and the only
# names a deploy can carry are the ones _common.py lists. A name live but in no list blocks every
# ship: LEGION_BOOTSTRAP_HOUSEHOLD_ID did, 2026-12-01. Add a name here when a ship sets a new one.
LIVE_ENV_NAMES = {
    "ALLOWED_HOSTS", "CSRF_TRUSTED_ORIGINS", "DATABASE_URL", "DJANGO_DEBUG", "GOOGLE_CLOUD_PROJECT",
    "LEGION_APK_BUCKET", "LEGION_BOOTSTRAP_HOUSEHOLD_ID", "LEGION_CLAUDE_FILES_BUCKET",
    "LEGION_DEMO_MEDIA_BUCKET", "LEGION_GEMINI_KEY", "LEGION_GUNICORN_THREADS",
    "LEGION_GUNICORN_WORKERS", "LEGION_MCP", "LEGION_MEMORY_REVIEW", "LEGION_OPEN_LOOPS",
    "LEGION_VAULT_KEY", "MEDIA_ROOT", "PLAID_CLIENT_ID", "PLAID_ENV", "PLAID_SANDBOX_SECRET",
    "PLAID_SECRET", "SECRET_KEY", "VAPID_PRIVATE_KEY", "VAPID_PUBLIC_KEY", "VAPID_SUBJECT",
}


def _deploy_plan(site_env: dict[str, str]) -> set[str]:
    """The names a deploy sets, computed as ship_engine_deploy.sh's PLAN step computes them."""
    return set(_common.plain_env_from(site_env)) | set(_common.secret_names_for(site_env))


def test_a_deploy_can_carry_every_live_env_name():
    secrets = set(_common.SECRET_ENV_VARS) | set(_common.OPTIONAL_SECRET_ENV_VARS)
    site_env = {name: "x" for name in LIVE_ENV_NAMES - secrets}
    assert ship.env_drop(LIVE_ENV_NAMES, _deploy_plan(site_env)) == set(), (
        "a live env name that _common.py never passes: with it in CLOUDRUN_ENV the deploy still "
        "drops it, and the drop guard stops every ship"
    )


def test_the_bootstrap_household_id_is_passed_only_when_set():
    """Optional, never required: an engine without it (a fresh clone) must not gain a blank one,
    which the guard would also stop on as an added name."""
    name = "LEGION_BOOTSTRAP_HOUSEHOLD_ID"
    assert name in SERVER_READS
    assert name not in _common.PLAIN_ENV_VARS and name not in _common.DEFAULTED_PLAIN_ENV_VARS
    assert _common.plain_env_from({name: "00000000-0000-4000-8000-000000000001"})[name] == (
        "00000000-0000-4000-8000-000000000001"
    )
    assert name not in _common.plain_env_from({})
    assert name not in _common.plain_env_from({name: ""})


def _svc(env):
    return {"spec": {"template": {"spec": {"containers": [{"env": env}]}}}}


def _job(env):
    return {"spec": {"template": {"spec": {"template": {"spec": {"containers": [{"env": env}]}}}}}}


def test_carried_forward_fills_the_bootstrap_id_from_the_live_job():
    """2026-12-01: the id was live on the job only and CLOUDRUN_ENV never held it."""
    name = "LEGION_BOOTSTRAP_HOUSEHOLD_ID"
    assert name in _common.CARRY_FORWARD_ENV_VARS
    job = _job([{"name": name, "value": "job-id"}, {"name": "MEDIA_ROOT", "value": "/tmp/x"}])
    for site in ({}, {name: ""}):
        carried = _common.carried_forward(site, _svc([]), job)
        assert carried == {name: "job-id"}
        assert name in _common.plain_env_from({**site, **carried})
    # The secret's own value wins; the service's beats the job's.
    assert _common.carried_forward({name: "site-id"}, _svc([]), job) == {}
    assert _common.carried_forward({}, _svc([{"name": name, "value": "svc-id"}]), job) == {name: "svc-id"}
    # Not live anywhere, or only as a secret reference: nothing carried (a fresh engine gains nothing).
    assert _common.carried_forward({}, _svc([]), _job([])) == {}
    ref = [{"name": name, "valueFrom": {"secretKeyRef": {"name": name, "key": "latest"}}}]
    assert _common.carried_forward({}, _svc(ref), _job(ref)) == {}
    # Only the keep-list: another live plain name the secret omits is not carried.
    assert "MEDIA_ROOT" not in _common.carried_forward({}, _svc([]), job)


def test_carry_forward_names_reach_cloud_run():
    for name in _common.CARRY_FORWARD_ENV_VARS:
        assert name in _common.OPTIONAL_PLAIN_ENV_VARS, f"{name} is carried forward but never passed"


def test_refused_window():
    assert ship.in_refused_window(30) and ship.in_refused_window(45) and ship.in_refused_window(40)
    assert not ship.in_refused_window(29) and not ship.in_refused_window(46)


def test_quiet_window_reads_the_real_crontab():
    rows = ship.parse_crontab_text((REPO / "deploy" / "crontab").read_text(encoding="utf-8"))
    tasks = {t for _, _, t in rows}
    assert "push_dispatch" in tasks and "evaluate_watches" in tasks
    # push_dispatch is */5: at hh:04:10 it fires at hh:05.
    due = ship.next_fires(rows, dt.datetime(2026, 11, 10, 9, 4, 10), 150)
    assert any(t == "push_dispatch" for _, t in due)
    # hh:00:20 -> next is push_dispatch at :05, 280 s away: quiet for 150 s.
    assert ship.next_fires(rows, dt.datetime(2026, 11, 10, 9, 0, 20), 150) == []
    # 03:00 backup_nightly only at hour 3.
    due = ship.next_fires(rows, dt.datetime(2026, 11, 10, 2, 59, 30), 60)
    assert {"backup_nightly", "push_dispatch", "heartbeat"} <= {t for _, t in due}


def test_cron_field():
    assert ship._cron_field("*/15", 0, 59) == {0, 15, 30, 45}
    assert ship._cron_field("7,22", 0, 59) == {7, 22}
    assert ship._cron_field("1-3", 0, 23) == {1, 2, 3}


def test_unapplied_reads_showmigrations_plan():
    log = "[X]  watches.0001_initial\n[ ]  open_loops.0002_x\n[X]  core.0001_create_django_schema\n"
    assert ship.unapplied(["watches.0001_initial", "open_loops.0002_x"], log) == [
        "open_loops.0002_x"
    ]


def test_migrations_in_tree_finds_django_migrations():
    found = ship.migrations_in_tree(SERVER)
    assert "core.0001_create_django_schema" in found
    assert all(re.fullmatch(r"\w+\.\d{4}_\w+", m) for m in found)
