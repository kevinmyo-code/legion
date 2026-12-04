r"""Engine-brain ticket 01 (stage 0): the client-to-engine hop, cold start and SSE through Cloud
Run, measured from a real network. Run it on the LAPTOP, tethered to the phone's mobile hotspot
for a phone-like network (or on Wi-Fi for a second row). Stdlib only; prints timings only.

    python tools/agents_hop_probe.py --base https://<engine host>                 # warm hop x20
    python tools/agents_hop_probe.py --base https://<engine host> --cold          # first request is
                                                                                   # the cold one
    python tools/agents_hop_probe.py --base https://<engine host> --sse --token-file F   # SSE gaps
    python tools/agents_hop_probe.py --base https://<engine host> --turn-off      # the dark check
    python tools/agents_hop_probe.py --base https://<engine host> --stream --token-file F \
        [--seconds 5] [--refusal --paid]                                           # upload path

- **hop**: `GET /health` time to first byte (connect + TLS + Cloud Run + Django), `--n` times on
  one fresh connection each. Pass bar (plan 4.5): warm p50 <= 200 ms.
- **cold**: run after the service has had no request for 20+ minutes (min-instances 0); the first
  sample is the cold start, printed apart. It decides warm-at-wake (ADR 0095) vs min-instances 1.
- **sse**: `GET /api/agents/probe/sse` (a member's device token from `--token-file` or
  `LEGION_TOKEN_FILE`; the file is read, never printed): arrival gaps of its five events, sent
  200 ms apart. Pass bar: every gap within 50 ms of 200 ms (no buffering in front of Django).
- **turn-off**: `POST /api/agents/turn` with a member's token (`--token-file`) must answer 404
  "switched off" while `LEGION_AGENTS_TURN` is unset (with no token: 401/403, auth comes first).
  With the switch ON that post runs a real, paid agent turn, so with a token it is sent only
  with `--paid`; the estimate is printed first either way.

- **stream**: `POST /api/agents/turn/stream` with `probe: true`, sent as the phone sends an
  utterance (chunked; a `T` stamp and 100 ms of silent audio every 100 ms for `--seconds`, then
  `E`). The engine answers when each audio frame reached it, so this prints the frame lag (arrival
  minus send, less the smallest: the clocks differ) p50 / p90 / max. No session, no model, no
  cost: the probe opens none, in `probe` mode or `on`. With `--refusal` the metadata says no
  probe: in `probe` mode the engine must read the upload to its end and then refuse it as
  switched off (404 `stream_off`), with the upload never cut off, because the phone reads its
  answer only once its upload ends. It prints when the refusal came and when the upload ended.
  With the stream switch ON that post is a real, paid streamed turn, so it is sent only with
  `--paid`; the estimate is printed first either way.

Not measured here: the phone's own `turn_post_ms` / `first_event_ms` lines and a warm request at
wake (a phone change, ticket 04).
"""

from __future__ import annotations

import argparse
import http.client
import json
import os
import socket
import ssl
import statistics
import struct
import sys
import threading
import time
from urllib.parse import urlparse


def _conn(base: str):
    url = urlparse(base)
    if url.scheme == "https":
        return http.client.HTTPSConnection(
            url.netloc, timeout=30, context=ssl.create_default_context()
        )
    return http.client.HTTPConnection(url.netloc, timeout=30)


def ttfb(
    base: str, path: str, method: str = "GET", headers: dict | None = None, body=None
):
    conn = _conn(base)
    t0 = time.perf_counter()
    conn.request(method, path, body=body, headers=headers or {})
    resp = conn.getresponse()
    first = (time.perf_counter() - t0) * 1000
    data = resp.read()
    conn.close()
    return first, resp.status, data


def pct(values, p):
    ordered = sorted(values)
    return ordered[max(0, min(len(ordered) - 1, round(p * (len(ordered) - 1))))]


def summary(name, values):
    return (
        f"{name}: n={len(values)} p50={pct(values, 0.5):.0f}ms p90={pct(values, 0.9):.0f}ms "
        f"min={min(values):.0f}ms max={max(values):.0f}ms mean={statistics.fmean(values):.0f}ms"
    )


