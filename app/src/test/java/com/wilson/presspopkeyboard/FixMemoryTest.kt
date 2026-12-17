package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Random

/**
 * Learn from fixes (Dec 17, 2026, Wilson: "Build all 3"). A swipe shape
 * or a run of tapped keys fixed to a word wins that word next time, and
 * one slip cannot take over other words.
 */
class FixMemoryTest {

    @Before
    fun english() { Dictionary.languageCode = "en" }

    private val sim = SwipeAccuracyTest()
    private val origin = TypingLog.origin(SwipeAccuracyTest.CENTERS.values.map { TypingLog.P(it.x, it.y) })

    private fun units(pts: List<SwipeDecoder.Pt>): List<SwipeMemory.Pt> =
        SwipeMemory.toKeyUnits(pts.map { TypingLog.P(it.x, it.y) }, origin, SwipeAccuracyTest.W, SwipeAccuracyTest.H)

    private fun top(pts: List<SwipeDecoder.Pt>, mem: SwipeMemory?): String? {
        val (words, lower) = Dictionary.swipeCandidates()
        return SwipeDecoder.decode(pts, SwipeAccuracyTest.CENTERS, SwipeAccuracyTest.W, SwipeAccuracyTest.H,
            words, lower, ranks = Dictionary.swipeRanks(),
            memory = mem?.bonuses(units(pts)) ?: emptyMap()).firstOrNull()?.word?.lowercase()
    }

    private fun winRate(word: String, sigma: Float, mem: SwipeMemory?, seed: Long, n: Int = 60): Double {
        val rnd = Random(seed)
        var ok = 0
        repeat(n) { if (top(sim.simulate(word, sigma, rnd), mem) == word) ok++ }
        return 100.0 * ok / n
    }

    @Test
    fun aFixedSwipeWinsNextTime() {
        // "parentheses" loses to passengers/parents on shape alone.
        val before = winRate("parentheses", 0.3f, null, 5)
        val mem = SwipeMemory()
        val rnd = Random(99)
        // Two fixes, each from his own (different) swipe of the word.
        repeat(2) { assertTrue(mem.learn("parentheses", units(sim.simulate("parentheses", 0.3f, rnd)))) }
        val after = winRate("parentheses", 0.3f, mem, 5)
        println("FIXMEM parentheses before=$before after=$after")
        assertTrue("parentheses $before% -> $after%", after >= before + 30.0 && after >= 70.0)
    }

    @Test
    fun oneSlipDoesNotTakeOverOtherWords() {
        // Teach some fixes, then check that common words still win as
        // often as before.
        val mem = SwipeMemory()
        val rnd = Random(7)
        for (w in listOf("docked", "parentheses", "for", "still", "mine", "seems", "row", "fit", "send", "cab"))
            mem.learn(w, units(sim.simulate(w, 0.3f, rnd)))
        var lost = 0.0
        val checks = listOf("the", "and", "you", "that", "for", "now", "with", "this", "have", "from",
            "they", "will", "would", "there", "their", "what", "about", "which", "when", "make",
            "can", "like", "time", "just", "him", "know", "take", "people", "into", "year",
            "your", "good", "some", "could", "them", "see", "other", "than", "then", "look",
            "only", "come", "its", "over", "think", "also", "back", "after", "use", "two")
        for (w in checks) {
            val a = winRate(w, 0.3f, null, 11, 30)
            val b = winRate(w, 0.3f, mem, 11, 30)
            if (b < a) lost += a - b
        }
        println("FIXMEM points lost across ${checks.size} words: $lost")
        assertTrue("fixes cost other words $lost points", lost <= 60.0)
    }

    @Test
    fun aSlipIsUndoneByTheNextFix() {
        // A "seems" swipe fixed to "send" by mistake, then a later "seems"
        // swipe fixed back to "seems": the slip's shape is dropped.
        val rnd = Random(31)
        val before = winRate("seems", 0.3f, null, 41)
        val mem = SwipeMemory()
        val swipe = units(sim.simulate("seems", 0.3f, rnd))
        mem.learn("send", swipe)
        val slipped = winRate("seems", 0.3f, mem, 41)
        mem.learn("seems", swipe)
        val after = winRate("seems", 0.3f, mem, 41)
        println("FIXMEM seems before=$before slipped=$slipped after=$after")
        assertEquals(0, mem.shapeCount("send"))
        assertTrue("seems $before% -> $after%", after >= before)
    }

