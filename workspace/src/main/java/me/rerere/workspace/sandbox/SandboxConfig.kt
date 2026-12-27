package me.rerere.workspace.sandbox

import java.io.IOException

/** 连接一个 E2B 协议的 sandbox 服务所需的参数, 凭据为明文 */
data class SandboxConnectionConfig(
    val apiUrl: String,
    /** sandbox 所在域名, 如 e2b.app; 服务端返回了域名时以返回的为准, 可以留空 */
    val domain: String,
    val apiKey: String,
    val template: String,
    val workspaceDir: String,
    /** 最后一次操作之后还要保持运行多久 */
    val idleTimeoutSeconds: Int = DEFAULT_IDLE_TIMEOUT_SECONDS,
    /** 到时间后暂停并保留文件; 为 false 时直接终止, 文件随之丢失 */
    val autoPause: Boolean = true,
    /** 知道地址的人都能访问 sandbox 里监听的端口, 只在创建时生效 */
    val publicAccess: Boolean = false,
    val dialect: SandboxDialect = SandboxDialect.E2B,
    /** 配置的版本, 见 [SandboxIdStore.revision] */
    val revision: String = "",
) {
    companion object {
        const val DEFAULT_IDLE_TIMEOUT_SECONDS = 5 * 60
    }
}

/** 兼容 E2B 协议的服务在控制面上的差别 */
enum class SandboxDialect {
    E2B,

    /** 千问AI平台: 用 Bearer 鉴权, 创建和连接只支持 E2B 已弃用的旧版路径 */
    QWEN,
}

enum class SandboxStatus {
    NONE,
    RUNNING,
    PAUSED,

    /** 创建过, 但服务端已经没有了 */
    LOST,
}

open class SandboxException(message: String, cause: Throwable? = null) : IOException(message, cause)

// 下面几个会直接显示给用户, 单独定义类型让界面能换成对应语言的文案

class SandboxAuthException(val code: Int, val detail: String) :
    SandboxException("Sandbox service rejected the API key (HTTP $code): $detail")

class SandboxRequestException(val code: Int, val detail: String) :
    SandboxException("Sandbox service request failed (HTTP $code): $detail")

class SandboxRedirectException(val code: Int, val target: String?) : SandboxException(
    "Sandbox service redirected the request${target?.let { " to $it" }.orEmpty()} (HTTP $code). " +
        "Redirects are not followed to keep credentials safe. Check the API URL and sandbox domain."
)

class SandboxAddressException(val address: String) : SandboxException("Invalid sandbox address: $address")

internal class SandboxNotFoundException(sandboxId: String) : SandboxException("Sandbox not found: $sandboxId")

/** 代理连不上 sandbox, 请求没有送达, 唤醒后重试是安全的 */
internal class SandboxUnavailableException(message: String) : SandboxException(message)

/** 千问AI平台的沙箱暂停后返回 500 而不是 502, 要查询状态才能和其他错误区分 */
internal fun SandboxException.mayBePaused(): Boolean =
    this is SandboxUnavailableException || (this is SandboxRequestException && code == 500)

/** 原来的 sandbox 没有了。不自动在新 sandbox 里重跑: 命令可能依赖已经丢失的文件 */
class SandboxLostException : SandboxException(
    "The previous sandbox no longer exists (it expired or was deleted) and all files in it are gone. " +
        "Nothing was executed. The next call starts in a new, empty sandbox, so recreate any files you need."
)

class SandboxBusyException : SandboxException("A command or file operation is still running in the sandbox")
