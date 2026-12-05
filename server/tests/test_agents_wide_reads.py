"""Wide router reads (ADR 0097 amended 2026-12-03, Kevin: "skip the second round more often"):
more reads the router runs before the model's first round, a day read for a plain follow-up, and
two reads whose answer code says with no model round, all behind LEGION_AGENTS_WIDE_READS.

1. **Off is what it was.** `router_reads_flag_off.json` is every corpus and eval sentence's route
   AND reads as the router decided them before this change (written from the base commit, less
   the five reads of another question the 2026-12-05 narrowing dropped and three service reads of
   a car named, not said as a car); with the switch off the router decides each the same,
   follow-up reads included.
2. **On changes reads, never a route.** The same sentences route identically with it on.
3. **The new reads**, each pinned to the sentence that asks for it, and what still picks none.
4. **The loader** refuses a wide rule it must not run, as it does the old table.
5. **The words code says** (`read_words.py`): only what the read returned; empty is said as empty;
   anything it cannot say whole goes back to the model.
6. **A turn**: no model round for a code-said answer, one for a router read, and the model again
   when the read failed. The eval suite's code-said cases replay with no rounds at all.

Every model answer is scripted (`FakeModel`); nothing reaches Google, every utterance is invented.
"""

from __future__ import annotations

import datetime as dt
import json
import random
import re
from pathlib import Path
from zoneinfo import ZoneInfo

import pytest
import yaml

from agents.evals import fixture, runner
from agents.evals.runner import member_request
from agents.legion import guards, read_words, router, router_reads, specs, twins
from agents.legion.flags import WIDE_READS_ENV
from agents.legion.turn import open_conversation, previous_reads, run_turn
from agents.models import AgentModelCall, AgentToolCall, AgentTurn
from agents.runtime import model as m
from engine_mcp.tools import run_engine_tool

DATA = Path(__file__).resolve().parent / "data"
GOLDEN = json.loads((DATA / "router_reads_flag_off.json").read_text(encoding="utf-8"))
DAY = "2026-03-10"  # a Tuesday
NOW = dt.datetime(2026, 3, 10, 17, 0, tzinfo=dt.UTC)  # 11:00 in Chicago
TODAY = dt.date(2026, 3, 10)


@pytest.fixture
def off(monkeypatch):
    monkeypatch.delenv(WIDE_READS_ENV, raising=False)
    monkeypatch.delenv("LEGION_MAIL", raising=False)


@pytest.fixture
def on(monkeypatch):
    monkeypatch.setenv(WIDE_READS_ENV, "on")
    monkeypatch.delenv("LEGION_MAIL", raising=False)


def _decide(said, previous=router.GENERALIST, previous_reads=()):
    return router.decide(said, previous, False, False, DAY, False, previous_reads)


# =============================================================================
# 1-2. Off is what it was; on changes reads, never a route
# =============================================================================


def test_the_golden_covers_the_corpus_and_every_eval_sentence():
    assert len(GOLDEN) >= 300
    assert any(row[2]["reads"] for row in GOLDEN)


@pytest.mark.parametrize("value", ["", "off", "1", "true", "ON "])
def test_only_on_turns_it_on(monkeypatch, value):
    from agents.legion import flags

    monkeypatch.setenv(WIDE_READS_ENV, value)
    assert flags.wide_reads_enabled() is (value.strip().lower() == "on")


def test_off_decides_every_sentence_as_before(off):
    changed = []
    for said, previous, want in GOLDEN:
        # A follow-up's reads are never looked at with the switch off, whatever came before.
        got = _decide(said, previous, ("read_calendar",)).to_route()
        if got != want:
            changed.append((said, previous, got, want))
    assert changed == []


def test_on_routes_every_sentence_as_before(on):
    moved = []
    for said, previous, want in GOLDEN:
        got = _decide(said, previous, ("read_calendar",)).to_route()
        if {k: got[k] for k in ("agents", "reason", "domains")} != {
            k: want[k] for k in ("agents", "reason", "domains")
        }:
            moved.append((said, previous, got, want))
    assert moved == []


def test_on_keeps_every_read_off_picked(on):
    """With it on, a sentence keeps the read it had (the speaking flag aside)."""
    lost = []
    for said, previous, want in GOLDEN:
        got = [{"name": r["name"], "args": r["args"]} for r in _decide(said, previous).reads]
        if want["reads"] and got != want["reads"]:
            lost.append((said, got, want["reads"]))
    assert lost == []


# =============================================================================
# 3. The new reads
# =============================================================================

WEEK = {"from": DAY, "to": "2026-03-16"}
TOMORROW = {"from": "2026-03-11", "to": "2026-03-11"}
FRIDAY = {"from": "2026-03-13", "to": "2026-03-13"}
TODAY_ARGS = {"from": DAY, "to": DAY}

# (said, previous, previous turn's reads, the reads with the switch on). A read that `speaks` is
# written with a trailing "!".
WIDE = [
    # code says the answer
    ("what's due today", "generalist", (), [("read_calendar!", TODAY_ARGS)]),
    ("is anything overdue?", "generalist", (), [("read_calendar!", TODAY_ARGS)]),
    ("what do I have due?", "generalist", (), [("read_calendar!", TODAY_ARGS)]),
    ("anything due tomorrow", "generalist", (), [("read_calendar!", TOMORROW)]),
    ("what's due this week", "generalist", (), [("read_calendar!", WEEK)]),
    ("what's due Friday", "generalist", (), [("read_calendar!", FRIDAY)]),
    ("what reminders do I have", "generalist", (), [("read_list!", {})]),
    ("what are my reminders?", "generalist", (), [("read_list!", {})]),
    ("read me my reminders", "generalist", (), [("read_list!", {})]),
    ("what's on my to-do list", "generalist", (), [("read_list!", {})]),
    # the model answers from the read
    ("what's on my calendar this week", "generalist", (), [("read_calendar", WEEK)]),
    ("any meetings this week", "generalist", (), [("read_calendar", WEEK)]),
    ("what's on my calendar on Friday", "generalist", (), [("read_calendar", FRIDAY)]),
    ("what do I have today", "generalist", (), [("read_calendar", TODAY_ARGS)]),
    ("how much have I spent this month?", "generalist", (), [("monthly_spend", {})]),
    ("how am I doing against my budget?", "generalist", (), [("budgets", {})]),
    ("what's my budget looking like", "generalist", (), [("budgets", {})]),
    ("what pending charges have I logged?", "generalist", (), [("list_pending_transactions", {})]),
    ("what's my net worth", "generalist", (), [("net_worth", {})]),
    ("what's my runway", "generalist", (), [("runway", {})]),
    ("what's my cash flow this month", "generalist", (), [("cash_flow", {})]),
    ("what are my goals", "generalist", (), [("list_goals", {})]),
    ("what's in my memory", "generalist", (), [("list_memories", {})]),
    # a day follow-up after a calendar read
    ("and tomorrow?", "day", ("read_calendar",), [("read_calendar", TOMORROW)]),
    ("what about tomorrow?", "day", ("read_calendar",), [("read_calendar", TOMORROW)]),
    ("what about Friday", "day", ("read_calendar",), [("read_calendar", FRIDAY)]),
    ("and this week", "day", ("read_calendar",), [("read_calendar", WEEK)]),
    # two domains: two reads, and the model answers both
    (
        "what's due today and can I afford lunch",
        "generalist",
        (),
        [("read_calendar", TODAY_ARGS), ("safe_to_spend", {})],
    ),
    # a due ask with more after it: read, but the model answers the rest
    ("what's due today and how are my grades", "generalist", (), [("read_calendar", TODAY_ARGS)]),
    # an ask that names school: code would say reminders too, so the model answers the read
    ("what's due for school this week", "generalist", (), [("read_calendar", WEEK)]),
    ("what's due for school today", "generalist", (), [("read_calendar", TODAY_ARGS)]),
    ("what homework is due today", "generalist", (), [("read_calendar", TODAY_ARGS)]),
    ("any assignments due tomorrow", "generalist", (), [("read_calendar", TOMORROW)]),
    # ---- what still picks no read ----
    # words after the ask that are not a day, and school work with no day named (2026-12-05)
    ("what's due today for chemistry", "generalist", (), []),
    ("any assignments due", "generalist", (), []),
    # the other ask asks the calendar again: today's read would be taken for its answer
    ("what's due today and when is my dentist appointment", "generalist", (), []),
    # a follow-up after more than one read: the phone's rule too
    ("and this week", "day", ("read_calendar", "read_calendar"), []),
    ("is anything due before my meeting on Friday", "generalist", (), []),
    ("what's due for chem 120", "generalist", (), []),
    ("what's due by Friday", "generalist", (), []),
    ("add buy stamps to my to-do list", "generalist", (), []),
    ("do I have any reminders today", "generalist", (), []),
    ("remind me to call the landlord tomorrow", "generalist", (), []),
    ("what's due next week", "generalist", (), []),
    ("what's on my calendar on Friday and Saturday", "generalist", (), []),
    ("how much have I spent on groceries", "generalist", (), []),
    ("forget what I said about my budget", "generalist", (), []),
    ("what is my workout schedule", "generalist", (), []),
    # its GET can store a proposal (`get_energy_estimate`): the model's to call, never a pre-run
    ("how many calories should I eat", "generalist", (), []),
    ("what's my energy estimate", "generalist", (), []),
    # a follow-up after anything but one calendar read, or after another spec
    ("and tomorrow?", "day", ("read_list",), []),
    ("and tomorrow?", "day", ("read_calendar", "update_event"), []),
    ("and tomorrow?", "day", (), []),
    ("and tomorrow?", "body", ("get_todays_workout",), []),
    ("how about next week", "day", ("read_calendar",), []),
    ("and my sister", "day", ("read_calendar",), []),
]


