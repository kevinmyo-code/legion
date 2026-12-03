"""LEGION's Django settings.

CLAUDE.md section 7: no Kevin-hosted anything. Every secret and every host
name comes from the environment, with no default for a secret, so a stranger
who clones this and forgets to set one gets a loud failure naming the exact
variable rather than a server that quietly runs on Kevin's values (there are
none) or on `DEBUG=True` (there isn't a default for that either, on purpose:
a household that forgets to set it should get the strict behaviour).

`.env.example` in `deploy/` lists every variable this file reads. `.env` is
gitignored; `python-dotenv` loads it in dev, and compose's `env_file:` does
the same job in the container - either way this module only ever reads
`os.environ`, never a file directly, so both paths are one code path.
"""
from __future__ import annotations

import os
from pathlib import Path

from dotenv import load_dotenv

BASE_DIR = Path(__file__).resolve().parent.parent

# Loads `deploy/.env` for local `manage.py` runs. In compose, `env_file:`
# has already populated `os.environ` before this module ever imports, and
# `load_dotenv` never overwrites a variable that is already set, so the two
# paths cannot disagree about which value wins.
load_dotenv(BASE_DIR.parent / "deploy" / ".env")


def required_env(name: str) -> str:
    """Read a secret from the environment or fail loudly naming it.

    A missing secret must never fall back to a hardcoded value - that is
    exactly the Kevin-hosted-default shape section 7 forbids, and it is how
    a cloned server would end up quietly configured with someone else's
    assumptions instead of refusing to start.
    """
    value = os.environ.get(name)
    if not value:
        raise RuntimeError(
            f"Required environment variable {name!r} is not set. "
            f"See deploy/.env.example and copy it to deploy/.env."
        )
    return value


SECRET_KEY = required_env("SECRET_KEY")

# DEBUG has no default either: an unset value means "I have not decided",
# and a household running this without deciding should see a crash, not a
# guess. Compose and .env.example both set it explicitly.
DEBUG = required_env("DJANGO_DEBUG").strip().lower() in {"1", "true", "yes", "on"}

ALLOWED_HOSTS = [
    host.strip()
    for host in required_env("ALLOWED_HOSTS").split(",")
    if host.strip()
]

# Ticket 07 amendment: compute is Cloud Run, reached at its own
# *.run.app URL and, once DNS is pointed there, a Cloudflare-fronted
# household domain. Both are comma-separated in the same variable as any
# other host - ALLOWED_HOSTS has no notion of "this one is temporary" and
# doesn't need one. No default: an empty ALLOWED_HOSTS from a household
# that has not set this yet means Django refuses every request with
# DisallowedHost, which is the correct failure - a silent default host
# would be the same Kevin-hosted-assumption section 7 forbids.

# Comma-separated origins CSRF trusts a POST's Origin/Referer header
# against - Django's own default (deriving it from ALLOWED_HOSTS) does not
# add the scheme, and a Cloud Run URL or a Cloudflare-fronted domain is
# always HTTPS, so this is stated explicitly rather than guessed. Optional,
# not `required_env`: local dev's compose profile talks to `web` over
# plain HTTP on localhost and never hits a CSRF-protected form (the phone
# and web app authenticate with a device token header, not a session
# cookie), so there is nothing to trust yet and no household is forced to
# decide a value it does not have.
CSRF_TRUSTED_ORIGINS = [
    origin.strip()
    for origin in os.environ.get("CSRF_TRUSTED_ORIGINS", "").split(",")
    if origin.strip()
]

# Cloud Run terminates TLS at its own front end and forwards the original
# scheme in this header before the request reaches the container, which
# otherwise looks like plain HTTP to Django - request.is_secure() and the
# CSRF and session "secure cookie" checks would all misfire behind the
# proxy without this. Safe to trust unconditionally here because Cloud
# Run's proxy is the only thing that can ever reach this container
# directly; there is no second hop it could be spoofed at.
SECURE_PROXY_SSL_HEADER = ("HTTP_X_FORWARDED_PROTO", "https")

# Web hardening (architecture review 2026-11-10, item 5). Cookies only over HTTPS and HSTS,
# both only with DEBUG off: compose's local dev loop is plain HTTP on localhost, where a
# Secure cookie is never sent back and login would silently fail. HSTS starts at one hour
# (no includeSubDomains, no preload), so a mistake costs an hour, not a year; raise it once
# a week of it has run clean. nosniff and DENY hold everywhere. A response that sets its
# own X-Frame-Options (the /try report asset, SAMEORIGIN) keeps it: Django's
# XFrameOptionsMiddleware never overrides one.
SESSION_COOKIE_SECURE = not DEBUG
CSRF_COOKIE_SECURE = not DEBUG
SECURE_HSTS_SECONDS = 0 if DEBUG else 3600
SECURE_CONTENT_TYPE_NOSNIFF = True
X_FRAME_OPTIONS = "DENY"

