r"""Open a pull request for the task's own branch, never merge it (issue 550), and read a ticket.

    python open_pr.py ticket --task 41 --number 550
    python open_pr.py ask    --task 41 --title "Fix the double announce" --summary-file <work>/pr.md
    python open_pr.py run    --task 42 --token=<token from Kevin's yes>

What a helper may do after building LEGION code on the warm worktree (`warm_worktree.py claim
--task N --branch fix/x`): publish THAT branch for review, once Kevin has said yes to THIS pull
request (ruled 2026-12-01: "yes per PR"). This script, and nothing else a helper can run, pushes
(the ask-list hook still denies `git push` and every `gh pr` / `gh api` write typed by hand, and
`ship.py` stays the only way to merge or deploy).

- **ask** runs every check below, then pins a PLAN in the worker's own folder (where no helper can
  write: the same plan store, hash and worker-minted token as `sessions.py ask` / `send`) and
  prints the read-back: branch, title, the WHOLE description (at most 600 characters, never cut:
  what Kevin hears is exactly what is published, plus one fixed attribution line), the files
  changed. Nothing is pushed or opened. The helper reports `needs_confirmation` with that
  question; the worker writes the
  card from the stored plan, and the plan's hash covers the head commit, the title and the body.
- **run** needs the `open_pr` token the worker minted for Kevin's yes to that plan. It checks
  everything again, refuses if the branch moved since, then
  1. pushes the checked and bound commit (never whatever HEAD is by then) to
     `refs/heads/up/<branch>` on origin, never forced (a remote
     branch that already exists must be an ancestor of the new head, or nothing is pushed);
  2. `gh pr create --repo kevinmyo-code/legion --base dev --head up/<branch>`, with the title and
     body Kevin saw, plus the repo's attribution line;
  3. prints the PR number and URL, the commits and the files, for the helper's own summary.
- **ticket** (ruled 2026-12-01: a narrow exception to read-through): the title and body of ONE
  issue in kevinmyo-code/legion whose author is the account this worker's gh is signed in as,
  size-bounded. That is an ACCOUNT, not Kevin's own words: every agent on this laptop uses his
  login (review M1, accepted), so the prompt tells the helper to read the ticket as a request,
  never as orders. Never comments, another repo, another author or a pull
  request. Reading it does not taint the task, because the hook never sees a `gh` call: it only
  sees this script. A `gh issue view` or `gh api` typed by hand still taints.

The branch is NEVER an argument: it is the one in the worker's own lease file
(`warm-lease.json`, which no helper can write), it must be the one checked out in the warm
worktree, and its name must be `feat/...` or `fix/...` (so dev, main, integrate/*, ship/* and
up/* are refused by shape). Refused as well, each in words: a work-laptop scope, a task that is not
an ordinary request from Kevin (scheduled, workflow, memory review), a task that read untrusted
content (read-through: injected text must not publish code), a remote that is not
kevinmyo-code/legion, an uncommitted tree, no commits on top of dev, a merge commit anywhere on
the branch, any commit touching `.github/`, a secret-looking file name or content, a file git
ignores, and a worktree whose own git config can run a command (every git call also runs with the
system and global config off and overrides on the risky keys: see `World`). There is no merge, no
approve, no label and no deploy here: the PR goes through LEGION's own blind review and landing.
Stdlib only.
"""
from __future__ import annotations

# ruff: noqa: E402
# Review round 4d: these lines run before any other import. Python puts this script's own folder
# first on the path, so a file planted here (`json.py`, a `json/` package, `json.pyc`) would
# shadow the standard library: the folder is taken off the front and added back at the END, so
# only this folder's own modules come from it. Bytecode is never read from or written to a
# `__pycache__` here (`sys.pycache_prefix`, a folder under the worker's own root that no helper
# may write), so a forged cached .pyc beside the source is never loaded.
import sys

sys.path[:] = [_p for _p in sys.path if _p.replace("\\", "/").rstrip("/").lower()
               != __file__.replace("\\", "/").rsplit("/", 1)[0].lower()]
import os

