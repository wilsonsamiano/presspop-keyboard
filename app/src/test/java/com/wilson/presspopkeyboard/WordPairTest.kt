package com.wilson.presspopkeyboard

import com.wilson.presspopkeyboard.TapDecoder.Tap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The word-pair model (Dec 15, 2026): NgramModel's pair table, read
 * from the app's own ngram_model.txt, lets the tap and swipe checks
 * prefer the word that fits after the word before it.
 */
class WordPairTest {

    @Before
    fun load() {
        Dictionary.languageCode = "en"
        val f = listOf("src/main/assets/ngram_model.txt", "app/src/main/assets/ngram_model.txt")
            .map { File(it) }.first { it.exists() }
        NgramModel.loadFrom(f.readLines().asSequence())
        // These checks are about the dialogue pairs alone; clear any
        // book pairs another test loaded into the shared model.
        NgramModel.loadBooksFrom(emptySequence())
    }

    @Test
    fun pairTableHasEverydayPairs() {
        val afterGoing = NgramModel.nextProb("going")
        assertTrue("going -> to", (afterGoing["to"] ?: 0f) > 0.1f)
        val sum = afterGoing.values.sum()
        assertTrue("probabilities add up to 1, got $sum", kotlin.math.abs(sum - 1f) < 0.01f)
        assertTrue(NgramModel.nextProb("zzqx").isEmpty())
    }

    @Test
    fun clearTyposAreUnchangedByThePairModel() {
        // A typo with one clear fix is fixed with or without the word before.
        val (words, lower) = Dictionary.swipeCandidates()
        for ((prev, typo, want) in listOf(Triple("going", "tge", "the"), Triple("i", "thibk", "think"))) {
            val taps = typo.map { c -> TapAccuracyTest.CENTERS.getValue(c).let { Tap(it.x, it.y, c) } }
            val r = TapDecoder.decode(taps, TapAccuracyTest.CENTERS, TapAccuracyTest.W, TapAccuracyTest.H,
                words, lower, Dictionary.swipeRanks(), nextProb = NgramModel.nextProb(prev))!!
            assertEquals(want, r.word.lowercase())
        }
    }

    @Test
    fun earlierWordCheckLeavesOutThePairJustLearned() {
        // "i yell you": the pair i -> yell is learned at yell's Space,
        // before the earlier-word check, so it must not count for yell.
        val generic = NgramModel.nextProb("i")
        val learned = mapOf("yell" to 2, "think" to 3)
        val check = NgramModel.blendPairs(generic, NgramModel.minusOne(learned, "yell"))
        val withSelfVote = NgramModel.blendPairs(generic, learned)
        assertTrue("self vote raised yell", (withSelfVote["yell"] ?: 0f) > (check["yell"] ?: 0f))
        val wP = 3f / (3f + NgramModel.PERSONAL_PAIR_K)
        assertEquals((1f - wP) * (generic["yell"] ?: 0f), check["yell"] ?: 0f, 1e-6f)
        // A pair sent only once is left out until it is sent again (Dec 17).
        assertEquals(generic, NgramModel.blendPairs(generic, mapOf("yell" to 1)))
        assertTrue(NgramModel.blendPairs(generic, mapOf("yell" to 2))["yell"]!! > (generic["yell"] ?: 0f))
        assertEquals(generic["yell"] ?: 0f, NgramModel.blendOne(generic["yell"] ?: 0f, 1, 1), 1e-6f)
        assertEquals(mapOf("think" to 2), NgramModel.minusOne(mapOf("think" to 3), "think"))
        assertEquals(mapOf("a" to 1), NgramModel.minusOne(mapOf("a" to 1, "b" to 1), "b"))
        assertEquals(mapOf("a" to 1), NgramModel.minusOne(mapOf("a" to 1), "zz"))
    }
}
