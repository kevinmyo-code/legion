"""The blind recheck's list for the agents door before its flag is ever on (2026-11-20,
`.legion/reports/review-engine-voice-v1-1119.md`, "Recheck 2527c750"): tests it found missing, the
metering leaks, and the cheap contract fields (voice wire v1, d0d6c1f6). Google is never called;
every household, clip and word here is invented."""

# ruff: noqa: F811 - the `engine` fixture is imported from the turn tests and named in each test

from __future__ import annotations

import re

import pytest
from django.core.cache import cache

from agents.voice import allowance
from llm.models import LlmUsage

pytestmark = pytest.mark.django_db

LINE_ID = re.compile(r"^\d+\.\d+\.\d+$")


@pytest.fixture(autouse=True)
def _fresh_throttles():
    cache.clear()
    yield
    cache.clear()


def _blocks(response):
    for chunk in response.streaming_content:
        yield chunk.decode() if isinstance(chunk, bytes) else chunk


# ---- 2. tests the recheck found missing ---------------------------------------------------------


def test_the_daily_allowance_counts_only_agent_turns(household_user, monkeypatch):
    monkeypatch.delenv("LEGION_MEMBER_DAILY_CAP", raising=False)

    def spend(feature):
        LlmUsage.objects.create(
            household=household_user.household,
            user=household_user,
            feature=feature,
            model="tts",
            cost_estimate_micro_usd=5_000_000,
        )

    spend("web_cascade")
    assert not allowance.over_cap(household_user)
    spend("agent_turn")
    assert allowance.over_cap(household_user)


# ---- 3. metering leaks --------------------------------------------------------------------------


def _tts_cost(user) -> int:
    """What this member's agent turns were metered for speech out, in micro-dollars."""
    from django.db.models import Sum

    rows = LlmUsage.objects.filter(user=user, feature="agent_turn", model="tts")
    return int(rows.aggregate(n=Sum("cost_estimate_micro_usd"))["n"] or 0)


def _voice(user) -> str:
    from assistant import voice_engine

    return voice_engine.voice_for(user)


# ---- 5. contract fields (voice wire v1) ---------------------------------------------------------


