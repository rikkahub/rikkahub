package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.Serializable
import mcp4k.types.Implementation

// 内容由服务器决定，又会随设置一起持久化，限制一下长度
private const val MAX_TEXT_LENGTH = 200
private const val MAX_DESCRIPTION_LENGTH = 2000
private const val MAX_URL_LENGTH = 2048

/** MCP Server 在握手时声明的自身信息，只用于展示。 */
@Serializable
data class McpServerInfo(
    val title: String? = null,
    val version: String? = null,
    val description: String? = null,
    val websiteUrl: String? = null,
    val icons: List<McpIcon> = emptyList(),
)

internal fun Implementation.toMcpServerInfo(): McpServerInfo = McpServerInfo(
    title = title.cleaned(MAX_TEXT_LENGTH) ?: name.cleaned(MAX_TEXT_LENGTH),
    version = version.cleaned(MAX_TEXT_LENGTH),
    description = description.cleaned(MAX_DESCRIPTION_LENGTH),
    websiteUrl = websiteUrl?.trim()?.takeIf { it.length <= MAX_URL_LENGTH && it.isWebUrl() },
    icons = icons.orEmpty().toMcpIcons(),
)

private fun String?.cleaned(maxLength: Int): String? = this?.trim()?.take(maxLength)?.ifEmpty { null }

private fun String.isWebUrl(): Boolean =
    startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)
