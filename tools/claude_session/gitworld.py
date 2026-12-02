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
# Repo-config keys that run a command or redirect where the credential goes: such a worktree is
# refused outright (the -c overrides below are a second wall, not the first).
DANGEROUS_CONFIG_RE = re.compile(
    r"^(include\.|includeif\.|alias\.|filter\.|credential\.|http\.|url\.|uploadpack\.|receive\."
    r"|diff\.external|diff\..*\.(command|textconv)|merge\..*\.driver"
    r"|core\.(fsmonitor|hookspath|sshcommand|pager|askpass|editor|gitproxy)"
    r"|remote\..*\.(pushurl|push|mirror|proxy|receivepack|uploadpack|vcs)$)")


_FALLBACK_SAFE: list[Path] = []
# System-config keys carried over when the system file itself is switched off. Without them git
# reads this machine's checkout as changed (core.autocrlf), cannot make symlinks, and picks the
# wrong TLS backend; the system file is writable only by an administrator, so it is trusted. Any
# other system key (the lfs filters, the diff textconv) is dropped on purpose.
SYSTEM_KEYS_KEPT = ("core.autocrlf", "core.symlinks", "core.longpaths", "http.sslbackend")
_SYSTEM_PAIRS: list[str] = []


def _scrubbed_env() -> dict:
    """This process's environment without anything the helper's shell could use to steer git or
    an askpass program (`GIT_DIR`, `GIT_CONFIG_*`, `GIT_SSH_COMMAND`, ...)."""
    return {k: v for k, v in os.environ.items() if not k.startswith(("GIT_", "SSH_ASKPASS"))}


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
                 "core.sshCommand=ssh", "http.proxy=", "core.quotepath=off"]
        return [x for pair in pairs for x in ("-c", pair)]

    def run(self, argv: list[str], cwd=None, timeout: int = 180) -> tuple[int, str]:
        argv = [str(a) for a in argv]
        env = None
        if argv[0] == "git":
            argv = ["git", *self.git_config(), *argv[1:]]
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
