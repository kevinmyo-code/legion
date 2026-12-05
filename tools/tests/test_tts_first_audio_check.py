"""`tools/tts_first_audio_check.py` compares the cloud voice's models from a logcat capture.

    python -m pytest tools/tests/test_tts_first_audio_check.py -p no:cacheprovider
"""

from __future__ import annotations

import random
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import tts_first_audio_check as c  # noqa: E402

LITE = "gemini-3.8-flash-lite-tts"
STD = "gemini-3.8-flash-tts"


def line(model, voice, played=None, fallback="none", text="2400", memory="0", filler="0", ms=123):
    p = "none" if played is None else str(played)
    v = "none" if voice is None else str(voice)
    flags = "" if memory is None else f" from_memory={memory} filler={filler}"
    stamp = f"12-04 18:{ms // 60000 % 60:02d}:{ms // 1000 % 60:02d}.{ms % 1000:03d}"
    return (f"{stamp}  1234  5678 I LIVE_LATENCY: tts_first_audio model={model} "
            f"fallback={fallback} text_ms={text} sent_ms=2460 byte_ms=3100 played_ms={p} "
            f"voice_ms={v} chars=31{flags}")


def drawn(model, n, mean, sd, seed):
    rng = random.Random(seed)
    return [line(model, max(1, round(rng.gauss(mean, sd)))) for _ in range(n)]


def run(lines):
    return c.report(c.parse(lines))


def test_median_and_p90_per_model_and_no_verdict_under_thirty_rows():
    lines = [line(STD, v, v + 2500) for v in range(600, 700, 10)]
    lines += [line(LITE, v, v + 2500) for v in range(400, 500, 10)]
    lines += ["12-04 18:31:55.000 I LIVE_LATENCY: eot_reply_ms=3100"]
    out = run(lines)
    assert out[0] == (f"{LITE}: voice_ms n=10 median=445 p90=480; "
                      "played_ms n=10 median=2945 p90=2980  (fewer than 30: too few to call)")
    assert out[1].startswith(f"{STD}: voice_ms n=10 median=645 p90=680")
    # A 200 ms gap at n=10 is still no verdict.
    assert out[-1] == f"too few rows to call: need 30 usable per model, have {LITE}=10, {STD}=10"
    assert "sooner" not in "".join(out)


def test_one_model_short_of_thirty_gives_no_verdict_whatever_the_gap():
    out = run(drawn(STD, 29, 900, 50, 1) + drawn(LITE, 60, 300, 50, 2))
    assert out[-1] == f"too few rows to call: need 30 usable per model, have {LITE}=60, {STD}=29"


def test_a_real_gap_names_the_sooner_model_with_its_interval():
    out = run(drawn(STD, 40, 650, 100, 3) + drawn(LITE, 40, 450, 100, 4))
    last = out[-1]
    assert last.startswith(f"median voice_ms {LITE} minus {STD}: ")
    assert "95% interval " in last and "(bootstrap, 2000 resamples, seed 20261204)" in last
    assert last.endswith(f": {LITE} is sooner")
    # The same capture prints the same thing, in any order.
    lines = drawn(STD, 40, 650, 100, 3) + drawn(LITE, 40, 450, 100, 4)
    random.Random(9).shuffle(lines)
    assert run(lines)[-1] == last


def test_the_same_voice_at_a_wide_spread_rarely_names_a_winner():
    # The old fixed 60 ms bar named a false winner about a third of the time at sd 200, n=30.
    winners = 0
    for trial in range(100):
        out = run(drawn(STD, 30, 650, 200, 1000 + trial) + drawn(LITE, 30, 650, 200, 5000 + trial))
        winners += out[-1].endswith("is sooner")
    assert winners <= 10, winners


def test_identical_medians_are_no_clear_difference():
    out = run([line(STD, 650)] * 30 + [line(LITE, 650)] * 30)
    assert out[-1].endswith(": no clear difference")


def test_fallbacks_lines_from_memory_and_fillers_are_left_out_and_counted():
    lines = [
        line(STD, 700, fallback="model_http_404"),
        line(LITE, 650, fallback="voice"),
        line(LITE, None),
        line(LITE, 3, text="none"),
        line(LITE, 2, memory="1"),
        line(LITE, 900, filler="1"),
        line(LITE, 640, memory=None),
        line(LITE, 450, played=None),
    ]
    cap = c.parse(lines)
    assert [(r.model, r.voice_ms, r.played_ms) for r in cap.rows] == [(LITE, 450, None)]
    assert cap.left == {
        LITE: {
            "filler": 1, "from_memory": 1, "no_model_text": 2, "old_line": 1, "voice_fallback": 1,
        },
        STD: {"model_fallback": 1},
    }
    out = c.report(cap)
    assert out[0].endswith("played_ms n=0  (fewer than 30: too few to call)")
    assert out[1] == (f"left out, {LITE}: filler=1, from_memory=1, no_model_text=2, old_line=1, "
                      "voice_fallback=1")
    assert out[2] == f"left out, {STD}: model_fallback=1"
    # Standard only stood in for the lighter model here: it was not in the capture of its own.
    assert out[3] == f"only {LITE} in the capture: no comparison"


def test_a_capture_of_one_model_says_so():
    out = run(drawn(STD, 40, 650, 100, 5))
    assert out[-1] == f"only {STD} in the capture: no comparison"


def test_a_third_model_gives_no_verdict_and_names_them():
    lines = drawn(STD, 40, 650, 100, 6) + drawn(LITE, 40, 450, 100, 7)
    out = run(lines + drawn("gemini-9-tts", 40, 300, 50, 8))
    assert out[-1] == (f"3 models in the capture ({LITE}, {STD}, gemini-9-tts): no verdict; "
                       "capture two at a time")


