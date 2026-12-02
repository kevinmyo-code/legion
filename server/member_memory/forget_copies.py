"""Every other copy of a forgotten memory's words on the engine (ADR 0075, #552).

`service.forget` deletes the `member_memories` rows, and with them each row's embedding. The words
also live in places that row does not own, and "forgetting is a hard delete" is only true if they go
in the same transaction:

- **The legacy rows it was imported from** (`memories`, `companion_memories`), found by the row's
  `origin_key` (`phone:<store>:<guid>`), never by text. Without this the importer's source row would
  hold the words, and a fresh import would bring the memory back.
- **`memory_audit` lines that quote it.** The table has no link to a member memory (its `ref_id` is
  the phone's own row id, which the engine cannot map), so a line is matched by the full
  normalised text: equal to it, or holding it as whole words when it runs to `MIN_QUOTE_WORDS` or
  more (a shorter one would delete every line using the word). Scoped to the household; the table
  has no member column. A line the phone cut at `AUDIT_DETAIL_LIMIT` characters inside a longer
  memory is NOT matched: prefix matching deletes unrelated lines, and this gap is named, not hidden.
- **Memory-review changes that name the row** (`proposed.text` is the merged or corrected words):
  kept so a pending one still answers stale, but proposed text and reason blanked, and the
  replayed submit answer of the review that made them cleared.

- **The hourly consolidation job re-learning it** (`skip_unconsolidated`): a conversation record
  not yet read, from before the forget, may hold the words the person asked the assistant to
  keep, and the job would write the memory again. Those records are marked skipped. No text is
  kept to do it: the cut-off is a time, from the forgotten rows' own dates. A record that reaches
  the engine LATER (a phone offline for hours) is caught by `forgotten_before`, which reads the
  member's stored cut-off (`MemberForgetCutoff`, one time per member) against the record's own
  start time, not its time of receipt.

`memory_audit` has no member column and `ref_id` is the phone's own row id, so a line cannot be tied
to the member who spoke it. A line is kept when another member's own memory holds the same words
(it is theirs too); a line only the forgetting member's words match is removed.

Not here, and said so: the agent traces and the conversation records (`ConversationTurn`,
`ConversationSummary`) the memory was distilled from. They are a separate record the person
deletes on their own (ADR 0075), and free text cannot be scrubbed reliably by matching.
"""

from __future__ import annotations

import re
from datetime import timedelta

from django.db.models import Q
from django.db.models.functions import Now

from devicelogs.models import REASON_CONVERSATION, DeviceLog
from member_memory.importer import STORE_COMPANION, STORE_FLAT
from member_memory.models import (
    MAX_ATTEMPTS,
    OUTCOME_DONE,
    OUTCOME_SKIPPED,
    MemberForgetCutoff,
    MemberMemory,
    MemoryConsolidation,
    MemoryReview,
    MemoryReviewChange,
)

MIN_QUOTE_WORDS = 3
# A record this much newer than the memory may still hold the turn that made it: the phone's
# conversation log reaches the engine in batches (the consolidation job's settle time, the same).
SKIP_SLACK = timedelta(minutes=15)
_NON_WORD = re.compile(r"[\W_]+")


def normalise(text: str | None) -> str:
    """Case, whitespace and punctuation stripped, so a quote matches however it was spoken."""
    return _NON_WORD.sub(" ", (text or "").lower()).strip()


def legacy_source(origin_key: str | None) -> tuple[str, str] | None:
    """`(store, origin_guid)` for an `origin_key` the importer wrote, else None."""
    parts = (origin_key or "").split(":", 2)
    if (
        len(parts) == 3
        and parts[0] == "phone"
        and parts[1] in (STORE_COMPANION, STORE_FLAT)
        and parts[2]
    ):
        return parts[1], parts[2]
    return None


def _quotes(detail: str, words: str) -> bool:
    norm = normalise(detail)
    if not norm:
        return False
    if norm == words:
        return True
    return len(words.split()) >= MIN_QUOTE_WORDS and f" {words} " in f" {norm} "


def _delete_legacy_sources(household, rows) -> set[str]:
    """Deletes the legacy rows `rows` were imported from; returns THEIR normalised words too (an
    edit after import means they can differ from the member memory's own)."""
    # Imported here, as `importer.legacy_rows` does: the legacy models load with their own app.
    from legacy.models.memory import CompanionMemory, Memory

    words: set[str] = set()
    for row in rows:
        source = legacy_source(row.origin_key)
        if source is None:
            continue
        store, guid = source
        model = CompanionMemory if store == STORE_COMPANION else Memory
        found = model.objects.filter(household=household, origin_guid=guid)
        words.update(normalise(old.text) for old in found)
        found.delete()
    return words


