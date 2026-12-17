package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Recent misses screen and "Export typing log" (Dec 17, 2026, Wilson:
 * "Build all 3" and "Can number two report back to us and help improve
 * our keyboard?").
 */
class RecentMissesTest {

    private fun dir(): File = Files.createTempDirectory("misses").toFile()

    private val stillSwipe = "1.5,1 4,0.3 6.5,0.4 8,0.6 8.4,1.2"

    @Test
    fun theListKeepsNewestFirstAndResolves() {
        val d = dir()
        RecentMisses.add(d, RecentMisses.Miss('s', "sum", null, listOf("still", "some"), stillSwipe))
        RecentMisses.add(d, RecentMisses.Miss('t', "sucked", null, listOf("docked"), "sucked"))
        val items = RecentMisses.list(d)
        assertEquals(listOf("sucked", "sum"), items.map { it.shown })
        assertNull(items[1].meant)
        RecentMisses.resolve(d, 1, "still")
        assertEquals("still", RecentMisses.list(d)[1].meant)
        // The same swipe again replaces the older entry rather than adding one.
        RecentMisses.add(d, RecentMisses.Miss('s', "sum", null, listOf("still"), stillSwipe))
        assertEquals(2, RecentMisses.list(d).size)
        RecentMisses.clear(d)
        assertTrue(RecentMisses.list(d).isEmpty())
    }

    @Test
    fun theListIsCapped() {
        val d = dir()
        for (i in 0 until RecentMisses.MAX + 10) {
            RecentMisses.add(d, RecentMisses.Miss('t', "word", null, emptyList(), "w${'a' + i % 26}rd$i"))
        }
        assertEquals(RecentMisses.MAX, RecentMisses.list(d).size)
    }

    @Test
    fun teachingASwipeNeedsAPlausibleWord() {
        val swipe = SwipeMemory()
        val tap = TapMemory()
        val m = RecentMisses.Miss('s', "sum", null, listOf("still"), stillSwipe)
        assertTrue(RecentMisses.teach(m, "still", swipe, tap))
        // A word that starts and ends far from the swipe is not learned.
        assertFalse(RecentMisses.teach(m, "quip", swipe, tap))
        assertFalse(RecentMisses.teach(m, "sum", swipe, tap))
        val t = RecentMisses.Miss('t', "sucked", null, emptyList(), "sucked")
        assertTrue(RecentMisses.teach(t, "docked", swipe, tap))
    }

    @Test
    fun theExportKeepsOnlyShareableWords() {
        val ok = setOf("still", "sum", "the", "docked", "sucked")
        val share: (String) -> Boolean = { it.lowercase() in ok }
        val log = listOf(
            "t\tthe\t4.1,0.2 5.6,1.1 2.2,0.1",
            "t\tjosefina\t1,1 2,2 3,3 4,4 5,5 6,6 7,7 8,8",
            "s\tstill\tfull\ten\t$stillSwipe",
            "s\tmanila\tfull\ten\t1,1 2,2",
            "t\tthe\tnot points"
        )
        val fixes = RecentMisses.exportLines(listOf(
            RecentMisses.Miss('s', "sum", "still", emptyList(), stillSwipe),
            RecentMisses.Miss('s', "sum", null, emptyList(), stillSwipe),
            RecentMisses.Miss('t', "sucked", "docked", emptyList(), "sucked"),
            RecentMisses.Miss('t', "sum", "josefina", emptyList(), "josefina")
        ), share)
        assertEquals(2, fixes.size)
        val rows = TypingLog.tuningExport(log, fixes, share, Random(1))
        assertEquals(4, rows.size)
        assertFalse(rows.any { "josefina" in it || "manila" in it || "not points" in it })
        val text = TypingLog.tuningExportText(rows)
        assertTrue(text.startsWith("# SafePop typing log export"))
    }

    @Test
    fun aCloseRunnerUpIsALikelyMiss() {
        fun r(w: String, s: Float) = SwipeDecoder.Result(w, s, 0f)
        assertTrue(RecentMisses.likelyWrong(listOf(r("sum", 1f), r("still", 1.3f))))
        assertFalse(RecentMisses.likelyWrong(listOf(r("sum", 1f), r("still", 3f))))
        assertFalse(RecentMisses.likelyWrong(listOf(r("its", 1f), r("it's", 1.1f))))
    }
}
