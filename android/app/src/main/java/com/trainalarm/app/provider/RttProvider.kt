package com.trainalarm.app.provider

import com.trainalarm.app.model.Journey
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.model.StopDisplay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * Null for a missing key or a JSON null. Real Android org.json's
 * `optString(key, null)` returns the string "null" for a JSON null, so never use that form.
 */
internal fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key)

/** What the provider saw on one HTTP response. Header names are lowercased. */
data class RttResponseInfo(val path: String, val status: Int, val headers: Map<String, String>)

/**
 * Realtime Trains' next-generation API (data.rtt.io, gb-nr namespace).
 * Schema verified against the real OpenAPI spec on 2026-09-13 - see
 * docs/spec.md §3. NOT the legacy api.rtt.io, which RTT is shutting down
 * 30 Sep 2026.
 *
 * Bearer tokens come from an [AccessTokenSource] (the real app exchanges a long-life refresh
 * token from https://api-portal.rtt.io). Per RTT's docs a token must not ship inside a
 * distributable client app; fine for the developer's own devices.
 */
class RttProvider(
    /** null = no-auth mode (a proxy holds the RTT token): no Authorization header, no exchange, no 401 retry. */
    private val tokens: AccessTokenSource?,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val onResponse: ((RttResponseInfo) -> Unit)? = null,
    private val onNote: ((String) -> Unit)? = null,
    baseUrl: String = DEFAULT_BASE_URL
) : TrainDataProvider {

    /** A fixed bearer token that is never refreshed. */
    constructor(
        accessToken: String,
        transport: HttpTransport = HttpUrlConnectionTransport(),
        onResponse: ((RttResponseInfo) -> Unit)? = null,
        onNote: ((String) -> Unit)? = null,
        baseUrl: String = DEFAULT_BASE_URL
    ) : this(StaticAccessToken(accessToken), transport, onResponse, onNote, baseUrl)

    /** Drops any query, fragment and trailing slash so appended paths never produce `//` or inherit a query. */
    private val baseUrl: String = baseUrl.substringBefore('#').substringBefore('?').trimEnd('/')

    companion object {
        const val DEFAULT_BASE_URL = "https://data.rtt.io"

        /** No-auth mode for a proxy: requests go to [proxyBaseUrl] with no Authorization header. */
        fun proxy(
            proxyBaseUrl: String,
            transport: HttpTransport = HttpUrlConnectionTransport(),
            onResponse: ((RttResponseInfo) -> Unit)? = null,
            onNote: ((String) -> Unit)? = null
        ): RttProvider = RttProvider(null, transport, onResponse, onNote, proxyBaseUrl)
    }

    override suspend fun searchStations(query: String): List<Station> {
        // RTT's API is location-code based (CRS/TIPLOC), not a free-text
        // station search endpoint - see docs/spec.md §3. A real
        // implementation needs a separate static station name->code
        // dataset (e.g. the UK CRS code list) to resolve free text before
        // calling /gb-nr/location. Left unimplemented rather than guessed.
        throw ProviderError.NotImplemented(
            "RTT has no free-text station search endpoint; resolve to a " +
                "CRS/TIPLOC code via a static station list first."
        )
    }

    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
        // filterTo: only trains that subsequently call at this location (/gb-nr/location in the RTT spec).
        val query = buildMap {
            put("code", station.id)
            put("timeFrom", from.truncatedTo(ChronoUnit.SECONDS).toString())
            if (callingAt != null) put("filterTo", callingAt.id)
        }
        // 204 is "valid query, no services found": an empty board, not an error.
        val json = getJson("/gb-nr/location", query) ?: return emptyList()
        val services = json.optJSONArray("services") ?: JSONArray()
        val summaries = (0 until services.length())
            .mapNotNull { services.optJSONObject(it) }
            .map { RttMapper.serviceSummary(it, station) }
        // Self-check (spec §4.3): the board echoes its window with an offset. If most times sit far outside it,
        // the offset-less times were probably read in the wrong timezone. Logged only; changes nothing.
        val window = json.optJSONObject("query")
        val windowFrom = RttMapper.parseTime(window?.optStringOrNull("timeFrom"))
        val windowTo = RttMapper.parseTime(window?.optStringOrNull("timeTo"))
        if (windowFrom != null && windowTo != null) {
            val times = summaries.mapNotNull { s -> s.journey.stops.firstOrNull()?.let { it.scheduledArrival ?: it.scheduledDeparture } }
            if (RttMapper.timesLookShifted(times, windowFrom, windowTo)) {
                onNote?.invoke("tz-suspect board=${station.id} times=${times.size} window=$windowFrom/$windowTo")
            }
        }
        return summaries
    }

    /** [date] is currently ignored: [serviceId] already identifies the day. Reuse `service.id` when polling. */
    override suspend fun serviceDetails(serviceId: String, date: java.time.LocalDate): Service {
        // The board returns "gb-nr:G77010:2026-12-07" but /gb-nr/service wants "G77010:2026-12-07" (spec §2 V3).
        val identity = serviceId.removePrefix("gb-nr:")
        val json = getJson("/gb-nr/service", mapOf("uniqueIdentity" to identity))
            ?: throw ProviderError.Malformed("empty (204) response")
        val service = json.optJSONObject("service")
            ?: throw ProviderError.Malformed("missing 'service' object")
        return RttMapper.fullService(service)
    }

    private suspend fun getJson(path: String, query: Map<String, String>): JSONObject? {
        val qs = query.entries.joinToString("&") { (k, v) -> "$k=${java.net.URLEncoder.encode(v, "UTF-8")}" }
        if (tokens == null) return decode(send(path, qs, null))
        var token = tokens.token()
        var result = send(path, qs, token)
        if (result.status == 401 && tokens.invalidate(token)) {
            token = tokens.token()
            result = send(path, qs, token)
        }
        return decode(result)
    }

    /** One HTTP round trip. Only IOException is caught, so CancellationException propagates unchanged. */
    private suspend fun send(path: String, qs: String, token: String?): HttpResult {
        val result = try {
            transport.get("$baseUrl$path?$qs", buildMap {
                if (token != null) put("Authorization", "Bearer $token")
                put("Accept", "application/json")
            })
        } catch (e: IOException) {
            throw ProviderError.Network(e.message ?: "I/O failure", e)
        }
        onResponse?.invoke(RttResponseInfo(path, result.status, result.headers))
        return result
    }

    /** Returns null for HTTP 204. */
    private fun decode(result: HttpResult): JSONObject? {
        if (result.status == 204) return null
        if (result.status == 429) throw ProviderError.RateLimited(RetryAfter.parse(result.headers))
        if (result.status !in 200..299) throw ProviderError.Http(result.status)
        if (result.body.isBlank()) throw ProviderError.Malformed("empty response body")
        return try { JSONObject(result.body) } catch (e: JSONException) {
            throw ProviderError.Malformed("invalid JSON: ${e.message}", e)
        }
    }
}

