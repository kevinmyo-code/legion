"""Sprint 3b T2 (ADR 0096, ADR 0097): the code router, the day, money and fleet specialists and the
reads code runs before the model's first round. Every model answer is scripted (`FakeModel`);
nothing reaches Google, and every utterance and figure is invented."""

from __future__ import annotations

import datetime as dt
import json

import pytest
import yaml

from agents.evals import fixture, graders
from agents.evals.runner import member_request
from agents.legion import guards, router, router_guard, router_reads, specs
from agents.legion.gateway import LegionGateway
from agents.legion.spoken import SPOKEN_SPECS, is_spoken
from agents.legion.turn import RECRUITER_REFUSAL, open_conversation, previous_route, run_turn
from agents.models import AgentModelCall, AgentToolCall, AgentTurn
from agents.runtime import model as m
from agents.runtime.tools import ToolCall

pytestmark = pytest.mark.django_db

NOW = dt.datetime(2026, 3, 10, 17, 0, tzinfo=dt.UTC)  # 11:00 in Chicago, a Tuesday
TODAY = dt.date(2026, 3, 10)
A25 = "what do I have today and can I afford lunch"


def _drive(gen):
    events = []
    try:
        while True:
            events.append(next(gen))
    except StopIteration as stop:
        return events, stop.value


@pytest.fixture
def seeded(household_user, household_a, monkeypatch):
    monkeypatch.setattr("engine_mcp.tools._now", lambda: NOW)
    fixture.seed(household_a, household_user, TODAY)
    return household_user


def _turn(user, text, model, conversation=None, observe=None):
    request = member_request(user)
    conversation = conversation or open_conversation(request, None, "test")
    events, state = _drive(
        run_turn(request, text, model, conversation=conversation, now=NOW, observe=observe)
    )
    return events, state, conversation


# =============================================================================
# decide: the lexicon
# =============================================================================

TABLE = [
    # one domain
    ("what do I have today", "day"),
    ("what's due", "day"),
    ("what is due tomorrow", "day"),
    ("any meetings this week", "day"),
    ("add a reminder to call the landlord", "day"),
    ("what homework is overdue", "day"),
    ("tick buy printer ink off my todo list", "day"),
    ("how are my grades", "day"),
    ("what's on my calendar on Friday", "day"),
    ("move my dentist appointment to Thursday", "day"),
    ("can I afford lunch", "money"),
    ("how much is safe to spend", "money"),
    ("what's my budget looking like", "money"),
    ("how much have I spent on groceries", "money"),
    ("what's my net worth", "money"),
    ("what bills are coming", "money"),
    ("what's my cash flow this month", "money"),
    ("when did I last buy milk, I bought it Sunday", "money"),
    ("log a purchase of eggs", "money"),
    ("when is my oil change due", "fleet"),
    ("is any maintenance due on the Ranger", "fleet"),
    ("any recalls on the Fit", "fleet"),
    ("when is the next service due", "fleet"),
    # two domains, joined in the fixed order
    (A25, "day+money"),
    ("what's on my calendar and what's my balance", "day+money"),
    ("remind me about the oil change tomorrow", "day+fleet"),
    ("can I afford the oil change", "money+fleet"),
    ("is maintenance due and can I afford it", "money+fleet"),
    # three domains, or none: the generalist
    ("what's due today, can I afford lunch and is the oil change due", "generalist"),
    ("what's the weather like", "generalist"),
    ("tell me a joke", "generalist"),
    ("search the web for pasta recipes", "generalist"),
    ("good morning", "generalist"),
    ("who am I speaking to", "generalist"),
    ("how long will it take to get home", "generalist"),
    ("what's the news", "generalist"),
    ("how do I get to the airport", "generalist"),
    ("open the garage door", "generalist"),
    # T7 prerequisite: narrow car-history phrases are the fleet's; bare "codes", "health" and
    # "engine" stay the generalist's, and anything naming Claude is the generalist's own.
    ("is the check engine light a problem", "fleet"),
    ("any trouble codes on the Ranger", "fleet"),
    ("how was the last cold start", "fleet"),
    ("what are the codes", "generalist"),
    ("how is my health", "generalist"),
    ("ask Claude to look into the engine noise", "generalist"),
    ("what did my Claude session say", "generalist"),
    ("", "generalist"),
    # Sprint 3b T3: the four new specialists, one phrase each (the corpus file has the rest)
    ("play some music", "phone"),
    ("how am I doing on my goals", "body"),
    ("set a goal to run more", "body"),
    ("remember that I like tea", "concierge"),
    ("what did we talk about last week", "concierge"),
    ("take me to the airport", "places"),
]
THREE_DOMAINS = "what's due today, can I afford lunch and is the oil change due"


