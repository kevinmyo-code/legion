"""Sprint 3b T5 PR1: the four prompt kinds (`greeting`, `check_in`, `proactive`, `opener`) on the
engine (`agents/legion/kinds.py`, `prompt_kinds.py`, `prompt_turn.py`).

The first block is the load-bearing one and was written first: a prompt turn is not a turn of his,
so it must never spend the ADR 0090 carry, never expire a confirm, and never reset a follow-up's
spec. Every model answer is scripted (`FakeModel`); nothing reaches Google. Names and facts are
invented."""

from __future__ import annotations

import json

import pytest

from agents.evals import fixture
from agents.evals.runner import member_request
from agents.legion import carry, client_facts, kinds, prompt_kinds, prompt_turn
from agents.legion.turn import open_conversation, previous_route, run_turn
from agents.models import AgentConversation, AgentTurn
from agents.runtime import model as m
from assistant import read_through, shared_clauses
from engine_mcp.tools import ok
from tests.test_agents_legion import NOW, TODAY, _drive, _turn

pytestmark = pytest.mark.django_db

ADD = {"checklist_id": str(fixture.rid("Todo")), "text": "made-up stamps"}
CHECK_IN = {
    "moment": "event_ended",
    "topic": "event:made-up-dentist",
    "says": "How did the dentist cleaning go?",
    "facts": "Ended events (facts): the dentist cleaning at 10:00 ended at 10:45 today.",
}
RAISE = {
    "rule_id": "reminder_due",
    "category": "timing",
    "reason": "the reminder 'call the plumber' came due at 14:00",
    "facts": "The reminder 'call the plumber' came due at 14:00 today. Nothing else is due.",
}
QUESTION = "Did the dentist cleaning go well?"


@pytest.fixture
def seeded(household_user, household_a, monkeypatch):
    from agents.legion import gateway

    monkeypatch.setattr("engine_mcp.tools._now", lambda: NOW)
    fixture.seed(household_a, household_user, TODAY)
    real = gateway.run_engine_tool

    def fake(request, tool, args):
        if tool.name == "web_search":
            return ok("An invented page says the invented museum opens at nine.")
        if tool.name == "brief_latest":
            return ok("The latest brief (today's): one quiz due Friday. UNVERIFIED: none.")
        if tool.name == "check_conditions":
            return ok("alerts: none from the weather service at 10:00. rivers: could not be read.")
        return real(request, tool, args)

    monkeypatch.setattr(gateway, "run_engine_tool", fake)
    return household_user


def _prompt(user, conversation, kind, payload, model, facts=None, transcript=""):
    request = member_request(user)
    events, state = _drive(
        run_turn(
            request,
            transcript,
            model,
            conversation=conversation,
            now=NOW,
            kind=kind,
            prompt=payload,
            client_facts=facts,
        )
    )
    return events, state


def _search(user, conversation=None):
    model = m.FakeModel([m.call("web_search", {"query": "invented museum"}), m.say("Nine.")])
    return _turn(user, "when does the invented museum open", model, conversation)


def _add(user, conversation, words="add that to my list"):
    model = m.FakeModel([m.call("add_checklist_item", ADD), m.say("Okay.")])
    events, state, _c = _turn(user, words, model, conversation)
    return next(e.data for e in events if e.type == "tool"), state


def _done(events) -> dict:
    return next(e.data for e in events if e.type == "done")


def _said(events) -> list[str]:
    return [e.data["text"] for e in events if e.type == "sentence"]


# =============================================================================
# The load-bearing block: a prompt turn is not his turn
# =============================================================================


def test_a_check_in_between_a_search_and_his_next_turn_does_not_spend_the_carry(seeded):
    _e, _s, conversation = _search(seeded)
    events, _state = _prompt(
        seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)])
    )
    assert _done(events)["status"] == "done"
    tool, state = _add(seeded, conversation)
    assert tool["ok"] is False and tool["guard"] == "tainted"
    assert state.taint == [carry.PREVIOUS_TURN]
    # ... and it IS one turn: the turn after that one writes.
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is True


