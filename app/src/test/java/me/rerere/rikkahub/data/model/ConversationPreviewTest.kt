package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationPreviewTest {
    private fun conversation(vararg nodes: MessageNode) = Conversation(
        assistantId = Uuid.random(),
        messageNodes = nodes.toList(),
    )

    @Test
    fun `uses the last message with text`() {
        val conversation = conversation(
            UIMessage.user("你好").toMessageNode(),
            UIMessage.assistant("你好！有什么可以帮你？").toMessageNode(),
        )
        assertEquals("你好！有什么可以帮你？", conversation.computePreview())
    }

    @Test
    fun `follows the selected branch`() {
        val node = MessageNode(
            messages = listOf(UIMessage.assistant("第一版"), UIMessage.assistant("第二版")),
            selectIndex = 1,
        )
        assertEquals("第二版", conversation(UIMessage.user("hi").toMessageNode(), node).computePreview())
    }

    @Test
    fun `skips messages without text, tool messages, system prompts and checkpoints`() {
        val conversation = conversation(
            UIMessage.system("system prompt").toMessageNode(),
            UIMessage.user("画一只猫").toMessageNode(),
            UIMessage(role = MessageRole.TOOL, parts = listOf(UIMessagePart.Text("tool output"))).toMessageNode(),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Reasoning("thinking"), UIMessagePart.Image("file:///cat.png")),
            ).toMessageNode(),
            UIMessage.user("summary").copy(isContextCheckpoint = true).toMessageNode(),
        )
        assertEquals("画一只猫", conversation.computePreview())
    }

    @Test
    fun `strips markdown and collapses to one line`() {
        val text = "## 标题\n\n**重点**和`code`，见 [文档](https://example.com)\n> 引用\n```kotlin\nval a = 1\n```"
        val conversation = conversation(UIMessage.assistant(text).toMessageNode())
        assertEquals("标题 重点和code，见 文档 引用 val a = 1", conversation.computePreview())
    }

    @Test
    fun `truncates long text and is empty without messages`() {
        val conversation = conversation(UIMessage.user("a".repeat(500)).toMessageNode())
        assertEquals(100, conversation.computePreview().length)
        assertEquals("", conversation().computePreview())
    }
}
