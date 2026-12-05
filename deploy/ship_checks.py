# ruff: noqa: E501  (operator-facing messages read better unbroken; as deploy/ship.py)
"""The engine ship's checks that need no credentials, for .github/workflows/ship.yml (cloud-builds step 2,
2026-11-21). The same rules the laptop ship scripts (ship_engine_*_1121.sh, step 1) apply, as pure
functions (tested in server/tests/test_ship_checks.py) plus a small command line that reads git.

    python deploy/ship_checks.py scope --fix <sha> --live-code <sha> --image-files <file> [--migrations <file>]
    python deploy/ship_checks.py gate --summary <engine-summary.txt> --title <run title> --attempt <n>
        --fix <sha> --expected-extras "<a,b>"
        [--add-checks "<unset:NAME frozen:path probe:M:/api/x:404>"] [--unfreeze "<file>=<why>; ..."]
    python deploy/ship_checks.py plan --add-checks "<...>"
    python deploy/ship_checks.py bridge --live-code <sha> --fix <sha> --live-bridge <sha>

Prints what it checked; exits 1 with every problem listed. Stdlib only.
"""

from __future__ import annotations

import argparse
import importlib.util
import re
import subprocess
import sys
from pathlib import Path

# One copy of "is this migration destructive to the database?", shared with the review-finding gate
# (check (c)). Loaded by path under its own module name: this file is also imported by the server's
# pytest, where `tools/checks` on sys.path would shadow modules named `migrations` and `common`.
_OPS = Path(__file__).resolve().parents[1] / "tools" / "checks" / "migration_ops.py"
_ops_spec = importlib.util.spec_from_file_location("legion_migration_ops", _OPS)
migration_ops = importlib.util.module_from_spec(_ops_spec)
_ops_spec.loader.exec_module(migration_ops)

