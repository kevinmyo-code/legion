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


# Every env NAME the live engine carried on 2026-12-01, per side (names only, read with
# `gcloud run services|jobs describe ... env[].name`). ship.yml's guard (deploy/ship_engine_deploy.sh)
# stops a deploy that would drop any live name, and the only names a deploy can carry are the ones
# _common.py lists. A name live but in no list blocks every ship: LEGION_BOOTSTRAP_HOUSEHOLD_ID did,
# 2026-12-01. Add a name here when a ship sets a new one.
LIVE_SERVICE_ENV_NAMES = {
    "ALLOWED_HOSTS", "CSRF_TRUSTED_ORIGINS", "DATABASE_URL", "DJANGO_DEBUG", "GOOGLE_CLOUD_PROJECT",
    "LEGION_APK_BUCKET", "LEGION_CLAUDE_FILES_BUCKET",
    "LEGION_DEMO_MEDIA_BUCKET", "LEGION_GEMINI_KEY", "LEGION_GUNICORN_THREADS",
    "LEGION_GUNICORN_WORKERS", "LEGION_MCP", "LEGION_MEMORY_REVIEW", "LEGION_OPEN_LOOPS",
    "LEGION_VAULT_KEY", "MEDIA_ROOT", "PLAID_CLIENT_ID", "PLAID_ENV", "PLAID_SANDBOX_SECRET",
    "PLAID_SECRET", "SECRET_KEY", "VAPID_PRIVATE_KEY", "VAPID_PUBLIC_KEY", "VAPID_SUBJECT",
}
LIVE_JOB_ENV_NAMES = LIVE_SERVICE_ENV_NAMES | {"LEGION_BOOTSTRAP_HOUSEHOLD_ID"}
BOOTSTRAP = "LEGION_BOOTSTRAP_HOUSEHOLD_ID"


def _site_env() -> dict[str, str]:
    """A CLOUDRUN_ENV that sets every live plain name."""
    secrets = set(_common.SECRET_ENV_VARS) | set(_common.OPTIONAL_SECRET_ENV_VARS)
    return {name: "x" for name in LIVE_JOB_ENV_NAMES - secrets}


def test_a_deploy_keeps_every_live_env_name_on_each_side():
    site = _site_env()
    secrets = set(_common.secret_names_for(site))
    service_plan = set(_common.plain_env_from(site)) | secrets
    job_plan = set(_common.job_plain_env_from(site)) | secrets
    assert ship.env_drop(LIVE_SERVICE_ENV_NAMES, service_plan) == set()
    assert ship.env_drop(LIVE_JOB_ENV_NAMES, job_plan) == set()
    # And adds nothing to either side: the service plan is exactly what the service runs today.
    assert service_plan == LIVE_SERVICE_ENV_NAMES
    assert job_plan == LIVE_JOB_ENV_NAMES


def test_the_bootstrap_household_id_is_job_only():
    """ADR 0045 / ADR 0069: on the service the default-household lookup must stay as it is, so the
    id never reaches the service env; the job keeps it. Set only when set: a fresh clone gains no
    blank one."""
    assert BOOTSTRAP in SERVER_READS
    assert BOOTSTRAP in _common.JOB_ONLY_PLAIN_ENV_VARS
    for listed in (
        _common.PLAIN_ENV_VARS, _common.DEFAULTED_PLAIN_ENV_VARS, _common.OPTIONAL_PLAIN_ENV_VARS
    ):
        assert BOOTSTRAP not in listed
    site = {**_site_env(), BOOTSTRAP: "00000000-0000-4000-8000-000000000001"}
    assert BOOTSTRAP not in _common.plain_env_from(site)
    assert _common.job_plain_env_from(site)[BOOTSTRAP] == "00000000-0000-4000-8000-000000000001"
    assert BOOTSTRAP not in _common.job_plain_env_from({})
    assert BOOTSTRAP not in _common.job_plain_env_from({BOOTSTRAP: ""})


def test_deploy_job_builds_its_env_with_the_job_only_vars():
    """deploy_job.py is the one job deploy (ship_engine_deploy.sh runs it; ship.py builds its
    command from it). Read its source: main() needs gcloud and cannot run here."""
    src = (CLOUD / "deploy_job.py").read_text(encoding="utf-8")
    assert "plain_env = job_plain_env_from(cloud_env)" in src
    service_src = (CLOUD / "deploy.py").read_text(encoding="utf-8")
    assert "job_plain_env_from" not in service_src


