package com.wilson.presspopkeyboard

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Learn from fixes (Dec 17, 2026, Wilson: "Build all 3").
 *
 * When a swiped or tapped word comes out wrong and the user fixes it
 * (backspaces it and swipes or types the word again, taps the swipe's
 * other choice in the strip, or picks the word on the recent misses
 * screen), the keyboard remembers that exact swipe shape, or that exact
 * run of keys, for the word that was meant. The next swipe that closely
 * follows a remembered shape, or the next time the same keys are tapped,
 * that word gets a bonus.
 *
 * Caps so one slip cannot take over:
 *  - the bonus has a ceiling ([SwipeMemory.MAX_BONUS], [TapMemory.MAX_BONUS])
 *    and only applies to swipes that lie close to a remembered shape;
 *  - one remembered shape gives only part of the bonus, two give all of it;
 *  - a fix only counts when the meant word could have come from that
 *    swipe or those taps (same first and last keys, near the same length);
 *  - each word keeps its newest few shapes, and the memory keeps the
 *    words fixed most recently, so old slips fall away.
 *
 * Plain Kotlin, no Android types, so the harness can test it. Saved in
 * the app's own storage on this device; never sent anywhere. "Clear all
 * personal" and the clear button on the misses screen wipe it.
 */
class SwipeMemory(
    /** Largest cost taken off, in the decoder's units. */
    val maxBonus: Float = MAX_BONUS,
    /** Share of the bonus a word gets from one shape alone. */
    val oneShape: Float = ONE_SHAPE
) {

    /** A point in key units from the top-left letter key (as in [TypingLog]). */
    data class Pt(val x: Float, val y: Float)

    private class Entry(val word: String) {
        val shapes = ArrayDeque<FloatArray>()
        var used = 0L
    }

    private val entries = HashMap<String, Entry>()
    private var clock = 0L

    val size: Int get() = entries.size
    fun shapeCount(word: String): Int = entries[word.lowercase()]?.shapes?.size ?: 0
    fun words(): Set<String> = entries.keys.toSet()

    /** Remember [path] as a swipe of [word]. False if it was not taken. */
    fun learn(word: String, path: List<Pt>, replaceNear: Boolean = true): Boolean {
        val w = word.lowercase()
        if (!TypingLog.isPlainWord(w) || w.length < 2 || path.size < 2) return false
        val shape = resample(path)
        if (replaceNear) {
            // This shape means [w], so a shape another word learned from a
            // swipe just like it (an earlier slip) no longer counts.
            for (o in entries.values) {
                if (o.word == w) continue
                val r = radiusFor(o)
                o.shapes.removeAll { meanDist(shape, it) < r * 0.5f }
            }
            entries.values.removeAll { it.shapes.isEmpty() }
        }
        val e = entries.getOrPut(w) { Entry(w) }
        e.shapes.addLast(shape)
        while (e.shapes.size > MAX_SHAPES) e.shapes.removeFirst()
        e.used = ++clock
        if (entries.size > MAX_WORDS) {
            val oldest = entries.values.minByOrNull { it.used }
            if (oldest != null) entries.remove(oldest.word)
        }
        return true
    }

    fun forget(word: String) { entries.remove(word.lowercase()) }
    fun clear() { entries.clear() }

    /**
     * Words whose remembered shapes lie close to [path], each with the
     * cost to take off its score (0..[MAX_BONUS]).
     */
    fun bonuses(path: List<Pt>): Map<String, Float> {
        if (entries.isEmpty() || path.size < 2) return emptyMap()
        val g = resample(path)
        val out = HashMap<String, Float>()
        for (e in entries.values) {
            var best = Float.MAX_VALUE
            var near = 0
            // Longer swipes wander more, so the "same shape" radius grows
            // with the remembered swipe's length (measured Dec 17, 2026:
            // two swipes of "row" lie about 0.3 keys apart, of
            // "parentheses" about 0.7; "row" vs "ride" about 0.9).
            val r = radiusFor(e)
            for (s in e.shapes) {
                val d = meanDist(g, s)
                if (d < best) best = d
                if (d < r) near++
            }
            if (best >= r) continue
            val strength = if (near >= 2) 1f else oneShape
            if (strength <= 0f) continue
            // Full bonus within half the radius, then down to none at it.
            val fall = ((r - best) / (r * 0.5f)).coerceIn(0f, 1f)
            out[e.word] = maxBonus * strength * fall
        }
        return out
    }

    private fun radiusFor(e: Entry): Float =
        RADIUS + RADIUS_PER_KEY * (e.shapes.lastOrNull()?.let { shapeLength(it) } ?: 0f)

    override fun toString(): String = buildString {
        for (e in entries.values.sortedBy { it.used }) {
            append(e.word)
            for (s in e.shapes) {
                append('\t')
                for (i in 0 until N) {
                    if (i > 0) append(' ')
                    append(fmt(s[2 * i])).append(',').append(fmt(s[2 * i + 1]))
                }
            }
            append('\n')
        }
    }

    companion object {
        /** Points per stored shape. */
        const val N = 24
        /** Newest shapes kept per word. */
        const val MAX_SHAPES = 4
        /** Words kept, the most recently fixed. */
        const val MAX_WORDS = 400
        /** Mean distance (keys) under which a swipe counts as the same shape... */
        internal var RADIUS = 0.5f
        /** ...plus this much per key of swipe length. */
        internal var RADIUS_PER_KEY = 0.02f
        /** Largest cost taken off for a fix, in the decoder's units (about e^4 in odds). */
        internal var MAX_BONUS = 6f
        /** Share of the bonus a word gets from one fix alone. */
        internal var ONE_SHAPE = 0.6f
        /**
         * Habits: swipes the user kept, from the private typing log. A
         * smaller bonus, and only once two of the user's own swipes of
         * the word look like this one, so a word kept by mistake once
         * counts for nothing.
         */
        internal var HABIT_BONUS = 1.5f
        fun habits() = SwipeMemory(HABIT_BONUS, 0f)

        /**
         * Habits from the private typing log's kept swipes ("s" lines, in
         * [lang]): the newest few of each word, as [habits]. This is how
         * the log feeds the swipe decoder.
         */
        fun habitsFromLog(lines: List<String>, lang: String): SwipeMemory {
            val m = habits()
            for (l in lines) {
                val p = l.split('\t')
                if (p.size != 5 || p[0] != "s" || p[3] != lang) continue
                val path = parsePath(p[4])
                // Kept words can share a shape ("for", "four"): keep both.
                if (path.size >= 2) m.learn(p[1], path, replaceNear = false)
            }
            return m
        }

        fun fromString(text: String, into: SwipeMemory = SwipeMemory()): SwipeMemory {
            val m = into
            for (line in text.lineSequence()) {
                val parts = line.split('\t')
                if (parts.size < 2) continue
                val w = parts[0]
                if (!TypingLog.isPlainWord(w)) continue
                for (p in parts.drop(1)) {
                    val pts = p.split(' ').mapNotNull { xy ->
                        val c = xy.split(',')
                        if (c.size != 2) null else {
                            val x = c[0].toFloatOrNull(); val y = c[1].toFloatOrNull()
                            if (x == null || y == null) null else Pt(x, y)
                        }
                    }
                    if (pts.size == N) m.learn(w, pts, replaceNear = false)
                }
            }
            return m
        }

        /** A swipe sample in pixels to key units from its origin. */
        fun toKeyUnits(path: List<TypingLog.P>, origin: TypingLog.P, keyW: Float, keyH: Float): List<Pt> =
            if (keyW <= 0f || keyH <= 0f) emptyList()
            else path.map { Pt((it.x - origin.x) / keyW, (it.y - origin.y) / keyH) }

        /** A TypingLog line's path ("x,y x,y ...") to points. */
        fun parsePath(s: String): List<Pt> = s.split(' ').mapNotNull { xy ->
            val c = xy.split(',')
            if (c.size != 2) null else {
                val x = c[0].toFloatOrNull(); val y = c[1].toFloatOrNull()
                if (x == null || y == null) null else Pt(x, y)
            }
        }

        // QWERTY letter keys in key units from Q (row offsets 0, 0.5, 1.5).
        private val KEYS: Map<Char, Pt> = buildMap {
            val rows = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val off = floatArrayOf(0f, 0.5f, 1.5f)
            for ((r, row) in rows.withIndex()) for ((c, ch) in row.withIndex()) put(ch, Pt(c + off[r], r.toFloat()))
        }

        /**
         * Could [word] be what a swipe along [path] meant? Its first and
         * last letters must lie near the swipe's start and end, and the
         * word's path must be near the swipe's length. Guards against
         * learning a change of mind ("think" deleted, "believe" typed).
         */
        fun plausible(word: String, path: List<Pt>, keys: Map<Char, Pt> = KEYS): Boolean {
            val letters = word.lowercase().filter { it in 'a'..'z' }
            if (letters.length < 2 || path.size < 2) return false
            val a = keys[letters.first()] ?: return false
            val b = keys[letters.last()] ?: return false
            if (dist(a, path.first()) > END_SLACK || dist(b, path.last()) > END_SLACK) return false
            var tLen = 0f
            for (i in 1 until letters.length) {
                val p = keys[letters[i - 1]] ?: return false
                val q = keys[letters[i]] ?: return false
                tLen += dist(p, q)
            }
            var gLen = 0f
            for (i in 1 until path.size) gLen += dist(path[i - 1], path[i])
            return tLen <= gLen * 2.2f + 1.5f && tLen >= gLen * 0.4f - 1.5f
        }

        private const val END_SLACK = 1.6f

        private fun dist(a: Pt, b: Pt): Float {
            val dx = a.x - b.x; val dy = a.y - b.y
            return sqrt(dx * dx + dy * dy)
        }

        private fun fmt(v: Float): String {
            val r = Math.round(v * 100f) / 100f
            return if (r == 0f) "0" else r.toString().removeSuffix(".0")
        }

        /** [path] resampled to [N] evenly spaced points, as x,y pairs. */
        internal fun resample(path: List<Pt>): FloatArray {
            val out = FloatArray(2 * N)
            var total = 0f
            for (i in 1 until path.size) total += dist(path[i - 1], path[i])
            if (total <= 1e-6f) {
                for (i in 0 until N) { out[2 * i] = path[0].x; out[2 * i + 1] = path[0].y }
                return out
            }
            val step = total / (N - 1)
            var seg = 1
            var segStart = 0f
            for (i in 0 until N) {
                val target = min(total, i * step)
                while (seg < path.size - 1 && segStart + dist(path[seg - 1], path[seg]) < target) {
                    segStart += dist(path[seg - 1], path[seg]); seg++
                }
                val a = path[seg - 1]; val b = path[seg]
                val len = dist(a, b)
                val t = if (len <= 1e-6f) 0f else ((target - segStart) / len).coerceIn(0f, 1f)
                out[2 * i] = a.x + (b.x - a.x) * t
                out[2 * i + 1] = a.y + (b.y - a.y) * t
            }
            return out
        }

        private fun shapeLength(a: FloatArray): Float {
            var s = 0f
            for (i in 1 until N) {
                val dx = a[2 * i] - a[2 * i - 2]; val dy = a[2 * i + 1] - a[2 * i - 1]
                s += sqrt(dx * dx + dy * dy)
            }
            return s
        }

        private fun meanDist(a: FloatArray, b: FloatArray): Float {
            var s = 0f
            for (i in 0 until N) {
                val dx = a[2 * i] - b[2 * i]; val dy = a[2 * i + 1] - b[2 * i + 1]
                s += sqrt(dx * dx + dy * dy)
            }
            return s / N
        }
    }
}

