"""The MCP protocol half: the official SDK, driven once per request.

engine-mcp ticket 01 (Kevin, 2026-10-02) put the MCP server inside Django,
and ticket 02's research found the SDK 2.2 is ASGI on paper but can be driven
per request from synchronous code. This module is that bridge:

- **A fresh low-level `Server` and Starlette app per request.** The session
  manager's `run()` may be entered once per instance, and nothing here is
  meant to outlive the request: spec 2026-07-28 is stateless, and a legacy
  (2025-11-25) client gets `stateless_http=True`, so no `Mcp-Session-Id` is
  ever minted and no instance needs sticky routing on Cloud Run.
- **The low-level server, not `MCPServer`.** The registry (`tools.py`) owns
  each tool's JSON Schema and its result, `is_error` included; the
  decorator-based server would derive both from Python signatures instead.
- **The ORM runs on the request's own thread.** The view drives the ASGI app
  with `async_to_sync`, and `tools/call` hops back with
  `sync_to_async(thread_sensitive=True)`, which asgiref runs on the thread that
  called `async_to_sync`. So a tool uses the request's database connection (and
  inside a test, the test's transaction), never a stray worker thread's. The
  SDK's own default - sync tools on an anyio worker thread - would open a
  connection per thread that nothing closes.
- **Host checking is Django's.** `ALLOWED_HOSTS` has already validated the
  Host header by the time the view runs, and there is no cookie this endpoint
  honours (device tokens only), so the SDK's DNS-rebinding guard - which
  answers 421 to any public host it was not told about - is switched off
  rather than taught a second copy of `ALLOWED_HOSTS`.
"""

from __future__ import annotations

import contextvars

import mcp_types as types
from asgiref.sync import sync_to_async
from mcp.server.lowlevel import Server
from mcp.server.transport_security import TransportSecuritySettings

from engine_mcp.tools import TOOLS, refused, run_tool

MCP_PATH = "/mcp"

# Set by the view for the duration of one request. Read by `tools/call`.
CURRENT_REQUEST: contextvars.ContextVar = contextvars.ContextVar("engine_mcp_request")
# A dict the view owns; `tools/call` writes the tool's outcome into it so the
# audit row can record it without parsing the response body.
CALL_STATE: contextvars.ContextVar = contextvars.ContextVar("engine_mcp_call_state")

INSTRUCTIONS = (
    "LEGION's engine: one household's own records - events, checklists, the bought log, "
    "places, body, ledger, pantry, fleet. Every result says in words what happened; repeat "
    "it, and never report a write as done unless its result says it was committed. Rows "
    "marked UNVERIFIED and values marked ESTIMATES must be said as such."
)


def _as_mcp_tool(tool) -> types.Tool:
    # `run_procedure` is `writes=False` so a read-scoped token may run a read-only procedure,
    # but a procedure may write (after asking): it is not hinted read-only or idempotent.
    may_write = tool.writes or tool.name == "run_procedure"
    return types.Tool(
        name=tool.name,
        title=tool.title,
        description=tool.description,
        input_schema=tool.input_schema,
        annotations=types.ToolAnnotations(
            title=tool.title,
            read_only_hint=not may_write,
            destructive_hint=tool.destructive,
            idempotent_hint=True if not may_write else None,
            open_world_hint=False,
        ),
    )


# Tools whose whole point is a picture on a screen (arch-diagrams ticket 01). The web door draws
# their card; nothing behind `/mcp` does (the phone's `ServerCards.parse` answers null for a
# `diagram` card, the head unit draws no cards, Claude Code has no screen). So `/mcp` neither lists
# nor runs them: a result saying "on the screen now" would be an outcome nobody observed
# (CLAUDE.md section 7).
SCREEN_ONLY_TOOLS: frozenset[str] = frozenset({"show_diagram"})

# Tools whose structured result carries text only code may speak (`board_status`: the factory
# board's cards; `lab_status`: the lab's card titles and session names). A `/mcp` client's model
# could read `structuredContent`, so `/mcp` neither lists nor runs them; the phone reads
# `GET /api/board` and `GET /api/lab` instead.
CODE_SPOKEN_ONLY_TOOLS: frozenset[str] = frozenset({"board_status", "lab_status"})
# Tools that write only on the member's yes in a LATER turn (Kevin, 2026-11-22, "read it back
# first": `add_backlog_idea`). `/mcp` cannot tell one of his turns from the next (a sub-agent may
# call twice in one breath), so it neither lists nor runs them; the phone has its own gated path
# (`claude_session` action `idea`, which calls `/api/board/ideas`).
LATER_YES_ONLY_TOOLS: frozenset[str] = frozenset({"add_backlog_idea"})
NOT_ON_MCP: frozenset[str] = SCREEN_ONLY_TOOLS | CODE_SPOKEN_ONLY_TOOLS | LATER_YES_ONLY_TOOLS

