"""Issue 550: open_pr.py (push the task's own branch to up/<branch>, open a PR, never merge) and its
place in the ask-list hook. Real git (a bare origin in a temp folder, as test_warm_worktree.py);
gh and the GitHub address are fakes, so nothing reaches GitHub.

    python -m pytest tools/claude_session/test_open_pr.py -q
"""
from __future__ import annotations

import json
import subprocess
import sys
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import containment as C  # noqa: E402
import open_pr as OP  # noqa: E402
import test_asklist_hook as TH  # noqa: E402
import warm_worktree as WW  # noqa: E402
from common import Paths, write_json_atomic  # noqa: E402
from test_warm_worktree import Base as GitBase  # noqa: E402
from test_warm_worktree import commit, git, ident  # noqa: E402

GOOD_URL = "https://github.com/kevinmyo-code/legion.git"


class FakeWorld(OP.World):
    """Real git against the temp origin; GitHub's address and gh are scripted and logged."""

    def __init__(self):
        self.url = GOOD_URL
        self.gh: list[list[str]] = []
        self.open_prs: list[dict] = []
        self.created_body = ""
        self.git_calls: list[list[str]] = []

    def remote_url(self, wt, push):
        return self.url

    def run(self, argv, cwd=None, timeout=180):
        argv = [str(a) for a in argv]
        if argv[0] == "gh":
            self.gh.append(argv)
            if argv[2] == "list":
                return 0, json.dumps(self.open_prs)
            if argv[2] == "create":
                body = Path(argv[argv.index("--body-file") + 1])
                self.created_body = body.read_text(encoding="utf-8")
                return 0, "https://github.com/kevinmyo-code/legion/pull/77\n"
            return 1, "unexpected gh call"
        self.git_calls.append(argv)
        return super().run(argv, cwd, timeout)


class OpenPrBase(GitBase):
    def setUp(self):
        super().setUp()
        write_json_atomic(self.paths.state, {"tasks": {"41": {"id": 41, "status": "running"}}})
        self.wt = self.claim(41, branch="fix/thing")
        ident(self.wt)
        commit(self.wt, "app/Thing.kt", "class Thing\n", "Add Thing")
        self.work = self.paths.task_work(41)
        self.work.mkdir(parents=True, exist_ok=True)
        self.summary = self.work / "pr.md"
        self.summary.write_text("Adds Thing. Ping @someone about it.", encoding="utf-8")
        self.world = FakeWorld()

    def open(self, title="Add Thing", task=41, **kw):
        return OP.open_pr(self.paths, self.cfg, task, title, str(self.summary), self.world, **kw)

    def remote_refs(self):
        return git(self.origin, "for-each-ref", "--format=%(refname)").splitlines()

    def assertRefused(self, why=None, **kw):
        with self.assertRaises(OP.Refused) as e:
            self.open(**kw)
        if why:
            self.assertIn(why, str(e.exception))
        self.assertNotIn("refs/heads/up/fix/thing", self.remote_refs(), "nothing was pushed")
        self.assertEqual([c for c in self.world.gh if c[2] == "create"], [])


class TestHappyPath(OpenPrBase):
    def test_pushes_the_leased_branch_to_up_and_opens_a_pr_against_dev(self):
        said = self.open()
        self.assertIn("Opened PR #77: https://github.com/kevinmyo-code/legion/pull/77", said)
        self.assertIn("NOT merged and NOT deployed", said)
        self.assertIn("app/Thing.kt", said)
        self.assertEqual(git(self.origin, "rev-parse", "refs/heads/up/fix/thing"),
                         git(self.wt, "rev-parse", "HEAD"))
        (create,) = [c for c in self.world.gh if c[2] == "create"]
        for want in (["--repo", "kevinmyo-code/legion"], ["--base", "dev"],
                     ["--head", "up/fix/thing"], ["--title", "Add Thing"]):
            i = create.index(want[0])
            self.assertEqual(create[i:i + 2], want)
        self.assertTrue(self.world.created_body.rstrip().endswith(OP.ATTRIBUTION))
        self.assertIn("@\u200bsomeone", self.world.created_body, "a mention does not notify")

    def test_never_forces_and_never_merges(self):
        self.open()
        pushes = [c for c in self.world.git_calls if "push" in c]
        self.assertEqual(len(pushes), 1)
        self.assertFalse([a for a in pushes[0] if a.startswith("--force") or a.startswith("+")
                          or a == "-f"])
        self.assertTrue(pushes[0][-1].endswith(":refs/heads/up/fix/thing"))
        self.assertEqual([c[2] for c in self.world.gh], ["list", "create"])
        self.assertNotIn("dev", [c[-1].split(":")[-1].replace("refs/heads/", "") for c in pushes])

    def test_a_pr_already_open_for_the_branch_is_reused_not_duplicated(self):
        url = "https://github.com/kevinmyo-code/legion/pull/9"
        self.world.open_prs = [{"number": 9, "url": url}]
        said = self.open()
        self.assertIn("PR #9", said)
        self.assertEqual([c[2] for c in self.world.gh], ["list"])
        self.assertIn("refs/heads/up/fix/thing", self.remote_refs())

    def test_a_repeat_with_nothing_new_pushes_nothing_twice(self):
        self.open()
        self.world.git_calls.clear()
        self.open()
        self.assertEqual([c for c in self.world.git_calls if "push" in c], [])

    def test_a_remote_branch_this_one_extends_is_a_fast_forward(self):
        self.open()
        commit(self.wt, "app/More.kt", "class More\n", "More")
        self.open()
        self.assertEqual(git(self.origin, "rev-parse", "refs/heads/up/fix/thing"),
                         git(self.wt, "rev-parse", "HEAD"))


