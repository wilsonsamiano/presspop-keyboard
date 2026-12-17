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
}