/**
 * Pure JSON -> domain-model mapping, factored out so it's testable against
 * fixture JSON without a network call. Field names here must match the
 * verified schema in docs/spec.md §3 - do not add a field without checking
 * it against the real spec first.
 */
object RttMapper {
    /**
     * True when fewer than half of a board's times fall inside the window RTT echoed (10 minutes of slack each side;
     * needs 3 or more times). On the real 2026-12-07 board an unshifted board has 24 of 24 inside, and a one-hour
     * shift either way leaves 5 or 3 of 24 inside. (A "most are outside" rule misses a one-hour shift: only 12 of 24.)
     */
    fun timesLookShifted(times: List<Instant>, from: Instant, to: Instant): Boolean {
        if (times.size < 3) return false
        val slack = java.time.Duration.ofMinutes(10)
        val inside = times.count { !it.isBefore(from.minus(slack)) && !it.isAfter(to.plus(slack)) }
        return inside * 2 < times.size
    }


    fun station(geographicLocation: JSONObject): Station {
        val shortCodes = geographicLocation.optJSONArray("shortCodes")
        val id = if (shortCodes != null && shortCodes.length() > 0) shortCodes.getString(0)
            else geographicLocation.optStringOrNull("description") ?: "UNKNOWN"
        return Station(
            id = id,
            name = geographicLocation.optStringOrNull("description") ?: id,
            // RTT's GeographicLocation doesn't carry lat/lon - a separate
            // static station dataset supplies coordinates for GPS use.
            // See docs/spec.md §3.
            latitude = 0.0,
            longitude = 0.0
        )
    }