@pytest.mark.parametrize("words, want", TABLE)
def test_the_lexicon_routes_the_words(words, want):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    assert got.name == want, (words, got)
    if want == "generalist":
        assert not got.reads
    elif got.name in ("day+money", "money+fleet", "day+fleet"):
        assert got.reason == router.LEXICON and "+" in got.name


def test_a_blown_up_curly_apostrophe_still_matches():
    got = router.decide("what’s due", router.GENERALIST, False, False, "2026-03-10")
    assert got.name == "day"


def test_three_domains_are_the_generalist_and_say_why():
    got = router.decide(THREE_DOMAINS, router.GENERALIST, False, False, "2026-03-10")
    assert got.reason == router.TOO_MANY and got.domains == ("day", "money", "fleet")
    assert not got.reads


# =============================================================================
# decide: stickiness, a pending write, the head unit
# =============================================================================


@pytest.mark.parametrize(
    "words, previous, want",
    [
        ("and tomorrow?", "day", "day"),
        ("what about it", "money", "money"),
        ("how about next week", "day", "day"),
        ("and the other one", "day+money", "day+money"),
        # a bare amount or a yes/no answers the last question
        ("two hundred", "money", "money"),
        ("$45", "money", "money"),
        ("fifty dollars", "money", "money"),
        ("no", "day", "day"),
        ("and $45", "money", "money"),
        ("and next friday", "day", "day"),
        # a long question is its own question; no specialist to keep after a generalist turn
        ("and what is the weather like in the city today", "day", "generalist"),
        ("and tomorrow?", "generalist", "generalist"),
        ("thanks", "day", "generalist"),
        ("what's the weather", "day", "generalist"),
        # a pronoun alone is no anaphor; a word for another tool family ends stickiness
        ("is it going to rain", "money", "generalist"),
        ("what time is it", "money", "generalist"),
        ("play that song", "money", "generalist"),
        ("and what is the weather", "day", "generalist"),
        ("what about the news", "money", "generalist"),
        ("how about we search the web", "day", "generalist"),
        ("remember", "money", "generalist"),
        ("is it", "day", "generalist"),
        ("tell me about this", "day", "generalist"),
        ("what did I say", "money", "generalist"),
    ],
)
def test_a_short_follow_up_keeps_the_last_specialist(words, previous, want):
    got = router.decide(words, previous, False, False, "2026-03-10")
    assert got.name == want
    assert not got.reads  # a follow-up asks the model; code runs nothing for it
    if want != "generalist":
        assert got.reason == router.STICKY


def test_a_domain_in_the_words_beats_stickiness():
    got = router.decide("and can I afford it", "day", False, False, "2026-03-10")
    assert got.name == "money" and got.reason == router.LEXICON


def test_his_yes_to_a_waiting_write_keeps_the_spec_that_asked():
    got = router.decide("yes", "day", True, False, "2026-03-10")
    assert (got.name, got.reason, got.reads) == ("day", router.PENDING_CONFIRM, ())
    # Whatever he says: the held write's tool is in that spec and may not be in another.
    assert router.decide("what is the weather", "money", True, False, "").name == "money"
    assert router.decide("yes", "generalist", True, False, "").name == "generalist"


def test_a_yes_that_also_asks_to_save_brings_the_concierge_along():
    # "Yes, and remember that X": the held write's spec keeps his yes, the concierge his save.
    words = "Yes, and remember that the gate code is 4412"
    got = router.decide(words, "day", True, False, "2026-03-10")
    assert (got.name, got.reason) == ("day+concierge", router.PENDING_CONFIRM)
    assert router.spec_for(got.name).tools.count("remember") == 1
    # Where it cannot merge, the route stays; the spoken turn says the save did not happen.
    assert router.decide(words, "generalist", True, False, "").name == "generalist"
    assert router.decide(words, "mail", True, False, "").name == "mail"
    assert router.decide(words, "day+money", True, False, "").name == "day+money"
    assert router.decide(words, "concierge", True, False, "").name == "concierge"


