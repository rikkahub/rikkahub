package me.rerere.rikkahub.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUtilTest {
    @Test
    fun `documents and text mime types are allowed without reading the file`() {
        val notRead = { error("should not read the content") }

        assertTrue(isAllowedFileType("application/pdf", notRead))
        assertTrue(isAllowedFileType("text/x-kotlin", notRead))
    }

    @Test
    fun `other files are allowed only when the content is text`() {
        assertTrue(isAllowedFileType("application/octet-stream") { true })
        assertFalse(isAllowedFileType("application/octet-stream") { false })
    }
}
