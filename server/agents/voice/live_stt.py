"""Streaming speech-to-text for the agents door: the words are transcribed while the audio is
still arriving (behind `LEGION_AGENTS_STREAM_STT`, off unless `on`).

`gemini-3.5-transcribe-live` over the Live API socket, on the engine's own key (the same key and
supplier as today). Price, from the official pricing page (aistudio.google.com/docs/pricing, read
2026-11-20): $3.50 per million audio tokens in, $21.00 per million text tokens out. The protocol,
from the official guide (aistudio.google.com/docs/live-api/live-transcribe):

- `setup` names the model, turns on `inputAudioTranscription` and, in MANUAL activity mode (the
  guide's "Manual VAD"), turns the service's own activity detection off:
  `realtimeInputConfig.automaticActivityDetection.disabled = true`;
- `realtimeInput.activityStart` opens the speech, sent right after the setup completes;
- `realtimeInput.audio` carries 16 kHz PCM16 mono, base64, about 100 ms at a time;
- `realtimeInput.activityEnd` closes it: the client's end of turn;
- the server sends `serverContent.interimInputTranscription` (speculative, may change) and
  `serverContent.inputTranscription` (final segments, appended in the default mode), then
  `turnComplete` / `generationComplete`.

The rules this module keeps, and the door's tests pin:
- **The client's end signal ends the turn**, not the model: `finish()` sends `activityEnd` and
  takes the final segments that arrive after it. With the service's activity detection off it
  should not complete at a pause at all (on 66 measured runs, 2026-11-20, no final or completion
  ever came before `activityEnd`; the guide does not state the order). The rule in `finish()`
  stays as the backstop: a completion read before the end signal, or after it but before any
  final words did, ends nothing.
- **Interim text is never a transcript.** It is kept only to notice a session that "disagrees with
  itself" (interim words, then no final words), which the door treats as a failure.
- **Any failure is a `StreamFailure`**: the door then transcribes the audio it holds the batch way.

`LiveSocket` is the only part that touches the network: aiohttp's WebSocket client (already a
pinned dependency) on an event loop of its own thread, so the WSGI thread uses it as plain blocking
calls. Tests hand the session a fake socket with the same three methods.
"""

from __future__ import annotations

import asyncio
import base64
import json
import queue
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass, field

MODEL = "gemini-3.5-transcribe-live"
URL = (
    "wss://generativelanguage.googleapis.com/ws/"
    "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
)
# Its prices are `stage.PRICE_LIVE_STT_IN` / `_OUT`, where every speech price lives.
# When the server sends no usage block: about 25 audio tokens a second, and text at about four
# characters a token. Estimates.
AUDIO_TOKENS_PER_S = 25
CHARS_PER_TOKEN = 4
SETUP_TIMEOUT_S = 5.0
# How long after the end signal the final transcript may take before the batch path takes over
# (the spike measured 266 ms median, 307 ms worst).
FINAL_TIMEOUT_S = 2.5
SEND_BYTES = 3200  # 100 ms of 16 kHz PCM16
# The service refused to transcribe (a block reason): the batch path's own refusal, never a retry.
BLOCKED = "stt_blocked"


# What a failure token may say of the upstream's error code (review 1120, finding 12): the token
# reaches a log line, so the code itself never does, only one of these categories.
_ERROR_CATEGORIES = {
    "quota": {"429", "RESOURCE_EXHAUSTED"},
    "auth": {"401", "403", "PERMISSION_DENIED", "UNAUTHENTICATED"},
    "bad_request": {"400", "404", "INVALID_ARGUMENT", "FAILED_PRECONDITION", "NOT_FOUND"},
    "unavailable": {"500", "502", "503", "504", "UNAVAILABLE", "INTERNAL", "DEADLINE_EXCEEDED"},
}


def _category(code) -> str:
    text = str(code).strip().upper()
    for name, codes in _ERROR_CATEGORIES.items():
        if text in codes:
            return name
    return "other"


def _fault(stage: str, exc: BaseException) -> str:
    """A socket fault as `<stage>_timeout`, `<stage>_network` or `<stage>_error`: never the
    exception's own words."""
    if isinstance(exc, TimeoutError | asyncio.TimeoutError):
        return f"{stage}_timeout"
    if isinstance(exc, OSError) or type(exc).__module__.startswith("aiohttp"):
        return f"{stage}_network"
    return f"{stage}_error"


