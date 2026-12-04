"""The agents voice door's two speed switches: `LEGION_AGENTS_PROMPT_CACHE` (the web assistant's
`CachingModel` on the door's model; a ship carries it on, `deploy/ship_checks.py` SWITCHED_ON) and
`LEGION_AGENTS_KEEPALIVE` (one reused HTTPS connection per thread; dark). Flags off, the door is
the bare `GeminiClient` over `urlopen` and its requests are byte for byte today's. Google is never
called: the transport and the connections are fakes or a loopback server, and every word here is
invented."""

# ruff: noqa: F811 - the `engine` and `stream` fixtures are imported and named in each test

from __future__ import annotations

import http.client
import json
import selectors
import socket
import ssl
import threading
import time
import urllib.request
from types import SimpleNamespace

import pytest
from django.db import DatabaseError

from agents import views
from agents.legion import flags
from agents.runtime import model as m
from agents.runtime.model import (
    GeminiClient,
    KeepAliveTransport,
    ModelFailure,
    ModelRequest,
    UrllibTransport,
    request_body,
    shared_keepalive,
)
from assistant import prompt_cache
from assistant.prompt_cache import CacheStore, CachingModel, key_of
from tests.test_engine_voice_stream import stream  # noqa: F401
from tests.test_engine_voice_turn import engine  # noqa: F401

DECLS = [{"name": "read_calendar", "description": "Reads.", "parameters": {"type": "OBJECT"}}]


def req(**kw) -> ModelRequest:
    base = dict(
        model="m",
        system="SYS",
        contents=[{"role": "user", "parts": [{"text": "hi"}]}],
        declarations=DECLS,
    )
    base.update(kw)
    return ModelRequest(**base)


SSE = [b'data: {"candidates":[{"content":{"parts":[{"text":"Hello."}]},"finishReason":"STOP"}]}\n']


class WireTransport:
    """Records the body each round sends, serves `SSE`; a cached round fails per `fail_codes`."""

    def __init__(self):
        self.bodies: list[dict] = []
        self.caches = 0
        self.fail_codes: list[int] = []

    def lines(self, url, headers, body, timeout):
        sent = json.loads(body)
        self.bodies.append(sent)
        if sent.get("cachedContent") and self.fail_codes:
            raise ModelFailure(f"Gemini answered HTTP {self.fail_codes.pop(0)}")
        yield from SSE

    def request(self, method, url, headers, body, timeout):
        self.caches += 1
        return 200, json.dumps({"name": "cachedContents/abc"}).encode()


def _store():
    spawned = []
    return CacheStore(spawn=lambda work: spawned.append(work)), spawned


# ---- the model the door builds ---------------------------------------------------------------


class _UrlopenResponse:
    def __iter__(self):
        return iter(SSE)

    def close(self):
        pass


def _sent_over_urlopen(monkeypatch, model) -> list[tuple]:
    """What `model` puts on the wire for one round, read at `urlopen`: url, method, headers,
    body, timeout."""
    sent = []

    def urlopen(request, timeout=None):
        sent.append(
            (
                request.full_url,
                request.get_method(),
                sorted(request.header_items()),
                request.data,
                timeout,
            )
        )
        return _UrlopenResponse()

    monkeypatch.setattr(urllib.request, "urlopen", urlopen)
    list(model.stream(req()))
    return sent


