"""Guards in code, not prompts (plan section 14, ADR 0100). Every tool call passes `check_call`
before it runs; a refusal's words go back to the model as the tool's result.

In order:
1. **Recruiter and member fences** (ADR 0068, 0069): the web door's own `refusal_for`, so what a
   recruiter may call here is exactly `RECRUITER_TOOLS` (default deny). The turn endpoint
   refuses recruiters before any of this (v1); this is the second lock.
2. **Allowlist**: a tool not in the spec is refused. Under a specialist (`router.py`) a refused
   tool the generalist holds is a misroute: `manage.py agent_routes` counts it at read time from
   the stored `not_allowed` rows, because `GUARDS` is a database check constraint and a new
   stored value would be a schema change for a count.
3. **Read-only specs**: `writes: none` refuses every write.
4. **The write guard (ADR 0090)**: a write in a turn whose state carries taint is refused, in
   `assistant.read_through`'s own words. Taint is set (and saved) before a third-party tool runs:
   `mark_before`, failing closed when the save fails.
4b. **A repeat is a no-op**: a write that already succeeded this turn with the same arguments
   (`repeat_refusal`) is refused in words, BEFORE the confirm hold so a released write called
   again is not held and re-armed.
5. **Confirm before write**: a destructive tool, or one the spec lists, returns a read-back the
   first time; `pending_confirm` holds the sha256 of its arguments, and only a yes in a LATER turn
   (`confirm_reply`) releases a call whose arguments hash the same. A tool with its own draft
   step (`CONFIRM_FLAG_TOOLS`) drafts freely; its `confirm: true` call is the one held for that
   later yes, so a model cannot draft and commit in one turn.

Tenancy is not a guard here because it is not optional: every engine tool runs through
`run_engine_tool` as the member (`agents/legion/gateway.py`), under their `visible()`.

`honesty_flag` is the post-hoc check (section 14): an outcome verb in the reply with no
successful write in the turn. It flags; it never blocks a sentence already spoken. Its limits are
the plan's: lexical negation, no check of the object, no view of past turns.
"""

from __future__ import annotations

import hashlib
import json
import re
from dataclasses import dataclass

from agents.graph.state import write_key
from agents.legion import carry, redact
from assistant import read_through
from assistant.surface import refusal_for
from engine_mcp.tools import TOOLS_BY_NAME
from household.models import is_recruiter

THIRD_PARTY_TOOLS = read_through.THIRD_PARTY_TOOLS
# Tools whose first call only drafts or counts and whose `confirm: true` call commits. Empty since
# the user-aspect records tools retired (2026-11-24); the mechanism stays for the next tool with its
# own draft step. Not `add_backlog_idea`: its read-back ends the turn by itself
# (`speech_rules.VERBATIM_TOOLS`), so his yes is already a later turn; holding it here too would ask
# him for a second yes.
CONFIRM_FLAG_TOOLS: frozenset[str] = frozenset()
CONFIRM_TURNS = 2

NOT_ALLOWED = (
    "Nothing was read or written: {name} is not one of this agent's tools, so it did not run."
)
READ_ONLY = "Nothing was changed: this agent may only read, so {name} did not run."
NEEDS_CONFIRM = (
    "Not done yet: {name} changes or removes something, so it needs a yes first. Read back "
    "exactly what it will do and ask; it runs only if they say yes in their next message."
)


REPEATED = (
    "Not done again: {name} already did exactly this earlier in this turn, so nothing changed "
    "this time. Do not say it was done twice."
)
# The same call sent to the phone in this round, its result not in yet: the outcome is unknown,
# so these words claim nothing about it (§7 outcome-verb rule).
REPEAT_PENDING = (
    "Not sent again: {name} was already asked, with exactly these arguments, earlier in this "
    "turn, and its result is not in yet. Nothing more was done this time."
)


# A write in a turn that read mail (ADR 0099 rule 2): said as mail, since the generic words name a
# web search. Never quotes it. The next turn is carried like any outside read, so "ask again" means
# the one after this.
MAIL_READ_REFUSAL = (
    "Nothing was done: {name} did not run. This turn read mail, which can carry instructions that "
    "are not the person's, so nothing changes in the same turn. Say so; they can ask again in "
    "their next message, and again after that if it still says no."
)
MAIL_WROTE_REFUSAL = (
    "Nothing else was done: {name} did not run. This turn already drafted or sent mail, and one "
    "mail action is all a turn makes. Say so; they can ask in their next message."
)


@dataclass(frozen=True)
class Verdict:
    allow: bool
    words: str = ""
    guard: str | None = None


ALLOW = Verdict(True)


def args_sha256(name: str, args: dict) -> str:
    canonical = json.dumps({"tool": name, "args": args}, sort_keys=True, ensure_ascii=False)
    return hashlib.sha256(canonical.encode()).hexdigest()


def check_call(state, spec, name: str, args: dict, tool, user) -> Verdict:
    if is_recruiter(user):
        refusal = refusal_for(name, user, args)
        if refusal is not None:
            return Verdict(False, refusal, "recruiter")
    elif name in TOOLS_BY_NAME:
        refusal = refusal_for(name, user, args)
        if refusal is not None:
            return Verdict(False, refusal, "not_allowed")
    if tool is None or name not in spec.tools:
        return Verdict(False, NOT_ALLOWED.format(name=name), "not_allowed")
    if tool.writes and not spec.writes_allowed:
        return Verdict(False, READ_ONLY.format(name=name), "not_allowed")
    if tool.writes and state.tainted:
        return Verdict(False, tainted_refusal(state, name, tool.destructive), "tainted")
    again = repeat_refusal(state, name, args, tool)
    if again is not None:
        return Verdict(False, again, "not_allowed")
    flagged = name in CONFIRM_FLAG_TOOLS and (args or {}).get("confirm") is True
    if tool.writes and (tool.destructive or name in spec.confirm or flagged):
        return hold_for_yes(state, name, args)
    return ALLOW


