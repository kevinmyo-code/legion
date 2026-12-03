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
    # milestone M2: the mounts those names bring, by name, the same way
    assert "secret_on: ${{ steps.scope.outputs.secret_on }}" in wf
    assert "SECRET_ON: ${{ needs.checks.outputs.secret_on }}" in wf


def test_ship_script_writes_checks_and_rolls_back_the_switched_on_names():
    src = (REPO / "deploy" / "ship_engine_deploy.sh").read_text(encoding="utf-8")
    # SWITCH_ON may be empty (no switch on); a required expansion would abort the ship that turns the last off
    assert '"${SWITCH_ON:?}"' not in src
    assert "SWITCH_ON=${SWITCH_ON:-}" in src
    # the secret may name a switched-on name only with the committed value
    assert "sets $n to a value other than the committed $v" in src
    # the only env names the "would add" guard lets through are SWITCH_ON ones and their SECRET_ON
    # mounts (it read `case " $ON_NAMES " ... continue` inline until milestone M2; the guard
    # itself is run by the env-rules tests below)
    assert 'ADDS=$(env_adds "$WILL" "$SVC_NAMES $JOB_NAMES" "$ON_NAMES $SECRET_NAMES")' in src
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
    # The mounts ride with a switch, so emptying SWITCHED_ON empties SWITCHED_ON_SECRETS with it.
    monkeypatch.setattr(checks, "SWITCHED_ON", {})
    monkeypatch.setattr(checks, "SWITCHED_ON_SECRETS", {})
    assert checks.main(["plan"]) == 0
    out = capsys.readouterr().out
    assert "switch_on=" + chr(10) in out and "secret_on=" + chr(10) in out
    bash = shutil.which("bash")
    if bash is None:
        pytest.skip("no bash")
    src = (REPO / "deploy" / "ship_engine_deploy.sh").read_text(encoding="utf-8")
    lines = src.splitlines()
    head = next(i for i, ln in enumerate(lines) if ln.startswith("set -euo pipefail"))
    end = next(
        i for i, ln in enumerate(lines) if ln.startswith("SECRET_ON=${SECRET_ON:-}")
    )
    nl = chr(10)
    body = nl.join(lines[head : end + 1])
    frag = (
        body
        + nl
        + 'for kv in $SWITCH_ON $SECRET_ON; do echo "x $kv"; done'
        + nl
        + "echo reached"
        + nl
    )
    names = "FIX LIVE_CODE EXPECT_LIVE_REV SWITCHES PROJECT REGION SERVICE JOB ENGINE_URL".split()
    env = dict.fromkeys(names, "v")
    run = dict(capture_output=True, text=True)
    ok = subprocess.run([bash, "-c", frag], env={**env, "SWITCH_ON": "", "SECRET_ON": ""}, **run)
    assert ok.returncode == 0 and ok.stdout.strip() == "reached", ok.stderr
    # A workflow from before milestone M2 passes no SECRET_ON at all: still not an abort.
    old = subprocess.run([bash, "-c", frag], env={**env, "SWITCH_ON": ""}, **run)
    assert old.returncode == 0 and old.stdout.strip() == "reached", old.stderr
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


# ------------------------------------------------------------------------------------------------
# Milestone M2 (2026-12-03): the cloud ship turns on the board, mail and GitHub status, and mounts
# the GitHub token. These run the deploy script's own guards under bash (the "env rules" block and
# step 1's switch loops), not only read its text.
SHIP_SH = REPO / "deploy" / "ship_engine_deploy.sh"
TOKEN = "LEGION_GITHUB_TOKEN"


def _bash() -> str:
    import shutil

    bash = shutil.which("bash")
    if bash is None:
        pytest.skip("no bash")
    return bash


def _env_rules() -> str:
    src = SHIP_SH.read_text(encoding="utf-8")
    return src[src.index("# ---- env rules") : src.index("# ---- end env rules")]


def _rules(script: str, **env: str) -> str:
    """Run `script` after the deploy script's env-rules block; stdout, stripped."""
    import subprocess

    r = subprocess.run(
        [_bash(), "-c", _env_rules() + "\n" + script], env=env, capture_output=True, text=True
    )
    assert r.returncode == 0, r.stderr
    return r.stdout.strip()


