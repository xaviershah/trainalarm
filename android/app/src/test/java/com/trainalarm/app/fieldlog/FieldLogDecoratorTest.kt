package com.trainalarm.app.fieldlog

import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.LocationFix
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.ServiceBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

private class RecordingSink : FieldLogSink {
    val lines = mutableListOf<String>()
    override fun log(line: String) { lines.add(line) }
}

private class StubProvider(
    private val board: () -> List<Service> = { emptyList() },
    private val details: () -> Service = { throw ProviderError.Http(400) }
) : TrainDataProvider {
    override suspend fun searchStations(query: String): List<Station> = emptyList()
    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> = board()
    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service = details()
}

private class StubScheduler(private val error: Throwable? = null) : AlarmScheduler {
    override suspend fun schedule(fireAt: Instant) { error?.let { throw it } }
    override suspend fun cancel() {}
}

class FieldLogDecoratorTest {
    private val station = Station("KGX", "London Kings Cross", 51.53, -0.12)
    private val t0 = Instant.parse("2026-12-07T14:33:27Z")

    @Test fun provider_logsPollSuccessAndFailureByKindOnly() = runBlocking<Unit> {
        val sink = RecordingSink()
        val service = ServiceBuilder.happyPath()
        LoggingProvider(StubProvider(details = { service }), sink).serviceDetails(service.id, LocalDate.of(2026, 12, 7))
        runCatching { LoggingProvider(StubProvider(details = { throw ProviderError.Http(400) }), sink).serviceDetails("gb-nr:G1:2026-12-07", LocalDate.of(2026, 12, 7)) }
        assertEquals(listOf("poll ok id=${service.id} stops=${service.journey.stops.size}", "poll failed id=gb-nr:G1:2026-12-07 kind=http(400)"), sink.lines)
    }

    @Test fun provider_logsBoardResultsAndNeverLogsACancellation() = runBlocking<Unit> {
        val sink = RecordingSink()
        LoggingProvider(StubProvider(board = { listOf(ServiceBuilder.happyPath()) }), sink).departureBoard(station, t0, null)
        runCatching { LoggingProvider(StubProvider(board = { throw ProviderError.Network("down") }), sink).departureBoard(station, t0, null) }
        try {
            LoggingProvider(StubProvider(board = { throw CancellationException("stop") }), sink).departureBoard(station, t0, null)
            fail("must rethrow")
        } catch (e: CancellationException) { /* expected */ }
        assertEquals(listOf("board ok station=KGX services=1", "board failed station=KGX kind=network"), sink.lines)
    }

    @Test fun pollLine_carriesTheDestinationEtaAndDelayOnceABoardNamedIt() = runBlocking<Unit> {
        val sink = RecordingSink()
        val service = ServiceBuilder.happyPath()
        val destination = service.journey.stops.last()
        val provider = LoggingProvider(StubProvider(board = { listOf(service) }, details = { service }), sink)
        provider.serviceDetails(service.id, LocalDate.of(2026, 12, 7))                        // no board yet: no destination part
        provider.departureBoard(station, t0, destination.station)
        provider.serviceDetails(service.id, LocalDate.of(2026, 12, 7))
        assertEquals("poll ok id=${service.id} stops=${service.journey.stops.size}", sink.lines[0])
        val line = sink.lines[2]
        assertTrue(line, line.startsWith("poll ok id=${service.id} stops=${service.journey.stops.size} dest=${destination.station.id} eta="))
        assertTrue(line, line.contains(" sched=${FieldLogFormat.iso(destination.scheduledArrival)} delay="))
    }

    @Test fun scheduler_logsScheduleCancelAndFailure() = runBlocking<Unit> {
        val sink = RecordingSink()
        val good = LoggingScheduler(StubScheduler(), sink)
        good.schedule(t0); good.cancel()
        runCatching { LoggingScheduler(StubScheduler(ProviderError.Http(1)), sink).schedule(t0) }
        assertEquals(listOf("alarm schedule fireAt=2026-12-07T14:33:27Z", "alarm cancel",
            "alarm schedule-failed fireAt=2026-12-07T14:33:27Z error=Http"), sink.lines)
    }

    @Test fun location_logsAccuracyAndAgeNeverThePosition() {
        val sink = RecordingSink()
        val fix = LocationFix(51.5, -0.1, t0.minusSeconds(3), 12.0)
        val source = LoggingLocationSource(object : LocationSource { override fun latestFix() = fix }, sink) { t0 }
        assertEquals(fix, source.latestFix())
        assertEquals(listOf("fix accuracy=12m age=3s usable=true"), sink.lines)
        assertFalse(sink.lines[0].contains("51.5"))
    }
}
