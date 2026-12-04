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
_PHONE_HOMES = "what Alfred said and was told on the household's own phone is not part of the demo"
_MEMORY = "the assistant's memory of a household member is not part of the demo"
_UPLOAD = "uploading documents (Drive, ingestion) is not part of the demo"
_DEVICE = "it reaches a device or an account outside the household's own rows"
_CLAUDE = "the Claude session runs on a household member's own laptop"
_VAULT = "the ID vault holds a member's own identity numbers and opens only on their phone"
_WATCHES = "standing watches make Alfred speak to a member later; not part of the demo"
_OPEN_LOOPS = "proposed to-dos come from a member's own words to Alfred; not part of the demo"
_GRADES = "Canvas grades are one member's own coursework; not part of the demo"
_GREETING = (
    "the greeting facts are one member's own day, coursework and budgets; not part of the demo"
)
_AGENTS = (
    "the engine's agent turn is the household's own voice brain (ADR 0095); the demo's assistant "
    "has its own door"
)
_MAIL = (
    "mail is one member's own Gmail, read and sent only on their own phone (ADR 0099); never part "
    "of the demo"
)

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
    # T3b: a head unit's sign-in is a credential of a real member's car.
    "headunit_signin.views.HeadUnitListView": "a demo visit has no head unit to sign in",
    "headunit_signin.views.HeadUnitDetailView": "a demo visit has no head unit to sign in",
    "headunit_signin.views.HeadUnitRevokeAllView": "a demo visit has no head unit to sign in",
    "headunit_signin.views.HeadUnitRotateView": "a demo visit has no head unit to sign in",
    # The factory board is a real member's laptop status.
    "board.views.BoardView": "a demo visit has no laptop board",
    "board.views.BoardWriterView": "a demo visit has no laptop board",
    "board.idea_views.IdeaListView": "a demo visit has no laptop backlog",
    "board.idea_views.IdeaConfirmView": "a demo visit has no laptop backlog",
    "board.idea_views.IdeaDetailView": "a demo visit has no laptop backlog",
    "board.idea_views.PendingIdeasView": "a demo visit has no laptop backlog",
    "board.idea_views.DeliveredIdeaView": "a demo visit has no laptop backlog",
    "board.answer_views.AnswerListView": "a demo visit has no laptop board",
    "board.answer_views.VoteListView": "a demo visit has no laptop backlog",
    "board.answer_views.QueueView": "a demo visit has no laptop board",
    "board.answer_views.InboxView": "a demo visit has no laptop board",
    "board.answer_views.InboxDeliveredView": "a demo visit has no laptop board",
    "board.action_views.ActionListView": "a demo visit has no laptop board",
    "board.action_views.ActionRequestView": "a demo visit has no laptop board",
    "board.action_views.ApprovedActionsView": "a demo visit has no laptop board",
    "board.action_views.ActionAllowView": "a demo visit has no laptop board",
    "board.action_views.ActionDeclineView": "a demo visit has no laptop board",
    "board.action_views.PulledActionView": "a demo visit has no laptop board",
    # LAB-517 T2: the lab is that board, a member's Claude machines and the owner's GitHub.
    "board.lab_views.LabView": "a demo visit has no lab",
    "household.households.InviteListCreateView": _SETTINGS,
    "household.households.InviteDetailView": _SETTINGS,
    "household.households.MemberDetailView": _SETTINGS,
    # engine-brain ticket 03: the phone's homes. Goals are body (ruling 3); advice and raises are
    # what Alfred said to a member on a phone, and pending transactions are spoken from one.
    "homes.views.GoalViewSet": _BODY,
    "homes.views.GoalBatchView": _BODY,
    "homes.views.AdvisorAdviceViewSet": _PHONE_HOMES,
    "homes.views.AdvisorAdviceBatchView": _PHONE_HOMES,
    "homes.views.PendingTransactionViewSet": _PHONE_HOMES,
    "homes.views.PendingTransactionBatchView": _PHONE_HOMES,
    "homes.views.ProactiveRaiseViewSet": _PHONE_HOMES,
    "homes.views.ProactiveRaiseBatchView": _PHONE_HOMES,
    # body (ruling 3) and memory
    "api.body.BodyweightLogViewSet": _BODY,
    "api.body.MealLogViewSet": _BODY,
    "api.body.MealTargetViewSet": _BODY,
    "api.body.SleepLogViewSet": _BODY,
    "api.body.SleepTargetViewSet": _BODY,
    "api.body.WorkoutPlanViewSet": _BODY,
    "api.body.WorkoutPlanItemViewSet": _BODY,
    "api.body.WorkoutSetLogViewSet": _BODY,
    # fat-loss map: the body coach (profile, energy, trend, waist, saved meals, proposals).
    "body_coach.views.ProfileView": _BODY,
    "body_coach.views.EnergyView": _BODY,
    "body_coach.views.TrendView": _BODY,
    "body_coach.views.WaistListCreateView": _BODY,
    "body_coach.views.WaistDetailView": _BODY,
    "body_coach.views.SavedMealListCreateView": _BODY,
    "body_coach.views.SavedMealDetailView": _BODY,
    "body_coach.views.SavedMealLogView": _BODY,
    "body_coach.views.ProposalAcceptView": _BODY,
    "body_coach.views.ProposalDismissView": _BODY,
    "body_coach.views.WeeklyLineView": _BODY,
    "body_coach.workout_views.WorkoutTodayView": _BODY,
    "body_coach.workout_views.WorkoutProgrammeView": _BODY,
    "body_coach.workout_views.WorkoutStartView": _BODY,
    "body_coach.workout_views.WorkoutSetsView": _BODY,
    "body_coach.workout_views.WorkoutLogView": _BODY,
    "body_coach.workout_views.WorkoutSwapView": _BODY,
    "body_coach.workout_views.WorkoutFinishView": _BODY,
    "body_coach.workout_views.WorkoutCancelView": _BODY,
    # body coach 2 (2026-11-06)
    "body_coach.workout_views.ProgrammeProposalsView": _BODY,
    "body_coach.workout_views.ProgrammeProposalAcceptView": _BODY,
    "body_coach.workout_views.ProgrammeProposalDismissView": _BODY,
    "body_coach.workout_views.WorkoutAlternativesView": _BODY,
    "body_coach.meal_option_views.MealOptionsView": _BODY,
    "body_coach.meal_option_views.MealOptionLogView": _BODY,
    "body_coach.plan_views.PlanView": _BODY,
    "body_coach.plan_views.PlanDraftView": _BODY,
    "body_coach.plan_views.PlanLockView": _BODY,
    "body_coach.plan_views.PlanDiscardView": _BODY,
    "api.memory.MemoryViewSet": _MEMORY,
    "api.memory.CompanionMemoryViewSet": _MEMORY,
    "api.memory.MemoryAuditViewSet": _MEMORY,
    # memory v2 (ADR 0075) and the ID vault (ADR 0076)
    "member_memory.views.MemoryListCreateView": _MEMORY,
    "member_memory.views.MemoryDetailView": _MEMORY,
    "member_memory.views.MemoryRecallView": _MEMORY,
    "member_memory.views.MemoryImportView": _MEMORY,
    # memory-review tickets 06, 08 and 15: the daily review of a member's memory.
    "member_memory.review_views.ReviewContextView": _MEMORY,
    "member_memory.review_views.ReviewChangesView": _MEMORY,
    "member_memory.review_views.ReviewAcceptView": _MEMORY,
    "member_memory.review_views.ReviewDismissView": _MEMORY,
    "member_memory.review_views.ReviewRevertView": _MEMORY,
    "member_memory.review_views.ReviewClusterAcceptView": _MEMORY,
    "member_memory.review_views.ReviewRunView": _MEMORY,
    # issue #450: each spoken turn, saved as it happens.
    "member_memory.turn_views.ConversationTurnsView": _MEMORY,
    # issue #451: a conversation's end, and the summaries written then.
    "member_memory.turn_views.SessionEndView": _MEMORY,
    "member_memory.turn_views.ConversationSummariesView": _MEMORY,
    "id_vault.views.VaultListCreateView": _VAULT,
    "id_vault.views.VaultDetailView": _VAULT,
    "id_vault.views.VaultRevealView": _VAULT,
    # watches map (ADR 0083). `watches.service.refusal` refuses a recruiter a second time.
    "watches.views.WatchListCreateView": _WATCHES,
    "watches.views.WatchDetailView": _WATCHES,
    "watches.views.FiringListView": _WATCHES,
    "watches.views.FiringAckView": _WATCHES,
    # open-loops map (ADR 0085). `open_loops.service.door` refuses a recruiter a second time.
    "open_loops.views.OpenLoopListView": _OPEN_LOOPS,
    "open_loops.views.OpenLoopOfferView": _OPEN_LOOPS,
    "open_loops.views.OpenLoopTrackView": _OPEN_LOOPS,
    "open_loops.views.OpenLoopDismissView": _OPEN_LOOPS,
    "open_loops.views.OpenLoopSettingsView": _OPEN_LOOPS,
    # Kevin, 2026-11-12. `grades.service.refusal` refuses a recruiter a second time.
    "grades.views.GradeListView": _GRADES,
    "grades.views.GradeDetailView": _GRADES,
    "grades.views.WhatINeedView": _GRADES,
    # alfred-greets ticket 01 (ADR 0091). `greeting.service.refusal` refuses a recruiter a second
    # time.
    "greeting.views.GreetingFactsView": _GREETING,
    "greeting.views.GreetingTopicView": _GREETING,
    # engine-brain ticket 02 (ADR 0095): dark, and never a recruiter's in v1 (plan section 5).
    "agents.views.AgentTurnView": _AGENTS,
    "agents.views.AgentTurnStreamView": _AGENTS,
    "agents.views.AgentCancelView": _AGENTS,
    "agents.conversation_views.AgentConversationCloseView": _AGENTS,
    "agents.relay_views.AgentToolResultView": _AGENTS,
    "agents.relay_views.AgentTurnStatusView": _AGENTS,
    "agents.relay_views.AgentTurnGoView": _AGENTS,
    "agents.relay_views.AgentTurnTakeView": _AGENTS,
    "agents.views.AgentLimbView": _AGENTS,
    "agents.views.AgentBrainView": _AGENTS,
    "agents.views.AgentWarmView": _AGENTS,
    "agents.views.AgentProbeSseView": _AGENTS,
    # sprint 3b T4 (ADR 0099): connecting a member's Gmail to the engine.
    "agents.mail_views.MailConnectView": _MAIL,
    "agents.mail_views.MailCallbackView": _MAIL,
    "agents.mail_views.MailStatusView": _MAIL,
    "agents.mail_views.MailDisconnectView": _MAIL,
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
    # Claude session (ADR 0067): tasks for Claude Code on a member's laptops
    "claude_session.views.TaskListCreateView": _CLAUDE,
    "claude_session.views.TaskDetailView": _CLAUDE,
    "claude_session.views.TaskCancelView": _CLAUDE,
    "claude_session.views.TaskAssignView": _CLAUDE,
    "claude_session.views.TaskSendFileView": _CLAUDE,
    "claude_session.views.StatusView": _CLAUDE,
    "claude_session.views.HeartbeatView": _CLAUDE,
    "claude_session.views.ClaimView": _CLAUDE,
    "claude_session.views.FinishView": _CLAUDE,
    "claude_session.views.FileUploadView": _CLAUDE,
    "claude_session.views.FileDownloadView": _CLAUDE,
    "claude_session.views.FileReceivedView": _CLAUDE,
    "claude_session.views.SessionReportView": _CLAUDE,
    # worker-workflows (ADR 0067 amended 2026-11-10): a member's laptop workflows
    "claude_session.views.WorkflowListView": _CLAUDE,
    "claude_session.views.WorkflowRunView": _CLAUDE,
    # devices, notifications, laptops
    "push.views.VapidKeyView": "notifications are sent to a member's own devices",
    "push.views.SubscriptionListCreateView": "notifications are sent to a member's own devices",
    "push.views.SubscriptionDetailView": "notifications are sent to a member's own devices",
    "push.views.PreferenceView": "notifications are sent to a member's own devices",
    "push.views.PreferenceOffView": "notifications are sent to a member's own devices",
    "devicelogs.views.DeviceLogUploadView": "device logs come from a member's phone",
    # alfred-builds ticket 02: a member's conversation records, read by the Claude worker.
    "devicelogs.records.DeviceLogRenderView": "device logs come from a member's phone",
    "games.views.OpponentsView": "games are played between household members",
    "games.views.MatchCreateView": "games are played between household members",
    "games.views.PendingView": "games are played between household members",
    "games.views.MatchDetailView": "games are played between household members",
    "games.views.AcceptView": "games are played between household members",
    "games.views.DeclineView": "games are played between household members",
    "games.views.CancelView": "games are played between household members",
    "games.views.ProgressView": "games are played between household members",
    "brief.views.BriefLatestView": (
        "the daily brief is built from outside feeds on the household's own key"
    ),
    "brief.views.BriefRefreshView": (
        "the daily brief is built from outside feeds on the household's own key"
    ),
    "books.views.BookConvertView": "books live in a folder on a member's laptop",
    "books.reading.BookPositionListView": "books live in a folder on a member's laptop",
    "books.reading.BookPositionDetailView": "books live in a folder on a member's laptop",
    "books.reading.BookBookmarkListView": "books live in a folder on a member's laptop",
    "books.reading.BookBookmarkDetailView": "books live in a folder on a member's laptop",
    # alfred-ota tickets 01 and 04: what a member's own phone reads and installs.
    "assistant.pack_views.AssistantPackView": (
        "the Alfred pack is for a member's own phone; a visit's prompt is built on the engine"
    ),
    "releases.views.ReleaseLatestView": "app updates are for a member's own phone",
    "releases.views.ReleaseHistoryView": "app updates are for a member's own phone",
    "releases.views.ReleaseDownloadView": "app updates are for a member's own phone",
    "releases.views.ReleasePublishView": "app updates are for a member's own phone",
    # alfred-builds ticket 06: the household's legal book library.
    "books.library.LibraryListView": "the household's book library is not part of the demo",
    "books.library.LibraryDetailView": "the household's book library is not part of the demo",
    "books.library.LibraryDownloadView": "the household's book library is not part of the demo",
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