class StreamFailure(Exception):
    """The streaming session could not give a final transcript. `str()` is a short token."""


@dataclass
class StreamResult:
    text: str
    # Usage as the server reported it, or estimated (`estimated` True).
    prompt_tokens: int = 0
    output_tokens: int = 0
    estimated: bool = False
    # Seconds from `finish()` (the end signal) to the final transcript.
    final_s: float = 0.0
    # How the server's usage messages were added up (`usage_total`): `last`, `sum`, or `none`
    # (no usage came, so the counts above are the estimate). `usage_msgs`: how many came.
    usage_mode: str = "none"
    usage_msgs: int = 0


def _counts(usage: dict) -> tuple[int, int]:
    prompt = int(usage.get("promptTokenCount") or 0)
    output = int(usage.get("candidatesTokenCount") or usage.get("responseTokenCount") or 0)
    return prompt, output


def usage_total(usages: list[dict]) -> tuple[int, int, str]:
    """(prompt, output, mode) from every `usageMetadata` message one session sent.

    The guide says nothing of how the Live API reports usage. Counts that never go down from one
    message to the next are read as running totals (`last`: the final message is the session's
    total; one message is that too); counts that go down somewhere are per-message (`sum`).
    `none`: no usage message came."""
    counts = [_counts(u) for u in usages]
    if not counts:
        return 0, 0, "none"
    running = all(a[0] <= b[0] and a[1] <= b[1] for a, b in zip(counts, counts[1:], strict=False))
    if running:
        return counts[-1][0], counts[-1][1], "last"
    return sum(c[0] for c in counts), sum(c[1] for c in counts), "sum"


@dataclass(frozen=True)
class LiveSetup:
    """What one session's setup asks of the transcription model, beyond the model, the text
    modality and manual activity mode (always sent). Variants are compared by
    `manage.py stt_eval` (`agents/evals/stt/`) on the same clips.

    - `instruction`: sent as `systemInstruction`. The live-transcribe guide lists no such field for
      transcription (it names one for the live agent only); the service may ignore it.
    - `mode`: `inputAudioTranscription.mode`, `VERBATIM` (the service's default) or `SMART`, whose
      final segments are the whole transcript so far, so each replaces the last.
    - `transcription_extra`: other `inputAudioTranscription` fields as the guide spells them
      (`languageCodes`, `customVocabulary`)."""

    instruction: str | None = None
    mode: str | None = None
    transcription_extra: dict = field(default_factory=dict)


# The setup every session sends. `manage.py stt_eval` on the 22 made-up clips, 2026-12-03, two runs:
# today's setup, the batch path's instruction (v1) and `languageCodes: ["en-US"]` (v2) each heard
# 22 of 22 once number formatting is forgiven (17 of 22 as written: all five misses were numbers
# written as digits) with no setup failure and no fallback, and their median end-to-final times
# (293 to 312 ms) differed by less than one setup's run-to-run spread. So nothing is added: the
# instruction is a field the guide does not list for transcription, and a language hint bought
# nothing. Guide: aistudio.google.com/docs/live-api/live-transcribe (read 2026-12-03).
DEFAULT_SETUP = LiveSetup()


def setup_message(setup: LiveSetup = DEFAULT_SETUP) -> dict:
    transcription = dict(setup.transcription_extra)
    if setup.mode:
        transcription["mode"] = setup.mode
    body = {
        "model": f"models/{MODEL}",
        "generationConfig": {"responseModalities": ["TEXT"]},
        # Manual activity mode: the client's end of turn ends the speech, never the service's own
        # pause detection.
        "realtimeInputConfig": {"automaticActivityDetection": {"disabled": True}},
        "inputAudioTranscription": transcription,
    }
    if setup.instruction:
        body["systemInstruction"] = {"parts": [{"text": setup.instruction}]}
    return {"setup": body}


