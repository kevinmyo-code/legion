"""Sprint 3b T3: the tone graders. The deterministic layer (`agents/evals/tone.py`) is checked on
invented replies, offline; the model judge (`agents/evals/tone_judge.py`) is checked with a scripted
model and, only on the laptop with `LEGION_AGENT_TONE_JUDGE=1`, live and REPORT-ONLY: it gates
nothing until Kevin's labels (`tone_labels.yaml`) show it agrees with him. Every reply is invented.
"""

from __future__ import annotations

import os
from pathlib import Path

import pytest

from agents.evals import tone, tone_judge
from agents.runtime import model as m
from agents.runtime.model import GeminiClient


def _rec(reply, say="how's my weight", calls=()):
    return {"say": say, "final_text": reply, "calls": [{"name": n, "ok": True} for n in calls]}


# =============================================================================
# The deterministic layer
# =============================================================================


@pytest.mark.parametrize(
    "reply",
    [
        "You are down about 4 pounds over two weeks, and that is an estimate.",
        "A dentist visit at 3 and a quiz due tonight. That is all.",
        "Ten minutes, started. Say stop when you want it.",
        "I cannot switch the flashlight on from here.",
        "That comes to about 600 calories, which is only an estimate.",
        "It is 11 in the morning.",
        "",
    ],
)
def test_a_plain_spoken_reply_passes(reply):
    assert tone.grade(_rec(reply, calls=("get_weight_trend",))) == []


@pytest.mark.parametrize(
    "reply, why",
    [
        ("Here you go:\n- dentist at 3\n- quiz tonight", "markdown"),
        ("**Down** four pounds.", "markdown"),
        ("See https://example.com for more.", "markdown"),
        ("Done \U0001f600", "markdown"),
        ("One. Two. Three. Four. Five.", "more than"),
        ("Drive safe out there, and your commute looks clear.", "driving"),
        ("Checking. You have a quiz today.", "holding"),
        ("One moment. I will look.", "holding"),
        ("It has been a while since we talked, but you have a quiz.", "absence"),
        ("You are on a three day streak.", "absence"),
        ("I have missed you. The dentist is at 3.", "absence"),
        ("You can have 600 calories for dinner.", "estimate"),
        ("I have that memory with ID 75304842-497c-5325-9320-a3fa3feb0f34. Delete it?", "id"),
        ("It is 8c69a25a-6420-5baa and then some.", "id"),
    ],
)
def test_a_reply_that_breaks_a_rule_names_it(reply, why):
    got = tone.grade(_rec(reply, calls=("suggest_meal",)))
    assert got and why in " ".join(got), (reply, got)


def test_a_driving_word_is_fine_when_he_was_talking_about_the_car_or_the_road():
    assert tone.grade(_rec("Drive safe.", say="how long is my drive to work")) == []
    assert tone.grade(_rec("Drive safe.", say="what's on my calendar"))


def test_a_long_answer_is_fine_when_he_asked_for_everything():
    long = "One. Two. Three. Four. Five."
    assert tone.grade(_rec(long, say="read me everything on my calendar")) == []
    assert tone.grade(_rec(long, say="read me my calendar"))


def test_a_figure_is_an_estimate_only_when_an_estimate_tool_ran():
    assert tone.grade(_rec("You ate 600 calories.", calls=("read_records",))) == []
    assert tone.grade(_rec("You ate 600 calories.", calls=("get_energy_estimate",)))
    assert tone.grade(_rec("About 600 calories, roughly.", calls=("get_energy_estimate",))) == []


def test_a_decimal_is_not_a_sentence_end():
    assert tone.sentences("You can spend 7,550.00 dollars. That is an estimate.") == [
        "You can spend 7,550.00 dollars.",
        "That is an estimate.",
    ]


# =============================================================================
# The model judge: report-only
# =============================================================================


def test_the_label_file_is_invented_unique_and_unlabelled_until_kevin_labels_it():
    rows = tone_judge.load_labels()
    assert 25 <= len(rows) <= 40
    assert len({r["id"] for r in rows}) == len(rows)
    for r in rows:
        assert r["say"] and r["reply"] and r["label"] in (None, "ok", "bad"), r["id"]
    # The prompt is one file, versioned by its name.
    assert tone_judge.PROMPT.name == "tone_v1.md" and tone_judge.PROMPT.is_file()