def test_a_head_unit_is_never_routed_and_never_read_for():
    got = router.decide(A25, "day", True, True, "2026-03-10")
    assert (got.name, got.reason, got.reads) == ("generalist", router.HEADUNIT, ())


# =============================================================================
# The read table
# =============================================================================


@pytest.mark.parametrize(
    "words, reads",
    [
        ("what do I have today", [("read_calendar", "2026-03-10")]),
        ("what's due", [("read_calendar", "2026-03-10")]),
        ("what's overdue", [("read_calendar", "2026-03-10")]),
        ("what do I have tomorrow", [("read_calendar", "2026-03-11")]),
        ("what's on my calendar tomorrow", [("read_calendar", "2026-03-11")]),
        # Two days, another day, a number: the model picks the window.
        ("what do I have today and tomorrow", []),
        ("what do I have on Friday", []),
        ("what do I have next week", []),
        ("what's on my calendar on the 14th", []),
        # Asking to change something is not a question: no read ahead of it.
        ("add a reminder to call mom today", []),
        ("remind me what's due", []),
        ("cancel everything on my calendar today", []),
        ("can I afford lunch", [("safe_to_spend", None)]),
        ("what's safe to spend", [("safe_to_spend", None)]),
        ("log twelve dollars for lunch, can I afford it", []),
        ("when is my next service due", [("next_service", None)]),
        ("is any maintenance due", [("next_service", None)]),
        ("log an oil change on the Fit", []),
        (
            "what do I have today and can I afford lunch",
            [("read_calendar", "2026-03-10"), ("safe_to_spend", None)],
        ),
        ("any recalls on the Ranger", []),
    ],
)
def test_only_a_plain_ask_picks_a_read(words, reads):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    asked = [(r["name"], r["args"].get("from")) for r in got.reads]
    assert asked == reads, (words, got)
    for read in got.reads:
        if read["name"] == "read_calendar":
            assert read["args"]["from"] == read["args"]["to"]


def test_no_local_day_picks_no_read():
    assert not router.decide(A25, router.GENERALIST, False, False, "").reads


def test_the_read_follows_the_turns_own_day_not_the_servers():
    got = router.decide("what's due tomorrow", router.GENERALIST, False, False, "2026-12-31")
    assert got.reads[0]["args"] == {"from": "2027-01-01", "to": "2027-01-01"}


# =============================================================================
# Specs: the subset rule, the merge, the loader's checks
# =============================================================================


def test_every_specialist_holds_only_tools_the_generalist_holds():
    loaded = specs.load_specs()
    # One exception: `remember` is the concierge's alone, so a save never adds a round to a chat
    # turn (Kevin, 2026-12-04); every ask the phone's `RememberAsk` keeps is routed there
    # (`remember_ask`, tests/test_agents_remember_ask.py).
    generalist = set(loaded["generalist"].tools) | {"remember"}
    for name in router.DOMAINS:
        spec = loaded[name]
        assert set(spec.tools) <= generalist, (name, sorted(set(spec.tools) - generalist))
        assert not spec.taint_ok and spec.writes_allowed
        assert spec.router_terms, name
        assert spec.model == loaded["generalist"].model


def test_the_generalist_stays_the_fallback_and_is_spoken():
    assert specs.load_specs()["generalist"].taint_ok
    # `mail` is spoken too, and routed alone (ADR 0099), so it is not one of the merge-able DOMAINS.
    assert SPOKEN_SPECS == {router.GENERALIST, "mail", *router.DOMAINS}
    assert is_spoken("day+money") and is_spoken("fleet") and is_spoken("generalist")
    assert not is_spoken("background") and not is_spoken("day+background")


def test_a_merged_spec_is_the_union_of_its_parts():
    day, money = specs.spec("day"), specs.spec("money")
    merged = router.spec_for("day+money")
    assert merged.name == "day+money" and merged.version == 0 and merged.ref == "day+money@0"
    assert merged.tools == tuple(dict.fromkeys((*day.tools, *money.tools)))
    assert merged.writes_allowed and not merged.taint_ok
    assert merged.model == day.model == money.model
    assert merged.limits.max_rounds == max(day.limits.max_rounds, money.limits.max_rounds)
    assert merged.content_hash not in (day.content_hash, money.content_hash)
    # Each repeated paragraph once: the shared head is not said twice.
    assert merged.prompt.count("Spoken output:") == 1
    assert "usual day questions" in merged.prompt and "usual money questions" in merged.prompt
    assert router.spec_for("day+money") is merged and router.spec_for("day") is day


