"""Rewrite old web conversation records into the shape the engine writes now (ticket #520).

Before #475 a web conversation record kept the assistant's words, each tool call's arguments and
each tool's reply, and a reply or a result can carry text other people wrote (CLAUDE.md section 7).
Kevin ruled 2026-11-30 "delete old records". This rewrites each such record to what
`devicelogs.web_conversation` keeps now: his words, tool names with how they ended, times, markers.

    assistant text="..."            ->  assistant kept=false chars=N
    assistant_replay text="..."     ->  (line dropped)
    tool_call ... args=...          ->  tool_call ...
    tool_result ... response={...}  ->  tool_result ... outcome=<its outcome word>

Every other line is kept byte for byte. A record already in the new shape is left alone, so a second
run changes nothing.

    manage.py scrub_web_records            # dry run: counts per household, never a word of a record
    manage.py scrub_web_records --apply    # rewrite
    manage.py scrub_web_records --household 3 [--apply]

Each record is rewritten under its row lock in one transaction, so a live conversation's append is
ordered against it. Backups taken before a run still hold the old text until they rotate out.
"""

from __future__ import annotations

import gzip
import json
import logging
import re
from collections import defaultdict

from django.core.management.base import BaseCommand
from django.db import transaction

from devicelogs.models import DEVICE_LABEL_WEB, REASON_CONVERSATION, DeviceLog
from devicelogs.views import inflate_capped
from devicelogs.web_conversation import lines_of, word

log = logging.getLogger(__name__)

_AUDIT = re.compile(r"^(?P<head>\S+ \S+\s+\d+\s+\d+ [VDIWEF] LIVE_AUDIT: )(?P<msg>.*)$")
_ASSISTANT = re.compile(r"^assistant text=(?P<text>.*)$")
_REPLAY = re.compile(r"^assistant_replay text=")
_CALL = re.compile(r"^(?P<keep>tool_call .*?) args=")
_RESULT = re.compile(r"^(?P<keep>tool_result .*?) response=(?P<reply>.*)$")


def _chars(quoted: str) -> int:
    """How long the assistant's words were, as the new line states it (`assistant_msg`)."""
    try:
        text = json.loads(quoted)
    except ValueError:
        return 0
    return len(text.strip()) if isinstance(text, str) else 0


def _outcome(reply: str) -> str:
    """The outcome word the old reply carried, `-` when it carried none we can read."""
    try:
        outcome = json.loads(reply).get("outcome")
    except (ValueError, AttributeError):
        return "-"
    return word(outcome, 40) if isinstance(outcome, str) and outcome else "-"


def scrub_line(text: str) -> str | None:
    """One stored line in the new shape; None when the line is dropped. Never raises."""
    found = _AUDIT.match(text)
    if not found:
        return text
    head, msg = found.group("head"), found.group("msg")
    if _REPLAY.match(msg):
        return None
    if spoken := _ASSISTANT.match(msg):
        return f"{head}assistant kept=false chars={_chars(spoken.group('text'))}"
    if call := _CALL.match(msg):
        return head + call.group("keep")
    if result := _RESULT.match(msg):
        return f"{head}{result.group('keep')} outcome={_outcome(result.group('reply'))}"
    return text


def scrub_body(body: str) -> tuple[str, int]:
    """(the body in the new shape, how many lines changed or were dropped)."""
    out, changed = [], 0
    for text in lines_of(body):
        new = scrub_line(text)
        changed += new != text
        if new is not None:
            out.append(new)
    return ("\n".join(out) + "\n" if out else ""), changed


def _scrub_row(pk, apply: bool) -> int:
    """Lines changed in one record; written only with `apply`."""
    with transaction.atomic():
        row = DeviceLog.objects.select_for_update().get(pk=pk)
        body = inflate_capped(bytes(row.body_gz)).decode("utf-8", errors="replace")
        new, changed = scrub_body(body)
        if changed and apply:
            raw = new.encode("utf-8")
            row.body_gz = gzip.compress(raw)
            row.raw_bytes = len(raw)
            row.line_count = len(lines_of(new))
            row.save(update_fields=["body_gz", "raw_bytes", "line_count"])
        return changed


def run(*, apply: bool, household_id: int | None = None) -> dict:
    """{household id (None: recruiter visits): (records, records changed, lines changed)}."""
    rows = DeviceLog.objects.filter(device_label=DEVICE_LABEL_WEB, reason=REASON_CONVERSATION)
    if household_id is not None:
        rows = rows.filter(household_id=household_id)
    totals: dict = defaultdict(lambda: [0, 0, 0])
    for pk, household in list(rows.order_by("received_at").values_list("pk", "household_id")):
        changed = _scrub_row(pk, apply)
        total = totals[household]
        total[0] += 1
        total[1] += bool(changed)
        total[2] += changed
    return {household: tuple(counts) for household, counts in totals.items()}


class Command(BaseCommand):
    help = (
        "Rewrite old web conversation records to hold no assistant words, tool arguments or "
        "tool replies. Dry run unless --apply. Prints counts only."
    )

    def add_arguments(self, parser):
        parser.add_argument("--apply", action="store_true", help="Write. Default is a dry run.")
        parser.add_argument("--household", type=int, default=None, help="Only this household id.")

    def handle(self, *args, apply=False, household=None, **options):
        results = run(apply=apply, household_id=household)
        verb = "rewrote" if apply else "would rewrite"
        for owner in sorted(results, key=lambda h: (h is None, h or 0)):
            scanned, changed, lines = results[owner]
            label = "recruiter visits" if owner is None else f"household {owner}"
            message = f"{label}: {scanned} scanned, {verb} {changed} records ({lines} lines)."
            self.stdout.write(message)
            log.info("scrub_web_records %s apply=%s", message, apply)
        if not apply:
            self.stdout.write("Dry run: nothing was changed. Add --apply to write.")