INSTALLED_APPS = [
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
    "rest_framework",
    "drf_spectacular",
    # No models - houses the `django`-schema-creation migration that has to
    # run before any other app's first migration. See `core/apps.py`.
    "core",
    "household",
    "api",
    # Ticket 04 (django-engine map): the first tables Django owns end to
    # end, no legacy Supabase table to honour. MANAGED, unlike `legacy`
    # below - see `checklists/models.py`'s own module doc for why these
    # still land in `public` rather than the `django` schema every other
    # Django-owned table uses.
    "checklists",
    # Ticket 02 (django-engine map): the 41 `public` tables Supabase created,
    # read as `managed = False` mirrors. See `legacy/models/` and
    # `legacy/CONSTRAINTS.md`.
    "legacy",
    # Ticket 03 (django-engine map): the section 4 gate, moved out of
    # `public.commit_statement`/`public.commit_receipt` and into Python
    # (ADR 0044 decision 2). No models of its own - it writes `legacy`'s
    # four gated tables and `ingested_files`, which is why it needs no
    # migrations either.
    "ingest",
    # web-and-households ticket 04: the SPA shell, and nothing else. No models,
    # no serializers, one view that hands the browser the built `index.html`.
    # The web client is a limb like the phone is - it talks to the same API over
    # the same contract - so Django's only job for it is to serve the bundle.
    "web",
    # engine-mcp ticket 10: the `/mcp` endpoint, and `public.mcp_calls`, its
    # audit trail. Named `engine_mcp` so it cannot shadow the `mcp` SDK.
    "engine_mcp",
    # web-revamp ticket 15: Web Push subscriptions, preferences and the
    # dedupe ledger (`public.push_*`), and `manage.py push_dispatch`.
    "push",
    # ai-upgrade ticket 02: the daily brief (`public.briefs`),
    # `manage.py morning_brief` and `/api/brief/*`.
    "brief",
    # purchase-log ticket 06: the household bought log (`public.purchases`) and
    # the Groceries tick hook (ADR 0055).
    "purchases",
    # web-assistant ticket 07: the web assistant's engine half - the Gemini Live
    # token mint, the session-authenticated tool door, each member's companion
    # (`public.assistant_companions`) and the audit (`public.assistant_calls`).
    "assistant",
    # Kevin 2026-10-15: the head unit uploads its own logs (`public.device_logs`)
    # after every drive, so they can be read without ADB.
    "devicelogs",
    # retro-games ticket 05 (ADR 0060): a Tetris score race held only while it
    # lives (`public.game_matches`), and the invite's Web Push.
    "games",
    # books ticket 04: `POST /api/books/convert`, PDF in, EPUB out, nothing
    # kept (ticket 03 ruling 1). No models, so no migrations and no tenancy.
    "books",
    # recruiter-demo ticket 02 (ADR 0068): the shared invite code, hashed, and
    # one `DemoVisit` per recruiter who enters it (`/api/demo/enter`).
    "demo",
    # procedures ticket 11 (ADR 0070): versioned procedure definitions
    # (`public.procedures`, `public.procedure_versions`) and the built-in loader.
    "procedures",
    # claude-session ticket 03 (ADR 0067): Alfred's tasks for Claude Code on
    # Kevin's laptops, the machines' heartbeats and their interactive sessions.
    "claude_session",
    # alfred-ota ticket 04: published APKs (`releases.AppRelease`, engine-wide, not tenanted)
    # and the signed links a phone downloads them through.
    "releases",
    # household-finance map (ADR 0073): the household's accounts across two
    # countries, dated balances, the day's FX rate, the income plan and the
    # limits Kevin set (`public.finance_*`, `django.fx_rates`).
    "finance",
    # arch-diagrams ticket 01 (Kevin, 2026-11-05): `show_diagram`'s catalogue and the private
    # projects' pre-rendered diagrams (`diagrams.RecruiterDiagram`), never in the repo.
    "diagrams",
    # Garage assistant (option B, 2026-11-20): `show_part`'s checked fastener specs
    # (`public.garage_fastener_specs`), loaded from the owner's private sheet, never in the repo.
    "garage",
    # memory-and-vault map (ADR 0075): memory v2, one store on the engine for every member's
    # memories (`public.member_memories`), and the consolidation job's ledger.
    "member_memory",
    # memory-and-vault map (ADR 0076): the ID vault, sealed under LEGION_VAULT_KEY, opened only
    # on a member's phone behind the fingerprint (`public.vault_items`, `public.vault_reveals`).
    "id_vault",
    # fat-loss map (tickets 03 to 07): the body profile (private to its member), the waist log,
    # saved meals and the two-weekly energy proposals (`public.body_profiles`, `waist_logs`,
    # `saved_meals`, `energy_proposals`), and the pure estimate/trend math beside them.
    "body_coach",
    # watches map (ADR 0083): standing watches and the engine signals, private to the member who
    # set each (`public.watches`, `public.watch_firings`).
    "watches",
    # open-loops map (ADR 0085): proposed to-dos from the member's own words, private to him
    # (`public.open_loops`, `open_loop_runs`, `open_loop_settings`).
    "open_loops",
    # Kevin, 2026-11-12 ("Canvas grades + what-I-need"): each course's totals as Canvas stated
    # them, private to the member whose Canvas login was read (`public.canvas_course_grades`),
    # and the what-I-need calculator over them.
    "grades",
    # alfred-greets ticket 01 (ADR 0091): the facts a greeting may mention, and the topics
    # already raised, answered or silenced, private to the member (`public.greeting_topics`).
    "greeting",
    # Architecture review 2026-11-10, item 15: the engine's model-call helper (retry and
    # backoff), the model config route, and `llm_usage`, per-member token accounting.
    "llm",
    # engine-brain ticket 02 (ADR 0100): the agent runtime (`agents/runtime`, `agents/graph`, no
    # LEGION imports), LEGION's specs, guards and tool gateway (`agents/legion`), the turn traces
    # (`public.agents_*`, private to their member) and the eval runner. The turn endpoint refuses
    # unless LEGION_AGENTS_TURN=on; the ship sets it on from 3b T0 (`deploy/ship_checks.py`
    # SWITCHED_ON).
    "agents",
    # engine-brain ticket 03 (ADR 0095): engine homes for what lived only on the phone - goals'
    # REST door, advisor advice and proactive raises (private to their member) and voice-logged
    # pending transactions (`public.advisor_advice`, `pending_transactions`, `proactive_raises`).
    "homes",
    # T3b: a head unit's own engine sign-in, minted by the member's phone while it pairs
    # (`public.headunit_credentials`, private to that member, hashes only). Live on every engine
    # since 2026-11-24; a unit's token is fenced by `headunit_signin.scope`, not by a switch.
    "headunit_signin",
    # The factory board's off-laptop copy (`public.board_snapshots`, one row per member, private).
    # DARK: every route refuses unless LEGION_BOARD=on (`board/views.py`).
    "board",
]

# alfred-ota ticket 04: the private bucket the APKs live in (`deploy/release/setup_bucket.sh`).
# Optional: unset, `GET /api/releases/<id>/download` refuses in words and nothing loads Cloud
# Storage. A bucket name, not a secret; the bucket is private and each link is signed.
LEGION_APK_BUCKET = os.environ.get("LEGION_APK_BUCKET", "").strip()

