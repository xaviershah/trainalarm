import Foundation

/// What is kept so a killed app can pick a journey up again. Epoch instants only; no token or location.
struct ActiveJourneyRecord: Codable, Equatable {
    var serviceId: String
    var boardingId: String
    var destinationId: String
    var leadMinutes: Int
    /// The accepted alarm fire time.
    var alarmAt: Date
    var eta: Date?
}

protocol ActiveJourneyStoring {
    /// nil when nothing is stored or the stored data is unreadable.
    func load() -> ActiveJourneyRecord?
    func save(_ record: ActiveJourneyRecord)
    func clear()
}

/// Keeps the record as one JSON value in `UserDefaults`.
struct UserDefaultsActiveJourneyStore: ActiveJourneyStoring {
    static let key = "activeJourney"
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func load() -> ActiveJourneyRecord? {
        guard let data = defaults.data(forKey: Self.key) else { return nil }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try? decoder.decode(ActiveJourneyRecord.self, from: data)
    }

    func save(_ record: ActiveJourneyRecord) {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        guard let data = try? encoder.encode(record) else { return }
        defaults.set(data, forKey: Self.key)
    }

    func clear() { defaults.removeObject(forKey: Self.key) }
}

/// The default for a model that is not given a real store (tests, demo): nothing outlives the process.
final class InMemoryActiveJourneyStore: ActiveJourneyStoring {
    private(set) var record: ActiveJourneyRecord?
    init(_ record: ActiveJourneyRecord? = nil) { self.record = record }
    func load() -> ActiveJourneyRecord? { record }
    func save(_ record: ActiveJourneyRecord) { self.record = record }
    func clear() { record = nil }
}