def _shown(reads) -> list:
    return [(r["name"] + ("!" if r.get("speaks") else ""), r["args"]) for r in reads]


@pytest.mark.parametrize("row", WIDE, ids=lambda row: f"{row[0][:40]}|{row[1]}|{len(row[2])}")
def test_each_new_read_is_picked_only_where_it_is_plainly_asked(on, row):
    said, previous, before, want = row
    assert _shown(_decide(said, previous, before).reads) == want


@pytest.mark.parametrize("row", WIDE, ids=lambda row: f"{row[0][:40]}|{row[1]}|{len(row[2])}")
def test_with_it_off_none_of_the_new_reads_is_picked(off, row):
    said, previous, before, _want = row
    got = _shown(_decide(said, previous, before).reads)
    old = {r.tool for rules in router_reads.READS.values() for r in rules}
    assert all(not name.endswith("!") and name in old for name, _ in got), got


def test_every_new_sentence_is_in_the_router_corpus():
    corpus = yaml.safe_load((DATA / "router_utterances.yaml").read_text(encoding="utf-8"))
    said = {row[0] for row in corpus["utterances"]}
    for sentence in (
        "what's due this week",
        "what reminders do I have",
        "what's on my to-do list",
        "how much have I spent this month",
        "how am I doing against my budget",
        "what pending charges have I logged",
        "what are my goals",
        "what about tomorrow?",
    ):
        assert sentence in said, sentence


def test_no_local_day_and_no_specialist_pick_no_wide_read(on):
    assert router.decide("what reminders do I have", local_day="").reads == ()
    # The preempt draft decides with no day: a routed guess is never drafted (`preempt.py`).
    assert router.decide("and tomorrow?", "day", previous_reads=("read_calendar",)).reads == ()
    assert _decide("I can't cope, what's due today").reads == ()
    assert router.decide("what's due today", "day", True, False, DAY).reads == ()
    assert router.decide("what's due today", is_headunit=True, local_day=DAY).reads == ()


# =============================================================================
# 4. The loader
# =============================================================================


def _registry():
    from agents.legion.twins import TWINS
    from engine_mcp.tools import TOOLS_BY_NAME

    return {**TOOLS_BY_NAME, **TWINS}


def test_the_wide_table_passes_the_loader_and_names_its_reads():
    router_reads.check_router_reads(specs.load_specs(), _registry())
    wide = {r.tool for rules in router_reads.WIDE_READS.values() for r in rules}
    old = {r.tool for rules in router_reads.READS.values() for r in rules}
    assert wide - old == {
        "read_list",
        "monthly_spend",
        "budgets",
        "list_pending_transactions",
        "net_worth",
        "runway",
        "cash_flow",
        "list_goals",
    }
    # Its GET can store a proposal (review r1): never run ahead of the model.
    assert "get_energy_estimate" not in wide
    speaks = {r.tool for rules in router_reads.WIDE_READS.values() for r in rules if r.speaks}
    assert speaks == set(read_words.WORDS) == {"read_calendar", "read_list"}
    # Every old rule is still in the wide list of its spec.
    for name, rules in router_reads.READS.items():
        assert set(rules) <= set(router_reads.WIDE_READS[name]), name


@pytest.mark.parametrize(
    "spec_name, rule, message",
    [
        ("money", router_reads.ReadRule("log_purchase", lambda t, d: {}), "writes"),
        ("money", router_reads.ReadRule("account_balances", lambda t, d: {}), "spoken verbatim"),
        ("fleet", router_reads.ReadRule("vehicle_recalls", lambda t, d: {}), "leaves the engine"),
        ("day", router_reads.ReadRule("web_search", lambda t, d: {}), "not one of its tools"),
        (
            "money",
            router_reads.ReadRule("monthly_spend", lambda t, d: {}, speaks=True),
            "speaks with no words",
        ),
    ],
)
def test_the_loader_refuses_a_wide_read_it_must_not_run(monkeypatch, spec_name, rule, message):
    rules = router_reads.WIDE_READS[spec_name]
    monkeypatch.setitem(router_reads.WIDE_READS, spec_name, (*rules, rule))
    with pytest.raises(router_reads.ReadRuleError, match=message):
        router_reads.check_router_reads(specs.load_specs(), _registry())


def test_the_loader_refuses_a_third_party_read_in_the_wide_table(monkeypatch):
    from assistant.read_through import THIRD_PARTY_TOOLS

    tool = sorted(THIRD_PARTY_TOOLS)[0]
    monkeypatch.setitem(
        router_reads.WIDE_READS, "day", (router_reads.ReadRule(tool, lambda t, d: {}),)
    )
    with pytest.raises(router_reads.ReadRuleError):
        router_reads.check_router_reads(specs.load_specs(), _registry())


# =============================================================================
# 5. The words code says
# =============================================================================


def _due(open_items, done=0, says=None, today="Tuesday 2026-03-10", nothing_overdue=None):
    """A `read_calendar` result as code reads it; by default it looked and found none overdue."""
    looked = says is None if nothing_overdue is None else nothing_overdue
    due = {"open_items": open_items, "done": done, "says": says or twins.NOTHING_OVERDUE}
    return {"success": True, "due": {**due, "today": today, "nothing_overdue": looked}}


def _item(title, due, overdue=False):
    return {"id": "x", "title": title, "due": due, "source": "calendar", "overdue": overdue}


def test_due_words_say_overdue_then_due_then_done():
    result = _due(
        [
            _item("MATH 110 homework 7", "yesterday, Mon Mar 9, 2026 23:59", overdue=True),
            _item("Call the landlord", "today, Tue Mar 10, 2026 18:00"),
            _item("HIST 101 reading quiz", "today, Tue Mar 10, 2026 23:59"),
        ],
        done=1,
    )
    assert read_words.due_words(result, TODAY_ARGS, TODAY) == (
        "One thing is overdue: MATH 110 homework 7, yesterday at 11:59 PM.",
        "Two things are due today: Call the landlord at 6 PM; HIST 101 reading quiz at 11:59 PM.",
        "One is already done.",
    )


def test_due_words_name_each_day_across_a_week_and_an_all_day_row_has_no_time():
    result = _due(
        [
            _item("HIST 101 reading quiz", "today, Tue Mar 10, 2026 23:59"),
            _item("CHEM 120 lab report", "Fri Mar 13, 2026 09:30"),
            _item("Career fair form", "Sat Mar 14, 2026"),
        ]
    )
    assert read_words.due_words(result, WEEK, TODAY) == (
        "Three things are due this week: HIST 101 reading quiz, today at 11:59 PM; "
        "CHEM 120 lab report, Friday, March 13 at 9:30 AM; Career fair form, Saturday, March 14.",
        "Nothing is overdue.",
    )


def test_empty_is_said_as_empty_with_its_window():
    assert read_words.due_words(_due([]), TOMORROW, TODAY) == (
        "Nothing open is due tomorrow.",
        "Nothing is overdue.",
    )
    assert read_words.due_words(_due([]), FRIDAY, TODAY)[0] == "Nothing open is due on Friday."
    overdue_only = _due([_item("MATH 110 homework 7", "Mon Mar 9, 2026 23:59", overdue=True)])
    assert read_words.due_words(overdue_only, TOMORROW, TODAY) == (
        "One thing is overdue: MATH 110 homework 7, Monday, March 9 at 11:59 PM.",
        "Nothing open is due tomorrow.",
    )


@pytest.mark.parametrize(
    "result, args",
    [
        ({"success": False, "message": "Nothing was read."}, TODAY_ARGS),
        (
            _due([], says="Could not read the calendar, so this may be missing items: say so."),
            TODAY_ARGS,
        ),
        (_due([_item(f"Task {n}", "today, Tue Mar 10, 2026 23:59") for n in range(9)]), TODAY_ARGS),
        (_due([_item("Odd", "sometime soon")]), TODAY_ARGS),
        (_due([]), {"from": DAY, "to": "2026-03-12"}),
        (_due([], today="garbled"), TODAY_ARGS),
        ({"success": True}, TODAY_ARGS),
    ],
    ids=[
        "failed",
        "unreadable",
        "too_long",
        "unknown_shape",
        "odd_window",
        "no_today",
        "no_due",
    ],
)
def test_anything_code_cannot_say_whole_goes_to_the_model(result, args):
    assert read_words.due_words(result, args, TODAY) is None


