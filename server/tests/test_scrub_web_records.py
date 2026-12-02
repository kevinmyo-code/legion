"""`manage.py scrub_web_records` (#520): old web records lose the assistant's words, tool arguments
and tool replies; and a hang-up always closes the conversation's working memory."""

from __future__ import annotations

import gzip
import json
import uuid
from datetime import UTC, datetime
from io import StringIO
from types import SimpleNamespace

import pytest
from django.core.management import call_command

from assistant import context as turn_context
from assistant.models import TurnContext
from devicelogs import web_conversation as wc
from devicelogs.management.commands.scrub_web_records import scrub_body
from devicelogs.models import DeviceLog
from tests.test_assistant import _start, browser, google  # noqa: F401 - fixture

PAGE = "Example Motors says the pump fails at 60,000 miles."
HEAD = "11-01 09:00:0{n}.000  0  2 I LIVE_AUDIT: "
OLD = [
    "11-01 09:00:00.000  0  2 I LIVE_AUDIT: session_start model=m async_set=none",
    HEAD.format(n=1) + 'user final=true text="Look up the pump recall"',
    HEAD.format(n=2) + 'tool_call id=c1 name=web_search async=false args={"query":"pump"}',
    "11-01 09:00:02.500  0  2 I LIVE_LATENCY: tool_ms=3 tool=web_search sent=true async=false",
    HEAD.format(n=3)
    + "tool_result id=c1 name=web_search success=true ms=1 scheduling=none sent=true "
    + 'response={"success":true,"outcome":"ok","message":"'
    + PAGE
    + '"}',
    HEAD.format(n=4) + f'assistant_replay text="{PAGE}"',
    HEAD.format(n=5) + f'assistant text="  {PAGE}  "',
    HEAD.format(n=6) + "read_through source=web_search",
]


def _store(row, lines):
    row.body_gz = gzip.compress(("\n".join(lines) + "\n").encode())
    row.raw_bytes = 1
    row.line_count = len(lines)
    row.save(update_fields=["body_gz", "raw_bytes", "line_count"])


def _text(row) -> str:
    return gzip.decompress(bytes(DeviceLog.objects.get(pk=row.pk).body_gz)).decode()


def _mint(client) -> str:
    response = _start(client, utc_offset_minutes=0)
    assert response.status_code == 200, response.data
    return str(response.data["conversation_id"])


def _run(*args) -> str:
    out = StringIO()
    call_command("scrub_web_records", *args, stdout=out)
    return out.getvalue()


def test_an_old_record_becomes_the_new_shape_and_keeps_the_rest_byte_for_byte():
    body, changed = scrub_body("\n".join(OLD) + "\n")
    lines = body.splitlines()
    assert changed == 4
    assert lines[:2] == OLD[:2]
    assert lines[2] == HEAD.format(n=2) + "tool_call id=c1 name=web_search async=false"
    assert lines[3] == OLD[3]
    assert lines[4].endswith("sent=true outcome=ok") and "response=" not in lines[4]
    assert lines[5] == HEAD.format(n=5) + f"assistant kept=false chars={len(PAGE)}"
    assert lines[6] == OLD[7] and len(lines) == 7
    assert PAGE not in body and "pump" not in body.split("user final=true")[1].split("\n", 1)[1]


def test_a_reply_the_old_record_cannot_read_gives_a_dash_outcome():
    old = HEAD.format(n=3) + "tool_result id=c1 name=t success=false ms=1 sent=true response=oops"
    body, _ = scrub_body(old + "\n")
    assert body.strip().endswith("sent=true outcome=-")


@pytest.mark.django_db
@pytest.mark.usefixtures("google")
def test_dry_run_prints_counts_per_household_and_changes_nothing(household_user):
    old = DeviceLog.objects.get(batch_id=_mint(browser(household_user)))
    _store(old, OLD)
    _store(DeviceLog.objects.get(batch_id=_mint(browser(household_user))), OLD[:2])  # new shape
    printed = _run()
    assert f"household {old.household_id}: 2 scanned, would rewrite 1 records (4 lines)." in printed
    assert "Dry run" in printed
    assert "pump" not in printed.lower() and "Example" not in printed
    assert PAGE in _text(old)


@pytest.mark.django_db
@pytest.mark.usefixtures("google")
def test_apply_rewrites_once_and_a_second_run_changes_nothing(household_user):
    old = DeviceLog.objects.get(batch_id=_mint(browser(household_user)))
    _store(old, OLD)
    assert "rewrote 1 records (4 lines)" in _run("--apply")
    stored = DeviceLog.objects.get(pk=old.pk)
    text = _text(old)
    assert PAGE not in text and "args=" not in text and "assistant_replay" not in text
    assert stored.line_count == 7 and stored.raw_bytes == len(text.encode())
    assert "Look up the pump recall" in text  # his own words stay
    assert "rewrote 0 records (0 lines)" in _run("--apply")
    assert _text(old) == text


@pytest.mark.django_db
@pytest.mark.usefixtures("google")
def test_the_household_flag_limits_the_run(household_user):
    old = DeviceLog.objects.get(batch_id=_mint(browser(household_user)))
    _store(old, OLD)
    assert "household" not in _run("--apply", "--household", str(uuid.uuid4()))
    assert PAGE in _text(old)
    assert "rewrote 1 records" in _run("--apply", "--household", str(old.household_id))
    assert PAGE not in _text(old)


# ---- the hang-up end marker ---------------------------------------------------------------------


def _hang_up(web, cid, at_ms):
    return web.post(
        "/api/assistant/conversation",
        {
            "conversation_id": cid,
            "events": json.dumps([{"kind": "session_end", "at_ms": at_ms, "reason": "closed"}]),
        },
        format="multipart",
    )


def _open_context(household_user):
    web = browser(household_user)
    cid = _mint(web)
    row = DeviceLog.objects.get(batch_id=cid)
    request = SimpleNamespace(user=household_user)
    turn_context.add_user(request, cid, datetime.now(UTC), "What does the web say?")
    assert TurnContext.objects.filter(conversation=row).count() == 1
    return web, cid, row, request


def _assert_closed(row, request, cid):
    assert not TurnContext.objects.filter(conversation=row).exclude(kind="ended").exists()
    turn_context.add_user(request, cid, datetime.now(UTC), "late")
    turn_context.Reply(request, cid).said(f"It says: {PAGE}")
    turn_context.add_tool(request, cid, datetime.now(UTC), "web_search", True)
    assert not TurnContext.objects.filter(conversation=row).exclude(kind="ended").exists()
    assert turn_context.history(row, max_turns=5) == [] and turn_context.last_reply(row) == ""


@pytest.mark.django_db
@pytest.mark.usefixtures("google")
def test_a_hang_up_over_the_record_cap_still_closes_the_context(household_user, monkeypatch):
    web, cid, row, request = _open_context(household_user)
    monkeypatch.setattr(wc, "MAX_UPLOAD_BYTES", 10)
    response = _hang_up(web, cid, int(datetime.now(UTC).timestamp() * 1000))
    assert response.status_code == 413
    assert "session_end" not in _text(row)  # the line did not land
    _assert_closed(row, request, cid)


@pytest.mark.django_db
@pytest.mark.usefixtures("google")
def test_a_hang_up_with_an_undatable_time_still_closes_the_context(household_user):
    web, cid, row, request = _open_context(household_user)
    response = _hang_up(web, cid, 10**30)
    assert response.status_code == 200, response.data
    assert "session_end" not in _text(row)
    _assert_closed(row, request, cid)
