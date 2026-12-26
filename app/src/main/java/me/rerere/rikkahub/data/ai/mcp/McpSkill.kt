package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.Serializable
import mcp4k.ext.Skill
import kotlin.uuid.Uuid

/** MCP Server 提供的技能（SEP-2640），只保存列表信息，正文在模型用到时才读取。 */
@Serializable
data class McpSkill(
    val enable: Boolean = true,
    val uri: String = "",
    val name: String = "",
    val description: String = "",
)

/** 模型可以加载的一个技能。[label] 在同一个服务器内唯一。 */
data class McpSkillRef(
    val serverId: Uuid,
    val serverName: String,
    val label: String,
    val uri: String,
    val description: String,
)

internal fun Skill.toMcpSkill(): McpSkill = McpSkill(uri = uri, name = name, description = description)

internal fun mergeSkills(storedSkills: List<McpSkill>, serverSkills: List<McpSkill>): List<McpSkill> {
    val storedByUri = storedSkills.associateBy { it.uri }
    return serverSkills.map { it.copy(enable = storedByUri[it.uri]?.enable ?: true) }
}

internal fun McpServerConfig.availableSkills(): List<McpSkillRef> {
    val skills = commonOptions.skills
    val nameCounts = skills.groupingBy { it.name }.eachCount()
    return skills.filter { it.enable }.map { skill ->
        McpSkillRef(
            serverId = id,
            serverName = commonOptions.name,
            // 规范不保证名称唯一，重名时用 URI 区分
            label = if (nameCounts[skill.name] == 1) skill.name else skill.uri,
            uri = skill.uri,
            description = skill.description,
        )
    }
}
