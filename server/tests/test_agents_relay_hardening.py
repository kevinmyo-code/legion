"""engine-brain ticket 04, slice E2: the relay's before-switch-on list (blind review 2026-11-21).

A dropped continuation and a dead process; per-call deadlines in a round run one at a time; a
result after a cancel; the engine's own yes for a limb write with no gate of its own; deny by
default for limb tools and the engine's own outside-text classes; the result route's body
limits and the no-key / daily-allowance gates; the hop cap; `GET /api/agents/turn/<id>`; K1's
device actions end to end; two completing posts at once on real row locks.

Google is never called (`FakeModel`). Every device, tool and word is invented.
"""

# ruff: noqa: F811 - fixtures are imported from the relay API tests

from __future__ import annotations

import pytest

from agents.legion import relay

pytestmark = pytest.mark.django_db


def _responses(turn) -> list[dict]:
    return [
        p["functionResponse"]
        for c in turn.history or []
        for p in c.get("parts") or []
        if "functionResponse" in p
    ]


# ---- a continuation that stops -------------------------------------------------------------------


# ---- deadlines, cancel ---------------------------------------------------------------------------


# ---- who says yes, which tools, which results taint ---------------------------------------------


def test_the_engine_classes_pin_what_taints():
    plain = relay.LimbTool("car_status", tool_class="vehicle")
    assert relay.relayable(plain) and not relay.reads_outside(plain, {})
    for cls in relay.OUTSIDE_CLASSES:
        tool = relay.LimbTool("reader", tool_class=cls)
        assert relay.relayable(tool) and relay.reads_outside(tool, {})
    # A flag can only add taint.
    flagged = relay.LimbTool("car_status", tool_class="vehicle", read_through=True)
    assert relay.reads_outside(flagged, {})


# ---- the result route's limits and gates ---------------------------------------------------------


# ---- K1 groundwork: device actions after the reply -----------------------------------------------


# ---- two completing posts at once, on real row locks --------------------------------------------


# ---- re-check 1121: idle close vs deadlines, calls per round, late-result window, classes -------


