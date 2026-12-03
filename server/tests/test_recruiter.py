"""The recruiter role (recruiter-demo ticket 01, ADR 0068): default deny, server-side.

A recruiter visitor is a member of the demo household whose role is
`recruiter`. Its assistant may call `surface.RECRUITER_TOOLS` and nothing else,
it may write nothing by any credential, and every REST route that has not
opted in refuses it. Owners and members are untouched; `test_assistant.py`
still asserts their whole-registry surface.

Google is never called: the mint goes through the same fake transport
`test_assistant.py` uses.
"""

from __future__ import annotations

import itertools
import json
import re
import uuid
from datetime import timedelta

import pytest
from django.urls import URLPattern, URLResolver, get_resolver
from django.utils import timezone
from rest_framework.test import APIClient

from assistant import surface
from assistant.models import AssistantCall
from assistant.surface import (
    RECRUITER_EXCLUDED,
    RECRUITER_ONLY_TOOLS,
    RECRUITER_TABLES,
    RECRUITER_TOOLS,
)
from engine_mcp.models import Outcome
from engine_mcp.tools import READABLE, TOOLS, TOOLS_BY_NAME
from engine_mcp.views import McpView
from household.models import DeviceToken, Household, HouseholdMember, User, is_recruiter
from household.permissions import (
    DEMO_TOKEN_SESSION_KEY,
    RECRUITER_VISIT_OVER,
    RECRUITER_WRITE_REFUSAL,
    IsHouseholdMember,
)
from household.recruiter_routes import (
    RECRUITER_ALLOWED,
    RECRUITER_DENIED,
    RECRUITER_READ_ONLY,
    RECRUITER_TOOL_ROUTES,
    WEB_APP_REASON,
    WEB_APP_REFUSAL,
    WRITE_REFUSAL_HEAD,
    denied_refusal,
    unclassified_refusal,
    view_key,
)
from tests.test_assistant import KEY, _start, _tool, google  # noqa: F401 - fixture

pytestmark = pytest.mark.django_db

@pytest.fixture(autouse=True)
def _web_voice_engine(both_web_engines):
    """Blind review finding 11: this suite runs on both web voice engines."""
    return both_web_engines



# =============================================================================
# Fixtures
# =============================================================================


@pytest.fixture
def demo_household(db):
    """A visit's own household (ticket 13): flagged, the visitor its only member."""
    return Household.objects.create(name="Demo visit test", is_demo_visit=True)


@pytest.fixture
def visitor(demo_household):
    user = User.objects.create_user(email=f"visitor-{uuid.uuid4().hex[:12]}@demo.invalid")
    user.set_unusable_password()
    user.save()
    HouseholdMember.objects.create(
        user=user, household=demo_household, role=HouseholdMember.RECRUITER
    )
    return user


def _visitor_token(user, *, expires_in=timedelta(hours=2)):
    return DeviceToken.issue(
        user, "Demo visit", DeviceToken.SCOPE_READ, expires_at=timezone.now() + expires_in
    )


def _recruiter_browser(user, token) -> APIClient:
    """What `POST /api/demo/enter` leaves a browser holding: a session for the
    visitor, tied to its visitor token, with CSRF enforced."""
    client = APIClient(enforce_csrf_checks=True)
    client.force_login(user)
    session = client.session
    session[DEMO_TOKEN_SESSION_KEY] = token.pk
    session.save()
    client.get("/api/auth/csrf")
    client.credentials(HTTP_X_CSRFTOKEN=client.cookies["csrftoken"].value)
    return client


@pytest.fixture
def recruiter_web(visitor):
    token, _raw = _visitor_token(visitor)
    return _recruiter_browser(visitor, token)


@pytest.fixture
def recruiter_token_client(visitor):
    _token, raw = _visitor_token(visitor)
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    return client


@pytest.fixture
def no_run(monkeypatch):
    """Fails the test if the tool door ever reaches `run_tool`."""
    calls = []

    def _never(request, name, args):
        calls.append(name)
        raise AssertionError(f"run_tool ran {name} for a refused call")

    monkeypatch.setattr("assistant.views.run_tool", _never)
    return calls


# =============================================================================
# The allowlist is a classification of the WHOLE registry
# =============================================================================


def test_every_registry_tool_is_classified_for_recruiters():
    """A tool added to the registry fails here until someone puts it in
    `RECRUITER_TOOLS` or `RECRUITER_EXCLUDED` (with its reason)."""
    allowed, excluded = set(RECRUITER_TOOLS), set(RECRUITER_EXCLUDED)
    assert not allowed & excluded, allowed & excluded
    unclassified = set(TOOLS_BY_NAME) - allowed - excluded
    assert not unclassified, f"classify for recruiters: {sorted(unclassified)}"
    # The one exception: a recruiter-only tool kept out of the registry on
    # purpose (`about_kevin`, ticket 10), so /mcp and members never see it.
    only = set(RECRUITER_ONLY_TOOLS)
    assert not only & set(TOOLS_BY_NAME), only & set(TOOLS_BY_NAME)
    assert allowed | excluded == set(TOOLS_BY_NAME) | only, "a name that is not a tool"
    for name, reason in RECRUITER_EXCLUDED.items():
        assert reason.strip(), name


