package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.Serializable
import mcp4k.types.Icon

// 图标会随设置一起持久化，内联图片过大时直接丢弃
private const val MAX_DATA_URI_LENGTH = 128 * 1024
private const val THEME_LIGHT = "light"
private const val THEME_DARK = "dark"

/** MCP Server 声明的图标，[theme] 为 light / dark，null 表示不区分深浅色。 */
@Serializable
data class McpIcon(
    val src: String,
    val theme: String? = null,
)

/** 选出适合当前主题的图标，没有对应主题的图标时退回通用图标，再退回任意一个。 */
fun List<McpIcon>.forTheme(darkMode: Boolean): McpIcon? {
    val theme = if (darkMode) THEME_DARK else THEME_LIGHT
    return find { it.theme == theme } ?: find { it.theme == null } ?: firstOrNull()
}

/** 过滤掉不安全或无法加载的图标，每种主题只保留尺寸最大的一个。 */
internal fun List<Icon>.toMcpIcons(): List<McpIcon> =
    filter { isSupportedIconSrc(it.src) }
        .groupBy { icon -> icon.theme?.lowercase()?.takeIf { it == THEME_LIGHT || it == THEME_DARK } }
        .map { (theme, icons) -> McpIcon(src = icons.maxBy { it.maxSize() }.src, theme = theme) }

/** src 由服务器指定，只接受 https 和 base64 内联图片，避免读取本地文件或发起明文请求。 */
private fun isSupportedIconSrc(src: String): Boolean = when {
    src.startsWith("https://", ignoreCase = true) -> true
    src.startsWith("data:image/", ignoreCase = true) ->
        src.length <= MAX_DATA_URI_LENGTH && src.contains(";base64,")

    else -> false
}

/** sizes 形如 "48x48"，"any" 表示可任意缩放的矢量图。 */
private fun Icon.maxSize(): Int = sizes.orEmpty().maxOfOrNull { size ->
    if (size.equals("any", ignoreCase = true)) {
        Int.MAX_VALUE
    } else {
        size.lowercase().substringBefore('x').toIntOrNull() ?: 0
    }
} ?: 0
