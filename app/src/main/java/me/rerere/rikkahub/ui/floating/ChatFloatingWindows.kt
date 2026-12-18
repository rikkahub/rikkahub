package me.rerere.rikkahub.ui.floating

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.GenerationPhase
import me.rerere.rikkahub.data.model.generationPhase
import me.rerere.rikkahub.data.model.pendingToolCalls
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatFloatingTracker
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.InboxState
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.ui.overlay.OverlayAnimation
import me.rerere.ui.overlay.OverlayDock
import me.rerere.ui.overlay.OverlayEdge
import me.rerere.ui.overlay.OverlayPlacement
import me.rerere.ui.overlay.OverlayWindow
import me.rerere.ui.overlay.canDrawOverlays
import me.rerere.ui.overlay.overlaySafeArea
import kotlin.uuid.Uuid

private const val TAG = "ChatFloatingWindows"
private val PANEL_TOP_OFFSET = 8.dp

private const val PREFS_NAME = "chat_floating_window"
private const val KEY_BUBBLE_EDGE = "bubble_edge"
private const val KEY_BUBBLE_BIAS = "bubble_bias"
private val DEFAULT_BUBBLE_DOCK = OverlayDock(OverlayEdge.Right, verticalBias = 0.4f)

/**
 * 把 [ChatFloatingTracker] 的结果显示成系统悬浮窗：收起时是贴边的小图标，展开是固定在顶部的面板。
 * 两个窗口共用这里汇总的一份 [FloatingChatUiState]。窗口只能在主线程操作，协程都跑在 AppScope 上。
 */
