"""`run_turn`'s prompt-kind side (`kinds.PROMPT_KINDS`): the engine speaks first.

What a prompt turn is, and is not (the line `kinds.py` draws):

- **No words of his.** The row's `transcript` is blank, and the turn skips every path that reads
  his words: the gentle-distress check, the router, the late-answer path, the board's turn marker
  and the closing of a paused turn. (The crisis pre-check sits one level up, in the voice pipeline,
  and a prompt turn never reaches it because it has no words to check.)
- **One model round, no tools.** `one_round` caps the spec at a single round, and the last round
  of the loop has tools off. `opener:brief` is the one exception in spirit: code runs its three
  reads through the gateway first (`router.run_reads`, the same path a model's call takes, so the
  read-through taint and the redaction apply), and the model then only speaks.
- **It never spends his confirm or his carry.** The conversation's `pending_confirm` is held aside
  for the turn and put back untouched; and `turn.py` counts only `kind=user` turns for the confirm
  window (`pending_window`) and the carry (`turn._taint_before`).
- **Its reply is vetted whole before any of it is said** (`vet`): a reply that breaks the compulsion
  test, claims an outcome, is not an honest greeting, or is empty (the model failed, the member's
  cap) is dropped. The client gets `done` with status `dropped` and a reason code and says its own
  scripted line; the reason is logged, never the words. **One exception: a `safety` raise is
  never dropped silent.** The engine says the raise's own reason and facts as one fixed line
  from code (`prompt_kinds.safety_fallback`; `done` carries `fallback` = the drop code).
"""

from __future__ import annotations

import dataclasses
import logging
from collections.abc import Generator
from datetime import datetime

from agents.legion import kinds, prompt_kinds, router
from agents.legion.guards import CONFIRM_TURNS
from agents.runtime import events as ev

log = logging.getLogger(__name__)

DROPPED = "dropped"
# The taint a raise that read third-party text carries (a `read_through` raise): never a carry
# name, so it carries into his next turn like any read of outside text (ADR 0090).
RAISE_READ_THROUGH = "raise_read_through"
# What a prompt turn's stored history keeps of its own instruction: not the facts, not the rules.
MARKER = "[Context, not said by the person: the assistant opened this conversation by itself.]"


def pending_window(conversation, pending: dict | None, seq: int) -> dict | None:
    """`pending` while his yes can still release it, else None. The window is `CONFIRM_TURNS` of
    HIS turns after the one that asked: a prompt turn in between (a check-in, a raise) is not his
    turn, so each one widens the window by one instead of using it up."""
    if not pending:
        return None
    until = int(pending.get("until_seq", 0))
    if until >= seq:
        return pending
    asked_at = until - CONFIRM_TURNS
    between = conversation.turns.filter(
        seq__gt=asked_at, seq__lt=seq, route_reason__in=kinds.PROMPT_KINDS
    ).count()
    return pending if until + between >= seq else None


def one_round(spec_for):
    """`spec_for` with every spec capped at one model round, whose tools are off."""

    def capped(name: str):
        spec = spec_for(name)
        return dataclasses.replace(spec, limits=dataclasses.replace(spec.limits, max_rounds=1))

    return capped


@dataclasses.dataclass(frozen=True)
class Prepared:
    """What a prompt kind hands the turn: the instruction text, the route (its reason is the kind,
    and `reads` the code-run reads) and whether the raise read third-party text."""

    prompt: str
    decision: router.RouteDecision
    read_through: bool = False
    # A greeting's lead kind (`web_greeting.kind_of_source`, or `hello`): what it opens with, said
    # to the client on `done` so it can keep its own lead history. None for every other kind.
    lead: str | None = None


