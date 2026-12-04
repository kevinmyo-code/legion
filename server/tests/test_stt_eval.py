"""The speech-to-text test set (`agents/evals/stt/`) and `manage.py stt_eval`, with no network: the
Live socket and the batch client are fakes. Every line here is invented."""

from __future__ import annotations

import io
import json
import time
from types import SimpleNamespace

import pytest
from django.core.management import call_command
from django.core.management.base import CommandError

from agents.evals.stt import feed
from agents.evals.stt.score import normalise, score
from agents.management.commands import stt_eval
from agents.voice import live_stt, speech, streaming
from tests.test_engine_voice_live_stt import DONE, FakeSocket, _final
from tests.test_engine_voice_stream import audio, end, meta

# ---- score ------------------------------------------------------------------------------------


def test_number_words_clock_times_and_money_normalise_to_one_form():
    assert normalise("Set a timer for twelve minutes.") == normalise("Set a timer for 12 minutes")
    assert normalise("call at four o'clock") == normalise("call at 4:00") == ["call", "at", "4"]
    assert normalise("Put $15 for parking") == normalise("put fifteen dollars for parking")
    assert normalise("twenty-five") == normalise("twenty five") == ["25"]


@pytest.mark.parametrize(
    ("heard", "kwargs", "expected"),
    [
        ("Log a thirty minute run this morning.", {}, (True, "ok")),
        ("Log a 30 minute run this morning", {}, (True, "number_format")),
        ("Log a run this morning.", {}, (False, "missing")),
        ("Log a thirty minute fun this morning.", {}, (False, "word")),
        ("", {}, (False, "empty")),
        ("", {"gated": True}, (False, "gated")),
    ],
)
def test_score_says_what_kind_of_difference_there_is(heard, kwargs, expected):
    scored = score("Log a thirty minute run this morning.", heard, **kwargs)
    assert (scored.exact, scored.diff_class) == expected


def test_word_error_rate_counts_one_wrong_word_in_seven():
    assert score(
        "Log a thirty minute run this morning.", "Log a 30 minute fun this morning"
    ).wer == (pytest.approx(1 / 7))


def test_the_phrases_are_the_twenty_two_made_up_lines():
    phrases = json.loads(stt_eval.PHRASES.read_text(encoding="utf-8"))
    assert [p["id"] for p in phrases] == [f"p{i:02d}" for i in range(22)]
    assert phrases[4]["text"] == "Set a timer for twelve minutes."


# ---- feed -------------------------------------------------------------------------------------


class Recorder:
    def __init__(self, clock):
        self.clock, self.fed = clock, []

    def feed(self, pcm):
        self.fed.append((round(self.clock.now, 3), len(pcm), pcm.strip(b"\x00") == b""))


class Clock:
    now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


def test_phone_feed_sends_the_held_audio_at_once_then_paced_pieces_then_silence():
    clock = Clock()
    session = Recorder(clock)
    feed.phone_feed(session, b"\x10\x00" * 16_000, held_ms=500, sleep=clock.sleep, clock=clock)
    assert session.fed[0] == (0.0, 16_000, False)  # the held half second, in one burst
    later = session.fed[1:]
    assert all(size == 3200 for _, size, _ in later)
    assert [t for t, _, _ in later[:3]] == [0.1, 0.2, 0.3]
    assert len(later) == 5 + 7 and all(silent for _, _, silent in later[5:])


# ---- the setup --------------------------------------------------------------------------------


def test_the_default_setup_is_the_one_sessions_sent_before_variants_existed():
    assert live_stt.setup_message() == {
        "setup": {
            "model": "models/gemini-3.5-transcribe-live",
            "generationConfig": {"responseModalities": ["TEXT"]},
            "realtimeInputConfig": {"automaticActivityDetection": {"disabled": True}},
            "inputAudioTranscription": {},
        }
    }


def test_variants_add_only_their_own_fields():
    v1 = live_stt.setup_message(stt_eval.VARIANTS["v1"])["setup"]
    assert v1["systemInstruction"] == {"parts": [{"text": speech.STT_INSTRUCTION}]}
    v2 = live_stt.setup_message(stt_eval.VARIANTS["v2"])["setup"]
    assert v2["inputAudioTranscription"] == {"languageCodes": ["en-US"]}
    assert "systemInstruction" not in v2


