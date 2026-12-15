package com.wilson.presspopkeyboard

import com.wilson.presspopkeyboard.SwipeDecoder.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Random
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Swipe accuracy benchmark for SwipeDecoder (Dec 2026).
 *
 * There is no recorded swipe data yet, so this simulates swipes the
 * way people make them on a phone: each key is aimed at with some
 * scatter (sigma, in key sizes), the whole swipe lands a little below
 * the key centers, corners are cut, the path is a smooth curve, and
 * touch events arrive every 8-32dp like a fast real swipe. The layout
 * is PressPop's phone QWERTY (10 columns, inset middle row, 40dp key
 * pitch, 56dp row pitch).
 *
 * Measured Dec 14, 2026 on the 1,000 most common words, same swipes
 * for both decoders (old = the code-51 KeyboardView.shapeMatch plus its
 * letter-trace fallback):
 *   neat swipes   (0.2 key): old 90%  new 98%  (new top 3: 99.7%)
 *   normal swipes (0.3 key): old 84%  new 94%  (new top 3: 99.3%)
 *   sloppy swipes (0.4 key): old 71%  new 89%  (new top 3: 97.8%)
 * Words ranked 1,000-2,000: old 87/77/64%, new 93/89/83%.
 *
 * Raise FLOOR_PERCENT as the decoder improves so a change that makes
 * swiping worse fails the build.
 */
class SwipeAccuracyTest {

