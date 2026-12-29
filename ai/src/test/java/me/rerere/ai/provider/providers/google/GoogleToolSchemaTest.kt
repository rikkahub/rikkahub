package me.rerere.ai.provider.providers.google

import me.rerere.ai.util.json
import org.junit.Assert.assertEquals
import org.junit.Test

class GoogleToolSchemaTest {
    @Test
    fun `unsupported keywords are removed from nested schemas`() = assertSchema(
        input = """
            {
              "type": "object",
              "properties": {
                "url": {"type": "string", "description": "Page URL", "deprecated": true, "format": "uri"},
                "filter": {
                  "type": "object",
                  "propertyNames": {"type": "string"},
                  "properties": {"live": {"type": "boolean", "deprecated": true}}
                },
                "tags": {"type": "array", "maxItems": 5, "items": {"type": "string", "x-custom": 1}},
                "limit": {"anyOf": [{"type": "integer", "minimum": 1, "exclusiveMaximum": 9}, {"type": "null"}]}
              },
              "required": ["url"]
            }
        """,
        expected = """
            {
              "type": "object",
              "properties": {
                "url": {"type": "string", "description": "Page URL"},
                "filter": {
                  "type": "object",
                  "properties": {"live": {"type": "boolean"}}
                },
                "tags": {"type": "array", "maxItems": 5, "items": {"type": "string"}},
                "limit": {"anyOf": [{"type": "integer", "minimum": 1}, {"type": "null"}]}
              },
              "required": ["url"]
            }
        """,
    )

    @Test
    fun `parameters named like keywords and default values are kept`() = assertSchema(
        input = """
            {
              "type": "object",
              "properties": {
                "deprecated": {"type": "boolean", "deprecated": true},
                "format": {"type": "string", "enum": ["text", "json"]},
                "options": {"type": "object", "default": {"deprecated": true, "format": "text"}}
              },
              "required": ["deprecated", "format"]
            }
        """,
        expected = """
            {
              "type": "object",
              "properties": {
                "deprecated": {"type": "boolean"},
                "format": {"type": "string"},
                "options": {"type": "object", "default": {"deprecated": true, "format": "text"}}
              },
              "required": ["deprecated", "format"]
            }
        """,
    )

    private fun assertSchema(input: String, expected: String) =
        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(input).toGoogleToolSchema())
}
