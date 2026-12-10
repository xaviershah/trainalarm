import unittest

from fakes import HarnessCase

BOARD = "/gb-nr/location?code=KGX"


class ResponseTests(HarnessCase):
    def test_200_body_and_content_type_as_received(self):
        self.up.board = [(200, {"Content-Type": "application/json; charset=utf-8"}, b'{"a":1}')]
        r = self.get(BOARD)
        self.assertEqual((r.status, r.body), (200, b'{"a":1}'))
        self.assertEqual(r.headers["content-type"], "application/json; charset=utf-8")
        self.assertEqual(r.headers["content-length"], "7")

    def test_missing_content_type_defaults_to_json(self):
        self.up.board = [(200, {}, b"{}")]
        self.assertEqual(self.get(BOARD).headers["content-type"], "application/json")

    def test_odd_content_type_is_replaced(self):
        self.up.board = [(200, {"Content-Type": "text/html; <script>"}, b"{}")]
        self.assertEqual(self.get(BOARD).headers["content-type"], "application/json")

    def test_204_has_no_body_or_content_type(self):
        self.up.board = [(204, {"Content-Type": "application/json"}, None)]
        r = self.get(BOARD)
        self.assertEqual(r.status, 204)
        self.assertEqual(r.body, b"")
        self.assertNotIn("content-type", r.headers)

    def test_429_passthrough_with_validated_headers(self):
        self.up.board = [(429, {"Retry-After": "30", "X-RateLimit-Remaining": "0", "X-RateLimit-Limit": "10",
                                "Set-Cookie": "a=b", "X-Other": "1"}, b"upstream words")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 429)
        self.assertEqual(r.headers["retry-after"], "30")
        self.assertEqual(r.headers["x-ratelimit-remaining"], "0")
        self.assertEqual(r.headers["x-ratelimit-limit"], "10")
        self.assertNotIn("set-cookie", r.headers)
        self.assertNotIn("x-other", r.headers)
        self.assertNotIn(b"upstream words", r.body)
        self.assertEqual(r.json(), {"error": "rate_limited"})

    def test_malformed_rate_headers_are_dropped(self):
        self.up.board = [(429, {"Retry-After": "soon", "X-RateLimit-Remaining": "-1",
                                "X-RateLimit-Reset": "1234567890123"}, b"")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 429)
        for name in ("retry-after", "x-ratelimit-remaining", "x-ratelimit-reset"):
            self.assertNotIn(name, r.headers)

    def test_retry_after_over_six_digits_dropped(self):
        self.up.board = [(429, {"Retry-After": "1234567"}, b"")]
        self.assertNotIn("retry-after", self.get(BOARD).headers)

    def test_injected_crlf_cannot_appear(self):
        self.up.board = [(429, {"Retry-After": "5\r\nX-Evil: 1", "X-RateLimit-Limit": "9\r\nSet-Cookie: x=y"}, b"")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 429)
        self.assertNotIn("x-evil", r.headers)
        self.assertNotIn("set-cookie", r.headers)
        self.assertEqual(r.headers.get("retry-after"), "5")

    def test_other_upstream_errors_pass_status_with_small_body(self):
        for status in (400, 403, 404, 500, 503):
            with self.subTest(status=status):
                self.up.board = [(status, {"Content-Type": "text/html"}, b"<html>upstream detail</html>")]
                r = self.get(BOARD)
                self.assertEqual(r.status, status)
                self.assertEqual(r.json(), {"error": "upstream_error"})
                self.assertEqual(r.headers["content-type"], "application/json")

    def test_unexpected_success_codes_are_502(self):
        for status in (201, 206):
            with self.subTest(status=status):
                self.up.board = [(status, {}, b"x")]
                self.assertEqual(self.get(BOARD).status, 502)

    def test_never_forwarded_headers(self):
        self.up.board = [(200, {"Content-Type": "application/json", "Set-Cookie": "s=1", "Content-Encoding": "gzip",
                                "X-RateLimit-Remaining": "3", "Server": "fake", "Via": "x"}, b"{}")]
        r = self.get(BOARD)
        for name in ("set-cookie", "content-encoding", "transfer-encoding", "via"):
            self.assertNotIn(name, r.headers)
        self.assertEqual(r.headers["x-ratelimit-remaining"], "3")
        self.assertNotEqual(r.headers.get("server"), "fake")


