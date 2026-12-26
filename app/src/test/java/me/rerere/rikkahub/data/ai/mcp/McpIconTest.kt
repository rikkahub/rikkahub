package me.rerere.rikkahub.data.ai.mcp

import mcp4k.types.Icon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpIconTest {
    private fun icon(src: String, sizes: List<String>? = null, theme: String? = null) =
        Icon(src = src, mimeType = null, sizes = sizes, theme = theme)

    @Test
    fun `only https and base64 image data uris are kept`() {
        val png = "data:image/png;base64,AAAA"
        val rejected = listOf(
            "http://example.com/a.png",
            "file:///data/data/app/secret.png",
            "content://media/1",
            "javascript:alert(1)",
            "data:text/html;base64,AAAA",
            "data:image/svg+xml,<svg/>",
            "data:image/png;base64," + "A".repeat(128 * 1024),
        )

        assertEquals(emptyList<McpIcon>(), rejected.map { icon(it) }.toMcpIcons())
        assertEquals(listOf(McpIcon(png)), listOf(icon(png)).toMcpIcons())
        assertEquals(
            listOf(McpIcon("https://example.com/a.png")),
            listOf(icon("https://example.com/a.png")).toMcpIcons(),
        )
    }

    @Test
    fun `largest icon is kept for each theme`() {
        val icons = listOf(
            icon("https://e.com/48.png", listOf("48x48")),
            icon("https://e.com/96.png", listOf("16x16", "96x96")),
            icon("https://e.com/unknown.png"),
            icon("https://e.com/dark.png", listOf("512x512"), "dark"),
            icon("https://e.com/dark.svg", listOf("any"), "dark"),
        ).toMcpIcons()

        assertEquals(
            listOf(McpIcon("https://e.com/96.png"), McpIcon("https://e.com/dark.svg", "dark")),
            icons,
        )
    }

    @Test
    fun `theme icon falls back to generic then any`() {
        val generic = McpIcon("https://e.com/a.png")
        val dark = McpIcon("https://e.com/dark.png", "dark")

        assertEquals(dark, listOf(generic, dark).forTheme(darkMode = true))
        assertEquals(generic, listOf(dark, generic).forTheme(darkMode = false))
        assertEquals(dark, listOf(dark).forTheme(darkMode = false))
        assertNull(emptyList<McpIcon>().forTheme(darkMode = true))
    }
}
