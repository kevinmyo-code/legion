"""`tools/tts_first_audio_check.py` compares the cloud voice's models from a logcat capture.

    python -m pytest tools/tests/test_tts_first_audio_check.py -p no:cacheprovider
"""

from __future__ import annotations

import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import tts_first_audio_check as c  # noqa: E402

LITE = "gemini-3.8-flash-lite-tts"
STD = "gemini-3.8-flash-tts"


def line(model, voice, played=None, fallback="none", text="2400"):
    p = "none" if played is None else str(played)
    v = "none" if voice is None else str(voice)
    return (f"12-04 18:31:55.123  1234  5678 I LIVE_LATENCY: tts_first_audio model={model} "
            f"fallback={fallback} text_ms={text} sent_ms=2460 byte_ms=3100 played_ms={p} "
            f"voice_ms={v} chars=31")


def test_median_and_p90_per_model_from_real_logcat_lines():
    lines = [line(STD, v, v + 2500) for v in range(600, 700, 10)]
    lines += [line(LITE, v, v + 2500) for v in range(400, 500, 10)]
    lines += ["12-04 18:31:55.000 I LIVE_LATENCY: eot_reply_ms=3100"]
    rows, left = c.parse(lines)
    out = c.report(rows, left)
    assert out[0] == (f"{LITE}: voice_ms n=10 median=445 p90=480; "
                      "played_ms n=10 median=2945 p90=2980  (fewer than 30: too few to call)")
    assert out[1].startswith(f"{STD}: voice_ms n=10 median=645 p90=680")
    assert out[-1] == f"median voice_ms {LITE} minus {STD}: -200 ms, {LITE} is sooner"


def test_fallbacks_and_lines_from_memory_are_left_out_and_counted():
    lines = [
        line(STD, 700, fallback="model_http_404"),
        line(STD, 650, fallback="voice"),
        line(LITE, None),
        line(LITE, 3, text="none"),
        line(LITE, 450, played=None),
    ]
    rows, left = c.parse(lines)
    assert [(r.model, r.voice_ms, r.played_ms) for r in rows] == [(LITE, 450, None)]
    assert left == {"fallback": 2, "no_model_text": 2}
    out = c.report(rows, left)
    assert out[0].endswith("played_ms n=0  (fewer than 30: too few to call)")
    assert out[1] == "left out: fallback=2, no_model_text=2"


def test_a_gap_inside_the_spread_is_no_difference():
    rows, left = c.parse([line(STD, 650)] * 30 + [line(LITE, 610)] * 30)
    out = c.report(rows, left)
    assert "too few" not in "".join(out)
    assert out[-1] == (f"median voice_ms {LITE} minus {STD}: -40 ms, "
                       "within the 60 ms spread: no difference")


def test_a_capture_with_no_usable_row_fails(tmp_path, capsys):
    f = tmp_path / "capture.log"
    f.write_text(line(STD, 700, fallback="model_language") + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 1
    assert "no usable tts_first_audio row" in capsys.readouterr().out
    f.write_text(line(STD, 700) + "\n", encoding="utf-8")
    assert c.main([str(f)]) == 0
