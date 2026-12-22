package me.rerere.ai.agent

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import me.rerere.ai.util.HttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class RetryTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `io failures are retried with doubling delays`() = runTest {
        var calls = 0
        val attempts = mutableListOf<RetryAttempt>()

        val result = withRetry(RetryPolicy.NETWORK, onRetry = { attempts += it }) {
            calls++
            if (calls < 3) throw IOException("timeout")
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(listOf(1, 2), attempts.map { it.retry })
        assertEquals(listOf(1.seconds, 2.seconds), attempts.map { it.delay })
        assertEquals(3_000L, currentTime)
    }

    @Test
    fun `gives up after max retries`() = runTest {
        var calls = 0

        val error = runCatching {
            withRetry(RetryPolicy.NETWORK) {
                calls++
                throw IOException("offline")
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals(4, calls)
    }

    @Test
    fun `openrouter admission timeouts are retried with longer delays`() = runTest {
        val delays = mutableListOf<Duration>()

        val error = runCatching {
            withRetry(RetryPolicy.NETWORK, onRetry = { delays += it.delay }) { throw admissionTimeout() }
        }.exceptionOrNull()

        assertTrue(error is HttpException)
        assertEquals(listOf(5.seconds, 15.seconds, 30.seconds), delays)
    }

    @Test
    fun `retry after takes precedence but is capped`() = runTest {
        val delays = mutableListOf<Duration>()
        val waits = mutableListOf(12.seconds, 600.seconds)

        withRetry(RetryPolicy.NETWORK, onRetry = { delays += it.delay }) {
            waits.removeFirstOrNull()?.let { throw admissionTimeout(retryAfter = it) }
        }

        assertEquals(listOf(12.seconds, 60.seconds), delays)
    }

    @Test
    fun `other rate limits are not retried`() = runTest {
        val limits = listOf(
            HttpException("rate limited", statusCode = 429, retryAfter = 1.seconds),
            HttpException("in flight", statusCode = 402, limitSource = "openrouter_in_flight_budget"),
            HttpException("unavailable", statusCode = 503, retryAfter = 1.seconds),
        )
        limits.forEach { limit ->
            var calls = 0
            val error = runCatching {
                withRetry(RetryPolicy.NETWORK) {
                    calls++
                    throw limit
                }
            }.exceptionOrNull()

            assertEquals(limit.message, error?.message)
            assertEquals(1, calls)
        }
    }

    private fun admissionTimeout(retryAfter: Duration? = null) = HttpException(
        message = "could not verify available credits",
        statusCode = 429,
        retryAfter = retryAfter,
        limitSource = "openrouter_admission_control",
    )

    @Test
    fun `other errors are thrown without retrying`() = runTest {
        var calls = 0

        val error = runCatching {
            withRetry(RetryPolicy.NETWORK) {
                calls++
                throw IllegalStateException("bad request")
            }
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals(1, calls)
    }

    @Test
    fun `io failure caused by cancellation is not retried`() = runTest {
        var calls = 0

        val job = launch {
            withRetry(RetryPolicy(maxRetries = 3, initialDelay = Duration.ZERO)) {
                calls++
                // 停止生成时，底层连接会以 IOException("Canceled") 结束请求
                currentCoroutineContext().cancel()
                throw IOException("Canceled")
            }
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, calls)
    }
}