def test_five_prompt_turns_do_not_push_the_carry_out_of_the_look_back(seeded):
    _e, _s, conversation = _search(seeded)
    for _ in range(5):
        events, _state = _prompt(
            seeded, conversation, "proactive", RAISE, m.FakeModel([m.say("Plumber.")])
        )
        assert _done(events)["status"] == "done"
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is False and tool["guard"] == "tainted"


def test_a_prompt_turn_after_a_clean_turn_carries_nothing(seeded):
    _e, _s, conversation = _turn(seeded, "hello", m.FakeModel([m.say("Hello.")]))
    _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)]))
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is True


def test_the_brief_opener_reads_third_party_text_so_his_next_write_waits(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    events, state = _prompt(
        seeded, conversation, "opener", {"name": "brief"}, m.FakeModel([m.say("A quiz on Friday.")])
    )
    assert _done(events)["status"] == "done"
    # The three reads were run by code through the gateway, in order, as tool events.
    tools = [e.data["name"] for e in events if e.type == "tool"]
    assert tools == list(prompt_kinds.BRIEF_READS)
    assert "brief_latest" in state.taint  # marked before the read ran (ADR 0090)
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.tainted and row.route_reason == "opener"
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is False and tool["guard"] == "tainted"


def test_a_prompt_row_is_marked_when_it_is_made_not_when_it_finishes(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    gen = run_turn(
        member_request(seeded),
        "",
        m.FakeModel([m.say(QUESTION)]),
        conversation=conversation,
        now=NOW,
        kind="check_in",
        prompt=CHECK_IN,
    )
    assert next(gen).type == "turn"
    gen.close()  # the turn dies here: it never reaches `store.finish`
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.route_reason == "check_in" and row.transcript == ""
    assert kinds.is_prompt_row(row.route_reason)


def test_a_confirm_survives_prompt_turns_between_the_ask_and_his_yes(seeded):
    from legacy.models.dates import Event

    target = str(fixture.rid("Dentist cleaning"))
    ask = m.FakeModel(
        [m.call("delete_event", {"id": target}), m.say("Delete the dentist cleaning?")]
    )
    _e, state, conversation = _turn(seeded, "delete the dentist", ask)
    waiting = AgentConversation.objects.get(pk=conversation.pk).pending_confirm
    assert waiting and state.pending_confirm["tool"] == "delete_event"
    # Three raises later (the old window was two turns), the write is still waiting, untouched.
    for _ in range(3):
        events, _s = _prompt(
            seeded, conversation, "proactive", RAISE, m.FakeModel([m.say("Plumber.")])
        )
        assert _done(events)["status"] == "done"
        assert AgentConversation.objects.get(pk=conversation.pk).pending_confirm == waiting
    yes = m.FakeModel([m.call("delete_event", {"id": target}), m.say("Deleted.")])
    _e, state2, _c = _turn(seeded, "yes", yes, conversation)
    assert Event.objects.get(pk=target).deleted_at is not None and state2.writes_ran


def test_a_confirm_still_expires_on_his_turns(seeded):
    ask = m.FakeModel(
        [m.call("delete_event", {"id": str(fixture.rid("Dentist cleaning"))}), m.say("?")]
    )
    _e, _s, conversation = _turn(seeded, "delete the dentist", ask)
    pending = AgentConversation.objects.get(pk=conversation.pk).pending_confirm
    asked_at = pending["until_seq"] - 2
    assert prompt_turn.pending_window(conversation, pending, asked_at + 2) == pending
    assert prompt_turn.pending_window(conversation, pending, asked_at + 3) is None


def test_pending_window_widens_by_prompt_rows_after_the_ask_only(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    owner = {"household_id": conversation.household_id, "owner_user_id": conversation.owner_user_id}
    reasons = {1: "", 2: "check_in", 3: "proactive", 4: "opener", 5: ""}
    for seq, reason in reasons.items():
        AgentTurn.objects.create(conversation=conversation, seq=seq, route_reason=reason, **owner)
    pending = {"tool": "delete_event", "args_sha256": "x", "until_seq": 3}  # asked at seq 1
    # Prompt rows 2, 3 and 4 sit after the ask: the window of his turns stretches to seq 6.
    assert prompt_turn.pending_window(conversation, pending, 6) == pending
    assert prompt_turn.pending_window(conversation, pending, 7) is None
    # A prompt row BEFORE the ask widens nothing.
    later = {"tool": "delete_event", "args_sha256": "x", "until_seq": 7}  # asked at seq 5
    assert prompt_turn.pending_window(conversation, later, 8) is None


def test_a_check_in_does_not_reset_the_spec_a_follow_up_keeps(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    owner = {"household_id": conversation.household_id, "owner_user_id": conversation.owner_user_id}
    AgentTurn.objects.create(
        conversation=conversation, seq=1, route_agents=["money"], route_reason="lexicon", **owner
    )
    AgentTurn.objects.create(
        conversation=conversation,
        seq=2,
        route_agents=["generalist"],
        route_reason="check_in",
        **owner,
    )
    assert previous_route(conversation, 3) == "money"


def test_the_prompt_turn_leaves_the_conversations_confirm_alone_even_when_the_graph_would_drop_it(
    seeded,
):
    ask = m.FakeModel(
        [m.call("delete_event", {"id": str(fixture.rid("Dentist cleaning"))}), m.say("?")]
    )
    _e, _s, conversation = _turn(seeded, "delete the dentist", ask)
    waiting = AgentConversation.objects.get(pk=conversation.pk).pending_confirm
    events, state = _prompt(
        seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)])
    )
    assert state.pending_confirm == waiting  # held aside for the graph, put back for the store
    assert _done(events)["status"] == "done"
    assert AgentConversation.objects.get(pk=conversation.pk).pending_confirm == waiting


# =============================================================================
# A prompt turn carries no words of his
# =============================================================================


def test_a_prompt_turn_reads_none_of_his_words_and_stores_none(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    model = m.FakeModel([m.say(QUESTION)])
    # Words that WOULD trip the gentle-distress check on a user turn ride in by mistake: ignored.
    events, state = _prompt(
        seeded, conversation, "check_in", CHECK_IN, model, transcript="i feel hopeless, what is due"
    )
    assert _said(events) == [QUESTION]
    sent = json.dumps(model.requests[0].contents)
    assert "hopeless" not in sent and CHECK_IN["says"] in sent
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.transcript == "" and state.transcript == "" and row.route_reason == "check_in"
    assert row.route_agents == ["generalist"]


def test_a_prompt_turn_is_one_model_round_with_tools_off(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    model = m.FakeModel([m.say(QUESTION), m.say("never asked")])
    _prompt(seeded, conversation, "check_in", CHECK_IN, model)
    assert len(model.requests) == 1 and model.requests[0].allow_tools is False


def test_the_locked_compulsion_clause_and_the_facts_are_in_every_proactive_prompt(seeded):
    for kind, payload in (
        ("check_in", CHECK_IN),
        ("proactive", RAISE),
        ("opener", {"name": "startup", "facts": "The calendar was read and is clear until noon."}),
    ):
        conversation = open_conversation(member_request(seeded), None, "test")
        model = m.FakeModel([m.say("Quiet morning.")])
        _prompt(seeded, conversation, kind, payload, model)
        sent = json.dumps(model.requests[0].contents)
        assert json.dumps(shared_clauses.PROACTIVE_CLAUSE)[1:-1] in sent, kind
        assert json.dumps(payload["facts"])[1:-1] in sent, kind
        assert "COULD NOT BE READ" in sent


def test_history_keeps_the_assistants_line_and_a_marker_never_the_facts(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)]))
    row = AgentTurn.objects.get(conversation=conversation)
    stored = json.dumps(row.history)
    assert QUESTION in stored and prompt_turn.MARKER in stored
    assert "<<<FACTS" not in stored and CHECK_IN["facts"] not in stored
    follow = m.FakeModel([m.say("Glad it went fine.")])
    _turn(seeded, "it went fine", follow, conversation)
    assert QUESTION in json.dumps(follow.requests[0].contents)


