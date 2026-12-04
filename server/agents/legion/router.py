"""The code router (ADR 0096, sprint 3b T2): which specialist answers a spoken turn, and the one
read code runs for it before the model's first round (ADR 0097).

`decide` is plain code on the person's words, never a model:
- a turn that answers a write waiting for his yes keeps the spec that asked (`pending_confirm`);
- a head unit's turn is never routed (it keeps to its own tools, `headunit_scope`);
- a turn holding oblique distress words (`distress_phrases`: the gentle check's phrases, weak ones
  gated to the end of their clause; the crisis pre-check does not hold them) goes to the generalist
  with no router read. Checked right after the pending-confirm rule and BEFORE mail (fix round 2:
  safety before mail, so "I can't go on, read my email" reaches the generalist and the gentle
  check, not the mail specialist, which `turn.py` never runs it for); a yes to a held write keeps
  its spec. `has_phrase`, not `detect`: `detect` is None for distress with no question in it, and
  that turn must still not run a read ahead of the model;
- **an asked-for save (voice-natural review r2)**: words that ask for a fact to be kept, by the
  phone's own rule (`remember_ask`, the port of `RememberAsk.kt`: "remember that X", "keep in mind
  X", "don't forget X", "X, remember that"; never "remember to ..." or a question), always reach
  the concierge, the one spec holding `remember`, before mail and whatever the guard says: the fact
  itself may hold any other domain's or guard family's word ("remember the game is on Friday").
  One other domain the lexicon names joins it as for any turn ("remember that my budget is 200 a
  week" is `money+concierge`, as recorded); a guard word or two others leave the concierge alone,
  and whatever else the words ask is its to refuse in words;
- **mail (ADR 0099, sprint 3b T4), only with LEGION_MAIL on:** a mail word (`mail.yaml`
  `router.terms`) anywhere in the words routes to the `mail` specialist ALONE, before the lexicon
  and before the guard, never merged; so does a bare "send" while the conversation holds a fresh
  draft (`mail_draft_live`: the gate decides whether it sends). No router read: mail text must
  never be fetched by code ahead of the model (ADR 0097 reads are the person's own data);
- one or two of the built domains (day, money, fleet, places, body, concierge, phone) named by the
  lexicon route there, in that order: `day+money` is the two specialists merged (`spec_for`);
  three or more, or none, is the generalist, which holds every tool. **A domain hit alone is not
  enough (fix round 1):** a word for a tool no specialist holds (`router_guard`: weather, web,
  time, mail, lookup, pantry, and the broad words of the domains that became specialists in T3)
  anywhere in the words sends the turn to the generalist;
- a clearly anaphoric follow-up (opens "and" and says nothing but pointing words, a time or an
  amount, so "and my sister" is not one; opens "what about" or "how about" and says at most two
  words more; or is a bare amount or a yes/no) with no domain and no generalist word keeps the
  last turn's specialist (stickiness). Never a self-contained question: in doubt, the generalist.
The lexicon is each spec's own `router.terms`, matched on word boundaries. **Narrow phrases only
(T3):** a term is a phrase that names the spec's own tools ("my weight", "take me to"), never a
word the household says about everything ("weight", "place", "play"): those stay in tool-less guard
families. A specialist's phrase is taken out of the words before the guard looks (`guarded`), so
its own phrase is not vetoed by the broad word inside it.

A wrong route is never a dead end: a specialist's tools are a subset of the generalist's (but for
`remember`, the concierge's alone: a save never adds a round to a chat turn) and a call
outside them is refused in words (`guards.check_call`), so the model says what it cannot do. The
refusal is the misroute signal `manage.py agent_routes` counts.

**Router-run reads (ADR 0097).** `run_reads` runs what `router_reads` picked, through the turn's own
gateway (guards, tenancy, the recorder, the hold), as a tool call of this turn with a `router-` call
id, then puts the call and its result into the turn as the model's own first round, so the model's
first round already holds the figures: "what do I have today and can I afford lunch" is one model
round. Reads only, and never on a turn that answers a pending write, resumes a pause, comes from a
head unit, or runs in test mode.

**Wide reads (ADR 0097 amended 2026-12-03), only with LEGION_AGENTS_WIDE_READS on:** each spec's
rules are `router_reads.WIDE_READS`; a sticky day follow-up ("and tomorrow?") runs the calendar
read when the last turn's one read was the calendar (`previous_reads`); and a read whose rule
`speaks` is answered by code (`read_words.py`): its sentences are said and the turn asks the model
nothing (`run_reads` returns True). Only when it is the turn's one read and its words could be
made; else the model answers from the read in one round, as for any router read.
"""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass, field
from datetime import date
from functools import cache

