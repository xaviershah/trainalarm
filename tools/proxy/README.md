# RTT token proxy (reference implementation)

A small Python 3 standard-library-only proxy that keeps the Realtime Trains refresh token on a server, so no RTT token has
to ship inside an app. It exchanges the refresh token for short-lived access tokens and forwards exactly two read-only
endpoints: `GET /gb-nr/location` and `GET /gb-nr/service`. Nothing else is reachable.

See `docs/release-prep.md` for how the apps use it. It is **not deployed** anywhere; this is a reference to run
locally and to port or host as you choose.

## Run it locally

```bash
export RTT_REFRESH_TOKEN='<your refresh token>'   # never commit it; the proxy never prints it
python3 tools/proxy/proxy.py                      # listens on 127.0.0.1:8787
curl 'http://127.0.0.1:8787/gb-nr/location?code=gb-nr:KGX'
```

Point a debug build at it with the app's proxy URL setting (see the app docs).

## Environment variables

| Variable | Default | Meaning |
|---|---|---|
| `RTT_REFRESH_TOKEN` | required | Exits non-zero with a plain message if missing or blank. |
| `PORT` | `8787` | Listen port. |
| `BIND` | `127.0.0.1` | Listen address. `0.0.0.0` / `::` are refused unless `ALLOW_PUBLIC_BIND=1`. |
| `ALLOW_PUBLIC_BIND` | off | Set to `1` to allow binding all interfaces. |
| `UPSTREAM_BASE` | `https://data.rtt.io` | Must be https unless the host is loopback (used by tests). |
| `RATE_PER_IP_PER_MIN` | `10` | Per-client bucket (abuse shaping only). |
| `RATE_GLOBAL_PER_MIN` | `10` | Global bucket; RTT allows 10/min and 100/h per token. |
| `CACHE_SECONDS` | `8` | In-memory cache of identical successful GETs. `0` disables it. |
| `TRUST_FORWARDED_FOR` | off | Set to `1` to take the client IP from the **last** `X-Forwarded-For` entry. Correct only with exactly one trusted proxy in front. |

## Behaviour in brief

- Exact path allowlist (no normalisation), GET only, no request body, per-path query allowlist; anything else is 404/405/400.
- Client headers are never forwarded; the proxy sends only its own `Authorization` and `Accept: application/json`.
- Access token cached until `validUntil` minus 60 s (max 19 min, 15 min fallback), single flight; one re-exchange and retry on a 401.
- Redirects are never followed (a 3xx is a 502). Upstream bodies are capped at 2 MiB. Failures are `502 {"error":"bad_gateway"}`
  with no upstream detail.
- Response headers come from a strict allowlist (`Content-Type`, `Retry-After`, `X-RateLimit-*`, values validated).
- One log line per request: method, sanitised path (no query, no headers), status, duration. Upstream errors log only the
  exception class name. Tokens are never logged.

## Hardening, and what it does not do

`ThreadingHTTPServer` with daemon threads and a 10 s socket timeout is all the stdlib offers against slow clients. **For
anything but a local check, put a TLS-terminating reverse proxy with connection limits in front of this.** The proxy itself
speaks plain HTTP/1.0 and has no TLS.

## Limitations

- A beta shares one token's RTT quota (10/min, 100/h). The global bucket and the short cache protect it; per-user quotas, app
  attestation and a real cache layer are future work.
- One IP can drain the global bucket with distinct queries, because the default per-IP and global limits are equal (10 and
  10). Per-user quotas are future work. Clients are keyed per IPv4 address, or per /64 for IPv6 (IPv4-mapped IPv6 counts as IPv4).
- Each upstream call has a total 10 s deadline covering connection setup and the body read; the response status/header phase is bounded per socket operation only (trusted upstream). A 401 on a proxied call can take up to three upstream attempts (call, token exchange, retry). Bodies cut short by upstream are 502 and never cached; bodies over 2 MiB are rejected and bodies over 256 KiB
  are served but not cached.
- The per-IP table is capped at 10,000 entries (oldest idle evicted), so a flood of distinct addresses can reset a bucket.
- Not verified against real RTT: 429 headers through the proxy, whether a refresh token used by a proxy keeps its entitlements,
  and whether RTT's terms allow this arrangement before the commercial agreement.

## Tests

```bash
python3 -m unittest discover -s tools/proxy -p "test_*.py" -v
```

No network and no real token: a fake upstream server runs on an ephemeral port and a fake clock drives expiry and refill.
