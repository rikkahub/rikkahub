package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/**
 * 聊天输入框的草稿，按会话保存在本地，切换会话或进程被杀后恢复（#2393）。
 * [quote] 是要引用回复的文字，发送时才拼进正文。
 * 编辑已发送的消息时 [editingMessageId] 不为空，[editingParts] 是被编辑消息的原内容，
 * [stashed] 是开始编辑前输入框里还没发出去的内容。
 */
@Serializable
data class ChatDraft(
    val text: String = "",
    val parts: List<UIMessagePart> = emptyList(),
    val editingMessageId: Uuid? = null,
    val editingParts: List<UIMessagePart>? = null,
    val editingReasoning: String? = null,
    val quote: String? = null,
    val stashed: ChatDraft? = null,
) {
    fun isEmpty(): Boolean = text.isBlank() && parts.isEmpty() && editingMessageId == null && quote == null

    /** 草稿里新加的本地附件；编辑中原消息带的附件归会话所有，不算在内 */
    fun ownedFileUrls(): Set<String> =
        parts.localFileUrls() - editingParts.orEmpty().localFileUrls() + stashed?.ownedFileUrls().orEmpty()

    /** 不再编辑原消息（比如它已经不在了）：输入的文字和新加的附件接在编辑前的草稿后面，都不丢 */
    fun withoutEditing(): ChatDraft {
        val original = editingParts.orEmpty()
        return ChatDraft(
            text = listOfNotNull(stashed?.text, text).filter { it.isNotBlank() }.joinToString("\n"),
            parts = stashed?.parts.orEmpty() + parts.filter { it !in original },
            quote = quote ?: stashed?.quote,
        )
    }
}
