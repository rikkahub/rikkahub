package me.rerere.rikkahub.data.ai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.agent.ApprovalReview
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.TOOL_APPROVAL_REVIEW_PROMPT
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.utils.applyPlaceholders
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

private const val TAG = "ToolApprovalReviewer"

// 参数必须完整交给模型看，截断会漏掉后面的内容；太长的直接让用户审批
private const val MAX_ARGUMENTS_LENGTH = 24_000
private const val MAX_DESCRIPTION_LENGTH = 2_000
private const val MAX_DIALOGUE_ENTRIES = 16
private const val MAX_TOOL_CALL_ENTRIES = 16
private const val MAX_USER_TEXT_LENGTH = 2_000
private const val MAX_CONTEXT_TEXT_LENGTH = 500
private const val MAX_REASON_LENGTH = 300

// 有的模型把思考过程写在正文里
private val ThinkBlock = Regex("^\\s*<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

// 用户在等着执行，审核太久不如直接让用户点
private val ReviewTimeout = 60.seconds

/** 自动审批：用快速模型判断需要审批的工具调用能不能直接执行，拿不准的留给用户 */
class ToolApprovalReviewer(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
) {
    /**
     * 返回每个调用 id 的审核结果。[messages] 是包含 [calls] 所在消息的对话。
     * 没有可用的快速模型时返回空结果，和没开自动审批一样由用户审批：这个功能默认开启，不能因此一直报错。
     * 请求失败或超时时抛出异常，调用方应当退回手动审批。
     */
    suspend fun review(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        calls: List<UIMessagePart.Tool>,
    ): Map<String, ApprovalReview> {
        val settings = turn.settings
        // 审核只看给它的内容，不需要联网搜索等内置工具
        val model = settings.findModelById(settings.fastModelId)?.copy(tools = emptySet()) ?: return emptyMap()
        val providerSetting = model.findProvider(settings.providers) ?: return emptyMap()
        val provider = usageRecorder.wrap(
            providerManager.getProviderByType(providerSetting),
            UsageTag(UsageSource.TOOL_APPROVAL, turn.assistant.id, turn.conversationId),
        )
        val params = backgroundTextGenerationParams(model, turn.conversationId, settings.fastModelReasoningLevel)
        val transcript = buildApprovalTranscript(messages)

        val systemPrompt = TOOL_APPROVAL_REVIEW_PROMPT.applyPlaceholders(
            "locale" to Locale.getDefault().displayName,
        )

        return withTimeoutOrNull(ReviewTimeout) {
            coroutineScope {
                calls.map { call ->
                    async {
                        if (call.input.length > MAX_ARGUMENTS_LENGTH) {
                            val reason = context.getString(R.string.auto_approval_arguments_too_long)
                            return@async call.toolCallId to ApprovalReview(approved = false, reason = reason)
                        }
                        val input = buildApprovalInput(
                            transcript = transcript,
                            workspaceCwd = turn.workspaceCwd,
                            tool = turn.tools.find { it.name == call.toolName },
                            call = call,
                        )
                        val reply = withRetry(settings.retryPolicy()) {
                            provider.generateText(
                                providerSetting = providerSetting,
                                messages = listOf(UIMessage.system(systemPrompt), UIMessage.user(input)),
                                params = params,
                            )
                        }.message.toText()
                        val review = parseApprovalReview(reply)
                        Log.i(TAG, "review ${call.toolName}: approved=${review.approved}")
                        call.toolCallId to review
                    }
                }.awaitAll().toMap()
            }
        } ?: throw IllegalStateException(context.getString(R.string.error_auto_approval_timeout))
    }
}

/**
 * 解析审核模型的回复：最后一行是结论，前面是理由。
 * 只认单独一行的 ALLOW，格式不对、没说完或有任何含糊都当作需要用户审批，这时整段回复都作为理由。
 */
internal fun parseApprovalReview(reply: String): ApprovalReview {
    val lines = reply.replace(ThinkBlock, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    val verdict = lines.lastOrNull()?.trim { !it.isLetter() }?.uppercase(Locale.ROOT)
    val reasonLines = if (verdict == "ALLOW" || verdict == "ASK") lines.dropLast(1) else lines
    return ApprovalReview(
        approved = verdict == "ALLOW",
        reason = reasonLines.joinToString(" ").ellipsize(MAX_REASON_LENGTH),
    )
}

private class TranscriptEntry(val isToolCall: Boolean, val json: JsonObject)

private fun transcriptEntry(type: String, vararg fields: Pair<String, String>) = TranscriptEntry(
    isToolCall = type == "tool_call",
    json = buildJsonObject {
        put("type", type)
        fields.forEach { (key, value) -> put(key, value) }
    },
)

/**
 * 审核用的对话摘要。工具输出可能带有注入的指令，不放进去；
 * 助手的话只保留用户回应的那一条，否则看不懂"好的，执行吧"指的是什么。
 *
 * 每条记录是一个 JSON 对象，来源只由 type 决定：内容里的换行和引号会被转义，
 * 助手的回复或工具参数没法伪造出一条用户消息。
 */
internal fun buildApprovalTranscript(messages: List<UIMessage>): JsonArray {
    val dialogue = messages.filterNot { it.isContextCheckpoint }
    val entries = dialogue.flatMapIndexed { index, message ->
        when (message.role) {
            MessageRole.USER -> message.toText().trim().takeIf { it.isNotEmpty() }
                ?.let { listOf(transcriptEntry("user_message", "content" to it.ellipsize(MAX_USER_TEXT_LENGTH))) }
                .orEmpty()

            MessageRole.ASSISTANT -> buildList {
                message.getTools().forEach { tool ->
                    val call = arrayOf(
                        "tool" to tool.toolName,
                        "arguments" to tool.input.ellipsize(MAX_CONTEXT_TEXT_LENGTH),
                    )
                    add(transcriptEntry("tool_call", *call))
                    when (val state = tool.approvalState) {
                        is ToolApprovalState.Denied -> add(
                            transcriptEntry(
                                "user_denied",
                                *call,
                                "user_reason" to state.reason.ellipsize(MAX_USER_TEXT_LENGTH),
                            )
                        )

                        is ToolApprovalState.Answered -> add(
                            transcriptEntry(
                                "user_answered",
                                *call,
                                "user_answer" to state.answer.ellipsize(MAX_USER_TEXT_LENGTH),
                            )
                        )

                        else -> {}
                    }
                }
                val text = message.parts.filterIsInstance<UIMessagePart.Text>().lastOrNull()?.text?.trim().orEmpty()
                if (text.isNotEmpty() && index < dialogue.lastIndex) {
                    // 提问和确认一般在末尾
                    add(transcriptEntry("assistant_message", "content" to text.takeLast(MAX_CONTEXT_TEXT_LENGTH)))
                }
            }

            else -> emptyList()
        }
    }
    // 分开限制数量：一轮里连续调用很多次工具时，不能把用户的要求挤出去
    val kept = (
        entries.filterNot { it.isToolCall }.takeLast(MAX_DIALOGUE_ENTRIES) +
            entries.filter { it.isToolCall }.takeLast(MAX_TOOL_CALL_ENTRIES)
        ).toSet()
    return JsonArray(entries.filter { it in kept }.map { it.json })
}

/** 整份输入是一个 JSON 对象；参数保留原始字符串，审核的和实际执行的是同一份内容 */
internal fun buildApprovalInput(
    transcript: JsonArray,
    workspaceCwd: String?,
    tool: Tool?,
    call: UIMessagePart.Tool,
): String = buildJsonObject {
    put("conversation", transcript)
    putJsonObject("call_under_review") {
        put("tool", call.toolName)
        put("tool_description", tool?.description.orEmpty().ellipsize(MAX_DESCRIPTION_LENGTH))
        if (!workspaceCwd.isNullOrBlank()) put("workspace_working_directory", workspaceCwd)
        put("arguments", call.input.ifBlank { "{}" })
    }
}.toString()

private fun String.ellipsize(maxLength: Int) = if (length > maxLength) take(maxLength) + "..." else this