def test_both_flags_off_the_door_sends_todays_bytes_on_todays_client(monkeypatch):
    # conftest's guard stubs the urlopen transport out; it is put back here so its real bytes are
    # read, and `urlopen` itself is the fake (`_sent_over_urlopen`): nothing leaves the machine.
    monkeypatch.undo()
    monkeypatch.delenv(flags.PROMPT_CACHE_ENV, raising=False)
    monkeypatch.delenv(flags.KEEPALIVE_ENV, raising=False)
    monkeypatch.setattr(views, "gemini_key", lambda: "FAKE-KEY-NOT-REAL")
    # The factory the door hands its turn and its draft; flag off it reads nothing (no request).
    model = views._voice_model_for(None, {})()
    assert type(model) is GeminiClient  # no cache wrapper
    assert type(model._transport) is UrllibTransport  # today's default transport
    door = _sent_over_urlopen(monkeypatch, model)
    # The old door's lambda, `lambda: GeminiClient(key=gemini_key)`, request for request.
    before = _sent_over_urlopen(monkeypatch, GeminiClient(key=views.gemini_key))
    assert door == before and len(door) == 1
    assert json.loads(door[0][3]) == request_body(req())


def test_flags_on_wrap_and_reuse(monkeypatch):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, "on")
    monkeypatch.setenv(flags.KEEPALIVE_ENV, "on")
    model = views._voice_model()
    assert isinstance(model, CachingModel)
    assert model.inner._transport is shared_keepalive()
    assert model.allow_create is False  # a first turn reads a cache, never makes one
    assert views._voice_model(earlier_turn=True).allow_create is True


@pytest.mark.parametrize("value", ["", "off", "1", "true"])
def test_only_the_word_on_switches_them_on(monkeypatch, value):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, value)
    monkeypatch.setenv(flags.KEEPALIVE_ENV, value)
    assert not flags.prompt_cache_enabled()
    assert not flags.keepalive_enabled()


# ---- the cache -------------------------------------------------------------------------------


def test_flag_on_a_cached_round_carries_no_prefix():
    wire = WireTransport()
    store, spawned = _store()
    model = CachingModel(GeminiClient(key=lambda: "k", transport=wire), store=store)
    list(model.stream(req()))  # no cache yet: inline, creation queued
    assert "systemInstruction" in wire.bodies[0] and len(spawned) == 1
    spawned[0]()
    assert wire.caches == 1
    list(model.stream(req()))
    cached = wire.bodies[1]
    assert cached["cachedContent"] == "cachedContents/abc"
    assert set(cached) == {"cachedContent", "contents", "generationConfig"}
    assert model.used == 1


def test_a_tools_off_round_goes_inline_not_cached():
    wire = WireTransport()
    store, spawned = _store()
    model = CachingModel(GeminiClient(key=lambda: "k", transport=wire), store=store)
    list(model.stream(req()))
    spawned[0]()
    list(model.stream(req(allow_tools=False)))
    last = wire.bodies[1]
    assert "cachedContent" not in last and "systemInstruction" in last and "toolConfig" in last


def test_the_key_is_the_prefix_so_tool_sets_never_share():
    recruiter = [{"name": "demo_only", "description": "x", "parameters": {"type": "OBJECT"}}]
    assert key_of("m", "SYS", DECLS) != key_of("m", "SYS", recruiter)
    assert key_of("m", "SYS", DECLS) != key_of("m", "OTHER SPEC", DECLS)
    assert key_of("m", "SYS", DECLS) == key_of("m", "SYS", [dict(d) for d in DECLS])


def test_a_broken_cache_falls_back_inline_in_the_same_round():
    wire = WireTransport()
    store, spawned = _store()
    model = CachingModel(GeminiClient(key=lambda: "k", transport=wire), store=store)
    list(model.stream(req()))
    spawned[0]()
    wire.fail_codes = [404]
    events = list(model.stream(req()))
    assert any(getattr(e, "text", "") == "Hello." for e in events)
    assert "cachedContent" in wire.bodies[1] and "cachedContent" not in wire.bodies[2]
    assert "systemInstruction" in wire.bodies[2]


def test_a_lookup_that_raises_costs_the_round_nothing():
    class Broken:
        def peek(self, *a, **k):
            raise RuntimeError("store down")

    wire = WireTransport()
    model = CachingModel(GeminiClient(key=lambda: "k", transport=wire), store=Broken())
    list(model.stream(req()))
    assert "systemInstruction" in wire.bodies[0]