def test_the_allowlist_is_the_member_surface_less_list_tables_and_the_brief():
    """Ticket 13 (ADR 0069): writes over the household's own rows are in; the
    registry tools out are the one that names body and memory tables, the
    daily brief (procedures ticket 15), which the visit's routes refuse too, and
    memory v2's four (ADR 0075: a member's memory is not part of the demo), and the search of a
    member's past chats (issue #489)."""
    memory = {"recall_memory", "list_memories", "remember", "forget_memory", "search_past_chats"}
    # The body coach (fat-loss ticket 08): the body aspect is not part of the demo (ruling 3).
    body = {
        "get_energy_estimate", "get_weight_trend", "list_saved_meals", "set_body_profile",
        "log_waist", "save_meal", "delete_saved_meal", "log_saved_meal",
        "accept_energy_proposal", "dismiss_energy_proposal",
        # Workouts (2026-11-06).
        "get_todays_workout", "start_workout", "tick_workout_set", "swap_exercise",
        "finish_workout",
        # Body coach 2 (2026-11-06).
        "get_exercise_alternatives", "propose_programme_change", "accept_programme_change",
        "dismiss_programme_change", "suggest_meal", "log_meal_option",
        "get_body_plan", "draft_body_plan", "lock_body_plan", "discard_body_plan",
    }
    # check_conditions (round 5): agency feeds at the owner's places, outside the demo's rows.
    # github_status (round 5): the owner's repos through the owner's token.
    # canvas_grades and what_i_need (2026-11-12): one member's own coursework.
    grades = {"canvas_grades", "what_i_need"}
    # greeting_facts (alfred-greets ticket 01): one member's own day, coursework and budgets.
    greeting = {"greeting_facts"}
    # board_status (2026-11-20): a real member's laptop board; add_backlog_idea (2026-11-22): its
    # backlog; lab_status (LAB-517 T2): that board, his Claude machines and the owner's GitHub.
    assert set(RECRUITER_EXCLUDED) == {
        "list_tables", "brief_latest", "check_conditions", "github_status", "board_status",
        "lab_status", "add_backlog_idea", *memory, *body, *grades, *greeting,
    }
    assert surface.BODY_COACH_TOOLS == body
    assert (
        RECRUITER_EXCLUDED["brief_latest"]
        == RECRUITER_DENIED["brief.views.BriefLatestView"]
    )
    # Every write a visit could make lands in its own copy, except a real member's laptop backlog.
    for tool in TOOLS:
        if tool.writes and tool.name not in memory | body | {"add_backlog_idea"}:
            assert tool.name in RECRUITER_TOOLS, tool.name
    assert "about_kevin" in RECRUITER_TOOLS
    assert "about_kevin" not in surface.WEB_TOOL_NAMES


def test_recruiter_tables_are_the_five_aspects_and_never_body():
    aspects = {READABLE[t].aspect for t in RECRUITER_TABLES}
    assert aspects == {"ledger", "fleet", "pantry", "places", "voice_notes"}
    assert "voice_notes" in RECRUITER_TABLES  # Kevin's ruling 4
    for table in ("bodyweight_logs", "meal_logs", "sleep_logs", "ingested_files", "memories"):
        assert table not in RECRUITER_TABLES


@pytest.mark.parametrize("tool", [t.name for t in TOOLS if t.name not in RECRUITER_TOOLS])
def test_every_tool_outside_the_allowlist_refuses_a_recruiter_in_words(
    tool, recruiter_web, visitor, no_run
):
    response = _tool(recruiter_web, tool, {})
    assert response.status_code == 400, response.data
    detail = response.data["detail"]
    assert detail.startswith("Nothing was read or written."), detail
    assert "nothing ran" in detail
    assert response.data["response"] == {"success": False, "message": detail}
    assert no_run == []
    [row] = AssistantCall.objects.all()
    assert (row.user_id, row.tool, row.outcome) == (visitor.pk, tool, Outcome.REFUSED)


def test_an_unknown_tool_refuses_a_recruiter_and_lists_only_its_own(recruiter_web, no_run):
    response = _tool(recruiter_web, "send_mail", {})
    assert response.status_code == 400
    detail = response.data["detail"]
    assert "list_tables" not in detail
    for name in RECRUITER_TOOLS:
        assert name in detail


def test_read_records_refuses_a_table_outside_the_five_aspects(recruiter_web, no_run):
    response = _tool(recruiter_web, "read_records", {"table": "bodyweight_logs"})
    assert response.status_code == 400
    assert response.data["detail"].startswith("Nothing was read.")


@pytest.mark.parametrize("tool", ["write_record", "delete_record"])
@pytest.mark.parametrize("table", ["bodyweight_logs", "meal_logs", "workout_set_logs"])
def test_the_record_writes_refuse_a_body_table(recruiter_web, no_run, tool, table):
    response = _tool(recruiter_web, tool, {"table": table, "identity": "x", "fields": {}})
    assert response.status_code == 400
    assert response.data["detail"].startswith("Nothing was written or deleted.")


def test_an_allowed_read_runs_inside_the_demo_household(recruiter_web, visitor):
    response = _tool(recruiter_web, "read_records", {"table": "places"})
    assert response.status_code == 200, response.data
    assert response.data["is_error"] is False
    assert "found no live rows" in response.data["text"]
    [row] = AssistantCall.objects.all()
    assert row.household_id == visitor.household.id


