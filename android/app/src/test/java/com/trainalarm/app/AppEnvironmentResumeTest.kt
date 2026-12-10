package com.trainalarm.app

import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.tracking.ActiveJourneyRecord
import com.trainalarm.app.tracking.ActiveJourneyStoring
import com.trainalarm.app.tracking.FakeAlarmScheduler
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import com.trainalarm.app.tracking.ServiceBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppEnvironmentResumeTest {
    private class ThrowingStore(val record: ActiveJourneyRecord? = null, val failLoad: Boolean = true) : ActiveJourneyStoring {
        override fun load(): ActiveJourneyRecord? = if (failLoad) throw IllegalStateException("store broke") else record
        override fun save(record: ActiveJourneyRecord) {}
        override fun clear() {}
    }

    private class MemoryKeyValues : KeyValues {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String) = map[key] as? Int
        override fun putInt(key: String, value: Int) { map[key] = value }
    }

    private class Permissions : PermissionsGateway {
        override val requiredKinds = listOf(PermissionKind.ALARM)
        override val optionalKinds = listOf(PermissionKind.LOCATION)
        override val settingsOnlyKinds = listOf(PermissionKind.BACKGROUND_LOCATION)
        override fun status(kind: PermissionKind) = PermissionStatus.GRANTED
        override suspend fun request(kind: PermissionKind) = PermissionStatus.GRANTED
    }

    @Test fun aThrowingStoreIsContainedAndReportedAsNotResumed() = runBlocking<Unit> {
        val model = SessionModel(
            object : com.trainalarm.app.provider.TrainDataProvider {
                override suspend fun searchStations(query: String) = emptyList<com.trainalarm.app.model.Station>()
                override suspend fun departureBoard(station: com.trainalarm.app.model.Station, from: java.time.Instant, callingAt: com.trainalarm.app.model.Station?) = emptyList<com.trainalarm.app.model.Service>()
                override suspend fun serviceDetails(serviceId: String, date: java.time.LocalDate) = ServiceBuilder.happyPath()
            },
            FakeAlarmScheduler(), StationDirectory.parse("[]"), FakeLocationSource(), FakeClock(ServiceBuilder.time("08:00:00")),
            Permissions(), SettingsStore(MemoryKeyValues()), this, activeJourneys = ThrowingStore()
        )
        val results = mutableListOf<Boolean>()
        val errors = mutableListOf<Exception>()
        resumeAndReport(false, model, { results += it }, { errors += it })
        assertEquals(listOf(false), results)
        assertEquals(1, errors.size)
        assertNotNull(errors[0].message)
        assertTrue(model.phase == SessionPhase.Selecting)
    }
}