def test_a_smart_final_replaces_the_transcript_rather_than_adding_to_it():
    socket = FakeSocket(after_end=[_final("Add milk"), _final("Add milk to the list."), DONE])
    session = live_stt.TranscribeSession(
        "k", lambda key: socket, setup=live_stt.LiveSetup(mode="SMART")
    )
    session.open()
    session.feed(b"\x10\x00" * 3200)
    assert session.finish().text == "Add milk to the list."


def test_the_instruction_echoed_back_is_still_no_words_on_the_stream_path(monkeypatch):
    monkeypatch.setattr("agents.voice.speech.voiced_speech", lambda pcm: True)
    monkeypatch.setattr("agents.voice.speech.LOUDNESS_GATE_RMS", 0)
    echo = "Write down exactly what the speaker says in the audio, with ordinary punctuation."
    monkeypatch.setattr(
        streaming, "socket_for", lambda key: FakeSocket(after_end=[_final(echo), DONE])
    )
    pcm = b"\x10\x00" * 16_000
    reader = streaming.FrameReader(io.BytesIO(meta() + audio(pcm) + end(len(pcm))))
    reader.next()
    streamed = streaming.take_utterance(
        reader, key="k", max_audio_bytes=10**7, arrived_at=time.monotonic()
    )
    assert streamed.heard is not None and streamed.heard.text == "" and streamed.fallback == 0


# ---- the command ------------------------------------------------------------------------------


class FakeBatch:
    def __init__(self):
        self.sent = 0

    def _transcribe_once(self, pcm):
        self.sent += 1
        return speech.Heard("Set a timer for 12 minutes.", len(pcm) // 32, 900, 100, 8)


@pytest.fixture
def clips(tmp_path, monkeypatch):
    folder = tmp_path / "clips"
    folder.mkdir()
    for i in (4, 8):
        (folder / f"clip{i:02d}.pcm").write_bytes(b"\x10\x00" * 8_000)
    monkeypatch.setenv("LEGION_GEMINI_KEY", "not-a-real-key")
    opened: list = []

    def socket_for(key):
        opened.append(key)
        return FakeSocket(
            after_end=[
                _final("Set a timer for twelve minutes."),
                {"usageMetadata": {"promptTokenCount": 30, "candidatesTokenCount": 9}},
                DONE,
            ]
        )

    batch = FakeBatch()
    monkeypatch.setattr(stt_eval, "socket_for", socket_for)
    monkeypatch.setattr(stt_eval, "sleep", lambda s: None)
    monkeypatch.setattr(stt_eval, "speech_for", lambda key: batch)
    return SimpleNamespace(path=str(folder), opened=opened, batch=batch)


def test_the_command_refuses_to_run_without_a_cap(clips):
    with pytest.raises(CommandError, match="--cap-usd"):
        call_command("stt_eval", "--clips", clips.path)
    assert clips.opened == [] and clips.batch.sent == 0


def test_the_command_scores_each_variant_and_the_batch_path(clips, tmp_path):
    out = tmp_path / "out.json"
    text = io.StringIO()
    call_command(
        "stt_eval",
        "--clips",
        clips.path,
        "--variants",
        "v0,v1",
        "--runs",
        "2",
        "--batch",
        "--cap-usd",
        "0.05",
        "--out",
        str(out),
        stdout=text,
    )
    result = json.loads(out.read_text(encoding="utf-8"))
    assert len(clips.opened) == 2 * 2 * 2 and clips.batch.sent == 2 * 2
    assert "not-a-real-key" not in text.getvalue() + out.read_text(encoding="utf-8")
    by = {(s["variant"], s["run"]): s for s in result["summary"]}
    # clip04 is the timer line (heard right); clip08 is another line (heard wrong).
    assert by[("v0", 1)]["exact_normalised"] == 1 and by[("v0", 1)]["exact_raw"] == 1
    assert by[("batch", 2)]["exact_normalised"] == 1 and by[("batch", 2)]["exact_raw"] == 0
    assert by[("v1", 2)]["usage_modes"] == ["last"] and by[("v1", 2)]["fallbacks"] == 0
    assert result["capped"] is False


def test_the_command_stops_before_the_call_that_would_pass_the_cap(clips):
    text = io.StringIO()
    call_command("stt_eval", "--clips", clips.path, "--cap-usd", "0.0002", stdout=text)
    assert len(clips.opened) == 0 and "capped=true" in text.getvalue()
