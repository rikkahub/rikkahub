package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import mcp4k.types.Implementation
import mcp4k.types.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpServerInfoTest {
    @Test
    fun `title falls back to name and blank fields are dropped`() {
        val info = Implementation(
            name = "demo-server",
            version = "1.2.0",
            title = " ",
            description = ""
        ).toMcpServerInfo()

        assertEquals(McpServerInfo(title = "demo-server", version = "1.2.0"), info)
        assertEquals("Demo", Implementation(name = "demo", version = "1", title = "Demo").toMcpServerInfo().title)
    }

    @Test
    fun `only web urls are kept as website`() {
        fun website(
            url: String
        ) = Implementation(name = "a", version = "1", websiteUrl = url).toMcpServerInfo().websiteUrl

        assertEquals("https://example.com", website("https://example.com"))
        assertNull(website("javascript:alert(1)"))
        assertNull(website("intent://scan/#Intent;end"))
    }

    @Test
    fun `config saved without server info still decodes`() {
        val options = Json.decodeFromString<McpCommonOptions>("""{"name":"demo","tools":[{"name":"search"}]}""")

        assertNull(options.serverInfo)
        assertNull(options.tools.single().title)
    }

    @Test
    fun `server info does not affect connection key`() {
        val base = McpServerConfig.StreamableHTTPServer(url = "https://example.com/mcp")
        val withInfo = base.copy(commonOptions = base.commonOptions.copy(serverInfo = McpServerInfo(title = "Demo")))

        assertEquals(base.connectionKey(), withInfo.connectionKey())
    }

    @Test
    fun `merging tools updates title and keeps user choices`() {
        val schema = JsonObject(emptyMap())
        val stored = listOf(McpTool(name = "search", title = "Old", enable = false, needsApproval = true))
        val merged = mergeTools(
            stored,
            listOf(
                Tool(name = "search", inputSchema = schema, title = "Search"),
                Tool(name = "echo", inputSchema = schema)
            ),
        )

        assertEquals(listOf("Search", null), merged.map { it.title })
        assertEquals(listOf(false, true), merged.map { it.enable })
        assertEquals(listOf(true, false), merged.map { it.needsApproval })
    }
}
