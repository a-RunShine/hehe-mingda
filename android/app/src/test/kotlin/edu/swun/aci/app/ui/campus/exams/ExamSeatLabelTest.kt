package edu.swun.aci.app.ui.campus.exams

import org.junit.Assert.assertEquals
import org.junit.Test

class ExamSeatLabelTest {
    @Test
    fun `formats bare seat number with suffix`() {
        assertEquals("11 号座", formatExamSeatLabel("11"))
        assertEquals("5 号座", formatExamSeatLabel(" 5 "))
    }

    @Test
    fun `does not duplicate existing seat wording`() {
        assertEquals("11号座", formatExamSeatLabel("11号座"))
        assertEquals("11号", formatExamSeatLabel(" 11号 "))
        assertEquals("A3座", formatExamSeatLabel("A3座"))
    }

    @Test
    fun `returns empty string for blank input`() {
        assertEquals("", formatExamSeatLabel(""))
        assertEquals("", formatExamSeatLabel("   "))
    }
}