def _env_adds(plan: str, live: str, allowed: str) -> list[str]:
    out = _rules('env_adds "$P" "$L" "$A"', P=plan, L=live, A=allowed)
    return out.split()


def _secret_problem(secret: str, switch: str, on: str, plain: str, secrets: str) -> str:
    return _rules(
        'secret_on_problem "$S" "$W" "$O" "$PL" "$SE"',
        S=secret, W=switch, O=on, PL=plain, SE=secrets,
    )


SWITCH_VALUE_CASES = [
    ("LEGION_GITHUB_REPOS", "kevinmyo-code/legion", True),
    ("LEGION_GITHUB_REPOS", "a-b/c.d,e/f_g", True),
    ("LEGION_GITHUB_REPOS", "kevinmyo-code", False),
    ("LEGION_GITHUB_REPOS", "a/b/c", False),
    ("LEGION_GITHUB_REPOS", "a/..", False),
    ("LEGION_GITHUB_REPOS", "../x", False),
    ("LEGION_GITHUB_REPOS", "a/b,", False),
    ("LEGION_GITHUB_REPOS", "a/$(id)", False),
    ("LEGION_MAIL", "on", True),
    ("LEGION_MAIL", "a/b", False),
    ("LEGION_BOARD", "kevinmyo-code/legion", False),
    ("LEGION_AGENTS_TURN", "on;x", False),
]


@pytest.mark.parametrize(("name", "value", "ok"), SWITCH_VALUE_CASES)
def test_a_slash_passes_only_for_the_github_repos_in_the_plan_and_in_the_deploy_script(
    name, value, ok
):
    """One rule, held twice: ship_checks.py refuses at plan time, the deploy script again before it
    writes the value into the run's .env. The two must agree on every case."""
    checks = _load_ship_checks()
    assert (checks.switched_on_problems(on={**checks.SWITCHED_ON, name: value}) == []) is ok
    said = _rules('switch_value_ok "$N" "$V" && echo yes || echo no', N=name, V=value)
    assert said == ("yes" if ok else "no")


def test_each_mount_is_commons_own_pairing_and_none_is_silent():
    checks = _load_ship_checks()
    for secret, switch in checks.SWITCHED_ON_SECRETS.items():
        assert _common.OPTIONAL_SECRET_ENV_VARS.get(secret) == switch
        assert switch in checks.SWITCHED_ON and secret not in checks.SWITCHED_ON
        assert secret not in _common.OPTIONAL_PLAIN_ENV_VARS
        assert secret not in _common.PLAIN_ENV_VARS
        assert secret in SERVER_READS
    # A switched-on name that mounts a secret must name that mount: the ship would stop otherwise.
    for secret, switch in _common.OPTIONAL_SECRET_ENV_VARS.items():
        if switch in checks.SWITCHED_ON:
            assert checks.SWITCHED_ON_SECRETS.get(secret) == switch, secret


def test_a_ship_adds_exactly_the_switched_on_names_and_their_named_mounts():
    """The plan _common.py builds from a site env plus SWITCHED_ON, against the live names: what is
    new is exactly SWITCHED_ON and SWITCHED_ON_SECRETS, and the script's guard lets that through."""
    checks = _load_ship_checks()
    site = {**_site_env(), **checks.SWITCHED_ON}
    will = (
        set(_common.plain_env_from(site))
        | set(_common.job_plain_env_from(site))
        | set(_common.secret_names_for(site))
    )
    allowed = set(checks.SWITCHED_ON) | set(checks.SWITCHED_ON_SECRETS)
    assert will - LIVE_JOB_ENV_NAMES == allowed
    live = " ".join(sorted(LIVE_JOB_ENV_NAMES))
    assert _env_adds(" ".join(sorted(will)), live, " ".join(sorted(allowed))) == []


