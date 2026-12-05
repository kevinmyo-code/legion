"""Prove from one logcat capture whether the phone transcribed his words while he spoke.

The cloud voice's streaming transcriber (StreamingGeminiStt.kt) writes one LIVE_LATENCY line per
utterance. Every time is ms relative to the phone's own end of turn (negative: before it), `na`
when the utterance never reached that mark:

    stt_stream id=<n> open_ms=<n> setup_ms=<n> first_sent_ms=<n> last_sent_ms=<n>
        end_sent_ms=<n> final_ms=<n> span_ms=<n> audio_ms=<n> sent_before_end_pct=<n>
        finals=<n> interim=<0|1> usage=<last|sum|none> fallback=<0|1> reason=<token|->
        batch_ms=<n|na> setup=<vocabulary|plain|na> noise=<n>

More lines say why a conversation did not stream at all:

    spec_config ... stream_stt=<on|off|languages>        once per conversation
    stt_stream_skip id=<n> reason=languages              per cloud turn sent whole because he
                                                         speaks more than English
    stt_stream_off reason=<token> off_s=<n>              the breaker turned streaming off
    stt_stream_skip id=<n> reason=<token> retry_in_s=<n> once a conversation while it is off
    stt_stream_plain id=<n> for_s=<n>                    the setup was refused with
                                                         customVocabulary and taken without it

Prints one row per utterance, the medians of final_ms, open_ms and setup_ms, and the fallbacks
counted by reason. Exits 1 when the capture proves nothing or shows a turn that did not stream:

- an utterance of 1 s or more that sent under half its audio before the end of turn, sent its first
  frame at or after the end (first_sent_ms >= 0), or sent its frames over less than half the
  audio's length (span_ms < audio_ms / 2: a burst, not a stream);
- an utterance of any length the service refused (setup_refused, auth, quota, bad request);
- any stt_stream_off line, or a stt_stream_skip for any reason but languages;
- no stt_stream line at all, or none that streamed to a final (fallback=0 with finals >= 1);
- a cloud conversation with stream_stt=on and no stt_stream line after it.

    adb logcat -d -s LIVE_LATENCY > capture.txt
    python tools/stt_stream_check.py capture.txt
"""

from __future__ import annotations

import re
import statistics
import sys
from collections import Counter
from pathlib import Path

FIELD = re.compile(r"(\w+)=(\S+)")
MIN_AUDIO_MS = 1000
MIN_SENT_PCT = 50
REFUSED = {"setup_refused", "server_error_auth", "server_error_quota", "server_error_bad_request"}
COLUMNS = (
    "id", "open_ms", "setup_ms", "first_sent_ms", "end_sent_ms", "final_ms", "audio_ms",
    "sent_before_end_pct", "fallback", "reason", "batch_ms", "setup",
)


def fields(line: str, marker: str) -> dict[str, str] | None:
    """The key=value fields after [marker] on a log line, or None when the marker is absent."""
    at = line.find(marker)
    if at < 0:
        return None
    return dict(FIELD.findall(line[at + len(marker):]))


def number(value: str | None) -> int | None:
    try:
        return int(value) if value is not None else None
    except ValueError:
        return None


def median(values: list[int]) -> str:
    return str(int(statistics.median(values))) if values else "na"


def not_streamed(row: dict[str, str]) -> bool:
    if row.get("reason") in REFUSED:
        return True
    audio = number(row.get("audio_ms"))
    if audio is None or audio < MIN_AUDIO_MS:
        return False
    keys = ("sent_before_end_pct", "first_sent_ms", "span_ms")
    pct, first, span = (number(row.get(k)) for k in keys)
    if pct is None or first is None or span is None:
        return True
    return pct < MIN_SENT_PCT or first >= 0 or span < audio / 2


def streamed_to_final(row: dict[str, str]) -> bool:
    return row.get("fallback") == "0" and (number(row.get("finals")) or 0) >= 1


def check(lines: list[str]) -> tuple[list[str], int]:
    """(report lines, exit code)."""
    rows, configs, skips, offs = [], [], Counter(), []
    # Cloud conversations with streaming on, each with the count of stt_stream lines after it.
    on_cloud: list[int] = []
    for line in lines:
        if (row := fields(line, "stt_stream ")) is not None:
            rows.append(row)
            if on_cloud and on_cloud[-1] >= 0:
                on_cloud[-1] += 1
        elif (skip := fields(line, "stt_stream_skip ")) is not None:
            skips[skip.get("reason", "?")] += 1
        elif (off := fields(line, "stt_stream_off ")) is not None:
            offs.append(off.get("reason", "?"))
        elif (config := fields(line, "spec_config ")) is not None and "stream_stt" in config:
            configs.append(config["stream_stt"])
            if config["stream_stt"] == "on" and config.get("backend") == "cloud":
                on_cloud.append(0)
            else:
                # Another backend, or streaming off: its lines are not counted.
                on_cloud.append(-1)
    out = ["\t".join(COLUMNS)]
    out += ["\t".join(row.get(c, "na") for c in COLUMNS) for row in rows]
    for name in ("final_ms", "open_ms", "setup_ms"):
        values = [n for row in rows if (n := number(row.get(name))) is not None]
        out.append(f"median {name}: {median(values)} (n={len(values)})")
    fallbacks = Counter(row.get("reason", "?") for row in rows if row.get("fallback") == "1")
    out.append(f"fallbacks: {sum(fallbacks.values())} of {len(rows)}")
    out += [f"  {reason}: {n}" for reason, n in fallbacks.most_common()]
    if configs:
        out.append("conversations: " + ", ".join(f"{k}={n}" for k, n in Counter(configs).items()))
    out += [f"skipped (not streamed): {reason}={n}" for reason, n in skips.items()]
    bad = [row for row in rows if not_streamed(row)]
    for row in bad:
        out.append(
            f"NOT STREAMED: id={row.get('id')} audio_ms={row.get('audio_ms')} "
            f"sent_before_end_pct={row.get('sent_before_end_pct')} "
            f"first_sent_ms={row.get('first_sent_ms')} span_ms={row.get('span_ms')} "
            f"reason={row.get('reason')}"
        )
    off = offs + [f"skip {reason}" for reason in skips if reason != "languages"]
    out += [f"STREAMING OFF: {reason}" for reason in off]
    unproven = bool(rows) and not any(streamed_to_final(row) for row in rows)
    if unproven:
        out.append("NOT PROVEN: no utterance streamed to a final (fallback=0, finals >= 1)")
    silent = sum(1 for n in on_cloud if n == 0)
    if silent:
        out.append(
            f"NOT PROVEN: {silent} cloud conversation(s) with stream_stt=on have no stt_stream line"
        )
    if not rows:
        out.append("NOT PROVEN: no stt_stream line in the capture")
    return out, 1 if bad or off or unproven or silent or not rows else 0


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__)
        return 2
    report, code = check(Path(argv[1]).read_text(encoding="utf-8", errors="replace").splitlines())
    print("\n".join(report))
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv))
