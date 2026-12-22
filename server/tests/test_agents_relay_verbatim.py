"""A relayed diagnostics read is answered in the device's own words (engine-brain plan 1119,
inventory row 18; the phone's `VerbatimSpeech` + `DiagFilter`). The phone's `get_codes` result
carries `speak_verbatim` and `verbatim_from`; the engine says that line word for word, the model is
told it was said, and the model's own sentences that restate it are not said. Fake model, fake
limb; every code, name and line invented."""

# ruff: noqa: F811 - the fixtures are imported from the relay and voice turn tests

from __future__ import annotations

import json

import pytest

from agents.legion import limb_verbatim
from tests.test_agents_relay_api import of

pytestmark = pytest.mark.django_db

GET_CODES = {
    "name": "get_codes",
    "tool_class": "vehicle",
    "description": "Read the car's stored trouble codes.",
    "parameters": {"type": "object", "properties": {"all_modules": {"type": "boolean"}}},
    "writes": False,
    "read_through": False,
    "actuates": False,
}
SAID = "One stored engine code: P0420, catalyst efficiency below threshold, bank 1."


def codes_result(said=SAID, made_by="get_codes", **more) -> dict:
    return {
        "success": True,
        "codes": ["P0420"],
        "speak_verbatim": said,
        "verbatim_from": made_by,
        **more,
    }


def said(events) -> list[str]:
    return [e["text"] for e in of(events, "sentence")]


# ---- the restatement rule: the phone's DiagFilterTest cases, mirrored ---------------------------


@pytest.mark.parametrize(
    "sentence",
    [
        "Clean bill.",
        "The engine's clear.",
        "All good.",
        "Nothing wrong there.",
        "It's fine.",
        "Seven modules answered.",
        "3 module(s) answered.",
        "P0420 is still there.",
        "P zero four two zero again.",
        "p 0 4 2 0.",
        "Looks healthy.",
        "No problems.",
        "One stored code, P-zero-four-twenty, for catalyst efficiency.",
        "Checking.",
        "On it.",
    ],
)
def test_codes_counts_verdicts_and_bare_fillers_are_restatements(sentence):
    assert limb_verbatim.restates_result(sentence)


@pytest.mark.parametrize(
    "sentence",
    [
        "Want me to scan every module?",
        "I can look one of them up.",
        "Say the word if you want more.",
        "Is the key at on?",
    ],
)
def test_a_follow_up_that_adds_nothing_about_the_result_passes(sentence):
    assert not limb_verbatim.restates_result(sentence)


def test_the_allowlist_lives_in_the_limb_contract_file():
    raw = json.loads(limb_verbatim.CLASSES_FILE.read_text(encoding="utf-8"))
    assert raw["limb_verbatim_tools"] == ["get_codes"]
    assert frozenset(raw["limb_verbatim_tools"]) == limb_verbatim.TOOLS


# ---- review 1121: safety words survive, only a bare verdict is a restatement (V1) --------------


@pytest.mark.parametrize(
    "sentence",
    [
        "If the light starts flashing it's not okay to drive: pull over.",
        "It's fine for now, but stop driving if it starts to overheat.",
        "Don't drive it far, the oil pressure looks fine but the code is real.",
        "Do not drive it if you see smoke.",
        "If the temperature warning comes on, it's not okay to keep going.",
        "It's overheating, so the brakes are fine but pull over now.",
        "P0420 is fine to watch, but if the brakes feel soft, stop.",
    ],
)
def test_a_sentence_with_a_safety_cue_is_never_dropped(sentence):
    assert not limb_verbatim.restates_result(sentence)


def test_the_safety_cues_live_in_one_list():
    assert {"pull over", "stop driving", "don't drive", "do not drive", "flashing"} <= set(
        limb_verbatim.SAFETY_CUES
    )
    assert {"overheating", "overheat", "smoke", "brakes", "oil pressure"} <= set(
        limb_verbatim.SAFETY_CUES
    )
    assert "temperature warning" in limb_verbatim.SAFETY_CUES


@pytest.mark.parametrize(
    "sentence",
    [
        "It's clear tonight, so the drive home should be easy.",
        "I can clear them if you say yes.",
        "Your oil change is fine to leave until next month.",
        "Okay, I'll keep an eye on it next time you ask.",
    ],
)
def test_a_verdict_word_inside_other_content_is_not_a_restatement(sentence):
    assert not limb_verbatim.restates_result(sentence)


# ---- review 1121: the device line passes the money and torque checks (V2) ----------------------


# ---- parity with the phone's DiagFilter (review-phone-diag-safety 1121) ----


def test_the_safety_cues_match_the_phones_list():
    assert limb_verbatim.SAFETY_CUES == (
        "pull over",
        "pull off",
        "stop driving",
        "don't drive",
        "do not drive",
        "flashing",
        "overheating",
        "overheated",
        "overheat",
        "smoke",
        "burning",
        "brakes",
        "oil pressure",
        "temperature warning",
    )


@pytest.mark.parametrize(
    "sentence",
    [
        "It overheated on the way, so let it cool first.",
        "If you smell burning, get it checked.",
        "Pull off somewhere safe if P0420 comes back.",
    ],
)
def test_the_new_cues_are_never_dropped(sentence):
    assert not limb_verbatim.restates_result(sentence, SAID)


def test_a_code_explained_is_said_only_when_the_device_line_said_that_code():
    explained = "P0420 means the catalytic converter is working below its threshold."
    assert not limb_verbatim.restates_result(explained, SAID)
    # A code the device never said: the model's own figure, dropped.
    assert limb_verbatim.restates_result("P0301 means cylinder 1 is misfiring.", SAID)
    # Every code in the sentence must be one the line said.
    assert limb_verbatim.restates_result(
        "P0420 and P0301 often show up together on older cars.", SAID
    )
    # With no line known, a code sentence is dropped.
    assert limb_verbatim.restates_result(explained)


def test_a_spoken_code_in_digits_or_words_counts_as_that_code():
    assert limb_verbatim.codes_in("P0420, p 0 4 2 0, P zero four two oh") == {"P0420"}
    assert limb_verbatim.codes_in("P-zero-four-twenty") == set()


def test_a_module_count_is_dropped_only_when_the_rest_is_bare():
    assert limb_verbatim.restates_result("Seven modules answered.", SAID)
    assert limb_verbatim.restates_result("3 modules responded.", SAID)
    assert not limb_verbatim.restates_result(
        "Two modules flagged faults, get it checked today.", SAID
    )


def test_a_word_for_word_run_of_the_line_is_dropped():
    assert limb_verbatim.restates_result("Catalyst efficiency below threshold.", SAID)
    assert not limb_verbatim.restates_result("Below threshold.", SAID)


