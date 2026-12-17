package com.wilson.presspopkeyboard

/**
 * Settings that shape the keyboard's view itself: the size ("one_handed":
 * full, left, right, floating, micro), the number row, and the language.
 *
 * Dec 17, 2026 (Wilson, testing v54: Floating and Micro stayed docked,
 * and the number row stayed on after he turned it off): Android keeps
 * the keyboard running between uses and asks for its view only once, so
 * these were read once and never again. The keyboard now notes them when
 * it builds the view and builds it again when any of them has changed.
 */
object ViewSettings {
    val SIZES = listOf("full", "left", "right", "floating", "micro")

    /** Unknown saved sizes count as full, as the keyboard draws them. */
    fun normalizeSize(mode: String?): String = if (mode in SIZES) mode!! else "full"

    /** One string for the settings the view was built with. */
    fun key(size: String?, numberRow: Boolean, language: String?): String =
        "${normalizeSize(size)}|${if (numberRow) 1 else 0}|${language ?: "en"}"

    /** The same, read from the app's settings. */
    fun keyFrom(prefs: android.content.SharedPreferences): String = key(
        prefs.getString("one_handed", "full"),
        prefs.getBoolean("number_row", false),
        prefs.getString("language_code", null)
            ?: if (prefs.getBoolean("tagalog", false)) "tl" else "en"
    )

    /** True when the view built for [built] no longer matches [saved]. */
    fun needsRebuild(built: String?, saved: String): Boolean = built != null && built != saved
}