def test_a_recruiters_write_lands_in_its_own_visit_household(recruiter_web, visitor):
    from legacy.models.dates import Event

    response = _tool(recruiter_web, "add_event", {"fields": {"title": "Visitor's call"}})
    assert response.status_code == 200, response.data
    assert response.data["is_error"] is False, response.data["text"]
    [event] = Event.objects.filter(title="Visitor's call")
    assert event.household_id == visitor.household.id


def test_a_write_tool_refuses_a_recruiter_outside_a_demo_visit(recruiter_web, visitor):
    """The second fence: `write_refusal` lets a recruiter write only inside a
    demo-visit household. Flip the flag off under it (as a bug might) and the
    write refuses in words, before it runs."""
    Household.objects.filter(pk=visitor.household.pk).update(is_demo_visit=False)
    from household.permissions import write_refusal

    class _Request:
        user = visitor
        auth = None

    assert write_refusal(_Request()) == RECRUITER_WRITE_REFUSAL


# =============================================================================
# The locked Live token's declarations
# =============================================================================


def test_the_recruiter_live_setup_declares_exactly_the_allowlist(recruiter_web, google):  # noqa: F811
    response = _start(recruiter_web)
    assert response.status_code == 200, response.data
    setup = google.sent[0]["body"]["bidiGenerateContentSetup"]
    [tools] = setup["tools"]
    declarations = tools["functionDeclarations"]
    assert [d["name"] for d in declarations] == list(RECRUITER_TOOLS)
    [read] = [d for d in declarations if d["name"] == "read_records"]
    assert read["parameters"]["properties"]["table"]["enum"] == sorted(RECRUITER_TABLES)
    for name in ("write_record", "delete_record"):
        [decl] = [d for d in declarations if d["name"] == name]
        enum = decl["parameters"]["properties"]["table"]["enum"]
        assert enum and set(enum) <= RECRUITER_TABLES, (name, enum)
    assert KEY not in response.content.decode()


def test_an_owner_setup_is_unchanged_by_the_recruiter_role(household_user):
    from assistant.surface import WEB_TOOL_NAMES, tools_for
    from engine_mcp.tools import dark_tools

    # A dark tool (its switch off) is in no one's list; the rest is the whole web surface.
    expected = [name for name in WEB_TOOL_NAMES if name not in dark_tools()]
    assert [t.name for t in tools_for(household_user)] == expected
    assert surface.refusal_for("add_event", household_user) is None
    assert not is_recruiter(household_user)


# =============================================================================
# The REST routes: a classified list, walked (ticket 13, ADR 0069)
# =============================================================================


def _dummy(converter: str) -> str:
    return {"int": "1", "uuid": str(uuid.uuid4())}.get(converter, "x")


def _routes(resolver=None, prefix=""):
    resolver = resolver or get_resolver()
    for entry in resolver.url_patterns:
        pattern = str(entry.pattern)
        if isinstance(entry, URLResolver):
            yield from _routes(entry, prefix + pattern)
        elif isinstance(entry, URLPattern):
            yield prefix + pattern, entry.callback


def _view_class(callback):
    return getattr(callback, "cls", None) or getattr(callback, "view_class", None)


def _concrete(route: str) -> str | None:
    if route.startswith("^") or "(?" in route:
        return None  # the SPA catch-all regex; it serves the app, never data
    path = re.sub(r"<(?:(\w+):)?\w+>", lambda m: _dummy(m.group(1) or "str"), route)
    return "/" + path


ROUTES = sorted(
    {
        (path, _view_class(cb))
        for route, cb in _routes()
        if (path := _concrete(route)) and not path.startswith("/admin/") and _view_class(cb)
    },
    key=lambda r: r[0],
)
API_ROUTES = sorted({path for path, _cls in ROUTES})


def _guarded(cls) -> bool:
    """Guarded by the household fence (`IsHouseholdMember` or a subclass);
    anonymous doors (login, csrf, the schema, `/enter`) are not."""
    return any(issubclass(p, IsHouseholdMember) for p in getattr(cls, "permission_classes", []))


def test_the_route_walk_found_the_api():
    assert "/api/assistant/tool" in API_ROUTES
    assert "/api/places/" in API_ROUTES
    assert "/mcp" in API_ROUTES
    assert len(API_ROUTES) > 40


def test_every_guarded_route_is_classified_for_recruiters():
    """A route added later fails here until someone puts its view in
    `RECRUITER_ALLOWED`, `RECRUITER_READ_ONLY`, `RECRUITER_TOOL_ROUTES` or
    `RECRUITER_DENIED` (with a reason). Until then it is refused at run time anyway."""
    tables = (
        set(RECRUITER_ALLOWED),
        set(RECRUITER_READ_ONLY),
        set(RECRUITER_TOOL_ROUTES),
        set(RECRUITER_DENIED),
    )
    for a, b in itertools.combinations(tables, 2):
        assert not a & b, a & b
    unclassified = sorted(
        {
            view_key(cls)
            for _path, cls in ROUTES
            if _guarded(cls) and not getattr(cls, "allows_recruiter", False)
        }
        - set().union(*tables)
    )
    assert not unclassified, f"classify for recruiters: {unclassified}"
    routed = {view_key(cls) for _path, cls in ROUTES}
    stale = sorted(set().union(*tables) - routed)
    assert not stale, f"named but not routed: {stale}"
    for reason in (*RECRUITER_READ_ONLY.values(), *RECRUITER_DENIED.values()):
        assert reason.strip()