    private val london: ZoneId = ZoneId.of("Europe/London")
    private val localFormat = java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)

    internal fun parseTime(iso: String?): Instant? {
        if (iso.isNullOrBlank()) return null
        try { return OffsetDateTime.parse(iso).toInstant() } catch (e: DateTimeParseException) { /* try next form */ }
        try { return Instant.parse(iso) } catch (e: DateTimeParseException) { /* try next form */ }
        // No offset: local time in London. `atZone` shifts the skipped spring hour forward and resolves the
        // repeated autumn hour to the earlier offset, matching the iOS rule (spec §4.3).
        return try { LocalDateTime.parse(iso, localFormat).atZone(london).toInstant() } catch (e: DateTimeParseException) { null }
    }

    /** Best real-time instant for one activity (arrival/departure), per IndividualTemporalData. */
    private fun bestRealtime(temporal: JSONObject?): Instant? {
        if (temporal == null) return null
        return parseTime(temporal.optStringOrNull("realtimeActual"))
            ?: parseTime(temporal.optStringOrNull("realtimeForecast"))
            ?: parseTime(temporal.optStringOrNull("realtimeEstimate"))
    }

    private fun scheduled(temporal: JSONObject?): Instant? =
        parseTime(temporal?.optStringOrNull("scheduleAdvertised"))

    private fun isActivityCancelled(activity: JSONObject?): Boolean =
        activity?.optBoolean("isCancelled", false) ?: false

    /** Absent or JSON null is null; an unrecognised string is UNKNOWN. */
    private fun displayAs(raw: String?): StopDisplay? = when (raw) {
        null -> null
        "CALL" -> StopDisplay.CALL
        "CANCELLED" -> StopDisplay.CANCELLED
        "DIVERTED" -> StopDisplay.DIVERTED
        "STARTS" -> StopDisplay.STARTS
        "TERMINATES" -> StopDisplay.TERMINATES
        "PASS" -> StopDisplay.PASS
        else -> StopDisplay.UNKNOWN
    }

    /**
     * The platform for a location: actual, then forecast, then planned, trimmed. "0" is a real platform, so only
     * null and blank are skipped (a JSON null reads as null, not the string "null").
     */
    fun platform(metadata: JSONObject?): String? {
        val platforms = metadata?.optJSONObject("platform") ?: return null
        return listOf("actual", "forecast", "planned")
            .firstNotNullOfOrNull { key -> platforms.optStringOrNull(key)?.trim()?.takeIf { it.isNotEmpty() } }
    }

    /**
     * Builds a [Stop] from one location's `temporalData`. The `pass` activity is
     * deliberately not mapped: a PASS stop has null arrival and departure.
     */
    private fun makeStop(station: Station, temporal: JSONObject, metadata: JSONObject?): Stop {
        val arrival = temporal.optJSONObject("arrival")
        val departure = temporal.optJSONObject("departure")
        return Stop(
            station = station,
            scheduledArrival = scheduled(arrival),
            scheduledDeparture = scheduled(departure),
            estimatedArrival = bestRealtime(arrival),
            estimatedDeparture = bestRealtime(departure),
            isArrivalCancelled = isActivityCancelled(arrival),
            isDepartureCancelled = isActivityCancelled(departure),
            displayAs = displayAs(temporal.optStringOrNull("displayAs")),
            hasArrived = parseTime(arrival?.optStringOrNull("realtimeActual")) != null,
            platform = platform(metadata)
        )
    }

    /** Wraps org.json's JSONException (missing required field) so both mappers fail alike. */
    private inline fun <T> asMalformed(what: String, block: () -> T): T =
        try {
            block()
        } catch (e: JSONException) {
            throw ProviderError.Malformed("$what: ${e.message}", e)
        }

    /** Maps one entry of NetworkRailServiceLocations into a [Stop]. */
    fun stop(serviceLocation: JSONObject): Stop = asMalformed("service location") {
        val location = station(serviceLocation.getJSONObject("location"))
        makeStop(location, serviceLocation.getJSONObject("temporalData"), serviceLocation.optJSONObject("locationMetadata"))
    }

    /**
     * A /gb-nr/location entry only carries this one station's temporal data
     * plus origin/destination - not the full calling pattern. This builds a
     * single-stop Journey suitable for a departure-board picker screen;
     * call [RttProvider.serviceDetails] afterward for the full stop list.
     */
    fun serviceSummary(lineUp: JSONObject, atStation: Station): Service = asMalformed("location line-up") {
        val scheduleMetadata = lineUp.getJSONObject("scheduleMetadata")
        val thisStop = makeStop(atStation, lineUp.getJSONObject("temporalData"), lineUp.optJSONObject("locationMetadata"))
        val originPairs = lineUp.optJSONArray("origin")
        val destinationPairs = lineUp.optJSONArray("destination")
        val origin = if (originPairs != null && originPairs.length() > 0)
            station(originPairs.getJSONObject(0).getJSONObject("location")) else atStation
        val destination = if (destinationPairs != null && destinationPairs.length() > 0)
            station(destinationPairs.getJSONObject(0).getJSONObject("location")) else atStation

        Service(
            id = scheduleMetadata.getString("uniqueIdentity"),
            operatorName = scheduleMetadata.optJSONObject("operator")?.optStringOrNull("name") ?: "Unknown",
            journey = Journey(origin, destination, listOf(thisStop))
        )
    }

    /** Maps a full /gb-nr/service response body into a [Service] with its complete stop list. */
    fun fullService(service: JSONObject): Service = asMalformed("service") {
        val scheduleMetadata = service.getJSONObject("scheduleMetadata")
        val locations = service.getJSONArray("locations")
        if (locations.length() == 0) throw ProviderError.Malformed("service had no locations")
        val stops = (0 until locations.length()).map { i -> stop(locations.getJSONObject(i)) }

        val originPairs = service.optJSONArray("origin")
        val destinationPairs = service.optJSONArray("destination")
        val origin = if (originPairs != null && originPairs.length() > 0)
            station(originPairs.getJSONObject(0).getJSONObject("location")) else stops.first().station
        val destination = if (destinationPairs != null && destinationPairs.length() > 0)
            station(destinationPairs.getJSONObject(0).getJSONObject("location")) else stops.last().station

        Service(
            id = scheduleMetadata.getString("uniqueIdentity"),
            operatorName = scheduleMetadata.optJSONObject("operator")?.optStringOrNull("name") ?: "Unknown",
            journey = Journey(origin, destination, stops)
        )
    }
}