def test_list_words_say_reminders_and_the_to_do_list():
    result = {
        "success": True,
        "items": [
            {"text": "Call the landlord", "done": False, "due": "today, Tue Mar 10, 2026 18:00"},
            {"text": "Renew the car registration", "done": False, "due": "no date set"},
            {"text": "Pick up the parcel", "done": False, "due": "no date set", "place": "Work"},
            {
                "text": "Pay the water bill",
                "done": False,
                "due": "Mon Mar 9, 2026 09:00",
                "overdue": True,
            },
            {"text": "Old one", "done": True, "due": "no date set"},
        ],
        "todo_list": [
            {"item_id": "1", "text": "Buy printer ink"},
            {"item_id": "2", "text": "Stamps"},
        ],
    }
    assert read_words.list_words(result, {}, TODAY) == (
        "Four open reminders: Call the landlord, today at 6 PM; Renew the car registration, no "
        "date set; Pick up the parcel, no date set, when you get to Work; Pay the water bill, "
        "Monday, March 9 at 9 AM, overdue.",
        "On your to-do list: Buy printer ink; Stamps.",
    )


def test_list_words_say_each_empty_half_as_empty():
    empty = {"success": True, "items": [], "message": "No reminders and no open to-dos."}
    assert read_words.list_words(empty, {}, TODAY) == (
        "No open reminders.",
        "Nothing is open on your to-do list.",
    )
    assert read_words.list_words({"success": False}, {}, TODAY) is None
    many = {"success": True, "items": [], "todo_list": [{"text": f"t{n}"} for n in range(9)]}
    assert read_words.list_words(many, {}, TODAY) is None


# Two clocks: the router builds the window from the turn's day (the device's), the read counts
# overdue and says "today" on the household's. Code speaks only when both name the same day.
BEHIND = TODAY - dt.timedelta(days=1)  # the device is still on Monday; the household is on Tuesday
AHEAD = TODAY + dt.timedelta(days=1)  # the device is on Wednesday already


@pytest.mark.parametrize("day", [BEHIND, AHEAD], ids=["device_behind", "device_ahead"])
def test_due_words_are_none_when_the_reads_today_is_not_the_turns(day):
    window = {"from": day.isoformat(), "to": day.isoformat()}
    assert read_words.due_words(_due([]), window, day) is None
    due_today = _due([_item("HIST 101 reading quiz", "today, Tue Mar 10, 2026 23:59")])
    assert read_words.due_words(due_today, window, day) is None


def test_nothing_is_overdue_is_said_only_when_the_read_says_it_looked():
    # `twins.says` leaves the sentence out when the window never reached today.
    did_not_look = _due([], says="Nothing open is due in this window.")
    assert read_words.due_words(did_not_look, TODAY_ARGS, TODAY) == ("Nothing open is due today.",)
    # The flag says it, never the words: a task can be titled with the sentence.
    titled = _due(
        [_item("Nothing is overdue.", "today, Tue Mar 10, 2026 23:59")],
        says="1 open and due, not done, not overdue yet: Nothing is overdue. (due today, "
        "Tue Mar 10, 2026 23:59, calendar).",
        nothing_overdue=False,
    )
    assert read_words.due_words(titled, TODAY_ARGS, TODAY) == (
        "One thing is due today: Nothing is overdue. at 11:59 PM.",
    )
    looked = twins.summarize([], TODAY, TODAY, TODAY, NOW)
    assert twins.NOTHING_OVERDUE in twins.says(looked)
    not_looked = twins.summarize([], BEHIND, BEHIND, TODAY, NOW)
    assert twins.NOTHING_OVERDUE not in twins.says(not_looked)


@pytest.mark.parametrize("day", [BEHIND, AHEAD], ids=["device_behind", "device_ahead"])
def test_list_words_are_none_when_a_reminders_today_is_not_the_turns(day):
    result = {
        "success": True,
        "items": [
            {"text": "Call the landlord", "done": False, "due": "today, Tue Mar 10, 2026 18:00"}
        ],
    }
    assert read_words.list_words(result, {}, TODAY) is not None
    assert read_words.list_words(result, {}, day) is None
    # A row named by its date alone means the same day on either clock.
    dated = {
        "success": True,
        "items": [{"text": "Renew", "done": False, "due": "Fri Mar 13, 2026"}],
    }
    assert read_words.list_words(dated, {}, day) == (
        "One open reminder: Renew, Friday, March 13.",
        "Nothing is open on your to-do list.",
    )


# =============================================================================
# 6. A turn
# =============================================================================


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


def _turn(user, text, model, conversation=None):
    request = member_request(user)
    conversation = conversation or open_conversation(request, None, "test")
    events, state = _drive(run_turn(request, text, model, conversation=conversation, now=NOW))
    return events, state, conversation


@pytest.mark.django_db
def test_whats_due_today_is_said_by_code_with_no_model_round(seeded, on):
    model = m.FakeModel([])
    events, state, conversation = _turn(seeded, "what's due today", model)
    assert model.requests == [] and state.budget.rounds == 0
    assert state.status == "done" and not state.tainted
    assert state.route["agents"] == ["day"] and list(state.spec_versions) == ["day"]
    said = [e.data["text"] for e in events if e.type == "sentence"]
    assert said == [
        f"One thing is overdue: {fixture.Facts.TASK_OVERDUE}, yesterday at 11:59 PM.",
        f"Three things are due today: {fixture.Facts.REMINDER_TODAY} at 6 PM; "
        f"{fixture.Facts.TASK_TODAY_B} at 11:59 PM; {fixture.Facts.TASK_TODAY_A} at 11:59 PM.",
        "One is already done.",
    ]
    assert events[-1].type == "done" and events[-1].data["final_text"] == " ".join(said)
    assert [e.type for e in events].index("tool") < [e.type for e in events].index("sentence")

    turn = AgentTurn.objects.get(conversation=conversation)
    assert turn.route_agents == ["day"] and turn.status == "done"
    assert turn.final_text == " ".join(said)
    assert [(r.call_id, r.tool, r.outcome) for r in AgentToolCall.objects.filter(turn=turn)] == [
        ("router-0", "read_calendar", "ok")
    ]
    assert AgentModelCall.objects.filter(turn=turn).count() == 0
    # The history is a valid exchange the next turn's model reads: the call, its result, the words.
    roles = [msg["role"] for msg in turn.history]
    assert roles[-3:] == ["model", "user", "model"]
    assert turn.history[-1]["parts"] == [{"text": " ".join(said)}]


@pytest.mark.django_db
def test_the_same_question_with_it_off_asks_the_model_as_before(seeded, off):
    model = m.FakeModel([m.say("The quiz and the discussion post.")])
    _, state, conversation = _turn(seeded, "what's due today", model)
    assert len(model.requests) == 1 and state.budget.rounds == 1
    assert state.final_text == "The quiz and the discussion post."
    assert previous_reads(conversation) == ("read_calendar",)


@pytest.mark.django_db
def test_a_read_a_guard_refuses_goes_back_to_the_model(seeded, on, monkeypatch):
    real = guards.check_call

    def refuse(state, spec, name, args, tool, user):
        if name == "read_list":
            return guards.Verdict(False, "Nothing was read: held for this test.", "not_allowed")
        return real(state, spec, name, args, tool, user)

    monkeypatch.setattr(guards, "check_call", refuse)
    model = m.FakeModel([m.say("I could not read your reminders just now.")])
    _, state, _ = _turn(seeded, "what reminders do I have", model)
    assert len(model.requests) == 1 and state.budget.rounds == 1
    assert state.final_text == "I could not read your reminders just now."


@pytest.mark.django_db
def test_reminders_are_said_by_code_and_a_follow_up_after_them_reads_nothing(seeded, on):
    model = m.FakeModel([m.say("Tomorrow is the lecture.")])
    events, state, conversation = _turn(seeded, "what reminders do I have", m.FakeModel([]))
    said = " ".join(e.data["text"] for e in events if e.type == "sentence")
    assert state.budget.rounds == 0
    for words in (fixture.Facts.REMINDER_SOON, fixture.Facts.REMINDER_TODAY, fixture.Facts.TODO_A):
        assert words in said
    _, state, _ = _turn(seeded, "and tomorrow?", model, conversation)
    assert state.route["reason"] == router.STICKY and state.route["reads"] == []
    assert AgentToolCall.objects.filter(turn__seq=2).count() == 0
    # The code-said words ride in the next turn's history.
    assert fixture.Facts.TODO_A in json.dumps(model.requests[0].contents)