# What the image is built from (deploy.py: gcloud builds submit on server/) and the deploy code.
IMAGE_PATHS = ("server", "deploy")
# The image recipe, the Python and web dependency files and the frozen web build files: never changed by a
# ship this workflow deploys (a dependency change has no gate here).
FROZEN = (
    "server/Dockerfile",
    "server/.dockerignore",
    "server/.gcloudignore",
    "server/requirements.txt",
    "server/pyproject.toml",
    "server/uv.lock",
    "server/entrypoint.sh",
    "server/frontend/tsconfig.sw.json",
    "server/frontend/index.html",
    "server/frontend/package.json",
    "server/frontend/package-lock.json",
    "server/frontend/vite.config.ts",
)
# The dark switches: absent from the .env, the deploy plan, the live service and job, before and after.
# Fixed here; the workflow input can only ADD names (review S5). LEGION_BOARD sat here until
# milestone M2 (2026-12-03) moved it to SWITCHED_ON; its action records stay dark.
SWITCHES = (
    "LEGION_BOARD_ACTIONS",
    "LEGION_JEEP_ASSISTANT",
    # Wide router reads (ADR 0097 amended 2026-12-03): dark until its eval suite is recorded live.
    "LEGION_AGENTS_WIDE_READS",
    "LEGION_LATE_ANSWERS",
    "LEGION_AGENTS_STT_HEDGE",
    "LEGION_AGENTS_KEEPALIVE",
)
# The switches this repo turns ON for every ship, by name and value (sprint 3b T0, 2026-12-02):
# the engine brain answers turns, for a member only once HE chooses it (`MemberBrain`, default the
# phone), so `on` here costs nothing for anyone who has not. LEGION_AGENTS_TURN used to sit in
# SWITCHES, which a ship had to find absent; it moved here because a value committed in the repo
# is reviewed and survives a redeploy, where a hand `gcloud` flip drifts from the next ship. The
# ship script appends these to the run's `.env`, refuses a CLOUDRUN_ENV secret that names one with
# another value, and confirms them on the new revision. Turning one back off is a commit that sets
# its value to `off` (the name stays live, so the next ship neither adds nor drops it). A commit
# that only removes the name stops the next ship ("would drop live env"): to retire a name, first
# `--remove-env-vars` it on the service and the job, then remove it here.
# Milestone M2 (Kevin, 2026-12-03: mail, board and GitHub ship on) added the board's routes and
# tools, mail on the engine (its OAuth client and member tokens stay in Secret Manager, read at
# use, never mounted) and the read-only GitHub status allowlist. A value is one plain word, except
# LEGION_GITHUB_REPOS: a comma list of `owner/name`, the one shape SWITCH_VALUE_FOR widens.
SWITCHED_ON = {
    "LEGION_AGENTS_TURN": "on",
    "LEGION_BOARD": "on",
    "LEGION_MAIL": "on",
    "LEGION_GITHUB_REPOS": "kevinmyo-code/legion",
    # The agents voice door's Gemini context cache (voice speed-ups approved 2026-12-04). Off path:
    # set this value to off.
    "LEGION_AGENTS_PROMPT_CACHE": "on",
    # Streamed speech-to-text (approved 2026-12-04, probe stage skipped): the phone's turns are
    # heard while he speaks. Any stream failure sends the held clip to the batch route with the same
    # turn_id, so a turn runs once. Off path: set this value to off.
    "LEGION_AGENTS_STREAM_STT": "on",
}
# A switched-on value's shape: SWITCH_VALUE for every name, unless SWITCH_VALUE_FOR names it. The
# ship script (`switch_value_ok`) holds the same two patterns and refuses again at deploy time; a
# test runs both against the same cases. A repo name may not start with a dot, so `..` cannot be
# one.
SWITCH_VALUE = re.compile(r"^[A-Za-z0-9_.-]+$")
_REPO = r"[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_][A-Za-z0-9_.-]*"
SWITCH_VALUE_FOR = {"LEGION_GITHUB_REPOS": re.compile(rf"^{_REPO}(,{_REPO})*$")}
# The Secret Manager mounts a switched-on name brings, by name: secret -> the switch it rides with.
# Each pairing is `_common.OPTIONAL_SECRET_ENV_VARS`'s own (a test holds them equal), so deploy.py
# and deploy_job.py mount it with `--set-secrets` as a reference to the secret, never a value. The
# ship script lets exactly these names be added beside SWITCH_ON, stops unless the plan carries
# each as a secret and never as plain env, and confirms each on the new revision and the job.
SWITCHED_ON_SECRETS = {"LEGION_GITHUB_TOKEN": "LEGION_GITHUB_REPOS"}
# Also unset on every ship (not switches: settings this deploy path must never carry).
ALSO_UNSET = ("LEGION_SKIP_MIGRATE", "LEGION_WEB_EARLY_TRANSCRIPTS", "LEGION_WEB_AUDIO_FIRST_ROUND")
# The live surfaces a ship must leave identical to the live code (review D1): the /try demo, the web app,
# the personas and prompt, the frozen demo delivery and its test, settings, households, fixtures, the MCP
# door, the API contract, the agents runtime and graph. The union of the laptop ship scripts'
# FROZEN_LIVE_PATHS (2026-11-21). A path is the file itself or everything under that folder. The
# `add_checks` input may add paths (frozen:<path>); only the `unfreeze` input, naming each changed file
# and why, lets a ship change one, and the run prints it for the approver.
FROZEN_LIVE = (
    "server/demo",
    "server/frontend",
    "server/greeting",
    "server/assistant/tour.py",
    "server/assistant/surface.py",
    "server/assistant/views.py",
    "server/assistant/personas.py",
    "server/assistant/companions.py",
    "server/assistant/prompt.py",
    "server/tests/test_recruiter_delivery_frozen.py",
    "server/tests/fixtures",
    "server/household",
    "server/legion",
    "server/engine_mcp",
    "server/openapi.yaml",
    "server/agents/runtime",
    "server/agents/graph",
)
PROBE_METHODS = ("GET", "POST", "PUT", "PATCH", "DELETE")
PROBE_PATH = re.compile(r"^/api/[A-Za-z0-9_./-]+$")
REPO_PATH = re.compile(r"^(server|deploy)/[A-Za-z0-9_./-]+$")
MIGRATION_PATH = re.compile(r"^server/([^/]+)/migrations/(\d{4}_[A-Za-z0-9_]+)\.py$")
# The Django migrations this ship applies, and nothing else. `(glob)` stops a single `*` crossing
# `/`, so the plain `*/migrations/*` this used to pass collected `supabase/migrations/*.sql` (the
# legacy schema, applied by hand and not in the image) and then refused it as an unexpected file
# under migrations/. `**` still crosses `/`, so a migrations folder at any depth under server/ is
# collected and judged: narrowing to one level would have failed open inside the image.
MIGRATION_PATHSPEC = ":(glob)server/**/migrations/**"
SHA = re.compile(r"^[0-9a-f]{40}$")
BLOB = re.compile(r"^[0-9a-f]{40}$")
# Git's null object id: no file ever hashes to it, so it is free to mean "deleted at FIX" as an
# image pin. `git diff --raw --no-abbrev` already prints it as the new blob of a deleted file.
DELETED_PIN = "0" * 40
NAME = re.compile(r"^[A-Z][A-Z0-9_]*$")


