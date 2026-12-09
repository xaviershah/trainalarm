import unittest

import proxy
from fakes import HarnessCase

BOARD = "/gb-nr/location?code=KGX"


class PerIpBucketTests(HarnessCase):
    def test_limits_and_recovers_with_fake_clock(self):
        self.start(rate_per_ip_per_min=2)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(self.get(BOARD).status, 200)
        r = self.get(BOARD)
        self.assertEqual(r.status, 429)
        self.assertEqual(r.json(), {"error": "rate_limited"})
        self.assertEqual(r.headers["retry-after"], "30")
        self.clock.advance(29)
        self.assertEqual(self.get(BOARD).status, 429)
        self.clock.advance(1)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(self.get(BOARD).status, 429)

    def test_rejected_by_ip_bucket_does_not_spend_global_quota(self):
        self.start(rate_per_ip_per_min=1, rate_global_per_min=2, trust_forwarded_for=True)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "1.1.1.1"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "1.1.1.1"}).status, 429)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "2.2.2.2"}).status, 200)

    def test_table_cap_holds(self):
        self.start(trust_forwarded_for=True, ip_table_max=3)
        for i in range(1, 8):
            self.assertEqual(self.get(BOARD, {"X-Forwarded-For": f"10.0.0.{i}"}).status, 200)
        self.assertLessEqual(self.server.core.ip_limiter.size(), 3)

    def test_oldest_idle_entry_is_evicted_first(self):
        self.start(rate_per_ip_per_min=1, trust_forwarded_for=True, ip_table_max=2)
        self.get(BOARD, {"X-Forwarded-For": "10.0.0.1"})
        self.get(BOARD, {"X-Forwarded-For": "10.0.0.2"})
        self.get(BOARD, {"X-Forwarded-For": "10.0.0.3"})  # evicts .1
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "10.0.0.2"}).status, 429)  # .2 survived
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "10.0.0.1"}).status, 200)  # .1 was forgotten


class GlobalBucketTests(HarnessCase):
    def test_global_limit_and_recovery(self):
        self.start(rate_global_per_min=3, trust_forwarded_for=True)
        for i in range(3):
            self.assertEqual(self.get(BOARD, {"X-Forwarded-For": f"10.0.0.{i}"}).status, 200)
        r = self.get(BOARD, {"X-Forwarded-For": "10.0.0.9"})
        self.assertEqual(r.status, 429)
        self.assertEqual(r.json(), {"error": "rate_limited"})
        self.assertEqual(r.headers["retry-after"], "20")
        self.clock.advance(20)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "10.0.0.9"}).status, 200)

    def test_default_limits_are_10_per_minute(self):
        import proxy
        c = proxy.load_config({"RTT_REFRESH_TOKEN": "test-refresh-token"})
        self.assertEqual((c.rate_per_ip_per_min, c.rate_global_per_min, c.cache_seconds), (10, 10, 8))


class ForwardedForTests(HarnessCase):
    def test_ignored_unless_trusted(self):
        self.start(rate_per_ip_per_min=2)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "1.1.1.1"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "2.2.2.2"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "3.3.3.3"}).status, 429)

    def test_last_entry_is_the_client_when_trusted(self):
        self.start(rate_per_ip_per_min=2, trust_forwarded_for=True)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "1.1.1.1, 9.9.9.9"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "5.5.5.5, 9.9.9.9"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "6.6.6.6, 9.9.9.9"}).status, 429)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "9.9.9.9, 7.7.7.7"}).status, 200)

    def test_invalid_entry_falls_back_to_socket_peer(self):
        self.start(rate_per_ip_per_min=1, trust_forwarded_for=True)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "not-an-ip"}).status, 200)
        self.assertEqual(self.get(BOARD).status, 429)  # same peer, no header


class ClientKeyTests(unittest.TestCase):
    def test_ipv4_mapped_ipv6_maps_to_ipv4(self):
        self.assertEqual(proxy.client_key("::ffff:1.2.3.4"), "1.2.3.4")
        self.assertEqual(proxy.client_key("1.2.3.4"), "1.2.3.4")

    def test_ipv6_is_keyed_on_its_slash_64(self):
        a = proxy.client_key("2001:db8:1:2::1")
        self.assertEqual(a, proxy.client_key("2001:db8:1:2:ffff:ffff:ffff:ffff"))
        self.assertNotEqual(a, proxy.client_key("2001:db8:1:3::1"))
        self.assertNotEqual(a, proxy.client_key("1.2.3.4"))

    def test_invalid_strings_are_kept_as_they_are(self):
        for value in ("not-an-ip", "", "1.2.3"):
            self.assertEqual(proxy.client_key(value), value)


class ClientKeyEndToEndTests(HarnessCase):
    def test_same_slash_64_shares_a_bucket_and_mapped_v4_matches_v4(self):
        self.start(rate_per_ip_per_min=1, trust_forwarded_for=True)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "2001:db8::1"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "2001:db8::2"}).status, 429)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "::ffff:5.5.5.5"}).status, 200)
        self.assertEqual(self.get(BOARD, {"X-Forwarded-For": "5.5.5.5"}).status, 429)


class CacheTests(HarnessCase):
    def test_body_over_256_kib_is_served_but_not_cached(self):
        self.start(cache_seconds=8)
        big = b"x" * (256 * 1024 + 1)
        self.up.board = [(200, {"Content-Type": "application/json"}, big)]
        self.assertEqual(len(self.get(BOARD).body), len(big))
        self.assertEqual(len(self.get(BOARD).body), len(big))
        self.assertEqual(len(self.up.requests), 2)

    def test_body_of_exactly_256_kib_is_cached(self):
        self.start(cache_seconds=8)
        self.up.board = [(200, {"Content-Type": "application/json"}, b"x" * (256 * 1024))]
        self.get(BOARD)
        self.get(BOARD)
        self.assertEqual(len(self.up.requests), 1)

    def test_repeat_within_window_skips_upstream_then_expires(self):
        self.start(cache_seconds=8)
        self.assertEqual(self.get(BOARD).status, 200)
        self.clock.advance(7)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(len(self.up.requests), 1)
        self.clock.advance(2)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(len(self.up.requests), 2)

    def test_query_order_does_not_matter_but_values_do(self):
        self.start(cache_seconds=8)
        self.get("/gb-nr/location?code=KGX&filterTo=YRK")
        self.get("/gb-nr/location?filterTo=YRK&code=KGX")
        self.assertEqual(len(self.up.requests), 1)
        self.get("/gb-nr/location?code=YRK")
        self.assertEqual(len(self.up.requests), 2)

    def test_different_paths_are_different_entries(self):
        self.start(cache_seconds=8)
        self.get("/gb-nr/service?uniqueIdentity=x")
        self.get("/gb-nr/location?code=x")
        self.assertEqual(len(self.up.requests), 2)

    def test_only_200_is_cached(self):
        self.start(cache_seconds=8)
        self.up.board = [(500, {}, b""), (200, {"Content-Type": "application/json"}, b"{}")]
        self.assertEqual(self.get(BOARD).status, 500)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(len(self.up.requests), 2)

    def test_cache_hit_does_not_spend_global_quota(self):
        self.start(cache_seconds=8, rate_global_per_min=1)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(self.get("/gb-nr/location?code=YRK").status, 429)

    def test_cache_hit_still_counts_against_per_ip_bucket(self):
        self.start(cache_seconds=8, rate_per_ip_per_min=1)
        self.assertEqual(self.get(BOARD).status, 200)
        self.assertEqual(self.get(BOARD).status, 429)


if __name__ == "__main__":
    unittest.main()
