package com.tthayer.printpal

import kotlin.test.Test
import kotlin.test.assertEquals

class WrapTextTest {
    // 10 units per character, monospace stand-in for Paint.measureText.
    private val measure: (String) -> Float = { it.length * 10f }

    @Test
    fun `wraps words to fit`() {
        assertEquals(
            listOf("one two", "three"),
            wrapText("one two three", maxWidth = 75f, measure),
        )
    }

    @Test
    fun `preserves blank lines`() {
        assertEquals(
            listOf("a", "", "b"),
            wrapText("a\n\nb", maxWidth = 100f, measure),
        )
    }

    @Test
    fun `hard-breaks a word longer than the line`() {
        val lines = wrapText("abcdefghij", maxWidth = 35f, measure)
        assertEquals(listOf("abc", "def", "ghi", "j"), lines)
    }

    @Test
    fun `empty text yields no lines`() {
        assertEquals(listOf(""), wrapText("", maxWidth = 100f, measure))
    }
}