def test_the_named_outside_account_and_body_routes_are_denied():
    """Kevin's rulings 1 and 3, by route: these must never be open."""
    must_deny = (
        "/api/ingest/plaid",
        "/api/ingest/plaid/link-token",
        "/api/ingest/plaid/exchange",
        "/api/ingest/plaid/sync",
        "/api/ingest/sessions",
        "/api/ingest/statement",
        "/api/ingest/files/",
        "/api/device-logs/",
        "/api/auth/devices",
        "/api/auth/password",
        "/api/households/me/invites",
        "/api/body/bodyweight_logs/",
        "/api/body/meal_logs/",
        "/api/body/sleep_logs/",
        "/api/body/workout_plans/",
        "/api/memory/memories/",
        "/api/push/subscriptions",
        "/api/brief/refresh",
        "/mcp",
    )
    denied = {path for path, cls in ROUTES if view_key(cls) in RECRUITER_DENIED}
    assert set(must_deny) <= denied, sorted(set(must_deny) - denied)


def test_the_doors_a_view_opens_to_recruiters_itself_are_named():
    """`allows_recruiter = True` skips the three tables, so the doors it opens are pinned here:
    adding one is a decision someone reads. The conversation door (2026-11-03) takes a visitor's
    OWN conversation record and reads nothing; device logs stay denied. The turn door (ADR 0102,
    2026-11-17) is the demo's cascade voice: the same tool fence as the tool door
    (`tests/test_assistant_cascade.py`). The transcribe door (2026-11-17) is its early
    speech-to-text: it answers nothing, runs no tool and is charged to the demo budget
    (`tests/test_demo_voice_first.py`). The robotic door marks a turn number on the visitor's own
    record, on the tester visit only (`tests/test_sounding_human.py`,
    `tests/test_demo_strip_tester_only.py`). The chips door (demo stage 2, 2026-11-18) checks the
    engine's own suggestions for a turn's signed offer with reads only (`demo/suggestions.py`,
    `tests/test_demo_suggestions.py`). The media door (2026-11-19) serves the files a project
    section's models name, from the visitor's own version of the content, like the asset door
    (`tests/test_recruiter_media.py`). The store-rep doors (2026-11-22, `demo/shop/views.py`) read
    the visit's own scenario, orders and conversation record, switch its own scenario, and take
    one callback form behind `LEGION_DEMO_HANDOFF` (`tests/test_demo_store_rep.py`). The call-debug
    door (2026-12-01, ticket 522, `demo/call_debug_views.py`) reads only the caller's own latest
    conversation record, with no id to point elsewhere (`tests/test_demo_call_debug.py`)."""
    opened = {p for p, c in ROUTES if _guarded(c) and getattr(c, "allows_recruiter", False)}
    assert opened == {
        "/api/assistant/companion",
        "/api/assistant/conversation",
        "/api/assistant/robotic",
        "/api/assistant/session",
        "/api/assistant/tool",
        "/api/assistant/transcribe",
        "/api/assistant/turn",
        "/api/assistant/turn/cancel",
        "/api/demo/asset/x",
        "/api/demo/call-debug",
        "/api/demo/chips",
        "/api/demo/content",
        "/api/demo/media/x",
        "/api/demo/session",
        "/api/demo/shop/call-card",
        "/api/demo/shop/callback",
        "/api/demo/shop/scenario",
        "/api/demo/shop/state",
    }
    assert "/api/device-logs/" not in opened


DENIED_ROUTES = [(p, c) for p, c in ROUTES if view_key(c) in RECRUITER_DENIED]


@pytest.mark.parametrize("credential", ["session", "token"])
def test_every_denied_route_refuses_a_recruiter_in_words(
    credential, recruiter_web, recruiter_token_client, settings, monkeypatch
):
    # Doors that are a 404 before authentication while dark are switched on, so the fence is seen.
    # Head-unit sign-in needs no switch any more: it is live, and the fence is its route list.
    settings.LEGION_MCP = True
    monkeypatch.setenv("LEGION_BOARD", "on")
    monkeypatch.setenv("LEGION_BOARD_ACTIONS", "on")
    client = recruiter_web if credential == "session" else recruiter_token_client
    wrong = []
    for path, cls in DENIED_ROUTES:
        expected = denied_refusal(RECRUITER_DENIED[view_key(cls)])
        for method in ("get", "post", "put", "patch", "delete"):
            response = getattr(client, method)(path, {}, format="json")
            if response.status_code == 415:  # a multipart-only upload door
                response = getattr(client, method)(path, {}, format="multipart")
            if response.status_code == 405:
                continue
            if response.status_code == 401 and path == "/mcp" and credential == "session":
                continue  # /mcp takes no browser session at all: refused before the fence
            detail = (getattr(response, "data", None) or {}).get("detail")
            if response.status_code != 403 or detail != expected:
                wrong.append((method.upper(), path, response.status_code, detail))
    assert wrong == []


