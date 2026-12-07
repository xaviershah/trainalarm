Stage 1: TrainDataProvider protocol + the RTT (Realtime Trains) implementation. See docs/spec.md §2-3.
`StationDirectory.swift`: loads the bundled `stations.json` (NaPTAN, see `data/STATIONS-SOURCE.md`); looks up a station by CRS and searches by name. Not yet wired into `RttProvider.searchStations`.

The bearer token comes from an `AccessTokenSource` (`AccessTokenSource.swift`): the configured value is a refresh token, exchanged at `/api/get_access_token` for a short-lived access token, and a 401 invalidates it and retries once. Two live gotchas: a board's `uniqueIdentity` is `gb-nr:<identity>:<date>` but `/gb-nr/service` takes `<identity>:<date>`, and live times carry no offset, so they are read as Europe/London local time.
