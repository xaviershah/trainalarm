#!/usr/bin/env python3
"""RTT token proxy: a small reference implementation (Python 3 standard library only).

It holds the Realtime Trains refresh token server-side, exchanges it for short-lived access tokens, and
forwards exactly two read-only GET endpoints so that no RTT token has to ship inside an app.

This is NOT a hardened production server. Run it on loopback, or put a TLS-terminating reverse proxy with
connection limits in front of it (see README.md). See README.md for the design notes.
"""
import dataclasses
import datetime
import http.client
import ipaddress
import json
import math
import os
import re
import socketserver
import sys
import threading
import time
import urllib.parse
from collections import OrderedDict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# Exact allowlist: path -> permitted query parameter names (what the apps send).
ALLOWED = {
    "/gb-nr/location": frozenset({"code", "timeFrom", "filterTo"}),
    "/gb-nr/service": frozenset({"uniqueIdentity"}),
}
EXCHANGE_PATH = "/api/get_access_token"
MAX_VALUE_CHARS = 128
MAX_QUERY_BYTES = 512
MAX_UPSTREAM_BODY = 2 * 1024 * 1024
MAX_CACHED_BODY = 256 * 1024  # larger bodies are served but not cached (bounds cache memory)
FALLBACK_TTL = 15 * 60  # same constants as the apps
MAX_TTL = 19 * 60
EARLY_REFRESH = 60
CACHE_MAX_ENTRIES = 256
LOG_PATH_CHARS = 100

LOOPBACK_HOSTS = {"localhost", "127.0.0.1", "::1"}
RETRY_AFTER_RE = re.compile(r"[0-9]{1,6}")
RATE_NAME_RE = re.compile(r"X-RateLimit-[A-Za-z-]+", re.IGNORECASE)
RATE_VALUE_RE = re.compile(r"[0-9]{1,10}")
CONTENT_TYPE_RE = re.compile(
    r"[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+(?:[ ]?;[ ]?[A-Za-z0-9_.-]+=[A-Za-z0-9_.\-\"]+)*")


class ConfigError(Exception):
    """A configuration problem. Messages never contain secrets or the offending value."""


class UpstreamError(Exception):
    """Upstream failed. `kind` is only an exception class name, safe to log."""

    def __init__(self, kind):
        super().__init__(kind)
        self.kind = kind


@dataclasses.dataclass
class Config:
    refresh_token: str = dataclasses.field(default="", repr=False)
    port: int = 8787
    bind: str = "127.0.0.1"
    allow_public_bind: bool = False
    upstream_base: str = "https://data.rtt.io"
    rate_per_ip_per_min: int = 10
    rate_global_per_min: int = 10
    cache_seconds: int = 8
    trust_forwarded_for: bool = False
    ip_table_max: int = 10_000
    upstream_deadline: float = 10.0  # total wall-clock seconds per upstream call, body read included

    def validate(self):
        """Returns (scheme, host, port) of the upstream."""
        if not self.refresh_token or not self.refresh_token.strip():
            raise ConfigError("RTT_REFRESH_TOKEN is required")
        if not 0 <= self.port <= 65535:
            raise ConfigError("PORT must be between 0 and 65535")
        if min(self.rate_per_ip_per_min, self.rate_global_per_min, self.cache_seconds) < 0 or self.ip_table_max < 1 \
                or self.upstream_deadline <= 0:
            raise ConfigError("rate, cache and table limits must not be negative")
        if self._is_public_bind() and not self.allow_public_bind:
            raise ConfigError("refusing to bind to all interfaces; set ALLOW_PUBLIC_BIND=1 to allow it")
        try:
            parts = urllib.parse.urlsplit(self.upstream_base)
            host, port = parts.hostname, parts.port
        except ValueError:
            raise ConfigError("UPSTREAM_BASE is not a valid URL") from None
        if parts.scheme not in ("https", "http") or not host:
            raise ConfigError("UPSTREAM_BASE must be an https URL with a host")
        if parts.username is not None or parts.password is not None or parts.query or parts.fragment \
                or parts.path not in ("", "/"):
            raise ConfigError("UPSTREAM_BASE must be only scheme, host and optional port")
        if parts.scheme == "http" and host not in LOOPBACK_HOSTS:
            raise ConfigError("UPSTREAM_BASE must be https unless the host is loopback")
        return parts.scheme, host, port or (443 if parts.scheme == "https" else 80)

    def _is_public_bind(self):
        """Public unless the bind is exactly 'localhost' or a loopback IP literal (so '', '0', hostnames are public)."""
        if self.bind == "localhost":
            return False
        try:
            return not ipaddress.ip_address(self.bind).is_loopback
        except ValueError:
            return True


