"""Shared plumbing for the three Cloud Run scripts in this folder.

Modelled on the Windows-quoting and .env-reading shape in
`midconerpdash/deploy.py` (a reference Kevin already operates on Cloud Run),
rewritten for LEGION rather than copied: that project reads secret VALUES
out of a local `.env` and ships them inline; this one never does that for a
secret (CLAUDE.md section 7, and the ticket's own "never --set-env-vars for
a secret"). Secrets here are Secret Manager references by NAME only - the
scripts in this folder never hold a secret's value in memory.
"""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SERVER_DIR = HERE.parent.parent / "server"

DEFAULT_SERVICE = "legion"
DEFAULT_REGION = "us-south1"

# Secret Manager secret NAMES. The scripts assume a secret of this exact
# name exists with a "latest" version - `README.md` in this folder gives
# the `gcloud secrets create` command. Never read from `.env`, never
# printed, never passed through `--set-env-vars`.
# LEGION_GEMINI_KEY: the Gemini API key the recruiter page's assistant speaks and reads with.
# Demo-only prune (2026-12-16): the engine serves /try and nothing else, so these three are the
# whole list. LEGION_VAULT_KEY (ingest's session vault) and the three Plaid secrets left with the
# jobs that read them; unset, the vault refuses to store and the bank connection says it is not
# set up, in words, and nothing on /try reads either.
SECRET_ENV_VARS = (
    "SECRET_KEY",
    "DATABASE_URL",
    "LEGION_GEMINI_KEY",
)

# Non-secret configuration, read from `deploy/cloudrun/.env` (copy
# `.env.example`). Deliberately a SEPARATE file from `deploy/.env`: that one
# is the local dev/compose config (ALLOWED_HOSTS=localhost, a
# postgres-in-a-container DATABASE_URL) and reusing it here would ship a
# Cloud Run service that answers to "localhost" and does not know its own
# Supabase URL is a secret. Values may contain commas (ALLOWED_HOSTS is
# itself a comma list), so they are written to a temporary env-vars YAML
# file for `gcloud run deploy --env-vars-file`, never to
# `--set-env-vars` inline, which breaks on the first comma in a value.
PLAIN_ENV_VARS = ("ALLOWED_HOSTS", "CSRF_TRUSTED_ORIGINS", "MEDIA_ROOT", "DJANGO_DEBUG")

