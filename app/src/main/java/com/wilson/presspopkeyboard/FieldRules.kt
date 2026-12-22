package com.wilson.presspopkeyboard

import android.text.InputType

/**
 * What kind of text box the keyboard is typing into, decided from its
 * inputType alone. Only compile-time constants are used, so this runs
 * in plain JVM tests (FieldRulesTest).
 *
 * Dec 22, 2026 (Wilson: autocorrect and double-space period stopped):
 * every field with the "no suggestions" flag used to count as a
 * password. Many chat boxes set that flag, and there the keyboard
 * silently lost autocorrect, the strip and the double-space period.
 */
object FieldRules {

    /** A field that hides or protects what is typed. */
    fun isPassword(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * A field whose words are left exactly as typed, with no strip and
     * no learning: a password, or a "no suggestions" field that does not
     * look like sentences (user names, codes, code editors).
     */
    fun isLeftAlone(inputType: Int): Boolean =
        isPassword(inputType) ||
            (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 && !isSentences(inputType))

    /** The field itself says it holds sentences. */
    private fun isSentences(inputType: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0) return true
        val multiLine = inputType and
            (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
        if (multiLine && inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0) return true
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT -> true
            else -> false
        }
    }
}
