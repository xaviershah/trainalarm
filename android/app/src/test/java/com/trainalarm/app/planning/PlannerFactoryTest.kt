package com.trainalarm.app.planning

import com.trainalarm.app.provider.StationDirectory
import java.io.File
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerFactoryTest {
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))

    @Test fun theResolverResultBecomesThePlanner() {
        assertTrue(PlannerEndpoint.Custom("https://planner.example.com/api/v6").makePlanner(directory, "ua") is MotisPlanner)
        assertTrue(PlannerEndpoint.Public("https://planner.example.com/api/v6").makePlanner(directory, "ua") is MotisPlanner)
        assertNull(PlannerEndpoint.Unavailable.makePlanner(directory, "ua"))
    }
}