# ---------------------------------------------------------------------------------------- pure rules
def parse_pins(text: str) -> dict[str, str]:
    """`<path> <blob>` per line (blank lines and # comments ignored) -> {path: blob}.

    An image pin of `DELETED_PIN` (git's null object id) pins the file as DELETED at FIX. It is
    still a 40-hex blob here so the ship workflow's `path:blob` input, its character check and its
    sed all carry it unchanged; `image_problems` is the only reader that treats it specially, so a
    migration pinned to it is refused there like any other blob that is not the file's."""
    out: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) != 2 or not BLOB.match(parts[1]):
            raise ValueError(f"not '<path> <40-hex blob>': {line!r}")
        if parts[0] in out:
            raise ValueError(f"listed twice: {parts[0]}")
        out[parts[0]] = parts[1]
    return out


def image_problems(changed: dict[str, str | None], pinned: dict[str, str]) -> list[str]:
    """`changed`: every image-path file that differs LIVE_CODE..FIX -> its blob at FIX (None = deleted).
    It must be exactly the pinned set, file for file and blob for blob, with `DELETED_PIN` the one
    pin a deleted file can satisfy: a file still present at FIX never satisfies it, a deletion that
    is pinned to a real blob is still refused, and an unpinned deletion is still `changed but not
    pinned`. Before it, a deletion under IMAGE_PATHS could not be expressed and stopped every
    ship that removed a server file."""
    problems = []
    for path in sorted(set(changed) - set(pinned)):
        problems.append(f"changed but not pinned: {path}")
    for path in sorted(set(pinned) - set(changed)):
        problems.append(f"pinned but not changed: {path}")
    for path in sorted(set(changed) & set(pinned)):
        want_deleted = pinned[path] == DELETED_PIN
        if (changed[path] is None) != want_deleted or (
            not want_deleted and changed[path] != pinned[path]
        ):
            problems.append(
                f"{path} is blob {changed[path] or 'deleted'}, "
                f"pinned {'deleted' if want_deleted else pinned[path]}"
            )
    return problems


def frozen_problems(changed_paths: list[str]) -> list[str]:
    return [f"frozen file changed: {p}" for p in changed_paths if p in FROZEN]


def migration_problems(
    status: list[tuple[str, str]],
    pinned: dict[str, str],
    new_apps: set[str],
    sources: dict[str, str],
    blobs: dict[str, str],
) -> list[str]:
    """`status`: (letter, path) for every */migrations/* change LIVE_CODE..FIX. Allowed: exactly the pinned
    files, each ADDED, at its pinned blob (checked by the caller through `pinned` vs the blobs), plus an
    empty __init__.py for an app new since LIVE_CODE; nothing that changes the database destructively
    (`sources` path -> text and `blobs` path -> its blob at FIX, judged by
    tools/checks/migration_ops.py: the old destructive-name match, plus destructive SQL, minus the
    migrations a reviewer has listed as state-only by path and exact blob in
    tools/checks/state_only_migrations.txt). The blob is read from git, never hashed from the text."""
    problems = []
    for letter, path in status:
        if letter != "A":
            problems.append(f"schema file {path} is {letter}, not added")
            continue
        m = MIGRATION_PATH.match(path)
        if m:
            if path not in pinned:
                problems.append(f"schema file added but not pinned: {path}")
            elif reason := migration_ops.database_destructive(
                sources.get(path, ""), path, blobs.get(path, "")
            ):
                problems.append(f"{path} holds a destructive database operation ({reason})")
            continue
        app_init = re.match(r"^server/([^/]+)/migrations/__init__\.py$", path)
        if not (app_init and app_init.group(1) in new_apps):
            problems.append(f"unexpected file under migrations/: {path}")
    added = {p for letter, p in status if letter == "A"}
    for path in sorted(set(pinned) - added):
        problems.append(f"pinned schema file not added by this ship: {path}")
    return problems


