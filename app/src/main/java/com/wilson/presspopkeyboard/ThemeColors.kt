package com.wilson.presspopkeyboard

/**
 * Plain color math for the generated themes (Omarchy, Material You),
 * with no Android imports so the JVM tests can run it. Colors are
 * ARGB ints, as android.graphics.Color uses.
 */
object ThemeColors {
    fun parse(hex: String): Int {
        val h = hex.removePrefix("#")
        val v = h.toLong(16)
        return if (h.length == 6) (0xFF000000L or v).toInt() else v.toInt()
    }

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun rgb(r: Int, g: Int, b: Int) =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun mix(a: Int, b: Int, t: Float): Int = rgb(
        (r(a) + (r(b) - r(a)) * t).toInt(),
        (g(a) + (g(b) - g(a)) * t).toInt(),
        (b(a) + (b(b) - b(a)) * t).toInt()
    )

    /** HSL lightness, 0-1. */
    fun lightness(c: Int): Float =
        (maxOf(r(c), g(c), b(c)) + minOf(r(c), g(c), b(c))) / 510f

    /** WCAG relative luminance, 0-1. */
    fun luminance(c: Int): Float {
        fun lin(v: Int): Double {
            val x = v / 255.0
            return if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4)
        }
        return (0.2126 * lin(r(c)) + 0.7152 * lin(g(c)) + 0.0722 * lin(b(c))).toFloat()
    }

    /** WCAG contrast ratio, 1-21. */
    fun contrast(a: Int, b: Int): Float {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    /** Moves [c] toward [toward] in small steps until it has at least
     * [ratio] contrast against [against] (or reaches [toward]). */
    fun pushTo(c: Int, against: Int, toward: Int, ratio: Float): Int {
        var out = c
        var t = 0f
        while (contrast(out, against) < ratio && t < 1f) {
            t += 0.05f
            out = mix(c, toward, t)
        }
        return out
    }

    const val KEY_VS_BACKGROUND = 1.7f
    const val TEXT_VS_KEY = 7f
    const val ICON_VS_ACTION = 3f
    const val HINT_VS_KEY = 3f

    /**
     * Holds a generated theme to the code 51 rules (KeyboardTheme): key
     * face vs background 1.7:1, letters vs key face 7:1, letters on
     * action keys 3:1, the corner hint 3:1, accent-key text 3:1. Colors
     * that fall short are moved toward black or white just far enough,
     * so the theme keeps its look but every key edge and label reads.
     */
    fun readable(p: KeyboardPalette): KeyboardPalette {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        // Dark theme: background goes darker; light theme: darker too
        // (light keys sit on a darker base, as in Classic Light).
        val background = pushTo(p.background, p.keyTop, black, KEY_VS_BACKGROUND)
        // A near-black theme cannot go darker, so its keys get lighter
        // instead (key face, bottom, pressed and action keys together).
        var keyTop = p.keyTop; var keyBottom = p.keyBottom
        var pressedTop = p.pressedTop; var pressedBottom = p.pressedBottom
        var aTop = p.actionTop; var aBottom = p.actionBottom
        var t = 0f
        while (contrast(keyTop, background) < KEY_VS_BACKGROUND && t < 0.6f) {
            t += 0.02f
            keyTop = mix(p.keyTop, white, t); keyBottom = mix(p.keyBottom, white, t)
            pressedTop = mix(p.pressedTop, white, t); pressedBottom = mix(p.pressedBottom, white, t)
            aTop = mix(p.actionTop, white, t); aBottom = mix(p.actionBottom, white, t)
        }
        val textTo = if (luminance(keyTop) > 0.18f) black else white
        val text = pushTo(p.text, keyTop, textTo, TEXT_VS_KEY)
        val actionText = if (contrast(text, aTop) >= ICON_VS_ACTION) aTop
            else pushTo(aTop, text, if (textTo == black) white else black, ICON_VS_ACTION)
        val actionBottom = if (actionText == aTop) aBottom
            else pushTo(aBottom, text, if (textTo == black) white else black, ICON_VS_ACTION)
        val hint = pushTo(p.hint, keyTop, textTo, HINT_VS_KEY)
        val accentText = pushTo(p.accentText, p.accentTop, if (luminance(p.accentTop) > 0.18f) black else white, ICON_VS_ACTION)
        return p.copy(
            background = background, text = text, hint = hint,
            keyTop = keyTop, keyBottom = keyBottom,
            pressedTop = pressedTop, pressedBottom = pressedBottom,
            actionTop = actionText, actionBottom = actionBottom, accentText = accentText
        )
    }
}
