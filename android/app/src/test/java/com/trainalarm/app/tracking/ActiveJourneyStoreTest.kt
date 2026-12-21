package com.trainalarm.app.tracking

import com.trainalarm.app.KeyValues
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveJourneyStoreTest {
    private class Memory : KeyValues {
        val strings = mutableMapOf<String, String>()
        val ints = mutableMapOf<String, Int>()
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun getInt(key: String): Int? = ints[key]
        override fun putInt(key: String, value: Int) { ints[key] = value }
    }

    private val kv = Memory()
    private val store = KeyValuesActiveJourneyStore(kv)

    private fun record(eta: Instant? = Instant.ofEpochSecond(1_800_000_600)) = ActiveJourneyRecord(
        "W12345:2026-12-08", "WAT", "BSK", 10, Instant.ofEpochSecond(1_800_000_000), eta
    )

    @Test fun emptyStoreLoadsNull() = assertNull(store.load())

    @Test fun roundTripWithEta() {
        store.save(record())
        assertEquals(record(), store.load())
    }

    @Test fun roundTripWithoutEta() {
        store.save(record(eta = null))
        assertEquals(record(eta = null), store.load())
        assertNull(store.load()?.eta)
    }

    @Test fun clearRemovesTheRecord() {
        store.save(record())
        store.clear()
        assertNull(store.load())
    }

    @Test fun saveOverwrites() {
        store.save(record())
        val other = record().copy(leadMinutes = 5, alarmAt = Instant.ofEpochSecond(1_800_000_300))
        store.save(other)
        assertEquals(other, store.load())
    }

    @Test fun corruptDataReadsAsNull() {
        kv.putString(KeyValuesActiveJourneyStore.KEY, "not json")
        assertNull(store.load())
        kv.putString(KeyValuesActiveJourneyStore.KEY, """{"serviceId":"x"}""")
        assertNull(store.load())
    }

    @Test fun inMemoryFakeBehavesTheSame() {
        val fake = InMemoryActiveJourneyStore()
        assertNull(fake.load())
        fake.save(record())
        assertEquals(record(), fake.load())
        fake.clear()
        assertNull(fake.load())
    }

    @Test fun anOldRecordWithNoPlanReferenceStillLoads() {
        kv.putString(KeyValuesActiveJourneyStore.KEY, """{"serviceId":"a","boardingId":"WAT","destinationId":"BSK","leadMinutes":10,"alarmAt":1800000000}""")
        val record = store.load()!!
        assertNull(record.planRef)
        assertNull(record.eta)
    }

    @Test fun thePlanReferenceRoundTrips() {
        val withPlan = record().copy(planRef = PlanRef("1798-T1", 2))
        store.save(withPlan)
        assertEquals(withPlan, store.load())
    }
}