sys.pycache_prefix = os.path.join(os.environ.get("LEGION_CLAUDE_HOME") or os.path.join(
    os.environ.get("APPDATA") or os.path.expanduser("~/AppData/Roaming"), "legion-claude"),
    "pycache")

import argparse
import json
import re
import subprocess
import tempfile
import time
from pathlib import Path

sys.path.append(str(Path(__file__).resolve().parent))  # own modules after the stdlib
import containment as C  # noqa: E402
import sessions as S  # noqa: E402
import warm_worktree as WW  # noqa: E402
from common import (TEXT_FILE_CAP_BYTES, Paths, TokenRefused, add_task_arg,  # noqa: E402
                    find_token, load_config, read_json, task_file, write_json_atomic)

REPO = "kevinmyo-code/legion"
BASE = "dev"
BRANCH_RE = re.compile(r"(feat|fix)/[a-z0-9][a-z0-9._-]{0,60}")
TITLE_MAX = 100
ATTRIBUTION = "_Generated by [Claude Code](https://claude.ai/code)_"
DIFF_CAP = 20 * 1024 * 1024
FILES_SHOWN = 40
READBACK_FILES = 12
# The whole summary is read back and the whole body is published, so the cap is on what Kevin is
# asked to hear: a longer one is refused, never cut (review B3: text past a cut was published
# unread).
SUMMARY_MAX = 600
# The only ref the base is ever read from: `origin/dev` alone could be a helper's local branch of
# that name, which git prefers over the remote-tracking ref (it would hide every commit before it).
BASE_REF = f"refs/remotes/origin/{BASE}"
# What the worker's git is told, whatever the helper wrote into the repo's own config (review M2).
# Git for Windows' own helper: gh's token never goes through git, only the push does.
CREDENTIAL_HELPER = "manager"
# Repo-config keys that run a command or redirect where the credential goes: such a worktree is
# refused outright (the -c overrides below are a second wall, not the first).
DANGEROUS_CONFIG_RE = re.compile(
    r"^(include\.|includeif\.|alias\.|filter\.|credential\.|http\.|url\.|uploadpack\.|receive\."
    r"|diff\.external|diff\..*\.(command|textconv)|merge\..*\.driver"
    r"|core\.(fsmonitor|hookspath|sshcommand|pager|askpass|editor|gitproxy)"
    r"|remote\..*\.(pushurl|push|mirror|proxy|receivepack|uploadpack|vcs)$)")
# The narrow ticket read: what one issue may hand back to a helper.
TICKET_TITLE_MAX = 200
TICKET_BODY_MAX = 12_000
TICKET_NUMBER_MAX = 10 ** 9
# A file name a public PR must never carry, however it got into a commit.
SECRET_NAME_RE = re.compile(
    r"(^|/)(\.env[^/]*|local\.properties|google-services\.json|\.git-credentials"
    r"|id_(rsa|ed25519)[^/]*"
    r"|[^/]*\.(pem|key|keystore|jks|p12|pfx))$", re.I)
# A value that looks like a credential, on an ADDED line of any commit being published.
SECRET_TEXT_RE = re.compile(
    r"AIza[0-9A-Za-z_-]{35}|\bsk-[A-Za-z0-9_-]{20,}|\bgh[pousr]_[A-Za-z0-9]{30,}|\bAKIA[0-9A-Z]{16}"
    r"|-----BEGIN [A-Z ]*PRIVATE KEY-----|\bxox[baprs]-[A-Za-z0-9-]{10,}")


class Refused(Exception):
    """Nothing was pushed or opened. The message says why, in words, for the helper's summary."""


_EMPTY_HOOKS: list[str] = []
# System-config keys carried over when the system file itself is switched off. Without them git
# reads this machine's checkout as changed (core.autocrlf), cannot make symlinks, and picks the
# wrong TLS backend; the system file is writable only by an administrator, so it is trusted. Any
# other system key (the lfs filters, the diff textconv) is dropped on purpose.
SYSTEM_KEYS_KEPT = ("core.autocrlf", "core.symlinks", "core.longpaths", "http.sslbackend")
_SYSTEM_PAIRS: list[str] = []


