import Foundation

// MARK: envelope and coding

/// One JSON value `{"v":1,"items":[...]}` per store. Anything unreadable or of another version reads as empty.
enum VersionedBlob {
    static let version = 1

    static func read(_ defaults: UserDefaults, key: String) -> [[String: Any]] {
        guard let data = defaults.data(forKey: key),
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              object["v"] as? Int == version,
              let items = object["items"] as? [[String: Any]] else { return [] }
        return items
    }

    static func write(_ defaults: UserDefaults, key: String, items: [[String: Any]]) {
        let object: [String: Any] = ["v": version, "items": items]
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        defaults.set(data, forKey: key)
    }
}

/// Journeys as JSON: CRS codes and epoch seconds only (no names, no tokens).
enum PlanCoding {
    static func json(_ journey: PlannedJourney) -> [String: Any] { ["legs": journey.legs.map(json)] }

    static func json(_ leg: PlannedLeg) -> [String: Any] {
        switch leg {
        case .train(let t):
            return ["t": "train", "f": t.from, "to": t.to, "d": Int(t.departure.timeIntervalSince1970), "a": Int(t.arrival.timeIntervalSince1970),
                    "op": t.operatorName, "h": t.headsign, "id": t.tripId]
        case .change(let c):
            return ["t": "change", "f": c.from, "to": c.to, "m": c.minutes, "k": c.kind.rawValue]
        }
    }

    static func journey(_ object: [String: Any]) -> PlannedJourney? {
        guard let raw = object["legs"] as? [[String: Any]] else { return nil }
        var legs: [PlannedLeg] = []
        for item in raw {
            guard let leg = leg(item) else { return nil }
            legs.append(leg)
        }
        return PlannedJourney(legs: legs)
    }

    static func leg(_ o: [String: Any]) -> PlannedLeg? {
        guard let kind = o["t"] as? String, let from = o["f"] as? String, let to = o["to"] as? String else { return nil }
        switch kind {
        case "train":
            guard let d = o["d"] as? Int, let a = o["a"] as? Int, let id = o["id"] as? String else { return nil }
            return .train(TrainLeg(from: from, to: to, departure: Date(timeIntervalSince1970: Double(d)), arrival: Date(timeIntervalSince1970: Double(a)),
                                   operatorName: o["op"] as? String ?? "", headsign: o["h"] as? String ?? "", tripId: id))
        case "change":
            guard let m = o["m"] as? Int, let k = (o["k"] as? String).flatMap(ChangeKind.init(rawValue:)) else { return nil }
            return .change(ChangeLeg(from: from, to: to, minutes: m, kind: k))
        default: return nil
        }
    }
}

/// A small generic list in one `UserDefaults` value.
struct DefaultsList<Item> {
    let defaults: UserDefaults
    let key: String
    let encode: (Item) -> [String: Any]
    let decode: ([String: Any]) -> Item?
    func read() -> [Item] { VersionedBlob.read(defaults, key: key).compactMap(decode) }
    func write(_ items: [Item]) { VersionedBlob.write(defaults, key: key, items: items.map(encode)) }
}

// MARK: Saved journeys (Upcoming)

enum SavedJourneyList {
    static let cap = 20
    static let graceAfterDeparture: TimeInterval = 15 * 60

    /// Soonest first, without journeys whose first departure was 15 minutes ago or more.
    static func live(_ list: [PlannedJourney], now: Date) -> [PlannedJourney] {
        list.filter { now < $0.departure.addingTimeInterval(graceAfterDeparture) }.sorted { $0.departure < $1.departure }
    }

    /// Dedupe on `id`; when over the cap the latest-departing is dropped (which can be the new one).
    static func adding(_ journey: PlannedJourney, to list: [PlannedJourney], now: Date) -> [PlannedJourney] {
        var items = live(list, now: now)
        guard !items.contains(where: { $0.id == journey.id }) else { return items }
        items.append(journey)
        items.sort { $0.departure < $1.departure }
        if items.count > cap { items.removeLast(items.count - cap) }
        return items
    }
}

