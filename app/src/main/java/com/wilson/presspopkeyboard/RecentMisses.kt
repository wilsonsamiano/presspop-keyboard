package com.wilson.presspopkeyboard

import java.io.File

/**
 * Recent misses (Dec 17, 2026, Wilson: "Build all 3"). A short list of
 * words that came out wrong, or may have: words the user fixed by
 * deleting and swiping or typing again, and swipes where the runner-up
 * was nearly as likely. The settings app shows the list; tapping the word
 * that was meant teaches the keyboard that swipe shape or those keys
 * (see [SwipeMemory], [TapMemory]).
 *
 * Plain Kotlin, no Android types. Kept in a private file on this device,
 * newest [MAX] entries only. Never written for password fields or in
 * Incognito (the keyboard checks before calling [add]). Nothing here
 * touches the network.
 */
object RecentMisses {

    const val FILE_NAME = "recent_misses.txt"
    const val MAX = 50

    /** Score gap under which a swipe's runner-up counts as a likely miss. */
    internal var CLOSE_GAP = 0.6f

    /**
     * [kind] 's' (swiped) or 't' (tapped). [shown] is what the keyboard
     * typed, [meant] the word the user fixed it to (null until known),
     * [choices] the keyboard's other guesses, [data] the swipe path in
     * key units ("x,y x,y ...") or, for taps, the keys pressed.
     */
    data class Miss(
        val kind: Char,
        val shown: String,
        val meant: String?,
        val choices: List<String>,
        val data: String
    )

    fun file(dir: File) = File(dir, FILE_NAME)

    fun format(m: Miss): String =
        "${m.kind}\t${m.shown}\t${m.meant ?: "-"}\t${m.choices.joinToString(",")}\t${m.data}"

    fun parse(line: String): Miss? {
        val p = line.split('\t')
        if (p.size != 5 || p[0].length != 1 || p[0][0] !in "st") return null
        if (!TypingLog.isPlainWord(p[1])) return null
        val meant = p[2].takeIf { it != "-" && TypingLog.isPlainWord(it) }
        val choices = p[3].split(',').filter { TypingLog.isPlainWord(it) }
        return Miss(p[0][0], p[1], meant, choices, p[4])
    }

    /** Newest first. */
    fun list(dir: File): List<Miss> {
        val f = file(dir)
        if (!f.exists()) return emptyList()
        return try { f.readLines().mapNotNull { parse(it) }.asReversed() } catch (e: Exception) { emptyList() }
    }

    @Synchronized
    fun add(dir: File, m: Miss) {
        if (!TypingLog.isPlainWord(m.shown)) return
        try {
            val old = if (file(dir).exists()) file(dir).readLines().filter { parse(it) != null } else emptyList()
            // A newer entry for the same swipe or keys replaces the older one.
            val kept = old.filter { l -> parse(l)?.let { it.kind == m.kind && it.data == m.data } != true }
            val all = (kept + format(m)).takeLast(MAX)
            file(dir).writeText(all.joinToString("\n", postfix = "\n"))
        } catch (e: Exception) {
            // The list is a help, not a must; a failed write is skipped.
        }
    }

    /** Marks the entry at [indexNewestFirst] as meaning [meant]. */
    @Synchronized
    fun resolve(dir: File, indexNewestFirst: Int, meant: String) {
        val items = list(dir).toMutableList()
        if (indexNewestFirst !in items.indices || !TypingLog.isPlainWord(meant)) return
        items[indexNewestFirst] = items[indexNewestFirst].copy(meant = meant.lowercase())
        try {
            file(dir).writeText(items.asReversed().joinToString("\n", postfix = "\n") { format(it) })
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun clear(dir: File) { file(dir).delete() }

    /** A swipe whose runner-up was nearly as likely as the word typed. */
    fun likelyWrong(results: List<SwipeDecoder.Result>): Boolean {
        if (results.size < 2) return false
        val a = results[0]
        val b = results.drop(1).firstOrNull { it.word.lowercase() != a.word.lowercase() } ?: return false
        if (b.word.replace("'", "").equals(a.word.replace("'", ""), ignoreCase = true)) return false
        return b.score - a.score < CLOSE_GAP
    }

    /**
     * Teach the keyboard what [m] meant: the swipe shape to [swipe], or
     * the keys to [tap]. False when it does not look like a fix.
     */
    fun teach(m: Miss, meant: String, swipe: SwipeMemory, tap: TapMemory): Boolean {
        val w = meant.lowercase()
        if (!TypingLog.isPlainWord(w) || w == m.shown.lowercase()) return false
        return when (m.kind) {
            's' -> {
                val path = SwipeMemory.parsePath(m.data)
                path.size >= 2 && SwipeMemory.plausible(w, path) && swipe.learn(w, path)
            }
            else -> tap.learn(m.data, w)
        }
    }

    /**
     * Lines for the typing-log export: one "f" line per miss whose meant
     * word passes [isShareable], as "f <tab> kind <tab> shown <tab> meant
     * <tab> data". Both words must pass [isShareable], and tapped keys
     * must be plain letters (they are the keys pressed for that word).
     */
    fun exportLines(items: List<Miss>, isShareable: (String) -> Boolean): List<String> =
        items.mapNotNull { m ->
            val meant = m.meant ?: return@mapNotNull null
            if (!isShareable(meant) || !isShareable(m.shown)) return@mapNotNull null
            if (m.kind == 't' && !m.data.all { it in 'a'..'z' }) return@mapNotNull null
            "f\t${m.kind}\t${m.shown.lowercase()}\t$meant\t${m.data}"
        }
}