class NosniffTests(HarnessCase):
    def test_nosniff_on_200_and_error_bodies(self):
        self.assertEqual(self.get(BOARD).headers["x-content-type-options"], "nosniff")
        self.assertEqual(self.get("/nope").headers["x-content-type-options"], "nosniff")
        self.assertEqual(self.get("/gb-nr/location?evil=1").headers["x-content-type-options"], "nosniff")
        self.assertEqual(self.request(BOARD, method="POST").headers["x-content-type-options"], "nosniff")
        self.up.board = [(500, {}, b"x")]
        self.assertEqual(self.get("/gb-nr/location?code=YRK").headers["x-content-type-options"], "nosniff")


class UpstreamFailureTests(HarnessCase):
    def assert_502(self, r):
        self.assertEqual(r.status, 502)
        self.assertEqual(r.json(), {"error": "bad_gateway"})

    def test_upstream_down_is_502(self):
        self.up.server.shutdown()
        self.up.server.server_close()
        self.up.server = type("X", (), {"shutdown": lambda s: None, "server_close": lambda s: None})()
        self.assert_502(self.get(BOARD))

    def test_timeout_is_502(self):
        import threading
        self.up.board_wait = threading.Event()
        self.start(upstream_timeout=0.3)
        self.assert_502(self.get(BOARD))

    def test_oversized_body_is_502(self):
        self.up.board = [(200, {"Content-Type": "application/json"}, b"x" * (2 * 1024 * 1024 + 1))]
        self.assert_502(self.get(BOARD))

    def test_body_of_exactly_2_mib_is_accepted(self):
        self.up.board = [(200, {"Content-Type": "application/json"}, b"x" * (2 * 1024 * 1024))]
        r = self.get(BOARD)
        self.assertEqual((r.status, len(r.body)), (200, 2 * 1024 * 1024))

    def test_truncated_body_is_502_and_not_cached(self):
        from fakes import Truncated
        self.start(cache_seconds=8)
        self.up.board = [(200, {"Content-Type": "application/json"}, Truncated(b"abc", 100))]
        self.assert_502(self.get(BOARD))
        self.assert_502(self.get(BOARD))
        self.assertEqual(len(self.up.requests), 2)  # the failure was not cached
        self.wait_logs(2)
        self.assertIn("IncompleteRead", "\n".join(self.logs))

    def test_chunked_body_cut_mid_stream_is_502_and_not_cached(self):
        from fakes import ChunkedCut
        self.start(cache_seconds=8)
        self.up.board = [(200, {"Content-Type": "application/json"}, ChunkedCut(b"abc"))]
        self.assert_502(self.get(BOARD))
        self.assert_502(self.get(BOARD))
        self.assertEqual(len(self.up.requests), 2)

    def test_truncated_exchange_body_is_502(self):
        from fakes import Truncated
        self.up.exchange_body = Truncated(b'{"token": "te', 100)
        self.assert_502(self.get(BOARD))
        self.assertEqual(self.up.requests, [])

    def test_redirect_is_502_and_target_never_sees_authorization(self):
        from fakes import FakeUpstream
        other = FakeUpstream(self.clock)
        self.addCleanup(other.stop)
        self.up.board = [(302, {"Location": f"{other.base}/gb-nr/location?code=KGX"}, b"")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 502)
        self.assert_502(r)
        self.assertEqual(len(self.up.requests), 1)  # the redirecting server was asked exactly once
        self.assertEqual(len(other.requests), 0)
        self.assertEqual(len(other.exchanges), 0)

    def test_slow_drip_body_hits_total_deadline(self):
        import time
        from fakes import Drip
        self.up.board = [(200, {"Content-Type": "application/json"}, Drip(40, 0.1))]  # ~4 s, each read is fast
        self.start(upstream_timeout=5.0, upstream_deadline=0.4)
        t0 = time.monotonic()
        self.assert_502(self.get(BOARD))
        self.assertLess(time.monotonic() - t0, 2.0)
        self.wait_logs()
        self.assertIn("upstream_error=", self.logs[-1])

    def test_failure_responses_leak_no_detail(self):
        self.up.exchange_body = b"upstream said: test-refresh-token and a stack trace"
        r = self.get(BOARD)
        self.assert_502(r)
        self.assertNotIn(b"stack trace", r.body)


if __name__ == "__main__":
    unittest.main()
