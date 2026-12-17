package com.wilson.presspopkeyboard

import kotlin.math.ln
import kotlin.math.min

/**
 * Touch-aware word decoder for tapped words (Dec 2026, Wilson: "the
 * best touch keyboard, at least 10 times more accurate").
 *
 * Plain Kotlin, no Android types, so it runs in JVM unit tests and in
 * TapAccuracyTest's benchmark.
 *
 * Before this, autocorrect only ever saw the letters each tap snapped
 * to. A tap on the very edge between G and H and a tap dead in the
 * middle of G both became "g", so "tgis" and a sloppy "this" looked the
 * same, and a precise tap carried no more weight than a sloppy one.
 * Stock keyboards keep where every tap landed; this decoder does too.
 *
 *   cost(word) = touch cost + slip cost + language cost
 *
 * - Touch: each tap is matched, in order, to a letter of the word, and
 *   costs by how far it landed from that key's centre (a Gaussian in
 *   key units, so it works on any screen). The cost is relative to the
 *   key the tap actually hit, so the word as typed always costs about
 *   0 for touch: a centre tap is strong evidence and is very hard to
 *   overturn, while an edge tap is weak evidence.
 * - Slips: a missed letter, an extra tap, two swapped letters, and a
 *   doubled letter typed once (or a single one typed twice) each have
 *   a fixed price, tuned on simulated typing.
 * - Language: log word frequency, plus a bonus for words the sentence
 *   predicts and for the user's own words.
 *
 * The word as typed competes too. If it is a real word it competes as
 * itself; if not, it competes as an unknown word at a fixed price, so
 * a name or slang the keyboard does not know is left alone unless a
 * real word fits the taps clearly better.
 */
object TapDecoder {

    data class Pt(val x: Float, val y: Float)

    /** One tap: where it landed (pixels) and the letter it typed. */
    data class Tap(val x: Float, val y: Float, val ch: Char)

    class Result(
        /** Best word (display form), or the typed word if nothing beats it. */
        val word: String,
        /** True when [word] differs from what was typed. */
        val changed: Boolean,
        /** How much better the best word scored than the typed word (nats). */
        val margin: Float,
        /** How much better the best word scored than the runner-up (nats). */
        val lead: Float,
        /** Frequency rank of the best word (0 = most common). */
        val rank: Int,
        /** True when the typed letters themselves form a known word. */
        val typedIsWord: Boolean,
        /** Best few candidates, best first (display form), typed word included. */
        val alternatives: List<String>,
        /** The letters the taps typed, lowercase. */
        val typedLetters: String
    )

    // ---- Tuning (key units: 1.0 = one key pitch across / one row down).
    // Tuned on TapAccuracyTest's simulated typing; see the numbers there.
    internal var SIGMA_X = 0.36f
    internal var SIGMA_Y = 0.29f
    internal var FAR_COST = 9f          // a tap nowhere near the letter (cap)
    internal var OMIT_COST = 4.4f       // a letter with no tap
    internal var OMIT_DOUBLE_COST = 1.6f // second of a doubled letter not typed
    internal var INSERT_COST = 6f       // a tap with no letter
    internal var INSERT_REPEAT_COST = 2.2f // the same key tapped twice by mistake
    // An extra tap that landed right beside the letter before or after
    // it: a finger brushing two keys at once (Dec 17, 2026). Costs
    // INSERT_NEAR_COST plus INSERT_NEAR_SCALE times how far it was from
    // that letter's key, never more than INSERT_COST. Set on sentence
    // tests: fewer wrong words, no correct word changed; any lower and
    // new names typed cleanly start being changed (TapAccuracyTest).
    internal var INSERT_NEAR_COST = 3f
    internal var INSERT_NEAR_SCALE = 0.5f
    internal var TRANSPOSE_COST = 2.9f  // two letters typed in swapped order
    internal var LM_WEIGHT = 1.0f
    internal var LM_OFFSET = 60f
    internal var CONTEXT_TOP_BONUS = 2.0f
    internal var CONTEXT_BONUS = 1.2f
    internal var PERSONAL_RANK = 400
    // The typed letters as an unknown word: costs like a word this rare,
    // plus a flat price, so a clear typo is fixed but a new name is not.
    internal var UNKNOWN_RANK = 12000
    internal var UNKNOWN_PRICE = 2.0f
    // ...and each letter past the third makes a made-up word less likely:
    // a 3-letter unknown ("wyd") is common, a 12-letter one is a typo.
    internal var UNKNOWN_PER_LETTER = 1.5f
    // Word-pair model weight: lambda / (1 - lambda) of the mix, and
    // the sum of 1/(rank + LM_OFFSET) over the word list, which turns
    // a rank into a probability.
    // Dec 17, 2026: 0.5 with the full book pair table (was 0.25).
    internal var PAIR_WEIGHT = 0.5f
    internal var UNIGRAM_NORM = 7.4f
    // The word AFTER (Dec 2026, whole-word fix from context): how well
    // the next word follows each candidate, P(next | word), mixed the
    // same way against how common the next word is on its own.
    internal var FOLLOW_WEIGHT = 0.5f

