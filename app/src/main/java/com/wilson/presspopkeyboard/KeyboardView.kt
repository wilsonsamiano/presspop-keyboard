package com.wilson.presspopkeyboard

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.PointF
import android.graphics.LinearGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * PressPop keyboard view, v2.
 *
 * Features in this one view:
 * - iPhone-style key popups on EVERY key (letters, space, shift,
 *   delete, 123, enter, emoji). Press, slide, lift to commit.
 * - Plain nearest-key taps, Nov 2, 2026: the old predictive
 *   hit widening was removed (it stole near-miss taps from
 *   the key Wilson actually aimed at). A tap inside a key
 *   wins; a tap in a gap goes to the nearest key, with no
 *   boost for predicted letters or space.
 * - Swipe / glide typing: glide across letters, lift, and the traced
 *   path is matched against the dictionary (personal words first).
 * - Emoji page, via the smiley key. Emoji is a mode like 123, not
 *   bolted onto the letter rows.
 * - Space-bar cursor: hold space, then slide left/right to move the
 *   text cursor, and up/down to move it a line at a time,
 *   iPhone-style. Horizontal travel is 8dp per character, vertical
 *   travel is 30dp per line.
 * - Double-tap Shift = caps lock. Double-tap Space = ". " is handled
 *   in PressPopIME, where the text before the cursor is known.
 * - Dark / light theme, from the app's setting.
 *
 * Deliberately NOT here: autocorrect and suggestions live in
 * PressPopIME (they need the input connection), and the personal
 * dictionary lives in PersonalDictionary (it needs storage).
 */

enum class KeyAction { CHAR, SPACE, SHIFT, DELETE, MODE, ENTER, VOICE }

enum class KeyboardMode { LETTERS, NUMBERS, SYMBOLS, EMOJI, NUMPAD }

data class Key(
    val label: String,
    val popupLabel: String,
    val action: KeyAction,
    val output: String = "",
    val mode: KeyboardMode? = null,
    val weight: Float = 1f
)

