"""`tools/filler_report.py` against a seven-turn capture (#521 T1), and against the phone's emitter.

The fixture holds an answered turn with no tool, an engine read with a late task line, a slow web
search with two wait lines, a turn whose acknowledgement was skipped, an unanswered turn (no gap
line), an engine write with a generic line, and a read whose own line was not in memory. Also checks
that the phone still writes every field the report reads, so a renamed field cannot silently empty
a figure. Run from the repo root:

    python -m pytest tools/tests/test_filler_report.py -p no:cacheprovider
"""

from __future__ import annotations

import sys
from pathlib import Path

import pytest

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import filler_report as fr  # noqa: E402

FIXTURE = TOOLS / "tests" / "fixtures" / "filler_report_sample.txt"
CASCADE = TOOLS.parent / "app/src/main/java/com/kevin/legion/service/cascade"


@pytest.fixture(scope="module")
def turns():
    with open(FIXTURE, encoding="utf-8") as fh:
        return fr.parse(fh)


@pytest.fixture(scope="module")
def r(turns):
    return fr.report(turns)


def test_a_turn_ends_at_its_gap_line_and_an_unanswered_one_at_the_next_acknowledgement(turns, r):
    assert r["turns"] == 7
    assert r["answered"] == 6
    unanswered = [t for t in turns if not t.answered]
    assert len(unanswered) == 1
    assert [f["kind"] for f in unanswered[0].fillers] == ["ack", "wait"]


def test_only_the_phones_two_tags_are_read(turns):
    # The last fixture line looks like a task line under another tag: it is not one.
    assert sum(t.count("task") for t in turns) == 4


def test_fillers_per_turn_by_kind(r):
    assert r["fillers"]["ack"] == {"total": 6, "per_turn": {1: 6, 0: 1}}
    assert r["fillers"]["task"]["total"] == 4
    assert r["fillers"]["wait"] == {"total": 5, "per_turn": {1: 3, 0: 3, 2: 1}}


def test_answer_audio_percentiles_split_by_tool(r):
    # With a tool: 1800, 3000, 4200, 8100. Without: 900, 2600.
    assert r["answer_audio_ms"]["tool"]["p50"] == 3600
    assert r["answer_audio_ms"]["tool"]["p10"] == pytest.approx(2160)
    assert r["answer_audio_ms"]["no_tool"]["p50"] == 1750
    assert r["first_text_ms"]["p50"] == 2400


def test_filler_starts_and_silences(r):
    assert r["filler_start_ms"]["task"]["p50"] == 1150
    assert r["gap_max_ms"]["eot"]["p50"] == 1500
    assert set(r["gap_max_ms"]) == {"all", "backchannel", "eot", "tool", "wait"}


def test_a_line_heard_in_the_five_turns_before_is_a_repeat(r):
    # "Mm." in turns 1, 3 and 7: the second and third are each within five turns of the one before.
    assert r["repeats"]["Mm."] == {"kind": "backchannel", "said": 3, "repeats": 2, "rate": 0.667}
    assert r["repeats"]["Still on it."]["repeats"] == 1
    assert r["repeats"]["Right."]["rate"] == 0.0
    assert r["repeat_rate"] == pytest.approx(3 / 15, abs=0.001)


def test_a_repeat_further_back_than_the_window_is_not_counted():
    turns = [fr.Turn(words=[("wait", "Still on it.")])] + [fr.Turn() for _ in range(5)]
    turns.append(fr.Turn(words=[("wait", "Still on it.")]))
    assert fr.repeats(turns)["Still on it."]["repeats"] == 0
    assert fr.repeats(turns, window=6)["Still on it."]["repeats"] == 1


def test_generic_and_fallback_task_lines_are_counted_apart(r):
    # One task line had no lines of its own (an engine write); another's own line was not in memory.
    assert r["task_lines"] == 4
    assert r["generic_task_share"] == 0.25
    assert r["fallback_task_share"] == 0.25


def test_the_text_report_renders_every_section(r):
    text = fr.render(r)
    headings = ("fillers per turn", "first audio", "filler start", "longest silence")
    for heading in (*headings, "repeats within", "generic share"):
        assert heading in text


def test_an_empty_capture_reports_no_data_rather_than_failing():
    r = fr.report(fr.parse([]))
    assert r["turns"] == 0
    assert r["answer_audio_ms"]["tool"] is None
    assert "no data" in fr.render(r)


def test_quoted_audit_text_is_unescaped():
    assert fr.fields('filler kind=task text="Say \\"hi\\" now."')["text"] == 'Say "hi" now.'


@pytest.mark.parametrize(
    "path,needles",
    [
        (
            "CascadeSession.kt",
            ["\"filler kind=task at_ms=", "\"filler kind=wait at_ms=", "line_key=", "fallback=",
             "\"backchannel at_ms=", "\"backchannel_skip reason="],
        ),
        ("TurnGap.kt", ["\"gap_max_ms=", "gap_after=", "answer_audio_at_ms="]),
        (
            "TurnFacts.kt",
            ["first_sentence_at_ms=", "tool_known_at_ms=", " tool=", " tool_kind=", " key="],
        ),
    ],
)
def test_the_phone_still_writes_every_field_the_report_reads(path, needles):
    source = (CASCADE / path).read_text(encoding="utf-8")
    for needle in needles:
        assert needle in source, f"{path} no longer writes {needle}"
    audit = (CASCADE.parent / "LiveAudit.kt").read_text(encoding="utf-8")
    assert 'emit("filler kind=${token(kind)} text=${quote(text)}")' in audit