def test_a_test_mode_prompt_row_keeps_no_words(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    events, _state = _prompt(
        seeded,
        conversation,
        "check_in",
        CHECK_IN,
        m.FakeModel([m.say(QUESTION)]),
        facts={"test_mode": True},
    )
    assert _said(events) == [QUESTION]
    row = AgentTurn.objects.get(conversation=conversation)
    assert (row.transcript, row.final_text, row.history) == ("", "", [])
    assert row.route_reason == "check_in" and row.status == "done"


def test_a_test_mode_user_turn_keeps_its_words_until_the_conversation_is_scrubbed(seeded):
    """The voice test's words stay while it runs (a follow-up needs them) and go with its scrub
    (`test_scrub.py`, T5 PR3 fix round 1). This used to blank them at the turn's end."""
    from agents.legion import test_scrub

    conversation = open_conversation(member_request(seeded), None, "test")
    request = member_request(seeded)
    _drive(
        run_turn(
            request,
            "what is on today",
            m.FakeModel([m.say("Nothing much.")]),
            conversation=conversation,
            now=NOW,
            client_facts={"test_mode": True},
        )
    )
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.transcript == "what is on today" and row.final_text and row.history
    assert test_scrub.scrub(conversation.pk)
    row.refresh_from_db()
    assert (row.transcript, row.final_text, row.history) == ("", "", [])
    assert not row.tool_calls.exclude(args_redacted={}, result_trimmed="").exists()


def test_a_read_through_raise_taints_the_next_turn_and_stores_no_words(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    payload = {**RAISE, "read_through": True}
    events, state = _prompt(
        seeded, conversation, "proactive", payload, m.FakeModel([m.say("Plumber.")])
    )
    assert _said(events) == ["Plumber."]  # said aloud: it is the stored copy that is stubbed
    assert prompt_turn.RAISE_READ_THROUGH in state.taint
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.final_text != "Plumber." and row.tainted
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is False and tool["guard"] == "tainted"


# =============================================================================
# The reply is vetted whole before any of it is said
# =============================================================================


@pytest.mark.parametrize(
    "line, reason",
    [
        ("It has been a while since we spoke.", "compulsion_absence"),
        ("Welcome back.", "compulsion_absence"),
        ("That is a seven day streak.", "compulsion_streak"),
        ("Thanks for opening the app.", "compulsion_engagement"),
        ("As I asked before, did it go well?", "compulsion_repeat"),
        ("I have added that to your list.", "unbacked_outcome"),
    ],
)
def test_a_reply_that_breaks_the_compulsion_test_is_dropped_whole(seeded, line, reason):
    conversation = open_conversation(member_request(seeded), None, "test")
    events, state = _prompt(
        seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(line + " " + QUESTION)])
    )
    done = _done(events)
    assert (done["status"], done["reason"], done["kind"], done["final_text"]) == (
        "dropped",
        reason,
        "check_in",
        "",
    )
    assert _said(events) == []  # nothing was said, not even the clean second sentence
    row = AgentTurn.objects.get(conversation=conversation)
    assert (row.status, row.final_text, row.history) == ("refused", "", [])
    assert state.messages == []  # nothing of the dropped turn is history


