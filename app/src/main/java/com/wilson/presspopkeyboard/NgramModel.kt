package com.wilson.presspopkeyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Bigger on-device sentence model, code 23 (Wilson:
 * "Start with the bigger on-device model").
 *
 * This is a pruned 4-gram / 5-gram table, NOT a neural
 * model and NOT a cloud model. It was built from
 * WikiText-2 (general English) plus Samsum and
 * EmpatheticDialogues (everyday dialogues), with
 * conversational next words winning over WikiText
 * where both exist, so "going to the" gives beach /
 * gym / cinema, not a Wikipedia article word.
 * Final table, code 23: 131,304 contexts, 3,946,959
 * bytes as app/src/main/assets/ngram_model.txt,
 * one line per context: "w1 w2 w3|next1,next2,next3"
 * for 4-grams, and "w1 w2 w3 w4|..." for 5-grams.
 * Only dictionary words are in it, and only contexts
 * seen at least 4 times in dialogue (3 / 2 times in
 * WikiText) were kept, so rare article-specific
 * phrases were pruned out.
 *
 * Backoff, code 48 (Wilson, Nov 18, 2026: "it doesn't
 * seem to give me recommendations for the next word"):
 * the table only answers when the last 3 or 4 words
 * EXACTLY match one of its contexts, so after one or
 * two words — most of the time while typing — it said
 * nothing, and the strip fell back to a 138-entry
 * bigram table. Now, while loading, the same file is
 * also folded into 2-word and 1-word context tables:
 * every line votes for its next words under its last
 * two words and its last word (first-listed next word
 * 3 votes, second 2, the rest 1), and each context
 * keeps its top 5. That covers about 39,000 two-word
 * and 5,900 one-word contexts from the same data, with
 * no new asset and nothing sent anywhere.
 *
 * Loading runs on a background thread started from
 * the IME, so the first few next-word offers may
 * still come from the trigram / bigram tables until
 * this map is ready. If the asset is missing or
 * unreadable, this simply returns empty and the
 * older tables carry on — the keyboard never breaks
 * because this model failed.
 */
object NgramModel {
    @Volatile
    private var map: Map<String, List<String>>? = null

    @Volatile
    private var back2: Map<String, List<String>>? = null

    @Volatile
    private var back1: Map<String, List<String>>? = null

    @Volatile
    private var loadingStarted = false

    // Word-pair model (Dec 15, 2026): for each word, how often each
    // next word follows it in the same data (its votes, normalized),
    // so the tap and swipe checks can score how well a word fits
    // after the word before it. Built from the same file at load.
    @Volatile
    private var pairs: Map<String, Map<String, Float>>? = null

    private const val BACKOFF_KEEP = 5

    // Google Books word pairs (Dec 2026, Wilson picked "better
    // next-word suggestions"): for each dictionary word, the words that
    // most often follow it in English books published since 1980, with
    // how often each does (P(next | word)). From the Google Books
    // Ngram Viewer English 2-grams, version 3 (2020), which Google
    // licenses under Creative Commons Attribution 3.0
    // (https://creativecommons.org/licenses/by/3.0/); credit is in the
    // README. Both words must be in SafePop's proper-English dictionary.
    // Dec 17, 2026: the full table, built from all 589 parts of the
    // 2-gram data, keeps every pair that follows its word at least 3
    // times more often than chance and at least once per 10,000 times,
    // up to 100 next words per word (1.7 million pairs, against 12 per
    // word before). Stored as app/src/main/assets/books_pairs.bin and
    // held as a compact BookPairs table; see BookPairs.kt.
    @Volatile
    private var books: BookPairs? = null

    /** How much the book pairs count against the dialogue pairs (0..1). */
    // Dec 17, 2026: 0.7 (was 0.3) now that the book table is complete.
    internal var BOOKS_WEIGHT = 0.7f

    fun ensureLoaded(context: Context) {
        if (map != null || loadingStarted) return
        loadingStarted = true
        val appContext = context.applicationContext ?: context
        Thread {
            try {
                appContext.assets.open("ngram_model.txt").use { stream ->
                    BufferedReader(InputStreamReader(stream)).useLines { lines -> loadFrom(lines) }
                }
                try {
                    appContext.assets.open("books_pairs.bin").use { stream -> loadBooksBinary(stream) }
                } catch (e: Exception) {
                    // Without the book pairs, the dialogue pairs carry on alone.
                    books = null
                }
            } catch (e: Exception) {
                // Leave the maps null: callers fall back to trigram / bigram.
                map = null
                back2 = null
                back1 = null
                pairs = null
                loadingStarted = false
            }
        }.start()
    }

    /** Builds the tables from the model's lines. Split out of
     * [ensureLoaded] so the JVM tests can load the same file. */
    internal fun loadFrom(lines: Sequence<String>) {
        val loaded = HashMap<String, List<String>>(140_000)
        val votes2 = HashMap<String, HashMap<String, Int>>(50_000)
        val votes1 = HashMap<String, HashMap<String, Int>>(8_000)
        for (line in lines) {
            val bar = line.indexOf('|')
            if (bar <= 0) continue
            val key = line.substring(0, bar)
            val next = line.substring(bar + 1)
                .split(",")
                .filter { it.isNotEmpty() }
            if (next.isEmpty()) continue
            loaded[key] = next
            val words = key.split(' ')
            if (words.isEmpty()) continue
            val k1 = words.last()
            val k2 = if (words.size >= 2) {
                words[words.size - 2] + " " + k1
            } else null
            for ((i, n) in next.withIndex()) {
                val v = when (i) { 0 -> 3; 1 -> 2; else -> 1 }
                if (k2 != null) {
                    val m2 = votes2.getOrPut(k2) { HashMap(4) }
                    m2[n] = (m2[n] ?: 0) + v
                }
                val m1 = votes1.getOrPut(k1) { HashMap(8) }
                m1[n] = (m1[n] ?: 0) + v
            }
        }
        back2 = topLists(votes2)
        back1 = topLists(votes1)
        val pairMap = HashMap<String, Map<String, Float>>(votes1.size * 2)
        for ((prev, m) in votes1) {
            val total = m.values.sum().toFloat()
            if (total <= 0f) continue
            val probs = HashMap<String, Float>(m.size * 2)
            for ((w, v) in m) probs[w] = v / total
            pairMap[prev] = probs
        }
        pairs = pairMap
        map = loaded
        lastMixed = null
    }

    /** Builds the book pair table from text lines (tests). */
    internal fun loadBooksFrom(lines: Sequence<String>) {
        books = BookPairs.parse(lines)
        lastMixed = null
    }

    /** Builds the book pair table from books_pairs.bin. */
    internal fun loadBooksBinary(input: java.io.InputStream) {
        books = BookPairs.read(input)
        lastMixed = null
    }

    @Volatile
    private var lastMixed: Pair<String, Map<String, Float>>? = null

    /** How likely each next word is after [prev] (0..1, empty if
     * unknown or not loaded): the dialogue pairs mixed with the book
     * pairs when both know the word. */
    fun nextProb(prev: String): Map<String, Float> {
        val key = prev.lowercase()
        lastMixed?.let { if (it.first == key) return it.second }
        val d = pairs?.get(key)
        val b = books?.row(key)
        val out: Map<String, Float> = when {
            b == null || BOOKS_WEIGHT <= 0f -> d ?: emptyMap()
            d == null -> b
            else -> {
                val w = BOOKS_WEIGHT
                val mixed = HashMap<String, Float>((d.size + b.size) * 2)
                for ((k, v) in d) mixed[k] = (1f - w) * v
                for ((k, v) in b) mixed[k] = (mixed[k] ?: 0f) + w * v
                mixed
            }
        }
        lastMixed = key to out
        return out
    }

    /** P(next | prev) for one pair, without building the whole map. */
    fun pairProb(prev: String, next: String): Float {
        val key = prev.lowercase()
        val dRow = pairs?.get(key)
        val d = dRow?.get(next)
        val bk = books
        if (bk == null || BOOKS_WEIGHT <= 0f || !bk.has(key)) return d ?: 0f
        val b = bk.prob(key, next)
        return if (dRow == null) b else (1f - BOOKS_WEIGHT) * (d ?: 0f) + BOOKS_WEIGHT * b
    }

    // Your own word pairs (Dec 2026, Wilson picked "learn my word
    // pairs"): the pairs PersonalDictionary counts from what you
    // actually send are mixed into the general pair model, so the tap
    // and swipe checks favour the word you usually type after the
    // word before it. The more often you have typed something after
    // [prev], the more your own counts weigh: with n pairs seen, your
    // share is n / (n + PERSONAL_PAIR_K).
    internal var PERSONAL_PAIR_K = 4f

    /**
     * Dec 17, 2026 (Wilson's v54 test, "for" swiped as "fit" twice): one
     * pair sent once counted at full strength, so a single wrong word
     * the keyboard put in taught it to put that word in again. A pair
     * of your own now counts only once you have sent it this many times.
     */
    internal var PERSONAL_PAIR_MIN = 2

    /** Your own pair counts below [PERSONAL_PAIR_MIN] left out. */
    fun trustedCounts(counts: Map<String, Int>): Map<String, Int> =
        if (counts.values.all { it >= PERSONAL_PAIR_MIN }) counts else counts.filterValues { it >= PERSONAL_PAIR_MIN }

    /**
     * The most a word pair may lower a word's cost, in the same units as
     * the rank cost (Dec 17, 2026). A safety ceiling only: measured with
     * on-device pair learning, ceilings of 2.5 and 3.5 cost accuracy
     * (book pairs need room), while 5, 8 and none scored the same. What
     * stops a slip turning into a habit is PERSONAL_PAIR_MIN (one pair
     * seen once counts for nothing) and forgetting the pair a fixed
     * word made.
     */
    internal var PAIR_BONUS_CAP = 8f
    fun pairBonus(x: Float): Float = minOf(PAIR_BONUS_CAP, kotlin.math.ln(1f + x))

    /** General pair probabilities [generic] mixed with your own pair
     * counts [personal] after the same word (0..1 each). */
    fun blendPairs(generic: Map<String, Float>, personalAll: Map<String, Int>): Map<String, Float> {
        val personal = trustedCounts(personalAll)
        if (personal.isEmpty()) return generic
        val n = personal.values.sum().toFloat()
        if (n <= 0f) return generic
        val wP = n / (n + PERSONAL_PAIR_K)
        val wG = 1f - wP
        val out = HashMap<String, Float>((generic.size + personal.size) * 2)
        for ((w, p) in generic) out[w] = wG * p
        for ((w, c) in personal) out[w] = (out[w] ?: 0f) + wP * c / n
        return out
    }

    /** [counts] with one count of [word] taken back. The earlier-word
     * fix uses it: the pair (word before -> the word being checked) is
     * learned at that word's own Space, before the check, so without
     * this the word would vote for itself (Dec 2026). */
    fun minusOne(counts: Map<String, Int>, word: String): Map<String, Int> {
        val c = counts[word] ?: return counts
        val out = HashMap(counts)
        if (c <= 1) out.remove(word) else out[word] = c - 1
        return out
    }

    /** One pair's mixed probability: [generic] P(next | prev) with your
     * own [count] of that pair out of [total] pairs after prev. */
    fun blendOne(generic: Float, count: Int, total: Int): Float {
        if (total <= 0) return generic
        if (count in 1 until PERSONAL_PAIR_MIN) return blendOne(generic, 0, total - count)
        val wP = total / (total + PERSONAL_PAIR_K)
        return (1f - wP) * generic + wP * count / total
    }

    private fun topLists(votes: HashMap<String, HashMap<String, Int>>): Map<String, List<String>> {
        val out = HashMap<String, List<String>>(votes.size * 2)
        for ((k, m) in votes) {
            out[k] = m.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, Int>> { it.value }
                        .thenBy { it.key }
                )
                .take(BACKOFF_KEEP)
                .map { it.key }
        }
        return out
    }

    /** Next words for the last words typed, 5-gram first, then 4-gram. Exact contexts only. */
    fun nextWords(words: List<String>): List<String> {
        val m = map ?: return emptyList()
        if (words.size >= 4) {
            val key = words.takeLast(4).joinToString(" ")
            m[key]?.let { return it }
        }
        if (words.size >= 3) {
            val key = words.takeLast(3).joinToString(" ")
            m[key]?.let { return it }
        }
        return emptyList()
    }

    /** Backoff from the last TWO words (code 48). Empty if none or not loaded. */
    fun nextWordsFromTwo(words: List<String>): List<String> {
        val m = back2 ?: return emptyList()
        if (words.size < 2) return emptyList()
        return m[words.takeLast(2).joinToString(" ")] ?: emptyList()
    }

    /** Backoff from the last word only (code 48). Empty if none or not loaded. */
    fun nextWordsFromOne(words: List<String>): List<String> {
        val m = back1 ?: return emptyList()
        if (words.isEmpty()) return emptyList()
        return m[words.last()] ?: emptyList()
    }

    /** Backoff from the last word, ranked by the dialogue and book pairs
     * mixed ([nextProb]), most likely first (Dec 2026). On held-out text
     * this put the right word in the strip's first three 2 to 4 points
     * more often than the dialogue votes alone. */
    fun nextWordsMixed(words: List<String>, keep: Int = 8): List<String> {
        if (words.isEmpty()) return emptyList()
        return nextProb(words.last()).entries
            .sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key })
            .take(keep).map { it.key }
    }

    /** The words that most often follow the last word in books, most
     * likely first (Dec 2026). Empty if none or not loaded. */
    fun nextWordsFromBooks(words: List<String>, keep: Int = 8): List<String> {
        val m = books ?: return emptyList()
        if (words.isEmpty()) return emptyList()
        return m.top(words.last(), keep)
    }
}
