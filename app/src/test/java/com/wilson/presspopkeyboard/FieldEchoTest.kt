package com.wilson.presspopkeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The keyboard's copy of the text, for apps that report it late or never. */
class FieldEchoTest {
    private fun typed(start: String?, vararg keys: String): FieldEcho {
        val e = FieldEcho()
        e.read(start, 64, 0)
        for (k in keys) e.committed(k, 1000)
        return e
    }

    @Test fun appThatNeverAnswers() {
        for (silent in listOf(null, "")) {
            val e = typed(silent, "t", "e", "h")
            assertEquals("teh", e.read(silent, 64, 9000))
            e.deletedBefore(3, 9000)
            e.committed("the", 9000)
            e.committed(" ", 9000)
            assertEquals("the ", e.read(silent, 64, 20000))
        }
    }

    @Test fun nothingTypedInASilentAppStaysUnknown() {
        assertNull(FieldEcho().read(null, 64, 0))
    }

    @Test fun lateReportIsCompleted() {
        val e = typed("Hi ", "t", "e", "h")
        assertEquals("Hi teh", e.read("Hi te", 64, 1100))
        assertEquals("eh", e.read("te", 2, 1100))
    }

    @Test fun afterHalfASecondTheAppIsBelieved() {
        val e = typed("Hi ", "t", "e", "h")
        assertEquals("Hi te", e.read("Hi te", 64, 1600))
        e.committed("n", 1700)
        assertEquals("Hi ten", e.read("Hi ten", 64, 1700))
    }

    @Test fun textTheAppChangedItselfIsBelievedAtOnce() {
        val e = typed("Hi ", "t", "e", "h")
        assertEquals("@tehran ", e.read("@tehran ", 64, 1010))
        assertEquals("@tehran ", e.read("@tehran ", 64, 1020))
    }

    @Test fun fieldEmptiedAfterSendIsEmpty() {
        val e = typed("Hi ", "y", "o")
        assertEquals("", e.read("", 64, 1010))
        e.committed("a", 1100)
        assertEquals("a", e.read("a", 64, 1100))
    }

    @Test fun newFieldAndMovedCursorStartOver() {
        val e = typed("Hi ", "t")
        e.forget()
        assertEquals("other", e.read("other", 64, 1010))
        e.reset()
        assertNull(e.read(null, 64, 1010))
    }
}
