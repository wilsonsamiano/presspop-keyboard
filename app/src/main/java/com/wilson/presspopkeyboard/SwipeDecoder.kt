package com.wilson.presspopkeyboard

import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Swipe (glide) decoder, Dec 2026 rewrite (Wilson: "most words I swipe
 * are wrong versus iOS and Android").
 *
 * Plain Kotlin, no Android types, so it runs in JVM unit tests and in
 * the swipe benchmark (SwipeAccuracyTest).
 *
 * The old matcher (KeyboardView.shapeMatch) scored shape with an
 * order-blind Chamfer distance, threw away every word that did not
 * start on the single nearest key, kept only the 8 best shapes before
 * looking at word frequency at all, and rejected anything over a fixed
 * threshold, so a slightly sloppy swipe of a very common word lost to a
 * rare word, or typed nothing. Measured on simulated swipes it got
 * about 6 in 10 words right.
 *
 * This decoder is a standard probabilistic one (the published SHARK2 /
 * "gesture keyboard" approach, not anyone's proprietary code):
 *
 *   score(word) = geometry cost + language cost
 *
 * Geometry, in key-size units so it works the same on any screen:
 * - Letter alignment: each letter of the word is matched, in order, to
 *   the point of the swipe that passes closest to its key (a dynamic
 *   programming alignment). Order matters, so "that" and "what" or
 *   "on" and "no" can no longer swap. A key the finger never got near
 *   costs a lot; a key it passed close to costs little.
 * - Coverage: every part of the swipe must be explained by the word's
 *   key-to-key path, so a word that skips a corner the finger made
 *   ("tat" for a "that" swipe) is penalised.
 * - The first and last letter must be near where the finger landed
 *   and lifted, but near means within about a key, not "the single
 *   nearest key", so a start on the edge of a key still works.
 * Language: log word frequency (the dictionary is in frequency order),
 * plus boosts for personal words and for words the sentence predicts.
 * A common word wins a near tie on shape, the way stock keyboards do.
 *
 * Returns the best few words, so the suggestion bar can offer the
 * runners-up after a swipe.
 */
object SwipeDecoder {

    data class Pt(val x: Float, val y: Float)

    class Result(
        val word: String,
        /** Total cost (lower is better). */
        val score: Float,
        /** Root-mean-square letter distance, in key units. */
        val letterError: Float,
        /** Cost without the word-before bonuses (pair and sentence context). */
        val base: Float = score,
        /** Frequency rank used in the cost; -1 if unknown. */
        val rank: Int = -1
    )

    // Tuned on simulated swipes (see SwipeAccuracyTest). Distances are
    // in key units: 1.0 = one key pitch across, one row pitch down.
    private const val SAMPLES = 48
    internal var SIGMA_ALIGN = 0.6f      // letter-to-swipe distance
    internal var SIGMA_COVER = 0.42f     // swipe-to-word-path distance
    internal var COVER_WEIGHT = 10f      // effective points for coverage
    internal var PROP_WEIGHT = 2f        // point-by-point shape match
    internal var SIGMA_PROP = 0.6f
    internal var SIGMA_END = 0.4f  // first/last letter vs touch-down/lift, extra
    internal var SIGMA_LEN = 0.15f       // log ratio of path lengths
    private const val END_RADIUS = 1.25f      // how far from the landing key a word may start
    internal var LM_WEIGHT = 1.0f
    internal var PAIR_WEIGHT = 0.5f    // Dec 17, 2026: was 0.25, before the full book pairs
    internal var UNIGRAM_NORM = 8.1f
    private const val PERSONAL_RANK = 150
    private const val MAX_LETTER_ERROR = 1.6f // above this the swipe matches nothing
    internal var VULGAR_COST = 6f
    // A long swipe carries much more shape evidence than a short one,
    // so word frequency counts for less there (Dec 17, 2026, Wilson:
    // "parentheses" came out as a shorter, more common word).
    internal var LONG_LM_START = 12f   // path length, in keys
    internal var LONG_LM_K = 0.08f     // per key beyond the start
    internal var LONG_LM_BY_WORD = 0f  // 1 = scale by the word's path, 0 = by the swipe

    // ---- word index: (first letter, last letter) -> word indices ----
    private var indexedFor: List<String>? = null
    private var byEnds: HashMap<Int, IntArray> = HashMap()
    private var rankOf: HashMap<String, Int> = HashMap()

    @Synchronized
    private fun index(lower: List<String>): HashMap<Int, IntArray> {
        if (indexedFor === lower) return byEnds
        val tmp = HashMap<Int, MutableList<Int>>()
        val ranks = HashMap<String, Int>(lower.size * 2)
        for ((i, w) in lower.withIndex()) {
            ranks.putIfAbsent(w, i)
            val letters = w.filter { it.isLetter() }
            if (letters.length < 2) continue
            val k = endsKey(letters.first(), letters.last())
            tmp.getOrPut(k) { mutableListOf() }.add(i)
        }
        val out = HashMap<Int, IntArray>(tmp.size * 2)
        for ((k, v) in tmp) out[k] = v.toIntArray()
        byEnds = out
        rankOf = ranks
        indexedFor = lower
        return out
    }

    private fun endsKey(a: Char, b: Char): Int = a.code * 65536 + b.code

    /**
     * @param points the raw finger path, in pixels.
     * @param keys letter -> key center, in pixels (lowercase letters).
     * @param keyW typical letter key width, px (column pitch).
     * @param keyH typical letter row pitch, px.
     * @param words candidate words, display form; [lower] the same list
     *        lowercased; both in frequency order (index 0 = most common).
     * @param personal user-learned words (any casing), scored as common.
     * @param context lowercase words the sentence predicts next -> their
     *        rank in that prediction (0 = best).
     * @param ranks frequency rank per word (same order as [lower]);
     *        null means the list position.
     */
    fun decode(
        points: List<Pt>,
        keys: Map<Char, Pt>,
        keyW: Float,
        keyH: Float,
        words: List<String>,
        lower: List<String>,
        personal: Collection<String> = emptyList(),
        context: Map<String, Int> = emptyMap(),
        maxResults: Int = 5,
        ranks: IntArray? = null,
        nextProb: Map<String, Float> = emptyMap(),
        memory: Map<String, Float> = emptyMap()
    ): List<Result> {
        if (points.size < 2 || keys.size < 2 || keyW <= 0f || keyH <= 0f) return emptyList()
        // Key units: one key = 1 across, one row = 1 down.
        val kx = HashMap<Char, Pt>(keys.size * 2)
        for ((c, p) in keys) kx[c] = Pt(p.x / keyW, p.y / keyH)
        val norm = points.map { Pt(it.x / keyW, it.y / keyH) }
        val gesture = smooth(resample(norm, SAMPLES))
        val gLen = length(norm)
        val g0 = gesture.first()
        val gN = gesture.last()

        fun near(p: Pt): List<Char> {
            val sorted = kx.entries.sortedBy { dist(it.value, p) }
            val out = sorted.filter { dist(it.value, p) <= END_RADIUS }.map { it.key }
            return out.ifEmpty { listOf(sorted.first().key) }
        }
        val starts = near(g0)
        val ends = near(gN)

        val best = ArrayList<Result>()
        val seen = HashSet<String>()
        val personalLower = HashSet<String>()
        for (p in personal) personalLower.add(p.lowercase())

        fun consider(display: String, low: String, rank: Int) {
            if (!seen.add(low)) return
            val tmpl = template(low, kx) ?: return
            val tLen = length(tmpl)
            // Length gate: very loose; the scorer does the real work.
            if (tLen > gLen * 2.2f + 1.5f || tLen < gLen * 0.35f - 1.5f) return
            val align = alignCost(tmpl, gesture)
            val letterErr = sqrt(align / tmpl.size)
            if (letterErr > MAX_LETTER_ERROR) return
            val cover = coverCost(gesture, tmpl)
            var cost = align / (2f * SIGMA_ALIGN * SIGMA_ALIGN) +
                COVER_WEIGHT * cover / (2f * SIGMA_COVER * SIGMA_COVER)
            var effRank = rank
            if (low in personalLower) effRank = min(effRank, PERSONAL_RANK)
            // People land and lift more precisely than they pass
            // through middle keys, so the ends get an extra term.
            cost += (d2(tmpl.first(), g0) + d2(tmpl.last(), gN)) / (2f * SIGMA_END * SIGMA_END)
            // Point by point along the path (SHARK2 location channel):
            // catches a short word whose keys all sit near a long swipe.
            val tr = resample(tmpl, SAMPLES)
            var ps = 0f
            for (j in 0 until SAMPLES) ps += min(d2(tr[j], gesture[j]), 4f)
            cost += PROP_WEIGHT * (ps / SAMPLES) / (2f * SIGMA_PROP * SIGMA_PROP)
            val lr = ln((tLen + 0.5f) / (gLen + 0.5f))
            cost += lr * lr / (2f * SIGMA_LEN * SIGMA_LEN)
            val lenForLm = if (LONG_LM_BY_WORD > 0f) tLen else gLen
            val lmW = LM_WEIGHT / (1f + LONG_LM_K * max(0f, lenForLm - LONG_LM_START))
            cost += lmW * ln(effRank + 30f)
            // Dec 17, 2026: a vulgar word only wins a swipe by a wide
            // margin, unless the user taught it.
            if (low !in personalLower && Dictionary.isVulgar(low)) cost += VULGAR_COST
            // Learn from fixes (Dec 17, 2026): a word this swipe's shape
            // was fixed to before. Shape evidence, so it is part of base.
            val mem = memory[low]
            if (mem != null && mem > 0f) cost -= mem
            val base = cost
            // Word-pair model, as in TapDecoder: P(word | previous word)
            // mixed with the rank estimate, as a bonus on the rank cost.
            val pb = nextProb[low]
            if (pb != null && pb > 0f) cost -= lmW * NgramModel.pairBonus(PAIR_WEIGHT * pb * (effRank + 30f) * UNIGRAM_NORM)
            val ctx = context[low]
            if (ctx != null) cost -= if (ctx < 3) 2.2f else 1.4f
            insert(best, Result(display, cost, letterErr, base, effRank), maxResults)
        }

        // Personal words first so their stored casing wins; a learned
        // word that is also a common dictionary word keeps its rank.
        val idx = index(lower)
        val positions = rankOf
        fun rankAt(i: Int) = if (ranks != null && i < ranks.size) ranks[i] else i
        for (p in personal) {
            val low = p.lowercase()
            val letters = low.filter { it.isLetter() }
            if (letters.length < 2) continue
            if (letters.first() !in starts || letters.last() !in ends) continue
            consider(p, low, min(PERSONAL_RANK, positions[low]?.let { rankAt(it) } ?: PERSONAL_RANK))
        }
        for (s in starts) for (e in ends) {
            val list = idx[endsKey(s, e)] ?: continue
            for (i in list) consider(words[i], lower[i], rankAt(i))
        }
        // A word this shape was fixed to is always scored, even when the
        // swipe landed or lifted a key away from its ends.
        for (low in memory.keys) {
            val i = positions[low]
            if (i != null) consider(words[i], lower[i], rankAt(i))
            else consider(low, low, PERSONAL_RANK)
        }
        return best
    }

    // The word AFTER (Dec 17, 2026): once the next word is in, a swipe's
    // runners-up are scored again by how well that word follows each of
    // them, so "to much" becomes "too much" and "if was" becomes "it was".
    // Same mix as the word before: P(next | word) against how common the
    // next word is on its own.
    internal var FOLLOW_WEIGHT = 0.5f
    internal var NEXT_MARGIN = 1.0f

    /**
     * The swipe's best few words [results] (from [decode]) scored again
     * now that [next] follows. Returns the word to swap in for
     * [committed], or null to keep it.
     */
    fun recheckWithNext(
        results: List<Result>,
        committed: String,
        followProb: (String) -> Float,
        followRank: Int
    ): String? {
        if (results.size < 2) return null
        val c = committed.lowercase()
        var bestWord: String? = null
        var bestCost = Float.MAX_VALUE
        var committedCost = Float.MAX_VALUE
        for (r in results) {
            val low = r.word.lowercase()
            val pf = followProb(low)
            var cost = r.score
            if (pf > 0f) cost -= LM_WEIGHT * NgramModel.pairBonus(FOLLOW_WEIGHT * pf * (followRank + 30f) * UNIGRAM_NORM)
            if (low == c) committedCost = minOf(committedCost, cost)
            if (cost < bestCost) { bestCost = cost; bestWord = r.word }
        }
        if (bestWord == null || committedCost == Float.MAX_VALUE) return null
        if (bestWord.lowercase() == c) return null
        return if (committedCost - bestCost >= NEXT_MARGIN) bestWord else null
    }

    /**
     * Two swiped words in a row, checked as a pair (Dec 17, 2026, Wilson:
     * "for now" came out "fit note"). Once the second word is in, every
     * pairing of the first swipe's best words [prev] with the second's
     * [cur] is scored: the first word's own cost, the second word's cost
     * without its word-before bonus, and how well the second follows the
     * first ([pairProb], P(second | first)). When the best pair changes
     * the FIRST word and beats the words as committed by [NEXT_MARGIN],
     * returns the pair to swap in; otherwise null. A pair that keeps the
     * first word is left to the normal swipe choice, which also used the
     * sentence before it.
     */
    fun recheckPair(
        prev: List<Result>,
        prevCommitted: String,
        cur: List<Result>,
        curCommitted: String,
        pairProb: (String, String) -> Float
    ): Pair<String, String>? {
        if (prev.size < 2 || cur.isEmpty()) return null
        val pc = prevCommitted.lowercase()
        val cc = curCommitted.lowercase()
        fun curCost(a: String, b: Result): Float {
            if (b.rank < 0) return b.score
            val p = pairProb(a, b.word.lowercase())
            var c = b.base
            if (p > 0f) c -= LM_WEIGHT * NgramModel.pairBonus(PAIR_WEIGHT * p * (b.rank + 30f) * UNIGRAM_NORM)
            return c
        }
        var committedCost = Float.MAX_VALUE
        var bestCost = Float.MAX_VALUE
        var best: Pair<String, String>? = null
        for (a in prev) {
            val al = a.word.lowercase()
            for (b in cur) {
                val bl = b.word.lowercase()
                val cost = a.score + curCost(al, b)
                if (al == pc && bl == cc) committedCost = minOf(committedCost, cost)
                if (cost < bestCost) { bestCost = cost; best = a.word to b.word }
            }
        }
        val b = best ?: return null
        if (committedCost == Float.MAX_VALUE) return null
        if (b.first.lowercase() == pc) return null
        return if (committedCost - bestCost >= NEXT_MARGIN) b else null
    }

    private fun insert(list: ArrayList<Result>, r: Result, cap: Int) {
        var i = list.size
        while (i > 0 && list[i - 1].score > r.score) i--
        if (i >= cap) return
        list.add(i, r)
        if (list.size > cap) list.removeAt(list.size - 1)
    }

    /** Key-center path of a word; doubled letters collapse. */
    private fun template(word: String, keys: Map<Char, Pt>): List<Pt>? {
        val out = ArrayList<Pt>(word.length)
        var last: Char? = null
        for (c in word) {
            if (!c.isLetter()) continue
            if (c == last) continue
            val p = keys[c] ?: return null
            out.add(p)
            last = c
        }
        return if (out.size >= 2) out else null
    }

    /**
     * Sum of squared distances from each letter's key center to the
     * swipe point aligned with it. Letters align in order (indices
     * never go back); the first letter is pinned to the landing point
     * and the last letter to the lift point.
     */
    private fun alignCost(t: List<Pt>, g: List<Pt>): Float {
        val n = g.size
        val k = t.size
        var prev = FloatArray(n) { Float.MAX_VALUE }
        prev[0] = d2(t[0], g[0])
        var cur = FloatArray(n)
        for (i in 1 until k) {
            var runMin = Float.MAX_VALUE
            for (j in 0 until n) {
                if (prev[j] < runMin) runMin = prev[j]
                cur[j] = if (runMin == Float.MAX_VALUE) Float.MAX_VALUE else runMin + d2(t[i], g[j])
            }
            val sw = prev; prev = cur; cur = sw
        }
        return prev[n - 1]
    }

    /** Mean squared distance from the swipe to the word's path, capped. */
    private fun coverCost(g: List<Pt>, t: List<Pt>): Float {
        var sum = 0f
        for (p in g) {
            var best = Float.MAX_VALUE
            for (i in 1 until t.size) {
                val d = segD2(p, t[i - 1], t[i])
                if (d < best) best = d
            }
            sum += min(best, 4f)
        }
        return sum / g.size
    }

    private fun d2(a: Pt, b: Pt): Float {
        val dx = a.x - b.x; val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    private fun dist(a: Pt, b: Pt): Float = hypot(a.x - b.x, a.y - b.y)

    private fun segD2(p: Pt, a: Pt, b: Pt): Float {
        val dx = b.x - a.x; val dy = b.y - a.y
        val l = dx * dx + dy * dy
        val t = if (l == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l).coerceIn(0f, 1f)
        val cx = a.x + t * dx; val cy = a.y + t * dy
        val ex = p.x - cx; val ey = p.y - cy
        return ex * ex + ey * ey
    }

    private fun length(p: List<Pt>): Float {
        var s = 0f
        for (i in 1 until p.size) s += dist(p[i - 1], p[i])
        return s
    }

    private fun smooth(p: List<Pt>): List<Pt> {
        if (p.size < 3) return p
        val out = ArrayList<Pt>(p.size)
        out.add(p[0])
        for (i in 1 until p.size - 1) {
            out.add(Pt((p[i - 1].x + 2 * p[i].x + p[i + 1].x) / 4f,
                (p[i - 1].y + 2 * p[i].y + p[i + 1].y) / 4f))
        }
        out.add(p.last())
        return out
    }

    /** n points evenly spaced along the path. */
    fun resample(p: List<Pt>, n: Int): List<Pt> {
        if (p.isEmpty()) return emptyList()
        val total = length(p)
        if (p.size == 1 || total == 0f) return List(n) { p[0] }
        val step = total / (n - 1)
        val out = ArrayList<Pt>(n)
        out.add(p[0])
        var acc = 0f
        var i = 1
        var a = p[0]
        while (i < p.size && out.size < n - 1) {
            val b = p[i]
            val seg = dist(a, b)
            if (acc + seg >= step && seg > 0f) {
                val r = (step - acc) / seg
                val q = Pt(a.x + (b.x - a.x) * r, a.y + (b.y - a.y) * r)
                out.add(q)
                a = q
                acc = 0f
            } else {
                acc += seg
                a = b
                i++
            }
        }
        while (out.size < n) out.add(p.last())
        return out
    }
}
