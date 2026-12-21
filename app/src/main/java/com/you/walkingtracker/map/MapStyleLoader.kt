package com.you.walkingtracker.map

import android.content.Context

/** Loads the bundled OpenMapTiles-schema style (Light or Dark) and points it at the local PMTiles archive. */
object MapStyleLoader {
    const val ATTRIBUTION = "© OpenMapTiles © OpenStreetMap contributors"

    enum class Theme(val asset: String) {
        LIGHT("styles/light.json"),
        DARK("styles/dark.json"),
    }

    private val cache = mutableMapOf<Theme, String>()

    fun styleJson(context: Context, pmtilesUrl: String, theme: Theme = Theme.LIGHT): String {
        val raw = synchronized(cache) {
            cache.getOrPut(theme) {
                context.assets.open(theme.asset).bufferedReader().use { it.readText() }
            }
        }
        return raw.replace("{{PMTILES_URL}}", pmtilesUrl)
    }

    fun styleJson(context: Context, pmtilesUrl: String, dark: Boolean): String =
        styleJson(context, pmtilesUrl, if (dark) Theme.DARK else Theme.LIGHT)
}
