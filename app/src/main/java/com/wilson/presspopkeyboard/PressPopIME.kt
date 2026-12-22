package com.wilson.presspopkeyboard

import android.Manifest
import android.content.ClipboardManager
import android.content.res.Configuration
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.drawable.GradientDrawable
import android.widget.PopupWindow
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import android.util.Size
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.MotionEvent
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import android.content.ClipDescription
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject

/**
 * PressPop input method service, v2.
 *
 * Suggestion strip: above the keyboard, three slots. While typing a
 * word, the middle slot is the best completion / correction and the
 * right slot is the next one. Tap a suggestion to replace the word
 * being typed with it. The left slot shows the word as typed, so an
 * autocorrection can be undone with one tap.
 *
 * Autocorrect: when Space or Enter is tapped, a word that is not in the
 * dictionary and not a personal word is replaced by its closest
 * dictionary word (edit distance 1 for short words, 2 for longer),
 * if one exists. A personal word is NEVER autocorrected. Autocorrect
 * only fires on Space or Enter, never mid-word, and the original word stays
 * in the left suggestion slot so it can be tapped back (Backspace
 * right after a correction restores it too).
 *
 * Double-tap Space: the second tap replaces every trailing space
 * with ". " (period + space), iPhone-style — after a swipe there
 * are two trailing spaces, and replacing only one left "word . ".
 *
 * Personal keyboard: PersonalDictionary is loaded here and passed
 * to the view for predictions and swipe matches. Every committed
 * word is offered to it for learning (an unknown word typed at
 * least 77 times becomes a personal word).
 */
class PressPopIME : InputMethodService() {
    companion object {
        // Micro floating keyboard (Dec 2026, Wilson: "micro size best
        // used for swipe"): rows at 60% of the normal 52dp, card at
        // most 320dp wide, so letter keys are about 30dp square.
        const val MICRO_KEY_SCALE = 0.6f
        const val MICRO_MAX_WIDTH_DP = 320
        const val DOUBLE_SPACE_MS = 1100L
    }


    private lateinit var keyboardView: KeyboardView
    private lateinit var personal: PersonalDictionary
    private lateinit var clipboard: ClipboardHistory
    private lateinit var voice: VoiceInput
    private lateinit var offlineVoice: OfflineVoice
    private lateinit var suggestionViews: List<TextView>
    private lateinit var strip: LinearLayout
    // Suggestion-tap popup, code 29: the one live
    // PopupWindow for the tapped-word bubble, so rapid
    // taps replace it instead of stacking bubbles.
    private var suggestionPopup: PopupWindow? = null
    // Inline autofill, code 27, shown as a compact popup
    // ABOVE the keyboard (code 41). A full-width row inside
    // the keyboard turned two login chips into giant white
    // bars that sat on the keys and crowded dialogs (the
    // Microsoft sign-in card). The chips now float just
    // above the keyboard instead.
    private var autofillPopup: PopupWindow? = null
    private var autofillPopupRow: LinearLayout? = null
    // Inline autofill row, code 27: a separate row ABOVE the
    // suggestion strip, holding views inflated by the
    // user's autofill service (Google Password Manager,
    // 1Password, Bitwarden, etc. — whichever the user
    // picked in Android Settings). It is deliberately
    // NOT part of the suggestion strip, so code 26's
    // "blank the strip in password fields" rule does
    // not blank autofill, and PressPop's own dictionary
    // suggestions never mix with autofill suggestions.
    private lateinit var autofillRow: LinearLayout
    private lateinit var clipboardPanel: LinearLayout
    private lateinit var gifPanel: LinearLayout
    private lateinit var gifQueryText: TextView
    private lateinit var gifGrid: GridLayout
    private lateinit var gifInfoText: TextView
    private lateinit var languageButton: TextView

    private var gifMode = false
    private var gifQuery = ""
    private var gifStickerMode = false

    private var lastSpaceTap = 0L
    private var lastCorrected: Pair<String, String>? = null // (typed, correction)
    // Code 49: true when lastCorrected was made AUTOMATICALLY
    // (auto-replace or a contraction), so undoing it means "keep
    // my word" and the word is learned. False when the user tapped
    // the suggestion themselves: undoing that is just changing
    // their mind, so nothing is learned.
    private var lastCorrectedLearns: Boolean = true

    // Touch-aware word check (Dec 15, 2026). Where this user's taps
    // tend to land on each key, learned from the words they keep,
    // saved in settings as a short line of numbers (no words, no
    // text). Used only to weigh taps at Space, never to move keys.
    private var touchModel = TouchModel()
    private var touchModelDirty = 0
    // "Clear all personal" in the app writes a time here; the touch
    // model loaded before that time is dropped, not saved back.
    private var touchModelResetSeen = 0L

    // Private typing log (Dec 2026, off unless turned on in the app):
    // a swiped word is held until the next word or the end of the field,
    // so a swipe swapped for its runner-up is logged as the word kept,
    // and one that is deleted is not logged at all.
    private var pendingSwipeLog: Pair<KeyboardView.SwipeSample, String>? = null

    // Learn from fixes (Dec 17, 2026, Wilson: "Build all 3"). A swipe
    // shape or a run of tapped keys that the user fixed to another word
    // is remembered for that word (see FixMemory.kt). Kept in two small
    // private files; the settings app's recent misses screen writes them
    // too, so they are read again when the files change.
    private var swipeFixes = SwipeMemory()
    private var tapFixes = TapMemory()
    private var fixFilesStamp = -1L
    // Swipes the user kept, from the private typing log (only while the
    // log is on): a smaller bonus for this user's own way of swiping.
    private var swipeHabits = SwipeMemory.habits()
    private var habitsLoaded = false

    // The last word this keyboard put in, with the text just before it,
    // so that when the next word lands in the same spot (the first was
    // deleted and swiped or typed again) it counts as a fix.
    private class CommitRecord(
        val word: String,
        val prefixTail: String,
        val swipe: KeyboardView.SwipeSample?,
        val tappedKeys: String?,
        val at: Long
    )
    private var lastCommit: CommitRecord? = null

    // Code 49 (Wilson, Nov 18, 2026): autocorrect mode, set in the
    // app. Dec 14, 2026: auto-replace is now the default, and it
    // replaces confident fixes only (see shouldAutoReplace).
    // Off = suggest only, the code 44 behaviour:
    // the word stays as typed and the fix waits in the strip.
    // On = auto-replace on Space / Enter, with the typed word in
    // the left slot and on Backspace to undo. Read live, so a
    // change in the app applies on the next word.
    private fun autoReplaceOn(): Boolean =
        getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .getBoolean("autocorrect_auto", true)

    // Code 49: after a letter or a Delete, read the whole word
    // before the cursor back into the keyboard view, so a word
    // fixed by backspacing into it is seen whole, not just the
    // retyped letters. Not in password fields.
    private fun syncTypedWordFromField() {
        if (!::keyboardView.isInitialized || isPasswordField()) return
        val fieldWord = fieldWordBeforeCursor() ?: ""
        // Only letters (and apostrophes inside a word) count; a
        // bare apostrophe run is not a word.
        val clean = if (fieldWord.any { it.isLetter() }) fieldWord else ""
        keyboardView.syncTypedWord(clean)
    }
    // Code 37: one-tap apostrophe alternative after
    // a swipe, e.g. swiped "well" -> tap left slot
    // for "we'll". (alternative, committed word).
    // Not a correction, so backspace does NOT undo
    // to it, and it clears as soon as a new word
    // starts being typed.
    private var lastSwipeAlternative: Pair<String, String>? = null

    // Code 44 (Wilson, Nov 9, 2026): autocorrect is
    // suggest-only. Space / Enter no longer replace
    // the word — the word stays as typed, and the
    // correction is offered as a one-tap suggestion
    // in the strip (middle slot) until the next word
    // starts. (committed word, suggested correction).
    // Tapping the middle slot applies it; tapping
    // the left slot (the word as typed) dismisses it.
    private var pendingCorrection: Pair<String, String>? = null

    // Whole-word fix from context (Dec 2026, Wilson picked "fix the
    // whole word"): the last word Space left exactly as tapped, with
    // where each letter was touched, kept until the NEXT Space so it
    // can be checked again once the word after it is known ("I yell
    // you" -> "I tell you"). Null when that word was changed, swiped,
    // edited, personal, or not English.
    private class SpaceWord(
        val typed: String,
        val taps: List<TapDecoder.Tap>,
        val geo: KeyboardView.LetterGeometry,
        val before: List<String>
    )
    private var lastSpaceWord: SpaceWord? = null

    // Next-word check for swipes (Dec 17, 2026): the last swiped word
    // as committed, with the swipe's scored candidates, kept until the
    // next word. Swipes of to/too, of/off or as/ass trace the same
    // shape, so the word after often settles which one was meant.
    // Null when the word was a password, personal, expanded (dont ->
    // don't), or not English.
    private class SwipedWord(val committed: String, val results: List<SwipeDecoder.Result>)
    private var lastSwipedWord: SwipedWord? = null

    // Last word committed in this session, for next-word
    // prediction (code 20). Updated whenever a word is
    // committed by tapping, swiping, Space, or a suggestion.
    private var lastCommittedWord: String = ""

    // Record a committed word and learn the pair it forms
    // with the previous committed word, on-device only.
    private fun recordCommittedWord(word: String) {
        if (isPasswordField()) return
        val w = word.lowercase().trim()
        if (w.isEmpty()) return
        keepAsTyped = null
        if (lastCommittedWord.isNotEmpty()) {
            personal.notePair(lastCommittedWord, w)
        }
        lastCommittedWord = w
        committedHistory.add(w)
        if (committedHistory.size > 4) committedHistory.removeAt(0)
    }

    // Your own word pairs (Dec 2026, Wilson picked "learn my word
    // pairs"): the pairs recorded above are mixed into the general
    // pair model for the tap and swipe checks, so the word you
    // usually send after the word before it wins close calls.
    // English only, like the rest of the pair model.
    private fun pairProbFor(prev: String): Map<String, Float> {
        if (Dictionary.languageCode != "en" || prev.isEmpty()) return emptyMap()
        return NgramModel.blendPairs(NgramModel.nextProb(prev), personal.learnedPairCounts(prev))
    }

    /**
     * [pairProbFor] for the earlier-word fix. The pair ([prev] ->
     * [typed]) was learned at [typed]'s own Space, just before this
     * check, so one count of it is left out here: otherwise a slip
     * would vote for itself, and a little more each time it happened.
     */
    private fun earlierPairProb(prev: String, typed: String): Map<String, Float> {
        if (Dictionary.languageCode != "en" || prev.isEmpty()) return emptyMap()
        val p = prev.lowercase()
        val t = typed.lowercase()
        val n = committedHistory.size
        val counts = personal.learnedPairCounts(p)
        val justLearned = n >= 2 && committedHistory[n - 1] == t && committedHistory[n - 2] == p
        return NgramModel.blendPairs(NgramModel.nextProb(p),
            if (justLearned) NgramModel.minusOne(counts, t) else counts)
    }

    /** How likely [next] is right after each candidate word. */
    private fun followProbFor(next: String): (String) -> Float {
        val n = next.lowercase()
        return { cand ->
            val (c, total) = personal.pairStats(cand, n)
            NgramModel.blendOne(NgramModel.pairProb(cand, n), c, total)
        }
    }

    /**
     * An earlier word was swapped (an undo, or a whole-word fix):
     * puts [new] in its place in the recent words and moves the word
     * pairs it was part of, so a typo that was fixed (or a fix that
     * was undone) is not learned as a pair.
     */
    private fun swapCommittedWord(old: String, new: String) {
        val o = old.lowercase().trim()
        val nw = new.lowercase().trim()
        if (o.isEmpty() || nw.isEmpty() || o == nw) return
        val from = (committedHistory.size - 3).coerceAtLeast(0)
        val i = (committedHistory.size - 1 downTo from).firstOrNull { committedHistory[it] == o } ?: return
        val prev = committedHistory.getOrNull(i - 1)
        val next = committedHistory.getOrNull(i + 1)
        if (prev != null) { personal.forgetPair(prev, o); personal.notePair(prev, nw) }
        if (next != null) { personal.forgetPair(o, next); personal.notePair(nw, next) }
        committedHistory[i] = nw
        if (i == committedHistory.size - 1) lastCommittedWord = nw
    }

    // Previous word before the cursor, for next-word
    // prediction. Reads the field itself first, so it works
    // even if the cursor moved; falls back to the last word
    // this keyboard committed in this session.
    // Last two committed words, for trigram grammar context.
    private val committedHistory = mutableListOf<String>()

    private fun lastWordBeforeCursor(): String {
        val (prevPrev, prev) = lastTwoWordsBeforeCursor()
        return prev
    }

    // Last two words before the cursor, for trigram context.
    // Returns ("", "") at a sentence start (newline, or after
    // ". ", "? ", "! "), because a bigram from the previous
    // sentence must not predict the first word of the next.
    private fun lastTwoWordsBeforeCursor(): Pair<String, String> {
        if (isPasswordField()) return "" to ""
        val ic = currentInputConnection
        if (ic != null) {
            try {
                val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: ""
                val trimmed = before.trimEnd()
                if (trimmed.isEmpty() || trimmed.endsWith("\n") ||
                    trimmed.endsWith(".") || trimmed.endsWith("?") || trimmed.endsWith("!")
                ) {
                    return "" to ""
                }
                val words = Regex("[A-Za-z']+").findAll(before).map { it.value.lowercase() }.toList()
                if (words.isNotEmpty()) {
                    val prev = words.last()
                    val prevPrev = if (words.size >= 2) words[words.size - 2] else ""
                    return prevPrev to prev
                }
            } catch (e: Exception) {
                // Fall through to committed history.
            }
        }
        val prev = committedHistory.lastOrNull() ?: ""
        val prevPrev = if (committedHistory.size >= 2) committedHistory[committedHistory.size - 2] else ""
        return prevPrev to prev
    }

    // Last up to 4 words before the cursor, for the
    // n-gram model (code 23). Same sentence-start
    // guard as lastTwoWordsBeforeCursor.
    private fun lastWordsBeforeCursor(): List<String> {
        if (isPasswordField()) return emptyList()
        val ic = currentInputConnection
        if (ic != null) {
            try {
                val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: ""
                val trimmed = before.trimEnd()
                if (trimmed.isEmpty() || trimmed.endsWith("\n") ||
                    trimmed.endsWith(".") || trimmed.endsWith("?") || trimmed.endsWith("!")
                ) {
                    return emptyList()
                }
                val words = Regex("[A-Za-z']+").findAll(before).map { it.value.lowercase() }.toList()
                if (words.isNotEmpty()) return words.takeLast(4)
            } catch (e: Exception) {
                // Fall through to committed history.
            }
        }
        return committedHistory.toList()
    }
    // Typing-quality patch: the words BEFORE the word being typed
    // (up to 4, lowercase), for context-aware ranking. Unlike
    // lastWordsBeforeCursor, the trailing partial/typed word is
    // stripped off first, so the n-gram model sees only real context.
    // Empty at a sentence start (newline, or after . ? !).
    private fun contextWordsBeforeCurrent(): List<String> {
        if (isPasswordField()) return emptyList()
        val ic = currentInputConnection
        if (ic != null) {
            try {
                val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: ""
                val tail = before.takeLastWhile { it.isLetter() || it == '\'' }
                val head = before.dropLast(tail.length)
                val trimmed = head.trimEnd(' ', '\t')
                if (trimmed.isEmpty() || trimmed.endsWith("\n") ||
                    trimmed.endsWith(".") || trimmed.endsWith("?") || trimmed.endsWith("!")
                ) {
                    return emptyList()
                }
                val words = Regex("[A-Za-z']+").findAll(head).map { it.value.lowercase() }.toList()
                if (words.isNotEmpty()) return words.takeLast(4)
            } catch (e: Exception) {
                // Fall through to committed history.
            }
        }
        return committedHistory.toList().takeLast(4)
    }

    // Ordered next-word predictions for [ctx]: learned pairs first,
    // then the n-gram model, trigram, bigram (same order the strip
    // has always used for next-word offers).
    // Code 48: the built-in tables and the n-gram model are
    // English, so they only feed predictions in English; learned
    // pairs (the user's own habits) work in every language. The
    // model's new 2-word and 1-word backoff tables fill the gap
    // that left the strip empty after one or two words.
    private fun predictedNext(ctx: List<String>): List<String> {
        if (ctx.isEmpty()) return emptyList()
        val prev = ctx.last()
        val prevPrev = if (ctx.size >= 2) ctx[ctx.size - 2] else ""
        val learned = personal.learnedNextWords(prev)
        if (Dictionary.languageCode != "en") return learned.distinct().take(12)
        val trigram = if (prevPrev.isNotEmpty()) {
            Dictionary.TRIGRAMS["$prevPrev $prev"] ?: emptyList()
        } else emptyList()
        // Backoff votes can carry a fragment or a name from the
        // source text ("th", "claudia"), so model-sourced words
        // must be real dictionary words to be offered.
        fun real(l: List<String>) = l.filter { w ->
            (w.length > 1 || w == "a" || w == "i") && Dictionary.isWord(w)
        }
        return (learned + real(NgramModel.nextWords(ctx)) + trigram +
            real(NgramModel.nextWordsFromTwo(ctx)) + (Dictionary.BIGRAMS[prev] ?: emptyList()) +
            real(NgramModel.nextWordsMixed(ctx)) + real(NgramModel.nextWordsFromBooks(ctx)))
            .distinct().take(12)
    }

    // Count a committed word toward learning. A capital first letter
    // that is NOT at a sentence start is evidence of a name, so the
    // learned word can later show capitalized ("Guinard").
    private fun learnWord(w: String) {
        val capMid = w.firstOrNull()?.isUpperCase() == true &&
            contextWordsBeforeCurrent().isNotEmpty() &&
            Dictionary.specialCasing(w.lowercase()) != w
        personal.noteTyped(w, capMid)
    }