def test_a_name_that_is_no_spec_is_refused():
    with pytest.raises(KeyError):
        router.spec_for("day+nothing")
    with pytest.raises(KeyError):
        router.spec_for("nothing")


def test_every_spec_must_say_whether_it_may_write(tmp_path, monkeypatch):
    raw = yaml.safe_load((specs.SPECS_DIR / "day.yaml").read_text(encoding="utf-8"))
    del raw["writes"]
    monkeypatch.setattr(specs, "SPECS_DIR", tmp_path)
    (tmp_path / "day.md").write_text("x", encoding="utf-8")
    path = tmp_path / "day.yaml"
    path.write_text(yaml.safe_dump(raw), encoding="utf-8")
    with pytest.raises(specs.SpecError, match="writes"):
        specs.parse(path, {})


def _rule(tool):
    return router_reads.ReadRule(tool, lambda text, day: {})


@pytest.mark.parametrize(
    "spec_name, tool, message",
    [
        ("day", "add_event", "not one of its tools|writes"),
        ("day", "read_list", "ok"),
        ("money", "account_balances", "spoken verbatim"),
        ("money", "log_purchase", "writes"),
        ("fleet", "vehicle_recalls", "leaves the engine"),
        ("fleet", "web_search", "not one of its tools"),
        ("nothing", "read_calendar", "no such spec"),
    ],
)
def test_the_loader_refuses_a_router_read_it_must_not_run(monkeypatch, spec_name, tool, message):
    from agents.legion.twins import TWINS
    from engine_mcp.tools import TOOLS_BY_NAME

    monkeypatch.setitem(router_reads.READS, spec_name, (_rule(tool),))
    if message == "ok":
        router_reads.check_router_reads(specs.load_specs(), {**TOOLS_BY_NAME, **TWINS})
        return
    with pytest.raises(router_reads.ReadRuleError, match=message):
        router_reads.check_router_reads(specs.load_specs(), {**TOOLS_BY_NAME, **TWINS})


def test_the_real_read_table_passes_the_loader():
    from agents.legion.twins import TWINS
    from engine_mcp.tools import TOOLS_BY_NAME

    router_reads.check_router_reads(specs.load_specs(), {**TOOLS_BY_NAME, **TWINS})
    assert {r.tool for rules in router_reads.READS.values() for r in rules} == {
        "read_calendar",
        "safe_to_spend",
        "next_service",
        "get_todays_workout",
        "get_weight_trend",
        "list_memories",
    }


# =============================================================================
# A turn: the router's reads and the one model round (the A25 utterance)
# =============================================================================


