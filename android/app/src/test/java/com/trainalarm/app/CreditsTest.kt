package com.trainalarm.app

import java.net.URI
import org.junit.Assert.assertEquals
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
}