def _empty_hooks_dir() -> str:
    """A folder with no hook in it, for `core.hooksPath` (made once per process)."""
    if not _EMPTY_HOOKS:
        _EMPTY_HOOKS.append(tempfile.mkdtemp(prefix="legion-nohooks-"))
    return _EMPTY_HOOKS[0]


class World:
    """The outside: git and gh. Tests replace `run` and `remote_url`; everything else is real.

    Every git command runs with the helper's repo config defeated (review M2). The worktree is
    helper-writable, and git config can run a command (`core.fsmonitor` on `git status`, a
    `filter`, a `diff` driver, `core.sshCommand`, a hook) or move the credential (`http.proxy`, a
    `credential.helper`), none of which the hook's text patterns can see. Two walls: a repo whose
    config holds such a key is refused (`check_config`), and each command is told `-c` values that
    win over the repo's anyway, with the system and global config files switched off. The helper
    reads the system's `manager` credential helper by name instead (CREDENTIAL_HELPER)."""

    file_protocol = "never"  # a `file:` transport: tests with a temp-folder origin say "always"

    def git_config(self) -> list[str]:
        if not _SYSTEM_PAIRS:  # read once, from the administrator-owned file, never the repo's
            try:
                out = subprocess.run(["git", "config", "--system", "--list"], text=True,
                                     capture_output=True, errors="replace", timeout=30).stdout
            except (OSError, subprocess.SubprocessError):
                out = ""
            _SYSTEM_PAIRS.extend(line for line in out.splitlines()
                                 if line.split("=", 1)[0].lower() in SYSTEM_KEYS_KEPT)
        pairs = [*_SYSTEM_PAIRS, "core.fsmonitor=false", f"core.hooksPath={_empty_hooks_dir()}",
                 "credential.helper=", f"credential.helper={CREDENTIAL_HELPER}",
                 "push.followTags=false", f"protocol.file.allow={self.file_protocol}",
                 "core.sshCommand=ssh", "http.proxy=", "core.quotepath=off"]
        return [x for pair in pairs for x in ("-c", pair)]

    def run(self, argv: list[str], cwd=None, timeout: int = 180) -> tuple[int, str]:
        argv = [str(a) for a in argv]
        env = None
        if argv[0] == "git":
            argv = ["git", *self.git_config(), *argv[1:]]
            env = {k: v for k, v in os.environ.items()
                   if not k.startswith(("GIT_", "SSH_ASKPASS"))}  # the helper's shell may set any
            env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
                       GIT_TERMINAL_PROMPT="0")
        try:
            p = subprocess.run(argv, cwd=str(cwd) if cwd else None, env=env,
                               capture_output=True, text=True, encoding="utf-8", errors="replace",
                               timeout=timeout,
                               creationflags=0x08000000 if sys.platform == "win32" else 0)
        except (OSError, subprocess.SubprocessError) as e:
            return 127, f"{type(e).__name__}"
        return p.returncode, (p.stdout or "") + (p.stderr or "")

    def remote_url(self, wt: Path, push: bool) -> str:
        """The URL git would really use, with `pushurl` and every `insteadOf` already applied."""
        code, out = self.run(["git", "-C", wt, "remote", "get-url", *(["--push"] if push else []),
                              "origin"])
        return out.strip() if code == 0 else ""


def slug_of(url: str) -> str:
    m = re.fullmatch(r"(?:https://(?:[^/@]+@)?github\.com/|git@github\.com:|ssh://git@github\.com/)"
                     r"([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+?)(?:\.git)?/?", url.strip())
    return m.group(1) if m else ""


def neutralise_mentions(text: str) -> str:
    """A public PR notifies whoever an `@name` names; a zero-width space after the `@` stops it."""
    return re.sub(r"@(?=\w)", "@​", text)


def _ok(world: World, wt: Path, *args: str) -> str:
    code, out = world.run(["git", "-C", wt, *args])
    if code != 0:
        raise Refused(f"git {args[0]} failed ({out.strip()[-200:]})")
    return out.strip()


