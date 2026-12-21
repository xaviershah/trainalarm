package com.trainalarm.app.planning

import com.trainalarm.app.KeyValues
import java.time.Instant

/** Builds journeys for store, matcher and session tests. All instants are UTC on 2026-12-23 unless given. */
object PlanFixtures {
    val t0: Instant = Instant.parse("2026-12-23T08:00:00Z")
    fun minutes(n: Double): Instant = t0.plusMillis((n * 60_000).toLong())

    fun train(from: String, to: String, dep: Instant, arr: Instant, id: String, op: String = "GWR", head: String = "Somewhere") =
        PlannedLeg.Train(from, to, dep, arr, op, head, id)
    fun change(at: String, minutes: Int, to: String = at, kind: ChangeKind = ChangeKind.SAME_STATION) = PlannedLeg.Change(at, to, minutes, kind)
    fun journey(vararg legs: PlannedLeg) = PlannedJourney(legs.toList())

    fun direct(from: String = "RDG", to: String = "PAD", dep: Instant = t0, minutes: Int = 30, id: String = "T1") =
        journey(train(from, to, dep, dep.plusSeconds(minutes * 60L), id))

    fun withChange(dep: Instant = t0, id: String = "A") = journey(
        train("BRI", "PAD", dep, dep.plusSeconds(97 * 60), id + "1"),
        change("PAD", 5),
        train("PAD", "LST", dep.plusSeconds(102 * 60), dep.plusSeconds(113 * 60), id + "2", op = "Elizabeth line")
    )

    class MemoryKeyValues : KeyValues {
        val strings = mutableMapOf<String, String>()
        val ints = mutableMapOf<String, Int>()
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun getInt(key: String): Int? = ints[key]
        override fun putInt(key: String, value: Int) { ints[key] = value }
    }
}