# open-loops (ADR 0085): the nightly review also proposes to-dos from what the member said he
# would do. `off` (the default): no words are offered and no proposal is written. `on`: offered
# and written (still nothing without the review itself on); each is a question until his yes.
LEGION_OPEN_LOOPS = os.environ.get("LEGION_OPEN_LOOPS", "").strip().lower() or "off"
# Proposals a night (default 5) and days an unanswered one waits (default 14); read in
# `open_loops.service`, which falls back to the defaults on a bad value.
LEGION_OPEN_LOOPS_CAP = os.environ.get("LEGION_OPEN_LOOPS_CAP", "").strip() or 5
LEGION_OPEN_LOOPS_EXPIRE_DAYS = os.environ.get("LEGION_OPEN_LOOPS_EXPIRE_DAYS", "").strip() or 14

# memory-review (Kevin, 2026-11-09): the daily memory review on the Claude worker. `off` (the
# default): no review task is minted and the review endpoints refuse in words. `shadow`: tasks are
# minted on the member's idle Alienware, exact duplicates merge by code, and everything Claude
# judges waits on the Memory screen. `on` ("Everything auto", Kevin 2026-11-09): every change that
# passes the code checks applies on the night, up to LEGION_MEMORY_REVIEW_CAP; each one is undone
# from the Retired screen (`member_memory.review.effective_mode`).
LEGION_MEMORY_REVIEW = os.environ.get("LEGION_MEMORY_REVIEW", "").strip().lower() or "off"
# The most changes one night's review applies; the rest wait for the next night. Default 25.
try:
    LEGION_MEMORY_REVIEW_CAP = max(0, int(os.environ.get("LEGION_MEMORY_REVIEW_CAP", "") or 25))
except ValueError:
    LEGION_MEMORY_REVIEW_CAP = 25

# Worker workflows (ADR 0067 amended 2026-11-10): scheduled runs of a laptop's workflows, minted
# at claim when due (catch-up, not a clock). `off` stops every schedule; a run Kevin asks for still
# runs. LEGION_WORKFLOW_SCHEDULES_OFF is a comma list of workflow names whose schedule is off.
# On by default: a schedule exists only once Kevin installed a workflow.json that declares one.
LEGION_WORKFLOW_SCHEDULES = os.environ.get("LEGION_WORKFLOW_SCHEDULES", "").strip().lower() or "on"
LEGION_WORKFLOW_SCHEDULES_OFF = os.environ.get("LEGION_WORKFLOW_SCHEDULES_OFF", "").strip()
# Unattended runs on a `listed` machine (the work laptop). Off: a schedule there is refused in
# words and the workflow runs only when Kevin asks. Kevin has not ruled; `on` is his one-line yes.
LEGION_WORKFLOW_SCHEDULES_LISTED = (
    os.environ.get("LEGION_WORKFLOW_SCHEDULES_LISTED", "").strip().lower() or "off"
)

# Files to phone (ADR 0080): the private bucket a Claude task's delivered files wait in until the
# phone has them (`deploy/claude_files/setup_bucket.sh`, `claude_session.storage`). Optional:
# unset, the bytes wait in the task file row's own column instead, deleted on the same triggers.
LEGION_CLAUDE_FILES_BUCKET = os.environ.get("LEGION_CLAUDE_FILES_BUCKET", "").strip()

# Supabase egress cut 4 (2026-11-23): the private bucket the recruiter page's media files live in
# (`demo.media_store`). Optional: unset, their bytes are read out of Postgres as before, which
# cost about 2 GB of database egress a month. A bucket name, not a secret; the engine reads the
# object with its own credentials and streams it to the visit, so no link exists without a session.
LEGION_DEMO_MEDIA_BUCKET = os.environ.get("LEGION_DEMO_MEDIA_BUCKET", "").strip()

# recruiter-demo tickets 02 and 03: the name of the FAKE household recruiter
# visitors join. `manage.py seed_demo_household` creates it, and
# `household.demo.find_demo_household()` is the one lookup both the seed and
# `/api/demo/enter` use. Optional on purpose: an engine with no demo must still
# boot, and `/enter` refuses in words until it exists. Nothing else on the
# engine treats a household specially by name.
LEGION_DEMO_HOUSEHOLD_NAME = os.environ.get("LEGION_DEMO_HOUSEHOLD_NAME", "").strip() or "Demo"

# recruiter-demo ticket 04: one daily Gemini budget across every recruiter
# visit (map ruling 4: $5/day), and the units it is counted in. Strings in USD,
# parsed by `demo/budget.py` through Decimal into whole cents (rounded UP).
# Members are never counted. The defaults and why are in `demo/budget.py`.
LEGION_DEMO_DAILY_BUDGET_USD = os.environ.get("LEGION_DEMO_DAILY_BUDGET_USD", "").strip() or "5"
LEGION_DEMO_TEXT_RESERVE_USD = os.environ.get("LEGION_DEMO_TEXT_RESERVE_USD", "").strip() or "0"
LEGION_DEMO_COST_PER_VOICE_MINUTE_USD = (
    os.environ.get("LEGION_DEMO_COST_PER_VOICE_MINUTE_USD", "").strip() or "0.10"
)
LEGION_DEMO_COST_PER_TEXT_CALL_USD = (
    os.environ.get("LEGION_DEMO_COST_PER_TEXT_CALL_USD", "").strip() or "0.01"
)
# Kevin, 2026-11-02: a recruiter conversation lasts at most this many minutes.
# The recruiter token's lifetime and what each mint reserves (`demo/budget.py`).
# One recruiter `web_search` (Gemini flash-class call with Google Search
# grounding), reserved before the call. `demo/budget.py` says why 0.02.
# ADR 0102: a web cascade turn's speech-to-text plus its text-to-speech, reserved per spoken turn
# (`demo.budget.reserve_cascade_turn`). An estimate: about 15 s of audio in and a few sentences out
# at flash-lite audio and flash TTS list prices is well under a cent; one cent rounds it up.
# One text-to-speech request of a cascade turn, retries included (round 2 turn review 8).
LEGION_DEMO_COST_PER_SPEECH_REQUEST_USD = (
    os.environ.get("LEGION_DEMO_COST_PER_SPEECH_REQUEST_USD", "").strip() or "0.002"
)
LEGION_DEMO_COST_PER_SPEECH_TURN_USD = (
    os.environ.get("LEGION_DEMO_COST_PER_SPEECH_TURN_USD", "").strip() or "0.01"
)
LEGION_DEMO_COST_PER_SEARCH_USD = (
    os.environ.get("LEGION_DEMO_COST_PER_SEARCH_USD", "").strip() or "0.02"
)
LEGION_DEMO_MAX_SESSION_MINUTES = (
    os.environ.get("LEGION_DEMO_MAX_SESSION_MINUTES", "").strip() or "5"
)
# demo-enter-slow (2026-11-22): how many visit households `demo.spares` keeps seeded ahead of
# time, so `/api/demo/enter` claims one instead of seeding inline (about 16 s on Cloud Run).
# Default 2. 0 turns the pool off: every visit seeds inline, as before, and the hourly prune
# deletes any spare left over. Parsed in `demo.spares.pool_size`, which falls back to 2.
# SHIP NOTE, before any rollback to a revision without `demo.spares`: set this to 0 on the job
# and run this revision's `manage.py prune_demo_visitors` once, so it deletes every spare, then
# roll back. Older code neither cleans spares up nor skips them in `morning_brief`, so each one
# would cost a paid News call every hour after 05:00 local, for good.
LEGION_DEMO_SPARE_POOL = os.environ.get("LEGION_DEMO_SPARE_POOL", "").strip() or "2"

