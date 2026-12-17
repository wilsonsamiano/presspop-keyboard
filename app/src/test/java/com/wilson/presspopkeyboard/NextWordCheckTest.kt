package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dec 17, 2026 round: the compact book pair table, the swipe check
 * that uses the next word, and the cost of an extra tap near a key.
 */
class NextWordCheckTest {

    private val table = BookPairs.parse(sequenceOf(
        "# units: ppm",
        "# total 100",
        "too|much:200000,many:150000,late:50000",
        "to|be:300000,the:100000,go:50000,_END_:10000",
        "_START_|the:90000"
    ))!!

    @Test
    fun bookTableReadsProbabilities() {
        assertEquals(0.2f, table.prob("too", "much"), 0.006f)  // kept to about 3%
        assertEquals(0f, table.prob("to", "much"), 0f)
        assertEquals(0f, table.prob("zzz", "much"), 0f)
        assertTrue(table.has("to"))
        assertEquals(listOf("be", "the", "go"), table.top("to", 4))
        assertEquals(0.3f, table.row("to")!!["be"]!!, 0.009f)
        // Old files are in ten-thousandths.
        val old = BookPairs.parse(sequenceOf("a|b:2500"))!!
        assertEquals(0.25f, old.prob("a", "b"), 0.008f)
        assertNull(BookPairs.parse(emptySequence()))
    }

    @Test
    fun swipeIsSwappedWhenTheNextWordSettlesIt() {
        // "to" and "too" trace the same shape; "to" won on frequency.
        val results = listOf(
            SwipeDecoder.Result("to", 10.0f, 0.2f),
            SwipeDecoder.Result("too", 10.6f, 0.2f)
        )
        val follow: (String) -> Float = { table.prob(it, "much") }
        assertEquals("too", SwipeDecoder.recheckWithNext(results, "to", follow, 150))
        // "to be": the next word backs the committed word, so it stays.
        val followBe: (String) -> Float = { table.prob(it, "be") }
        assertNull(SwipeDecoder.recheckWithNext(results, "to", followBe, 30))
        // A shape far apart is never overturned by the next word alone.
        val far = listOf(
            SwipeDecoder.Result("to", 10.0f, 0.2f),
            SwipeDecoder.Result("too", 30.0f, 0.9f)
        )
        assertNull(SwipeDecoder.recheckWithNext(far, "to", follow, 150))
    }
}