def _job(env):
    return {"spec": {"template": {"spec": {"template": {"spec": {"containers": [{"env": env}]}}}}}}


def test_carried_forward_fills_the_bootstrap_id_from_the_live_job():
    """2026-12-01: the id was live on the job only and CLOUDRUN_ENV never held it."""
    job = _job([{"name": BOOTSTRAP, "value": "job-id"}, {"name": "MEDIA_ROOT", "value": "/tmp/x"}])
    for site in ({}, {BOOTSTRAP: ""}):
        carried = _common.carried_forward(site, job)
        assert carried == {BOOTSTRAP: "job-id"}
        assert _common.job_plain_env_from({**site, **carried})[BOOTSTRAP] == "job-id"
        assert BOOTSTRAP not in _common.plain_env_from({**site, **carried})
    # The secret's own value wins.
    assert _common.carried_forward({BOOTSTRAP: "site-id"}, job) == {}
    # Not live, or only as a secret reference: nothing carried (a fresh engine gains nothing).
    assert _common.carried_forward({}, _job([])) == {}
    ref = [{"name": BOOTSTRAP, "valueFrom": {"secretKeyRef": {"name": BOOTSTRAP, "key": "latest"}}}]
    assert _common.carried_forward({}, _job(ref)) == {}
    # Only the job-only list: another live plain name the secret omits is not carried.
    assert "MEDIA_ROOT" not in _common.carried_forward({}, job)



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


def test_a_differing_bootstrap_id_in_the_secret_is_a_conflict_by_name_only():
    job = _job([{"name": BOOTSTRAP, "value": "job-id"}])
    assert _common.conflicting_job_only({BOOTSTRAP: "other-id"}, job) == [BOOTSTRAP]
    assert _common.conflicting_job_only({BOOTSTRAP: "job-id"}, job) == []
    # Unset or blank on either side is carry-forward's case, not a conflict.
    assert _common.conflicting_job_only({}, job) == []
    assert _common.conflicting_job_only({BOOTSTRAP: ""}, job) == []
    assert _common.conflicting_job_only({BOOTSTRAP: "x"}, _job([])) == []


PINNED = (
    "server/memory/migrations/0004_a.py abc\n"
    "server/memory/migrations/0005_memory_embeddings.py def\nweb/x.js g\n"
)


def test_unconfirmed_migrations_waits_for_every_pinned_name():
    partial = "memory\n [X] 0004_a\n"  # the 2026-12-01 shape: the log landed in pieces
    assert _common.unconfirmed_migrations(PINNED, partial) == ["0005_memory_embeddings"]
    assert _common.unconfirmed_migrations(PINNED, "") == ["0004_a", "0005_memory_embeddings"]
    full = partial + " [X] 0005_memory_embeddings\n"
    assert _common.unconfirmed_migrations(PINNED, full) == []
    # An unapplied box and a longer name sharing the prefix are not confirmation.
    mixed = " [ ] 0004_a\n [X] 0004_a_more\n [X] 0005_memory_embeddings\n"
    assert _common.unconfirmed_migrations(PINNED, mixed) == ["0004_a"]
    assert _common.unconfirmed_migrations("web/x.js g\n", "") == []


def test_the_engine_brain_switch_reaches_cloud_run_and_is_never_a_flags_yaml_or_secret_value():
    """T0: LEGION_AGENTS_TURN is passed to the service and the job only when set, and its `on` comes
    from ship_checks.SWITCHED_ON, committed, not from flags.yaml or the CLOUDRUN_ENV secret."""
    checks = _load_ship_checks()
    assert "LEGION_AGENTS_TURN" in _common.OPTIONAL_PLAIN_ENV_VARS
    assert "LEGION_AGENTS_TURN" in SERVER_READS
    assert "LEGION_AGENTS_TURN" not in FLAGS
    assert _common.plain_env_from({"LEGION_AGENTS_TURN": "on"})["LEGION_AGENTS_TURN"] == "on"
    assert "LEGION_AGENTS_TURN" not in _common.plain_env_from({})
    assert "LEGION_AGENTS_TURN" in _common.job_plain_env_from({"LEGION_AGENTS_TURN": "on"})
    for name in checks.SWITCHED_ON:
        assert name in _common.OPTIONAL_PLAIN_ENV_VARS, f"{name} is switched on but never passed on"


def _load_ship_checks():
    spec_ = importlib.util.spec_from_file_location(
        "ship_checks_under_test", REPO / "deploy" / "ship_checks.py"
    )
    module = importlib.util.module_from_spec(spec_)
    spec_.loader.exec_module(module)
    return module