# Optional non-secret switches: passed through when set in `.env`, omitted (so the
# server's own default applies) when not. engine-mcp ticket 10: LEGION_MCP=on turns the
# /mcp endpoint on, LEGION_MCP_RATE overrides its per-token throttle. Without this the
# service could never be switched on, because --env-vars-file carries only the names above.
# Round 5 (2026-11-10): LEGION_GITHUB_REPOS is the comma list of `owner/name` repos the read-only
# `github_status` tool may read; its token, LEGION_GITHUB_TOKEN, is a secret mounted only when this
# is set (OPTIONAL_SECRET_ENV_VARS). Unset, the tool says GitHub is not set up.
# Engine runtime upgrade (architecture review 2026-11-10, items 3, 4, 5, 12, 15; Q9):
# LEGION_SKIP_MIGRATE=1 skips `migrate` on container start (`server/entrypoint.sh`); keep it OUT
#   of `.env` until the ship flow runs migrate as a job execution before the service deploy
#   (`deploy/ship.py` does; then set it in `flags.yaml`, never by hand on one revision).
# LEGION_CONN_MAX_AGE: seconds a thread keeps its database connection (unset 60; 0 = per request).
# GOOGLE_CLOUD_PROJECT: already in `.env` for these scripts; passed through so the engine's JSON
#   logs can name `logging.googleapis.com/trace` (unset: logs carry no trace link).
# LEGION_CSP=on|report|off: the SPA's Content-Security-Policy (unset is `report`, report-only).
# LEGION_SCHEDULER_SA + LEGION_TICK_AUDIENCE: the service account Cloud Scheduler's OIDC token must
#   name and the audience it must carry, for `POST /api/internal/tick/<task>`; either unset, the
#   endpoint refuses every call (404).
# LEGION_MODELS: overrides for `GET /api/config/models`, `name=model` comma list (unset: engine
#   defaults).
# LEGION_MEMBER_DAILY_CAP: a member's daily web-assistant spend cap in USD (unset or 0 is off;
#   suggested 3). LEGION_MEMBER_MINT_COST_USD: what one member Live mint is counted as (unset 0.50).
# LEGION_WEB_VOICE / LEGION_WEB_VOICE_RECRUITER = live|cascade: the web assistant's voice engine for
#   members and for demo visits (ADR 0102; unset is the code default, cascade). The rollback to Live
#   is one of these in `.env` and a deploy.
# The cascade's production knobs (blind review 2026-11-17), each optional; unset is the code
#   default: LEGION_WEB_TEXT_MODEL (the text model), LEGION_WEB_TTS_VOICE and
#   LEGION_WEB_TTS_VOICE_RECRUITER (en-gb-advisor-3; Puck), LEGION_DEMO_TURN_SLOTS (demo turns
#   across the engine; half one instance's threads), LEGION_DEMO_COST_PER_SPEECH_TURN_USD and
#   LEGION_DEMO_COST_PER_TEXT_CALL_USD (the demo budget's per-turn reserve),
#   LEGION_ASSISTANT_TURN_RATE and LEGION_ASSISTANT_TURN_IP_RATE (turn rates), and
#   LEGION_WEB_EARLY_TRANSCRIPTS=on (opens POST /api/assistant/transcribe; off by default, ADR 0103),
#   LEGION_DEMO_REFS (the funnel's known ref tags, comma separated) and
#   LEGION_DEMO_COST_PER_SPEECH_REQUEST_USD (one speech request's reserve).
# Supabase egress cut 4 (2026-11-23): LEGION_DEMO_MEDIA_BUCKET names the private bucket the
#   recruiter page's media files live in (`demo.media_store`). Unset, their bytes come out of
#   Postgres as before. Not listed here, a line in `.env` never reached Cloud Run.
OPTIONAL_PLAIN_ENV_VARS = (
    "LEGION_MCP", "LEGION_MCP_RATE",
    "LEGION_GITHUB_REPOS",
    "LEGION_EGRESS_METER", "LEGION_EGRESS_CAP_GB", "LEGION_EGRESS_CYCLE_DAY",
    "LEGION_SKIP_MIGRATE", "LEGION_CONN_MAX_AGE", "GOOGLE_CLOUD_PROJECT", "LEGION_CSP",
    "LEGION_SCHEDULER_SA", "LEGION_TICK_AUDIENCE", "LEGION_MODELS",
    "LEGION_MEMBER_DAILY_CAP", "LEGION_MEMBER_MINT_COST_USD",
    "LEGION_WEB_VOICE", "LEGION_WEB_VOICE_RECRUITER",
    "LEGION_WEB_TEXT_MODEL", "LEGION_WEB_TTS_VOICE", "LEGION_WEB_TTS_VOICE_RECRUITER",
    "LEGION_DEMO_TURN_SLOTS", "LEGION_DEMO_COST_PER_SPEECH_TURN_USD",
    "LEGION_DEMO_COST_PER_TEXT_CALL_USD", "LEGION_ASSISTANT_TURN_RATE",
    "LEGION_ASSISTANT_TURN_IP_RATE", "LEGION_WEB_EARLY_TRANSCRIPTS", "LEGION_DEMO_REFS",
    "LEGION_DEMO_COST_PER_SPEECH_REQUEST_USD",
    "LEGION_DEMO_MEDIA_BUCKET",
    # Engine brain (sprint 3b T0): the engine answers turns for a member who chose it. A ship
    # carries it as `on` from `deploy/ship_checks.py` SWITCHED_ON, never the CLOUDRUN_ENV secret.
    "LEGION_AGENTS_TURN",
    # Mail on the engine (sprint 3b T4, ADR 0099): `on` opens the mail routes, the mail specialist
    # and the phone's mail field. A cloud ship carries `on` from `deploy/ship_checks.py`
    # SWITCHED_ON since milestone M2 (this comment used to say it was dark in `flags.yaml` until the
    # Google client existed, README "Mail"); no GMAIL secret is mounted here, the engine reads
    # Secret Manager at use.
    "LEGION_MAIL",
    # The agents voice door's Gemini context cache (`server/agents/legion/flags.py`): `on` wraps the
    # door's model in `CachingModel`. A cloud ship carries `on` from `deploy/ship_checks.py`
    # SWITCHED_ON.
    "LEGION_AGENTS_PROMPT_CACHE",
    # Streamed speech-to-text on the agents door (`server/agents/legion/flags.py`): `probe` answers
    # only the diagnostic, `on` takes spoken turns. A cloud ship carries its value from
    # `deploy/ship_checks.py` SWITCHED_ON.
    "LEGION_AGENTS_STREAM_STT",
    # ADR 0106: the monthly backup's off-cloud copy to S3 (`server/ingest/offsite.py`). Off unless
    # all four are set; none is a secret (a bucket, a region, a role ARN and an age PUBLIC key).
    # Only `backup_nightly` reads them; the service carries them unread.
    "LEGION_BACKUP_S3_BUCKET", "LEGION_BACKUP_S3_REGION", "LEGION_BACKUP_S3_ROLE_ARN",
    "LEGION_BACKUP_AGE_RECIPIENT",
)