def test_read_only_routes_refuse_a_recruiters_write_in_words(recruiter_web):
    me = recruiter_web.get("/api/auth/me")
    assert me.status_code == 200 and me.data["role"] == "recruiter"
    response = recruiter_web.patch("/api/auth/me", {"name": "Mallory"}, format="json")
    assert response.status_code == 403, response.data
    assert response.data["detail"].startswith(WRITE_REFUSAL_HEAD), response.data


# =============================================================================
# Issue #530: a visit gets /try (videos, resume, the assistant), never the web app
# =============================================================================

TOOL_ROUTES = [(p, c) for p, c in ROUTES if view_key(c) in RECRUITER_TOOL_ROUTES]

# Pages of the web app that no demo tool dispatches to: denied outright, by hand and by tool.
APP_ONLY_DENIED = (
    "household.households.HouseholdMeView",
    "procedures.views.ProcedureListView",
    "procedures.views.RunListView",
    "procedures.views.RunDetailView",
    "procedures.views.BranchReportView",
    # #537: tool routes since #530, and no tool dispatches to them.
    "api.changes.ChangesView",
    "api.event_skips.EventSkipDetailView",
    "api.fleet.MaintenanceScheduleViewSet",
    "api.fleet.ObdSampleBatchView",
    "api.fleet.ObdSampleCountView",
    "api.fleet.ObdSampleListView",
    "api.ledger.LedgerTransactionViewSet",
    "api.ledger.StatementViewSet",
    "api.ledger_spend.SpendView",
    "api.pantry.ReceiptLineItemViewSet",
    "api.pantry.ReceiptViewSet",
    "api.suggestion_pin_views.SuggestionPinCreateView",
    "api.suggestion_pin_views.SuggestionPinMineView",
    "api.voice_notes.VoiceNoteViewSet",
    "finance.figure_views.BudgetsView",
    "finance.figure_views.CashFlowView",
    "finance.figure_views.NetCashView",
    "finance.figure_views.NetWorthView",
    "finance.figure_views.RunwayView",
    "finance.figure_views.SafeToSpendView",
    "finance.views.FinanceAccountsView",
    "finance.views.SnapshotsView",
    "purchases.views.LastBoughtView",
)


def test_the_app_page_routes_are_denied_and_only_the_tools_own_routes_are_open():
    """Of the web app's page APIs, only the routed views a demo assistant tool dispatches to
    are tool routes (opened to that tool alone); every other one is denied outright. By hand a
    visit has sign-out and `GET /api/auth/me`, and nothing else of the app."""
    for key in (
        "api.events.EventListCreateView",
        "checklists.views.ChecklistListCreateView",
        "purchases.views.PurchaseListCreateView",
        "api.pantry.GroceryStapleViewSet",
        "api.fleet.VehicleViewSet",
        "api.places.PlaceViewSet",
    ):
        assert key in RECRUITER_TOOL_ROUTES, key
    for key in APP_ONLY_DENIED:
        assert key not in RECRUITER_TOOL_ROUTES, key
        assert RECRUITER_DENIED[key] == WEB_APP_REASON, key
    assert set(RECRUITER_ALLOWED) == {
        "household.views.LogoutView",
        "household.views.SessionLogoutView",
    }
    assert set(RECRUITER_READ_ONLY) == {"household.views.MeView"}
    assert WEB_APP_REFUSAL == denied_refusal(WEB_APP_REASON)


@pytest.mark.parametrize("credential", ["session", "token"])
def test_every_app_page_route_refuses_a_recruiter_by_hand(
    credential, recruiter_web, recruiter_token_client, visitor
):
    """403, in words, on every method of every page API, by session and by token alike."""
    from legacy.models.dates import Event

    client = recruiter_web if credential == "session" else recruiter_token_client
    assert len(TOOL_ROUTES) >= 20
    app_only = [(p, c) for p, c in ROUTES if view_key(c) in APP_ONLY_DENIED]
    assert {view_key(c) for _p, c in app_only} == set(APP_ONLY_DENIED)
    wrong = []
    for path, _cls in TOOL_ROUTES + app_only:
        for method in ("get", "post", "put", "patch", "delete"):
            response = getattr(client, method)(path, {"title": "by hand"}, format="json")
            if response.status_code == 405:
                continue
            detail = (getattr(response, "data", None) or {}).get("detail")
            if response.status_code != 403 or detail != WEB_APP_REFUSAL:
                wrong.append((method.upper(), path, response.status_code, detail))
    assert wrong == []
    assert not Event.objects.filter(household=visitor.household, title="by hand").exists()


def _forgeries(attr: str) -> list[dict]:
    """Every way a browser could try to say what only `call_route` says: the mark's REAL
    attribute name (`engine_mcp.dispatch._TOOL_DISPATCH_ATTR`) and its header form, in a
    header, a query parameter, a body field and a cookie."""
    header = "HTTP_" + attr.upper().lstrip("_")
    return [
        {"headers": {header: "1", f"HTTP_{attr.upper()}": "1"}},
        {"query": f"?{attr}=1&{attr.lstrip('_')}=true"},
        {"body": {attr: True, attr.lstrip("_"): True}},
        {"cookie": attr},
    ]


