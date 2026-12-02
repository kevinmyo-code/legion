"""Forgetting a legacy memory also forgets its words (ADR 0075, #552).

`memories` and `companion_memories` are tombstoned by `DELETE` (a phone that has not synced yet
must learn the row is gone), but a tombstone that keeps `text` is a copy of the forgotten words,
and so is every `memory_audit` row that quotes them. This module is the one place both go.

`memory_audit` still has NO delete route: a client cannot remove an audit row. What removes them
is this sweep, run by the engine inside the forget of the memory they quote, so the trail loses
only the lines about what the person asked to forget.
"""
from __future__ import annotations

import re

from django.db import transaction
from django.db.models.functions import Now
from rest_framework import status
from rest_framework.response import Response

from legacy.models.memory import MemoryAudit

# What a tombstone's `text` becomes. The DDL has `check (length(trim(text)) > 0)`, so it cannot be
# blank; a placeholder keeps the row legal and says what it is.
FORGOTTEN_TEXT = "(forgotten)"

# The phone cuts an audit line's `detail` at this many characters (`AUDIT_DETAIL_LIMIT`).
AUDIT_DETAIL_LIMIT = 300
# Events whose `detail` copies one memory. A recall's `detail` is a query, never a prefix match.
_MEMORY_EVENTS = ("written", "deleted", "recalled")
_NON_WORD = re.compile(r"[\W_]+")


def normalise(text: str) -> str:
    """Case, whitespace and punctuation stripped, so a quote matches however it was spoken."""
    return _NON_WORD.sub(" ", text.lower()).strip()


def _quotes(row, table: str, words: str) -> bool:
    detail, store = row.detail, row.store
    norm = normalise(detail)
    if not norm:
        return False
    # The full words inside a longer line (a spoken reply). Two words at least: a one-word
    # memory would otherwise delete every line that happens to use the word.
    if len(words.split()) >= 2 and words in norm:
        return True
    # A line that IS the memory: written/recalled copies, cut at the limit for a long memory.
    if store != table or row.event not in _MEMORY_EVENTS:
        return False
    return norm == words or (len(detail.strip()) >= AUDIT_DETAIL_LIMIT and words.startswith(norm))


def sweep_audit(household, table: str, text: str) -> int:
    """Hard-deletes this household's audit rows that quote `text`. Returns how many went.
    Nothing matches an empty text or the tombstone placeholder, so a repeat delete is harmless."""
    words = normalise(text)
    if not words or text == FORGOTTEN_TEXT:
        return 0
    doomed = [
        row.pk
        for row in MemoryAudit.objects.filter(household=household).only(
            "pk", "detail", "store", "event"
        )
        if _quotes(row, table, words)
    ]
    if not doomed:
        return 0
    deleted, _ = MemoryAudit.objects.filter(household=household, pk__in=doomed).delete()
    return deleted


class ForgetsItsWords:
    """`destroy` for a memory table: tombstone, blank, sweep the audit trail, atomically."""

    def destroy(self, request, identity):
        """`DELETE <table>/<identity>/`. Sets the tombstone column; the row
        stays, because a phone that has not synced since still needs to
        learn the row is gone. Idempotent - a second delete is still a 204,
        matching `EventsBackend.softDelete`'s own contract."""
        instance = self._lookup(identity)
        if instance is None:
            return self._not_found(identity)
        with transaction.atomic():
            sweep_audit(self.household(), self.table, instance.text)
            instance.text = FORGOTTEN_TEXT
            if instance.deleted_at is None:
                instance.deleted_at = Now()
            instance.save(update_fields=["text", "deleted_at"])
        return Response(status=status.HTTP_204_NO_CONTENT)