@pytest.mark.django_db
def test_a_day_follow_up_after_the_calendar_runs_the_next_days_read_and_one_round(seeded, on):
    _, _, conversation = _turn(seeded, "what do I have today", m.FakeModel([m.say("A quiz.")]))
    model = m.FakeModel([m.say("The lecture and the career fair.")])
    _, state, _ = _turn(seeded, "and tomorrow?", model, conversation)
    assert state.route["reason"] == router.STICKY
    assert state.route["reads"] == [{"name": "read_calendar", "args": TOMORROW}]
    assert len(model.requests) == 1 and state.budget.rounds == 1
    asked = model.requests[0].contents[-2]["parts"][0]["functionCall"]
    assert asked == {"name": "read_calendar", "args": TOMORROW}
    assert [r.call_id for r in AgentToolCall.objects.filter(turn__seq=2)] == ["router-0"]


@pytest.mark.django_db
def test_a_money_read_is_run_by_the_router_and_answered_in_one_round(seeded, on):
    model = m.FakeModel([m.say("Your coffee at the campus cafe is pending.")])
    _, state, _ = _turn(seeded, "what pending charges have I logged?", model)
    assert len(model.requests) == 1 and state.budget.rounds == 1
    answered = model.requests[0].contents[-1]["parts"][0]["functionResponse"]
    assert answered["name"] == "list_pending_transactions"
    assert fixture.Facts.PENDING in json.dumps(answered)


@pytest.mark.django_db
def test_a_recruiter_and_a_member_over_the_cap_run_no_wide_read(
    seeded, on, household_a, monkeypatch
):
    from household.models import HouseholdMember, User
    from llm import cap

    household_a.is_demo_visit = True
    household_a.save(update_fields=["is_demo_visit"])
    visitor = User.objects.create_user(email="visitor-wide@example.com", password=None)
    HouseholdMember.objects.create(
        user=visitor, household=household_a, role=HouseholdMember.RECRUITER
    )
    model = m.FakeModel([])
    _, state, _ = _turn(visitor, "what's due today", model)
    assert state.status == "refused" and model.requests == []
    assert not AgentToolCall.objects.filter(owner_user=visitor).exists()
    monkeypatch.setattr(cap, "over_cap", lambda user: True)
    _, state, _ = _turn(seeded, "what reminders do I have", m.FakeModel([]))
    assert state.words == cap.USED_UP
    assert not AgentToolCall.objects.filter(owner_user=seeded).exists()


@pytest.mark.django_db
def test_the_eval_suites_code_said_cases_replay_with_no_model_round(household_user, household_a):
    suite = runner.load_suite("wide_reads")
    assert suite["fixture"] == "wide_reads"
    code_said = {c["id"] for c in suite["cases"] if c["turns"][0]["expect"].get("rounds_max") == 0}
    assert len(code_said) == 6
    # No rounds at all: a turn that asked the model would fail as "not in the recording".
    cassette = {
        "recorded_at": NOW.isoformat(),
        "zone": fixture.ZONE,
        "runs": {case: [[]] * suite["runs"] for case in code_said},
    }
    result, _ = runner.run_suite(
        suite, household_user, household_a, cassette=cassette, only=code_said
    )
    failed = {c.id: [r["reasons"] for r in c.runs] for c in result.cases if c.passed < len(c.runs)}
    assert failed == {} and len(result.cases) == len(code_said)


# =============================================================================
# 7. Two clocks, privacy and the carry on a code-said turn (review r1)
# =============================================================================

MODEL_WORDS = "The model answered from the read."


def _clock_turn(user, text, now, offset=None, client_facts=None):
    request = member_request(user)
    conversation = open_conversation(request, None, "test")
    facts = dict(client_facts or {})
    if offset is not None:
        facts["utc_offset_minutes"] = offset
    model = m.FakeModel([m.say(MODEL_WORDS)])
    events, state = _drive(
        run_turn(request, text, model, conversation=conversation, now=now, client_facts=facts)
    )
    said = [e.data["text"] for e in events if e.type == "sentence"]
    return said, state, model, conversation


def _the_model_answered(said, state, model, conversation, tool):
    assert len(model.requests) == 1 and state.budget.rounds == 1
    assert said == [MODEL_WORDS] and state.final_text == MODEL_WORDS
    # The read still ran first: the model answers from it in one round.
    ran = AgentToolCall.objects.filter(turn__conversation=conversation)
    assert [(r.call_id, r.tool) for r in ran] == [("router-0", tool)]


# (UTC instant, household zone, device offset): the household's day and the device's differ.
DISAGREE = [
    # Wed 01:30 in Chicago, Tue 22:30 on the device (Pacific, -8)
    (dt.datetime(2026, 3, 11, 6, 30, tzinfo=dt.UTC), fixture.ZONE, -480),
    # Tue 23:30 in Chicago, Wed 05:30 on the device (+1)
    (dt.datetime(2026, 3, 11, 4, 30, tzinfo=dt.UTC), fixture.ZONE, 60),
    # no zone: the read is on UTC (Wed 02:00), the device on Tue 21:00 (-5), a US evening
    (dt.datetime(2026, 3, 11, 2, 0, tzinfo=dt.UTC), None, -300),
]
DISAGREE_IDS = ["device_behind", "device_ahead", "no_zone_us_evening"]


@pytest.mark.django_db
@pytest.mark.parametrize("now, zone, offset", DISAGREE, ids=DISAGREE_IDS)
@pytest.mark.parametrize(
    "text, tool", [("what's due today", "read_calendar"), ("what reminders do I have", "read_list")]
)
def test_when_the_two_clocks_disagree_the_model_answers(
    household_user, household_a, on, monkeypatch, now, zone, offset, text, tool
):
    monkeypatch.setattr("engine_mcp.tools._now", lambda: now)
    fixture.seed(household_a, household_user, TODAY)
    household_a.timezone = zone
    household_a.save(update_fields=["timezone"])
    said, state, model, conversation = _clock_turn(household_user, text, now, offset)
    _the_model_answered(said, state, model, conversation, tool)


@pytest.mark.django_db
@pytest.mark.parametrize(
    "now, zone, offset",
    [
        (NOW, fixture.ZONE, -300),  # noon on the device and in Chicago
        (dt.datetime(2026, 3, 11, 2, 0, tzinfo=dt.UTC), None, None),  # UTC on both
    ],
    ids=["same_day_with_an_offset", "no_zone_no_offset"],
)
def test_when_the_two_clocks_agree_code_still_speaks(
    household_user, household_a, on, monkeypatch, now, zone, offset
):
    monkeypatch.setattr("engine_mcp.tools._now", lambda: now)
    fixture.seed(household_a, household_user, TODAY)
    household_a.timezone = zone
    household_a.save(update_fields=["timezone"])
    said, state, model, _ = _clock_turn(household_user, "what's due today", now, offset)
    assert model.requests == [] and state.budget.rounds == 0
    assert said and MODEL_WORDS not in said


@pytest.mark.django_db
def test_review_probe_device_day_behind_the_households_says_no_false_overdue(
    household_user, household_a, on, monkeypatch
):
    """Review r1's repro: Mar 12 01:30 in Chicago, Mar 11 22:30 on the device, three rows
    overdue. Code said "Nothing open is due on Wednesday. Nothing is overdue." (b3650357a)."""
    now = dt.datetime(2026, 3, 12, 6, 30, tzinfo=dt.UTC)
    monkeypatch.setattr("engine_mcp.tools._now", lambda: now)
    fixture.seed(household_a, household_user, TODAY)
    said, state, model, conversation = _clock_turn(household_user, "what's due today", now, -480)
    assert twins.NOTHING_OVERDUE not in said
    _the_model_answered(said, state, model, conversation, "read_calendar")


def _daily(household, kind, starts_at, *, title="Take vitamins", all_day=False, **extra):
    """A repeating row (daily unless `extra` says otherwise), anchored at `starts_at`: the
    series' first date, which is never a due date unless the rule falls on it."""
    from legacy.models.dates import Event

    now = dt.datetime.now(dt.UTC)
    fields = {"repeat_kind": "DAILY", "repeat_every": 1, "repeat_end_kind": "NEVER", **extra}
    return Event.objects.create(
        id=fixture.rid(f"{title} {kind}"),
        household=household,
        title=title,
        kind=kind,
        starts_at=starts_at,
        all_day=all_day,
        source="legion",
        done=False,
        exact=False,
        exact_downgraded=False,
        provenance="DETERMINISTIC",
        created_at=now,
        updated_at=now,
        **fields,
    )


def _days_ago(days, hour=8, minute=0):
    return dt.datetime.combine(
        TODAY - dt.timedelta(days=days), dt.time(hour, minute), ZoneInfo(fixture.ZONE)
    )


def _read(user, start, end, tool=twins.READ_CALENDAR):
    args = {} if tool is twins.READ_LIST else {"from": start, "to": end}
    # What code reads (`call.data`): the text and `nothing_overdue`, which only code is given.
    result = run_engine_tool(member_request(user), tool, args)
    return result.structured if result.structured is not None else json.loads(result.text)


def _dues(out, title="Take vitamins"):
    """When `title` is due in a `read_calendar` result: one line per occurrence."""
    return [i["due"] for i in out["due"]["open_items"] if i["title"] == title]


def _only_series():
    from legacy.models.dates import Event

    Event.objects.filter(repeat_kind__isnull=True).delete()


