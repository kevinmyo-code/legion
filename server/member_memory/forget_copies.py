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

Not here, and said so: the agent traces and the conversation records the memory was distilled
from. They are conversation, not memory, and free text cannot be scrubbed reliably by matching.
"""

from __future__ import annotations

import re

from django.utils import timezone

from member_memory.importer import STORE_COMPANION, STORE_FLAT
from member_memory.models import CHANGE_PENDING, CHANGE_STALE, MemoryReview, MemoryReviewChange

MIN_QUOTE_WORDS = 3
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


def _delete_audit_quoting(household, words: set[str]) -> None:
    if not words:
        return
    from legacy.models.memory import MemoryAudit

    doomed = [
        line.pk
        for line in MemoryAudit.objects.filter(household=household).only("pk", "detail")
        if any(_quotes(line.detail, one) for one in words)
    ]
    if doomed:
        MemoryAudit.objects.filter(household=household, pk__in=doomed).delete()


def _blank_review_changes(household, member_id, ids: set[str]) -> None:
    """A change naming a forgotten row keeps its place (a pending one must still answer 409 stale)
    but loses the words (proposed text, reason). Its review's replayed answer is cleared."""
    hit, reviews = [], set()
    for change in MemoryReviewChange.objects.filter(household=household, member_id=member_id).only(
        "pk", "targets", "result_id", "review_id"
    ):
        if ids & set(change.targets or []) or str(change.result_id) in ids:
            hit.append(change.pk)
            reviews.add(change.review_id)
    if hit:
        MemoryReviewChange.objects.filter(pk__in=hit).update(proposed={}, reason="")
        MemoryReviewChange.objects.filter(pk__in=hit, status=CHANGE_PENDING).update(
            status=CHANGE_STALE, decided_at=timezone.now()
        )
        # The submit's answer is replayed for a repeated submit and quotes each change's words.
        MemoryReview.objects.filter(pk__in=reviews).update(answer={})


def scrub(household, rows) -> None:
    """Removes every copy of `rows`' words that is not the row itself. Call it inside the forget's
    transaction, BEFORE the rows are deleted (the review changes' `result` is set null by it)."""
    words = {normalise(row.text) for row in rows}
    words |= _delete_legacy_sources(household, rows)
    words.discard("")
    _delete_audit_quoting(household, words)
    for member_id in {row.member_id for row in rows}:
        _blank_review_changes(household, member_id, {str(row.pk) for row in rows})
