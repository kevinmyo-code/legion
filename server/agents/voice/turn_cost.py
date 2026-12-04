"""What a spoken turn cost and how long its model rounds took, written where the trace and the
`agents_voice_turn` log line both read it (3b T6).

The trace's rule: a turn's `agents_turn.cost_micro_usd` is its model rounds only; a turn's TOTAL
is the sum of its `agents_model_call` rows, which now include one `node="stt"` row (`round=-1`)
for the speech-to-text the turn paid for, at the same figure as the member's `llm_usage` "stt"
row (`stage.stt_usage`). The log line then says the same number (`cost_micro_usd=` at its tail)
and carries the rounds, tokens and model time that were -1 before.

Only a turn with a row gets any of this. A crisis, a clip with nothing heard and a failed
transcription make no turn row (their words are not kept), so their speech cost stays in
`llm_usage` alone. A relay's continuation (`voice_resume`) reports the turn so far: the sum is
over every row the turn has, both streams'.

Nothing here may break a turn: every failure is logged and the line goes out without a tail.
"""

from __future__ import annotations

import logging
import threading
import time

from django.db import DatabaseError, transaction
from django.db.models import Count, Sum

from agents.models import AgentModelCall, AgentToolCall, AgentTurn
from agents.voice import stage

log = logging.getLogger(__name__)

# The router's decision time, handed from the turn (`legion/turn.py`) to the log line's settle by
# turn id. In process and bounded: a turn whose line never settles (a crash) leaves one small entry,
# and the oldest go first.
_ROUTER_MS: dict = {}
_ROUTER_LOCK = threading.Lock()
_ROUTER_KEEP = 256


def note_router(turn_id, ms: int) -> None:
    with _ROUTER_LOCK:
        _ROUTER_MS[str(turn_id)] = ms
        while len(_ROUTER_MS) > _ROUTER_KEEP:
            _ROUTER_MS.pop(next(iter(_ROUTER_MS)))


def _take_router(turn_id) -> int | None:
    with _ROUTER_LOCK:
        return _ROUTER_MS.pop(str(turn_id), None)


# When the turn's router decided and each graph node ended (`time.monotonic()`, the voice door's
# clock), handed to the log line's `path` the same way. Names only, never words.
_MARKS: dict = {}


def note_mark(turn_id, name: str) -> None:
    with _ROUTER_LOCK:
        _MARKS.setdefault(str(turn_id), []).append((name, time.monotonic()))
        while len(_MARKS) > _ROUTER_KEEP:
            _MARKS.pop(next(iter(_MARKS)))


def take_marks(turn_id, origin: float) -> list[tuple[str, int]]:
    """The turn's marks as ms from `origin` (the request's arrival); empty when none."""
    with _ROUTER_LOCK:
        marks = _MARKS.pop(str(turn_id), []) if turn_id else []
    return [(name, int((at - origin) * 1000)) for name, at in marks]


STT_NODE = "stt"
AGENT_NODE = "agent"
STT_AGENT = "voice"


def settle(turn_id, timings: dict, *, write_stt: bool) -> str:
    """The stream's end for a turn that has a row: writes its speech-to-text row (once, by the
    stream that heard the clip), fills `timings` with the turn's model rounds, and returns the
    log line's tail, ` turn=<id> cost_micro_usd=<sum of the turn's rows>`. "" when there is no
    turn or any of it failed."""
    if not turn_id:
        return ""
    try:
        with transaction.atomic():
            turn = AgentTurn.objects.filter(pk=turn_id).first()
            if turn is None:
                return ""
            if write_stt:
                _write_stt(turn, timings)
            _fill_rounds(turn, timings)
            router_ms = _take_router(turn.pk)
            if router_ms is not None:
                timings["router_ms"] = router_ms
            total = AgentModelCall.objects.filter(turn=turn).aggregate(s=Sum("cost_micro_usd"))
            return f" turn={turn.pk} cost_micro_usd={total['s'] or 0}"
    except DatabaseError:
        log.warning("agents voice: turn cost not written", exc_info=True)
        return ""


def _write_stt(turn: AgentTurn, timings: dict) -> None:
    prompt, out, cost = stage.stt_usage(timings)
    if not (prompt or out):
        return
    stt_ms = timings.get("stt_ms")
    AgentModelCall.objects.create(
        turn=turn,
        node=STT_NODE,
        agent=STT_AGENT,
        model="stt",
        round=-1,
        prompt_tokens=prompt,
        cached_tokens=0,
        output_tokens=out,
        first_token_ms=None,
        total_ms=stt_ms if isinstance(stt_ms, int) else None,
        cost_micro_usd=cost,
        household_id=turn.household_id,
        owner_user_id=turn.owner_user_id,
    )


def _fill_rounds(turn: AgentTurn, timings: dict) -> None:
    rounds = AgentModelCall.objects.filter(turn=turn, node=AGENT_NODE).aggregate(
        n=Count("pk"),
        prompt=Sum("prompt_tokens"),
        cached=Sum("cached_tokens"),
        out=Sum("output_tokens"),
        ms=Sum("total_ms"),
    )
    timings.update(
        rounds=rounds["n"],
        tools=AgentToolCall.objects.filter(turn=turn).count(),
        model_ms=rounds["ms"] or 0,
        prompt_tokens=rounds["prompt"] or 0,
        cached_tokens=rounds["cached"] or 0,
        output_tokens=rounds["out"] or 0,
    )
    per_round = AgentModelCall.objects.filter(turn=turn, node=AGENT_NODE).order_by("round", "pk")
    timings["round_detail"] = "|".join(
        f"{r.round}:ft{_n(r.first_token_ms)}/t{_n(r.total_ms)}"
        f"/in{_n(r.prompt_tokens)}/c{_n(r.cached_tokens)}"
        for r in per_round
    )
    per_tool = AgentToolCall.objects.filter(turn=turn).order_by("pk")
    timings["tool_detail"] = "|".join(f"{t.tool}:{_n(t.ms)}" for t in per_tool)


def _n(value) -> int:
    return -1 if value is None else value
