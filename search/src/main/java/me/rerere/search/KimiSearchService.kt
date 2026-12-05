package me.rerere.search

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.search.SearchResult.SearchResultItem
import me.rerere.search.SearchService.Companion.httpClient
import me.rerere.search.SearchService.Companion.json
import me.rerere.search.SearchService.Companion.keyRoulette
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

object KimiSearchService : SearchService<SearchServiceOptions.KimiOptions> {
    override val name: String = "Kimi"

    const val DEFAULT_BASE_URL = "https://api.moonshot.cn/v1"
    const val GLOBAL_BASE_URL = "https://api.moonshot.ai/v1"

    private const val MAX_LIMIT = 20
    private const val MAX_SITES = 5
    private const val DATE_FORMAT_DESCRIPTION = "Format: YYYY, YYYY-MM or YYYY-MM-DD."

    @Composable
    override fun Description() {
        val urlHandler = LocalUriHandler.current
        TextButton(
            onClick = {
                urlHandler.openUri("https://platform.kimi.com/console/api-keys")
            }
        ) {
            Text(stringResource(R.string.click_to_get_api_key))
        }
    }

    override fun parameters(options: SearchServiceOptions.KimiOptions): InputSchema? =
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", SEARCH_QUERY_DESCRIPTION)
                })
                put("sites", buildJsonObject {
                    put("type", "array")
                    put(
                        "description",
                        "Optional domains to restrict results to (OR), at most $MAX_SITES, e.g. `github.com`"
                    )
                    put("items", buildJsonObject {
                        put("type", "string")
                    })
                    put("maxItems", MAX_SITES)
                })
                put("start_date", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional lower bound of the result date. $DATE_FORMAT_DESCRIPTION")
                })
                put("end_date", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional upper bound of the result date. $DATE_FORMAT_DESCRIPTION")
                })
            },
            required = listOf("query")
        )

    override fun scrapingParameters(options: SearchServiceOptions.KimiOptions): InputSchema? =
        InputSchema.Obj(
            properties = buildJsonObject {
                put("url", buildJsonObject {
                    put("type", "string")
                    put("description", "url to scrape")
                })
            },
            required = listOf("url")
        )

    override suspend fun search(
        params: JsonObject,
        commonOptions: SearchCommonOptions,
        serviceOptions: SearchServiceOptions.KimiOptions
    ): Result<SearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildSearchRequestBody(params, commonOptions.resultSize)
            val apiKey = keyRoulette.next(serviceOptions.apiKey, serviceOptions.id.toString())

            val request = Request.Builder()
                .url(endpoint(serviceOptions, "tools/search_pro"))
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .addHeader("Authorization", "Bearer $apiKey")
                .build()

            val response = httpClient.newCall(request).await()
            val bodyRaw = response.body.string()
            if (!response.isSuccessful) {
                error("Kimi search failed: ${response.errorMessage(bodyRaw)}")
            }

            mapSearchResult(json.decodeFromString<KimiSearchResponse>(bodyRaw))
        }
    }

    override suspend fun scrape(
        params: JsonObject,
        commonOptions: SearchCommonOptions,
        serviceOptions: SearchServiceOptions.KimiOptions
    ): Result<ScrapedResult> = withContext(Dispatchers.IO) {
        runCatching {
            val url = params["url"]?.jsonPrimitive?.content ?: error("url is required")
            val apiKey = keyRoulette.next(serviceOptions.apiKey, serviceOptions.id.toString())

            val body = buildJsonObject {
                put("url", url)
            }

            val request = Request.Builder()
                .url(endpoint(serviceOptions, "tools/fetch"))
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .addHeader("Authorization", "Bearer $apiKey")
                .build()

            val response = httpClient.newCall(request).await()
            val bodyRaw = response.body.string()
            if (!response.isSuccessful) {
                error("Kimi fetch failed: ${response.errorMessage(bodyRaw)}")
            }

            val fetchResponse = json.decodeFromString<KimiFetchResponse>(bodyRaw)
            ScrapedResult(
                urls = listOf(
                    ScrapedResultUrl(
                        url = fetchResponse.url.ifBlank { url },
                        content = fetchResponse.markdown,
                        metadata = ScrapedResultMetadata(
                            title = fetchResponse.title.ifBlank { null },
                        )
                    )
                )
            )
        }
    }

    internal fun endpoint(options: SearchServiceOptions.KimiOptions, path: String): String {
        val baseUrl = options.baseUrl.trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }
        return "$baseUrl/$path"
    }

    internal fun buildSearchRequestBody(params: JsonObject, resultSize: Int) = buildJsonObject {
        val query = params["query"]?.jsonPrimitive?.content ?: error("query is required")
        put("text_query", query)
        put("limit", resultSize.coerceIn(1, MAX_LIMIT))

        val sites = (params["sites"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        if (sites.isNotEmpty()) {
            put("sites", buildJsonArray { sites.forEach { add(it) } })
        }

        val start = params.optionalString("start_date")
        val end = params.optionalString("end_date")
        if (start != null || end != null) {
            put("time_window", buildJsonObject {
                start?.let { put("start", it) }
                end?.let { put("end", it) }
            })
        }
    }

    internal fun mapSearchResult(response: KimiSearchResponse): SearchResult = SearchResult(
        items = response.searchResults.map { result ->
            val chunks = result.chunks
                .sortedByDescending { it.score }
                .map { it.text }
                .filter { it.isNotBlank() }
            // 没有摘要时用得分最高的片段当正文，避免同一段同时出现在 text 和 highlights
            val useChunkAsText = result.snippet.isBlank() && chunks.isNotEmpty()
            SearchResultItem(
                title = result.title,
                url = result.url,
                text = if (useChunkAsText) chunks.first() else result.snippet,
                publishedDate = result.date.ifBlank { null },
                highlights = if (useChunkAsText) chunks.drop(1) else chunks,
            )
        }
    )

    private fun JsonObject.optionalString(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun Response.errorMessage(bodyRaw: String): String {
        val message = runCatching {
            json.decodeFromString<KimiErrorResponse>(bodyRaw).error.message
        }.getOrNull() ?: bodyRaw
        return "#$code $message"
    }

    @Serializable
    data class KimiSearchResponse(
        @SerialName("search_results")
        val searchResults: List<KimiSearchResultItem> = emptyList(),
    )

    @Serializable
    data class KimiSearchResultItem(
        val title: String = "",
        val url: String,
        val snippet: String = "",
        val date: String = "",
        @SerialName("site_name")
        val siteName: String = "",
        val chunks: List<KimiChunk> = emptyList(),
    )

    @Serializable
    data class KimiChunk(
        val text: String = "",
        val score: Double = 0.0,
    )

    @Serializable
    data class KimiFetchResponse(
        val url: String = "",
        val markdown: String = "",
        val title: String = "",
    )

    @Serializable
    data class KimiErrorResponse(
        val error: KimiError,
    )

    @Serializable
    data class KimiError(
        val message: String,
    )
}
