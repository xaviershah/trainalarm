package com.trainalarm.app.provider

import com.trainalarm.app.model.Station
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

private class FakeTransport(private val reply: () -> HttpResult) : HttpTransport {
    var lastHeaders: Map<String, String> = emptyMap()
    var lastUrl = ""

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
        lastUrl = url
        lastHeaders = headers
        return reply()
    }
}

class RttProviderTest {
    private val waterloo = Station("WAT", "London Waterloo", 51.5031, -0.1132)

    private fun provider(reply: () -> HttpResult) = RttProvider("token", FakeTransport(reply))

    /** Runs [block] and returns whatever it threw (caught inside the coroutine), or null. */
    private fun thrown(block: suspend () -> Unit): Throwable? = runBlocking {
        try {
            block()
            null
        } catch (e: Throwable) {
            e
        }
    }

    private fun serviceDetailsError(reply: () -> HttpResult): Throwable? =
        thrown { provider(reply).serviceDetails("gb-nr:L01525:2026-09-13", LocalDate.of(2026, 9, 13)) }

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()

    @Test(expected = ProviderError.NotImplemented::class)
    fun searchStations_isNotImplemented() {
        runBlocking { RttProvider("test").searchStations("Reading") }
    }

    @Test
    fun serviceDetails_parsesAGoodResponse() = runBlocking<Unit> {
        val service = provider { HttpResult(200, fixture("gb-nr-service.json")) }
            .serviceDetails("x", LocalDate.of(2026, 9, 13))
        assertEquals("gb-nr:L01525:2026-09-13", service.id)
    }

    @Test
    fun request_carriesTheBearerTokenAndAcceptHeader() = runBlocking<Unit> {
        val transport = FakeTransport { HttpResult(200, fixture("gb-nr-service.json")) }
        RttProvider("token", transport).serviceDetails("x", LocalDate.of(2026, 9, 13))
        assertEquals("Bearer token", transport.lastHeaders["Authorization"])
        assertEquals("application/json", transport.lastHeaders["Accept"])
    }

    private fun rateLimitedSeconds(headers: Map<String, String>): Long? {
        val error = serviceDetailsError { HttpResult(429, "", headers) }
        assertTrue("gave $error", error is ProviderError.RateLimited)
        return (error as ProviderError.RateLimited).retryAfterSeconds
    }

    @Test fun a429_carriesRetryAfterSeconds() = assertEquals(30L, rateLimitedSeconds(mapOf("retry-after" to "30")))

    @Test fun a429_withoutRetryAfterHasNull() = assertNull(rateLimitedSeconds(emptyMap()))

    @Test fun a429_withUnparseableRetryAfterHasNull() {
        for (value in listOf("abc", "Wed, 21 Oct 2026 07:28:00 GMT", "-5", "1.5", "")) {
            assertNull(value, rateLimitedSeconds(mapOf("retry-after" to value)))
        }
    }

    @Test fun a429_retryAfterIsCappedAt900() {
        assertEquals(900L, rateLimitedSeconds(mapOf("retry-after" to "5000")))
        assertEquals(900L, rateLimitedSeconds(mapOf("retry-after" to "99999999999999999999")))
    }

    @Test fun a500_withRetryAfterStaysHttp500() {
        val error = serviceDetailsError { HttpResult(500, "", mapOf("retry-after" to "30")) }
        assertTrue("gave $error", error is ProviderError.Http && error.code == 500)
    }

    @Test
    fun httpErrors_carryTheStatusCode() {
        for (status in listOf(401, 404, 500)) {  // 401 bad token; 429 is RateLimited, tested below
            val error = serviceDetailsError { HttpResult(status, "") }
            assertTrue("status $status gave $error", error is ProviderError.Http)
            assertEquals(status, (error as ProviderError.Http).code)
        }
    }

    @Test
    fun ioFailure_isNetwork() {
        assertTrue(serviceDetailsError { throw IOException("boom") } is ProviderError.Network)
    }

    @Test
    fun socketTimeout_isNetworkSoThePollLoopCanRetry() {
        assertTrue(serviceDetailsError { throw SocketTimeoutException("read timed out") } is ProviderError.Network)
    }

    @Test
    fun cancellation_propagatesUnwrapped() {
        val error = serviceDetailsError { throw CancellationException("stop") }
        assertTrue("got $error", error is CancellationException)
    }

    @Test
    fun nonJsonBody_isMalformed() {
        assertTrue(serviceDetailsError { HttpResult(200, "<html>oops</html>") } is ProviderError.Malformed)
    }

    @Test
    fun emptyOkBody_isMalformed() {
        assertTrue(serviceDetailsError { HttpResult(200, "") } is ProviderError.Malformed)
    }

    @Test
    fun jsonArrayBody_isMalformed() {
        assertTrue(serviceDetailsError { HttpResult(200, "[]") } is ProviderError.Malformed)
    }

    @Test
    fun missingServiceObject_isMalformed() {
        val error = serviceDetailsError { HttpResult(200, "{}") }
        assertTrue("got $error", error is ProviderError.Malformed)
        assertEquals("missing 'service' object", (error as ProviderError.Malformed).reason)
    }

