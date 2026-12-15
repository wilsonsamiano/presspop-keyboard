package com.wilson.presspopkeyboard

import com.wilson.presspopkeyboard.TapDecoder.Pt
import com.wilson.presspopkeyboard.TapDecoder.Tap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Tap-typing accuracy benchmark (Dec 2026).
 *
 * There is no recorded tap data yet, so this simulates thumbs on a
 * tablet/phone-width QWERTY (PressPop's letter layout: 10 columns,
 * inset middle row, 40dp key pitch, 56dp row pitch, 4dp gaps):
 * - every tap aims at its key's centre with Gaussian scatter (sigma in
 *   key sizes) and lands a little low, the way thumbs do;
 * - now and then a letter is skipped, an extra key is hit, or two
 *   letters come out swapped (fast two-thumb typing);
 * - words are drawn by how often they are used, so common words come
 *   up most, as in real text.
 *
 * "Word accuracy" is how often the word that ends up in the text after
 * Space is the word the user meant. The old pipeline is what code 51
 * plus the Dec 14 fixes do: each tap snaps to a key (plain nearest key,
 * or code 50's predictive touch), then Space applies
 * Dictionary.confidentCorrection in Auto-replace mode. The new pipeline
 * keeps the plain nearest-key letter on screen and lets
 * TapDecoder + TouchModel decide at Space.
 */
class TapAccuracyTest {

    companion object {
        const val W = 40f
        const val H = 56f
        const val GAP = 4f
        val CENTERS: Map<Char, Pt> = buildMap {
            val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f)
            for ((ri, row) in rows.withIndex()) for ((ci, c) in row.first.withIndex()) {
                put(c, Pt((ci + row.second) * W + W / 2f, ri * H + H / 2f))
            }
        }
        // Floors sit below the measured numbers, so a change that makes
        // tapped words less accurate fails the build.
        const val NORMAL_FLOOR = 93.5
        const val MAX_FALSE_FIX_PERCENT = 0.3
        // Names, slang and tech words the dictionary lacks. Typed
        // cleanly, they must mostly be left alone.
        val NOT_IN_DICTIONARY = listOf("samiano", "guinard", "eala", "bodhi", "kaylee", "jaxon", "brayden", "nguyen",
            "colvin", "angelica", "wyd", "lol", "bff", "tmi", "ngl", "istg", "vibes", "texting", "googled", "emailing",
            "zoomed", "rizz", "yeet", "sus", "bruh", "fr", "omarchy", "cachyos", "umbrel", "optiplex", "safepop",
            "courtcut", "grok", "valenzuela", "boracay", "ncoic", "damo", "aft", "pcs", "tdy", "nco", "sgm", "jbsa",
            "lumpia", "adobo", "pancit", "kuya", "lola", "lolo", "tito", "tita", "salamat", "opo", "hehe", "tiktok",
            "insta", "airpods", "chromebook", "kotlin", "github", "gradle", "webview", "subreddit", "doordash",
            "venmo", "zelle", "cashapp", "costco", "starlink", "lhasa", "apso", "kaiden", "nevaeh", "jaylen",
            "deshawn", "tyrese", "marisol", "yesenia")
    }

    @Before
    fun useEnglish() {
        Dictionary.languageCode = "en"
    }

    // ---- key resolution, as KeyboardView does it ----

    internal fun plainNearest(x: Float, y: Float): Char {
        var best = 'a'
        var bestD = Float.MAX_VALUE
        for ((c, p) in CENTERS) {
            val l = p.x - (W - GAP) / 2f; val r = p.x + (W - GAP) / 2f
            val t = p.y - (H - GAP) / 2f; val b = p.y + (H - GAP) / 2f
            val dx = if (x < l) l - x else if (x > r) x - r else 0f
            val dy = if (y < t) t - y else if (y > b) y - b else 0f
            val d = hypot(dx, dy)
            // Ties (a tap in a gap exactly between two keys) go to the
            // nearer centre, as the first-found key in practice.
            if (d < bestD - 1e-4f || (abs(d - bestD) <= 1e-4f &&
                    hypot(x - p.x, y - p.y) < hypot(x - CENTERS.getValue(best).x, y - CENTERS.getValue(best).y))) {
                bestD = d; best = c
            }
        }
        return best
    }

    /** Code 50's predictive touch (KeyboardView.keyForTap), letters only. */
    internal fun predictiveTouch(x: Float, y: Float, prefix: String): Char {
        val nearest = plainNearest(x, y)
        val p = CENTERS.getValue(nearest)
        val fx = abs(x - p.x) / ((W - GAP) / 2f)
        val fy = abs(y - p.y) / ((H - GAP) / 2f)
        if (fx <= 0.6f && fy <= 0.6f) return nearest
        if (prefix.isEmpty()) return nearest
        val prior = Dictionary.nextKeyPrior(prefix) ?: return nearest
        val sx = (W - GAP) * 0.45f
        val sy = H * 0.45f
        var best = nearest
        var bestScore = -1f
        for ((c, kp) in CENTERS) {
            val dx = x - kp.x; val dy = y - kp.y
            if (abs(dx) > (W - GAP) * 1.2f || abs(dy) > H * 1.2f) continue
            val touch = exp(-(dx * dx) / (2f * sx * sx) - (dy * dy) / (2f * sy * sy))
            val score = touch * (0.25f / 27f + 0.75f * (prior[c] ?: 0f))
            if (score > bestScore) { bestScore = score; best = c }
        }
        return best
    }

    // ---- simulated typing ----

    internal class Typist(
        val sigma: Float,       // scatter, key sizes
        val biasX: Float,       // systematic offset, key widths
        val biasY: Float,       // systematic offset, row heights
        val slip: Double        // chance per letter of skip / extra / swap
    )

    internal val NORMAL = Typist(0.21f, 0.04f, 0.12f, 0.012)

    /** Aimed points for [word] (letters it meant, with slips applied). */
    internal fun aimPoints(word: String, ty: Typist, rnd: Random): List<Pt> {
        val letters = ArrayList(word.toList())
        // Motor slips on the letter sequence.
        var i = 0
        val out = ArrayList<Char>()
        while (i < letters.size) {
            val r = rnd.nextDouble()
            when {
                r < ty.slip -> { i++; continue } // skipped
                r < 2 * ty.slip -> { // extra neighbouring key, then the letter
                    val c = letters[i]
                    val p = CENTERS.getValue(c)
                    val nb = CENTERS.entries.filter { it.key != c && hypot(it.value.x - p.x, (it.value.y - p.y) * W / H) <= W * 1.2f }
                    out.add(nb[rnd.nextInt(nb.size)].key)
                    out.add(c)
                }
                r < 3 * ty.slip && i + 1 < letters.size -> { out.add(letters[i + 1]); out.add(letters[i]); i++ }
                else -> out.add(letters[i])
            }
            i++
        }
        if (out.isEmpty()) out.add(word[0])
        return out.map { c ->
            val p = CENTERS.getValue(c)
            Pt(
                p.x + ((ty.biasX + rnd.nextGaussian() * ty.sigma) * W).toFloat(),
                p.y + ((ty.biasY + rnd.nextGaussian() * ty.sigma * 0.8) * H).toFloat()
            )
        }
    }

    internal fun testWords(n: Int, seed: Long): List<String> {
        val (_, lower) = Dictionary.swipeCandidates()
        val pool = lower.take(10000).filter { it.length >= 2 && it.all { c -> c in 'a'..'z' } }
        val weights = DoubleArray(pool.size) { 1.0 / (it + 25) }
        val total = weights.sum()
        val rnd = Random(seed)
        return List(n) {
            var r = rnd.nextDouble() * total
            var k = 0
            while (k < pool.size - 1 && r > weights[k]) { r -= weights[k]; k++ }
            pool[k]
        }
    }

    private fun oldPipeline(points: List<Pt>, predictive: Boolean): String {
        val sb = StringBuilder()
        for (p in points) sb.append(if (predictive) predictiveTouch(p.x, p.y, sb.toString()) else plainNearest(p.x, p.y))
        val literal = sb.toString()
        if (Dictionary.isWord(literal)) return literal
        return Dictionary.confidentCorrection(literal) ?: literal
    }

    private fun newPipeline(points: List<Pt>, model: TouchModel?): String {
        val taps = points.map { Tap(it.x, it.y, plainNearest(it.x, it.y)) }
        val literal = String(CharArray(taps.size) { taps[it].ch })
        val keys = model?.adjustedCenters(CENTERS.mapValues { TouchModel.Pt(it.value.x, it.value.y) }, W, H)
            ?.mapValues { Pt(it.value.x, it.value.y) } ?: CENTERS
        val (words, lower) = Dictionary.swipeCandidates()
        val r = TapDecoder.decode(taps, keys, W, H, words, lower, Dictionary.swipeRanks()) ?: return literal
        val out = if (TapAutocorrect.shouldReplace(r)) r.word.lowercase() else literal
        // Learn from what was committed (the simulated user keeps it).
        model?.learn(taps.map { TouchModel.Tap(it.x, it.y) }, out, CENTERS.mapValues { TouchModel.Pt(it.value.x, it.value.y) }, W, H)
        return out
    }

    private data class Score(val pct: Double, val falseFix: Double, val errors: List<String>)

    private fun run(ty: Typist, n: Int, seed: Long, pipeline: (List<Pt>) -> String): Score {
        val rnd = Random(seed)
        val words = testWords(n, seed)
        var ok = 0
        var cleanTyped = 0
        var falseFix = 0
        val errors = ArrayList<String>()
        for (w in words) {
            val pts = aimPoints(w, ty, rnd)
            val literal = String(CharArray(pts.size) { plainNearest(pts[it].x, pts[it].y) })
            val got = pipeline(pts)
            if (got == w) ok++ else if (errors.size < 25) errors.add("$literal->$got($w)")
            if (literal == w) {
                cleanTyped++
                if (got != w) falseFix++
            }
        }
        return Score(100.0 * ok / n, if (cleanTyped == 0) 0.0 else 100.0 * falseFix / cleanTyped, errors)
    }

    @Test
    fun tapAccuracyBenchmark() {
        val n = 3000
        val typists = listOf(
            "neat" to Typist(0.17f, 0.03f, 0.10f, 0.008),
            "normal" to NORMAL,
            "sloppy" to Typist(0.28f, 0.05f, 0.16f, 0.02)
        )
        var normalNew = 0.0
        var normalFalse = 0.0
        for ((name, ty) in typists) {
            val plain = run(ty, n, 7, { oldPipeline(it, false) })
            val pred = run(ty, n, 7, { oldPipeline(it, true) })
            // Two seeds the decoder was not tuned on (it was tuned on seed 7).
            val fresh = run(ty, n, 21, { newPipeline(it, null) })
            val plain21 = run(ty, n, 21, { oldPipeline(it, false) })
            // A learned touch model: 400 words of warm-up, then the test.
            val model = TouchModel()
            run(ty, 400, 99, { newPipeline(it, model) })
            val learned = run(ty, n, 21, { newPipeline(it, model) })
            println("TAP %-6s seed7: old plain %.1f%% | old predictive %.1f%% || seed21: old plain %.1f%% | new %.1f%% | new + learned offsets %.1f%% (real words wrongly changed: old %.2f%%, new %.2f%%)".format(
                name, plain.pct, pred.pct, plain21.pct, fresh.pct, learned.pct, pred.falseFix, learned.falseFix))
            if (name == "normal") {
                println("  old misses: ${pred.errors}")
                println("  new misses: ${learned.errors}")
                normalNew = learned.pct
                normalFalse = learned.falseFix
            }
        }
        // Words the dictionary lacks, typed cleanly with normal scatter.
        val (words, lower) = Dictionary.swipeCandidates()
        val oov = NOT_IN_DICTIONARY.filter { !Dictionary.isWord(it) }
        val rnd = Random(11)
        var clean = 0; var oldBroke = 0; var newBroke = 0
        repeat(4) { for (w in oov) {
            val pts = aimPoints(w, Typist(NORMAL.sigma, NORMAL.biasX, NORMAL.biasY, 0.0), rnd)
            val taps = pts.map { Tap(it.x, it.y, plainNearest(it.x, it.y)) }
            if (String(CharArray(taps.size) { taps[it].ch }) != w) continue
            clean++
            if (Dictionary.confidentCorrection(w) != null) oldBroke++
            val r = TapDecoder.decode(taps, CENTERS, W, H, words, lower, Dictionary.swipeRanks())
            if (r != null && TapAutocorrect.shouldReplace(r)) newBroke++
        } }
        println("TAP unknown words typed cleanly and changed anyway: old %d / %d, new %d / %d".format(oldBroke, clean, newBroke, clean))
        assertTrue("tap accuracy %.1f%% < %.1f%%".format(normalNew, NORMAL_FLOOR), normalNew >= NORMAL_FLOOR)
        assertTrue("unknown words changed: new $newBroke > old $oldBroke + 3", newBroke <= oldBroke + 3)
        assertTrue("wrongly changed %.2f%% > %.2f%%".format(normalFalse, MAX_FALSE_FIX_PERCENT), normalFalse <= MAX_FALSE_FIX_PERCENT)
    }

    private fun centreTaps(s: String) = s.map { val p = CENTERS.getValue(it); Tap(p.x, p.y, it) }

    private fun decodeCentres(s: String, context: Map<String, Int> = emptyMap()): TapDecoder.Result {
        val (words, lower) = Dictionary.swipeCandidates()
        return TapDecoder.decode(centreTaps(s), CENTERS, W, H, words, lower, Dictionary.swipeRanks(), context = context)!!
    }

    /** Centre taps on a real word are never changed (Wilson's Nov 2 rule). */
    @Test
    fun centreTapsOnRealWordsAreKept() {
        for (w in listOf("the", "form", "from", "their", "there", "on", "in", "of", "if", "were", "its", "ill", "hello", "army", "guard")) {
            val r = decodeCentres(w)
            assertTrue("$w was changed to ${r.word}", !TapAutocorrect.shouldReplace(r))
        }
    }

    /** Classic typos, typed with centre taps, still get fixed at Space. */
    @Test
    fun centreTapTyposAreFixed() {
        for ((typo, want) in listOf("teh" to "the", "adn" to "and", "jsut" to "just", "realy" to "really",
                "tgis" to "this", "recieve" to "receive", "becuase" to "because", "somthing" to "something")) {
            val r = decodeCentres(typo)
            assertEquals(typo, want, r.word)
            assertTrue("$typo -> $want should be applied", TapAutocorrect.shouldReplace(r))
        }
    }

    /** An edge tap between two keys is decided by the word, a centre tap by the finger. */
    @Test
    fun edgeTapsFollowTheWord() {
        val (words, lower) = Dictionary.swipeCandidates()
        // "thks" for "this": the k tap landed on k's left edge, next to j...
        // simpler: "tge" with the g tap on g's top edge, toward t/y -> "the".
        val t = CENTERS.getValue('t'); val g = CENTERS.getValue('g'); val e = CENTERS.getValue('e')
        val edgeTaps = listOf(Tap(t.x, t.y, 't'), Tap(g.x + 0.30f * W, g.y - 0.40f * H, 'g'), Tap(e.x, e.y, 'e'))
        val r = TapDecoder.decode(edgeTaps, CENTERS, W, H, words, lower, Dictionary.swipeRanks())!!
        assertEquals("the", r.word)
        assertTrue(TapAutocorrect.shouldReplace(r))
    }

    /** Unknown names and slang typed cleanly are left alone. */
    @Test
    fun unknownWordsTypedCleanlyStay() {
        for (w in listOf("guinard", "samiano", "wyd", "lol", "vibes", "texting", "bliss")) {
            val r = decodeCentres(w)
            assertTrue("$w was changed to ${r.word}", !TapAutocorrect.shouldReplace(r) || r.word.lowercase() == w)
        }
    }

    @Test
    fun touchModelLearnsAConsistentOffset() {
        val m = TouchModel()
        val keys = CENTERS.mapValues { TouchModel.Pt(it.value.x, it.value.y) }
        val rnd = Random(3)
        repeat(300) {
            val w = listOf("the", "and", "you", "that", "with", "have", "this", "for", "not", "are")[rnd.nextInt(10)]
            val taps = w.map { c -> val p = keys.getValue(c); TouchModel.Tap(p.x + 0.1f * W, p.y + 0.25f * H) }
            m.learn(taps, w, keys, W, H)
        }
        val adj = m.adjustedCenters(keys, W, H)
        val e = adj.getValue('e'); val e0 = keys.getValue('e')
        assertTrue("x offset learned", abs((e.x - e0.x) / W - 0.1f) < 0.04f)
        assertTrue("y offset learned", abs((e.y - e0.y) / H - 0.25f) < 0.06f)
        // Round-trips through its saved form.
        val back = TouchModel.fromString(m.toString())
        assertEquals(m.toString(), back.toString())
    }
}
