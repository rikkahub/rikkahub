package me.rerere.rikkahub.data.ai.mcp

import kotlin.uuid.Uuid

private const val PREFIX = "mcp__"
private const val SEPARATOR = "__"

/** 服务器名只含字母和数字，所以可以从工具名里还原出来。 */
internal fun mcpToolName(serverName: String, toolName: String): String = "$PREFIX$serverName$SEPARATOR$toolName"

internal fun McpServerConfig.toolDisplayName(toolName: String): String {
    val rawName = toolName.removePrefix(mcpToolName(commonOptions.name, ""))
    return commonOptions.tools.find { it.name == rawName }?.title ?: rawName
}

/** 服务器可能重名，优先选 [preferredIds] 里的。 */
internal fun List<McpServerConfig>.findByMcpToolName(
    toolName: String,
    preferredIds: Set<Uuid> = emptySet(),
): McpServerConfig? {
    if (!toolName.startsWith(PREFIX)) return null
    val serverName = toolName.removePrefix(PREFIX).substringBefore(SEPARATOR, missingDelimiterValue = "")
    if (serverName.isEmpty()) return null
    val matched = filter { it.commonOptions.name == serverName }
    return matched.find { it.id in preferredIds } ?: matched.firstOrNull()
}
