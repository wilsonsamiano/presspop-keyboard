package com.wilson.presspopkeyboard

import org.junit.Assert.assertTrue
import org.junit.Test

/** The generated Omarchy themes meet the code 51 contrast rules. */
class ThemeContrastTest {
    @Test
    fun omarchyThemesAreReadable() {
        val bad = ArrayList<String>()
        for (p in OmarchyThemes.palettes) {
            fun check(what: String, a: Int, b: Int, min: Float) {
                val c = ThemeColors.contrast(a, b)
                if (c < min - 0.01f) bad.add("${p.label} $what %.2f".format(c))
            }
            check("key vs background", p.keyTop, p.background, ThemeColors.KEY_VS_BACKGROUND)
            check("letters", p.text, p.keyTop, ThemeColors.TEXT_VS_KEY)
            check("letters on action keys", p.text, p.actionTop, ThemeColors.ICON_VS_ACTION)
            check("corner hint", p.hint, p.keyTop, ThemeColors.HINT_VS_KEY)
            check("shift text", p.accentText, p.accentTop, ThemeColors.ICON_VS_ACTION)
        }
        println("THEMES " + OmarchyThemes.palettes.size + " bad: " + bad)
        assertTrue(bad.joinToString(), bad.isEmpty())
    }
}