def test_a_model_that_failed_is_dropped_not_spoken_as_an_apology(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    events, _state = _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([]))
    done = _done(events)
    assert done["status"] == "dropped" and done["reason"] == "failed"
    assert _said(events) == []


def test_a_greeting_that_states_a_figure_is_dropped_and_a_clean_one_is_said(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    bad, _s = _prompt(
        seeded, conversation, "greeting", {}, m.FakeModel([m.say("You have 3 things due.")])
    )
    assert _done(bad)["reason"] == "greeting_not_honest" and _said(bad) == []
    model = m.FakeModel([m.say("Morning, the quiz is the one to watch.")])
    good, _s = _prompt(seeded, conversation, "greeting", {}, model)
    assert _done(good)["status"] == "done" and _done(good)["kind"] == "greeting"
    assert _said(good) == ["Morning, the quiz is the one to watch."]


def test_a_greeting_prompt_carries_the_avoid_list_and_no_elapsed_time(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    model = m.FakeModel([m.say("Well, hello.")])
    payload = {
        "hellos": ["Hey there, quiet day."],
        "today": ["due", "calendar", "body", "money"],
        "last": "due",
    }
    _prompt(seeded, conversation, "greeting", payload, model)
    sent = json.dumps(model.requests[0].contents)
    assert "greeting" in sent.lower()
    if "nothing in particular" in sent:  # the hello (no lead): the avoid list is handed over
        assert "Hey there, quiet day." in sent
    # No elapsed time is handed over: the payload cannot carry one (`test_a_greeting_takes_no_...`).
    assert "last_talked" not in sent


def test_a_greeting_done_names_the_lead_and_only_a_greeting_does(seeded):
    """T5 PR3: the client keeps its own lead history, so a passing greeting says what it led
    with (`hello` when nothing); a dropped one and every other kind carry no `lead`."""
    conversation = open_conversation(member_request(seeded), None, "test")
    good, _s = _prompt(
        seeded,
        conversation,
        "greeting",
        {},
        m.FakeModel([m.say("Morning, the quiz is the one to watch.")]),
    )
    lead = _done(good).get("lead")
    assert lead in prompt_kinds.LEAD_KINDS
    bad, _s = _prompt(
        seeded, conversation, "greeting", {}, m.FakeModel([m.say("You have 3 things due.")])
    )
    assert _done(bad)["status"] == "dropped" and "lead" not in _done(bad)
    plain, _s = _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)]))
    assert "lead" not in _done(plain)


