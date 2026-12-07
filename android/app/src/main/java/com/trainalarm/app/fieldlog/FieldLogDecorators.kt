package com.trainalarm.app.fieldlog

import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.TrackerConfig
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/** Logs each provider call's outcome: kind only, never a message or a URL (spec §4.5). A cancellation is not logged. */
class LoggingProvider(private val base: TrainDataProvider, private val log: FieldLogSink) : TrainDataProvider {
    /** The destination named by the latest board request, so a poll can report the arrival at it. */
    @Volatile private var lastDestination: String? = null

    override suspend fun searchStations(query: String): List<Station> = base.searchStations(query)

    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
        if (callingAt != null) lastDestination = callingAt.id
        return try {
            base.departureBoard(station, from, callingAt).also { log.log("board ok station=${station.id} services=${it.size}") }
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("board failed station=${station.id} kind=${FieldLogFormat.providerError(e)}")
            throw e
        }
    }

    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service =
        try {
            base.serviceDetails(serviceId, date).also { log.log(pollLine(serviceId, it)) }
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("poll failed id=$serviceId kind=${FieldLogFormat.providerError(e)}")
            throw e
        }

    /** `poll ok …`, plus the live and timetable arrival at the destination once a board has named one. */
    private fun pollLine(id: String, service: Service): String {
        val base = "poll ok id=$id stops=${service.journey.stops.size}"
        val destination = lastDestination ?: return base
        val stop = service.journey.stops.lastOrNull { it.station.id == destination } ?: return base
        return "$base dest=$destination eta=${FieldLogFormat.iso(stop.estimatedArrival)} sched=${FieldLogFormat.iso(stop.scheduledArrival)}" +
            " delay=${FieldLogFormat.delay(stop.estimatedArrival, stop.scheduledArrival)}"
    }
}

/** Logs every fix the tracker reads: accuracy, age and whether it is usable. Never the position. */
class LoggingLocationSource(
    private val base: LocationSource,
    private val log: FieldLogSink,
    private val now: () -> Instant = { Instant.now() }
) : LocationSource {
    override fun latestFix(): LocationFix? = base.latestFix().also {
        val config = TrackerConfig(leadTime = 0.0)
        log.log(FieldLogFormat.fix(it, now(), config.maxFixAccuracy, config.maxFixAge))
    }
}

/** Logs each alarm call, including the OS refusing one. */
class LoggingScheduler(private val base: AlarmScheduler, private val log: FieldLogSink) : AlarmScheduler {
    override suspend fun schedule(fireAt: Instant) {
        try {
            base.schedule(fireAt)
            log.log("alarm schedule fireAt=${FieldLogFormat.iso(fireAt)}")
        } catch (e: Throwable) {
            if (e !is CancellationException) log.log("alarm schedule-failed fireAt=${FieldLogFormat.iso(fireAt)} error=${e::class.simpleName}")
            throw e
        }
    }

    override suspend fun cancel() {
        base.cancel()
        log.log("alarm cancel")
    }
}
