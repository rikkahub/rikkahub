package me.rerere.ai.provider.providers.chatgpt

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.AccountCredentialProvider
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.providers.configureAccountAuth
import me.rerere.ai.provider.providers.openai.ResponseAPI
import me.rerere.ai.provider.providers.openai.ResponseProviderCapabilities
import me.rerere.ai.provider.providers.openai.ResponsesEndpoint
import me.rerere.ai.provider.providers.withAccountAuthenticator
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.fetchBody
import me.rerere.ai.util.json
import me.rerere.common.http.jsonPrimitiveOrNull
import me.rerere.common.http.stringOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// 使用 ChatGPT 套餐额度的官方接口，参照 https://developers.openai.com/siwc/token-sharing-open-source
private const val OPENAI_BASE_URL = "https://api.openai.com/v1"

/**
 * 用套餐额度调用 Responses API 时对请求体的限制：
 *
 * - 不接受 system 消息，system 提示以 developer 消息放在 `input` 里
 * - 不接受 `max_output_tokens`、`temperature`、`top_p`
 * - 顶层 `tools` 不接受函数工具，要放进 `additional_tools`
 * - 不支持 `image_generation` 工具
 * - `store` 必须为 false，多轮推理要靠加密的推理内容接上
 */
internal val CHATGPT_CAPABILITIES = ResponseProviderCapabilities(
    systemMessageRole = "developer",
    supportsSamplingParams = false,
    alwaysIncludeEncryptedContent = true,
    functionToolsInInput = true,
    supportsImageGenerationTool = false,
)

/**
 * 用 Sign in with ChatGPT 登录后，以用户的 ChatGPT 套餐额度调用官方的 Responses API。和用 API Key 调用的不同：
 *
 * - 只支持流式；[generateText] 用流式结果拼出完整消息
 * - 请求体的限制见 [CHATGPT_CAPABILITIES]
 * - 模型列表是当前账号可用的模型，格式也和 API Key 的不一样
 */
class ChatGPTProvider(
    client: OkHttpClient,
    private val credentials: AccountCredentialProvider,
) : Provider<ProviderSetting.ChatGPT> {
    private val client = client.withAccountAuthenticator(credentials)
    private val responseAPI = ResponseAPI(this.client)

    override suspend fun listModels(providerSetting: ProviderSetting.ChatGPT): List<Model> {
        val request = Request.Builder()
            .url("$OPENAI_BASE_URL/models")
            .apply { configureAuth(providerSetting) }
            .get()
            .build()
        return parseChatGPTModels(client.fetchBody(request))
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.ChatGPT,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<StreamChunk> = responseAPI.streamText(
        endpoint = ResponsesEndpoint(
            url = "$OPENAI_BASE_URL/responses",
            capabilities = CHATGPT_CAPABILITIES,
            configureRequest = {
                configureAuth(providerSetting, params.customHeaders)
                configureSession(params.sessionId)
            },
        ),
        messages = messages,
        params = params,
    )

    override suspend fun generateText(
        providerSetting: ProviderSetting.ChatGPT,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): TextGenerationResult {
        val handler = StreamChunkHandler(params.model)
        var result = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = emptyList(), modelId = params.model.id))
        var finish: StreamChunk.Finish? = null
        streamText(providerSetting, messages, params).collect { chunk ->
            if (chunk is StreamChunk.Finish) finish = chunk
            result = handler.handle(result, chunk)
        }
        val message = result.last()
        return TextGenerationResult(
            id = finish?.responseId.orEmpty(),
            model = finish?.model ?: params.model.modelId,
            message = message,
            finishReason = finish?.finishReason,
            usage = message.usage,
        )
    }

    private suspend fun Request.Builder.configureAuth(
        setting: ProviderSetting.ChatGPT,
        customHeaders: List<CustomHeader> = emptyList(),
    ) = configureAccountAuth(credentials, setting, customHeaders) {}
}

/**
 * 和 Codex CLI 一致的会话头。套餐路由靠它们把同一会话送到有缓存的机器，只带 `prompt_cache_key` 几乎命中不了。
 * 官方文档没有写，参照 https://github.com/anomalyco/opencode/issues/53765
 */
internal fun Request.Builder.configureSession(sessionId: String?): Request.Builder = apply {
    if (sessionId == null) return@apply
    header("session-id", sessionId)
    header("thread-id", sessionId)
    header("x-client-request-id", sessionId)
}

/** 解析 `GET /models` 的结果，只保留可以在模型选择器里展示的模型 */
internal fun parseChatGPTModels(body: String): List<Model> {
    val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray.orEmpty()
        .map { it.jsonObject }
    val visible = models.filter { it.stringOrNull("visibility") == "list" }.ifEmpty { models }
    return visible.mapNotNull { model ->
        val slug = model.stringOrNull("slug") ?: return@mapNotNull null
        val inputModalities = model["input_modalities"]?.jsonArray
            ?.mapNotNull { modality ->
                when (modality.jsonPrimitiveOrNull?.contentOrNull) {
                    "text" -> Modality.TEXT
                    "image" -> Modality.IMAGE
                    else -> null
                }
            }
            ?.ifEmpty { null }
            ?: listOf(Modality.TEXT, Modality.IMAGE)
        val reasoning = model["supported_reasoning_levels"]?.jsonArray?.isNotEmpty() == true
        Model(
            modelId = slug,
            displayName = model.stringOrNull("display_name") ?: slug,
            inputModalities = inputModalities,
            abilities = if (reasoning) listOf(ModelAbility.TOOL, ModelAbility.REASONING) else listOf(ModelAbility.TOOL),
            contextLength = model["context_window"]?.jsonPrimitiveOrNull?.intOrNull ?: Model().contextLength,
        )
    }
}
