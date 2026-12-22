package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.rerere.ai.util.HttpException
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val OPENROUTER_ADMISSION_CONTROL = "openrouter_admission_control"
private val AdmissionRetryDelays = listOf(5.seconds, 15.seconds, 30.seconds)
private val MaxRetryAfter = 60.seconds

/**
 * OpenRouter 没能及时核实余额，请求还没转发给模型就被拒绝了 (#2477)。
 *
 * 只认这一种 429：上游限速、免费额度用完等不自动重试。
 */
fun Throwable.isAdmissionTimeout(): Boolean =
    this is HttpException && statusCode == 429 && limitSource == OPENROUTER_ADMISSION_CONTROL

/**
 * 请求模型失败时的重试策略：最多重试 [maxRetries] 次，等待时间从 [initialDelay] 开始每次翻倍；
 * [delayFor] 可以按错误和第几次重试（从 1 开始）指定等待时间，返回 null 时仍按翻倍计算。
 *
 * 默认只重试 [IOException]，也就是连不上、超时、读到一半断开这类网络故障。
 */
data class RetryPolicy(
    val maxRetries: Int,
    val initialDelay: Duration = 1.seconds,
    val retryOn: (Throwable) -> Boolean = { it is IOException },
    val delayFor: (error: Throwable, retry: Int) -> Duration? = { _, _ -> null },
) {
    companion object {
        val NONE = RetryPolicy(maxRetries = 0)

        /**
         * 网络自动重试：最多 3 次，间隔 1s、2s、4s。
         *
         * [isAdmissionTimeout] 也重试，但恢复得慢：优先按 Retry-After 等待（不超过 60s），没有时间隔 5s、15s、30s。
         */
        val NETWORK = RetryPolicy(
            maxRetries = 3,
            retryOn = { it is IOException || it.isAdmissionTimeout() },
            delayFor = { error, retry ->
                if (error is HttpException && error.isAdmissionTimeout()) {
                    error.retryAfter?.coerceAtMost(MaxRetryAfter)
                        ?: AdmissionRetryDelays[(retry - 1).coerceAtMost(AdmissionRetryDelays.lastIndex)]
                } else {
                    null
                }
            },
        )
    }
}

/** 第 [retry] 次重试（共 [maxRetries] 次）将在 [delay] 后开始，[cause] 是上一次失败的原因 */
data class RetryAttempt(
    val cause: Throwable,
    val retry: Int,
    val maxRetries: Int,
    val delay: Duration,
)

/**
 * 按 [policy] 执行 [block]：失败且允许重试时先调用 [onRetry]，等待后再执行一次。
 */
suspend fun <T> withRetry(
    policy: RetryPolicy,
    onRetry: suspend (RetryAttempt) -> Unit = {},
    block: suspend () -> T,
): T {
    var retries = 0
    while (true) {
        try {
            return block()
        } catch (error: Throwable) {
            // 用户主动停止生成时，底层连接也可能以 IOException("canceled") 收尾；
            // 先检查协程状态，确保取消不会被当作网络波动重新拉起。
            currentCoroutineContext().ensureActive()
            if (error is CancellationException || retries >= policy.maxRetries || !policy.retryOn(error)) {
                throw error
            }
            retries++
            val backoff = policy.delayFor(error, retries) ?: (policy.initialDelay * (1 shl (retries - 1)))
            onRetry(RetryAttempt(error, retries, policy.maxRetries, backoff))
            delay(backoff)
        }
    }
}
