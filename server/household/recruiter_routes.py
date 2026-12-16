"""Which REST routes a recruiter's demo visit may use (recruiter-demo ticket 13,
Kevin's ruling 1, 2026-11-02; ADR 0069 amending ADR 0068).

Since ticket 13 a visitor is the only member of its own throwaway copy of the
demo household. **Since issue #530 (Kevin, 2026-12-01) a visit gets `/try`
(videos, resume, the assistant) and none of the web app.** The page APIs of the
web app are refused to a browser and to a visitor token. The only routed views
open are the ones the demo assistant's own tools dispatch to
(`engine_mcp.dispatch.call_route` marks its request), and only to that mark
(#537: exactly those, no more). What reaches outside the household's
own rows (a bank link, a feed's login, a device, a push endpoint, a laptop, the
engine's MCP door), the body aspect (ruling 3) and the household's own settings
stay closed to both.

Every routed view that `IsHouseholdMember` guards is named in exactly one of
the four tables below, keyed by its dotted class path.
`tests/test_recruiter.py` walks the router and fails on a view that is in
none of them, so a route added next month is classified before it ships.
At run time a view in none of them is REFUSED (`unclassified_refusal`): the
walk is the reminder, the default is still deny.

- `RECRUITER_ALLOWED`: sign-out, by hand.
- `RECRUITER_READ_ONLY`: reads only, by hand; a write refuses with the reason given.
- `RECRUITER_TOOL_ROUTES`: reads and writes on the visit's own household, which
  tenancy (`household.tenancy`) already scopes every query to, ONLY when an
  engine tool dispatched the request; by hand, `WEB_APP_REFUSAL`.
- `RECRUITER_DENIED`: refused outright, with the reason given, in words.

`allows_recruiter = True` on a view (the assistant doors, the demo's own
pages) still opens it, as before. One of those doors is
`POST /api/assistant/conversation` (2026-11-03): a visitor uploads its OWN
conversation record there, matched to the caller and the visit, and reads
nothing. `/api/device-logs/` stays denied below.
"""

from __future__ import annotations

RECRUITER_ALLOWED: frozenset[str] = frozenset(
    {
        # sign out
        "household.views.LogoutView",
        "household.views.SessionLogoutView",
    }
)

_WEB_APP = "the LEGION web app is not part of it; the visit is the /try page and its assistant"
WEB_APP_REASON = _WEB_APP

# The routed views the demo assistant's tools dispatch to (`engine_mcp.dispatch.call_route`),
# and no others (#537: the table once held every page API of the web app). Each name below is
# reached by a tool in `assistant.surface.RECRUITER_TOOLS`; `tests/test_recruiter.py` runs them
# all with the fence spied on and fails on a name no tool reaches.
RECRUITER_TOOL_ROUTES: frozenset[str] = frozenset(
    {
        # dates: add_event, update_event, delete_event, skip_event_occurrence
        "api.event_skips.EventSkipListCreateView",
        "api.events.EventDetailView",
        "api.events.EventListCreateView",
        # places: rename_place, and write_record/delete_record on `places`
        "api.places.PlaceRenameView",
        "api.places.PlaceViewSet",
        # record tools (write_record, delete_record) on the ledger, pantry and fleet tables a
        # visit may name (`assistant.surface.RECRUITER_ASPECTS`); gated tables are refused by the
        # tool before any dispatch
        "api.fleet.BuildEntryViewSet",
        "api.fleet.ChassisQuirkViewSet",
        "api.fleet.CodeClearEventViewSet",
        "api.fleet.CodeEventViewSet",
        "api.fleet.DriveReassignmentViewSet",
        "api.fleet.DriveViewSet",
        "api.fleet.OilAnalysisViewSet",
        "api.fleet.ServiceHistoryViewSet",
        "api.fleet.VehicleSpecViewSet",
        "api.fleet.VehicleViewSet",
        "api.ledger.BudgetTargetViewSet",
        "api.ledger.CategoryRuleViewSet",
        "api.ledger.CategoryViewSet",
        "api.ledger.LedgerTransactionCategoryViewSet",
        "api.ledger.MerchantAliasViewSet",
        "api.pantry.GroceryStapleViewSet",
        # lists: create_checklist, add/tick/untick/remove item, archive_checklist
        "checklists.views.ChecklistDetailView",
        "checklists.views.ChecklistItemDetailView",
        "checklists.views.ChecklistItemListCreateView",
        "checklists.views.ChecklistItemTickView",
        "checklists.views.ChecklistItemUntickView",
        "checklists.views.ChecklistListCreateView",
        # the bought log: log_purchase, delete_purchase
        "purchases.views.PurchaseDetailView",
        "purchases.views.PurchaseListCreateView",
    }
)

