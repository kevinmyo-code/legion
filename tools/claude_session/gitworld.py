"""The one place the PR script talks to git: a World that runs every git command with the
helper-writable repo's own config defeated (worker-open-pr review M2). Split out of open_pr.py,
which grew past 600 lines. Stdlib only; imported by open_pr.py after its import-path guard."""
from __future__ import annotations

import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

# What the worker's git is told, whatever the helper wrote into the repo's own config (review M2).
# Git for Windows' own helper: gh's token never goes through git, only the push does.
CREDENTIAL_HELPER = "manager"
# Repo and worktree config is an ALLOWLIST (worker-open-pr review r2: a denylist missed
# gpg.program + log.showSignature, which ran a helper-chosen program inside `git log`). A key
# outside this set refuses the worktree; matched on the lower-cased key. The core, remote, branch
# and extensions keys are what `git clone` / `worktree add` write; user.* and commit.gpgsign are
# what commits need (open_pr never commits, and -c forces gpgSign off); autocrlf, safecrlf,
# longpaths, fscache and untrackedcache are harmless checkout-shape keys a Windows checkout may
# carry. UNVERIFIED against the live warm worktree (not read): an extra key there refuses until
# Kevin clears it or it is added here.
# Nothing here can run a program, redirect a transport or change what a ref means.
# An EXTRA REMOTE (remote.backup.url, ...) is refused on purpose (r3 m2): nothing in
# warm_worktree.py uses a remote but origin. The warm worktree shares the config of the repo it
# was `worktree add`ed from, so the live repo must carry none; the worker-update step checks it.
SAFE_CONFIG_RE = re.compile(
    r"^(core\.(repositoryformatversion|filemode|bare|logallrefupdates|symlinks|ignorecase"
    r"|precomposeunicode|autocrlf|safecrlf|longpaths|fscache|untrackedcache)"
    r"|remote\.origin\.(url|fetch)"
    r"|branch\..+\.(remote|merge)"
    r"|extensions\.worktreeconfig"
    r"|commit\.gpgsign|user\.(name|email))$")


_FALLBACK_SAFE: list[Path] = []
# System-config keys carried over when the system file itself is switched off. Without them git
# reads this machine's checkout as changed (core.autocrlf), cannot make symlinks, and picks the
# wrong TLS backend; the system file is writable only by an administrator, so it is trusted. Any
# other system key (the lfs filters, the diff textconv) is dropped on purpose.
SYSTEM_KEYS_KEPT = ("core.autocrlf", "core.symlinks", "core.longpaths", "http.sslbackend")
_SYSTEM_PAIRS: list[str] = []


def _gh_config_dir(env: dict) -> str:
    """Where gh keeps its login: the worker's own value if set, else gh's default location."""
    if env.get("GH_CONFIG_DIR"):
        return env["GH_CONFIG_DIR"]
    if sys.platform == "win32" and env.get("APPDATA"):
        return str(Path(env["APPDATA"]) / "GitHub CLI")
    return str(Path(env.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "gh")


def _scrubbed_env() -> dict:
    """This process's environment (the WORKER's, not a helper's shell: a helper runs as its own
    process and cannot set variables here, only write files) with every GIT_* and GH_* and
    SSH_ASKPASS dropped, then PATH, HOME and GH_CONFIG_DIR set explicitly and replace objects
    switched off. So what can still reach git or gh from outside is: the files in the repo (the
    allowlisted config, hooks are off), the system PATH, and gh's login folder. A helper cannot
    set an environment variable for the worker's process."""
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(("GIT_", "GH_", "SSH_ASKPASS"))}
    env["PATH"] = os.environ.get("PATH", os.defpath)
    env["HOME"] = os.environ.get("HOME") or os.environ.get("USERPROFILE") or str(Path.home())
    env["GH_CONFIG_DIR"] = _gh_config_dir(os.environ)
    env["GIT_NO_REPLACE_OBJECTS"] = "1"  # review r2 B1: `git replace` hid a commit from every check
    return env


def nested_git(wt: Path) -> str | None:
    """The first `.git` (file or folder, any case, any depth, NTFS short name too) under `wt`
    other than its own, as a path relative to it; None when there is none (review r3 B1). A
    gitlink with a repo behind it makes `git status` read THAT repo's config, so a `filter.x.clean`
    there runs a program. No git runs here. Cost: one walk of the tree, build outputs included
    (a nested repo can hide in one)."""
    root = Path(wt)
    for dirpath, dirs, files in os.walk(root):
        top = Path(dirpath) == root
        if top and ".git" in dirs:
            dirs.remove(".git")  # the worktree's own repo folder (a linked worktree has a file)
        for name in (*dirs, *files):
            if name.lower().rstrip(". ") in (".git", "git~1") and not (top and name == ".git"):
                return Path(dirpath, name).relative_to(root).as_posix()
    return None


class Refused(Exception):
    """Nothing was pushed, opened or claimed. The message says why, in words, for the helper's
    summary. Lives here so open_pr.py and warm_worktree.py share one set of checks (r4)."""


def _out(world: "World", wt: Path, *args: str) -> str:
    code, out = world.run(["git", "-C", wt, *args])
    if code != 0:
        raise Refused(f"git {args[0]} failed ({out.strip()[-200:]})")
    return out.strip()


