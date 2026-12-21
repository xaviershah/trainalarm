package com.trainalarm.app

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditsTest {
    @Test fun siteLink() {
        assertEquals("Train times: Realtime Trains", Credits.SITE_TEXT)
        assertEquals("https://www.realtimetrains.co.uk", Credits.SITE_URL)
        assertEquals("https", URI(Credits.SITE_URL).scheme)
        assertEquals("www.realtimetrains.co.uk", URI(Credits.SITE_URL).host)
    }

    @Test fun termsLink() {
        assertEquals("Realtime Trains terms", Credits.TERMS_TEXT)
        assertEquals("https://www.realtimetrains.co.uk/legal/", Credits.TERMS_URL)
        assertEquals("https", URI(Credits.TERMS_URL).scheme)
        assertEquals("www.realtimetrains.co.uk", URI(Credits.TERMS_URL).host)
    }

    @Test fun accessibilityLabelsSayTheyOpenTheWebsite() {
        assertEquals("Train times: Realtime Trains. Opens the website.", Credits.SITE_LABEL)
        assertEquals("Realtime Trains terms. Opens the website.", Credits.TERMS_LABEL)
    }

    @Test fun mapCreditIsTheExactString() {
        assertEquals("Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap", Credits.MAP_TEXT)
        assertEquals("Map data from OpenStreetMap contributors, OpenMapTiles, tiles by OpenFreeMap.", Credits.MAP_LABEL)
    }

    @Test fun journeyPlanCredits() {
        assertEquals("Journey plans: Transitous (MOTIS)", Credits.PLANNER_TEXT)
        assertEquals("https://transitous.org/sources", Credits.PLANNER_URL)
        assertEquals("Powered by National Rail Enquiries", Credits.NRE_TEXT)
        assertEquals("Journey searches send the coordinates of the two stations, the date and the time to the journey planner. Your own location is never sent.", Credits.PLANNER_PRIVACY_TEXT)
        assertTrue(Credits.PLANNER_LABEL.endsWith("Opens the website."))
    }
}
