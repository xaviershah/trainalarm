package com.trainalarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row of the resolver table in docs/release-prep.md, How the app picks its data source, ported from the iOS RttEndpointTests. */
class RttEndpointTest {
    private fun resolve(token: String? = null, proxy: String? = null, debug: Boolean, override: String? = null) =
        RttEndpoint.resolve(token = token, proxyBaseUrl = proxy, isDebug = debug, debugOverride = override)

    private fun p(url: String) = RttEndpoint.Proxy(url)

    // the table, row by row

    @Test fun row1_nothingConfiguredIsUnavailable() {
        assertEquals(RttEndpoint.Unavailable, resolve(debug = true))
        assertEquals(RttEndpoint.Unavailable, resolve(debug = false))
    }

    @Test fun row2_debugValidOverrideWinsOverEverything() {
        assertEquals(p("https://override.example.com"),
            resolve(token = "tok", proxy = "https://build.example.com", debug = true, override = "https://override.example.com"))
        assertEquals(p("http://localhost:8080"), resolve(debug = true, override = "http://localhost:8080"))
    }

    @Test fun row3_debugTokenWithNoOrInvalidOverrideIsDirect() {
        assertEquals(RttEndpoint.Direct("tok"), resolve(token = "tok", debug = true))
        assertEquals(RttEndpoint.Direct("tok"), resolve(token = "tok", debug = true, override = "not a url"))
        assertEquals(RttEndpoint.Direct("tok"),
            resolve(token = "tok", proxy = "https://build.example.com", debug = true, override = "http://evil.example.com"))
    }

    @Test fun row4_debugBuildProxyWithoutTokenIsProxy() {
        assertEquals(p("https://build.example.com"), resolve(proxy = "https://build.example.com", debug = true))
    }

    @Test fun row4b_debugTokenBeatsBuildProxy() {
        assertEquals(RttEndpoint.Direct("tok"), resolve(token = "tok", proxy = "https://build.example.com", debug = true))
    }

    @Test fun row5_releaseValidHttpsIsProxyAndNeverReadsTheTokenOrOverride() {
        assertEquals(p("https://proxy.example.com"),
            resolve(token = "tok", proxy = "https://proxy.example.com", debug = false, override = "https://override.example.com"))
    }

    @Test fun row6_releaseNoneOrInvalidIsUnavailableEvenWithATokenOrOverride() {
        assertEquals(RttEndpoint.Unavailable, resolve(token = "tok", debug = false))
        assertEquals(RttEndpoint.Unavailable, resolve(token = "tok", proxy = "garbage", debug = false, override = "https://override.example.com"))
        assertEquals(RttEndpoint.Unavailable, resolve(token = "tok", proxy = "\$(RTT_PROXY_BASE_URL)", debug = false))
    }

    @Test fun row7_releaseHttpIsUnavailableForAnyHost() {
        assertEquals(RttEndpoint.Unavailable, resolve(token = "tok", proxy = "http://proxy.example.com", debug = false))
        assertEquals(RttEndpoint.Unavailable, resolve(proxy = "http://localhost:8080", debug = false))
        assertEquals(RttEndpoint.Unavailable, resolve(proxy = "http://127.0.0.1:8080", debug = false))
        assertEquals(RttEndpoint.Unavailable, resolve(proxy = "http://10.0.2.2:8080", debug = false))
    }

    @Test fun row8_debugHttpLoopbackBuildUrlWithoutTokenIsProxy() {
        assertEquals(p("http://localhost:8080"), resolve(proxy = "http://localhost:8080", debug = true))
        assertEquals(p("http://127.0.0.1:8080"), resolve(proxy = "http://127.0.0.1:8080", debug = true))
        assertEquals(p("http://[::1]:8080"), resolve(proxy = "http://[::1]:8080", debug = true))
        assertEquals(p("http://10.0.2.2:8080"), resolve(proxy = "http://10.0.2.2:8080", debug = true))
    }

