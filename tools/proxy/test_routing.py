import socket
import unittest
import urllib.parse

from fakes import HarnessCase, REFRESH


class ForwardingTests(HarnessCase):
    def test_board_forwarded_with_proxy_bearer_and_reencoded_query(self):
        r = self.get("/gb-nr/location?code=gb-nr:KGX&timeFrom=2026-12-09T10:00:00Z&filterTo=gb-nr:YRK")
        self.assertEqual(r.status, 200)
        self.assertEqual(r.body, b'{"services":[]}')
        self.assertEqual(r.headers["content-type"], "application/json")
        path, headers = self.up.requests[0]
        self.assertEqual(headers["authorization"], "Bearer test-access-token-1")
        self.assertEqual(headers["accept"], "application/json")
        parsed = urllib.parse.urlsplit(path)
        self.assertEqual(parsed.path, "/gb-nr/location")
        self.assertEqual(
            urllib.parse.parse_qsl(parsed.query),
            [("code", "gb-nr:KGX"), ("timeFrom", "2026-12-09T10:00:00Z"), ("filterTo", "gb-nr:YRK")])
        self.assertIn("code=gb-nr%3AKGX", parsed.query)  # re-encoded, not the raw string

    def test_service_forwarded(self):
        r = self.get("/gb-nr/service?uniqueIdentity=gb-nr:W12345:2026-12-09")
        self.assertEqual(r.status, 200)
        self.assertEqual(self.up.requests[0][0].split("?")[0], "/gb-nr/service")

    def test_exchange_uses_refresh_token_as_bearer(self):
        self.get("/gb-nr/location?code=KGX")
        self.assertEqual(self.up.exchanges[0]["authorization"], f"Bearer {REFRESH}")

    def test_client_headers_never_forwarded(self):
        self.get("/gb-nr/location?code=KGX", headers={
            "Authorization": "Bearer client-supplied", "Version": "9", "Accept-Encoding": "gzip",
            "Cookie": "a=b", "X-Custom": "1", "Accept": "text/html"})
        headers = self.up.requests[0][1]
        self.assertEqual(headers["authorization"], "Bearer test-access-token-1")
        self.assertEqual(headers["accept"], "application/json")
        self.assertNotEqual(headers.get("accept-encoding"), "gzip")  # http.client adds "identity" itself
        for name in ("version", "cookie", "x-custom"):
            self.assertNotIn(name, headers)
        self.assertNotEqual(headers["host"], "evil.example")

    def test_client_host_header_not_forwarded(self):
        self.get("/gb-nr/location?code=KGX", headers={"Host": "evil.example"})
        self.assertEqual(self.up.requests[0][1]["host"], f"127.0.0.1:{self.up.port}")


class PathTests(HarnessCase):
    def test_non_allowlisted_paths_are_404_and_never_reach_upstream(self):
        for path in [
            "/", "/healthz", "//gb-nr/location", "/gb-nr/location/", "/gb-nr/../api/info",
            "/gb-nr/%2e%2e/api/info", "/gb-nr%2flocation", "/gb-nr/allocations/x", "/api/get_access_token",
            "/gb-nr/Location", "/gb-nr/location%00", "http://evil.example/gb-nr/location?code=KGX",
            "/gb-nr/service/x", "///gb-nr/location?code=A", "////gb-nr/location?code=A", "///gb-nr/service",
        ]:
            with self.subTest(path=path):
                r = self.get(path)
                self.assertEqual(r.status, 404)
                self.assertEqual(r.json(), {"error": "not_found"})
        self.assertEqual(self.up.requests, [])
        self.assertEqual(self.up.exchanges, [])


    def test_extra_leading_slashes_raw_target_is_404(self):
        for target in (b"///gb-nr/location?code=A", b"////gb-nr/location", b"//gb-nr/service?uniqueIdentity=x"):
            with self.subTest(target=target):
                with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
                    s.sendall(b"GET " + target + b" HTTP/1.1\r\nHost: x\r\n\r\n")
                    self.assertTrue(s.recv(4096).startswith(b"HTTP/1.0 404"))
        self.assertEqual(self.up.requests, [])

    def test_fragment_in_request_target_is_400(self):
        # A fragment is never valid in a request target (RFC 9112); reject rather than strip it.
        for path in ("/gb-nr/location#x", "/gb-nr/location?code=A#x"):
            with self.subTest(path=path):
                with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
                    s.sendall(b"GET " + path.encode() + b" HTTP/1.1\r\nHost: x\r\n\r\n")
                    self.assertTrue(s.recv(4096).startswith(b"HTTP/1.0 400"))
        self.assertEqual(self.up.requests, [])


