package me.rerere.rikkahub.data.ai.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpToolNameTest {
    private fun server(name: String) =
        McpServerConfig.StreamableHTTPServer(commonOptions = McpCommonOptions(name = name))

    @Test
    fun `server is found from the generated tool name`() {
        val acme = server("acme")
        val servers = listOf(server("acme2"), acme)

        assertEquals(acme, servers.findByMcpToolName(mcpToolName("acme", "search_docs")))
        // 工具名本身可以带双下划线
        assertEquals(acme, servers.findByMcpToolName(mcpToolName("acme", "docs__search")))
    }

    @Test
    fun `non mcp tools and removed servers are not matched`() {
        val servers = listOf(server("acme"), server(""))

        assertNull(servers.findByMcpToolName("search_web"))
        assertNull(servers.findByMcpToolName("mcp__acme"))
        assertNull(servers.findByMcpToolName("mcp____search"))
        assertNull(servers.findByMcpToolName("mcp__removed__search"))
    }

    @Test
    fun `display name prefers title and falls back to the raw tool name`() {
        val acme = McpServerConfig.StreamableHTTPServer(
            commonOptions = McpCommonOptions(
                name = "acme",
                tools = listOf(McpTool(name = "search_docs", title = "Search documentation"), McpTool(name = "ping")),
            )
        )

        assertEquals("Search documentation", acme.toolDisplayName("mcp__acme__search_docs"))
        assertEquals("ping", acme.toolDisplayName("mcp__acme__ping"))
        // 服务器后来删掉的工具
        assertEquals("old__tool", acme.toolDisplayName("mcp__acme__old__tool"))
    }

    @Test
    fun `preferred server wins when names are duplicated`() {
        val first = server("acme")
        val second = server("acme")

        assertEquals(second, listOf(first, second).findByMcpToolName("mcp__acme__search", setOf(second.id)))
        assertEquals(first, listOf(first, second).findByMcpToolName("mcp__acme__search"))
    }
}