def test_a_failed_create_leaves_every_round_inline():
    class NoCache(WireTransport):
        def request(self, *a, **k):
            return 500, b""

    wire = NoCache()
    store, spawned = _store()
    model = CachingModel(GeminiClient(key=lambda: "k", transport=wire), store=store)
    list(model.stream(req()))
    spawned[0]()
    list(model.stream(req()))
    assert all("cachedContent" not in b for b in wire.bodies)


def test_a_create_whose_reply_is_not_a_cache_clears_the_key_and_backs_off():
    class NotACache(WireTransport):
        def request(self, *a, **k):
            return 200, b"[]"  # parses, but `["name"]` on a list is a TypeError

    now = [1000.0]
    spawned = []
    store = CacheStore(clock=lambda: now[0], spawn=spawned.append)
    client = GeminiClient(key=lambda: "k", transport=NotACache())
    assert store.peek(client, "m", "SYS", DECLS) is None
    spawned[0]()  # the fault stays inside the create
    assert store.peek(client, "m", "SYS", DECLS) is None and len(spawned) == 1  # backing off
    now[0] += prompt_cache.BASE_BACKOFF_S
    assert store.peek(client, "m", "SYS", DECLS) is None and len(spawned) == 2  # tried again


# ---- the keep-alive transport, on fake connections ------------------------------------------


class FakeResponse:
    def __init__(self, status=200, lines=SSE, will_close=False, fail_after=None):
        self.status, self._lines, self.will_close = status, lines, will_close
        self._fail_after = fail_after

    def __iter__(self):
        for i, line in enumerate(self._lines):
            if self._fail_after is not None and i >= self._fail_after:
                raise http.client.IncompleteRead(b"")
            yield line

    def read(self, n=None):
        return b'{"name": "cachedContents/abc"}'


def send_fails(exc):
    """The request never fully left: `conn.request()` raises."""
    return ("send", exc)


def reply_fails(exc):
    """The request was fully written, then reading the answer failed: `getresponse()` raises."""
    return ("reply", exc)


class FakeConn:
    """A connection over a real socket pair, so the idle check reads a real socket: `peer` is the
    server's end. `plan` is one entry per `request` call: a response to serve, `send_fails(exc)`
    or `reply_fails(exc)`. `written` counts the requests that fully left."""

    made: list = []

    def __init__(self, host, timeout, plan):
        self.host, self.timeout, self.plan = host, timeout, plan
        self.sock, self.peer = socket.socketpair()
        self.closed = False
        self.written = 0
        self._next = None
        FakeConn.made.append(self)

    def request(self, method, path, body=None, headers=None):
        out = self.plan.pop(0)
        if isinstance(out, tuple) and out[0] == "send":
            raise out[1]
        self.written += 1
        self.path = path
        self._next = out

    def getresponse(self):
        out = self._next
        if isinstance(out, tuple) and out[0] == "reply":
            raise out[1]
        return out

    def close(self):
        self.closed = True
        self.sock.close()
        self.peer.close()


@pytest.fixture(autouse=True)
def _close_fakes():
    FakeConn.made = []
    yield
    for conn in FakeConn.made:
        conn.close()


class Clock:
    def __init__(self):
        self.now = 1000.0

    def __call__(self):
        return self.now


def transport(*per_connection, clock=None):
    """A KeepAliveTransport whose n-th new connection plays `per_connection[n]`."""
    queue = [list(p) for p in per_connection]
    return KeepAliveTransport(
        connect=lambda host, timeout: FakeConn(host, timeout, queue.pop(0)),
        clock=clock or Clock(),
    )


URL = "https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent?alt=sse"
HEADERS = {"x-goog-api-key": "SECRET-KEY-VALUE"}


