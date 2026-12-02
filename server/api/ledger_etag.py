"""A validator for `GET /api/ledger/transactions/`, so an unchanged table costs no rows.

A client that mirrors the table (the phone) re-reads the whole list on every pass, because a row
leaves it only by deletion and the full list is the only way to see that (see
`LedgerTransactionViewSet`). Most passes find nothing new. The ETag below lets that pass end with a
304 after three aggregate queries, instead of serialising every row, which is what spends the
database's egress allowance (#503).

**What the list's bytes depend on, and so what the tag must cover.** The rows themselves
(`ledger_transactions`: append-only, `forbid_mutation_of_facts` refuses every UPDATE, so a change
is an insert or a delete: a count and the newest `created_at` see both), the category overrides
laid over them, and the merchant aliases that rename them (both authored tables with `updated_at`
and a tombstone, so a count including tombstones and the newest `updated_at` see an edit, a delete
and a revive). A new input to `LedgerTransactionViewSet.decorate` or the serializer must be added
here, and `tests/test_ledger_transactions_etag.py` pins each current one.
"""

from __future__ import annotations

import hashlib

from django.db.models import Count, Max
from django.utils.cache import get_conditional_response, quote_etag

from legacy.models.ledger import LedgerTransaction, LedgerTransactionCategory, MerchantAlias


def table_etag(household, query_string: str) -> str:
    """The quoted ETag of the household's transactions list for one query string. The query is
    part of it because each page of a keyset read is its own representation."""
    parts = [str(household.pk), query_string]
    for model, clock in (
        (LedgerTransaction, "created_at"),
        (LedgerTransactionCategory, "updated_at"),
        (MerchantAlias, "updated_at"),
    ):
        seen = model.objects.filter(household=household).aggregate(n=Count("pk"), newest=Max(clock))
        parts.append(f"{model.__name__}:{seen['n']}:{seen['newest']}")
    return quote_etag(hashlib.sha256("|".join(parts).encode()).hexdigest())


def not_modified_or_none(request, etag: str):
    """A 304 when the client's `If-None-Match` names `etag`, else None."""
    return get_conditional_response(request, etag=etag)