def test_the_laptop_voice_is_left_out_and_never_stands_in_for_the_lighter_model():
    lines = drawn(STD, 40, 650, 100, 13) + drawn("other", 40, 300, 50, 14)
    lines += [line(STD, 700, fallback="model_http_404")] * 5
    out = run(lines)
    assert out[-3:-1] == [f"left out, {STD}: model_fallback=5", "left out, other: not_cloud=40"]
    assert out[-1] == ("the lighter model did not speak: every reply chosen for it fell back to "
                       "Standard (http_404=5). No comparison.")


def test_when_every_lighter_reply_fell_back_it_says_the_lighter_model_did_not_speak():
    lines = drawn(STD, 40, 650, 100, 9)
    lines += [line(STD, 700, fallback="model_http_404")] * 12
    lines += [line(STD, 700, fallback="model_language")]
    out = run(lines)
    assert out[-2] == f"left out, {STD}: model_fallback=13"
    assert out[-1] == ("the lighter model did not speak: every reply chosen for it fell back to "
                       "Standard (http_404=12, language=1). No comparison.")


def test_a_lighter_model_heard_only_in_the_fallback_voice_is_no_comparison():
    lines = drawn(STD, 40, 650, 100, 10) + [line(LITE, 500, fallback="voice")] * 31
    lines += [line(STD, 700, fallback="model_http_404")] * 2
    assert run(lines)[-1] == (f"{LITE} was in the capture but gave no usable row (31 fell back to "
                              "the Puck voice; 2 more chosen for it fell back to Standard). "
                              "No comparison.")


def test_a_capture_with_no_usable_row_fails(tmp_path, capsys):
    f = tmp_path / "capture.log"
    f.write_text(line(STD, 700, fallback="model_language") + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 1
    printed = capsys.readouterr().out
    assert "the lighter model did not speak" in printed
    assert "no usable tts_first_audio row" in printed
    f.write_text(line(STD, 700) + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 0


def test_a_model_in_the_capture_with_no_usable_row_is_named_with_why_never_only_the_other():
    lines = drawn(STD, 40, 650, 100, 11)
    lines += [line(LITE, 2, memory="1")] * 3 + [line(LITE, 900, filler="1")] * 2
    out = run(lines)
    assert out[1] == f"left out, {LITE}: filler=2, from_memory=3"
    assert out[-1] == (f"{LITE} was in the capture but gave no usable row (2 had a filler ahead, "
                       "3 played from memory). No comparison.")
    assert "only" not in "".join(out)
    # The other way round: Standard heard only from memory, the lighter model fine.
    out = run(drawn(LITE, 40, 450, 100, 12) + [line(STD, 2, memory="1")] * 4)
    assert out[-1] == (f"{STD} was in the capture but gave no usable row (4 played from memory). "
                       "No comparison.")


def test_one_capture_read_twice_counts_each_row_once_and_says_how_many_it_dropped(tmp_path, capsys):
    # 20 rows each: short of a verdict. Counted twice they would pass 30 and name a winner.
    rows = [line(STD, 900 + i, ms=1000 * i) for i in range(20)]
    rows += [line(LITE, 300 + i, ms=1000 * i + 500) for i in range(20)]
    noise = "--------- beginning of main"
    f = tmp_path / "capture.log"
    f.write_text("\n".join([noise] + rows) + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 0
    once = capsys.readouterr().out.splitlines()
    assert once[-1] == f"too few rows to call: need 30 usable per model, have {LITE}=20, {STD}=20"

    assert c.main([str(f), str(f)]) == 0
    twice = capsys.readouterr().out.splitlines()
    assert twice[0] == ("dropped 40 duplicate lines: the same row read twice "
                        "(clear the log after each dump)")
    assert twice[1:] == once

    # Repeats inside one file (an uncleared log dumped twice into it) are dropped too.
    g = tmp_path / "doubled.log"
    g.write_text("\n".join(rows + rows[:30]) + "\n", encoding="utf-8")
    assert c.main([str(g)]) == 0
    assert capsys.readouterr().out.splitlines() == ["dropped 30 duplicate lines: the same row read "
                                                    "twice (clear the log after each dump)"] + once


def test_a_row_with_no_threadtime_stamp_is_refused_never_counted(tmp_path, capsys):
    # `-v brief` writes no time, pid or tid: two real rows of the same numbers would read as one.
    brief = "I/LIVE_LATENCY( 1234): " + line(STD, 700).split("LIVE_LATENCY: ", 1)[1]
    f = tmp_path / "brief.log"
    f.write_text("\n".join([line(STD, 650), brief]) + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 1
    printed = capsys.readouterr().out
    assert "line 2 is a tts_first_audio row with no threadtime stamp" in printed
    assert "-v threadtime" in printed
    assert "median" not in printed
    # Other lines with no stamp (logcat's own banner) are no rows and pass.
    f.write_text("--------- beginning of main\n" + line(STD, 650) + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 0


def test_a_byte_order_mark_is_read_and_utf16_is_refused_in_words(tmp_path, capsys):
    rows = "\n".join(line(STD, 600 + i, ms=1000 * i) for i in range(3)) + "\n"
    bom = tmp_path / "bom.log"
    bom.write_text(rows, encoding="utf-8-sig")
    assert c.main([str(bom)]) == 0
    assert capsys.readouterr().out.startswith(f"{STD}: voice_ms n=3 ")
    wide = tmp_path / "wide.log"
    wide.write_text(rows, encoding="utf-16")
    assert c.main([str(wide)]) == 1
    printed = capsys.readouterr().out
    assert "is UTF-16" in printed and "Save it as UTF-8" in printed
    assert "no usable" not in printed
