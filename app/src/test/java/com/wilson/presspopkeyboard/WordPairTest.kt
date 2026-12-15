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
}