def load_config(env):
    def integer(name, default):
        raw = env.get(name)
        if raw is None or raw == "":
            return default
        try:
            return int(raw)
        except ValueError:
            raise ConfigError(f"{name} must be an integer") from None

    config = Config(
        refresh_token=(env.get("RTT_REFRESH_TOKEN") or "").strip(),
        port=integer("PORT", 8787),
        bind=env.get("BIND") or "127.0.0.1",
        allow_public_bind=env.get("ALLOW_PUBLIC_BIND") == "1",
        upstream_base=env.get("UPSTREAM_BASE") or "https://data.rtt.io",
        rate_per_ip_per_min=integer("RATE_PER_IP_PER_MIN", 10),
        rate_global_per_min=integer("RATE_GLOBAL_PER_MIN", 10),
        cache_seconds=integer("CACHE_SECONDS", 8),
        trust_forwarded_for=env.get("TRUST_FORWARDED_FOR") == "1",
    )
    config.validate()
    return config


class SystemClock:
    def monotonic(self):
        return time.monotonic()

    def time(self):
        return time.time()


def parse_valid_until(value):
    if not isinstance(value, str):
        return None
    try:
        dt = datetime.datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=datetime.timezone.utc)
    return dt.timestamp()


class TokenCache:
    """Caches the access token; a lock around the exchange makes it single flight."""

    def __init__(self, exchange, clock):
        self._exchange = exchange  # () -> (token, validUntil raw value)
        self._clock = clock
        self._lock = threading.Lock()
        self._token = None
        self._expires = 0.0

    def get(self):
        with self._lock:
            now = self._clock.time()
            if self._token is not None and now < self._expires:
                return self._token
            token, valid_until = self._exchange()
            valid = parse_valid_until(valid_until)
            ttl = FALLBACK_TTL if valid is None else min(valid - EARLY_REFRESH - now, MAX_TTL)
            self._token, self._expires = token, now + ttl
            return token

    def invalidate(self, rejected):
        """Compare-and-clear: only drop the cached token if it is the one that was rejected."""
        with self._lock:
            if self._token == rejected:
                self._token = None


class RateLimiter:
    """Token buckets per key, capacity = rate per minute. The key table is capped (oldest idle evicted)."""

    def __init__(self, per_minute, clock, max_keys=None):
        self._rate = per_minute / 60.0
        self._capacity = float(per_minute)
        self._clock = clock
        self._max = max_keys
        self._lock = threading.Lock()
        self._table = OrderedDict()  # key -> [tokens, stamp]

    def allow(self, key):
        """Returns 0 if allowed, else the Retry-After seconds."""
        with self._lock:
            now = self._clock.monotonic()
            entry = self._table.get(key)
            if entry is None:
                entry = [self._capacity, now]
            else:
                entry[0] = min(self._capacity, entry[0] + (now - entry[1]) * self._rate)
                entry[1] = now
            self._table[key] = entry
            self._table.move_to_end(key)
            while self._max is not None and len(self._table) > self._max:
                self._table.popitem(last=False)
            if entry[0] >= 1.0:
                entry[0] -= 1.0
                return 0
            if self._rate <= 0:
                return 60
            return max(1, math.ceil((1.0 - entry[0]) / self._rate))

    def size(self):
        with self._lock:
            return len(self._table)


