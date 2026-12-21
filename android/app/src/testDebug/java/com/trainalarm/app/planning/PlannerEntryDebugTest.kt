package com.trainalarm.app.planning

import org.junit.Assert.assertEquals
import org.junit.Test

class PlannerEntryDebugTest {
    @Test fun debugBuildsKnowThePublicServer() = assertEquals("https://api.transitous.org/api/v6", PlannerEntry.publicBaseUrl)
}
