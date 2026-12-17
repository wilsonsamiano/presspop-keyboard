package com.wilson.presspopkeyboard

/**
 * Every color one keyboard theme draws with (code 51, see
 * KeyboardTheme for the list and the contrast rules). Kept in its own
 * file with no Android imports, so the JVM tests can check the
 * contrast of the generated themes (Omarchy, Material You).
 */
data class KeyboardPalette(
    val id: String,
    val label: String,
    val isDark: Boolean,
    val background: Int,
    val keyTop: Int,
    val keyBottom: Int,
    val actionTop: Int,
    val actionBottom: Int,
    val pressedTop: Int,
    val pressedBottom: Int,
    val edge: Int,
    val text: Int,
    val hint: Int,
    val accentTop: Int,
    val accentBottom: Int,
    val accentText: Int,
    val strip: Int,
    val panel: Int,
    val popup: Int,
    /** A 1dp outline around every key, or null for none (High Contrast only). */
    val outline: Int?
)
