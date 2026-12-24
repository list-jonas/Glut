package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvTest {
    @Test fun numbersFollowTheLanguage() {
        assertEquals("-0,05", Csv(true).decimal(-0.05f))
        assertEquals("1234.50", Csv(false).decimal(1234.5f))
        assertEquals("", Csv(true).decimal(Float.NaN))
        assertEquals(';', Csv(true).separator)
        assertEquals(',', Csv(false).separator)
    }

    @Test fun textIsNoFormula() {
        assertEquals("\"'=1+1\"", Csv(true).text("=1+1"))
        assertEquals("\"a \"\"b\"\" c\"", Csv(true).text("a \"b\"\nc"))
    }
}