def client_key(text):
    """Rate-limit key: IPv4-mapped IPv6 becomes the IPv4 string, other IPv6 is keyed on its /64."""
    try:
        ip = ipaddress.ip_address(text)
    except ValueError:
        return text
    if ip.version == 6:
        if ip.ipv4_mapped is not None:
            return str(ip.ipv4_mapped)
        return str(ipaddress.IPv6Network((int(ip) >> 64 << 64, 64)))
    return str(ip)


class Reply:
    def __init__(self, status, body=None, content_type=None, headers=()):
        self.status, self.body, self.content_type, self.headers = status, body, content_type, list(headers)


def json_reply(status, error, headers=()):
    return Reply(status, json.dumps({"error": error}).encode(), "application/json", headers)


def picked_headers(pairs):
    """Strict allowlist of upstream response headers, first occurrence of each wins."""
    out = {}
    for name, value in pairs:
        if name.lower() == "retry-after" and RETRY_AFTER_RE.fullmatch(value):
            out.setdefault("Retry-After", value)
        elif RATE_NAME_RE.fullmatch(name) and RATE_VALUE_RE.fullmatch(value):
            out.setdefault(name, value)
    return list(out.items())


class Core:
    def __init__(self, config, clock, upstream_timeout, log):
        self.config = config
        self.clock = clock
        self.timeout = upstream_timeout
        self.log = log
        self.scheme, self.host, self.upstream_port = config.validate()
        self.tokens = TokenCache(self._exchange, clock)
        self.ip_limiter = RateLimiter(config.rate_per_ip_per_min, clock, config.ip_table_max)
        self.global_limiter = RateLimiter(config.rate_global_per_min, clock)
        self._cache = {}
        self._cache_lock = threading.Lock()

    # upstream -----------------------------------------------------------------------------
    def _http_get(self, target, bearer):
        cls = http.client.HTTPSConnection if self.scheme == "https" else http.client.HTTPConnection
        deadline = time.monotonic() + self.config.upstream_deadline

        def remaining():
            left = deadline - time.monotonic()
            if left <= 0:
                raise UpstreamError("DeadlineExceeded")
            return left

        conn = cls(self.host, self.upstream_port, timeout=min(self.timeout, remaining()))
        try:
            conn.request("GET", target, headers={"Authorization": f"Bearer {bearer}", "Accept": "application/json"})
            sock = conn.sock  # getresponse() detaches it from conn when the reply is not keep-alive
            sock.settimeout(min(self.timeout, remaining()))
            resp = conn.getresponse()
            chunks, size = [], 0
            while True:
                if resp.isclosed():  # the reply ended and http.client closed the socket: touching it would raise EBADF on Python 3.12+
                    break
                sock.settimeout(min(self.timeout, remaining()))
                chunk = resp.read1(65536)
                if not chunk:
                    break
                chunks.append(chunk)
                size += len(chunk)
                if size > MAX_UPSTREAM_BODY:
                    raise UpstreamError("BodyTooLarge")
            if resp.length:  # read1() does not raise on early EOF: bytes still owed means a truncated body
                raise UpstreamError("IncompleteRead")
            body = b"".join(chunks)
            remaining()  # a body that finished after the deadline still counts as too slow
            return resp.status, resp.getheaders(), body
        except UpstreamError:
            raise
        except (OSError, http.client.HTTPException, ValueError) as e:
            raise UpstreamError(type(e).__name__) from None
        finally:
            conn.close()

    def _exchange(self):
        status, _headers, body = self._http_get(EXCHANGE_PATH, self.config.refresh_token)
        if status != 200:
            raise UpstreamError("ExchangeStatus")
        try:
            doc = json.loads(body)
        except ValueError:
            raise UpstreamError("ExchangeNotJson") from None
        token = doc.get("token") if isinstance(doc, dict) else None
        if not isinstance(token, str) or not token:
            raise UpstreamError("ExchangeNoToken")
        return token, doc.get("validUntil")

    def fetch(self, path, pairs):
        query = urllib.parse.urlencode(pairs)
        target = path + ("?" + query if query else "")
        token = self.tokens.get()
        result = self._http_get(target, token)
        if result[0] == 401:
            self.tokens.invalidate(token)
            token = self.tokens.get()
            result = self._http_get(target, token)
        return result

    # request handling ---------------------------------------------------------------------
    def handle(self, path, pairs, client):
        wait = self.ip_limiter.allow(client)
        if wait:
            return json_reply(429, "rate_limited", [("Retry-After", str(wait))])
        key = (path, urllib.parse.urlencode(sorted(pairs)))
        cached = self._cache_get(key)
        if cached is not None:
            return cached
        wait = self.global_limiter.allow(None)
        if wait:
            return json_reply(429, "rate_limited", [("Retry-After", str(wait))])
        status, headers, body = self.fetch(path, pairs)
        reply = self._map(status, headers, body)
        if reply.status == 200 and len(reply.body) <= MAX_CACHED_BODY:
            self._cache_put(key, reply)
        return reply

    @staticmethod
    def _map(status, headers, body):
        extra = picked_headers(headers)
        if status == 200:
            ctype = next((v for k, v in headers if k.lower() == "content-type"), None)
            if ctype is None or not CONTENT_TYPE_RE.fullmatch(ctype):
                ctype = "application/json"
            return Reply(200, body, ctype, extra)
        if status == 204:
            return Reply(204, None, None, extra)
        if status == 429:
            return json_reply(429, "rate_limited", extra)
        if status == 401:
            return json_reply(401, "upstream_unauthorized", extra)
        if 400 <= status <= 599:
            return json_reply(status, "upstream_error", extra)
        raise UpstreamError("UnexpectedStatus")  # 1xx, other 2xx, 3xx (never followed)

    def _cache_get(self, key):
        if self.config.cache_seconds <= 0:
            return None
        with self._cache_lock:
            entry = self._cache.get(key)
            if entry and self.clock.monotonic() < entry[0]:
                return entry[1]
            self._cache.pop(key, None)
            return None

    def _cache_put(self, key, reply):
        if self.config.cache_seconds <= 0:
            return
        now = self.clock.monotonic()
        with self._cache_lock:
            for k in [k for k, (exp, _) in self._cache.items() if exp <= now]:
                del self._cache[k]
            while len(self._cache) >= CACHE_MAX_ENTRIES:
                del self._cache[next(iter(self._cache))]
            self._cache[key] = (now + self.config.cache_seconds, reply)


