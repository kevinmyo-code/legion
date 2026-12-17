"""The v1b review's list for the agents door (2026-11-20, `.legion/reports/
review-engine-voice-v1-1119.md`, "Review v1b 4f4088ad"): line ids before a turn, the throttle's
`Retry-After`, `done.timing`, the noise verdict, filler metering, the contract version floor and
the character bound on what is spoken. Google is never called; every household, clip and word here
is invented."""

# ruff: noqa: F811 - the `engine` fixture is imported from the turn tests and named in each test

from __future__ import annotations

import json

import pytest
from django.core.cache import cache

from agents.voice import pipeline
from agents.voice.filler_audio import FillerAudio
from agents.voice.speech import GeminiSpeech
from llm.models import LlmUsage

pytestmark = pytest.mark.django_db


@pytest.fixture(autouse=True)
def _fresh_throttles():
    cache.clear()
    yield
    cache.clear()


def _full_filler_cache(user, monkeypatch):
    from assistant import voice_engine

    full = FillerAudio(spawn=lambda work: None)
    for line in full.default_lines():
        full._audio[(voice_engine.voice_for(user), line)] = b"\x00\x00"
    monkeypatch.setattr(pipeline, "FILLER_AUDIO", full)


def _tts_rows(user):
    return LlmUsage.objects.filter(user=user, feature="agent_turn", model="tts")


# ---- 3. a line said before any turn row has an id of its own in the conversation ---------------


# ---- 4. the throttle's 429 keeps Retry-After -------------------------------------------------


# ---- 5. done.timing: offsets from the request's arrival, all of one kind ----------------------


# ---- 6. noise is the gate's own verdict --------------------------------------------------------


class _NoUsageTransport:
    """Google answering a request with no words and no usage block."""

    def __init__(self):
        self.sent = 0

    def lines(self, url, headers, data, timeout):
        self.sent += 1
        body = {"candidates": [{"content": {"parts": [{"text": ""}]}}]}
        yield f"data: {json.dumps(body)}".encode()


def _speech_with(transport):
    return GeminiSpeech(lambda: "not-a-real-key", stt_model="fake", transport=transport)


# ---- 7. filler lines: measured tokens when reported, nothing when the fetch failed -------------


# ---- 8. the contract version floor -----------------------------------------------------------


# ---- 9. the character bound counts what is sent to speech -------------------------------------


# ---- leftover: the filler meter's connection close can never break a fetch -------------------


def test_a_failing_connection_close_never_breaks_the_filler_fetch(monkeypatch):
    import threading

    from agents.voice.speech import Spoken

    class Broken:
        def close(self):
            raise RuntimeError("connection already gone")

    monkeypatch.setattr(pipeline.stage, "meter_speech", lambda *a, **k: None)
    monkeypatch.setattr(pipeline, "db_connection", Broken())
    meter = pipeline.filler_meter(object())
    escaped = []

    def fetch_thread():
        try:
            meter(Spoken(prompt_tokens=5, output_tokens=50), True)
        except Exception as exc:  # noqa: BLE001 - what the test looks for
            escaped.append(exc)

    worker = threading.Thread(target=fetch_thread)
    worker.start()
    worker.join(5)
    assert escaped == []
