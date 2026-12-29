package me.rerere.workspace.sandbox

import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 保存每个工作区对应的 sandbox ID, 方法都是阻塞 IO */
interface SandboxIdStore {
    fun load(workspaceId: String): String?

    /** 工作区已被删除时返回 false */
    fun save(workspaceId: String, sandboxId: String?): Boolean

    /** 当前配置的版本, 和 [SandboxConnectionConfig.revision] 不同说明配置已被修改; 工作区已被删除时返回 null */
    fun revision(workspaceId: String): String?
}

/**
 * 管理每个工作区对应的 sandbox: 首次使用时创建, 之后按需唤醒和续期。
 *
 * 服务端按固定的倒计时暂停, 不看有没有在用, 所以操作前要保证剩余时间够这次操作再加上空闲时间。
 */
class SandboxSessions(
    http: OkHttpClient,
    private val store: SandboxIdStore,
    // nanoTime 在系统休眠时会停走, 会高估剩余时间
    private val now: () -> Long = System::currentTimeMillis,
) {
    // 跨域重定向时 OkHttp 只去掉 Authorization, 会把 X-API-KEY 和 X-Access-Token 发给新地址
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private class Session(val config: SandboxConnectionConfig, val sandbox: E2bSandbox, val expiresAt: Long)

    private class Entry {
        val lock = ReentrantLock()

        /** 只在持有 [lock] 时修改 */
        @Volatile
        var session: Session? = null

        /** 正在为终端续期 */
        val renewing = AtomicBoolean(false)

        var active = 0

        /** sandbox 每丢失或终止一次加一。操作开始后变了, 说明它依赖的文件已经没有了 */
        @Volatile
        var generation = 0
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    fun verify(config: SandboxConnectionConfig) = E2bApi(http, config).verify()

    fun exists(workspaceId: String): Boolean = store.load(workspaceId) != null

    /** 查询状态, 不会唤醒 sandbox */
    fun status(workspaceId: String, config: SandboxConnectionConfig): SandboxStatus {
        val sandboxId = store.load(workspaceId) ?: return SandboxStatus.NONE
        return E2bApi(http, config).status(sandboxId)
    }

    fun pause(workspaceId: String, config: SandboxConnectionConfig) {
        val entry = entryOf(workspaceId)
        entry.lock.withLockInterruptibly {
            if (entry.active > 0) throw SandboxBusyException()
            val sandboxId = store.load(workspaceId) ?: return
            entry.session = null
            try {
                E2bApi(http, config).pause(sandboxId)
            } catch (_: SandboxNotFoundException) {
                // 已经没有了, 也就不再计费; 下次使用时再告知文件丢失
            }
        }
    }

    /** 终止 sandbox 并删除其中的文件, 下次使用时重新创建 */
    fun kill(workspaceId: String, config: SandboxConnectionConfig) {
        val entry = entryOf(workspaceId)
        entry.lock.withLockInterruptibly {
            val sandboxId = store.load(workspaceId) ?: return
            entry.session = null
            E2bApi(http, config).kill(sandboxId)
            store.save(workspaceId, null)
            entry.generation++
        }
    }

    /**
     * 终止 sandbox 后用 [remove] 删除工作区记录; 终止失败时抛出异常, 不删除记录。
     * [config] 返回 null 表示不终止, 只在有 sandbox 时调用。
     */
    fun delete(workspaceId: String, config: () -> SandboxConnectionConfig?, remove: () -> Unit) {
        val entry = entryOf(workspaceId)
        entry.lock.withLockInterruptibly {
            store.load(workspaceId)?.let { sandboxId ->
                config()?.let { E2bApi(http, it).kill(sandboxId) }
            }
            entry.session = null
            remove()
        }
    }

    /** 执行 [block] 期间不会创建或终止 sandbox, 用于修改配置 */
    fun <T> exclusive(workspaceId: String, block: () -> T): T =
        entryOf(workspaceId).lock.withLockInterruptibly { block() }

    /**
     * 在 sandbox 里执行 [block], [operationMillis] 为它最长需要的时间。
     * 指定了 [sandboxId] 时只在这个 sandbox 里执行, 它已经被终止就抛出 [SandboxLostException], 不会创建新的。
     */
    internal fun <T> use(
        workspaceId: String,
        config: SandboxConnectionConfig,
        operationMillis: Long,
        sandboxId: String? = null,
        block: (E2bEnvd) -> T,
    ): T {
        val entry = entryOf(workspaceId)
        val operationSeconds = (operationMillis / 1000).toInt() + 1
        val generation = entry.generation
        val session = entry.lock.withLockInterruptibly {
            if (entry.generation != generation) throw SandboxLostException()
            if (sandboxId != null && store.load(workspaceId) != sandboxId) throw SandboxLostException()
            acquire(workspaceId, entry, config, operationSeconds).also { entry.active++ }
        }
        try {
            return try {
                block(E2bEnvd(http, config, session.sandbox))
            } catch (e: SandboxException) {
                // 可能在别处被暂停或提前到期, 请求没有送达, 重新连接后再执行一次
                if (!e.mayBePaused()) throw e
                if (e !is SandboxUnavailableException && !isPaused(config, session.sandbox)) throw e
                val renewed = entry.lock.withLockInterruptibly {
                    if (entry.generation != generation) throw SandboxLostException()
                    if (entry.session === session) entry.session = null
                    acquire(workspaceId, entry, config, operationSeconds)
                }
                block(E2bEnvd(http, config, renewed.sandbox))
            }
        } finally {
            entry.lock.withLock { entry.active-- }
            shortenInBackground(entry)
        }
    }

    /**
     * 终端有输入或输出时调用, 剩余时间不多时在后台续期, 让 sandbox 在终端闲置后才暂停。
     * 只续期正在运行的 [sandboxId], 不会唤醒被用户暂停的。
     */
    internal fun keepAlive(workspaceId: String, sandboxId: String) {
        val entry = entryOf(workspaceId)
        if (!entry.needsRenewal(sandboxId) || !entry.renewing.compareAndSet(false, true)) return
        Thread({
            try {
                val renewed = entry.lock.withLock {
                    val session = entry.session
                    if (session == null || !entry.needsRenewal(sandboxId)) return@withLock true
                    val timeout = session.config.idleTimeoutSeconds
                    val startedAt = now()
                    runCatching { E2bApi(http, session.config).connect(sandboxId, timeout) }
                        .onSuccess { entry.session = Session(session.config, it, startedAt + timeout * 1000L) }
                        .isSuccess
                }
                // 持续有输出时会不停调用, 失败后隔一会再试
                if (!renewed) Thread.sleep(RENEW_RETRY_MS)
            } finally {
                entry.renewing.set(false)
            }
        }, "sandbox-keep-alive").apply { isDaemon = true }.start()
    }

    /** 余量和 [acquire] 一致 */
    private fun Entry.needsRenewal(sandboxId: String): Boolean {
        val session = session?.takeIf { it.sandbox.sandboxID == sandboxId } ?: return false
        return session.expiresAt - now() < session.config.idleTimeoutSeconds / 2 * 1000L
    }

    private fun isPaused(config: SandboxConnectionConfig, sandbox: E2bSandbox): Boolean = try {
        E2bApi(http, config).status(sandbox.sandboxID) == SandboxStatus.PAUSED
    } catch (_: IOException) {
        false
    }

    /** 必须持有 [Entry.lock] */
    private fun acquire(
        workspaceId: String,
        entry: Entry,
        config: SandboxConnectionConfig,
        operationSeconds: Int,
    ): Session {
        val cached = entry.session?.takeIf { it.config == config }
        // 留一半空闲时间的余量, 连续操作时不必每次都续期
        val minimum = operationSeconds + config.idleTimeoutSeconds / 2
        if (cached != null && cached.expiresAt - now() >= minimum * 1000L) return cached

        val api = E2bApi(http, config)
        val timeout = operationSeconds + config.idleTimeoutSeconds
        val sandboxId = store.load(workspaceId)
        val startedAt = now()
        val sandbox = if (sandboxId == null) {
            // 等锁期间工作区可能已被删除或修改, 用旧配置创建会留下没人管的 sandbox
            when (store.revision(workspaceId)) {
                config.revision -> create(workspaceId, api, timeout)
                null -> throw SandboxException("Workspace was deleted")
                else -> throw SandboxException("Workspace settings were changed. Nothing was executed, try again.")
            }
        } else {
            try {
                api.connect(sandboxId, timeout)
            } catch (_: SandboxNotFoundException) {
                entry.session = null
                store.save(workspaceId, null)
                entry.generation++
                throw SandboxLostException()
            }
        }
        return Session(config, sandbox, startedAt + timeout * 1000L).also { entry.session = it }
    }

    private fun create(workspaceId: String, api: E2bApi, timeout: Int): E2bSandbox {
        val sandbox = api.create(timeout)
        val saved = try {
            store.save(workspaceId, sandbox.sandboxID)
        } catch (e: Exception) {
            throw discard(api, sandbox, "Failed to save the new sandbox: ${e.message}", e)
        }
        if (!saved) throw discard(api, sandbox, "Workspace was deleted")
        return sandbox
    }

    /** 终止没能保存下来的 sandbox, 终止不了就在返回的异常里给出 ID, 让用户自己去删除 */
    private fun discard(api: E2bApi, sandbox: E2bSandbox, reason: String, cause: Throwable? = null): SandboxException {
        if (api.killAbandoned(sandbox.sandboxID)) return SandboxException(reason, cause)
        return SandboxException(
            "$reason. Its new sandbox ${sandbox.sandboxID} could not be deleted and may keep costing money. " +
                "Tell the user to delete it in the console of the sandbox provider.",
            cause,
        )
    }

    /** 为长命令续的时间没用完时缩短到空闲时间, 免得闲着继续计费。失败只会晚一点暂停 */
    private fun shortenInBackground(entry: Entry) {
        if (!needsShortening(entry)) return
        Thread({
            entry.lock.withLock {
                val session = entry.session
                if (session == null || !needsShortening(entry)) return@withLock
                val startedAt = now()
                runCatching {
                    E2bApi(
                        http,
                        session.config
                    ).setTimeout(session.sandbox.sandboxID, session.config.idleTimeoutSeconds)
                }.onSuccess {
                    entry.session = Session(
                        session.config,
                        session.sandbox,
                        startedAt + session.config.idleTimeoutSeconds * 1000L,
                    )
                }
            }
        }, "sandbox-shorten").apply { isDaemon = true }.start()
    }

    private fun needsShortening(entry: Entry): Boolean = entry.lock.withLock {
        val session = entry.session ?: return false
        // 千问AI平台还不支持修改运行时间
        session.config.dialect != SandboxDialect.QWEN && entry.active == 0 &&
            session.expiresAt - now() > (session.config.idleTimeoutSeconds + SHORTEN_THRESHOLD_SECONDS) * 1000L
    }

    private fun entryOf(workspaceId: String) = entries.computeIfAbsent(workspaceId) { Entry() }

    /** 等前一个操作唤醒 sandbox 时也能及时取消 */
    private inline fun <T> ReentrantLock.withLockInterruptibly(block: () -> T): T {
        lockInterruptibly()
        try {
            return block()
        } finally {
            unlock()
        }
    }

    private companion object {
        const val SHORTEN_THRESHOLD_SECONDS = 60
        const val RENEW_RETRY_MS = 5_000L
    }
}
