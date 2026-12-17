package com.wilson.presspopkeyboard

import java.io.File
import kotlin.random.Random

/**
 * Private typing log and "Export my swipe data" (Dec 2026, Wilson's
 * picks: "Build 1, 2, 4 and 5" and "Start with export").
 *
 * Plain Kotlin, no Android types, so the harness can test it.
 *
 * The log is OFF until the user turns it on in the app. When on, every
 * word typed in an ordinary text field adds one line to a private file
 * in the app's own storage on this device:
 *
 *   t <tab> word <tab> x,y x,y ...                  (a tapped word)
 *   s <tab> word <tab> size <tab> lang <tab> x,y ... (a swiped word)
 *
 * Points are in key units (one key across, one row down) measured from
 * the top-left letter key, so the log does not depend on the device's
 * screen size. No time stamps, no field or app names, no device IDs.
 * Password, email, web address, phone, number, name and address fields
 * are never logged, nor anything typed in Incognito. "Clear all
 * personal" deletes the file.
 *
 * Nothing here touches the network. The log stays on the device; the
 * only way anything leaves is [swipeExport], which the user previews
 * and shares themselves from the Android share sheet.
 */
object TypingLog {

    const val FILE_NAME = "typing_log.txt"

    /** The log keeps the newest lines up to this many. */
    const val MAX_LINES = 20000

    /** Swipe paths are thinned to at most this many points. */
    const val MAX_PATH_POINTS = 48

    data class P(val x: Float, val y: Float)

    fun file(dir: File) = File(dir, FILE_NAME)

    /** Letters-only words worth logging (no digits, marks or spaces). */
    fun isPlainWord(word: String): Boolean =
        word.length in 1..40 && word.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' }

    private fun fmt(v: Float): String {
        val r = Math.round(v * 100f) / 100f
        return if (r == 0f) "0" else r.toString().removeSuffix(".0")
    }

    /** [points] in pixels to "x,y x,y" in key units from [origin]. */
    fun normalize(points: List<P>, origin: P, keyW: Float, keyH: Float, max: Int = Int.MAX_VALUE): String {
        if (keyW <= 0f || keyH <= 0f) return ""
        val src = if (points.size <= max) points else {
            // Even thinning, always keeping the first and last point.
            val step = (points.size - 1).toFloat() / (max - 1)
            (0 until max).map { points[Math.round(it * step).coerceIn(0, points.size - 1)] }
        }
        return src.joinToString(" ") { "${fmt((it.x - origin.x) / keyW)},${fmt((it.y - origin.y) / keyH)}" }
    }

    /** The top-left letter key: the smallest x and y of the key centres. */
    fun origin(keys: Collection<P>): P = P(keys.minOf { it.x }, keys.minOf { it.y })

    fun tapLine(word: String, taps: List<P>, origin: P, keyW: Float, keyH: Float): String? {
        if (!isPlainWord(word) || taps.size != word.length) return null
        val pts = normalize(taps, origin, keyW, keyH)
        if (pts.isEmpty()) return null
        return "t\t${word.lowercase()}\t$pts"
    }

    fun swipeLine(word: String, path: List<P>, origin: P, keyW: Float, keyH: Float, size: String, lang: String): String? {
        if (!isPlainWord(word) || path.size < 2) return null
        val pts = normalize(path, origin, keyW, keyH, MAX_PATH_POINTS)
        if (pts.isEmpty()) return null
        return "s\t${word.lowercase()}\t${clean(size)}\t${clean(lang)}\t$pts"
    }

