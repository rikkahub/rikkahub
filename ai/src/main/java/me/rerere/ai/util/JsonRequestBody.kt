package me.rerere.ai.util

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

private val JSON_MEDIA_TYPE = "application/json".toMediaType()

/**
 * 把 JSON 直接编码成 UTF-8 请求体，不经过完整的字符串。
 *
 * 请求体带着全部历史和图片的 base64，可能有几十 MB。先 encodeToString 再转字节的话，要分配翻倍增长的
 * 字符数组、整份字符串和整份字节数组，每一份都是连续的大块内存，长对话容易 OOM。
 * 这里写进 okio 的分段缓冲，只有编码后的一份，也不需要连续内存；长度已知，可以重复发送。
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun JsonElement.toJsonRequestBody(): RequestBody {
    val buffer = Buffer()
    json.encodeToStream(JsonElement.serializer(), this, buffer.outputStream())
    return buffer.snapshot().toRequestBody(JSON_MEDIA_TYPE)
}
