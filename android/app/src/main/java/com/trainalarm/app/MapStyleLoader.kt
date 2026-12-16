package com.trainalarm.app

/**
 * Picks the bundled map style for the theme. Pure: the caller supplies how to read an asset, so this is tested on
 * the JVM. (There is no Android equivalent of the iOS `-map-tiles` launch flag; the spec asks for it on iOS only.)
 */
object MapStyleLoader {
    fun assetName(dark: Boolean): String = if (dark) "map/trainalarm-dark.json" else "map/trainalarm-light.json"

    fun styleJson(readAsset: (String) -> String, dark: Boolean): String = readAsset(assetName(dark))
}
