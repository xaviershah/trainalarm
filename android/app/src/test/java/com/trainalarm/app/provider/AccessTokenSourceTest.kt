package com.trainalarm.app.provider

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

private class SlowTransport(private val inner: ScriptedTransport, private val ms: Long) : HttpTransport {
    override suspend fun get(url: String, headers: Map<String, String>): HttpResult { delay(ms); return inner.get(url, headers) }
}

class AccessTokenSourceTest {
    private var now = Instant.parse("2026-12-07T14:33:27Z")      // validUntil in the fixture is 14:53:27
    private fun body(token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") =
        "{\"token\":\"$token\",\"entitlements\":[]" + (validUntil?.let { ",\"validUntil\":\"$it\"" } ?: "") + "}"
    private fun ok(token: String = "ACCESS-1", validUntil: String? = "2026-12-07T14:53:27+00:00") = HttpResult(200, body(token, validUntil))
    private fun source(transport: HttpTransport) = RttAccessTokenSource("refresh-secret", transport, now = { now })
    private fun advance(seconds: Long) { now = now.plusSeconds(seconds) }

    @Test fun firstCall_exchangesWithTheRefreshTokenAsBearer() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        assertEquals("ACCESS-1", source(transport).token())
        assertEquals(1, transport.requests.size)
        assertEquals("https://data.rtt.io/api/get_access_token", transport.requests[0].first)
        assertEquals("Bearer refresh-secret", transport.requests[0].second["Authorization"])
    }

    private fun fixture(name: String): String = javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()