# Optional secrets: mounted only when the switch named beside them is set in `.env`, because
# `--set-secrets` fails the whole deploy on a secret that does not exist. LEGION_GITHUB_TOKEN
# rides with LEGION_GITHUB_REPOS (README.md, "GitHub status"); a demo-only engine sets neither.
# The VAPID, FIRMS and DriveTexas keys left with push and conditions (demo-only prune).
OPTIONAL_SECRET_ENV_VARS = {
    "LEGION_GITHUB_TOKEN": "LEGION_GITHUB_REPOS",
}


# Plain vars with a default: passed always, the `.env` value winning when set. PLAID_ENV left with
# the Plaid secrets (demo-only prune, 2026-12-16).
# Engine runtime upgrade (item 3): gunicorn's gthread shape, read by `server/entrypoint.sh`.
# Always passed so `deploy.py`'s Cloud Run `--concurrency` (workers x threads) and the database
# connection budget it checks are computed from the same two numbers the container runs with.
DEFAULTED_PLAIN_ENV_VARS = {
    "LEGION_GUNICORN_WORKERS": "2",
    "LEGION_GUNICORN_THREADS": "2",
}


# Plain vars set on the legion-worker JOB only, never on the service, each only when set.
# LEGION_BOOTSTRAP_HOUSEHOLD_ID: the household every pre-tenancy row carries (household/tenancy.py),
#   which the nightly backup resolves by; it must match the live database (deploy/vm/PROVISION.md).
#   Live on the job alone, so on the service the default-household lookup (ADR 0045, ADR 0069) stays
#   "the only real household". Giving it to the service is a tenancy change with its own ruling,
#   never a deploy side effect. Until 2026-12-01 it was in no list here, so every deploy_job.py run
#   replaced the job's env without it and ships restored it by hand.
# A cloud ship (deploy/ship_engine_deploy.sh) carries each forward from the LIVE job when the
# CLOUDRUN_ENV secret leaves it unset or blank (`carried_forward`): a value that must never change
# and that nobody should retype into a secret. A value already in CLOUDRUN_ENV wins. A name here can
# never be unset by removing it from the secret, so keep this list to such values.
JOB_ONLY_PLAIN_ENV_VARS = ("LEGION_BOOTSTRAP_HOUSEHOLD_ID",)


def carried_forward(cloud_env: dict[str, str], live_job: dict) -> dict[str, str]:
    """Each JOB_ONLY_PLAIN_ENV_VARS name `cloud_env` leaves unset or blank, with the live job's
    plain value (`gcloud run jobs describe --format=json` shape). A name the job does not carry, or
    carries only as a secret reference, is left out."""
    envs = live_job["spec"]["template"]["spec"]["template"]["spec"]["containers"][0].get("env", [])
    live = {e["name"]: e["value"] for e in envs if e.get("value") and "valueFrom" not in e}
    return {
        name: live[name]
        for name in JOB_ONLY_PLAIN_ENV_VARS
        if not cloud_env.get(name) and live.get(name)
    }