def test_a_forged_dispatch_mark_on_a_browser_request_is_still_refused(recruiter_web):
    """The mark lives on the Python request object `call_route` builds. Nothing a browser
    sends (a header, a query parameter, a body field, a cookie) can set it. The name used is
    the real one: a forgery under any other name proves nothing, which is how the first version
    of this test passed whether or not the mark could be forged (#537)."""
    from engine_mcp.dispatch import _TOOL_DISPATCH_ATTR

    for forgery in _forgeries(_TOOL_DISPATCH_ATTR):
        extra = dict(forgery.get("headers", {}))
        if "cookie" in forgery:
            recruiter_web.cookies[forgery["cookie"]] = "1"
        read = recruiter_web.get(f"/api/places/{forgery.get('query', '')}", **extra)
        assert read.status_code == 403, forgery
        assert read.data["detail"] == WEB_APP_REFUSAL
        body = {"title": "x", **forgery.get("body", {})}
        write = recruiter_web.post(
            f"/api/events{forgery.get('query', '')}", body, format="json", **extra
        )
        assert write.status_code == 403, forgery
        assert write.data["detail"] == WEB_APP_REFUSAL


def test_only_the_python_attribute_marks_a_request_as_a_tool_dispatch():
    """`is_tool_dispatch` reads the attribute and nothing else: not META, GET, POST, COOKIES,
    the session, and not a truthy non-True value."""
    from django.test.client import RequestFactory

    from engine_mcp.dispatch import _TOOL_DISPATCH_ATTR, is_tool_dispatch

    forged = RequestFactory().post(
        f"/api/places/?{_TOOL_DISPATCH_ATTR}=1",
        {_TOOL_DISPATCH_ATTR: "1"},
        **{"HTTP_" + _TOOL_DISPATCH_ATTR.upper().lstrip("_"): "1"},
    )
    forged.COOKIES[_TOOL_DISPATCH_ATTR] = "1"
    forged.session = {_TOOL_DISPATCH_ATTR: True}
    assert is_tool_dispatch(forged) is False
    forged.META[_TOOL_DISPATCH_ATTR] = True
    assert is_tool_dispatch(forged) is False
    setattr(forged, _TOOL_DISPATCH_ATTR, "yes")
    assert is_tool_dispatch(forged) is False
    setattr(forged, _TOOL_DISPATCH_ATTR, True)
    assert is_tool_dispatch(forged) is True


def test_the_try_page_doors_still_answer_a_recruiter(visitor, google):  # noqa: F811
    """What /try and its assistant call from the browser (traced 2026-12-01 from
    `routes/try.tsx` and its imports), as a literal list. The heavier POST doors are pinned
    as a recruiter by their own suites: the turn (`test_assistant_cascade.py`), chips
    (`test_demo_suggestions.py`), the shop (`test_demo_store_rep.py`), media and assets
    (`test_recruiter_media.py`, `test_demo_modals.py`), the conversation record
    (`test_web_conversation.py`) and enter (`test_demo_enter.py`)."""
    from demo.models import DemoVisit, RecruiterContent
    from tests.test_recruiter_content import fake_content

    RecruiterContent.objects.create(content=fake_content())
    token, _raw = _visitor_token(visitor)
    DemoVisit.objects.create(
        user=visitor, token=token, household=visitor.household, expires_at=token.expires_at
    )
    recruiter_web = _recruiter_browser(visitor, token)
    for path in (
        "/api/auth/csrf",
        "/api/auth/me",
        "/api/demo/session",
        "/api/demo/content",
        "/api/assistant/companion",
        "/api/assistant/session",
    ):
        response = recruiter_web.get(path)
        assert response.status_code == 200, (path, response.status_code, response.content[:300])
    assert _start(recruiter_web).status_code == 200
    listed = _tool(recruiter_web, "list_events", {})
    assert listed.status_code == 200 and listed.data["is_error"] is False, listed.data
    written = _tool(recruiter_web, "add_event", {"fields": {"title": "Through the tool"}})
    assert written.status_code == 200 and written.data["is_error"] is False, written.data