    @Test
    fun serviceDetails204_isMalformed() {
        val error = serviceDetailsError { HttpResult(204, "") }
        assertTrue("got $error", error is ProviderError.Malformed)
        assertEquals("empty (204) response", (error as ProviderError.Malformed).reason)
    }

    @Test
    fun departureBoard204_isAnEmptyBoardNotAnError() = runBlocking<Unit> {
        val board = provider { HttpResult(204, "") }.departureBoard(waterloo, Instant.parse("2026-09-13T08:00:00Z"))
        assertEquals(emptyList<Any>(), board)
    }

    @Test
    fun departureBoard_returnsEveryLineUp() = runBlocking<Unit> {
        val board = provider { HttpResult(200, fixture("gb-nr-location.json")) }
            .departureBoard(waterloo, Instant.parse("2026-09-13T14:00:00Z"))
        assertEquals(listOf("gb-nr:L02001:2026-09-13", "gb-nr:L02002:2026-09-13"), board.map { it.id })
    }

    @Test
    fun departureBoard_withNoServicesKey_isEmpty() = runBlocking<Unit> {
        val board = provider { HttpResult(200, "{}") }.departureBoard(waterloo, Instant.parse("2026-09-13T14:00:00Z"))
        assertEquals(emptyList<Any>(), board)
    }

    private val edinburgh = Station("EDB", "Edinburgh", 55.9521, -3.1894)

    @Test
    fun departureBoard_sendsFilterToWhenCallingAtIsGiven() = runBlocking<Unit> {
        val transport = FakeTransport { HttpResult(204, "") }
        RttProvider("token", transport).departureBoard(waterloo, Instant.parse("2026-09-13T14:00:00Z"), edinburgh)
        assertTrue(transport.lastUrl.contains("/gb-nr/location?"))
        assertTrue(transport.lastUrl.contains("filterTo=EDB"))
        assertTrue(transport.lastUrl.contains("code=WAT"))
    }

    @Test
    fun departureBoard_omitsFilterToByDefault() = runBlocking<Unit> {
        val transport = FakeTransport { HttpResult(204, "") }
        RttProvider("token", transport).departureBoard(waterloo, Instant.parse("2026-09-13T14:00:00Z"))
        assertTrue(!transport.lastUrl.contains("filterTo"))
    }

    @Test
    fun responseHeaders_reachTheObserverLowercased() = runBlocking<Unit> {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(
            HttpResult(200, fixture("gb-nr-service.json"), mapOf("x-ratelimit-remaining-hour" to "97", "retry-after" to "12"))
        )
        RttProvider("token", transport, onResponse = { seen.add(it) }).serviceDetails("x", LocalDate.of(2026, 9, 13))
        assertEquals(1, seen.size)
        assertEquals("/gb-nr/service", seen[0].path)
        assertEquals(200, seen[0].status)
        assertEquals("97", seen[0].headers["x-ratelimit-remaining-hour"])
    }