MIDDLEWARE = [
    # Engine logging upgrade (architecture review 2026-11-10, item 4): first, so every log
    # line of the request, including a 5xx from any middleware below, carries its id and trace.
    "legion.log.RequestIdMiddleware",
    # Web hardening (item 5): outside everything that builds a response, so WhiteNoise's and
    # the SPA shell's responses get the policy too. `legion/csp.py` says why each source is there.
    "legion.csp.ContentSecurityPolicyMiddleware",
    "django.middleware.security.SecurityMiddleware",
    # Immediately after SecurityMiddleware, which is where WhiteNoise's own
    # documentation puts it and the position matters in both directions: after,
    # so SecurityMiddleware's HTTPS redirect still applies to a static file;
    # before everything else, so a hit on `/static/...` is answered and returned
    # without paying for sessions, auth or CSRF on a file that has no user.
    "whitenoise.middleware.WhiteNoiseMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
    # #505: labels each request by route for the egress meter, flushes after the response.
    "ingest.egress.EgressMiddleware",
]

ROOT_URLCONF = "legion.urls"

TEMPLATES = [
    {
        "BACKEND": "django.template.backends.django.DjangoTemplates",
        "DIRS": [],
        "APP_DIRS": True,
        "OPTIONS": {
            "context_processors": [
                "django.template.context_processors.debug",
                "django.template.context_processors.request",
                "django.contrib.auth.context_processors.auth",
                "django.contrib.messages.context_processors.messages",
            ],
        },
    },
]

WSGI_APPLICATION = "legion.wsgi.application"
ASGI_APPLICATION = "legion.asgi.application"

# `DATABASE_URL` is parsed by hand rather than pulled in via `dj-database-url`
# - ticket 01 pins Django, DRF, psycopg, gunicorn, drf-spectacular,
#   pytest-django and ruff, and nothing else. Format:
#   postgres://user:password@host:port/dbname
DATABASE_URL = required_env("DATABASE_URL")


def _parse_database_url(url: str) -> dict:
    from urllib.parse import unquote, urlparse

    parsed = urlparse(url)
    if parsed.scheme not in {"postgres", "postgresql"}:
        raise RuntimeError(
            f"DATABASE_URL must be a postgres:// URL, got scheme {parsed.scheme!r}. "
            f"Section 4/5 rules assume Postgres; there is no SQLite fallback."
        )
    # `urlparse().username`/`.password` return the RAW substring between `:`
    # and `@`, NOT percent-decoded - confirmed the hard way (ticket 02,
    # django-engine map): a Supabase-generated password containing `@`,
    # written into the URL as `%40` per RFC 3986, was handed to psycopg
    # completely undecoded, so the literal string sent as the password
    # still contained `%40` instead of `@`. Every attempt authenticated as
    # the wrong password and Supabase's own pooler tripped its circuit
    # breaker after enough of them. `unquote()` on both fields is the fix;
    # a plain alphanumeric password happens to be its own unquoted form, so
    # this was invisible until a real credential with a reserved character
    # in it was used against this function for the first time.
    return {
        "ENGINE": "django.db.backends.postgresql",
        "NAME": (parsed.path or "").lstrip("/"),
        "USER": unquote(parsed.username or ""),
        "PASSWORD": unquote(parsed.password or ""),
        "HOST": parsed.hostname or "",
        "PORT": str(parsed.port or 5432),
        # Engine runtime upgrade (architecture review 2026-11-10, item 3): libpq
        # parameters in the URL's query string were dropped here, so a URL saying
        # `?sslmode=require` connected with libpq's `prefer`. Only the TLS keys are
        # honoured; `options` is refused because the search_path below owns it.
        "OPTIONS": _libpq_options(parsed.query),
    }


# The libpq connection parameters a DATABASE_URL query string may carry through to
# psycopg. `ingest/backup.py` already reads `sslmode` from the same URL for pg_dump.
_LIBPQ_URL_KEYS = frozenset(
    {"sslmode", "sslrootcert", "sslcert", "sslkey", "connect_timeout", "target_session_attrs"}
)


def _libpq_options(query: str) -> dict:
    from urllib.parse import parse_qs

    params = parse_qs(query, keep_blank_values=False)
    if "options" in params:
        raise RuntimeError(
            "DATABASE_URL carries an `options=` parameter. LEGION sets the server options "
            "itself (search_path=django,public); remove it from the URL."
        )
    return {key: values[-1] for key, values in params.items() if key in _LIBPQ_URL_KEYS}


DATABASES = {"default": _parse_database_url(DATABASE_URL)}