class TestRefusals(OpenPrBase):
    def lease(self, branch):
        write_json_atomic(WW.lease_path(self.paths),
                          {"task": 41, "branch": branch, "at": time.time()})

    def test_a_protected_or_oddly_shaped_branch_is_never_pushed(self):
        for b in ("dev", "main", "integrate/land-1", "ship/x", "up/fix/thing", "feat/../x",
                  "fix/UPPER", "refs/heads/fix/x", "", None):
            with self.subTest(branch=b):
                self.lease(b)
                self.assertRefused()

    def test_a_branch_the_task_does_not_hold_is_refused(self):
        write_json_atomic(self.paths.state, {"tasks": {
            "41": {"id": 41, "status": "running"}, "42": {"id": 42, "status": "running"}}})
        self.assertRefused("does not hold the warm worktree", task=42)
        self.lease(None)  # claimed with no branch: detached, tests only
        self.assertRefused()

    def test_a_task_number_the_worker_is_not_running_is_refused(self):
        self.assertRefused("not a task the worker is running", task=99)

    def test_a_task_whose_lease_ended_is_refused(self):
        write_json_atomic(self.paths.state, {"tasks": {"41": {"id": 41, "status": "done",
                                                             "finished_at": 0}}})
        self.assertRefused("not a task the worker is running")

    def test_a_worktree_on_another_branch_than_the_lease_is_refused(self):
        git(self.wt, "checkout", "-q", "-b", "fix/other")
        self.assertRefused("is not on fix/thing")

    def test_another_repo_is_refused_on_either_address(self):
        for url in ("https://github.com/someone-else/legion.git", "", str(self.origin),
                    "https://evil.example/kevinmyo-code/legion.git",
                    "https://github.com/kevinmyo-code/legion-fork.git"):
            with self.subTest(url=url):
                self.world.url = url
                self.assertRefused("origin is not kevinmyo-code/legion")

    def test_a_non_ancestor_up_branch_is_never_overwritten(self):
        git(self.seed, "checkout", "-q", "-b", "other")
        commit(self.seed, "x.txt", "someone else\n", "elsewhere")
        git(self.seed, "push", "-q", "origin", "other:refs/heads/up/fix/thing")
        before = git(self.origin, "rev-parse", "refs/heads/up/fix/thing")
        with self.assertRaises(OP.Refused) as e:
            self.open()
        self.assertIn("never overwritten", str(e.exception))
        self.assertEqual(git(self.origin, "rev-parse", "refs/heads/up/fix/thing"), before)
        self.assertEqual([c for c in self.world.gh if c[2] == "create"], [])

    def test_a_task_that_read_untrusted_content_may_not_publish(self):
        C.mark(self.paths, 41, "agentA", "web_fetch", time.time())
        self.assertRefused("read content")

    def test_only_an_ordinary_ask_of_kevin_opens_one(self):
        for extra in ({"kind": "workflow"}, {"kind": "memory_review"}, {"origin": "schedule"}):
            with self.subTest(extra=extra):
                write_json_atomic(self.paths.state, {"tasks": {"41": {
                    "id": 41, "status": "running", **extra}}})
                self.assertRefused("only a task Kevin asked for")

    def test_the_work_laptop_opens_nothing(self):
        self.cfg["scope"] = "listed"
        self.assertRefused("only reads")

    def test_uncommitted_work_and_an_empty_branch_are_refused(self):
        (self.wt / "app" / "Thing.kt").write_text("class Changed\n")
        self.assertRefused("uncommitted")
        git(self.wt, "checkout", "-q", "--", "app/Thing.kt")
        git(self.wt, "reset", "-q", "--hard", "origin/dev")
        self.assertRefused("no commits on top of dev")

    def test_a_workflow_a_secrets_file_a_token_or_an_ignored_file_is_never_published(self):
        cases = [(".github/workflows/x.yml", "on: push\n", ".github/"),
                 ("deploy/.env", "A=1\n", "secrets file"),
                 ("app/google-services.json", "{}\n", "secrets file"),
                 ("app/Key.kt", 'val k = "AIza' + "a" * 35 + '"\n', "key or token"),
                 ("build/out.txt", "x\n", "git ignores")]
        for rel, text, why in cases:
            with self.subTest(file=rel):
                git(self.wt, "reset", "-q", "--hard", "origin/dev")
                commit(self.wt, "app/Thing.kt", "class Thing\n", "Add Thing")
                f = self.wt / rel
                f.parent.mkdir(parents=True, exist_ok=True)
                f.write_text(text, encoding="utf-8")
                git(self.wt, "add", "-f", rel)
                git(self.wt, "commit", "-q", "-m", "bad")
                self.assertRefused(why)

    def test_a_secret_in_an_earlier_commit_still_counts_after_a_later_one_removes_it(self):
        commit(self.wt, "app/Key.kt", 'val k = "ghp_' + "a" * 36 + '"\n', "oops")
        commit(self.wt, "app/Key.kt", "val k = 1\n", "fixed")
        self.assertRefused("key or token")

    def test_the_summary_comes_only_from_the_tasks_own_folder_and_the_title_is_one_line(self):
        outside = self.tmp / "elsewhere.md"
        outside.write_text("x", encoding="utf-8")
        self.summary = outside
        self.assertRefused("work folder")
        self.summary = self.work / "pr.md"
        for title in ("", "x" * 101, "two\nlines"):
            with self.subTest(title=title):
                self.assertRefused("title", title=title)


