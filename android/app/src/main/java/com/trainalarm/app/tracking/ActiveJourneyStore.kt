package com.trainalarm.app.tracking

import com.trainalarm.app.KeyValues
import java.time.Instant
import org.json.JSONObject

/** Which leg of which followed plan a tracked journey is (absent in older records). */
data class PlanRef(val journeyId: String, val legIndex: Int)

/** What is kept so a killed app can pick a journey up again. Epoch instants only; no token or location. */
data class ActiveJourneyRecord(
    val serviceId: String,
    val boardingId: String,
    val destinationId: String,
    val leadMinutes: Int,
    /** The accepted alarm fire time. */
    val alarmAt: Instant,
    val eta: Instant?,
    /** Set when the journey is one leg of a followed plan; null for an ordinary tracked train. */
    val planRef: PlanRef? = null
)

interface ActiveJourneyStoring {
    /** null when nothing is stored or the stored data is unreadable. */
    fun load(): ActiveJourneyRecord?
    fun save(record: ActiveJourneyRecord)
    fun clear()
}

/** Keeps the record as one JSON string in [KeyValues] (which has only string and int). */
class KeyValuesActiveJourneyStore(private val store: KeyValues) : ActiveJourneyStoring {
    override fun load(): ActiveJourneyRecord? {
        val text = store.getString(KEY)?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            val json = JSONObject(text)
            ActiveJourneyRecord(
                serviceId = json.getString("serviceId"),
                boardingId = json.getString("boardingId"),
                destinationId = json.getString("destinationId"),
                leadMinutes = json.getInt("leadMinutes"),
                alarmAt = Instant.ofEpochSecond(json.getLong("alarmAt")),
                eta = if (json.has("eta") && !json.isNull("eta")) Instant.ofEpochSecond(json.getLong("eta")) else null,
                planRef = if (json.has("planJourneyId") && !json.isNull("planJourneyId")) PlanRef(json.getString("planJourneyId"), json.getInt("planLegIndex")) else null
            )
        } catch (e: Exception) {
            null
        }
    }

    override fun save(record: ActiveJourneyRecord) {
        val json = JSONObject()
            .put("serviceId", record.serviceId)
            .put("boardingId", record.boardingId)
            .put("destinationId", record.destinationId)
            .put("leadMinutes", record.leadMinutes)
            .put("alarmAt", record.alarmAt.epochSecond)
        record.eta?.let { json.put("eta", it.epochSecond) }
        record.planRef?.let { json.put("planJourneyId", it.journeyId).put("planLegIndex", it.legIndex) }
        store.putString(KEY, json.toString())
    }

    /** `KeyValues` cannot remove a key, so an empty string stands for no record. */
    override fun clear() = store.putString(KEY, "")

    companion object {
        const val KEY = "activeJourney"
    }
}

/** The default for a model that is not given a real store (tests, demo): nothing outlives the process. */
class InMemoryActiveJourneyStore(var record: ActiveJourneyRecord? = null) : ActiveJourneyStoring {
    override fun load(): ActiveJourneyRecord? = record
    override fun save(record: ActiveJourneyRecord) { this.record = record }
    override fun clear() { record = null }
}