def outside_image_line(paths: list[str]) -> str:
    """The ship log's line for the files this ship does not deploy, NAMED rather than counted.

    `supabase/migrations/*.sql` is collected by neither the pins nor the migration check, so a
    schema change there would otherwise leave no name anywhere in the log (smig-red review)."""
    named = ": " + ", ".join(sorted(paths)) if paths else ""
    return f"outside the image (not deployed by this ship): {len(paths)} files{named}"


def switch_names(extra: str) -> list[str]:
    """The fixed switches plus the ones a ship adds (never fewer)."""
    names = list(SWITCHES)
    for n in extra.replace(",", " ").split():
        if not NAME.match(n):
            raise ValueError(f"not an env name: {n!r}")
        if n in SWITCHED_ON:
            raise ValueError(f"{n} is switched on by this repo (SWITCHED_ON), not a dark switch")
        if n in SWITCHED_ON_SECRETS:
            raise ValueError(
                f"{n} is mounted by this repo (SWITCHED_ON_SECRETS), not a dark switch"
            )
        if n not in names:
            names.append(n)
    return names


def switched_on_problems(
    on: dict[str, str] | None = None, secrets: dict[str, str] | None = None
) -> list[str]:
    """The committed tables, checked before the plan prints them: each name an env name, each value
    its shape (SWITCH_VALUE, or SWITCH_VALUE_FOR's for that name), no name both on and dark, and
    each mounted secret riding with a name that is switched on and is not itself one."""
    on = SWITCHED_ON if on is None else on
    secrets = SWITCHED_ON_SECRETS if secrets is None else secrets
    problems = []
    for n, v in on.items():
        if not NAME.match(n):
            problems.append(f"SWITCHED_ON {n!r} is not an env name")
        elif not SWITCH_VALUE_FOR.get(n, SWITCH_VALUE).fullmatch(v):
            problems.append(f"SWITCHED_ON {n}={v!r} is not the value shape allowed for {n}")
        if n in SWITCHES:
            problems.append(f"{n} is in both SWITCHED_ON and SWITCHES")
    for s, rides_with in secrets.items():
        if not NAME.match(s):
            problems.append(f"SWITCHED_ON_SECRETS {s!r} is not a secret name")
        if rides_with not in on:
            problems.append(f"{s} rides with {rides_with}, which SWITCHED_ON does not switch on")
        if s in on or s in SWITCHES:
            problems.append(f"{s} is a mounted secret, never a switch")
    return problems


def parse_add_checks(text: str) -> dict[str, list]:
    """The add-only input: space-separated `unset:<ENV_NAME>`, `frozen:<path>`,
    `probe:<METHOD>:<path>:<codes>` (codes 4xx only, comma separated: a dark route must refuse)."""
    out: dict[str, list] = {"unset": [], "frozen": [], "probes": []}
    for tok in text.split():
        kind, _, rest = tok.partition(":")
        if kind == "unset" and NAME.match(rest):
            out["unset"].append(rest)
        elif kind == "frozen" and REPO_PATH.match(rest) and ".." not in rest:
            out["frozen"].append(rest.rstrip("/"))
        elif kind == "probe":
            parts = rest.split(":")
            if len(parts) != 3:
                raise ValueError(f"probe must be probe:<METHOD>:<path>:<codes>: {tok!r}")
            method, path, codes = parts
            code_list = codes.split(",")
            if (
                method not in PROBE_METHODS
                or not PROBE_PATH.match(path)
                or ".." in path
                or not all(re.fullmatch(r"4\d\d", c) for c in code_list)
            ):
                raise ValueError(f"probe needs a method, an /api/ path and 4xx codes only: {tok!r}")
            out["probes"].append((method, path, code_list))
        else:
            raise ValueError(
                f"not unset:<NAME>, frozen:<path> or probe:<M>:<path>:<codes>: {tok!r}"
            )
    return out


