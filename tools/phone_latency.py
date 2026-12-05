r"""Latency mode for `tools/phone_voice_test.py` (phone voice plan U0): the same SAPI clips
through the test door, every LIVE_* line kept raw, and one table per case, so each later change is
measured the same way.

    python tools/phone_voice_test.py latency --cases t3,t4,t6 --reps 8
    python tools/phone_voice_test.py latency --cases t3,t4,friday --reps 8 --ab router_reads
    python tools/phone_voice_test.py latency --cases w1 --reps 8 --allow-writes
    python tools/phone_voice_test.py latency-table RAW.log [RAW.log ...]

Per rep, every case opens a TEST conversation, feeds its clips one turn at a time, waits for each
reply, and ends the conversation. `--ab <switch>` runs each case once with the switch on and once
off in every rep, the order flipped on odd reps (on-off, off-on), and puts the switch back to on at
the end. Writes are refused by the phone unless `--allow-writes` (only the w1 case writes: it adds
a line to the checklist named Scratch and removes it again; make that checklist once by hand).

Clips: `lat_<key>.wav`, 16 kHz mono, 300 ms of silence before and 1 s after the words, made once
with Windows' own voice (System.Speech, the 12-04 clips' voice) and kept under
`~/.legion/voice-eval/latency-clips/`; a clip already in `latency-1204-clips/` is used as it is.
The raw log goes to `~/.legion/voice-eval/latency-phone-<stamp>.log` (real data: outside the repo)
and is tabled at the end.

Table columns, medians over the case's runs, ms from the phone's end-of-turn decision: first
sound, first text handed to the voice, answer audio in hand, transcript in hand, the end-of-turn
wait; then each run's rounds and round-1 first part, the router rule, round 1's part kinds, and
clips said before the answer. A multi-turn case is tabled on its last turn, and its first as
`<case>_first`.
Tests: python -m pytest tools/tests/test_phone_latency.py -p no:cacheprovider
"""

from __future__ import annotations

import datetime
import re
import statistics
import subprocess
import sys
import threading
import time
import wave
from collections import Counter
from pathlib import Path

EVAL = Path.home() / ".legion" / "voice-eval"
CLIPS = EVAL / "latency-clips"
OLD_CLIPS = EVAL / "latency-1204-clips"
TAGS = (
    "LIVE_AUDIT", "LIVE_LATENCY", "LIVE_TEST", "LIVE_TURN", "LIVE_FOLLOWUP", "LIVE_BARGE_IN",
    "LIVE_TOOL_CANCEL",
)
SWITCHES = ("router_reads",)

# What each clip says. t1-t6 and t2b are the 12-04 clips.
CLIP_TEXT = {
    "t1": "What time is it?",
    "t2": "How's it going? Tell me something interesting about octopuses.",
    "t2b": "How's it going, tell me something interesting about octopuses.",
    "t3": "What's on my calendar tomorrow?",
    "t4": "What's on my grocery list?",
    "t5": "Add chicken wings, peanut butter and eggs to my grocery list.",
    "t6": "And the day after?",
    "moon": "How far away is the moon?",
    "duetoday": "What's due today?",
    "duetomorrow": "What's due tomorrow?",
    "reminders": "What are my reminders?",
    "friday": "What do I have Friday?",
    "andtomorrow": "And tomorrow?",
    "w1add": "Add oat milk to my scratch list.",
    "w1remove": "Remove oat milk from my scratch list.",
}
# Case id to the clips said in it, in order. Ids carry no underscore: the run id is split on them.
CASES = {
    "t1": ["t1"], "t2": ["t2"], "t2b": ["t2b"], "t3": ["t3"], "t4": ["t4"], "t5": ["t5"],
    "t6": ["t3", "t6"], "moon": ["moon"], "duetoday": ["duetoday"], "duetomorrow": ["duetomorrow"],
    "reminders": ["reminders"],
    "friday": ["friday"], "andtomorrow": ["t3", "andtomorrow"], "w1": ["w1add", "w1remove"],
}
WRITES = {"t5", "w1"}

# ------------------------------------------------------------------------------------- clips


def clip_path(key: str) -> Path:
    for d in (CLIPS, OLD_CLIPS):
        p = d / f"lat_{key}.wav"
        if p.exists():
            return p
    return CLIPS / f"lat_{key}.wav"


SAPI = r"""param([string]$Out, [string]$Text)
Add-Type -AssemblyName System.Speech
$s = New-Object System.Speech.Synthesis.SpeechSynthesizer
$bits = [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen
$mono = [System.Speech.AudioFormat.AudioChannel]::Mono
$fmt = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, $bits, $mono)
$s.SetOutputToWaveFile($Out, $fmt)
$s.Speak($Text)
$s.Dispose()
"""