    @Test
    fun aChangeOfMindIsNotAFix() {
        val rnd = Random(1)
        val think = units(sim.simulate("think", 0.2f, rnd))
        assertFalse(SwipeMemory.plausible("believe", think))
        assertTrue(SwipeMemory.plausible("think", think))
        val fit = units(sim.simulate("fit", 0.2f, rnd))
        assertTrue("fit -> for is a fix", SwipeMemory.plausible("for", fit))
        val dicks = units(sim.simulate("dicks", 0.2f, rnd))
        assertTrue("dicks -> docked is a fix", SwipeMemory.plausible("docked", dicks))
    }

    @Test
    fun theMemoryIsCappedAndSaves() {
        val mem = SwipeMemory()
        val rnd = Random(3)
        repeat(SwipeMemory.MAX_SHAPES + 3) { mem.learn("still", units(sim.simulate("still", 0.3f, rnd))) }
        assertEquals(SwipeMemory.MAX_SHAPES, mem.shapeCount("still"))
        for (i in 0 until SwipeMemory.MAX_WORDS + 5) mem.learn("w" + "abcdefghij"[i % 10] + i.toString().map { 'a' + (it - '0') }.joinToString(""),
            units(sim.simulate("still", 0.3f, rnd)), replaceNear = false)
        assertEquals(SwipeMemory.MAX_WORDS, mem.size)
        assertFalse("oldest word dropped", "still" in mem.words())
        // Bonus never above the cap.
        val m2 = SwipeMemory()
        val pts = units(sim.simulate("row", 0.2f, rnd))
        repeat(4) { m2.learn("row", pts) }
        assertEquals(SwipeMemory.MAX_BONUS, m2.bonuses(pts)["row"]!!, 1e-4f)
        // Saved and read back.
        val back = SwipeMemory.fromString(m2.toString())
        assertEquals(4, back.shapeCount("row"))
        assertEquals(m2.bonuses(pts)["row"]!!, back.bonuses(pts)["row"]!!, 0.05f)
        // Not a plain word: not taken.
        assertFalse(m2.learn("a1", pts))
        m2.forget("row"); assertEquals(0, m2.size)
    }

    @Test
    fun tappedKeysFixedToAWordWinNextTime() {
        val (words, lower) = Dictionary.swipeCandidates()
        fun tapsFor(s: String) = s.map { c -> TapAccuracyTest.CENTERS.getValue(c).let { TapDecoder.Tap(it.x, it.y, c) } }
        fun decode(mem: Map<String, Float>) = TapDecoder.decode(tapsFor("sucked"), TapAccuracyTest.CENTERS,
            TapAccuracyTest.W, TapAccuracyTest.H, words, lower, Dictionary.swipeRanks(), memory = mem)!!.word.lowercase()
        assertEquals("sucked", decode(emptyMap()))
        val tm = TapMemory()
        assertTrue(tm.learn("sucked", "docked"))
        assertEquals("docked", decode(tm.bonuses("sucked")))
        // Capped, and only for the same keys.
        repeat(10) { tm.learn("sucked", "docked") }
        assertEquals(TapMemory.MAX_BONUS, tm.bonuses("sucked")["docked"]!!, 1e-4f)
        assertTrue(tm.bonuses("socked").isEmpty())
        // Not a fix: a different word altogether.
        assertFalse(tm.learn("think", "believe"))
        assertFalse(tm.learn("docked", "docked"))
        val back = TapMemory.fromString(tm.toString())
        assertEquals(tm.bonuses("sucked"), back.bonuses("sucked"))
        // Kept as typed later: the fix no longer holds.
        assertFalse(back.learn("sucked", "sucked"))
        assertTrue(back.bonuses("sucked").isEmpty())
        tm.forget("docked"); assertEquals(0, tm.size)
    }
}
