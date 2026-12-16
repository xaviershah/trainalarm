package com.trainalarm.app

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleLoaderTest {
    // Resolves from the Gradle module directory (android/app); reads the bundled asset files without any SDK.
    private val reader: (String) -> String = { File("src/main/assets/$it").readText() }

    @Test fun assetNameFollowsTheTheme() {
        assertEquals("map/trainalarm-dark.json", MapStyleLoader.assetName(dark = true))
        assertEquals("map/trainalarm-light.json", MapStyleLoader.assetName(dark = false))
    }

    @Test fun styleJsonReadsTheBundledStyleForTheTheme() {
        val dark = JSONObject(MapStyleLoader.styleJson(reader, dark = true))
        val light = JSONObject(MapStyleLoader.styleJson(reader, dark = false))
        assertEquals(8, dark.getInt("version"))
        assertEquals(8, light.getInt("version"))
        assertNotEquals(dark.toString(), light.toString())
        assertTrue(dark.getJSONObject("sources").has("openmaptiles"))
    }

    @Test fun styleJsonAsksTheReaderForTheRightAsset() {
        val asked = mutableListOf<String>()
        MapStyleLoader.styleJson({ asked += it; "{}" }, dark = false)
        assertEquals(listOf("map/trainalarm-light.json"), asked)
    }
}
