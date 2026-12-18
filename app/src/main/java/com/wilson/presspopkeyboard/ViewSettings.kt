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

    /**
     * How many rows of height the keys get.
     *
     * Dec 18, 2026 (Wilson: "too tall in comparison to google keyboard"):
     * the keys always got room for 5 rows, the most any page has. With
     * the number row off, the letters, 123, symbols and emoji pages have
     * 4 rows, so each row was stretched into a fifth of extra height:
     * letter keys about 66dp tall instead of 52dp, a whole row taller
     * than they needed to be. Now the keyboard is as tall as the pages
     * you use: 5 rows with the number row on, 4 with it off. The 123
     * and symbols pages match the letters page either way, so switching
     * between them still never changes the height (the Oct 29 fix).
     * Only the phone-style number pad has 5 rows; it gets them, and the
     * keyboard grows by one row while it is open.
     */
    fun keyboardRows(numberPad: Boolean, numberRow: Boolean): Int =
        if (numberPad || numberRow) 5 else 4

    /** Height of the suggestion strip, in dp. Was 56; 48 is closer to Gboard's. */
    const val STRIP_DP = 48

    /**
     * Height of the floating keyboard's see-through layer.
     *
     * Dec 18, 2026 (Wilson: Floating and Micro only "move left or right
     * slightly"): Android puts the keyboard's view in its own frame with
     * "as tall as its contents", which overrode the full-screen height the
     * floating layer asked for. The layer shrank to the card, so the card
     * had no room above it and could only slide sideways. The layer now
     * takes all the height Android offers ([offered], or [screen] when
     * Android offers no limit), so the card can be dragged anywhere.
     */
    fun floatingLayerHeight(offered: Int, offeredIsLimit: Boolean, screen: Int): Int =
        if (offeredIsLimit && offered > 0) offered else screen
}