def test_ship_workflow_hands_the_switched_on_names_to_the_deploy_script():
    wf = (REPO / ".github" / "workflows" / "ship.yml").read_text(encoding="utf-8")
    assert "switch_on: ${{ steps.scope.outputs.switch_on }}" in wf
    assert "SWITCH_ON: ${{ needs.checks.outputs.switch_on }}" in wf


def test_ship_script_writes_checks_and_rolls_back_the_switched_on_names():
    src = (REPO / "deploy" / "ship_engine_deploy.sh").read_text(encoding="utf-8")
    # SWITCH_ON may be empty (no switch on); a required expansion would abort the ship that turns the last off
    assert '"${SWITCH_ON:?}"' not in src
    assert "SWITCH_ON=${SWITCH_ON:-}" in src
    # the secret may name a switched-on name only with the committed value
    assert "sets $n to a value other than the committed $v" in src
    # the only env name the "would add" guard lets through is a SWITCH_ON one
    assert 'case " $ON_NAMES " in *" $n "*) continue;;' in src
    assert "the deploy would add env$ADDS" in src
    # step 6 reads the value back on the new revision AND the job; the rollback text says so
    confirm = src.index("on $NEW_REV and on the job")
    assert src.index("== 6) confirm") < confirm < src.index("== 8) probes")
    assert "brain OFF" in src


def test_an_empty_switched_on_table_does_not_abort_the_ship(monkeypatch, capsys):
    """Review item 3: the rollback for a bad switch-on is to empty SWITCHED_ON. Prove the plan prints an
    empty switch_on= and that the script's own header line runs with SWITCH_ON empty (and still stops on a
    variable that is truly required)."""
    import shutil
    import subprocess

    checks = _load_ship_checks()
    monkeypatch.setattr(checks, "SWITCHED_ON", {})
    assert checks.main(["plan"]) == 0
    assert "switch_on=" + chr(10) in capsys.readouterr().out
    bash = shutil.which("bash")
    if bash is None:
        pytest.skip("no bash")
    src = (REPO / "deploy" / "ship_engine_deploy.sh").read_text(encoding="utf-8")
    lines = src.splitlines()
    head = next(i for i, ln in enumerate(lines) if ln.startswith("set -euo pipefail"))
    end = next(
        i for i, ln in enumerate(lines) if ln.startswith("SWITCH_ON=${SWITCH_ON:-}")
    )
    nl = chr(10)
    body = nl.join(lines[head : end + 1])
    frag = (
        body
        + nl
        + 'for kv in $SWITCH_ON; do echo "x $kv"; done'
        + nl
        + "echo reached"
        + nl
    )
    names = "FIX LIVE_CODE EXPECT_LIVE_REV SWITCHES PROJECT REGION SERVICE JOB ENGINE_URL".split()
    env = dict.fromkeys(names, "v")
    run = dict(capture_output=True, text=True)
    ok = subprocess.run([bash, "-c", frag], env={**env, "SWITCH_ON": ""}, **run)
    assert ok.returncode == 0 and ok.stdout.strip() == "reached", ok.stderr
    no_switches = {k: v for k, v in env.items() if k != "SWITCHES"}
    unset = subprocess.run([bash, "-c", frag], env=no_switches, **run)
    assert unset.returncode != 0
    assert "SWITCHED_ON and put it back in SWITCHES" in src


def test_probes_check_the_engine_answers_when_the_ship_switched_it_on():
    src = (REPO / "deploy" / "post_deploy_probes.sh").read_text(encoding="utf-8")
    assert "has_switch_on LEGION_AGENTS_TURN" in src
    assert '/api/agents/brain' in src and 'engine_answering' in src
    assert "after the ship switched it on" in src
    assert "has_switch LEGION_AGENTS_TURN" not in src  # the dark check is gone with the dark switch


def test_ship_script_runs_probes_even_when_the_schema_check_times_out():
    src = (REPO / "deploy" / "ship_engine_deploy.sh").read_text(encoding="utf-8")
    assert "exit 1; }\n  OUT=" not in src  # no stop between the job and the read loop
    probes = src.index("bash deploy/post_deploy_probes.sh")
    assert probes > src.index("MIGRATION_FAIL=\"not confirmed")
    assert src.index('[ -n "$MIGRATION_FAIL" ]') > probes
    assert src.index("conflicting_job_only") < src.index("carried_forward(values")