    private var indexedFor: List<String>? = null
    private var lettersOf: Array<String> = emptyArray()
    private var byLength: Array<IntArray> = emptyArray()

    @Synchronized
    private fun index(lower: List<String>) {
        if (indexedFor === lower) return
        val letters = Array(lower.size) { i -> lower[i].filter { it in 'a'..'z' } }
        val buckets = HashMap<Int, MutableList<Int>>()
        for (i in lower.indices) {
            val l = letters[i]
            // Words with letters other than a-z (accents) or none at all
            // cannot be typed on this layout's taps.
            if (l.isEmpty() || l.length != lower[i].count { it.isLetter() }) continue
            buckets.getOrPut(l.length) { mutableListOf() }.add(i)
        }
        val maxLen = (buckets.keys.maxOrNull() ?: 0) + 1
        byLength = Array(maxLen + 1) { n -> buckets[n]?.toIntArray() ?: IntArray(0) }
        lettersOf = letters
        indexedFor = lower
    }

    /**
     * @param taps the taps of the word being typed, in order, in pixels.
     * @param keys letter -> key centre in pixels (lowercase a-z). The
     *        caller may already have shifted these by the user's learned
     *        touch offsets (see TouchModel).
     * @param keyW letter key pitch across, px. @param keyH row pitch, px.
     * @param words dictionary words, display form, frequency order;
     *        [lower] the same lowercased. @param ranks frequency rank per
     *        word, or null for list position.
     * @param personal the user's own words. @param context words the
     *        sentence predicts next -> rank in that prediction (0 = best).
     * @param nextProb P(word | the word before), 0..1, for candidates.
     * @param followProb P(the word after | candidate), 0..1, when the
     *        word after is already typed (checking an earlier word);
     *        [followRank] is that next word's frequency rank.
     */
    fun decode(
        taps: List<Tap>,
        keys: Map<Char, Pt>,
        keyW: Float,
        keyH: Float,
        words: List<String>,
        lower: List<String>,
        ranks: IntArray? = null,
        personal: Collection<String> = emptyList(),
        context: Map<String, Int> = emptyMap(),
        maxAlternatives: Int = 3,
        nextProb: Map<String, Float> = emptyMap(),
        followProb: ((String) -> Float)? = null,
        followRank: Int = 0,
        memory: Map<String, Float> = emptyMap()
    ): Result? {
        val m = taps.size
        if (m == 0 || keyW <= 0f || keyH <= 0f) return null
        val typed = String(CharArray(m) { taps[it].ch.lowercaseChar() })
        if (!typed.all { it in 'a'..'z' }) return null
        index(lower)

        // Key centres and taps in key units.
        val kx = FloatArray(26); val ky = FloatArray(26); val known = BooleanArray(26)
        for ((c, p) in keys) {
            val i = c.lowercaseChar() - 'a'
            if (i !in 0..25) continue
            kx[i] = p.x / keyW; ky[i] = p.y / keyH; known[i] = true
        }
        val tx = FloatArray(m) { taps[it].x / keyW }
        val ty = FloatArray(m) { taps[it].y / keyH }
        // touch[t][k]: cost of tap t meaning key k, relative to the key
        // it actually typed (so the typed word costs ~0 for touch).
        val touch = Array(m) { FloatArray(26) }
        for (t in 0 until m) {
            val row = touch[t]
            for (k in 0 until 26) {
                row[k] = if (!known[k]) FAR_COST else {
                    val dx = tx[t] - kx[k]; val dy = ty[t] - ky[k]
                    min(FAR_COST, dx * dx / (2f * SIGMA_X * SIGMA_X) + dy * dy / (2f * SIGMA_Y * SIGMA_Y))
                }
            }
            val own = typed[t] - 'a'
            val base = row[own]
            for (k in 0 until 26) row[k] = row[k] - base
        }

        val personalLower = HashMap<String, String>()
        for (p in personal) {
            val l = p.lowercase()
            if (l.isNotEmpty() && l.all { it in 'a'..'z' || it == '\'' }) personalLower.putIfAbsent(l, p)
        }

        fun lm(rank: Int, low: String, isPersonal: Boolean): Float {
            var r = rank
            if (isPersonal) r = min(r, PERSONAL_RANK)
            var c = LM_WEIGHT * ln(r.toFloat() + LM_OFFSET)
            // Word-pair model: P(word | previous word), mixed with the
            // frequency-rank estimate of P(word). Written as a bonus on
            // the rank cost so words the pair model has never seen keep
            // exactly their old cost.
            val pb = nextProb[low]
            if (pb != null && pb > 0f) {
                c -= LM_WEIGHT * NgramModel.pairBonus(PAIR_WEIGHT * pb * (r.toFloat() + LM_OFFSET) * UNIGRAM_NORM)
            }
            if (followProb != null) {
                val pf = followProb(low)
                if (pf > 0f) {
                    c -= LM_WEIGHT * NgramModel.pairBonus(FOLLOW_WEIGHT * pf * (followRank.toFloat() + LM_OFFSET) * UNIGRAM_NORM)
                }
            }
            val ctx = context[low]
            if (ctx != null) c -= if (ctx < 3) CONTEXT_TOP_BONUS else CONTEXT_BONUS
            // Learn from fixes (Dec 17, 2026): these same keys were fixed
            // to this word before.
            val mem = memory[low]
            if (mem != null && mem > 0f) c -= mem
            return c
        }

        // Scratch rows for the alignment.
        val cap = m + 4
        val r0 = FloatArray(cap); val r1 = FloatArray(cap); val r2 = FloatArray(cap)

        class Cand(val display: String, val low: String, val cost: Float, val rank: Int)
        val top = ArrayList<Cand>()
        fun offer(c: Cand) {
            val dup = top.indexOfFirst { it.low == c.low }
            if (dup >= 0) {
                if (top[dup].cost <= c.cost) return
                top.removeAt(dup)
            }
            var i = top.size
            while (i > 0 && top[i - 1].cost > c.cost) i--
            if (i >= maxAlternatives + 2) return
            top.add(i, c)
            if (top.size > maxAlternatives + 2) top.removeAt(top.size - 1)
        }

        var typedCost = Float.MAX_VALUE
        var typedIsWord = false
        val worst = { if (top.size < maxAlternatives + 2) Float.MAX_VALUE else top.last().cost }

        fun consider(display: String, low: String, letters: String, rank: Int, isPersonal: Boolean) {
            val lmCost = lm(rank, low, isPersonal)
            val limit = min(worst(), if (typedCost == Float.MAX_VALUE) Float.MAX_VALUE else typedCost + 8f) - lmCost
            if (limit <= 0f && letters != typed) return
            val geo = align(letters, typed, touch, limit.coerceAtLeast(0.5f), r0, r1, r2)
            if (geo == Float.MAX_VALUE) return
            val cost = geo + lmCost
            if (letters == typed) {
                typedIsWord = true
                if (cost < typedCost) typedCost = cost
            }
            offer(Cand(display, low, cost, rank))
        }

        // The typed letters as an unknown word (beaten by itself if real).
        val unknownCost = LM_WEIGHT * ln(UNKNOWN_RANK.toFloat() + LM_OFFSET) + UNKNOWN_PRICE +
            UNKNOWN_PER_LETTER * (m - 3).coerceAtLeast(0)
        typedCost = unknownCost

        // Personal words first so their casing wins.
        for ((low, display) in personalLower) {
            val letters = low.filter { it in 'a'..'z' }
            if (letters.isEmpty() || kotlin.math.abs(letters.length - m) > 2) continue
            val rankIdx = lower.indexOf(low)
            val rank = if (rankIdx >= 0) (ranks?.getOrNull(rankIdx) ?: rankIdx) else PERSONAL_RANK
            consider(display, low, letters, rank, true)
        }
        // A fixed-to word that is in neither list (a name retyped by hand).
        for (low in memory.keys) {
            if (low in personalLower || lower.indexOf(low) >= 0) continue
            val letters = low.filter { it in 'a'..'z' }
            if (letters.isEmpty() || kotlin.math.abs(letters.length - m) > 2) continue
            consider(low, low, letters, PERSONAL_RANK, true)
        }
        // Lengths nearest the typed length first, so the bound tightens early.
        for (dl in intArrayOf(0, -1, 1, -2, 2)) {
            val n = m + dl
            if (n < 1 || n >= byLength.size) continue
            for (i in byLength[n]) {
                val low = lower[i]
                if (low in personalLower) continue
                val rank = ranks?.getOrNull(i) ?: i
                consider(words[i], low, lettersOf[i], rank, false)
            }
        }

        val unknownWins = !typedIsWord
        val bestCand = top.firstOrNull()
        val typedDisplay = typed
        if (bestCand == null || (unknownWins && bestCand.cost >= typedCost)) {
            val alts = listOf(typedDisplay) + top.map { it.display }.filter { it.lowercase() != typed }
            return Result(typedDisplay, false, 0f, 0f, UNKNOWN_RANK, typedIsWord, alts.take(maxAlternatives), typed)
        }
        val margin = typedCost - bestCand.cost
        val second = top.getOrNull(1)?.cost
        val rivalCost = if (unknownWins) min(second ?: Float.MAX_VALUE, typedCost) else (second ?: Float.MAX_VALUE)
        val lead = if (rivalCost == Float.MAX_VALUE) 99f else rivalCost - bestCand.cost
        val alts = ArrayList<String>()
        for (c in top) alts.add(c.display)
        if (unknownWins && alts.none { it.lowercase() == typed }) {
            // The unknown typed word slots in where its cost puts it.
            val at = top.indexOfFirst { it.cost > typedCost }.let { if (it < 0) alts.size else it }
            alts.add(at, typedDisplay)
        }
        return Result(
            bestCand.display, bestCand.low != typed, margin, lead,
            bestCand.rank, typedIsWord, alts.take(maxAlternatives), typed
        )
    }

