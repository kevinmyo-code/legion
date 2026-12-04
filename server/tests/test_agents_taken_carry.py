"""12-04: a taken turn lets its conversation go when it reads the take (`agents/turn_locks.py`), so
his next turn can start while the taken one still finishes its round. That row is not yet
`cancelled`; the carry must skip it all the same, or his write right after a web search would run.
Invented data; no Google call."""

# ruff: noqa: F811 - a fixture imported from another module is named again as the test's argument
from __future__ import annotations

import pytest

from agents.models import AgentTurn
from agents.runtime import model as m
from tests.test_agents_legion import _turn
from tests.test_agents_prompt_kinds import _add, _search, seeded  # noqa: F401

pytestmark = pytest.mark.django_db


def test_a_taken_turn_still_finishing_does_not_end_the_carry(seeded):
    _e, _s, conversation = _search(seeded)
    _turn(seeded, "mm", m.FakeModel([m.say("Okay.")]), conversation)
    taken = AgentTurn.objects.filter(conversation=conversation).order_by("-seq").first()
    AgentTurn.objects.filter(pk=taken.pk).update(status="running", cancel_requested=True)
    tool, _state = _add(seeded, conversation)
    assert tool["ok"] is False and tool["guard"] == "tainted"