def _drive_every_dispatching_demo_tool(client):
    """Runs each demo tool that reaches a routed view (`engine_mcp.dispatch.call_route`) as the
    visitor, on rows the visit made itself, and returns every call's (tool, is_error)."""
    results = []

    def run(name, args):
        response = _tool(client, name, args)
        assert response.status_code == 200, (name, response.status_code, response.data)
        results.append((name, response.data["is_error"], response.data["text"]))
        return response.data

    run("create_checklist", {"name": "Trip"})
    from checklists.models import Checklist

    cl = Checklist.objects.get(name="Trip")
    run("add_checklist_item", {"checklist_id": str(cl.id), "text": "tent"})
    item = cl.items.get(text="tent")
    ids = {"checklist_id": str(cl.id), "item_id": str(item.id)}
    run("tick_checklist_item", {**ids, "date": "2026-10-02"})
    run("untick_checklist_item", {**ids, "date": "2026-10-02"})
    run("remove_checklist_item", ids)
    run("archive_checklist", {"checklist_id": str(cl.id)})
    run("add_event", {"fields": {"title": "Standup", "starts_at": "2026-10-06T09:00:00Z",
                                 "repeat_kind": "WEEKLY", "repeat_every": 1,
                                 "repeat_days_of_week": "TUESDAY", "repeat_end_kind": "NEVER"}})
    from legacy.models.dates import Event

    event = Event.objects.get(title="Standup")
    run("update_event", {"id": str(event.id), "fields": {"title": "Standup 2"}})
    run("skip_event_occurrence", {"id": str(event.id), "date": "2026-10-13"})
    run("delete_event", {"id": str(event.id)})
    run("log_purchase", {"item": "shampoo", "date": "2026-10-02"})
    from purchases.models import Purchase

    purchase = Purchase.objects.get(item="shampoo")
    run("delete_purchase", {"id": str(purchase.id)})
    run("write_record", {"table": "places", "identity": "home",
                         "fields": {"latitude": 1.5, "longitude": 2.5}})
    run("rename_place", {"from": "home", "to": "cottage"})
    run("delete_record", {"table": "places", "identity": "cottage"})
    return results


def _any_identity(viewset) -> str:
    kind = viewset.identity_url_converter
    return str(uuid.uuid4()) if kind == "uuid" else "1" if kind == "int" else "x"


def test_every_demo_tool_that_dispatches_still_works_for_a_visitor(visitor, google, monkeypatch):  # noqa: F811
    token, _raw = _visitor_token(visitor)
    client = _recruiter_browser(visitor, token)
    assert _start(client).status_code == 200
    results = _drive_every_dispatching_demo_tool(client)
    failed = [(name, text) for name, is_error, text in results if is_error]
    assert failed == []
    assert {name for name, _e, _t in results} == {
        "create_checklist", "add_checklist_item", "tick_checklist_item",
        "untick_checklist_item", "remove_checklist_item", "archive_checklist", "add_event",
        "update_event", "skip_event_occurrence", "delete_event", "log_purchase",
        "delete_purchase", "write_record", "rename_place", "delete_record",
    }


def test_the_tool_routes_are_exactly_the_views_the_demo_tools_dispatch_to(
    visitor, google, monkeypatch  # noqa: F811
):
    """Narrow-only (#537): a view named in `RECRUITER_TOOL_ROUTES` that no demo tool reaches
    is attack surface for nothing. The fence is spied on, every recruiter tool that calls
    `call_route` is run, and the views it was asked about are the whole table."""
    from engine_mcp.tools import DELETABLE, WRITABLE
    from household import permissions

    seen: set[str] = set()
    real = permissions.route_refusal

    def spy(view, method, safe_methods, *, tool_dispatch=False):
        if tool_dispatch:
            seen.add(view_key(view))
        return real(view, method, safe_methods, tool_dispatch=tool_dispatch)

    monkeypatch.setattr(permissions, "route_refusal", spy)
    token, _raw = _visitor_token(visitor)
    client = _recruiter_browser(visitor, token)
    assert _start(client).status_code == 200
    _drive_every_dispatching_demo_tool(client)
    # The record tools reach whichever table's own viewset: every table a visit may name.
    for table in sorted(RECRUITER_TABLES):
        if table in WRITABLE:
            _tool(client, "write_record", {"table": table, "fields": {},
                                           "identity": _any_identity(WRITABLE[table])})
        if table in DELETABLE:
            _tool(client, "delete_record", {"table": table,
                                            "identity": _any_identity(DELETABLE[table])})
    assert seen == set(RECRUITER_TOOL_ROUTES), (
        sorted(set(RECRUITER_TOOL_ROUTES) - seen),
        sorted(seen - set(RECRUITER_TOOL_ROUTES)),
    )


def _dispatching_request(visitor, token):
    """The outer request a recruiter's tool door hands `call_route`: the visitor, signed in by
    a session tied to its live visitor token."""
    from django.contrib.sessions.backends.db import SessionStore
    from django.test.client import RequestFactory
    from rest_framework.request import Request

    raw = RequestFactory().post("/api/assistant/tool")
    raw._force_auth_user = visitor
    raw._force_auth_token = None
    session = SessionStore()
    session[DEMO_TOKEN_SESSION_KEY] = token.pk
    session.create()
    raw.session = session
    return Request(raw)


def test_a_tool_dispatch_reaches_a_page_route_and_never_a_denied_one(visitor):
    from engine_mcp.dispatch import call_route
    from legacy.models.dates import Event

    token, _raw = _visitor_token(visitor)
    outer = _dispatching_request(visitor, token)
    assert call_route(outer, "GET", "/api/places/").status_code == 200
    created = call_route(outer, "POST", "/api/events", {"title": "From a tool"})
    assert created.status_code == 201, created.data
    assert Event.objects.get(title="From a tool").household_id == visitor.household.id
    for path, key in (
        ("/api/body/bodyweight_logs/", "api.body.BodyweightLogViewSet"),
        ("/api/households/me", "household.households.HouseholdMeView"),
        ("/api/procedures/runs", "procedures.views.RunListView"),
    ):
        response = call_route(outer, "GET", path)
        assert response.status_code == 403, path
        assert response.data["detail"] == denied_refusal(RECRUITER_DENIED[key]), path


