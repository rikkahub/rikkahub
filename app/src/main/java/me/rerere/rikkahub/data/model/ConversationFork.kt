package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid

private val forkTitleSuffixRegex = Regex("""\((\d+)\)$""")

internal fun forkConversationTitle(sourceTitle: String, existingTitles: Set<String>): String {
    // 源标题已带 (N) 后缀时递增序号，避免多次 fork 后叠加成 xxx(1)(1)(1)
    val suffix = forkTitleSuffixRegex.find(sourceTitle)
    val baseTitle = suffix?.let { sourceTitle.removeRange(it.range) } ?: sourceTitle
    val start = suffix?.groupValues?.get(1)?.toIntOrNull()?.plus(1) ?: 1
    return generateSequence(start) { it + 1 }
        .map { "$baseTitle($it)" }
        .first { it !in existingTitles }
}

private fun Conversation.indexOfMessageNode(messageId: Uuid): Int =
    messageNodes.indexOfFirst { node -> node.messages.any { it.id == messageId } }

/** 到第 [nodeIndex] 个节点（含）为止最近的压缩检查点的下标，没有时返回 -1 */
private fun Conversation.lastCheckpointIndexUpTo(nodeIndex: Int): Int =
    messageNodes.take(nodeIndex + 1).indexOfLast { it.currentMessage.isContextCheckpoint }

/** 在 [messageId] 处创建分支时，最近的压缩检查点之前还有没有可以不带的消息 */
internal fun Conversation.canForkFromCheckpoint(messageId: Uuid): Boolean =
    lastCheckpointIndexUpTo(indexOfMessageNode(messageId)) > 0

/**
 * 从开头复制到 [messageId] 所在的节点（含），得到一个新会话；没有这条消息时返回 null。
 *
 * [fromLastCheckpoint] 为 true 时改从这条消息之前最近的压缩检查点（含）开始复制，没有检查点时仍从开头复制。
 * 检查点之前的消息本来就不发给模型，不带它们不影响新会话的上下文。
 *
 * 继承助手、系统提示词、提示词注入、会话配置、工作目录和文件夹，标题在 [existingTitles] 中顺延编号。
 * 节点换新 id；本地附件经 [copyFile] 复制一份，两个会话之后各删各的文件，互不影响。
 */
internal fun Conversation.fork(
    messageId: Uuid,
    existingTitles: Set<String>,
    fromLastCheckpoint: Boolean = false,
    copyFile: (url: String) -> String,
): Conversation? {
    val nodeIndex = indexOfMessageNode(messageId)
    if (nodeIndex == -1) return null
    val startIndex = if (fromLastCheckpoint) lastCheckpointIndexUpTo(nodeIndex).coerceAtLeast(0) else 0
    return Conversation(
        id = Uuid.random(),
        assistantId = assistantId,
        title = forkConversationTitle(title, existingTitles),
        messageNodes = messageNodes.subList(startIndex, nodeIndex + 1).map { node ->
            node.copy(
                id = Uuid.random(),
                messages = node.messages.map { message ->
                    message.copy(parts = message.parts.map { it.mapLocalFileUrls(copyFile) })
                },
            )
        },
        customSystemPrompt = customSystemPrompt,
        modeInjectionIds = modeInjectionIds,
        lorebookIds = lorebookIds,
        config = config,
        workspaceCwd = workspaceCwd,
        folderId = folderId,
    )
}
