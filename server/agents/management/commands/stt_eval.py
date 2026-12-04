"""`manage.py stt_eval`: streaming speech-to-text setups compared on the same made-up clips, beside
the batch path, with real calls on the engine's own key (`agents/evals/stt/`).

    manage.py stt_eval --clips DIR --rate 16000 --variants v0,v1 --runs 2 --batch \\
        --cap-usd 0.15 --out results.json

- `--clips`: a folder of `clipNN.pcm` files (16-bit mono PCM at `--rate`; 24000 is resampled to
  16 kHz), `clipNN` spoken from `phrases.json`'s `pNN`.
- Each clip is fed as the phone feeds it (`feed.phone_feed`), then the end signal; the time is the
  end signal to the final words (`StreamResult.final_s`). `--batch` also posts the same audio the
  batch way once per run, timed from the request to the words.
- `--cap-usd` is required: before each call the spend so far plus that call's estimate must stay
  under it, or the run stops there and says so. Spend is read from the usage the service reports,
  at the engine's own prices (`agents/voice/stage.py`), or estimated when none comes.
- The key comes from the engine's own setting (`ingest.statements.gemini_key()`) and is never
  printed: a failure is printed as its type name or the session's own failure token.
- Writes no database row. `--out` gets every clip's transcript, timing and usage numbers; the
  lines are invented, so the file holds nothing private.
"""

from __future__ import annotations

import json
import statistics
import struct
import time
from pathlib import Path

from django.core.management.base import BaseCommand, CommandError

from agents.evals.stt import feed
from agents.evals.stt.score import score
from agents.voice import live_stt, speech, stage

PHRASES = Path(__file__).resolve().parents[2] / "evals" / "stt" / "phrases.json"
VARIANTS = {
    "v0": live_stt.LiveSetup(),
    "v1": live_stt.LiveSetup(instruction=speech.STT_INSTRUCTION),
    "v2": live_stt.LiveSetup(transcription_extra={"languageCodes": ["en-US"]}),
    "v3": live_stt.LiveSetup(mode="SMART"),
}
# Upper estimates for the cap, per second of audio and per call (tokens).
EST_AUDIO_TOKENS_PER_S = 40
EST_OUTPUT_TOKENS = 40
# Tests replace these.
socket_for = live_stt.LiveSocket
sleep = time.sleep


def speech_for(key: str):
    from assistant import voice_engine

    return speech.GeminiSpeech(lambda: key, stt_model=voice_engine.text_model())


def to_16k(pcm24: bytes) -> bytes:
    n = len(pcm24) // 2
    samples = struct.unpack(f"<{n}h", pcm24[: n * 2])
    out = []
    for i in range(n * 2 // 3):
        x = i * 1.5
        j = int(x)
        b = samples[min(j + 1, n - 1)]
        out.append(int(samples[j] + (b - samples[j]) * (x - j)))
    return struct.pack(f"<{len(out)}h", *out)


def _usd(prompt: int, output: int, price_in: float, price_out: float) -> float:
    return (prompt * price_in + output * price_out) / 1_000_000


def _numbers(usage: dict) -> dict:
    """A usage message's counts only (never text)."""
    out = {k: v for k, v in usage.items() if isinstance(v, int)}
    for key in ("promptTokensDetails", "responseTokensDetails", "candidatesTokensDetails"):
        details = usage.get(key)
        if isinstance(details, list):
            out[key] = [
                {"modality": d.get("modality"), "tokenCount": d.get("tokenCount")}
                for d in details
                if isinstance(d, dict)
            ]
    return out


def _pct(values: list[float], p: float):
    if not values:
        return None
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, round(p * (len(ordered) - 1)))])