def has_control_chars(text):
    return any(ord(c) < 32 or ord(c) > 126 for c in text)


def validate_query(allowed, query):
    """Returns the parsed (name, value) pairs, or None if the query breaks any rule."""
    if len(query.encode("utf-8", "replace")) > MAX_QUERY_BYTES:
        return None
    if query == "":
        return []
    try:
        pairs = urllib.parse.parse_qsl(query, keep_blank_values=True, strict_parsing=True)
    except ValueError:
        return None
    seen = set()
    for name, value in pairs:
        if name not in allowed or name in seen or value == "" or len(value) > MAX_VALUE_CHARS:
            return None
        if has_control_chars(name) or any(ord(c) < 32 or ord(c) == 127 for c in value):
            return None
        seen.add(name)
    return pairs


class Handler(BaseHTTPRequestHandler):
    server_version = "rtt-proxy"
    sys_version = ""
    timeout = 10  # the stdlib's only slowloris mitigation

    def version_string(self):
        return self.server_version

    def log_message(self, *args):  # silence the stdlib's own logging; we log one line per request
        pass

    # responses ----------------------------------------------------------------------------
    def _send(self, reply, note=None):
        self.send_response(reply.status)
        if reply.status != 204:
            body = reply.body or b""
            self.send_header("Content-Type", reply.content_type or "application/json")
            self.send_header("Content-Length", str(len(body)))
        for name, value in reply.headers:
            self.send_header(name, value)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        if reply.status != 204 and self.command != "HEAD":
            self.wfile.write(body)
        self._log(reply.status, note)

    def _log(self, status, note=None):
        ms = int((time.perf_counter() - getattr(self, "_t0", time.perf_counter())) * 1000)
        path = repr(getattr(self, "path", "-").split("?", 1)[0][:LOG_PATH_CHARS])
        line = f"{getattr(self, 'command', None) or '-'} {path} {status} {ms}ms"
        if note:
            line += f" {note}"
        self.server.core.log(line)

    def send_error(self, code, message=None, explain=None):
        self._send(json_reply(code, "bad_request" if code < 500 else "server_error"))

    def parse_request(self):
        self._t0 = time.perf_counter()
        ok = super().parse_request()
        parts = self.requestline.split()
        if ok and len(parts) < 3:  # HTTP/0.9 style "GET /path": the stdlib would serve it; we do not
            self.request_version = "HTTP/1.0"  # so the error carries a status line
            self.send_error(400)
            return False
        if ok and len(parts) >= 2:
            self.path = parts[1]  # the stdlib rewrites a leading "//"; we want the exact target
        return ok

    # methods ------------------------------------------------------------------------------
    def _method_not_allowed(self):
        self._send(json_reply(405, "method_not_allowed", [("Allow", "GET")]))

    do_POST = do_PUT = do_DELETE = do_HEAD = do_OPTIONS = do_PATCH = _method_not_allowed

    def do_GET(self):
        core = self.server.core
        try:
            reply = self._route(core)
            note = None
        except UpstreamError as e:
            reply, note = json_reply(502, "bad_gateway"), f"upstream_error={e.kind}"
        except Exception as e:  # never leak detail; log only the class name
            reply, note = json_reply(500, "internal"), f"error={type(e).__name__}"
        self._send(reply, note)

    def _route(self, core):
        if has_control_chars(self.path):
            return json_reply(400, "bad_request")
        try:
            target = urllib.parse.urlsplit(self.path)
        except ValueError:
            return json_reply(404, "not_found")
        # Exact string compare on the raw path: urlsplit would collapse extra leading slashes.
        raw_path = self.path.split("?", 1)[0].split("#", 1)[0]
        if target.scheme or target.netloc or raw_path not in ALLOWED:
            return json_reply(404, "not_found")
        if target.fragment or self.headers.get("Transfer-Encoding") is not None:
            return json_reply(400, "bad_request")
        length = self.headers.get("Content-Length")
        if length is not None:
            if not length.isascii() or not length.isdigit() or len(length) > 10 or int(length) > 0:
                return json_reply(400, "bad_request")
        pairs = validate_query(ALLOWED[raw_path], target.query)
        if pairs is None:
            return json_reply(400, "bad_request")
        return core.handle(raw_path, pairs, self._client())

    def _client(self):
        peer = self.client_address[0]
        if self.server.core.config.trust_forwarded_for:
            values = ",".join(self.headers.get_all("X-Forwarded-For") or [])
            last = values.split(",")[-1].strip()
            try:
                ipaddress.ip_address(last)
            except ValueError:
                return client_key(peer)  # unusable header: fall back to the socket peer
            return client_key(last)
        return client_key(peer)


class _Server(ThreadingHTTPServer):
    daemon_threads = True

    def server_bind(self):
        socketserver.TCPServer.server_bind(self)  # skip HTTPServer's slow getfqdn() lookup
        self.server_name, self.server_port = self.server_address[0], self.server_address[1]

    def handle_error(self, request, client_address):
        self.core.log(f"connection error={type(sys.exc_info()[1]).__name__}")


class _Server6(_Server):
    import socket as _socket
    address_family = _socket.AF_INET6


def _default_log(line):
    print(line, file=sys.stderr, flush=True)


def make_server(config, clock=None, upstream_timeout=10.0, log=None):
    core = Core(config, clock or SystemClock(), upstream_timeout, log or _default_log)
    cls = _Server6 if ":" in config.bind else _Server
    server = cls((config.bind, config.port), Handler)
    server.core = core
    return server


def main(env=None):
    env = os.environ if env is None else env
    try:
        config = load_config(env)
        server = make_server(config)
    except ConfigError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    except OSError as e:
        print(f"error: could not start the server ({type(e).__name__})", file=sys.stderr)
        return 2
    host, port = server.server_address[:2]
    print(f"rtt-proxy listening on {host}:{port}", file=sys.stderr, flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
