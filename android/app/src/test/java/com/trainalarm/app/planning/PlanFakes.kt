package com.trainalarm.app.planning

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.ServiceBuilder
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A provider whose answers are scripted per call. Counts every call so tests can assert "no request". */
class PlanProvider : TrainDataProvider {
    var boardResult: () -> List<Service> = { emptyList() }
    val details = mutableMapOf<String, () -> Service>()
    /** When set, `serviceDetails` waits on it first (a held-open match). */
    var detailGate: CompletableDeferred<Unit>? = null
    /** Answers consumed one per call (before [details]), per service id, so one test can script a different answer for each caller. */
    val detailSequence = mutableMapOf<String, ArrayDeque<() -> Service>>()
    /** When true the gate wait ignores cancellation, like a request already on the wire that still answers after the app dropped interest. */
    var gateIgnoresCancellation = false
    val boardCalls = mutableListOf<Triple<String, Instant, String?>>()
    val detailCalls = mutableListOf<String>()
    val detailDates = mutableListOf<LocalDate>()
    val totalCalls: Int get() = boardCalls.size + detailCalls.size

    override suspend fun searchStations(query: String): List<Station> = emptyList()
    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
        boardCalls += Triple(station.id, from, callingAt?.id)
        return boardResult()
    }
    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service {
        detailCalls += serviceId
        detailDates += date
        val scripted = detailSequence[serviceId]?.removeFirstOrNull()
        detailGate?.let { gate ->
            if (gateIgnoresCancellation) {
                try { withContext(NonCancellable) { gate.await() } } catch (e: CancellationException) { /* the wire answers anyway */ }
            } else {
                gate.await()
            }
        }
        return (scripted ?: details[serviceId] ?: { throw ProviderError.Http(404) })()
    }
}

/** A planner that answers from a lambda; records every call. */
class FakePlanner : JourneyPlanner {
    var handler: suspend (PlanQuery, PageToken?) -> PlanPage = { _, _ -> PlanPage(emptyList(), null, null, 0) }
    val calls = mutableListOf<Pair<PlanQuery, PageToken?>>()
    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage { calls += query to page; return handler(query, page) }
}

object PlanServices {
    fun service(id: String, directory: StationDirectory, vararg stops: Triple<String, Instant?, Instant?>): Service =
        ServiceBuilder.service(id = id, stops = stops.map { (crs, arr, dep) -> Stop(directory.station(crs)!!, arr, dep, arr, dep) })

    fun forLeg(leg: PlannedLeg.Train, id: String, directory: StationDirectory, shiftSeconds: Long = 0, arrivalShiftSeconds: Long = 0): Service = service(
        id, directory,
        Triple(leg.from, null, leg.departure.plusSeconds(shiftSeconds)),
        Triple(leg.to, leg.arrival.plusSeconds(arrivalShiftSeconds), null)
    )
}
