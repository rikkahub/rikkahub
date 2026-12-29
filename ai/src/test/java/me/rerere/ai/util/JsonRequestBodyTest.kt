package me.rerere.ai.util

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonRequestBodyTest {
    private fun RequestBody.bytes() = Buffer().also { writeTo(it) }.readByteArray()

    private fun payload(text: String): JsonObject = buildJsonObject {
        put("model", "test")
        put("stream", true)
        put("temperature", 0.7f)
        putJsonArray("messages") { add(text) }
    }

    @Test
    fun `body has the same bytes as the encoded string`() {
        val texts = listOf(
            "plain",
            "引号\" 反斜杠\\ 换行\n 制表\t 控制\u0001 中文 😀",
            "lone \uD83D surrogate",
            // 跨过写入缓冲的边界时，多字节字符和代理对不能被截断
            "中😀a\"".repeat(50_000),
            "A".repeat(3_000_000),
        )
        texts.forEach { text ->
            val payload = payload(text)
            assertArrayEquals(json.encodeToString(payload).toByteArray(), payload.toJsonRequestBody().bytes())
        }
    }

    @Test
    fun `body knows its length and can be written again`() {
        val body = payload("中文 😀").toJsonRequestBody()

        val first = body.bytes()
        assertEquals(first.size.toLong(), body.contentLength())
        assertArrayEquals(first, body.bytes())
        assertEquals("application/json", body.contentType().toString())
    }
}
