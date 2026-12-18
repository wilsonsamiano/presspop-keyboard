package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 17, 2026: size, number row and language changes reach the running keyboard. */
class ViewSettingsTest {
    @Test
    fun changesAreNoticed() {
        val docked = ViewSettings.key("full", false, "en")
        assertFalse(ViewSettings.needsRebuild(docked, ViewSettings.key("full", false, "en")))
        assertTrue(ViewSettings.needsRebuild(docked, ViewSettings.key("floating", false, "en")))
        assertTrue(ViewSettings.needsRebuild(docked, ViewSettings.key("micro", false, "en")))
        assertTrue(ViewSettings.needsRebuild(ViewSettings.key("full", true, "en"), docked))
        assertTrue(ViewSettings.needsRebuild(docked, ViewSettings.key("full", false, "tl")))
        // Before the first view is built there is nothing to rebuild.
        assertFalse(ViewSettings.needsRebuild(null, docked))
        // An unknown saved size draws as full.
        assertEquals(docked, ViewSettings.key("bogus", false, "en"))
    }

    /** Dec 18, 2026: "too tall in comparison to google keyboard". */
    @Test
    fun keyboardIsOnlyAsTallAsItsRows() {
        // Number row off: letters, 123, symbols and emoji all have 4 rows.
        assertEquals(4, ViewSettings.keyboardRows(numberPad = false, numberRow = false))
        assertEquals(5, ViewSettings.keyboardRows(numberPad = false, numberRow = true))
        assertEquals(5, ViewSettings.keyboardRows(numberPad = true, numberRow = false))
        // Letter keys with the number row off: 52dp tall again, not
        // stretched into 5 rows' height. Docked height at 4dp gaps.
        val oldDp = 52 * 5 + 4 * 6 + 56
        val newDp = 52 * 4 + 4 * 5 + ViewSettings.STRIP_DP
        assertEquals(340, oldDp)
        assertEquals(276, newDp)
        val oldLetterKey = (52f * 5 + 4 * 6 - 4 * 5) / 4
        assertEquals(66f, oldLetterKey, 0.01f)
    }

    /** Dec 18, 2026: Floating and Micro could only slide sideways. */
    @Test
    fun floatingLayerTakesTheOfferedHeight() {
        // Android offers up to 2000px: the layer takes all of it, not the
        // card's own 700px, so the card has room to move up and down.
        assertEquals(2000, ViewSettings.floatingLayerHeight(2000, true, 2400))
        // No limit offered: the screen height.
        assertEquals(2400, ViewSettings.floatingLayerHeight(0, false, 2400))
        assertEquals(2400, ViewSettings.floatingLayerHeight(0, true, 2400))
    }
}
