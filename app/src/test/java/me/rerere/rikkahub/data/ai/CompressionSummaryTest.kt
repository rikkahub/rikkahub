package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CompressionSummaryTest {
    private fun reply(vararg parts: UIMessagePart) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = parts.toList(),
    )

    @Test
    fun `plain text reply is the summary`() {
        val summary = reply(UIMessagePart.Text("  [Summary of previous conversation]\n## User Goals\n...  "))
            .compressionSummaryOrNull()

        assertEquals("[Summary of previous conversation]\n## User Goals\n...", summary)
    }

    @Test
    fun `reply with a tool call is rejected even if it has text`() {
        val summary = reply(
            UIMessagePart.Text("Let me check the file first."),
            UIMessagePart.Tool(toolCallId = "call_1", toolName = "workspace_shell", input = "{}"),
        ).compressionSummaryOrNull()

        assertNull(summary)
    }

    @Test
    fun `inline think tags are stripped`() {
        val summary = reply(
            UIMessagePart.Text("<think>planning the summary</think>\n[Summary of previous conversation]")
        )
            .compressionSummaryOrNull()

        assertEquals("[Summary of previous conversation]", summary)
    }

    @Test
    fun `reasoning parts are not part of the summary`() {
        val summary = reply(
            UIMessagePart.Reasoning(reasoning = "planning the summary"),
            UIMessagePart.Text("[Summary of previous conversation]"),
        ).compressionSummaryOrNull()

        assertEquals("[Summary of previous conversation]", summary)
    }

    @Test
    fun `reply without text gives a blank summary`() {
        assertEquals("", reply().compressionSummaryOrNull())
    }

    @Test
    fun `streamed reply is merged into the summary`() = runTest {
        var received = 0
        val reply = flowOf(
            StreamChunk.ReasoningDelta("r", "planning"),
            StreamChunk.TextDelta("t", "[Summary of "),
            StreamChunk.TextDelta("t", "previous conversation]"),
            StreamChunk.Finish(finishReason = "stop"),
        ).collectCompressionReply(Model(modelId = "test")) { received++ }

        assertEquals("[Summary of previous conversation]", reply.compressionSummaryOrNull())
        assertEquals(1, received)
    }

    @Test
    fun `stream closed without a finish reason is rejected`() = runTest {
        val result = runCatching {
            flowOf(
                StreamChunk.TextDelta("t", "[Summary of "),
                StreamChunk.Finish(finishReason = null),
            ).collectCompressionReply(Model(modelId = "test"))
        }

        assertTrue(result.exceptionOrNull() is IOException)
    }
}
