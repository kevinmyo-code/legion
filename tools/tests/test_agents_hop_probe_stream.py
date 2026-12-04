"""`tools/agents_hop_probe.py --stream`: the streamed upload path's probe, against a fake
connection. No network, no engine, nothing paid."""

from __future__ import annotations

import importlib.util
import io
import json
import struct
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "hop_probe_stream", TOOLS / "agents_hop_probe.py"
)
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


def _frames(body: bytes) -> list[tuple[bytes, bytes]]:
    out = []
    while body:
        kind, length = struct.unpack(">cI", body[:5])
        out.append((kind, body[5 : 5 + length]))
        body = body[5 + length :]
    return out


def _unchunk(raw: bytes) -> bytes:
    body = raw.split(b"\r\n\r\n", 1)[1]
    out = b""
    while True:
        size, rest = body.split(b"\r\n", 1)
        n = int(size, 16)
        if n == 0:
            return out
        out += rest[:n]
        body = rest[n + 2 :]


class FakeConnection:
    def __init__(self, status: int, payload: dict):
        data = json.dumps(payload).encode()
        reason = {200: "OK", 404: "Not Found"}[status]
        self.reply = (
            f"HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\n"
            f"Content-Length: {len(data)}\r\n\r\n"
        ).encode() + data
        self.sent = b""

    def sendall(self, data: bytes) -> None:
        self.sent += data

    def makefile(self, mode):
        return io.BytesIO(self.reply)

    def close(self) -> None:
        pass


def _token(tmp_path) -> str:
    path = tmp_path / "token.txt"
    path.write_text("not-a-real-token", encoding="utf-8")
    return str(path)


class Clock:
    now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


def test_the_body_is_metadata_then_a_stamp_and_100_ms_of_audio_each_tick_then_the_end():
    clock = Clock()
    body = b"".join(
        probe.stream_frames(0.3, probe=True, clock=clock, sleep=clock.sleep)
    )
    frames = _frames(body)
    assert frames[0] == (b"M", json.dumps({"client": "phone", "probe": True}).encode())
    assert [k for k, _ in frames[1:-1]] == [b"T", b"A"] * 3
    assert [json.loads(p)["client_ms"] for k, p in frames if k == b"T"] == [0, 100, 200]
    assert frames[-1] == (b"E", json.dumps({"bytes": 3 * probe.PIECE}).encode())


def test_frame_lag_is_arrival_minus_send_less_the_smallest():
    frames = [
        {"client_ms": i * 100, "arrived_ms": i * 100 + lag}
        for i, lag in enumerate([50, 60, 55, 90, 52])
    ]
    assert (
        probe.lag_summary(frames) == "stream_frame_lag: n=5 p50=5ms p90=40ms max=40ms"
    )


def test_the_probe_posts_a_probe_and_prints_the_lag(tmp_path, capsys):
    connection = FakeConnection(
        200, {"frames": [{"client_ms": 0, "arrived_ms": 70, "bytes": 3200}]}
    )
    code = probe.stream(
        "http://engine.invalid", _token(tmp_path), 0.2, False, lambda b: connection
    )
    assert code == 0
    assert "Authorization: Token not-a-real-token" in connection.sent.decode("latin-1")
    meta = _frames(_unchunk(connection.sent))[0]
    assert json.loads(meta[1])["probe"] is True
    out = capsys.readouterr().out
    assert "stream_frame_lag: n=1" in out and "not-a-real-token" not in out


def test_the_refusal_check_sends_a_real_turn_and_wants_stream_off(tmp_path, capsys):
    connection = FakeConnection(404, {"detail": "switched off", "code": "stream_off"})
    code = probe.stream(
        "http://engine.invalid",
        _token(tmp_path),
        0.2,
        True,
        lambda b: connection,
        paid=True,
    )
    assert code == 0
    assert json.loads(_frames(_unchunk(connection.sent))[0][1])["probe"] is False
    out = capsys.readouterr().out
    assert probe.PAID_STREAM_ESTIMATE in out
    assert "stream_refusal: HTTP 404 code=stream_off" in out and "cut=no" in out


def test_the_refusal_check_is_not_sent_without_paid(tmp_path, capsys):
    connected = []
    code = probe.stream(
        "http://engine.invalid", _token(tmp_path), 0.1, True, connected.append
    )
    assert code == 2 and connected == []
    out = capsys.readouterr().out
    assert probe.PAID_STREAM_ESTIMATE in out and "Add --paid" in out
    # From the command line too: no --paid, nothing sent (the default connection is never made).
    argv = ["--base", "http://engine.invalid", "--stream", "--refusal"]
    assert probe.main(argv + ["--token-file", _token(tmp_path)]) == 2


def test_a_refusal_that_is_not_stream_off_fails(tmp_path):
    connection = FakeConnection(404, {"detail": "switched off"})
    assert probe.stream(
        "http://engine.invalid",
        _token(tmp_path),
        0.1,
        True,
        lambda b: connection,
        paid=True,
    )


class CutConnection(FakeConnection):
    """The engine answers `stream_off` but the connection breaks under the upload: the phone,
    which reads only once its upload ends, would never see the 404."""

    def sendall(self, data: bytes) -> None:
        if self.sent:
            raise ConnectionResetError()
        self.sent += data


def test_a_stream_off_whose_upload_was_cut_fails(tmp_path, capsys):
    connection = CutConnection(404, {"detail": "switched off", "code": "stream_off"})
    code = probe.stream(
        "http://engine.invalid",
        _token(tmp_path),
        0.1,
        True,
        lambda b: connection,
        paid=True,
    )
    assert code == 1
    assert "cut=ConnectionResetError" in capsys.readouterr().out


def test_no_token_file_sends_nothing(capsys):
    assert (
        probe.main(["--base", "http://engine.invalid", "--stream", "--token-file", ""])
        == 2
    )