from agents.legion import flags, read_words, remember_ask, router_guard
from agents.legion.mail import send_gate
from agents.legion.router_reads import FOLLOW_UP, rules_for
from agents.legion.specs import load_specs
from agents.runtime import events as ev
from agents.runtime.budget import LoopLimits
from agents.runtime.loop import function_response_content
from agents.runtime.spec import AgentSpec
from agents.runtime.tools import ToolCall
from agents.voice import distress_phrases

GENERALIST = "generalist"
# The one spec holding `remember`: an asked-for save goes there alone (`remember_ask`).
CONCIERGE = "concierge"
# The mail specialist is routed alone and is not one of the merge-able DOMAINS below.
MAIL = "mail"
# The built domains, and the order their names join in: `day+money`, never `money+day`.
DOMAINS = ("day", "money", "fleet", "places", "body", "concierge", "phone")
CALL_PREFIX = "router-"
# Gemini's own documented stand-in for a thought signature on a function call it did not produce
# (probed 2026-12-02: a call with none is refused, HTTP 400; with this, answered). Only the round's
# first call carries one, as the API gives it.
SIGNATURE = "skip_thought_signature_validator"
# A follow-up that opens "what about" or "how about" and says at most this many words more, or
# opens "and" and says only pointing words (at most `AND_MAX_WORDS`), or is a bare amount or a
# yes/no, keeps the last specialist. A pronoun alone ("is it going to rain", "play that") is not
# an anaphor: it was what carried "what time is it" to the money specialist.
STICKY_MAX_WORDS = 2
AND_MAX_WORDS = 4
_OPENERS = re.compile(r"^(what about|how about|and)\b")
_NUMBER_WORDS = (
    r"(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|"
    r"fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|"
    r"ninety|hundred|thousand)"
)
# What an "and" follow-up may be made of to stay on the last specialist ("what about" and "how
# about" keep their looser rule: two recorded cases, "what about the Ranger" and "what about
# dinner", lean on it): words that point back
# ("it", "the other one"), a time ("tomorrow", "next week"), an amount. Any other word is a new
# subject ("and who won the game", "and my sister", "and a coffee") and goes to the generalist.
_POINTING_WORDS = frozenset(
    "the this that these those it them one ones other another same again too also then instead "
    "else next last previous following me of at on in for to week weekend month year day days "
    "today tomorrow tonight yesterday morning afternoon evening monday tuesday wednesday thursday "
    "friday saturday sunday dollars dollar bucks cents usd".split()
)
_AMOUNT_WORD = re.compile(r"^\$?\d[\d,.]*$")
_BARE_ANSWER = re.compile(
    r"^(yes|yeah|yep|yup|no|nope|nah|okay|ok|sure"
    r"|\$?\d[\d,.]*( (dollars|bucks|cents|usd))?"
    rf"|{_NUMBER_WORDS}( {_NUMBER_WORDS}){{0,3}}( (dollars|bucks))?)[.!?]*$"
)

# `RouteDecision.reason`.
LEXICON = "lexicon"
STICKY = "sticky"
MAIL_WORDS = "mail_words"
MAIL_SEND = "mail_send"
SAVE_ASK = "save_ask"
# The words of an ask itself, taken out before the guard looks at an asked-for save's fact: the
# `memory_vague` family holds "remember" and "forget".
_ASK_WORDS = re.compile(r"\b(remember|forget|keep in mind)\b")
PENDING_CONFIRM = "pending_confirm"
GENERALIST_MISS = "generalist_miss"
DISTRESS = "distress_words"
TOO_MANY = "too_many_domains"
HEADUNIT = "headunit"
# The refusals are set by `turn.route` (a recruiter, a member over the cap); named here so the
# reasons live in one place.
RECRUITER = "recruiter"
MEMBER_CAP = "member_cap"