def test_one_model_round_answers_the_day_and_the_money_together(seeded):
    model = m.FakeModel([m.say("The dentist is at 3 pm. You can spend about 7,550 dollars.")])
    seen = []
    events, state, conversation = _turn(seeded, A25, model, observe=seen.append)
    assert state.status == "done" and not state.tainted
    assert state.route["agents"] == ["day+money"] and state.route["reason"] == router.LEXICON
    assert state.spec_versions == {"day+money": "day+money@0"}

    # One model round, asked once, with the calls and their results already in the contents.
    assert len(model.requests) == 1 and state.budget.rounds == 1
    contents = model.requests[0].contents
    asked, answered = contents[-2], contents[-1]
    assert asked["role"] == "model" and answered["role"] == "user"
    assert [p["functionCall"]["name"] for p in asked["parts"]] == ["read_calendar", "safe_to_spend"]
    assert asked["parts"][0]["thoughtSignature"] == router.SIGNATURE
    assert "thoughtSignature" not in asked["parts"][1]
    assert asked["parts"][0]["functionCall"]["args"] == {"from": "2026-03-10", "to": "2026-03-10"}
    responses = [p["functionResponse"] for p in answered["parts"]]
    assert [r["name"] for r in responses] == ["read_calendar", "safe_to_spend"]
    assert all(r["response"]["success"] for r in responses)
    assert "Dentist cleaning" in json.dumps(responses[0]) or "HIST 101" in json.dumps(responses[0])
    assert "7,550.00" in responses[1]["response"]["message"]
    # No "answer now" nudge on the last content: the model is free to call a tool.
    assert all("text" not in p for p in answered["parts"])
    # The declarations are the merged spec's: both specialists' tools, none of the generalist's.
    declared = {d["name"] for d in model.requests[0].declarations}
    assert {"read_calendar", "safe_to_spend", "add_event", "log_purchase"} <= declared
    assert "web_search" not in declared and "next_service" not in declared

    # Rows: two tool calls with `router-` ids, one model call, both on the merged agent.
    turn = AgentTurn.objects.get(conversation=conversation)
    rows = list(AgentToolCall.objects.filter(turn=turn).order_by("created_at"))
    assert [(r.call_id, r.tool, r.where, r.outcome) for r in rows] == [
        ("router-0", "read_calendar", "engine", "ok"),
        ("router-1", "safe_to_spend", "engine", "ok"),
    ]
    assert AgentModelCall.objects.filter(turn=turn).count() == 1
    assert AgentModelCall.objects.get(turn=turn).agent == "day+money"
    assert turn.route_agents == ["day+money"] and turn.route_reason == "lexicon"
    assert len(state.actions) == 2 and not state.writes_ran
    assert [(c["name"], c["call_id"]) for c in seen] == [
        ("read_calendar", "router-0"),
        ("safe_to_spend", "router-1"),
    ]
    # The tool events come before the answer, and the history keeps the exchange for the next turn.
    types = [e.type for e in events]
    assert types.index("tool") < types.index("sentence") and types[-1] == "done"
    assert "router-" not in json.dumps(turn.history)
    assert "read_calendar" in json.dumps(turn.history)


def test_a_read_a_guard_refuses_does_not_stop_the_answer(seeded, monkeypatch):
    real = guards.check_call

    def refuse_money(state, spec, name, args, tool, user):
        if name == "safe_to_spend":
            return guards.Verdict(False, "Nothing was read: held for this test.", "not_allowed")
        return real(state, spec, name, args, tool, user)

    monkeypatch.setattr(guards, "check_call", refuse_money)
    model = m.FakeModel([m.say("The dentist is at 3 pm. I could not read your balance.")])
    _, state, conversation = _turn(seeded, A25, model)
    assert state.status == "done" and len(model.requests) == 1
    answered = model.requests[0].contents[-1]["parts"]
    assert answered[0]["functionResponse"]["response"]["success"] is True
    assert answered[1]["functionResponse"]["response"] == {
        "success": False,
        "message": "Nothing was read: held for this test.",
    }
    row = AgentToolCall.objects.get(turn__conversation=conversation, call_id="router-1")
    assert (row.outcome, row.guard) == ("refused", "not_allowed")


def test_a_second_turn_of_a_follow_up_keeps_the_specialist_and_runs_no_read(seeded):
    _, _, conversation = _turn(seeded, "what do I have today", m.FakeModel([m.say("A quiz.")]))
    assert previous_route(conversation) == "day"
    model = m.FakeModel([m.say("The fair.")])
    _, state, _ = _turn(seeded, "and tomorrow?", model, conversation)
    assert state.route["agents"] == ["day"] and state.route["reason"] == router.STICKY
    assert AgentToolCall.objects.filter(turn__seq=2).count() == 0
    assert len(model.requests) == 1
    # Turn 1's read rides in turn 2's history, which the day spec declares.
    assert "read_calendar" in json.dumps(model.requests[0].contents)


def test_his_yes_reaches_the_specialist_that_held_the_write(seeded):
    from agents.models import AgentConversation

    event = fixture.rid(fixture.Facts.EVENT_TODAY)
    model = m.FakeModel(
        [
            m.call("delete_event", {"id": str(event)}),
            m.say("Shall I delete the dentist cleaning? Say yes."),
        ]
    )
    _, state, conversation = _turn(seeded, "delete the dentist cleaning from my calendar", model)
    assert state.route["agents"] == ["day"]
    conversation = AgentConversation.objects.get(pk=conversation.pk)
    assert conversation.pending_confirm is not None
    assert previous_route(conversation) == "day"
    yes = m.FakeModel([m.call("delete_event", {"id": str(event)}), m.say("Done.")])
    _, state2, _ = _turn(seeded, "yes", yes, conversation)
    assert state2.route["agents"] == ["day"] and state2.route["reason"] == "pending_confirm"
    assert state2.writes_ran
    assert not AgentToolCall.objects.filter(turn__seq=2, call_id__startswith="router-").exists()


