"""The agents door's streamed utterance (`POST /api/agents/turn/stream`, DARK: behind
`LEGION_AGENTS_STREAM_STT` on top of `LEGION_AGENTS_TURN`). The client streams the audio to the
engine while the member speaks, and a streaming transcription model hears it as it comes.

The switch has three values (`agents/legion/flags.py`): `off` answers 404 before the body is read;
`probe` answers only the diagnostic below and refuses every real turn as switched off (404, code
`stream_off`), decided at the metadata frame, before the allowance, the key or any session, and
sent once the rest of the body is read and dropped (the client reads an answer only after its
upload ends, and this one must reach it so it stops streaming); `on` takes turns. Any other
refusal written before the end frame shuts the connection's read side once it is sent
(`FrameReader.abandon`), so the server does not drain the rest of the upload.

## The transport: one long request per utterance

The request body is the utterance, sent as it is spoken (HTTP/1.1 chunked), in frames:
`<type: 1 byte><length: 4 bytes, big-endian><payload>`.

- `M` metadata, first, JSON: `conversation_id`, `client`, `contract_version`, `probe`.
- `A` audio: 16 kHz PCM16 mono samples, any size up to `MAX_FRAME_BYTES`.
- `E` the client's end of turn (its own end-of-turn rule fired), JSON `{"bytes": <audio total>}`.
  The transcription session runs in manual activity mode (`live_stt`): the engine opens the speech
  (`activityStart`) when the session opens after `M`, and closes it (`activityEnd`) on `E`, so the
  client's own end-of-turn decision is the only one; the client sends nothing new for it.
- `T` (probe only) the client's clock, JSON `{"client_ms": n}`, before the audio frame it stamps.

The response (Server-Sent Events, the agents door's own schema, `agents/voice/pipeline.py`) starts
only after the `E` frame: nothing is shown or said before the final transcript.

Why one request: the transcription session is a socket held by one process, and two workers and
any number of Cloud Run instances serve the engine. One request is served by one worker thread
from its first byte to its last, so every frame of an utterance reaches the process that holds its
session, with no routing rule, no affinity and no bus. What that needs of the deploy (the
hand-back lists what is verified): the front end forwards the body as it arrives (Cloud Run with
HTTP/1.1 to the container answered an anonymous slow-fed POST in 58 to 134 ms while its body was
still uploading, so it forwards before the body ends; the `probe` mode below proves the rest after
a dark deploy), the request timeout (300 s) exceeds an utterance plus its answer, and the body
under the 32 MiB HTTP/1 cap (a 28 s utterance is 0.9 MB).

## The rules

- Every refusal that costs nothing comes first: the switches, authentication, the member's one
  open stream, the metadata, the member's allowance, the key. Only then is a session opened (or
  the probe reads on).
- A client that stops sending is refused (`stalled`) after `FIRST_FRAME_S` before the metadata
  frame or `IDLE_S` between later reads; the whole upload is bounded by `UPLOAD_WALL_MS`.
- The audio is kept in this request's memory (never stored) for the batch fallback and the gates.
- No `E` frame (the client hung up, or the connection broke): nothing runs.
- `E` names how many audio bytes were sent; fewer arrived means a gap: nothing runs, the client
  resends the whole clip to `POST /api/agents/turn` (`audio_gap`).
- The final transcript is the stream's, unless the session failed, stalled past
  `live_stt.FINAL_TIMEOUT_S` or disagreed with itself: then the batch path transcribes the held
  audio (with the hedge rule when its switch is on). `stt_fallback` says which.
- At the end frame, before any wait for words, the clip passes the speech module's own gates (too
  short, too quiet, no voice): a clip they call noise is `ignored: noise` at once. The session is
  closed with no end signal (`activityEnd`), the audio it already sent is paid for, nothing falls
  back to the batch path, and the turn line marks `stt_gated_early`.
  Then the pipeline's checks run on the final words as on every turn (no words, the crisis check,
  the write gate in the turn).
- A transcript the service blocks is refused as the batch path refuses it (`stt_blocked`), and
  is not handed to the batch path for a second try.
- The running guess of his words (`TranscribeSession.interim`) is handed, after each piece of
  audio, to `on_interim` when the caller gives one: the draft-start (`agents/legion/preempt.py`,
  dark), which never makes it a transcript. Nothing else reads it.
"""