@dataclass(frozen=True)
class RouteDecision:
    """`agents`: one canonical spec name (`day`, `money`, `fleet`, `day+money`, `generalist`);
    `reads`: `[{"name", "args"}]` for `run_reads`."""

    agents: tuple[str, ...] = (GENERALIST,)
    reason: str = GENERALIST_MISS
    domains: tuple[str, ...] = ()
    reads: tuple[dict, ...] = field(default=())

    @property
    def name(self) -> str:
        return self.agents[0]

    def to_route(self) -> dict:
        """The turn's `route` (`TurnState.route`, kept on the turn row)."""
        return {
            "agents": list(self.agents),
            "reason": self.reason,
            "domains": list(self.domains),
            "reads": [dict(r) for r in self.reads],
        }

    def without_reads(self) -> RouteDecision:
        return RouteDecision(self.agents, self.reason, self.domains, ())


@cache
def _lexicon() -> dict[str, re.Pattern]:
    """One word-boundary pattern per built domain, from that spec's own `router.terms`."""
    specs = load_specs()
    return {
        name: re.compile(
            r"\b(" + "|".join(re.escape(t.lower()) for t in specs[name].router_terms) + r")\b"
        )
        for name in DOMAINS
        if name in specs and specs[name].router_terms
    }


def _calm(text: str) -> str:
    return " ".join((text or "").lower().replace("\N{RIGHT SINGLE QUOTATION MARK}", "'").split())


@cache
def _own_phrases() -> re.Pattern:
    """Every built domain's terms in one pattern, longest first, so "weight trend" is taken
    whole and not as "weight"."""
    specs = load_specs()
    terms = {t.lower() for name in DOMAINS if name in specs for t in specs[name].router_terms}
    ordered = sorted(terms, key=len, reverse=True)
    return re.compile(r"\b(" + "|".join(re.escape(t) for t in ordered) + r")\b")


def guarded(words: str) -> str | None:
    """The guard family the words ask for, once each specialist phrase is taken out of them: a
    phrase that holds a broad word ("my weight" holds "weight") is the specialist's own and not a
    reason to leave it. None when no family is hit."""
    return router_guard.hit(_own_phrases().sub(" ", router_guard.without_reminder_calls(words)))


def domains_of(transcript: str) -> tuple[str, ...]:
    """The built domains the words name, or none when they also ask for a tool no specialist
    holds (`router_guard`): a domain word alone is not enough to route."""
    words = _calm(transcript)
    if guarded(words):
        return ()
    found = {name for name, pattern in _lexicon().items() if pattern.search(words)}
    return tuple(name for name in DOMAINS if name in found)


@cache
def _mail_pattern() -> re.Pattern | None:
    terms = load_specs()[MAIL].router_terms if MAIL in load_specs() else ()
    if not terms:
        return None
    return re.compile(r"\b(" + "|".join(re.escape(t.lower()) for t in terms) + r")\b")


def mail_words(transcript: str) -> bool:
    pattern = _mail_pattern()
    return bool(pattern and pattern.search(_calm(transcript)))


def _follow_up(words: str) -> bool:
    """Clearly anaphoric only: opens "and", "what about" or "how about", or is a bare amount or a
    yes or no. Never a self-contained question, and never one that asks for a generalist-only tool
    ("and what is the weather", "what about the news")."""
    if guarded(words):
        return False
    if _BARE_ANSWER.match(words):
        return True
    opener = _OPENERS.match(words)
    if opener is None:
        return False
    rest = re.sub(r"[^\w$.,' ]", "", words[opener.end() :]).split()
    if opener.group(1) != "and":
        # "what about the Ranger", "what about dinner": recorded cases, kept as they were
        return len(rest) <= STICKY_MAX_WORDS
    return len(rest) <= AND_MAX_WORDS and all(_pointing(w) for w in rest)


def _pointing(word: str) -> bool:
    word = word.strip(".,'")
    return (
        not word
        or word in _POINTING_WORDS
        or bool(_AMOUNT_WORD.match(word))
        or bool(re.fullmatch(_NUMBER_WORDS, word))
    )


def _reads_for(domains: tuple[str, ...], transcript: str, local_day: str) -> tuple[dict, ...]:
    reads = []
    for name in domains:
        # The first rule of a domain that plainly asks; never two reads for one domain.
        for rule in rules_for(name) if local_day else ():
            args = rule.args(transcript, local_day)
            if args is not None:
                reads.append(_read(rule, args))
                break
    return tuple(reads)


def _read(rule, args: dict) -> dict:
    read = {"name": rule.tool, "args": args}
    if rule.speaks:
        read["speaks"] = True
    return read


