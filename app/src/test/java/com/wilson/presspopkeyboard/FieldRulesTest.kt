package com.wilson.presspopkeyboard

import android.text.InputType as T
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which fields lose autocorrect, the strip and learning (Dec 22, 2026). */
class FieldRulesTest {
    private val text = T.TYPE_CLASS_TEXT
    private val quiet = T.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    @Test fun chatBoxWithNoSuggestionsStillGetsAutocorrect() {
        val multi = text or quiet or T.TYPE_TEXT_FLAG_MULTI_LINE or T.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertFalse(FieldRules.isLeftAlone(multi))
        assertFalse(FieldRules.isLeftAlone(text or quiet or T.TYPE_TEXT_FLAG_AUTO_CORRECT))
        assertFalse(FieldRules.isLeftAlone(text or quiet or T.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
    }

    @Test fun userNamesAndCodeAreLeftAlone() {
        assertTrue(FieldRules.isLeftAlone(text or quiet))
        assertTrue(FieldRules.isLeftAlone(text or quiet or T.TYPE_TEXT_FLAG_MULTI_LINE))
        assertTrue(FieldRules.isLeftAlone(text or quiet or T.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertFalse(FieldRules.isPassword(text or quiet))
    }

    @Test fun everyPasswordKindIsLeftAloneWhateverElseItSets() {
        val extra = quiet or T.TYPE_TEXT_FLAG_AUTO_CORRECT or
            T.TYPE_TEXT_FLAG_MULTI_LINE or T.TYPE_TEXT_FLAG_CAP_SENTENCES
        for (v in listOf(
            T.TYPE_TEXT_VARIATION_PASSWORD,
            T.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            T.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )) {
            assertTrue(FieldRules.isPassword(text or v or extra))
            assertTrue(FieldRules.isLeftAlone(text or v or extra))
            assertTrue(FieldRules.isLeftAlone(text or v))
        }
        assertTrue(FieldRules.isLeftAlone(T.TYPE_CLASS_NUMBER or T.TYPE_NUMBER_VARIATION_PASSWORD))
    }

    @Test fun plainFieldsAreNormal() {
        assertFalse(FieldRules.isLeftAlone(text))
        assertFalse(FieldRules.isLeftAlone(text or T.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT))
        assertFalse(FieldRules.isLeftAlone(T.TYPE_CLASS_NUMBER))
    }
}