/**
 * Where the fix memories are kept: two small files in the app's own
 * storage on this device. The keyboard and the settings app both read
 * and write them; the keyboard reloads when a file is newer than its copy.
 */
object FixMemoryFiles {
    const val SWIPE_FILE = "swipe_fixes.txt"
    const val TAP_FILE = "tap_fixes.txt"

    fun loadSwipe(dir: java.io.File): SwipeMemory = try {
        val f = java.io.File(dir, SWIPE_FILE)
        if (f.exists()) SwipeMemory.fromString(f.readText()) else SwipeMemory()
    } catch (e: Exception) { SwipeMemory() }

    fun loadTap(dir: java.io.File): TapMemory = try {
        val f = java.io.File(dir, TAP_FILE)
        if (f.exists()) TapMemory.fromString(f.readText()) else TapMemory()
    } catch (e: Exception) { TapMemory() }

    @Synchronized
    fun save(dir: java.io.File, name: String, text: String) {
        try {
            val tmp = java.io.File(dir, "$name.tmp")
            tmp.writeText(text)
            tmp.renameTo(java.io.File(dir, name))
        } catch (e: Exception) {
            // A failed save only loses the newest fix.
        }
    }

    fun clear(dir: java.io.File) {
        java.io.File(dir, SWIPE_FILE).delete()
        java.io.File(dir, TAP_FILE).delete()
    }