class ChatFloatingWindows(
    private val context: Application,
    private val appScope: AppScope,
    private val tracker: ChatFloatingTracker,
    private val phoneUseManager: PhoneUseManager,
    lazyChatService: Lazy<ChatService>,
) {
    private val chatService by lazyChatService
    private var bubble: OverlayWindow? = null
    private var panel: OverlayWindow? = null

    // 悬浮窗显示期间一直汇总，气泡和面板切换时直接拿到当前状态，不会先空一帧
    private val uiState: StateFlow<FloatingChatUiState?> = tracker.window
        .map { it?.conversationId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else chatState(id) }
        .stateIn(appScope, SharingStarted.Eagerly, null)

    // 悬浮窗的 Context 不是 Activity，默认的 UriHandler 打开链接时缺少 NEW_TASK 会崩溃
    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            val intent = Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "openUri: no activity for $uri", e)
            }
        }
    }

    init {
        appScope.launch {
            tracker.window.map { it?.expanded }.distinctUntilChanged().collect(::render)
        }
        appScope.launch {
            phoneUseManager.acting.collect(::yieldScreen)
        }
    }

    /**
     * Phone Use 截图或执行手势时让出屏幕：悬浮窗不能出现在截图里，也不能挡住落在它位置上的点击。
     * 不用 hide()，它带动画，每个动作都收起再弹出会一直闪；这里只让窗口透明并且不接收触摸。
     * 透明度要改窗口参数而不是 View：Android 12 起，触摸穿过不透明的悬浮窗落到别的应用上会被系统丢弃，
     * 系统看的是窗口的透明度。
     */
    private fun yieldScreen(yielding: Boolean) {
        // 展开的面板盖住屏幕上半部分还占着输入焦点，模型操作时直接收起
        if (yielding) tracker.collapse()
        listOfNotNull(bubble, panel).forEach { window ->
            window.alpha = if (yielding) 0f else 1f
            window.touchable = !yielding
        }
    }

    private fun chatState(id: Uuid): Flow<FloatingChatUiState> {
        // 只显示这一轮的错误。开始时间要用启动任务时记下的，等这里观察到任务再取会晚于快速失败时报的错
        val error = combine(chatService.errors, chatService.getGenerationStartedAtFlow(id)) { errors, since ->
            since?.let { errors.lastOrNull { it.conversationId == id && it.timestamp >= since } }
        }
        val conversation = combine(chatService.getConversationFlow(id), chatService.getReplyMessageIdFlow(id), ::Pair)
        return combine(
            conversation,
            chatService.getGenerationJobStateFlow(id).map { it != null },
            chatService.getProcessingStatusFlow(id),
            chatService.getInboxFlow(id),
            error,
        ) { (conversation, replyMessageId), generating, processingStatus, queue, error ->
            buildFloatingChatUiState(conversation, replyMessageId, generating, processingStatus, queue, error)
        }.flowOn(Dispatchers.Default)
    }

    private fun render(expanded: Boolean?) {
        // 后台弹不出权限申请页，没有权限就不显示
        if (expanded == null || !canDrawOverlays(context)) {
            bubble?.dispose()
            panel?.dispose()
            bubble = null
            panel = null
            return
        }
        val bubble = bubble ?: createBubble().also { bubble = it }
        if (expanded) {
            bubble.hide()
            (panel ?: createPanel().also { panel = it }).show()
        } else {
            panel?.hide()
            bubble.show()
        }
    }

    private fun createBubble(): OverlayWindow = OverlayWindow(
        context = context,
        placement = OverlayPlacement.EdgeDocked(
            margin = 8.dp,
            initial = loadBubbleDock(),
            onDockChanged = ::saveBubbleDock,
        ),
        animation = OverlayAnimation.Scale,
    ) {
        WindowContent { state -> ChatFloatingBubble(state = state, onClick = tracker::expand) }
    }

    private fun createPanel(): OverlayWindow = OverlayWindow(
        context = context,
        placement = OverlayPlacement.Top(offset = PANEL_TOP_OFFSET),
        animation = OverlayAnimation.Fade,
        // 面板里有输入框，窗口要能获得焦点才能弹键盘；收起时窗口不可见，不会抢走其他应用的焦点
        focusable = true,
        onBackPressed = {
            tracker.collapse()
            true
        },
    ) {
        WindowContent { state ->
            val conversationId = state.conversationId
            ChatFloatingPanel(
                state = state,
                maxHeight = rememberPanelMaxHeight(),
                onCollapse = tracker::collapse,
                onDismiss = tracker::dismiss,
                onOpenConversation = { openConversation(conversationId) },
                onToolApproval = { toolCallId, approved ->
                    chatService.handleToolApproval(conversationId, toolCallId, approved)
                },
                onStop = { appScope.launch { chatService.stopGeneration(conversationId) } },
                onSend = { text -> chatService.sendMessage(conversationId, listOf(UIMessagePart.Text(text))) },
                onResumeQueue = { chatService.resumeInbox(conversationId) },
            )
        }
    }

    private fun loadBubbleDock(): OverlayDock {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val edge = prefs.getString(KEY_BUBBLE_EDGE, null)?.let { name -> OverlayEdge.entries.find { it.name == name } }
            ?: return DEFAULT_BUBBLE_DOCK
        return OverlayDock(edge, prefs.getFloat(KEY_BUBBLE_BIAS, DEFAULT_BUBBLE_DOCK.verticalBias))
    }

    private fun saveBubbleDock(dock: OverlayDock) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_BUBBLE_EDGE, dock.edge.name)
            putFloat(KEY_BUBBLE_BIAS, dock.verticalBias)
        }
    }

    // 窗口隐藏时生命周期退回 STARTED，只在显示时订阅，流式输出不会让隐藏的窗口跟着重组
    @Composable
    private fun WindowContent(content: @Composable (FloatingChatUiState) -> Unit) {
        val state by uiState.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
        // 悬浮窗只在应用退到后台时显示，这时 Activity 上的常亮标志已经失效，Phone Use 操作别的应用时屏幕会按时熄灭。
        // 生成期间改由显示着的悬浮窗保持亮屏。隐藏的窗口不可见，它的标志不起作用；手动按电源键锁屏不受影响
        val view = LocalView.current
        val generating = state?.generating == true
        DisposableEffect(view, generating) {
            view.keepScreenOn = generating
            onDispose { view.keepScreenOn = false }
        }
        RikkahubTheme {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                state?.let { content(it) }
            }
        }
    }

    // 面板窗口是 wrap_content，内容多了会伸出屏幕底部，按安全区里剩下的高度封顶
    @Composable
    private fun rememberPanelMaxHeight(): Dp {
        val configuration = LocalConfiguration.current
        val density = LocalDensity.current
        return remember(configuration, density) {
            with(density) { overlaySafeArea(context).height().toDp() } - PANEL_TOP_OFFSET
        }
    }

    private fun openConversation(conversationId: Uuid) {
        // 有悬浮窗权限的应用允许从后台启动 Activity
        context.startActivity(
            conversationIntent(context, conversationId.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** [replyMessageId] 是本轮正在写的助手消息，这一轮还没有输出时为空 */
internal fun buildFloatingChatUiState(
    conversation: Conversation,
    replyMessageId: Uuid?,
    generating: Boolean,
    processingStatus: String?,
    queue: InboxState,
    error: ChatError?,
): FloatingChatUiState {
    // 不看末尾也不看节点选中的分支：重新生成较早的消息时，后面的节点还在，用户也可能切回了旧回复
    val reply = replyMessageId?.let { id ->
        conversation.messageNodes.firstNotNullOfOrNull { node -> node.messages.firstOrNull { it.id == id } }
    }
    val text = reply?.parts?.filterIsInstance<UIMessagePart.Text>()?.lastOrNull()?.text?.trim().orEmpty()
    val reasoning = reply?.parts?.filterIsInstance<UIMessagePart.Reasoning>()?.lastOrNull()?.reasoning?.trim().orEmpty()
    return FloatingChatUiState(
        conversationId = conversation.id,
        title = conversation.title,
        generating = generating,
        processingStatus = processingStatus,
        phase = reply?.generationPhase() ?: GenerationPhase.Waiting,
        hasReply = reply != null,
        // 还没写正文时显示思考内容。按 Markdown 渲染，不能截断，切在代码块中间后面会整段错乱
        preview = text.ifEmpty { reasoning },
        previewIsReasoning = text.isEmpty(),
        // 和 ChatService 判断是否在等审批用同一个条件，否则快速回复会被审批挡住却看不到原因
        pendingTools = conversation.pendingToolCalls,
        queuedCount = queue.items.size,
        queuePaused = queue.paused,
        error = error,
    )
}