    @Test fun theRealShapeFixture_isParsedWithItsOffsetValidUntil() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-live-token.json")), ok("ACCESS-2"))
        val s = source(transport)
        assertEquals("PLACEHOLDER-ACCESS-TOKEN", s.token())
        advance(18 * 60 + 1)       // validUntil (14:53:27+00:00) parsed with its offset, then capped at 19 minutes: refresh is due
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun aCachedToken_isReused() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(transport); s.token(); advance(300); s.token()
        assertEquals(1, transport.requests.size)
    }

    @Test fun refreshes_whenSixtySecondsOrLessRemain() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(18 * 60 + 1)
        assertEquals("ACCESS-2", s.token())
        assertEquals(2, transport.requests.size)
    }

    @Test fun expiry_isCappedAtNineteenMinutes() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1", "2099-01-01T00:00:00+00:00"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(18 * 60 + 1)
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun anEarlierValidUntilThanTheCap_drivesTheExpiry() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1", "2026-12-07T14:38:27+00:00"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(3 * 60 + 59)
        assertEquals("ACCESS-1", s.token())      // 61 s remain: still cached
        assertEquals(1, transport.requests.size)
        advance(2)                               // 4 min 1 s after start: 59 s remain
        assertEquals("ACCESS-2", s.token())
        assertEquals(2, transport.requests.size)
    }

    @Test fun anUnparseableValidUntil_meansFifteenMinutes()= runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1", "garbage"), ok("ACCESS-2"))
        val s = source(transport); s.token(); advance(13 * 60)
        assertEquals("ACCESS-1", s.token())
        advance(90)
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun concurrentCallers_shareOneExchange() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(SlowTransport(transport, 200))
        val a = async { s.token() }; val b = async { s.token() }
        assertEquals(listOf("ACCESS-1", "ACCESS-1"), listOf(a.await(), b.await()))
        assertEquals(1, transport.requests.size)
    }

    @Test fun cancellingOneCaller_doesNotCancelTheExchangeForTheOther() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok())
        val s = source(SlowTransport(transport, 400))
        val first = async { s.token() }; val second = async { s.token() }
        delay(100); first.cancel()
        assertEquals("ACCESS-1", second.await())
        assertTrue(first.isCancelled)
        assertTrue(runCatching { first.await() }.exceptionOrNull() is CancellationException)
        assertEquals(1, transport.requests.size)
    }

    @Test fun aFailedExchange_isClearedSoTheNextCallRetries() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(500, ""), ok("ACCESS-2"))
        val s = source(transport)
        val error = runCatching { s.token() }.exceptionOrNull()
        assertTrue("gave $error", error is ProviderError.Http && error.code == 500)
        assertEquals("ACCESS-2", s.token())
        assertEquals(2, transport.requests.size)
    }

    @Test fun concurrentWaitersOnAFailingExchange_shareTheSameError() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(500, ""))
        val s = source(SlowTransport(transport, 200))
        val a = async { runCatching { s.token() }.exceptionOrNull() }
        val b = async { runCatching { s.token() }.exceptionOrNull() }
        for (error in listOf(a.await(), b.await())) {
            assertTrue("gave $error", error is ProviderError.Http && error.code == 500)
        }
        assertEquals(1, transport.requests.size)
    }

    @Test fun rejections_areNotRetriedAndCarryTheStatus() {
        for (status in listOf(401, 403)) {
            val transport = ScriptedTransport(HttpResult(status, ""))
            val error = runCatching { runBlocking { source(transport).token() } }.exceptionOrNull()
            assertTrue("status $status gave $error", error is ProviderError.Http && error.code == status)
            assertFalse(error.toString().contains("refresh-secret"))
            assertEquals(1, transport.requests.size)
        }
    }

    @Test fun exchange429_carriesRetryAfterAndIsNotRetried() {
        val transport = ScriptedTransport(HttpResult(429, "", mapOf("retry-after" to "45")))
        val error = runCatching { runBlocking { source(transport).token() } }.exceptionOrNull()
        assertTrue("gave $error", error is ProviderError.RateLimited && error.retryAfterSeconds == 45L)
        assertEquals(1, transport.requests.size)
    }

    @Test fun exchange429_withoutUsableRetryAfterHasNull() {
        for (headers in listOf(emptyMap(), mapOf("retry-after" to "soon"), mapOf("retry-after" to "Wed, 21 Oct 2026 07:28:00 GMT"))) {
            val error = runCatching { runBlocking { source(ScriptedTransport(HttpResult(429, "", headers))).token() } }.exceptionOrNull()
            assertTrue("gave $error", error is ProviderError.RateLimited && error.retryAfterSeconds == null)
        }
    }

    @Test fun exchange429_isReportedAsHttp429() {
        val lines = mutableListOf<String>()
        val s = RttAccessTokenSource("refresh-secret", ScriptedTransport(HttpResult(429, "", mapOf("retry-after" to "45"))),
            now = { now }, onEvent = { lines.add(it) })
        runCatching { runBlocking { s.token() } }
        assertEquals(listOf("token exchange failed kind=http(429)"), lines)
    }

    @Test fun aMissingOrEmptyToken_isMalformed() {
        for (payload in listOf("{\"token\":\"\"}", "{\"entitlements\":[]}", "not json")) {
            val error = runCatching { runBlocking { source(ScriptedTransport(HttpResult(200, payload))).token() } }.exceptionOrNull()
            assertTrue("payload $payload gave $error", error is ProviderError.Malformed)
        }
    }

    @Test fun aNetworkFailure_isNetwork() {
        val error = runCatching { runBlocking { source(ScriptedTransport(IOException("down"))).token() } }.exceptionOrNull()
        assertTrue(error is ProviderError.Network)
    }

    @Test fun invalidate_dropsOnlyTheMatchingToken() = runBlocking<Unit> {
        val transport = ScriptedTransport(ok("ACCESS-1"), ok("ACCESS-2"))
        val s = source(transport); s.token()
        assertTrue(s.invalidate("something-else"))
        assertEquals("ACCESS-1", s.token())
        s.invalidate("ACCESS-1")
        assertEquals("ACCESS-2", s.token())
    }

    @Test fun staticToken_neverWantsARetry() = runBlocking<Unit> {
        val s = StaticAccessToken("fixed")
        assertEquals("fixed", s.token()); assertFalse(s.invalidate("fixed"))
    }

    @Test fun exchangeOutcomes_areReportedWithoutAnyToken() = runBlocking<Unit> {
        val events = mutableListOf<String>()
        val transport = ScriptedTransport(ok(), HttpResult(401, ""))
        val s = RttAccessTokenSource("refresh-secret", transport, now = { now }, onEvent = { events.add(it) })
        s.token(); advance(19 * 60)
        runCatching { s.token() }
        assertEquals(listOf("token exchange ok", "token exchange failed kind=http(401)"), events)
    }
}
