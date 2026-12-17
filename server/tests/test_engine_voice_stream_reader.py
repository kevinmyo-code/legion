"""The stream door's frame reader against a body that behaves like gunicorn's (`Body.read(n)` waits
until it has `n` bytes or the body ends), fed from another thread as a client would send it: each
frame must come back as soon as its own bytes are in, never held behind audio not yet sent. Also a
connection that drops mid-body, and the Live socket's thread when its connect fails. No network
beyond a refused local port, no database."""

from __future__ import annotations

import threading

import pytest

from agents.voice import live_stt
from tests.test_engine_voice_live_stt import FakeSocket

LONG = 5.0


class BlockingBody:
    """`read(n)` returns n bytes, waiting for them, or fewer only once the body has ended."""

    def __init__(self):
        self.data = b""
        self.closed = False
        self.cond = threading.Condition()
        self.fail = False

    def send(self, data: bytes) -> None:
        with self.cond:
            self.data += data
            self.cond.notify_all()

    def finish(self) -> None:
        with self.cond:
            self.closed = True
            self.cond.notify_all()

    def drop(self) -> None:
        with self.cond:
            self.fail = True
            self.cond.notify_all()

    def read(self, size: int) -> bytes:
        with self.cond:
            while len(self.data) < size and not self.closed and not self.fail:
                if not self.cond.wait(LONG):
                    raise AssertionError("the reader waited for bytes that were never sent")
            if self.fail:
                raise OSError("connection reset")
            out, self.data = self.data[:size], self.data[size:]
            return out


def test_a_failed_connect_leaves_no_thread_behind():
    before = threading.active_count()
    with pytest.raises(Exception):  # noqa: B017 - any connect failure
        live_stt.LiveSocket("not-a-real-key", url="ws://127.0.0.1:9/never")
    assert threading.active_count() == before


# ---- review 1120 finding 2: the probe's limits ---------------------------------------------------


def _body(data: bytes):
    import io

    return io.BytesIO(data)


# ---- review 1120 finding 4: a client that stops sending ------------------------------------------


class TimingSocket:
    """The connection's socket as gunicorn hands it over (`environ["gunicorn.socket"]`): the
    reader sets a timeout on it before each read and puts the old one back when done."""

    def __init__(self):
        self.timeouts: list = []
        self.current = None

    def gettimeout(self):
        return self.current

    def settimeout(self, value):
        self.timeouts.append(value)
        self.current = value


class StalledBody:
    """Sends `data`, then nothing: the next read waits out the socket's timeout."""

    def __init__(self, data: bytes):
        self.data = data

    def read(self, size: int) -> bytes:
        if not self.data:
            raise TimeoutError("timed out")
        out, self.data = self.data[:size], self.data[size:]
        return out


# ---- review 1120 finding 6: audio sent before a send failed is paid for ------------------------


class FailsAfter(FakeSocket):
    """Takes `pieces` audio sends, then the connection dies."""

    def __init__(self, pieces: int):
        super().__init__()
        self.pieces = pieces

    def send(self, message: dict) -> None:
        if "audio" in message.get("realtimeInput", {}):
            if self.pieces == 0:
                raise ConnectionResetError("gone")
            self.pieces -= 1
        super().send(message)


class DripBody:
    """A client that sends one byte per read, each a second after the last (`Ticks`): every read
    beats the per-read timeout, so only an absolute deadline stops it."""

    def __init__(self, data: bytes):
        self.data = data

    def read(self, size: int) -> bytes:
        out, self.data = self.data[:1], self.data[1:]
        return out


class Ticks:
    def __init__(self):
        self.now = 0.0

    def __call__(self) -> float:
        self.now += 1.0
        return self.now


# ---- noise at the end frame (no wait for words that would be dropped) -------------------------


class TickingClock:
    """Each read moves time on 10 ms: a wait for the final words would run to its timeout here."""

    def __init__(self):
        self.now = 0.0

    def __call__(self):
        self.now += 0.01
        return self.now


QUIET = b"\x10\x00" * 16_000  # one second under the loudness gate