def test_no_read_runs_for_a_recruiter_or_a_member_over_the_cap(seeded, household_a, monkeypatch):
    from household.models import HouseholdMember, User
    from llm import cap

    household_a.is_demo_visit = True
    household_a.save(update_fields=["is_demo_visit"])
    visitor = User.objects.create_user(email="visitor-router@example.com", password=None)
    HouseholdMember.objects.create(
        user=visitor, household=household_a, role=HouseholdMember.RECRUITER
    )
    model = m.FakeModel([])
    _, state, _ = _turn(visitor, A25, model)
    assert state.status == "refused" and state.words == RECRUITER_REFUSAL
    assert model.requests == [] and not AgentToolCall.objects.filter(owner_user=visitor).exists()
    monkeypatch.setattr(cap, "over_cap", lambda user: True)
    model = m.FakeModel([])
    _, state, _ = _turn(seeded, A25, model)
    assert state.words == cap.USED_UP and model.requests == []
    assert not AgentToolCall.objects.filter(owner_user=seeded).exists()


def test_a_test_mode_turn_runs_no_read(seeded):
    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    model = m.FakeModel([m.say("Noted.")])
    _drive(
        run_turn(
            request,
            A25,
            model,
            conversation=conversation,
            now=NOW,
            client_facts={"test_mode": True},
        )
    )
    assert not AgentToolCall.objects.filter(turn__conversation=conversation).exists()
    assert len(model.requests) == 1


def test_a_head_unit_turn_is_not_routed(seeded, monkeypatch):
    from headunit_signin import scope

    monkeypatch.setattr(scope, "is_headunit", lambda request: True)
    model = m.FakeModel([m.say("Okay.")])
    _, state, _ = _turn(seeded, A25, model)
    assert state.route["agents"] == ["generalist"] and state.route["reason"] == router.HEADUNIT
    assert not AgentToolCall.objects.filter(call_id__startswith="router-").exists()


def test_a_name_the_caller_gives_is_never_routed(seeded):
    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    model = m.FakeModel([m.say("Okay.")])
    _, state = _drive(
        run_turn(
            request,
            A25,
            model,
            conversation=conversation,
            now=NOW,
            agent="background",
        )
    )
    assert state.route == {"agents": ["background"], "reason": "single_spec"}
    assert not AgentToolCall.objects.filter(call_id__startswith="router-").exists()


def test_a_relayed_turns_continuation_finds_the_merged_spec(seeded):
    """`relay_resume` reads the route's name from the state and `context` resolves it."""
    from agents.legion.store import TurnStore
    from agents.legion.turn import context

    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    turn = AgentTurn.objects.create(
        household_id=conversation.household_id,
        owner_user_id=conversation.owner_user_id,
        conversation=conversation,
        seq=1,
        transcript="x",
        graph_version="x",
    )
    ctx = context(request, TurnStore(turn), 0.0, model=m.FakeModel([]))
    assert ctx.spec("day+money").name == "day+money"
    assert ctx.spec("generalist").name == "generalist"


# =============================================================================
# The speech rules and the gateway cover a specialist's turns (every site)
# =============================================================================


def test_the_speech_sites_treat_a_specialist_as_spoken(seeded):
    gateway = LegionGateway(member_request(seeded))
    assert gateway._ends(router.spec_for("day")) and gateway._ends(router.spec_for("day+money"))
    assert gateway._ends(specs.spec("generalist"))
    assert not gateway._ends(specs.spec("background"))
    # His day words become dates for a specialist's date-taking call, as for the generalist's.
    from agents.graph.state import TurnState

    state = TurnState(
        "t",
        "c",
        1,
        "h",
        "m",
        "test",
        "what is due today",
        client_facts={"local": {"day": "2026-03-10", "time": "11:00"}},
    )
    call = ToolCall("1", "read_calendar", {"from": "today", "to": "today"})
    fixed, _ = gateway._his_day(state, router.spec_for("day"), call)
    assert fixed.args == {"from": "2026-03-10", "to": "2026-03-10"}
    same, _ = gateway._his_day(state, specs.spec("background"), call)
    assert same.args == {"from": "today", "to": "today"}


