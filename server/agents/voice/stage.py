"""The speech stage's per-turn record, for every voice door: speech-to-text with its timings, the
speech made, its spend on the member's cap, and the timing line's numbers.

Moved from the web door (`assistant/cascade.py`, ADR 0102). Names and numbers only: nothing here
keeps a word of what was said or heard.
"""

from __future__ import annotations

import logging
from datetime import date

from django.db import DatabaseError, transaction

from household.tenancy import household_of
from llm import cap as member_cap
from llm import client as llm_client

log = logging.getLogger(__name__)

# The timing line's keys, in order (the web door's `cascade_turn` line, the agents door's
# `agents_voice_turn` line). A key a turn did not reach is written -1.
TIMING_KEYS = (
    "audio_ms",
    "stt_ms",
    "stt_prompt_tokens",
    "stt_output_tokens",
    "rounds",
    "tools",
    "model_ms",
    "prompt_tokens",
    "cached_tokens",
    "output_tokens",
    "first_sentence_ms",
    "sentences",
    "verbatim",
    "money_dropped",
    "unbacked",
    "filler",
    "tts_first_audio_ms",
    "tts_ms",
    "tts_audio_ms",
    "tts_prompt_tokens",
    "tts_output_tokens",
    "tts_failed",
    "turn_ms",
    "ack",
    "filler_ms",
    "first_sound_ms",
    # Where the brain's time went (names and numbers only; `turn_cost.py` fills the detail from the
    # turn's own trace rows): the router's decision, the speech-to-text path (`batch` or `live`),
    # each model round as `round:ft<first token ms>/t<total ms>/in<prompt tokens>/c<cached>`
    # joined by `|`, each tool call as `name:ms` joined by `|`.
    "router_ms",
    "stt_mode",
    "round_detail",
    "tool_detail",
    # One timeline, ms from the request's arrival at the view, in order: `name:ms` joined by `|`
    # (`path` below). Shows where the time went between the marks above: the view before the
    # pipeline, the router, each tool's start and end, each graph node's end, the `done`.
    "path",
)


def path(own: list, wire: dict, nodes: list, end: tuple) -> str:
    """The turn's `path` field: the pipeline's own marks, its wire marks (`done.timing`'s `_ms`
    keys only, the suffix dropped; `stt_fallback` is a flag, not a time), the router's and each
    graph node's (`turn_cost.take_marks`), and the end, sorted by time. Names and numbers only."""
    marks = [*own, *nodes, end]
    marks += [
        (k.removesuffix("_ms"), v)
        for k, v in wire.items()
        if k.endswith("_ms") and isinstance(v, int)
    ]
    return "|".join(f"{name}:{ms}" for name, ms in sorted(marks, key=lambda m: m[1]))


def timing_values(timings: dict) -> str:
    """`key=value` for every `TIMING_KEYS` entry, -1 for one the turn did not reach."""
    return " ".join(f"{k}={-1 if timings.get(k) is None else timings[k]}" for k in TIMING_KEYS)


def transcribe(speech, pcm: bytes, timings: dict):
    """`speech.transcribe(pcm)`, noting how many requests it sent beyond the first (a retry),
    which the turn's reservation holds one call for (round 3, finding 8 leftovers), and the
    transcription's own numbers once it answered."""
    try:
        heard = speech.transcribe(pcm)
    finally:
        timings["stt_retries"] = max(getattr(speech, "stt_sent", 1) - 1, 0)
    timings.update(
        stt_ms=heard.ms,
        audio_ms=heard.audio_ms,
        stt_prompt_tokens=heard.prompt_tokens,
        stt_output_tokens=heard.output_tokens,
    )
    return heard


def record_speech(timings: dict, speaker) -> None:
    """What the turn's `Speaker` made: its first audio, time, audio length, tokens, failures."""
    timings.update(
        tts_first_audio_ms=speaker.first_audio_ms,
        first_sound_ms=speaker.first_sound_ms,
        tts_ms=speaker.total_ms,
        tts_audio_ms=sum(s.audio_ms for s in speaker.done),
        tts_prompt_tokens=sum(s.prompt_tokens for s in speaker.done),
        tts_output_tokens=sum(s.output_tokens for s in speaker.done),
        tts_failed=sum(1 for s in speaker.done if s.failed),
    )


def _count(timings: dict, key: str) -> int:
    value = timings.get(key)
    return value if isinstance(value, int) and value > 0 else 0


