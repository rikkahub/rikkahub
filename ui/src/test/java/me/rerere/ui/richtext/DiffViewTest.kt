package me.rerere.ui.richtext

import org.junit.Assert.assertEquals
import org.junit.Test

class DiffViewTest {
    @Test
    fun `line within limit is unchanged`() {
        val line = "+" + "a".repeat(DIFF_LINE_MAX_CHARS - 1)
        assertEquals(line, truncateDiffLine(line))
    }

    @Test
    fun `long line is truncated with omitted count`() {
        assertEquals("+abc… +3 chars", truncateDiffLine("+abcdef", maxChars = 4))
    }

    @Test
    fun `surrogate pair is not split`() {
        assertEquals("+a… +3 chars", truncateDiffLine("+a\uD83D\uDE00b", maxChars = 3))
    }
}