def check_config(world: World, wt: Path) -> None:
    """Refuse a repo or worktree whose own config can run a command or move the credential
    (review M2, r4). `wt` is any folder of the repo: a linked worktree shares its config."""
    for scope in ("--local", "--worktree"):
        code, out = world.run(["git", "-C", wt, "config", scope, "--list", "-z"])
        if code != 0:  # --worktree is the same file as --local unless that extension is on
            continue
        for entry in out.split("\0"):
            key = entry.split("\n", 1)[0].strip().lower()
            if key and not SAFE_CONFIG_RE.match(key):
                raise Refused(f"the worktree's git config sets {key}, which is not on the short "
                              "list of keys that cannot run a command or redirect the push; "
                              "Kevin clears it by hand")
    # review r2 B1: `git replace` swaps a commit's content for every check while the real object
    # is still what gets pushed, so any replace ref (or a grafts file) refuses the worktree.
    if _out(world, wt, "for-each-ref", "--count=1", "--format=%(refname)", "refs/replace/"):
        raise Refused("the repo holds a replace ref (refs/replace/), which can hide a commit from "
                      "every check; Kevin clears it by hand")
    grafts = _out(world, wt, "rev-parse", "--path-format=absolute", "--git-path", "info/grafts")
    if grafts and Path(grafts).exists():
        raise Refused("the repo holds info/grafts, which can hide a commit from every check")


def check_no_nested_git(wt: Path) -> None:
    """Refuse a worktree holding a repository of its own (review r3 B1): `git status` reads a
    nested repo's config, which `check_config` never sees. Files only, so it goes first."""
    bad = nested_git(wt)
    if bad:
        raise Refused(f"{bad} is a repository inside the worktree, whose own config git would "
                      "read; Kevin clears it by hand")


def check_worktree(world: "World", wt: Path) -> None:
    """Everything that must hold before ANY git command runs in `wt` (r4): no nested repo (files
    only, so first), then the config allowlist. open_pr and warm_worktree both call this."""
    check_no_nested_git(wt)
    check_config(world, wt)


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
    # A folder no helper can write (the worker's own root): where gh runs, where the PR body file
    # is written and where the empty hooks folder lives. open_pr.py sets it from `Paths`. A helper
    # that can write any of the three could swap what gh reads or drop a hook between a check and
    # its use. Unset (tests, a bare World) it falls back to a temp folder, which is NOT safe.
    safe_dir: Path | None = None

    def safe(self) -> Path:
        """The folder above, made if need be."""
        if self.safe_dir is not None:
            d = Path(self.safe_dir)
        else:
            if not _FALLBACK_SAFE:
                _FALLBACK_SAFE.append(Path(tempfile.mkdtemp(prefix="legion-open-pr-")))
            d = _FALLBACK_SAFE[0]
        (d / "nohooks").mkdir(parents=True, exist_ok=True)
        return d

    def git_config(self) -> list[str]:
        if not _SYSTEM_PAIRS:  # read once, from the administrator-owned file, never the repo's
            try:
                out = subprocess.run(["git", "config", "--system", "--list"], text=True,
                                     capture_output=True, errors="replace", timeout=30,
                                     env=_scrubbed_env()).stdout
            except (OSError, subprocess.SubprocessError):
                out = ""
            _SYSTEM_PAIRS.extend(line for line in out.splitlines()
                                 if line.split("=", 1)[0].lower() in SYSTEM_KEYS_KEPT)
        hooks = self.safe() / "nohooks"
        pairs = [*_SYSTEM_PAIRS, "core.fsmonitor=false", f"core.hooksPath={hooks}",
                 "credential.helper=", f"credential.helper={CREDENTIAL_HELPER}",
                 "push.followTags=false", f"protocol.file.allow={self.file_protocol}",
                 "core.sshCommand=ssh", "http.proxy=", "core.quotepath=off",
                 # a signed commit must not run a helper-chosen program inside `git log` (r2 B2)
                 "gpg.program=gpg", "gpg.ssh.program=ssh-keygen", "log.showSignature=false",
                 "push.gpgSign=false", "commit.gpgSign=false", "core.pager=cat",
                 "pager.log=false", "pager.diff=false", "pager.status=false",
                 "ssh.variant=ssh", "protocol.ext.allow=never",
                 # defence in depth (r3): no command here recurses into a submodule
                 "fetch.recurseSubmodules=false", "push.recurseSubmodules=no",
                 "submodule.recurse=false"]
        return [x for pair in pairs for x in ("-c", pair)]

    def run(self, argv: list[str], cwd=None, timeout: int = 180) -> tuple[int, str]:
        argv = [str(a) for a in argv]
        env = None
        if argv[0] == "git":
            argv = ["git", "--no-replace-objects", *self.git_config(), *argv[1:]]
        if argv[0] in ("git", "gh"):
            # gh shells out to git itself (status, remote, config) in its own folder, so it gets
            # the same scrubbed environment and never runs in a folder the helper can write.
            env = _scrubbed_env()
            env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
                       GIT_TERMINAL_PROMPT="0")
        if argv[0] == "gh":
            cwd = self.safe()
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