@pytest.mark.django_db
@pytest.mark.parametrize(
    "kind, days, text, tool",
    [
        # Review r2's repro: "Take vitamins, Thursday, January 29 at 8 AM" for a row due today.
        ("reminder", 40, "what reminders do I have", "read_list"),
        ("reminder", 1, "what reminders do I have", "read_list"),
        ("reminder", 0, "what's due today", "read_calendar"),
        ("task", 1, "what's due today", "read_calendar"),
    ],
    ids=["reminder_40_days_ago", "reminder_yesterday", "reminder_today_due", "task_yesterday_due"],
)
def test_a_repeating_row_goes_to_the_model_with_its_rule_and_never_its_first_date(
    seeded, on, household_a, kind, days, text, tool
):
    _daily(household_a, kind, _days_ago(days))
    said, state, model, conversation = _clock_turn(seeded, text, NOW)
    _the_model_answered(said, state, model, conversation, tool)
    answered = json.dumps(model.requests[0].contents[-1]["parts"][0]["functionResponse"])
    # The model is handed today's occurrence and the rule, so it can say "every day at 8".
    assert "every day" in answered and "Mar 10, 2026 08:00" in answered
    if days > 1:
        assert f"{_days_ago(days):%b} {_days_ago(days).day}," not in answered


@pytest.mark.django_db
def test_a_series_started_before_the_window_is_due_on_its_occurrence(seeded, household_a):
    # Review r2's false absence: the row's date is 40 days back, yet it is due today.
    _daily(household_a, "reminder", _days_ago(40))
    out = _read(seeded, "today", "today")
    assert [i for i in out["due"]["open_items"] if i["title"] == "Take vitamins"] == [
        {
            "id": str(fixture.rid("Take vitamins reminder")),
            "title": "Take vitamins",
            "due": "today, Tue Mar 10, 2026 08:00",
            "source": "todo",
            "overdue": False,
            "repeats": "every day",
        }
    ]
    assert "Jan 29" not in json.dumps(out)
    assert "Take vitamins (due today, Tue Mar 10, 2026 08:00, todo)" in out["due"]["says"]


def _other_member(household):
    from household.models import HouseholdMember, User

    other = User.objects.create_user(email="other-series@example.com", password=None)
    HouseholdMember.objects.create(user=other, household=household, role=HouseholdMember.MEMBER)
    return other


# Each series below has no occurrence today, so code still says "what's due today" with no model
# round and never names it.
SERIES_THAT_CANNOT_FALL_TODAY = [
    # `visible()`: another member's private series is not this member's to hear about.
    ("reminder", 40, lambda h: {"owner_user": _other_member(h)}),
    # A series that starts after the window has no occurrence in it yet: its first date is not due.
    ("reminder", -5, lambda h: {}),
    ("reminder", -1, lambda h: {}),
    ("task", -1, lambda h: {}),
    # A repeating event happens and passes; it is never due.
    ("event", 40, lambda h: {}),
    # A series that ended yesterday (ON_DATE, inclusive) has no occurrence today.
    (
        "reminder",
        40,
        lambda h: {
            "repeat_end_kind": "ON_DATE",
            "repeat_end_date": TODAY - dt.timedelta(days=1),
        },
    ),
]


@pytest.mark.django_db
@pytest.mark.parametrize(
    "kind, days, extra",
    SERIES_THAT_CANNOT_FALL_TODAY,
    ids=[
        "private_to_another",
        "starts_in_five_days",
        "reminder_starts_tomorrow",
        "task_starts_tomorrow",
        "repeating_event",
        "ended_yesterday",
    ],
)
def test_a_series_that_cannot_fall_in_the_window_leaves_code_to_say_what_is_due(
    seeded, on, household_a, kind, days, extra
):
    _daily(household_a, kind, _days_ago(days), **extra(household_a))
    model = m.FakeModel([])
    events, state, _ = _turn(seeded, "what's due today", model)
    said = " ".join(e.data["text"] for e in events if e.type == "sentence")
    assert model.requests == [] and state.budget.rounds == 0, said
    assert "Three things are due today" in said and "vitamins" not in said


@pytest.mark.django_db
@pytest.mark.parametrize("kind", ["reminder", "task"])
def test_a_daily_series_starting_tomorrow_leaves_today_empty(seeded, on, household_a, kind):
    """The review's blocking case: a daily reminder that starts tomorrow is not due today, and
    code says so with no model round and no title."""
    _only_series()
    _daily(household_a, kind, _days_ago(-1))
    model = m.FakeModel([])
    events, state, _ = _turn(seeded, "what's due today", model)
    said = [e.data["text"] for e in events if e.type == "sentence"]
    assert model.requests == [] and state.budget.rounds == 0
    assert said == ["Nothing open is due today.", twins.NOTHING_OVERDUE]
    assert _dues(_read(seeded, "today", "today")) == []
    assert _dues(_read(seeded, "tomorrow", "tomorrow")) == ["tomorrow, Wed Mar 11, 2026 08:00"]


@pytest.mark.django_db
def test_a_week_window_lists_a_series_from_its_first_day_in_it(seeded, household_a):
    _daily(household_a, "reminder", _days_ago(-3))
    out = _read(seeded, "2026-03-10", "2026-03-16")
    assert _dues(out) == [
        "Fri Mar 13, 2026 08:00",
        "Sat Mar 14, 2026 08:00",
        "Sun Mar 15, 2026 08:00",
        "Mon Mar 16, 2026 08:00",
    ]


@pytest.mark.django_db
@pytest.mark.parametrize(
    "days, today, next_week",
    [(14, ["today, Tue Mar 10, 2026 08:00"], []), (7, [], ["Tue Mar 17, 2026 08:00"])],
    ids=["on_week", "off_week"],
)
def test_every_two_weeks_keeps_its_phase(seeded, household_a, days, today, next_week):
    _daily(
        household_a,
        "reminder",
        _days_ago(days),
        repeat_kind="WEEKLY",
        repeat_every=2,
        repeat_days_of_week="TUE",
    )
    assert _dues(_read(seeded, "today", "today")) == today
    assert _dues(_read(seeded, "2026-03-17", "2026-03-17")) == next_week
    assert _dues(_read(seeded, "2026-03-11", "2026-03-16")) == []


@pytest.mark.django_db
def test_a_first_date_the_rule_does_not_fall_on_is_never_due(seeded, household_a):
    # Weekly on Monday, created on a Tuesday: the Tuesday is not an occurrence.
    _daily(
        household_a,
        "reminder",
        _days_ago(0),
        repeat_kind="WEEKLY",
        repeat_days_of_week="MON",
    )
    assert _dues(_read(seeded, "2026-03-10", "2026-03-16")) == ["Mon Mar 16, 2026 08:00"]


@pytest.mark.django_db
@pytest.mark.parametrize(
    "end, want",
    [(TODAY - dt.timedelta(days=1), []), (TODAY, ["today, Tue Mar 10, 2026 08:00"])],
    ids=["ended_yesterday", "ends_today"],
)
def test_an_ended_series_has_no_occurrence_after_its_end(seeded, household_a, end, want):
    _daily(household_a, "reminder", _days_ago(40), repeat_end_kind="ON_DATE", repeat_end_date=end)
    assert _dues(_read(seeded, "today", "today")) == want
    assert _dues(_read(seeded, "tomorrow", "tomorrow")) == []


@pytest.mark.django_db
def test_a_series_that_ends_today_still_goes_to_the_model(seeded, on, household_a):
    # ON_DATE is inclusive: a series ending today still has today's occurrence.
    _daily(
        household_a,
        "reminder",
        _days_ago(40),
        repeat_end_kind="ON_DATE",
        repeat_end_date=TODAY,
    )
    said, state, model, conversation = _clock_turn(seeded, "what's due today", NOW)
    _the_model_answered(said, state, model, conversation, "read_calendar")


@pytest.mark.django_db
def test_a_skipped_day_is_not_due(seeded, household_a):
    from legacy.models.dates import EventSkip

    series = _daily(household_a, "reminder", _days_ago(40))
    now = dt.datetime.now(dt.UTC)
    EventSkip.objects.create(
        id=fixture.rid("skip today"),
        event=series,
        skip_date=TODAY,
        created_at=now,
        updated_at=now,
        household=household_a,
    )
    assert _dues(_read(seeded, "today", "today")) == []
    assert _dues(_read(seeded, "tomorrow", "tomorrow")) == ["tomorrow, Wed Mar 11, 2026 08:00"]


@pytest.mark.django_db
def test_an_all_day_series_is_due_on_its_own_date(seeded, household_a):
    # An all-day row is stored at UTC midnight of its date: in Chicago that instant is the
    # evening before, which must not move the occurrence a day.
    anchor = dt.datetime.combine(TODAY - dt.timedelta(days=40), dt.time(0), dt.UTC)
    _daily(household_a, "reminder", anchor, all_day=True)
    assert _dues(_read(seeded, "today", "today")) == ["today, Tue Mar 10, 2026"]