    private fun clean(s: String) = s.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "full" }

    /** Adds one line, trimming the file to the newest [MAX_LINES] now and then. */
    @Synchronized
    fun append(dir: File, line: String) {
        val f = file(dir)
        f.appendText(line.replace('\n', ' ') + "\n")
        // About 60 bytes a line: trim once the file is well past the cap.
        if (f.length() > MAX_LINES * 90L) {
            val lines = f.readLines()
            if (lines.size > MAX_LINES) f.writeText(lines.takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
        }
    }

    @Synchronized
    fun clear(dir: File) {
        file(dir).delete()
    }

    fun lines(dir: File): List<String> {
        val f = file(dir)
        return if (f.exists()) f.readLines() else emptyList()
    }

    /** How many tapped and swiped words the log holds. */
    fun counts(lines: List<String>): Pair<Int, Int> =
        lines.count { it.startsWith("t\t") } to lines.count { it.startsWith("s\t") }

    /**
     * The swipe-data export. Only swiped words, only words for which
     * [isDictionaryWord] is true (the built-in proper-English list, not
     * personal words, names or anything with special casing), each as
     * its normalized path. Lines are shuffled so the file holds no word
     * order and no sentences, and duplicates of one exact line are kept
     * once.
     */
    fun swipeExport(lines: List<String>, isDictionaryWord: (String) -> Boolean, rnd: Random = Random.Default): List<String> {
        val out = LinkedHashSet<String>()
        for (l in lines) {
            val parts = l.split('\t')
            if (parts.size != 5 || parts[0] != "s") continue
            val word = parts[1]
            if (!isPlainWord(word) || word.length < 2 || !isDictionaryWord(word)) continue
            if (!parts[4].matches(Regex("^-?[0-9.]+,-?[0-9.]+( -?[0-9.]+,-?[0-9.]+)*$"))) continue
            out.add("$word\t${parts[2]}\t${parts[3]}\t${parts[4]}")
        }
        return out.toMutableList().also { it.shuffle(rnd) }
    }

    /**
     * The typing-log export for tuning (Dec 17, 2026, Wilson: "Can number
     * two report back to us and help improve our keyboard?"). Tapped and
     * swiped words from the log plus the fixes from the recent misses
     * list ([fixLines], from [RecentMisses.exportLines]), only for words
     * that pass [isShareable] (the built-in dictionary, not personal
     * words or names). Shuffled, so the file holds no sentences or word
     * order. The user shares it from the share sheet; nothing is sent
     * on its own.
     */
    fun tuningExport(lines: List<String>, fixLines: List<String>, isShareable: (String) -> Boolean,
                     rnd: Random = Random.Default): List<String> {
        val point = Regex("^-?[0-9.]+,-?[0-9.]+( -?[0-9.]+,-?[0-9.]+)*$")
        val out = LinkedHashSet<String>()
        for (l in lines) {
            val p = l.split('\t')
            when {
                p.size == 3 && p[0] == "t" && isPlainWord(p[1]) && p[1].length >= 2 &&
                    isShareable(p[1]) && p[2].matches(point) -> out.add(l)
                p.size == 5 && p[0] == "s" && isPlainWord(p[1]) && p[1].length >= 2 &&
                    isShareable(p[1]) && p[4].matches(point) -> out.add(l)
            }
        }
        out.addAll(fixLines)
        return out.toMutableList().also { it.shuffle(rnd) }
    }

    fun tuningExportText(rows: List<String>): String = buildString {
        append("# SafePop typing log export, for tuning\n")
        append("# t <tab> word <tab> where each letter was tapped\n")
        append("# s <tab> word <tab> keyboard size <tab> language <tab> swipe path\n")
        append("# f <tab> s|t <tab> word shown <tab> word meant <tab> swipe path or keys tapped\n")
        append("# Points are in key units from the top-left letter key (1.0 = one key across\n")
        append("# or one row down). Dictionary words only, shuffled. No names, numbers,\n")
        append("# passwords, sentences, word order, times, app names or device IDs.\n")
        for (r in rows) append(r).append('\n')
    }

    /** The whole export file: a plain header, then one swipe a line. */
    fun exportText(rows: List<String>): String = buildString {
        append("# SafePop swipe data export\n")
        append("# Each line: word, keyboard size, language, then the swipe path.\n")
        append("# Path points are in key units from the top-left letter key\n")
        append("# (1.0 = one key across or one row down).\n")
        append("# Only dictionary words. No names, numbers, passwords, sentences,\n")
        append("# word order, times, app names or device IDs.\n")
        for (r in rows) append(r).append('\n')
    }
}