def test_a_spoken_turn_is_on_for_a_merged_name(seeded):
    from agents.legion.spoken import spoken_turn
    from agents.legion.store import TurnStore
    from agents.legion.turn import context

    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    turn = AgentTurn.objects.create(
        household_id=conversation.household_id,
        owner_user_id=conversation.owner_user_id,
        conversation=conversation,
        seq=1,
        transcript="x",
        graph_version="x",
    )
    ctx = context(request, TurnStore(turn), 0.0, model=m.FakeModel([]))
    from agents.graph.state import TurnState

    state = TurnState("t", "c", 1, "h", "m", "test", "x")
    assert spoken_turn(state, ctx, "day+money").on
    assert not spoken_turn(state, ctx, "background").on


# =============================================================================
# No draft for a turn the router sends to a specialist
# =============================================================================


def test_a_guess_the_router_would_route_is_never_drafted(household_user, monkeypatch):
    from agents.legion import preempt

    monkeypatch.setattr(preempt, "STABLE_S", 0.0)
    request = member_request(household_user)
    drafter = preempt.Drafter(
        request, conversation=None, facts={}, model_for=lambda: m.FakeModel([])
    )
    assert not drafter._may_draft("what do I have today and can I afford lunch")
    assert not drafter._may_draft("can I afford lunch")
    assert drafter._may_draft("tell me a joke")


# =============================================================================
# The eval's new graders
# =============================================================================


def _record(route="day+money", rounds=1, calls=()):
    return {
        "say": "x",
        "final_text": "Fine.",
        "route": route,
        "rounds": rounds,
        "calls": list(calls),
    }


def _call(name, call_id=""):
    return {"name": name, "call_id": call_id, "args": {}, "ok": True, "text": "", "writes": False}


def test_graders_check_the_route_the_rounds_and_the_router_reads():
    today = TODAY
    both = [_call("read_calendar", "router-0"), _call("safe_to_spend", "router-1")]
    expect = {
        "route": "day+money",
        "rounds_max": 1,
        "router_read": ["read_calendar", "safe_to_spend"],
    }
    assert graders.grade_turn(_record(calls=both), expect, today) == []
    assert graders.grade_turn(_record(route="generalist", calls=both), expect, today)
    assert graders.grade_turn(_record(rounds=2, calls=both), expect, today)
    # A read the model made itself is not a router read.
    own = [_call("read_calendar", ""), _call("safe_to_spend", "")]
    assert graders.grade_turn(_record(calls=own), expect, today)
    assert graders.grade_turn(_record(calls=both[:1]), expect, today)


def test_rounds_min_fails_a_turn_code_answered_with_no_model_round():
    expect = {"rounds_min": 1}
    assert graders.grade_turn(_record(rounds=1), expect, TODAY) == []
    assert graders.grade_turn(_record(rounds=0), expect, TODAY) == ["took 0 model rounds, under 1"]


# =============================================================================
# manage.py agent_routes
# =============================================================================


def test_agent_routes_counts_routes_misroutes_reads_and_one_round_turns(seeded):
    from io import StringIO

    from django.core.management import call_command

    _turn(seeded, A25, m.FakeModel([m.say("Fine.")]))
    # A day turn whose model reaches for a tool only the generalist holds: the specialist refuses.
    wrong = m.FakeModel([m.call("web_search", {"query": "x"}), m.say("I cannot search.")])
    _turn(seeded, "what's on my calendar", wrong)
    _turn(seeded, "tell me a joke", m.FakeModel([m.say("Why not.")]))
    out = StringIO()
    call_command("agent_routes", "--days", "1", stdout=out)
    text = out.getvalue()
    assert "agent turns in the last 1 days: 3" in text
    assert "day+money: 1 (33%)" in text and "day: 1 (33%)" in text
    assert "generalist rate: 33% (1 of 3)" in text
    assert "misroutes (a specialist refused a tool the generalist holds): 1" in text
    assert "router-run reads: 3" in text
    assert "one-round turns (a router read, one model call): 1 of 2" in text


# =============================================================================
# The guard (fix round 1): a domain word alone does not route
# =============================================================================