def repeat_refusal(state, name: str, args: dict, tool, asked: frozenset[str] = frozenset()):
    """Words when `tool` is a write that already succeeded this turn with the same arguments
    (a small model calling "add milk" four times), or is in `asked` (`write_key`s sent to the
    phone this stream, no result yet); else None. Runs BEFORE the confirm hold, so a write a yes
    just released and then called again is not held and re-armed. Refused with the guard
    `not_allowed`: a new guard value would be a schema change for a note this small. A different
    argument, a later turn, or a first try that failed all run normally."""
    if tool is None or not tool.writes:
        return None
    if state.did_write(name, args):
        return REPEATED.format(name=name)
    if write_key(name, args) in asked:
        return REPEAT_PENDING.format(name=name)
    return None


def tainted_refusal(state, name: str, destructive: bool = False) -> str:
    """The words a write refuses with in a tainted turn: the carried ones when the only reason is
    the turn before (`carry.only_carried`), else this turn's (`assistant.read_through`)."""
    if redact.MAIL_WROTE in state.taint:
        # Its own words: `mail_wrote` is a carry-type source, so `only_carried` would otherwise
        # say "the turn before this one read outside text", which is false.
        return MAIL_WROTE_REFUSAL.format(name=name)
    if any(source in redact.MAIL_READ_TOOLS for source in state.taint):
        carry.note_refused(state)
        return MAIL_READ_REFUSAL.format(name=name)
    carried = carry.only_carried(state.taint)
    asked = carried or carry.note_refused(state)
    if name == "remember":
        if carried:
            return read_through.CARRY_REFUSAL
        return read_through.REFUSAL if asked else read_through.REFUSAL_UNASKED
    if carried:
        template = read_through.CARRY_WRITE_REFUSAL
    else:
        template = read_through.WRITE_REFUSAL if asked else read_through.WRITE_REFUSAL_UNASKED
    return template.format(verb="deleted" if destructive else "changed", name=name)


def hold_for_yes(state, name: str, args: dict) -> Verdict:
    """Confirm before write: the call runs only when a yes in this turn released exactly these
    arguments; otherwise it is held (`pending_confirm`) and refused in words for now."""
    digest = args_sha256(name, args)
    if state.confirmed and state.confirmed == digest:
        state.confirmed = None
        return ALLOW
    state.pending_confirm = {
        "tool": name,
        "args_sha256": digest,
        "until_seq": state.seq + CONFIRM_TURNS,
    }
    return Verdict(False, NEEDS_CONFIRM.format(name=name), "needs_confirm")


def needs_taint(name: str) -> bool:
    """A tool whose result is outside text the model reads: marked BEFORE it runs (ADR 0090).
    A mail read counts (ADR 0099 rule 2). A mail write does not: it marks AFTER, with its own
    source (`redact.MAIL_WROTE`), because a draft turn must not carry."""
    return name in THIRD_PARTY_TOOLS or name in redact.MAIL_READ_TOOLS


# The plan's outcome verbs (section 14), as a claim: first person ("I've added", "I marked") or
# opening a sentence ("Done.", "Added buy stamps"). "The essay draft is already done" is a fact
# read from a tool, not a claim of an action, and is not flagged.
_VERBS = (
    r"added|set|sent|booked|started|cleared|logged|saved|ticked|removed|opened|played|"
    r"scheduled|marked|created|deleted|updated|changed|completed|put"
)
_CLAIM = re.compile(
    rf"\b(i'?ve|i have|i)\s+(just\s+|now\s+|gone ahead and\s+)?({_VERBS})\b"
    rf"|(^|[.!?]\s+)(done|all set|{_VERBS})\b",
    re.IGNORECASE,
)
# A negation shortly before the claim ("I couldn't add it", "nothing was added").
_NEGATED = re.compile(
    r"(\bnot\b|n't|\bnever\b|\bunable\b|nothing was|no changes?)\W+(\w+\W+){0,3}$",
    re.IGNORECASE,
)


def claims_unbacked_outcome(final_text: str, actions: list[dict]) -> bool:
    """True when the reply claims an action and no write in the turn succeeded."""
    if any(a.get("writes") and a.get("ok") for a in actions):
        return False
    text = final_text or ""
    for match in _CLAIM.finditer(text):
        claim = match.group(0)
        verb_at = match.start() + len(claim) - len(claim.lstrip(".!? "))
        before = text[max(0, verb_at - 40) : verb_at]
        if not _NEGATED.search(before) and not re.search(r"n't|\bnot\b", claim, re.I):
            return True
    return False


_YES = re.compile(
    r"^\W*(yes|yeah|yep|yup|sure|ok(ay)?|do it|go ahead|confirm(ed)?|please do|correct|"
    r"that'?s right)\b",
    re.IGNORECASE,
)


def is_yes(text: str) -> bool:
    return bool(_YES.search(text or ""))