@pytest.mark.django_db
def test_a_repeating_task_is_never_overdue_by_a_past_occurrence(seeded, household_a):
    """Review non-blocking 2: a repeating calendar task's past date was said OVERDUE."""
    _daily(
        household_a,
        "task",
        _days_ago(8, 23, 59),
        title="Weekly lab notes",
        repeat_kind="WEEKLY",
        repeat_days_of_week="MON",
    )
    out = _read(seeded, "2026-03-09", "2026-03-10")
    lab = [i for i in out["due"]["open_items"] if i["title"] == "Weekly lab notes"]
    assert [(i["due"], i["overdue"]) for i in lab] == [("yesterday, Mon Mar 9, 2026 23:59", False)]
    # Today alone: its start (8 days back) and last Monday are before the window, so nothing.
    assert _dues(_read(seeded, "today", "today"), "Weekly lab notes") == []


@pytest.mark.django_db
def test_a_repeating_event_is_listed_on_each_day_it_happens(seeded, household_a):
    _daily(household_a, "event", _days_ago(40), title="Morning run")
    out = _read(seeded, "today", "today")
    runs = [e for e in out["events"] if e["title"] == "Morning run"]
    assert [(e["start"], e["repeats"]) for e in runs] == [("Mar 10, 2026 08:00", "every day")]
    assert "Morning run" not in json.dumps(out["due"])


@pytest.mark.django_db
def test_a_rule_that_cannot_be_read_is_said_and_sends_the_turn_to_the_model(
    seeded, on, household_a
):
    _daily(household_a, "reminder", _days_ago(40), repeat_kind="WEEKLY", repeat_days_of_week=None)
    assert (
        "Could not read the repeat rule of 'Take vitamins'"
        in (_read(seeded, "today", "today")["due"]["says"])
    )
    said, state, model, conversation = _clock_turn(seeded, "what's due today", NOW)
    _the_model_answered(said, state, model, conversation, "read_calendar")


@pytest.mark.django_db
def test_series_past_the_cap_are_counted_from_the_real_total(seeded, household_a, monkeypatch):
    _only_series()
    for title in ("Take vitamins", "Water the plants", "Stretch"):
        _daily(household_a, "reminder", _days_ago(40), title=title)
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    says = _read(seeded, "today", "today")["due"]["says"]
    assert "Could not read 1 more repeating series" in says
    assert twins.NOTHING_OVERDUE not in says


@pytest.mark.django_db
@pytest.mark.parametrize(
    "days, extra, want",
    [
        (40, {}, "today, Tue Mar 10, 2026 08:00"),
        (-1, {}, "tomorrow, Wed Mar 11, 2026 08:00"),
        (
            40,
            {"repeat_end_kind": "ON_DATE", "repeat_end_date": TODAY - dt.timedelta(days=1)},
            "ended, no more dates",
        ),
        (40, {"repeat_end_kind": "AFTER_COUNT", "repeat_end_count": 5}, "ended, no more dates"),
        # Two times, 2000 days apart: the second is past the four years looked ahead.
        (
            40,
            {"repeat_every": 2000, "repeat_end_kind": "AFTER_COUNT", "repeat_end_count": 2},
            "no date in the next four years",
        ),
    ],
    ids=["started_before", "starts_tomorrow", "ended", "count_spent", "next_past_four_years"],
)
def test_read_list_says_a_repeating_reminders_next_time(seeded, household_a, days, extra, want):
    _daily(household_a, "reminder", _days_ago(days), **extra)
    out = _read(seeded, None, None, twins.READ_LIST)
    row = next(i for i in out["items"] if i["text"] == "Take vitamins")
    assert row["due"] == want and row["repeats"].startswith("every")
    assert "overdue" not in row


@pytest.mark.django_db
def test_read_list_orders_reminders_by_their_next_date_not_their_first(seeded, household_a):
    # The series' first date is 40 days back, its next is Sunday; the one-off is tomorrow.
    _daily(household_a, "reminder", _days_ago(40), repeat_kind="WEEKLY", repeat_days_of_week="SUN")
    _one_off(household_a, "reminder", _days_ago(-1), "Call the landlord back")
    titles = [i["text"] for i in _read(seeded, None, None, twins.READ_LIST)["items"]]
    assert titles.index("Call the landlord back") < titles.index("Take vitamins")


def _one_off(household, kind, starts_at, title, **extra):
    return _daily(
        household,
        kind,
        starts_at,
        title=title,
        repeat_kind=None,
        repeat_every=None,
        repeat_end_kind=None,
        **extra,
    )


THREE_DAILY = ("Take vitamins", "Water the plants", "Stretch")


def _not_said_by_code(out, start, end):
    assert read_words.due_words(out, {"from": start, "to": end}, TODAY) is None


@pytest.mark.django_db
def test_three_daily_series_over_a_year_list_the_cap_and_name_the_rest(seeded, household_a):
    """Review r2's blocker: every occurrence of every series went to the model (891 items). Now
    the first 200 in day order, trimmed to whole days, and the rest named from the day they
    start."""
    _only_series()
    for title in THREE_DAILY:
        _daily(household_a, "reminder", _days_ago(40), title=title)
    out = _read(seeded, "2026-03-10", "2027-03-09")
    items = out["due"]["open_items"]
    # 66 whole days of three (198); the 67th day, May 15, is the first left out.
    assert len(items) == 198 <= twins.reg.READ_LIMIT_MAX
    assert items[-1]["due"] == "Thu May 14, 2026 08:00"
    # Each series stopped at 201 of its 365: 603 seen, 198 listed.
    assert (
        "At least 405 more items from Fri 2026-05-15 on not listed (a read lists at most 200): "
        "say so." in out["due"]["says"]
    )
    _not_said_by_code(out, "2026-03-10", "2027-03-09")


@pytest.mark.django_db
def test_a_cut_never_reads_as_an_empty_calendar(seeded, household_a):
    # Only reminders make the listed rows; the July event is past the cut, so `events` is empty.
    _only_series()
    for title in THREE_DAILY:
        _daily(household_a, "reminder", _days_ago(40), title=title)
    _one_off(household_a, "event", _days_ago(-120), "Dentist")
    out = _read(seeded, "2026-03-10", "2027-03-09")
    assert out["events"] == []
    assert out["message"].startswith("Not everything in this window is listed: at least 406 more")
    assert "No calendar rows" not in json.dumps(out)


@pytest.mark.django_db
def test_a_ten_year_window_is_read_fast_and_bounded(seeded, household_a, monkeypatch):
    _only_series()
    for title in THREE_DAILY:
        _daily(household_a, "reminder", _days_ago(40), title=title)
    _daily(household_a, "event", _days_ago(40), title="Morning run")
    yielded = []
    expand = twins._expand

    def counting(*args):
        for occurrence in expand(*args):
            yielded.append(occurrence)
            yield occurrence

    monkeypatch.setattr(twins, "_expand", counting)
    out = _read(seeded, "2026-03-10", "2036-03-09")
    cap = twins.reg.READ_LIMIT_MAX
    # Four series, each stopped at cap + 1, never ten years of days (14,600 before).
    assert len(yielded) == 4 * (cap + 1)
    assert len(out["due"]["open_items"]) + len(out["events"]) <= cap
    assert len(json.dumps(out)) < 60_000
    assert "more items from" in out["due"]["says"]


@pytest.mark.django_db
def test_a_window_of_exactly_the_cap_names_no_overflow(seeded, household_a, monkeypatch):
    _only_series()
    for title in THREE_DAILY:
        _daily(household_a, "reminder", _days_ago(40), title=title)
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 6)
    out = _read(seeded, "today", "tomorrow")
    assert len(out["due"]["open_items"]) == 6
    assert twins.NOT_LISTED not in out["due"]["says"]
    out = _read(seeded, "today", "2026-03-12")
    assert len(out["due"]["open_items"]) == 6
    assert "3 more items from Thu 2026-03-12 on not listed" in out["due"]["says"]


@pytest.mark.django_db
def test_one_offs_past_the_cap_are_counted_and_named(seeded, household_a, monkeypatch):
    """The base cut one-offs at twice the cap with no word said (review r2)."""
    _only_series()
    for day in range(3):
        for hour in (9, 15):
            _one_off(household_a, "task", _days_ago(-day, hour), f"Lab {day} at {hour}")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 4)
    out = _read(seeded, DAY, "2026-03-12")
    assert [i["title"] for i in out["due"]["open_items"]] == [
        "Lab 0 at 9",
        "Lab 0 at 15",
        "Lab 1 at 9",
        "Lab 1 at 15",
    ]
    assert "2 more items from Thu 2026-03-12 on not listed" in out["due"]["says"]
    # One day alone past the cap keeps its first; the cut sends the turn to the model, and with
    # room for both code says it.
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 1)
    out = _read(seeded, DAY, DAY)
    assert [i["title"] for i in out["due"]["open_items"]] == ["Lab 0 at 9"]
    assert "1 more item from today (Tue 2026-03-10) on not listed" in out["due"]["says"]
    _not_said_by_code(out, DAY, DAY)
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    out = _read(seeded, DAY, DAY)
    assert read_words.due_words(out, {"from": DAY, "to": DAY}, TODAY) is not None


