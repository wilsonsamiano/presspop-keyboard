package com.wilson.presspopkeyboard

import kotlin.math.abs
import kotlin.math.min

/**
 * Learns where this user's thumbs actually land on each key (Dec 2026).
 *
 * Plain Kotlin, no Android types: PressPopIME saves it with
 * [toString] / [fromString] in its preferences.
 *
 * Most people hit a little below and to one side of each key's centre,
 * and by a different amount on each side of the keyboard. Every word
 * that ends up in the text without being undone tells us, for each of
 * its letters, where the finger landed for that key. The model keeps a
 * running average offset per key (and one for the whole keyboard, which
 * a key leans on until it has its own data), and TapDecoder measures
 * taps against those learned centres instead of the drawn ones.
 *
 * It never moves what a tap types on screen (a tap inside a key still
 * types that key, Wilson's Nov 2 rule); it only changes how strongly
 * an edge tap counts as evidence when the word is checked at Space.
 */
class TouchModel {

    data class Pt(val x: Float, val y: Float)
    data class Tap(val x: Float, val y: Float)

    // Offsets in key units (x: key pitch, y: row pitch).
    private val sumX = FloatArray(26)
    private val sumY = FloatArray(26)
    private val count = FloatArray(26)
    private var gX = 0f
    private var gY = 0f
    private var gN = 0f

    /** Shifted key centres (pixels) for the decoder. */
    fun adjustedCenters(keys: Map<Char, Pt>, keyW: Float, keyH: Float): Map<Char, Pt> {
        val out = HashMap<Char, Pt>(keys.size * 2)
        val gx = if (gN > 0f) gX / gN else 0f
        val gy = if (gN > 0f) gY / gN else 0f
        // The whole-keyboard offset counts only once it has some data.
        val gw = min(1f, gN / GLOBAL_TRUST)
        for ((c, p) in keys) {
            val i = c.lowercaseChar() - 'a'
            if (i !in 0..25) { out[c] = p; continue }
            val n = count[i]
            val ox = (sumX[i] + KEY_PRIOR * gx * gw) / (n + KEY_PRIOR)
            val oy = (sumY[i] + KEY_PRIOR * gy * gw) / (n + KEY_PRIOR)
            out[c] = Pt(
                p.x + ox.coerceIn(-MAX_SHIFT, MAX_SHIFT) * keyW,
                p.y + oy.coerceIn(-MAX_SHIFT, MAX_SHIFT) * keyH
            )
        }
        return out
    }

    /**
     * Learn from one committed word: [taps] are where each tap landed
     * (pixels), [word] the word that ended up in the text. Only used
     * when every letter has exactly one tap; a tap far from its letter
     * (a slip, not an aim) is skipped.
     */
    fun learn(taps: List<Tap>, word: String, keys: Map<Char, Pt>, keyW: Float, keyH: Float) {
        val letters = word.lowercase().filter { it in 'a'..'z' }
        if (letters.length != taps.size || letters.length < 2 || keyW <= 0f || keyH <= 0f) return
        val dxs = FloatArray(letters.length)
        val dys = FloatArray(letters.length)
        for ((t, c) in letters.withIndex()) {
            val p = keys[c] ?: return
            dxs[t] = (taps[t].x - p.x) / keyW
            dys[t] = (taps[t].y - p.y) / keyH
        }
        // More than one wild tap means the taps do not line up with
        // the word (it was edited, or decoded from slips): learn nothing.
        val wild = letters.indices.count { abs(dxs[it]) > MAX_SAMPLE || abs(dys[it]) > MAX_SAMPLE }
        if (wild > 1) return
        for ((t, c) in letters.withIndex()) {
            if (abs(dxs[t]) > MAX_SAMPLE || abs(dys[t]) > MAX_SAMPLE) continue
            val i = c - 'a'
            add(i, dxs[t], dys[t])
        }
    }

    private fun add(i: Int, dx: Float, dy: Float) {
        // Running averages that keep adapting: past MAX_COUNT samples
        // older evidence fades, so a new case or grip is picked up.
        if (count[i] >= MAX_COUNT) {
            val k = (MAX_COUNT - 1f) / MAX_COUNT
            sumX[i] *= k; sumY[i] *= k; count[i] *= k
        }
        sumX[i] += dx; sumY[i] += dy; count[i] += 1f
        if (gN >= GLOBAL_MAX) {
            val k = (GLOBAL_MAX - 1f) / GLOBAL_MAX
            gX *= k; gY *= k; gN *= k
        }
        gX += dx; gY += dy; gN += 1f
    }

    /** Taps learned so far (for the settings screen / debug line). */
    val samples: Int get() = gN.toInt()

    fun clear() {
        sumX.fill(0f); sumY.fill(0f); count.fill(0f)
        gX = 0f; gY = 0f; gN = 0f
    }

    override fun toString(): String {
        val sb = StringBuilder("v1;")
        sb.append(f(gX)).append(',').append(f(gY)).append(',').append(f(gN))
        for (i in 0 until 26) {
            if (count[i] <= 0f) continue
            sb.append(';').append('a' + i).append(':')
                .append(f(sumX[i])).append(',').append(f(sumY[i])).append(',').append(f(count[i]))
        }
        return sb.toString()
    }

    private fun f(v: Float): String = String.format(java.util.Locale.US, "%.3f", v)

    companion object {
        private const val KEY_PRIOR = 12f      // samples before a key trusts its own average
        private const val GLOBAL_TRUST = 30f   // samples before the keyboard-wide offset counts fully
        private const val MAX_SHIFT = 0.45f    // never move a centre more than this (key units)
        private const val MAX_SAMPLE = 0.75f   // a tap farther than this from its letter is a slip
        private const val MAX_COUNT = 250f
        private const val GLOBAL_MAX = 1500f

        /** Restores a saved model; a damaged or old string gives an empty one. */
        fun fromString(s: String?): TouchModel {
            val m = TouchModel()
            if (s.isNullOrEmpty() || !s.startsWith("v1;")) return m
            try {
                val parts = s.split(';')
                val g = parts[1].split(',')
                m.gX = g[0].toFloat(); m.gY = g[1].toFloat(); m.gN = g[2].toFloat()
                for (p in parts.drop(2)) {
                    val c = p[0] - 'a'
                    if (c !in 0..25 || p.length < 3 || p[1] != ':') continue
                    val v = p.substring(2).split(',')
                    m.sumX[c] = v[0].toFloat(); m.sumY[c] = v[1].toFloat(); m.count[c] = v[2].toFloat()
                }
            } catch (e: Exception) {
                return TouchModel()
            }
            return m
        }
    }
}
