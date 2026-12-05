package me.rerere.search

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class KimiSearchServiceTest {
    @Test
    fun `plain query only sends text_query and clamped limit`() {
        val body = KimiSearchService.buildSearchRequestBody(
            params = buildJsonObject { put("query", "kimi k2") },
            resultSize = 50,
        )

        assertEquals("kimi k2", body["text_query"]!!.jsonPrimitive.content)
        assertEquals(20, body["limit"]!!.jsonPrimitive.int)
        assertFalse(body.containsKey("sites"))
        assertFalse(body.containsKey("time_window"))
    }

    @Test
    fun `sites and dates map to api fields`() {
        val body = KimiSearchService.buildSearchRequestBody(
            params = buildJsonObject {
                put("query", "release")
                put("sites", buildJsonArray {
                    add(" moonshot.cn ")
                    add("")
                    add("kimi.com")
                })
                put("start_date", "2026-01")
                put("end_date", " ")
            },
            resultSize = 5,
        )

        assertEquals(
            listOf("moonshot.cn", "kimi.com"),
            body["sites"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val timeWindow = body["time_window"]!!.jsonObject
        assertEquals("2026-01", timeWindow["start"]!!.jsonPrimitive.content)
        assertFalse(timeWindow.containsKey("end"))
    }

    @Test
    fun `search response maps snippet, date and chunks`() {
        val response = SearchService.json.decodeFromString<KimiSearchService.KimiSearchResponse>(
            """
            {
              "search_results": [
                {
                  "authority": "S", "date": "2026-06-01", "icon": "", "mime": "text/html",
                  "site_name": "Kimi", "snippet": "summary", "title": "API",
                  "url": "https://platform.kimi.com/docs/api/overview",
                  "chunks": [{"text": "low", "score": 0.1}, {"text": "high", "score": 1.2}]
                },
                {
                  "authority": "", "date": "", "icon": "", "mime": "", "site_name": "",
                  "snippet": "", "title": "No snippet", "url": "https://example.com",
                  "chunks": [{"text": "a", "score": 0.5}, {"text": "b", "score": 0.9}]
                }
              ]
            }
            """.trimIndent()
        )

        val items = KimiSearchService.mapSearchResult(response).items
        assertEquals("summary", items[0].text)
        assertEquals("2026-06-01", items[0].publishedDate)
        assertEquals(listOf("high", "low"), items[0].highlights)

        assertEquals("b", items[1].text)
        assertEquals(listOf("a"), items[1].highlights)
        assertNull(items[1].publishedDate)
    }

    @Test
    fun `endpoint falls back to default base url and trims slash`() {
        assertEquals(
            "https://api.moonshot.cn/v1/tools/search_pro",
            KimiSearchService.endpoint(SearchServiceOptions.KimiOptions(baseUrl = ""), "tools/search_pro"),
        )
        assertEquals(
            "https://api.moonshot.ai/v1/tools/fetch",
            KimiSearchService.endpoint(
                SearchServiceOptions.KimiOptions(baseUrl = "https://api.moonshot.ai/v1/"),
                "tools/fetch"
            ),
        )
    }
}
