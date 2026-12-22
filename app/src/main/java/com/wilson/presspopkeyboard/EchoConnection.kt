package com.wilson.presspopkeyboard

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper

/**
 * The app's text field, with [FieldEcho] keeping track of what this
 * keyboard typed. PressPopIME hands this out as its input connection,
 * so every read of the field goes through [FieldEcho.read].
 */
class EchoConnection(val app: InputConnection, private val echo: FieldEcho) :
    InputConnectionWrapper(app, false) {

    private fun now() = SystemClock.uptimeMillis()

    // The copy starts from the text already in the field.
    private fun seed() {
        if (!echo.known) echo.read(super.getTextBeforeCursor(FieldEcho.KEEP, 0)?.toString(), FieldEcho.KEEP, now())
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
        seed()
        return echo.read(super.getTextBeforeCursor(n, flags)?.toString(), n, now())
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        seed()
        val ok = super.commitText(text, newCursorPosition)
        if (text != null) echo.committed(text, now())
        return ok
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        seed()
        val ok = super.deleteSurroundingText(beforeLength, afterLength)
        echo.deletedBefore(beforeLength, now())
        return ok
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        echo.forget()
        return super.setSelection(start, end)
    }

    // Enter may add a line or send the message, and arrows move the
    // cursor; only the app knows what the text is after that.
    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        echo.forget()
        return super.sendKeyEvent(event)
    }
}