@pytest.mark.django_db
def test_past_rows_never_crowd_out_the_windows_own(seeded, household_a, monkeypatch):
    _only_series()
    for day in range(2, 9):
        _one_off(household_a, "event", _days_ago(day), f"Run {day} days ago")
    _one_off(household_a, "task", _days_ago(0, 23, 59), "Reading quiz")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 3)
    out = _read(seeded, "today", "today")
    assert [i["title"] for i in out["due"]["open_items"]] == ["Reading quiz"]
    assert twins.NOT_LISTED not in out["due"]["says"]


@pytest.mark.django_db
def test_earlier_open_reminders_past_the_cap_are_named(seeded, household_a, monkeypatch):
    _only_series()
    for day in (50, 60, 70):
        _one_off(household_a, "reminder", _days_ago(day), f"Renew {day}")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    out = _read(seeded, "today", "today")
    assert [i["title"] for i in out["due"]["open_items"]] == ["Renew 60", "Renew 50"]
    assert "1 more earlier task or reminder not listed" in out["due"]["says"]


def _copies(row, n):
    """`n` copies of `row` in one statement, a day apart going back: "Old 1", "Old 2", ..."""
    from django.db import connection

    from legacy.models.dates import Event

    table = Event._meta.db_table
    rest = [
        f.column
        for f in Event._meta.concrete_fields
        if f.column not in ("id", "title", "starts_at")
    ]
    with connection.cursor() as c:
        c.execute(
            f"INSERT INTO {table} (id, title, starts_at, {', '.join(rest)}) "
            f"SELECT gen_random_uuid(), 'Old ' || g, t.starts_at - (g || ' days')::interval, "
            f"{', '.join('t.' + x for x in rest)} "
            f"FROM {table} t, generate_series(1, %s) g WHERE t.id = %s",
            [n, row.id],
        )


@pytest.mark.django_db
def test_old_open_reminders_are_read_to_the_bound_and_the_rest_counted(
    seeded, household_a, monkeypatch
):
    """Review r1 of wide-reads-cuts: every open reminder from before the look-back was read and
    built, 10000 rows for 10000 reminders, to list 200."""
    _no_rows()
    _copies(_one_off(household_a, "reminder", _days_ago(31), "Newest old"), 2999)
    built = []
    real = twins._input
    monkeypatch.setattr(twins, "_input", lambda *a, **k: built.append(1) or real(*a, **k))
    cap = twins.reg.READ_LIMIT_MAX
    out = _read(seeded, "today", "today")
    # At most `cap + 1` per kind of row (all-day, timed); none of these is all-day.
    assert len(built) == cap + 1
    items = out["due"]["open_items"]
    # Oldest first, as overdue rows are said: the newest `cap` of the 3000.
    assert [i["title"] for i in items] == [f"Old {n}" for n in range(cap - 1, 0, -1)] + [
        "Newest old"
    ]
    assert f"Up to {3000 - cap} more earlier tasks and reminders not listed" in out["due"]["says"]
    assert twins.NOTHING_OVERDUE not in out["due"]["says"]


@pytest.mark.django_db
@pytest.mark.parametrize("all_day", [False, True], ids=["timed", "all_day"])
def test_a_ticked_task_settles_its_reminder_from_before_the_look_back(seeded, household_a, all_day):
    """Review r1 base issue: a ticked task's reminder twin older than the look-back stayed
    overdue, because the task was never read."""
    _no_rows()
    at = (
        dt.datetime.combine(TODAY - dt.timedelta(days=40), dt.time.min, dt.UTC)
        if all_day
        else _days_ago(40, 23, 30)
    )
    _done(_one_off(household_a, "task", at, "Lab report", all_day=all_day))
    _one_off(household_a, "reminder", at, "Lab report", all_day=all_day)
    _one_off(household_a, "reminder", at, "Renew the passport", all_day=all_day)
    out = _read(seeded, "today", "today")
    assert [i["title"] for i in out["due"]["open_items"]] == ["Renew the passport"]


@pytest.mark.django_db
def test_ticked_twins_of_old_reminders_build_no_rows(seeded, household_a, monkeypatch):
    """The twins are read as (title, day) pairs for the reminders read, never as rows."""
    _no_rows()
    task = _one_off(household_a, "task", _days_ago(31), "Old 0")
    _done(task)
    _copies(task, 2999)
    _copies(_one_off(household_a, "reminder", _days_ago(31), "Old 0"), 2999)
    built, pairs = [], []
    real_input, real_twins = twins._input, twins._ticked_twins

    def twins_read(*a):
        found = real_twins(*a)
        pairs.append(len(found))
        return found

    monkeypatch.setattr(twins, "_input", lambda *a, **k: built.append(1) or real_input(*a, **k))
    monkeypatch.setattr(twins, "_ticked_twins", twins_read)
    cap = twins.reg.READ_LIMIT_MAX
    out = _read(seeded, "today", "today")
    assert built == [] and pairs == [cap + 1]
    assert out["due"]["open_items"] == []
    # The rows never read are counted, twins or not: an upper bound.
    assert f"Up to {3000 - cap - 1} more earlier" in out["due"]["says"]


@pytest.mark.django_db
def test_a_count_of_rows_never_read_is_said_as_up_to(seeded, household_a, monkeypatch):
    """Rows never read are counted in SQL, before `dedupe` makes one of two alike: the count can
    run high, never low. Three same-day pairs, two listed: one is left out, said "up to 3"."""
    _no_rows()
    for day in (40, 41, 42):
        _one_off(household_a, "reminder", _days_ago(day), f"Renew {day}")
        _one_off(household_a, "reminder", _days_ago(day, 9), f"Renew {day}!")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 10_000)
    assert len(_read(seeded, "today", "today")["due"]["open_items"]) == 3
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    out = _read(seeded, "today", "today")
    assert len(out["due"]["open_items"]) == 2
    assert "Up to 3 more earlier tasks and reminders not listed" in out["due"]["says"]


def _no_rows():
    from legacy.models.dates import Event

    Event.objects.all().delete()


def _done(row):
    from legacy.models.dates import Event

    Event.objects.filter(id=row.id).update(done=True)


FOUR_EVENTS = ((0, 9), (0, 15), (1, 9), (1, 15))


@pytest.mark.django_db
def test_a_cut_read_says_nothing_is_due_only_before_the_cut(seeded, household_a, monkeypatch):
    """Review r3 (3): events filled the listed rows and "Nothing open is due in this window" was
    said with a task due past the cut."""
    _no_rows()
    for day, hour in FOUR_EVENTS:
        _one_off(household_a, "event", _days_ago(-day, hour), f"Shift {day} at {hour}")
    _one_off(household_a, "task", _days_ago(-3, 23), "Essay")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 3)
    says = _read(seeded, "today", "2026-03-16")["due"]["says"]
    assert "Nothing open is due before tomorrow (Wed 2026-03-11)." in says
    assert "in this window" not in says
    assert "3 more items from tomorrow (Wed 2026-03-11) on not listed" in says
    # Nothing past the cut can be overdue, so the read still saw every overdue row.
    assert twins.NOTHING_OVERDUE in says


@pytest.mark.django_db
def test_a_cut_on_the_first_day_says_nothing_is_empty(seeded, household_a, monkeypatch):
    _no_rows()
    for day, hour in FOUR_EVENTS:
        _one_off(household_a, "event", _days_ago(-day, hour), f"Shift {day} at {hour}")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 1)
    out = _read(seeded, "today", "2026-03-16")
    says = out["due"]["says"]
    assert "Nothing" not in says
    assert "3 more items from today (Tue 2026-03-10) on not listed" in says
    assert out["message"].startswith("Not everything in this window is listed: 3 more items")


@pytest.mark.django_db
def test_an_unreadable_rule_says_no_stretch_is_empty(seeded, household_a):
    _no_rows()
    _daily(household_a, "reminder", _days_ago(40), repeat_kind="WEEKLY", repeat_days_of_week=None)
    out = _read(seeded, "today", "today")
    assert "Nothing" not in out["due"]["says"]
    assert "Could not read the repeat rule of 'Take vitamins'" in out["due"]["says"]
    assert out["message"] == (
        "Not everything in this window could be read: answer from `due.says`."
    )


@pytest.mark.django_db
def test_done_tasks_never_take_an_open_ones_place(seeded, household_a, monkeypatch):
    """Review r3 (4): the newest earlier rows were read first, done or not, and filled the cap."""
    _no_rows()
    for day in range(1, 6):
        _done(_one_off(household_a, "task", _days_ago(day), f"Lab {day}"))
    _one_off(household_a, "task", _days_ago(8), "Problem set")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    says = _read(seeded, "today", "today")["due"]["says"]
    assert says.startswith("1 OVERDUE (past due, not done): Problem set (due Mon Mar 2")
    assert twins.NOT_LISTED not in says


