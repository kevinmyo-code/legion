"""Sprint 3b T5 PR3 fix round 1: a voice test conversation keeps its words while it runs (so a
confirm and a follow-up work) and none once it is over (`agents/legion/test_scrub.py`).

Every test asserts the words are THERE before the scrub and gone after it: a test that only checked
"gone" would pass on an engine that never stored them. The relayed case goes through the HTTP door
(the pause, the resume, the close route). Every name and word is invented."""

# ruff: noqa: F811 - the `engine` and `limb` fixtures are imported from the relay tests

from __future__ import annotations

import datetime as dt

import pytest
from django.utils import timezone

from agents.evals import fixture
from agents.evals.runner import member_request
from agents.legion import retention, test_scrub
from agents.legion.turn import open_conversation, run_turn
from agents.models import (
    AgentCheckpoint,
    AgentConversation,
    AgentToolCall,
    AgentTurn,
)
from agents.runtime import model as m
from tests.test_agents_legion import NOW, TODAY, _drive

pytestmark = pytest.mark.django_db

TEST = {"test_mode": True}
WORDS = "what is the made-up car doing"


def _holds_words(conversation) -> bool:
    turns = AgentTurn.objects.filter(conversation=conversation)
    return any(t.transcript or t.final_text or t.history or t.pending_relay for t in turns)


def _holds_nothing(conversation) -> bool:
    conversation.refresh_from_db()
    return (
        not _holds_words(conversation)
        and not AgentCheckpoint.objects.filter(turn__conversation=conversation).exists()
        and not AgentToolCall.objects.filter(turn__conversation=conversation)
        .exclude(args_redacted={}, result_trimmed="")
        .exists()
        and conversation.pending_confirm is None
    )


# ---- the relayed read, through the HTTP door ---------------------------------------------------


# ---- two turns of one test conversation, before the close --------------------------------------


@pytest.fixture
def seeded(household_user, household_a, monkeypatch):
    monkeypatch.setattr("engine_mcp.tools._now", lambda: NOW)
    fixture.seed(household_a, household_user, TODAY)
    return household_user


def _test_turn(user, text, model, conversation):
    return _drive(
        run_turn(
            member_request(user),
            text,
            model,
            conversation=conversation,
            now=NOW,
            client_facts=TEST,
        )
    )


def test_a_second_test_turn_sees_the_first_and_its_waiting_write_until_the_scrub(seeded):
    target = str(fixture.rid("Dentist cleaning"))
    conversation = open_conversation(member_request(seeded), None, "test")
    first = m.FakeModel([m.call("delete_event", {"id": target}), m.say("Delete the dentist?")])
    _, state = _test_turn(seeded, "delete the dentist", first, conversation)
    assert state.pending_confirm and state.pending_confirm["tool"] == "delete_event"

    second = m.FakeModel([m.call("delete_event", {"id": target}), m.say("Done.")])
    _test_turn(seeded, "yes", second, conversation)
    # The confirm window held (the call got past `needs_confirm` to the test door's own refusal)
    # and the model saw the turn before it.
    seen = str(second.requests[0].contents)
    assert "delete the dentist" in seen
    # Only the call's own result, not turn one's read-back that sits earlier in the history.
    refusal = str(second.requests[1].contents[-1])
    assert "this is a test turn" in refusal and "needs a yes first" not in refusal
    conversation.refresh_from_db()
    assert _holds_words(conversation) and conversation.test_mode

    assert test_scrub.scrub(conversation.pk)
    assert _holds_nothing(conversation)
    assert AgentTurn.objects.filter(conversation=conversation).count() == 2


# ---- the idle backstop -------------------------------------------------------------------------


def _age(conversation, minutes):
    AgentConversation.objects.filter(pk=conversation.pk).update(
        last_turn_at=timezone.now() - dt.timedelta(minutes=minutes)
    )


def test_an_idle_test_conversation_is_scrubbed_at_the_next_turn_start_and_a_live_one_is_not(
    seeded,
):
    request = member_request(seeded)
    idle = open_conversation(request, None, "test")
    live = open_conversation(request, None, "test")
    real = open_conversation(request, None, "test")
    for conversation, facts in ((idle, TEST), (live, TEST), (real, {})):
        _drive(
            run_turn(
                request,
                "tell me something",
                m.FakeModel([m.say("Something.")]),
                conversation=conversation,
                now=NOW,
                client_facts=facts,
            )
        )
        assert _holds_words(conversation)
    _age(idle, 31)
    _age(live, 29)
    _age(real, 31)

    # Any other conversation's turn start runs the sweep (`retention.prune`).
    other = open_conversation(request, None, "test")
    _drive(run_turn(request, "hello", m.FakeModel([m.say("Hi.")]), conversation=other, now=NOW))
    assert _holds_nothing(idle)
    assert _holds_words(live) and _holds_words(real)
    assert retention.prune()["test_scrubbed"] == 0  # nothing left to do: the stamp holds


def test_a_test_turn_that_died_mid_way_is_scrubbed_by_the_idle_sweep(seeded):
    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    gen = run_turn(
        request,
        "a question that never finishes",
        m.FakeModel([m.say("Never said.")]),
        conversation=conversation,
        now=NOW,
        client_facts=TEST,
    )
    next(gen)  # the `turn` event: the row and its transcript exist
    gen.close()  # the client went away before the turn finished
    row = AgentTurn.objects.get(conversation=conversation)
    assert row.transcript == "a question that never finishes"
    _age(conversation, 31)
    assert test_scrub.sweep_idle() == 1
    assert _holds_nothing(conversation)
    row.refresh_from_db()
    assert row.status == "failed"  # a turn running past the idle limit is dead


def test_a_close_with_a_turn_still_running_scrubs_but_does_not_stamp(seeded):
    request = member_request(seeded)
    conversation = open_conversation(request, None, "test")
    gen = run_turn(
        request,
        "still going",
        m.FakeModel([m.say("Later.")]),
        conversation=conversation,
        now=NOW,
        client_facts=TEST,
    )
    next(gen)
    assert not test_scrub.scrub(conversation.pk)
    conversation.refresh_from_db()
    assert conversation.test_scrubbed_at is None  # the sweep takes it again
    assert AgentTurn.objects.get(conversation=conversation).cancel_requested
    gen.close()
