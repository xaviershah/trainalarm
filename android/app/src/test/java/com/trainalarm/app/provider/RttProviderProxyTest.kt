package com.trainalarm.app.provider

import com.trainalarm.app.model.Station
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** RttProvider with a proxy base URL and no authentication, and direct mode unchanged beside it. */
class RttProviderProxyTest {
    private val waterloo = Station("WAT", "London Waterloo", 0.0, 0.0)

    private class Recorder(private val reply: () -> HttpResult) : HttpTransport {
        val urls = mutableListOf<String>()
        val headers = mutableListOf<Map<String, String>>()
        override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
            urls += url
            this.headers += headers
            return reply()
        }
    }

    private val empty = { HttpResult(204, "") }

    private fun thrown(block: suspend () -> Unit): Throwable? = runBlocking {
        try { block(); null } catch (e: Throwable) { e }
    }

    @Test fun proxyRequestsGoToTheProxyHostWithNoAuthorizationHeader() = runBlocking<Unit> {
        val t = Recorder(empty)
        RttProvider.proxy("https://proxy.example.com", t).departureBoard(waterloo, Instant.now())
        assertEquals(1, t.urls.size)
        assertTrue(t.urls[0], t.urls[0].startsWith("https://proxy.example.com/gb-nr/location?"))
        assertFalse(t.headers[0].containsKey("Authorization"))
        assertEquals("application/json", t.headers[0]["Accept"])
    }

    @Test fun proxyMakesNoTokenExchangeCall() = runBlocking<Unit> {
        val t = Recorder(empty)
        val provider = RttProvider.proxy("https://proxy.example.com", t)
        provider.departureBoard(waterloo, Instant.now())
        thrown { provider.serviceDetails("x", LocalDate.now()) }
        assertFalse(t.urls.any { it.contains("get_access_token") })
        assertTrue(t.headers.none { it.containsKey("Authorization") })
    }

    @Test fun proxy401IsPlainHttp401WithExactlyOneRequest() {
        val t = Recorder { HttpResult(401, "") }
        val error = thrown { RttProvider.proxy("https://proxy.example.com", t).serviceDetails("x", LocalDate.now()) }
        assertEquals(401, (error as ProviderError.Http).code)
        assertEquals(1, t.urls.size)
    }

    @Test fun proxyBaseUrlWithTrailingSlashQueryAndFragmentIsNormalised() = runBlocking<Unit> {
        val t = Recorder(empty)
        RttProvider.proxy("https://proxy.example.com/v1/?x=1#f", t).departureBoard(waterloo, Instant.now())
        val url = t.urls.single()
        assertTrue(url, url.startsWith("https://proxy.example.com/v1/gb-nr/location?"))
        assertFalse(url.contains("x=1"))
        assertFalse(url.contains("#"))
        assertFalse(url.contains("//gb-nr"))
    }

    @Test fun proxyKeepsAPathPrefix() = runBlocking<Unit> {
        val t = Recorder(empty)
        RttProvider.proxy("https://proxy.example.com/rtt", t).departureBoard(waterloo, Instant.now())
        assertTrue(t.urls.single().startsWith("https://proxy.example.com/rtt/gb-nr/location?"))
    }

    @Test fun proxyStillReportsResponsesToTheFieldLog() = runBlocking<Unit> {
        val seen = mutableListOf<RttResponseInfo>()
        RttProvider.proxy("https://proxy.example.com", Recorder(empty), onResponse = { seen += it })
            .departureBoard(waterloo, Instant.now())
        assertEquals(listOf(204), seen.map { it.status })
    }

    // direct mode unchanged

    @Test fun directModeDefaultsToDataRttIoAndSendsBearer() = runBlocking<Unit> {
        val t = Recorder(empty)
        RttProvider("dummy", t).departureBoard(waterloo, Instant.now())
        assertTrue(t.urls.single().startsWith("https://data.rtt.io/gb-nr/location?"))
        assertEquals("Bearer dummy", t.headers.single()["Authorization"])
        assertEquals("application/json", t.headers.single()["Accept"])
    }

    private class RotatingSource : AccessTokenSource {
        override suspend fun token() = "t"
        override suspend fun invalidate(rejected: String) = true
    }

    @Test fun directModeStillRetriesOnceOn401() {
        val t = Recorder { HttpResult(401, "") }
        val error = thrown { RttProvider(RotatingSource(), t).serviceDetails("x", LocalDate.now()) }
        assertEquals(401, (error as ProviderError.Http).code)
        assertEquals(2, t.urls.size)
        assertTrue(t.headers.all { it["Authorization"] == "Bearer t" })
    }

    @Test fun directModeWithABaseUrlOverrideStillSendsBearer() = runBlocking<Unit> {
        val t = Recorder(empty)
        RttProvider("dummy", t, baseUrl = "https://other.example.com").departureBoard(waterloo, Instant.now())
        assertTrue(t.urls.single().startsWith("https://other.example.com/gb-nr/location?"))
        assertEquals("Bearer dummy", t.headers.single()["Authorization"])
        assertNull(t.headers.single()["Authorization"]?.takeIf { it != "Bearer dummy" })
    }
}