def conflicting_job_only(cloud_env: dict[str, str], live_job: dict) -> list[str]:
    """JOB_ONLY_PLAIN_ENV_VARS names set in BOTH `cloud_env` and the live job's plain env with
    different values: a deploy would replace the live one silently (the guards compare names only).
    Returns names, never values."""
    envs = live_job["spec"]["template"]["spec"]["template"]["spec"]["containers"][0].get("env", [])
    live = {e["name"]: e["value"] for e in envs if e.get("value") and "valueFrom" not in e}
    return [
        n for n in JOB_ONLY_PLAIN_ENV_VARS
        if cloud_env.get(n) and live.get(n) and cloud_env[n] != live[n]
    ]


def secret_ref_of(container_env: list[dict], name: str) -> str:
    """How `name` is set in one container's env (`containers[0].env` of `gcloud run revisions|jobs
    describe --format=json`): the Secret Manager secret it references, `plain` when it carries a
    value or anything but a secret reference, empty when absent. Never the value itself: a ship
    prints this, and its log is public."""
    for e in container_env:
        if e.get("name") != name:
            continue
        ref = (e.get("valueFrom") or {}).get("secretKeyRef") or {}
        if "value" in e or not ref.get("name"):
            return "plain"
        return ref["name"]
    return ""


def unconfirmed_migrations(pinned: str, showmigrations_log: str) -> list[str]:
    """Names of the pinned server migration files (lines of '<path> <blob>') with no `[X] name`
    line in the showmigrations log. Empty when the log is empty: nothing is confirmed then."""
    names = [
        Path(line.split()[0]).stem
        for line in pinned.splitlines()
        if line.startswith("server/") and line.split()
    ]
    return [
        n for n in names
        if not re.search(rf"^\s*\[X\] +{re.escape(n)}\s*$", showmigrations_log, re.M)
    ]


def plain_env_from(cloud_env: dict[str, str]) -> dict[str, str]:
    """Every required plain var (blank if missing), each defaulted one (its default
    if missing), plus each optional one that is set."""
    env = {name: cloud_env.get(name, "") for name in PLAIN_ENV_VARS}
    env.update(
        {name: cloud_env.get(name) or default for name, default in DEFAULTED_PLAIN_ENV_VARS.items()}
    )
    env.update({name: cloud_env[name] for name in OPTIONAL_PLAIN_ENV_VARS if cloud_env.get(name)})
    return env


def job_plain_env_from(cloud_env: dict[str, str]) -> dict[str, str]:
    """The job's plain env: the service's (`plain_env_from`) plus each job-only var that is set."""
    env = plain_env_from(cloud_env)
    env.update({name: cloud_env[name] for name in JOB_ONLY_PLAIN_ENV_VARS if cloud_env.get(name)})
    return env


def die(message: str) -> None:
    print(f"\n{message}", file=sys.stderr)
    raise SystemExit(1)


def require_project(explicit: str | None) -> str:
    """CLAUDE.md section 7: every script here refuses to run, in words,
    without a project to act on - there is no Kevin-hosted default project
    a script could quietly fall back to."""
    project = explicit or os.environ.get("GOOGLE_CLOUD_PROJECT", "").strip()
    if not project:
        die(
            "GOOGLE_CLOUD_PROJECT is not set (and --project was not given). "
            "Refusing to run: this script would otherwise have no project to "
            "act against, and there is no Kevin-hosted default to fall back "
            "to (CLAUDE.md section 7). Run:\n"
            "    export GOOGLE_CLOUD_PROJECT=your-project-id\n"
            "or pass --project your-project-id."
        )
    return project


def find_gcloud() -> str:
    """A freshly installed SDK is not on PATH until a new shell starts,
    which reads as "this script is broken" rather than "open a new window"
    - same trap the reference's find_gcloud exists to catch."""
    found = shutil.which("gcloud")
    if found:
        return found
    candidates = [
        Path(os.environ.get("LOCALAPPDATA", "")) / "Google/Cloud SDK/google-cloud-sdk/bin",
        Path(os.environ.get("ProgramFiles", "")) / "Google/Cloud SDK/google-cloud-sdk/bin",
        Path(os.environ.get("ProgramFiles(x86)", "")) / "Google/Cloud SDK/google-cloud-sdk/bin",
    ]
    for directory in candidates:
        for name in ("gcloud.cmd", "gcloud"):
            if (directory / name).exists():
                return str(directory / name)
    die("gcloud not found. Install it: https://cloud.google.com/sdk/docs/install")
    raise AssertionError("unreachable")  # die() never returns; satisfies type checkers