_SETTINGS = "the household's own settings are not part of the demo"

RECRUITER_READ_ONLY: dict[str, str] = {
    # /try asks who the browser is (`useMe`); the account may not be changed on a visit.
    "household.views.MeView": "the visitor's account is made by the demo and cannot be renamed",
}

_BANK = "linking or syncing a bank (Plaid) reaches an outside account"
_BODY = "the body aspect (health, food, sleep, workouts) is not part of the demo"
_MEMORY = "the assistant's memory of a household member is not part of the demo"
_UPLOAD = "uploading documents (Drive, ingestion) is not part of the demo"
_DEVICE = "it reaches a device or an account outside the household's own rows"

RECRUITER_DENIED: dict[str, str] = {
    # #530: the app shell's household read and the run inspector (procedures ticket 14 opened
    # it read-only on the visit's own runs) are pages of the web app, and no tool reaches them.
    "household.households.HouseholdMeView": _WEB_APP,
    "procedures.views.ProcedureListView": _WEB_APP,
    "procedures.views.RunListView": _WEB_APP,
    "procedures.views.RunDetailView": _WEB_APP,
    "procedures.views.BranchReportView": _WEB_APP,
    # #537: page APIs of the web app that no demo tool dispatches to (tool routes since #530).
    "api.changes.ChangesView": _WEB_APP,
    "api.event_skips.EventSkipDetailView": _WEB_APP,
    "api.fleet.MaintenanceScheduleViewSet": _WEB_APP,
    "api.fleet.ObdSampleBatchView": _WEB_APP,
    "api.fleet.ObdSampleCountView": _WEB_APP,
    "api.fleet.ObdSampleListView": _WEB_APP,
    "api.ledger.LedgerTransactionViewSet": _WEB_APP,
    "api.ledger.StatementViewSet": _WEB_APP,
    "api.ledger_spend.SpendView": _WEB_APP,
    "api.pantry.ReceiptLineItemViewSet": _WEB_APP,
    "api.pantry.ReceiptViewSet": _WEB_APP,
    "api.suggestion_pin_views.SuggestionPinCreateView": _WEB_APP,
    "api.suggestion_pin_views.SuggestionPinMineView": _WEB_APP,
    "api.voice_notes.VoiceNoteViewSet": _WEB_APP,
    "finance.figure_views.BudgetsView": _WEB_APP,
    "finance.figure_views.CashFlowView": _WEB_APP,
    "finance.figure_views.NetCashView": _WEB_APP,
    "finance.figure_views.NetWorthView": _WEB_APP,
    "finance.figure_views.RunwayView": _WEB_APP,
    "finance.figure_views.SafeToSpendView": _WEB_APP,
    "finance.views.FinanceAccountsView": _WEB_APP,
    "finance.views.SnapshotsView": _WEB_APP,
    "purchases.views.LastBoughtView": _WEB_APP,
    # architecture review 2026-11-10, item 15: model ids are for the household's own clients;
    # the demo page gets its model from the mint, never from this.
    "llm.views.ModelConfigView": "model ids are for the household's own phone, car and web",
    # household settings, members, invites, tokens, passwords
    "household.views.PasswordChangeView": "a visitor has no password to change",
    "household.views.DeviceListView": "device tokens are household settings",
    "household.views.DeviceDetailView": "device tokens are household settings",
    "household.households.InviteListCreateView": _SETTINGS,
    "household.households.InviteDetailView": _SETTINGS,
    "household.households.MemberDetailView": _SETTINGS,
    # body (ruling 3) and memory
    "api.body.BodyweightLogViewSet": _BODY,
    "api.body.MealLogViewSet": _BODY,
    "api.body.MealTargetViewSet": _BODY,
    "api.body.SleepLogViewSet": _BODY,
    "api.body.SleepTargetViewSet": _BODY,
    "api.body.WorkoutPlanViewSet": _BODY,
    "api.body.WorkoutPlanItemViewSet": _BODY,
    "api.body.WorkoutSetLogViewSet": _BODY,
    "api.memory.MemoryViewSet": _MEMORY,
    "api.memory.CompanionMemoryViewSet": _MEMORY,
    "api.memory.MemoryAuditViewSet": _MEMORY,
    # ingestion: uploads, feed logins, the bank link, the files ledger
    "api.ingest_files.IngestedFileViewSet": (
        "the document-ingestion ledger is not part of the demo"
    ),
    "ingest.views.StatementIngestView": _UPLOAD,
    "ingest.sessions.SessionListView": "a feed's login reaches an outside account",
    "ingest.sessions.SessionDetailView": "a feed's login reaches an outside account",
    "ingest.plaid_views.BankStatusView": _BANK,
    "ingest.plaid_views.BankLinkTokenView": _BANK,
    "ingest.plaid_views.BankUpdateLinkTokenView": _BANK,
    "ingest.plaid_views.BankExchangeView": _BANK,
    "ingest.plaid_views.BankSyncView": _BANK,
    "ingest.freshness.FreshnessView": "the feeds' freshness reports outside accounts",
    # devices
    "devicelogs.views.DeviceLogUploadView": "device logs come from a member's phone",
    # alfred-builds ticket 02: a member's conversation records, read by the Claude worker.
    "devicelogs.records.DeviceLogRenderView": "device logs come from a member's phone",
    # alfred-ota tickets 01 and 04: what a member's own phone reads and installs.
    "assistant.pack_views.AssistantPackView": (
        "the Alfred pack is for a member's own phone; a visit's prompt is built on the engine"
    ),
    # The engine's MCP door is for Claude Code on Kevin's machines.
    "engine_mcp.views.McpView": _DEVICE,
}

