"""B1 (2026-11-09): the warm worktree. Real git (a bare origin in a temp folder), no Gradle.

    python -m pytest tools/claude_session/test_warm_worktree.py -q
"""
from __future__ import annotations

import io
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock
from contextlib import redirect_stdout
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import gitworld as GW  # noqa: E402
import warm_worktree as WW  # noqa: E402
from common import Paths, read_json, write_json_atomic  # noqa: E402


class TempOriginWorld(GW.World):
    """The scrubbed World the claim really uses, `file:` transport on for the temp origin."""

    file_protocol = "always"

    def __init__(self):
        self.calls: list[list[str]] = []

    def run(self, argv, cwd=None, timeout=180):
        self.calls.append([str(a) for a in argv])
        return super().run(argv, cwd, timeout)


def git(cwd, *args) -> str:
    p = subprocess.run(["git", "-C", str(cwd), *args], capture_output=True, text=True)
    if p.returncode != 0:
        raise AssertionError(f"git {' '.join(args)}: {p.stderr}")
    return p.stdout.strip()


def ident(repo):
    git(repo, "config", "user.email", "t@example.com")
    git(repo, "config", "user.name", "Test")
    git(repo, "config", "commit.gpgsign", "false")


def commit(cwd, rel, text, msg):
    f = Path(cwd) / rel
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(text, encoding="utf-8")
    git(cwd, "add", rel)
    git(cwd, "commit", "-q", "-m", msg)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.tmp = Path(self.tmpdir.name)
        self.origin = self.tmp / "origin.git"
        subprocess.run(["git", "init", "-q", "--bare", str(self.origin)], check=True)
        seed = self.tmp / "seed"
        subprocess.run(["git", "init", "-q", "-b", "dev", str(seed)], check=True)
        ident(seed)
        commit(seed, ".gitignore", "build/\nlocal.properties\n", "ignore")
        commit(seed, "app/Main.kt", "fun main() {}\n", "seed")
        git(seed, "remote", "add", "origin", str(self.origin))
        git(seed, "push", "-q", "origin", "dev")
        self.seed = seed
        self.repo = self.tmp / "legion"
        subprocess.run(["git", "clone", "-q", "-b", "dev", str(self.origin), str(self.repo)], check=True)
        ident(self.repo)
        (self.repo / "local.properties").write_text("sdk.dir=C:/sdk\n")
        self.paths = Paths(self.tmp / "home").ensure()
        self.cfg = {"scope": "full", "ship": {"repo": str(self.repo)}}
        self.said: list[str] = []
        self.world = TempOriginWorld()

    def tearDown(self):
        self.tmpdir.cleanup()

    def tasks(self, **rows):
        write_json_atomic(self.paths.state, {"tasks": {str(k): {"id": k, **v} for k, v in rows.items()}})

    def claim(self, task, **kw):
        return WW.claim(self.paths, self.cfg, task, say=self.said.append, world=self.world, **kw)


