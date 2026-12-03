"""The speech stage's per-turn record, for every voice door: speech-to-text with its timings, the
speech made, its spend on the member's cap, and the timing line's numbers.

Moved from the web door (`assistant/cascade.py`, ADR 0102). Names and numbers only: nothing here
keeps a word of what was said or heard.
"""

from __future__ import annotations

import logging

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
)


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


def meter_speech(request, timings: dict, feature: str) -> None:
    """A member's speech-to-text and text-to-speech as `llm_usage` rows too (finding 12), so their
    daily cap sees all of a spoken turn. Estimates, at `tools/voice_prices.json`'s prices."""
    if not member_cap.applies_to(request.user):
        return

    stt_in, stt_out, stt_cost = stt_usage(timings)
    tts_in, tts_out = _count(timings, "tts_prompt_tokens"), _count(timings, "tts_output_tokens")
    parts = (
        ("stt", stt_in, stt_out, stt_cost),
        ("tts", tts_in, tts_out, int(tts_in * PRICE_TTS_IN + tts_out * PRICE_TTS_OUT) + 1),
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
PRICE_TTS_IN = 0.50
PRICE_TTS_OUT = 9.00
# gemini-3.5-transcribe-live (official pricing page, read 2026-11-20).
PRICE_LIVE_STT_IN = 3.50
PRICE_LIVE_STT_OUT = 21.00


def turn_cost_usd(timings: dict, spoken: list | None = None) -> float:
    """A turn's estimated cost: speech-to-text, the text rounds (cached input at the cached
    rate) and the speech made. `spoken` is the speaker's per-sentence stats, when the turn has not
    yet folded them into `timings`."""

    def g(key: str) -> int:
        value = timings.get(key)
        return value if isinstance(value, int) and value > 0 else 0

    tts_in = sum(s.prompt_tokens for s in spoken) if spoken is not None else g("tts_prompt_tokens")
    tts_out = sum(s.output_tokens for s in spoken) if spoken is not None else g("tts_output_tokens")
    cached = min(g("cached_tokens"), g("prompt_tokens"))
    usd = (
        (g("prompt_tokens") - cached + g("stt_prompt_tokens")) * PRICE_TEXT_IN
        + cached * PRICE_TEXT_CACHED
        + (g("output_tokens") + g("stt_output_tokens")) * PRICE_TEXT_OUT
        + tts_in * PRICE_TTS_IN
        + tts_out * PRICE_TTS_OUT
    )
    return usd / 1_000_000
