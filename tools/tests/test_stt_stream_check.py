"""`tools/stt_stream_check.py`: the per-utterance line the phone writes, and the not-streamed exit.
Invented lines only. Run from the repo root:

    python -m pytest tools/tests/test_stt_stream_check.py -p no:cacheprovider
"""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "stt_stream_check_under_test", TOOLS / "stt_stream_check.py"
)
sc = importlib.util.module_from_spec(spec)
sys.modules["stt_stream_check_under_test"] = sc
spec.loader.exec_module(sc)

PREFIX = "12-04 10:00:00.000  4242  4300 I LIVE_LATENCY: "

STREAMED = PREFIX + (
    "stt_stream id=1 open_ms=-2400 setup_ms=-2100 first_sent_ms=-2100 last_sent_ms=-800 "
    "end_sent_ms=2 final_ms=310 span_ms=1300 audio_ms=2400 sent_before_end_pct=100 finals=1 "
    "interim=1 usage=last fallback=0 reason=- batch_ms=na"
)
WHOLE_CLIP = PREFIX + (
    "stt_stream id=3 open_ms=-2400 setup_ms=-2100 first_sent_ms=5 last_sent_ms=6 end_sent_ms=7 "
    "final_ms=600 span_ms=1 audio_ms=2400 sent_before_end_pct=0 finals=1 interim=0 usage=none "
    "fallback=0 reason=- batch_ms=na"
)
FALLBACK = PREFIX + (
    "stt_stream id=5 open_ms=-1500 setup_ms=-1200 first_sent_ms=-1200 last_sent_ms=-100 "
    "end_sent_ms=1 final_ms=3400 span_ms=1100 audio_ms=1500 sent_before_end_pct=100 finals=0 "
    "interim=0 usage=none fallback=1 reason=final_timeout batch_ms=900"
)


def test_a_streamed_utterance_passes():
    report, code = sc.check([STREAMED])
    assert code == 0
    assert any(line.startswith("1\t-2400\t-2100") for line in report)
    assert "median final_ms: 310 (n=1)" in report


def test_a_whole_clip_sent_at_the_end_fails():
    report, code = sc.check([STREAMED, WHOLE_CLIP])
    assert code == 1
    assert any(line.startswith("NOT STREAMED: id=3") for line in report)


def test_fallbacks_are_counted_by_reason():
    report, code = sc.check([STREAMED, FALLBACK, "unrelated line"])
    assert code == 0
    assert "fallbacks: 1 of 2" in report
    assert "  final_timeout: 1" in report


def test_a_conversation_kept_whole_for_his_languages_says_so_and_proves_nothing():
    lines = [
        PREFIX + "spec_config on=true backend=cloud maybe_end=false stream_stt=languages",
        PREFIX + "stt_stream_skip id=1 reason=languages",
    ]
    report, code = sc.check(lines)
    assert code == 1
    assert "conversations: languages=1" in report
    assert "skipped (not streamed): languages=1" in report


def test_an_empty_capture_proves_nothing():
    report, code = sc.check([])
    assert code == 1
    assert "NOT PROVEN: no stt_stream line in the capture" in report


def test_a_cloud_conversation_streaming_on_with_no_lines_fails():
    on = PREFIX + "spec_config on=true backend=cloud maybe_end=false stream_stt=on"
    laptop = PREFIX + "spec_config on=true backend=laptop maybe_end=true stream_stt=on"
    report, code = sc.check([STREAMED, on])
    assert code == 1
    assert any(line.startswith("NOT PROVEN: 1 cloud conversation") for line in report)
    # A laptop conversation writes no stt_stream line, and that is not a failure.
    assert sc.check([on, STREAMED, laptop])[1] == 0
    assert sc.check([laptop, STREAMED])[1] == 0


def test_frames_sent_only_after_the_end_fail_whatever_the_percent_says():
    late = STREAMED.replace("first_sent_ms=-2100", "first_sent_ms=3")
    late = late.replace("span_ms=1300", "span_ms=1")
    report, code = sc.check([late])
    assert code == 1
    assert any(line.startswith("NOT STREAMED: id=1") for line in report)
    burst = STREAMED.replace("span_ms=1300", "span_ms=0")
    assert sc.check([burst])[1] == 1


def test_frames_sent_over_less_than_half_the_audio_are_a_burst_not_a_stream():
    # 2 ms of sending for 3200 ms of audio: every frame went out at about one instant.
    burst = STREAMED.replace("span_ms=1300", "span_ms=2").replace("audio_ms=2400", "audio_ms=3200")
    report, code = sc.check([burst])
    assert code == 1
    assert any(line.startswith("NOT STREAMED: id=1") for line in report)
    # Half the audio's length exactly is enough.
    assert sc.check([STREAMED.replace("span_ms=1300", "span_ms=1200")])[1] == 0


def test_a_breaker_trip_fails_the_capture_even_beside_a_streamed_turn():
    off = PREFIX + "stt_stream_off reason=final_timeout off_s=3600"
    report, code = sc.check([STREAMED, FALLBACK, off])
    assert code == 1
    assert "STREAMING OFF: final_timeout" in report
    skip = PREFIX + "stt_stream_skip id=1 reason=server_error_auth retry_in_s=3412"
    report, code = sc.check([STREAMED, skip])
    assert code == 1
    assert "STREAMING OFF: skip server_error_auth" in report


def test_every_turn_falling_back_proves_nothing():
    report, code = sc.check([FALLBACK, FALLBACK.replace("id=5", "id=7")])
    assert code == 1
    assert "NOT PROVEN: no utterance streamed to a final (fallback=0, finals >= 1)" in report
    # A turn too short to send is fallback=0 with no final: it proves nothing either.
    short = STREAMED.replace("finals=1", "finals=0").replace("reason=-", "reason=too_short")
    assert sc.check([short.replace("audio_ms=2400", "audio_ms=150")])[1] == 1


def test_a_refused_setup_fails_whatever_the_turn_length():
    refused = PREFIX + (
        "stt_stream id=9 open_ms=-600 setup_ms=na first_sent_ms=na last_sent_ms=na end_sent_ms=na "
        "final_ms=0 span_ms=na audio_ms=600 sent_before_end_pct=0 finals=0 interim=0 usage=none "
        "fallback=1 reason=setup_refused batch_ms=700 setup=na noise=0"
    )
    report, code = sc.check([STREAMED, refused])
    assert code == 1
    assert any(line.startswith("NOT STREAMED: id=9") for line in report)