protocol SavedJourneyStoring {
    func load() -> [PlannedJourney]
    func add(_ journey: PlannedJourney)
    func remove(id: String)
}

struct UserDefaultsSavedJourneyStore: SavedJourneyStoring {
    static let key = "savedJourneys"
    private let list: DefaultsList<PlannedJourney>
    private let now: () -> Date

    init(defaults: UserDefaults = .standard, now: @escaping () -> Date = Date.init) {
        list = DefaultsList(defaults: defaults, key: Self.key, encode: PlanCoding.json(_:) as (PlannedJourney) -> [String: Any], decode: PlanCoding.journey)
        self.now = now
    }
    func load() -> [PlannedJourney] { SavedJourneyList.live(list.read(), now: now()) }
    func add(_ journey: PlannedJourney) { list.write(SavedJourneyList.adding(journey, to: list.read(), now: now())) }
    func remove(id: String) { list.write(list.read().filter { $0.id != id }) }
}

final class InMemorySavedJourneyStore: SavedJourneyStoring {
    private var items: [PlannedJourney]
    private let now: () -> Date
    init(_ items: [PlannedJourney] = [], now: @escaping () -> Date = Date.init) { self.items = items; self.now = now }
    func load() -> [PlannedJourney] { SavedJourneyList.live(items, now: now()) }
    func add(_ journey: PlannedJourney) { items = SavedJourneyList.adding(journey, to: items, now: now()) }
    func remove(id: String) { items.removeAll { $0.id == id } }
}

// MARK: Recent searches

struct StationPair: Equatable {
    let from: String
    let to: String
}

enum RecentSearchList {
    static let cap = 8
    static func adding(_ pair: StationPair, to list: [StationPair]) -> [StationPair] {
        Array(([pair] + list.filter { $0 != pair }).prefix(cap))
    }
}

protocol RecentSearchStoring {
    func load() -> [StationPair]
    func record(_ pair: StationPair)
}

struct UserDefaultsRecentSearchStore: RecentSearchStoring {
    static let key = "recentSearches"
    private let list: DefaultsList<StationPair>
    init(defaults: UserDefaults = .standard) {
        list = DefaultsList(defaults: defaults, key: Self.key,
                            encode: { ["f": $0.from, "to": $0.to] },
                            decode: { o in (o["f"] as? String).flatMap { f in (o["to"] as? String).map { StationPair(from: f, to: $0) } } })
    }
    func load() -> [StationPair] { list.read() }
    func record(_ pair: StationPair) { list.write(RecentSearchList.adding(pair, to: list.read())) }
}

final class InMemoryRecentSearchStore: RecentSearchStoring {
    private var items: [StationPair]
    init(_ items: [StationPair] = []) { self.items = items }
    func load() -> [StationPair] { items }
    func record(_ pair: StationPair) { items = RecentSearchList.adding(pair, to: items) }
}

// MARK: History (Past journeys)

struct HistoryEntry: Equatable {
    let from: String
    let to: String
    let departure: Date
    let arrival: Date
    let changes: Int
    let completedAt: Date
}

enum HistoryList {
    static let cap = 50
    static func adding(_ entry: HistoryEntry, to list: [HistoryEntry]) -> [HistoryEntry] { Array(([entry] + list).prefix(cap)) }
}

protocol JourneyHistoryStoring {
    func load() -> [HistoryEntry]
    func add(_ entry: HistoryEntry)
}