def test_the_lead_set_is_the_web_doors_kinds_and_a_stray_lead_is_never_sent(seeded, monkeypatch):
    assert {"hello", "calendar", "due", "place", "body", "money"} <= prompt_kinds.LEAD_KINDS
    assert "today_events" not in prompt_kinds.LEAD_KINDS  # mapped to `calendar` first
    real = prompt_kinds.hello_or_lead
    monkeypatch.setattr(
        prompt_kinds, "hello_or_lead", lambda *a, **k: ("not_a_kind!", real(*a, **k)[1])
    )
    conversation = open_conversation(member_request(seeded), None, "test")
    events, _s = _prompt(
        seeded,
        conversation,
        "greeting",
        {},
        m.FakeModel([m.say("Morning, the quiz is the one to watch.")]),
    )
    assert _done(events)["status"] == "done" and "lead" not in _done(events)


def test_a_check_in_done_says_whether_it_asked(seeded):
    conversation = open_conversation(member_request(seeded), None, "test")
    asked, _s = _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)]))
    assert _done(asked)["question"] is True
    plain, _s = _prompt(
        seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say("Dentist done.")])
    )
    assert _done(plain)["question"] is False


# =============================================================================
# Shapes, facts and fences (pure)
# =============================================================================


def test_blank_facts_are_refused_for_every_kind_that_needs_them():
    for kind, payload in (
        ("check_in", {**CHECK_IN, "facts": "  "}),
        ("proactive", {**RAISE, "facts": ""}),
        ("proactive", {k: v for k, v in RAISE.items() if k != "facts"}),
        ("opener", {"name": "startup", "facts": ""}),
    ):
        data, words, code = prompt_kinds.validate(kind, payload)
        assert data is None and code == "no_facts" and "Nothing was said" in words, (kind, payload)
    assert prompt_kinds.validate("opener", {"name": "brief"})[0] == {
        "name": "brief",
        "read_through": False,
    }
    assert prompt_kinds.validate("greeting", {})[0] == {}