@pytest.mark.django_db
def test_a_ticked_task_still_settles_its_same_day_reminder(seeded, household_a):
    _no_rows()
    _done(_one_off(household_a, "task", _days_ago(2), "Lab report"))
    _one_off(household_a, "reminder", _days_ago(2), "Lab report")
    assert _read(seeded, "today", "today")["due"]["open_items"] == []


@pytest.mark.django_db
@pytest.mark.parametrize(
    "cap, listed, words",
    [
        (3, ["Quiz 1", "Quiz 2", "Quiz 3"], "2 more earlier tasks and reminders not listed"),
        (
            4,
            ["Renew 2", "Quiz 1", "Quiz 2", "Quiz 3"],
            "1 more earlier task or reminder not listed",
        ),
    ],
    ids=["window_fills_the_bound", "room_for_the_newest_earlier"],
)
def test_open_items_have_one_bound_and_every_overflow_is_named(
    seeded, household_a, monkeypatch, cap, listed, words
):
    """Review r3 (2): the window and the earlier rows each had their own cap, twice in all."""
    _no_rows()
    for n in (1, 2, 3):
        _one_off(household_a, "task", _days_ago(0, 20 + n), f"Quiz {n}")
    for day in (2, 4):
        _one_off(household_a, "reminder", _days_ago(day), f"Renew {day}")
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", cap)
    out = _read(seeded, "today", "today")
    assert [i["title"] for i in out["due"]["open_items"]] == listed
    assert words in out["due"]["says"]
    # Some overdue rows were left out, so the read cannot say none is overdue.
    assert twins.NOTHING_OVERDUE not in out["due"]["says"]
    assert read_words.due_words(out, {"from": DAY, "to": DAY}, TODAY) is None


@pytest.mark.django_db
def test_a_count_past_unread_series_is_at_least(seeded, household_a, monkeypatch):
    """Review r3 (5): series past the series cap add rows nobody counted."""
    _only_series()
    for title in THREE_DAILY:
        _daily(household_a, "reminder", _days_ago(40), title=title)
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    says = _read(seeded, "today", "tomorrow")["due"]["says"]
    assert "At least 2 more items from tomorrow (Wed 2026-03-11) on not listed" in says
    assert "Could not read 1 more repeating series" in says


@pytest.mark.django_db
def test_read_list_names_the_reminders_past_the_cap(seeded, household_a, monkeypatch):
    """Review r3 (7): read_list stopped at the cap and said nothing."""
    _no_rows()
    for day in (1, 2, 3):
        _one_off(household_a, "reminder", _days_ago(-day), f"Call {day}")
    _done(_one_off(household_a, "reminder", _days_ago(5), "Paid rent"))
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 2)
    out = _read(seeded, None, None, twins.READ_LIST)
    assert [i["text"] for i in out["items"]] == ["Call 1", "Call 2"]
    assert out["message"] == (
        "2 more reminders not listed, 1 of them open (a read lists at most 2). Say so."
    )
    assert read_words.list_words(out, {}, TODAY) is None
    monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 4)
    assert "message" not in _read(seeded, None, None, twins.READ_LIST)


def _due_day(due: str) -> dt.date:
    m = re.search(r"([A-Z][a-z]{2}) (\d{1,2}), (\d{4})", due)
    return dt.datetime.strptime(f"{m[1]} {m[2]} {m[3]}", "%b %d %Y").date()


@pytest.mark.django_db
def test_probe_a_capped_read_says_nothing_only_of_what_it_listed(seeded, household_a, monkeypatch):
    """Review r3 (3), as a probe: random households, each read with a small cap and with no cap.
    Every "nothing" the capped read says holds for the uncapped one over the stretch it names,
    and every open item in a stretch it lists whole is listed."""
    rng = random.Random(1204)
    for trial in range(80):
        _no_rows()
        for n in range(rng.randint(1, 12)):
            kind = rng.choice(("task", "event", "reminder"))
            at = _days_ago(rng.randint(-8, 3), rng.choice((7, 9, 15, 23)))
            row = _one_off(household_a, kind, at, f"{kind} {n}")
            if rng.random() < 0.2:
                _done(row)
        if rng.random() < 0.3:
            kind = rng.choice(("task", "event", "reminder"))
            _daily(household_a, kind, _days_ago(rng.randint(-2, 5)), title="Daily")
        start = TODAY + dt.timedelta(days=rng.randint(-1, 2))
        end = start + dt.timedelta(days=rng.randint(0, 6))
        args = (seeded, start.isoformat(), end.isoformat())
        monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", 10_000)
        whole = _read(*args)["due"]["open_items"]
        cap = rng.randint(1, 6)
        monkeypatch.setattr("engine_mcp.tools.READ_LIMIT_MAX", cap)
        part = _read(*args)["due"]
        says, seen = part["says"], (trial, cap, part["says"])
        assert len(part["open_items"]) <= cap, seen
        nothing = re.search(
            r"Nothing (?:else )?open is due (in this window|before \D*([\d-]{10}))", says
        )
        if nothing:
            until = (
                end + dt.timedelta(days=1)
                if nothing[2] is None
                else dt.date.fromisoformat(nothing[2])
            )
            assert not [
                i for i in whole if not i["overdue"] and start <= _due_day(i["due"]) < until
            ], seen
        if twins.NOTHING_OVERDUE in says:
            assert not any(i["overdue"] for i in whole), seen
        cut = re.search(r"more items? from \D*([\d-]{10})\)? on ", says)
        until = dt.date.fromisoformat(cut[1]) if cut else end + dt.timedelta(days=1)
        whole_before = "earlier task" not in says and "Could not read" not in says
        want = {
            (i["id"], i["due"])
            for i in whole
            if start <= _due_day(i["due"]) < until or (_due_day(i["due"]) < start and whole_before)
        }
        assert want <= {(i["id"], i["due"]) for i in part["open_items"]}, seen


@pytest.mark.django_db
def test_a_rule_the_expander_refuses_is_said_unreadable(seeded, household_a, monkeypatch):
    from api.recurrence import Rule

    # The database's checks refuse such a row; a rule read back malformed is still named.
    _daily(household_a, "reminder", _days_ago(40))
    for where in ("api.recurrence", "agents.legion.twins"):
        monkeypatch.setattr(f"{where}.rule_from_series", lambda _: Rule("DAILY", every=0))
    says = _read(seeded, "today", "today")["due"]["says"]
    assert "Could not read the repeat rule of 'Take vitamins'" in says
    items = _read(seeded, None, None, twins.READ_LIST)["items"]
    assert next(i for i in items if i["text"] == "Take vitamins")["due"] == (
        "could not read its repeat rule"
    )


@pytest.mark.django_db
def test_another_members_private_row_never_reaches_code_said_words(seeded, on, household_a):
    from household.models import HouseholdMember, User
    from legacy.models.dates import Event

    other = User.objects.create_user(email="other-wide@example.com", password=None)
    HouseholdMember.objects.create(user=other, household=household_a, role=HouseholdMember.MEMBER)
    Event.objects.filter(title=fixture.Facts.TASK_TODAY_A).update(owner_user=other)
    events, state, _ = _turn(seeded, "what's due today", m.FakeModel([]))
    said = " ".join(e.data["text"] for e in events if e.type == "sentence")
    assert state.budget.rounds == 0
    assert fixture.Facts.TASK_TODAY_B in said and fixture.Facts.TASK_OVERDUE in said
    assert fixture.Facts.TASK_TODAY_A not in said and "Two things are due today" in said


@pytest.mark.django_db
def test_a_carry_is_recorded_and_spent_on_code_said_turns(seeded, on):
    from agents.legion import carry
    from agents.legion.client_facts import CARRY

    request = member_request(seeded)

    def code_said(text, conversation, facts=None):
        events, state = _drive(
            run_turn(
                request,
                text,
                m.FakeModel([]),
                conversation=conversation,
                now=NOW,
                client_facts=facts or {},
            )
        )
        assert state.budget.rounds == 0 and state.status == "done"
        done = [e for e in events if e.type == "done"][-1]
        row = AgentTurn.objects.get(conversation=conversation, seq=state.seq)
        return done.data["tainted"], row

    # The phone's carry: this turn is tainted and recorded so; a carry never carries again.
    conversation = open_conversation(request, None, "test")
    tainted, row = code_said("what's due today", conversation, {"carry_tainted": True})
    assert tainted and row.tainted and CARRY in row.taint_sources
    tainted, row = code_said("what reminders do I have", conversation)
    assert not tainted and not row.tainted and not row.taint_sources

    # The engine's carry: a turn before that read outside text taints this one, and only this one.
    conversation = open_conversation(request, None, "test")
    code_said("what's due today", conversation)
    AgentTurn.objects.filter(conversation=conversation, seq=1).update(
        tainted=True, taint_sources=["web_search"]
    )
    tainted, row = code_said("what reminders do I have", conversation)
    assert tainted and row.tainted and carry.PREVIOUS_TURN in row.taint_sources
    tainted, row = code_said("what's due today", conversation)
    assert not tainted and not row.tainted