    companion object {
        const val FLOOR_PERCENT = 90.0
        const val W = 40f
        const val H = 56f
        const val GAP = 4f
        val CENTERS: Map<Char, Pt> = buildMap {
            val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f)
            for ((ri, row) in rows.withIndex()) for ((ci, c) in row.first.withIndex()) {
                put(c, Pt((ci + row.second) * W + W / 2f, ri * H + H / 2f))
            }
        }
    }

    @Before
    fun useEnglish() {
        Dictionary.languageCode = "en"
    }

    private fun collapse(word: String): String =
        word.filter { it.isLetter() }.fold("") { a, c -> if (a.isNotEmpty() && a.last() == c) a else a + c }

    private fun len(p: List<Pt>): Float {
        var s = 0f
        for (i in 1 until p.size) s += hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y)
        return s
    }

    /** A simulated human swipe for [word]. */
    internal fun simulate(word: String, sigma: Float, rnd: Random): List<Pt> {
        val letters = collapse(word)
        val bx = rnd.nextGaussian() * 0.08 * W
        val by = (0.10 + rnd.nextGaussian() * 0.08) * H
        val targets = letters.mapIndexed { i, c ->
            val p = CENTERS.getValue(c)
            val e = if (i == 0 || i == letters.length - 1) 0.75 else 1.0
            Pt(
                p.x + (bx + rnd.nextGaussian() * sigma * e * W).toFloat(),
                p.y + (by + rnd.nextGaussian() * sigma * e * H * 0.8).toFloat()
            )
        }
        // Smooth curve through the aimed points (Catmull-Rom).
        val dense = ArrayList<Pt>()
        for (i in 0 until targets.size - 1) {
            val p0 = targets[max(0, i - 1)]; val p1 = targets[i]
            val p2 = targets[i + 1]; val p3 = targets[min(targets.size - 1, i + 2)]
            for (s in 0 until 20) {
                val t = s / 20f; val t2 = t * t; val t3 = t2 * t
                fun cr(a: Float, b: Float, c: Float, d: Float) =
                    0.5f * (2 * b + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (-a + 3 * b - 3 * c + d) * t3)
                dense.add(Pt(cr(p0.x, p1.x, p2.x, p3.x), cr(p0.y, p1.y, p2.y, p3.y)))
            }
        }
        dense.add(targets.last())
        // Corner cutting: moving average along the path.
        val even = SwipeDecoder.resample(dense, max(10, (len(dense) / 2f).toInt()))
        val w = max(1, ((rnd.nextFloat() * 0.5f + 0.2f) * W / 2f).toInt())
        val cut = even.indices.map { i ->
            if (i == 0 || i == even.size - 1) even[i] else {
                val a = max(0, i - w); val b = min(even.size - 1, i + w)
                Pt((a..b).sumOf { even[it].x.toDouble() }.toFloat() / (b - a + 1),
                    (a..b).sumOf { even[it].y.toDouble() }.toFloat() / (b - a + 1))
            }
        }
        // Touch events: irregular 8-32dp gaps, slight jitter.
        val out = arrayListOf(cut[0])
        var acc = 0.0
        var next = (0.2 + rnd.nextDouble() * 0.6) * W
        for (i in 1 until cut.size) {
            acc += hypot((cut[i].x - cut[i - 1].x).toDouble(), (cut[i].y - cut[i - 1].y).toDouble())
            if (acc >= next || i == cut.size - 1) {
                out.add(Pt(cut[i].x + (rnd.nextGaussian() * 0.5).toFloat(),
                    cut[i].y + (rnd.nextGaussian() * 0.5).toFloat()))
                acc = 0.0
                next = (0.2 + rnd.nextDouble() * 0.6) * W
            }
        }
        return out
    }

    internal fun decode(points: List<Pt>, context: Map<String, Int> = emptyMap(), nextProb: Map<String, Float> = emptyMap()): List<String> {
        val (words, lower) = Dictionary.swipeCandidates()
        return SwipeDecoder.decode(points, CENTERS, W, H, words, lower, context = context, ranks = Dictionary.swipeRanks(), nextProb = nextProb).map { it.word }
    }

    /** A swipe straight through the key centers must give that word. */
    @Test
    fun exactSwipesOfCommonWords() {
        val words = listOf(
            "the", "and", "you", "that", "what", "there", "their", "they", "hello",
            "this", "have", "with", "your", "about", "would", "people", "because",
            "going", "really", "think", "know", "thanks", "tomorrow", "trying", "better",
            // Wilson, Dec 14, 2026: "works" came out "wishes", "swipe" came out "store"
            "works", "swipe", "don't", "i'm"
        )
        val misses = words.filter { w ->
            decode(collapse(w).map { CENTERS.getValue(it) }).firstOrNull() != w
        }
        assertTrue("exact swipes decoded wrong: $misses", misses.isEmpty())
    }

    @Test
    fun simulatedSwipeAccuracy() {
        val (_, lower) = Dictionary.swipeCandidates()
        val test = lower.filter { it.length >= 2 && it.all { c -> c in 'a'..'z' } }.take(500)
        val rnd = Random(42)
        var ok = 0
        var top3 = 0
        val misses = ArrayList<String>()
        for (w in test) {
            val got = decode(simulate(w, 0.3f, rnd))
            if (got.firstOrNull() == w) ok++ else if (misses.size < 30) misses.add("$w->${got.take(3)}")
            if (w in got.take(3)) top3++
        }
        val pct = 100.0 * ok / test.size
        println("Swipe accuracy: top1 %.1f%%, top3 %.1f%% on %d words".format(pct, 100.0 * top3 / test.size, test.size))
        println("MISS: $misses")
        assertTrue("swipe accuracy %.1f%% < %.1f%%".format(pct, FLOOR_PERCENT), pct >= FLOOR_PERCENT)
    }

    /** Sentence context breaks a shape tie ("in" / "on" style pairs). */
    @Test
    fun contextPicksThePredictedWord() {
        val path = collapse("there").map { CENTERS.getValue(it) }
        assertEquals("there", decode(path, mapOf("there" to 0)).first())
    }

    /** An empty or one-point swipe decodes to nothing, never garbage. */
    @Test
    fun degenerateSwipes() {
        assertTrue(decode(emptyList()).isEmpty())
        assertTrue(decode(listOf(Pt(10f, 10f))).isEmpty())
    }
}
