package me.rerere.rikkahub.ui.hooks

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.ChatDraft
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatInputStateTest {
    private fun editing(parts: List<UIMessagePart>) = ChatInputState().apply {
        startEditing(Uuid.random(), parts)
    }

    @Test
    fun `reasoning and text message allows editing reasoning in place`() {
        val reasoning = UIMessagePart.Reasoning("old thought")
        val state = editing(listOf(reasoning, UIMessagePart.Text("answer")))

        assertNotNull(state.editingReasoning)
        assertEquals(emptyList<UIMessagePart>(), state.messageContent)

        state.editingReasoning!!.setTextAndPlaceCursorAtEnd("new thought")
        state.textContent.setTextAndPlaceCursorAtEnd("new answer")

        assertEquals(
            listOf(reasoning.copy(reasoning = "new thought"), UIMessagePart.Text("new answer")),
            state.getContents(),
        )
    }

    @Test
    fun `blank reasoning is dropped`() {
        val state = editing(listOf(UIMessagePart.Reasoning("old thought"), UIMessagePart.Text("answer")))

        state.editingReasoning!!.setTextAndPlaceCursorAtEnd("  ")

        assertEquals(listOf(UIMessagePart.Text("answer")), state.getContents())
    }

    @Test
    fun `signed reasoning is not editable and kept as is`() {
        val reasoning = UIMessagePart.Reasoning(
            reasoning = "thought",
            metadata = buildJsonObject { put("signature", JsonPrimitive("sig")) },
        )
        val state = editing(listOf(reasoning, UIMessagePart.Text("answer")))

        assertNull(state.editingReasoning)
        state.textContent.setTextAndPlaceCursorAtEnd("new answer")

        assertEquals(listOf(reasoning, UIMessagePart.Text("new answer")), state.getContents())
    }

    @Test
    fun `message with other parts is not editable`() {
        val state = editing(
            listOf(
                UIMessagePart.Reasoning("thought"),
                UIMessagePart.Text("answer"),
                UIMessagePart.Image("file:///image.png"),
            )
        )

        assertNull(state.editingReasoning)
    }

    @Test
    fun `clear input resets reasoning editing`() {
        val state = editing(listOf(UIMessagePart.Reasoning("thought"), UIMessagePart.Text("answer")))

        state.clearInput()

        assertNull(state.editingReasoning)
    }

    @Test
    fun `editing draft round trips through json`() {
        val image = UIMessagePart.Image("file:///old.png")
        val added = UIMessagePart.Image("file:///new.png")
        val state = editing(listOf(UIMessagePart.Reasoning("thought"), UIMessagePart.Text("answer")))
        state.textContent.setTextAndPlaceCursorAtEnd("edited")
        state.editingReasoning!!.setTextAndPlaceCursorAtEnd("new thought")

        val json = JsonInstant.encodeToString(state.toDraft())
        val restored = ChatInputState().apply { restoreDraft(JsonInstant.decodeFromString<ChatDraft>(json)) }

        assertEquals(state.editingMessage, restored.editingMessage)
        assertEquals(state.getContents(), restored.getContents())

        val withAttachments = editing(listOf(UIMessagePart.Text("answer"), image))
        withAttachments.messageContent = withAttachments.messageContent + added
        val draft = withAttachments.toDraft()
        val restoredAttachments = ChatInputState().apply { restoreDraft(draft) }

        assertFalse(restoredAttachments.shouldDeleteFileOnRemove(image))
        assertTrue(restoredAttachments.shouldDeleteFileOnRemove(added))
        assertEquals(setOf(added.url), draft.ownedFileUrls())
    }

    @Test
    fun `draft of missing message keeps text and new attachments`() {
        val original = UIMessagePart.Image("file:///old.png")
        val added = UIMessagePart.Image("file:///new.png")
        val draft = ChatDraft(
            text = "edited",
            parts = listOf(original, added),
            editingMessageId = Uuid.random(),
            editingParts = listOf(UIMessagePart.Text("answer"), original),
        )

        assertEquals(ChatDraft(text = "edited", parts = listOf(added)), draft.withoutEditing())
    }

    @Test
    fun `cleared input is an empty draft`() {
        val state = ChatInputState()
        state.setMessageText("hello")
        state.clearInput()

        assertTrue(state.toDraft().isEmpty())
    }

    @Test
    fun `exit editing keeps text and new attachments only`() {
        val original = UIMessagePart.Image("file:///old.png")
        val added = UIMessagePart.Image("file:///new.png")
        val state = editing(listOf(UIMessagePart.Text("answer"), original))
        state.messageContent = state.messageContent + added

        state.exitEditing()
        state.setMessageText("suggestion")

        assertFalse(state.isEditing())
        assertEquals(listOf(UIMessagePart.Text("suggestion"), added), state.getContents())
        assertEquals(setOf(added.url), state.toDraft().ownedFileUrls())
    }

    @Test
    fun `quote is sent as a markdown quote before the text`() {
        val image = UIMessagePart.Image("file:///a.png")
        val state = ChatInputState().apply {
            quoteText(" first line\n\nsecond line\n")
            setMessageText("why?")
            messageContent = listOf(image)
        }

        assertEquals(
            listOf(UIMessagePart.Text("> first line\n>\n> second line\n\nwhy?"), image),
            state.getContents(),
        )

        state.clearInput()
        assertNull(state.quote)
    }

    @Test
    fun `a quote alone is not a message`() {
        val state = ChatInputState().apply { quoteText("quoted") }

        assertTrue(state.isEmpty())
        assertEquals(emptyList<UIMessagePart>(), state.getContents())
    }

    @Test
    fun `quoting while editing goes into the edited text`() {
        val image = UIMessagePart.Image("file:///a.png")
        val state = editing(listOf(UIMessagePart.Text("old"), image))
        state.quoteText("quoted")
        state.setMessageText("new")

        assertEquals(listOf(UIMessagePart.Text("> quoted\n\nnew"), image), state.getContents())
    }

    @Test
    fun `starting to edit hides the quote and drafts keep it`() {
        val state = ChatInputState().apply { quoteText("quoted") }
        val draft = state.toDraft()
        assertFalse(draft.isEmpty())
        val decoded = JsonInstant.decodeFromString<ChatDraft>(JsonInstant.encodeToString(draft))
        assertEquals("quoted", ChatInputState().apply { restoreDraft(decoded) }.quote)
        assertEquals("quoted", draft.copy(editingMessageId = Uuid.random()).withoutEditing().quote)

        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("sent before")))
        assertNull(state.quote)
        state.finishEditing()
        assertEquals("quoted", state.quote)
    }

    private val typedImage = UIMessagePart.Image("file:///typed.png")

    private fun typed() = ChatInputState().apply {
        quoteText("quoted")
        setMessageText("typed")
        messageContent = listOf(typedImage)
    }

    @Test
    fun `finishing an edit brings back what was typed before`() {
        val state = typed()
        val before = state.toDraft()

        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("first")))
        assertEquals(listOf(UIMessagePart.Text("first")), state.getContents())
        // 编辑途中改为编辑另一条消息，存着的仍是最初的草稿
        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("second")))
        state.setMessageText("second edited")
        assertEquals(listOf(UIMessagePart.Text("second edited")), state.getContents())
        state.finishEditing()

        assertFalse(state.isEditing())
        assertEquals(before, state.toDraft())
        assertTrue(state.shouldDeleteFileOnRemove(typedImage))

        state.clearInput()
        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("third")))
        state.finishEditing()
        assertTrue(state.toDraft().isEmpty())
    }

    @Test
    fun `text typed before editing survives a restart`() {
        val state = typed()
        val before = state.toDraft()
        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("sent")))

        val draft = JsonInstant.decodeFromString<ChatDraft>(JsonInstant.encodeToString(state.toDraft()))
        assertEquals(setOf(typedImage.url), draft.ownedFileUrls())
        val restored = ChatInputState().apply { restoreDraft(draft) }
        restored.finishEditing()

        assertEquals(before, restored.toDraft())
    }

    @Test
    fun `leaving an edit keeps both the earlier draft and the new input`() {
        val original = UIMessagePart.Image("file:///old.png")
        val added = UIMessagePart.Image("file:///new.png")
        val state = typed()
        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("sent"), original))
        state.setMessageText("edited")
        state.messageContent = state.messageContent + added

        state.exitEditing()

        assertEquals(
            ChatDraft(text = "typed\nedited", parts = listOf(typedImage, added), quote = "quoted"),
            state.toDraft(),
        )
    }

    @Test
    fun `clearing the input also drops the stashed draft`() {
        val state = typed()
        state.startEditing(Uuid.random(), listOf(UIMessagePart.Text("sent")))

        state.clearInput()

        assertTrue(state.toDraft().isEmpty())
        assertNull(state.toDraft().stashed)
    }
}
