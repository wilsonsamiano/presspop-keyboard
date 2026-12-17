package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Random

/**
 * Wilson's real misses from testing v54 on his tablet/device, Dec 17,
 * 2026 (the word he meant -> what came out):
 *   swipe: docked -> dicks, for now -> fit note, parentheses -> patented,
 *          keyboard -> kicked, still -> sum, showing -> sitting,
 *          row -> ride, we -> wed, was -> war, seems -> send, pretty (twice),
 *          can -> cab, github -> virgin, just -> judy, mine -> move,
 *          for -> fit, we -> were
 *   tap:   docked -> sucked
 * "docked" was not in the dictionary, so it could never win; it is now.
 * "github" is a brand name and is left to his personal dictionary.
 * Simulated swipes are neater than real ones, so these check that each
 * word wins a fair swipe and that the guards hold; his exported typing
 * log is what will show how his real swipes differ.
 */
class WilsonMissesTest {

    @Before
    fun english() { Dictionary.languageCode = "en" }

    private val sim = SwipeAccuracyTest()

    private fun winRate(word: String, sigma: Float, n: Int = 60): Double {
        val (words, lower) = Dictionary.swipeCandidates()
        val ranks = Dictionary.swipeRanks()
        val rnd = Random(17)
        var ok = 0
        repeat(n) {
            val pts = sim.simulate(word, sigma, rnd)
            val r = SwipeDecoder.decode(pts, SwipeAccuracyTest.CENTERS, SwipeAccuracyTest.W, SwipeAccuracyTest.H,
                words, lower, ranks = ranks)
            if (r.firstOrNull()?.word?.lowercase() == word) ok++
        }
        return 100.0 * ok / n
    }

    @Test
    fun hisWordsWinANeatSwipe() {
        for (w in listOf("docked", "keyboard", "still", "showing", "row", "was", "seems", "pretty", "now",
                "can", "just", "mine", "for", "we")) {
            val rate = winRate(w, 0.2f)
            assertTrue("$w won only $rate% of neat swipes", rate >= 75.0)
        }
        // A rare long word on the same keys as passengers, parents and
        // partners, so it wins only some neat swipes from the shape alone
        // (about 30-45%). SwipeMemoryTest checks that one fix teaches it.
        val p = winRate("parentheses", 0.2f)
        assertTrue("parentheses won only $p% of neat swipes", p >= 20.0)
    }

    @Test
    fun aVulgarWordNeverWinsByItself() {
        val (words, lower) = Dictionary.swipeCandidates()
        val ranks = Dictionary.swipeRanks()
        val rnd = Random(3)
        for (w in listOf("docked", "pretty", "dock", "puppy")) repeat(80) {
            val r = SwipeDecoder.decode(sim.simulate(w, 0.4f, rnd), SwipeAccuracyTest.CENTERS,
                SwipeAccuracyTest.W, SwipeAccuracyTest.H, words, lower, ranks = ranks)
            val top = r.firstOrNull()?.word ?: return@repeat
            assertFalse("$w swiped as $top", Dictionary.isVulgar(top))
        }
        // A word the user taught the keyboard is left alone.
        val r = SwipeDecoder.decode(sim.simulate("dicks", 0.1f, Random(1)), SwipeAccuracyTest.CENTERS,
            SwipeAccuracyTest.W, SwipeAccuracyTest.H, words, lower, personal = listOf("dicks"), ranks = ranks)
        assertEquals("dicks", r.first().word.lowercase())
        // Space never autocorrects into one.
        assertTrue(Dictionary.neverAutoFix("sicks", "dicks"))
        assertFalse(Dictionary.neverAutoFix("dicks", "dicks"))
    }

    @Test
    fun twoSwipedWordsAreCheckedAsAPair() {
        // "for now" swiped as "fit note": each word alone was a near tie.
        val prev = listOf(
            SwipeDecoder.Result("fit", 10.0f, 0.3f, 10.0f, 1880),
            SwipeDecoder.Result("for", 10.4f, 0.3f, 10.4f, 6)
        )
        val cur = listOf(
            SwipeDecoder.Result("note", 11.0f, 0.3f, 11.0f, 434),
            SwipeDecoder.Result("now", 11.3f, 0.3f, 11.3f, 74)
        )
        val pairs = mapOf("for now" to 0.05f, "for note" to 0.0001f)
        val p: (String, String) -> Float = { a, b -> pairs["$a $b"] ?: 0f }
        assertEquals("for" to "now", SwipeDecoder.recheckPair(prev, "fit", cur, "note", p))
        // With no pair that backs a change, both stay.
        assertNull(SwipeDecoder.recheckPair(prev, "fit", cur, "note") { _, _ -> 0f })
    }
}