def _delete_audit_quoting(household, words: set[str], rows) -> None:
    if not words:
        return
    from legacy.models.memory import MemoryAudit

    # Words another member holds in a memory of their own: a line quoting them is theirs as well.
    others = {
        normalise(text)
        for text in MemberMemory.objects.filter(household=household)
        .exclude(member_id__in={row.member_id for row in rows})
        .values_list("text", flat=True)
    } - {""}
    doomed = [
        line.pk
        for line in MemoryAudit.objects.filter(household=household).only("pk", "detail")
        if any(_quotes(line.detail, one) for one in words)
        and not any(_quotes(line.detail, one) for one in others)
    ]
    if doomed:
        MemoryAudit.objects.filter(household=household, pk__in=doomed).delete()


def _blank_review_changes(household, member_id, ids: set[str]) -> None:
    """A change naming a forgotten row keeps its place and status (a pending one still answers
    409 stale on accept, its rows being gone) but loses the words: proposed text and reason. Its
    review's replayed answer is cleared."""
    hit, reviews = [], set()
    for change in MemoryReviewChange.objects.filter(household=household, member_id=member_id).only(
        "pk", "targets", "result_id", "review_id"
    ):
        if ids & set(change.targets or []) or str(change.result_id) in ids:
            hit.append(change.pk)
            reviews.add(change.review_id)
    if hit:
        MemoryReviewChange.objects.filter(pk__in=hit).update(proposed={}, reason="")
        # The submit's answer is replayed for a repeated submit and quotes each change's words.
        MemoryReview.objects.filter(pk__in=reviews).update(answer={})


def scrub(household, rows) -> None:
    """Removes every copy of `rows`' words that is not the row itself. Call it inside the forget's
    transaction, BEFORE the rows are deleted (the review changes' `result` is set null by it)."""
    words = {normalise(row.text) for row in rows}
    words |= _delete_legacy_sources(household, rows)
    words.discard("")
    _delete_audit_quoting(household, words, rows)
    skip_unconsolidated(household, rows)
    for member_id in {row.member_id for row in rows}:
        _blank_review_changes(household, member_id, {str(row.pk) for row in rows})


def skip_unconsolidated(household, rows) -> None:
    """Marks the member's conversation records not yet read by the consolidation job, received
    before the forgotten rows' newest date (plus `SKIP_SLACK`), as skipped, so the job cannot
    write the memory again from them. Costs the facts those records held, which the person can
    say again; keeps no text."""
    cutoff = max(max(row.created_at, row.updated_at) for row in rows) + SKIP_SLACK
    for member_id in {row.member_id for row in rows}:
        _raise_cutoff(household, member_id, cutoff)
        done = MemoryConsolidation.objects.filter(
            Q(outcome__in=(OUTCOME_DONE, OUTCOME_SKIPPED)) | Q(attempts__gte=MAX_ATTEMPTS)
        ).values("device_log_id")
        for log in (
            DeviceLog.objects.filter(
                household=household,
                user_id=member_id,
                reason=REASON_CONVERSATION,
                received_at__lte=cutoff,
            )
            .exclude(pk__in=done)
            .only("pk")
        ):
            MemoryConsolidation.objects.update_or_create(
                device_log=log,
                defaults={
                    "household": household,
                    "outcome": OUTCOME_SKIPPED,
                    "detail": "Set aside: a memory from before it was forgotten.",
                },
            )


def _raise_cutoff(household, member_id, cutoff) -> None:
    """Keeps the member's newest cut-off; it only moves forward (an older forget is covered)."""
    row, made = MemberForgetCutoff.objects.get_or_create(
        member_id=member_id,
        defaults={"household": household, "owner_user_id": member_id, "cutoff": cutoff},
    )
    if not made and row.cutoff < cutoff:
        MemberForgetCutoff.objects.filter(pk=row.pk).update(cutoff=cutoff, updated_at=Now())


def forgotten_before(log) -> bool:
    """True when a forget of this record's member reaches it: it STARTED (the device's own clock,
    else its time of receipt) at or before the member's cut-off. Catches a record uploaded long
    after the forget, which `skip_unconsolidated` could not see."""
    cutoff = (
        MemberForgetCutoff.objects.filter(member_id=log.user_id)
        .values_list("cutoff", flat=True)
        .first()
    )
    return cutoff is not None and (log.window_start or log.received_at) <= cutoff