    fun stamp(dir: java.io.File): Long =
        java.io.File(dir, SWIPE_FILE).lastModified() + java.io.File(dir, TAP_FILE).lastModified()
}

/**
 * The tap side of learning from fixes: the run of keys tapped ("sucked")
 * and the word it was fixed to ("docked"), with how many times. The next
 * time those same keys are tapped, the meant word gets a bonus in the
 * Space check; it grows with each fix up to [MAX_BONUS]. Keeping those
 * keys as typed later forgets the fix.
 */
class TapMemory {

    private val fixes = LinkedHashMap<String, HashMap<String, Int>>(16, 0.75f, true)

    val size: Int get() = fixes.size

    /** Remember that the keys [typed] were fixed to [meant]. False if not taken. */
    fun learn(typed: String, meant: String): Boolean {
        val t = typed.lowercase()
        val w = meant.lowercase()
        if (t == w) {
            // The keys were kept as typed this time: an earlier fix of
            // these keys no longer holds.
            fixes.remove(t)
            return false
        }
        if (!plain(t) || !plain(w) || t.length < 2 || w.length < 2) return false
        if (!plausible(t, w)) return false
        val m = fixes.getOrPut(t) { HashMap() }
        m[w] = min(MAX_COUNT, (m[w] ?: 0) + 1)
        if (fixes.size > MAX_ENTRIES) fixes.remove(fixes.keys.first())
        return true
    }

