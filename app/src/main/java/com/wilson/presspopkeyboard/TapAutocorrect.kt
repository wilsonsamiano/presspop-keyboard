package com.wilson.presspopkeyboard

/**
 * When Space may replace a tapped word with TapDecoder's pick
 * (Auto-replace mode), and when the pick is only offered in the strip.
 * Plain Kotlin, tuned on TapAccuracyTest.
 */
object TapAutocorrect {
    // Typed letters are not a word: replace when the fix clearly beats
    // both the typed letters and the next-best word.
    private const val TYPO_MARGIN = 1.5f
    private const val TYPO_LEAD = 0.5f
    // Typed letters ARE a word: only when the taps were so far off that
    // another word is overwhelmingly more likely (an edge tap, never a
    // centre tap; see TapAccuracyTest.centreTapsOnRealWordsAreKept).
    private const val REAL_WORD_MARGIN = 5.0f
    private const val REAL_WORD_LEAD = 2.0f

    fun shouldReplace(r: TapDecoder.Result): Boolean {
        if (!r.changed) return false
        if (Dictionary.neverAutoFix(r.typedLetters, r.word)) return false
        return if (r.typedIsWord) r.margin >= REAL_WORD_MARGIN && r.lead >= REAL_WORD_LEAD
        else r.margin >= TYPO_MARGIN && r.lead >= TYPO_LEAD
    }
}
