package me.rerere.workspace.sandbox

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.workspace.awaitInterruptibly
import me.rerere.workspace.awaitUninterruptibly
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.util.concurrent.TimeUnit

internal val SandboxJson = Json { ignoreUnknownKeys = true }
internal val JSON_MEDIA_TYPE = "application/json".toMediaType()

@Serializable
internal data class E2bSandbox(
    val sandboxID: String,
    val envdVersion: String = "",
    val envdAccessToken: String? = null,
    val domain: String? = null,
)

/** E2B 控制面: 管理 sandbox 的创建、唤醒、暂停和终止 */
internal class E2bApi(http: OkHttpClient, private val config: SandboxConnectionConfig) {
    private val http = http.newBuilder().callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

    private val baseUrl: HttpUrl = config.apiUrl.trim().toHttpUrlOrNull()
        ?: throw SandboxAddressException(config.apiUrl)

    /** 用一次只读请求检查地址和 API Key, 不会创建 sandbox */
    fun verify() {
        val url = url("v2", "sandboxes").newBuilder().addQueryParameter("limit", "1").build()
        call(request(url).get().build()) { it.requireSuccess() }
    }

    fun create(timeoutSeconds: Int): E2bSandbox {
        val body = buildJsonObject {
            put("templateID", config.template)
            put("timeout", timeoutSeconds)
            put("autoPause", config.autoPause)
            // 不传时由服务商决定, 可能是公开的 (千问AI平台就是)
            putJsonObject("network") { put("allowPublicTraffic", config.publicAccess) }
            // 旧版接口默认不启用 envd 鉴权, 知道地址就能访问; 新版总是启用
            if (config.dialect == SandboxDialect.QWEN) put("secure", true)
            // 让用户能在服务商控制台里认出来源
            putJsonObject("metadata") { put("app", "rikkahub") }
        }
        val call = http.newCall(request(lifecycleUrl("sandboxes")).post(OneShotBody(body.toBody())).build())
        // 取消时不中断请求: 服务端可能已经建好了, 拿到 ID 才能终止它
        return awaitInterruptibly(
            step = { call.execute().use { it.decode() } },
            onAbandoned = { sandbox -> killAbandoned(sandbox.sandboxID) },
        )
    }

    /** 连接并保证至少还能运行 [timeoutSeconds]; 暂停中的会被唤醒 */
    fun connect(sandboxId: String, timeoutSeconds: Int): E2bSandbox =
        call(request(lifecycleUrl("sandboxes", sandboxId, "connect")).post(timeoutBody(timeoutSeconds)).build()) {
            if (it.code == 404) throw SandboxNotFoundException(sandboxId)
            it.decode()
        }

    fun setTimeout(sandboxId: String, timeoutSeconds: Int) {
        call(request(url("sandboxes", sandboxId, "timeout")).post(timeoutBody(timeoutSeconds)).build()) {
            it.requireSuccess()
        }
    }

    fun pause(sandboxId: String) {
        call(request(url("sandboxes", sandboxId, "pause")).post(JsonObject(emptyMap()).toBody()).build()) {
            if (it.code == 404) throw SandboxNotFoundException(sandboxId)
            // 409 表示已经暂停
            if (it.code != 409) it.requireSuccess()
        }
    }

    /** 已经不存在时视为成功 */
    fun kill(sandboxId: String) {
        call(request(url("sandboxes", sandboxId)).delete().build()) {
            if (it.code != 404) it.requireSuccess()
        }
    }

    /** 终止一个没有记录下来的 sandbox, 失败时再试一次。线程已被中断也会执行; 返回是否成功 */
    fun killAbandoned(sandboxId: String): Boolean = awaitUninterruptibly {
        (1..2).any { runCatching { kill(sandboxId) }.isSuccess }
    }

    fun status(sandboxId: String): SandboxStatus =
        call(request(url("sandboxes", sandboxId)).get().build()) {
            if (it.code == 404) return@call SandboxStatus.LOST
            it.requireSuccess()
            val state = SandboxJson.parseToJsonElement(it.body.string()).jsonObject["state"]
            if (state?.jsonPrimitive?.contentOrNull == "paused") SandboxStatus.PAUSED else SandboxStatus.RUNNING
        }

    private fun <T> call(request: Request, read: (Response) -> T): T =
        http.newCall(request).executeInterruptibly { it.use(read) }

    private fun url(vararg segments: String): HttpUrl =
        baseUrl.newBuilder().apply { segments.forEach(::addPathSegment) }.build()

    /** 创建和连接用的地址 */
    private fun lifecycleUrl(vararg segments: String): HttpUrl = when (config.dialect) {
        SandboxDialect.E2B -> url("v2", *segments)
        SandboxDialect.QWEN -> url(*segments)
    }

    private fun request(url: HttpUrl): Request.Builder = Request.Builder().url(url).apply {
        when (config.dialect) {
            SandboxDialect.E2B -> header("X-API-KEY", config.apiKey)
            SandboxDialect.QWEN -> header("Authorization", "Bearer ${config.apiKey}")
        }
    }

    private fun timeoutBody(seconds: Int) = buildJsonObject { put("timeout", seconds) }.toBody()

    private inline fun <reified T> Response.decode(): T {
        requireSuccess()
        return SandboxJson.decodeFromString(body.string())
    }

    private fun Response.requireSuccess() {
        if (isSuccessful) return
        redirectError()?.let { throw it }
        val detail = body.string().errorMessage()
        throw when (code) {
            401, 403 -> SandboxAuthException(code, detail)
            else -> SandboxRequestException(code, detail)
        }
    }

    private companion object {
        const val CALL_TIMEOUT_SECONDS = 60L
    }
}

/** 执行请求并读完响应; 线程被中断时取消请求 */
internal fun <T> Call.executeInterruptibly(read: (Response) -> T): T = try {
    awaitInterruptibly(step = { read(execute()) }, onAbandoned = {})
} catch (e: InterruptedException) {
    cancel()
    throw e
}

internal fun JsonObject.toBody(): RequestBody = toString().toByteArray().toRequestBody(JSON_MEDIA_TYPE)

/** 不允许 OkHttp 在请求可能已经送达后自动重发, 用于重复执行会有副作用的请求 */
internal class OneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()

    override fun contentLength() = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)

    override fun isOneShot() = true
}

/** 不跟随重定向, 给出目标地址让用户自己改配置; 不是重定向时返回 null */
internal fun Response.redirectError(): SandboxException? {
    if (!isRedirect) return null
    val target = header("Location")?.let { request.url.resolve(it) }?.let { "${it.scheme}://${it.host}" }
    return SandboxRedirectException(code, target)
}

/** 错误响应一般是带 message 的 JSON, 其余情况取原文开头 */
internal fun String.errorMessage(): String {
    val message = runCatching {
        (SandboxJson.parseToJsonElement(this).jsonObject["message"] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()
    return (message ?: this).trim().take(MAX_ERROR_LENGTH).ifEmpty { "no details" }
}

private const val MAX_ERROR_LENGTH = 500
