package com.trainalarm.app.provider

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared expectations: the iOS suite (StationRankerTests.swift) carries the same table. */
class StationRankerTest {
    private val bundled = File("src/main/assets/stations.json")
    private val directory by lazy { StationDirectory.parse(bundled.readText(Charsets.UTF_8)) }
    private fun ids(query: String) = directory.search(query).map { it.id }

    private fun small(vararg names: String) = StationDirectory.parse(
        names.mapIndexed { i, n -> """{"crs":"A${('A' + i)}${('A' + i)}","name":"$n","lat":51.5,"lon":-0.1}""" }
            .joinToString(",", "[", "]")
    )

    private val table = listOf(
        "rdg" to listOf("RDG", "ARD"),
        "kings cr" to listOf("KGX"),
        "st pancras" to listOf("STP", "SPL"),
        "highbury & islington" to listOf("HHY", "HII"),
        "birm new" to listOf("BHM"),
        "readng" to listOf("RDG", "RDW", "RGP"),
        "edinb" to listOf("EDB", "EDP", "EGY"),
        "pad" to listOf("PAD", "PDG", "PDW"),
        "wat" to listOf("WAT", "WBC", "WTG", "WTO", "WTR", "WFN", "WAS", "WFJ", "WFH", "WLO", "ZCW", "MRW"),
        "kings x" to emptyList(),
        "cross" to listOf("CKY", "COI", "CFL", "CMY", "CRG", "NWX", "HNX", "KBX", "BMC", "WLC", "GER", "NXG"),
        "man" to listOf("MAN", "MNE", "MAS", "MFT", "MRB", "MNP", "MNR", "MNG", "MIA", "MCV", "MSW", "MUF"),
        "KGX" to listOf("KGX")
    )

    @Test fun theSharedCaseTable() {
        for ((query, expected) in table) assertEquals("query \"$query\"", expected, ids(query))
    }

    @Test fun namedCasesFromTheSpec() {
        assertEquals("RDG", ids("rdg").first())
        assertEquals("KGX", ids("kings cr").first())
        assertEquals("BHM", ids("birm new").first())
        assertTrue(ids("readng").contains("RDG"))
        assertTrue(ids("edinb").indexOf("EDB") < ids("edinb").indexOf("EDP"))
        assertEquals("PAD", ids("pad").first())
        assertTrue(ids("wat").take(3).contains("WAT"))
        val pancras = ids("st pancras")
        assertTrue(pancras.indexOf("STP") in 0 until pancras.indexOf("SPL"))
    }

    @Test fun twoStationsWithTheSameNameComeOutInCrsOrder() = assertEquals(listOf("HHY", "HII"), ids("highbury"))

    @Test fun blankAndPunctuationOnlyQueriesGiveNothing() {
        for (q in listOf("", "   ", "(", "[-", " & ")) assertTrue("query \"$q\"", directory.search(q).isEmpty())
    }

    @Test fun neverMoreThanTwelveResults() {
        assertEquals(12, directory.search("a").size)
        for (q in listOf("a", "e", "st", "north", "london", "wat", "cross", "man")) assertTrue(q, directory.search(q).size <= 12)
    }

    @Test fun fuzzyMatchNeedsFourLettersAndOneEdit() {
        val dir = small("Reading")
        assertEquals(1, dir.search("readng").size)
        assertEquals(1, dir.search("reaxing").size)
        assertEquals(0, dir.search("rxd").size)
        assertEquals(0, dir.search("rexxing").size)
    }

    @Test fun shorterNameBreaksATieThenCrs() {
        val dir = small("Gerrards Cross", "Waltham Cross", "Cross Gates")
        assertEquals(listOf("Cross Gates", "Waltham Cross", "Gerrards Cross"), dir.search("cross").map { it.name })
    }

    @Test fun punctuationInNamesDoesNotBreakMatching() {
        assertTrue(directory.search("harrow & wealdstone").any { it.id == "HRW" })
        assertTrue(directory.search("richmond london").any { it.id == "RMD" })
    }

    @Test fun everyStationNameIsAsciiSoLengthTiesAgreeAcrossPlatforms() =
        assertTrue(directory.stations.all { s -> s.name.all { it.code < 128 } })
}