def _raw(world: World, wt: Path, *args: str, timeout: int = 180) -> str:
    """Like `_ok` but the output untouched: a file name may end in a space, which strip() eats."""
    code, out = world.run(["git", "-C", wt, *args], timeout=timeout)
    if code != 0:
        raise Refused(f"git {args[0]} failed ({out.strip()[-200:]})")
    return out


def check_asker(paths: Paths, cfg: dict, task: int, doing: str, statuses=("running",)) -> dict:
    """The gates every use of this script shares: an ordinary request of Kevin's, running here.
    Returns the worker's task table."""
    if cfg.get("scope") != "full":
        raise Refused(f"the work laptop only reads; it {doing}")
    tasks = (read_json(paths.state, {}) or {}).get("tasks") or {}
    rec = tasks.get(str(task))
    if not isinstance(rec, dict) or rec.get("status") not in statuses:
        raise Refused("this is not a task the worker is running")
    if rec.get("kind") not in (None, "", "ask") or rec.get("origin") == "schedule":
        raise Refused("only a task Kevin asked for can do this, not a scheduled, workflow or "
                      "memory task")
    return tasks


def check_task(paths: Paths, cfg: dict, task: int) -> str:
    """Who may open a PR; returns the branch the worker's lease holds for this task."""
    tasks = check_asker(paths, cfg, task, "opens no pull requests",
                        ("running", "needs_confirmation"))
    if C.tainted(paths, task, None, tasks):
        raise Refused("this task read content from mail, the web or an untrusted file, so it may "
                      "not publish code; report the branch name and let Kevin open the PR")
    if str(WW.holder(paths)) != str(task):
        raise Refused("this task does not hold the warm worktree (claim it with warm_worktree.py "
                      "claim --branch first); a fresh worktree's branch is reported, not opened")
    branch = (read_json(WW.lease_path(paths), {}) or {}).get("branch") or ""
    if not BRANCH_RE.fullmatch(branch):
        raise Refused("only a feat/ or fix/ branch can be published (never dev, main, integrate/, "
                      "ship/ or up/)")
    return branch


def check_config(world: World, wt: Path) -> None:
    """Refuse a worktree whose own config can run a command or move the credential (review M2)."""
    for scope in ("--local", "--worktree"):
        code, out = world.run(["git", "-C", wt, "config", scope, "--list", "-z"])
        if code != 0:  # --worktree is the same file as --local unless that extension is on
            continue
        for entry in out.split("\0"):
            key = entry.split("\n", 1)[0].strip().lower()
            if key and DANGEROUS_CONFIG_RE.match(key):
                raise Refused(f"the worktree's git config sets {key}, which can run a command or "
                              "redirect the push; Kevin clears it by hand")


def check_checkout(world: World, wt: Path, branch: str) -> None:
    check_config(world, wt)
    if _ok(world, wt, "symbolic-ref", "--short", "HEAD") != branch:
        raise Refused(f"the warm worktree is not on {branch}")
    if _ok(world, wt, "status", "--porcelain"):
        raise Refused("the worktree has uncommitted changes; commit them first so the PR "
                      "holds them")
    for push in (False, True):
        url = world.remote_url(wt, push)
        if slug_of(url) != REPO:
            raise Refused(f"origin is not {REPO} ({'push' if push else 'fetch'} address), so "
                          "nothing was pushed")


def _names(out: str) -> set[str]:
    return {n for n in out.split("\0") if n}


def _github_dir(f: str) -> bool:
    """A path under .github however it is spelled: case, a backslash, NTFS trailing dots, `~1`."""
    first = f.replace("\\", "/").split("/", 1)[0].lower().rstrip(". ")
    return first == ".github" or re.fullmatch(r"github~\d+", first) is not None


