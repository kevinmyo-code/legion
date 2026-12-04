"""The agents voice door's two speed switches, both dark: `LEGION_AGENTS_PROMPT_CACHE` (the web
assistant's `CachingModel` on the door's model) and `LEGION_AGENTS_KEEPALIVE` (one reused HTTPS
connection per thread). Flags off, the door is the bare `GeminiClient` over `urlopen` and its
requests are byte for byte today's. Google is never called: the transport and the connection are
fakes, and every word here is invented."""

from __future__ import annotations

import http.client
import json
import threading

import pytest

from agents import views
from agents.legion import flags
from agents.runtime.model import (
    GeminiClient,
    KeepAliveTransport,
    ModelFailure,
    ModelRequest,
    UrllibTransport,
    request_body,
)
from assistant.prompt_cache import CacheStore, CachingModel, key_of

DECLS = [{"name": "read_calendar", "description": "Reads the day.", "parameters": {"type": "OBJECT"}}]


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


def test_both_flags_off_is_the_bare_client_over_urlopen(monkeypatch):
    monkeypatch.delenv(flags.PROMPT_CACHE_ENV, raising=False)
    monkeypatch.delenv(flags.KEEPALIVE_ENV, raising=False)
    model = views._voice_model()
    assert type(model) is GeminiClient
    assert type(model._transport) is UrllibTransport


def test_flags_on_wrap_and_reuse(monkeypatch):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, "on")
    monkeypatch.setenv(flags.KEEPALIVE_ENV, "on")
    model = views._voice_model()
    assert isinstance(model, CachingModel)
    assert isinstance(model.inner._transport, KeepAliveTransport)


@pytest.mark.parametrize("value", ["", "off", "1", "true"])
def test_only_the_word_on_switches_them_on(monkeypatch, value):
    monkeypatch.setenv(flags.PROMPT_CACHE_ENV, value)
    monkeypatch.setenv(flags.KEEPALIVE_ENV, value)
    assert not flags.prompt_cache_enabled()
    assert not flags.keepalive_enabled()


# ---- the cache -------------------------------------------------------------------------------


def test_flag_off_requests_are_todays_bytes(monkeypatch):
    monkeypatch.delenv(flags.PROMPT_CACHE_ENV, raising=False)
    wire = WireTransport()
    model = GeminiClient(key=lambda: "k", transport=wire)
    list(model.stream(req()))
    assert wire.bodies == [request_body(req())]
    assert "systemInstruction" in wire.bodies[0] and "tools" in wire.bodies[0]
    assert "cachedContent" not in wire.bodies[0]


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


# ---- the keep-alive transport ----------------------------------------------------------------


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


class FakeConn:
    """`outcomes` is one entry per `request` call: an exception to raise or a response to serve."""

    made: list = []

    def __init__(self, host, timeout, outcomes):
        self.host, self.timeout, self.outcomes = host, timeout, outcomes
        self.sock = None
        self.closed = False
        self.sent: list = []
        FakeConn.made.append(self)

    def request(self, method, path, body=None, headers=None):
        self.sent.append((method, path, body, headers))
        out = self.outcomes.pop(0)
        if isinstance(out, BaseException):
            raise out
        self._resp = out

    def getresponse(self):
        return self._resp

    def close(self):
        self.closed = True


def transport(*per_connection):
    """A KeepAliveTransport whose n-th new connection plays `per_connection[n]`."""
    FakeConn.made = []
    queue = [list(p) for p in per_connection]
    return KeepAliveTransport(connect=lambda host, timeout: FakeConn(host, timeout, queue.pop(0)))


URL = "https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent?alt=sse"
HEADERS = {"x-goog-api-key": "SECRET-KEY-VALUE"}


def test_a_second_round_reuses_the_connection():
    t = transport([FakeResponse(), FakeResponse()])
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert len(FakeConn.made) == 1 and len(FakeConn.made[0].sent) == 2
    assert FakeConn.made[0].sent[0][1] == "/v1beta/models/m:streamGenerateContent?alt=sse"
    assert not FakeConn.made[0].closed


def test_a_server_that_closes_is_not_reused():
    t = transport([FakeResponse(will_close=True)], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed


def test_a_dead_reused_connection_retries_once_on_a_fresh_one():
    t = transport(
        [FakeResponse(), http.client.RemoteDisconnected("gone")],
        [FakeResponse()],
    )
    list(t.lines(URL, HEADERS, b"{}", 5))
    assert list(t.lines(URL, HEADERS, b"{}", 5)) == SSE
    assert len(FakeConn.made) == 2 and FakeConn.made[0].closed


def test_a_fresh_connection_that_fails_is_not_retried_and_hides_the_key():
    t = transport([ConnectionResetError("SECRET-KEY-VALUE leaked?")], [FakeResponse()])
    with pytest.raises(ModelFailure) as caught:
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert "SECRET-KEY-VALUE" not in str(caught.value) and len(FakeConn.made) == 1


def test_a_timeout_on_a_reused_connection_is_not_retried():
    t = transport([FakeResponse(), TimeoutError("slow")], [FakeResponse()])
    list(t.lines(URL, HEADERS, b"{}", 5))
    with pytest.raises(ModelFailure):
        list(t.lines(URL, HEADERS, b"{}", 5))
    assert len(FakeConn.made) == 1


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