from __future__ import annotations

import json
import socket
import struct
import time
from collections.abc import Callable
from dataclasses import dataclass, field

from agents.voice import speech as speech_mod
from agents.voice.live_stt import BLOCKED, LiveSocket, StreamFailure, TranscribeSession

HEADER = struct.Struct(">cI")
# The longest an utterance's upload may run (the 28 s utterance cap plus slack for a slow network),
# checked between frames.
UPLOAD_WALL_MS = 45_000
MAX_FRAME_BYTES = 64 * 1024
MAX_META_BYTES = 4 * 1024
# The most frames one body may carry, of every kind (review 1120, finding 2): 28 s of audio in
# 20 ms frames is 1,400, plus a stamp before each in the probe. Without a cap, 5-byte frames would
# make a 32 MiB body millions of objects.
MAX_FRAMES = 3_000
# A client that stops sending (review 1120, finding 4). Each read of the body waits at most this
# long for its next bytes, by a timeout on the connection's own socket (gunicorn hands it over as
# `environ["gunicorn.socket"]`): the metadata frame must start within `FIRST_FRAME_S` of the view
# starting, and every later read within `IDLE_S` (a client sends audio every 100 ms or so while he
# speaks). A stall is refused as `stalled`, so a silent client holds a thread for at most about
# 10 s, not the 300 s request timeout. Both are also absolute: the whole first frame must be in
# within `FIRST_FRAME_S`, and no read waits past the upload wall, so a client dripping a byte at a
# time is cut off too (5 s before its first frame, 45 s in all); the per-member lock keeps it to one
# thread.
FIRST_FRAME_S = 5.0
IDLE_S = 10.0
# One open stream per member (review 1120, finding 4): a Postgres advisory lock in this namespace,
# keyed by the member, held from before the first read until the answer's stream closes. It holds
# across workers and instances (one database); a crashed process releases it with its connection.
STREAM_LOCK_NS = 0x5354  # "ST"
STREAM_BUSY = (
    "Nothing was answered: another spoken turn of yours is still streaming in or being answered. "
    "Wait for it to finish, then speak again."
)


def socket_for(key: str) -> LiveSocket:
    """The Live API socket a session uses. Tests replace it."""
    return LiveSocket(key)


class FrameError(Exception):
    """The body did not fit the frame format; `code` is the refusal's."""

    def __init__(self, code: str, detail: str):
        super().__init__(detail)
        self.code = code
        self.detail = detail