def hop(base: str, n: int, cold: bool) -> int:
    samples = []
    for _ in range(n + (1 if cold else 0)):
        ms, status, _ = ttfb(base, "/health")
        if status != 200:
            print(f"hop: /health answered {status}", file=sys.stderr)
            return 1
        samples.append(ms)
    if cold:
        print(f"hop_cold_first_request: {samples[0]:.0f}ms")
        samples = samples[1:]
    print(summary("hop_warm_health_ttfb", samples))
    print(f"hop_bar warm_p50<=200ms: {'PASS' if pct(samples, 0.5) <= 200 else 'MISS'}")
    return 0


def sse(base: str, token_file: str) -> int:
    if not token_file or not os.path.isfile(token_file):
        print(
            "sse: --token-file (or LEGION_TOKEN_FILE) must name a file holding a device token"
        )
        return 2
    with open(token_file, encoding="utf-8") as fh:
        token = fh.read().strip()
    conn = _conn(base)
    t0 = time.perf_counter()
    conn.request(
        "GET", "/api/agents/probe/sse", headers={"Authorization": f"Token {token}"}
    )
    resp = conn.getresponse()
    if resp.status != 200:
        print(f"sse: answered {resp.status}")
        return 1
    arrivals = []
    while True:
        line = resp.fp.readline()
        if not line:
            break
        if line.startswith(b"data:"):
            arrivals.append((time.perf_counter() - t0) * 1000)
            json.loads(line[5:])
    conn.close()
    gaps = [b - a for a, b in zip(arrivals, arrivals[1:], strict=False)]
    print(f"sse_first_event: {arrivals[0]:.0f}ms" if arrivals else "sse: no events")
    print("sse_gaps_ms: " + ", ".join(f"{g:.0f}" for g in gaps))
    good = len(gaps) == 4 and all(abs(g - 200) <= 50 for g in gaps)
    print(f"sse_bar every gap 200+-50ms: {'PASS' if good else 'MISS'}")
    return 0


# What the member post costs if the agent turn is ON (a typed "probe": one or two text rounds of
# about 13k cached prompt tokens on gemini-3.5-flash-lite, no speech). An ESTIMATE.
PAID_TURN_ESTIMATE = "about $0.001 to $0.005 (one typed agent turn, no speech)"
PAID_STREAM_ESTIMATE = (
    "under $0.001 (the clip's audio to the streaming transcriber; the clip is silent, so it is "
    "ignored as noise and no model round runs)"
)


def turn_off(base: str, token_file: str, paid: bool = False) -> int:
    headers = {"Content-Type": "application/json"}
    if token_file and os.path.isfile(token_file):
        print(
            f"turn_off: if the agent turn is ON this post is a real turn, {PAID_TURN_ESTIMATE}"
        )
        if not paid:
            print("turn_off: not sent. Add --paid to send it as the member.")
            return 2
        with open(token_file, encoding="utf-8") as fh:
            headers["Authorization"] = f"Token {fh.read().strip()}"
    else:
        print(
            "turn_off: no --token-file; only the anonymous refusal (401/403) can be seen"
        )
    _, status, data = ttfb(
        base, "/api/agents/turn", "POST", headers, b'{"transcript": "probe"}'
    )
    if "Authorization" not in headers:
        print(f"turn_off: HTTP {status} (anonymous)")
        return 0 if status in (401, 403) else 1
    off = status == 404 and b"switched off" in data
    print(
        f"turn_off: HTTP {status} -> {'REFUSED as off' if off else 'NOT the off refusal'}"
    )
    return 0 if off else 1


STREAM = "/api/agents/turn/stream"
PIECE = 3200  # 100 ms of 16 kHz 16-bit mono


def _frame(kind: bytes, payload: bytes) -> bytes:
    return kind + struct.pack(">I", len(payload)) + payload


def stream_frames(
    seconds: float, probe: bool, clock=time.perf_counter, sleep=time.sleep
):
    """The body, as the phone sends it: `M`, then every 100 ms a `T` stamp and 100 ms of silent
    audio, then `E`. Each item is one write."""
    yield _frame(b"M", json.dumps({"client": "phone", "probe": probe}).encode())
    pieces = max(int(seconds * 10), 1)
    start = clock()
    for n in range(pieces):
        sleep(max(start + n / 10 - clock(), 0))
        stamp = json.dumps({"client_ms": round((clock() - start) * 1000)}).encode()
        yield _frame(b"T", stamp) + _frame(b"A", b"\x00" * PIECE)
    yield _frame(b"E", json.dumps({"bytes": pieces * PIECE}).encode())