class Command(BaseCommand):
    help = "Streaming speech-to-text setups vs the batch path on made-up clips (paid, capped)."

    def add_arguments(self, parser):
        parser.add_argument("--clips", required=True)
        parser.add_argument("--rate", type=int, default=16_000, choices=(16_000, 24_000))
        parser.add_argument("--variants", default="v0")
        parser.add_argument("--runs", type=int, default=1)
        parser.add_argument("--batch", action="store_true")
        parser.add_argument("--cap-usd", type=float, default=None)
        parser.add_argument("--out", default="")
        parser.add_argument("--limit", type=int, default=0, help="the first N clips only")
        parser.add_argument("--held-ms", type=int, default=feed.HELD_MS)

    def handle(self, *args, **opts):
        if opts["cap_usd"] is None or opts["cap_usd"] <= 0:
            raise CommandError("--cap-usd is required: nothing was sent.")
        names = [v.strip() for v in opts["variants"].split(",") if v.strip()]
        unknown = [n for n in names if n not in VARIANTS]
        if unknown:
            raise CommandError(f"Unknown variants {unknown}; known: {sorted(VARIANTS)}.")
        from ingest.statements import gemini_key

        key = gemini_key()
        if not key:
            raise CommandError("No Gemini key in the engine's setting: nothing was sent.")
        clips = self._clips(Path(opts["clips"]), opts["rate"], opts["limit"])
        self.cap, self.spent, self.capped = opts["cap_usd"], 0.0, False
        rows: list[dict] = []
        batch = speech_for(key) if opts["batch"] else None
        for run in range(1, opts["runs"] + 1):
            for name in names:
                for clip in clips:
                    if not self._afford(clip, live=True):
                        break
                    rows.append(self._stream(key, name, run, clip, opts["held_ms"]))
            if batch is not None:
                for clip in clips:
                    if not self._afford(clip, live=False):
                        break
                    rows.append(self._batch(batch, run, clip))
        summary = self._summary(rows)
        for line in summary:
            self.stdout.write(json.dumps(line))
        self.stdout.write(
            f"spent_usd={self.spent:.4f} cap_usd={self.cap} capped={str(self.capped).lower()}"
        )
        if opts["out"]:
            Path(opts["out"]).write_text(
                json.dumps(
                    {
                        "rows": rows,
                        "summary": summary,
                        "spent_usd": self.spent,
                        "capped": self.capped,
                    },
                    indent=1,
                ),
                encoding="utf-8",
            )

    def _clips(self, folder: Path, rate: int, limit: int) -> list[dict]:
        phrases = {p["id"]: p["text"] for p in json.loads(PHRASES.read_text(encoding="utf-8"))}
        clips = []
        for path in sorted(folder.glob("clip*.pcm")):
            pid = "p" + path.stem.removeprefix("clip")
            if pid not in phrases:
                raise CommandError(f"{path.name} has no line in phrases.json.")
            pcm = path.read_bytes()
            clips.append(
                {"id": pid, "text": phrases[pid], "pcm": pcm if rate == 16_000 else to_16k(pcm)}
            )
        if not clips:
            raise CommandError(f"No clip*.pcm in {folder}.")
        return clips[:limit] if limit else clips

    def _afford(self, clip: dict, *, live: bool) -> bool:
        seconds = (len(clip["pcm"]) / 32 + feed.TAIL_MS) / 1000
        prices = (
            (stage.PRICE_LIVE_STT_IN, stage.PRICE_LIVE_STT_OUT)
            if live
            else (stage.PRICE_TEXT_IN, stage.PRICE_TEXT_OUT)
        )
        estimate = _usd(int(seconds * EST_AUDIO_TOKENS_PER_S), EST_OUTPUT_TOKENS, *prices)
        if self.spent + estimate > self.cap:
            self.capped = True
            return False
        return True

    def _stream(self, key: str, name: str, run: int, clip: dict, held_ms: int) -> dict:
        session = live_stt.TranscribeSession(key, socket_for, setup=VARIANTS[name])
        row = {"path": "stream", "variant": name, "run": run, "clip": clip["id"]}
        started = time.monotonic()
        try:
            session.open()
        except live_stt.StreamFailure as exc:
            row.update(failure=str(exc), setup_failed=True, cost_usd=0.0)
            return row
        row["open_ms"] = round((time.monotonic() - started) * 1000)
        try:
            feed.phone_feed(session, clip["pcm"], held_ms=held_ms, sleep=sleep)
            result = session.finish()
        except live_stt.StreamFailure as exc:
            session.close()
            prompt = session.sent_bytes * live_stt.AUDIO_TOKENS_PER_S // 32_000 + 1
            cost = _usd(prompt, 0, stage.PRICE_LIVE_STT_IN, stage.PRICE_LIVE_STT_OUT)
            self.spent += cost
            row.update(
                failure=str(exc), cost_usd=cost, usages=[_numbers(u) for u in session.usages]
            )
            return row
        text = speech.clean_transcript(result.text)
        scored = score(clip["text"], text)
        cost = _usd(
            result.prompt_tokens,
            result.output_tokens,
            stage.PRICE_LIVE_STT_IN,
            stage.PRICE_LIVE_STT_OUT,
        )
        self.spent += cost
        row.update(
            text=text,
            exact=scored.exact,
            raw_ok=scored.diff_class == "ok",
            wer=round(scored.wer, 3),
            diff_class=scored.diff_class,
            final_ms=round(result.final_s * 1000),
            audio_s=round(session.sent_bytes / 32_000, 2),
            prompt_tokens=result.prompt_tokens,
            output_tokens=result.output_tokens,
            estimated=result.estimated,
            usage_mode=result.usage_mode,
            usages=[_numbers(u) for u in session.usages],
            cost_usd=cost,
        )
        return row

    def _batch(self, client, run: int, clip: dict) -> dict:
        pcm = clip["pcm"] + b"\x00\x00" * (feed.TAIL_MS * feed.BYTES_PER_MS // 2)
        row = {"path": "batch", "variant": "batch", "run": run, "clip": clip["id"]}
        started = time.monotonic()
        try:
            heard = client._transcribe_once(pcm)
        except Exception as exc:  # noqa: BLE001 - said as a type name, never its words
            failure = str(exc) if isinstance(exc, speech.SpeechFailure) else type(exc).__name__
            row.update(failure=failure, cost_usd=0.0)
            return row
        ms = round((time.monotonic() - started) * 1000)
        scored = score(clip["text"], heard.text, gated=heard.gated)
        cost = _usd(
            heard.prompt_tokens, heard.output_tokens, stage.PRICE_TEXT_IN, stage.PRICE_TEXT_OUT
        )
        self.spent += cost
        row.update(
            text=heard.text,
            exact=scored.exact,
            raw_ok=scored.diff_class == "ok",
            wer=round(scored.wer, 3),
            diff_class=scored.diff_class,
            final_ms=ms,
            prompt_tokens=heard.prompt_tokens,
            output_tokens=heard.output_tokens,
            cost_usd=cost,
        )
        return row

    def _summary(self, rows: list[dict]) -> list[dict]:
        out = []
        for variant, run in dict.fromkeys((r["variant"], r["run"]) for r in rows):
            group = [r for r in rows if r["variant"] == variant and r["run"] == run]
            heard = [r for r in group if "failure" not in r]
            times = [r["final_ms"] for r in heard]
            rates = [
                r["prompt_tokens"] / r["audio_s"]
                for r in heard
                if r.get("audio_s") and not r.get("estimated", True)
            ]
            out.append(
                {
                    "variant": variant,
                    "run": run,
                    "clips": len(group),
                    "exact_normalised": sum(r["exact"] for r in heard),
                    "exact_raw": sum(r["raw_ok"] for r in heard),
                    "median_ms": round(statistics.median(times)) if times else None,
                    "p90_ms": _pct(times, 0.9),
                    "setup_failures": sum(bool(r.get("setup_failed")) for r in group),
                    "fallbacks": sum("failure" in r for r in group),
                    "diff_classes": {
                        c: sum(r.get("diff_class") == c for r in heard)
                        for c in sorted({r.get("diff_class") for r in heard})
                    },
                    "usage_modes": sorted({r.get("usage_mode", "-") for r in heard}),
                    "prompt_tokens_per_s": round(statistics.median(rates), 1) if rates else None,
                    "cost_usd": round(sum(r["cost_usd"] for r in group), 5),
                }
            )
        return out