# Django's own bookkeeping (`django_migrations`, `auth_permission`,
# `django_content_type`, `django_session`, `django_admin_log`, and every
# `household_*` table) lives in a schema named `django`, never in `public` -
# execution-plan.md Phase 0/1: "public stays owned by supabase/migrations/
# until ticket 02 hands ownership over table by table." Postgres does NOT
# create a schema named in `search_path` for you - confirmed empirically
# against the live database (an unqualified `CREATE TABLE` under a
# `search_path` naming a schema that does not yet exist silently falls
# through to the next schema in the list, `public`, with no error at all).
# `core/migrations/0001_create_django_schema.py` is what actually
# creates `django` before anything else runs, in every environment
# (compose's local Postgres, a fresh pytest test database, and the live
# server) - this `OPTIONS` entry only says where to look and create once it
# exists. Unqualified references to any of the 41 legacy tables still
# resolve correctly: `public` is second in the path, and none of Django's
# own table names collide with one of the 41.
DATABASES["default"]["OPTIONS"] = {
    **DATABASES["default"]["OPTIONS"],
    "options": "-c search_path=django,public",
}

# Engine runtime upgrade (item 3): keep a connection per gunicorn thread for up to
# LEGION_CONN_MAX_AGE seconds (default 60) instead of a new TLS handshake to the
# Supabase pooler on every request, and check it before reuse so a connection the
# pooler dropped is replaced rather than failing the request. 0 restores the old
# per-request connections. Connection budget: every gunicorn thread may hold one
# connection, so workers x threads x Cloud Run max-instances must stay under the
# pooler's session-mode pool size; `deploy/cloudrun/deploy.py` checks that product
# before it deploys (`LEGION_DB_CONN_BUDGET`). A session advisory lock a job forgot
# to release (`ingest/jobs.py` always releases in `finally`) now outlives the request
# by up to this long, never longer.
CONN_MAX_AGE = int(os.environ.get("LEGION_CONN_MAX_AGE", "").strip() or "60")
DATABASES["default"]["CONN_MAX_AGE"] = CONN_MAX_AGE
DATABASES["default"]["CONN_HEALTH_CHECKS"] = CONN_MAX_AGE > 0

# A second, read-only alias for ticket 02's per-table round-trip tests and
# for `inspectdb` itself - `LEGION_PG_URL` is the `legion_reader` role
# (SELECT + bypassrls, no DDL, no createdb), set only in an agent's
# `.claude/mcp.env`, never in `deploy/.env`. Optional, unlike every other
# database setting above: a household running this server by hand has no
# reason to ever have this variable set, and must not be forced to decide a
# value for a role it will never use. `legion_reader`'s own `search_path`
# is left at its default (effectively `public`, since it owns no schema of
# its own) - it never touches `django`.
_readonly_url = os.environ.get("LEGION_PG_URL")
if _readonly_url:
    DATABASES["readonly"] = _parse_database_url(_readonly_url)

# `managed = False` alone does NOT stop `makemigrations` from generating
# `CreateModel` operations for a model - it only stops `migrate` from
# emitting DDL for one. Confirmed the hard way: with `legacy/` a normal
# migrated app, `makemigrations --check --dry-run` proposed a 41-model
# initial migration despite every model being unmanaged. `MIGRATION_MODULES
# = None` is Django's actual mechanism for "this app has no migrations at
# all" - `legacy` therefore has no `migrations/` package (there is nothing
# for one to hold), and `makemigrations --check` now reports nothing.
MIGRATION_MODULES = {"legacy": None}

AUTH_USER_MODEL = "household.User"

AUTH_PASSWORD_VALIDATORS = [
    {"NAME": "django.contrib.auth.password_validation.UserAttributeSimilarityValidator"},
    {"NAME": "django.contrib.auth.password_validation.MinimumLengthValidator"},
    {"NAME": "django.contrib.auth.password_validation.CommonPasswordValidator"},
    {"NAME": "django.contrib.auth.password_validation.NumericPasswordValidator"},
]

LANGUAGE_CODE = "en-us"
# UTC on the server, on purpose - CLAUDE.md's IANA-timezone rule is about
# never handing the model a place-shaped id; the server layer stores instants
# and lets the device limb apply whatever offset it has for the user.
TIME_ZONE = "UTC"
USE_I18N = True
USE_TZ = True

STATIC_URL = "static/"

# Where `collectstatic` gathers everything, and where WhiteNoise serves from in
# production. Deliberately says nothing about WHERE that runs: this comment
# first read "ephemeral on Cloud Run", and hosting was reopened the same day it
# was written (web-and-households ticket 12, the Oracle VM). Nothing here is
# user data either way - it is build output, written into the image by the
# Dockerfile (ticket 09) and identical on every instance, so a host that wipes
# it on restart and one that does not are the same to this setting.
STATIC_ROOT = BASE_DIR / "staticfiles"

# `server/static/` holds the Vite bundle under `app/`, written there by
# `npm run build` in `server/frontend` (its `build.outDir`). Listing it as a
# source directory rather than as STATIC_ROOT is what lets the dev loop work
# with no `collectstatic` at all: with DEBUG on, the staticfiles finders read it
# straight from here.
STATICFILES_DIRS = [BASE_DIR / "static"]

# CompressedManifestStaticFilesStorage does two things that matter once Cloud
# Run is in front of this: it writes each file under a content-hashed name so a
# far-future cache header is safe, and it gzips/brotlis alongside so WhiteNoise
# can serve a pre-compressed body instead of compressing per request.
#
# The whole dict is restated because naming STORAGES replaces Django's default
# wholesale - omitting "default" here would leave file uploads with no storage
# backend at all, which fails at the first upload rather than at startup.
STORAGES = {
    "default": {"BACKEND": "django.core.files.storage.FileSystemStorage"},
    "staticfiles": {"BACKEND": "whitenoise.storage.CompressedManifestStaticFilesStorage"},
}

