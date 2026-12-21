package com.trainalarm.app.planning

import org.junit.Assert.assertEquals
import org.junit.Test

/** The resolver table (spec section 3); the iOS suite carries the same rows. */
class PlannerEndpointTest {
    private val publicUrl = "https://api.transitous.org/api/v6"
    private fun resolve(base: String?, debug: Boolean, publicUrl: String? = this.publicUrl) =
        PlannerEndpoint.resolve(base, debug, publicUrl)

    // The demo planner has no row here: on Android the debug `DemoEntry` builds it and never asks this resolver.
    @Test fun debugWithNoUrlUsesThePublicServer() {
        val expected = PlannerEndpoint.Public(publicUrl)
        assertEquals(expected, resolve(null, debug = true))
        assertEquals(expected, resolve("   ", debug = true))
        assertEquals(expected, resolve("\$(PLANNER_BASE_URL)", debug = true))
    }
    @Test fun aValidHttpsUrlIsCustomInBothBuilds() {
        assertEquals(PlannerEndpoint.Custom("https://planner.example.com/api/v6"), resolve("https://Planner.Example.com/api/v6/", debug = true))
        assertEquals(PlannerEndpoint.Custom("https://planner.example.com/api/v6"), resolve("https://planner.example.com/api/v6", debug = false))
    }
    @Test fun loopbackHttpIsCustomOnlyInDebug() {
        assertEquals(PlannerEndpoint.Custom("http://localhost:8080"), resolve("http://localhost:8080", debug = true))
        assertEquals(PlannerEndpoint.Custom("http://10.0.2.2:8080"), resolve("http://10.0.2.2:8080", debug = true))
        assertEquals(PlannerEndpoint.Unavailable, resolve("http://localhost:8080", debug = false))
    }
    @Test fun anInvalidUrlIsUnavailableNotThePublicServer() {
        for (bad in listOf("not a url", "http://planner.example.com", "ftp://x.example.com", "https://u:p@x.example.com", "https://x.example.com/?q=1")) {
            assertEquals(bad, PlannerEndpoint.Unavailable, resolve(bad, debug = true))
            assertEquals(bad, PlannerEndpoint.Unavailable, resolve(bad, debug = false))
        }
    }
    @Test fun releaseWithNoUrlHasNoPlannerAndIgnoresThePublicUrl() {
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = false))
        assertEquals(PlannerEndpoint.Unavailable, resolve("\$(PLANNER_BASE_URL)", debug = false))
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = false, publicUrl = "https://x.example.com"))    // never used in release
        assertEquals(PlannerEndpoint.Unavailable, resolve(null, debug = true, publicUrl = null))    // a release source set supplies no public URL
    }
    @Test fun userAgentNamesTheAppAndOnlyAddsAContactWhenThereIsOne() {
        assertEquals("TrainAlarm/0.1", PlannerEndpoint.userAgent("0.1", null))
        assertEquals("TrainAlarm/0.1", PlannerEndpoint.userAgent("0.1", "  "))
        assertEquals("TrainAlarm/0.1 (mailto:hello@example.com)", PlannerEndpoint.userAgent("0.1", "mailto:hello@example.com"))
    }
}