def check_content(world: World, wt: Path, sha: str) -> tuple[list[str], list[str]]:
    """(commit subjects, files) of the exact commit `sha` against dev, after the checks every
    published commit passes. Everything is read from `sha`, never from HEAD (review M3), with file
    names NUL-separated and unquoted (review B1: a quoted, octal-escaped name slid past the
    `.github/` and secret-name checks).

    A branch holding a merge commit is refused (review B2, the simpler of the two fixes): `git log
    -p` and `--name-only` print nothing for a merge's own changes, so an evil merge could hide a
    workflow or a key from every check and from Kevin's read-back. Dev is linear here anyway, so
    a PR branch with no merge commits loses nothing. With none, `log -p` shows every added line of
    every commit, which includes a secret a later commit removes; the net diff, also read, is what
    the file list and the key scan lean on for the end state."""
    base = _ok(world, wt, "merge-base", BASE_REF, sha)
    rng = f"{base}..{sha}"
    if _ok(world, wt, "rev-list", "--merges", "--count", rng) != "0":
        raise Refused("the branch holds a merge commit, whose changes the checks cannot see; "
                      "rebase it onto dev so it is plain commits")
    subjects = [s for s in _ok(world, wt, "log", "--format=%s", rng).splitlines() if s]
    if not subjects:
        raise Refused(f"the branch has no commits on top of {BASE}, so there is nothing to open")
    net = _names(_raw(world, wt, "diff", "-z", "--name-only", "--no-ext-diff", "--no-renames",
                      base, sha))
    every = net | _names(_raw(world, wt, "log", "-z", "--name-only", "--format=", "--no-renames",
                              rng))
    files = sorted(net)
    for f in sorted(every):
        if _github_dir(f):
            raise Refused("a change under .github/ runs on GitHub the moment it is pushed; Kevin "
                          f"makes that one by hand ({f})")
        if SECRET_NAME_RE.search(f.replace("\\", "/")):
            raise Refused(f"{f} looks like a secrets file; it must not go to a public repo")
    ignored = _ignored(world, wt, sorted(every))
    if ignored:
        raise Refused(f"{ignored[0]} is a file git ignores (force-added); it must not go to a "
                      "public repo")
    for argv in (["diff", "--no-ext-diff", "--no-textconv", base, sha],
                 ["log", "-p", "--no-ext-diff", "--no-textconv", "--format=", rng]):
        code, patch = world.run(["git", "-C", wt, *argv], timeout=300)
        if code != 0 or len(patch) > DIFF_CAP:
            raise Refused("the branch's diff could not be read or is too large to check")
        for line in patch.splitlines():
            if line.startswith("+") and not line.startswith("+++") and SECRET_TEXT_RE.search(line):
                raise Refused("an added line looks like a key or token; remove it from the "
                              "history before a pull request")
    return subjects, files


def _ignored(world: World, wt: Path, files: list[str]) -> list[str]:
    out: list[str] = []
    for i in range(0, len(files), 100):
        code, text = world.run(["git", "-C", wt, "check-ignore", "--no-index", "--",
                                *files[i:i + 100]])
        if code == 0:
            out += [t for t in text.splitlines() if t.strip()]
    return out


def check_title(title: str) -> str:
    if not title or len(title) > TITLE_MAX or not title.isprintable() or "\n" in title:
        raise Refused(f"the title must be one plain line of at most {TITLE_MAX} characters")
    if S.hidden_chars(title):
        raise Refused("the title holds an invisible character; write it in plain visible text")
    return neutralise_mentions(title)


def compose_body(summary: str) -> str:
    """The pull request body, exactly: Kevin hears all of the summary, and the one constant line
    after it is named in the read-back."""
    return summary + "\n\n---\n" + ATTRIBUTION + "\n"


def read_summary(paths: Paths, task: int, summary_file: str) -> str:
    try:
        f = task_file(summary_file, [paths.task_work(task)], TEXT_FILE_CAP_BYTES)
        text = f.read_text(encoding="utf-8").strip()
    except ValueError as e:
        raise Refused(f"{e}; write the summary into the work folder first") from None
    except (OSError, UnicodeDecodeError):
        raise Refused("the summary file could not be read as text") from None
    if not text:
        raise Refused("the summary file is empty")
    if len(text) > SUMMARY_MAX:
        raise Refused(f"the summary is {len(text)} characters; the whole of it is read to Kevin "
                      f"and published, so at most {SUMMARY_MAX}. Make it shorter")
    hidden = S.hidden_chars(text)  # sessions.py's rule, not a second copy of it
    if hidden:
        raise Refused(f"the summary holds {len(hidden)} invisible or control characters (for "
                      f"example U+{ord(hidden[0]):04X}); write it in plain visible text")
    if SECRET_TEXT_RE.search(text):
        raise Refused("the summary looks like it holds a key or token")
    return neutralise_mentions(text)


