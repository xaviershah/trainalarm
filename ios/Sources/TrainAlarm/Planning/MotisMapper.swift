import Foundation

/// Pure JSON to model mapping for a MOTIS 2 `/plan` response (spec section 3, "Request and mapping").
/// Built from the recorded fixtures in tools/fixtures/planner/; not from memory.
enum MotisMapper {
    /// Legs that connect trains. A SUBWAY leg has no `stopCode`, so these are classified before the stopCode rule.
    static let connectorModes: Set<String> = ["WALK", "BIKE", "CAR", "SUBWAY", "TRAM", "BUS", "FERRY"]
    /// Modes treated as a train. Seen in the fixtures: LONG_DISTANCE, REGIONAL_RAIL. The others are MOTIS rail modes
    /// that are not in any fixture; any mode in neither set skips the itinerary.
    static let railModes: Set<String> = ["RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL",
                                         "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "SUBURBAN"]

    static func page(_ json: [String: Any], query: PlanQuery, directory: StationDirectory) throws -> PlanPage {
        guard let itineraries = json["itineraries"] as? [[String: Any]] else {
            throw ProviderError.malformed("plan response had no itineraries array")
        }
        var journeys: [PlannedJourney] = []
        var skipped = 0
        for itinerary in itineraries {
            if let journey = journey(itinerary, query: query, directory: directory) { journeys.append(journey) } else { skipped += 1 }
        }
        func token(_ key: String) -> PageToken? {
            guard let cursor = json[key] as? String, !cursor.isEmpty else { return nil }
            return PageToken(cursor: cursor, query: query)
        }
        return PlanPage(journeys: journeys, earlierToken: token("previousPageCursor"), laterToken: token("nextPageCursor"), skipped: skipped)
    }

    /// nil means "skip and count": unknown mode, a train leg without stopCode, CRS, times or trip id, wrong ends, or a
    /// connection that leaves before the previous train arrived.
    static func journey(_ itinerary: [String: Any], query: PlanQuery, directory: StationDirectory) -> PlannedJourney? {
        guard let legs = itinerary["legs"] as? [[String: Any]] else { return nil }
        var trains: [TrainLeg] = []
        var connectors: [[String]] = [[]]          // connectors[i] = connector modes before trains[i]; the last array trails
        for leg in legs {
            guard let mode = leg["mode"] as? String else { return nil }
            if connectorModes.contains(mode) { connectors[connectors.count - 1].append(mode); continue }
            guard railModes.contains(mode),
                  let from = stopCode(leg, "from"), let to = stopCode(leg, "to"),
                  directory.station(crs: from) != nil, directory.station(crs: to) != nil,
                  let start = instant(leg["scheduledStartTime"] ?? leg["startTime"]),
                  let end = instant(leg["scheduledEndTime"] ?? leg["endTime"]),
                  let tripId = leg["tripId"] as? String, !tripId.isEmpty else { return nil }
            trains.append(TrainLeg(from: from, to: to, departure: start, arrival: end,
                                   operatorName: leg["agencyName"] as? String ?? "",
                                   headsign: leg["headsign"] as? String ?? "", tripId: tripId))
            connectors.append([])
        }
        guard let first = trains.first, let last = trains.last, first.from == query.from.id, last.to == query.to.id else { return nil }
        var out: [PlannedLeg] = []
        for (i, train) in trains.enumerated() {
            if i > 0 {
                let previous = trains[i - 1]
                let minutes = Int(train.departure.timeIntervalSince(previous.arrival) / 60)
                guard minutes >= 0 else { return nil }
                let kind: ChangeKind = connectors[i].contains("SUBWAY") ? .tube : (previous.to != train.from ? .walk : .sameStation)
                out.append(.change(ChangeLeg(from: previous.to, to: train.from, minutes: minutes, kind: kind)))
            }
            out.append(.train(train))
        }
        return PlannedJourney(legs: out)
    }

    private static func stopCode(_ leg: [String: Any], _ end: String) -> String? {
        guard let code = (leg[end] as? [String: Any])?["stopCode"] as? String, !code.isEmpty else { return nil }
        return code
    }

    /// MOTIS times are ISO-8601 UTC (`...Z`).
    static func instant(_ value: Any?) -> Date? {
        guard let text = value as? String, !text.isEmpty else { return nil }
        if let date = ISO8601DateFormatter().date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }
}
