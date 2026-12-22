package me.rerere.ai.util

import me.rerere.common.http.sse.newEventSource
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

class SseFailureTest {
    @Test
    fun `admission timeout keeps status, limit source and retry after`() {
        val error = failureOf(
            status = "429 Too Many Requests",
            body = """{"error":{"message":"Retry shortly.","code":429,""" +
                """"metadata":{"limit_source":"openrouter_admission_control"}}}""",
            contentType = "application/json",
            extraHeader = "Retry-After: 7",
        ) as HttpException

        assertEquals("Retry shortly.", error.message)
        assertEquals(429, error.statusCode)
        assertEquals("openrouter_admission_control", error.limitSource)
        assertEquals(7.seconds, error.retryAfter)
    }

    @Test
    fun `retry after accepts http dates and ignores past ones`() {
        val future = failureOf("429 Too Many Requests", "", extraHeader = "Retry-After: Fri, 01 Jan 2100 00:00:00 GMT")
        val past = failureOf("429 Too Many Requests", "", extraHeader = "Retry-After: Sat, 01 Jan 2000 00:00:00 GMT")

        assertTrue((future as HttpException).retryAfter!!.isPositive())
        assertNull((past as HttpException).retryAfter)
    }

    @Test
    fun `empty error body still fails`() {
        val error = failureOf("503 Service Unavailable", "") as HttpException

        assertEquals("HTTP 503", error.message)
        assertEquals(503, error.statusCode)
    }

    @Test
    fun `non json error body is shown with the status`() {
        val error = failureOf("502 Bad Gateway", "<html>Bad Gateway</html>", contentType = "text/html")

        assertEquals("HTTP 502: <html>Bad Gateway</html>", error.message)
    }

    @Test
    fun `json error with status 200 has no status code`() {
        val error = failureOf("200 OK", """{"error":{"message":"denied"}}""", contentType = "application/json")

        assertEquals("denied", error.message)
        assertNull((error as HttpException).statusCode)
    }

    @Test
    fun `network errors are kept as they are`() {
        val error = IOException("connection reset")

        assertSame(error, sseFailure(error, null))
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { throw error }).build()
        assertTrue(client.failure("http://localhost/") is IOException)
    }

    // 用真实连接，保证响应体的类型和线上一致（stringSafe 只读 OkHttp 自己的响应体）
    private fun failureOf(
        status: String,
        body: String,
        contentType: String = "text/plain",
        extraHeader: String? = null,
    ): Throwable = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) Unit
                val headers = listOfNotNull(
                    "HTTP/1.1 $status",
                    "Content-Type: $contentType",
                    "Content-Length: ${body.toByteArray().size}",
                    "Connection: close",
                    extraHeader,
                )
                socket.getOutputStream().write((headers.joinToString("\r\n") + "\r\n\r\n" + body).toByteArray())
                socket.getOutputStream().flush()
            }
        }
        OkHttpClient().failure("http://${server.inetAddress.hostAddress}:${server.localPort}/")
    }

    private fun OkHttpClient.failure(url: String): Throwable {
        val result = CompletableFuture<Throwable>()
        newEventSource(
            Request.Builder().url(url).build(),
            object : EventSourceListener() {
                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    result.complete(sseFailure(t, response))
                }

                override fun onClosed(eventSource: EventSource) {
                    result.completeExceptionally(AssertionError("closed normally"))
                }
            },
        )
        return result.get(10, TimeUnit.SECONDS)
    }
}