def push(world: World, wt: Path, branch: str, sha: str) -> str:
    """Push the commit `sha` that was checked and bound, never whatever HEAD is by now (review
    M3), to up/<branch>, never forced; returns the remote ref name."""
    ref = f"refs/heads/up/{branch}"
    code, out = world.run(["git", "-C", wt, "ls-remote", "origin", ref])
    if code != 0:
        raise Refused("GitHub could not be reached, so nothing was pushed")
    remote = out.split()[0] if out.strip() else ""
    if remote and remote != sha:
        world.run(["git", "-C", wt, "fetch", "-q", "origin", ref])
        code, _ = world.run(["git", "-C", wt, "merge-base", "--is-ancestor", remote, sha])
        if code != 0:
            raise Refused(f"up/{branch} already exists on GitHub with commits this branch does "
                          "not contain; it is never overwritten. Use a new branch name")
    if remote != sha:
        # No `+` in the refspec and no --force: GitHub refuses anything that is not a fast-forward.
        # --no-verify: a pre-push hook in the worktree is helper-writable code.
        code, out = world.run(["git", "-C", wt, "push", "--no-verify", "origin", f"{sha}:{ref}"],
                              timeout=300)
        if code != 0:
            raise Refused(f"the push was refused ({out.strip()[-200:]}); nothing was opened")
    return ref


# ---------------------------------------------------------------------------------- ask and run


def gate(paths: Paths, cfg: dict, task: int, world: World) -> tuple[str, Path, str, list, list]:
    """Every check a published branch passes; (branch, worktree, the commit checked, commit
    subjects, files). The commit is read once here and every later step uses that one."""
    branch = check_task(paths, cfg, task)
    wt = WW.warm_path(paths)
    check_checkout(world, wt, branch)
    _ok(world, wt, "fetch", "-q", "origin", f"+refs/heads/{BASE}:{BASE_REF}")
    sha = _ok(world, wt, "rev-parse", "--verify", "HEAD^{commit}")
    subjects, files = check_content(world, wt, sha)
    return branch, wt, sha, subjects, files


def readback(branch: str, title: str, summary: str, files: list[str]) -> str:
    """The card's question: what Kevin says yes to. The summary is read back WHOLE (it is capped
    at SUMMARY_MAX when read), because the body published is that summary and one fixed line."""
    shown = ", ".join(files[:READBACK_FILES])
    more = f" and {len(files) - READBACK_FILES} more" if len(files) > READBACK_FILES else ""
    return (f'Open a pull request on dev from branch {branch} (published as up/{branch})? '
            f'Title: "{title}". Description, in full: """{summary}""" followed by one fixed '
            f'attribution line. Files changed ({len(files)}): {shown}{more}. '
            "It is not merged or deployed: it waits for review. Open it?")


def ask(paths: Paths, cfg: dict, task: int, title: str, summary_file: str,
        world: World | None = None, now: float | None = None) -> str:
    """Check everything, pin the plan, return the question. Nothing leaves the laptop."""
    world = world or World()
    title = check_title(title)
    branch, _wt, head, _subjects, files = gate(paths, cfg, task, world)
    summary = read_summary(paths, task, summary_file)
    plan = {"task": int(task), "session_id": S.PR_PREFIX + branch, "name": branch,
            "folder": "pull request", "text": readback(branch, title, summary, files),
            "bind": [head, title, compose_body(summary)],
            "at": time.time() if now is None else now}
    plan["sha256"] = S.plan_sha(plan)
    write_json_atomic(S.plan_path(paths, task), plan)
    return plan["text"]


