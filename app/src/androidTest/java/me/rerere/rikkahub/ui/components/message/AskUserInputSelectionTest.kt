package me.rerere.rikkahub.ui.components.message

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.context.LocalSettings
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** ask_user 的输入框在可引用的消息里，长按选中文字不能崩溃，并且能剪切和粘贴 (#2518, #2524, #2528) */
@RunWith(AndroidJUnit4::class)
class AskUserInputSelectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val menu = RecordingMenu()

    @Test
    fun longPressShowsEditMenu() {
        val tool = UIMessagePart.Tool(
            toolCallId = "call-1",
            toolName = ASK_USER_TOOL_NAME,
            input = """{"questions":[{"id":"q1","question":"Color?"}]}""",
            approvalState = ToolApprovalState.Pending(),
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalSettings provides Settings(),
                    LocalTextContextMenuToolbarProvider provides menu,
                ) {
                    QuotableContent(onQuote = {}) {
                        ChainOfThought(steps = listOf(tool)) { step ->
                            ChatMessageToolStep(tool = step, onToolAnswer = { _, _ -> })
                        }
                    }
                }
            }
        }
        // 剪贴板里有文字时才会出现粘贴
        compose.runOnIdle {
            InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("", "red"))
        }

        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("blue ".repeat(40))
        input.performTouchInput { longClick() }
        compose.waitForIdle()

        assertTrue(TextContextMenuKeys.CutKey in menu.keys)
        assertTrue(TextContextMenuKeys.PasteKey in menu.keys)
    }

    private class RecordingMenu : TextContextMenuProvider {
        var keys = emptyList<Any>()

        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
            keys = dataProvider.data().components.map { it.key }
            awaitCancellation()
        }
    }
}
