package com.trainalarm.app

import android.content.Context
import android.content.Intent
import android.util.Log
import com.trainalarm.app.alarm.AlarmEvents
import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.fieldlog.FieldLogEntry
import com.trainalarm.app.fieldlog.FieldLogFormat
import com.trainalarm.app.fieldlog.LoggingLocationSource
import com.trainalarm.app.fieldlog.LoggingProvider
import com.trainalarm.app.fieldlog.LoggingScheduler
import com.trainalarm.app.tracking.KeyValuesActiveJourneyStore
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.TrackerEvent
import com.trainalarm.app.alarm.ExactAlarmScheduler
import com.trainalarm.app.alarm.SystemExactAlarmGateway
import com.trainalarm.app.demo.DemoEntry
import com.trainalarm.app.planning.KeyValuesJourneyHistoryStore
import com.trainalarm.app.planning.KeyValuesPlanProgressStore
import com.trainalarm.app.planning.KeyValuesRecentSearchStore
import com.trainalarm.app.planning.KeyValuesSavedJourneyStore
import com.trainalarm.app.planning.PlannerEndpoint
import com.trainalarm.app.planning.PlannerEntry
import com.trainalarm.app.planning.makePlanner
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.AccessTokenSource
import com.trainalarm.app.provider.DirectoryBackedProvider
import com.trainalarm.app.provider.FirstTokenInvalidSource
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.RttAccessTokenSource
import com.trainalarm.app.provider.RttProvider
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.PlatformLocationSource
import com.trainalarm.app.tracking.ServiceBackgroundHost
import com.trainalarm.app.tracking.SystemTrackerClock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** What the debug demo entry hands back (see `DemoEntry`). Release builds never get one. */
class DemoSetup(val model: SessionModel, val opensSettings: Boolean, val apply: suspend () -> Unit)

/** Lets the Activity that is on screen answer the model's permission requests. */
class SwitchablePrompter : PermissionPrompter {
    @Volatile var delegate: PermissionPrompter? = null
    override suspend fun requestRuntimePermission(permission: String) { delegate?.requestRuntimePermission(permission) }
    override suspend fun openAndAwaitReturn(intent: Intent) { delegate?.openAndAwaitReturn(intent) }
}

/**
 * The composition root: builds the real app (RTT provider, exact alarms, platform GPS) or, in debug builds
 * without a token or with the `scenario` intent extra, the demo app. One per process, so the session
 * survives Activity recreation. A killed process is picked up again by `resumeJourneyIfReal`, called from the Activity and from `TrackingService`.
 */