class MethodAndBodyTests(HarnessCase):
    def test_only_get_is_allowed(self):
        for method in ["POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH"]:
            with self.subTest(method=method):
                r = self.request("/gb-nr/location?code=KGX", method=method)
                self.assertEqual(r.status, 405)
                self.assertEqual(r.headers["allow"], "GET")
        self.assertEqual(self.up.requests, [])

    def test_get_with_body_is_400(self):
        r = self.request("/gb-nr/location?code=KGX", body=b"x")
        self.assertEqual(r.status, 400)
        self.assertEqual(r.json(), {"error": "bad_request"})

    def test_get_with_transfer_encoding_is_400(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
            s.sendall(b"GET /gb-nr/location?code=KGX HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n")
            self.assertTrue(s.recv(4096).startswith(b"HTTP/1.0 400"))
        self.assertEqual(self.up.requests, [])

    def test_unparseable_or_huge_content_length_is_400_not_500(self):
        for value in (b"9" * 5000, b"0" * 5000, b"-1", b"abc", b"1 2", b"99999999999"):
            with self.subTest(value=value[:20]):
                with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
                    s.sendall(b"GET /gb-nr/location?code=KGX HTTP/1.1\r\nHost: x\r\nContent-Length: " + value + b"\r\n\r\n")
                    self.assertTrue(s.recv(4096).startswith(b"HTTP/1.0 400"))
        self.assertEqual(self.up.requests, [])

    def test_content_length_zero_is_fine(self):
        r = self.get("/gb-nr/location?code=KGX", headers={"Content-Length": "0"})
        self.assertEqual(r.status, 200)


class QueryTests(HarnessCase):
    def assert_400(self, path):
        r = self.get(path)
        self.assertEqual(r.status, 400, path)
        self.assertEqual(r.json(), {"error": "bad_request"})
        self.assertEqual(self.up.requests, [])

    def test_unknown_name_rejected(self):
        self.assert_400("/gb-nr/location?code=KGX&evil=1")

    def test_name_from_other_endpoint_rejected(self):
        self.assert_400("/gb-nr/location?uniqueIdentity=x")
        self.assert_400("/gb-nr/service?code=KGX")

    def test_duplicate_name_rejected(self):
        self.assert_400("/gb-nr/location?code=KGX&code=YRK")

    def test_empty_value_rejected(self):
        self.assert_400("/gb-nr/location?code=")

    def test_malformed_pair_rejected(self):
        self.assert_400("/gb-nr/location?code")

    def test_value_over_128_chars_rejected(self):
        self.assert_400("/gb-nr/location?code=" + "a" * 129)

    def test_value_of_128_chars_accepted(self):
        r = self.get("/gb-nr/location?code=" + "a" * 128)
        self.assertEqual(r.status, 200)

    def test_total_query_over_512_bytes_rejected(self):
        self.assert_400("/gb-nr/location?code=KGX&timeFrom=" + "b" * 100 + "&filterTo=" + "c" * 100 + "&" + "d" * 400)

    def test_control_characters_rejected(self):
        self.assert_400("/gb-nr/location?code=K%0d%0aGX")
        self.assert_400("/gb-nr/location?code=K%00X")
        self.assert_400("/gb-nr/service?uniqueIdentity=a%7fb")

    def test_raw_control_character_in_request_target_is_400(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=5) as s:
            s.sendall(b"GET /gb-nr/location?code=A\x01B HTTP/1.1\r\nHost: x\r\n\r\n")
            self.assertTrue(s.recv(4096).startswith(b"HTTP/1.0 400"))

    def test_no_query_is_forwarded_without_one(self):
        r = self.get("/gb-nr/location")
        self.assertEqual(r.status, 200)
        self.assertEqual(self.up.requests[0][0], "/gb-nr/location")


if __name__ == "__main__":
    unittest.main()
