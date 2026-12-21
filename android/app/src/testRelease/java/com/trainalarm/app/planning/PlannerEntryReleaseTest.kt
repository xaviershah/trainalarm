package com.trainalarm.app.planning

import org.junit.Assert.assertNull
import org.junit.Test

class PlannerEntryReleaseTest {
    @Test fun releaseBuildsContainNoPublicServerUrl() = assertNull(PlannerEntry.publicBaseUrl)
}