    /** Words the keys [typed] were fixed to before, each with the cost to take off. */
    fun bonuses(typed: String): Map<String, Float> {
        val m = fixes[typed.lowercase()] ?: return emptyMap()
        return m.mapValues { (_, n) -> min(MAX_BONUS, FIRST_BONUS + (n - 1) * MORE_BONUS) }
    }

    fun forget(meant: String) {
        val w = meant.lowercase()
        for (m in fixes.values) m.remove(w)
        fixes.entries.removeAll { it.value.isEmpty() }
    }

    fun clear() { fixes.clear() }

    override fun toString(): String = buildString {
        for ((t, m) in fixes) for ((w, n) in m) append(t).append('\t').append(w).append('\t').append(n).append('\n')
    }

    companion object {
        const val MAX_ENTRIES = 300
        const val MAX_COUNT = 5
        // Only the very same run of keys gets this, so it can be strong:
        // "sucked" tapped dead centre needs about 12 to become "docked".
        // Keeping those keys as typed later removes it.
        internal var FIRST_BONUS = 12f
        internal var MORE_BONUS = 2f
        internal var MAX_BONUS = 16f

        fun fromString(text: String): TapMemory {
            val m = TapMemory()
            for (line in text.lineSequence()) {
                val p = line.split('\t')
                if (p.size != 3) continue
                val n = p[2].toIntOrNull() ?: continue
                repeat(n.coerceIn(1, MAX_COUNT)) { m.learn(p[0], p[1]) }
            }
            return m
        }

        private fun plain(s: String) = s.all { it in 'a'..'z' || it == '\'' }

        /**
         * A fix, not a new word: near the same length and sharing most
         * letters in place or next to it ("sucked" -> "docked" yes,
         * "think" -> "believe" no).
         */
        fun plausible(typed: String, meant: String): Boolean {
            if (abs(typed.length - meant.length) > 2) return false
            val d = editDistance(typed, meant)
            return d <= maxOf(1, minOf(typed.length, meant.length) / 2)
        }

        private fun editDistance(a: String, b: String): Int {
            val prev = IntArray(b.length + 1) { it }
            val cur = IntArray(b.length + 1)
            for (i in 1..a.length) {
                cur[0] = i
                for (j in 1..b.length) {
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                }
                System.arraycopy(cur, 0, prev, 0, cur.size)
            }
            return prev[b.length]
        }
    }
}