class AppEnvironment private constructor(
    val model: SessionModel,
    val settings: SettingsStore,
    val prompter: SwitchablePrompter,
    val liveDataSetUp: Boolean,
    val isDemo: Boolean,
    val opensSettings: Boolean,
    val applyScenario: (suspend () -> Unit)?,
    private val scope: CoroutineScope
) {
    /** The selected tab; lives as long as the environment. */
    val navigation = NavigationModel()

    /**
     * Picks a killed journey up again. Called from `MainActivity.onCreate` and from a null-intent restart of
     * `TrackingService` (best-effort and unconfirmed on a device). A second call is a no-op. Never in the demo.
     * [onFinished] gets true when a journey is being tracked afterwards.
     */
    fun resumeJourneyIfReal(onFinished: (Boolean) -> Unit = {}) {
        scope.launch { resumeAndReport(isDemo, model, onFinished) { Log.w("TrainAlarm", "resume failed", it) } }
    }

    /** The service's "I'm off" action: ends the journey in this environment's scope. */
    fun imOff() { scope.launch { model.imOff() } }

    companion object {
        @Volatile private var instance: AppEnvironment? = null

        fun get(context: Context, scenarioExtra: String?, demoSpeed: Double = 1.0, proxyUrlExtra: String? = null): AppEnvironment =
            instance ?: synchronized(this) { instance ?: build(context.applicationContext, scenarioExtra, demoSpeed, proxyUrlExtra).also { instance = it } }

        private fun build(context: Context, scenarioExtra: String?, demoSpeed: Double, proxyUrlExtra: String?): AppEnvironment {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val keyValues = SharedPrefsKeyValues(context.getSharedPreferences("trainalarm", Context.MODE_PRIVATE))
            val settings = SettingsStore(keyValues)
            val directory = StationDirectory.load(context)
            val prompter = SwitchablePrompter()
            // The only place config becomes a data source. Release never reads the token (readToken is not called) or the override.
            val endpoint = RttEndpoint.fromConfig(BuildConfig.RTT_PROXY_BASE_URL, BuildConfig.DEBUG, { RttToken.current }, proxyUrlExtra)

            val demo = DemoEntry.create(scenarioExtra, endpoint == RttEndpoint.Unavailable, directory, settings, scope, demoSpeed)
            if (demo != null) {
                return AppEnvironment(demo.model, settings, prompter, true, true, demo.opensSettings, onceOnly(demo.apply), scope)
            }
            val location = PlatformLocationSource(context)
            val fieldLog = FieldLogEntry.create(context)
            val onResponse: (com.trainalarm.app.provider.RttResponseInfo) -> Unit = { info -> fieldLog?.log(FieldLogFormat.http(info)) }
            val onNote: (String) -> Unit = { note -> fieldLog?.log(note) }
            var base: TrainDataProvider = when (endpoint) {
                is RttEndpoint.Direct -> {
                    var tokens: AccessTokenSource = RttAccessTokenSource(endpoint.token, onEvent = { event -> fieldLog?.log(event) })
                    if (FieldLogEntry.expireFirstAccessToken(context)) tokens = FirstTokenInvalidSource(tokens)
                    RttProvider(tokens, onResponse = onResponse, onNote = onNote)
                }
                is RttEndpoint.Proxy -> RttProvider.proxy(endpoint.baseUrl, onResponse = onResponse, onNote = onNote)
                RttEndpoint.Unavailable -> UnavailableProvider()
            }
            var locationSource: LocationSource = location
            var alarms: AlarmScheduler = ExactAlarmScheduler(SystemExactAlarmGateway(context))
            if (fieldLog != null) {
                base = LoggingProvider(base, fieldLog)
                locationSource = LoggingLocationSource(location, fieldLog)
                alarms = LoggingScheduler(alarms, fieldLog)
            }
            val plannerEndpoint = PlannerEndpoint.resolve(BuildConfig.PLANNER_BASE_URL, BuildConfig.DEBUG, PlannerEntry.publicBaseUrl)
            val userAgent = PlannerEndpoint.userAgent(BuildConfig.VERSION_NAME, RttEndpoint.parseBuildValue(BuildConfig.PLANNER_CONTACT, "\$(PLANNER_CONTACT)"))
            val planner = plannerEndpoint.makePlanner(directory, userAgent)
            val model = SessionModel(
                provider = DirectoryBackedProvider(base, directory),
                scheduler = alarms,
                directory = directory, location = locationSource, clock = SystemTrackerClock(),
                permissions = SystemPermissions(AndroidPermissionPlatform(context, prompter), KeyValuesAskedStore(keyValues)),
                settings = settings, scope = scope, locationControl = location.asControl(),
                onAlarmError = { message, error -> Log.e("TrainAlarm", message, error) },
                onTrackerEvent = fieldLog?.let { sink -> { event: TrackerEvent -> sink.log(FieldLogFormat.event(event)) } },
                activeJourneys = KeyValuesActiveJourneyStore(keyValues),
                battery = SystemBatteryOptimisation(context),
                backgroundHost = ServiceBackgroundHost(context),
                planning = PlanningDependencies(
                    planner, KeyValuesSavedJourneyStore(keyValues), KeyValuesRecentSearchStore(keyValues),
                    KeyValuesJourneyHistoryStore(keyValues), KeyValuesPlanProgressStore(keyValues)
                )
            )
            scope.launch { AlarmEvents.ringing.collect { if (it) model.alarmRang() } }
            return AppEnvironment(model, settings, prompter, endpoint.liveDataSetUp, false, false, null, scope)
        }
    }
}

/**
 * Resumes and tells [onFinished] whether a journey is tracked. Any failure other than cancellation is logged
 * and reported as false, so a throwing store or scheduler can neither crash the process nor leave the caller waiting.
 */
private const val RESUME_WAIT_POLL_MILLIS = 20L
private const val MAX_RESUME_WAIT_POLLS = 1500   // about 30 s

internal suspend fun resumeAndReport(isDemo: Boolean, model: SessionModel, onFinished: (Boolean) -> Unit, onError: (Exception) -> Unit) {
    val tracking = try {
        resumeUnlessDemo(isDemo, model)
        // resumeIfNeeded returns at once when another resume (e.g. the Activity's) is in flight: wait for it, so the
        // caller sees the real outcome and a service restart does not stop itself during a legitimate resume.
        var waited = 0
        while (model.isResuming && waited < MAX_RESUME_WAIT_POLLS) { kotlinx.coroutines.delay(RESUME_WAIT_POLL_MILLIS); waited += 1 }
        !isDemo && model.phase == SessionPhase.Tracking
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        onError(e)
        false
    }
    onFinished(tracking)
}

/** The demo has no real alarm to pick up, so it never resumes. */
internal suspend fun resumeUnlessDemo(isDemo: Boolean, model: SessionModel) {
    if (!isDemo) model.resumeIfNeeded()
}

/** The scenario is applied once, even if the Activity is recreated (a second run would start a second tracker). */
private fun onceOnly(block: suspend () -> Unit): suspend () -> Unit {
    val done = java.util.concurrent.atomic.AtomicBoolean(false)
    return { if (done.compareAndSet(false, true)) block() }
}

/** Used when there is no RTT token in a non-demo build. Every call fails, and the picker says why. */
class UnavailableProvider : TrainDataProvider {
    override suspend fun searchStations(query: String): List<Station> = throw ProviderError.NotImplemented("Live data is not set up")
    override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> =
        throw ProviderError.NotImplemented("Live data is not set up")
    override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service =
        throw ProviderError.NotImplemented("Live data is not set up")
}
