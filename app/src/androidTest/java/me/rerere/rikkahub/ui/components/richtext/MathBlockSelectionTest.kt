package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.context.LocalSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 块级公式渲染后也要能长按选择并复制源码 (#2441) */
@RunWith(AndroidJUnit4::class)
class MathBlockSelectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val toolbar = FakeToolbar()
    private val clipboard = FakeClipboard()

    @Test
    fun longPressCopiesFormulaSource() {
        setMarkdown("Before\n\n$$\nE = mc^2\n$$\n\nAfter")
        compose.onNodeWithText("$\$E = mc^2$$").longPress()
        assertEquals("$\$E = mc^2$$", copy())
    }

    @Test
    fun selectAllIncludesFormula() {
        setMarkdown("Before\n\n$$\nE = mc^2\n$$\n\nAfter")
        compose.onNodeWithText("Before").longPress()
        compose.runOnUiThread { toolbar.selectAll!!() }
        compose.mainClock.advanceTimeBy(500)
        assertEquals("Before\n$\$E = mc^2$$\nAfter", copy())
    }

    @Test
    fun wideFormulaScrollsAndCopies() {
        val formula = (1..20).joinToString(" + ") { "x_{$it}" } + " \\tag{1}"
        setMarkdown("Before\n\n$$\n$formula\n$$\n\n$$\na = b \\tag{2}\n$$\n\nAfter")
        compose.onNodeWithText("$$$formula$$").performTouchInput { swipeLeft() }
        compose.waitForIdle() // 等惯性滚动停下，否则长按会被当成停止滚动
        compose.onNodeWithText("$$$formula$$").longPress()
        assertEquals("$$$formula$$", copy())
    }

    private fun setMarkdown(content: String) = compose.setContent {
        MaterialTheme {
            CompositionLocalProvider(
                LocalSettings provides Settings(),
                LocalTextToolbar provides toolbar,
                LocalClipboard provides clipboard,
            ) {
                Column(Modifier.width(320.dp)) {
                    SelectableContent { MarkdownBlock(content) }
                }
            }
        }
    }

    // 有选区时选择容器会持续重组，等不到 idle，改为手动推进时钟
    private fun SemanticsNodeInteraction.longPress() {
        compose.mainClock.autoAdvance = false
        performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(500)
    }

    private fun copy(): String? {
        compose.runOnUiThread { toolbar.copy!!() }
        compose.mainClock.advanceTimeBy(500)
        return clipboard.entry?.clipData?.getItemAt(0)?.text?.toString()
    }

    private class FakeToolbar : TextToolbar {
        var copy: (() -> Unit)? = null
        var selectAll: (() -> Unit)? = null
        override var status = TextToolbarStatus.Hidden
            private set

        override fun showMenu(
            rect: Rect,
            onCopyRequested: (() -> Unit)?,
            onPasteRequested: (() -> Unit)?,
            onCutRequested: (() -> Unit)?,
            onSelectAllRequested: (() -> Unit)?,
        ) {
            copy = onCopyRequested
            selectAll = onSelectAllRequested
            status = TextToolbarStatus.Shown
        }

        override fun hide() {
            status = TextToolbarStatus.Hidden
        }
    }

    private class FakeClipboard : Clipboard {
        var entry: ClipEntry? = null
        override suspend fun getClipEntry() = entry
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            entry = clipEntry
        }

        override val nativeClipboard: NativeClipboard get() = error("unused")
    }
}
