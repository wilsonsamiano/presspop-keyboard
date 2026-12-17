package com.wilson.presspopkeyboard

/**
 * When Space may replace a tapped word with TapDecoder's pick
 * (Auto-replace mode), and when the pick is only offered in the strip.
 * Plain Kotlin, tuned on TapAccuracyTest.
 */
object TapAutocorrect {
    // Typed letters are not a word: replace when the fix clearly beats
    // the typed letters as a new word. Dec 15, 2026: no lead over the
    // next-best word is needed any more; a typo left in the text is a
    // miss either way, and in sentence tests requiring a lead only kept
    // more typos without saving a single new name.
    internal var TYPO_MARGIN = 1.5f
    internal var TYPO_LEAD = 0f
    // Typed letters ARE a word: only when the taps were so far off that
    // another word is overwhelmingly more likely (an edge tap, never a
    // centre tap; see TapAccuracyTest.centreTapsOnRealWordsAreKept).
    // Dec 17, 2026: 4 (was 5); centre taps are still never changed.
    internal var REAL_WORD_MARGIN = 4.0f
    internal var REAL_WORD_LEAD = 2.0f

    // An EARLIER word, checked again once the word after it is typed
    // (Dec 2026, Wilson picked "fix the whole word"). The word was
    // already left alone once without the next word, so these bars are
    // at least as high as the ones at Space. Tuned in ContextFixTest.
    internal var NEXT_TYPO_MARGIN = 0.5f
    internal var NEXT_REAL_WORD_MARGIN = 3.0f
    internal var NEXT_REAL_WORD_LEAD = 1.0f

    fun shouldReplaceWithNext(r: TapDecoder.Result): Boolean {
        if (!r.changed) return false
        if (Dictionary.neverAutoFix(r.typedLetters, r.word)) return false
        return if (r.typedIsWord) r.margin >= NEXT_REAL_WORD_MARGIN && r.lead >= NEXT_REAL_WORD_LEAD
        else r.margin >= NEXT_TYPO_MARGIN
    }

    fun shouldReplace(r: TapDecoder.Result): Boolean {
        if (!r.changed) return false
        if (Dictionary.neverAutoFix(r.typedLetters, r.word)) return false
        return if (r.typedIsWord) r.margin >= REAL_WORD_MARGIN && r.lead >= REAL_WORD_LEAD
        else r.margin >= TYPO_MARGIN && r.lead >= TYPO_LEAD
    }
}
