package com.trainalarm.app

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.TrainDataProvider
import java.time.Instant
import java.time.LocalDate

/**
 * Wraps the provider handed to the tracker: every successful `serviceDetails` for the tracked service is also
 * reported to the model, so the stop times stay live without another request. Board, search and failed calls pass through.
 */
class StopsReportingProvider(
    private val base: TrainDataProvider,
    private val trackedServiceId: String,
    private val onRefreshed: (Service) -> Unit
) : TrainDataProvider {
    override suspend fun searchStations(query: String): List<Station> = base.searchStations(query)

    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> =
        base.departureBoard(station, from, callingAt)

    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service {
        val service = base.serviceDetails(serviceId, date)
        if (service.id == trackedServiceId) onRefreshed(service)
        return service
    }
}
