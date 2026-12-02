"""The ingest routes, mounted at `api/ingest/` in `legion/urls.py`.

`POST /api/ingest/statement` comes from django-engine ticket 03 verbatim:

    public.commit_statement(payload jsonb)  ->  POST /api/ingest/statement

Singular, not `/statements`, because it is not a collection resource: the endpoint is a
commit of one document through the gate, and what comes back is a verdict, not the row. The
read surfaces for statements and receipts are ticket 04's, under their own plural paths.
`POST /api/ingest/receipt` was removed with the receipt-photo path (ADR 0089).
"""
from django.urls import path

from ingest.plaid_views import (
    BankExchangeView,
    BankLinkTokenView,
    BankStatusView,
    BankSyncView,
    BankUpdateLinkTokenView,
)
from ingest.sessions import SessionDetailView, SessionListView
from ingest.views import StatementIngestView

urlpatterns = [
    path("statement", StatementIngestView.as_view(), name="ingest-statement"),
    # backend-etl ticket 02: the session vault (`ingest/sessions.py`). Plural,
    # unlike the one above: these ARE resources, one per source.
    path("sessions", SessionListView.as_view(), name="ingest-sessions"),
    path("sessions/<str:source>", SessionDetailView.as_view(), name="ingest-session"),
    # ADR 0057: the bank connection (`ingest/plaid_views.py`).
    path("plaid", BankStatusView.as_view(), name="ingest-plaid"),
    path("plaid/link-token", BankLinkTokenView.as_view(), name="ingest-plaid-link-token"),
    path(
        "plaid/update-link-token",
        BankUpdateLinkTokenView.as_view(),
        name="ingest-plaid-update-link-token",
    ),
    path("plaid/exchange", BankExchangeView.as_view(), name="ingest-plaid-exchange"),
    path("plaid/sync", BankSyncView.as_view(), name="ingest-plaid-sync"),
]