class FrameReader:
    """Frames off a raw `wsgi.input`, read as they arrive. `None` at the end of the body."""

    def __init__(self, stream, length: int | None = None, sock=None, clock=time.monotonic):
        # `length`: the declared Content-Length, when the client sent one (a chunked upload,
        # the normal case, has none and is read to its end). `sock`: the connection's socket,
        # when the server hands it over, for the read deadlines; `release()` restores it.
        self.stream = stream
        self.left = length
        self.buffer = b""
        self.eof = False
        self.broken = False
        self.stalled = False
        self.sock = sock
        self._restore = None
        if sock is not None:
            try:
                self._restore = (sock.gettimeout(),)
            except Exception:  # noqa: BLE001 - no socket to time, no deadline
                self.sock = None
        self.frames = 0
        # Absolute deadlines from the reader's start, so a client dripping a byte at a time
        # (each read inside its timeout) is still cut off.
        self.clock = clock
        self.started = clock()
        self.first_frame_s = FIRST_FRAME_S
        self.wall_s = UPLOAD_WALL_MS / 1000
        self.first_done = False
        self.over_wall = False
        # The end frame came (or the body ended): nothing more of this body will be read.
        self.ended = False

    def _fill(self, wanted: int) -> bool:
        # Asks for exactly what the next frame still needs: gunicorn's `Body.read(n)` waits until
        # it has `n` bytes or the body ends, so asking for more would hold a frame back behind
        # audio not yet spoken (and the end frame until the body closes).
        while len(self.buffer) < wanted and not self.eof:
            size = wanted - len(self.buffer)
            if self.left is not None:
                size = min(size, self.left)
            if not self._deadline():
                self.eof = True
                break
            try:
                chunk = self.stream.read(size) if size and hasattr(self.stream, "read") else b""
            except TimeoutError:
                # The client stopped sending for longer than the deadline (`socket.timeout` is
                # `TimeoutError`).
                chunk = b""
                self.stalled = True
            except Exception:  # noqa: BLE001 - a dropped connection mid-body is a hang-up
                chunk = b""
                self.broken = True
            if not chunk:
                self.eof = True
            else:
                self.buffer += chunk
                if self.left is not None:
                    self.left -= len(chunk)
        return len(self.buffer) >= wanted

    def _deadline(self) -> bool:
        """Sets the next read's timeout: `IDLE_S`, and never past the first frame's deadline
        (until a whole first frame is in) or the upload wall. False when one has passed."""
        elapsed = self.clock() - self.started
        wall_left = self.wall_s - elapsed
        if wall_left <= 0:
            self.over_wall = True
            return False
        timeout = min(IDLE_S, wall_left)
        if not self.first_done:
            first_left = self.first_frame_s - elapsed
            if first_left <= 0:
                self.stalled = True
                return False
            timeout = min(timeout, first_left)
        if self.sock is not None:
            try:
                self.sock.settimeout(timeout)
            except Exception:  # noqa: BLE001 - a closed socket fails its read next
                pass
        return True

    def _cut_off(self) -> None:
        if self.over_wall:
            raise FrameError("too_long", "The utterance took too long to arrive.")
        if self.stalled:
            raise FrameError("stalled", "The client stopped sending: nothing was run.")

    def release(self) -> None:
        """Puts the socket's own timeout back (None: blocking), before the answer is written.
        Idempotent."""
        if self.sock is not None and self._restore is not None:
            try:
                self.sock.settimeout(self._restore[0])
            except Exception:  # noqa: BLE001
                pass
            self._restore = None

    @property
    def done(self) -> bool:
        """The body was read to its end frame, or to its own end. A read cut off (a stall, a
        deadline, the upload wall, a dropped connection) is not done: the client may still be
        sending."""
        return self.ended or (self.eof and not (self.stalled or self.over_wall or self.broken))

    def abandon(self) -> None:
        """Shuts the connection's read side, for a refusal written before the end frame: the
        server would otherwise read the rest of the upload to its end before taking the next
        request on the connection (gunicorn 23, `http/parser.py`), holding a worker for as long as
        the client keeps speaking. Never on the normal path. Idempotent; a closed socket is
        ignored."""
        if self.sock is None:
            return
        try:
            self.sock.shutdown(socket.SHUT_RD)
        except Exception:  # noqa: BLE001 - already closed or never connected
            pass

    def next(self) -> tuple[bytes, bytes] | None:
        if not self._fill(HEADER.size):
            self._cut_off()
            if self.buffer:
                raise FrameError("hung_up", "The body ended inside a frame.")
            return None
        kind, length = HEADER.unpack(self.buffer[: HEADER.size])
        if kind not in (b"M", b"A", b"E", b"T"):
            raise FrameError("bad_request", f"Unknown frame type {kind!r}.")
        if length > MAX_FRAME_BYTES:
            raise FrameError("bad_request", f"A frame is at most {MAX_FRAME_BYTES} bytes.")
        if kind == b"A" and length == 0:
            raise FrameError("bad_request", "An audio frame carries at least one byte.")
        self.frames += 1
        if self.frames > MAX_FRAMES:
            raise FrameError("too_long", f"A body carries at most {MAX_FRAMES} frames.")
        if not self._fill(HEADER.size + length):
            self._cut_off()
            raise FrameError("hung_up", "The body ended inside a frame.")
        payload = self.buffer[HEADER.size : HEADER.size + length]
        self.buffer = self.buffer[HEADER.size + length :]
        self.first_done = True
        if kind == b"E":
            self.ended = True
        return kind, payload