    // Suggest-only hint for a VALID word that the context says is
    // probably another word (form -> from, their -> there). Sets the
    // same pending suggestion as a typo correction. Returns true if
    // a hint was offered.
    private fun offerRealWordFix(word: String): Boolean {
        if (word.length < 2 || isPasswordField()) return false
        if (!word.all { it.code < 128 && it.isLetter() || it == '\'' }) return false
        if (word.drop(1).any { it.isUpperCase() }) return false
        if (!Dictionary.isWord(word) || personal.isPersonal(word)) return false
        val alt = Dictionary.contextualAlternative(word, predictedNext(contextWordsBeforeCurrent()))
            ?: return false
        val suggestion = Dictionary.specialCasing(alt.lowercase())
            ?: capitalizeForSentenceStart(alt, word.length)
        showDebug("Context hint: '$word' -> '$suggestion' (not replaced)")
        pendingCorrection = word to suggestion
        if (::strip.isInitialized) showSuggestionPopup(strip, suggestion)
        return true
    }

    private var darkMode = false
    // Code 51: the keyboard color theme (KeyboardTheme). The strip,
    // popups and panels draw with it too, so they match the keys.
    private var theme: KeyboardPalette = KeyboardTheme.CLASSIC_LIGHT
    // Floating keyboard ("one_handed" = "floating"): the input view is the
    // full screen height, transparent, with the keyboard as a card inside
    // it. Only the card takes touches and the app is not resized, so it
    // floats over the app; the handle on top drags it.
    private var floatingRoot: FrameLayout? = null
    private var floatingCard: LinearLayout? = null
    // The size, number row and language the current input view was
    // built with (ViewSettings). Dec 17, 2026 (Wilson: Floating and Micro
    // stayed docked, and the number row stayed after he turned it off):
    // onStartInputView builds the view again when any has changed.
    private var builtViewKey: String? = null
    // Auto-capitalization for this field: on for plain text, off for
    // passwords, email addresses, URLs, numbers and phone fields.
    // Password-field safety, code 26 (Wilson: "Just make
    // password fields safer, no learning or suggestions
    // there"). A password field is: text password,
    // visible password, web password, number password,
    // or any field with FLAG_NO_SUGGESTIONS. In such a
    // field PressPop must not learn, suggest, correct,
    // predict, or debug-log anything — a password typed
    // there must leave no trace in the personal
    // dictionary, learned pairs, next-word history, or
    // suggestion strip. This helper is checked at every
    // learning / suggestion / correction entry point
    // below, not just at one of them, because those
    // paths are called from many places.
    private fun isPasswordField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        // Dec 22, 2026: a chat box that sets "no suggestions" is not a
        // password. See FieldRules.
        return FieldRules.isLeftAlone(info.inputType)
    }

    // Dec 22, 2026: what this keyboard typed, for apps that report their
    // text late or not at all (see FieldEcho). Every read and edit in
    // this file goes through currentInputConnection, so wrapping it here
    // covers all of them. Password fields get the app's own connection:
    // nothing typed there is kept, not even in memory.
    private val fieldEcho = FieldEcho()
    private var echoConnection: EchoConnection? = null

    override fun getCurrentInputConnection(): android.view.inputmethod.InputConnection? {
        val app = super.getCurrentInputConnection() ?: return null
        if (FieldRules.isPassword(currentInputEditorInfo?.inputType ?: 0)) return app
        echoConnection?.let { if (it.app === app) return it }
        return EchoConnection(app, fieldEcho).also { echoConnection = it }
    }

    // Fields the private typing log never records (Dec 2026): password
    // fields (as above), any field that is not plain text (numbers,
    // phone, dates), email and web addresses, names, postal addresses,
    // search filters, and fields that ask keyboards not to learn.
    private fun isSensitiveField(): Boolean {
        if (isPasswordField()) return true
        val info = currentInputEditorInfo ?: return true
        if (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return true
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return true
        val inputType = info.inputType
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return true
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_PHONETIC,
            InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER -> true
            else -> false
        }
    }

    private fun typingLogOn(): Boolean {
        val prefs = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("typing_log", false)) return false
        if (prefs.getBoolean("incognito", false)) return false
        return !isSensitiveField()
    }

    private fun writeTypingLog(line: String?) {
        if (line == null) return
        try {
            TypingLog.append(filesDir, line)
        } catch (e: Exception) {
            // The log is a bonus; a failed write is simply skipped.
        }
    }

    private fun flushSwipeLog() {
        val p = pendingSwipeLog ?: return
        pendingSwipeLog = null
        val (sample, word) = p
        val size = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .getString("one_handed", "full") ?: "full"
        writeTypingLog(
            TypingLog.swipeLine(word, sample.path, sample.origin, sample.keyW, sample.keyH, size, Dictionary.languageCode)
        )
    }

    private fun logTappedWord(taps: List<TapDecoder.Tap>?, geo: KeyboardView.LetterGeometry?, kept: String?) {
        if (taps == null || geo == null || kept.isNullOrEmpty() || !typingLogOn()) return
        val origin = TypingLog.origin(geo.keys.values.map { TypingLog.P(it.x, it.y) })
        writeTypingLog(TypingLog.tapLine(kept, taps.map { TypingLog.P(it.x, it.y) }, origin, geo.keyW, geo.keyH))
    }

    private fun learningAllowed(): Boolean {
        if (isPasswordField()) return false
        return !getSharedPreferences("presspop_settings", MODE_PRIVATE).getBoolean("incognito", false)
    }

    private fun reloadFixMemoryIfChanged() {
        try {
            val stamp = FixMemoryFiles.stamp(filesDir)
            if (stamp != fixFilesStamp) {
                fixFilesStamp = stamp
                swipeFixes = FixMemoryFiles.loadSwipe(filesDir)
                tapFixes = FixMemoryFiles.loadTap(filesDir)
            }
            val logOn = getSharedPreferences("presspop_settings", MODE_PRIVATE).getBoolean("typing_log", false)
            if (!logOn) {
                swipeHabits = SwipeMemory.habits(); habitsLoaded = false
            } else if (!habitsLoaded) {
                habitsLoaded = true
                val lines = TypingLog.lines(filesDir)
                val lang = Dictionary.languageCode
                Thread {
                    val h = SwipeMemory.habitsFromLog(lines, lang)
                    android.os.Handler(android.os.Looper.getMainLooper()).post { swipeHabits = h }
                }.start()
            }
        } catch (e: Exception) {
            // Learning from fixes is a bonus; typing works without it.
        }
    }

    private fun saveFixMemory() {
        val sw = swipeFixes.toString()
        val tp = tapFixes.toString()
        val dir = filesDir
        Thread {
            FixMemoryFiles.save(dir, FixMemoryFiles.SWIPE_FILE, sw)
            FixMemoryFiles.save(dir, FixMemoryFiles.TAP_FILE, tp)
            android.os.Handler(android.os.Looper.getMainLooper()).post { fixFilesStamp = FixMemoryFiles.stamp(dir) }
        }.start()
    }

    // The bonus each word gets from fixes and habits for this swipe.
    private fun swipeMemoryBonuses(sample: KeyboardView.SwipeSample): Map<String, Float> {
        if (!learningAllowed()) return emptyMap()
        val path = SwipeMemory.toKeyUnits(sample.path, sample.origin, sample.keyW, sample.keyH)
        val fixes = swipeFixes.bonuses(path)
        val habits = swipeHabits.bonuses(path)
        if (habits.isEmpty()) return fixes
        val out = HashMap(habits)
        for ((w, b) in fixes) out[w] = maxOf(b, out[w] ?: 0f)
        return out
    }

    // Text just before the cursor, up to 40 characters.
    private fun textBefore(ic: android.view.inputmethod.InputConnection?, extra: Int = 0): String = try {
        ic?.getTextBeforeCursor(40 + extra, 0)?.toString() ?: ""
    } catch (e: Exception) {
        ""
    }

    /**
     * Was the last word put in fixed? [before] is the text just before
     * the new word [word]. A fix when the new word sits where the last
     * one did, differs from it, and comes within two minutes.
     */
    private fun takeFix(before: String, word: String): CommitRecord? {
        val rec = lastCommit ?: return null
        lastCommit = null
        if (word.equals(rec.word, ignoreCase = true)) return null
        if (SystemClock.uptimeMillis() - rec.at > 120_000L) return null
        val a = before.trimEnd()
        val b = rec.prefixTail.trimEnd()
        if (b.isEmpty()) { if (a.isNotEmpty()) return null } else if (!a.endsWith(b)) return null
        return rec
    }

    // A fixed word: forget it as the word after the one before it (so a
    // slip is not learned as a word pair), and teach the fix.
    private fun learnFix(rec: CommitRecord, meant: String) {
        val wrong = rec.word.lowercase().trim()
        if (committedHistory.isNotEmpty() && committedHistory.last() == wrong) {
            val prev = committedHistory.getOrNull(committedHistory.size - 2)
            if (prev != null) personal.forgetPair(prev, wrong)
            committedHistory.removeAt(committedHistory.size - 1)
            lastCommittedWord = committedHistory.lastOrNull() ?: ""
        }
        if (!learningAllowed()) return
        val w = meant.lowercase()
        if (!TypingLog.isPlainWord(w)) return
        var taught = false
        var miss: RecentMisses.Miss? = null
        val sw = rec.swipe
        if (sw != null) {
            val path = SwipeMemory.toKeyUnits(sw.path, sw.origin, sw.keyW, sw.keyH)
            if (SwipeMemory.plausible(w, path) && swipeFixes.learn(w, path)) {
                taught = true
                miss = RecentMisses.Miss('s', wrong, w, emptyList(),
                    TypingLog.normalize(sw.path, sw.origin, sw.keyW, sw.keyH, TypingLog.MAX_PATH_POINTS))
            }
        }
        val keys = rec.tappedKeys
        if (keys != null && tapFixes.learn(keys, w)) {
            taught = true
            miss = RecentMisses.Miss('t', wrong, w, emptyList(), keys)
        }
        if (taught) {
            saveFixMemory()
            if (!isSensitiveField() && miss != null) {
                val m = miss
                val dir = filesDir
                Thread { RecentMisses.add(dir, m) }.start()
            }
        }
    }

    // A swipe whose runner-up was nearly as likely goes on the recent
    // misses list, with its other choices, so it can be fixed there.
    private fun noteLikelyMiss(word: String, results: List<SwipeDecoder.Result>, sample: KeyboardView.SwipeSample?) {
        if (sample == null || !learningAllowed() || isSensitiveField()) return
        if (!RecentMisses.likelyWrong(results)) return
        val w = word.lowercase()
        if (!TypingLog.isPlainWord(w)) return
        val choices = results.map { it.word.lowercase() }.filter { it != w && TypingLog.isPlainWord(it) }.distinct().take(4)
        val data = TypingLog.normalize(sample.path, sample.origin, sample.keyW, sample.keyH, TypingLog.MAX_PATH_POINTS)
        val dir = filesDir
        Thread { RecentMisses.add(dir, RecentMisses.Miss('s', w, null, choices, data)) }.start()
    }

    /** True (and the old model dropped) when the app cleared it since it was loaded. */
    private fun checkTouchModelReset(): Boolean {
        val stamp = getSharedPreferences("presspop_settings", MODE_PRIVATE).getLong("touch_model_reset", 0L)
        if (stamp <= touchModelResetSeen) return false
        touchModelResetSeen = stamp
        touchModel = TouchModel()
        touchModelDirty = 0
        return true
    }

    // Standalone "I", code 26 2nd commit (Wilson, on 25:
    // "I wish the i automatically capitalizes though").
    // Gboard capitalizes the pronoun "I" anywhere, not
    // just at a sentence start. PressPop only did it at
    // a sentence start, so "and i went" stayed lowercase.
    // Returns the capitalized form for a standalone "i"
    // and for its apostrophe forms typed with the
    // apostrophe key ("i'm", "i've", "i'll", "i'd"),
    // else null. "ill"/"id" are deliberately NOT here:
    // those are ambiguous (ill = sick, id = ID), and
    // code 21 deliberately left them unmapped.
    private fun capitalizePronounI(word: String): String? {
        if (word == "i") return "I"
        return when (word.lowercase()) {
            "i'm" -> "I'm"
            "i've" -> "I've"
            "i'll" -> "I'll"
            "i'd" -> "I'd"
            else -> null
        }
    }

    private var autoCapitalize = true // Code 25 correction: auto-capitalization is back on for sentence starts. Code 21 turned it off after Wilson's "Dont put caps", which was read too broadly — that instruction was about contractions, not sentence starts. Contractions stay lowercase via the exemption in capitalizeForSentenceStart below.

    // Dark mode is read fresh every time the input view is created
    // or a new field starts — NOT just in onCreate(), where the
    // service may have started long before the user toggled the
    // theme in the app. Reading it only in onCreate() was why
    // toggling Dark in the app appeared to do nothing.
    private fun refreshDarkMode() {
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        // Code 30 2nd commit: theme is Light, Dark, or
        // System (follow the device), resolved here so
        // the keyboard and the app screen agree.
        theme = KeyboardTheme.resolve(this, settings)
        darkMode = theme.isDark
        if (::keyboardView.isInitialized) {
            keyboardView.darkMode = darkMode
            keyboardView.palette = theme
            // Code 34: redraw the keys at once.
            // Setting darkMode alone did not
            // repaint the canvas until the next
            // touch, so a theme flip could look
            // stuck even when the value had changed.
            keyboardView.invalidate()
            // Key pop sounds, on by default ("key_sounds", app toggle).
            keyboardView.keySoundsOn = settings.getBoolean("key_sounds", true)
        }
        if (::strip.isInitialized) {
            strip.setBackgroundColor(
                theme.strip
            )
        }
        if (::languageButton.isInitialized) {
            languageButton.setTextColor(
                theme.text
            )
        }
        floatingCard?.let { card ->
            (card.background as? GradientDrawable)?.apply {
                setColor(theme.background)
                setStroke((1 * resources.displayMetrics.density).toInt(), theme.edge)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        personal = PersonalDictionary(this)
        // Code 45: one-time purge of dictionary words
        // that noteTyped wrongly learned ("the", "and",
        // "you" ...). Runs once; real learned words stay.
        personal.purgeDictionaryWordsOnce()
        clipboard = ClipboardHistory(this)
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        touchModel = TouchModel.fromString(settings.getString("touch_model", null))
        touchModelResetSeen = settings.getLong("touch_model_reset", 0L)
        reloadFixMemoryIfChanged()
        theme = KeyboardTheme.resolve(this, settings)
        darkMode = theme.isDark
        ErrorReporter.install(this)
        // Restore a custom language pack, if one was installed.
        run {
            val customPrefs = getSharedPreferences("presspop_languages", MODE_PRIVATE)
            val wordsRaw = customPrefs.getString("custom_words", "") ?: ""
            if (wordsRaw.isNotEmpty()) {
                Dictionary.customWords = wordsRaw.split("\n").filter { it.isNotBlank() }
                Dictionary.customLanguageName =
                    customPrefs.getString("custom_name", "") ?: ""
            }
        }
        voice = VoiceInput(
            this,
            onResult = { text ->
                val ic = currentInputConnection
                ic?.commitText("$text ", 1)
                if (::keyboardView.isInitialized) {
                    keyboardView.setTypedWord("")
                    refreshSuggestions("")
                }
                updateAutoShift()
            },
            onError = { message ->
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        )
        // Code 37 offline voice: same result/error handling
        // as the system recognizer, so the committed text
        // behaves identically whichever mode is selected.
        offlineVoice = OfflineVoice(
            this,
            onResult = { text ->
                val ic = currentInputConnection
                ic?.commitText("$text ", 1)
                if (::keyboardView.isInitialized) {
                    keyboardView.setTypedWord("")
                    refreshSuggestions("")
                }
                updateAutoShift()
            },
            onError = { message ->
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        )
        val clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener {
            // Code 37 Incognito: clipboard history is
            // also learning, so it is not saved
            // while Incognito is on.
            val incognito = getSharedPreferences("presspop_settings", MODE_PRIVATE)
                .getBoolean("incognito", false)
            if (incognito) return@addPrimaryClipChangedListener
            val clip = clipboardManager.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                if (text.isNotEmpty()) clipboard.add(text)
            }
        }
    }

    override fun onCreateInputView(): View {
        NgramModel.ensureLoaded(this)
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        builtViewKey = ViewSettings.keyFrom(settings)
        keyboardView = KeyboardView(this)
        keyboardView.pairProbFor = { prev -> pairProbFor(prev) }
        keyboardView.swipeMemoryFor = { sample -> swipeMemoryBonuses(sample) }
        refreshDarkMode()
        keyboardView.showNumberRow = settings.getBoolean("number_row", false)
        keyboardView.personalWords = personal.allPersonalWords()

        autofillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(theme.strip)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (ViewSettings.STRIP_DP * resources.displayMetrics.density).toInt()
            )
        }
        // Clipboard button at the start of the strip.
        TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (48 * resources.displayMetrics.density).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            text = "📋"
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            textSize = 20f
            setTextColor(theme.text)
            setOnClickListener { toggleClipboardPanel() }
            strip.addView(this)
        }
        // Language toggle: cycles EN -> TL -> ES -> custom (if installed) -> EN.
        // The stored code may be "en", "tl", "es", or "custom" (new in v5);
        // the old boolean "tagalog" setting is still honoured for upgrades.
        val storedCode = settings.getString("language_code", null)
            ?: if (settings.getBoolean("tagalog", false)) "tl" else "en"
        Dictionary.languageCode = storedCode
        languageButton = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (48 * resources.displayMetrics.density).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            text = languageLabel()
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            textSize = 16f
            setTextColor(theme.text)
            setOnClickListener { toggleLanguage() }
            strip.addView(this)
        }
        // GIF / sticker search button.
        TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (56 * resources.displayMetrics.density).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            text = "GIF"
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            textSize = 16f
            setTextColor(theme.text)
            setOnClickListener { toggleGifPanel() }
            strip.addView(this)
        }
        suggestionViews = (0..2).map { index ->
            TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                textSize = 17f
                setTextColor(theme.text)
                setOnClickListener { onSuggestionTapped(index) }
                strip.addView(this)
            }
        }
        // Microphone at the right end of the strip (top right), Oct
        // 29, 2026 (Wilson): the bottom-row mic key is gone, and
        // this replaces it — same voice input, just moved up here.
        TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (48 * resources.displayMetrics.density).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            text = "🎤"
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            textSize = 20f
            setTextColor(theme.text)
            setOnClickListener { handleVoice() }
            strip.addView(this)
        }

        keyboardView.onWordChanged = { word -> refreshSuggestions(word) }

        clipboardPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.panel)
            visibility = View.GONE
        }

        // GIF / sticker panel, hidden until the GIF button is tapped.
        // While it is open, keyboard keys type into the search query
        // instead of the app (see handleGifKey), so no separate
        // search box focus trick is needed.
        gifPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.panel)
            visibility = View.GONE
        }
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gifQueryText = TextView(this@PressPopIME).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                text = "Search GIFs…"
                textSize = 16f
                setTextColor(theme.text)
                setPadding(24, 16, 24, 16)
            }
            addView(gifQueryText)
            Button(this@PressPopIME).apply {
                text = "Search"
                setOnClickListener { searchGifs() }
                addView(this)
            }
            Button(this@PressPopIME).apply {
                text = "GIF/Sticker"
                setOnClickListener {
                    gifStickerMode = !gifStickerMode
                    Toast.makeText(
                        this@PressPopIME,
                        if (gifStickerMode) "Sticker search" else "GIF search",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (gifQuery.isNotEmpty()) searchGifs()
                }
                addView(this)
            }
            Button(this@PressPopIME).apply {
                text = "Close"
                setOnClickListener { closeGifPanel() }
                addView(this)
            }
            gifPanel.addView(this)
        }
        gifInfoText = TextView(this).apply {
            text = "Type a search with the keyboard, then tap Search. Tap a GIF to insert it."
            textSize = 14f
            setTextColor(theme.text)
            setPadding(24, 8, 24, 8)
            gifPanel.addView(this)
        }
        gifGrid = GridLayout(this).apply {
            columnCount = 4
            gifPanel.addView(this)
        }

        keyboardView.onKey = { key ->
            lastKeyboardEditAt = SystemClock.uptimeMillis()
            if (key.action != KeyAction.SPACE) lastSpaceTap = 0L
            if (gifMode) {
                handleGifKey(key)
            } else {
                val ic = currentInputConnection
                if (ic != null) {
                    when (key.action) {
                        KeyAction.VOICE -> handleVoice()
                        KeyAction.CHAR -> {
                            // Code 33 (Wilson, Oct 30, 2026),
                            // extended code 34: a closing mark
                            // pressed after a space must not
                            // leave "word ," / "word ." /
                            // "word ;" / "word :" / "word !" /
                            // "word ?" / "word )" / "word ]" /
                            // "word }" behind. Typing a word,
                            // then Space, then the mark is the
                            // normal way a sentence ends, and
                            // the space before a closing mark
                            // is never wanted — a colon still
                            // sits tight against its word in
                            // English ("Note:"), and times /
                            // ratios like 12:30 have no space
                            // before the colon anyway, so
                            // including it breaks nothing.
                            // So if the character before the
                            // cursor is a space, delete it
                            // first, then commit the mark.
                            // Code 39 (Wilson, Nov 3, 2026):
                            // after a swipe there can be TWO
                            // trailing spaces (swipe auto-space
                            // plus a Space tap), and deleting
                            // only one left "word ," behind.
                            // Delete every trailing space, the
                            // same as the double-tap period
                            // fix — a closing mark never
                            // keeps a space before it.
                            // Opening marks like "(" / "[" /
                            // "{" are NOT in this set, and
                            // neither are separators like "/"
                            // or math marks like ">" where a
                            // space before is often wanted.
                            // Password fields are exempt: a
                            // space there is part of the
                            // password, not a separator.
                            if (key.output in setOf(",", ".", ";", ":", "!", "?", ")", "]", "}") && !isPasswordField()) {
                                try {
                                    val beforeMark = ic.getTextBeforeCursor(32, 0)?.toString() ?: ""
                                    val trailingSpaces = beforeMark.reversed().takeWhile { it == ' ' }.length
                                    if (trailingSpaces > 0) {
                                        ic.deleteSurroundingText(trailingSpaces, 0)
                                    }
                                } catch (e: Exception) {
                                    // If the field cannot report
                                    // the character before the
                                    // cursor, just commit the
                                    // mark as before — never
                                    // break typing for this.
                                }
                            }
                            // Code 34, quotation mark: PressPop
                            // uses one straight " for both open
                            // and close, so tell them apart by
                            // what comes before the space.
                            // Opening quote — the space is
                            // BEFORE the quote, separating it
                            // from the previous word ("he said
                            // "word""): keep that space, the
                            // word must sit tight against the
                            // quote, with the space outside it.
                            // Closing quote — the space is
                            // BETWEEN the word and the quote
                            // ("word "): delete it, so the
                            // quote sits tight against the
                            // word. Together: spaces outside
                            // the quotes, no spaces inside.
                            // If there is no space before the
                            // cursor, just commit the mark.
                            // Code 35 (Wilson, Oct 30, 2026):
                            // "If I'm adding a quotation mark,
                            // it should check if I'm trying to
                            // start one first so it won't
                            // attach itself to the word before
                            // it." So an OPENING quote typed
                            // right after a word, with no space
                            // at all, must NOT attach to that
                            // word — insert a space first.
                            // Opening vs closing is decided by
                            // quote parity in the text before
                            // the cursor: an even count of "
                            // before the cursor means no open
                            // quote is waiting to be closed,
                            // so this one is opening; an odd
                            // count means it is closing. This
                            // rule is for " only — ' is left
                            // out, because a ' right after a
                            // word is usually a contraction
                            // ("don't"), which must attach.
                            // Code 34, single quote: same
                            // opening / closing rule as the
                            // double quote, plus contractions.
                            // A ' with no space before it is
                            // a contraction ("don't") and is
                            // left alone. With a space before
                            // it, an opening ' keeps the space
                            // and a closing ' drops it, exactly
                            // as for ".
                            if (key.output == "'" && !isPasswordField()) {
                                try {
                                    // Code 39: strip ALL trailing
                                    // spaces before deciding
                                    // opening vs closing — with
                                    // two spaces after a swipe,
                                    // the old two-character look
                                    // saw a space before the
                                    // space and called a closing
                                    // quote an opening one.
                                    val beforeQ = ic.getTextBeforeCursor(32, 0)?.toString() ?: ""
                                    val trailingQ = beforeQ.reversed().takeWhile { it == ' ' }.length
                                    if (trailingQ > 0) {
                                        val beforeSpaceQ = beforeQ.dropLast(trailingQ)
                                        val isOpeningQ = beforeSpaceQ.isEmpty() ||
                                            beforeSpaceQ.last().isWhitespace() ||
                                            beforeSpaceQ.last() in "([{"
                                        if (!isOpeningQ) {
                                            ic.deleteSurroundingText(trailingQ, 0)
                                        }
                                    }
                                } catch (e: Exception) {
                                    // As above: never break
                                    // typing for a quote.
                                }
                            }
                            if (key.output == "\"" && !isPasswordField()) {
                                try {
                                    val before = ic.getTextBeforeCursor(1000, 0)?.toString() ?: ""
                                    // Code 39: strip ALL trailing
                                    // spaces before deciding
                                    // opening vs closing, as
                                    // for the single quote above
                                    // — two spaces after a swipe
                                    // used to read as opening.
                                    val trailingDQ = before.reversed().takeWhile { it == ' ' }.length
                                    if (trailingDQ > 0) {
                                        val beforeSpace = before.dropLast(trailingDQ)
                                        val isOpening = beforeSpace.isEmpty() ||
                                            beforeSpace.last().isWhitespace() ||
                                            beforeSpace.last() in "([{"
                                        if (!isOpening) {
                                            ic.deleteSurroundingText(trailingDQ, 0)
                                        }
                                    } else if (before.isNotEmpty() &&
                                        (before.last().isLetterOrDigit() ||
                                            before.last() in ".,!?:;)]}")
                                    ) {
                                        val quoteCount = before.count { it == '"' }
                                        if (quoteCount % 2 == 0) {
                                            // Opening quote, no
                                            // space before it yet:
                                            // insert one so it
                                            // does not attach to
                                            // the word before it.
                                            ic.commitText(" ", 1)
                                        }
                                        // Odd count = closing
                                        // quote: attach to the
                                        // word, commit as-is.
                                    }
                                } catch (e: Exception) {
                                    // As above: never break
                                    // typing for a quote.
                                }
                            }
                            // Code 39 parity (Wilson, Nov 3, 2026):
                            // a mark should not make the
                            // next word glue onto it if
                            // Space is forgotten ("word,
                            // next" -> "word, next", and
                            // the same for . ; : ! ?).
                            // A letter typed right after
                            // such a mark gets a space
                            // inserted before it; see
                            // lazySpaceMark() for the
                            // guards (password, email /
                            // URI, in-text email, digits).
                            // Code 40 (Wilson, Nov 4, 2026):
                            // that lazy space must behave
                            // exactly like tapping Space:
                            // after a sentence-ending
                            // mark (. ! ?) the letter
                            // itself is capitalized, the
                            // way the normal Space path's
                            // auto-shift capitalizes it.
                            // Without this, "hello. n"
                            // stayed lowercase — the
                            // auto-capitalization simply
                            // never fired on the lazy
                            // path, because no Space tap
                            // ran updateAutoShift().
                            // Clause marks (, ; :) do not
                            // capitalize, as before.
                            // Swiped words and next-word
                            // taps already capitalize
                            // via capitalizeForSentenceStart,
                            // so only this tap-letter
                            // path needed the fix.
                            val lazyMark = if (key.output.length == 1 &&
                                key.output[0].isLetter()
                            ) lazySpaceMark() else null
                            if (lazyMark != null) {
                                ic.commitText(" ", 1)
                            }
                            val letterOut = if (autoCapitalize &&
                                lazyMark in setOf('.', '!', '?')
                            ) {
                                key.output.uppercase()
                            } else {
                                key.output
                            }
                            ic.commitText(letterOut, 1)
                            // One-shot shift: a single (non-locked) shift,
                            // manual or automatic, applies to one letter only.
                            if (keyboardView.shiftOn && !keyboardView.shiftLock &&
                                key.output.length == 1 && key.output[0].isLetter()
                            ) {
                                keyboardView.shiftOn = false
                            }
                            // Code 49: a letter typed right after
                            // letters left in the field (a word being
                            // fixed) joins that whole word.
                            if (keyboardView.mode == KeyboardMode.LETTERS &&
                                key.output.length == 1 && key.output[0].isLetter()
                            ) {
                                syncTypedWordFromField()
                            }
                        }
                        KeyAction.SPACE -> handleSpace()
                        KeyAction.DELETE -> handleDelete()
                        KeyAction.ENTER -> {
                            // Code 44: a suggestion from an
                            // earlier word does not carry into
                            // this Enter press.
                            pendingCorrection = null
                            // Autocorrect on Enter, code 21: the
                            // last word before Enter used to be
                            // left uncorrected, because
                            // autocorrect only ran on Space —
                            // so a typo like "somtimes" at the
                            // end of a line stayed wrong. Now
                            // Enter runs the same contraction /
                            // correction as Space first, then
                            // sends Enter. Password fields are
                            // exempt, as with auto-capitalization.
                            val enterWord = keyboardView.typedWord
                            // Dec 14, 2026: the full password check
                            // (isPasswordField). This used its own
                            // two-type check, which missed web
                            // password fields (Chrome / WebView
                            // logins), so Enter there could turn a
                            // password's "i" into "I" or "dont"
                            // into "don't", and learn it.
                            if (enterWord.isNotEmpty() && !isPasswordField()) {
                                // Code 44: same field-word rule as
                                // Space — see handleSpace. The
                                // pronoun-I / rank / contraction /
                                // personal branches act on a whole
                                // word only; the correction check
                                // runs on the word actually in the
                                // field, so a backspace-and-retype
                                // fix never gains a doubled letter.
                                val enterFieldWord = fieldWordBeforeCursor()
                                val enterCheckWord = enterFieldWord ?: enterWord
                                val enterWholeWord = enterFieldWord == null ||
                                    enterFieldWord.lowercase() == enterWord.lowercase()
                                val enterPronounI = capitalizePronounI(enterWord)
                                if (enterWholeWord && enterPronounI != null && enterWord != enterPronounI) {
                                    ic.deleteSurroundingText(enterWord.length, 0)
                                    ic.commitText(enterPronounI, 1)
                                    recordCommittedWord(enterPronounI)
                                    lastCorrected = enterWord to enterPronounI
                                    lastCorrectedLearns = true
                                } else if (true) {
                                val enterContraction = Dictionary.CONTRACTIONS[enterWord.lowercase()]
                                val enterCased = Dictionary.specialCasing(enterWord.lowercase())
                                // Code 38: same personal-casing gap
                                // as Space — a tap-typed name kept
                                // its typed lowercase on Enter too.
                                val enterPersonalCased = personal.allPersonalWords()
                                    .firstOrNull { it.lowercase() == enterWord.lowercase() && it != enterWord }
                                if (enterWholeWord && enterCased != null && enterWord != enterCased) {
                                    ic.deleteSurroundingText(enterWord.length, 0)
                                    ic.commitText(enterCased, 1)
                                    recordCommittedWord(enterCased)
                                } else if (enterWholeWord && enterPersonalCased != null) {
                                    ic.deleteSurroundingText(enterWord.length, 0)
                                    ic.commitText(enterPersonalCased, 1)
                                    recordCommittedWord(enterPersonalCased)
                                } else if (enterWholeWord && enterContraction != null) {
                                    ic.deleteSurroundingText(enterWord.length, 0)
                                    ic.commitText(enterContraction, 1)
                                    recordCommittedWord(enterContraction)
                                    lastCorrected = enterWord to enterContraction
                                    lastCorrectedLearns = true
                                } else if (!Dictionary.isWord(enterCheckWord) &&
                                    !personal.isPersonal(enterCheckWord) &&
                                    enterCheckWord.all { it.code < 128 } &&
                                    // Code 44: same relaxed guard as
                                    // Space — a capital first letter
                                    // alone is auto-shift, not a
                                    // proper name; only capitals
                                    // past the first block the
                                    // suggestion.
                                    !enterCheckWord.drop(1).any { it.isUpperCase() }
                                ) {
                                    val enterFixedWord = Dictionary.bestCorrection(
                                        enterCheckWord, personal.allPersonalWords(),
                                        predictedNext(contextWordsBeforeCurrent())
                                    )
                                    val enterSplit = Dictionary.spaceSlipSplit(enterCheckWord)
                                    val enterCorrection = if (enterSplit != null &&
                                        (enterFixedWord == null || Dictionary.isCommonSplit(enterSplit))
                                    ) enterSplit else enterFixedWord
                                    if (enterCorrection != null && shouldAutoReplace(
                                            enterCheckWord, enterCorrection,
                                            predictedNext(contextWordsBeforeCurrent())
                                        )
                                    ) {
                                        // Code 49, auto-replace mode:
                                        // same as Space — swap now,
                                        // undo from the left slot or
                                        // Backspace.
                                        val enterFixed = Dictionary.specialCasing(enterCorrection.lowercase())
                                            ?: capitalizeForSentenceStart(enterCorrection, enterCheckWord.length)
                                        ic.deleteSurroundingText(enterCheckWord.length, 0)
                                        ic.commitText(enterFixed, 1)
                                        lastCorrected = enterCheckWord to enterFixed
                                        lastCorrectedLearns = true
                                        if (::strip.isInitialized) showSuggestionPopup(strip, enterFixed)
                                        recordCommittedWord(enterFixed.substringAfterLast(' '))
                                    } else if (enterCorrection != null) {
                                        // Code 44 (Wilson, Nov 9,
                                        // 2026): Enter is suggest-only
                                        // too — the word stays as
                                        // typed, the correction is
                                        // offered in the strip until
                                        // the next word starts.
                                        // Code 43's capitalization
                                        // fix stays: the suggestion
                                        // keeps a sentence-start
                                        // capital, like Space.
                                        val enterSuggestion = Dictionary.specialCasing(enterCorrection.lowercase())
                                            ?: capitalizeForSentenceStart(enterCorrection, enterCheckWord.length)
                                        pendingCorrection = enterCheckWord to enterSuggestion
                                        if (::strip.isInitialized) showSuggestionPopup(strip, enterSuggestion)
                                        learnWord(enterCheckWord)
                                        recordCommittedWord(enterWord)
                                    } else {
                                        learnWord(enterCheckWord)
                                        recordCommittedWord(enterWord)
                                    }
                                } else {
                                    learnWord(enterCheckWord)
                                    offerRealWordFix(enterCheckWord)
                                    recordCommittedWord(enterWord)
                                }
                                keyboardView.setTypedWord("")
                                refreshSuggestions("")
                                } // close else-if(true) pronoun-I wrapper
                            } else {
                                commitCurrentWordForLearning()
                            }
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                            updateAutoShift()
                        }
                        else -> Unit
                    }
                }
            }
        }

        keyboardView.onSwipeWord = { word ->
            lastKeyboardEditAt = SystemClock.uptimeMillis()
            lastSpaceTap = 0L
            // Code 44: a swiped word supersedes any pending
            // correction suggestion from an earlier word.
            pendingCorrection = null
            val ic = currentInputConnection
            // The word before this one, tapped or swiped, is checked
            // again below once this word is in.
            val earlierTap = lastSpaceWord
            lastSpaceWord = null
            val earlierSwipe = lastSwipedWord
            lastSwipedWord = null
            // Auto-space after a swiped word, Oct 29, 2026 (Wilson):
            // a landed swipe used to leave the cursor right after
            // the word, so the user still had to press Space before
            // the next word — and tap-typing or swiping the next
            // word without it joined it onto the swiped word. Now
            // the swipe commits "word " itself, so the next attempt
            // is automatically a fresh, separate word. Password
            // fields are the one exception: a trailing space there
            // would corrupt the password, so they get the word only.
            // Dec 14, 2026: the full password check, which also
            // covers web password fields (see Enter above).
            val isPassword = isPasswordField()
            // Contraction expansion, code 21: a swiped
            // "dont" becomes "don't", always lowercase.
            val swipedBase = Dictionary.CONTRACTIONS[word.lowercase()] ?: word
            val swipedWord = capitalizePronounI(swipedBase)
                ?: Dictionary.specialCasing(swipedBase.lowercase()) ?: swipedBase
            val committedForm = capitalizeForSentenceStart(swipedWord, 0)
            val text = committedForm +
                if (isPassword) "" else " "
            // Code 39 parity (Wilson, Nov 3, 2026): same
            // forgotten-space rule as a tap-typed
            // letter after a mark — a swiped word
            // right after , . ; : ! ? gets a space
            // before it, so it does not glue onto
            // the mark. Password fields exempt, as
            // above (see lazySpaceMark()); digits
            // are not words, so the "1,000" case
            // cannot arise here.
            if (!isPassword && lazySpaceMark() != null) {
                ic?.commitText(" ", 1)
            }
            // Learn from fixes: the text this word lands after.
            val swipePrefix = if (isPassword) "" else textBefore(ic)
            val fixed = if (isPassword) null else takeFix(swipePrefix, swipedWord)
            ic?.commitText(text, 1)
            // Code 37: if the swiped word has an
            // apostrophe twin ("well" -> "we'll"),
            // offer the twin in the left slot.
            // Do not auto-expand: "well" is a real
            // word, so guessing "we'll" would be
            // wrong just as often. The twin keeps
            // the committed word's capitalisation.
            val capFirst = committedForm.firstOrNull()?.isUpperCase() == true
            lastSwipeAlternative = if (isPassword) {
                null
            } else {
                Dictionary.apostropheTwin(swipedWord)?.let { twin ->
                    val twinForm = if (capFirst) {
                        twin.replaceFirstChar { it.uppercaseChar() }
                    } else twin
                    twinForm to committedForm
                } ?: keyboardView.lastSwipeAlternatives
                    // Code 48: no apostrophe twin, so offer the
                    // swipe's runner-up word in the left slot
                    // instead — one tap swaps it in, as Gboard
                    // does. Same casing as the committed word.
                    .firstOrNull { it.lowercase() != word.lowercase() }
                    ?.let { alt ->
                        val altBase = Dictionary.CONTRACTIONS[alt.lowercase()] ?: alt
                        val altWord = capitalizePronounI(altBase)
                            ?: Dictionary.specialCasing(altBase.lowercase()) ?: altBase
                        val altForm = if (capFirst) {
                            altWord.replaceFirstChar { it.uppercaseChar() }
                        } else altWord
                        if (altForm.lowercase() == committedForm.lowercase()) null
                        else altForm to committedForm
                    }
            }
            if (keyboardView.shiftOn && !keyboardView.shiftLock) {
                keyboardView.shiftOn = false
            }
            if (fixed != null) learnFix(fixed, swipedWord)
            recordCommittedWord(swipedWord)
            if (!isPasswordField()) learnWord(swipedWord)
            lastCommit = if (isPassword) null else CommitRecord(
                committedForm, swipePrefix, keyboardView.lastSwipeSample, null, SystemClock.uptimeMillis()
            )
            if (!isPassword) noteLikelyMiss(swipedWord, keyboardView.lastSwipeResults, keyboardView.lastSwipeSample)
            if (ic != null && !isPassword) {
                if (earlierSwipe != null) fixEarlierSwipe(ic, earlierSwipe, committedForm, " ")
                else if (earlierTap != null) fixEarlierWord(ic, earlierTap, committedForm, " ")
                val results = keyboardView.lastSwipeResults
                if (Dictionary.languageCode == "en" && results.size >= 2 &&
                    committedForm.equals(word, ignoreCase = true) &&
                    !personal.isPersonal(word)
                ) {
                    lastSwipedWord = SwipedWord(committedForm, results)
                }
            }
            // Private typing log: hold this swipe until the next word.
            flushSwipeLog()
            val sample = keyboardView.lastSwipeSample
            if (sample != null && typingLogOn() &&
                (swipedWord == swipedWord.lowercase() || swipedWord == "I") &&
                !personal.isPersonal(swipedBase)
            ) {
                pendingSwipeLog = sample to swipedBase.lowercase()
            }
            keyboardView.personalWords = personal.allPersonalWords()
            keyboardView.setTypedWord("")
            refreshSuggestions("")
            updateAutoShift()
        }

        // Code 36, delete-word gesture: delete the
        // word before the cursor, plus one trailing
        // space if there is one, so "hello " + slide
        // leaves the cursor after the previous word,
        // not after a stray space. Never deletes
        // past a word boundary, and never breaks
        // typing if the field cannot report text.
        keyboardView.onDeleteWord = {
            lastKeyboardEditAt = SystemClock.uptimeMillis()
            try {
                val ic = currentInputConnection
                val before = ic?.getTextBeforeCursor(100, 0)?.toString() ?: ""
                if (before.isNotEmpty()) {
                    var toDelete = before
                    var trailingSpace = 0
                    if (toDelete.endsWith(" ")) {
                        trailingSpace = 1
                        toDelete = toDelete.dropLast(1)
                    }
                    val lastSpace = toDelete.lastIndexOf(' ')
                    val wordLen = if (lastSpace >= 0) toDelete.length - lastSpace - 1 else toDelete.length
                    if (wordLen > 0) {
                        ic?.deleteSurroundingText(wordLen + trailingSpace, 0)
                    } else if (trailingSpace > 0) {
                        ic?.deleteSurroundingText(1, 0)
                    }
                }
            } catch (e: Exception) {
                // Deleting a word must never break typing.
            }
            // Dec 14, 2026: the word in progress is gone with it.
            pendingCorrection = null
            lastCorrected = null
            keyboardView.setTypedWord("")
            updateAutoShift()
        }

        keyboardView.onCursorMove = { delta ->
            val ic = currentInputConnection
            if (ic != null) {
                val extracted = ic.getExtractedText(
                    android.view.inputmethod.ExtractedTextRequest(), 0
                )
                if (extracted != null) {
                    val pos = (extracted.selectionStart + delta)
                        .coerceIn(0, extracted.text.length)
                    ic.setSelection(pos, pos)
                    // Code 49: the word now before the cursor
                    // is the word being typed.
                    lastCorrected = null
                    pendingCorrection = null
                    syncTypedWordFromField()
                }
            }
        }

        // Vertical space-cursor: send the system's line-up / line-down
        // key, so the app moves the cursor by its own (wrapped) lines
        // instead of the keyboard guessing at the app's layout.
        keyboardView.onCursorLineMove = { lines ->
            val ic = currentInputConnection
            if (ic != null) {
                val keyCode = if (lines > 0) KeyEvent.KEYCODE_DPAD_DOWN
                    else KeyEvent.KEYCODE_DPAD_UP
                repeat(kotlin.math.abs(lines)) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                }
            }
        }

        val oneHanded = settings.getString("one_handed", "full") ?: "full"
        keyboardView.sizeScale = if (oneHanded == "micro") MICRO_KEY_SCALE else 1f
        if (oneHanded == "floating" || oneHanded == "micro") return buildFloatingView(settings, oneHanded == "micro")
        floatingRoot = null
        floatingCard = null

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(autofillRow)
            addView(strip)
            addView(clipboardPanel)
            addView(gifPanel)
            // One-handed mode: shrink the keyboard to 85% width,
            // pinned left or right. Full width is the default.
            if (oneHanded != "full") {
                val screenW = resources.displayMetrics.widthPixels
                keyboardView.layoutParams = LinearLayout.LayoutParams(
                    (screenW * 0.85).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = if (oneHanded == "left") Gravity.START else Gravity.END
                }
            }
            addView(keyboardView)
        }
    }

    /**
     * The floating keyboard: a rounded card (drag handle, strip, panels,
     * keys) at a remembered spot inside a transparent, full-height input
     * view. onComputeInsets lets touches outside the card through to the
     * app and keeps the app from resizing. Width is 85% of the screen, at
     * most 560dp, so it stays a card on a tablet.
     *
     * Ported Dec 2026 from the Nov 25 branch material-you-floating
     * (Wilson: "Yes, add it"). The keys inside the card are the same
     * KeyboardView, so tap points, key geometry, the touch model and
     * the tap and swipe checks work exactly as in full width: they all
     * use the view's own coordinates and key sizes.
     */
    private fun buildFloatingView(settings: android.content.SharedPreferences, micro: Boolean = false): View {
        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        // Micro (Dec 2026, experimental, for swipe): about half the
        // width, at most MICRO_MAX_WIDTH_DP, with shorter rows.
        val cardW = if (micro) minOf((screenW * 0.5).toInt(), (MICRO_MAX_WIDTH_DP * density).toInt())
            else minOf((screenW * 0.85).toInt(), (560 * density).toInt())
        val radius = 16 * density
        // Dec 18, 2026: before the layer fix, dragging the card saved a
        // height of 0 (the layer had no room above the card), which would
        // now put the card at the very top. Start it at the bottom once.
        if (!settings.getBoolean("float_layer_fixed", false)) {
            settings.edit().putFloat("float_y", 1f).putBoolean("float_layer_fixed", true).apply()
        }

        val handle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (26 * density).toInt()
            )
            setBackgroundColor(theme.strip)
            addView(View(this@PressPopIME).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 3 * density
                    setColor(theme.hint)
                }
                layoutParams = FrameLayout.LayoutParams(
                    (44 * density).toInt(), (5 * density).toInt(), Gravity.CENTER
                )
            })
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(theme.background)
                setStroke((1 * density).toInt(), theme.edge)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = 8 * density
            addView(autofillRow)
            addView(handle)
            addView(strip)
            addView(clipboardPanel)
            addView(gifPanel)
            keyboardView.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(keyboardView)
            layoutParams = FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Android wraps the input view in a frame that is only as tall as
        // its contents, which overrides any height set here, so the layer
        // claims the full height while measuring (ViewSettings.floatingLayerHeight).
        val root = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = View.MeasureSpec.getMode(heightMeasureSpec)
                val h = ViewSettings.floatingLayerHeight(
                    View.MeasureSpec.getSize(heightMeasureSpec),
                    mode != View.MeasureSpec.UNSPECIFIED,
                    screenH
                )
                super.onMeasure(
                    widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                )
            }
        }.apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screenH)
            setBackgroundColor(Color.TRANSPARENT)
            addView(card)
        }
        floatingRoot = root
        floatingCard = card

        // The part of the input view that is really on screen: the system
        // can give the keyboard window less than the full screen height
        // (navigation bar, landscape), and the card must stay inside it.
        fun usableHeight(): Int {
            val loc = IntArray(2)
            root.getLocationInWindow(loc)
            val windowH = root.rootView.height
            return if (windowH > 0) minOf(root.height, windowH - loc[1]) else root.height
        }

        // Where the card goes, kept as fractions of the free space so it
        // survives rotation: 0.5 / 1.0 is centered at the bottom.
        fun place(fx: Float, fy: Float) {
            val freeX = (root.width - card.width).coerceAtLeast(0)
            val freeY = (usableHeight() - card.height - (16 * density).toInt()).coerceAtLeast(0)
            val params = card.layoutParams as FrameLayout.LayoutParams
            params.leftMargin = (freeX * fx.coerceIn(0f, 1f)).toInt()
            params.topMargin = (freeY * fy.coerceIn(0f, 1f)).toInt()
            card.layoutParams = params
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) {
                root.post {
                    place(
                        settings.getFloat("float_x", 0.5f),
                        settings.getFloat("float_y", 1f)
                    )
                }
            }
        }
        card.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            // The card's height changes with panels (clipboard, GIFs):
            // keep it on screen.
            if (b - t != ob - ot) root.post {
                place(settings.getFloat("float_x", 0.5f), settings.getFloat("float_y", 1f))
            }
        }

        var downX = 0f
        var downY = 0f
        var startLeft = 0
        var startTop = 0
        handle.setOnTouchListener { _, event ->
            val params = card.layoutParams as FrameLayout.LayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startLeft = params.leftMargin
                    startTop = params.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxLeft = (root.width - card.width).coerceAtLeast(0)
                    val maxTop = (usableHeight() - card.height).coerceAtLeast(0)
                    params.leftMargin = (startLeft + (event.rawX - downX)).toInt().coerceIn(0, maxLeft)
                    params.topMargin = (startTop + (event.rawY - downY)).toInt().coerceIn(0, maxTop)
                    card.layoutParams = params
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val freeX = (root.width - card.width).coerceAtLeast(1)
                    val freeY = (usableHeight() - card.height - (16 * density).toInt()).coerceAtLeast(1)
                    settings.edit()
                        .putFloat("float_x", params.leftMargin.toFloat() / freeX)
                        .putFloat("float_y", params.topMargin.toFloat() / freeY)
                        .apply()
                    true
                }
                else -> false
            }
        }
        return root
    }

    private fun languageLabel(): String = when (Dictionary.languageCode) {
        "tl" -> "TL"
        "es" -> "ES"
        "custom" -> Dictionary.customLanguageName.take(2).uppercase().ifEmpty { "CU" }
        else -> "EN"
    }

    private fun languageName(): String = when (Dictionary.languageCode) {
        "tl" -> "Tagalog"
        "es" -> "Spanish"
        "custom" -> Dictionary.customLanguageName.ifEmpty { "Custom" }
        else -> "English"
    }

    private fun toggleLanguage() {
        val options = mutableListOf("en", "tl", "es")
        if (Dictionary.customWords.isNotEmpty()) options.add("custom")
        val current = Dictionary.languageCode
        val currentIndex = options.indexOf(current)
        val nextIndex = if (currentIndex < 0 || currentIndex + 1 >= options.size) 0 else currentIndex + 1
        val next = options[nextIndex]
        Dictionary.languageCode = next
        getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .edit().putString("language_code", next).apply()
        if (::languageButton.isInitialized) {
            languageButton.text = languageLabel()
        }
        Toast.makeText(this, "Language: ${languageName()}", Toast.LENGTH_SHORT).show()
        if (::keyboardView.isInitialized) {
            keyboardView.setTypedWord("")
            refreshSuggestions("")
        }
    }

    private fun toggleGifPanel() {
        if (!::gifPanel.isInitialized) return
        if (gifPanel.visibility == View.VISIBLE) {
            closeGifPanel()
            return
        }
        gifMode = true
        gifQuery = ""
        gifQueryText.text = "Search GIFs…"
        gifInfoText.text = "Type a search with the keyboard, then tap Search. Tap a GIF to insert it."
        gifGrid.removeAllViews()
        gifPanel.visibility = View.VISIBLE
        if (::keyboardView.isInitialized) keyboardView.mode = KeyboardMode.LETTERS
    }

    private fun closeGifPanel() {
        gifMode = false
        gifQuery = ""
        if (::gifPanel.isInitialized) gifPanel.visibility = View.GONE
        if (::keyboardView.isInitialized) {
            keyboardView.mode = KeyboardMode.LETTERS
            // Letters typed into the GIF search also fed typedWord;
            // drop them so they do not leak into the next word.
            keyboardView.setTypedWord("")
        }
    }

    private fun handleGifKey(key: Key) {
        when (key.action) {
            KeyAction.CHAR -> {
                gifQuery += key.output
                gifQueryText.text = gifQuery
            }
            KeyAction.SPACE -> {
                gifQuery += " "
                gifQueryText.text = gifQuery
            }
            KeyAction.DELETE -> {
                gifQuery = gifQuery.dropLast(1)
                gifQueryText.text = gifQuery.ifEmpty { "Search GIFs…" }
            }
            KeyAction.ENTER -> searchGifs()
            else -> Unit
        }
    }

    private fun searchGifs() {
        val apiKey = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .getString("tenor_api_key", "") ?: ""
        if (apiKey.isBlank()) {
            gifInfoText.text = "Enter a free Tenor API key in the SafePop app first (Tenor API key setting), then search again."
            return
        }
        val query = gifQuery.trim().ifEmpty { "happy" } +
            if (gifStickerMode) " sticker" else ""
        gifInfoText.text = "Searching…"
        Thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val url = URL(
                    "https://tenor.googleapis.com/v2/search?q=$encoded" +
                        "&key=$apiKey&client_key=presspop&limit=8&media_filter=tinygif,gif"
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().readText()
                val results = JSONObject(body).getJSONArray("results")
                val items = mutableListOf<Pair<String, String>>()
                for (i in 0 until results.length()) {
                    val formats = results.getJSONObject(i).getJSONObject("media_formats")
                    val tiny = formats.optJSONObject("tinygif")?.optString("url") ?: ""
                    val full = formats.optJSONObject("gif")?.optString("url") ?: tiny
                    if (tiny.isNotEmpty() && full.isNotEmpty()) items.add(tiny to full)
                }
                gifGrid.post {
                    gifGrid.removeAllViews()
                    if (items.isEmpty()) {
                        gifInfoText.text = "No GIFs found for that search."
                        return@post
                    }
                    gifInfoText.text = "Tap a GIF to insert it."
                    val size = (80 * resources.displayMetrics.density).toInt()
                    for ((tiny, full) in items) {
                        val imageView = ImageView(this).apply {
                            layoutParams = GridLayout.LayoutParams().apply {
                                width = size
                                height = size
                                setMargins(8, 8, 8, 8)
                            }
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setOnClickListener { insertGif(full) }
                        }
                        gifGrid.addView(imageView)
                        Thread {
                            try {
                                val bitmap = BitmapFactory.decodeStream(URL(tiny).openStream())
                                imageView.post { imageView.setImageBitmap(bitmap) }
                            } catch (e: Exception) {
                                // Leave that thumbnail blank; the rest still work.
                            }
                        }.start()
                    }
                }
            } catch (e: Exception) {
                gifGrid.post {
                    gifInfoText.text = "GIF search failed. Check your connection and API key."
                }
            }
        }.start()
    }

    private fun insertGif(gifUrl: String) {
        val editorInfo = currentInputEditorInfo
        val mimeTypes = editorInfo?.contentMimeTypes ?: emptyArray()
        if (!mimeTypes.contains("image/gif")) {
            Toast.makeText(
                this,
                "This app doesn't accept GIFs. Try Messages or WhatsApp.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val ic = currentInputConnection ?: return
        Thread {
            try {
                val bytes = URL(gifUrl).openStream().readBytes()
                val file = File(cacheDir, "presspop_gif_${System.currentTimeMillis()}.gif")
                FileOutputStream(file).use { it.write(bytes) }
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val info = InputContentInfoCompat(
                    uri,
                    ClipDescription("GIF", arrayOf("image/gif")),
                    null
                )
                val ok = InputConnectionCompat.commitContent(ic, editorInfo, info, 0, null)
                gifGrid.post {
                    if (ok) {
                        closeGifPanel()
                    } else {
                        Toast.makeText(
                            this,
                            "That app refused the GIF. Try Messages or WhatsApp.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                gifGrid.post {
                    Toast.makeText(this, "Could not download that GIF.", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun handleVoice() {
        // Code 37 offline voice mode: "offline" in
        // presspop_settings voice_mode. If the model is
        // not downloaded, say so and do NOT fall back
        // silently to the system recognizer — that would
        // send audio to a cloud service the user just
        // opted out of. Tapping the mic a second time
        // finishes an offline recording and transcribes
        // it; tapping again in system mode stops it.
        val offlineMode = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .getString("voice_mode", "system") == "offline"
        if (offlineMode) {
            if (offlineVoice.listening) {
                offlineVoice.stop()
                return
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(
                    this,
                    "Allow microphone in the SafePop app first, then tap the mic again.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            if (!offlineVoice.isAvailable()) {
                Toast.makeText(
                    this,
                    "Download the offline voice model in the SafePop app first, then tap the mic again.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            if (::strip.isInitialized) suggestionViews.getOrNull(0)?.text = "Listening…"
            offlineVoice.start()
            return
        }
        if (voice.listening) {
            voice.stop()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                this,
                "Allow microphone in the SafePop app first, then tap the mic again.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (::strip.isInitialized) suggestionViews.getOrNull(0)?.text = "Listening…"
        voice.start()
    }

    private fun toggleClipboardPanel() {
        if (!::clipboardPanel.isInitialized) return
        if (clipboardPanel.visibility == View.VISIBLE) {
            clipboardPanel.visibility = View.GONE
            return
        }
        rebuildClipboardPanel()
        clipboardPanel.visibility = View.VISIBLE
    }

    private fun rebuildClipboardPanel() {
        clipboardPanel.removeAllViews()
        fun addRow(text: String, onClick: (() -> Unit)? = null) {
            TextView(this).apply {
                this.text = text
                textSize = 16f
                setTextColor(theme.text)
                setPadding(24, 16, 24, 16)
                maxLines = 1
                if (onClick != null) setOnClickListener { onClick() }
                clipboardPanel.addView(this)
            }
        }
        addRow("Clipboard — tap an item to paste (stored on this device only)")
        val items = clipboard.all()
        if (items.isEmpty()) {
            addRow("Clipboard history is empty.")
        } else {
            for (item in items.take(5)) {
                addRow(item.take(60)) {
                    currentInputConnection?.commitText(item, 1)
                    clipboardPanel.visibility = View.GONE
                }
            }
        }
        addRow("Clear clipboard history") {
            clipboard.clear()
            rebuildClipboardPanel()
        }
    }

    // Auto-capitalization: the next letter is capitalized at the
    // start of a field, after ". ", "? ", "! ", or a newline.
    // updateAutoShift() only ever turns shift ON, so it never
    // overrides a manual shift choice; the one-shot rule in onKey
    // turns a non-locked shift back off after one letter.
    private fun isSentenceStart(text: CharSequence?): Boolean {
        if (text == null) return false
        val trimmed = text.trimEnd()
        return trimmed.isEmpty() || trimmed.last() in ".?!\n"
    }

    // Code 44 (Wilson, Nov 9, 2026): capitals belong only
    // at a real sentence start — an empty field, or after
    // . ? ! — never after a bare newline, which is a new
    // line, not a new sentence. The old code used
    // isSentenceStart here, so backspacing to fix a word
    // at the start of a line turned shift on and the first
    // retyped letter came out capital, and he had to erase
    // it again. Prediction context still uses
    // isSentenceStart above — a newline does end a
    // prediction phrase, it just is not a capital.
    private fun isCapitalizeStart(text: CharSequence?): Boolean {
        if (text == null) return false
        val trimmed = text.trimEnd()
        return trimmed.isEmpty() || trimmed.last() in ".?!"
    }

    // Code 44: the word actually in the field right
    // before the cursor, letters and apostrophes only.
    // typedWord only knows what was typed since the
    // last space — after a backspace-and-retype fix it
    // is shorter than the word in the field (he leaves
    // the "h" and retypes "ello", so typedWord is
    // "ello" while the field holds "hello"). Reading
    // the field word is what stops autocorrect adding
    // a letter that is already there. Null when the
    // field cannot be read; callers fall back to
    // typedWord then.
    private fun fieldWordBeforeCursor(): String? {
        val ic = currentInputConnection ?: return null
        val before = try {
            ic.getTextBeforeCursor(64, 0)?.toString()
        } catch (e: Exception) {
            null
        } ?: return null
        val run = before.takeLastWhile { it.isLetter() || it == '\'' }
        return run.ifEmpty { null }
    }

    // Code 50 (Wilson, Nov 18, 2026: "It will sometimes capitalize
    // even when I'm backspacing to a word I want to fix"): this used
    // to only ever turn shift ON. Backspacing "home. " to "home."
    // turned it on (the text ended with a period), and deleting the
    // period left it on, so the fixed word came out "homeS". Now:
    // - auto-shift needs a REAL sentence start: an empty field, or
    //   . ? ! followed by a space. Right after a bare mark ("home.|")
    //   the user is editing, not starting a sentence (a letter typed
    //   there still gets its capital through the lazy-space rule).
    // - a shift that THIS function turned on is turned back off as
    //   soon as the cursor is no longer at a sentence start. A shift
    //   the user tapped is never touched.
    private var autoShifted = false

    private fun updateAutoShift() {
        if (!autoCapitalize || !::keyboardView.isInitialized ||
            keyboardView.shiftLock
        ) return
        // A word in progress is never a sentence start, whatever a
        // late report of the field's text says.
        if (keyboardView.typedWord.isNotEmpty()) return
        val ic = currentInputConnection ?: return
        val before = try {
            ic.getTextBeforeCursor(64, 0)
        } catch (e: Exception) {
            null
        } ?: return
        val atStart = before.isBlank() ||
            (before.last().isWhitespace() && before.trimEnd().lastOrNull() in setOf('.', '?', '!'))
        if (atStart) {
            if (!keyboardView.shiftOn) {
                keyboardView.shiftOn = true
                autoShifted = true
            }
        } else if (autoShifted && keyboardView.shiftOn) {
            keyboardView.shiftOn = false
            autoShifted = false
        } else {
            autoShifted = false
        }
    }

    // Code 39 parity (Wilson, Nov 3, 2026): lazy auto-space after
    // punctuation, shared by tap letters, swiped words, and
    // next-word taps. True when the character right before the
    // cursor is a clause/sentence mark and a space belongs before
    // the next word. Lazy, not immediate: nothing is added when
    // the mark itself is typed, so pressing Space as usual never
    // double-spaces. Guards, all fail-safe (cannot read text ->
    // no space, word as-is): password fields, where a space
    // would corrupt the password; email / URI fields, where an
    // address or domain must never gain a space; and a period
    // inside an email typed in a prose field, where the token
    // before the cursor contains '@', so "test@pm.me" stays
    // whole. Digits are exempt by the callers (letters / words
    // only), so "1,000", "3.14", and "5:00" stay whole.
    // Known trade-off, same as other keyboards' auto-space: a
    // bare domain typed in a prose field ("example.com") will
    // gain a space after the dot, because prose and a domain
    // are indistinguishable at that point.
    // Code 40: returns the mark itself, not just true/false,
    // because the tap-letter path needs to know WHICH mark
    // it was — a sentence-ending mark (. ! ?) capitalizes
    // the letter that follows, a clause mark (, ; :) does
    // not. Callers that only need the yes/no answer test
    // the result against null.
    private fun lazySpaceMark(): Char? {
        if (isPasswordField()) return null
        val type = currentInputEditorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        val variation = type and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_URI) return null
        val ic = currentInputConnection ?: return null
        val before = try {
            ic.getTextBeforeCursor(128, 0)?.toString() ?: ""
        } catch (e: Exception) {
            return null
        }
        if (before.isEmpty()) return null
        val mark = before.last()
        if (mark !in setOf(',', '.', ';', ':', '!', '?')) return null
        if (mark == '.') {
            val token = before.split(' ', '\n', '\t').last()
            if ('@' in token) return null
        }
        return mark
    }

    // Capitalize [word] when it starts a sentence. [charsBeforeWord]
    // is how many characters of already-committed text belong to the
    // word being replaced (0 for a swipe word, which is not typed yet).
    private fun capitalizeForSentenceStart(word: String, charsBeforeWord: Int): String {
        if (!autoCapitalize || word.isEmpty()) return word
        // Code 25: contractions never get a sentence-start
        // capital, per Wilson's original "Dont put caps" —
        // dont -> don't, im -> i'm, even at a sentence
        // start. Normal words still capitalize there.
        if (word.lowercase() in Dictionary.CONTRACTIONS.values) return word
        val ic = currentInputConnection ?: return word
        val before = try {
            ic.getTextBeforeCursor(charsBeforeWord + 64, 0)?.toString()
        } catch (e: Exception) {
            null
        } ?: return if (keyboardView.typedWordHadUpper) {
            // Code 43: the field could not be read, so the
            // sentence-start check cannot run — but the user
            // typed a capital letter, so the correction must
            // not strip it. Without this fallback the
            // correction came out lowercase.
            word.replaceFirstChar { it.uppercaseChar() }
        } else {
            word
        }
        val beforeWord = before.dropLast(charsBeforeWord.coerceAtMost(before.length))
        return if (isCapitalizeStart(beforeWord)) {
            word.replaceFirstChar { it.uppercaseChar() }
        } else {
            word
        }
    }

    // Confident autocorrect (Wilson, Dec 14, 2026: "Only confident
    // fixes, one-tap undo"). Auto-replace mode (code 49) used to
    // swap in ANY correction it found, which is why it was risky
    // to leave on; now it swaps only a fix that is clearly right
    // (teh -> the, realy -> really, "inthe" -> "in the"), and
    // anything less sure stays a one-tap suggestion in the strip,
    // exactly as in suggest-only mode. The typed word stays in the
    // left slot and on Backspace to undo, as before. Never in a
    // password, email, URL or search-filter field, and never for a
    // capitalized word mid-sentence, which is most likely a name.
    private fun autocorrectAllowed(): Boolean {
        if (isPasswordField()) return false
        val type = currentInputEditorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER -> false
            else -> true
        }
    }

    // Auto-replace may run at all for this word: the setting is on,
    // the field allows it, and a capital first letter is only the
    // sentence-start capital, not a name typed mid-sentence.
    private fun autoReplaceGate(typed: String): Boolean {
        if (!autoReplaceOn() || typed.isEmpty() || !autocorrectAllowed()) return false
        if (typed.lowercase() == keepAsTyped) return false
        if (typed[0].isUpperCase()) {
            val before = try {
                currentInputConnection?.getTextBeforeCursor(typed.length + 64, 0)?.toString()
            } catch (e: Exception) {
                null
            } ?: return false
            if (!isCapitalizeStart(before.dropLast(typed.length.coerceAtMost(before.length)))) return false
        }
        return true
    }

    // Touch-aware word check (Dec 15, 2026). The old check at Space
    // only saw the letters the keys snapped to, so a tap that landed
    // on the edge between two keys counted the same as a tap dead on
    // the wrong key. This reads where each letter was really touched
    // and scores every nearby word by how well the touches fit it,
    // plus how common it is and what the sentence predicts. In tests
    // with simulated typing it cut wrong words by more than half and
    // never changed a cleanly typed real word. Null when the touches
    // of this word are not all known (swiped, edited in the field,
    // another page), so the old check runs instead.
    private fun tapCheck(word: String, wholeWord: Boolean): TapDecoder.Result? {
        if (!wholeWord || !::keyboardView.isInitialized) return null
        val taps = keyboardView.currentWordTaps() ?: return null
        if (taps.size != word.length) return null
        if (Dictionary.languageCode != "en") return null
        val geo = keyboardView.letterGeometry() ?: return null
        return try {
            val adjusted = touchModel.adjustedCenters(
                geo.keys.mapValues { TouchModel.Pt(it.value.x, it.value.y) }, geo.keyW, geo.keyH
            ).mapValues { TapDecoder.Pt(it.value.x, it.value.y) }
            val context = HashMap<String, Int>()
            for ((i, w) in predictedNext(contextWordsBeforeCurrent()).withIndex()) {
                context.putIfAbsent(w.lowercase(), i)
            }
            val prev = contextWordsBeforeCurrent().lastOrNull()
            val (words, lower) = Dictionary.swipeCandidates()
            TapDecoder.decode(
                taps, adjusted, geo.keyW, geo.keyH, words, lower,
                Dictionary.swipeRanks(), personal.allPersonalWords(), context,
                nextProb = if (prev != null) pairProbFor(prev) else emptyMap(),
                memory = if (learningAllowed()) tapFixes.bonuses(String(CharArray(taps.size) { taps[it].ch.lowercaseChar() })) else emptyMap()
            )
        } catch (e: Exception) {
            null
        }
    }

    // Learn where this user's taps land, from a word they kept. Not
    // in Incognito, and only when the kept word has one letter per
    // tap (TouchModel checks that, and skips taps far off the word).
    private fun learnTouches(taps: List<TapDecoder.Tap>?, geo: KeyboardView.LetterGeometry?, kept: String?) {
        if (taps == null || geo == null || kept.isNullOrEmpty()) return
        val incognito = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            .getBoolean("incognito", false)
        if (incognito) return
        try {
            touchModel.learn(
                taps.map { TouchModel.Tap(it.x, it.y) }, kept.lowercase(),
                geo.keys.mapValues { TouchModel.Pt(it.value.x, it.value.y) }, geo.keyW, geo.keyH
            )
            if (++touchModelDirty >= 20) saveTouchModel()
        } catch (e: Exception) {
            // Learning is a bonus; a bad sample is simply skipped.
        }
    }

    private fun saveTouchModel() {
        if (checkTouchModelReset()) return
        if (touchModelDirty == 0) return
        touchModelDirty = 0
        getSharedPreferences("presspop_settings", MODE_PRIVATE).edit()
            .putString("touch_model", touchModel.toString()).apply()
    }

    private fun shouldAutoReplace(typed: String, correction: String, boost: List<String>): Boolean {
        if (!autoReplaceGate(typed)) return false
        if (' ' in correction) return Dictionary.isCommonSplit(correction)
        val sure = Dictionary.confidentCorrection(typed, personal.allPersonalWords(), boost)
        return sure != null && sure.equals(correction, ignoreCase = true)
    }

    // Backspace: if text is highlighted, one tap deletes the whole
    // selection — the old code only ever deleted one character before
    // the cursor (deleteSurroundingText ignores a selection), so a
    // highlighted word or sentence survived backspace.
    // Backspace undo, code 24 (Wilson: "Can we add undos
    // for autocorrect?"): the old undo only worked by
    // tapping the left suggestion slot, and only before
    // typing the next word — and backspace deleted a
    // character instead of undoing. Now, if the cursor
    // is still right after a correction plus its space
    // (Space correction) or newline (Enter correction),
    // and no new word is being typed, the FIRST Delete
    // restores the original word in full, and learns it
    // as a personal word so it is never re-corrected.
    // A second Delete then deletes normally.
    // Fixes undone once with Backspace (lowercase, this session only),
    // and the one just undone, which the next Space must not fix again.
    private val undoneOnce = HashSet<String>()
    private var keepAsTyped: String? = null

    // The word to learn from an undo. Only a capital from a sentence
    // start is ever autocorrected (see autoReplaceGate), so the capital
    // is not part of the word: saving "Teh" put it mid-sentence too.
    private fun undoneWord(typed: String): String =
        typed.substringBefore(' ').replaceFirstChar { it.lowercase() }

    private fun tryUndoLastCorrection(): Boolean {
        if (isPasswordField()) return false
        val corrected = lastCorrected ?: return false
        if (keyboardView.typedWord.isNotEmpty()) return false
        val ic = currentInputConnection ?: return false
        val before = try {
            ic.getTextBeforeCursor(corrected.second.length + 2, 0)?.toString()
        } catch (e: Exception) {
            null
        } ?: return false
        val terminator = when {
            before.endsWith(corrected.second + " ") -> " "
            before.endsWith(corrected.second + "\n") -> "\n"
            else -> return false
        }
        ic.deleteSurroundingText(corrected.second.length + 1, 0)
        ic.commitText(corrected.first + terminator, 1)
        // A whole-word fix holds two words ("yell you" -> "tell you");
        // only the first was changed, so only it is learned.
        // Dec 22, 2026: one Backspace no longer teaches the word for good.
        // Backspace after a fix is often just Backspace, and each one
        // turned autocorrect off for that typo forever ("teh" became a
        // personal word). The word is kept this time; undoing the same
        // fix a second time, or tapping the left slot, learns it.
        if (lastCorrectedLearns) {
            val kept = undoneWord(corrected.first)
            if (!undoneOnce.add(kept.lowercase())) personal.addManual(kept)
            else keepAsTyped = kept.lowercase()
        }
        undoCommittedSwap(corrected)
        keyboardView.personalWords = personal.allPersonalWords()
        lastCorrected = null
        keyboardView.setTypedWord("")
        refreshSuggestions("")
        return true
    }

    // After an undo, the recent words and pairs go back to what was
    // typed (one word, or the first of a whole-word fix's two).
    private fun undoCommittedSwap(corrected: Pair<String, String>) {
        val a = corrected.second
        val b = corrected.first
        if (' ' in a && ' ' in b) swapCommittedWord(a.substringBefore(' '), b.substringBefore(' '))
        else if (' ' !in a && ' ' !in b) swapCommittedWord(a, b)
    }

    private fun handleDelete() {
        // A word deleted right after its swipe was not the word meant.
        pendingSwipeLog = null
        if (tryUndoLastCorrection()) return
        val ic = currentInputConnection ?: return
        val extracted = try {
            ic.getExtractedText(
                android.view.inputmethod.ExtractedTextRequest(), 0
            )
        } catch (e: Exception) {
            null
        }
        if (extracted != null && extracted.selectionStart >= 0 &&
            extracted.selectionEnd > extracted.selectionStart
        ) {
            ic.commitText("", 1)
            keyboardView.setTypedWord("")
            lastCorrected = null
            refreshSuggestions("")
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        // Code 49: backspacing into a word makes that whole word
        // the word being typed, so suggestions and autocorrect see
        // "hel" after deleting "lo" from "hello", not nothing.
        syncTypedWordFromField()
        updateAutoShift()
    }

    // Dec 14, 2026: a double-tapped Space only becomes ". " right
    // after a word or a number ("hi  " -> "hi. "). After a comma or
    // another mark it gave "hi,. ", and at the start of a field a
    // lone ". " — Gboard and iOS just type the second space there.
    private fun endsWithWordThenSpaces(ic: android.view.inputmethod.InputConnection): Boolean {
        val before = try {
            ic.getTextBeforeCursor(32, 0)?.toString()
        } catch (e: Exception) {
            null
        } ?: return false
        val trimmed = before.trimEnd(' ')
        if (trimmed.length == before.length || trimmed.isEmpty()) return false
        val last = trimmed.last()
        return last.isLetterOrDigit() || last == '\'' || last == '"' || last == ')'
    }

    private fun handleSpace() {
        val ic = currentInputConnection ?: return
        val word = keyboardView.typedWord
        val now = SystemClock.uptimeMillis()

        // Double-tap Space -> ". " (only if the last thing typed was
        // a word followed by a single space, i.e. a tap just before).
        // Code 39 (Wilson, Nov 3, 2026): after a swipe, the text
        // already ends with the swipe's auto-space, so the first
        // Space tap adds a second space — and deleting only one
        // space here left "word . " instead of "word. ". Delete
        // every trailing space before the period, so the period
        // always lands directly after the word, however many
        // spaces are trailing. Falls back to deleting one space
        // if the field cannot report the text before the cursor.
        // Dec 22, 2026: any field but a password, as before v53, and
        // 1.1 seconds between the taps, as on stock Android (was 0.4).
        // Any other key, swipe or suggestion in between resets it.
        if (word.isEmpty() && now - lastSpaceTap < DOUBLE_SPACE_MS &&
            !FieldRules.isPassword(currentInputEditorInfo?.inputType ?: 0) &&
            endsWithWordThenSpaces(ic)
        ) {
            var spacesToDelete = 1
            try {
                val before = ic.getTextBeforeCursor(32, 0)?.toString()
                if (before != null) {
                    val trailing = before.reversed().takeWhile { it == ' ' }.length
                    if (trailing > 0) spacesToDelete = trailing
                }
            } catch (e: Exception) {
                // Keep the one-space fallback above.
            }
            ic.deleteSurroundingText(spacesToDelete, 0)
            ic.commitText(". ", 1)
            lastSpaceTap = 0L
            updateAutoShift()
            return
        }
        lastSpaceTap = now
        // Code 44: a suggestion from an earlier word does
        // not carry into this Space press — the suggest
        // branch below sets a fresh one if this word
        // earns one.
        pendingCorrection = null
        var committedWordThisSpace: String? = null
        // Where each letter of this word was touched, read before the
        // word is cleared, to check it and to learn from what is kept.
        val spaceTaps = if (word.isNotEmpty() && !isPasswordField()) keyboardView.currentWordTaps() else null
        val spaceGeo = if (spaceTaps != null) keyboardView.letterGeometry() else null
        // The word before this one, if Space left it as tapped: it is
        // checked again below, now that this word is known.
        val earlier = lastSpaceWord
        lastSpaceWord = null
        val earlierSwipe = lastSwipedWord
        lastSwipedWord = null
        val wordsBefore = if (spaceTaps != null) contextWordsBeforeCurrent() else emptyList()

        // Code 26: in a password field, Space is just a
        // space. No contraction, rank casing, or
        // autocorrection — correcting a password would
        // corrupt it, and learning it would store it.
        if (isPasswordField()) {
            ic.commitText(" ", 1)
            keyboardView.setTypedWord("")
            refreshSuggestions("")
            updateAutoShift()
            return
        }
        if (word.isNotEmpty()) {
            // Code 44: the word actually in the field, and
            // whether the typed word IS that whole word.
            // After a backspace-and-retype fix the typed
            // word is only the tail (typed "ello", field
            // holds "hello") — the pronoun-I / rank /
            // contraction / personal branches act on a
            // whole word, so they only run when the typed
            // word is the whole field word; the correction
            // check below runs on the field word either
            // way, so a letter already in the field is
            // never added again.
            val fieldWord = fieldWordBeforeCursor()
            val checkWord = fieldWord ?: word
            val wholeWord = fieldWord == null ||
                fieldWord.lowercase() == word.lowercase()
            // The touch-aware check, run once and only if a branch
            // below needs it.
            val tapResult by lazy { tapCheck(checkWord, wholeWord) }
            fun autoReplaceWith(correction: String) {
                val suggestion =
                    Dictionary.specialCasing(correction.lowercase())
                        ?: capitalizeForSentenceStart(correction, checkWord.length)
                showDebug("Autocorrect: '$checkWord' -> '$suggestion' (replaced)")
                ic.deleteSurroundingText(checkWord.length, 0)
                ic.commitText(suggestion, 1)
                lastCorrected = checkWord to suggestion
                lastCorrectedLearns = true
                committedWordThisSpace = suggestion.substringAfterLast(' ')
                if (::strip.isInitialized) showSuggestionPopup(strip, suggestion)
            }
            val pronounI = capitalizePronounI(word)
            if (wholeWord && pronounI != null && word != pronounI) {
                // Code 26, 2nd commit: standalone "i" -> "I",
                // "i'm" -> "I'm", etc., anywhere in a sentence.
                ic.deleteSurroundingText(word.length, 0)
                ic.commitText(pronounI, 1)
                committedWordThisSpace = pronounI
            } else {
            // Contraction expansion, code 21, checked BEFORE
            // the isWord check: "dont" IS a dictionary word,
            // so without this it would be left alone and never
            // become "don't". Always lowercase, never
            // capitalized, per Wilson's "dont put caps".
            val contraction = Dictionary.CONTRACTIONS[word.lowercase()]
            val specialCased = Dictionary.specialCasing(word.lowercase())
            // Code 38 (Wilson, Oct 30, 2026): the stored
            // casing of a personal word, if it differs
            // from what was typed (e.g. "Angel" vs
            // typed "angel"). See the branch below.
            val personalCased = personal.allPersonalWords()
                .firstOrNull { it.lowercase() == word.lowercase() && it != word }
            if (wholeWord && specialCased != null && word != specialCased) {
                // Code 25/46: a typed rank — or a brand
                // that is not an ordinary word — comes out
                // in its official casing on Space (sfc ->
                // SFC, gysgt -> GySgt, iphone -> iPhone).
                // Not an autocorrection, so lastCorrected
                // is NOT set: backspace after a rank deletes
                // normally, it does not "undo" the casing.
                ic.deleteSurroundingText(word.length, 0)
                ic.commitText(specialCased, 1)
                committedWordThisSpace = specialCased
            } else if (wholeWord && personalCased != null) {
                // Code 38: tap-typed personal names did
                // NOT get their stored casing on Space.
                // A name is personal, so the autocorrect
                // branch below skips it ("left alone"),
                // and nothing ever applied "Angel" over
                // a typed "angel" mid-sentence — the
                // suggestion strip offered "Angel" as a
                // tap choice, but typing the whole word
                // and pressing Space left it lowercase.
                // Same pattern as ranks above: apply the
                // stored casing, and do NOT set
                // lastCorrected, so backspace deletes
                // normally instead of "undoing" it.
                ic.deleteSurroundingText(word.length, 0)
                ic.commitText(personalCased, 1)
                committedWordThisSpace = personalCased
            } else if (wholeWord && contraction != null && word.lowercase() != keepAsTyped) {
                ic.deleteSurroundingText(word.length, 0)
                ic.commitText(contraction, 1)
                // Code 31: show the changed word in a
                // bubble ABOVE the keyboard, like a
                // tapped suggestion — not below the
                // space bar, where Wilson saw the whole
                // word popping on v30.
                if (::strip.isInitialized) showSuggestionPopup(strip, contraction)
                lastCorrected = word to contraction
                lastCorrectedLearns = true
                committedWordThisSpace = contraction
            } else if (!Dictionary.isWord(checkWord) && !personal.isPersonal(checkWord) &&
                checkWord.all { it.code < 128 } &&
                // Code 24, proper-name / acronym guard: a word
                // with an uppercase letter PAST the first is
                // likely a proper name (Guinard) or an acronym
                // (SFC), not a typo. A capital first letter
                // alone is just auto-shift at a sentence
                // start, so it no longer blocks the
                // suggestion — "Helo" at a sentence start
                // still gets offered "Hello". Without this
                // guard Space flipped SFC -> sec (distance
                // 1) and Guinard -> guitar (distance 2),
                // and those flips went out in chat before
                // any undo could catch them. Contraction
                // expansion above is NOT guarded: Dont ->
                // don't is still wanted.
                !checkWord.drop(1).any { it.isUpperCase() }
            ) {
                // Code 44 (Wilson, Nov 9, 2026): autocorrect
                // is SUGGEST-ONLY now. The word stays as
                // typed — nothing is replaced on Space — and
                // the correction is offered in the strip's
                // middle slot (and a bubble) until the next
                // word starts; tapping it applies it, tapping
                // the left slot (the word as typed) dismisses
                // it. The check runs on the field word, not
                // just the typed tail, so fixing "hello" by
                // retyping "ello" after the "h" finds the
                // field word already correct and offers
                // nothing, instead of adding a second "h".
                // Code 49: the sentence so far ranks the candidates.
                // Code 50: two words glued by a key above Space
                // ("thebcat") or a missed Space ("inthe") split back
                // into two — preferred when both are very common.
                // Dec 15, 2026: when every touch of the word is
                // known, the touch-aware check picks the fix; the
                // letters-only fix is still offered in the strip
                // when the touches say to keep the word as typed.
                val tap = tapResult
                val tapFix = tap?.takeIf { it.changed }?.word
                val fixedWord = tapFix ?: Dictionary.bestCorrection(
                    checkWord, personal.allPersonalWords(),
                    predictedNext(contextWordsBeforeCurrent())
                )
                val split = Dictionary.spaceSlipSplit(checkWord)
                val correction = if (split != null &&
                    (fixedWord == null || Dictionary.isCommonSplit(split))
                ) split else fixedWord
                val replace = when {
                    correction == null -> false
                    tap != null && correction == tapFix ->
                        autoReplaceGate(checkWord) && TapAutocorrect.shouldReplace(tap)
                    // The touches fit the word as typed better than
                    // this letters-only guess: offer it, don't swap.
                    tap != null && correction != split -> false
                    else -> shouldAutoReplace(checkWord, correction, predictedNext(contextWordsBeforeCurrent()))
                }
                if (correction != null && replace) {
                    // Code 49, auto-replace mode: swap the whole
                    // field word for the correction now. The typed
                    // word goes in the left slot, and Backspace or
                    // a tap on it undoes the swap (and learns the
                    // word, so it is not corrected again).
                    autoReplaceWith(correction)
                } else if (correction != null) {
                    val suggestion =
                        Dictionary.specialCasing(correction.lowercase())
                            ?: capitalizeForSentenceStart(correction, checkWord.length)
                    showDebug("Suggestion: '$checkWord' -> '$suggestion' (not replaced)")
                    pendingCorrection = checkWord to suggestion
                    if (::strip.isInitialized) showSuggestionPopup(strip, suggestion)
                    // The word is committed as typed, so it
                    // counts toward learning like any other
                    // typed word — the old code skipped this
                    // because the typo was replaced, not kept.
                    learnWord(checkWord)
                } else {
                    showDebug("Suggestion: '$checkWord' -> no correction (left as typed)")
                    learnWord(checkWord)
                }
            } else if (Dictionary.isWord(checkWord) && !personal.isPersonal(checkWord) &&
                !checkWord.drop(1).any { it.isUpperCase() } &&
                tapResult?.changed == true && autoReplaceGate(checkWord) &&
                TapAutocorrect.shouldReplace(tapResult!!)
            ) {
                // Dec 15, 2026: a real word whose touches lean, tap
                // after tap, toward the keys of another, far more
                // likely word. The bar is much higher than for a
                // typo, and a word tapped near its key centres is
                // never changed. Backspace undoes it as usual.
                autoReplaceWith(tapResult!!.word)
            } else {
                showDebug("Suggestion: '$checkWord' left alone (known/personal word)")
                learnWord(checkWord)
                // Valid word, but the context may say it is another
                // word (form/from, their/there): hint only, no edit.
                offerRealWordFix(checkWord)
            }
            keyboardView.personalWords = personal.allPersonalWords()
            } // end pronoun-I else block
        }
        // Record the committed word for next-word learning:
        // the correction if one was made in this Space press,
        // else the typed word. Using a local here, not
        // lastCorrected, so a stale correction from an earlier
        // word cannot be recorded for this word.
        // Whole-word fix from context: the word before this one, checked
        // again with this word as its next word. Only when this word is
        // a real word Space left alone, so the check leans on solid
        // ground.
        if (word.isNotEmpty() && earlier != null && committedWordThisSpace == null &&
            pendingCorrection == null
        ) {
            fixEarlierWord(ic, earlier, word)
        }
        if (word.isNotEmpty() && earlierSwipe != null && committedWordThisSpace == null &&
            pendingCorrection == null
        ) {
            fixEarlierSwipe(ic, earlierSwipe, word)
        }
        if (word.isNotEmpty()) {
            // Learn from fixes: this word sits where the last one was.
            val kept = committedWordThisSpace ?: (fieldWordBeforeCursor() ?: word)
            val keptPrefix = textBefore(ic, kept.length).let {
                if (it.endsWith(kept)) it.dropLast(kept.length) else it
            }.takeLast(40)
            val fixed = takeFix(keptPrefix, kept)
            if (fixed != null) learnFix(fixed, kept)
            recordCommittedWord(committedWordThisSpace ?: word)
            // The keys pressed, when every letter of the kept word was tapped.
            val keys = if (spaceTaps != null && spaceTaps.size == kept.length &&
                fieldWordBeforeCursor()?.equals(word, ignoreCase = true) != false
            ) String(CharArray(spaceTaps.size) { spaceTaps[it].ch.lowercaseChar() }) else null
            lastCommit = CommitRecord(kept, keptPrefix, null, keys, SystemClock.uptimeMillis())
            learnTouches(spaceTaps, spaceGeo, committedWordThisSpace ?: word)
            flushSwipeLog()
            logTappedWord(spaceTaps, spaceGeo, committedWordThisSpace ?: word)
        }
        // Keep this word for the same check at the next Space, if it
        // went in exactly as tapped.
        if (word.isNotEmpty() && committedWordThisSpace == null && spaceTaps != null &&
            spaceGeo != null && spaceTaps.size == word.length &&
            Dictionary.languageCode == "en" && fieldWordBeforeCursor()?.equals(word) != false &&
            word.all { it.isLetter() && it.code < 128 } && !word.drop(1).any { it.isUpperCase() } &&
            !personal.isPersonal(word)
        ) {
            lastSpaceWord = SpaceWord(word, spaceTaps, spaceGeo, wordsBefore)
        }
        ic.commitText(" ", 1)
        keyboardView.setTypedWord("")
        refreshSuggestions("")
        updateAutoShift()
    }

    /**
     * Whole-word fix from context (Dec 2026, Wilson picked "fix the
     * whole word"). [e] is the word before [next], left as tapped at
     * its own Space. Once [next] is typed it can make a slip clear:
     * "I yell you" -> "I tell you", "teh dog" -> "the dog". The earlier
     * word's touches are scored again, now also by how well [next]
     * follows each candidate; the bar to change it (TapAutocorrect.
     * shouldReplaceWithNext) was set where, on test sentences, it
     * fixed about a fifth of the remaining wrong words and changed no
     * correct one. With autocorrect on, both words are swapped at
     * once ("tell you") and Backspace or the left slot undoes it, as
     * for any fix. With autocorrect off, the fix is only offered in
     * the strip. Never on a personal word, inside a password or
     * address field, or in other languages.
     */
    private fun fixEarlierWord(
        ic: android.view.inputmethod.InputConnection, e: SpaceWord, next: String, after: String = ""
    ) {
        try {
            if (!autocorrectAllowed() || Dictionary.languageCode != "en") return
            if (!Dictionary.isWord(next) || personal.isPersonal(e.typed)) return
            if (after.isEmpty() && fieldWordBeforeCursor()?.equals(next) == false) return
            val c1 = e.typed
            val pair = "$c1 $next"
            val tail = pair + after
            val before = ic.getTextBeforeCursor(tail.length + 64, 0)?.toString() ?: return
            if (!before.endsWith(tail)) return
            val head = before.dropLast(tail.length)
            if (head.isNotEmpty() && (head.last().isLetterOrDigit() || head.last() == '\'')) return
            if (c1[0].isUpperCase() && !isCapitalizeStart(head)) return
            val geo = e.geo
            val adjusted = touchModel.adjustedCenters(
                geo.keys.mapValues { TouchModel.Pt(it.value.x, it.value.y) }, geo.keyW, geo.keyH
            ).mapValues { TapDecoder.Pt(it.value.x, it.value.y) }
            val context = HashMap<String, Int>()
            for ((i, w) in predictedNext(e.before).withIndex()) context.putIfAbsent(w.lowercase(), i)
            val prev = e.before.lastOrNull()
            val (words, lower) = Dictionary.swipeCandidates()
            val r = TapDecoder.decode(
                e.taps, adjusted, geo.keyW, geo.keyH, words, lower,
                Dictionary.swipeRanks(), personal.allPersonalWords(), context,
                nextProb = if (prev != null) earlierPairProb(prev, c1) else emptyMap(),
                followProb = followProbFor(next),
                followRank = Dictionary.rankOf(next.lowercase()) ?: 20000
            ) ?: return
            if (!TapAutocorrect.shouldReplaceWithNext(r) || r.word.equals(c1, ignoreCase = true)) return
            val fix = Dictionary.specialCasing(r.word.lowercase())
                ?: if (c1[0].isUpperCase()) r.word.replaceFirstChar { it.uppercase() } else r.word
            val fixedPair = "$fix $next"
            if (autoReplaceOn()) {
                showDebug("Context fix: '$c1' -> '$fix' (before '$next')")
                ic.deleteSurroundingText(tail.length, 0)
                ic.commitText(fixedPair + after, 1)
                lastCorrected = pair to fixedPair
                lastCorrectedLearns = true
                swapCommittedWord(c1, fix)
            } else {
                showDebug("Context suggestion: '$c1' -> '$fix' (before '$next')")
                pendingCorrection = pair to fixedPair
            }
            if (::strip.isInitialized) showSuggestionPopup(strip, fixedPair)
        } catch (ex: Exception) {
            // The fix is a bonus; the words stay as typed.
        }
    }

    /**
     * Next-word check for swipes (Dec 17, 2026): the swiped word [e]
     * is scored again with [next] after it, and swapped when the next
     * word makes another of the swipe's candidates clearly likelier
     * (SwipeDecoder.recheckWithNext): "to much" -> "too much", "of
     * the" stays. [after] is what follows [next] in the field already
     * (a space after a swiped word). Same rules as [fixEarlierWord]:
     * with autocorrect on, both words are swapped and Backspace or the
     * left slot undoes it; with it off, the fix is only offered.
     */
    private fun fixEarlierSwipe(
        ic: android.view.inputmethod.InputConnection, e: SwipedWord, next: String, after: String = ""
    ) {
        try {
            if (!autocorrectAllowed() || Dictionary.languageCode != "en") return
            if (!Dictionary.isWord(next)) return
            val c1 = e.committed
            val pair = "$c1 $next"
            val tail = pair + after
            val before = ic.getTextBeforeCursor(tail.length + 64, 0)?.toString() ?: return
            if (!before.endsWith(tail)) return
            val head = before.dropLast(tail.length)
            if (head.isNotEmpty() && (head.last().isLetterOrDigit() || head.last() == '\'')) return
            if (c1[0].isUpperCase() && !isCapitalizeStart(head)) return
            val alt = SwipeDecoder.recheckWithNext(
                e.results, c1, followProbFor(next), Dictionary.rankOf(next.lowercase()) ?: 20000
            ) ?: return
            if (personal.isPersonal(alt) && !Dictionary.isWord(alt)) return
            val altBase = Dictionary.CONTRACTIONS[alt.lowercase()] ?: alt
            val altWord = capitalizePronounI(altBase)
                ?: Dictionary.specialCasing(altBase.lowercase()) ?: altBase
            val fix = if (c1[0].isUpperCase()) altWord.replaceFirstChar { it.uppercaseChar() } else altWord
            if (fix == c1) return
            val fixedPair = "$fix $next"
            if (autoReplaceOn()) {
                showDebug("Swipe context fix: '$c1' -> '$fix' (before '$next')")
                ic.deleteSurroundingText(tail.length, 0)
                ic.commitText(fixedPair + after, 1)
                lastCorrected = pair to fixedPair
                lastCorrectedLearns = true
                swapCommittedWord(c1, fix)
            } else {
                showDebug("Swipe context suggestion: '$c1' -> '$fix' (before '$next')")
                pendingCorrection = pair to fixedPair
            }
            if (::strip.isInitialized) showSuggestionPopup(strip, fixedPair)
        } catch (ex: Exception) {
            // The check is a bonus; the words stay as swiped.
        }
    }

    private fun commitCurrentWordForLearning() {
        if (isPasswordField()) return
        val word = keyboardView.typedWord
        if (word.isNotEmpty()) {
            // Count the whole word in the field, not just the typed
            // tail left after a backspace-and-retype fix.
            learnWord(fieldWordBeforeCursor() ?: word)
            keyboardView.personalWords = personal.allPersonalWords()
        }
    }

    // Debug via the keyboard's own banner (KeyboardView.showDebug),
    // Oct 29, 2026: Toasts never showed on Wilson's onn tablet
    // while typing, even on code 10 with debug on, so autocorrect
    // and suggestion readouts go through the same in-keyboard
    // banner as swipe readouts. Falls back to a Toast only if the
    // keyboard view is not ready yet.
    private fun showDebug(message: String) {
        // Code 26: no debug recording at all in a password
        // field — a swipe debug line names the traced
        // letters, which would be the password itself.
        if (isPasswordField()) return
        // No popup anywhere while typing, Oct 29, 2026 (Wilson):
        // the line is only recorded for the app's Copy button.
        if (::keyboardView.isInitialized) {
            keyboardView.showDebug(message)
        } else {
            DebugMode.record(message)
        }
    }

    private fun refreshSuggestions(word: String) {
        if (!::strip.isInitialized) return
        if (isPasswordField()) {
            // Code 26: no suggestions at all in a password
            // field — no completions, no next-word
            // predictions, no undo left slot either, since
            // that slot would show a word from the field.
            // Code 28 (Wilson, Oct 29, 2026): blanking the
            // texts was not enough — the strip itself
            // stayed visible as an empty black bar above
            // the keys while typing a PIN, so hide the
            // whole strip (and any open panels) in a
            // password field instead. The autofill row
            // is separate and is NOT hidden here: on a
            // login password field it still shows the
            // user's chosen autofill service's login,
            // and on a PIN field it stays hidden because
            // no autofill response arrives.
            suggestionViews.forEach { it.text = "" }
            strip.visibility = View.GONE
            if (::clipboardPanel.isInitialized) clipboardPanel.visibility = View.GONE
            if (::gifPanel.isInitialized) gifPanel.visibility = View.GONE
            return
        }
        // Normal field: the strip is back, even if the
        // previous field was a password field.
        strip.visibility = View.VISIBLE
        val personalWords = personal.allPersonalWords()
        // Code 36, swipe bigram rescoring: keep the
        // view's previous word in step, so the next
        // swipe can be rescored against it. This runs
        // on every refresh, so it follows tap-typed
        // words, swiped words, and field text alike.
        if (word.isEmpty() && ::keyboardView.isInitialized) {
            val (_, prevWord) = lastTwoWordsBeforeCursor()
            keyboardView.previousWord = prevWord
        }
        // Typing-quality patch: one prediction list from the real
        // context (the words BEFORE the one being typed). With no word
        // typed it is the next-word offer and the swipe context; with a
        // word typed it boosts matching completions and corrections.
        // With no word typed this keeps the long-standing context rule
        // (everything before the cursor); with a word typed, the typed
        // part is stripped so only the real context remains.
        val contextPredicted = when {
            word.isEmpty() -> predictedNext(lastWordsBeforeCursor())
            word.length >= 2 -> predictedNext(contextWordsBeforeCurrent())
            else -> emptyList()
        }
        if (word.isEmpty() && ::keyboardView.isInitialized) {
            keyboardView.contextWords = contextPredicted
        }
        // Code 48: at the start of a field or sentence there are no
        // words to predict from, so the strip used to stay blank.
        // English now offers common sentence openers there.
        val nextWords = if (word.isEmpty()) {
            if (contextPredicted.isNotEmpty()) contextPredicted.take(2)
            else if (Dictionary.languageCode == "en") Dictionary.SENTENCE_STARTERS.take(2)
            else emptyList()
        } else emptyList()
        val baseCompletions = if (word.length >= 2) {
            Dictionary.completions(word, personalWords, contextPredicted)
        } else emptyList()
        // Mid-word fix: when few prefix completions exist, offer
        // the best correction too, so a typo like "helo" can be
        // fixed from the strip before Space. Tapping it replaces
        // the whole field word (see onSuggestionTapped).
        val midWordFix = if (word.length >= 3 && baseCompletions.size < 2) {
            Dictionary.bestCorrection(word, personalWords, contextPredicted)
        } else null
        val completions = (baseCompletions + listOfNotNull(midWordFix)).distinct()
        val corrected = lastCorrected
        // Code 37: a stale swipe alternative clears
        // as soon as a new word starts being typed,
        // so it never pops up after later words.
        if (word.isNotEmpty()) lastSwipeAlternative = null
        // Code 37, staleness guard: the twin is only
        // valid while the cursor is still right after
        // the swiped word plus its space. Once any
        // other word is committed, the cursor text
        // no longer ends that way, and the twin
        // clears instead of swapping the wrong word.
        if (lastSwipeAlternative != null) {
            val alt = lastSwipeAlternative!!
            val beforeCursor = try {
                currentInputConnection?.getTextBeforeCursor(alt.second.length + 2, 0)?.toString()
            } catch (e: Exception) {
                null
            }
            if (beforeCursor?.endsWith(alt.second + " ") != true) {
                lastSwipeAlternative = null
            }
        }
        val swipeAlt = lastSwipeAlternative
        // Code 44, pending correction: a suggestion offered
        // after Space / Enter clears as soon as a new word
        // starts being typed, and it is only valid while the
        // cursor is still right after the committed word
        // plus its space or newline — same staleness shape
        // as the swipe twin above.
        if (word.isNotEmpty()) pendingCorrection = null
        if (pendingCorrection != null) {
            val pend = pendingCorrection!!
            val beforeCursor = try {
                currentInputConnection?.getTextBeforeCursor(pend.first.length + 2, 0)?.toString()
            } catch (e: Exception) {
                null
            }
            if (beforeCursor?.endsWith(pend.first + " ") != true &&
                beforeCursor?.endsWith(pend.first + "\n") != true
            ) {
                pendingCorrection = null
            }
        }
        val pending = pendingCorrection
        // Left slot: the word as typed, or the pre-autocorrect word
        // right after a correction (tap it to undo the correction),
        // or the apostrophe twin right after a swipe
        // (tap it to swap "well" for "we'll"), or the committed
        // word while a correction is being offered (tap it to
        // dismiss the suggestion and keep the word as typed).
        val left = when {
            pending != null && word.isEmpty() -> pending.first
            corrected != null && word.isEmpty() -> corrected.first
            swipeAlt != null && word.isEmpty() -> swipeAlt.first
            word.isNotEmpty() -> word
            else -> ""
        }
        val middle = when {
            pending != null && word.isEmpty() -> pending.second
            word.isEmpty() -> nextWords.getOrNull(0) ?: ""
            else -> completions.getOrNull(0) ?: ""
        }
        val right = when {
            pending != null && word.isEmpty() -> nextWords.getOrNull(0) ?: ""
            word.isEmpty() -> nextWords.getOrNull(1) ?: ""
            else -> completions.getOrNull(1) ?: ""
        }
        val texts = listOf(left, middle, right)
        suggestionViews.forEachIndexed { i, view ->
            view.text = texts[i]
            view.setTextColor(
                if (i == 1 && texts[i].isNotEmpty()) theme.accentBottom
                else theme.text
            )
        }
    }

    // Suggestion-tap popup, code 29 (Wilson, Oct 29,
    // 2026): tapping a predictive word must pop out
    // like a letter key, so the tap itself is
    // acknowledged. A letter key's popup is drawn in
    // KeyboardView's canvas, but the strip sits in a
    // different view above it, so a strip popup cannot
    // be drawn there — it needs its own window. This
    // uses a PopupWindow, the same mechanism keyboards
    // normally use for popups, anchored to the tapped
    // suggestion slot and shown just above the strip,
    // in the same colours as a letter-key popup
    // (#374151 dark / white light, rounded corners).
    // The word shown is the word actually committed
    // to the text (after any capitalisation or rank
    // casing), not just the strip text. The bubble
    // lasts 500ms and does not delay the commit: the
    // word is already in the text when it appears,
    // and the bubble never takes focus or intercepts
    // touches, so typing straight on is unaffected.
    private fun showSuggestionPopup(anchor: View, word: String) {
        if (word.isEmpty()) return
        try {
            suggestionPopup?.dismiss()
            val density = resources.displayMetrics.density
            val bubble = TextView(this).apply {
                text = word
                textSize = 22f
                setSingleLine(true)
                gravity = Gravity.CENTER
                setPadding(
                    (24 * density).toInt(),
                    (16 * density).toInt(),
                    (24 * density).toInt(),
                    (16 * density).toInt()
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    // Same 8dp corners as the keys, Nov 2, 2026.
                    cornerRadius = 8 * density
                    setColor(
                        theme.popup
                    )
                }
                setTextColor(theme.text)
            }
            bubble.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val popupW = bubble.measuredWidth
            val popupH = bubble.measuredHeight
            val loc = IntArray(2)
            anchor.getLocationOnScreen(loc)
            val screenW = resources.displayMetrics.widthPixels
            // Code 32: anchor-relative, not
            // showAtLocation() with screen
            // coordinates — from an IME window
            // those were treated as relative to
            // the keyboard window and every popup
            // landed at the bottom of the keyboard
            // (Wilson, v31). showAsDropDown()
            // positions from the anchor itself:
            // xOff is the popup's left edge minus
            // the anchor's left edge, yOff is its
            // top edge minus the anchor's bottom.
            val screenX = (loc[0] + anchor.width / 2 - popupW / 2)
                .coerceIn(0, (screenW - popupW).coerceAtLeast(0))
            val xOff = screenX - loc[0]
            // Above the strip if there is room, otherwise
            // just below it, over the keys — never off
            // the top of the screen.
            val yAbove = loc[1] - popupH - (8 * density).toInt()
            val yOff = if (yAbove >= 0) {
                -(anchor.height + popupH + (8 * density).toInt())
            } else {
                (8 * density).toInt()
            }
            val popup = PopupWindow(
                bubble, popupW, popupH, false
            )
            // Let the bubble draw above the keyboard window.
            // Clipping keeps it inside the IME and drops it
            // onto the keys.
            popup.isClippingEnabled = false
            popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            suggestionPopup = popup
            popup.showAsDropDown(anchor, xOff, yOff)
            Handler(Looper.getMainLooper()).postDelayed(
                { if (suggestionPopup == popup) suggestionPopup = null
                  popup.dismiss() },
                500
            )
        } catch (e: Exception) {
            // A popup must never break a tap: if it
            // cannot show, the word is still committed.
            suggestionPopup = null
        }
    }

    private fun onSuggestionTapped(index: Int) {
        lastKeyboardEditAt = SystemClock.uptimeMillis()
        lastSpaceTap = 0L
        if (isPasswordField()) return
        val ic = currentInputConnection ?: return
        val view = suggestionViews.getOrNull(index) ?: return
        val suggestion = view.text.toString()
        if (suggestion.isEmpty()) return
        showDebug(
            "Suggestion tapped: '$suggestion' (typed was '${keyboardView.typedWord}')"
        )
        val corrected = lastCorrected
        // Tapping the left slot right after an autocorrection undoes it.
        // Two old bugs made undo almost unusable, and both are fixed
        // here. (1) handleSpace() commits the correction AND a trailing
        // space, so the cursor sits after the space — deleting only
        // the correction's length deleted the space plus all but the
        // first letter of the correction, garbling the word, which is
        // why undo only worked after backspacing the space first.
        // Undo now deletes the correction plus its trailing space (if
        // present) and restores the original word plus that space.
        // (2) After undo, the next Space re-corrected the restored
        // word, because nothing remembered the undo. The restored word
        // is now learned as a personal word, so it is never
        // autocorrected again — undo is a choice, not a suggestion.
        if (index == 0 && corrected != null && keyboardView.typedWord.isEmpty() &&
            suggestion == corrected.first
        ) {
            val before = try {
                ic.getTextBeforeCursor(corrected.second.length + 2, 0)?.toString()
            } catch (e: Exception) {
                null
            }
            // Code 24: terminator may be a space (Space
            // correction) or a newline (Enter correction).
            // The old code only handled a space, so undo
            // after Enter garbled the word.
            val terminator = when {
                before?.endsWith(" ") == true -> " "
                before?.endsWith("\n") == true -> "\n"
                else -> ""
            }
            val hasTrailingSpace = terminator.isNotEmpty()
            val charsToDrop = corrected.second.length + if (hasTrailingSpace) 1 else 0
            // Capitalize before deleting: the helper reads the text
            // before the cursor, which must still contain the word.
            val restored = capitalizeForSentenceStart(
                corrected.first, charsToDrop
            )
            ic.deleteSurroundingText(charsToDrop, 0)
            ic.commitText(restored + terminator, 1)
            if (lastCorrectedLearns) personal.addManual(undoneWord(corrected.first))
            undoCommittedSwap(corrected)
            keyboardView.personalWords = personal.allPersonalWords()
            lastCorrected = null
            keyboardView.setTypedWord("")
            refreshSuggestions("")
            showSuggestionPopup(view, restored)
            return
        }
        // Code 37: tapping the left slot right after a
        // swipe swaps the committed word for its
        // apostrophe twin ("well" -> "we'll"). Same
        // delete-plus-space mechanics as undo, but
        // it is NOT learned as a personal word —
        // the twin is already in the dictionary —
        // and backspace does not trigger it.
        val swipeAlt = lastSwipeAlternative
        if (index == 0 && swipeAlt != null && keyboardView.typedWord.isEmpty() &&
            suggestion == swipeAlt.first
        ) {
            val before = try {
                ic.getTextBeforeCursor(swipeAlt.second.length + 2, 0)?.toString()
            } catch (e: Exception) {
                null
            }
            val terminator = if (before?.endsWith(" ") == true) " " else ""
            val charsToDrop = swipeAlt.second.length + if (terminator.isNotEmpty()) 1 else 0
            ic.deleteSurroundingText(charsToDrop, 0)
            ic.commitText(swipeAlt.first + terminator, 1)
            // Code 48: the swapped-out word must not stay as the
            // "previous word", or the swap would be learned as a
            // pair ("the" -> "they") and show up as a prediction.
            // Dec 17, 2026: and the pair it formed with the word before
            // is forgotten, and the swipe's shape is taught to the word
            // chosen (learn from fixes).
            val altRec = lastCommit
            if (altRec != null && altRec.word == swipeAlt.second) {
                learnFix(altRec, swipeAlt.first)
                lastCommit = CommitRecord(swipeAlt.first, altRec.prefixTail, altRec.swipe, null, altRec.at)
            } else if (committedHistory.isNotEmpty() &&
                committedHistory.last() == swipeAlt.second.lowercase().trim()
            ) {
                committedHistory.removeAt(committedHistory.size - 1)
                lastCommittedWord = committedHistory.lastOrNull() ?: ""
            }
            recordCommittedWord(swipeAlt.first)
            pendingSwipeLog = pendingSwipeLog?.let { it.first to swipeAlt.first.lowercase() }
            lastSwipeAlternative = null
            keyboardView.setTypedWord("")
            refreshSuggestions("")
            showSuggestionPopup(view, swipeAlt.first)
            return
        }
        // Code 44, pending correction (suggest-only
        // autocorrect): after Space / Enter the strip
        // shows the committed word on the left and the
        // suggested correction in the middle. Tapping
        // the left slot dismisses it — the word stays
        // as typed. Tapping the middle slot applies it:
        // delete the committed word plus its space or
        // newline, commit the suggestion plus that
        // terminator. The field is re-checked first, so
        // a stale suggestion never edits the wrong word.
        val pending = pendingCorrection
        if (pending != null && keyboardView.typedWord.isEmpty()) {
            if (index == 0 && suggestion == pending.first) {
                pendingCorrection = null
                // Tapping the word as typed is an explicit "keep my
                // word": count it as several types so a name or
                // slang word the keyboard keeps flagging is learned
                // sooner than 77 plain types.
                val keptWord = pending.first.substringBefore(' ')
                val keptCapMid = keptWord.firstOrNull()?.isUpperCase() == true &&
                    contextWordsBeforeCurrent().isNotEmpty() &&
                    Dictionary.specialCasing(keptWord.lowercase()) != keptWord
                personal.noteKept(keptWord, keptCapMid)
                keyboardView.personalWords = personal.allPersonalWords()
                refreshSuggestions("")
                return
            }
            if (index == 1 && suggestion == pending.second) {
                val before = try {
                    ic.getTextBeforeCursor(pending.first.length + 2, 0)?.toString()
                } catch (e: Exception) {
                    null
                }
                val terminator = when {
                    before?.endsWith(pending.first + " ") == true -> " "
                    before?.endsWith(pending.first + "\n") == true -> "\n"
                    else -> return
                }
                val charsToDrop = pending.first.length + 1
                ic.deleteSurroundingText(charsToDrop, 0)
                ic.commitText(pending.second + terminator, 1)
                // Dec 2026: the typed word was already recorded at
                // Space, so swap it for the fix rather than adding the
                // fix after it (which learned the pair "typo -> fix").
                // A split ("inthe" -> "in the") still records its
                // second word as before.
                if (' ' in pending.second && ' ' !in pending.first) {
                    recordCommittedWord(pending.second.substringAfterLast(' '))
                } else {
                    swapCommittedWord(pending.first.substringBefore(' '), pending.second.substringBefore(' '))
                }
                pendingCorrection = null
                // Code 49: the applied fix can be undone too —
                // the typed word shows in the left slot, and
                // Backspace restores it. The user chose this fix,
                // so undoing it learns nothing.
                lastCorrected = pending.first to pending.second
                lastCorrectedLearns = false
                keyboardView.setTypedWord("")
                refreshSuggestions("")
                showSuggestionPopup(view, pending.second)
                updateAutoShift()
                return
            }
        }
        // Next-word tap, code 20: no word is being typed, so
        // this is a predicted next word, not a completion.
        // Commit it plus a space, learn the pair, and offer the
        // next next-word at once — otherwise tapping a next
        // word would leave the cursor stuck right after it.
        // Code 25: a predicted next word ALWAYS adds a
        // space when tapped, even right after a correction.
        // The old `corrected == null` condition meant a
        // next-word tap after an autocorrection fell
        // through to the completion path, which added no
        // space — the bug Wilson reported on code 23.
        if (keyboardView.typedWord.isEmpty() && index != 0) {
            // Code 44: tapping a next word moves on from
            // any pending correction — the word stays as
            // typed, the suggestion goes away.
            pendingCorrection = null
            val nextWord = capitalizePronounI(suggestion)
                ?: Dictionary.specialCasing(suggestion.lowercase())
                ?: capitalizeForSentenceStart(suggestion, 0)
            // Code 39 parity: a next-word tap right after a
            // mark gets the same lazy space before it, so
            // "hello," + tapping "world" is "hello, world",
            // not "hello,world". See lazySpaceMark().
            if (lazySpaceMark() != null) {
                ic.commitText(" ", 1)
            }
            ic.commitText(nextWord + " ", 1)
            recordCommittedWord(suggestion)
            lastCorrected = null
            keyboardView.setTypedWord("")
            refreshSuggestions("")
            showSuggestionPopup(view, nextWord)
            updateAutoShift()
            return
        }
        val word = keyboardView.typedWord
        // Contraction expansion, code 21, for a tapped
        // suggestion that is a no-apostrophe form.
        val expandedSuggestion = Dictionary.CONTRACTIONS[suggestion.lowercase()] ?: suggestion
        // Code 44: delete the whole word in the field, not
        // just the typed tail — same backspace-and-retype
        // fix as Space: typed "ello" after a leftover "h"
        // must replace "hello", not leave "h" in front of
        // the completion.
        val fieldWordForTap = fieldWordBeforeCursor() ?: word
        // Capitalize before deleting, for the same reason as above.
        val finalSuggestion = capitalizePronounI(expandedSuggestion)
            ?: Dictionary.specialCasing(expandedSuggestion.lowercase())
            ?: capitalizeForSentenceStart(expandedSuggestion, fieldWordForTap.length)
        if (word.isNotEmpty()) {
            ic.deleteSurroundingText(fieldWordForTap.length, 0)
        }
        // Code 25: tapping a predicted / completion word
        // adds a space after it, as Wilson asked on code
        // 23. The old code committed the word with no
        // space and left it as the "typed word", so the
        // next letter joined onto it. Password fields
        // are exempt, as with swipe auto-space.
        val compIsPassword = isPasswordField()
        ic.commitText(finalSuggestion + if (compIsPassword) "" else " ", 1)
        if (keyboardView.shiftOn && !keyboardView.shiftLock) {
            keyboardView.shiftOn = false
        }
        recordCommittedWord(expandedSuggestion)
        lastCorrected = null
        keyboardView.setTypedWord("")
        refreshSuggestions("")
        showSuggestionPopup(view, finalSuggestion)
    }

    // Inline autofill, code 27 (Wilson: "Add the Google
    // password manager integration"). Android 11+ only
    // (API 30+); on older Android the system simply
    // falls back to its menu, and this code never runs.
    // How it works, and what it does NOT do:
    // - PressPop tells Android it can show inline
    //   suggestions (method.xml supportsInlineSuggestions).
    // - When the user focuses a login field, Android
    //   asks PressPop for a request, then asks the
    //   USER'S chosen autofill service (Google Password
    //   Manager if that is what he picked in Android
    //   Settings > Passwords, passkeys & autofill) for
    //   suggestions. PressPop has no Google-specific
    //   code and no password vault of its own.
    // - The suggestions arrive as opaque views inflated
    //   by the autofill service. PressPop cannot read
    //   their text, cannot log them, cannot learn them,
    //   and cannot send them anywhere — Android hides
    //   the content from the IME until the user taps
    //   one, at which point Android itself fills the
    //   field. That is the whole security model, and
    //   it is why this is safe to add to a keyboard.
    // - If no autofill service is selected, or the
    //   service has no login for this app/site, Android
    //   sends nothing and the row stays hidden.
    private fun clearAutofillRow() {
        autofillPopup?.dismiss()
        autofillPopup = null
        autofillPopupRow = null
        if (::autofillRow.isInitialized) {
            autofillRow.removeAllViews()
            autofillRow.visibility = View.GONE
        }
    }

    // Never take the extract-text fullscreen. In that mode
    // Android does not resize the app, so dialogs (sign-in
    // prompts, permission cards) stay centered on the full
    // screen and the keyboard covers them.
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (isFullscreenMode) return
        val root = floatingRoot
        val card = floatingCard
        if (root != null && card != null && root.isAttachedToWindow && root.height > 0) {
            // Floating: the app keeps its full height (content and
            // visible insets at the bottom of the input view), and only
            // the card takes touches; everything around it reaches the app.
            val rootLoc = IntArray(2)
            root.getLocationInWindow(rootLoc)
            val bottom = rootLoc[1] + root.height
            outInsets.contentTopInsets = bottom
            outInsets.visibleTopInsets = bottom
            val cardLoc = IntArray(2)
            card.getLocationInWindow(cardLoc)
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            outInsets.touchableRegion.set(
                cardLoc[0], cardLoc[1], cardLoc[0] + card.width, cardLoc[1] + card.height
            )
            return
        }
        val input = if (::keyboardView.isInitialized) {
            keyboardView.parent as? View
        } else null
        if (input == null || input.height <= 0) return
        val loc = IntArray(2)
        input.getLocationInWindow(loc)
        val top = loc[1].coerceAtLeast(0)
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        refreshDarkMode()
        val density = resources.displayMetrics.density
        val chipH = (44 * density).toInt()
        val chipW = (240 * density).toInt()
        val stylesBuilder = UiVersions.newStylesBuilder()
        val title = androidx.autofill.inline.common.TextViewStyle.Builder()
            .setTextColor(theme.text)
            .setTextSize(14f)
            .build()
        val chip = androidx.autofill.inline.common.ViewStyle.Builder()
            .setBackgroundColor(theme.popup)
            .setPadding(
                (12 * density).toInt(),
                (6 * density).toInt(),
                (12 * density).toInt(),
                (6 * density).toInt()
            )
            .build()
        stylesBuilder.addStyle(
            InlineSuggestionUi.newStyleBuilder()
                .setChipStyle(chip)
                .setTitleStyle(title)
                .setSubtitleStyle(title)
                .build()
        )
        val spec = InlinePresentationSpec.Builder(
            Size((48 * density).toInt(), chipH),
            Size(chipW, chipH)
        ).setStyle(stylesBuilder.build())
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(3)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!::keyboardView.isInitialized) return false
        val suggestions = response.inlineSuggestions
        clearAutofillRow()
        if (suggestions.isEmpty()) return true
        val density = resources.displayMetrics.density
        val chipH = (44 * density).toInt()
        val chipW = (240 * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        autofillPopupRow = row
        val expected = suggestions.size
        var arrived = 0
        fun showWhenReady() {
            if (arrived < expected || autofillPopupRow !== row) return
            if (row.childCount == 0) return
            showAutofillPopup(row)
        }
        for (suggestion in suggestions) {
            try {
                suggestion.inflate(
                    this,
                    Size(chipW, chipH),
                    mainExecutor
                ) { inlineContentView ->
                    if (autofillPopupRow !== row) return@inflate
                    inlineContentView.layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        chipH
                    ).apply {
                        marginEnd = (8 * density).toInt()
                    }
                    row.addView(inlineContentView)
                    arrived++
                    showWhenReady()
                }
            } catch (e: Exception) {
                arrived++
                showWhenReady()
            }
        }
        return true
    }

    // Compact login chips, just above the keyboard, not a
    // full-width bar inside it. Clipping is off so the
    // popup can leave the IME window; it does not take
    // focus, so the keyboard stays up and a tap still fills.
    private fun showAutofillPopup(row: LinearLayout) {
        try {
            autofillPopup?.dismiss()
            val widthSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            row.measure(widthSpec, heightSpec)
            val popupW = row.measuredWidth.coerceAtLeast(1)
            val popupH = row.measuredHeight.coerceAtLeast(1)
            val popup = PopupWindow(row, popupW, popupH, false)
            popup.isClippingEnabled = false
            popup.isTouchable = true
            popup.isFocusable = false
            popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            val anchor = keyboardView.parent as? View ?: keyboardView
            val gap = (6 * resources.displayMetrics.density).toInt()
            popup.showAsDropDown(anchor, gap, -(anchor.height + popupH + gap))
            autofillPopup = popup
        } catch (e: Exception) {
            autofillPopup = null
        }
    }

    // Cursor moved by the user (Dec 14, 2026). Tapping somewhere
    // else in the text, dragging a selection handle, or moving the
    // cursor with the space bar used to leave the old word in
    // progress behind: the strip kept suggesting for it, Shift kept
    // its old state, and the next Space could apply that word's
    // fix at the new spot (deleting a space there to write "I").
    // Gboard and iOS start fresh wherever the cursor lands, and so
    // does PressPop now. A change within a moment of this
    // keyboard's own key, swipe or suggestion is this keyboard's
    // own edit, not a move, so it is left alone.
    private var lastKeyboardEditAt = 0L

    // Asks the app itself, not our copy. An app that never shows its
    // text always looks empty, so it does not count.
    private fun fieldIsEmpty(): Boolean {
        val app = super.getCurrentInputConnection() ?: return false
        return fieldEcho.appShowsText && try {
            app.getTextBeforeCursor(1, 0)?.isEmpty() == true &&
                app.getTextAfterCursor(1, 0)?.isEmpty() == true
        } catch (e: Exception) {
            false
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd,
            candidatesStart, candidatesEnd
        )
        if (!::keyboardView.isInitialized || gifMode) return
        if (oldSelStart == newSelStart && oldSelEnd == newSelEnd) return
        // Half a second covers apps that report the field a beat late
        // (the double-capital bug, PR 1): a late report must not end
        // the word, or Shift comes back on for its second letter.
        // Dec 22, 2026: unless the app emptied the field (Send), which is
        // a fresh start however soon it comes.
        val emptied = newSelStart == 0 && newSelEnd == 0 && oldSelStart > 0 && fieldIsEmpty()
        if (!emptied && SystemClock.uptimeMillis() - lastKeyboardEditAt < 500L) return
        // The word in progress is still right before the cursor: the
        // app only moved its own bookkeeping, nothing to reset.
        val typed = keyboardView.typedWord
        if (typed.isNotEmpty() && newSelStart == newSelEnd) {
            val field = fieldWordBeforeCursor()
            if (field != null && field.lowercase().endsWith(typed)) return
        }
        fieldEcho.forget()
        keepAsTyped = null
        pendingCorrection = null
        lastCorrected = null
        lastSwipeAlternative = null
        lastSpaceWord = null
        lastSwipedWord = null
        lastCommit = null
        lastSpaceTap = 0L
        if (keyboardView.typedWord.isNotEmpty()) keyboardView.setTypedWord("")
        refreshSuggestions("")
        // Shift follows where the cursor landed: on at a sentence
        // start, off elsewhere. Caps lock is the user's choice and
        // stays as it is.
        if (!keyboardView.shiftLock && newSelStart == newSelEnd) {
            val before = try {
                currentInputConnection?.getTextBeforeCursor(64, 0)
            } catch (e: Exception) {
                null
            }
            if (before != null) {
                keyboardView.shiftOn = autoCapitalize && isCapitalizeStart(before)
            }
        }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        // Write any learned words / pairs still waiting in
        // memory (PersonalDictionary saves a few seconds after
        // the last change, and right now when a field closes).
        if (::personal.isInitialized) personal.flush()
        flushSwipeLog()
        saveTouchModel()
        fieldEcho.reset()
        // Never leave one field's autofill suggestions
        // showing in the next field/app.
        clearAutofillRow()
    }

    // Code 34: when the device theme changes
    // while the keyboard is alive (e.g. the
    // tablet flips light/dark in quick settings),
    // re-read the theme and repaint at once —
    // do not wait for a new field to start.
    override fun onDestroy() {
        if (::personal.isInitialized) personal.flush()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::keyboardView.isInitialized) {
            refreshDarkMode()
        }
    }

    override fun onStartInputView(
        info: android.view.inputmethod.EditorInfo?,
        restarting: Boolean
    ) {
        super.onStartInputView(info, restarting)
        // A restart is the same field; some apps restart after every key.
        if (!restarting) {
            fieldEcho.reset()
            keepAsTyped = null
        }
        checkTouchModelReset()
        reloadFixMemoryIfChanged()
        if (gifMode) closeGifPanel()
        // Auto-capitalization only for plain text fields.
        val inputType = info?.inputType ?: InputType.TYPE_CLASS_TEXT
        val fieldClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        // Auto-capitalization, code 25: restored for plain
        // text fields, after the code 21 over-read of
        // "Dont put caps". Password / email / URI / filter
        // fields still never auto-capitalize.
        autoCapitalize = fieldClass == InputType.TYPE_CLASS_TEXT &&
            variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            // Dec 14, 2026: web password fields (Chrome / WebView
            // logins) were missing here, so Shift came on by itself
            // and the first letter of a password came out capital.
            variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_URI &&
            variation != InputType.TYPE_TEXT_VARIATION_FILTER
        // Double capital fix (Wilson, Dec 13, 2026): some apps restart
        // input after every letter, and report the field's text from
        // before that letter landed. That read as an empty field, so
        // Shift came back on and sentences started "CHecking". A
        // restart in the middle of a word keeps the keyboard as it is.
        if (restarting && ::keyboardView.isInitialized &&
            keyboardView.typedWord.isNotEmpty()
        ) return
        if (::keyboardView.isInitialized) {
            val saved = ViewSettings.keyFrom(getSharedPreferences("presspop_settings", MODE_PRIVATE))
            if (ViewSettings.needsRebuild(builtViewKey, saved)) {
                setInputView(onCreateInputView())
            }
            clearAutofillRow()
            keyboardView.suppressDebug = isPasswordField()
            // Code 50: predictive touch, from the app setting (on by
            // default), never in password, email or web-address
            // fields, where the text is not dictionary words.
            run {
                val v = (currentInputEditorInfo?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION
                val notWords = isPasswordField() ||
                    v == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    v == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                    v == InputType.TYPE_TEXT_VARIATION_URI
                keyboardView.predictiveTouch = !notWords &&
                    getSharedPreferences("presspop_settings", MODE_PRIVATE)
                        .getBoolean("predictive_touch", true)
            }
            // Auto numpad, Oct 29, 2026 (Wilson): a PIN / number /
            // phone field used to open the full letter keyboard
            // every time, because this always forced LETTERS here.
            // Gboard opens its numpad for these fields, so PressPop
            // now does the same: number and phone fields start on
            // the numpad, everything else starts on letters. The
            // numpad still has 123 and ABC keys, so a number field
            // that needs a symbol or a letter is one tap away, and
            // the numpad's period key covers decimal amounts.
            // (A PIN field declared as a text password, rather than
            // a number password, still opens letters — Android
            // gives the keyboard no way to tell that one is digits
            // only, so guessing numpad there would break real
            // alphanumeric passwords.)
            keyboardView.mode = when (fieldClass) {
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_PHONE -> KeyboardMode.NUMPAD
                else -> KeyboardMode.LETTERS
            }
            keyboardView.shiftOn = false
            keyboardView.shiftLock = false
            keyboardView.setTypedWord("")
            lastCorrected = null
            lastSpaceWord = null
            lastSwipedWord = null
            lastCommit = null
            refreshDarkMode()
            refreshSuggestions("")
            // Capitalize the first letter of a fresh/empty field, or
            // when the existing text already ends at a sentence boundary.
            updateAutoShift()
        }
    }
}
