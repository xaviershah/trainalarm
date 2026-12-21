package com.trainalarm.app.planning

import com.trainalarm.app.KeyValues
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

// envelope and coding

/** One JSON string `{"v":1,"items":[...]}` per store. Anything unreadable or of another version reads as empty. */
object VersionedBlob {
    const val VERSION = 1

    fun read(store: KeyValues, key: String): List<JSONObject> {
        val text = store.getString(key)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return try {
            val root = JSONObject(text)
            if (root.optInt("v", -1) != VERSION) return emptyList()
            val items = root.getJSONArray("items")
            (0 until items.length()).map { items.getJSONObject(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun write(store: KeyValues, key: String, items: List<JSONObject>) =
        store.putString(key, JSONObject().put("v", VERSION).put("items", JSONArray(items)).toString())
}

/** Journeys as JSON: CRS codes and epoch seconds only (no names, no tokens). */
object PlanCoding {
    fun json(journey: PlannedJourney): JSONObject = JSONObject().put("legs", JSONArray(journey.legs.map { json(it) }))

    fun json(leg: PlannedLeg): JSONObject = when (leg) {
        is PlannedLeg.Train -> JSONObject().put("t", "train").put("f", leg.from).put("to", leg.to)
            .put("d", leg.departure.epochSecond).put("a", leg.arrival.epochSecond)
            .put("op", leg.operatorName).put("h", leg.headsign).put("id", leg.tripId)
        is PlannedLeg.Change -> JSONObject().put("t", "change").put("f", leg.from).put("to", leg.to)
            .put("m", leg.minutes).put("k", leg.kind.code)
    }

    fun journey(o: JSONObject): PlannedJourney? = try {
        val raw = o.getJSONArray("legs")
        val legs = (0 until raw.length()).map { leg(raw.getJSONObject(it)) ?: return null }
        if (legs.none { it is PlannedLeg.Train }) null else PlannedJourney(legs)
    } catch (e: Exception) {
        null
    }

    fun leg(o: JSONObject): PlannedLeg? = try {
        when (o.getString("t")) {
            "train" -> PlannedLeg.Train(o.getString("f"), o.getString("to"), Instant.ofEpochSecond(o.getLong("d")), Instant.ofEpochSecond(o.getLong("a")),
                o.optString("op", ""), o.optString("h", ""), o.getString("id"))
            "change" -> ChangeKind.values().firstOrNull { it.code == o.getString("k") }
                ?.let { PlannedLeg.Change(o.getString("f"), o.getString("to"), o.getInt("m"), it) }
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}

// Saved journeys (Upcoming)

object SavedJourneyList {
    const val CAP = 20
    const val GRACE_AFTER_DEPARTURE_SECONDS = 15 * 60L

    /** Soonest first, without journeys whose first departure was 15 minutes ago or more. */
    fun live(list: List<PlannedJourney>, now: Instant): List<PlannedJourney> =
        list.filter { now.isBefore(it.departure.plusSeconds(GRACE_AFTER_DEPARTURE_SECONDS)) }.sortedBy { it.departure }

    /** Dedupe on id; when over the cap the latest-departing is dropped (which can be the new one). */
    fun adding(journey: PlannedJourney, list: List<PlannedJourney>, now: Instant): List<PlannedJourney> {
        val items = live(list, now)
        if (items.any { it.id == journey.id }) return items
        return (items + journey).sortedBy { it.departure }.take(CAP)
    }
}

interface SavedJourneyStoring {
    fun load(): List<PlannedJourney>
    fun add(journey: PlannedJourney)
    fun remove(id: String)
}

class KeyValuesSavedJourneyStore(private val store: KeyValues, private val now: () -> Instant = { Instant.now() }) : SavedJourneyStoring {
    private fun read() = VersionedBlob.read(store, KEY).mapNotNull(PlanCoding::journey)
    private fun write(items: List<PlannedJourney>) = VersionedBlob.write(store, KEY, items.map { PlanCoding.json(it) })
    override fun load() = SavedJourneyList.live(read(), now())
    override fun add(journey: PlannedJourney) = write(SavedJourneyList.adding(journey, read(), now()))
    override fun remove(id: String) = write(read().filter { it.id != id })
    companion object { const val KEY = "savedJourneys" }
}

class InMemorySavedJourneyStore(items: List<PlannedJourney> = emptyList(), private val now: () -> Instant = { Instant.now() }) : SavedJourneyStoring {
    private var items = items
    override fun load() = SavedJourneyList.live(items, now())
    override fun add(journey: PlannedJourney) { items = SavedJourneyList.adding(journey, items, now()) }
    override fun remove(id: String) { items = items.filter { it.id != id } }
}

// Recent searches

data class StationPair(val from: String, val to: String)

object RecentSearchList {
    const val CAP = 8
    fun adding(pair: StationPair, list: List<StationPair>): List<StationPair> = (listOf(pair) + list.filter { it != pair }).take(CAP)
}

interface RecentSearchStoring {
    fun load(): List<StationPair>
    fun record(pair: StationPair)
}

class KeyValuesRecentSearchStore(private val store: KeyValues) : RecentSearchStoring {
    override fun load(): List<StationPair> = VersionedBlob.read(store, KEY).mapNotNull { o ->
        if (o.has("f") && o.has("to")) StationPair(o.optString("f"), o.optString("to")) else null
    }
    override fun record(pair: StationPair) =
        VersionedBlob.write(store, KEY, RecentSearchList.adding(pair, load()).map { JSONObject().put("f", it.from).put("to", it.to) })
    companion object { const val KEY = "recentSearches" }
}

class InMemoryRecentSearchStore(items: List<StationPair> = emptyList()) : RecentSearchStoring {
    private var items = items
    override fun load() = items
    override fun record(pair: StationPair) { items = RecentSearchList.adding(pair, items) }
}

// History (Past journeys)

data class HistoryEntry(val from: String, val to: String, val departure: Instant, val arrival: Instant, val changes: Int, val completedAt: Instant)

object HistoryList {
    const val CAP = 50
    fun adding(entry: HistoryEntry, list: List<HistoryEntry>): List<HistoryEntry> = (listOf(entry) + list).take(CAP)
}

interface JourneyHistoryStoring {
    fun load(): List<HistoryEntry>
    fun add(entry: HistoryEntry)
}

class KeyValuesJourneyHistoryStore(private val store: KeyValues) : JourneyHistoryStoring {
    override fun load(): List<HistoryEntry> = VersionedBlob.read(store, KEY).mapNotNull { o ->
        try {
            HistoryEntry(o.getString("f"), o.getString("to"), Instant.ofEpochSecond(o.getLong("d")), Instant.ofEpochSecond(o.getLong("a")),
                o.getInt("c"), Instant.ofEpochSecond(o.getLong("at")))
        } catch (e: Exception) { null }
    }
    override fun add(entry: HistoryEntry) = VersionedBlob.write(store, KEY, HistoryList.adding(entry, load()).map { e ->
        JSONObject().put("f", e.from).put("to", e.to).put("d", e.departure.epochSecond).put("a", e.arrival.epochSecond)
            .put("c", e.changes).put("at", e.completedAt.epochSecond)
    })
    companion object { const val KEY = "journeyHistory" }
}

class InMemoryJourneyHistoryStore(items: List<HistoryEntry> = emptyList()) : JourneyHistoryStoring {
    private var items = items
    override fun load() = items
    override fun add(entry: HistoryEntry) { items = HistoryList.adding(entry, items) }
}

// Plan progress

/** The plan being followed. [nextLegIndex] indexes `journey.legs` for the train after the one now tracked; null when the tracked train is last. */
data class PlanProgress(val journey: PlannedJourney, val nextLegIndex: Int?) {
    /** An hour after the next leg's departure; an hour after arrival when no train follows. */
    val expiresAt: Instant
        get() = ((nextLegIndex?.let { journey.legs[it] as? PlannedLeg.Train })?.departure ?: journey.arrival).plusSeconds(KEEP_AFTER_SECONDS)

    /** True when [nextLegIndex] is null or points at a train leg. */
    val isConsistent: Boolean get() = nextLegIndex == null || (nextLegIndex in journey.legs.indices && journey.legs[nextLegIndex] is PlannedLeg.Train)

    companion object { const val KEEP_AFTER_SECONDS = 3600L }
}

interface PlanProgressStoring {
    /** null when nothing is stored, the data is unreadable, or the progress has expired. */
    fun load(): PlanProgress?
    fun save(progress: PlanProgress)
    fun clear()
}

class KeyValuesPlanProgressStore(private val store: KeyValues, private val now: () -> Instant = { Instant.now() }) : PlanProgressStoring {
    override fun load(): PlanProgress? {
        val o = VersionedBlob.read(store, KEY).firstOrNull() ?: return null
        val journey = o.optJSONObject("journey")?.let(PlanCoding::journey) ?: return null
        val progress = PlanProgress(journey, if (o.has("next")) o.optInt("next") else null)
        return progress.takeIf { it.isConsistent && !now().isAfter(it.expiresAt) }
    }
    override fun save(progress: PlanProgress) {
        val item = JSONObject().put("journey", PlanCoding.json(progress.journey))
        progress.nextLegIndex?.let { item.put("next", it) }
        VersionedBlob.write(store, KEY, listOf(item))
    }
    /** `KeyValues` cannot remove a key, so an empty string stands for nothing. */
    override fun clear() = store.putString(KEY, "")
    companion object { const val KEY = "planProgress" }
}

class InMemoryPlanProgressStore(private var progress: PlanProgress? = null, private val now: () -> Instant = { Instant.now() }) : PlanProgressStoring {
    override fun load() = progress?.takeIf { it.isConsistent && !now().isAfter(it.expiresAt) }
    override fun save(progress: PlanProgress) { this.progress = progress }
    override fun clear() { progress = null }
}
