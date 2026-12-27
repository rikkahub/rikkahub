package me.rerere.rikkahub.ui.pages.extensions.workspace

import me.rerere.rikkahub.data.model.E2B_API_URL
import me.rerere.rikkahub.data.model.SandboxService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceSandboxEditorStateTest {
    @Test
    fun `saved api key is only reused for the same address`() {
        val saved = WorkspaceSandboxEditorState(service = SandboxService.E2B, savedApiKeyUrl = E2B_API_URL)
        assertTrue(saved.hasSavedApiKey)
        assertFalse(saved.copy(service = SandboxService.QWEN).hasSavedApiKey)
        assertFalse(saved.copy(service = SandboxService.CUSTOM, apiUrl = "https://api.example.com").hasSavedApiKey)
        assertTrue(saved.copy(service = SandboxService.CUSTOM, apiUrl = "$E2B_API_URL/").hasSavedApiKey)
    }

    @Test
    fun `switching service only replaces the default template`() {
        val custom = WorkspaceSandboxEditorState().withService(SandboxService.CUSTOM)
        assertEquals("", custom.template)
        assertEquals("base", custom.withService(SandboxService.E2B).template)
        assertEquals("mine", custom.copy(template = "mine").withService(SandboxService.E2B).template)
    }

    @Test
    fun `switching to qwen clears the default template and raises the idle time`() {
        val qwen = WorkspaceSandboxEditorState(idleMinutes = 2).withService(SandboxService.QWEN)
        assertEquals("", qwen.template)
        assertEquals(5, qwen.idleMinutes)
    }

    @Test
    fun `nothing is reused before a key was saved`() {
        assertFalse(WorkspaceSandboxEditorState().hasSavedApiKey)
    }
}
