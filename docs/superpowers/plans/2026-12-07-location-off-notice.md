# Location-off notice on the tracking screen: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan. Steps use checkbox (`- [ ]`) syntax.

**Goal:** When location is off, the tracking screen says so, and the "No live data" card stops promising GPS that is not there.

**Architecture:** `TrackingDisplay` gets a `locationOff` flag, set once in `SessionModel.start()` from the permission warnings it already computes. `TrackingCards.make` (the pure card builder both tracking screens already render in full) emits one new card and adjusts one sentence. No view changes.

**Tech Stack:** Swift/XCTest (iOS), Kotlin/JUnit4 (Android).

**Spec:** none (lightweight path). Source: field test 2026-12-07, Run D. With Location set to Never, tracking ran fine (`fix none` on every poll) but the user saw nothing: `permissionWarnings` is set in `SessionModel.start()` (iOS line ~177, Android ~218) immediately before `phase = .tracking`, and its only reader is `ConfirmSheet`, which is dismissed at that moment. A user with location off therefore has no GPS fallback and is never told.

## Global Constraints

- Build on both platforms in the matching place: iOS `App/` (`SessionTypes.swift`, `SessionModel.swift`, `TrackingCards.swift`); Android package root (`SessionTypes.kt`, `SessionModel.kt`, `TrackingCards.kt`). Android is compiled and unit-tested only; say it is unseen.
- Never read `Secrets.xcconfig` or `local.properties`, never call the network, never write a token.
- One platform build at a time: iOS then Android. Pick a simulator with `xcrun simctl list devices available iPhone`. Android: `ANDROID_HOME=$HOME/Library/Android/sdk`, `--offline`, `:app:testDebugUnitTest`. Stop the simulator (`xcrun simctl shutdown all`) and Gradle (`./gradlew --stop`) when finished. Delete stray iCloud duplicates (`... 2.*`, `... 3.*`) under `ios/` and `android/` before building.
- Commit locally only, no push: `<Type>: <Short description>` with the trailer `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Run `git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"` before committing: must print 0.
- Card wording is fixed: title `Location is off`, detail `There is no GPS backup if live data drops. Turn it on in Settings.`, tone warn. The `No live data` detail becomes `Using the timetable only.` plus the existing ` Last good update HH:MM.` suffix when location is off, and is unchanged otherwise.
- The new card's appearance is not viewed (it reuses the existing `StateCardView`); say so in the report.
- Use Sonnet for implementers and reviewers. Never Opus.

## Review Focus

1. Location off AND feed lost: the data card must not say "your GPS" (Task 1 test).
2. Location granted: no new card and no other change (the existing card tests stay green untouched).
3. The flag survives tracker events (the model edits `display` in place; an event must not reset it) (Task 1 test).

---

### Task 1: Show a "Location is off" card while tracking (both platforms)

**Files:**
- iOS modify: `ios/Sources/TrainAlarm/App/SessionTypes.swift`, `ios/Sources/TrainAlarm/App/SessionModel.swift`, `ios/Sources/TrainAlarm/App/TrackingCards.swift`; tests `ios/Tests/TrainAlarmTests/App/TrackingCardsTests.swift`, `ios/Tests/TrainAlarmTests/App/SessionModelTests.swift`
- Android modify: `android/app/src/main/java/com/trainalarm/app/SessionTypes.kt`, `.../SessionModel.kt`, `.../TrackingCards.kt`; tests `android/app/src/test/java/com/trainalarm/app/TrackingCardsTest.kt`, `.../SessionModelTest.kt`

**Interfaces:**
- Produces: `TrackingDisplay.locationOff: Bool` (default false), set in `start()` from the warnings; `TrackingCards.make` emits `Location is off` after the destination-dropped card and before the data cards.

- [ ] **Step 1: Write the failing iOS tests.** Append to `TrackingCardsTests` (before the final `}`):

