"""`LEGION_AGENTS_THINKING` and `LEGION_AGENTS_TOOLSET` (Kevin, 2026-12-03): unset, the request
and the generalist's tools are what they were; set, the level rides per round and `trim:` drops."""

from __future__ import annotations

import json

import pytest
import yaml

from agents.legion import router
from agents.legion.specs import SPECS_DIR, SpecError, content_hash, load_specs, parse
from agents.runtime import model as m
from agents.runtime import thinking
from agents.runtime.loop import run_loop
from tests.test_agents_runtime import FakeGateway, _drive, _spec, _state


def _levels(monkeypatch, value, rounds=None):
    if value is None:
        monkeypatch.delenv(thinking.ENV, raising=False)
    else:
        monkeypatch.setenv(thinking.ENV, value)
    model = m.FakeModel(rounds or [m.call("read_x"), m.say("Two rows.")])
    _drive(run_loop(_spec(), _state(), model, FakeGateway(), system="s"))
    return model.requests


def test_unset_sends_the_request_exactly_as_before(monkeypatch):
    requests = _levels(monkeypatch, None)
    assert [r.thinking_level for r in requests] == [None, None]
    for req in requests:
        body = m.request_body(req)
        assert body["generationConfig"] == {"maxOutputTokens": req.max_output_tokens}
        assert json.dumps(body) == json.dumps(
            {
                "contents": req.contents,
                "generationConfig": {"maxOutputTokens": req.max_output_tokens},
                "systemInstruction": {"parts": [{"text": "s"}]},
                "tools": [{"functionDeclarations": req.declarations}],
            }
        )


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        ("minimal", ["MINIMAL", "MINIMAL"]),
        ("minimal,low", ["MINIMAL", "LOW"]),
        (" Low , HIGH ", ["LOW", "HIGH"]),
        (",high", [None, "HIGH"]),
        ("minimal,", ["MINIMAL", "MINIMAL"]),
        # Not a level this model takes: nothing is sent, never an HTTP 400 on every turn.
        ("max", [None, None]),
        ("0", [None, None]),
    ],
)
def test_the_level_rides_per_round(monkeypatch, value, expected):
    requests = _levels(monkeypatch, value)
    assert [r.thinking_level for r in requests] == expected
    for req, level in zip(requests, expected, strict=True):
        config = m.request_body(req)["generationConfig"]
        assert config.get("thinkingConfig") == ({"thinkingLevel": level} if level else None)


def test_a_first_round_after_the_routers_own_read_counts_as_after_a_tool():
    response = {"functionResponse": {"name": "read_calendar", "response": {}}}
    contents = [
        {"role": "user", "parts": [{"text": "what's due"}]},
        {"role": "user", "parts": [response]},
    ]
    assert thinking.after_tool(contents)
    assert not thinking.after_tool(contents[:1])
    assert not thinking.after_tool([])


@pytest.fixture
def fresh_specs():
    load_specs.cache_clear()
    router.spec_for.cache_clear()
    yield
    load_specs.cache_clear()
    router.spec_for.cache_clear()


def test_trim_drops_only_the_listed_tools_and_only_when_set(monkeypatch, fresh_specs):
    monkeypatch.delenv("LEGION_AGENTS_TOOLSET", raising=False)
    full = router.spec_for("generalist").tools
    assert "show_diagram" in full
    load_specs.cache_clear()
    router.spec_for.cache_clear()
    monkeypatch.setenv("LEGION_AGENTS_TOOLSET", "trim")
    trimmed = router.spec_for("generalist").tools
    assert set(full) - set(trimmed) == {"show_diagram"}
    # The head unit's tools survive the trim (it is routed to the generalist, ADR 0096).
    from headunit_signin.scope import TOOLS

    assert TOOLS <= set(trimmed)


def test_trim_may_name_only_a_tool_the_spec_holds(tmp_path):
    raw = yaml.safe_load((SPECS_DIR / "day.yaml").read_text(encoding="utf-8"))
    raw["trim"] = ["show_diagram"]
    path = tmp_path / "day.yaml"
    path.write_text(yaml.safe_dump(raw), encoding="utf-8")
    lock = {"day": {"version": raw["version"], "sha256": content_hash(path)}}
    with pytest.raises(SpecError, match="trim"):
        parse(path, lock)
