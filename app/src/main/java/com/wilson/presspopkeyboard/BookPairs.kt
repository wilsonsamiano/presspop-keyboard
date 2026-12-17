package com.wilson.presspopkeyboard

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Compact table of word pairs from Google Books (Dec 17, 2026): for each
 * dictionary word, the words that follow it more often than chance, with
 * P(next | word). About 1.7 million pairs, so it is held as plain arrays
 * (a 2-byte word number and a 1-byte probability per pair, about 5 MB
 * of memory) rather than maps of maps, which would need hundreds of MB
 * on the tablet/device.
 *
 * Probabilities are kept as a log scale in one byte: 1 part per million
 * to 1, in steps of about 5%, which is finer than the word-pair checks
 * can tell apart.
 *
 * Two file formats:
 *  - assets/books_pairs.bin, read by [read] (built from the text form by
 *    tools/books_pairs_to_bin.py), which loads in a fraction of a second;
 *  - the text form, one line per word, "word|next:p,next:p,..." with p
 *    in ten-thousandths, or in millionths when the file has a
 *    "# units: ppm" line, read by [parse] (used by tests).
 * The special words _START_ and _END_ stand for the start and end of a
 * sentence.
 */
class BookPairs private constructor(
    private val ids: HashMap<String, Int>,
    private val words: Array<String>,
    // Per word: the next words' numbers sorted, and their probabilities.
    private val nextIds: Array<ShortArray?>,
    private val nextQ: Array<ByteArray?>
) {
    val size: Int get() = nextIds.count { it != null }

    /** P(next | prev), 0 when the pair is not in the table. */
    fun prob(prev: String, next: String): Float {
        val a = ids[prev] ?: return 0f
        val b = ids[next] ?: return 0f
        val row = nextIds[a] ?: return 0f
        val i = row.binarySearch(b.toShort())
        return if (i >= 0) P[nextQ[a]!![i].toInt() and 0xff] else 0f
    }

    fun has(prev: String): Boolean = ids[prev]?.let { nextIds[it] != null } == true

    /** Every next word after [prev] with its probability. */
    fun row(prev: String): Map<String, Float>? {
        val a = ids[prev] ?: return null
        val row = nextIds[a] ?: return null
        val q = nextQ[a]!!
        val out = HashMap<String, Float>(row.size * 2)
        for (i in row.indices) out[words[row[i].toInt()]] = P[q[i].toInt() and 0xff]
        return out
    }

    /** The [keep] most likely next words after [prev], most likely first
     * (the sentence markers left out). */
    fun top(prev: String, keep: Int): List<String> {
        val a = ids[prev] ?: return emptyList()
        val row = nextIds[a] ?: return emptyList()
        val q = nextQ[a]!!
        return row.indices
            .filter { words[row[it].toInt()].let { w -> w != START && w != END } }
            .sortedWith(compareByDescending<Int> { q[it].toInt() and 0xff }.thenBy { words[row[it].toInt()] })
            .take(keep).map { words[row[it].toInt()] }
    }

    companion object {
        const val START = "_START_"
        const val END = "_END_"

        /** Probability for each stored byte: 10^(q / STEPS - 6). */
        private const val STEPS = 42.5f
        private val P = FloatArray(256) { if (it == 0) 0f else 10f.pow(it / STEPS - 6f) }

        /** The byte for probability [p] (0 < p <= 1). */
        fun quantize(p: Float): Int =
            if (p <= 0f) 0 else ((log10(p) + 6f) * STEPS).roundToInt().coerceIn(1, 255)

        /** Reads the text form. */
        fun parse(lines: Sequence<String>): BookPairs? {
            val ids = HashMap<String, Int>(40_000)
            val words = ArrayList<String>(40_000)
            fun id(w: String): Int = ids.getOrPut(w) { words.add(w); words.size - 1 }
            var scale = 1f / 10000f
            val rows = HashMap<Int, Pair<IntArray, IntArray>>(40_000)
            for (line in lines) {
                if (line.startsWith("#")) {
                    if (line.contains("units: ppm")) scale = 1f / 1_000_000f
                    continue
                }
                val bar = line.indexOf('|')
                if (bar <= 0) continue
                val prev = id(line.substring(0, bar))
                val items = line.substring(bar + 1).split(',')
                val tmpIds = IntArray(items.size)
                val tmpQ = IntArray(items.size)
                var n = 0
                for (item in items) {
                    val colon = item.lastIndexOf(':')
                    if (colon <= 0) continue
                    val v = item.substring(colon + 1).toIntOrNull() ?: continue
                    if (v <= 0) continue
                    tmpIds[n] = id(item.substring(0, colon))
                    tmpQ[n] = quantize(v * scale)
                    n++
                }
                if (n > 0) rows[prev] = tmpIds.copyOf(n) to tmpQ.copyOf(n)
            }
            if (rows.isEmpty() || words.size > Short.MAX_VALUE) return null
            val nextIds = arrayOfNulls<ShortArray>(words.size)
            val nextQ = arrayOfNulls<ByteArray>(words.size)
            for ((k, v) in rows) {
                val order = v.first.indices.sortedBy { v.first[it] }
                nextIds[k] = ShortArray(order.size) { v.first[order[it]].toShort() }
                nextQ[k] = ByteArray(order.size) { v.second[order[it]].toByte() }
            }
            return BookPairs(ids, words.toTypedArray(), nextIds, nextQ)
        }

        /**
         * Reads books_pairs.bin: "BKP1", the word count, the words as
         * one UTF-8 block separated by newlines, the row count, then per
         * row the word's number, its pair count and, per pair, the next
         * word's number (2 bytes, ascending) and its probability byte.
         * Numbers are big-endian. Returns null on any other content.
         */
        fun read(input: InputStream): BookPairs? {
            val d = DataInputStream(input.buffered(1 shl 16))
            val magic = ByteArray(4).also { d.readFully(it) }
            if (String(magic, Charsets.US_ASCII) != "BKP1") return null
            val nWords = d.readInt()
            if (nWords <= 0 || nWords > Short.MAX_VALUE) return null
            val bytes = ByteArray(d.readInt()).also { d.readFully(it) }
            val words = String(bytes, Charsets.UTF_8).split('\n').toTypedArray()
            if (words.size != nWords) return null
            val ids = HashMap<String, Int>(nWords * 2)
            for ((i, w) in words.withIndex()) ids[w] = i
            val nextIds = arrayOfNulls<ShortArray>(nWords)
            val nextQ = arrayOfNulls<ByteArray>(nWords)
            val nRows = d.readInt()
            repeat(nRows) {
                val prev = d.readUnsignedShort()
                val n = d.readUnsignedShort()
                if (prev >= nWords) return null
                val rowIds = ShortArray(n)
                val rowQ = ByteArray(n)
                for (i in 0 until n) {
                    val id = d.readUnsignedShort()
                    if (id >= nWords) return null
                    rowIds[i] = id.toShort()
                    rowQ[i] = d.readByte()
                }
                nextIds[prev] = rowIds
                nextQ[prev] = rowQ
            }
            return BookPairs(ids, words, nextIds, nextQ)
        }
    }
}