class TestHook(TH.Base):
    """The ask-list hook: open_pr.py alone passes; raw push, gh writes and force still do not."""

    def setUp(self):
        super().setUp()
        write_json_atomic(self.paths.agents, {"agentA": 41})
        self.script = (HERE / "open_pr.py").as_posix()
        self.call = f'{TH.PY} {self.script} --task 41 --title "Add Thing" --summary-file C:/w/pr.md'

    def test_open_pr_alone_passes_for_its_own_task_and_the_main_window(self):
        self.assertPassed("Bash", {"command": self.call})
        self.assertPassed("PowerShell", {"command": f"& {self.call}"})
        self.assertPassed("Bash", {"command": self.call}, agent=None)

    def test_open_pr_is_denied_when_it_is_not_alone(self):
        for cmd in (f"{self.call}; git push origin dev", f"{self.call} && git push origin HEAD:dev",
                    f"{self.call} | tee x", f"{self.call} > out.txt", f"{self.call} --task 42",
                    f"{self.call} $(git push)"):
            with self.subTest(cmd=cmd):
                self.assertDenied("Bash", {"command": cmd})

    def test_a_copy_or_another_tasks_number_gets_no_open_pr_carve_out(self):
        """Such a command is an ordinary script run (the script's own checks are the guard: a task
        that is not the lease holder is refused in TestRefusals); it is never the `open_pr` rule."""
        fake = (self.work / "open_pr.py").as_posix()
        for cmd in (self.call.replace("--task 41", "--task 99"),
                    f'python {fake} --task 41 --title "x" --summary-file C:/w/pr.md'):
            with self.subTest(cmd=cmd):
                self.assertNotEqual(self.decide("Bash", {"command": cmd})[1], "open_pr")
        self.assertEqual(self.decide("Bash", {"command": self.call})[1], "open_pr")

    def test_raw_push_force_and_gh_writes_stay_denied(self):
        for cmd in ("git push origin fix/thing:up/fix/thing",
                    "git push --force origin up/fix/thing",
                    "git push -f origin HEAD:up/x", "gh pr create --base dev --head up/x",
                    "gh pr merge 77 --rebase", "gh pr merge 77 --admin",
                    "gh pr review 77 --approve", "gh pr edit 77 --add-label deploy",
                    "gh pr close 77", "gh api -X PUT repos/kevinmyo-code/legion/pulls/77/merge",
                    "gh workflow run ship.yml", "gh issue edit 3 --add-label x",
                    f"{TH.PY} -c \"import subprocess; subprocess.run(['git','push'])\""):
            with self.subTest(cmd=cmd):
                self.assertDenied("Bash", {"command": cmd})

    def test_the_work_laptop_scope_denies_it(self):
        self.cfg = {"scope": "listed", "repos_root": str(self.root)}
        self.assertDenied("Bash", {"command": self.call})

    def test_a_helper_still_cannot_write_into_the_mailbox_itself(self):
        box = self.root / "profile" / ".legion" / "mailbox" / "orch-demo"
        box.mkdir(parents=True)
        self.assertDenied("Write", {"file_path": str(box / "20261201-000000-alfred.md")})
        self.assertDenied("Bash", {"command": f"echo hi > {(box / 'x.md').as_posix()}"})


if __name__ == "__main__":
    unittest.main()
