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
 * The private typing log and the swipe-data export (Dec 2026): what goes
 * in, what never comes out, and that clearing removes it.
 */
class TypingLogTest {

    private val o = TypingLog.P(100f, 200f)

    @Test
    fun pointsAreInKeyUnitsFromTheTopLeftKey() {
        val s = TypingLog.normalize(listOf(TypingLog.P(100f, 200f), TypingLog.P(150f, 270f)), o, 50f, 70f)
        assertEquals("0,0 1,1", s)
    }

    @Test
    fun longSwipesAreThinnedKeepingBothEnds() {
        val path = (0 until 200).map { TypingLog.P(100f + it, 200f) }
        val pts = TypingLog.normalize(path, o, 10f, 10f, 48).split(' ')
        assertEquals(48, pts.size)
        assertEquals("0,0", pts.first())
        assertEquals("19.9,0", pts.last())
    }

    @Test
    fun tapLinesNeedOneTapPerLetterAndPlainWords() {
        val taps = listOf(TypingLog.P(100f, 200f), TypingLog.P(120f, 200f))
        assertEquals("t\tok\t0,0 0.4,0", TypingLog.tapLine("OK", taps, o, 50f, 50f))
        assertNull(TypingLog.tapLine("okay", taps, o, 50f, 50f))
        assertNull(TypingLog.tapLine("a1", taps, o, 50f, 50f))
    }

    @Test
    fun exportKeepsOnlySwipedDictionaryWordsAndHidesOrder() {
        val lines = listOf(
            "t\thello\t0,0 1,0 2,0 3,0 4,0",          // tapped: never exported
            "s\thello\tfull\ten\t0,0 1,0 2,0",
            "s\twilson\tfull\ten\t0,0 1,0",           // a name: filtered by the caller's word test
            "s\tzzqx\tmicro\ten\t0,0 1,1",            // not a dictionary word
            "s\tthere\tmicro\ten\t0,0 1,1 2,2",
            "s\tthere\tmicro\ten\t0,0 1,1 2,2",       // exact duplicate kept once
            "s\tbad\tfull\ten\tnot,points",            // malformed
            "s\ta\tfull\ten\t0,0 1,1"                 // too short
        )
        val dict = setOf("hello", "there", "bad", "a")
        val rows = TypingLog.swipeExport(lines, { it in dict }, Random(1))
        assertEquals(2, rows.size)
        assertTrue(rows.contains("hello\tfull\ten\t0,0 1,0 2,0"))
        assertTrue(rows.contains("there\tmicro\ten\t0,0 1,1 2,2"))
        val text = TypingLog.exportText(rows)
        assertFalse(text.contains("wilson"))
        assertFalse(text.contains("zzqx"))
    }

    @Test
    fun exportShufflesWordOrder() {
        val words = (1..30).map { "w$it".replace(Regex("[0-9]"), "") + "abcdefghijklmnopqrstuvwxyz"[it % 26] + "abcdefghijklmnopqrstuvwxyz"[(it * 7) % 26] }
        val lines = words.map { "s\t$it\tfull\ten\t0,0 1,1" }
        val rows = TypingLog.swipeExport(lines, { true }, Random(7)).map { it.substringBefore('\t') }
        assertTrue(rows != words.distinct())
    }

    @Test
    fun appendAndClear() {
        val dir: File = Files.createTempDirectory("tlog").toFile()
        TypingLog.append(dir, "s\thello\tfull\ten\t0,0 1,1")
        TypingLog.append(dir, "t\thi\t0,0 1,0")
        assertEquals(1 to 1, TypingLog.counts(TypingLog.lines(dir)))
        TypingLog.clear(dir)
        assertTrue(TypingLog.lines(dir).isEmpty())
        assertFalse(TypingLog.file(dir).exists())
    }
}