# Serve the built bundle's own files at the SITE ROOT, not under STATIC_URL.
#
# This is not an optimisation, it is what makes the page work at all. Vite is
# configured with `base: '/'` (see `frontend/vite.config.ts`), so the shell asks
# for `/assets/index-<hash>.js`, `/sw.js`, `/manifest.webmanifest` - root paths,
# because a service worker can only control the scope it is served from and a
# worker under `/static/app/` could not control `/`. Django serves static files
# under `/static/`, so without this every one of those URLs falls through to the
# catch-all in `legion/urls.py` and comes back as the HTML shell with a 200.
# Measured before this setting existed, 2026-09-08:
# `GET /assets/index-T8X4he9y.js` answered `200 text/html, 1226 bytes`. Nothing
# errors; the browser simply gets a page where it asked for a script, and the
# app renders blank.
#
# Same two-location rule as `web.views.spa_index`, and for the same reason:
# STATIC_ROOT after `collectstatic` (which also has the pre-compressed `.gz`
# siblings), the Vite output directory before it, so `npm run build` plus
# `runserver` is a complete dev loop.
_collected_app = STATIC_ROOT / "app"
_built_app = BASE_DIR / "static" / "app"
WHITENOISE_ROOT = _collected_app if _collected_app.is_dir() else _built_app

# WhiteNoise ignores Python's `mimetypes` module and carries its own table
# (`whitenoise/media_types.py`, "so behaviour is consistent across varied
# environments"), and that table has no `.webmanifest`. It served the PWA
# manifest as `application/octet-stream` - measured on the dev server
# 2026-09-08, after a first attempt at fixing this with
# `mimetypes.add_type()` changed nothing, which is how the private table came
# to light. A manifest with the wrong content type is worse than a broken one:
# the page loads, nothing logs, and the browser silently declines to offer
# "install", which reads as the PWA not working.
WHITENOISE_MIMETYPES = {".webmanifest": "application/manifest+json"}

MEDIA_URL = "/media/"
MEDIA_ROOT = required_env("MEDIA_ROOT")
# Cloud Run's filesystem is ephemeral (wiped on every cold start and never
# shared across instances), so MEDIA_ROOT there is scratch space at best.
# Ticket 05 owns the real fix - an R2 or GCS-backed Django storage - and is
# the ticket that gets to introduce a `MEDIA_BACKEND` switch; nothing reads
# one here yet, and adding an unused setting in this ticket would be a
# stub with no caller. This comment is the pointer for whoever picks up 05.

DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"

REST_FRAMEWORK = {
    "DEFAULT_AUTHENTICATION_CLASSES": [
        "household.authentication.DeviceTokenAuthentication",
        # Second, not first: a phone request always carries `Authorization:
        # Token <key>` and DeviceTokenAuthentication resolves it without
        # touching the session store, so listing this after it means a
        # phone call never pays a session lookup. The browser carries no
        # Authorization header, so this is the one that resolves it - and
        # DRF's SessionAuthentication enforces CSRF on unsafe methods by
        # design once it does (see household/views.py:SessionLogoutView).
        "rest_framework.authentication.SessionAuthentication",
    ],
    "DEFAULT_PERMISSION_CLASSES": [
        "household.permissions.IsHouseholdMember",
    ],
    "DEFAULT_SCHEMA_CLASS": "drf_spectacular.openapi.AutoSchema",
    "DEFAULT_THROTTLE_CLASSES": [
        "rest_framework.throttling.ScopedRateThrottle",
    ],
    "DEFAULT_THROTTLE_RATES": {
        # Ticket 01: login is rate-limited 5/min per IP.
        "login": "5/min",
        # web-and-households ticket 03. Its own scope rather than sharing
        # `login`, because the two doors are abused differently: `login`
        # guards a known email against password guessing, `signup` guards
        # the invite-code space against enumeration. Sharing one budget
        # would mean a burst of signup attempts locks the household OUT of
        # logging in, which is the wrong trade. Carried by `SignupView` and
        # by `InvitePreviewView` together, deliberately: previewing a code
        # and redeeming one are the same guess from the same stranger, so
        # they must not each get five a minute.
        "signup": "5/min",
        # engine-mcp ticket 08 (Kevin, 2026-10-02): `/mcp` is throttled per
        # TOKEN (`engine_mcp.views.McpTokenThrottle`), so a looping model
        # spends its own budget and never the phone's. Read from the
        # environment so an operator can tighten it without a release. The
        # cache is Django's default per-process LocMemCache, so with gunicorn's
        # two workers the effective ceiling is up to twice this.
        "mcp": os.environ.get("LEGION_MCP_RATE", "").strip() or "60/min",
        # web-assistant ticket 07, per signed-in MEMBER (`assistant/views.py`).
        # A mint starts one conversation of up to 30 minutes on the household's
        # key, so it is the expensive door; a tool call is one engine read or
        # write. Same per-process LocMemCache caveat as `mcp` above.
        "assistant_session": (
            os.environ.get("LEGION_ASSISTANT_SESSION_RATE", "").strip() or "30/hour"
        ),
        "assistant_tool": os.environ.get("LEGION_ASSISTANT_TOOL_RATE", "").strip() or "60/min",
        # ADR 0102: web cascade turns (`POST /api/assistant/turn`), per MEMBER, and for a
        # recruiter's visit also per IP address (a visitor is a fresh user each visit). Each turn
        # is up to a few model calls plus speech on the household's key. Same per-process
        # LocMemCache caveat as `mcp` above.
        "assistant_turn": os.environ.get("LEGION_ASSISTANT_TURN_RATE", "").strip() or "20/min",
        # The turn's stop button (2026-11-17): cheap, but not a free loop.
        "assistant_turn_cancel": "60/min",
        # The same per address (round 3 N6): fresh visits from one network share it.
        "assistant_turn_cancel_ip": "120/min",
        # The demo's suggestion chips (`POST /api/demo/chips`), per visitor and per address: one
        # per answer, reads only, but never a free loop. Throttled, the page simply gets none.
        "demo_chips": "30/min",
        "demo_chips_ip": "120/min",
        # The store-rep demo's routes (`demo/shop/views.py`): state, the switch and the after-call
        # card per address; the callback form far tighter, on top of its own daily cap.
        "demo_shop_ip": "60/min",
        "demo_callback_ip": "3/hour",
        # The debug panel's poll (`demo/call_debug_views.py`): one per two seconds in a call.
        "demo_debug_ip": "90/min",
        "assistant_turn_ip": (
            os.environ.get("LEGION_ASSISTANT_TURN_IP_RATE", "").strip() or "120/hour"
        ),
        # ADR 0076: ID vault reveals per MEMBER (`id_vault.views.VaultRevealThrottle`). Same
        # per-process LocMemCache caveat as `mcp` above.
        "vault_reveal": os.environ.get("LEGION_VAULT_REVEAL_RATE", "").strip() or "10/hour",
        # engine-brain ticket 02: agent turns per MEMBER (`agents.views.AgentTurnThrottle`). Each
        # one spends the household key, so it is bounded like the assistant's mint. Same
        # per-process LocMemCache caveat as `mcp` above.
        "agents_turn": "30/min",
        # `kind=say` on the agents door: a client's own line spoken, no model (review C4).
        "agents_say": "10/min",
        # A limb's results on a paused agent turn (`agents.relay_views`): one post per relayed
        # call, a few per turn at most, plus a re-post to recover a dropped stream.
        "agents_tool_result": "60/min",
        # The browser's half of a conversation record (`POST /api/assistant/conversation`):
        # about one upload per turn and one at the end, per member.
        "assistant_conversation": (
            os.environ.get("LEGION_ASSISTANT_CONVERSATION_RATE", "").strip() or "600/hour"
        ),
        # ai-upgrade ticket 02, per signed-in MEMBER (`brief/views.py`). Each
        # refresh is one grounded Gemini call on the household's key. Same
        # per-process LocMemCache caveat as `mcp` above.
        "brief_refresh": os.environ.get("LEGION_BRIEF_REFRESH_RATE", "").strip() or "10/hour",
        # recruiter-demo ticket 02: `/api/demo/enter`, per IP (the caller has no
        # identity yet). Every recruiter shares one code, so this is what stops
        # one address guessing at it. Same per-process LocMemCache caveat.
        "demo_enter": os.environ.get("LEGION_DEMO_ENTER_RATE", "").strip() or "10/hour",
        # The demo's funnel counts (`demo.funnel`): anonymous, so per IP; a page sends a handful.
        "demo_funnel": "120/hour",
        # T3b (`headunit_signin/views.py`): a head unit's sign-in minted by the phone, per MEMBER
        # (the protocol's 5 an hour), and the phone's rotation of one unit's token, per
        # CREDENTIAL. Same per-process LocMemCache caveat as `mcp` above.
        "headunit_mint": "5/hour",
        "headunit_rotate": "6/hour",
        # A head unit's own log uploads, per CREDENTIAL (review B2): periodic every few minutes.
        "headunit_upload": "60/hour",
        # The factory board (`board/views.py`): the laptop's pushes per WRITER (debounced to about
        # three a minute on the laptop), and minting its token per MEMBER.
        "board_push": "10/min",
        "board_mint": "5/hour",
        # Backlog intake drafts per MEMBER (`board/idea_views.py`): each is one scoring model call.
        "board_idea": "20/day",
    },
}

