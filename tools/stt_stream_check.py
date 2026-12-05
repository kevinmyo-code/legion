"""Prove from one logcat capture whether the phone transcribed his words while he spoke.

The cloud voice's streaming transcriber (StreamingGeminiStt.kt) writes one LIVE_LATENCY line per
utterance. Every time is ms relative to the phone's own end of turn (negative: before it), `na`
when the utterance never reached that mark:

    stt_stream id=<n> open_ms=<n> setup_ms=<n> first_sent_ms=<n> last_sent_ms=<n>
        end_sent_ms=<n> final_ms=<n> span_ms=<n> audio_ms=<n> sent_before_end_pct=<n>
        finals=<n> interim=<0|1> usage=<last|sum|none> fallback=<0|1> reason=<token|->
        batch_ms=<n|na>

Two more lines say why a conversation did not stream at all:

    spec_config ... stream_stt=<on|off|languages>        once per conversation
    stt_stream_skip id=<n> reason=languages              per cloud turn sent whole because he
                                                         speaks more than English

Prints one row per utterance, the medians of final_ms, open_ms and setup_ms, and the fallbacks
counted by reason. Exits 1 when any utterance of 1 s or more sent under half its audio before the
end of turn: that utterance was not streamed, whatever else the line says.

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
COLUMNS = (
    "id", "open_ms", "setup_ms", "first_sent_ms", "end_sent_ms", "final_ms", "audio_ms",
    "sent_before_end_pct", "fallback", "reason", "batch_ms",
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
    audio, pct = number(row.get("audio_ms")), number(row.get("sent_before_end_pct"))
    return audio is not None and audio >= MIN_AUDIO_MS and (pct is None or pct < MIN_SENT_PCT)


def check(lines: list[str]) -> tuple[list[str], int]:
    """(report lines, exit code)."""
    rows, configs, skips = [], [], Counter()
    for line in lines:
        if (row := fields(line, "stt_stream ")) is not None:
            rows.append(row)
        elif (skip := fields(line, "stt_stream_skip ")) is not None:
            skips[skip.get("reason", "?")] += 1
        elif (config := fields(line, "spec_config ")) is not None and "stream_stt" in config:
            configs.append(config["stream_stt"])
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
            f"sent_before_end_pct={row.get('sent_before_end_pct')}"
        )
    return out, 1 if bad else 0


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__)
        return 2
    report, code = check(Path(argv[1]).read_text(encoding="utf-8", errors="replace").splitlines())
    print("\n".join(report))
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv))
