package com.trainalarm.app.provider

import com.trainalarm.app.model.Station

/**
 * Pure ranking for predictive station search (spec section 5.1). Same rules and same results as iOS
 * (`StationRanker.swift`); both suites carry the same expectation table.
 */
object StationRanker {
    const val MAX_RESULTS = 12

    /** Lowercase, every non letter or digit becomes a space, runs of spaces collapse, trim. */
    fun normalise(text: String): String =
        buildString { for (c in text.lowercase()) append(if (c.isLetterOrDigit()) c else ' ') }
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    private class Scored(val tier: Int, val length: Int, val station: Station)

    fun rank(query: String, stations: List<Station>): List<Station> {
        val q = normalise(query)
        if (q.isEmpty()) return emptyList()
        val words = q.split(' ')
        val letters = q.count { it != ' ' }
        return stations
            .mapNotNull { s -> tierOf(q, words, letters, s)?.let { Scored(it, s.name.length, s) } }
            .sortedWith(compareBy<Scored>({ it.tier }, { it.length }, { it.station.id }))
            .take(MAX_RESULTS)
            .map { it.station }
    }

    private fun tierOf(q: String, words: List<String>, letters: Int, station: Station): Int? {
        if (words.size == 1 && q.length == 3 && station.id.lowercase() == q) return 0
        val name = normalise(station.name)
        if (name.startsWith(q)) return 1
        val nameWords = name.split(' ')
        if (words.all { w -> nameWords.any { it.startsWith(w) } }) return 2
        if (name.contains(q)) return 3
        if (letters >= 4 && words.all { w -> nameWords.any { it.startsWith(w) || (w.length >= 3 && withinOneEdit(w, it)) } }) return 4
        return null
    }

    /** Levenshtein distance <= 1 (one insertion, deletion or substitution). */
    fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        while (i < minOf(a.length, b.length) && a[i] == b[i]) i += 1
        return when {
            a.length == b.length -> a.substring(i + 1) == b.substring(i + 1)
            a.length < b.length -> a.substring(i) == b.substring(i + 1)
            else -> a.substring(i + 1) == b.substring(i)
        }
    }
}