```swift
    func testLocationOffShowsAWarningThatThereIsNoGpsBackup() {
        var d = TrackingDisplay()
        d.locationOff = true
        let cards = TrackingCards.make(display: d, destination: "Edinburgh")
        XCTAssertEqual(cards.map(\.title), ["Location is off"])
        XCTAssertEqual(cards[0].detail, "There is no GPS backup if live data drops. Turn it on in Settings.")
        XCTAssertEqual(cards[0].tone, .warn)
    }

    func testLocationOffCardSitsBetweenTheRouteCardsAndTheLiveDataCards() {
        var d = TrackingDisplay()
        d.isEstimated = true
        d.feedLost = true
        d.locationOff = true
        d.destinationDropped = true
        d.cancelled = true
        d.alarmNotSet = true
        XCTAssertEqual(titles(d), ["Your alarm is NOT set", "Train cancelled", "Edinburgh is no longer on this route",
                                   "Location is off", "No live data", "Estimated arrival"])
    }

    func testNoLiveDataDoesNotPromiseGpsWhenLocationIsOff() {
        var d = TrackingDisplay()
        d.feedLost = true
        d.locationOff = true
        d.lastGoodAt = ISO8601DateFormatter().date(from: "2026-09-13T08:00:00Z")
        let card = TrackingCards.make(display: d, destination: "Edinburgh")[1]   // [0] is the Location is off card
        XCTAssertEqual(card.detail, "Using the timetable only. Last good update 09:00.")
    }
```

In `SessionModelTests.swift`, in `testARefusedLocationPermissionIsAWarningNotABlock` add after the `permissionWarnings` assertion: `XCTAssertTrue(h.model.display.locationOff, "the tracking screen must be able to say location is off")`. Then add (next to it):

```swift
    func testAGrantedLocationPermissionLeavesTheNoticeOff() async throws {
        let h = try makeHarness()            // location is granted by default
        await confirmed(h)
        await h.model.start()
        XCTAssertFalse(h.model.display.locationOff)
        await h.model.imOff()
    }

    func testTheLocationNoticeSurvivesTrackerEvents() async throws {
        let h = try makeHarness()
        h.permissions.statuses[.location] = .denied
        await confirmed(h)
        await h.model.start()
        await h.model.handle(.feedLost(lastGoodAt: nil, kind: .network))
        XCTAssertTrue(h.model.display.locationOff)
        XCTAssertTrue(h.model.display.feedLost)
        await h.model.imOff()
    }
```

- [ ] **Step 2: Run to verify failure.** `cd ios && xcodegen generate && xcodebuild test -scheme TrainAlarm -destination "platform=iOS Simulator,name=<iPhone>" -only-testing:TrainAlarmTests/TrackingCardsTests -only-testing:TrainAlarmTests/SessionModelTests`. Expected: compile FAILS on `locationOff`.

- [ ] **Step 3: Implement iOS.**
  - `SessionTypes.swift`, in `TrackingDisplay`, after `alarmNotSet`:
    ```swift
        /// True when location was off at start: there is no GPS backup if live data drops, and the screen says so.
        var locationOff = false
    ```
  - `SessionModel.swift`, in `start()`, change the display line to:
    ```swift
        display = TrackingDisplay(eta: destination?.bestArrival, scheduledArrival: destination?.scheduledArrival, alarmAt: alarmAt,
                                  locationOff: warnings.contains(.location))
    ```
  - `TrackingCards.swift`: insert after the `destinationDropped` block
    ```swift
        if d.locationOff {
            cards.append(StateCard(tone: .warn, title: "Location is off",
                                   detail: "There is no GPS backup if live data drops. Turn it on in Settings."))
        }
    ```
    and replace the `feedLost` card line with
    ```swift
            let how = d.locationOff ? "Using the timetable only." : "Using the timetable and your GPS."
            cards.append(StateCard(tone: .plain, title: "No live data", detail: "\(how)\(last)"))
    ```

- [ ] **Step 4: Run the Step 2 command again, then the full iOS suite** (same command without `-only-testing`). Expected: PASS, no failures; the count must be the current baseline of 358 plus 5 new test functions (3 in `TrackingCardsTests`, 2 new in `SessionModelTests`; the edit to the existing refused-location test adds none) = 363. Check with `git diff main... -- ios/Tests | grep -c '^+ *func test'`, which must print 5.

- [ ] **Step 5: Write the failing Android tests.** Append to `TrackingCardsTest` (before the final `}`):

