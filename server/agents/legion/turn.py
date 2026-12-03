"""One agent turn on the engine: LEGION's wiring around the reusable graph.

`run_turn` is a generator of `Event`s, used by the dark endpoint (`agents/views.py`) and the eval
runner (`agents/evals/runner.py`) alike, so the eval measures the code that would answer.

What it adds around the graph:
- the conversation and turn rows, and the history of the conversation's earlier turns;
- a bracketed context line ahead of what the person said: the household's clock, today and
  tomorrow (plan section 4.3: per-turn context stays out of the cacheable prefix);
- the route: a recruiter or a member over the daily cap (`llm/cap.py`) is refused at the route and
  nothing calls the model; else the code router (`router.py`, ADR 0096) picks the generalist or a
  specialist for a spoken turn, and runs the one read the question plainly asks for before the
  model's first round (ADR 0097); every other caller (the late-answer runner) names its spec;
- the system prompt: the locked text from code (`agents/specs/locked.py`), then the spec's own;
- spend: each model round is one `llm_usage` row (`feature="agent_turn"`), so the member cap sees
  agent spend, plus an `agents_model_call` row with the numbers.
"""

from __future__ import annotations

import hashlib
import logging
import time
from datetime import datetime, timedelta
from datetime import timezone as dt_timezone
from functools import cache
from pathlib import Path

from django.db import IntegrityError, transaction
from django.db.models import Max
from django.utils import timezone as dj_timezone

from agents.graph.nodes import NodeContext, turn_graph
from agents.graph.state import TurnState
from agents.legion import carry, guards, late, relay_turn, router
from agents.legion import client_facts as facts_of
from agents.legion.gateway import LegionGateway
from agents.legion.hold import TurnHold
from agents.legion.mail.send_gate import TTL_S
from agents.legion.retention import prune
from agents.legion.spoken import spoken_turn
from agents.legion.store import TurnStore
from agents.models import TURN_CANCELLED, AgentConversation, AgentTurn
from agents.runtime import events as ev
from agents.runtime.loop import LoopHooks
from agents.runtime.model import ModelClient, Usage
from agents.specs.locked import LOCKED
from agents.voice import distress_phrases
from assistant.prompt import member_fact, time_fact
from headunit_signin import scope as headunit_scope
from household.models import is_recruiter
from household.tenancy import household_of
from household.timezones import utc_offset_minutes, zone_named
from llm import cap as member_cap
from llm import client as llm_client

FEATURE = "agent_turn"
# The route reason of a turn the gentle check answered (`agents/voice/distress_phrases.py`).
GENTLE_DISTRESS = "gentle_distress"
log = logging.getLogger(__name__)
DUPLICATE_WORDS = "Nothing was run again: this turn was already posted."
RECRUITER_REFUSAL = (
    "Nothing was answered: the engine's agent turn is not open to a demo visit. The demo's "
    "assistant has its own door."
)
# Per-token prices in hundredths of a micro-dollar: `llm/client.py`'s list prices, and the cached
# rate the repo quotes for flash-lite ($0.03 / 1M, plan section 7). ESTIMATES.
CACHED_MICRO_USD_PER_TOKEN_X100 = 3

_AGENTS_DIR = Path(__file__).resolve().parent.parent


@cache
def graph_version() -> str:
    """A short hash of `server/agents` (code and specs): what a conversation pins (plan 17)."""
    digest = hashlib.sha256()
    for path in sorted(_AGENTS_DIR.rglob("*")):
        if (
            path.is_file()
            and path.suffix in (".py", ".yaml", ".md", ".lock")
            and ("evals" not in path.parts and "migrations" not in path.parts)
        ):
            digest.update(path.relative_to(_AGENTS_DIR).as_posix().encode())
            digest.update(path.read_bytes().replace(b"\r\n", b"\n"))
    return digest.hexdigest()[:12]


