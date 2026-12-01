"""The mailbox route of sessions.py (issue 551): orchestrators on another login are reached by one
new file in an existing role folder of the mailbox, through the same plan-hash and yes-token flow
as a session message. Made-up folders in a temp dir; never the real mailbox.

    python -m pytest tools/claude_session/test_sessions_mailbox.py -q
"""
from __future__ import annotations

import sys
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import containment as C  # noqa: E402
import sessions as S  # noqa: E402
from common import write_json_atomic  # noqa: E402
from test_sessions import PY, Base  # noqa: E402


class MailboxBase(Base):
    def setUp(self):
        super().setUp()
        self.box = self.root / "mailbox"
        for role in ("orch-demo", "orch-tickets", "read"):
            (self.box / role).mkdir(parents=True)
        self.cfg = {**self.cfg, "mailbox_dir": str(self.box)}
        write_json_atomic(self.paths.config, self.cfg)

    def files(self, role="orch-demo"):
        return sorted(p for p in (self.box / role).iterdir() if p.is_file())

    def token(self, sha, task=42, parent=41):
        write_json_atomic(self.paths.tokens / f"{task}-{S.SEND_KIND}.json", {
            "token": "tok-1", "task": task, "parent": parent, "kind": S.SEND_KIND,
            "plan_sha": sha, "expires_at": time.time() + 600})

    def ask(self, to="orch-demo", text="Kevin says the landing can wait until tomorrow."):
        return S.ask(self.paths, self.cfg, 41, to, self.msg(text), self.rows, 1.0)

    def send(self, token="tok-1"):
        return S.send(self.paths, self.cfg, 42, token, self.rows, 1_700_000_000.0, PY,
                      runner=lambda *a: self.fail("the mailbox never starts the courier"),
                      base_env={"PATH": ""})


class TestList(MailboxBase):
    def test_roles_are_the_existing_subfolders_but_never_read(self):
        self.assertEqual(S.mailbox_roles(self.cfg), ["orch-demo", "orch-tickets"])

    def test_list_names_each_role_as_a_mailbox_target(self):
        rows = S.visible(self.rows, self.paths, self.cfg)
        lines = S.list_lines(rows, 0, S.mailbox_roles(self.cfg))
        mail = [x for x in lines if "mailbox" in x]
        self.assertEqual(len(mail), 2)
        self.assertTrue(mail[0].startswith("orch-demo | mailbox"))

    def test_no_mailbox_folder_means_no_roles(self):
        self.assertEqual(S.mailbox_roles({"mailbox_dir": str(self.root / "nope")}), [])


class TestAskAndSend(MailboxBase):
    def test_a_task_that_read_untrusted_content_cannot_queue_a_mailbox_message(self):
        # review M5: the recipients are orchestrators with merge and deploy powers
        write_json_atomic(self.paths.state, {"tasks": {"41": {"id": 41, "status": "running"}}})
        C.mark(self.paths, 41, None, "web_fetch", time.time())
        with self.assertRaises(S.Refused) as e:
            self.ask()
        self.assertIn("read content", str(e.exception))
        self.assertIsNone(S.pinned_plan(self.paths, 41))

    def test_taint_after_the_card_still_stops_the_send_before_the_yes_is_spent(self):
        write_json_atomic(self.paths.state, {"tasks": {
            "41": {"id": 41, "status": "running"},
            "42": {"id": 42, "parent": 41, "status": "running", "kind": "ask", "confirms": True}}})
        self.ask()
        self.token(S.pinned_plan(self.paths, 41)["sha256"])
        C.mark(self.paths, 41, None, "web_fetch", time.time())
        with self.assertRaises(S.Refused):
            self.send()
        self.assertEqual(self.files(), [])

    def test_ask_pins_a_mailbox_plan_and_the_card_says_so(self):
        q = self.ask()
        plan = S.pinned_plan(self.paths, 41)
        self.assertEqual(plan["session_id"], "mailbox:orch-demo")
        self.assertIn("mailbox", q)
        self.assertIn("landing can wait", q)

    def test_the_yes_writes_exactly_one_file_with_the_planned_text(self):
        self.ask()
        self.token(S.pinned_plan(self.paths, 41)["sha256"])
        said = self.send()
        self.assertIn("orch-demo", said)
        (f,) = self.files()
        self.assertTrue(f.name.endswith("-alfred.md"))
        text = f.read_text(encoding="utf-8")
        self.assertTrue(text.startswith("From: alfred\nTo: orch-demo\n"))
        self.assertTrue(text.rstrip("\n").endswith("landing can wait until tomorrow."))
        self.assertEqual(self.files("orch-tickets"), [])
        self.assertTrue(S.pinned_plan(self.paths, 41)["delivered"])

    def test_no_file_without_the_card_bound_token(self):
        self.ask()
        self.token("0" * 64)  # a yes to some other card
        with self.assertRaises(S.Refused):
            self.send()
        with self.assertRaises(S.Refused):
            self.send(token="wrong")
        self.assertEqual(self.files(), [])

    def test_one_yes_one_file(self):
        self.ask()
        self.token(S.pinned_plan(self.paths, 41)["sha256"])
        self.send()
        with self.assertRaises(S.Refused):
            self.send()
        self.assertEqual(len(self.files()), 1)

    def test_a_new_role_folder_is_never_made(self):
        with self.assertRaises(S.Refused):
            self.ask(to="orch-new")  # not a role, not a session
        self.assertFalse((self.box / "orch-new").exists())

    def test_a_role_folder_that_vanished_after_the_yes_sends_nothing(self):
        self.ask()
        self.token(S.pinned_plan(self.paths, 41)["sha256"])
        (self.box / "orch-demo").rmdir()
        with self.assertRaises(S.Refused):
            self.send()
        self.assertFalse((self.box / "orch-demo").exists())

    def test_a_path_outside_the_mailbox_is_refused(self):
        back = chr(92)
        for bad in ("../escape", "..", "orch-demo/read", f"orch-demo{back}..{back}x", "C:/x"):
            with self.subTest(role=bad):
                (self.root / "escape").mkdir(exist_ok=True)
                with self.assertRaises(S.Refused):
                    S.deliver_mailbox(self.cfg, {"session_id": "mailbox:" + bad, "name": bad,
                                                 "text": "x"}, 1.0)
        self.assertEqual(list((self.root / "escape").iterdir()), [])

    def test_an_existing_file_is_never_overwritten(self):
        self.ask()
        self.token(S.pinned_plan(self.paths, 41)["sha256"])
        stamp = time.strftime("%Y%m%d-%H%M%S", time.localtime(1_700_000_000.0))
        mine = self.box / "orch-demo" / f"{stamp}-alfred.md"
        mine.write_text("keep me", encoding="utf-8")
        said = self.send()
        self.assertIn("Not sent", said)
        self.assertEqual(mine.read_text(encoding="utf-8"), "keep me")
        self.assertEqual(len(self.files()), 1)


if __name__ == "__main__":
    unittest.main()