```kotlin
    @Test fun locationOff_showsAWarningThatThereIsNoGpsBackup() {
        val cards = TrackingCards.make(TrackingDisplay(locationOff = true), "Edinburgh")
        assertEquals(listOf("Location is off"), cards.map { it.title })
        assertEquals("There is no GPS backup if live data drops. Turn it on in Settings.", cards[0].detail)
        assertEquals(StateCard.Tone.WARN, cards[0].tone)
    }

    @Test fun locationOffCard_sitsBetweenTheRouteCardsAndTheLiveDataCards() {
        val d = TrackingDisplay(isEstimated = true, feedLost = true, locationOff = true, destinationDropped = true, cancelled = true, alarmNotSet = true)
        assertEquals(
            listOf("Your alarm is NOT set", "Train cancelled", "Edinburgh is no longer on this route", "Location is off", "No live data", "Estimated arrival"),
            titles(d)
        )
    }

    @Test fun noLiveData_doesNotPromiseGpsWhenLocationIsOff() {
        val card = TrackingCards.make(
            TrackingDisplay(feedLost = true, locationOff = true, lastGoodAt = Instant.parse("2026-09-13T08:00:00Z")), "Edinburgh"
        )[1]   // [0] is the Location is off card
        assertEquals("Using the timetable only. Last good update 09:00.", card.detail)
    }
```

In `SessionModelTest.kt`, in `aRefusedLocationPermissionIsAWarningNotABlock` add after the `permissionWarnings` assertion `assertTrue(model.display.locationOff)`, and add (add the `assertTrue`, `assertFalse` and `FailureKind`/`TrackerEvent` imports if missing):

```kotlin
    @Test fun aGrantedLocationPermission_leavesTheNoticeOff() = run {
        confirmed()
        model.start()
        assertFalse(model.display.locationOff)
        model.imOff()
    }

    @Test fun theLocationNotice_survivesTrackerEvents() = run {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.DENIED
        confirmed()
        model.start()
        model.handle(TrackerEvent.FeedLost(null, FailureKind.Network))
        assertTrue(model.display.locationOff)
        assertTrue(model.display.feedLost)
        model.imOff()
    }
```

- [ ] **Step 6: Run to verify failure.** `cd android && ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:testDebugUnitTest --tests '*TrackingCardsTest' --tests '*SessionModelTest' --offline`. Expected: compile FAILS on `locationOff`.

- [ ] **Step 7: Implement Android.**
  - `SessionTypes.kt`, in `TrackingDisplay`, replace `val alarmNotSet: Boolean = false` with
    ```kotlin
        val alarmNotSet: Boolean = false,
        /** True when location was off at start: there is no GPS backup if live data drops, and the screen says so. */
        val locationOff: Boolean = false
    ```
  - `SessionModel.kt`, in `start()`, change the display construction to add `locationOff = warnings.contains(PermissionKind.LOCATION)` as the last argument (after `alarmAt = alarmAt`).
  - `TrackingCards.kt`: insert after the `destinationDropped` block
    ```kotlin
        if (d.locationOff) {
            cards += StateCard(StateCard.Tone.WARN, "Location is off", "There is no GPS backup if live data drops. Turn it on in Settings.")
        }
    ```
    and replace the `feedLost` card line with
    ```kotlin
            val how = if (d.locationOff) "Using the timetable only." else "Using the timetable and your GPS."
            cards += StateCard(StateCard.Tone.PLAIN, "No live data", "$how$last")
    ```

- [ ] **Step 8: Run the Step 6 command again, then** `./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug --offline`, then `./gradlew --stop`. Expected: PASS and lint clean. The debug count must be the baseline of 360 plus 5 new `@Test` functions = 365. Check with `git diff main... -- android/app/src/test | grep -c '^+ *@Test'`, which must print 5.

- [ ] **Step 9: Commit.**

```bash
git add ios/Sources ios/Tests android/app/src
git diff --cached | grep -c -E "eyJ[A-Za-z0-9_-]{10,}"   # must print 0
git commit -m "BugFix: Tell the user on the tracking screen when location is off" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```
