package com.trainalarm.app.planning

import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.HttpTransport
import com.trainalarm.app.provider.HttpUrlConnectionTransport
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RetryAfter
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.hasCoordinate
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/**
 * The MOTIS 2 `/plan` client. HTTP goes through the same [HttpTransport] seam as `RttProvider`; tests pass a
 * `ScriptedTransport`. Mirrors `MotisPlanner.swift`.
 */
class MotisPlanner(
    baseUrl: String,
    private val directory: StationDirectory,
    private val userAgent: String,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    private val now: () -> Instant = { Instant.now() }
) : JourneyPlanner {
    private val base = baseUrl.substringBefore('?').substringBefore('#').trimEnd('/')

    override suspend fun plan(query: PlanQuery, page: PageToken?): PlanPage {
        val effective = page?.query ?: resolved(query, now())
        val url = requestUrl(base, effective, page?.cursor)
        val result = try {
            transport.get(url, mapOf("Accept" to "application/json", "User-Agent" to userAgent))
        } catch (e: IOException) {
            throw ProviderError.Network(e.message ?: "network error", e)
        }
        if (result.status == 429) throw ProviderError.RateLimited(RetryAfter.parse(result.headers))
        if (result.status !in 200..299) throw ProviderError.Http(result.status)
        if (result.body.isEmpty()) throw ProviderError.Malformed("empty response body")
        if (!result.body.trimStart().startsWith("{")) {
            throw ProviderError.Malformed(if (result.body.trimStart().startsWith("[")) "top-level response was not a JSON object" else "invalid JSON: not an object")
        }
        val json = try { JSONObject(result.body) } catch (e: JSONException) { throw ProviderError.Malformed("invalid JSON: ${e.message}", e) }
        return MotisMapper.page(json, effective, directory)
    }

    companion object {
        /** [PlanWhen.Now] becomes a fixed departure, so a later page asks about the same moment. */
        fun resolved(query: PlanQuery, now: Instant): PlanQuery =
            if (query.timing is PlanWhen.Now) query.copy(timing = PlanWhen.DepartAt(now)) else query

        fun requestUrl(base: String, query: PlanQuery, cursor: String?): String {
            if (!query.from.hasCoordinate || !query.to.hasCoordinate) throw ProviderError.Malformed("a station has no coordinates")
            val (time, arriveBy) = when (val t = query.timing) {
                PlanWhen.Now -> throw ProviderError.Malformed("the query time was not resolved")
                is PlanWhen.DepartAt -> t.at to false
                is PlanWhen.ArriveBy -> t.at to true
            }
            val items = sortedMapOf(
                "fromPlace" to place(query.from), "toPlace" to place(query.to), "transitModes" to "RAIL",
                "maxPreTransitTime" to PlanConfig.WALK_CAP_SECONDS.toString(), "maxPostTransitTime" to PlanConfig.WALK_CAP_SECONDS.toString(),
                "detailedTransfers" to "false", "time" to DateTimeFormatter.ISO_INSTANT.format(time.truncatedTo(ChronoUnit.SECONDS)),
                "arriveBy" to arriveBy.toString(), "numItineraries" to PlanConfig.PAGE_SIZE.toString()
            )
            if (cursor != null) items["pageCursor"] = cursor
            return "$base/plan?" + items.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        }

        /** "lat,lon" with six decimals, identical on both platforms (no exponent form). */
        private fun place(s: Station) = String.format(Locale.ROOT, "%.6f,%.6f", s.latitude, s.longitude)
    }
}