def _follow_up_reads(previous: str, previous_reads, transcript: str, local_day: str):
    """The calendar read for a day follow-up, only after a day turn whose one read (the router's or
    the model's) was the calendar: "and tomorrow?" after the to-do list is not a calendar ask."""
    if not (flags.wide_reads_enabled() and local_day and previous == "day"):
        return ()
    if set(previous_reads) != {FOLLOW_UP.tool}:
        return ()
    args = FOLLOW_UP.args(transcript, local_day)
    return () if args is None else (_read(FOLLOW_UP, args),)


def _save_ask(transcript: str, local_day: str) -> RouteDecision:
    """An asked-for save's route: the lexicon's own when it already holds the concierge (the
    reason stays `lexicon`); else the concierge, with one other domain the lexicon names."""
    found = domains_of(transcript)
    if CONCIERGE in found and len(found) <= 2:
        reads = _reads_for(found, transcript, local_day)
        return RouteDecision((_named(found),), LEXICON, found, reads)
    # The ask's own words ("don't forget") are not a reason to leave a domain the fact names.
    plain = _ASK_WORDS.sub(" ", _calm(transcript))
    others = tuple(d for d in domains_of(plain) if d != CONCIERGE)
    joined = tuple(d for d in DOMAINS if d == CONCIERGE or (len(others) == 1 and d in others))
    reads = _reads_for(joined, transcript, local_day)
    return RouteDecision((_named(joined),), SAVE_ASK, joined, reads)


def _with_concierge(kept: tuple[str, ...]) -> tuple[str, ...]:
    """A yes that also asks to keep a fact ("yes, and remember that X"): the one domain that held
    the write, with the concierge, the one spec with `remember`. Unchanged when that cannot merge
    (the generalist's or mail's write, two domains already, specs on different models): the
    spoken turn's not-saved line covers it (`spoken.py`)."""
    if len(kept) != 1 or kept[0] not in DOMAINS or kept[0] == CONCIERGE:
        return kept
    joined = tuple(d for d in DOMAINS if d == CONCIERGE or d in kept)
    try:
        spec_for(_named(joined))
    except KeyError:
        return kept
    return joined


def _named(domains: tuple[str, ...]) -> str:
    return "+".join(domains)


def decide(
    transcript: str,
    previous: str = GENERALIST,
    pending_confirm: bool = False,
    is_headunit: bool = False,
    local_day: str = "",
    mail_draft_live: bool = False,
    previous_reads: tuple[str, ...] = (),
) -> RouteDecision:
    """Where this spoken turn goes. `previous`: the last turn's routed name (`generalist` when
    none); `local_day`: the turn's own day, ISO, for a read's dates (none: no read is picked).
    `mail_draft_live`: the conversation holds a fresh mail draft (`turn.py`). `previous_reads`:
    the tools the last turn ran (`turn.previous_reads`; read only with wide reads on).
    Never raises and asks nobody: it reads his words and its arguments only."""
    if is_headunit:
        return RouteDecision(reason=HEADUNIT)
    if pending_confirm:
        # His yes (or no) answers the write the last turn's specialist held: the same specialist,
        # or that write's tool is not in the spec that sees his answer.
        kept = tuple(previous.split("+")) if previous != GENERALIST else ()
        if remember_ask.asks_to_save(transcript):
            kept = _with_concierge(kept)
        return RouteDecision((_named(kept) if kept else previous,), PENDING_CONFIRM, kept)
    if distress_phrases.has_phrase(transcript):
        # No specialist, no read: nothing is looked up ahead of a person in trouble. The raw words,
        # not `_calm`: the phrases' weak-phrase gate reads punctuation.
        return RouteDecision(reason=DISTRESS)
    if remember_ask.asks_to_save(transcript):
        return _save_ask(transcript, local_day)
    if flags.mail_enabled():
        if mail_words(transcript):
            return RouteDecision((MAIL,), MAIL_WORDS, (MAIL,))
        if mail_draft_live and send_gate.sends_the_draft(transcript):
            return RouteDecision((MAIL,), MAIL_SEND, (MAIL,))
    found = domains_of(transcript)
    if 1 <= len(found) <= 2:
        return RouteDecision(
            (_named(found),), LEXICON, found, _reads_for(found, transcript, local_day)
        )
    if len(found) > 2:
        return RouteDecision(reason=TOO_MANY, domains=found)
    if previous != GENERALIST and _follow_up(_calm(transcript)):
        return RouteDecision(
            (previous,),
            STICKY,
            tuple(previous.split("+")),
            _follow_up_reads(previous, previous_reads, transcript, local_day),
        )
    return RouteDecision()


