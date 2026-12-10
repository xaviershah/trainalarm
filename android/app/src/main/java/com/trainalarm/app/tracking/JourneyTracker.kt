package com.trainalarm.app.tracking

import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.TrainDataProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneOffset

/**
 * The thin driver around the pure [JourneyMonitor]: it owns the poll loop, applies the monitor's
 * alarm actions through the injected scheduler, and publishes the monitor's events on a flow.
 * All decisions live in [JourneyMonitor]; this class only does I/O and timing.
 */
class JourneyTracker(
    plan: TrackerPlan,
    private val snapshot: Service,
    private val provider: TrainDataProvider,
    private val locationSource: LocationSource,
    private val scheduler: AlarmScheduler,
    private val clock: TrackerClock,
    private val onAlarmError: (String, Throwable) -> Unit = { _, _ -> },
    /** The alarm time an earlier run already armed (a resumed journey); null for a fresh one. */
    private val resumedFire: Instant? = null
) {
    private val monitor = JourneyMonitor(plan)
    private val pollInterval = plan.config.pollInterval
    /** Consecutive rate-limited polls (429); the driver owns this, the monitor only sees the failure kind. */
    private var consecutiveRateLimits = 0
    private var retryAfter: Double? = null
    private val channel = Channel<TrackerEvent>(Channel.UNLIMITED)

    /** Events in the order they happened. Completes on arrival or [stop]. Collect it once. */
    val events: Flow<TrackerEvent> = channel.receiveAsFlow()

    private var state = MonitorState()
    private var job: Job? = null
    private var stopped = false

    /**
     * Schedules the timetable-based alarm from the snapshot, then polls on the [PollCadence] wait
     * (slower when the alarm is far off, backed off after a 429) until arrival or [stop]. The loop runs in [scope]. Does nothing after [stop].
     */
    fun start(scope: CoroutineScope): Job {
        if (stopped) return Job().also { it.complete() }  // a stopped tracker is single-use
        job?.let { return it }
        return scope.launch { run() }.also { job = it }
    }

    /** Stops polling, cancels the alarm and completes the event flow. Safe to call more than once. */
    suspend fun stop() {
        stopped = true
        job?.cancelAndJoin()
        job = null
        try {
            cancelAlarm()
        } finally {
            channel.close()
        }
    }

    /** A failing `cancel()` is reported, never thrown; a real cancellation (stop()) still propagates. */
    private suspend fun cancelAlarm() {
        try {
            scheduler.cancel()
        } catch (e: Exception) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            onAlarmError("cancel", e)
        }
    }

    private suspend fun run() {
        try {
            apply(monitor.start(snapshot, clock.now(), resumedFire))
            while (!state.finished) {
                clock.sleep(nextWait())  // a cancellation here ends the loop: not an outage
                tick()
            }
        } finally {
            channel.close()
        }
    }

    /** The cadence for this tick, or the rate-limit backoff after a 429. Never earlier than either. */
    private fun nextWait(): Double {
        val cadence = PollCadence.interval(pollInterval, state.scheduledFire, clock.now())
        if (consecutiveRateLimits == 0) return cadence
        return PollCadence.rateLimitedWait(cadence, consecutiveRateLimits, retryAfter)
    }

    private fun noteRateLimit(error: Throwable?) {
        when {
            error is ProviderError.RateLimited -> {
                consecutiveRateLimits += 1
                retryAfter = error.retryAfterSeconds?.toDouble()
            }
            error is ProviderError.Http && error.code == 429 -> {
                consecutiveRateLimits += 1
                retryAfter = null
            }
            else -> {
                consecutiveRateLimits = 0
                retryAfter = null
            }
        }
    }

    private suspend fun tick() {
        val fix = locationSource.latestFix()
        val result: PollResult = try {
            PollResult.Success(provider.serviceDetails(snapshot.id, clock.now().atZone(ZoneOffset.UTC).toLocalDate()))
                .also { noteRateLimit(null) }
        } catch (e: CancellationException) {
            // A real cancellation (stop()) must propagate; anything else (e.g. a timeout) is not an outage.
            currentCoroutineContext().ensureActive()
            return
        } catch (e: ProviderError) {
            noteRateLimit(e)
            PollResult.Failure(failureKind(e))
        } catch (e: Exception) {
            noteRateLimit(null)
            PollResult.Failure(FailureKind.Other)
        }
        currentCoroutineContext().ensureActive()
        apply(monitor.step(state, Observation(result, clock.now(), fix)))
    }

    private fun failureKind(error: ProviderError): FailureKind = when (error) {
        is ProviderError.Network -> FailureKind.Network
        is ProviderError.Http -> FailureKind.Http(error.code)
        is ProviderError.RateLimited -> FailureKind.Http(429)
        is ProviderError.Malformed -> FailureKind.Malformed
        is ProviderError.NotImplemented -> FailureKind.Other
    }

    private suspend fun apply(step: MonitorStep) {
        state = step.state
        val pending = step.events.toMutableList()
        when (val action = step.action) {
            AlarmAction.None -> {}
            is AlarmAction.Schedule -> try {
                scheduler.schedule(action.fireAt)
                state = monitor.confirmScheduled(state, action.fireAt)
            } catch (e: Exception) {
                // A real cancellation (stop()) propagates. A spurious CancellationException is a
                // refusal like any other, so the next tick asks again instead of losing the alarm.
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                state = monitor.schedulingFailed(state)
                pending += TrackerEvent.AlarmSchedulingFailed(action.fireAt, e.message ?: e.toString())
            }
            AlarmAction.Cancel -> cancelAlarm()
        }
        pending.forEach { channel.trySend(it) }
    }
}