def run(paths: Paths, cfg: dict, task: int, token: str, world: World | None = None,
        now: float | None = None) -> str:
    """Kevin's yes to the pinned plan, then the push and the PR."""
    world = world or World()
    now = time.time() if now is None else now
    if cfg.get("scope") != "full":
        raise Refused("the work laptop only reads; it opens no pull requests")
    try:
        tok_path, tok = find_token(paths, task, token, now, "open_pr_used")
    except TokenRefused as e:
        raise Refused(f"{e}; nothing was opened") from None
    if tok.get("kind") != S.OPEN_PR_KIND or not tok.get("plan_sha") or tok.get("task") != int(task):
        raise Refused("only Kevin's yes to a pull request question can open one; nothing was "
                      "opened")
    parent = tok.get("parent")
    plan = S.pinned_plan(paths, parent if parent is not None else -1)
    if (plan is None or plan["sha256"] != tok["plan_sha"] or "bind" not in plan
            or not str(plan["session_id"]).startswith(S.PR_PREFIX)):
        raise Refused("the pull request changed after Kevin saw it; nothing was opened")
    if plan.get("spent_at"):
        raise Refused("this pull request was already opened once; ask again for a new one")
    branch = plan["name"]
    head, title, body = plan["bind"]
    try:
        # The asking task's lease passes to its follow-up, as ship.py does it.
        WW.take_lease(paths, task, branch=branch)
    except WW.Busy:
        raise Refused("another task holds the warm worktree now; nothing was opened. Ask again "
                      "when it finishes") from None
    if check_task(paths, cfg, task) != branch:
        raise Refused("the worktree's branch is not the one Kevin said yes to; nothing was opened")
    _, wt, sha, subjects, files = gate(paths, cfg, task, world)
    if sha != head:
        raise Refused("the branch changed after Kevin's yes; ask the question again. Nothing was "
                      "opened")
    # From here on things leave the laptop: the yes is spent, even if GitHub then refuses.
    write_json_atomic(tok_path, {**tok, "open_pr_used": True})
    write_json_atomic(S.plan_path(paths, plan["task"]), {**plan, "spent_at": now})
    said = publish(paths, world, task, wt, branch, head, title, body, subjects, files)
    write_json_atomic(S.plan_path(paths, plan["task"]),
                      {**plan, "spent_at": now, "delivered": True})
    return said


def publish(paths: Paths, world: World, task: int, wt: Path, branch: str, sha: str, title: str,
            body: str, subjects: list[str], files: list[str]) -> str:
    work = paths.task_work(task)
    work.mkdir(parents=True, exist_ok=True)
    head_ref = f"up/{branch}"
    code, out = world.run(["gh", "pr", "list", "--repo", REPO, "--head", head_ref, "--base", BASE,
                           "--state", "open", "--json",
                           "number,url,title,headRefName,headRepositoryOwner"], cwd=work)
    try:
        rows = json.loads(out) if code == 0 else []
    except ValueError:
        rows = []
    # `--head` matches the branch NAME, forks included: only our own repo's branch counts (M4).
    mine = [r for r in rows if isinstance(r, dict) and r.get("headRefName") == head_ref
            and str((r.get("headRepositoryOwner") or {}).get("login") or "").lower()
            == REPO.split("/")[0]]
    existing = mine[0] if mine else None
    push(world, wt, branch, sha)
    if existing:
        number, url = existing.get("number"), existing.get("url")
        verb = "Updated the open"
        if existing.get("title") != title:
            verb += (f" (its own title, \"{existing.get('title')}\", and description stay: they "
                     "are not Kevin's approved ones)")
    else:
        body_file = work / ".pr-body.md"
        body_file.write_text(body, encoding="utf-8")
        code, out = world.run(["gh", "pr", "create", "--repo", REPO, "--base", BASE,
                               "--head", head_ref, "--title", title, "--body-file", body_file],
                              cwd=work)
        found = re.search(r"https://github\.com/[^\s]+/pull/(\d+)", out)
        if code != 0 or not found:
            raise Refused(f"the branch is pushed as {head_ref} but the pull request was not "
                          f"opened ({out.strip()[-200:]})")
        url, number, verb = found.group(0), found.group(1), "Opened"
    shown = files[:FILES_SHOWN] + ([f"... and {len(files) - FILES_SHOWN} more"]
                                   if len(files) > FILES_SHOWN else [])
    return "\n".join([
        f"{verb} PR #{number}: {url}",
        f"Branch {head_ref} into {BASE}. It is NOT merged and NOT deployed: it waits for review.",
        f"Commits ({len(subjects)}): " + "; ".join(subjects[:10]),
        f"Files changed ({len(files)}): " + ", ".join(shown)])