    /** Price of tap [row] being an extra tap between letters [a] and [b] (-1 = none). */
    private fun insertCost(row: FloatArray, a: Int, b: Int): Float {
        var near = Float.MAX_VALUE
        if (a >= 0) near = row[a]
        if (b >= 0 && row[b] < near) near = row[b]
        if (near == Float.MAX_VALUE) return INSERT_COST
        return min(INSERT_COST, INSERT_NEAR_COST + INSERT_NEAR_SCALE * near.coerceAtLeast(0f))
    }

    /**
     * Cheapest alignment of the word's [letters] to the taps (whose
     * typed letters are [typed]): match, missed letter, extra tap,
     * swapped pair. Returns Float.MAX_VALUE once every cell of two
     * consecutive rows exceeds [limit].
     */
    private fun align(
        letters: String, typed: String, touch: Array<FloatArray>, limit: Float,
        s0: FloatArray, s1: FloatArray, s2: FloatArray
    ): Float {
        val n = letters.length
        val m = typed.length
        var prev2 = s0; var prev = s1; var cur = s2
        // Row i = letters consumed, column j = taps consumed.
        prev[0] = 0f
        val first = if (n > 0) letters[0] - 'a' else -1
        for (j in 1..m) {
            val rep = j > 1 && typed[j - 1] == typed[j - 2]
            prev[j] = prev[j - 1] + if (rep) INSERT_REPEAT_COST else insertCost(touch[j - 1], -1, first)
        }
        var prevMin = 0f
        for (i in 1..n) {
            val li = letters[i - 1] - 'a'
            val nextLi = if (i < n) letters[i] - 'a' else -1
            val doubled = i > 1 && letters[i - 1] == letters[i - 2]
            cur[0] = prev[0] + if (doubled) OMIT_DOUBLE_COST else OMIT_COST
            var rowMin = cur[0]
            for (j in 1..m) {
                var v = prev[j - 1] + touch[j - 1][li]
                // Letter i has no tap.
                val omit = prev[j] + if (doubled) OMIT_DOUBLE_COST else OMIT_COST
                if (omit < v) v = omit
                // Tap j has no letter.
                val rep = j > 1 && typed[j - 1] == typed[j - 2]
                val ins = cur[j - 1] + if (rep) INSERT_REPEAT_COST else insertCost(touch[j - 1], li, nextLi)
                if (ins < v) v = ins
                // Letters i-1, i typed as taps j, j-1.
                if (i > 1 && j > 1) {
                    val lp = letters[i - 2] - 'a'
                    val sw = prev2[j - 2] + touch[j - 2][li] + touch[j - 1][lp] + TRANSPOSE_COST
                    if (sw < v) v = sw
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit && prevMin > limit) return Float.MAX_VALUE
            prevMin = rowMin
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }
}