def lag_summary(frames: list[dict]) -> str:
    """Each frame's arrival minus its send, less the smallest (the two clocks share no zero)."""
    lags = [
        f["arrived_ms"] - f["client_ms"]
        for f in frames
        if f.get("client_ms") is not None
    ]
    if not lags:
        return "stream_frame_lag: no stamped frames"
    floor = min(lags)
    rel = [lag - floor for lag in lags]
    return (
        f"stream_frame_lag: n={len(rel)} p50={pct(rel, 0.5):.0f}ms p90={pct(rel, 0.9):.0f}ms "
        f"max={max(rel):.0f}ms"
    )


def _connect(base: str):
    url = urlparse(base)
    https = url.scheme == "https"
    raw = socket.create_connection(
        (url.hostname, url.port or (443 if https else 80)), timeout=30
    )
    if https:
        return ssl.create_default_context().wrap_socket(
            raw, server_hostname=url.hostname
        )
    return raw


def stream(
    base: str,
    token_file: str,
    seconds: float,
    refusal: bool,
    connect=_connect,
    paid: bool = False,
) -> int:
    if not token_file or not os.path.isfile(token_file):
        print(
            "stream: --token-file (or LEGION_TOKEN_FILE) must name a file holding a device token"
        )
        return 2
    if refusal:
        print(
            f"stream_refusal: if the stream switch is ON this post is a real turn, "
            f"{PAID_STREAM_ESTIMATE}"
        )
        if not paid:
            print("stream_refusal: not sent. Add --paid to send it as the member.")
            return 2
    with open(token_file, encoding="utf-8") as fh:
        token = fh.read().strip()
    sock = connect(base)
    head = (
        f"POST {STREAM} HTTP/1.1\r\nHost: {urlparse(base).netloc}\r\n"
        f"Authorization: Token {token}\r\nContent-Type: application/octet-stream\r\n"
        "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
    )
    sock.sendall(head.encode())
    t0 = time.perf_counter()
    upload = {"cut": "", "ms": None}

    def send_body():
        # The body is written while the answer is read, as the phone's upload runs.
        try:
            for chunk in stream_frames(seconds, probe=not refusal):
                sock.sendall(b"%x\r\n" % len(chunk) + chunk + b"\r\n")
            sock.sendall(b"0\r\n\r\n")
        except OSError as exc:
            upload["cut"] = type(exc).__name__
        upload["ms"] = (time.perf_counter() - t0) * 1000

    writer = threading.Thread(target=send_body, daemon=True)
    writer.start()
    response = http.client.HTTPResponse(sock)
    response.begin()
    answered_ms = (time.perf_counter() - t0) * 1000
    body = response.read()
    writer.join(seconds + 10)
    sock.close()
    if refusal:
        try:
            code = json.loads(body).get("code")
        except ValueError:
            code = None
        upload_ms = "still running" if upload["ms"] is None else f"{upload['ms']:.0f}ms"
        print(
            f"stream_refusal: HTTP {response.status} code={code} answered={answered_ms:.0f}ms "
            f"upload={upload_ms} cut={upload['cut'] or 'no'}"
        )
        off = response.status == 404 and code == "stream_off"
        return 0 if off and upload["ms"] is not None and not upload["cut"] else 1
    if response.status != 200:
        print(f"stream: answered {response.status}")
        return 1
    frames = json.loads(body).get("frames") or []
    print(lag_summary(frames))
    print(
        f"stream_answered_after_end: {answered_ms:.0f}ms (upload {upload['ms'] or 0:.0f}ms)"
    )
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--base", required=True)
    p.add_argument("--n", type=int, default=20)
    p.add_argument("--cold", action="store_true")
    p.add_argument("--sse", action="store_true")
    p.add_argument("--turn-off", action="store_true")
    p.add_argument(
        "--paid",
        action="store_true",
        help="--turn-off with a token, or --stream --refusal: send the post",
    )
    p.add_argument("--stream", action="store_true")
    p.add_argument("--seconds", type=float, default=5.0)
    p.add_argument(
        "--refusal", action="store_true", help="--stream: a real turn, to be refused"
    )
    p.add_argument("--token-file", default=os.environ.get("LEGION_TOKEN_FILE", ""))
    a = p.parse_args(argv)
    base = a.base.rstrip("/")
    if a.turn_off:
        return turn_off(base, a.token_file, a.paid)
    if a.sse:
        return sse(base, a.token_file)
    if a.stream:
        return stream(base, a.token_file, a.seconds, a.refusal, paid=a.paid)
    return hop(base, a.n, a.cold)


if __name__ == "__main__":
    sys.exit(main())
