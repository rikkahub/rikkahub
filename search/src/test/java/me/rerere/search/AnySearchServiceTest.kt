package me.rerere.search

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnySearchServiceTest {
    private val previousClient = SearchService.httpClient
    private lateinit var request: Request

    @After
    fun tearDown() {
        SearchService.httpClient = previousClient
    }

    private fun respond(body: String, code: Int = 200) {
        SearchService.httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("").body(body.toResponseBody()).build()
        }.build()
    }

    private fun requestBody() = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    private fun search(apiKey: String = "", resultSize: Int = 5) = runBlocking {
        AnySearchService.search(
            params = buildJsonObject { put("query", "kotlin") },
            commonOptions = SearchCommonOptions(resultSize = resultSize),
            serviceOptions = SearchServiceOptions.AnySearchOptions(apiKey = apiKey),
        )
    }

    @Test
    fun `anonymous search omits authorization and clamps result size`() {
        respond("""{"code":0,"data":{"results":[]}}""")

        assertEquals(0, search(resultSize = 50).getOrThrow().items.size)
        assertEquals("https://api.anysearch.com/v1/search", request.url.toString())
        assertNull(request.header("Authorization"))
        assertEquals("""{"query":"kotlin","max_results":10}""", requestBody())
    }

    @Test
    fun `api key is sent as bearer token`() {
        respond("""{"code":0,"data":{"results":[]}}""")

        search(apiKey = "key").getOrThrow()
        assertEquals("Bearer key", request.header("Authorization"))
    }

    @Test
    fun `results tolerate missing optional fields`() {
        respond(
            """
            {"code":0,"data":{"results":[
                {"title":"A","url":"https://a.com","snippet":"s","content":"c","published_at":"2026-12-01T00:00:00Z"},
                {"title":"","url":"https://b.com","content":"c"}
            ]}}
            """.trimIndent()
        )

        val (first, second) = search().getOrThrow().items
        assertEquals("s", first.text)
        assertEquals("2026-12-01T00:00:00Z", first.publishedDate)
        assertEquals("c", second.text)
        assertNull(second.publishedDate)
    }

    @Test
    fun `error message from api is surfaced`() {
        respond("""{"code":-1,"message":"Daily free quota exhausted."}""", code = 402)

        assertEquals(
            "AnySearch search failed: #402 Daily free quota exhausted.",
            search().exceptionOrNull()?.message,
        )
    }

    @Test
    fun `scrape maps extracted content`() = runBlocking {
        respond("""{"code":0,"data":{"url":"https://a.com","title":"A","content":"text"}}""")

        val page = AnySearchService.scrape(
            params = buildJsonObject { put("url", "https://a.com") },
            commonOptions = SearchCommonOptions(),
            serviceOptions = SearchServiceOptions.AnySearchOptions(),
        ).getOrThrow().urls.single()

        assertEquals("https://api.anysearch.com/v1/extract", request.url.toString())
        assertEquals("""{"url":"https://a.com"}""", requestBody())
        assertEquals("text", page.content)
        assertEquals("A", page.metadata?.title)
    }
}