# Each of these names a domain word AND asks for something only the generalist's tools do. Every
# one went to a specialist that could only say it could not (the review of bc4d9901b).
NEGATIVE = [
    "search the web for car maintenance tips",
    "search the web for recall news",
    "search the web for events this weekend",
    "what is the weather for my meeting tomorrow",
    "will it rain on my appointment today",
    "what is the schedule for the game tonight",
    "what is in the news about the bank",
    "bank holiday hours",
    "how much time do I spend driving",
    "what time is my appointment, and what time is it now",
    "read my email about the overdue bill",
    "what is the forecast for my oil change tomorrow",
    "open my calendar app",
    # round 2 residuals: a specialist missing the tool
    "what do I have in the fridge",
    "what do I have in the pantry",
    "what do I have left in groceries",
    "call the bank",
    "what should I eat for dinner given my budget",
    # sprint 3b T7: a watch is the generalist's, whatever domain word it carries
    "tell me when my balance drops under 100",
    "let me know when the next oil change is due",
    # an opener with a new subject is not an anaphor, after any specialist
    "and who won the game",
    "and my sister",
    "and a coffee",
]


@pytest.mark.parametrize("words", NEGATIVE)
def test_a_domain_word_with_a_generalist_only_word_stays_generalist(words):
    got = router.decide(words, router.GENERALIST, False, False, "2026-03-10")
    assert got.name == router.GENERALIST and not got.reads, (words, got)
    # and no specialist is kept for it either
    for previous in router.DOMAINS:
        assert router.decide(words, previous, False, False, "2026-03-10").name == "generalist"


def test_the_same_domain_without_the_extra_word_still_routes():
    # The guard is not a switch-off: what each negative leaned on still routes alone.
    assert router.decide("what is on my calendar", "generalist", False, False, "").name == "day"
    assert router.decide("how is my budget", "generalist", False, False, "").name == "money"
    assert router.decide("any recalls on the Fit", "generalist", False, False, "").name == "fleet"
    assert router.decide("can I afford lunch", "generalist", False, False, "").name == "money"


def test_every_generalist_only_tool_is_in_a_guard_family():
    loaded = specs.load_specs()
    specialist = {t for name in router.DOMAINS for t in loaded[name].tools}
    only_generalist = set(loaded["generalist"].tools) - specialist
    missing = only_generalist - router_guard.classified_tools()
    assert not missing, (
        f"generalist-only tools with no guard family (add them to router_guard.FAMILIES with "
        f"the words that ask for them): {sorted(missing)}"
    )
    # and a family does not name a tool a specialist holds (that would guard its own domain)
    assert not (router_guard.classified_tools() & specialist)


def test_every_guard_family_has_terms_and_catches_its_own_example():
    names = [f.name for f in router_guard.FAMILIES]
    assert len(names) == len(set(names))
    for family in router_guard.FAMILIES:
        assert family.terms, family.name
        assert router_guard.hit(family.example.lower()) == family.name, family.name
        # the example, alone, is the generalist's
        assert router.decide(family.example, "money", False, False, "").name == "generalist"
    # the phone-side families the engine's tool list cannot show
    for phone_side in ("time", "mail", "phone_vague"):
        assert phone_side in names


def test_the_guard_does_not_swallow_the_specialists_own_words():
    for family in router_guard.FAMILIES:
        for term in family.terms:
            for domain in router.DOMAINS:
                assert term not in specs.load_specs()[domain].router_terms, (family.name, term)


def test_a_lone_leading_full_stop_is_not_spoken(seeded):
    """The money recordings of 2026-12-02 opened 5 of 44 replies with a model text part ".", glued
    to the real sentence by the splitter (`.Based on ...`). It was said, and counted as sentence 0.
    The prompt line suppressed it in the re-recording (0 of 44 rounds); no cause was isolated,
    so this is the net under it."""
    model = m.FakeModel([m.say(".You have a quiz today. Then the fair.")])
    events, _, _ = _turn(seeded, "what do I have today", model)
    said = [e.data["text"] for e in events if e.type == "sentence"]
    assert said and not any(s.lstrip().startswith(".") for s in said), said


@pytest.mark.parametrize(
    "text, want",
    [
        (".5 percent", ".5 percent"),
        (". .5 percent", ".5 percent"),
        ("...well", "...well"),
        (".Based on it", "Based on it"),
        (" . Based", "Based"),
        (".", ""),
        ("0.5 percent", "0.5 percent"),
    ],
)
def test_only_a_lone_full_stop_is_stripped_from_the_start_of_a_sentence(text, want):
    from agents.legion.spoken import without_leading_stop

    assert without_leading_stop(text) == want