def pad(pcm: bytes) -> bytes:
    """300 ms of silence before the words and 1 s after, as the 12-04 clips have (16 kHz)."""
    return b"\0" * 2 * 4800 + pcm + b"\0" * 2 * 16000


def make_clip(key: str) -> Path:
    """The clip for [key], made once with System.Speech (Windows only)."""
    out = clip_path(key)
    if out.exists():
        return out
    CLIPS.mkdir(parents=True, exist_ok=True)
    script = CLIPS / "sapi.ps1"
    script.write_text(SAPI, encoding="utf-8")
    raw = CLIPS / f"{key}_raw.wav"
    subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(script),
                    "-Out", str(raw), "-Text", CLIP_TEXT[key]], check=True)
    with wave.open(str(raw)) as w:
        if (w.getframerate(), w.getnchannels(), w.getsampwidth()) != (16000, 1, 2):
            raise SystemExit(f"clip {key}: System.Speech gave {w.getparams()}, not 16 kHz mono")
        pcm = w.readframes(w.getnframes())
    with wave.open(str(out), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(pad(pcm))
    raw.unlink()
    return out


# ------------------------------------------------------------------------------ the plan (pure)


def plan(cases: list[str], reps: int, switch: str | None) -> list[tuple[int, str, str | None]]:
    """(rep, case, switch state) in run order. With a switch each case runs on and off in every rep,
    interleaved, the order flipped on odd reps so drift falls on both sides alike."""
    runs = []
    for r in range(reps):
        for cid in cases:
            if switch is None:
                runs.append((r, cid, None))
            else:
                order = ("on", "off") if r % 2 == 0 else ("off", "on")
                runs += [(r, cid, state) for state in order]
    return runs


def run_id(side: str, cid: str, rep: int) -> str:
    return f"lat_{side}_{cid}_r{rep}"


def side_of(switch: str | None, state: str | None) -> str:
    return "phone" if switch is None else f"phone-{switch.replace('_', '')}{state}"


# ------------------------------------------------------------------------------- the log (pure)

KV = re.compile(r"(\w+)=(\"[^\"]*\"|\S+)")
LINE = re.compile(r"\S+ (\S+)\s+\d+\s+\d+ \w (\w+)\s*: (.*)")


def kv(msg: str) -> dict:
    return {k: v.strip('"') for k, v in KV.findall(msg)}


def parse(lines) -> list[dict]:
    """Cases between `#MARK ... case_begin <id>` and `case_end <id> <note>`, each a list of turns of
    (time, tag, message), a turn ending at its `turn_complete` audit line."""
    cases, cur, turn = [], None, None
    for line in lines:
        line = line.rstrip("\n")
        if line.startswith("#MARK"):
            parts = line.split()
            if len(parts) > 3 and parts[2] == "case_begin":
                cur, turn = {"id": parts[3], "turns": [], "note": None}, {"lines": []}
            elif len(parts) > 3 and parts[2] == "case_end" and cur:
                cur["note"] = " ".join(parts[4:])
                cases.append(cur)
                cur = None
            continue
        if cur is None:
            continue
        m = LINE.match(line)
        if not m:
            continue
        t, tag, msg = m.groups()
        turn["lines"].append((t, tag, msg))
        if tag == "LIVE_AUDIT" and msg.startswith("turn_complete"):
            cur["turns"].append(turn)
            turn = {"lines": []}
    return cases


def summarize(turn: dict) -> dict | None:
    """One turn's numbers. A turn starts at its `eot_source=` line (one split by a pause holds two;
    the last counts). Lines a build did not log yet are simply absent."""
    d = None
    last_eot = None
    for _, tag, msg in turn["lines"]:
        f = kv(msg)
        if msg.startswith("eot_source="):
            d = {"fillers": [], "llm_first": [], "tools": [], "rounds_seen": [],
                 "eot_wait": last_eot}
            continue
        if msg.startswith("eot_ms="):
            last_eot = int(f["eot_ms"])
        if d is None:
            continue
        if tag == "LIVE_AUDIT" and msg.startswith("user final=true"):
            d["said"] = f.get("text")
        elif tag == "LIVE_AUDIT" and msg.startswith("tool_call"):
            action = re.search(r'"action":"(\w+)"', msg)
            d["tools"].append(f.get("name", "") + (":" + action.group(1) if action else ""))
        elif msg.startswith("eot_ms="):
            d["eot_wait"] = int(f["eot_ms"])
        elif msg.startswith("first_sound_ms=") and "handed_ms" in msg:
            d["first_heard"] = f["first_sound_ms"]
        elif msg.startswith("stt_final_ms="):
            d["stt_final"] = int(f["stt_final_ms"])
            d["stt_spec"] = f.get("stt_spec", "false")
            d["spec_miss"] = f.get("stt_spec_miss")
        elif msg.startswith("llm_first_ms="):
            d["llm_first"].append(int(f["llm_first_ms"]))
        elif msg.startswith("llm_round "):
            d["rounds_seen"].append(f)
        elif msg.startswith("llm_usage"):
            d["rounds"] = int(f["rounds"])
        elif msg.startswith("router_read "):
            d["router"] = f.get("rule") if f.get("rule") != "none" else f"none:{f.get('why')}"
        elif msg.startswith("turn_agenda "):
            d["agenda"] = int(f["chars"])
        elif tag == "LIVE_LATENCY" and msg.startswith("backchannel at_ms="):
            d["fillers"].append(f"ack@{f['at_ms']}")
        elif tag == "LIVE_LATENCY" and msg.startswith("filler kind="):
            d["fillers"].append(f"{f['kind']}@{f['at_ms']}")
        elif msg.startswith("eot_reply_ms="):
            d["eot_reply"] = int(f["eot_reply_ms"])
        elif msg.startswith("answer_hold_ms="):
            d["hold"] = int(f["answer_hold_ms"])
        elif msg.startswith("gap_max_ms="):
            d["first_text"] = f.get("first_sentence_at_ms")
    return d


def case_of(run: str) -> tuple[str, str]:
    """(side, case) from a run id `lat_<side>_<case>_r<n>`."""
    parts = run.split("_")
    return parts[1], parts[2]


def rows(cases: list[dict]) -> dict:
    """(case, side) to each run's summary of its last turn; a multi-turn case's first turn is
    `<case>_first`."""
    out: dict = {}
    for c in cases:
        side, cid = case_of(c["id"])
        ts = [s for s in (summarize(t) for t in c["turns"]) if s]
        if not ts:
            continue
        out.setdefault((cid, side), []).append(ts[-1])
        if len(ts) > 1:
            out.setdefault((cid + "_first", side), []).append(ts[0])
    return out


def _med(xs) -> int | str:
    xs = [int(x) for x in xs if x not in (None, "none")]
    return int(statistics.median(xs)) if xs else "-"


def _answer_audio(x: dict):
    return x["eot_reply"] + x.get("hold", 0) if "eot_reply" in x else None


def _before_answer(x: dict) -> int:
    """Clips said before the answer audio was in hand."""
    end = _answer_audio(x)
    at = [int(f.split("@")[1]) for f in x["fillers"] if f.split("@")[1].lstrip("-").isdigit()]
    return sum(1 for a in at if end is None or a < end)


def _round_one_parts(x: dict) -> str:
    return next((r.get("parts") for r in x["rounds_seen"] if r.get("round") == "1"), "-")


def table(by_case: dict) -> list[str]:
    head = ("case | side | n | first_heard | first_text | answer_audio | stt_final | eot_wait | "
            "rounds | llm_first r1 | router | r1 parts | clips before answer")
    lines = [head]
    for (cid, side) in sorted(by_case):
        v = by_case[(cid, side)]
        parts = Counter(_round_one_parts(x) for x in v)
        routers = Counter(x.get("router", "-") for x in v)
        lines.append(" | ".join(str(c) for c in (
            cid, side, len(v),
            _med(x.get("first_heard") for x in v),
            _med(x.get("first_text") for x in v),
            _med(_answer_audio(x) for x in v),
            _med(x.get("stt_final") for x in v),
            _med(x.get("eot_wait") for x in v),
            [x.get("rounds") for x in v],
            [x["llm_first"][0] if x["llm_first"] else None for x in v],
            ",".join(f"{k}x{n}" for k, n in routers.most_common()),
            ",".join(f"{k}x{n}" for k, n in parts.most_common()),
            [_before_answer(x) for x in v],
        )))
    return lines


def table_files(paths: list[Path]) -> list[str]:
    cases = []
    for p in paths:
        with open(p, encoding="utf-8") as fh:
            cases += parse(fh)
    return table(rows(cases))


# ------------------------------------------------------------------------------------- the run


def run(a, pvt) -> int:
    """`latency`: [pvt] is phone_voice_test (its Phone, preflight and turn wait)."""
    cases = [c.strip() for c in a.cases.split(",") if c.strip()]
    unknown = [c for c in cases if c not in CASES]
    if unknown:
        raise SystemExit(f"unknown cases {unknown}; known: {sorted(CASES)}")
    writes = [c for c in cases if c in WRITES]
    if writes and not a.allow_writes:
        print(f"note: {writes} write; the phone refuses them in test mode without --allow-writes")
    if a.ab and a.ab not in SWITCHES:
        raise SystemExit(f"--ab takes one of {SWITCHES}")
    adb = pvt.adbmod.Adb(serial=None)
    _, out = adb.run(["devices", "-l"], device=False)
    adb.serial = pvt.pick_device(pvt.adbmod.parse_devices(out), a.serial)
    phone = pvt.Phone(adb)
    pvt.preflight(phone, a.wait_real)
    if phone.status().get("conversation") == "test":
        phone.call("end")
        pvt.wait_closed(phone)
    keys = sorted({k for c in cases for k in CASES[c]})
    for k in keys:
        if not phone.push(make_clip(k), f"lat_{k}.wav"):
            raise SystemExit(f"could not push clip {k}")
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    EVAL.mkdir(parents=True, exist_ok=True)
    raw = EVAL / f"latency-phone-{stamp}.log"
    since = phone.now_stamp()
    cmd = [adb.exe, "-s", adb.serial, "logcat", "-v", "threadtime", "-T", since, "-s"]
    cmd += [f"{t}:I" for t in TAGS]
    fh = open(raw, "w", encoding="utf-8")
    lock = threading.Lock()
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

    def write(line: str):
        with lock:
            fh.write(line + "\n")
            fh.flush()

    def read():
        for b in proc.stdout:
            write(b.decode("utf-8", "replace").rstrip("\r\n"))

    threading.Thread(target=read, daemon=True).start()

    def mark(s: str):
        write(f"#MARK {datetime.datetime.now().isoformat()} {s}")

    current = None
    try:
        for rep, cid, state in plan(cases, a.reps, a.ab):
            if a.ab and state != current:
                got = phone.call(a.ab, state)
                if got.get(a.ab) is not (state == "on"):
                    raise SystemExit(f"{a.ab} {state}: the phone said {got}")
                current = state
            tid = run_id(side_of(a.ab, state), cid, rep)
            mark(f"case_begin {tid}")
            note = "ok"
            for key in CASES[cid]:
                before = phone.status()
                if before.get("conversation") == "real":
                    note = "real_conversation"
                    break
                writes = bool(a.allow_writes and cid in WRITES)
                res = phone.call("audio", f"lat_{key}.wav", id=tid, writes=writes)
                if not res.get("ok"):
                    note = f"refused_{res.get('error')}"
                    break
                why, _ = pvt.wait_turn(phone, before, a.turn_timeout)
                mark(f"turn_done {tid} {key} {why}")
                if why not in ("answered", "quiet"):
                    note = why
                    break
            phone.call("end")
            pvt.wait_closed(phone)
            time.sleep(2.0)  # the last lines reach logcat
            mark(f"case_end {tid} {note}")
            print(tid, note, flush=True)
            if note == "real_conversation":
                raise SystemExit("a real conversation started; stopping")
            time.sleep(3.0)
    finally:
        try:
            phone.call("end")
            if a.ab:
                phone.call(a.ab, "on")
        finally:
            time.sleep(1.5)
            proc.terminate()
            fh.close()
            print("raw log (real data, outside the repo):", raw)
    print("\n".join(table_files([raw])))
    return 0


def add_parsers(sub) -> None:
    r = sub.add_parser("latency", help="time the phone's turns on fixed clips (plan U0)")
    r.add_argument("--cases", default="t1,t2b,t3,t4,t5,t6", help=f"comma list of {sorted(CASES)}")
    r.add_argument("--reps", type=int, default=8)
    r.add_argument("--ab", help=f"interleave a switch on and off: one of {SWITCHES}")
    r.add_argument("--allow-writes", action="store_true",
                   help="the write cases' writes really happen (real data)")
    r.add_argument("--turn-timeout", type=float, default=75)
    r.add_argument("--wait-real", type=float, default=600)
    t = sub.add_parser("latency-table", help="table saved latency raw logs")
    t.add_argument("logs", nargs="+")


def main(a, pvt) -> int:
    if a.cmd == "latency-table":
        print("\n".join(table_files([Path(p) for p in a.logs])))
        return 0
    return run(a, pvt)


if __name__ == "__main__":
    print("run it as: python tools/phone_voice_test.py latency ...", file=sys.stderr)
    sys.exit(2)