def json_payload(payload: bytes, limit: int = MAX_META_BYTES) -> dict:
    if len(payload) > limit:
        raise FrameError("bad_request", "A metadata frame is too large.")
    try:
        data = json.loads(payload.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        raise FrameError("bad_request", "A metadata frame is not JSON.") from None
    if not isinstance(data, dict):
        raise FrameError("bad_request", "A metadata frame is not a JSON object.")
    return data


# The stream's timing marks on the `agents_voice_turn` line (ms from the request's arrival;
# `upload_span_ms` is the first audio frame to the end frame).
LOG_MARKS = (
    "stream_open_ms",
    "audio_first_ms",
    "end_signal_ms",
    "upload_span_ms",
    "stt_done_ms",
    "stt_gated_early",
)


@dataclass
class Streamed:
    """What the stream gave one utterance, for the pipeline: the held audio, the final transcript
    (or None: the batch path transcribes `pcm`), the stream's usage, and its timing marks
    (offsets in ms from the request's arrival)."""

    pcm: bytes
    heard: object | None
    stream_prompt_tokens: int = 0
    stream_output_tokens: int = 0
    fallback: int = 0
    failure: str = ""
    marks: dict = field(default_factory=dict)
    # How the stream's usage was counted (`live_stt.usage_total`): last, sum, or none (estimated).
    usage_mode: str = "none"

    def log_tail(self) -> str:
        """The stream's part of the `agents_voice_turn` line: names and numbers only. A mark the
        utterance did not reach is -1 (`stt_gated_early` is 0 or 1)."""
        marks = " ".join(
            f"{k}={self.marks.get(k, 0 if k == 'stt_gated_early' else -1)}" for k in LOG_MARKS
        )
        return (
            f" stream=1 stt_fallback={self.fallback} stt_failure={self.failure or '-'} {marks}"
            f" stt_usage={self.usage_mode}"
        )


def take_utterance(
    reader: FrameReader,
    *,
    key: str,
    max_audio_bytes: int,
    arrived_at: float,
    clock: Callable[[], float] = time.monotonic,
    on_interim: Callable[[str], None] | None = None,
) -> Streamed:
    """Reads the audio frames up to `E`, feeding a streaming session as they come, and returns
    the final transcript with the audio held. Raises `FrameError` (hung up, gap, too long, bad
    frame); the session is closed whatever happens."""

    def ms() -> int:
        return int((clock() - arrived_at) * 1000)

    marks: dict = {}
    session: TranscribeSession | None = TranscribeSession(key, socket_for, clock=clock)
    failure = ""
    try:
        session.open()
        marks["stream_open_ms"] = ms()
    except StreamFailure as exc:
        session, failure = None, str(exc)
    pcm = bytearray()
    try:
        return _read_and_finish(
            reader, session, failure, pcm, marks, max_audio_bytes, ms, on_interim
        )
    except FrameError as exc:
        # Nothing runs, but audio already sent to the session was paid for (a session that
        # failed mid-stream included: `sent_bytes` counts only what was sent).
        exc.spent = _estimate(session, bytes(pcm)) if session is not None else (0, 0)
        raise
    finally:
        if session is not None:
            session.close()


def _read_and_finish(
    reader, session, failure, pcm, marks, max_audio_bytes, ms, on_interim=None
) -> Streamed:
    dead = None
    try:
        while True:
            item = reader.next()
            if item is None:
                raise FrameError("hung_up", "No end frame came: nothing was run.")
            if ms() > UPLOAD_WALL_MS:
                raise FrameError("too_long", "The utterance took too long to arrive.")
            kind, payload = item
            if kind == b"A":
                if not pcm:
                    marks["audio_first_ms"] = ms()
                if len(pcm) + len(payload) > max_audio_bytes:
                    raise FrameError("too_long", "The utterance is over the length limit.")
                pcm += payload
                if session is not None:
                    try:
                        session.feed(payload)
                    except StreamFailure as exc:
                        # The audio it already sent was paid for: billed on the fallback too
                        # (review 1120, finding 6).
                        session.close()
                        dead = session
                        session, failure = None, str(exc)
                    if session is not None and on_interim is not None:
                        on_interim(session.interim)
            elif kind == b"E":
                marks["end_signal_ms"] = ms()
                if "audio_first_ms" in marks:
                    marks["upload_span_ms"] = marks["end_signal_ms"] - marks["audio_first_ms"]
                total = json_payload(payload).get("bytes")
                if total != len(pcm):
                    raise FrameError(
                        "audio_gap",
                        "Not all the audio arrived. Send the whole clip to /api/agents/turn.",
                    )
                break
            else:
                raise FrameError("bad_request", "Only audio and the end frame follow the metadata.")
        pcm_bytes = bytes(pcm)
        audio_ms = len(pcm_bytes) // 32
        prompt, output = _estimate(dead, pcm_bytes) if dead is not None else (0, 0)
        heard = _gate(pcm_bytes, audio_ms)
        usage_mode = "none"
        if heard is not None:
            # Noise: its words would be dropped, so none are waited for. The session closes with
            # no end signal; the audio it already sent is paid for.
            marks["stt_gated_early"] = 1
            if session is not None:
                prompt, output = _estimate(session, pcm_bytes)
        elif session is not None:
            try:
                result = session.finish()
                prompt, output = result.prompt_tokens, result.output_tokens
                usage_mode = result.usage_mode
                heard = _heard(result.text, audio_ms, result.final_s)
            except StreamFailure as exc:
                failure = str(exc)
                prompt, output = _estimate(session, pcm_bytes)
            finally:
                session = None
        if heard is not None:
            marks["stt_done_ms"] = ms()
        return Streamed(
            pcm_bytes,
            heard,
            prompt,
            output,
            # A blocked transcript is refused as the batch path refuses it, not retried there.
            fallback=int(heard is None and failure != BLOCKED),
            failure=failure,
            marks=marks,
            usage_mode=usage_mode,
        )
    finally:
        if session is not None:
            session.close()


def _estimate(session: TranscribeSession, pcm: bytes) -> tuple[int, int]:
    """A session that failed after audio was sent is still paid for: its audio at the estimate."""
    from agents.voice.live_stt import AUDIO_TOKENS_PER_S

    if not session.sent_bytes:
        return 0, 0
    return session.sent_bytes * AUDIO_TOKENS_PER_S // 32_000 + 1, 0


def _gate(pcm: bytes, audio_ms: int):
    """The speech module's own gates on the whole clip, at the end frame and before any wait for
    words: a gated `Heard` when the clip is noise (too short, too quiet, no voice), else None."""
    if (
        len(pcm) < speech_mod.MIN_AUDIO_BYTES
        or speech_mod.loudest_100ms(pcm) < speech_mod.LOUDNESS_GATE_RMS
        or not speech_mod.voiced_speech(pcm)
    ):
        return speech_mod.Heard("", audio_ms, 0, gated=True)
    return None


def _heard(text: str, audio_ms: int, final_s: float):
    """The stream's final words through the speech module's no-speech rules (`clean_transcript`)."""
    return speech_mod.Heard(speech_mod.clean_transcript(text), audio_ms, int(final_s * 1000))


def probe(
    reader: FrameReader,
    *,
    arrived_at: float,
    clock=time.monotonic,
    max_audio_bytes: int = speech_mod.MAX_AUDIO_BYTES,
) -> dict:
    """The diagnostic: when each audio frame arrived (ms after the request reached this view),
    beside the client's own stamp. No session, no model, no cost. Bounded like an utterance
    (review 1120, finding 2): the reader's frame cap, the utterance's audio cap and the upload
    wall, so the list it builds is at most `MAX_FRAMES` small entries."""
    frames, stamp, total = [], None, 0
    while True:
        item = reader.next()
        if item is None:
            break
        arrived_ms = int((clock() - arrived_at) * 1000)
        if arrived_ms > UPLOAD_WALL_MS:
            raise FrameError("too_long", "The probe took too long to arrive.")
        kind, payload = item
        if kind == b"T":
            stamp = json_payload(payload).get("client_ms")
        elif kind == b"A":
            total += len(payload)
            if total > max_audio_bytes:
                raise FrameError("too_long", "The probe is over the utterance length limit.")
            frames.append({"client_ms": stamp, "arrived_ms": arrived_ms, "bytes": len(payload)})
            stamp = None
        elif kind == b"E":
            break
    return {"frames": frames}