@dataclass
class TranscribeSession:
    """One utterance's streaming transcription. `socket_for(key)` opens a socket with `send(dict)`,
    `recv(timeout) -> dict | None` (None: nothing within `timeout`) and `close()`."""

    key: str
    socket_for: Callable[[str], object]
    clock: Callable[[], float] = time.monotonic
    setup: LiveSetup = DEFAULT_SETUP
    sent_bytes: int = 0
    # Final segments received (in SMART mode each replaces the transcript, so this counts them).
    finals: int = 0
    interim: str = ""
    # Every `usageMetadata` message the server sent, in order (`usage_total` adds them up).
    usages: list = field(default_factory=list)
    _final: list = field(default_factory=list)
    _socket: object = None
    _pending: bytes = b""

    def open(self) -> None:
        try:
            self._socket = self.socket_for(self.key)
            self._socket.send(setup_message(self.setup))
            until = self.clock() + SETUP_TIMEOUT_S
            while True:
                message = self._socket.recv(max(until - self.clock(), 0.01))
                if message is None:
                    raise StreamFailure("setup_timeout")
                if "setupComplete" in message:
                    # Manual activity mode: the speech opens now, before any audio.
                    self._socket.send({"realtimeInput": {"activityStart": {}}})
                    return
                self._read(message)
        except StreamFailure:
            self.close()
            raise
        except Exception as exc:  # noqa: BLE001 - any socket fault is a failure, said as a token
            self.close()
            raise StreamFailure(_fault("open", exc)) from None

    def feed(self, pcm: bytes) -> None:
        """Sends audio in about 100 ms pieces, and reads what has arrived without waiting."""
        if self._socket is None:
            raise StreamFailure("not_open")
        self._pending += pcm
        try:
            while len(self._pending) >= SEND_BYTES:
                self._send_audio(self._pending[:SEND_BYTES])
                self._pending = self._pending[SEND_BYTES:]
            while (message := self._socket.recv(0)) is not None:
                self._read(message)
        except StreamFailure:
            raise
        except Exception as exc:  # noqa: BLE001
            raise StreamFailure(_fault("feed", exc)) from None

    def finish(self, timeout: float = FINAL_TIMEOUT_S) -> StreamResult:
        """The client's end signal: the rest of the audio, `activityEnd`, then the final
        segments until a completion that answers the end signal.

        The protocol ties no completion to the end signal, so this is a rule, and its doubtful
        case goes to the batch path, never to the transcript (review 1120, finding 3):
        - everything already in the inbox is read BEFORE the end signal goes out, and a completion
          read then counts for nothing (it answered a pause);
        - after the end signal, a completion counts only once at least one final segment has
          arrived after the end signal. A completion before any such final (one sent at a pause,
          still on the wire when the end went out) is passed over;
        - no counted completion within `timeout`: a `StreamFailure`, and the batch path
          transcribes the held audio.
        A completion and final words BOTH still on the wire when the end goes out remain
        indistinguishable from the answer; only the live check can say how often that happens."""
        if self._socket is None:
            raise StreamFailure("not_open")
        started = self.clock()
        completed_unanswered = False
        try:
            if self._pending:
                self._send_audio(self._pending)
                self._pending = b""
            while (message := self._socket.recv(0)) is not None:
                self._read(message)
            finals_before_end = self.finals
            self._socket.send({"realtimeInput": {"activityEnd": {}}})
            until = started + timeout
            while True:
                left = until - self.clock()
                message = self._socket.recv(left) if left > 0 else None
                if message is None:
                    if self.interim.strip() and not self._final:
                        # Interim words and no final words: the session disagrees with itself.
                        raise StreamFailure("no_final_after_interim")
                    if completed_unanswered:
                        raise StreamFailure("no_final_after_end")
                    raise StreamFailure("final_timeout")
                if self._read(message):
                    if self.finals > finals_before_end:
                        break
                    completed_unanswered = True
        except StreamFailure:
            raise
        except Exception as exc:  # noqa: BLE001
            raise StreamFailure(_fault("finish", exc)) from None
        finally:
            self.close()
        text = "".join(self._final).strip()
        if not text and self.interim.strip():
            # Interim words and no final words: the session disagrees with itself.
            raise StreamFailure("no_final_after_interim")
        prompt, output, mode = usage_total(self.usages)
        estimated = not (prompt or output)
        if estimated:
            prompt = self.sent_bytes * AUDIO_TOKENS_PER_S // 32_000 + 1
            output = len(text) // CHARS_PER_TOKEN + 1
            mode = "none"
        return StreamResult(
            text, prompt, output, estimated, self.clock() - started, mode, len(self.usages)
        )

    def close(self) -> None:
        socket, self._socket = self._socket, None
        if socket is not None:
            try:
                socket.close()
            except Exception:  # noqa: BLE001 - closing a dead socket is not a failure
                pass

    def _send_audio(self, pcm: bytes) -> None:
        # Counted once sent: a piece whose send failed did not reach the service.
        self._socket.send(
            {
                "realtimeInput": {
                    "audio": {
                        "mimeType": "audio/pcm;rate=16000",
                        "data": base64.b64encode(pcm).decode("ascii"),
                    }
                }
            }
        )
        self.sent_bytes += len(pcm)

    def _read(self, message: dict) -> bool:
        """Takes in one server message; True when it completes the turn AFTER the end signal is
        sent (the caller only asks after it). Raises on a server error."""
        if isinstance(message.get("error"), dict):
            raise StreamFailure(f"server_error_{_category(message['error'].get('code'))}")
        content = message.get("serverContent") or {}
        for feedback in (message.get("promptFeedback"), content.get("promptFeedback")):
            if isinstance(feedback, dict) and feedback.get("blockReason"):
                # The batch path's refusal (`speech.py`, `stt_blocked`): where the Live API puts
                # a block is not in its guide, so both places are read.
                raise StreamFailure(BLOCKED)
        if isinstance(message.get("usageMetadata"), dict):
            self.usages.append(message["usageMetadata"])
        interim = (content.get("interimInputTranscription") or {}).get("text")
        if interim:
            self.interim = interim
        final = (content.get("inputTranscription") or {}).get("text")
        if final:
            self.finals += 1
            if self.setup.mode == "SMART":
                self._final = [final]
            else:
                self._final.append(final)
        return bool(content.get("turnComplete") or content.get("generationComplete"))


