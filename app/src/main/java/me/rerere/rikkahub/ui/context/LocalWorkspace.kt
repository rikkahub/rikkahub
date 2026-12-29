package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf
import androidx.core.net.toUri

/**
 * 当前内容所属的工作区 ID, 用于把 Markdown 里引用的 Rootfs 绝对路径 (如 /workspace/out.png) 解析成宿主机文件
 */
val LocalWorkspaceId = compositionLocalOf<String?> { null }

/**
 * Markdown 里的链接或图片地址指向工作区文件时返回解码后的绝对路径，否则返回 null。
 *
 * `sandbox:/path` 是 ChatGPT 系模型引用沙箱文件的习惯写法，总是当成工作区文件；`/path` 只在绑定了工作区时才算。
 * 解析器会对地址做百分号编码 (空格、中文等)，所以取解码后的 path，query/fragment 会丢掉。
 */
internal fun workspaceFilePath(url: String, hasWorkspace: Boolean): String? {
    val uri = url.toUri()
    val isWorkspaceFile = uri.scheme.equals("sandbox", ignoreCase = true) ||
        (hasWorkspace && url.startsWith("/") && !url.startsWith("//"))
    return if (isWorkspaceFile) uri.path?.takeIf { it.startsWith("/") } else null
}