def stt_usage(timings: dict) -> tuple[int, int, int]:
    """(prompt tokens, output tokens, cost in micro-dollars) of the turn's speech-to-text, or
    (0, 0, 0) when none was paid. The ONE figure both the member's `llm_usage` "stt" row
    (`meter_speech`) and the trace's `agents_model_call` "stt" row (`agents/voice/turn_cost.py`)
    carry, so the two cannot disagree. A streamed turn's transcription session is counted in the
    same figure as a batch transcription of the same turn, at its own price; the web door never
    sets the stream keys, so its figure is as it was."""
    live_in, live_out = (
        _count(timings, "stt_stream_prompt_tokens"),
        _count(timings, "stt_stream_output_tokens"),
    )
    prompt = _count(timings, "stt_prompt_tokens") + live_in
    out = _count(timings, "stt_output_tokens") + live_out
    if not (prompt or out):
        return 0, 0, 0
    live_cost = live_in * PRICE_LIVE_STT_IN + live_out * PRICE_LIVE_STT_OUT
    cost = int((prompt - live_in) * PRICE_TEXT_IN + (out - live_out) * PRICE_TEXT_OUT + live_cost)
    return prompt, out, cost + 1


def meter_speech(request, timings: dict, feature: str, day: date | None = None) -> None:
    """A member's speech-to-text and text-to-speech as `llm_usage` rows too (finding 12), so their
    daily cap sees all of a spoken turn. Estimates, at `tools/voice_prices.json`'s prices."""
    if not member_cap.applies_to(request.user):
        return

    tts_in_price, tts_out_price = tts_prices(day)
    stt_in, stt_out, stt_cost = stt_usage(timings)
    tts_in, tts_out = _count(timings, "tts_prompt_tokens"), _count(timings, "tts_output_tokens")
    parts = (
        ("stt", stt_in, stt_out, stt_cost),
        ("tts", tts_in, tts_out, int(tts_in * tts_in_price + tts_out * tts_out_price) + 1),
    )
    try:
        with transaction.atomic():
            for model, prompt, out, cost in parts:
                if not (prompt or out):
                    continue
                llm_client.record(
                    household=household_of(request),
                    feature=feature,
                    model=model,
                    user=request.user,
                    usage={
                        "prompt_tokens": prompt,
                        "output_tokens": out,
                        "total_tokens": prompt + out,
                    },
                    cost_estimate_micro_usd=cost,
                )
    except DatabaseError:
        log.warning("assistant cascade: speech meter rows failed", exc_info=True)


# USD per million tokens, from `tools/voice_prices.json` (read 2026-11-15). ESTIMATES: what the
# live strip shows and what the reports quote, never a bill.
PRICE_TEXT_IN = 0.30
PRICE_TEXT_CACHED = 0.03
PRICE_TEXT_OUT = 2.50
# Speech-out is the one price here that changes on a known date, so it is a dated table, never a
# constant: (effective from, input, output audio), the same rows as `tools/voice_prices.json`'s
# gemini-3.8-flash-tts (`from` null = always; each `from` is inclusive). It is chosen per call by
# the day, so a long-running process never keeps pricing speech at yesterday's rate. A constant
# here went red on 2027-01-01 (T6 review finding 1); `test_agents_turn_cost` checks this
# table against the file on every effective date, so drift in either still fails.
TTS_PRICES = (
    (date.min, 0.50, 9.00),
    (date(2027, 1, 1), 1.00, 18.00),
)


def tts_prices(day: date | None = None) -> tuple[float, float]:
    """USD per million tokens (input, output audio) of speech-out on `day` (default today): the
    latest row of `TTS_PRICES` whose effective date has come."""
    on = day or date.today()
    rows = [r for r in TTS_PRICES if r[0] <= on]
    return rows[-1][1], rows[-1][2]


# gemini-3.5-transcribe-live (official pricing page, read 2026-11-20).
PRICE_LIVE_STT_IN = 3.50
PRICE_LIVE_STT_OUT = 21.00


def turn_cost_usd(timings: dict, spoken: list | None = None, day: date | None = None) -> float:
    """A turn's estimated cost: speech-to-text, the text rounds (cached input at the cached
    rate) and the speech made. `spoken` is the speaker's per-sentence stats, when the turn has not
    yet folded them into `timings`."""

    def g(key: str) -> int:
        value = timings.get(key)
        return value if isinstance(value, int) and value > 0 else 0

    tts_in = sum(s.prompt_tokens for s in spoken) if spoken is not None else g("tts_prompt_tokens")
    tts_out = sum(s.output_tokens for s in spoken) if spoken is not None else g("tts_output_tokens")
    cached = min(g("cached_tokens"), g("prompt_tokens"))
    tts_in_price, tts_out_price = tts_prices(day)
    usd = (
        (g("prompt_tokens") - cached + g("stt_prompt_tokens")) * PRICE_TEXT_IN
        + cached * PRICE_TEXT_CACHED
        + (g("output_tokens") + g("stt_output_tokens")) * PRICE_TEXT_OUT
        + tts_in * tts_in_price
        + tts_out * tts_out_price
    )
    return usd / 1_000_000