    @Test fun row9_debugInvalidOverrideAndHttpNonLoopbackBuildUrlIsUnavailable() {
        assertEquals(RttEndpoint.Unavailable, resolve(proxy = "http://proxy.example.com", debug = true, override = "bogus"))
    }

    @Test fun emptyTokenCountsAsNoToken() {
        assertEquals(RttEndpoint.Unavailable, resolve(token = "  ", debug = true))
        assertEquals(p("https://p.example.com"), resolve(token = "", proxy = "https://p.example.com", debug = true))
    }

    // URL rules

    private fun valid(text: String?, debug: Boolean = false) = RttEndpoint.validatedBaseUrl(text, debug)

    @Test fun httpsIsValidInBothBuilds() {
        assertEquals("https://proxy.example.com", valid("https://proxy.example.com"))
        assertEquals("https://proxy.example.com:8443/v1", valid("https://proxy.example.com:8443/v1", debug = true))
    }

    @Test fun schemeAndHostAreLowercasedButPathKeepsCase() {
        assertEquals("https://host", valid("HTTPS://Host/"))
        assertEquals("https://proxy.example.com:8443/V1/Api", valid("HTTPS://Proxy.Example.COM:8443/V1/Api/"))
        assertEquals("http://localhost:8080", valid("HTTP://LOCALHOST:8080", debug = true))
        assertNull(valid("HTTP://Proxy.Example.com", debug = true))
    }

    @Test fun trailingSlashIsStripped() {
        assertEquals("https://proxy.example.com", valid("https://proxy.example.com/"))
        assertEquals("https://proxy.example.com/v1", valid("https://proxy.example.com/v1/"))
        assertEquals("https://proxy.example.com", valid("https://proxy.example.com//"))
    }

    @Test fun surroundingWhitespaceIsTrimmed() {
        assertEquals("https://proxy.example.com", valid("  https://proxy.example.com\n"))
    }

    @Test fun httpIsValidOnlyInDebugOnExactLoopbackHosts() {
        for (host in listOf("localhost", "127.0.0.1", "[::1]")) {
            assertNull(host, valid("http://$host:8080"))
            assertEquals(host, "http://$host:8080", valid("http://$host:8080", debug = true))
        }
        assertNull(valid("http://proxy.example.com", debug = true))
        // Android-only emulator host: debug only
        assertEquals("http://10.0.2.2:8080", valid("http://10.0.2.2:8080", debug = true))
        assertNull(valid("http://10.0.2.2:8080", debug = false))
    }

    @Test fun loopbackLookalikesAreRejected() {
        assertNull(valid("http://127.0.0.1.evil.com", debug = true))
        assertNull(valid("http://localhost.evil.com", debug = true))
        assertNull(valid("http://localhost@evil.com", debug = true))
        assertNull(valid("http://evil.com@localhost", debug = true))
        assertNull(valid("http://127.0.0.2", debug = true))
        assertNull(valid("http://10.0.2.20", debug = true))
        assertNull(valid("http://10.0.2.2.evil.com", debug = true))
    }

    @Test fun userinfoQueryAndFragmentAreRejected() {
        assertNull(valid("https://user@proxy.example.com"))
        assertNull(valid("https://user:pw@proxy.example.com"))
        assertNull(valid("https://proxy.example.com?x=1"))
        assertNull(valid("https://proxy.example.com/?"))
        assertNull(valid("https://proxy.example.com#frag"))
        assertNull(valid("https://proxy.example.com/#"))
    }

    @Test fun placeholderEmptyAndSchemeOnlyAreInvalid() {
        assertNull(valid("\$(RTT_PROXY_BASE_URL)", debug = true))
        assertNull(valid(null, debug = true))
        assertNull(valid("", debug = true))
        assertNull(valid("   ", debug = true))
        assertNull(valid("https:", debug = true))
        assertNull(valid("https://", debug = true))
        assertNull(valid("https:///path", debug = true))
        assertNull(valid("proxy.example.com", debug = true))
        assertNull(valid("ftp://proxy.example.com", debug = true))
    }

    // build value