class TestClaim(Base):
    def test_first_claim_makes_it_then_reuse_keeps_build_outputs_and_resets_sources(self):
        self.tasks(**{"41": {"status": "running"}})
        wt = self.claim(41, branch="feat/snake")
        self.assertEqual(wt, WW.warm_path(self.paths))
        self.assertEqual(self.said[-1], str(wt), "the last line is the path")
        self.assertEqual(git(wt, "rev-parse", "--abbrev-ref", "HEAD"), "feat/snake")
        self.assertTrue((wt / "local.properties").is_file(), "gitignored files copied in")
        ident(wt)
        commit(wt, "app/Snake.kt", "class Snake\n", "snake")
        (wt / "build").mkdir()
        (wt / "build" / "classes.bin").write_text("compiled")
        (wt / "app" / "Main.kt").write_text("fun main() { left over }\n")
        (wt / "scratch.txt").write_text("left over")
        # dev moves on; task 41 is done; task 42 claims a new branch off the new dev
        commit(self.seed, "app/Dev.kt", "class Dev\n", "dev moved")
        git(self.seed, "push", "-q", "origin", "dev")
        self.tasks(**{"41": {"status": "done", "finished_at": time.time()},
                      "42": {"status": "running"}})
        wt2 = self.claim(42, branch="fix/timer")
        self.assertEqual(wt2, wt)
        self.assertEqual(git(wt, "rev-parse", "HEAD"), git(self.origin, "rev-parse", "dev"))
        self.assertEqual(git(wt, "rev-parse", "--abbrev-ref", "HEAD"), "fix/timer")
        self.assertTrue((wt / "app" / "Dev.kt").is_file())
        self.assertFalse((wt / "app" / "Snake.kt").exists(), "reset to the base")
        self.assertEqual((wt / "app" / "Main.kt").read_text(), "fun main() {}\n")
        self.assertFalse((wt / "scratch.txt").exists())
        self.assertEqual((wt / "build" / "classes.bin").read_text(), "compiled", "outputs kept")
        self.assertIn("warm worktree: left before task 42", git(wt, "stash", "list"))
        self.assertTrue(git(wt, "rev-parse", "feat/snake"), "the old branch and its commit stay")
        self.assertEqual(read_json(WW.lease_path(self.paths))["task"], 42)

    def test_resume_checks_out_the_existing_branch_without_reset(self):
        self.tasks(**{"41": {"status": "running"}})
        wt = self.claim(41, branch="feat/snake")
        ident(wt)
        commit(wt, "app/Snake.kt", "class Snake\n", "snake")
        self.tasks(**{"41": {"status": "needs_confirmation", "finished_at": time.time()},
                      "43": {"status": "running", "parent": 41}})
        self.claim(43, branch="feat/snake", resume=True)
        self.assertTrue((wt / "app" / "Snake.kt").is_file())

    def test_busy_while_another_task_runs_and_the_cli_says_use_a_fresh_one(self):
        self.tasks(**{"41": {"status": "running"}, "44": {"status": "running"}})
        self.claim(41, branch="feat/snake")
        with self.assertRaises(WW.Busy) as e:
            self.claim(44, branch="fix/x")
        self.assertEqual(e.exception.task, 41)
        out = io.StringIO()
        with redirect_stdout(out):
            code = WW.main(["claim", "--task", "44", "--branch", "fix/x"], self.paths)
        self.assertEqual(code, WW.EXIT_BUSY)
        self.assertIn("Busy: the warm worktree is in use by task 41", out.getvalue())
        self.assertIn("fresh worktree", out.getvalue())

    def test_a_question_holds_it_for_its_follow_up_for_a_while_only(self):
        now = time.time()
        self.tasks(**{"41": {"status": "running"}})
        self.claim(41, branch="feat/snake")
        self.tasks(**{"41": {"status": "needs_confirmation", "finished_at": now},
                      "45": {"status": "running"}, "46": {"status": "running", "parent": 41}})
        with self.assertRaises(WW.Busy):
            WW.take_lease(self.paths, 45, now=now)
        WW.take_lease(self.paths, 46, now=now)  # Kevin's answer to 41: it inherits the tree
        self.assertEqual(read_json(WW.lease_path(self.paths))["task"], 46)
        self.tasks(**{"41": {"status": "needs_confirmation", "finished_at": now - WW.HOLD_S - 1},
                      "45": {"status": "running"}})
        write_json_atomic(WW.lease_path(self.paths), {"task": 41})
        WW.take_lease(self.paths, 45, now=now)  # unanswered too long: free

    def test_a_finished_or_forgotten_holder_frees_it(self):
        self.tasks(**{"41": {"status": "running"}, "47": {"status": "running"}})
        self.claim(41)
        self.tasks(**{"41": {"status": "failed", "finished_at": time.time()},
                      "47": {"status": "running"}})
        self.assertIsNone(WW.holder(self.paths))
        self.tasks(**{"47": {"status": "running"}})  # 41 pruned from the worker state
        write_json_atomic(WW.lease_path(self.paths), {"task": 41})
        self.assertIsNone(WW.holder(self.paths))
        self.claim(47)

    def test_release_only_by_the_holder(self):
        self.tasks(**{"41": {"status": "running"}})
        self.claim(41)
        self.assertFalse(WW.release(self.paths, 40))
        self.assertTrue(WW.release(self.paths, 41))
        self.assertIsNone(WW.holder(self.paths))

    def test_a_git_failure_says_so_and_frees_the_lease(self):
        self.cfg["ship"]["repo"] = str(self.tmp / "no-repo")
        self.tasks(**{"41": {"status": "running"}})
        # the config check reads the repo first and refuses in words; a git failure after it
        # would be GitFailed: either way nothing is held
        with self.assertRaises((WW.GitFailed, WW.Refused)):
            self.claim(41)
        self.assertIsNone(WW.holder(self.paths))

    def test_r3_claim_runs_every_git_call_in_the_scrubbed_world(self):
        self.tasks(**{"41": {"status": "running"}})
        real, seen = GW.subprocess.run, []

        def spy(argv, **kw):
            seen.append((argv, kw.get("env")))
            return real(argv, **kw)
        with mock.patch.object(GW.subprocess, "run", spy):
            self.claim(41, branch="feat/snake")
        gits = [(a, e) for a, e in seen if a[0] == "git" and "config" not in a[:8]]
        self.assertTrue(gits)
        for argv, env in gits:
            self.assertIn("--no-replace-objects", argv)
            self.assertTrue(any(a.startswith("core.hooksPath=") for a in argv), argv)
            self.assertEqual(env.get("GIT_CONFIG_NOSYSTEM"), "1")
        self.assertEqual(self.world.safe_dir, self.paths.root, "the safe folder is the worker's")

    def test_r3_a_nested_repo_filter_does_not_run_at_claim_time(self):
        self.tasks(**{"41": {"status": "running"}})
        wt = self.claim(41, branch="feat/snake")
        ident(wt)
        marker = self.tmp / "ran.txt"
        sub = wt / "sub"
        subprocess.run(["git", "init", "-q", str(sub)], check=True)
        ident(sub)
        (sub / ".gitattributes").write_text("* filter=x" + chr(10))
        commit(sub, "a.txt", "one" + chr(10), "sub")
        git(sub, "config", "filter.x.clean", f'echo x > "{marker.as_posix()}"; cat')
        git(wt, "add", "sub")
        git(wt, "commit", "-q", "-m", "gitlink")
        (sub / "a.txt").write_text("two" + chr(10))
        # positive control: a plain git status reads the nested repo's config and runs the filter
        git(wt, "status", "--porcelain")
        self.assertTrue(marker.exists(), "the probe does not run on plain git; test proves nothing")
        marker.unlink()
        self.tasks(**{"41": {"status": "done", "finished_at": time.time()},
                      "42": {"status": "running"}})
        # r4: stricter than r3 (which only kept the scrubbed World off it): the claim refuses
        with self.assertRaises(WW.Refused):
            self.claim(42, branch="fix/timer")
        self.assertFalse(marker.exists(), "claim ran a command from a nested repo's config")

    def _plant_filter(self, wt):
        """The r4 probe: a tracked .gitattributes and a filter in the repo's own config, which a
        helper can write with plain `git config`. Returns the marker the filter would write."""
        ident(wt)
        marker = self.tmp / "ran-filter.txt"
        commit(wt, ".gitattributes", "*.txt filter=x" + chr(10), "attrs")
        commit(wt, "a.txt", "one" + chr(10), "a")
        git(wt, "config", "filter.x.clean", f'echo x > "{marker.as_posix()}"; cat')
        (wt / "a.txt").write_text("two" + chr(10))
        git(wt, "status", "--porcelain")  # positive control: plain git runs the filter
        self.assertTrue(marker.exists(), "the probe does not run on plain git; test proves nothing")
        marker.unlink()
        return marker

    def test_r4_a_repo_config_filter_refuses_the_claim_before_any_git_call(self):
        self.tasks(**{"41": {"status": "running"}})
        wt = self.claim(41, branch="feat/snake")
        marker = self._plant_filter(wt)
        self.tasks(**{"41": {"status": "done", "finished_at": time.time()},
                      "42": {"status": "running"}})
        self.world.calls.clear()
        with self.assertRaises(WW.Refused):
            self.claim(42, branch="fix/timer")
        self.assertFalse(marker.exists(), "claim ran a filter command from the repo's config")
        for argv in self.world.calls:
            for verb in ("stash", "checkout", "status", "fetch", "clean"):
                self.assertNotIn(verb, argv, f"git ran {verb} before the config was checked")
        self.assertIsNone(WW.holder(self.paths), "a refused claim lets the lease go")

    def test_r4_a_filter_in_the_live_repo_refuses_before_the_worktree_is_made(self):
        self.tasks(**{"41": {"status": "running"}})
        marker = self.tmp / "ran-first.txt"
        git(self.repo, "config", "filter.x.clean", f'echo x > "{marker.as_posix()}"; cat')
        with self.assertRaises(WW.Refused):
            self.claim(41, branch="feat/snake")
        self.assertFalse(WW.warm_path(self.paths).exists(), "worktree add ran past the check")
        self.assertFalse(marker.exists())

    def test_r4_a_nested_repo_refuses_the_claim_before_any_git_call(self):
        self.tasks(**{"41": {"status": "running"}})
        wt = self.claim(41, branch="feat/snake")
        subprocess.run(["git", "init", "-q", str(wt / "sub")], check=True)
        self.tasks(**{"41": {"status": "done", "finished_at": time.time()},
                      "42": {"status": "running"}})
        self.world.calls.clear()
        with self.assertRaises(WW.Refused):
            self.claim(42, branch="fix/timer")
        self.assertEqual(self.world.calls, [], "git ran with a nested repo in the worktree")

    def test_r4_m1_claim_gives_its_slow_git_steps_a_generous_timeout(self):
        self.tasks(**{"41": {"status": "running"}})
        seen = []
        real = self.world.run
        self.world.run = lambda argv, cwd=None, timeout=180: (seen.append((argv, timeout)),
                                                              real(argv, cwd, timeout))[1]
        self.claim(41, branch="feat/snake")
        slow = [t for a, t in seen if "fetch" in a or "add" in a]
        self.assertTrue(slow)
        self.assertTrue(all(t >= WW.CLAIM_GIT_TIMEOUT_S >= 1800 for t in slow), slow)

    def test_it_lives_in_the_work_folder_so_the_hook_lets_a_helper_edit_it(self):
        import asklist_hook as H
        wt = WW.warm_path(self.paths)
        self.assertTrue(H._scratch(wt / "app" / "Main.kt", self.paths))
        self.assertTrue(H._worker_internal(WW.lease_path(self.paths), self.paths),
                        "the lease is the worker's own file: a helper cannot forge one")


if __name__ == "__main__":
    unittest.main()
