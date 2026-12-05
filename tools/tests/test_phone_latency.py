"""`tools/phone_latency.py` without a phone: the run order, the run ids, and an invented raw log
tabled end to end, old lines (12-04, before U0) and new ones (`llm_round`, `router_read`,
`stt_spec_miss`).

    python -m pytest tools/tests/test_phone_latency.py -p no:cacheprovider
"""

from __future__ import annotations

import importlib.util
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("lat_under_test", TOOLS / "phone_latency.py")
lat = importlib.util.module_from_spec(spec)
sys.modules["lat_under_test"] = lat
spec.loader.exec_module(lat)


def test_every_case_names_known_clips_and_ids_split_cleanly():
    for cid, keys in lat.CASES.items():
        assert "_" not in cid
        assert all(k in lat.CLIP_TEXT for k in keys)
        side, case = lat.case_of(lat.run_id(lat.side_of("router_reads", "off"), cid, 3))
        assert (side, case) == ("phone-routerreadsoff", cid)


def test_ab_runs_each_case_on_and_off_every_rep_with_the_order_flipped():
    runs = lat.plan(["t3", "t4"], 2, "router_reads")
    assert runs == [
        (0, "t3", "on"), (0, "t3", "off"), (0, "t4", "on"), (0, "t4", "off"),
        (1, "t3", "off"), (1, "t3", "on"), (1, "t4", "off"), (1, "t4", "on"),
    ]
    assert lat.plan(["t1"], 2, None) == [(0, "t1", None), (1, "t1", None)]


def test_a_clip_is_padded_like_the_1204_clips():
    words = b"\x01\x00" * 10
    out = lat.pad(words)
    assert out.startswith(b"\0" * 9600) and out.endswith(b"\0" * 32000) and words in out


def line(t: str, tag: str, msg: str) -> str:
    return f"12-04 18:32:{t} 18661 30769 I {tag}: {msg}"


OLD_TURN = [
    line("00.100", "LIVE_LATENCY", "eot_ms=320"),
    line("00.101", "LIVE_LATENCY", "eot_source=phone eot_silence_ms=300"),
    line("00.150", "LIVE_LATENCY", "backchannel at_ms=50 clip_ms=600"),
    line("01.100", "LIVE_LATENCY", "stt_final_ms=1000 stt_decode_ms=900 stt_backend=cloud"),
    line("01.101", "LIVE_AUDIT", 'user final=true text="What\'s on my calendar tomorrow?"'),
    line("02.100", "LIVE_LATENCY", "llm_first_ms=1100 round=1"),
    line("02.200", "LIVE_AUDIT",
         'tool_call id=c1 name=day async=false args={"action":"read_calendar","from":"tomorrow"}'),
    line("02.300", "LIVE_LATENCY", "filler kind=wait at_ms=2100"),
    line("03.000", "LIVE_LATENCY", "llm_first_ms=800 round=2"),
    line("03.010", "LIVE_LATENCY", "llm_usage model=m prompt=15000 cached=0 output=60 rounds=2"),
    line("04.000", "LIVE_LATENCY", "eot_reply_ms=4000"),
    line("04.001", "LIVE_LATENCY", "gap_max_ms=1500 first_sentence_at_ms=3400 tts_first_ms=600"),
    line("04.002", "LIVE_LATENCY",
         "first_sound_ms=100 handed_ms=90 first_sound_after_speech_ms=400 kind=ack skip=-"),
    line("04.100", "LIVE_AUDIT", "turn_complete"),
]

NEW_TURN = [
    line("10.100", "LIVE_LATENCY", "eot_ms=320"),
    line("10.101", "LIVE_LATENCY", "eot_source=phone eot_silence_ms=300"),
    line("10.200", "LIVE_LATENCY", "stt_final_ms=900 stt_backend=cloud stt_spec_miss=none_started"),
    line("10.201", "LIVE_LATENCY", "turn_agenda chars=0 test=true"),
    line("10.300", "LIVE_LATENCY", "llm_round round=1 parts=text*4 first_event_ms=700 "
         "first_part_ms=710 end_ms=900 dispatch_ms=-1"),
    line("10.301", "LIVE_LATENCY", "llm_first_ms=710 round=1"),
    line("10.302", "LIVE_LATENCY", "llm_usage model=m prompt=15000 cached=0 output=60 rounds=1"),
    line("10.303", "LIVE_LATENCY", "router_read rule=day read=day:read_calendar ms=70 ok=true "
         "seeded=true refused=false model_called=none"),
    line("11.000", "LIVE_LATENCY", "eot_reply_ms=2100"),
    line("11.001", "LIVE_LATENCY", "gap_max_ms=900 first_sentence_at_ms=1500 tts_first_ms=600"),
    line("11.100", "LIVE_AUDIT", "turn_complete"),
]


def case(run: str, turns: list[list[str]]) -> list[str]:
    out = [f"#MARK 2026-12-04T18:32:00 case_begin {run}"]
    for t in turns:
        out += t
    return out + [f"#MARK 2026-12-04T18:33:00 case_end {run} ok"]


def test_old_and_new_lines_table_side_by_side():
    log = (case("lat_phone-routerreadsoff_t3_r0", [OLD_TURN])
           + case("lat_phone-routerreadson_t3_r0", [NEW_TURN])
           + case("lat_phone_t6_r0", [OLD_TURN, NEW_TURN]))
    by = lat.rows(lat.parse(log))
    off = by[("t3", "phone-routerreadsoff")][0]
    on = by[("t3", "phone-routerreadson")][0]
    assert (off["stt_final"], off["rounds"], off["llm_first"]) == (1000, 2, [1100, 800])
    assert off["tools"] == ["day:read_calendar"]
    assert off.get("router") is None and off["eot_wait"] == 320
    assert (on["router"], on["rounds"]) == ("day", 1)
    assert (on["spec_miss"], on["agenda"]) == ("none_started", 0)
    assert on["rounds_seen"][0]["parts"] == "text*4"
    # A multi-turn case: its last turn, and its first as <case>_first.
    assert by[("t6", "phone")][0]["router"] == "day"
    assert by[("t6_first", "phone")][0]["rounds"] == 2

    rows = {"/".join(r.split(" | ")[:2]): r.split(" | ") for r in lat.table(by)[1:]}
    on_row = rows["t3/phone-routerreadson"]
    # case side n first_heard first_text answer_audio stt_final eot_wait rounds r1 router
    # parts clips
    assert on_row[2:9] == ["1", "-", "1500", "2100", "900", "320", "[1]"]
    assert on_row[10:12] == ["dayx1", "text*4x1"]
    off_row = rows["t3/phone-routerreadsoff"]
    assert off_row[3:6] == ["100", "3400", "4000"] and off_row[12] == "[2]"


def test_a_skipped_router_turn_says_why():
    skipped = line("10.303", "LIVE_LATENCY", "router_read rule=none why=no_rule")
    turn = NEW_TURN[:7] + [skipped] + NEW_TURN[8:]
    by = lat.rows(lat.parse(case("lat_phone_moon_r0", [turn])))
    assert by[("moon", "phone")][0]["router"] == "none:no_rule"
