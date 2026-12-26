package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mcp4k.ext.Skill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSkillTest {
    private fun entry(
        description: String = "Handle refunds",
        uri: String = "skill://refunds/SKILL.md",
    ) = Skill(
        uri = uri,
        frontmatter = buildJsonObject {
            put("name", "refunds")
            put("description", description)
        },
        files = null,
    )

    private fun server(vararg skills: McpSkill) = McpServerConfig.StreamableHTTPServer(
        commonOptions = McpCommonOptions(name = "acme", skills = skills.toList()),
        url = "https://a.example/mcp",
    )

    @Test
    fun `new skills are enabled and synced skills keep their state`() {
        val stored = entry().toMcpSkill()
        assertTrue(mergeSkills(emptyList(), listOf(stored)).single().enable)

        val updated = entry(description = "New description").toMcpSkill()
        val merged = mergeSkills(listOf(stored.copy(enable = false)), listOf(updated)).single()
        assertFalse(merged.enable)
        assertEquals("New description", merged.description)
    }

    @Test
    fun `skills sharing a name are labelled by uri`() {
        val billing = entry(uri = "skill://billing/refunds/SKILL.md").toMcpSkill()
        val support = entry(uri = "skill://support/refunds/SKILL.md").toMcpSkill().copy(enable = false)

        assertEquals("refunds", server(billing).availableSkills().single().label)
        assertEquals(billing.uri, server(billing, support).availableSkills().single().label)
    }
}