def test_an_unknown_env_name_still_stops_the_ship():
    allowed = "LEGION_BOARD LEGION_GITHUB_REPOS LEGION_GITHUB_TOKEN"
    live = "ALLOWED_HOSTS SECRET_KEY"
    plan = "ALLOWED_HOSTS SECRET_KEY LEGION_BOARD LEGION_NEW_THING"
    assert _env_adds(plan, live, allowed) == ["LEGION_NEW_THING"]
    # The token passes only because it is named; unnamed, it stops like any other name.
    assert _env_adds(f"ALLOWED_HOSTS {TOKEN}", live, "LEGION_GITHUB_REPOS") == [TOKEN]
    # Another optional mount does not ride on the GitHub one.
    assert _env_adds("LEGION_FIRMS_MAP_KEY", live, allowed) == ["LEGION_FIRMS_MAP_KEY"]
    # Names match whole, both ways: a name inside an allowed one, or holding one, is not allowed.
    assert _env_adds("LEGION_BOARD_ACTIONS", live, allowed) == ["LEGION_BOARD_ACTIONS"]
    assert _env_adds("LEGION_GITHUB", live, allowed) == ["LEGION_GITHUB"]
    assert _env_adds("KEY", live, "ALLOWED_HOSTS SECRET_KEY") == ["KEY"]


def test_the_github_token_arrives_as_a_secret_mount_never_a_plain_value():
    site = {**_site_env(), "LEGION_GITHUB_REPOS": "owner/repo", TOKEN: "not-a-real-token"}
    assert TOKEN in _common.secret_names_for(site)
    assert f"{TOKEN}={TOKEN}:latest" in _common.secrets_flag_value(_common.secret_names_for(site))
    # Even when an env file names it, it never reaches the plain env of either side.
    assert TOKEN not in _common.plain_env_from(site)
    assert TOKEN not in _common.job_plain_env_from(site)
    # Without its switch it is not mounted at all.
    assert TOKEN not in _common.secret_names_for(_site_env())
    # The deploy script's check on the plan.
    on, repos = " LEGION_BOARD LEGION_GITHUB_REPOS", "LEGION_GITHUB_REPOS"
    plain, secrets = "ALLOWED_HOSTS LEGION_GITHUB_REPOS", f"SECRET_KEY {TOKEN}"
    assert _secret_problem(TOKEN, repos, on, plain, secrets) == ""
    assert "plain value" in _secret_problem(TOKEN, repos, on, f"{plain} {TOKEN}", secrets)
    assert "does not mount" in _secret_problem(TOKEN, repos, on, plain, "SECRET_KEY")
    assert "does not turn on" in _secret_problem(TOKEN, repos, " LEGION_BOARD", plain, secrets)


def test_step_6_confirms_the_mount_as_a_reference_and_never_reads_a_value():
    ref = {"name": TOKEN, "valueFrom": {"secretKeyRef": {"name": TOKEN, "key": "latest"}}}
    assert _common.secret_ref_of([{"name": "X", "value": "1"}, ref], TOKEN) == TOKEN
    assert _common.secret_ref_of([{"name": TOKEN, "value": "leak"}], TOKEN) == "plain"
    assert _common.secret_ref_of([{**ref, "value": "leak"}], TOKEN) == "plain"
    other = {"name": TOKEN, "valueFrom": {"secretKeyRef": {"name": "OTHER", "key": "latest"}}}
    assert _common.secret_ref_of([other], TOKEN) == "OTHER"
    assert _common.secret_ref_of([], TOKEN) == ""
    src = SHIP_SH.read_text(encoding="utf-8")
    six, eight = src.index("== 6) confirm"), src.index("== 8) probes")
    assert six < src.index("for kv in $SECRET_ON; do", six) < eight
    assert src.count("c.secret_ref_of(", six, eight) == 2  # the revision and the job
    assert six < src.index('[ "$REV_REF" = "$s" ]') < src.index('[ "$JOB_REF" = "$s" ]') < eight


def _step_1_switch_loops(tmp_path, env_lines: str, switch_on: str, secret_on: str):
    """Step 1's SWITCH_ON and SECRET_ON loops, run as they are, against a made-up env file."""
    import subprocess

    src = SHIP_SH.read_text(encoding="utf-8")
    loops = src[src.index('ON_NAMES=""') : src.index("# Carry forward")]
    env_file = tmp_path / "cloudrun.env"
    env_file.write_text(env_lines, encoding="utf-8", newline="\n")
    script = "\n".join([
        "set -euo pipefail",
        'stop() { echo "STOP $*"; exit 1; }',
        _env_rules(),
        f"ENV_FILE='{env_file.as_posix()}'",
        loops,
        'echo "ON=$ON_NAMES"; echo "SECRETS=$SECRET_NAMES"',
    ])
    env = {"SWITCH_ON": switch_on, "SECRET_ON": secret_on}
    r = subprocess.run([_bash(), "-c", script], env=env, capture_output=True, text=True)
    return r, env_file.read_text(encoding="utf-8")