def parse_unfreeze(text: str) -> dict[str, str]:
    """`<file>=<why>; <file>=<why>`: each frozen file this ship changes, by exact path, with a reason."""
    out: dict[str, str] = {}
    for part in text.split(";"):
        if not part.strip():
            continue
        path, sep, why = part.partition("=")
        path, why = path.strip(), why.strip()
        if not sep or not REPO_PATH.match(path) or ".." in path:
            raise ValueError(f"unfreeze entries are '<file>=<why>': {part.strip()!r}")
        if len(why) < 8:
            raise ValueError(f"unfreeze {path} needs a reason in words")
        if path in out:
            raise ValueError(f"unfreeze lists {path} twice")
        out[path] = why
    return out


def is_frozen(path: str, frozen: tuple[str, ...] | list[str]) -> bool:
    return any(path == f or path.startswith(f + "/") for f in frozen)


def frozen_live_problems(
    changed_paths: list[str], frozen: list[str], unfreeze: dict[str, str]
) -> list[str]:
    """Every changed file under a frozen path must be named in `unfreeze`; every unfreeze entry must be
    a frozen file this ship really changes (no blanket or stale entries)."""
    problems = []
    changed = set(changed_paths)
    for p in sorted(changed):
        if is_frozen(p, frozen) and p not in unfreeze:
            problems.append(
                f"frozen live path changed: {p} (name it in unfreeze with a reason, or leave it)"
            )
    for p in sorted(unfreeze):
        if not is_frozen(p, frozen):
            problems.append(f"unfreeze names {p}, which is not frozen")
        elif p not in changed:
            problems.append(f"unfreeze names {p}, which this ship does not change")
    return problems


# The agent eval suites the engine gate runs live (.github/scripts/engine_live_gate.sh step 3, ADR 0100).
EVAL_SUITES = ("voice21", "homes")


def gate_problems(
    summary: str, title: str, attempt: int, fix: str, expected_extras: list[str]
) -> list[str]:
    """The engine's cloud gate run (gates.yml) for this sha: title, first attempt, the scorecard's verdicts.
    The extras are a free input of gates.yml, so the ship names the ones it expects, and each must PASS."""
    problems = []
    if title not in (f"Gates engine {fix}", f"Gates all {fix}", f"Gates all partial {fix}"):
        problems.append(f"the gates run is titled {title!r}, not the engine for {fix}")
    if attempt != 1:
        problems.append(f"the gates run passed on attempt {attempt}; only a first attempt counts")
    lines = [line.strip() for line in summary.splitlines()]
    if "RESULT: PASS" not in lines:
        problems.append("the engine scorecard has no 'RESULT: PASS'")
    if not any(line.startswith("gate: PASS") for line in lines):
        problems.append("the engine scorecard has no 'gate: PASS' line")
    if "chip turn: PASS" not in lines:
        problems.append("the engine scorecard has no 'chip turn: PASS'")
    # ADR 0100: no engine ships unless every agent eval suite met its bar in the gate run.
    for suite in EVAL_SUITES:
        if not any(line.startswith(f"eval {suite}: PASS") for line in lines):
            problems.append(f"the engine scorecard has no 'eval {suite}: PASS' line")
    ran = {
        m.group(1)
        for line in lines
        if (m := re.match(r"^extra (realrun_[a-z0-9_]+): PASS\b", line))
    }
    for name in expected_extras:
        if name not in ran:
            problems.append(f"expected extra check {name} did not PASS in that run")
    for name in sorted(ran - set(expected_extras)):
        problems.append(f"extra check {name} ran but this ship did not name it")
    return problems


# ---------------------------------------------------------------------------------------- git plumbing
def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout


def blob_at(sha: str, path: str) -> str | None:
    r = subprocess.run(
        ["git", "rev-parse", "-q", "--verify", f"{sha}:{path}"], capture_output=True, text=True
    )
    return r.stdout.strip() if r.returncode == 0 else None


def image_blobs(live_code: str, fix: str) -> dict[str, str | None]:
    """Every image-path file this ship changes, LIVE_CODE..FIX -> its blob at FIX (None = deleted).

    The names are read with `-z`, because `.split()` on `--name-only` output cuts a path with a
    space into fragments whose `blob_at` is None for each. While a deletion could not be pinned
    that was fail-closed (no pin matched None); with a deletion pin each fragment became
    satisfiable and the real added file was pinned by nothing, so `scope` passed a file nobody
    reviewed (delpin RED review, finding 1, probes 1 and 2). A whole spaced path cannot be
    expressed in the pins file at all, so the ship STOPs naming the real file."""
    paths = [
        p
        for p in git(
            "diff", "-z", "--no-renames", "--name-only", live_code, fix, "--", *IMAGE_PATHS
        ).split("\0")
        if p
    ]
    return {p: blob_at(fix, p) for p in paths}