@cache
def spec_for(name: str) -> AgentSpec:
    """The spec `name` names: a built spec as it is, or `a+b` as the two merged (module docstring
    of `agents.legion.specs`; the plan's section "Data shapes"). Merged: the tool union in domain
    order, the prompts joined with each repeated paragraph kept once, a write allowed if either
    allows it, a confirm if either asks, the larger of each limit, taint allowed if either allows;
    version 0 and a hash of the parts' hashes. Both parts must run one model."""
    specs = load_specs()
    if name in specs:
        return specs[name]
    parts = [specs[p] for p in name.split("+")]
    if len(parts) < 2 or len({p.model for p in parts}) != 1:
        raise KeyError(f"no spec {name!r}: a merged name joins specs that run one model")
    tools = tuple(dict.fromkeys(t for p in parts for t in p.tools))
    paragraphs = dict.fromkeys(para for p in parts for para in p.prompt.split("\n\n"))
    limits = {
        key: max(getattr(p.limits, key) for p in parts) for key in LoopLimits.__dataclass_fields__
    }
    digest = hashlib.sha256("\0".join(p.content_hash for p in parts).encode()).hexdigest()
    return AgentSpec(
        name=name,
        version=0,
        model=parts[0].model,
        prompt="\n\n".join(paragraphs),
        tools=tools,
        writes_allowed=any(p.writes_allowed for p in parts),
        confirm=frozenset().union(*(p.confirm for p in parts)),
        taint_ok=any(p.taint_ok for p in parts),
        limits=LoopLimits(**limits),
        aspects=tuple(dict.fromkeys(a for p in parts for a in p.aspects)),
        router_terms=tuple(dict.fromkeys(t for p in parts for t in p.router_terms)),
        content_hash=digest,
    )


def run_reads(state, ctx, decision: RouteDecision):
    """Runs `decision.reads` (module docstring); a generator of the turn's `tool` events. Each
    read is `gateway.call`ed like the model's own, so a guard that refuses it says so in the
    result the model reads. The turn's messages and actions are changed. Returns True when code
    said the turn's whole answer (`_said_by_code`), so no model round is asked; else False."""
    if not decision.reads:
        return False
    spec = ctx.spec(decision.name)
    calls: list[ToolCall] = []
    outcomes = []
    for i, read in enumerate(decision.reads):
        call = ToolCall(f"{CALL_PREFIX}{i}", read["name"], dict(read["args"]))
        outcome = ctx.gateway.call(state, spec, call, spec.limits.tool_timeout_s)
        calls.append(call)
        # What the model's own function response carries: no id, as the model sent none.
        outcomes.append((ToolCall("", call.name, call.args), outcome))
        state.actions.append(
            {
                "name": call.name,
                "writes": outcome.writes,
                "ok": outcome.ok,
                "outcome": outcome.outcome,
                "guard": outcome.guard,
            }
        )
        yield ev.tool_ended(call.name, outcome.ok, outcome.outcome, outcome.guard, outcome.card)
    asked = [{"functionCall": {"name": c.name, "args": c.args}} for c in calls]
    asked[0]["thoughtSignature"] = SIGNATURE
    state.messages.append({"role": "model", "parts": asked})
    state.messages.append(function_response_content(outcomes, nudge=False))
    lines = _said_by_code(ctx.gateway, decision, state.client_facts["local"]["day"])
    if not lines:
        return False
    # The turn's answer is code's from here: with the status set, the speech rules say each line
    # as it is (`spoken.SpokenTurn._sentence`), and `turn._reads_first` ends the turn.
    state.status = "done"
    state.final_text = " ".join(lines)
    for line in lines:
        yield ev.sentence(line)
    return True


def _said_by_code(gateway, decision: RouteDecision, local_day: str) -> tuple[str, ...]:
    """The sentences code says for the turn's one read when its rule `speaks` and the read came
    back with something `read_words` can say whole; () otherwise (the model answers).
    `local_day`: the turn's day, which the read's window was built from; the words are made only
    when the read's own today is that day too (`read_words` module docstring)."""
    if not flags.wide_reads_enabled() or len(decision.reads) != 1:
        return ()
    read = decision.reads[0]
    words = read_words.WORDS.get(read["name"]) if read.get("speaks") else None
    call = next((c for c in gateway.calls if c.call_id == f"{CALL_PREFIX}0"), None)
    if words is None or call is None or not call.ok or not isinstance(call.data, dict):
        return ()
    return words(call.data, read["args"], date.fromisoformat(local_day)) or ()
