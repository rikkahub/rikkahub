package me.rerere.rikkahub.data.ai.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class McpBasicSettingsTest {
    private val oauth =
        McpOAuthState(enabled = true, clientId = "client", accessToken = "token-a", refreshToken = "refresh-a")
    private val saved = McpServerConfig.StreamableHTTPServer(
        commonOptions = McpCommonOptions(name = "demo", tools = listOf(McpTool(name = "search")), oauth = oauth),
        url = "https://a.example/mcp",
    )

    @Test
    fun `changing url drops oauth so the token is not sent to the new server`() {
        val result = saved.withBasicSettings(saved.copy(url = "https://b.example/mcp"))

        assertNull(result.commonOptions.oauth)
        assertFalse(result.connectionKey().headers.any { it.first.equals("Authorization", ignoreCase = true) })
        assertNull(saved.withBasicSettings(saved.copy(url = "https://a.example/other")).commonOptions.oauth)
    }

    @Test
    fun `editing other fields keeps synced oauth and tools`() {
        // 草稿是打开页面时的快照，里面的 OAuth 和工具可能已经过期
        val draft = saved.copy(
            commonOptions = McpCommonOptions(name = "renamed", enable = false, headers = listOf("X-Key" to "1")),
        )
        val result = saved.withBasicSettings(draft)

        assertEquals("renamed", result.commonOptions.name)
        assertFalse(result.commonOptions.enable)
        assertEquals(listOf("X-Key" to "1"), result.commonOptions.headers)
        assertEquals(oauth, result.commonOptions.oauth)
        assertEquals(saved.commonOptions.tools, result.commonOptions.tools)
    }

    @Test
    fun `switching transport with the same url keeps oauth`() {
        val draft = McpServerConfig.SseTransportServer(
            id = saved.id,
            commonOptions = saved.commonOptions,
            url = saved.url,
        )

        assertEquals(oauth, saved.withBasicSettings(draft).commonOptions.oauth)
    }
}