# `GET /api/changes?aspects=` is one route over every aspect; these are the
# ones a recruiter's visit may not pull through it.
RECRUITER_DENIED_ASPECTS: dict[str, str] = {
    "body": _BODY,
    "memory": _MEMORY,
    "ingest": "the document-ingestion ledger is not part of the demo",
}

REFUSAL_HEAD = "Nothing was read or written. This is a recruiter's demo visit, and"
WRITE_REFUSAL_HEAD = "Nothing was written. This is a recruiter's demo visit, and"


def view_key(view) -> str:
    cls = view if isinstance(view, type) else type(view)
    return f"{cls.__module__}.{cls.__qualname__}"


def denied_refusal(reason: str) -> str:
    return f"{REFUSAL_HEAD} {reason}."


def unclassified_refusal() -> str:
    return denied_refusal("this part of the engine has not been opened to demo visits")


WEB_APP_REFUSAL = denied_refusal(_WEB_APP)


def route_refusal(view, method: str, safe_methods, *, tool_dispatch: bool = False) -> str | None:
    """None when a recruiter on its own visit household may use `view` with
    `method`; otherwise why not, in words. `tool_dispatch` is True only for a
    request `engine_mcp.dispatch.call_route` built for an engine tool, never
    for anything a browser or a token sent."""
    if getattr(view, "allows_recruiter", False):
        return None
    key = view_key(view)
    if key in RECRUITER_ALLOWED:
        return None
    if key in RECRUITER_READ_ONLY:
        if method in safe_methods:
            return None
        return f"{WRITE_REFUSAL_HEAD} {RECRUITER_READ_ONLY[key]}."
    if key in RECRUITER_TOOL_ROUTES:
        return None if tool_dispatch else WEB_APP_REFUSAL
    if key in RECRUITER_DENIED:
        return denied_refusal(RECRUITER_DENIED[key])
    return unclassified_refusal()
