package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Gemini API 与 Vertex AI 的 `Schema` 共同支持的字段。
 *
 * 出现任何未定义的字段都会让整个请求返回 400，而 MCP 工具可能携带任意 JSON Schema 关键字，因此用白名单过滤。
 * `format` 和 `enum` 虽有定义，但只接受部分取值，所以不发送。
 *
 * https://ai.google.dev/api/caching#Schema
 */
private val SUPPORTED_KEYWORDS = setOf(
    "type", "title", "description", "nullable", "default", "example",
    "properties", "required", "propertyOrdering", "minProperties", "maxProperties",
    "items", "minItems", "maxItems",
    "minLength", "maxLength", "pattern",
    "minimum", "maximum",
    "anyOf",
)

/** 移除工具参数 Schema 中 Google 不支持的关键字，`properties` 下的参数名和 `default` 等字面量数据原样保留。 */
internal fun JsonElement.toGoogleToolSchema(): JsonElement {
    if (this !is JsonObject) return this
    return JsonObject(filterKeys { it in SUPPORTED_KEYWORDS }.mapValues { (key, value) ->
        when {
            key == "properties" && value is JsonObject ->
                JsonObject(value.mapValues { it.value.toGoogleToolSchema() })

            key == "anyOf" && value is JsonArray -> JsonArray(value.map { it.toGoogleToolSchema() })
            key == "items" -> value.toGoogleToolSchema()
            else -> value
        }
    })
}