CODE_SPOKEN_REFUSAL = (
    "Nothing was read. {name} is spoken by LEGION's own voice and is not offered here; the "
    "phone and the web read it themselves."
)

LATER_YES_REFUSAL = (
    "Nothing was written. {name} saves only on a yes in the person's next turn, which this "
    "client cannot tell apart; the phone and the web assistant offer it themselves."
)

SCREEN_ONLY_REFUSAL = (
    "Nothing was read. Nothing was shown either: {name} draws a picture in LEGION's web app, "
    "and this client has no screen that can show it. Say plainly that the diagram can be seen "
    "on the web, and never describe one you were not shown."
)


def _tools_for_request(request):
    """The registry, less what this caller may not run at all (`assistant.surface.member_refusal`,
    the per-member fence the web assistant reads), with `run_procedure`'s `name` enum narrowed to
    the procedures this caller may run (procedures ticket 12). Reads the ORM, so it runs on the
    request's thread.

    The declaration and the door read the SAME fence (`_call_tool` below), which is the property
    `surface.py`'s own docstring warns about: a client told about a tool the door refuses will
    call it and be told no."""
    from assistant.surface import member_refusals
    from household.tenancy import household_of
    from procedures.listing import tool_for

    household = household_of(request) if request is not None else None
    user = getattr(request, "user", None)
    offered = [tool for tool in TOOLS if tool.name not in NOT_ON_MCP]
    # One pass for the whole registry: the per-name call costs a query (`member_refusals`).
    fenced = member_refusals(user, [tool.name for tool in offered])
    return [
        tool_for(tool, user, household) if tool.name == "run_procedure" else tool
        for tool in offered
        if tool.name not in fenced
    ]


async def _list_tools(ctx, params) -> types.ListToolsResult:
    request = CURRENT_REQUEST.get(None)
    tools = await sync_to_async(_tools_for_request, thread_sensitive=True)(request)
    return types.ListToolsResult(tools=[_as_mcp_tool(tool) for tool in tools])


def _member_refusal(request, name: str, args: dict | None) -> str | None:
    """The per-member fence, read on this request's thread because it reads the ORM."""
    from assistant.surface import member_refusal

    return member_refusal(name, getattr(request, "user", None), args)


async def _call_tool(ctx, params) -> types.CallToolResult:
    request = CURRENT_REQUEST.get()
    # The door's own refusals first: a tool this door never offers is refused for that reason,
    # whoever is asking. Then the per-member fence, which is the same one the web assistant
    # reads, so neither door can be narrowed without the other.
    if params.name in SCREEN_ONLY_TOOLS:
        result = refused(SCREEN_ONLY_REFUSAL.format(name=params.name))
    elif params.name in CODE_SPOKEN_ONLY_TOOLS:
        result = refused(CODE_SPOKEN_REFUSAL.format(name=params.name))
    elif params.name in LATER_YES_ONLY_TOOLS:
        result = refused(LATER_YES_REFUSAL.format(name=params.name))
    else:
        fenced = await sync_to_async(_member_refusal, thread_sensitive=True)(
            request, params.name, params.arguments or {}
        )
        if fenced is not None:
            result = refused(fenced)
        else:
            result = await sync_to_async(run_tool, thread_sensitive=True)(
                request, params.name, params.arguments or {}
            )
    state = CALL_STATE.get(None)
    if state is not None:
        state["outcome"] = result.outcome
    # The tool's card (`engine_mcp/cards.py`) rides in `_meta`, beside the result and never in its
    # text or structuredContent, so the phone can draw it from ask_engine without the sub-agent
    # model ever reading it.
    return types.CallToolResult(
        content=[types.TextContent(type="text", text=result.text)],
        structured_content=result.structured,
        is_error=result.is_error,
        meta={"card": result.card} if result.card is not None else None,
    )


def build_app():
    """One server, one app, one session manager: for one request."""
    server = Server(
        "legion-engine",
        version="1",
        instructions=INSTRUCTIONS,
        on_list_tools=_list_tools,
        on_call_tool=_call_tool,
    )
    app = server.streamable_http_app(
        streamable_http_path=MCP_PATH,
        json_response=True,
        stateless_http=True,
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )
    return app, server.session_manager


async def handle(scope: dict, body: bytes) -> tuple[int, list[tuple[bytes, bytes]], bytes]:
    """Run one HTTP request through the SDK and collect its answer."""
    app, session_manager = build_app()
    received = False

    async def receive():
        nonlocal received
        if received:
            return {"type": "http.disconnect"}
        received = True
        return {"type": "http.request", "body": body, "more_body": False}

    status = 500
    headers: list[tuple[bytes, bytes]] = []
    chunks: list[bytes] = []

    async def send(message):
        nonlocal status, headers
        if message["type"] == "http.response.start":
            status = message["status"]
            headers = list(message.get("headers", []))
        elif message["type"] == "http.response.body":
            chunks.append(message.get("body", b""))

    async with session_manager.run():
        await app(scope, receive, send)
    return status, headers, b"".join(chunks)
