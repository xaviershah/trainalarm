import Foundation

/// The thin driver around the pure `JourneyMonitor`: it owns the poll loop, applies the
/// monitor's alarm actions through the injected scheduler, and publishes the monitor's events on
/// a stream. All decisions live in `JourneyMonitor`; this type only does I/O and timing.
actor JourneyTracker {
    /// Events in the order they happened. Finishes when the journey ends (arrival) or on `stop()`.
    nonisolated let events: AsyncStream<TrackerEvent>

    private let continuation: AsyncStream<TrackerEvent>.Continuation
    private let monitor: JourneyMonitor
    private let snapshot: Service
    private let provider: TrainDataProvider
    private let locationSource: LocationSource
    private let scheduler: AlarmScheduler
    private let clock: TrackerClock
    private var state = MonitorState()
    private var loop: Task<Void, Never>?
    private var stopped = false
    /// Consecutive rate-limited polls (429); the driver owns this, the monitor only sees the failure kind.
    private var consecutiveRateLimits = 0
    private var retryAfter: TimeInterval?
    /// The alarm time an earlier run already armed (a resumed journey); nil for a fresh one.
    private let resumedFire: Date?

    init(
        plan: TrackerPlan,
        snapshot: Service,
        provider: TrainDataProvider,
        locationSource: LocationSource,
        scheduler: AlarmScheduler,
        clock: TrackerClock,
        resumedFire: Date? = nil
    ) {
        self.resumedFire = resumedFire
        let (stream, continuation) = AsyncStream.makeStream(of: TrackerEvent.self)
        self.events = stream
        self.continuation = continuation
        self.monitor = JourneyMonitor(plan: plan)
        self.snapshot = snapshot
        self.provider = provider
        self.locationSource = locationSource
        self.scheduler = scheduler
        self.clock = clock
    }

    /// Schedules the timetable-based alarm from the snapshot, then polls on the `PollCadence` wait
    /// (slower when the alarm is far off, backed off after a 429) until arrival or `stop()`. Does nothing after `stop()`.
    func start() {
        guard loop == nil, !stopped else { return }
        loop = Task { await self.run() }
    }

    /// Stops polling, cancels the alarm and finishes the event stream. Safe to call more than once.
    /// A stopped tracker is single-use: `start()` does nothing afterwards.
    func stop() async {
        stopped = true
        loop?.cancel()
        await loop?.value
        loop = nil
        await scheduler.cancel()
        continuation.finish()
    }

    private func run() async {
        await apply(monitor.start(snapshot: snapshot, now: clock.now(), resumedFire: resumedFire))
        while !state.finished && !Task.isCancelled {
            do {
                try await clock.sleep(for: nextWait())
            } catch {
                break  // cancelled while sleeping: not an outage
            }
            await tick()
        }
        continuation.finish()
    }

    /// The cadence for this tick, or the rate-limit backoff after a 429. Never earlier than either.
    private func nextWait() -> TimeInterval {
        let cadence = PollCadence.interval(
            base: monitor.plan.config.pollInterval, fireAt: state.scheduledFire, now: clock.now())
        guard consecutiveRateLimits > 0 else { return cadence }
        return PollCadence.rateLimitedWait(
            interval: cadence, consecutive: consecutiveRateLimits, retryAfter: retryAfter)
    }

    private func tick() async {
        let fix = locationSource.latestFix()
        let result: PollResult
        do {
            result = .service(try await provider.serviceDetails(serviceId: snapshot.id, date: clock.now()))
            consecutiveRateLimits = 0
            retryAfter = nil
        } catch is CancellationError {
            return  // stop() was called, or the request was cancelled: not an outage
        } catch let error as ProviderError {
            noteRateLimit(error)
            result = .failure(Self.failureKind(of: error))
        } catch {
            consecutiveRateLimits = 0
            retryAfter = nil
            result = .failure(.other)
        }
        guard !Task.isCancelled else { return }
        await apply(monitor.step(state, TickObservation(result: result, now: clock.now(), fix: fix)))
    }

    private func noteRateLimit(_ error: ProviderError) {
        switch error {
        case .rateLimited(let after):
            consecutiveRateLimits += 1
            retryAfter = after
        case .http(429):
            consecutiveRateLimits += 1
            retryAfter = nil
        default:
            consecutiveRateLimits = 0
            retryAfter = nil
        }
    }

    private static func failureKind(of error: ProviderError) -> FailureKind {
        switch error {
        case .network: return .network
        case .http(let code): return .http(code)
        case .rateLimited: return .http(429)
        case .malformed: return .malformed
        case .notImplemented: return .other
        }
    }

    private func apply(_ step: MonitorStep) async {
        state = step.state
        var pending = step.events
        switch step.action {
        case .none:
            break
        case .schedule(let fireAt):
            do {
                try await scheduler.schedule(fireAt: fireAt)
                state = monitor.confirmScheduled(state, fireAt: fireAt)
            } catch {
                // A real cancellation (stop()) ends the step. A spurious CancellationError is a
                // refusal like any other, so the next tick asks again instead of losing the alarm.
                if error is CancellationError, Task.isCancelled { return }
                state = monitor.schedulingFailed(state)
                pending.append(.alarmSchedulingFailed(fireAt: fireAt, message: String(describing: error)))
            }
        case .cancel:
            await scheduler.cancel()
        }
        for event in pending { continuation.yield(event) }
    }
}