def as_command(command: list[str]):
    """Make an argument list safe to hand to Windows' cmd.exe.

    Verbatim reasoning from the reference: gcloud ships as a .cmd shim,
    which must go through cmd.exe, and cmd.exe strips a leading/trailing
    quote pair the moment any argument also needs quoting (a YAML file path
    with spaces, say). Wrapping the whole line in one more pair of quotes
    is the documented way round it: cmd strips that outer pair and leaves
    the real ones alone.
    """
    if os.name == "nt" and str(command[0]).lower().endswith(".cmd"):
        return 'cmd /c "' + subprocess.list2cmdline(command) + '"'
    return command


def render(command: list[str]) -> str:
    """How a command would read if typed at a shell, for --dry-run output
    and for logging what a real run is about to do."""
    return " ".join(
        f'"{part}"' if " " in part or "," in part else part for part in command
    )


def run(command: list[str], dry_run: bool, label: str = "") -> int:
    """Print, then either run for real or stop short, depending on
    --dry-run. Every script in this folder routes its gcloud calls through
    this so dry-run output and real behaviour can never drift apart into
    two code paths that quietly disagree."""
    prefix = f"[{label}] " if label else ""
    print(f"{prefix}$ {render(command)}")
    if dry_run:
        return 0
    return subprocess.run(as_command(command), cwd=HERE, check=False).returncode


def capture(command: list[str]) -> subprocess.CompletedProcess:
    """Run a command for its stdout, never in --dry-run mode - callers that
    need a real answer (does this resource exist yet?) skip straight past
    the dry-run branch, since a --dry-run invocation is never expected to
    reach Google at all."""
    return subprocess.run(
        as_command(command), cwd=HERE, capture_output=True, text=True, check=False
    )


def read_cloud_env() -> dict[str, str]:
    """`deploy/cloudrun/.env`: non-secret Cloud Run configuration only.
    Missing entirely is fine - every field has a sane default computed by
    the caller - but a value that IS present always wins over the default,
    same rule as `deploy/.env` for compose."""
    values: dict[str, str] = {}
    path = HERE / ".env"
    if not path.exists():
        return values
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        name, _, value = line.partition("=")
        values[name.strip()] = value.strip().strip("'\"")
    return values


def write_env_vars_file(plain_env: dict[str, str], prefix: str) -> Path:
    """A temp YAML file for `gcloud run deploy --env-vars-file` /
    `gcloud run jobs deploy --env-vars-file`. Values may contain commas
    (ALLOWED_HOSTS is itself a comma-separated list) which the inline
    `--set-env-vars KEY=VAL,KEY=VAL` syntax cannot represent without a
    custom delimiter that Windows' cmd.exe then eats - the same trap the
    reference's deploy.py sidesteps for its API key. Secrets never pass
    through this file; they go through `--set-secrets` instead."""
    env_file = Path(tempfile.gettempdir()) / f"{prefix}-env-vars.yaml"
    env_file.write_text(
        "".join(
            f"{k}: '{v.replace(chr(39), chr(39) * 2)}'\n" for k, v in plain_env.items()
        ),
        encoding="utf-8",
    )
    return env_file


def secret_names_for(cloud_env: dict[str, str]) -> tuple[str, ...]:
    """The required secrets, plus each optional one whose switch is set in `.env`."""
    optional = tuple(
        name for name, switch in OPTIONAL_SECRET_ENV_VARS.items() if cloud_env.get(switch)
    )
    return SECRET_ENV_VARS + optional


def secrets_flag_value(secret_names: tuple[str, ...] = SECRET_ENV_VARS) -> str:
    """`--set-secrets` value: ENV_NAME=SECRET_NAME:VERSION,... - env var
    name and Secret Manager secret name are the same string on purpose, so
    there is exactly one name to keep straight per secret, not two."""
    return ",".join(f"{name}={name}:latest" for name in secret_names)