def cost_of(usage: Usage) -> int:
    uncached = max(usage.prompt_tokens - usage.cached_tokens, 0)
    hundredths = (
        uncached * llm_client.INPUT_MICRO_USD_PER_TOKEN_X100
        + usage.cached_tokens * CACHED_MICRO_USD_PER_TOKEN_X100
        + usage.output_tokens * llm_client.OUTPUT_MICRO_USD_PER_TOKEN_X100
    )
    return -(-hundredths // 100)


def local_now(request, now: datetime, device_offset: int | None = None):
    """`now` on the turn's local clock: `(local, offset, from_household)`. `device_offset`: the
    device's own UTC offset in minutes (`client_facts`), which wins over the household's zone."""
    household = household_of(request)
    zone_name = getattr(household, "timezone", None)
    zone = zone_named(zone_name)
    offset = utc_offset_minutes(zone_name, now) if zone is not None else None
    local = now.astimezone(zone) if zone is not None else now
    from_household = True
    if device_offset is not None:
        offset, from_household = device_offset, False
        local = now.astimezone(dt_timezone(timedelta(minutes=device_offset)))
    return local, offset, from_household


def context_line(request, now: datetime, device_offset: int | None = None) -> str:
    """`device_offset`: the device's own UTC offset in minutes (`client_facts`), which wins over
    the household's zone for "today" and "tomorrow"; the time itself is the engine's clock."""
    local, offset, from_household = local_now(request, now, device_offset)
    today = local.date()
    tomorrow = today + timedelta(days=1)
    # T3b review B4: a head unit's turn is not told the member's name; whoever holds the unit may
    # not be him. The clock stays.
    first = "" if headunit_scope.is_headunit(request) else getattr(request.user, "first_name", "")
    first = first or ""
    clock = time_fact(now, offset, from_household=from_household)
    return (
        f"[Context, not said by the person: {clock} Today is {today:%A} {today.isoformat()}; "
        f"tomorrow is {tomorrow:%A} {tomorrow.isoformat()}. {member_fact(first)}]"
    )


def user_turn(request, now: datetime, facts: dict, transcript: str) -> dict:
    """His turn as the model reads it: the bracketed context line, the limb's notes, his words
    last (`run_turn`, and the draft round of `preempt.py`, which must build the same)."""
    parts = [context_line(request, now, facts.get("utc_offset_minutes"))]
    parts += facts_of.context_notes(facts)
    return {"role": "user", "parts": [*({"text": text} for text in parts), {"text": transcript}]}


def system_for(spec, state) -> str:
    return f"{LOCKED}\n\n{spec.prompt}"


def route(request, agent: str = "generalist", decision: router.RouteDecision | None = None):
    """The graph's route: refusals first (a recruiter, a member over the cap), then the code
    router's `decision` for a spoken turn, else `agent` alone. Asked twice in a turn (`run_turn`
    asks before the router's read, the graph's route node asks again) it answers the same, one
    query."""
    answered: list[dict] = []

    def decide(state: TurnState) -> dict:
        if not answered:
            answered.append(_route_of(request, agent, decision))
        return answered[0]

    return decide


def _route_of(request, agent: str, decision: router.RouteDecision | None) -> dict:
    if is_recruiter(request.user):
        return {"agents": [], "reason": router.RECRUITER, "refusal": RECRUITER_REFUSAL}
    if member_cap.over_cap(request.user):
        return {"agents": [], "reason": router.MEMBER_CAP, "refusal": member_cap.USED_UP}
    if decision is not None:
        return decision.to_route()
    return {"agents": [agent], "reason": "single_spec"}


def mail_draft_live(conversation) -> bool:
    """The conversation holds a mail draft still sendable (15 minutes, `mail/send_gate.TTL_S`): a
    bare "send" then routes to the mail specialist (`router.decide`)."""
    draft = conversation.mail_draft or {}
    return bool(draft.get("draft_id")) and time.time() - float(draft.get("at") or 0) <= TTL_S


def previous_route(conversation, before_seq: int | None = None) -> str:
    """The spec name the conversation's last turn was routed to (`generalist` when none, or the
    turn was refused or answered by code): what a follow-up or a yes keeps (`router.decide`)."""
    turns = conversation.turns
    if before_seq is not None:
        turns = turns.filter(seq__lt=before_seq)
    agents = turns.order_by("-seq").values_list("route_agents", flat=True).first() or []
    name = agents[0] if agents else router.GENERALIST
    try:
        router.spec_for(name)
    except KeyError:
        return router.GENERALIST
    return name


def open_conversation(request, conversation_id=None, client: str = "phone") -> AgentConversation:
    """The member's own conversation `conversation_id`, or a new one. Another member's id (or
    another household's) is never found: it starts a new conversation instead."""
    found = existing_conversation(request, conversation_id, client)
    if found is not None:
        return found
    if headunit_scope.is_headunit(request):
        client = headunit_scope.TURN_CLIENT
    return AgentConversation.objects.create(
        household=household_of(request),
        owner_user=request.user,
        client=client,
        graph_version=graph_version(),
    )


def existing_conversation(request, conversation_id, client: str = "phone"):
    """The member's own conversation `conversation_id`, or None (`open_conversation` then makes
    one). Reads only."""
    if not conversation_id:
        return None
    mine = AgentConversation.objects.filter(
        pk=conversation_id, household=household_of(request), owner_user=request.user
    )
    if headunit_scope.is_headunit(request):
        # T3b: a head unit's token keeps to the unit's own conversations: never the member's
        # phone or web history, whatever id it sends.
        mine = mine.filter(client=headunit_scope.TURN_CLIENT)
    return mine.first()


def run_turn(
    request,
    transcript: str,
    model: ModelClient,
    *,
    conversation: AgentConversation,
    now: datetime | None = None,
    do_prune: bool = True,
    observe=None,
    agent: str = "generalist",
    feature: str = FEATURE,
    tool_limit=None,
    voice: dict | None = None,
    go: bool = True,
    client_facts: dict | None = None,
    turn_id=None,
):
    """Yields the turn's events; returns its final `TurnState`. `agent` and `feature` are the
    spec that answers and the `llm_usage` feature it is metered under: the late-answer runner
    (`late.py`) passes its read-only `background` spec and its own feature, and `tool_limit`, its
    cap on calls (`LegionGateway.limit`). `voice`: how the voice door answers this turn
    (`{"spoken", "exact"}`), kept with a pause on a limb so the rest of the turn is answered the
    same way (`relay_turn.py`). `go` False: the turn is HELD until the phone's decision
    (`hold.py`); `client_facts`: what the limb says about the turn (`client_facts.py`, already
    validated)."""
    started = time.monotonic()
    now = now or dj_timezone.now()
    if do_prune:
        prune()
    seq = (conversation.turns.aggregate(m=Max("seq"))["m"] or 0) + 1
    # A turn of this conversation still paused on a limb is over now: his next turn began. And any
    # of his relayed turns elsewhere that went stale (`relay_turn.close_stale`).
    relay_turn.close_paused(conversation, seq)
    relay_turn.close_stale(conversation.household_id, conversation.owner_user_id)
    facts = dict(client_facts or {})
    # His turn, for a tool that saves only on his yes in a LATER turn (`board.ideas`).
    from board import ideas as board_ideas

    board_ideas.set_turn(request, conversation.id, seq, transcript)
    # What he heard of an earlier answer, before that history is read into this turn.
    facts_of.trim_heard(conversation, facts)
    try:
        with transaction.atomic():
            turn = AgentTurn.objects.create(
                **({"id": turn_id} if turn_id else {}),
                household_id=conversation.household_id,
                owner_user_id=conversation.owner_user_id,
                conversation=conversation,
                seq=seq,
                # A held turn's words are written at the phone's go (`store.py`), never on a take.
                transcript="" if not go else transcript,
                graph_version=graph_version(),
            )
    except IntegrityError:
        # The same client turn id raced in twice (`agents/turn_options.py`): it ran once.
        yield ev.error(DUPLICATE_WORDS)
        return None
    store = TurnStore(turn)
    hold = TurnHold(turn.pk, needed=not go)
    if hold.needed:
        store.held = hold
        store.transcript = transcript
    history: list[dict] = []
    for earlier in conversation.turns.filter(seq__lt=seq).order_by("seq"):
        history.extend(earlier.history or [])
    conversation.refresh_from_db(fields=["pending_confirm", "mail_draft"])
    pending = conversation.pending_confirm
    if pending and int(pending.get("until_seq", 0)) < seq:
        pending = None
    user_content = user_turn(request, now, facts, transcript)
    state = TurnState(
        turn_id=str(turn.pk),
        conversation_id=str(conversation.pk),
        seq=seq,
        household_id=str(conversation.household_id),
        member_id=str(conversation.owner_user_id),
        client=conversation.client,
        transcript=transcript,
        client_facts={
            "history_from": len(history),
            # The turn's own day and time, the context line's: what his day words mean
            # (`day_words.py`, read by the gateway for a date-taking call).
            "local": _local_fact(request, now, facts.get("utc_offset_minutes")),
            **({"voice": voice} if voice else {}),
            **({"test_mode": True} if facts.get("test_mode") else {}),
        },
        messages=[*history, user_content],
        pending_confirm=pending,
        graph_version=graph_version(),
    )
    yield ev.Event(
        "turn",
        {
            "turn_id": str(turn.pk),
            "conversation_id": str(conversation.pk),
            "seq": seq,
            "stream_no": 1,
        },
    )
    if facts.get("carry_tainted"):
        # The line before this turn read outside text (plan 1119 section 4b rule 5).
        state.add_taint(facts_of.CARRY)
        store.mark_taint(state)
    previous_taint = _taint_before(conversation, seq)
    if carry.carries(previous_taint):
        # The carry (ADR 0090 amended, 2026-11-21): the turn before read outside text, so no
        # write in this one either; one turn only (`carry.py`).
        state.add_taint(carry.PREVIOUS_TURN)
        store.mark_taint(state)
    gentle = distress_phrases.detect(transcript) if agent == router.GENERALIST else None
    if gentle is not None:
        # The gentle check (`agents/voice/distress_phrases.py`): distress words beside an ordinary
        # question get a fixed caring line and the 988 number from code, no model and no tool, and
        # the question offered back. The model's history keeps the question without the distress
        # words, so his next "yes" is answered as an ordinary turn. Kind only in the log.
        #
        # A HELD turn (`go: false`, the phone has not said the turn is the engine's) waits for the
        # go first, only on a hit so no other held turn gains latency: without it a turn the phone
        # then takes would have been answered here as well. No go means no line and no model: the
        # turn ends cancelled and `store.finish` blanks it, as for any taken turn.
        if hold.needed and hold.wait() != "go":
            state.status = TURN_CANCELLED
            yield ev.done("cancelled", "", False)
            store.finish(
                state, latency_ms=int((time.monotonic() - started) * 1000), first_sentence_ms=None
            )
            return state
        log.info("gentle_distress kind=%s", gentle.kind)
        state.messages[-1] = user_turn(request, now, facts, gentle.question)
        # His words are not kept (Kevin, 2026-12-02, memory drops a gentle turn): the turn row,
        # the checkpoints' `transcript` and the held write at the go all carry the bare question
        # instead. A crisis turn leaves no row at all; this leaves one, minus the words.
        state.transcript = gentle.question
        board_ideas.set_turn(request, conversation.id, seq, gentle.question)
        store.transcript = gentle.question
        AgentTurn.objects.filter(pk=turn.pk).update(transcript=gentle.question)
        yield from _code_answer(
            state, store, distress_phrases.LINE, started, reason=GENTLE_DISTRESS
        )
        return state
    late_may_run = not facts.get("test_mode") and (not late.enabled() or hold.wait() == "go")
    if agent == "generalist" and not pending and late_may_run:
        # The late-answer path (dark unless LEGION_LATE_ANSWERS=on). Not while a write waits for
        # his yes: that turn is his answer to it ("cancel that" then drops the write, as today).
        # Code's own answer to "look into X and tell me later", "anything pending?" or "cancel
        # that", with no model round; else the one line owed from earlier, said first and kept
        # out of this turn's model context.
        if late.enabled() and late.CARRY in previous_taint:
            # The last turn said a line built on web pages: no write in this one either.
            state.add_taint(late.AFTER_CARRY)
        handled = late.intercept(
            request, transcript, conversation.client, last_reply=_last_model_text(history)
        )
        if handled is not None:
            if handled.owed is not None and late.read_third_party(handled.owed):
                state.add_taint(late.CARRY)
                # Outside text in this turn's own reply: the stored turn keeps the stub, not the
                # words (`store.finish`, the checkpoints), as for any turn that read outside text.
                state.add_outside(late.SOURCE)
            yield from _code_answer(
                state,
                store,
                handled.text,
                started,
                handled.history,
                handled.owed,
                conversation.client,
            )
            return state
        line, more = late.claim(request, conversation.client)
        if line is not None:
            if late.read_third_party(line):
                state.add_taint(late.CARRY)
                store.mark_taint(state)
            yield late.late_event(line, more)
            # Resumed only once the consumer took the sentence: now it was said.
            late.deliver(line, conversation.client)

    # The spoken turn's route (`router.py`); any other caller names its spec and is never routed.
    decision = None
    if agent == router.GENERALIST:
        decision = router.decide(
            transcript,
            previous_route(conversation, seq),
            bool(pending),
            headunit_scope.is_headunit(request),
            state.client_facts["local"]["day"],
            mail_draft_live(conversation),
        )
        if facts.get("test_mode"):
            # A test-mode turn acts on nothing, and a read is the first thing it would do.
            decision = decision.without_reads()
        agent = decision.name
        store.agent = agent
    ctx = context(
        request,
        store,
        started,
        model=model,
        observe=observe,
        tool_limit=tool_limit,
        agent=agent,
        feature=feature,
        turn_hold=hold,
        decision=decision,
    )
    first_sentence_ms = None
    run = turn_graph().run(state, ctx, store)
    if decision is not None and decision.reads and not ctx.route(state).get("refusal"):
        run = _reads_first(state, ctx, decision, run)
    gen = spoken_turn(state, ctx, agent).run(run)
    try:
        while True:
            event = next(gen)
            if event.type == "sentence" and first_sentence_ms is None:
                first_sentence_ms = int((time.monotonic() - started) * 1000)
            yield event
    except StopIteration as stop:
        state = stop.value
    if hold.needed and hold.peek() is None:
        # The answer went out (`done` was sent); its record waits for the phone's word, so a turn
        # the phone takes leaves no words on the record as said.
        hold.wait()
    store.finish(
        state,
        latency_ms=int((time.monotonic() - started) * 1000),
        first_sentence_ms=first_sentence_ms,
    )
    return state


def context(
    request,
    store: TurnStore,
    started: float,
    *,
    model: ModelClient,
    observe=None,
    tool_limit=None,
    agent: str = "generalist",
    feature: str = FEATURE,
    turn_hold=None,
    decision: router.RouteDecision | None = None,
) -> NodeContext:
    """The graph's context for one of this member's turns, first stream or a relay's
    continuation: the gateway as the member, the route, spend metering and the pause saver."""

    def on_model_call(row: dict) -> None:
        store.model_call(row)
        llm_client.record(
            household=request.user.household,
            feature=feature,
            model=row["model"],
            user=request.user,
            usage={
                "prompt_tokens": row["prompt_tokens"],
                "output_tokens": row["output_tokens"],
                "total_tokens": (row["prompt_tokens"] or 0) + (row["output_tokens"] or 0),
            },
            cost_estimate_micro_usd=row["cost_micro_usd"],
        )

    return NodeContext(
        model=model,
        gateway=LegionGateway(
            request, recorder=store, observe=observe, limit=tool_limit, turn_hold=turn_hold
        ),
        route=route(request, agent, decision),
        spec=router.spec_for,
        system_for=system_for,
        hooks=LoopHooks(
            cancelled=store.cancelled, cost_of=cost_of, on_model_call=on_model_call, started=started
        ),
        is_yes=guards.is_yes,
        honesty=lambda s: guards.claims_unbacked_outcome(s.final_text, s.actions),
        suspend=relay_turn.suspender(store, request),
    )


def _reads_first(state: TurnState, ctx: NodeContext, decision: router.RouteDecision, rest):
    """The router's reads (`router.run_reads`), then the turn's own graph `rest`: one event
    stream, returning the final state."""
    yield from router.run_reads(state, ctx, decision)
    return (yield from rest)


def _local_fact(request, now: datetime, device_offset: int | None) -> dict:
    local = local_now(request, now, device_offset)[0]
    return {"day": local.date().isoformat(), "time": local.strftime("%H:%M")}


def _last_model_text(history: list[dict]) -> str:
    """The text of the last model turn in the conversation's history ("" when none)."""
    for item in reversed(history):
        if item.get("role") == "model":
            return " ".join(p.get("text", "") for p in item.get("parts") or []).strip()
    return ""


# How far back the carry looks past turns that were never answered (one query either way).
_LOOK_BACK = 5


def _taint_before(conversation: AgentConversation, seq: int) -> list:
    """The taint of the last turn before `seq` that counts: a cancelled turn that read nothing of
    its own (the phone took it, noise, a barge-in, or a carried turn cut off) was never answered,
    so it neither spends the carry nor counts as the turn before (`carry.py`)."""
    rows = (
        conversation.turns.filter(seq__lt=seq)
        .order_by("-seq")
        .values_list("status", "taint_sources")[:_LOOK_BACK]
    )
    for status, taint in rows:
        if status == TURN_CANCELLED and not carry.carries(taint):
            continue
        return list(taint or [])
    return []


def _code_answer(
    state: TurnState,
    store: TurnStore,
    words: str,
    started: float,
    history: bool = True,
    owed=None,
    client: str = "",
    reason: str = "late_answer",
):
    """A turn answered by code alone: one sentence, `done`, the turn row finished. The words join
    the conversation's history as the model's, so the next turn's model knows what was said;
    never when they carry an owed line (`history=False`): that text was not the model's."""
    state.route = {"agents": [], "reason": reason}
    state.status = "done"
    state.final_text = words
    if history:
        state.messages = [*state.messages, {"role": "model", "parts": [{"text": words}]}]
    yield ev.sentence(words)
    if owed is not None:
        # The sentence is out: only now is the line delivered and its text dropped.
        late.deliver(owed, client)
    yield ev.done("done", words, False, honesty_flag=False, pending_confirm=False)
    store.finish(state, latency_ms=int((time.monotonic() - started) * 1000), first_sentence_ms=0)


def cancel(request, turn_id) -> bool:
    """Marks the member's own running turn cancelled; checked between rounds and before every
    call (plan section 4.2). False when there is no such turn of theirs."""
    turns = AgentTurn.objects.filter(
        pk=turn_id, household=household_of(request), owner_user=request.user
    )
    if headunit_scope.is_headunit(request):
        turns = turns.filter(conversation__client=headunit_scope.TURN_CLIENT)
    return bool(turns.update(cancel_requested=True))