class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onKey: ((Key) -> Unit)? = null
    var onSwipeWord: ((String) -> Unit)? = null
    var onDeleteWord: (() -> Unit)? = null
    // Code 36, swipe research: previous word before the
    // cursor, set by PressPopIME, for bigram rescoring.
    var previousWord: String = ""
    // Typing-quality patch: the ordered next-word predictions for
    // the words before the cursor (learned pairs, n-gram, trigram,
    // bigram), set by PressPopIME, so swipe rescoring uses the whole
    // sentence context and the user's own habits, not just the one
    // previous word against the generic BIGRAMS table.
    var contextWords: List<String> = emptyList()
    // Code 48: the runner-up words from the last swipe (best
    // first, the committed word excluded), so PressPopIME can
    // offer one in the strip as a one-tap swap, like Gboard.
    var lastSwipeAlternatives: List<String> = emptyList()
    // Dec 17, 2026: the last swipe's scored candidates, best first, so
    // PressPopIME can check the swiped word again once the next word is
    // known ("to much" -> "too much").
    var lastSwipeResults: List<SwipeDecoder.Result> = emptyList()

    /**
     * The last swipe's path and key geometry, for the opt-in private
     * typing log (TypingLog). Pixels; PressPopIME turns them into key
     * units before anything is written.
     */
    class SwipeSample(val path: List<TypingLog.P>, val origin: TypingLog.P, val keyW: Float, val keyH: Float)
    var lastSwipeSample: SwipeSample? = null
        private set
    // Code 50 (Wilson, Nov 18, 2026: "It's not doing a good job
    // predicting what letter I'm trying to hit next based on the
    // word I'm trying to type"): predictive touch, set by
    // PressPopIME from the app setting, and off in password /
    // email / URL fields. See keyForTap.
    var predictiveTouch: Boolean = false
    private var downResolvedByPrior = false
    private var downAction: KeyAction? = null
    private var downTimeMs: Long = 0L
    // Code 39 (Wilson, Nov 3, 2026): two-thumb ghost swipe.
    // The view never tracked fingers separately, so when a
    // second thumb landed while the first was still down,
    // the second thumb's movement was appended to the
    // first thumb's trace — the keyboard read the jump
    // from one thumb to the other as one long swipe and
    // committed a ghost word. activePointerId is the one
    // finger a gesture belongs to; multiTouchBlocked is
    // set the moment a second finger lands and stays set
    // until that gesture ends, so an overlapped gesture
    // can never become a swipe, whatever its path is.
    private var activePointerId: Int = -1
    private var multiTouchBlocked: Boolean = false
    // Two-thumb rollover (Dec 14, 2026): true while this view
    // feeds itself a made-up single-finger UP or DOWN, so the
    // finger checks below let it through.
    private var synthetic: Boolean = false
    var onCursorMove: ((Int) -> Unit)? = null
    var onCursorLineMove: ((Int) -> Unit)? = null
    var onWordChanged: ((String) -> Unit)? = null

    var personalWords: Set<String> = emptySet()

    var mode: KeyboardMode = KeyboardMode.LETTERS
        set(value) {
            field = value
            rebuildRows()
            // Row counts differ between modes (e.g. 5 rows in Letters
            // with the number row on, 4 in Numbers), so the measured
            // height must be recomputed — invalidate() alone keeps the
            // old height, which is what made the bottom row (and the
            // spacebar) appear to jump up a row on switching modes.
            requestLayout()
            invalidate()
        }

    var shiftOn: Boolean = false
        set(value) {
            field = value
            rebuildRows()
            invalidate()
        }

    var shiftLock: Boolean = false

    var darkMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    // Code 51: the color theme every part of the view draws with
    // (see KeyboardTheme). Set by PressPopIME on every new field.
    // Word pairs for the swipe check (Dec 2026): set by PressPopIME to
    // the general pair model mixed with your own pairs; null falls
    // back to the general model alone.
    var pairProbFor: ((String) -> Map<String, Float>)? = null
    // Learn from fixes (Dec 17, 2026): word -> bonus for a swipe, from
    // the shapes the user fixed before and their own kept swipes.
    var swipeMemoryFor: ((SwipeSample) -> Map<String, Float>)? = null

    // Key size (Dec 2026, Wilson: "micro size best used for swipe"):
    // 1 is the normal 52dp rows; the micro floating keyboard sets it
    // lower for shorter rows, tighter gaps and smaller labels. The tap
    // and swipe checks read the real key sizes, so they scale with
    // it; what a tap types is still the nearest key, never resized.
    var sizeScale: Float = 1f
        set(value) {
            field = value.coerceIn(0.5f, 1f)
            requestLayout()
            layoutKeys()
            invalidate()
        }
    private fun labelDp(v: Float): Float = dp(v) * if (sizeScale < 1f) maxOf(0.72f, sizeScale + 0.1f) else 1f

    var palette: KeyboardPalette = KeyboardTheme.CLASSIC_LIGHT
        set(value) {
            field = value
            invalidate()
        }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    // Key tap pop sound, Oct 29, 2026 (Wilson: no sound at all before
    // this — haptics only). A short synthesized pop in res/raw, played
    // through SoundPool on every tap commit, so it sounds like a pop
    // rather than the system click. On by default; the app's setting
    // ("key_sounds") can turn it off, and PressPopIME refreshes this
    // flag whenever the keyboard opens.
    var keySoundsOn: Boolean = true

    // In-keyboard debug banner, Oct 29, 2026: Toast popups never
    // showed on Wilson's onn tablet while typing — first hidden
    // behind the keyboard (fixed by moving them to the top), then
    // still nothing at all on code 10, even with debug on and the
    // file-based flag in place. A Toast is a separate system
    // window, so the keyboard cannot guarantee it appears. This
    // banner is drawn inside the keyboard view itself, so if the
    // keyboard is on screen, the debug line is on screen. It
    // shows for 5 seconds, then clears itself.
    private var debugLine: String? = null
    private val clearDebug = Runnable {
        debugLine = null
        layoutKeys()
        invalidate()
    }

    /** Code 26: set by PressPopIME on every new field.
     * When true, no debug line is recorded at all, so a
     * swipe trace in a password field can never name
     * the password in the Copy-debug readout. */
    var suppressDebug: Boolean = false

    fun showDebug(message: String) {
        // Popup REMOVED Oct 29, 2026 (Wilson): the banner was in
        // the way while typing, and the "Copy last debug line"
        // button in the app already captures the line, so no
        // on-screen popup is needed at all. This just records the
        // line for that button, and shows nothing. debugLine stays
        // null, so layoutKeys() never shifts the keys for a banner.
        if (suppressDebug) return
        if (!DebugMode.isOn(context)) return
        DebugMode.record(message)
    }

    private var soundPool: SoundPool? = null
    private var popSoundId: Int = 0
    private var popLoaded: Boolean = false

    private fun initPopSound() {
        if (soundPool != null) return
        try {
            soundPool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
            soundPool?.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    popSoundId = sampleId
                    popLoaded = true
                }
            }
            soundPool?.load(context, R.raw.key_pop, 1)
        } catch (e: Exception) {
            // No sound is better than a crash: haptics still work.
            soundPool = null
        }
    }

    private fun playKeySound() {
        if (!keySoundsOn) return
        try {
            if (soundPool == null) initPopSound()
            if (popLoaded && popSoundId != 0) {
                // Half volume, Oct 29, 2026: the first pop was a
                // loud clipped tone and the second a spacey sine.
                // Wilson wants a TAP, one register lower: the wav
                // is now a short 325 Hz tap with a low thump and a
                // brief contact click, played at 0.5, not 1.0.
                soundPool?.play(popSoundId, 0.5f, 0.5f, 0, 0, 1f)
            }
        } catch (e: Exception) {
            // Silent fallback: a sound failure must never break typing.
        }
    }

    override fun onDetachedFromWindow() {
        // Code 31: also dismiss any key popup,
        // so no bubble is left behind on detach.
        dismissKeyPopup()
        try { soundPool?.release() } catch (e: Exception) { }
        soundPool = null
        popLoaded = false
        super.onDetachedFromWindow()
    }

    /** Optional number row above the letter rows (off by default). */
    var showNumberRow: Boolean = false
        set(value) {
            field = value
            rebuildRows()
            requestLayout()
            invalidate()
        }

    /** The word currently being typed, lowercased, for prediction. */
    var typedWord: String = ""
        private set

    /** True if any letter of the current word was typed uppercase.
     * Code 24: a capitalized unknown word is likely a proper
     * name (Guinard) or an acronym (SFC), not a typo — see
     * PressPopIME.handleSpace, which skips autocorrect
     * for such words. Cleared whenever the word clears. */
    var typedWordHadUpper: Boolean = false
        private set

    fun setTypedWord(word: String) {
        typedWord = word.lowercase()
        if (word.isEmpty()) typedWordHadUpper = false
        onWordChanged?.invoke(typedWord)
        invalidate()
    }

    /**
     * Code 49: set the word being typed to the WHOLE word in the
     * field before the cursor, read by PressPopIME. Fixing a word
     * by backspacing into it used to leave typedWord holding only
     * the letters retyped since ("hello" -> delete "lo" -> retype
     * "p" gave "p", not "help"), so suggestions, completions and
     * autocorrect only ever saw the new letters. Casing evidence
     * follows the field word too.
     */
    fun syncTypedWord(fieldWord: String) {
        val lower = fieldWord.lowercase()
        val hadUpper = fieldWord.any { it.isUpperCase() }
        if (lower == typedWord && hadUpper == typedWordHadUpper) return
        typedWord = lower
        typedWordHadUpper = hadUpper
        onWordChanged?.invoke(typedWord)
    }

    private fun noteTypedWordChange() {
        onWordChanged?.invoke(typedWord)
    }

    // Touch-aware word check (Dec 15, 2026): where each letter of the
    // word being typed was actually touched, in view pixels, one entry
    // per letter. Only PressPopIME's Space check reads it
    // (TapDecoder), to weigh a near-miss tap by how far it landed from
    // each key. It never changes which key a tap types or how keys
    // look (the Nov 2 rule: a precise tap always types the key it hit).
    private val wordTaps = ArrayList<TapDecoder.Tap>()

    /** Drops taps past the end of typedWord (Delete) and forgets them
     * all if they no longer spell its start (the word came back from
     * the field, an accent was picked, the word was cleared). */
    private fun trimWordTaps() {
        while (wordTaps.size > typedWord.length) wordTaps.removeAt(wordTaps.size - 1)
        for (i in wordTaps.indices) {
            if (wordTaps[i].ch != typedWord[i]) {
                wordTaps.clear()
                return
            }
        }
    }

    /** Call just before a tapped letter is added to typedWord. */
    private fun recordWordTap(x: Float, y: Float, ch: Char) {
        trimWordTaps()
        if (wordTaps.size == typedWord.length) {
            wordTaps.add(TapDecoder.Tap(x, y, ch))
        } else {
            // Some earlier letter of this word has no touch point
            // (typed by a swipe, read from the field), so this word
            // is checked the old way at Space.
            wordTaps.clear()
        }
    }

    /** The touch point of every letter of the current word, or null
     * when they are not all known. */
    fun currentWordTaps(): List<TapDecoder.Tap>? {
        trimWordTaps()
        return if (typedWord.isNotEmpty() && wordTaps.size == typedWord.length) {
            wordTaps.toList()
        } else null
    }

    /** Letter key centres and key pitch (key plus gap) on the letters
     * page, in the same view pixels as [currentWordTaps]. */
    class LetterGeometry(val keys: Map<Char, TapDecoder.Pt>, val keyW: Float, val keyH: Float)

    fun letterGeometry(): LetterGeometry? {
        if (mode != KeyboardMode.LETTERS) return null
        val centers = HashMap<Char, TapDecoder.Pt>()
        val widths = ArrayList<Float>()
        val rowCenters = sortedSetOf<Float>()
        for (kr in keyRects) {
            val k = kr.key
            if (k.action == KeyAction.CHAR && k.output.length == 1 && k.output[0].isLetter()) {
                val c = k.output[0].lowercaseChar()
                if (c in 'a'..'z' && !centers.containsKey(c)) {
                    centers[c] = TapDecoder.Pt(kr.rect.centerX(), kr.rect.centerY())
                    widths.add(kr.rect.width())
                    rowCenters.add(kr.rect.centerY())
                }
            }
        }
        if (centers.size < 20) return null
        widths.sort()
        val keyW = widths[widths.size / 2] + gap
        val rows = rowCenters.toList()
        val keyH = if (rows.size >= 2) (rows.last() - rows.first()) / (rows.size - 1) else rowHeight + gap
        if (keyW <= 0f || keyH <= 0f) return null
        return LetterGeometry(centers, keyW, keyH)
    }

    private var rows: List<List<Key>> = emptyList()

    private data class KeyRect(val key: Key, val rect: RectF)
    private var keyRects: List<KeyRect> = emptyList()
    private var rowHeight = 0f
    private var gap = 0f

    private var pressedKey: Key? = null
    private var pressedRect: RectF? = null

    // Flick state, Nov 2, 2026: the key the finger
    // started on, and the secondary symbol it flicked
    // to, if any. A flick is a short, mostly-vertical
    // pull down on one letter key (see ACTION_MOVE):
    // it must NOT turn into a glide word, and it must
    // NOT trigger the long-press accent picker.
    private var downKey: Key? = null
    private var flickSecondary: String? = null
    // How far a downward pull has revealed the secondary
    // symbol, 0..1. iPhone's keyboard (the iPad QuickType
    // pull) slides the keycap down: the letter leaves and
    // the small grey symbol grows into the primary glyph.
    private var flickPull = 0f

    // Code 31 (Wilson, Oct 29, 2026): key popups are
    // now their own PopupWindow, not canvas drawing.
    // The canvas version had to clamp a top-row
    // popup to the top edge of this view, so a top
    // number-row key's popup landed ON the key
    // itself, under the finger, which defeats the
    // purpose. A PopupWindow sits above the key,
    // over the strip / app area, so every row —
    // including the top number row — pops visibly
    // above the pressed key. It also removes itself
    // cleanly on dismiss, so no ghost bubble is
    // left over the strip.
    // Code 32 (Wilson, Oct 30, 2026): the code 31
    // popup used showAtLocation() with SCREEN
    // coordinates, but a PopupWindow from an IME
    // window treats those as relative to the
    // keyboard window, so every popup was clipped
    // to the BOTTOM of the keyboard — exactly what
    // Wilson reported on v31 ("all the popping is
    // happening on the bottom of the keyboard").
    // showAsDropDown() is anchor-relative, so
    // Android positions it from the key itself,
    // and that coordinate confusion cannot happen.
    private var keyPopup: PopupWindow? = null

    private fun dismissKeyPopup() {
        try { keyPopup?.dismiss() } catch (e: Exception) { }
        keyPopup = null
    }

    private fun showKeyPopup() {
        val key = pressedKey
        val rect = pressedRect
        if (key == null || rect == null || cursorMode || variantMode) {
            dismissKeyPopup()
            return
        }
        try {
            dismissKeyPopup()
            val density = resources.displayMetrics.density
            val bubble = TextView(context).apply {
                // While flicking, the popup shows the
                // secondary symbol, not the letter —
                // otherwise the popup would say "q"
                // while a "1" is about to be typed.
                text = flickSecondary ?: key.popupLabel
                textSize =
                    if (mode == KeyboardMode.EMOJI && key.action == KeyAction.CHAR) 44f else 32f
                gravity = Gravity.CENTER
                setSingleLine(true)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    // Same shape as the main keys, Nov 2, 2026:
                    // 8dp corners (was 10dp), so the popup
                    // above a pressed key reads as a larger
                    // version of that key, LeanType-style.
                    cornerRadius = 8 * density
                    setColor(palette.popup)
                    palette.outline?.let { setStroke((1 * density).toInt().coerceAtLeast(1), it) }
                }
                setTextColor(palette.text)
            }
            val popupW = maxOf(rect.width() * 1.25f, dp(56f))
            val popupH = rect.height() * 1.45f + dp(12f)
            // Anchor-relative, code 32: showAsDropDown
            // positions the popup from this view's
            // bottom-left corner, so xOff is the
            // popup's left edge in view coordinates,
            // and yOff is its top edge minus this
            // view's height. Above the key by
            // default; below it only if above would
            // run off the top of the screen.
            val left = (rect.centerX() - popupW / 2)
                .coerceIn(0f, (width - popupW).coerceAtLeast(0f))
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            val screenTop = loc[1] + rect.top - popupH - dp(4f)
            val yOff = if (screenTop >= 0) {
                (rect.top - popupH - dp(4f) - height).toInt()
            } else {
                (rect.bottom + dp(4f) - height).toInt()
            }
            val popup = PopupWindow(
                bubble, popupW.toInt(), popupH.toInt(), false
            )
            popup.isClippingEnabled = false
            popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            keyPopup = popup
            popup.showAsDropDown(this, left.toInt(), yOff)
            // Secondary reveal: the symbol slides up into
            // the bubble and settles with a small overshoot,
            // the same pop iOS uses when the alternate
            // character takes over the preview.
            if (flickSecondary != null) {
                bubble.pivotX = popupW / 2f
                bubble.pivotY = popupH / 2f
                bubble.translationY = dp(14f)
                bubble.scaleX = 0.82f
                bubble.scaleY = 0.82f
                bubble.alpha = 0.55f
                bubble.animate()
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(170)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
                    .start()
            }
        } catch (e: Exception) {
            keyPopup = null
        }
    }


    // Swipe state
    private val swipePoints = mutableListOf<PointF>()
    private val swipeTimes = mutableListOf<Long>()
    private val visitedLetters = mutableListOf<String>()
    // Last shape-match score, in dp, for the debug line. Set by
    // shapeMatch() so the next debug line shows not just which
    // word won, but by how much — otherwise a wrong winner like
    // hell-over-hello cannot be told apart from a close call.
    var lastShapeScoreDp: Int? = null
        private set
    private var downPoint = PointF()

    // Space-cursor state
    private var cursorMode = false
    private var lastCursorX = 0f
    private var cursorAccum = 0f
    private var lastCursorY = 0f
    private var cursorAccumY = 0f

    private var lastShiftTap = 0L

    // Long-press accent picker state
    private var variantMode = false
    private var variantBase: Key? = null
    private var variantList: List<String> = emptyList()
    private var variantSelected = -1
    private var longPressKey: Key? = null
    private val longPressRunnable = Runnable {
        val base = longPressKey
        if (base != null && base == pressedKey && base.action == KeyAction.CHAR) {
            val variants = ACCENTS[base.output.lowercase().firstOrNull()] ?: emptyList()
            if (variants.isNotEmpty()) {
                dismissKeyPopup()
                variantMode = true
                variantBase = base
                variantList = if (shiftOn) variants.map { it.uppercase() } else variants
                variantSelected = 0
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                invalidate()
            }
        }
    }

    companion object {
        // Flick secondary symbols, Nov 2, 2026 (Wilson):
        // the little symbol in the corner of each letter
        // key, typed by pulling DOWN on that key, without
        // switching to the 123 page. This is the
        // Gboard / iPad flick gesture, and the same
        // hint idea HeliBoard / LeanType use: a small
        // symbol shown on the key itself. Top row is
        // the digits, lower rows are the common
        // punctuation for that letter. The map is
        // drawn on the keys (see onDraw), so it does
        // not have to be memorised. Only Letters
        // mode has flick secondaries; 123 / #+= keys
        // already are the symbol, so they need none.
        // Code 44 (Wilson, Nov 9, 2026): the map now
        // mirrors the iPad's Key Flicks exactly,
        // read straight off an iPad keyboard photo
        // (iDownloadBlog, "How to type faster on
        // iPad with Key Flicks"): home row @ # $ &
        // * ( ) ' ", bottom row % - + = / ; :,
        // ! on the comma key, ? on the period key.
        // The old map had the home and bottom rows
        // shifted by one symbol each (s was $, d was
        // #, z was *, and so on) — every flick gave
        // the neighbour's symbol.
        val SECONDARY = mapOf(
            'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
            'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0",
            'a' to "@", 's' to "#", 'd' to "$", 'f' to "&", 'g' to "*",
            'h' to "(", 'j' to ")", 'k' to "'", 'l' to "\"",
            'z' to "%", 'x' to "-", 'c' to "+", 'v' to "=", 'b' to "/",
            'n' to ";", 'm' to ":",
            ',' to "!", '.' to "?"
        )

        val ACCENTS = mapOf(
            'a' to listOf("à", "á", "â", "ä", "ã", "å", "æ"),
            'e' to listOf("è", "é", "ê", "ë"),
            'i' to listOf("ì", "í", "î", "ï"),
            'o' to listOf("ò", "ó", "ô", "ö", "õ", "ø"),
            'u' to listOf("ù", "ú", "û", "ü"),
            'n' to listOf("ñ"),
            'c' to listOf("ç"),
            's' to listOf("ß", "ś", "š"),
            'y' to listOf("ý", "ÿ"),
            'l' to listOf("ł"),
            'z' to listOf("ź", "ż", "ž"),
            'r' to listOf("ř"),
            't' to listOf("ť"),
            'd' to listOf("ď"),
            'g' to listOf("ğ")
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private var deleteRepeating = false
    private val deleteRepeat = object : Runnable {
        override fun run() {
            if (deleteRepeating) {
                typedWord = typedWord.dropLast(1)
                noteTypedWordChange()
                onKey?.invoke(Key("⌫", "⌫", KeyAction.DELETE))
                handler.postDelayed(this, 70)
            }
        }
    }
    private var spaceHeld = false
    private val spaceCursorStart = Runnable {
        if (spaceHeld) {
            dismissKeyPopup()
            cursorMode = true
            lastCursorX = downPoint.x
            lastCursorY = downPoint.y
            cursorAccum = 0f
            cursorAccumY = 0f
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    }

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        setShadowLayer(12f, 0f, 4f, Color.argb(90, 0, 0, 0))
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        strokeWidth = 8f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        rebuildRows()
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun mixColor(from: Int, to: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        return Color.argb(
            255,
            (Color.red(from) + (Color.red(to) - Color.red(from)) * u).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * u).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * u).toInt()
        )
    }

    private fun charKey(c: Char): Key {
        val shown = if (shiftOn) c.uppercaseChar().toString() else c.toString()
        return Key(shown, shown, KeyAction.CHAR, shown)
    }

    // Code 39 (Wilson, Nov 3, 2026): the emoji key was too
    // "out there" on the bottom row — first the grinning face
    // was swapped for a calmer smile, then Wilson asked for
    // smaller and monochrome. So the key now shows U+263A
    // WHITE SMILING FACE with U+FE0E (text presentation,
    // forcing a monochrome outline instead of a colour
    // emoji), drawn smaller than the letter keys (see
    // onDraw). The emoji page itself is unchanged — the
    // colour emoji are still all there once the page opens.
    private fun emojiKey(): Key = Key("☺︎", "☺︎", KeyAction.MODE, mode = KeyboardMode.EMOJI, weight = 0.9f)

    private val EMOJIS = listOf(
        "😀", "😂", "😍", "🥰", "😎", "🤔", "😢", "😡", "👍", "👏",
        "❤️", "🔥", "💯", "🎉", "🙏", "🙌", "⭐", "🌙", "☀️", "🎂",
        "🍕", "🚗", "🏠", "⚽", "🎵", "📱", "💡", "😊", "😅", "😴"
    )

    private fun rebuildRows() {
        val numberRow = listOf(
            "1234567890".map { Key(it.toString(), it.toString(), KeyAction.CHAR, it.toString()) }
        )
        rows = when (mode) {
            KeyboardMode.LETTERS -> (if (showNumberRow) numberRow else emptyList()) + listOf(
                "qwertyuiop".map { charKey(it) },
                "asdfghjkl".map { charKey(it) },
                listOf(Key("⇧", "⇧", KeyAction.SHIFT, weight = 1.5f)) +
                    "zxcvbnm".map { charKey(it) } +
                    listOf(Key("⌫", "⌫", KeyAction.DELETE, weight = 1.5f)),
                listOf(
                    Key("123", "123", KeyAction.MODE, mode = KeyboardMode.NUMBERS, weight = 1.3f),
                    // Oct 29, 2026 (Wilson): comma and emoji swapped,
                    // and the mic moved off the bottom row to the top
                    // strip — so the bottom row is now 123, comma,
                    // emoji, space, period, enter. The mic's 0.8
                    // weight went back to the spacebar, so the period
                    // and enter keys end up exactly where they were.
                    Key(",", ",", KeyAction.CHAR, ",", weight = 1.0f),
                    emojiKey(),
                    Key("space", "space", KeyAction.SPACE, weight = 4.0f),
                    Key(".", ".", KeyAction.CHAR, ".", weight = 1.0f),
                    Key("⏎", "⏎", KeyAction.ENTER, weight = 1.3f)
                )
            )
            KeyboardMode.NUMBERS -> listOf(
                "1234567890".map { Key(it.toString(), it.toString(), KeyAction.CHAR, it.toString()) },
                listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\"")
                    .map { Key(it, it, KeyAction.CHAR, it) },
                listOf(Key("#+=", "#+=", KeyAction.MODE, mode = KeyboardMode.SYMBOLS, weight = 1.5f)) +
                    listOf(".", ",", "?", "!", "'").map { Key(it, it, KeyAction.CHAR, it) } +
                    listOf(Key("⌫", "⌫", KeyAction.DELETE, weight = 1.5f)),
                listOf(
                    Key("ABC", "ABC", KeyAction.MODE, mode = KeyboardMode.LETTERS, weight = 1.5f),
                    emojiKey(),
                    Key("🔢", "🔢", KeyAction.MODE, mode = KeyboardMode.NUMPAD, weight = 1.0f),
                    Key("space", "space", KeyAction.SPACE, weight = 3.2f),
                    Key(".", ".", KeyAction.CHAR, ".", weight = 1.0f),
                    Key("⏎", "⏎", KeyAction.ENTER, weight = 1.5f)
                )
            )
            KeyboardMode.SYMBOLS -> listOf(
                listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "=")
                    .map { Key(it, it, KeyAction.CHAR, it) },
                listOf("_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•")
                    .map { Key(it, it, KeyAction.CHAR, it) },
                listOf(Key("123", "123", KeyAction.MODE, mode = KeyboardMode.NUMBERS, weight = 1.5f)) +
                    listOf(".", ",", "?", "!", "'").map { Key(it, it, KeyAction.CHAR, it) } +
                    listOf(Key("⌫", "⌫", KeyAction.DELETE, weight = 1.5f)),
                listOf(
                    Key("ABC", "ABC", KeyAction.MODE, mode = KeyboardMode.LETTERS, weight = 1.5f),
                    emojiKey(),
                    Key("space", "space", KeyAction.SPACE, weight = 4.0f),
                    Key(".", ".", KeyAction.CHAR, ".", weight = 1.0f),
                    Key("⏎", "⏎", KeyAction.ENTER, weight = 1.5f)
                )
            )
            KeyboardMode.NUMPAD -> listOf(
                // Telephone-style number pad, for dialling, PINs,
                // amounts and any time a full keyboard is in the way.
                // Reach it from the 123 page (🔢 key), ABC goes back.
                listOf("1", "2", "3").map { Key(it, it, KeyAction.CHAR, it) },
                listOf("4", "5", "6").map { Key(it, it, KeyAction.CHAR, it) },
                listOf("7", "8", "9").map { Key(it, it, KeyAction.CHAR, it) },
                listOf("*", "0", "#").map { Key(it, it, KeyAction.CHAR, it) },
                listOf(
                    Key("123", "123", KeyAction.MODE, mode = KeyboardMode.NUMBERS, weight = 1.5f),
                    Key("ABC", "ABC", KeyAction.MODE, mode = KeyboardMode.LETTERS, weight = 1.5f),
                    Key("space", "space", KeyAction.SPACE, weight = 2.0f),
                    Key("⌫", "⌫", KeyAction.DELETE, weight = 1.5f),
                    Key(".", ".", KeyAction.CHAR, ".", weight = 1.0f),
                    Key("⏎", "⏎", KeyAction.ENTER, weight = 1.5f)
                )
            )
            KeyboardMode.EMOJI -> listOf(
                EMOJIS.subList(0, 10).map { Key(it, it, KeyAction.CHAR, it) },
                EMOJIS.subList(10, 20).map { Key(it, it, KeyAction.CHAR, it) },
                EMOJIS.subList(20, 30).map { Key(it, it, KeyAction.CHAR, it) },
                listOf(
                    Key("ABC", "ABC", KeyAction.MODE, mode = KeyboardMode.LETTERS, weight = 1.5f),
                    Key("space", "space", KeyAction.SPACE, weight = 3.8f),
                    Key("⌫", "⌫", KeyAction.DELETE, weight = 1.5f),
                    Key(".", ".", KeyAction.CHAR, ".", weight = 1.0f),
                    Key("⏎", "⏎", KeyAction.ENTER, weight = 1.5f)
                )
            )
        }
        layoutKeys()
    }

    private fun layoutKeys() {
        if (width == 0) return
        // LeanType-style geometry, Nov 2, 2026 (Wilson):
        // tighter 4dp gaps between keys (was 6dp), so the
        // keys themselves fill more of the keyboard and
        // the layout reads like LeanType/AOSP, not like
        // widely spaced iPhone-style keys.
        gap = if (sizeScale < 1f) dp(3f) else dp(4f)
        // Fixed-height keyboard, Oct 29, 2026: the view used to
        // measure to its current row count, so switching Letters
        // (5 rows with the number row on) to 123 (4 rows) shrank the
        // whole keyboard by one row, the app above it jumped, and
        // the screen felt like it was flickering. Now the view is
        // always 5 rows tall (see onMeasure) and the rows stretch to
        // fill it, so a mode switch never resizes the window — keys
        // just get a little taller in 4-row modes, and the bottom
        // row never moves.
        // Debug banner offset, Oct 29, 2026 (Wilson): the banner
        // used to draw over the top of the keyboard, covering the
        // top row and hiding the letter popups that rise above it.
        // Now, while a debug line is showing, the keys shift down
        // below the banner and shrink slightly to fit, so the banner
        // never sits on top of a key. Letter popups are drawn after
        // the banner in onDraw, so they draw on top of it. When the
        // banner clears, layoutKeys() runs again and the keys move
        // back to their normal positions.
        val debugOffset = if (debugLine != null) dp(30f) else 0f
        rowHeight = if (height > 0) {
            (height - debugOffset - gap * (rows.size + 1)) / rows.size
        } else {
            dp(52f) * sizeScale
        }
        val rects = mutableListOf<KeyRect>()
        // Bottom-anchor the rows: if this view is still at its old
        // (taller) height when a mode with fewer rows is drawn, the
        // bottom row — and the spacebar in it — stays at the bottom
        // instead of floating one row up. When the height matches the
        // rows exactly, this is the same as starting at `gap`.
        val rowsHeight = rowHeight * rows.size + gap * (rows.size + 1) + debugOffset
        var top = if (height > rowsHeight) height - rowsHeight + gap + debugOffset else gap + debugOffset
        val insetRowIndex = if (showNumberRow && mode == KeyboardMode.LETTERS) 2 else 1
        // Code 48 (Wilson, Nov 18, 2026: the PIN pad was "just
        // too wide"): the number pad is a compact pad centered on
        // the keyboard, at most 360dp wide, instead of stretching
        // three digits across a full tablet width. Taps outside
        // the pad do nothing (keyAt only accepts touches near a
        // key). On a narrow screen it is simply full width.
        val fullW = width - gap * 2
        val contentW = if (mode == KeyboardMode.NUMPAD) minOf(fullW, dp(360f)) else fullW
        val contentLeft = gap + (fullW - contentW) / 2f
        for ((rowIndex, row) in rows.withIndex()) {
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val isInsetRow = rowIndex == insetRowIndex && mode == KeyboardMode.LETTERS
            val inset = if (isInsetRow) (contentW - contentW * 0.9f) / 2f else 0f
            val rowWidth = if (isInsetRow) contentW * 0.9f else contentW
            var left = contentLeft + inset
            for (key in row) {
                val w = rowWidth * key.weight / totalWeight - gap
                rects.add(KeyRect(key, RectF(left, top, left + w, top + rowHeight)))
                left += w + gap
            }
            top += rowHeight + gap
        }
        keyRects = rects
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // Always 5 rows tall, whatever the current mode has — see
        // layoutKeys. 5 is the most rows any mode uses (Letters with
        // the number row, and the number pad), so nothing ever grows
        // or shrinks when switching modes.
        // Dec 18, 2026: 4 rows tall with the number row off, 5 with it
        // on or on the number pad (see ViewSettings.keyboardRows). Was
        // always 5, which stretched the 4 letter rows a fifth too tall.
        val n = ViewSettings.keyboardRows(mode == KeyboardMode.NUMPAD, showNumberRow)
        val h = if (sizeScale < 1f) (dp(52f) * sizeScale * n + dp(3f) * (n + 1)).roundToInt()
            else (dp(52f) * n + dp(4f) * (n + 1)).roundToInt()
        setMeasuredDimension(w, h)
    }

    /**
     * Plain nearest-key hit test, reverted Nov 2, 2026.
     *
     * History: Oct 28-29, 2026 added predictive widening —
     * predicted next letters got a 1.7x distance advantage
     * and space got an unconditional 2.0x advantage, to
     * catch taps in the gap between "v"/"b" and space.
     * Wilson reported Nov 2, 2026 that the widening made
     * typing WORSE: a precise tap could be stolen by the
     * predicted key or by space. Lesson, generalized:
     * never let a prediction override the key the user
     * actually aimed at on a near-miss.
     *
     * So this is now what LeanType/AOSP does: the key
     * whose visible rect is nearest the touch wins, with
     * no boost for any key. A tap inside a key still has
     * distance 0 and wins outright; a tap in a gap goes
     * to the nearest key, not the predicted one.
     * Do NOT re-add a boost here without Wilson's word.
     */
    private fun keyAt(x: Float, y: Float): KeyRect? {
        if (keyRects.isEmpty()) return null
        var best: KeyRect? = null
        var bestScore = Float.MAX_VALUE
        for (kr in keyRects) {
            val dx = when {
                x < kr.rect.left -> kr.rect.left - x
                x > kr.rect.right -> x - kr.rect.right
                else -> 0f
            }
            val dy = when {
                y < kr.rect.top -> kr.rect.top - y
                y > kr.rect.bottom -> y - kr.rect.bottom
                else -> 0f
            }
            val dist = hypot(dx, dy)
            if (dist < bestScore) {
                bestScore = dist
                best = kr
            }
        }
        // Accept only if reasonably near a key.
        return if (bestScore <= dp(26f)) best else null
    }

    /**
     * Code 50, predictive touch — rebuilt with a guard after the
     * Oct 28 version made typing worse (a precise tap could be
     * stolen by a predicted key). Wilson asked for prediction again
     * on Nov 18, 2026, so it is back, but only where the tap is
     * genuinely ambiguous:
     * - A tap in the CENTRE of a key (the middle 60% of its width
     *   and height) always types that key, whatever is predicted.
     * - A tap near a key's edge, in a gap, or just below the bottom
     *   row weighs two things: how close it is to each nearby key
     *   (a soft Gaussian around each key centre), and how likely
     *   that key is next for the word being typed
     *   (Dictionary.nextKeyPrior). So a tap on the lower edge of
     *   "j" after "a" gives "n" ("an", "and"), and a tap on the lower
     *   edge of "b" or "v" right after "the" gives Space.
     * - Only on the letters page, only after the first letter of a
     *   word, and never when the typed letters are not the start of
     *   any dictionary word.
     */
    private fun keyForTap(x: Float, y: Float): KeyRect? {
        downResolvedByPrior = false
        val nearest = keyAt(x, y) ?: return null
        if (!predictiveTouch || mode != KeyboardMode.LETTERS) return nearest
        val nk = nearest.key
        val nearestIsLetter = nk.action == KeyAction.CHAR &&
            nk.output.length == 1 && nk.output[0].isLetter()
        if (!nearestIsLetter && nk.action != KeyAction.SPACE) return nearest
        val r = nearest.rect
        if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) {
            val fx = kotlin.math.abs(x - r.centerX()) / (r.width() / 2f)
            val fy = kotlin.math.abs(y - r.centerY()) / (r.height() / 2f)
            if (nk.action == KeyAction.SPACE) {
                if (fy <= 0.6f) return nearest
            } else if (fx <= 0.6f && fy <= 0.6f) {
                return nearest
            }
        }
        val prefix = typedWord
        if (prefix.isEmpty()) return nearest
        val prior = Dictionary.nextKeyPrior(prefix) ?: return nearest
        val letterRects = keyRects.filter {
            it.key.action == KeyAction.CHAR && it.key.output.length == 1 && it.key.output[0].isLetter()
        }
        if (letterRects.isEmpty()) return nearest
        val keyW = letterRects.map { it.rect.width() }.sorted()[letterRects.size / 2]
        val keyH = rowHeight.takeIf { it > 0f } ?: keyW
        val sx = keyW * 0.45f
        val sy = keyH * 0.45f
        var best = nearest
        var bestScore = -1f
        for (kr in keyRects) {
            val isLetter = kr.key.action == KeyAction.CHAR &&
                kr.key.output.length == 1 && kr.key.output[0].isLetter()
            val isSpace = kr.key.action == KeyAction.SPACE
            if (!isLetter && !isSpace) continue
            // Horizontal distance to a wide Space bar is 0 anywhere
            // over it; for letters it is to the key centre.
            val dx = if (isSpace) {
                when {
                    x < kr.rect.left -> kr.rect.left - x
                    x > kr.rect.right -> x - kr.rect.right
                    else -> 0f
                }
            } else x - kr.rect.centerX()
            val dy = y - kr.rect.centerY()
            if (kotlin.math.abs(dx) > keyW * 1.2f || kotlin.math.abs(dy) > keyH * 1.2f) continue
            val touch = kotlin.math.exp(-(dx * dx) / (2f * sx * sx) - (dy * dy) / (2f * sy * sy))
            val ch = if (isSpace) ' ' else kr.key.output[0].lowercaseChar()
            // 25% flat share, so an unpredicted key can still win
            // on a clearly closer tap.
            val score = touch * (0.25f / 27f + 0.75f * (prior[ch] ?: 0f))
            if (score > bestScore) {
                bestScore = score
                best = kr
            }
        }
        downResolvedByPrior = best !== nearest
        return best
    }

    private fun pathLength(): Float {
        var total = 0f
        for (i in 1 until swipePoints.size) {
            total += hypot(
                swipePoints[i].x - swipePoints[i - 1].x,
                swipePoints[i].y - swipePoints[i - 1].y
            )
        }
        return total
    }

    // Swipe decoding, Dec 2026 rewrite (Wilson: "most words I swipe
    // are wrong versus iOS and Android"). The matcher that lived here
    // scored an order-blind shape distance, only kept the 12 best
    // shapes before word frequency counted at all, and dropped anything
    // past a fixed threshold, so a slightly sloppy swipe of a common
    // word lost to a rare one or typed nothing. It is replaced by
    // SwipeDecoder (plain Kotlin, unit-tested and benchmarked in
    // SwipeAccuracyTest): letters aligned in order, coverage of the
    // whole path, path length, precise ends, and log word frequency
    // plus sentence context. This function only gathers the inputs from
    // the live layout. It returns the best word and keeps the next two
    // in lastSwipeAlternatives for the strip, as before.
    private fun shapeMatch(): String? {
        lastSwipeAlternatives = emptyList()
        lastSwipeResults = emptyList()
        lastSwipeSample = null
        lastShapeScoreDp = null
        if (swipePoints.size < 2) return null
        val centers = HashMap<Char, SwipeDecoder.Pt>()
        val widths = ArrayList<Float>()
        val rowCenters = sortedSetOf<Float>()
        for (kr in keyRects) {
            val k = kr.key
            if (k.action == KeyAction.CHAR && k.output.length == 1 && k.output[0].isLetter()) {
                val c = k.output[0].lowercaseChar()
                if (!centers.containsKey(c)) {
                    centers[c] = SwipeDecoder.Pt(kr.rect.centerX(), kr.rect.centerY())
                    widths.add(kr.rect.width())
                    rowCenters.add(kr.rect.centerY())
                }
            }
        }
        if (centers.size < 2) return null
        widths.sort()
        // Key pitch, not bare key size: one key across includes the gap.
        val keyW = widths[widths.size / 2] + gap
        val rows = rowCenters.toList()
        val keyH = if (rows.size >= 2) (rows.last() - rows.first()) / (rows.size - 1) else rowHeight + gap
        if (keyW <= 0f || keyH <= 0f) return null
        lastSwipeSample = SwipeSample(
            swipePoints.map { TypingLog.P(it.x, it.y) },
            TypingLog.origin(centers.values.map { TypingLog.P(it.x, it.y) }), keyW, keyH
        )
        val (dictWords, dictLower) = Dictionary.swipeCandidates()
        // Sentence context: the IME's ordered predictions first, then
        // the generic bigram table for the previous word.
        val context = HashMap<String, Int>()
        for ((ci, cw) in contextWords.withIndex()) context.putIfAbsent(cw.lowercase(), ci)
        val prev = previousWord.lowercase()
        if (prev.isNotEmpty()) {
            for (w in Dictionary.BIGRAMS[prev] ?: emptyList()) context.putIfAbsent(w.lowercase(), 5)
        }
        val results = SwipeDecoder.decode(
            swipePoints.map { SwipeDecoder.Pt(it.x, it.y) },
            centers, keyW, keyH, dictWords, dictLower,
            personal = personalWords, context = context,
            ranks = Dictionary.swipeRanks(),
            // Dec 15, 2026: how well each word follows the word before.
            nextProb = if (prev.isNotEmpty() && Dictionary.languageCode == "en")
                pairProbFor?.invoke(prev) ?: NgramModel.nextProb(prev) else emptyMap(),
            memory = lastSwipeSample?.let { sample ->
                try { swipeMemoryFor?.invoke(sample) } catch (e: Exception) { null }
            } ?: emptyMap()
        )
        val best = results.firstOrNull() ?: return null
        lastSwipeResults = results.take(10)
        lastShapeScoreDp = (best.letterError * keyW / resources.displayMetrics.density).roundToInt()
        val bestLower = best.word.lowercase()
        lastSwipeAlternatives = results.drop(1).map { it.word }
            .filter { it.lowercase() != bestLower }
            .distinctBy { it.lowercase() }
            .take(2)
        return best.word
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                multiTouchBlocked = false
                downPoint.set(event.x, event.y)
                swipePoints.clear()
                swipeTimes.clear()
                swipePoints.add(PointF(event.x, event.y))
                swipeTimes.add(event.eventTime)
                downTimeMs = event.eventTime
                visitedLetters.clear()
                cursorMode = false
                spaceHeld = false
                val hit = keyForTap(event.x, event.y)
                pressedKey = hit?.key
                pressedRect = hit?.rect
                downAction = hit?.key?.action
                // Flick tracking starts here, and only
                // here: downKey is the one key a flick
                // can come from, whatever key the
                // finger later slides over.
                downKey = if (mode == KeyboardMode.LETTERS &&
                    hit?.key?.action == KeyAction.CHAR
                ) hit.key else null
                flickSecondary = null
                flickPull = 0f
                showKeyPopup()
                if (hit?.key?.action == KeyAction.SPACE) {
                    spaceHeld = true
                    lastCursorX = event.x
                    handler.postDelayed(spaceCursorStart, 400)
                }
                if (hit?.key?.action == KeyAction.DELETE) {
                    deleteRepeating = true
                    handler.removeCallbacks(deleteRepeat)
                    handler.postDelayed(deleteRepeat, 450)
                }
                if (hit?.key?.action == KeyAction.CHAR && mode == KeyboardMode.LETTERS) {
                    visitedLetters.add(hit.key.output.lowercase())
                    longPressKey = hit.key
                    handler.removeCallbacks(longPressRunnable)
                    handler.postDelayed(longPressRunnable, 500)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Two-thumb rollover (Dec 14, 2026). Fast
                // two-thumb typists land the next thumb
                // before the last one lifts. The old code
                // froze the gesture here and then threw
                // BOTH taps away, so fast typing lost
                // letters; Gboard and iOS keep both. Now,
                // when the first finger is a plain tap (no
                // swipe trace, flick, accent picker, space
                // cursor or Delete repeat yet), it is
                // committed right now, where that finger
                // is, and the new finger starts a tap of
                // its own. Code 39's guard still holds for
                // a real glide or a held key: that gesture
                // stays frozen as before and can never
                // turn into a ghost swipe.
                val firstIndex = event.findPointerIndex(activePointerId)
                val newIndex = event.actionIndex
                val simpleTap = firstIndex >= 0 && !multiTouchBlocked &&
                    visitedLetters.distinct().size <= 1 &&
                    !cursorMode && !variantMode && flickSecondary == null &&
                    !(downAction == KeyAction.DELETE && event.eventTime - downTimeMs >= 450L) &&
                    pathLength() < dp(20f)
                if (!simpleTap) {
                    multiTouchBlocked = true
                    return true
                }
                val newId = event.getPointerId(newIndex)
                val newX = event.getX(newIndex)
                val newY = event.getY(newIndex)
                val up = MotionEvent.obtain(
                    downTimeMs, event.eventTime, MotionEvent.ACTION_UP,
                    event.getX(firstIndex), event.getY(firstIndex), 0
                )
                val down = MotionEvent.obtain(
                    event.eventTime, event.eventTime, MotionEvent.ACTION_DOWN,
                    newX, newY, 0
                )
                synthetic = true
                try {
                    onTouchEvent(up)
                    onTouchEvent(down)
                } finally {
                    synthetic = false
                    up.recycle()
                    down.recycle()
                }
                activePointerId = newId
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (liftedId != activePointerId) {
                    // The other thumb lifted; the first
                    // gesture stays blocked until it ends.
                    return true
                }
                // The tracked thumb lifted while another
                // thumb is still down. Its tap cannot be
                // committed through the normal ACTION_UP
                // path (that event only fires when the
                // last finger lifts), so this gesture ends
                // with nothing committed rather than a
                // ghost word — one lost tap in an overlap
                // is far less damage than a wrong word
                // plus a trailing space. The remaining
                // thumb's lift will also commit nothing,
                // because its DOWN was never recorded;
                // it starts clean on its next DOWN.
                if (!multiTouchBlocked) {
                    // Rollover: the newer thumb lifted first.
                    // Its tap is a whole tap, so commit it;
                    // the older thumb was already committed
                    // when this one landed, and its own lift
                    // is ignored (activePointerId is cleared).
                    val index = event.actionIndex
                    val up = MotionEvent.obtain(
                        downTimeMs, event.eventTime, MotionEvent.ACTION_UP,
                        event.getX(index), event.getY(index), 0
                    )
                    synthetic = true
                    try {
                        onTouchEvent(up)
                    } finally {
                        synthetic = false
                        up.recycle()
                    }
                    activePointerId = -1
                    return true
                }
                activePointerId = -1
                multiTouchBlocked = false
                dismissKeyPopup()
                pressedKey = null
                pressedRect = null
                flickSecondary = null
                flickPull = 0f
                downKey = null
                swipePoints.clear()
                swipeTimes.clear()
                visitedLetters.clear()
                handler.removeCallbacks(longPressRunnable)
                handler.removeCallbacks(spaceCursorStart)
                deleteRepeating = false
                handler.removeCallbacks(deleteRepeat)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                // Frozen while a second thumb is down:
                // no tracing, no flick, no cursor move.
                // Without this, the second thumb's
                // position would extend the first
                // thumb's trace into a ghost swipe.
                if (multiTouchBlocked) return true
                // Rollover: only the finger this gesture
                // belongs to moves it. event.x is pointer 0,
                // which can be another thumb.
                if (event.findPointerIndex(activePointerId) != 0) return true
                // Flick to a secondary symbol, Nov 2, 2026:
                // pull DOWN on a letter key to type the
                // small symbol in its corner. Gated hard
                // so a glide word cannot become a flick
                // by accident: the pull must be short
                // (under 350 ms), mostly vertical (down
                // more than 2.5x the sideways drift, and
                // at least 30dp down), and it must start
                // on a letter key with no second letter
                // traced yet. A glide to the letter in
                // the row below is diagonal (its row is
                // inset by about half a key), so it fails
                // the vertical test and traces normally.
                // Code 39 (Wilson, Nov 3, 2026): the
                // pull was 18dp, and a two-thumb tap
                // roll on a phone reached it by
                // accident, turning plain taps into
                // symbols. 30dp is a deliberate pull,
                // past a tap roll, but still well
                // inside one key's height.
                // Once a flick is set, later moves are
                // ignored: the finger stays on this
                // gesture until it lifts, it does not
                // start tracing a word or switch keys.
                // Code 50 (Wilson: "Swiping I'm is impossible, just
                // gives me 8"): i sits straight above k and m, so a
                // swipe i -> m is a straight downward pull and met
                // the flick test 30dp in, then every later move was
                // ignored and "8" was typed. A flick is a short pull
                // that stays near its own key: the finger is still
                // traced while the flick is pending, and if it
                // carries on past the middle of the row below, the
                // flick is cancelled and the gesture is a swipe.
                if (flickSecondary != null) {
                    swipePoints.add(PointF(event.x, event.y))
                    swipeTimes.add(event.eventTime)
                    val startRect = pressedRect
                    val limit = if (startRect != null) {
                        startRect.bottom + rowHeight * 0.5f
                    } else downPoint.y + dp(60f)
                    if (event.y > limit ||
                        kotlin.math.abs(event.x - downPoint.x) > dp(40f)
                    ) {
                        flickSecondary = null
                        flickPull = 0f
                        downKey = null // no second flick in this gesture
                        // Re-trace the letters this path crossed
                        // while the flick was pending.
                        visitedLetters.clear()
                        for (pt in swipePoints) {
                            val s = keyAt(pt.x, pt.y)
                            if (s != null && s.key.action == KeyAction.CHAR &&
                                pt.x in s.rect.left..s.rect.right &&
                                pt.y in s.rect.top..s.rect.bottom
                            ) {
                                val letter = s.key.output.lowercase()
                                if (visitedLetters.isEmpty() || visitedLetters.last() != letter) {
                                    visitedLetters.add(letter)
                                }
                            }
                        }
                        showKeyPopup()
                        invalidate()
                        return true
                    }
                    return true
                }
                if (!variantMode && !cursorMode && downKey != null &&
                    visitedLetters.size <= 1
                ) {
                    val dx = event.x - downPoint.x
                    val dy = event.y - downPoint.y
                    val secondary = downKey!!.output.lowercase()
                        .firstOrNull()?.let { SECONDARY[it] }
                    // Follow the finger while it is still a
                    // downward pull, so the keycap animation
                    // plays before the flick actually commits.
                    // A sideways move is a swipe, not a pull,
                    // and the key snaps back.
                    val pulling = secondary != null &&
                        dy > 0f && dy > kotlin.math.abs(dx) * 1.5f
                    val nextPull = if (pulling) (dy / dp(30f)).coerceIn(0f, 1f) else 0f
                    if (nextPull != flickPull) {
                        flickPull = nextPull
                        invalidate()
                    }
                    if (secondary != null &&
                        dy > dp(30f) && dy > kotlin.math.abs(dx) * 2.5f &&
                        event.eventTime - downTimeMs < 350L
                    ) {
                        flickSecondary = secondary
                        flickPull = 1f
                        handler.removeCallbacks(longPressRunnable)
                        showKeyPopup()
                        invalidate()
                        return true
                    }
                }
                // A slow swipe start could trigger the long-press
                // accent picker (500 ms on one key) and then stay
                // trapped in it, so the swipe never traced at all.
                // Sliding more than 20dp away cancels the picker and
                // falls through to normal swipe tracing below.
                if (variantMode &&
                    hypot(event.x - downPoint.x, event.y - downPoint.y) > dp(20f)
                ) {
                    variantMode = false
                    variantSelected = -1
                    showKeyPopup()
                    invalidate()
                }
                if (variantMode) {
                    // Slide across the accent row to pick a variant.
                    val rect = pressedRect
                    if (rect != null && variantList.isNotEmpty()) {
                        val variantW = rect.width()
                        val totalW = variantW * variantList.size
                        val startX = (rect.centerX() - totalW / 2).coerceIn(0f, width - totalW)
                        val idx = ((event.x - startX) / variantW).toInt()
                            .coerceIn(0, variantList.size - 1)
                        if (idx != variantSelected) {
                            variantSelected = idx
                            invalidate()
                        }
                    }
                    return true
                }
                if (cursorMode) {
                    // Horizontal: 8dp per character (was 14dp), so a
                    // half-screen slide now moves about twice as many
                    // characters and a long jump no longer needs the
                    // whole screen width.
                    val dx = event.x - lastCursorX
                    cursorAccum += dx
                    lastCursorX = event.x
                    val step = dp(8f)
                    while (cursorAccum >= step) {
                        cursorAccum -= step
                        onCursorMove?.invoke(1)
                    }
                    while (cursorAccum <= -step) {
                        cursorAccum += step
                        onCursorMove?.invoke(-1)
                    }
                    // Vertical: 30dp per line, up or down. This sends
                    // the system's line-up / line-down command, so it
                    // follows the app's own line wrapping.
                    val dy = event.y - lastCursorY
                    cursorAccumY += dy
                    lastCursorY = event.y
                    val stepY = dp(30f)
                    while (cursorAccumY >= stepY) {
                        cursorAccumY -= stepY
                        onCursorLineMove?.invoke(1)
                    }
                    while (cursorAccumY <= -stepY) {
                        cursorAccumY += stepY
                        onCursorLineMove?.invoke(-1)
                    }
                    return true
                }
                swipePoints.add(PointF(event.x, event.y))
                swipeTimes.add(event.eventTime)
                if (hypot(event.x - downPoint.x, event.y - downPoint.y) > dp(20f)) {
                    spaceHeld = false
                    handler.removeCallbacks(spaceCursorStart)
                    handler.removeCallbacks(longPressRunnable)
                }
                val hit = keyAt(event.x, event.y)
                // Swipe tracing, Oct 29, 2026 (systematic fix, not
                // per-word): only record a letter when the finger is
                // actually inside that key's rectangle, because
                // keyAt() returns the NEAREST key, so recording on
                // nearest alone recorded every key passed NEAR and
                // made garbage traces. But move events alone are too
                // sparse: a fast swipe jumps 20-40dp between events
                // and can skip a whole key's rectangle, so its letter
                // never appears in the trace and the word fails to
                // match. Fixing that word by word would mean going
                // through the whole dictionary. So the segment from
                // the previous point to this one is sampled every
                // ~8dp, and every key rectangle that segment crosses
                // records its letter, in order (deduped against the
                // last one). That fixes skipped letters for every
                // word at once, instead of one word at a time.
                if (mode == KeyboardMode.LETTERS && swipePoints.size >= 2) {
                    val prev = swipePoints[swipePoints.size - 2]
                    val curr = swipePoints[swipePoints.size - 1]
                    val dist = hypot(curr.x - prev.x, curr.y - prev.y)
                    val steps = maxOf(1, (dist / dp(8f)).toInt())
                    for (i in 1..steps) {
                        val fx = prev.x + (curr.x - prev.x) * i / steps
                        val fy = prev.y + (curr.y - prev.y) * i / steps
                        val sample = keyAt(fx, fy)
                        if (sample != null &&
                            sample.key.action == KeyAction.CHAR &&
                            fx in sample.rect.left..sample.rect.right &&
                            fy in sample.rect.top..sample.rect.bottom
                        ) {
                            val letter = sample.key.output.lowercase()
                            if (visitedLetters.isEmpty() ||
                                visitedLetters.last() != letter
                            ) {
                                visitedLetters.add(letter)
                            }
                        }
                    }
                } else if (hit != null && hit.key.action == KeyAction.CHAR &&
                    mode == KeyboardMode.LETTERS &&
                    event.x in hit.rect.left..hit.rect.right &&
                    event.y in hit.rect.top..hit.rect.bottom
                ) {
                    val letter = hit.key.output.lowercase()
                    if (visitedLetters.isEmpty() || visitedLetters.last() != letter) {
                        visitedLetters.add(letter)
                    }
                }
                // Code 50: a predicted key stays pressed through small
                // finger jitter; only a real slide (14dp+) switches.
                val jitterOnly = downResolvedByPrior &&
                    hypot(event.x - downPoint.x, event.y - downPoint.y) < dp(14f)
                if (hit != null && hit.key != pressedKey && !jitterOnly) {
                    pressedKey = hit.key
                    pressedRect = hit.rect
                    showKeyPopup()
                    if (hit.key.action == KeyAction.DELETE) {
                        deleteRepeating = true
                        handler.removeCallbacks(deleteRepeat)
                        handler.postDelayed(deleteRepeat, 450)
                    } else {
                        deleteRepeating = false
                        handler.removeCallbacks(deleteRepeat)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Rollover: the last finger up is one whose tap
                // was already committed (or never started), so
                // it types nothing. Its state is cleared below
                // by the same reset as a cancel.
                val staleFinger = !synthetic &&
                    event.actionMasked == MotionEvent.ACTION_UP &&
                    event.getPointerId(0) != activePointerId
                if (staleFinger) {
                    spaceHeld = false
                    handler.removeCallbacks(spaceCursorStart)
                    handler.removeCallbacks(longPressRunnable)
                    deleteRepeating = false
                    handler.removeCallbacks(deleteRepeat)
                    cursorMode = false
                    variantMode = false
                    variantSelected = -1
                    dismissKeyPopup()
                    pressedKey = null
                    pressedRect = null
                    flickSecondary = null
                    flickPull = 0f
                    downKey = null
                    downAction = null
                    swipePoints.clear()
                    swipeTimes.clear()
                    visitedLetters.clear()
                    activePointerId = -1
                    multiTouchBlocked = false
                    invalidate()
                    return true
                }
                spaceHeld = false
                handler.removeCallbacks(spaceCursorStart)
                handler.removeCallbacks(longPressRunnable)
                deleteRepeating = false
                handler.removeCallbacks(deleteRepeat)
                val wasCursor = cursorMode
                cursorMode = false
                val wasVariant = variantMode
                val pickedVariant = if (variantSelected in variantList.indices) {
                    variantList[variantSelected]
                } else null
                variantMode = false
                variantSelected = -1
                val key = pressedKey
                dismissKeyPopup()
                pressedKey = null
                pressedRect = null
                // Code 39 (Wilson, Nov 3, 2026): two-thumb tap
                // typing kept turning into ghost words — a tap
                // that rolls a little into the next key cleared
                // the old bar (2 distinct letters, >50dp) and
                // shapeMatch then committed a whole word,
                // usually several in a row while typing fast.
                // A short, fast, 2-letter trace is now a tap,
                // not a swipe: it only counts as a swipe if
                // it is long (>90dp, about two and a half
                // phone keys) or slow (>=300ms, a deliberate
                // drag rather than a tap roll). That keeps
                // every 3+ letter swipe and every long
                // 2-letter swipe (to, in, me, go, and the
                // rest) unchanged; only adjacent-key pairs
                // like "we" / "as" lose fast-swipe, and
                // those are two taps for a two-thumb
                // typist anyway. A suppressed roll falls
                // through to the normal tap commit below,
                // so at worst one letter is wrong, never
                // a whole ghost word.
                val gestureDurationMs = event.eventTime - downTimeMs
                val distinctLetters = visitedLetters.distinct().size
                val tracePath = pathLength()
                val shortFastTwoLetter = distinctLetters == 2 &&
                    tracePath <= dp(90f) && gestureDurationMs < 300L
                val wasSwipe = mode == KeyboardMode.LETTERS &&
                    distinctLetters >= 2 &&
                    tracePath > dp(50f) && !shortFastTwoLetter &&
                    !multiTouchBlocked
                // Capture the traced letters BEFORE clearing: visitedLetters
                // already dedupes consecutive repeats (h-e-l-o for hello),
                // and bestSwipeMatch tolerates that one missing letter.
                val tracedLetters = visitedLetters.toList()
                // Swipe debug (DebugMode, off by default): every
                // gesture (not every tap) shows what tracing saw —
                // trace, dictionary match, whether it counted as a
                // swipe, distinct letters, and path length. That
                // tells us whether tracing, the swipe threshold, or
                // matching is the failing step.
                val debugTrace = tracedLetters.joinToString("")
                val debugPathDp = (pathLength() / resources.displayMetrics.density).roundToInt()
                val debugMatch = if (debugTrace.isNotEmpty()) {
                    Dictionary.bestSwipeMatch(debugTrace, personalWords)
                } else null
                val debugShape = if (wasSwipe) shapeMatch() else null
                // Show this even when the trace is empty — that is
                // the whole point of the debug tool. The old version
                // only showed a popup when a trace existed, so when
                // tracing failed completely (the exact bug being
                // chased), the popup never happened at all and the
                // user saw nothing. An empty trace with a long path
                // is itself the diagnosis: the finger moved, but no
                // letters were recorded.
                if (debugPathDp > 20) {
                    showDebug(
                        "Swipe: trace=${debugTrace.ifEmpty { "(empty)" }} " +
                            "match=${debugMatch ?: "none"} shape=${debugShape ?: "none"} " +
                            "shapeScore=${lastShapeScoreDp?.let { "${it}dp" } ?: "none"} " +
                            "swipe=$wasSwipe distinct=${tracedLetters.distinct().size} " +
                            "path=${debugPathDp}dp"
                    )
                }
                swipePoints.clear()
                swipeTimes.clear()
                visitedLetters.clear()
                activePointerId = -1
                multiTouchBlocked = false
                invalidate()
                // Flick commit: the secondary symbol, not
                // the letter. It is punctuation or a
                // digit, so it ends the current word
                // exactly like a punctuation tap does,
                // and it never goes through autocorrect
                // as if it were a letter. A cancelled
                // gesture types nothing.
                val flick = flickSecondary
                flickSecondary = null
                flickPull = 0f
                downKey = null
                if (event.actionMasked == MotionEvent.ACTION_CANCEL || wasCursor) return true
                if (flick != null) {
                    typedWord = ""
                    typedWordHadUpper = false
                    noteTypedWordChange()
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    playKeySound()
                    onKey?.invoke(Key(flick, flick, KeyAction.CHAR, flick))
                    return true
                }
                if (wasVariant && pickedVariant != null) {
                    val variantKey = Key(pickedVariant, pickedVariant, KeyAction.CHAR, pickedVariant)
                    if (mode == KeyboardMode.LETTERS) {
                        typedWord += pickedVariant.lowercase()
                        noteTypedWordChange()
                    }
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    playKeySound()
                    onKey?.invoke(variantKey)
                    return true
                }
                // Code 36, editing gesture (Fleksy / ASK
                // idea, in general terms): a quick slide
                // left starting on Delete deletes a whole
                // word, instead of one character. Gated
                // hard so it cannot fire by accident: the
                // finger must have started on Delete, slid
                // left at least one key width, and lifted
                // in under 450ms (before delete-repeat
                // starts deleting characters on its own).
                // A slow hold on Delete keeps its old
                // repeat behaviour, unchanged.
                if (downAction == KeyAction.DELETE &&
                    event.eventTime - downTimeMs < 450L &&
                    downPoint.x - event.x > dp(60f)
                ) {
                    onDeleteWord?.invoke()
                    return true
                }
                if (wasSwipe) {
                    // Shape first, letter-sequence second, garbage
                    // never: the old short-trace fallback committed
                    // the raw trace when nothing matched, which is
                    // exactly how "hello" became "hgfdghjklo" and
                    // "trying" became "trtyujnbhg" in the text field.
                    // Now an unmatched swipe commits nothing at all —
                    // garbage in the message is worse than nothing,
                    // and the user can tap-type that word instead.
                    // Swipe is one word at a time, and onSwipeWord
                    // now adds the trailing space automatically.
                    val traced = tracedLetters.joinToString("")
                    val match = debugShape
                        ?: if (traced.isNotEmpty()) {
                            Dictionary.bestSwipeMatch(traced, personalWords)
                        } else null
                    if (match != null) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        playKeySound()
                        onSwipeWord?.invoke(match)
                    }
                    return true
                }
                if (key == null) return true
                // One pop per tap commit, for every key type — the
                // sound sits next to the haptics, not in each branch.
                playKeySound()
                when (key.action) {
                    KeyAction.SHIFT -> {
                        val now = SystemClock.uptimeMillis()
                        if (shiftLock) {
                            shiftLock = false
                            shiftOn = false
                        } else if (now - lastShiftTap < 350) {
                            shiftLock = true
                            shiftOn = true
                        } else {
                            shiftOn = !shiftOn
                        }
                        lastShiftTap = now
                    }
                    KeyAction.MODE -> key.mode?.let { mode = it }
                    KeyAction.VOICE -> {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onKey?.invoke(key)
                    }
                    KeyAction.CHAR -> {
                        if (mode == KeyboardMode.LETTERS) {
                            // Only letters extend the word being typed.
                            // Punctuation (e.g. the comma key on the main
                            // row) ends the word, or autocorrect would
                            // try to correct "word," as if it were a word.
                            if (key.output.length == 1 && key.output[0].isLetter()) {
                                if (key.output[0].isUpperCase()) typedWordHadUpper = true
                                recordWordTap(downPoint.x, downPoint.y, key.output[0].lowercaseChar())
                                typedWord += key.output.lowercase()
                            } else {
                                typedWord = ""
                                typedWordHadUpper = false
                            }
                            noteTypedWordChange()
                        } else if (mode == KeyboardMode.NUMBERS || mode == KeyboardMode.SYMBOLS ||
                            mode == KeyboardMode.NUMPAD
                        ) {
                            typedWord = ""
                            noteTypedWordChange()
                        }
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onKey?.invoke(key)
                        // Punctuation typed from the 123 / #+= pages
                        // returns to ABC automatically — typing an
                        // apostrophe in "don't" should not need a
                        // second tap on ABC. Digits stay put, so a
                        // multi-digit number is not interrupted, and
                        // other symbols ($, -, /, etc.) stay too, so
                        // sequences like $100 or 2026-10 are not broken.
                        if ((mode == KeyboardMode.NUMBERS || mode == KeyboardMode.SYMBOLS) &&
                            key.output in setOf("'", "\"", ".", ",", "?", "!", ";", ":")
                        ) {
                            mode = KeyboardMode.LETTERS
                        }
                    }
                    KeyAction.SPACE -> {
                        // Autocorrect bug fix: do NOT clear typedWord
                        // before invoking onKey. PressPopIME's
                        // handleSpace() reads typedWord to decide the
                        // correction — clearing it first meant the word
                        // was always empty there, so autocorrect never
                        // ran at all. Clear it after, as before.
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onKey?.invoke(key)
                        typedWord = ""
                        typedWordHadUpper = false
                        noteTypedWordChange()
                    }
                    KeyAction.DELETE -> {
                        typedWord = typedWord.dropLast(1)
                        if (typedWord.isEmpty()) typedWordHadUpper = false
                        noteTypedWordChange()
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onKey?.invoke(key)
                    }
                    KeyAction.ENTER -> {
                        // Same reason as Space: PressPopIME learns the
                        // word on Enter, so it must still be present
                        // when onKey runs. Clear it after.
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onKey?.invoke(key)
                        typedWord = ""
                        typedWordHadUpper = false
                        noteTypedWordChange()
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(palette.background)
        trailPaint.color = palette.accentBottom

        for ((key, rect) in keyRects) {
            val isPressed = key == pressedKey
            // Manna & Milk 3D keys, Nov 2, 2026 (Wilson):
            // Manna's buttons are a face over a solid
            // dark edge — CSS `box-shadow: 0 4px 0
            // var(--edge)`, with a dark border — and on
            // press the face sinks 2px and the edge
            // shrinks to 2px. Translated to canvas:
            // the edge is a rounded rect 3dp below the
            // face, so a 3dp dark strip shows under
            // every key (the 4dp LeanType gap leaves
            // 1dp of background under it, so rows do
            // not merge). A pressed face moves down
            // 2dp while its edge stays put, so the
            // visible strip shrinks to 1dp — the same
            // sinking press. The face itself is a
            // light-top to darker-bottom gradient, so
            // the top catches the light like a raised
            // button. Dark mode uses Manna's dark
            // recipe: slate face (#2A3546) over a
            // near-black edge (#0C121A), not just a
            // darker flat grey. Corners and gaps stay
            // LeanType: 8dp corners, 4dp gaps.
            val isAction = key.action in listOf(
                KeyAction.SHIFT, KeyAction.DELETE,
                KeyAction.MODE, KeyAction.ENTER
            )
            val isShiftOn = key.action == KeyAction.SHIFT && shiftOn
            // Code 51: colors come from the chosen theme.
            val pal = palette
            val edgeColor = pal.edge
            val (faceTop, faceBottom) = when {
                isShiftOn && isPressed -> pal.accentBottom to pal.accentBottom
                isShiftOn -> pal.accentTop to pal.accentBottom
                isPressed -> pal.pressedTop to pal.pressedBottom
                isAction -> pal.actionTop to pal.actionBottom
                else -> pal.keyTop to pal.keyBottom
            }
            val edgeRect = RectF(rect).apply { offset(0f, dp(3f)) }
            val faceRect = RectF(rect).apply {
                var drop = if (isPressed) dp(2f) else 0f
                // iPhone pull: the keycap itself travels
                // down a few dp with the finger. The dark
                // edge stays put, so the cap looks lifted
                // off its base.
                if (isPressed && flickPull > 0f) drop += dp(5f) * flickPull
                if (drop != 0f) offset(0f, drop)
            }
            keyPaint.shader = null
            keyPaint.color = edgeColor
            canvas.drawRoundRect(edgeRect, dp(8f), dp(8f), keyPaint)
            keyPaint.shader = LinearGradient(
                faceRect.left, faceRect.top, faceRect.left, faceRect.bottom,
                faceTop, faceBottom,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(faceRect, dp(8f), dp(8f), keyPaint)
            keyPaint.shader = null
            pal.outline?.let { oc ->
                outlinePaint.color = oc
                outlinePaint.strokeWidth = dp(1f)
                val o = RectF(faceRect).apply { inset(dp(0.5f), dp(0.5f)) }
                canvas.drawRoundRect(o, dp(8f), dp(8f), outlinePaint)
            }
            textPaint.color = when {
                key.action == KeyAction.SHIFT && shiftOn -> pal.accentText
                else -> pal.text
            }
            textPaint.textSize = when {
                // Code 39: the emoji mode key is smaller than
                // the letter keys (16dp vs 22dp), per Wilson's
                // "smaller monochrome" ask — it should sit
                // quietly on the bottom row, not shout.
                key.action == KeyAction.MODE && key.mode == KeyboardMode.EMOJI -> labelDp(16f)
                mode == KeyboardMode.EMOJI && key.action == KeyAction.CHAR -> labelDp(24f)
                key.label.length > 2 -> labelDp(15f)
                else -> labelDp(22f)
            }
            // The return arrow (⏎) is a thin outline glyph, so in
            // regular weight it reads much lighter than the letters.
            // Action keys (enter, shift, delete, mode) are bold, so
            // their symbols match the letters in visual weight.
            textPaint.typeface = if (key.action in listOf(
                    KeyAction.ENTER, KeyAction.SHIFT,
                    KeyAction.DELETE, KeyAction.MODE
                )
            ) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // Text rides the face, not the slot: a
            // pressed key's label sinks with it, 2dp.
            val y = faceRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            val pullHint = if (isPressed && flickPull > 0f &&
                mode == KeyboardMode.LETTERS &&
                key.action == KeyAction.CHAR &&
                key.output.length == 1 && key.output[0].isLetter()
            ) {
                SECONDARY[key.output.lowercase().first()]
            } else null
            if (pullHint != null) {
                // Pull the letter down and out, and bring
                // the corner symbol into the center at
                // full size and the primary color. Clipped
                // to the key so it does not spill onto the
                // row below.
                val p = flickPull
                val primary = textPaint.color
                val grey = palette.hint
                canvas.save()
                canvas.clipRect(rect)
                textPaint.alpha = ((1f - p) * 255f).toInt().coerceIn(0, 255)
                canvas.drawText(
                    key.label,
                    faceRect.centerX(),
                    y + rect.height() * 0.65f * p,
                    textPaint
                )
                textPaint.textSize = dp(11f)
                textPaint.textAlign = Paint.Align.CENTER
                val hintW = textPaint.measureText(pullHint)
                val startX = faceRect.right - dp(5f) - hintW / 2f
                val startY = faceRect.top + dp(13f)
                textPaint.textSize = dp(11f) + (dp(22f) - dp(11f)) * p
                textPaint.color = mixColor(grey, primary, p)
                textPaint.alpha = (180 + 75f * p).toInt().coerceIn(0, 255)
                canvas.drawText(
                    pullHint,
                    startX + (faceRect.centerX() - startX) * p,
                    startY + (y - startY) * p,
                    textPaint
                )
                canvas.restore()
                textPaint.alpha = 255
                textPaint.color = primary
                textPaint.textSize = labelDp(22f)
            } else {
                canvas.drawText(key.label, faceRect.centerX(), y, textPaint)
            }
            // Flick secondary hint, Nov 2, 2026: the
            // small symbol in the top-right corner of
            // each letter key, same 8dp-corner key
            // shape, grey so it never competes with
            // the letter. This is what a pull down on
            // that key types. Letters mode only.
            // Hidden while the pull animation is
            // already moving that same symbol.
            if (pullHint == null && mode == KeyboardMode.LETTERS &&
                key.action == KeyAction.CHAR &&
                key.output.length == 1 && key.output[0].isLetter()
            ) {
                val hint = key.output.lowercase().firstOrNull()
                    ?.let { SECONDARY[it] }
                if (hint != null) {
                    textPaint.typeface = Typeface.DEFAULT
                    textPaint.textSize = dp(11f)
                    textPaint.color = palette.hint
                    textPaint.textAlign = Paint.Align.RIGHT
                    canvas.drawText(
                        hint, faceRect.right - dp(5f), faceRect.top + dp(14f), textPaint
                    )
                    textPaint.textAlign = Paint.Align.CENTER
                }
            }
        }

        // In-keyboard debug banner (see showDebug above).
        if (debugLine != null) {
            val bannerH = dp(30f)
            val banner = RectF(0f, 0f, width.toFloat(), bannerH)
            keyPaint.color = Color.parseColor("#111827")
            canvas.drawRect(banner, keyPaint)
            textPaint.color = Color.WHITE
            textPaint.typeface = Typeface.DEFAULT
            var size = dp(13f)
            textPaint.textSize = size
            while (size > dp(9f) &&
                textPaint.measureText(debugLine!!) > width - dp(16f)
            ) {
                size -= dp(1f)
                textPaint.textSize = size
            }
            val y = banner.centerY() -
                (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(debugLine!!, width / 2f, y, textPaint)
        }

        // Swipe trail.
        if (swipePoints.size > 1) {
            for (i in 1 until swipePoints.size) {
                canvas.drawLine(
                    swipePoints[i - 1].x, swipePoints[i - 1].y,
                    swipePoints[i].x, swipePoints[i].y, trailPaint
                )
            }
        }

        // Long-press accent picker row, above the pressed key.
        if (variantMode && pressedRect != null && variantList.isNotEmpty()) {
            val rect = pressedRect!!
            val variantW = rect.width()
            val totalW = variantW * variantList.size
            val startX = (rect.centerX() - totalW / 2).coerceIn(0f, width - totalW)
            // Code 28: clamp to the top of the keyboard
            // view, or a top-row key's picker is drawn
            // off-screen and never shows.
            val top = (rect.top - rect.height() - dp(10f)).coerceAtLeast(0f)
            for ((i, variant) in variantList.withIndex()) {
                val vRect = RectF(
                    startX + i * variantW, top,
                    startX + (i + 1) * variantW - gap, top + rect.height()
                )
                // Same Manna 3D as the main keys:
                // dark edge 3dp below, gradient face.
                val vEdge = RectF(vRect).apply { offset(0f, dp(3f)) }
                val (vTop, vBottom) = if (i == variantSelected) {
                    palette.accentTop to palette.accentBottom
                } else {
                    palette.keyTop to palette.keyBottom
                }
                keyPaint.shader = null
                keyPaint.color = palette.edge
                canvas.drawRoundRect(vEdge, dp(8f), dp(8f), keyPaint)
                keyPaint.shader = LinearGradient(
                    vRect.left, vRect.top, vRect.left, vRect.bottom,
                    vTop, vBottom,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(vRect, dp(8f), dp(8f), keyPaint)
                keyPaint.shader = null
                palette.outline?.let { oc ->
                    outlinePaint.color = oc
                    outlinePaint.strokeWidth = dp(1f)
                    canvas.drawRoundRect(vRect, dp(8f), dp(8f), outlinePaint)
                }
                textPaint.color = if (i == variantSelected) palette.accentText
                    else palette.text
                textPaint.textSize = dp(22f)
                val y = vRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
                canvas.drawText(variant, vRect.centerX(), y, textPaint)
            }
        }

        // Code 31: key popups are no longer drawn
        // here — see showKeyPopup(), a PopupWindow
        // above the key in screen space, so top-row
        // keys (including the number row) pop above
        // the key instead of on top of it.
        // Space-cursor indicator.
        if (cursorMode) {
            textPaint.textSize = dp(14f)
            textPaint.color = palette.accentBottom
            canvas.drawText("◀ cursor ▶ ▲▼", width / 2f, dp(18f), textPaint)
        }
    }
}