def test_a_greeting_takes_no_timestamp_or_elapsed_time():
    data, words, code = prompt_kinds.validate("greeting", {"hellos": ["Hi."], "last_talked_ms": 5})
    assert data is None and code == "bad_request" and "last_talked_ms" in words


def test_a_zone_database_id_is_refused_wherever_text_reaches_the_model():
    for kind, payload in (
        ("check_in", {**CHECK_IN, "facts": "He is in America/Chicago today."}),
        ("proactive", {**RAISE, "reason": "it is 9 in Europe/London"}),
    ):
        data, _words, code = prompt_kinds.validate(kind, payload)
        assert data is None and code == "bad_request"
    facts, problem = client_facts.parse({"place": {"state": "facts", "says": "at Asia/Tokyo"}})
    assert problem and "time-zone" in problem


def test_the_place_has_three_states_that_are_never_merged():
    notes = {}
    for place in (
        {"state": "facts", "says": "he is away from home, at a made-up cafe"},
        {"state": "empty"},
        {"state": "unreadable", "reason": "no location permission"},
    ):
        facts, problem = client_facts.parse({"place": place})
        assert problem is None
        notes[place["state"]] = " ".join(client_facts.context_notes(facts))
    assert "made-up cafe" in notes["facts"]
    assert "no place worth saying" in notes["empty"] and "not the same as unknown" in notes["empty"]
    assert (
        "could not be read" in notes["unreadable"]
        and "no location permission" in notes["unreadable"]
    )
    assert "never guess" in notes["unreadable"]
    assert len({notes["facts"], notes["empty"], notes["unreadable"]}) == 3
    # A state carries only what it should.
    assert client_facts.parse({"place": {"state": "facts"}})[1]
    assert client_facts.parse({"place": {"state": "empty", "says": "home"}})[1]
    assert client_facts.parse({"place": {"state": "maybe"}})[1]


QUIET = json.loads(prompt_kinds.QUIET_HOURS_FILE.read_text(encoding="utf-8"))


@pytest.mark.parametrize("case", QUIET["cases"], ids=lambda c: c["name"])
def test_quiet_hours_follow_the_shared_vectors(case):
    payload = {"category": case["category"], "exempt_from_quiet_hours": case["exempt_flag"]}
    assert prompt_kinds.is_quiet(case["kind"], payload, case["hour"]) is case["quiet"]


def test_the_quiet_hours_file_matches_the_phones_constants():
    windows = QUIET["windows"]
    assert (windows["proactive"]["start_hour"], windows["proactive"]["end_hour"]) == (22, 7)
    assert (windows["check_in"]["start_hour"], windows["check_in"]["end_hour"]) == (22, 8)
    assert set(windows["proactive"]["exempt_categories"]) == {"safety", "wellbeing"}
    assert not set(QUIET["unfenced_kinds"]) & set(windows)
    assert set(windows) | set(QUIET["unfenced_kinds"]) == set(kinds.ALL_KINDS)


def test_the_compulsion_check_leaves_ordinary_lines_alone():
    for line in (
        "How did the dentist cleaning go?",
        "The plumber reminder came due at 2 PM.",
        "A quiz is due Friday and nothing else is on.",
        "The rivers could not be read, so I can not say they are clear.",
    ):
        assert prompt_kinds.compulsion_hit(line) is None, line


def test_a_write_refusal_after_a_prompt_turn_uses_the_carried_words(seeded):
    _e, _s, conversation = _search(seeded)
    _prompt(seeded, conversation, "check_in", CHECK_IN, m.FakeModel([m.say(QUESTION)]))
    tool, state = _add(seeded, conversation)
    assert tool["ok"] is False
    message = next(
        p["functionResponse"]["response"]["message"]
        for c in reversed(state.messages)
        for p in c.get("parts") or []
        if p.get("functionResponse", {}).get("name") == "add_checklist_item"
    )
    assert message == read_through.CARRY_WRITE_REFUSAL.format(
        verb="changed", name="add_checklist_item"
    )