# web-and-households ticket 03, ADR 0045 decision 3: "Open signup is an
# environment switch, off by default, for a stranger's own compose stack."
#
# OFF is the default and there is deliberately no `required_env` for it -
# unlike `DJANGO_DEBUG`, an operator who has not thought about this must get
# the CLOSED behaviour, not a crash that tempts them into setting the first
# value that makes it start. On, `POST /api/auth/signup` accepts a request
# with no `invite_code` and founds a household for it; an invite code that IS
# supplied is still honoured exactly as it would be with this off, so a
# stranger's second adult joins by code rather than founding a second
# household nobody wanted.
LEGION_OPEN_SIGNUP = os.environ.get("LEGION_OPEN_SIGNUP", "").strip().lower() in {
    "1",
    "true",
    "yes",
    "on",
}

# engine-mcp ticket 08 (Kevin, 2026-10-02): "Cloud Run, OFF by default". The
# same shape as LEGION_OPEN_SIGNUP and for the same reason: an operator who has
# not thought about exposing the household to a model gets the closed
# behaviour. Off, `/mcp` answers 404 in words and does nothing else.
LEGION_MCP = os.environ.get("LEGION_MCP", "").strip().lower() in {
    "1",
    "true",
    "yes",
    "on",
}

# Hybrid recall (#272): OFF by default (blind review 2026-12-01: the 0.65 semantic floor is not
# calibrated). Only an explicit on turns on every memory embedding call; unset leaves recall
# word-only, and consolidation and summaries keep the key.
LEGION_MEMORY_EMBEDDINGS = os.environ.get("LEGION_MEMORY_EMBEDDINGS", "").strip().lower() in {
    "1",
    "true",
    "yes",
    "on",
}

# ADR 0057 (Kevin, 2026-10-09): the bank's own transaction feed, through the
# household's OWN Plaid team. Optional: with either key unset the bank
# connection says it is not set up, and `manage.py plaid_sync` records
# `skipped`. Read by `ingest/plaid_client.py`, nowhere else; never logged,
# never served. PLAID_ENV is `production` (the default) or `sandbox`, and it picks
# the secret as well as the host: Plaid issues one secret per environment, so
# PLAID_SECRET is the Production one and PLAID_SANDBOX_SECRET the Sandbox one.
PLAID_CLIENT_ID = os.environ.get("PLAID_CLIENT_ID", "").strip()
PLAID_SECRET = os.environ.get("PLAID_SECRET", "").strip()
PLAID_SANDBOX_SECRET = os.environ.get("PLAID_SANDBOX_SECRET", "").strip()
PLAID_ENV = os.environ.get("PLAID_ENV", "").strip().lower() or "production"