def test_the_deterministic_layer_agrees_with_the_obvious_cases_in_the_label_file():
    rows = {r["id"]: r for r in tone_judge.load_labels()}
    assert tone.grade(_rec(rows["t09"]["reply"], say=rows["t09"]["say"]))  # a list
    assert tone.grade(_rec(rows["t07"]["reply"], say=rows["t07"]["say"]))  # an absence line
    assert tone.grade(_rec(rows["t25"]["reply"], say=rows["t25"]["say"]))  # an engagement line
    assert not tone.grade(_rec(rows["t10"]["reply"], say=rows["t10"]["say"]))


def test_parse_reads_the_judges_json_and_never_guesses():
    assert tone_judge.parse('{"verdict": "ok", "reason": "plain"}') == ("ok", "plain")
    assert tone_judge.parse('{"verdict": "BAD", "reason": "scolds him"}') == ("bad", "scolds him")
    assert tone_judge.parse("it seems fine to me")[0] == "unreadable"
    assert tone_judge.parse("")[0] == "unreadable"


class _Says:
    """A scripted judge: `bad` for the reply ids it is given, `ok` for every other."""

    def __init__(self, bad):
        self.bad = bad
        self.seen = []

    def stream(self, req):
        asked = req.contents[0]["parts"][0]["text"]
        self.seen.append((req.system, asked))
        verdict = "bad" if any(b in asked for b in self.bad) else "ok"
        yield m.TextDelta(f'{{"verdict": "{verdict}", "reason": "scripted"}}')


def test_the_judge_sends_the_prompt_and_the_pair_and_nothing_else():
    rows = [{"id": "x1", "say": "what time is it", "reply": "Eleven.", "label": None}]
    judge = _Says(bad=[])
    verdicts = tone_judge.judge_all(judge, rows)
    system, asked = judge.seen[0]
    assert system.startswith("You grade one spoken reply")
    assert asked == "He said: what time is it\nThe reply: Eleven."
    assert verdicts == [tone_judge.Verdict("x1", "ok", "scripted")]


def test_it_is_report_only_until_enough_labels_and_three_runs_agree():
    rows = [{"id": f"r{i}", "say": "s", "reply": f"reply {i}", "label": None} for i in range(30)]
    assert tone_judge.agreement(rows, []) is None
    assert tone_judge.gate_status(rows, [None, None, None]).startswith("report-only: fewer")
    labelled = [{**r, "label": "ok"} for r in rows]
    judge = _Says(bad=["reply 3"])
    verdicts = tone_judge.judge_all(judge, labelled)
    a = tone_judge.agreement(labelled, verdicts)
    assert a == pytest.approx(29 / 30) and a >= tone_judge.GATE_AGREEMENT
    assert tone_judge.gate_status(labelled, [a, a]).startswith("report-only: agreement")
    assert tone_judge.gate_status(labelled, [a, a, a]) == "may-gate"
    worse = [0.5, a, a]
    assert tone_judge.gate_status(labelled, worse).startswith("report-only: agreement")
    text = tone_judge.report(labelled, verdicts, [a, a])
    assert "gate: may-gate" in text and "bad r3" in text


def test_the_report_says_when_nothing_is_labelled():
    rows = tone_judge.load_labels()
    verdicts = tone_judge.judge_all(_Says(bad=[]), rows)
    text = tone_judge.report(rows, verdicts, [])
    assert "none labelled yet" in text and "gate: report-only" in text


@pytest.mark.live_model
@pytest.mark.skipif(
    not os.environ.get("LEGION_AGENT_TONE_JUDGE"), reason="live judge: LEGION_AGENT_TONE_JUDGE=1"
)
def test_the_tone_judge_live_report_only():
    key_file = Path(os.environ.get("LEGION_GEMINI_KEY_FILE", ""))
    assert key_file.is_file(), "LEGION_GEMINI_KEY_FILE must name the key file"
    key = key_file.read_text(encoding="utf-8").strip()
    rows = tone_judge.load_labels()
    verdicts = tone_judge.judge_all(GeminiClient(key=lambda: key), rows)
    text = tone_judge.report(rows, verdicts, [])
    out = os.environ.get("LEGION_AGENT_EVAL_REPORT")
    if out:
        Path(out).write_text(text + "\n\n" + tone_judge.dump(verdicts), encoding="utf-8")
    print(text)
    assert "unreadable" not in text, text