    @Test
    fun observer_alsoSeesErrorResponses() {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(HttpResult(429, "", mapOf("retry-after" to "30")))
        thrown { RttProvider("token", transport, onResponse = { seen.add(it) }).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertEquals(listOf(429), seen.map { it.status })
        assertEquals("30", seen.first().headers["retry-after"])
    }

    @Test
    fun scriptedTransport_playsRepliesInOrderAndRecordsRequests() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(204, ""), HttpResult(204, ""))
        val p = RttProvider("token", transport)
        p.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        p.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(2, transport.requests.size)
        transport.assertDrained()
    }

    private fun query(url: String, name: String): String =
        java.net.URLDecoder.decode(url.substringAfter("$name=").substringBefore("&"), "UTF-8")

    @Test
    fun serviceDetails_stripsOneLeadingGbNrPrefix() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-service.json")))
        RttProvider("token", transport).serviceDetails("gb-nr:G77010:2026-12-07", LocalDate.of(2026, 12, 7))
        assertEquals("G77010:2026-12-07", query(transport.requests[0].first, "uniqueIdentity"))
    }

    @Test
    fun serviceDetails_leavesOtherIdentitiesUnchangedAndStripsOnlyOnePrefix() = runBlocking<Unit> {
        val cases = mapOf(
            "L01525:2026-09-13" to "L01525:2026-09-13",
            "other:X:2026-09-13" to "other:X:2026-09-13",
            "gb-nr:gb-nr:Y:2026-09-13" to "gb-nr:Y:2026-09-13"
        )
        for ((input, expected) in cases) {
            val transport = ScriptedTransport(HttpResult(200, fixture("gb-nr-service.json")))
            RttProvider("token", transport).serviceDetails(input, LocalDate.of(2026, 9, 13))
            assertEquals(expected, query(transport.requests[0].first, "uniqueIdentity"))
        }
    }

    @Test
    fun boardTimeFrom_isWholeSeconds() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(204, ""))
        RttProvider("token", transport).departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00.789Z"))
        assertEquals("2026-12-07T14:00:00Z", query(transport.requests[0].first, "timeFrom"))
    }

    private fun tokenBody(token: String) =
        "{\"token\":\"$token\",\"entitlements\":[],\"validUntil\":\"2099-01-01T00:00:00+00:00\"}"

    private fun exchangingProvider(transport: ScriptedTransport, onResponse: ((RttResponseInfo) -> Unit)? = null) =
        RttProvider(RttAccessTokenSource("refresh-secret", transport), transport, onResponse)

    @Test
    fun exchangeThenDataCall_carryTheRightBearers() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(200, tokenBody("ACCESS-1")), HttpResult(204, ""))
        exchangingProvider(transport).departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(listOf("/api/get_access_token", "/gb-nr/location"),
            transport.requests.map { java.net.URI(it.first).path })
        assertEquals("Bearer refresh-secret", transport.requests[0].second["Authorization"])
        assertEquals("Bearer ACCESS-1", transport.requests[1].second["Authorization"])
    }

    @Test
    fun a401_triggersExactlyOneReExchangeAndOneRetry() = runBlocking<Unit> {
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")), HttpResult(401, ""),
            HttpResult(200, tokenBody("ACCESS-2")), HttpResult(200, fixture("gb-nr-service.json")))
        val service = exchangingProvider(transport).serviceDetails("gb-nr:L01525:2026-09-13", LocalDate.of(2026, 9, 13))
        assertEquals("gb-nr:L01525:2026-09-13", service.id)
        assertEquals(4, transport.requests.size)
        assertEquals("Bearer ACCESS-2", transport.requests[3].second["Authorization"])
    }

    @Test
    fun aSecond401_isHttp401WithNoFurtherRetry() {
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")), HttpResult(401, ""),
            HttpResult(200, tokenBody("ACCESS-2")), HttpResult(401, ""))
        val error = thrown { exchangingProvider(transport).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue("got $error", error is ProviderError.Http && error.code == 401)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun aStaticToken_isNeverRetriedOn401() {
        val transport = ScriptedTransport(HttpResult(401, ""))
        val error = thrown { RttProvider("token", transport).serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue(error is ProviderError.Http)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun a429_isNotRetriedAndItsHeadersReachTheObserver() {
        val seen = mutableListOf<RttResponseInfo>()
        val transport = ScriptedTransport(
            HttpResult(200, tokenBody("ACCESS-1")),
            HttpResult(429, "", mapOf("retry-after" to "30", "x-ratelimit-remaining-minute" to "0")))
        val error = thrown { exchangingProvider(transport) { seen.add(it) }.serviceDetails("x", LocalDate.of(2026, 9, 13)) }
        assertTrue("gave $error", error is ProviderError.RateLimited && error.retryAfterSeconds == 30L)
        assertEquals(2, transport.requests.size)
        assertEquals("30", seen.last().headers["retry-after"])
    }

    private fun boardBody(scheduled: String): String {
        val service = "{\"scheduleMetadata\":{\"uniqueIdentity\":\"gb-nr:A:2026-12-07\"},\"temporalData\":{\"departure\":{\"scheduleAdvertised\":\"$scheduled\"}}}"
        return "{\"query\":{\"timeFrom\":\"2026-12-07T14:36:41+00:00\",\"timeTo\":\"2026-12-07T15:36:41+00:00\"},\"services\":[$service,$service,$service]}"
    }

    @Test
    fun aBoardTwoHoursOutsideTheWindow_raisesATzSuspectNote() = runBlocking<Unit> {
        val notes = mutableListOf<String>()
        val transport = ScriptedTransport(HttpResult(200, boardBody("2026-12-07T12:50:00Z")))
        RttProvider("t", transport, onNote = { notes.add(it) }).departureBoard(waterloo, Instant.parse("2026-12-07T14:36:41Z"))
        assertEquals(1, notes.size)
        assertTrue(notes[0].startsWith("tz-suspect board=WAT times=3"))
    }

    @Test
    fun aBoardInsideTheWindow_raisesNoNote() = runBlocking<Unit> {
        val notes = mutableListOf<String>()
        val transport = ScriptedTransport(HttpResult(200, boardBody("2026-12-07T15:10:00Z")))
        RttProvider("t", transport, onNote = { notes.add(it) }).departureBoard(waterloo, Instant.parse("2026-12-07T14:36:41Z"))
        assertTrue(notes.isEmpty())
    }

    @Test
    fun firstTokenInvalidSource_forcesOneLive401ThenRecovers() = runBlocking<Unit> {
        val transport = ScriptedTransport(HttpResult(401, ""), HttpResult(200, tokenBody("ACCESS-1")), HttpResult(204, ""))
        val provider = RttProvider(FirstTokenInvalidSource(RttAccessTokenSource("refresh-secret", transport)), transport)
        provider.departureBoard(waterloo, Instant.parse("2026-12-07T14:00:00Z"))
        assertEquals(3, transport.requests.size)
        assertEquals("Bearer invalid-debug-token", transport.requests[0].second["Authorization"])
        assertEquals("https://data.rtt.io/api/get_access_token", transport.requests[1].first)
        assertEquals("Bearer ACCESS-1", transport.requests[2].second["Authorization"])
    }
}
