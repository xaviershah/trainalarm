package com.trainalarm.app.planning

import com.trainalarm.app.provider.HttpResult
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.ScriptedTransport
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MotisPlannerTest {
    private val base = "https://api.transitous.org/api/v6"
    private val departAt = Instant.parse("2026-12-23T08:00:00Z")
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))

    private fun fixture(name: String) = javaClass.getResourceAsStream("/fixtures/$name.json")!!.bufferedReader().readText()
    private fun ok(name: String) = HttpResult(200, fixture(name))
    private fun planner(t: ScriptedTransport, baseUrl: String = base, now: Instant = departAt) =
        MotisPlanner(baseUrl, directory, "TrainAlarm/0.1 (test)", t) { now }
    private fun query(from: String = "RDG", to: String = "PAD", timing: PlanWhen = PlanWhen.DepartAt(departAt)) =
        PlanQuery(directory.station(from)!!, directory.station(to)!!, timing)
    private fun items(url: String): Map<String, String> = url.substringAfter('?').split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
    private fun thrown(block: suspend () -> Unit): Throwable? = runBlocking { try { block(); null } catch (e: Throwable) { e } }

    @Test fun requestCarriesTheDocumentedParameters() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-direct"))
        val page = planner(t).plan(query())
        val (url, headers) = t.requests.single()
        assertTrue(url, url.startsWith("https://api.transitous.org/api/v6/plan?"))
        assertEquals(mapOf(
            "fromPlace" to "51.458786,-0.971863", "toPlace" to "51.515996,-0.176174", "transitModes" to "RAIL",
            "maxPreTransitTime" to "60", "maxPostTransitTime" to "60", "detailedTransfers" to "false",
            "time" to "2026-12-23T08:00:00Z", "arriveBy" to "false", "numItineraries" to "5"
        ), items(url))
        assertEquals("TrainAlarm/0.1 (test)", headers["User-Agent"])
        assertEquals("application/json", headers["Accept"])
        assertEquals(4, page.journeys.size)
    }

    @Test fun arriveByAndACursorRepeatTheFullQuery() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-arrive-by"), ok("motis-plan-direct-next"))
        val first = planner(t).plan(query(timing = PlanWhen.ArriveBy(departAt)))
        assertEquals("true", items(t.requests[0].first)["arriveBy"])
        planner(t).plan(query("PAD", "RDG"), first.laterToken)       // the token's own query wins
        val second = items(t.requests[1].first)
        assertEquals("LATER|1798020060", second["pageCursor"])
        assertEquals("51.458786,-0.971863", second["fromPlace"])
        assertEquals("true", second["arriveBy"])
        assertEquals("2026-12-23T08:00:00Z", second["time"])
        assertEquals("RAIL", second["transitModes"])
    }

    @Test fun nowIsResolvedByTheClockAndCarriedInTheToken() = runBlocking<Unit> {
        val now = Instant.parse("2026-12-23T07:30:00Z")
        val t = ScriptedTransport(ok("motis-plan-direct"))
        val page = planner(t, now = now).plan(query(timing = PlanWhen.Now))
        assertEquals("2026-12-23T07:30:00Z", items(t.requests.single().first)["time"])
        assertEquals(PlanWhen.DepartAt(now), page.laterToken?.query?.timing)
    }

    @Test fun everyFixtureIsPairedWithItsQueryThroughTheManifest() = runBlocking<Unit> {
        val manifest = JSONObject(fixture("motis-plan-manifest"))
        val files = manifest.getJSONObject("files")
        val fixed = manifest.getJSONObject("fixedParams")
        assertEquals(7, files.length())
        for (name in files.keys()) {
            val entry = files.getJSONObject(name)
            val t = ScriptedTransport(ok(name.removeSuffix(".json")))
            val time = Instant.parse(entry.getString("time"))
            val q = query(entry.getString("from"), entry.getString("to"),
                if (entry.optString("arriveBy") == "true") PlanWhen.ArriveBy(time) else PlanWhen.DepartAt(time))
            val token = if (entry.has("pageCursor")) PageToken(entry.getString("pageCursor"), q) else null
            planner(t).plan(q, token)
            val sent = items(t.requests.single().first)
            assertEquals(name, entry.getString("time"), sent["time"])
            assertEquals(name, entry.optString("arriveBy", "false"), sent["arriveBy"])
            assertEquals(name, if (entry.has("pageCursor")) entry.getString("pageCursor") else null, sent["pageCursor"])
            for (key in fixed.keys()) assertEquals("$name $key", fixed.getString(key), sent[key])
        }
    }

    @Test fun anEmptyResultIsAnEmptyPage() = runBlocking<Unit> {
        assertTrue(planner(ScriptedTransport(ok("motis-plan-beyond-horizon"))).plan(query()).journeys.isEmpty())
    }

    @Test fun failuresMapToTheExistingProviderErrors() {
        fun error(reply: Any): Throwable? = thrown { planner(ScriptedTransport(reply)).plan(query()) }
        assertEquals(400, (error(HttpResult(400, """{"error":"missing parameter: fromPlace"}""")) as ProviderError.Http).code)
        assertEquals(404, (error(HttpResult(404, "")) as ProviderError.Http).code)
        assertEquals(500, (error(HttpResult(500, "")) as ProviderError.Http).code)
        assertEquals(30L, (error(HttpResult(429, "", mapOf("retry-after" to "30"))) as ProviderError.RateLimited).retryAfterSeconds)
        assertTrue(error(SocketTimeoutException("timed out")) is ProviderError.Network)
        assertTrue(error(IOException("no route")) is ProviderError.Network)
        assertEquals("empty response body", (error(HttpResult(200, "")) as ProviderError.Malformed).reason)
        assertEquals("top-level response was not a JSON object", (error(HttpResult(200, "[]")) as ProviderError.Malformed).reason)
        assertTrue((error(HttpResult(200, "not json")) as ProviderError.Malformed).reason.startsWith("invalid JSON"))
    }

    @Test fun cancellationStaysCancellation() {
        val transport = object : com.trainalarm.app.provider.HttpTransport {
            override suspend fun get(url: String, headers: Map<String, String>): HttpResult = throw CancellationException("cancelled")
        }
        assertTrue(thrown { MotisPlanner(base, directory, "ua", transport).plan(query()) } is CancellationException)
    }

    @Test fun aStationWithNoCoordinatesThrowsMalformedAndSendsNothing() {
        val t = ScriptedTransport()
        val none = com.trainalarm.app.model.Station("XXX", "Nowhere", 0.0, 0.0)
        val error = thrown { planner(t).plan(PlanQuery(none, directory.station("PAD")!!, PlanWhen.Now)) }
        assertEquals("a station has no coordinates", (error as ProviderError.Malformed).reason)
        assertTrue(t.requests.isEmpty())
    }

    @Test fun aBaseUrlWithATrailingSlashAndAQueryIsNormalised() = runBlocking<Unit> {
        val t = ScriptedTransport(ok("motis-plan-direct"))
        planner(t, "https://planner.example.com/api/v6/?x=1#f").plan(query())
        val url = t.requests.single().first
        assertTrue(url, url.startsWith("https://planner.example.com/api/v6/plan?"))
        assertFalse(url.contains("x=1"))
        assertFalse(url.contains("#"))
    }
}
