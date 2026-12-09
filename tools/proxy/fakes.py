"""Test doubles for the proxy tests: fake clock, fake upstream server, harness mixin.

Everything is local: servers bind 127.0.0.1 on ephemeral ports. Tokens are obvious dummies.
"""
import contextlib
import datetime
import http.client
import io
import json
import socketserver
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import proxy

REFRESH = "test-refresh-token"
T0 = 1_800_000_000.0


class FakeClock:
    def __init__(self, t=T0):
        self.t = t

    def monotonic(self):
        return self.t

    def time(self):
        return self.t

    def advance(self, seconds):
        self.t += seconds

    def iso_in(self, seconds):
        dt = datetime.datetime.fromtimestamp(self.t + seconds, datetime.timezone.utc)
        return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


class Drip:
    """A body sent slowly: `count` chunks of one byte, `delay` seconds apart (Content-Length is the full size)."""

    def __init__(self, count, delay):
        self.count, self.delay = count, delay

    def __len__(self):
        return self.count


class Truncated:
    """A body cut short: declares `declared` bytes (Content-Length) but sends only `data`, then closes."""

    def __init__(self, data, declared):
        self.data, self.declared = data, declared


class ChunkedCut:
    """A chunked reply that ends mid-stream: one chunk header promising more than is sent, then close."""

    def __init__(self, data):
        self.data = data


class FakeUpstream:
    """Stands in for data.rtt.io. `board` is a list of scripted replies (last one repeats) or a callable."""

    def __init__(self, clock):
        self.clock = clock
        self.exchanges = []  # headers dicts of exchange calls
        self.requests = []  # (path_with_query, headers dict) of non-exchange calls
        self.exchange_status = 200
        self.exchange_body = None  # None -> a normal body
        self.valid_for = 600  # seconds, None -> omit validUntil, "junk" -> unparseable
        self.board = [(200, {"Content-Type": "application/json"}, b'{"services":[]}')]
        self.gate = threading.Event()  # exchange waits on this when `gate_exchange`
        self.gate_exchange = False
        self.exchange_started = threading.Event()
        self.board_wait = None  # Event the board handler waits on (slow upstream)
        self.lock = threading.Lock()
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                outer._handle(self)

        class Quick(ThreadingHTTPServer):
            def server_bind(self):  # skip the slow getfqdn() in HTTPServer.server_bind
                socketserver.TCPServer.server_bind(self)
                self.server_name, self.server_port = "127.0.0.1", self.server_address[1]

        self.server = Quick(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        self.base = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        self.thread.start()

    def stop(self):
        self.gate.set()
        if self.board_wait:
            self.board_wait.set()
        self.server.shutdown()
        self.server.server_close()

    def _reply(self, h, status, headers, body):
        h.send_response(status)
        for k, v in headers.items():
            h.send_header(k, v)
        if isinstance(body, Truncated):
            h.send_header("Content-Length", str(body.declared))
        elif isinstance(body, ChunkedCut):
            h.send_header("Transfer-Encoding", "chunked")
        elif body is not None:
            h.send_header("Content-Length", str(len(body)))
        h.end_headers()
        h.close_connection = True
        if isinstance(body, Truncated):
            h.wfile.write(body.data)
        elif isinstance(body, ChunkedCut):
            h.wfile.write(b"%x\r\n" % (len(body.data) + 50) + body.data)  # promises 50 more bytes, never sent
        elif isinstance(body, Drip):
            try:
                for _ in range(body.count):
                    h.wfile.write(b"x")
                    h.wfile.flush()
                    time.sleep(body.delay)
            except OSError:
                pass
        elif body:
            h.wfile.write(body)

    def _handle(self, h):
        headers = {k.lower(): v for k, v in h.headers.items()}
        if h.path.split("?")[0] == "/api/get_access_token":
            with self.lock:
                self.exchanges.append(headers)
                n = len(self.exchanges)
            self.exchange_started.set()
            if self.gate_exchange:
                self.gate.wait(5)
            if self.exchange_body is not None:
                body = self.exchange_body
            else:
                doc = {"token": f"test-access-token-{n}", "entitlements": []}
                if self.valid_for == "junk":
                    doc["validUntil"] = "not a date"
                elif self.valid_for is not None:
                    doc["validUntil"] = self.clock.iso_in(self.valid_for)
                body = json.dumps(doc).encode()
            self._reply(h, self.exchange_status, {"Content-Type": "application/json"}, body)
            return
        with self.lock:
            self.requests.append((h.path, headers))
            idx = len(self.requests) - 1
        if self.board_wait:
            self.board_wait.wait(5)
        reply = self.board(h.path, headers, idx) if callable(self.board) else self.board[min(idx, len(self.board) - 1)]
        status, hdrs, body = reply
        self._reply(h, status, hdrs, body)


class Resp:
    def __init__(self, status, headers, body):
        self.status, self.headers, self.body = status, headers, body

    def json(self):
        return json.loads(self.body)


class HarnessCase(unittest.TestCase):
    """Starts a fake upstream and a proxy in threads; `self.cfg(**overrides)` rebuilds the proxy."""

    def setUp(self):
        self.clock = FakeClock()
        self.up = FakeUpstream(self.clock)
        self.addCleanup(self.up.stop)
        self.server = None
        self.logs = []
        self.start()

    def wait_logs(self, count=1, timeout=3.0):
        """The server writes its log line after it sends the reply, so poll (real time, bounded) before asserting on it."""
        end = time.monotonic() + timeout
        while len(self.logs) < count and time.monotonic() < end:
            time.sleep(0.01)

    def start(self, upstream_timeout=5.0, log="list", **overrides):
        self.stop_proxy()
        values = dict(
            refresh_token=REFRESH, port=0, upstream_base=self.up.base,
            rate_per_ip_per_min=1000, rate_global_per_min=1000, cache_seconds=0,
        )
        values.update(overrides)
        self.config = proxy.Config(**values)
        self.server = proxy.make_server(
            self.config, clock=self.clock, upstream_timeout=upstream_timeout,
            log=self.logs.append if log == "list" else log)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        self.thread.start()

    def stop_proxy(self):
        if self.server:
            self.server.shutdown()
            self.server.server_close()
            self.server = None

    def tearDown(self):
        self.stop_proxy()

    def request(self, path, method="GET", headers=None, body=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            conn.request(method, path, body=body, headers=headers or {})
            r = conn.getresponse()
            data = r.read()
            return Resp(r.status, {k.lower(): v for k, v in r.getheaders()}, data)
        finally:
            conn.close()

    def get(self, path, headers=None):
        return self.request(path, headers=headers)

    @contextlib.contextmanager
    def captured(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            yield out, err