class LiveSocket:
    """aiohttp's WebSocket client on its own event loop thread, as blocking calls. The key goes in
    the URL as the Live API requires; it is never logged (errors are reduced to type names)."""

    def __init__(self, key: str, url: str = URL):
        import aiohttp

        self._inbox: queue.Queue = queue.Queue()
        self._loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self._loop.run_forever, daemon=True)
        self._thread.start()

        async def connect():
            session = aiohttp.ClientSession()
            try:
                ws = await session.ws_connect(f"{url}?key={key}", max_msg_size=0, heartbeat=20)
            except Exception:
                await session.close()
                raise
            return session, ws

        try:
            self._session, self._ws = asyncio.run_coroutine_threadsafe(
                connect(), self._loop
            ).result(SETUP_TIMEOUT_S)
        except BaseException:
            # No socket to close later: the loop and its thread stop here, or every failed
            # connect (an outage) would leave one behind.
            self._stop_loop()
            raise
        asyncio.run_coroutine_threadsafe(self._pump(), self._loop)

    async def _pump(self):
        try:
            async for message in self._ws:
                if message.data and isinstance(message.data, str | bytes):
                    raw = message.data
                    self._inbox.put(json.loads(raw if isinstance(raw, str) else raw.decode()))
        finally:
            self._inbox.put(None)

    def send(self, message: dict) -> None:
        asyncio.run_coroutine_threadsafe(self._ws.send_str(json.dumps(message)), self._loop).result(
            SETUP_TIMEOUT_S
        )

    def recv(self, timeout: float):
        try:
            message = self._inbox.get(timeout=timeout) if timeout > 0 else self._inbox.get_nowait()
        except queue.Empty:
            return None
        if message is None:
            raise StreamFailure("socket_closed")
        return message

    def close(self) -> None:
        async def shut():
            await self._ws.close()
            await self._session.close()

        try:
            asyncio.run_coroutine_threadsafe(shut(), self._loop).result(2)
        finally:
            self._stop_loop()

    def _stop_loop(self) -> None:
        self._loop.call_soon_threadsafe(self._loop.stop)
        self._thread.join(2)
        if not self._thread.is_alive():
            self._loop.close()
