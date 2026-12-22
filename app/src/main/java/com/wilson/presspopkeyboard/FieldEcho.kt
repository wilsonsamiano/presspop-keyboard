package com.wilson.presspopkeyboard

/**
 * The keyboard's own copy of the text just before the cursor, for apps
 * that report it late or not at all (Dec 22, 2026).
 *
 * Autocorrect and the double-space period both read the field first.
 * When an app answers with nothing, or with the text from before the
 * last key, the word in progress was thrown away and both quietly
 * stopped. [read] takes what the app said and returns the best answer:
 *
 * - the app's own text whenever it can be right (always preferred);
 * - this copy when the app's text is one this keyboard has already
 *   typed past, within [LATE_MS] of the last key;
 * - this copy when the app has never shown any text in this field.
 *
 * Plain Kotlin, tested in FieldEchoTest. At most [KEEP] characters,
 * in memory only, and never used in password fields.
 */
class FieldEcho {
    private var cur: String? = null
    private val past = ArrayDeque<String>()
    private var lastEditAt = 0L

    /** The app has shown some text in this field, so an empty answer means empty. */
    var appShowsText = false
        private set

    /** A new field: nothing is known. */
    fun reset() {
        cur = null
        past.clear()
        appShowsText = false
    }

    /** The cursor moved, or something else changed the text: ask the app again. */
    fun forget() {
        cur = null
        past.clear()
    }

    val known: Boolean get() = cur != null

    fun committed(text: CharSequence, now: Long) = edit(now) { it + text }

    fun deletedBefore(n: Int, now: Long) = edit(now) { it.dropLast(n.coerceAtLeast(0)) }

    private inline fun edit(now: Long, change: (String) -> String) {
        val before = cur ?: ""
        past.addLast(before)
        while (past.size > HISTORY) past.removeFirst()
        cur = change(before).takeLast(KEEP)
        lastEditAt = now
    }

    /**
     * [reported] is the app's answer to "the [n] characters before the
     * cursor", null when it gave none.
     */
    fun read(reported: String?, n: Int, now: Long): String? {
        if (!reported.isNullOrEmpty()) appShowsText = true
        val mine = cur
        if (mine == null) {
            cur = (reported ?: "").takeLast(KEEP)
            return reported
        }
        val shown = reported?.takeLast(KEEP)
        val span = minOf(n, KEEP)
        if (shown == mine.takeLast(span)) return reported
        if (reported.isNullOrEmpty() && !appShowsText) {
            return if (mine.isEmpty()) reported else mine.takeLast(n)
        }
        if (reported == null) return mine.takeLast(n)
        if (now - lastEditAt < LATE_MS && past.any { shown == it.takeLast(span) }) {
            return mine.takeLast(n)
        }
        // The app changed the text itself: believe it.
        past.clear()
        cur = shown
        return reported
    }

    companion object {
        const val KEEP = 1000
        const val HISTORY = 12
        const val LATE_MS = 500L
    }
}
