import contextlib
import io
import socket
import time
import unittest
from unittest import mock

import proxy
from fakes import HarnessCase, REFRESH

BOARD = "/gb-nr/location?code=KGX"


class SecretHygieneTests(HarnessCase):
    def assert_clean(self, responses, out, err):
        blob = b"".join(r.body + repr(r.headers).encode() for r in responses)
        blob += (out.getvalue() + err.getvalue()).encode() + "\n".join(self.logs).encode()
        self.assertNotIn(REFRESH.encode(), blob)
        self.assertNotIn(b"test-access-token", blob)

    def test_tokens_never_appear_in_responses_headers_or_output(self):
        self.start(log=None)  # default logger: writes to stderr
        responses = []
        with self.captured() as (out, err):
            responses.append(self.get(BOARD))
            self.up.board = [(500, {"X-Echo": "test-access-token-1"}, b"body test-access-token-1 " + REFRESH.encode())]
            responses.append(self.get("/gb-nr/location?code=YRK"))
            responses.append(self.get("/nope"))
            responses.append(self.get("/gb-nr/location?evil=1"))
            responses.append(self.request(BOARD, method="POST"))
            self.up.exchange_body = b"test-refresh-token test-access-token-9"
            self.clock.advance(3600)
            responses.append(self.get("/gb-nr/location?code=ZZZ"))
        self.assertEqual(responses[-1].status, 502)
        self.assert_clean(responses, out, err)
        self.assertIn("GET", err.getvalue())

    def test_forced_exception_path_logs_only_class_name(self):
        self.start(log=None)
        boom = RuntimeError(f"explode with {REFRESH} and test-access-token-1")
        with self.captured() as (out, err):
            with mock.patch.object(proxy.Core, "fetch", side_effect=boom):
                r = self.get(BOARD)
        self.assertEqual(r.status, 500)
        self.assertEqual(r.json(), {"error": "internal"})
        self.assertIn("RuntimeError", err.getvalue())
        self.assert_clean([r], out, err)

    def test_upstream_exception_logs_only_class_name(self):
        self.up.exchange_body = b"x"
        self.start(log=None, upstream_base="http://127.0.0.1:1")  # connection refused
        with self.captured() as (out, err):
            r = self.get(BOARD)
        self.assertEqual(r.status, 502)
        self.assertIn("ConnectionRefusedError", err.getvalue())
        self.assert_clean([r], out, err)

    def test_crlf_in_path_cannot_forge_log_lines_or_leak(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
            s.sendall(b"GET /gb-nr/location%0d%0aFAKE-LOG-LINE?code=KGX HTTP/1.1\r\nHost: x\r\n\r\n")
            reply = s.recv(4096)
        self.assertTrue(reply.startswith(b"HTTP/1.0 404"))
        self.wait_logs()
        line = "\n".join(self.logs)
        self.assertEqual(len(self.logs), 1)
        self.assertNotIn("\n", self.logs[0])
        self.assertNotIn("\r", line)

    def test_raw_crlf_in_request_target_is_rejected_and_logs_stay_clean(self):
        # A bare CR or LF cannot sit inside a request line: the server ends the line there, so the rest is
        # parsed as a header or a bad request. Either way nothing may reach upstream or be logged unsanitised.
        for raw in (b"GET /gb-nr/location\r\nFAKE-LOG-LINE?code=KGX HTTP/1.1\r\nHost: x\r\n\r\n",
                    b"GET /gb-nr/location\rFAKE-LOG-LINE?code=KGX HTTP/1.1\r\nHost: x\r\n\r\n",
                    b"GET /gb-nr/location\nFAKE-LOG-LINE HTTP/1.1\r\nHost: x\r\n\r\n"):
            with self.subTest(raw=raw):
                del self.logs[:]
                with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
                    s.sendall(raw)
                    try:
                        reply = s.recv(4096)
                    except ConnectionError:
                        reply = b""
                self.assertTrue(reply == b"" or reply.startswith(b"HTTP/1.0 400"), reply[:40])
                self.assertNotIn(b" 200 ", reply[:20])
                self.assertEqual(self.up.requests, [])
                time.sleep(0.05)  # a rejected request may log (or not); give a late line time to appear before checking none is unsanitised
                for line in list(self.logs):
                    self.assertNotIn("\n", line)
                    self.assertNotIn("\r", line)
                    self.assertNotIn("FAKE-LOG-LINE", line)

    def test_two_word_request_line_is_never_served(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
            s.sendall(b"GET /gb-nr/location\r\n\r\n")
            try:
                reply = s.recv(4096)
            except ConnectionError:
                reply = b""
        self.assertTrue(reply == b"" or b" 400 " in reply[:20], reply[:40])
        self.assertNotIn(b" 200 ", reply[:20])
        self.assertEqual(self.up.requests, [])

    def test_log_line_has_method_sanitised_path_status_and_duration_only(self):
        self.get("/gb-nr/location?code=SECRETQUERY", headers={"X-Secret": "SECRETHEADER"})
        self.wait_logs()
        self.assertEqual(len(self.logs), 1)
        line = self.logs[0]
        self.assertIn("GET", line)
        self.assertIn("'/gb-nr/location'", line)
        self.assertIn("200", line)
        self.assertIn("ms", line)
        for forbidden in ("SECRETQUERY", "SECRETHEADER", "code="):
            self.assertNotIn(forbidden, line)

    def test_log_path_is_truncated(self):
        self.get("/" + "a" * 5000)
        self.wait_logs()
        self.assertLess(len(self.logs[0]), 300)


class ServerHardeningTests(HarnessCase):
    def test_server_attributes(self):
        self.assertTrue(self.server.daemon_threads)
        self.assertEqual(self.server.RequestHandlerClass.timeout, 10)

    def test_default_bind_is_loopback(self):
        self.assertEqual(self.server.server_address[0], "127.0.0.1")
        self.assertEqual(proxy.load_config({"RTT_REFRESH_TOKEN": "t"}).bind, "127.0.0.1")
        self.assertEqual(proxy.load_config({"RTT_REFRESH_TOKEN": "t"}).port, 8787)

    def test_public_bind_refused_without_opt_in(self):
        for bind in ("0.0.0.0", "::"):
            with self.subTest(bind=bind):
                with self.assertRaises(proxy.ConfigError):
                    proxy.make_server(proxy.Config(refresh_token="t", bind=bind, port=0))
                with self.assertRaises(proxy.ConfigError):
                    proxy.load_config({"RTT_REFRESH_TOKEN": "t", "BIND": bind})

    def test_bind_forms_that_mean_all_interfaces_or_a_hostname_are_public(self):
        for bind in ("0", "0.0", "example.com", "0.0.0.0", "::"):
            with self.subTest(bind=bind):
                with self.assertRaises(proxy.ConfigError):
                    proxy.load_config({"RTT_REFRESH_TOKEN": "t", "BIND": bind})
                proxy.load_config({"RTT_REFRESH_TOKEN": "t", "BIND": bind, "ALLOW_PUBLIC_BIND": "1"})

    def test_loopback_binds_need_no_opt_in(self):
        for bind in ("localhost", "127.0.0.1", "::1"):
            with self.subTest(bind=bind):
                self.assertEqual(proxy.load_config({"RTT_REFRESH_TOKEN": "t", "BIND": bind}).bind, bind)

    def test_public_bind_allowed_with_opt_in(self):
        cfg = proxy.load_config({"RTT_REFRESH_TOKEN": "t", "BIND": "0.0.0.0", "ALLOW_PUBLIC_BIND": "1", "PORT": "0"})
        server = proxy.make_server(cfg)
        server.server_close()

    def test_upstream_base_must_be_https_unless_loopback(self):
        for base in ("http://data.rtt.io", "ftp://x", "https://user@data.rtt.io", "https://", "https://x/path?q=1"):
            with self.subTest(base=base):
                with self.assertRaises(proxy.ConfigError):
                    proxy.make_server(proxy.Config(refresh_token="t", port=0, upstream_base=base))
        for base in ("https://data.rtt.io", "http://127.0.0.1:9", "http://localhost:9", "http://[::1]:9"):
            with self.subTest(base=base):
                proxy.make_server(proxy.Config(refresh_token="t", port=0, upstream_base=base)).server_close()

    def test_config_env_parsing(self):
        c = proxy.load_config({
            "RTT_REFRESH_TOKEN": "t", "PORT": "9000", "UPSTREAM_BASE": "https://example.org",
            "RATE_PER_IP_PER_MIN": "3", "RATE_GLOBAL_PER_MIN": "4", "CACHE_SECONDS": "5", "TRUST_FORWARDED_FOR": "1"})
        self.assertEqual((c.port, c.upstream_base, c.rate_per_ip_per_min, c.rate_global_per_min, c.cache_seconds,
                          c.trust_forwarded_for), (9000, "https://example.org", 3, 4, 5, True))
        self.assertFalse(proxy.load_config({"RTT_REFRESH_TOKEN": "t"}).trust_forwarded_for)

    def test_bad_numbers_are_config_errors_that_do_not_echo_the_value(self):
        with self.assertRaises(proxy.ConfigError) as cm:
            proxy.load_config({"RTT_REFRESH_TOKEN": "t", "PORT": "abc-secret"})
        self.assertNotIn("abc-secret", str(cm.exception))

    def test_config_repr_hides_the_token(self):
        self.assertNotIn(REFRESH, repr(self.config))


class MainTests(unittest.TestCase):
    def test_missing_refresh_token_exits_nonzero_with_plain_message(self):
        for env in ({}, {"RTT_REFRESH_TOKEN": ""}, {"RTT_REFRESH_TOKEN": "   "}):
            with self.subTest(env=env):
                out, err = io.StringIO(), io.StringIO()
                with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                    code = proxy.main(env)
                self.assertNotEqual(code, 0)
                self.assertIn("RTT_REFRESH_TOKEN", err.getvalue())
                self.assertEqual(out.getvalue(), "")

    def test_public_bind_refusal_exits_nonzero_and_hides_token(self):
        err = io.StringIO()
        with contextlib.redirect_stderr(err), contextlib.redirect_stdout(io.StringIO()):
            code = proxy.main({"RTT_REFRESH_TOKEN": REFRESH, "BIND": "0.0.0.0"})
        self.assertNotEqual(code, 0)
        self.assertNotIn(REFRESH, err.getvalue())
        self.assertIn("ALLOW_PUBLIC_BIND", err.getvalue())


if __name__ == "__main__":
    unittest.main()