def migration_pin_problems(fix: str, pinned: dict[str, str]) -> list[str]:
    """Every pinned schema file is at its pinned blob at FIX. No sentinel: a migration pinned to
    `DELETED_PIN` is refused here, which is what keeps the deletion pin out of `--migrations`."""
    return [
        f"{path} at FIX is not the pinned blob {blob[:8]}"
        for path, blob in pinned.items()
        if blob_at(fix, path) != blob
    ]


def schema_status(live_code: str, fix: str) -> list[tuple[str, str]]:
    """(letter, path) for every Django migration file this ship changes, LIVE_CODE..FIX.

    `MIGRATION_PATHSPEC` says why it is not every path with `migrations/` in it."""
    return [
        tuple(line.split("\t", 1))
        for line in git(
            "diff", "--no-renames", "--name-status", live_code, fix, "--", MIGRATION_PATHSPEC
        ).splitlines()
        if line
    ]


def tree_at(sha: str, path: str) -> str | None:
    return blob_at(sha, path)  # `rev-parse <sha>:<path>` names a tree as readily as a blob


def bridge_problems(live_code: str, fix: str, bridge: str) -> list[str]:
    """When LIVE_CODE is not an ancestor of FIX because dev's history was re-rooted (2026-11-25: dev
    restarts at an orphan commit whose tree is an old-history commit's), the ship names that
    old-history commit as the bridge. It holds only when (1) LIVE_CODE is an ancestor of the bridge,
    and (2) some root commit of FIX's history has, under every IMAGE_PATHS folder, exactly the
    bridge's tree. Then FIX carries everything the live code had, as an ancestor would prove; the
    LIVE_CODE..FIX pins still name every changed file. Empty list = the bridge holds."""
    for v in (live_code, fix, bridge):
        if not SHA.match(v):
            return [f"not a full sha: {v}"]
    for v in (live_code, bridge):
        if subprocess.run(["git", "cat-file", "-e", f"{v}^{{commit}}"], capture_output=True).returncode != 0:
            return [f"{v[:8]} is not in this checkout"]
    if subprocess.run(["git", "merge-base", "--is-ancestor", live_code, bridge]).returncode != 0:
        return [f"the live code {live_code[:8]} is not an ancestor of the bridge {bridge[:8]}"]
    want = [tree_at(bridge, p) for p in IMAGE_PATHS]
    roots = git("rev-list", "--max-parents=0", fix).split()
    for root in roots:
        if [tree_at(root, p) for p in IMAGE_PATHS] == want:
            print(
                f"live code {live_code[:8]} reaches {fix[:8]} through the bridge {bridge[:8]}: "
                f"its {' and '.join(IMAGE_PATHS)} trees equal those of {fix[:8]}'s root {root[:8]}"
            )
            return []
    return [
        f"the bridge {bridge[:8]}'s {' and '.join(IMAGE_PATHS)} trees match no root of "
        f"{fix[:8]}'s history ({', '.join(r[:8] for r in roots)})"
    ]