def test_a_tool_dispatch_after_the_visit_ended_is_refused(visitor):
    from engine_mcp.dispatch import call_route

    token, _raw = _visitor_token(visitor)
    outer = _dispatching_request(visitor, token)
    token.revoked_at = timezone.now()
    token.save(update_fields=["revoked_at"])
    response = call_route(outer, "GET", "/api/places/")
    assert response.status_code == 403
    assert response.data["detail"] == RECRUITER_VISIT_OVER


def test_the_read_scoped_visitor_token_still_cannot_write(recruiter_token_client):
    """The web-app fence answers first now (#530); the token's read scope stays behind it."""
    response = recruiter_token_client.post("/api/events", {"title": "x"}, format="json")
    assert response.status_code == 403
    assert response.data["detail"] == WEB_APP_REFUSAL


def test_mcp_refuses_a_recruiter_token(recruiter_token_client, settings):
    settings.LEGION_MCP = True
    response = recruiter_token_client.post(
        "/mcp",
        {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
        format="json",
        HTTP_ACCEPT="application/json, text/event-stream",
    )
    assert response.status_code == 403
    assert response.data["detail"] == denied_refusal(RECRUITER_DENIED[view_key(McpView)])


def test_an_unclassified_view_is_refused(visitor, monkeypatch):
    """Run-time default deny: take a view off the tool routes and the fence
    refuses it, in words, even to a tool's own dispatch."""
    from engine_mcp.dispatch import call_route
    from household import recruiter_routes

    monkeypatch.setattr(
        recruiter_routes,
        "RECRUITER_TOOL_ROUTES",
        recruiter_routes.RECRUITER_TOOL_ROUTES - {"api.places.PlaceViewSet"},
    )
    token, _raw = _visitor_token(visitor)
    response = call_route(_dispatching_request(visitor, token), "GET", "/api/places/")
    assert response.status_code == 403
    assert response.data["detail"] == unclassified_refusal()


def test_changes_feed_refuses_a_recruiter_by_hand(recruiter_web):
    for params in ({"aspects": "body"}, {}):
        response = recruiter_web.get("/api/changes", params)
        assert response.status_code == 403
        assert response.data["detail"] == WEB_APP_REFUSAL


def test_a_recruiter_outside_a_demo_visit_household_is_refused_everywhere(db):
    """A recruiter made before ticket 13 (in the shared demo household) is an
    ended visit: nothing, the assistant included."""
    shared = Household.objects.create(name="Demo")
    user = User.objects.create_user(email="old-visitor@demo.invalid")
    HouseholdMember.objects.create(user=user, household=shared, role=HouseholdMember.RECRUITER)
    token, _raw = _visitor_token(user)
    client = _recruiter_browser(user, token)
    for path in ("/api/places/", "/api/auth/me"):
        response = client.get(path)
        assert response.status_code == 403
        assert response.data["detail"] == RECRUITER_VISIT_OVER
    assert _tool(client, "list_events", {}).status_code == 403
    response = client.post("/api/events", {"title": "x"}, format="json")
    assert response.status_code == 403


def test_a_recruiter_token_cannot_open_the_assistant(recruiter_token_client, google):  # noqa: F811
    """The assistant is session-only (web-assistant ticket 02) for a recruiter
    too: the visitor token is not a voice credential."""
    assert _start(recruiter_token_client).status_code == 403
    assert google.sent == []


# =============================================================================
# Expiry reaches both credentials
# =============================================================================


def test_an_expired_visitor_token_refuses_in_words(visitor):
    _token, raw = _visitor_token(visitor, expires_in=-timedelta(seconds=1))
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw}")
    response = client.get("/api/auth/me")
    assert response.status_code == 401
    assert "expired" in str(response.data["detail"])


def test_a_session_dies_with_its_visitor_token(visitor, google):  # noqa: F811
    token, _raw = _visitor_token(visitor)
    client = _recruiter_browser(visitor, token)
    assert _tool(client, "list_events", {}).status_code == 200
    token.expires_at = timezone.now() - timedelta(seconds=1)
    token.save(update_fields=["expires_at"])
    response = _tool(client, "list_events", {})
    assert response.status_code == 403
    assert response.data["detail"] == RECRUITER_VISIT_OVER
    token.expires_at = timezone.now() + timedelta(hours=1)
    token.revoked_at = timezone.now()
    token.save(update_fields=["expires_at", "revoked_at"])
    assert _tool(client, "list_events", {}).status_code == 403


def test_a_recruiter_session_with_no_visitor_token_is_refused(visitor):
    client = APIClient()
    client.force_login(visitor)
    response = client.post("/api/assistant/tool", {"name": "list_events"}, format="json")
    assert response.status_code == 403
    assert response.data["detail"] == RECRUITER_VISIT_OVER


def test_a_token_with_no_expiry_still_works(auth_client):
    assert auth_client.get("/api/auth/me").status_code == 200


def test_setup_json_never_names_an_excluded_tool(recruiter_web, google):  # noqa: F811
    assert _start(recruiter_web).status_code == 200
    body = json.dumps(google.sent[0]["body"])
    for name in RECRUITER_EXCLUDED:
        assert f'"name": "{name}"' not in body, name
