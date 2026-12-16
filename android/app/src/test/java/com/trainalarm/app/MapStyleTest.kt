package com.trainalarm.app

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleTest {
    private val names = listOf("trainalarm-dark", "trainalarm-light")
    private val allowedSourceLayers = setOf("landcover", "landuse", "park", "water", "waterway", "building",
        "transportation", "transportation_name", "place", "water_name", "boundary")
    private val allowedFonts = setOf("Noto Sans Regular", "Noto Sans Bold")

    // Resolves from the Gradle module directory (android/app).
    private fun style(name: String) = JSONObject(File("src/main/assets/map/$name.json").readText())

    private fun layers(name: String): List<JSONObject> {
        val arr = style(name).getJSONArray("layers")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    @Test fun bothStylesAreValidAndUseTheRealSourceAndGlyphs() {
        for (name in names) {
            val s = style(name)
            assertEquals(name, 8, s.getInt("version"))
            val vector = s.getJSONObject("sources").getJSONObject("openmaptiles")
            assertEquals(name, "https://tiles.openfreemap.org/planet", vector.getString("url"))
            assertEquals(name, "vector", vector.getString("type"))
            assertEquals(name, "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf", s.getString("glyphs"))
            assertFalse(name, s.has("sprite"))
        }
    }

    @Test fun everyLayerUsesARealSourceLayerAndAllowedFonts() {
        for (name in names) {
            val ls = layers(name)
            assertTrue(ls.isNotEmpty())
            for (layer in ls) {
                val id = layer.optString("id", "?")
                if (layer.has("source-layer")) {
                    val source = layer.getString("source-layer")
                    assertTrue("$name $id: $source", source in allowedSourceLayers)
                } else {
                    assertEquals("$name $id has no source-layer", "background", layer.getString("type"))
                }
                val fonts: JSONArray? = layer.optJSONObject("layout")?.optJSONArray("text-font")
                if (fonts != null) {
                    val set = (0 until fonts.length()).map { fonts.getString(it) }.toSet()
                    assertTrue("$name $id: $set", allowedFonts.containsAll(set))
                }
            }
        }
    }

    @Test fun theStylesUseTheDocumentedGroundAndWaterColours() {
        val expect = mapOf("trainalarm-dark" to ("#1B2626" to "#0F4650"), "trainalarm-light" to ("#AFBDB6" to "#86A5A6"))
        for ((name, colours) in expect) {
            val ls = layers(name)
            val bg = ls.first { it.getString("type") == "background" }
            assertEquals(name, colours.first, bg.getJSONObject("paint").getString("background-color"))
            val water = ls.first { it.getString("id") == "water" }
            assertEquals(name, colours.second, water.getJSONObject("paint").getString("fill-color"))
        }
    }
}