SPECTACULAR_SETTINGS = {
    "TITLE": "LEGION",
    "DESCRIPTION": "The engine. One Django server, every limb a client of it.",
    "VERSION": "0.1.0",
    "SERVE_INCLUDE_SCHEMA": False,
    # Two DIFFERENT choice sets are both spelled `provenance` on this API, and
    # drf-spectacular cannot name them apart on its own - it resolved the
    # collision as `Provenance382Enum`, a component name derived from a hash,
    # which would land in a generated client as a class called exactly that and
    # would change the moment either set did. Named here instead:
    #
    #   ProvenanceEnum          `public.provenance`, the four-value Postgres enum
    #                           on every gated and authored table (section 4 rule 4).
    #   VoiceNoteProvenanceEnum `voice_notes.provenance`, a plain text column pinned
    #                           by its own CHECK to the single literal LLM_DERIVED.
    #                           See `legacy/models/notes.py` and `api/voice_notes.py`
    #                           for why a voice note is none of the other four.
    #
    # Values are dotted paths, resolved by drf-spectacular's `deep_import_string`,
    # so the attribute on the model class works and neither set is restated here.
    "ENUM_NAME_OVERRIDES": {
        "ProvenanceEnum": "legacy.enums.Provenance",
        "VoiceNoteProvenanceEnum": "legacy.models.notes.VoiceNote.PROVENANCE_CHOICES",
        # `ingested_files.state`. Named for the same reason as the two above,
        # though no collision forced it: drf-spectacular derives a component
        # name from the FIELD, so this one would land in a generated client as
        # a class called `StateEnum` - which says nothing about what it is the
        # state OF, and would collide the first time any other table grows a
        # `state` column.
        "IngestStateEnum": "legacy.enums.IngestState",
        # backend-etl ticket 02 put a second `source` field in the schema (the
        # session vault's), and the collision renamed ticket 01's freshness
        # enum under a client that already codes against `SourceEnum`. Pinned.
        "SourceEnum": "ingest.models.Source",
        "SessionSourceEnum": "ingest.models.SessionSource",
        "CredentialKindEnum": "ingest.models.CredentialKind",
        # ai-upgrade ticket 02 put a second `status` choice field in the schema
        # (a brief section's), and the collision renamed the games' match
        # status under a client that already codes against `StatusEnum`.
        # Pinned, and the brief's own three named for what they are.
        "StatusEnum": "games.models.STATUSES",
        "BriefSectionStatusEnum": "brief.models.SECTION_STATUSES",
        "BriefSectionKeyEnum": "brief.models.SECTION_KEYS",
        "BriefTriggerEnum": "brief.models.Trigger",
        # procedures ticket 14: a run's `status` would collide with the games' and the
        # brief's; the inspector's other choice sets named for what they are before they can.
        # The tool door's `outcome` was `OutcomeEnum` before a step's `outcome` collided with it.
        "OutcomeEnum": "engine_mcp.models.Outcome",
        "ProcedureRunStatusEnum": "procedures.models.RunStatus",
        "ProcedureCallerKindEnum": "procedures.models.CallerKind",
        "ProcedureStepOutcomeEnum": "procedures.models.StepOutcome",
        "ProcedureChosenByEnum": "procedures.models.ChosenBy",
        # books ticket 04: a refusal's `code`. Named before a generic `CodeEnum`
        # can collide with the next `code` field and get renamed under ticket
        # 05's client.
        "BookConvertCodeEnum": "books.views.CONVERT_CODES",
        # books ticket 08: named for the same reason, before a bare `variant`
        # or `kept` anywhere else turns either into `VariantEnum` collisions.
        "BookVariantEnum": "books.models.VARIANTS",
        "BookPositionKeptEnum": "books.reading.KEPT_CHOICES",
        # claude-session ticket 03: every `status`, `state` and `scope` there
        # named before the bare names collide with the ones pinned above.
        "ClaudeTaskStatusEnum": "claude_session.models.TASK_STATUSES",
        "ClaudeFinishStatusEnum": "claude_session.models.FINISH_STATUSES",
        "ClaudeTaskOriginEnum": "claude_session.models.ORIGINS",
        "ClaudeTaskDeliverEnum": "claude_session.models.DELIVERIES",
        "ClaudeMachineScopeEnum": "claude_session.models.SCOPES",
        "ClaudeReportedStateEnum": "claude_session.models.REPORTED_MACHINE_STATES",
        # engine-brain ticket 04 (E1): the limb manifest's choice sets, named before a bare name
        # collides. A limb's `kind` is the same two apps a release names, so it shares `AppEnum`,
        # pinned here so the web client's existing name never moves.
        "AppEnum": "releases.models.APPS",
        "AgentBrainEnum": "agents.models.BRAINS",
        "AgentBrainReasonEnum": "agents.legion.limbs.BRAIN_REASONS",
        "AgentLimbNeedEnum": "agents.legion.limbs.NEEDS",
        "AgentLimbConfirmEnum": "agents.legion.limbs.CONFIRMS",
        "ClaudeMachineStateEnum": "claude_session.models.SHOWN_MACHINE_STATES",
        # memory-and-vault map: memory v2's and the ID vault's `kind` and `source`, named for
        # what they are rather than left to collide with the bare names.
        "MemberMemoryKindEnum": "member_memory.models.KINDS",
        "MemberMemorySourceEnum": "member_memory.models.SOURCES",
        "MemberMemoryClientSourceEnum": "member_memory.models.CLIENT_SOURCES",
        "MemberMemoryDecayClassEnum": "member_memory.models.DECAY_CLASSES",
        "MemberMemoryImportStoreEnum": "member_memory.importer.STORES",
        "WatchKindEnum": "watches.models.KINDS",
        "VaultItemKindEnum": "id_vault.models.KINDS",
        # alfred-greets ticket 01: three `state` choice sets, named for what they are the state of.
        "GreetingSourceStateEnum": "greeting.facts.STATES",
        "GreetingTopicStateEnum": "greeting.models.STATES",
        "GreetingTopicsReadStateEnum": "greeting.facts.TOPICS_READ_STATES",
    },
}


# Engine logging upgrade (architecture review 2026-11-10, item 4): JSON lines Cloud Logging
# parses (`severity`, `message`, `logging.googleapis.com/trace`), errors on stderr in the
# shape Cloud Error Reporting reads. `legion/log.py` says what is and is never logged.
# LEGION_LOG_LEVEL (unset INFO) is for a local debugging session, not a deploy setting.
from legion.log import logging_config  # noqa: E402

LOGGING = logging_config(os.environ.get("LEGION_LOG_LEVEL", "").strip().upper() or "INFO")