struct UserDefaultsJourneyHistoryStore: JourneyHistoryStoring {
    static let key = "journeyHistory"
    private let list: DefaultsList<HistoryEntry>
    init(defaults: UserDefaults = .standard) {
        list = DefaultsList(defaults: defaults, key: Self.key, encode: { e in
            ["f": e.from, "to": e.to, "d": Int(e.departure.timeIntervalSince1970), "a": Int(e.arrival.timeIntervalSince1970),
             "c": e.changes, "at": Int(e.completedAt.timeIntervalSince1970)]
        }, decode: { o in
            guard let f = o["f"] as? String, let t = o["to"] as? String, let d = o["d"] as? Int, let a = o["a"] as? Int,
                  let c = o["c"] as? Int, let at = o["at"] as? Int else { return nil }
            return HistoryEntry(from: f, to: t, departure: Date(timeIntervalSince1970: Double(d)), arrival: Date(timeIntervalSince1970: Double(a)),
                                changes: c, completedAt: Date(timeIntervalSince1970: Double(at)))
        })
    }
    func load() -> [HistoryEntry] { list.read() }
    func add(_ entry: HistoryEntry) { list.write(HistoryList.adding(entry, to: list.read())) }
}

final class InMemoryJourneyHistoryStore: JourneyHistoryStoring {
    private var items: [HistoryEntry]
    init(_ items: [HistoryEntry] = []) { self.items = items }
    func load() -> [HistoryEntry] { items }
    func add(_ entry: HistoryEntry) { items = HistoryList.adding(entry, to: items) }
}

// MARK: Plan progress

/// The plan being followed. `nextLegIndex` is the index (into `journey.legs`) of the train after the one now tracked;
/// nil when the tracked train is the last.
struct PlanProgress: Equatable {
    let journey: PlannedJourney
    let nextLegIndex: Int?
    static let keepAfter: TimeInterval = 3600

    /// An hour after the next leg's departure; an hour after arrival when no train follows.
    var expiresAt: Date {
        if let i = nextLegIndex, case .train(let leg) = journey.legs[i] { return leg.departure.addingTimeInterval(Self.keepAfter) }
        return journey.arrival.addingTimeInterval(Self.keepAfter)
    }
    /// True when `nextLegIndex` is nil or points at a train leg.
    var isConsistent: Bool {
        guard let i = nextLegIndex else { return true }
        return journey.legs.indices.contains(i) && journey.legs[i].isTrain
    }
}

protocol PlanProgressStoring {
    /// nil when nothing is stored, the data is unreadable, or the progress has expired.
    func load() -> PlanProgress?
    func save(_ progress: PlanProgress)
    func clear()
}

struct UserDefaultsPlanProgressStore: PlanProgressStoring {
    static let key = "planProgress"
    private let defaults: UserDefaults
    private let now: () -> Date
    init(defaults: UserDefaults = .standard, now: @escaping () -> Date = Date.init) { self.defaults = defaults; self.now = now }

    func load() -> PlanProgress? {
        guard let object = VersionedBlob.read(defaults, key: Self.key).first, let journey = (object["journey"] as? [String: Any]).flatMap(PlanCoding.journey) else { return nil }
        let progress = PlanProgress(journey: journey, nextLegIndex: object["next"] as? Int)
        return progress.isConsistent && now() <= progress.expiresAt ? progress : nil
    }
    func save(_ progress: PlanProgress) {
        var item: [String: Any] = ["journey": PlanCoding.json(progress.journey)]
        if let next = progress.nextLegIndex { item["next"] = next }
        VersionedBlob.write(defaults, key: Self.key, items: [item])
    }
    func clear() { defaults.removeObject(forKey: Self.key) }
}

final class InMemoryPlanProgressStore: PlanProgressStoring {
    private var progress: PlanProgress?
    private let now: () -> Date
    init(_ progress: PlanProgress? = nil, now: @escaping () -> Date = Date.init) { self.progress = progress; self.now = now }
    func load() -> PlanProgress? { progress.flatMap { $0.isConsistent && now() <= $0.expiresAt ? $0 : nil } }
    func save(_ progress: PlanProgress) { self.progress = progress }
    func clear() { progress = nil }
}
