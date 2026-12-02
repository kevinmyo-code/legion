"""The write-intent check behind the carry's one exception (re-check R1): his own words must ask
for the change. Its misses are pinned, not fixed: a false positive weakens that one turn to the
plain exception (his next message may write); a false negative costs him one more ask.

The cases are the SHARED list `app/src/test/resources/write-intent-cases.json`, read by the phone's
`WriteIntentTest` too, so the two copies of the rule cannot drift apart unseen (#558 review)."""

from __future__ import annotations

import json
from pathlib import Path

import pytest

from assistant.write_intent import asks_for_change

_RESOURCES = Path(__file__).resolve().parents[2] / "app" / "src" / "test" / "resources"
_CASES = _RESOURCES / "write-intent-cases.json"
_LIST = json.loads(_CASES.read_text(encoding="utf-8"))["cases"]


@pytest.mark.parametrize("case", _LIST, ids=lambda c: repr(c["words"]))
def test_the_shared_cases_agree_with_the_rule(case):
    assert asks_for_change(case["words"]) is case["asks"]
