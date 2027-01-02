package me.rerere.rikkahub.ui.components.message

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import kotlin.math.roundToInt

private val LocalQuotableParagraphs = staticCompositionLocalOf<QuotableParagraphs?> { null }
private val LocalOriginalClipboard = staticCompositionLocalOf<Clipboard?> { null }

/**
 * 在 [content] 里选中文字时，浮动菜单多一项"引用"，点击后把选中的文字交给 [onQuote]。
 * 选中的位置在 [quotableParagraph] 里时再多一项"引用整段"，不用拖动手柄就能引用整个气泡。
 */
@Composable
internal fun QuotableContent(
    onQuote: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val clipboard = LocalClipboard.current
    val quoteLabel = stringResource(R.string.chat_message_quote)
    val quoteParagraphLabel = stringResource(R.string.chat_message_quote_paragraph)
    val paragraphs = remember { QuotableParagraphs() }
    val currentOnQuote = rememberUpdatedState(onQuote)
    val quoteClipboard = remember(clipboard) { QuoteClipboard(clipboard) { currentOnQuote.value(it) } }
    val toolbar = remember(view, quoteClipboard, quoteLabel, quoteParagraphLabel) {
        QuoteTextToolbar(
            view = view,
            clipboard = quoteClipboard,
            paragraphs = paragraphs,
            quoteLabel = quoteLabel,
            quoteParagraphLabel = quoteParagraphLabel,
            onQuoteParagraph = { currentOnQuote.value(it) },
        )
    }
    CompositionLocalProvider(
        LocalClipboard provides quoteClipboard,
        LocalTextToolbar provides toolbar,
        LocalQuotableParagraphs provides paragraphs,
        LocalOriginalClipboard provides clipboard,
        content = content,
    )
}

/**
 * [QuotableContent] 里的输入框要包在这里，换回外层原本的剪贴板。
 * 输入框弹出菜单前会从 [LocalClipboard] 取系统剪贴板，遇到 [QuoteClipboard] 会直接抛异常。
 */
@Composable
internal fun NonQuotableContent(content: @Composable () -> Unit) {
    val clipboard = LocalOriginalClipboard.current ?: return content()
    CompositionLocalProvider(LocalClipboard provides clipboard, content = content)
}

/** 标记这里显示的是一段独立的内容，可以整段引用；[text] 是它的 Markdown 原文 */
@Composable
internal fun Modifier.quotableParagraph(text: String): Modifier {
    val paragraphs = LocalQuotableParagraphs.current ?: return this
    val paragraph = remember { QuotableParagraph() }
    paragraph.text = text
    DisposableEffect(paragraphs, paragraph) {
        paragraphs.items += paragraph
        onDispose { paragraphs.items -= paragraph }
    }
    return onPlaced { paragraph.coordinates = it }
}

private class QuotableParagraph {
    var text = ""
    var coordinates: LayoutCoordinates? = null
}

private class QuotableParagraphs {
    val items = mutableListOf<QuotableParagraph>()

    /** 根布局坐标 [y] 处那一段的原文，那里没有段落时返回 null */
    fun textAt(y: Float): String? = items.firstOrNull { item ->
        val bounds = item.coordinates?.takeIf { it.isAttached }?.boundsInRoot()
        bounds != null && y >= bounds.top && y < bounds.bottom
    }?.text
}

/**
 * 选择容器不对外提供选中的文字，只会在"复制"时写进剪贴板。
 * 点"引用"时先 [captureNext] 再触发复制，把那一次写入截下来，不改动系统剪贴板；其余读写原样转给 [delegate]。
 */
private class QuoteClipboard(
    private val delegate: Clipboard,
    private val onCapture: (String) -> Unit,
) : Clipboard by delegate {
    private var capturing = false

    fun captureNext() {
        capturing = true
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (!capturing) return delegate.setClipEntry(clipEntry)
        capturing = false
        val text = clipEntry?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (!text.isNullOrBlank()) onCapture(text)
    }
}

/** 和 Compose 默认的浮动菜单一样基于 [ActionMode]，默认实现不能加菜单项，所以自己建一个 */
private class QuoteTextToolbar(
    private val view: View,
    private val clipboard: QuoteClipboard,
    private val paragraphs: QuotableParagraphs,
    private val quoteLabel: String,
    private val quoteParagraphLabel: String,
    private val onQuoteParagraph: (String) -> Unit,
) : TextToolbar {
    private var actionMode: ActionMode? = null
    private var rect = Rect.Zero
    private var onCopy: (() -> Unit)? = null
    private var onSelectAll: (() -> Unit)? = null

    override val status: TextToolbarStatus
        get() = if (actionMode != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        this.rect = rect
        onCopy = onCopyRequested
        onSelectAll = onSelectAllRequested
        val shown = actionMode
        if (shown != null) {
            shown.invalidate()
            shown.invalidateContentRect()
        } else {
            actionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        }
    }

    override fun hide() {
        actionMode?.finish()
        actionMode = null
    }

    private val callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            updateMenu(menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            updateMenu(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                ITEM_COPY -> onCopy?.invoke()

                ITEM_QUOTE -> onCopy?.let { copy ->
                    clipboard.captureNext()
                    copy()
                }

                ITEM_QUOTE_PARAGRAPH -> selectedParagraph()?.let(onQuoteParagraph)

                ITEM_SELECT_ALL -> onSelectAll?.invoke()

                else -> return false
            }
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
            outRect.set(
                rect.left.roundToInt(),
                rect.top.roundToInt(),
                rect.right.roundToInt(),
                rect.bottom.roundToInt(),
            )
        }
    }

    // 选区跨了几段时取第一段
    private fun selectedParagraph(): String? = paragraphs.textAt(rect.top + 1f)

    private fun updateMenu(menu: Menu) {
        menu.clear()
        if (onCopy != null) {
            menu.add(Menu.NONE, ITEM_COPY, ITEM_COPY, android.R.string.copy)
            menu.add(Menu.NONE, ITEM_QUOTE, ITEM_QUOTE, quoteLabel)
            if (selectedParagraph() != null) {
                menu.add(Menu.NONE, ITEM_QUOTE_PARAGRAPH, ITEM_QUOTE_PARAGRAPH, quoteParagraphLabel)
            }
        }
        if (onSelectAll != null) menu.add(Menu.NONE, ITEM_SELECT_ALL, ITEM_SELECT_ALL, android.R.string.selectAll)
    }

    private companion object {
        const val ITEM_COPY = 0
        const val ITEM_QUOTE = 1
        const val ITEM_QUOTE_PARAGRAPH = 2
        const val ITEM_SELECT_ALL = 3
    }
}
