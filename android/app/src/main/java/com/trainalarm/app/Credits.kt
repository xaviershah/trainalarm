package com.trainalarm.app

/**
 * The credit to Realtime Trains shown in Settings > About. Plain text and two links only: no logo, no claim of partnership.
 * The terms URL is the API spec's `termsOfService` (downloads/RTT.GH.API-spec).
 */
object Credits {
    const val SITE_TEXT = "Train times: Realtime Trains"
    const val SITE_URL = "https://www.realtimetrains.co.uk"
    const val SITE_LABEL = "$SITE_TEXT. Opens the website."

    const val TERMS_TEXT = "Realtime Trains terms"
    const val TERMS_URL = "https://www.realtimetrains.co.uk/legal/"
    const val TERMS_LABEL = "$TERMS_TEXT. Opens the website."

    /** The map credit, shown in Settings > About. The map also shows MapLibre's own attribution button. */
    const val MAP_TEXT = "Map data © OpenStreetMap contributors, © OpenMapTiles, tiles by OpenFreeMap"
    const val MAP_LABEL = "Map data from OpenStreetMap contributors, OpenMapTiles, tiles by OpenFreeMap."
}