def prepare(
    kind: str,
    payload: dict,
    now: datetime,
    local: datetime,
    request,
    device_offset: int | None = None,
) -> Prepared | None:
    """The prompt for a `kind` turn, or None when the engine cannot ground it (a greeting whose
    facts pack could not be built: the client says its own line). `device_offset`: the device's
    UTC offset in minutes, the one clock of the whole prompt (the context line's too)."""
    through = bool(payload.get("read_through"))
    if kind == "greeting":
        from greeting import facts

        try:
            pack = facts.pack(request, now, device_offset)
            if payload.get("place"):
                pack["sources"]["place"] = prompt_kinds.place_source(payload["place"])
            at = datetime.fromisoformat(pack["generated_at"])
            picked = prompt_kinds.hello_or_lead(pack, at, payload)
        except Exception:  # noqa: BLE001 - no pack: the client says its scripted line
            log.warning("prompt turn: greeting facts failed", exc_info=True)
            return None
        return Prepared(picked[1], router.RouteDecision(reason=kind), lead=picked[0])
    if kind == "check_in":
        return Prepared(
            prompt_kinds.check_in_prompt(payload),
            router.RouteDecision(reason=kind),
            read_through=through,
        )
    if kind == "proactive":
        return Prepared(
            prompt_kinds.raise_prompt(payload),
            router.RouteDecision(reason=kind),
            read_through=through,
        )
    if payload["name"] == prompt_kinds.BRIEF:
        reads = prompt_kinds.brief_reads(local.date().isoformat())
        return Prepared(prompt_kinds.brief_prompt(), router.RouteDecision(reason=kind, reads=reads))
    return Prepared(
        prompt_kinds.opener_prompt(payload),
        router.RouteDecision(reason=kind),
        read_through=through,
    )


def vet(
    events,
    state,
    kind: str,
    history_from: int,
    payload: dict | None = None,
    lead: str | None = None,
) -> Generator:
    """Runs the turn's `events` to the end, then says them or drops the reply (module docstring).
    Yields the turn's events (sentences only once the whole reply passed); returns the state.
    A dropped SAFETY raise is never left silent: its own facts are said as a fixed line instead."""
    held = []
    try:
        while True:
            held.append(next(events))
    except StopIteration as stop:
        state = stop.value or state
    text = " ".join(e.data.get("text", "") for e in held if e.type == "sentence").strip()
    reason = state.status if state.status != "done" else None
    reason = reason or prompt_kinds.output_refusal(kind, text, state.actions)
    if reason is None:
        # What the next turn's model reads of this one: its own words, and a marker where the
        # instruction was (the facts and the rules are not history).
        state.messages[history_from] = {"role": "user", "parts": [{"text": MARKER}]}
        question = text.rstrip().endswith("?")
        for event in held:
            if event.type == "done":
                # The graph's own `done` (it keeps the outside-text stub), plus what a client of
                # a prompt kind needs: the kind, and whether the line asked something (a check-in
                # that did not is a statement: no window opens).
                data = {**event.data, "kind": kind, "question": question}
                if lead in prompt_kinds.LEAD_KINDS:
                    data["lead"] = lead
                event = ev.Event("done", data)
            yield event
        return state
    log.info("prompt_turn_dropped kind=%s reason=%s", kind, reason)
    if is_safety_raise(kind, payload) and state.status != "cancelled":
        # Engine coolant, severe weather: a raise whose point is that he hears it. The model's line
        # failed a check (or the model failed), so the engine says the facts it was given, from
        # code, with no model and no claim of any outcome.
        line = prompt_kinds.safety_fallback(payload)
        state.status = "done"
        state.final_text = state.words = line
        state.messages = [
            *state.messages[:history_from],
            {"role": "user", "parts": [{"text": MARKER}]},
            {"role": "model", "parts": [{"text": line}]},
        ]
        for event in held:
            if event.type not in ("sentence", "done"):
                yield event
        yield ev.sentence(line)
        yield ev.done("done", line, False, kind=kind, question=False, fallback=reason)
        return state
    if state.status not in ("failed", "refused", "cancelled"):
        state.status = "refused"
    state.final_text = state.words = ""
    # Nothing of the dropped turn is history: the next turn starts as if it had not spoken.
    state.messages = state.messages[:history_from]
    for event in held:
        if event.type not in ("sentence", "done"):
            yield event
    yield ev.done(DROPPED, "", False, kind=kind, reason=reason)
    return state


def is_safety_raise(kind: str, payload: dict | None) -> bool:
    """A raise of the `safety` category (`ProactiveBus`): never silenced by a dropped line."""
    return kind == "proactive" and (payload or {}).get("category") == "safety"