def cmd_scope(a) -> list[str]:
    for v in (a.fix, a.live_code):
        if not SHA.match(v):
            return [f"not a full sha: {v}"]
    if subprocess.run(["git", "merge-base", "--is-ancestor", a.live_code, a.fix]).returncode != 0:
        if not a.live_bridge:
            return [f"the live code {a.live_code[:8]} is not an ancestor of {a.fix[:8]}"]
        if problems := bridge_problems(a.live_code, a.fix, a.live_bridge):
            return problems
    pinned = parse_pins(open(a.image_files, encoding="utf-8").read())
    changed = image_blobs(a.live_code, a.fix)
    problems = image_problems(changed, pinned)
    all_changed = git("diff", "--no-renames", "--name-only", a.live_code, a.fix).split()
    problems += frozen_problems(all_changed)
    frozen = list(FROZEN_LIVE) + [
        f for f in parse_add_checks(a.add_checks)["frozen"] if f not in FROZEN_LIVE
    ]
    unfreeze = parse_unfreeze(a.unfreeze)
    problems += frozen_live_problems(all_changed, frozen, unfreeze)
    print(f"frozen live paths ({len(frozen)}): {' '.join(frozen)}")
    for p, why in sorted(unfreeze.items()):
        print(f"UNFROZEN by this ship: {p}: {why}")
    mig_pins = parse_pins(open(a.migrations, encoding="utf-8").read()) if a.migrations else {}
    status = schema_status(a.live_code, a.fix)
    new_apps = {
        m.group(1)
        for _, p in status
        if (m := MIGRATION_PATH.match(p))
        and blob_at(a.live_code, f"server/{m.group(1)}/migrations/__init__.py") is None
    }
    blobs = {
        p: b
        for _, p in status
        if MIGRATION_PATH.match(p) and (b := blob_at(a.fix, p))
    }
    sources = {p: git("show", f"{a.fix}:{p}") for p in blobs}
    problems += migration_problems(status, mig_pins, new_apps, sources, blobs)
    problems += migration_pin_problems(a.fix, mig_pins)
    print(
        f"image change {a.live_code[:8]}..{a.fix[:8]}: {len(changed)} files (pinned {len(pinned)})"
    )
    print(f"schema files: {', '.join(p for _, p in status) or 'none'}")
    other = [
        p
        for p in git("diff", "--no-renames", "--name-only", a.live_code, a.fix).split()
        if not p.startswith(("server/", "deploy/"))
    ]
    print(outside_image_line(other))
    return problems


def cmd_gate(a) -> list[str]:
    extras = [x for x in a.expected_extras.replace(",", " ").split() if x]
    return gate_problems(
        open(a.summary, encoding="utf-8").read(), a.title, a.attempt, a.fix, extras
    )


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("scope")
    s.add_argument("--fix", required=True)
    s.add_argument("--live-code", required=True)
    s.add_argument(
        "--image-files",
        required=True,
        help="file of '<path> <blob>' lines; the blob 40 zeros pins the path as deleted at FIX",
    )
    s.add_argument(
        "--migrations", default="", help="file of '<path> <blob>' lines for the added schema files"
    )
    s.add_argument(
        "--live-bridge",
        default="",
        help="old-history commit linking LIVE_CODE to a re-rooted FIX (see bridge_problems)",
    )
    b = sub.add_parser("bridge", help="check the bridge alone (rehearse_old_on_new.sh)")
    b.add_argument("--live-code", required=True)
    b.add_argument("--fix", required=True)
    b.add_argument("--live-bridge", required=True)
    g = sub.add_parser("gate")
    g.add_argument("--summary", required=True)
    g.add_argument("--title", required=True)
    g.add_argument("--attempt", type=int, required=True)
    g.add_argument("--fix", required=True)
    g.add_argument("--expected-extras", default="")
    s.add_argument(
        "--add-checks", default="", help="the add-only input (frozen:<path> entries used here)"
    )
    s.add_argument(
        "--unfreeze", default="", help="'<file>=<why>; ...' frozen files this ship changes"
    )
    w = sub.add_parser(
        "plan", help="print switches=, switch_on=, secret_on= and probes= lines for $GITHUB_OUTPUT"
    )
    w.add_argument("--add-checks", default="")
    a = ap.parse_args(argv)
    try:
        if a.cmd == "plan":
            if bad := switched_on_problems():
                raise ValueError("; ".join(bad))
            add = parse_add_checks(a.add_checks)
            print("switches=" + " ".join(switch_names(" ".join(add["unset"])) + list(ALSO_UNSET)))
            print("switch_on=" + " ".join(f"{k}={v}" for k, v in SWITCHED_ON.items()))
            print("secret_on=" + " ".join(f"{s}={n}" for s, n in SWITCHED_ON_SECRETS.items()))
            print("probes=" + ";".join(f"{m} {p} {','.join(c)}" for m, p, c in add["probes"]))
            return 0
        if a.cmd == "bridge":
            problems = bridge_problems(a.live_code, a.fix, a.live_bridge)
        else:
            problems = cmd_scope(a) if a.cmd == "scope" else cmd_gate(a)
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        problems = [str(exc)]
    for p in problems:
        print(f"STOP {p}")
    print(f"{a.cmd}: {'all checks passed' if not problems else f'{len(problems)} problem(s)'}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