def test_a_second_round_reuses_the_connection():
    t = transport([FakeResponse(), FakeResponse()])
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert len(FakeConn.made) == 1 and FakeConn.made[0].written == 2
    assert FakeConn.made[0].path == "/v1beta/models/m:streamGenerateContent?alt=sse"
    assert not FakeConn.made[0].closed


def test_a_server_that_closes_is_not_reused():
    t = transport([FakeResponse(will_close=True)], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed


def test_a_failed_send_on_a_reused_connection_is_sent_once_more_on_a_fresh_one():
    t = transport([FakeResponse(), send_fails(BrokenPipeError("gone"))], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed
    # Round one, then round two once: the failed send never fully left.
    assert [c.written for c in FakeConn.made] == [1, 1]


def test_the_one_retry_that_also_fails_to_send_is_the_last():
    t = transport(
        [FakeResponse(), send_fails(BrokenPipeError("gone"))],
        [send_fails(ConnectionResetError("again"))],
        [FakeResponse()],
    )
    list(t.lines(URL, HEADERS, b"{}", 5))
    with pytest.raises(ModelFailure, match="could not be reached"):
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2


@pytest.mark.parametrize(
    "exc",
    [
        http.client.RemoteDisconnected("closed without a reply"),
        ConnectionResetError("reset"),
        ssl.SSLError("bad record"),
        http.client.BadStatusLine("garbage"),
    ],
    ids=["remote-disconnected", "reset", "ssl", "bad-status-line"],
)
def test_a_reply_that_fails_after_a_full_send_is_never_sent_again(exc):
    t = transport([FakeResponse(), reply_fails(exc)], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    with pytest.raises(ModelFailure, match="could not be reached"):
        list(t.lines(URL, HEADERS, b"{}", 5))
    # The server may have the second round: it went out once and only once.
    assert len(FakeConn.made) == 1 and FakeConn.made[0].written == 2
    assert FakeConn.made[0].closed


def test_a_cache_create_whose_reply_is_lost_is_never_posted_twice():
    t = transport(
        [FakeResponse(), reply_fails(http.client.RemoteDisconnected("lost"))], [FakeResponse()]
    )
    client = GeminiClient(key=lambda: "k", transport=t)
    assert client.create_cache("m", "SYS", DECLS) == "cachedContents/abc"
    with pytest.raises(ModelFailure):
        client.create_cache("m", "SYS", DECLS)
    assert len(FakeConn.made) == 1 and FakeConn.made[0].written == 2  # no orphan third create


def test_a_fresh_connection_that_fails_is_not_retried_and_hides_the_key():
    t = transport([send_fails(ConnectionResetError("SECRET-KEY-VALUE leaked?"))], [FakeResponse()])
    with pytest.raises(ModelFailure) as caught:
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert "SECRET-KEY-VALUE" not in str(caught.value) and len(FakeConn.made) == 1


def test_a_timeout_on_a_reused_connection_is_not_retried():
    t = transport([FakeResponse(), send_fails(TimeoutError("slow"))], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    with pytest.raises(ModelFailure):
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 1


def test_an_idle_connection_the_server_closed_is_not_reused():
    t = transport([FakeResponse(), FakeResponse()], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    FakeConn.made[0].peer.close()  # the server hung up while it sat idle
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed
    assert [c.written for c in FakeConn.made] == [1, 1]


def test_an_idle_connection_with_stray_bytes_waiting_is_not_reused():
    t = transport([FakeResponse(), FakeResponse()], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    FakeConn.made[0].peer.sendall(b"HTTP/1.1 408 Request Timeout\r\n\r\n")
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2 and FakeConn.made[0].written == 1


def test_a_connection_idle_past_the_cap_is_dropped_and_one_inside_it_reused():
    clock = Clock()
    t = transport([FakeResponse(), FakeResponse()], [FakeResponse()], clock=clock)
    list(t.lines(URL, HEADERS, b"{}", 5))
    clock.now += m.MAX_IDLE_S - 1
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 1  # inside the cap: reused
    clock.now += m.MAX_IDLE_S + 1
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed
    assert [c.written for c in FakeConn.made] == [2, 1]


def test_an_http_error_says_the_status_and_drops_the_connection():
    t = transport([FakeResponse(status=429)])
    with pytest.raises(ModelFailure, match="HTTP 429"):
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert FakeConn.made[0].closed


def test_an_abandoned_stream_is_closed_not_reused():
    t = transport([FakeResponse(lines=SSE * 3)], [FakeResponse()])
    stream = t.lines(URL, HEADERS, b"{}", 5)
    next(stream)
    stream.close()
    assert FakeConn.made[0].closed
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2


def test_a_cut_body_is_a_model_failure_and_closes():
    t = transport([FakeResponse(lines=SSE * 2, fail_after=1)])
    with pytest.raises(ModelFailure, match="stopped answering"):
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert FakeConn.made[0].closed


def test_threads_never_share_a_connection():
    t = transport([FakeResponse(), FakeResponse()], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    other = []
    worker = threading.Thread(target=lambda: other.append(list(t.lines(URL, HEADERS, b"{}", 5))))
    worker.start()
    worker.join()
    assert len(FakeConn.made) == 2
    list(t.lines(URL, HEADERS, b"{}", 5))  # back on this thread: its own connection again
    assert len(FakeConn.made) == 2


def test_a_plain_request_returns_status_and_body_and_reuses():
    t = transport([FakeResponse(), FakeResponse(status=500)])
    assert t.request("POST", URL, HEADERS, b"{}", 5) == (200, b'{"name": "cachedContents/abc"}')
    assert t.request("POST", URL, HEADERS, b"{}", 5) == (500, b"")
    assert len(FakeConn.made) == 1


# ---- the keep-alive transport, against a real HTTP server on loopback -----------------------


class LoopbackServer:
    """A plain HTTP/1.1 server on 127.0.0.1. `answer(n)` decides the n-th request (1-based, counted
    over all connections): `"ok"` answers it and keeps the connection, `"drop"` closes the
    connection after reading the whole request and before any status line, `"ok-then-close"`
    answers it then closes the connection while it sits idle (`closed` is set after)."""

    BODY = SSE[0]

    def __init__(self, answer):
        self.answer = answer
        self.seen: list[tuple[int, bytes]] = []  # (connection number, body), in arrival order
        self.closed = threading.Event()
        self._srv = socket.socket()
        self._srv.bind(("127.0.0.1", 0))
        self._srv.listen(5)
        self.port = self._srv.getsockname()[1]
        self.url = f"http://127.0.0.1:{self.port}/v1beta/models/m:streamGenerateContent?alt=sse"
        self._conns = 0
        threading.Thread(target=self._accept, daemon=True).start()

    def _accept(self):
        while True:
            try:
                conn, _ = self._srv.accept()
            except OSError:
                return
            self._conns += 1
            threading.Thread(target=self._serve, args=(conn, self._conns), daemon=True).start()

    def _serve(self, conn, number):
        with conn, conn.makefile("rb") as f:
            while f.readline():
                headers = {}
                while (line := f.readline()) not in (b"\r\n", b""):
                    name, value = line.decode().split(":", 1)
                    headers[name.strip().lower()] = value.strip()
                self.seen.append((number, f.read(int(headers.get("content-length", 0)))))
                what = self.answer(len(self.seen))
                if what == "drop":
                    return
                conn.sendall(
                    b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
                    b"Content-Length: %d\r\n\r\n%s" % (len(self.BODY), self.BODY)
                )
                if what == "ok-then-close":
                    conn.shutdown(socket.SHUT_RDWR)
                    self.closed.set()
                    return

    def close(self):
        self._srv.close()


def _plain_http(made):
    def connect(host, timeout):
        conn = http.client.HTTPConnection(host, timeout=timeout)
        made.append(conn)
        return conn

    return connect


def test_loopback_a_request_the_server_read_and_dropped_is_not_sent_again():
    """The review's probe: the server reads round two in full, then drops the connection before a
    status line. Round two fails, and the server saw it exactly once."""
    server = LoopbackServer(lambda n: "drop" if n == 2 else "ok")
    made = []
    t = KeepAliveTransport(connect=_plain_http(made))
    try:
        assert list(t.lines(server.url, {"x-goog-api-key": "K"}, b'{"round":1}', 5)) == SSE
        with pytest.raises(ModelFailure, match="could not be reached"):
            list(t.lines(server.url, {"x-goog-api-key": "K"}, b'{"round":2}', 5))
        time.sleep(0.2)  # a resend, had there been one, would have landed by now
        assert [body for _, body in server.seen] == [b'{"round":1}', b'{"round":2}']
    finally:
        for conn in made:
            conn.close()
        server.close()


def test_loopback_a_connection_the_server_closed_while_idle_is_replaced_not_reused():
    server = LoopbackServer(lambda n: "ok-then-close" if n == 1 else "ok")
    made = []
    t = KeepAliveTransport(connect=_plain_http(made))
    try:
        assert list(t.lines(server.url, {}, b'{"round":1}', 5)) == SSE
        assert server.closed.wait(5)
        # Wait, bounded, until the close reached this end: then the idle check must see it.
        deadline = time.monotonic() + 5
        with selectors.DefaultSelector() as selector:
            selector.register(made[0].sock, selectors.EVENT_READ)
            while not selector.select(0.05) and time.monotonic() < deadline:
                pass
        assert list(t.lines(server.url, {}, b'{"round":2}', 5)) == SSE
        assert server.seen == [(1, b'{"round":1}'), (2, b'{"round":2}')]
    finally:
        for conn in made:
            conn.close()
        server.close()


def test_loopback_a_live_connection_is_reused():
    server = LoopbackServer(lambda n: "ok")
    made = []
    t = KeepAliveTransport(connect=_plain_http(made))
    try:
        for n in (1, 2, 3):
            assert list(t.lines(server.url, {}, b'{"round":%d}' % n, 5)) == SSE
        assert [number for number, _ in server.seen] == [1, 1, 1] and len(made) == 1
    finally:
        for conn in made:
            conn.close()
        server.close()


# ---- the doors: what each site builds --------------------------------------------------------


class RecordingStore:
    """A prompt-cache store that serves no cache and records, per lookup, whether the round was
    allowed to make one."""

    def __init__(self):
        self.creates: list[bool] = []

    def peek(self, client, model, system, declarations, create=True):
        self.creates.append(create)
        return None

    def invalidate(self, *a):
        pass


@pytest.fixture
def cache_on(monkeypatch):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, "on")
    store = RecordingStore()
    monkeypatch.setattr(prompt_cache, "STORE", store)
    return store


@pytest.mark.django_db
def test_the_door_makes_no_cache_on_a_conversations_first_turn(auth_client, engine, cache_on):
    from tests.test_agents_relay_api import say_turn

    engine.rounds = [m.say("Nothing today.")]
    first = say_turn(auth_client, "what is on today")
    assert first[-1][1]["status"] == "done"
    assert cache_on.creates and not any(cache_on.creates)
    conversation = first[0][1]["conversation_id"]
    looked = len(cache_on.creates)
    engine.rounds = [m.say("Still nothing.")]
    assert say_turn(auth_client, "and tomorrow", conversation)[-1][1]["status"] == "done"
    assert cache_on.creates[looked:] and all(cache_on.creates[looked:])


@pytest.mark.django_db
def test_the_rest_of_a_relayed_turn_gets_the_doors_model_and_first_turn_rule(
    auth_client, engine, cache_on
):
    from tests.test_agents_relay_api import attach, of, paused, post_result, say_turn

    attach(auth_client)
    events, turn_id, requests = paused(engine, auth_client, m.call("car_status", {}))
    looked = len(cache_on.creates)
    engine.rounds = [m.say("The engine is warm.")]
    rest = post_result(auth_client, turn_id, requests[0]["call_id"], words="Warm.")
    assert b"The engine is warm." in b"".join(rest.streaming_content)
    # The resumed rounds went through the cache layer, and a first turn makes no cache.
    assert cache_on.creates[looked:] == [False]

    engine.rounds = [m.call("car_status", {})]
    second = say_turn(auth_client, "and now", events[0][1]["conversation_id"])
    request = of(second, "tool_request")[0]
    looked = len(cache_on.creates)
    engine.rounds = [m.say("Still warm.")]
    rest = post_result(auth_client, second[0][1]["turn_id"], request["call_id"], words="Warm.")
    assert b"Still warm." in b"".join(rest.streaming_content)
    assert cache_on.creates[looked:] == [True]


@pytest.mark.django_db
@pytest.mark.parametrize("earlier", [False, True], ids=["first-turn", "later-turn"])
def test_the_draft_and_the_turn_get_the_same_model(
    auth_client, stream, engine, cache_on, monkeypatch, earlier
):
    from agents.legion import preempt
    from agents.voice import pipeline
    from tests.test_engine_voice_stream import _events, _post, utterance

    monkeypatch.setenv(flags.KEEPALIVE_ENV, "on")
    transports = []

    def client(key, transport=None):
        transports.append(transport)
        return m.FakeModel(engine.rounds)

    monkeypatch.setattr("agents.views.GeminiClient", client)
    factories = {}

    def drafter_for(request, data, options, model_for):
        factories["draft"] = model_for
        return None

    real_voice_turn = pipeline.voice_turn

    def voice_turn(request, utterance, model_for, *a, **kw):
        factories["turn"] = model_for
        return real_voice_turn(request, utterance, model_for, *a, **kw)

    monkeypatch.setattr(preempt, "drafter_for", drafter_for)
    monkeypatch.setattr(pipeline, "voice_turn", voice_turn)
    fields = {}
    if earlier:
        engine.rounds = [m.say("First.")]
        fields["conversation_id"] = _events(_post(auth_client, utterance()))[1][1][
            "conversation_id"
        ]
    engine.rounds = [m.say("Nothing is on today.")]
    events = _events(_post(auth_client, utterance(**fields)))
    assert events[-1][0] == "done"
    draft, turn = factories["draft"](), factories["turn"]()
    for model in (draft, turn):
        assert isinstance(model, CachingModel)
        assert model.allow_create is earlier
    assert transports and all(t is shared_keepalive() for t in transports)


def test_a_database_fault_on_the_doors_earlier_turn_check_reads_as_a_first_turn(monkeypatch):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, "on")

    def lost(*a, **k):
        raise DatabaseError("connection lost")

    monkeypatch.setattr(views, "existing_conversation", lost)
    model = views._voice_model_for(None, {"conversation_id": "c1", "client": "phone"})()
    assert isinstance(model, CachingModel) and model.allow_create is False


def test_a_database_fault_on_a_relayed_turns_earlier_turn_check_reads_as_a_first_turn(
    monkeypatch,
):
    from agents import relay_views

    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, "on")

    class LostTurns:
        def filter(self, **kw):
            raise DatabaseError("connection lost")

    class Resumed(Exception):
        pass

    models = []

    def resume(request, turn, paused, model, **kw):
        models.append(model)
        raise Resumed

    monkeypatch.setattr(relay_views.relay_resume, "resume", resume)
    turn = SimpleNamespace(seq=2, conversation=SimpleNamespace(turns=LostTurns()))
    recorded = SimpleNamespace(resume={"state": {}}, fresh=None)
    with pytest.raises(Resumed):
        next(relay_views._rest_of_turn(None, turn, recorded, 0.0))
    assert isinstance(models[0], CachingModel) and models[0].allow_create is False
