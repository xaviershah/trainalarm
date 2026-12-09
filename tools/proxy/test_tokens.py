import threading
import unittest

from fakes import HarnessCase

BOARD = "/gb-nr/location?code=KGX"


class TokenCacheTests(HarnessCase):
    def test_token_cached_across_requests_one_exchange(self):
        for _ in range(3):
            self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(len(self.up.exchanges), 1)

    def test_expiry_reexchanges_after_valid_until_minus_60s(self):
        self.up.valid_for = 600
        self.get(BOARD)
        self.clock.advance(600 - 60 - 1)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 1)
        self.clock.advance(2)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 2)
        self.assertEqual(self.up.requests[-1][1]["authorization"], "Bearer test-access-token-2")

    def test_cache_capped_at_19_minutes(self):
        self.up.valid_for = 3600
        self.get(BOARD)
        self.clock.advance(19 * 60 - 1)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 1)
        self.clock.advance(2)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 2)

    def test_missing_valid_until_uses_15_minute_fallback(self):
        self.up.valid_for = None
        self.get(BOARD)
        self.clock.advance(15 * 60 - 1)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 1)
        self.clock.advance(2)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 2)

    def test_unparseable_valid_until_uses_15_minute_fallback(self):
        self.up.valid_for = "junk"
        self.get(BOARD)
        self.clock.advance(15 * 60 - 1)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 1)
        self.clock.advance(2)
        self.get(BOARD)
        self.assertEqual(len(self.up.exchanges), 2)

    def test_empty_or_missing_token_is_502_without_detail(self):
        for body in (b'{"token":"","validUntil":"2030-01-01T00:00:00Z"}', b'{"entitlements":[]}',
                     b'{"token":5}', b"not json", b"[]"):
            with self.subTest(body=body):
                self.up.exchange_body = body
                r = self.get(BOARD)
                self.assertEqual(r.status, 502)
                self.assertEqual(r.json(), {"error": "bad_gateway"})
        self.assertEqual(self.up.requests, [])

    def test_exchange_failure_status_is_502(self):
        self.up.exchange_status = 401
        r = self.get(BOARD)
        self.assertEqual(r.status, 502)
        self.assertEqual(r.json(), {"error": "bad_gateway"})

    def test_401_gives_exactly_one_reexchange_and_retry(self):
        self.up.board = [(401, {}, b"nope"), (200, {"Content-Type": "application/json"}, b"{}")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 200)
        self.assertEqual(len(self.up.exchanges), 2)
        self.assertEqual([h["authorization"] for _, h in self.up.requests],
                         ["Bearer test-access-token-1", "Bearer test-access-token-2"])

    def test_second_401_is_passed_through(self):
        self.up.board = [(401, {}, b"secret upstream text")]
        r = self.get(BOARD)
        self.assertEqual(r.status, 401)
        self.assertNotIn(b"secret upstream text", r.body)
        self.assertEqual(len(self.up.exchanges), 2)
        self.assertEqual(len(self.up.requests), 2)

    def test_concurrent_requests_at_expiry_cause_one_exchange(self):
        self.start(rate_per_ip_per_min=1000, rate_global_per_min=1000)
        self.up.gate_exchange = True
        results = []
        started = []

        def worker():
            started.append(1)
            results.append(self.get(BOARD).status)

        threads = [threading.Thread(target=worker) for _ in range(6)]
        for t in threads:
            t.start()
        self.assertTrue(self.up.exchange_started.wait(5))
        while len(started) < 6:
            pass
        threading.Event().wait(0.2)  # let the other workers reach the exchange lock
        self.up.gate.set()
        for t in threads:
            t.join(10)
        self.assertEqual(results, [200] * 6)
        self.assertEqual(len(self.up.exchanges), 1)

    def test_compare_and_clear_keeps_a_newer_token(self):
        core = self.server.core
        first = core.tokens.get()
        self.clock.advance(1000)
        second = core.tokens.get()
        self.assertNotEqual(first, second)
        core.tokens.invalidate(first)  # stale rejection must not clear the fresh token
        self.assertEqual(core.tokens.get(), second)
        self.assertEqual(len(self.up.exchanges), 2)


if __name__ == "__main__":
    unittest.main()
