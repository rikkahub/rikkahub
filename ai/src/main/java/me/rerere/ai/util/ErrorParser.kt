package me.rerere.ai.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val MAX_RAW_ERROR_LENGTH = 500

/**
 * 接口返回的错误。[statusCode]、[retryAfter]、[limitSource] 只有请求直接被拒绝（非 2xx 响应）时才有，
 * 此时模型还没有开始输出；流式响应中途收到的错误事件不带这些信息。
 */
class HttpException(
    message: String,
    val statusCode: Int? = null,
    /** Retry-After 响应头要求的等待时间 */
    val retryAfter: Duration? = null,
    /** OpenRouter 在 error.metadata.limit_source 里给出的限制来源 */
    val limitSource: String? = null,
) : RuntimeException(message)

/** 把非 2xx 响应转成异常；[message] 为空时从响应体 [body] 里取，取不到就用状态码和原文 */
internal fun Response.toHttpException(body: String?, message: String? = null): HttpException {
    val element = body?.takeIf { it.isNotBlank() }
        ?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }
        // 宽松地看，一段纯文本或 null 也能解析成基本类型，但那不是结构化的错误信息
        ?.takeIf { it is JsonObject || it is JsonArray }
    val metadata = ((element as? JsonObject)?.get("error") as? JsonObject)?.get("metadata") as? JsonObject
    return HttpException(
        message = message
            ?: element?.parseErrorDetail()?.message
            ?: listOf("HTTP $code", body.orEmpty().trim().take(MAX_RAW_ERROR_LENGTH))
                .filter { it.isNotEmpty() }
                .joinToString(": "),
        statusCode = code,
        retryAfter = retryAfter(),
        limitSource = (metadata?.get("limit_source") as? JsonPrimitive)?.contentOrNull,
    )
}

/**
 * SSE 请求失败时要抛给调用方的异常。
 *
 * 非 2xx 响应的 [error] 是 null，直接拿去关闭 Flow 会被当成正常结束，所以这里保证总有一个异常。
 */
internal fun sseFailure(error: Throwable?, response: Response?): Throwable {
    // 读到一半断开时响应体已经被剥离，stringSafe 返回 null，保留原来的网络异常
    val body = runCatching { response?.body?.stringSafe() }.getOrNull()
    if (response != null && !response.isSuccessful) return response.toHttpException(body)
    // 200 但返回的是 JSON 错误体
    val detail = body?.takeIf { it.isNotBlank() }
        ?.let { runCatching { Json.parseToJsonElement(it).parseErrorDetail() }.getOrNull() }
    return detail ?: error ?: HttpException("Stream failed")
}

// 秒数或 HTTP 日期；已经过去的时间当作没有给
private fun Response.retryAfter(): Duration? {
    val value = header("Retry-After")?.trim() ?: return null
    val wait = value.toLongOrNull()?.seconds
        ?: headers.getDate("Retry-After")?.let { (it.time - Clock.System.now().toEpochMilliseconds()).milliseconds }
    return wait?.takeIf { it.isPositive() }
}

fun JsonElement.parseErrorDetail(): HttpException {
    return when (this) {
        is JsonObject -> {
            // 尝试获取常见的错误字段
            val errorFields = listOf("error", "detail", "message", "description")

            // 查找第一个存在的错误字段
            val foundField = errorFields.firstOrNull { this[it] != null }

            if (foundField != null) {
                // 递归解析找到的字段值
                this[foundField]!!.parseErrorDetail()
            } else {
                // 如果没有找到任何错误字段，序列化整个对象
                HttpException(Json.encodeToString(JsonElement.serializer(), this))
            }
        }

        is JsonArray -> {
            if (this.isEmpty()) {
                HttpException("Unknown error: Empty JSON array")
            } else {
                // 递归解析数组的第一个元素
                this.first().parseErrorDetail()
            }
        }

        is JsonPrimitive -> {
            // 对于基本类型，直接使用其内容
            HttpException(this.jsonPrimitive.content)
        }

        else -> {
            // 其他情况，序列化整个元素
            HttpException(Json.encodeToString(JsonElement.serializer(), this))
        }
    }
}