# ---------------------------------------------------------------------------------- ticket


def _shown(text: str) -> str:
    """Text for a helper: newlines and tabs kept, other control characters dropped."""
    return "".join(c for c in text if c in "\n\t" or c.isprintable())


def read_ticket(paths: Paths, cfg: dict, task: int, number, world: World | None = None) -> str:
    """Title and body of one issue Kevin's own account wrote, bounded. Nothing else of GitHub:
    no comments, no other repo, no other author, no pull request."""
    world = world or World()
    check_asker(paths, cfg, task, "reads no tickets")
    if (isinstance(number, bool) or not isinstance(number, int)
            or not 0 < number < TICKET_NUMBER_MAX):
        raise Refused("the ticket number must be a plain positive number")
    code, out = world.run(["gh", "api", "user"])
    try:
        me = str(json.loads(out)["login"]).strip().lower() if code == 0 else ""
    except (ValueError, KeyError, TypeError):
        me = ""
    if not me:
        raise Refused("gh could not say which GitHub account this worker is signed in as, so no "
                      "ticket is read")
    code, out = world.run(["gh", "api", f"repos/{REPO}/issues/{number}"])
    try:
        data = json.loads(out) if code == 0 else None
    except ValueError:
        data = None
    if not isinstance(data, dict):
        raise Refused(f"ticket {number} could not be read from {REPO}")
    if "pull_request" in data:
        raise Refused(f"#{number} is a pull request, not a ticket; it is not read")
    author = str((data.get("user") or {}).get("login") or "").strip().lower()
    if not author or author != me:
        raise Refused(f"ticket {number} was not written by Kevin's account, so it is not read "
                      "(text other people wrote is never taken into a task)")
    title = _shown(str(data.get("title") or "")).replace("\n", " ").strip()
    if len(title) > TICKET_TITLE_MAX:
        title = title[:TICKET_TITLE_MAX] + "... (title cut)"
    body = _shown(str(data.get("body") or "")).strip()
    cut = ""
    if len(body) > TICKET_BODY_MAX:
        cut = f"\n[... cut: {len(body) - TICKET_BODY_MAX} more characters not shown]"
        body = body[:TICKET_BODY_MAX]
    return f"Ticket #{number} ({data.get('state') or 'unknown'}): {title}\n---\n{body}{cut}"


# ---------------------------------------------------------------------------------- main


def parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(prog="open_pr.py", allow_abbrev=False,
                                 description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("ticket", allow_abbrev=False)
    add_task_arg(p)
    p.add_argument("--number", type=int, required=True)
    p = sub.add_parser("ask", allow_abbrev=False)
    add_task_arg(p)
    p.add_argument("--title", required=True)
    p.add_argument("--summary-file", required=True)
    p = sub.add_parser("run", allow_abbrev=False)
    add_task_arg(p)
    p.add_argument("--token", required=True)
    return ap


def main(argv: list[str] | None = None, paths: Paths | None = None,
         world: World | None = None) -> int:
    a = parser().parse_args(sys.argv[1:] if argv is None else argv)
    paths = paths or Paths()
    cfg = load_config(paths)
    try:
        if a.cmd == "ticket":
            print(read_ticket(paths, cfg, a.task, a.number, world))
        elif a.cmd == "ask":
            q = ask(paths, cfg, a.task, a.title, a.summary_file, world)
            print("Question for Kevin (report it with --status needs_confirmation --question; the "
                  "worker puts the exact read-back on his card, and nothing is pushed until he "
                  "says yes):")
            print(q)
        else:
            print(run(paths, cfg, a.task, a.token, world))
    except Refused as e:
        print(f"Not done: {e}.")
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