    @Test fun parseBuildValueMirrorsRttToken() {
        assertNull(RttEndpoint.parseBuildValue(null))
        assertNull(RttEndpoint.parseBuildValue(""))
        assertNull(RttEndpoint.parseBuildValue("   "))
        assertNull(RttEndpoint.parseBuildValue("\$(RTT_PROXY_BASE_URL)"))
        assertEquals("https://p.example.com", RttEndpoint.parseBuildValue("  https://p.example.com\n"))
    }

    // composition seam

    private val direct = RttEndpoint.Direct("tok")
    private val proxy = RttEndpoint.Proxy("https://proxy.example.com")

    @Test fun liveDataSetUpForEachEndpoint() {
        assertTrue(direct.liveDataSetUp)
        assertTrue(proxy.liveDataSetUp)
        assertFalse(RttEndpoint.Unavailable.liveDataSetUp)
    }

    @Test fun demoGatingForEachEndpoint() {
        assertFalse(direct.entersDemo(hasScenario = false, demoArgument = false))
        assertFalse(proxy.entersDemo(hasScenario = false, demoArgument = false))
        assertTrue(RttEndpoint.Unavailable.entersDemo(hasScenario = false, demoArgument = false))
        for (endpoint in listOf(direct, proxy, RttEndpoint.Unavailable)) {
            assertTrue(endpoint.entersDemo(hasScenario = true, demoArgument = false))
            assertTrue(endpoint.entersDemo(hasScenario = false, demoArgument = true))
        }
    }

    @Test fun debugOverrideArgument() {
        assertEquals("http://localhost:1", RttEndpoint.debugOverride(listOf("app", "-trainalarm-proxy-url", "http://localhost:1")))
        assertNull(RttEndpoint.debugOverride(listOf("app")))
        assertNull(RttEndpoint.debugOverride(listOf("app", "-trainalarm-proxy-url")))
    }

    // fromConfig: the composition seam used by AppEnvironment.build

    @Test fun fromConfigDebugWithOnlyAProxyUrlIsProxyAndNotDemo() {
        val e = RttEndpoint.fromConfig("https://proxy.example.com/v1/", true, { null }, null)
        assertEquals(p("https://proxy.example.com/v1"), e)
        assertTrue(e.liveDataSetUp)
        assertFalse(e.entersDemo(hasScenario = false, demoArgument = false))
    }

    @Test fun fromConfigDebugExtraOverridesAndPlaceholderIsIgnored() {
        assertEquals(p("http://10.0.2.2:8787/v1"), RttEndpoint.fromConfig("\$(RTT_PROXY_BASE_URL)", true, { "tok" }, "http://10.0.2.2:8787/v1"))
        assertEquals(RttEndpoint.Direct("tok"), RttEndpoint.fromConfig("", true, { "tok" }, "ftp://bad"))
        assertEquals(RttEndpoint.Unavailable, RttEndpoint.fromConfig("", true, { null }, null))
    }

    @Test fun fromConfigReleaseNeverReadsTheTokenOrTheExtra() {
        var read = false
        val e = RttEndpoint.fromConfig("https://proxy.example.com", false, { read = true; "tok" }, "https://evil.example.com")
        assertFalse(read)
        assertEquals(p("https://proxy.example.com"), e)
        assertEquals(RttEndpoint.Unavailable, RttEndpoint.fromConfig("", false, { read = true; "tok" }, "https://evil.example.com"))
        assertFalse(read)
    }

    @Test fun theValidatorTakesItsPlaceholderAsAParameter() {
        assertNull(RttEndpoint.validatedBaseUrl("\$(PLANNER_BASE_URL)", isDebug = true, placeholder = "\$(PLANNER_BASE_URL)"))
        assertNull(RttEndpoint.parseBuildValue("\$(PLANNER_BASE_URL)", "\$(PLANNER_BASE_URL)"))
        assertEquals("https://x.example.com", RttEndpoint.parseBuildValue(" https://x.example.com ", "\$(PLANNER_BASE_URL)"))
        assertNull(RttEndpoint.validatedBaseUrl("\$(RTT_PROXY_BASE_URL)", isDebug = false))   // the default is unchanged
    }
}