def test_step_1_writes_the_switched_on_values_and_names_the_mount(tmp_path, capsys):
    checks = _load_ship_checks()
    assert checks.main(["plan"]) == 0
    plan = dict(ln.split("=", 1) for ln in capsys.readouterr().out.splitlines())
    r, env = _step_1_switch_loops(
        tmp_path, "ALLOWED_HOSTS=x\n", plan["switch_on"], plan["secret_on"]
    )
    assert r.returncode == 0, r.stdout + r.stderr
    for name, value in checks.SWITCHED_ON.items():
        assert f"{name}={value}\n" in env
    assert "SECRETS= LEGION_GITHUB_TOKEN" in r.stdout
    assert TOKEN not in env  # the mount is a name only; nothing about it goes in the env file


def test_step_1_stops_on_a_token_value_in_the_env_file(tmp_path):
    r, _ = _step_1_switch_loops(
        tmp_path,
        f"ALLOWED_HOSTS=x\n{TOKEN}=not-a-real-token\n",
        "LEGION_GITHUB_REPOS=kevinmyo-code/legion",
        f"{TOKEN}=LEGION_GITHUB_REPOS",
    )
    assert r.returncode != 0 and "never a value in the env file" in r.stdout


@pytest.mark.parametrize(
    ("env_lines", "switch_on", "words"),
    [
        ("", "LEGION_MAIL=a/b", "value shape allowed"),
        ("", "LEGION_GITHUB_REPOS=a/b/c", "value shape allowed"),
        (
            "LEGION_GITHUB_REPOS=other/repo\n",
            "LEGION_GITHUB_REPOS=kevinmyo-code/legion",
            "other than",
        ),
    ],
)
def test_step_1_stops_on_a_bad_or_second_value(tmp_path, env_lines, switch_on, words):
    r, _ = _step_1_switch_loops(tmp_path, env_lines, switch_on, "")
    assert r.returncode != 0 and words in r.stdout


def test_flags_yaml_agrees_with_what_the_cloud_ship_switches():
    """flags.yaml is the laptop ship.py's file; the cloud ship reads ship_checks.py. Where both
    name a switch they agree, and the header says which one the cloud ship reads."""
    checks = _load_ship_checks()
    for name, value in checks.SWITCHED_ON.items():
        if name in FLAGS:
            assert FLAGS[name] is not None and FLAGS[name]["value"] == value, name
    for secret, switch in checks.SWITCHED_ON_SECRETS.items():
        if switch in FLAGS:
            assert FLAGS[switch]["secret"] == secret, switch
    for name in checks.SWITCHES:
        if name in FLAGS:
            assert FLAGS[name] is None, name
    for name in ("LEGION_BOARD", "LEGION_MAIL", "LEGION_GITHUB_REPOS"):
        assert name in FLAGS
    header = (CLOUD / "flags.yaml").read_text(encoding="utf-8").split("\nflags:")[0]
    assert "does NOT read it" in header and "deploy/ship_checks.py" in header


def test_probes_expect_the_board_to_answer_once_the_ship_switched_it_on():
    src = (REPO / "deploy" / "post_deploy_probes.sh").read_text(encoding="utf-8")
    no_session = (
        'want "GET /api/board (no session, LEGION_BOARD on)" '
        '"$(code "$U/api/board")" "401 403"'
    )
    assert no_session in src
    on = src.index("if has_switch_on LEGION_BOARD; then", src.index("signed-in dark checks"))
    assert "LEGION_BOARD is not on" in src[on:] and '"spoken": *\\[' in src[on:]
    assert "has_switch LEGION_BOARD" in src  # the 404 check stays for a rollback to SWITCHES
    # What the probes rely on in the engine: the switched-off words and the 200 body's key.
    views = (SERVER / "board" / "views.py").read_text(encoding="utf-8")
    assert "(LEGION_BOARD is not on)" in views and "spoken = serializers.ListField(" in views
