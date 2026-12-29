package me.rerere.workspace.sandbox

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.workspace.MAX_OUTPUT_CHARS
import me.rerere.workspace.WorkspaceCommandResult
import me.rerere.workspace.awaitInterruptibly
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class EnvdEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modifiedAt: Long,
)

/** 路径不存在, 由调用方换成带展示路径的提示 */
internal class EnvdNotFoundException(message: String) : SandboxException(message)

/**
 * sandbox 内的 envd 服务: 命令和目录操作走 Connect RPC (JSON 编码), 文件内容走 /files。
 *
 * 命令在独立的进程组里运行: envd 不会因为连接断开而结束进程, 发信号也只作用于单个进程,
 * 超时或取消时按进程组终止才不会留下子进程。
 */
internal class E2bEnvd(http: OkHttpClient, config: SandboxConnectionConfig, private val sandbox: E2bSandbox) {
    // envd 每隔 KEEPALIVE_SECONDS 发一次心跳, 连续收不到说明连接已经断了
    private val http = http.newBuilder().readTimeout(KEEPALIVE_SECONDS * 2 + 20, TimeUnit.SECONDS).build()

    /** 前面加上 "端口-" 就是访问这个端口的地址 */
    private val sandboxHost: String

    private val baseUrl: HttpUrl

    init {
        val scheme = if (config.apiUrl.trim().startsWith("http://", ignoreCase = true)) "http" else "https"
        val domain = sandbox.domain?.takeIf { it.isNotBlank() } ?: config.domain.trim()
        if (domain.isEmpty()) throw SandboxException("Sandbox service did not return the sandbox domain")
        sandboxHost = "${sandbox.sandboxID}.$domain"
        baseUrl = "$scheme://$ENVD_PORT-$sandboxHost".toHttpUrlOrNull() ?: throw SandboxAddressException(domain)
    }

    val sandboxId: String
        get() = sandbox.sandboxID

    // 旧版 envd 没有默认用户, 必须指定
    private val username = LEGACY_USER.takeIf { sandbox.envdVersion.isOlderThan(DEFAULT_USER_VERSION) }

    fun stat(path: String): EnvdEntry =
        rpc("filesystem.Filesystem", "Stat", pathMessage(path)).getValue("entry").jsonObject.toEntry()

    fun list(path: String): List<EnvdEntry> {
        val message = buildJsonObject {
            put("path", path)
            put("depth", 1)
        }
        return rpc("filesystem.Filesystem", "ListDir", message)["entries"]?.jsonArray.orEmpty()
            .map { it.jsonObject.toEntry() }
    }

    fun makeDir(path: String) {
        rpc("filesystem.Filesystem", "MakeDir", pathMessage(path))
    }

    /** 目录会连同内容一起删除 */
    fun remove(path: String) {
        rpc("filesystem.Filesystem", "Remove", pathMessage(path))
    }

    fun download(path: String, output: OutputStream) {
        http.newCall(request(filesUrl(path)).get().build()).executeInterruptibly { response ->
            response.use {
                it.requireSuccess()
                it.body.byteStream().copyTo(output)
            }
        }
    }

    /** 上传并覆盖 [path], 父目录不存在时由 envd 创建 */
    fun upload(path: String, content: RequestBody) {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "file", content)
            .build()
        http.newCall(request(filesUrl(path)).post(body).build()).executeInterruptibly { response ->
            response.use { it.requireSuccess() }
        }
    }

    /** 执行 [args], 超时后终止整个进程组并返回已有的输出 */
    fun exec(args: List<String>, timeoutMillis: Long, stdin: ByteArray? = null): WorkspaceCommandResult {
        val call =
            newStartCall(PROCESS_GROUP_WRAPPER + args, COMMAND_ENVS, timeoutMillis) { put("stdin", stdin != null) }
        val execution = Execution(call, stdin)
        execution.start()
        try {
            execution.awaitStarted()
            val exitCode = try {
                execution.exitCode.get(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                execution.abandon()
                return execution.result(exitCode = -1, timedOut = true)
            }
            return execution.result(exitCode, timedOut = false)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            execution.abandon()
            throw e
        }
    }

    private inner class Execution(private val call: Call, private val stdin: ByteArray?) {
        private val started = CompletableFuture<Int>()
        val exitCode = CompletableFuture<Int>()
        private val stdout = OutputBuffer()
        private val stderr = OutputBuffer()
        private var abandoned = false

        fun start() = daemon("sandbox-exec") {
            try {
                exitCode.complete(call.execute().use(::readEvents))
            } catch (e: Throwable) {
                started.completeExceptionally(e)
                exitCode.completeExceptionally(e)
            }
        }

        fun awaitStarted() {
            try {
                started.get(START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                abandon()
                throw SandboxException("Timed out waiting for the command to start in the sandbox")
            }
        }

        /** 不再等待命令。进程可能还没报告 pid, 这时留着连接, 等收到后再终止 */
        @Synchronized
        fun abandon() {
            abandoned = true
            started.getNow(null)?.let(::killAndDisconnect)
        }

        fun result(exitCode: Int, timedOut: Boolean) = WorkspaceCommandResult(
            exitCode = exitCode,
            stdout = stdout.text(),
            stderr = stderr.text(),
            timedOut = timedOut,
            truncated = stdout.truncated || stderr.truncated,
        )

        private fun readEvents(response: Response): Int {
            response.requireSuccess()
            val source = response.body.source()
            onStarted(source.readStartedPid())
            return source.readUntilExit { data ->
                data["stdout"]?.let { stdout.append(it.jsonPrimitive.decodeBytes()) }
                data["stderr"]?.let { stderr.append(it.jsonPrimitive.decodeBytes()) }
            }
        }

        private fun onStarted(pid: Int) {
            synchronized(this) {
                started.complete(pid)
                if (abandoned) killAndDisconnect(pid)
            }
            // 单独的线程: 命令不读 stdin 时写入会阻塞, 不能影响读取输出
            stdin?.let { daemon("sandbox-stdin") { runCatching { sendStdin(pid, it) } } }
        }

        private fun killAndDisconnect(pid: Int) = daemon("sandbox-kill") {
            runCatching { killGroup(pid) }
            call.cancel()
        }
    }

    /** 启动带 PTY 的进程。之后连接断开时进程继续运行, 可以用 [connectPty] 接回 */
    fun startPty(args: List<String>, columns: Int, rows: Int): Pty {
        val call = newStartCall(args, TERMINAL_ENVS, timeoutMillis = null) {
            putJsonObject("pty") { putSize(columns, rows) }
        }
        return openPty(call, onAbandoned = { it.kill() })
    }

    /** 接回 [pid] 的输出, 断开期间的输出已经丢失; 进程不存在时抛出 [EnvdNotFoundException] */
    fun connectPty(pid: Int): Pty {
        val message = buildJsonObject { putJsonObject("process") { put("pid", pid) } }
        return openPty(newStreamCall("Connect", message, timeoutMillis = null), onAbandoned = { it.disconnect() })
    }

    /** 等到进程启动。超时后不能直接断开, 否则刚启动的进程没人管, 等收到 pid 再交给 [onAbandoned] */
    private fun openPty(call: Call, onAbandoned: (Pty) -> Unit): Pty {
        val opened = CompletableFuture<Pty>()
        daemon("sandbox-pty-open") {
            try {
                val response = call.execute()
                try {
                    response.requireSuccess()
                    val source = response.body.source()
                    opened.complete(Pty(source.readStartedPid(), call, source))
                } catch (e: Throwable) {
                    response.close()
                    throw e
                }
            } catch (e: Throwable) {
                opened.completeExceptionally(e)
            }
        }
        try {
            return opened.get(START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (_: TimeoutException) {
            opened.thenAccept(onAbandoned)
            throw SandboxException("Timed out waiting for the terminal to start in the sandbox")
        }
    }

    /** 一个 PTY 进程的连接, 方法都会走网络 */
    inner class Pty(val pid: Int, private val call: Call, private val source: BufferedSource) {
        private val process = buildJsonObject { put("pid", pid) }

        /** 读取输出直到进程退出, 返回退出码; 连接断开时抛出异常, 进程可能还在运行 */
        fun readOutput(onOutput: (ByteArray) -> Unit): Int = source.use {
            it.readUntilExit { data -> data["pty"]?.let { bytes -> onOutput(bytes.jsonPrimitive.decodeBytes()) } }
        }

        /** 每次调用是单独的请求, 上一次返回后才能发下一次, 否则顺序会乱 */
        fun write(bytes: ByteArray) {
            rpc("process.Process", "SendInput", buildJsonObject {
                put("process", process)
                putJsonObject("input") { put("pty", Base64.getEncoder().encodeToString(bytes)) }
            })
        }

        fun resize(columns: Int, rows: Int) {
            rpc("process.Process", "Update", buildJsonObject {
                put("process", process)
                putJsonObject("pty") { putSize(columns, rows) }
            })
        }

        /** 终止 shell, 前台任务随 PTY 挂断退出 */
        fun kill() {
            try {
                rpc("process.Process", "SendSignal", buildJsonObject {
                    put("process", process)
                    put("signal", "SIGNAL_SIGKILL")
                })
            } finally {
                disconnect()
            }
        }

        fun disconnect() = call.cancel()
    }

    private fun JsonObjectBuilder.putSize(columns: Int, rows: Int) {
        putJsonObject("size") {
            put("cols", columns)
            put("rows", rows)
        }
    }

    private fun sendStdin(pid: Int, stdin: ByteArray) {
        val process = buildJsonObject { put("pid", pid) }
        for (offset in stdin.indices step STDIN_CHUNK_BYTES) {
            val chunk = stdin.copyOfRange(offset, minOf(offset + STDIN_CHUNK_BYTES, stdin.size))
            rpc("process.Process", "SendInput", buildJsonObject {
                put("process", process)
                putJsonObject("input") { put("stdin", Base64.getEncoder().encodeToString(chunk)) }
            })
        }
        rpc("process.Process", "CloseStdin", buildJsonObject { put("process", process) })
    }

    private fun killGroup(pid: Int) {
        // 不能写成 kill -KILL -- -pid: dash 内置的 kill 不认 --
        val script = "kill -KILL \"-\$1\" 2>/dev/null || kill -KILL \"\$1\""
        val args = listOf("/bin/sh", "-c", script, "sh", pid.toString())
        newStartCall(args, COMMAND_ENVS, KILL_TIMEOUT_MS) { put("stdin", false) }
            .execute().use { response -> while (response.body.source().readMessage() != null) Unit }
    }

    private fun newStartCall(
        args: List<String>,
        envs: Map<String, String>,
        timeoutMillis: Long?,
        options: JsonObjectBuilder.() -> Unit,
    ): Call {
        val message = buildJsonObject {
            putJsonObject("process") {
                put("cmd", args.first())
                put("args", JsonArray(args.drop(1).map(::JsonPrimitive)))
                putJsonObject("envs") {
                    envs.forEach { (name, value) -> put(name, value) }
                    // 域名要创建后才知道, 让模型在命令里读取, 用来拼端口的公网地址
                    put("SANDBOX_HOST", sandboxHost)
                }
            }
            options()
        }
        return newStreamCall("Start", message, timeoutMillis, ::OneShotBody)
    }

    /** 返回事件流的请求; [timeoutMillis] 为 null 时不限时, [wrapBody] 可以禁止自动重发 */
    private fun newStreamCall(
        method: String,
        message: JsonObject,
        timeoutMillis: Long?,
        wrapBody: (RequestBody) -> RequestBody = { it },
    ): Call {
        val payload = message.toString().toByteArray()
        val envelope = Buffer().writeByte(0).writeInt(payload.size).write(payload).readByteArray()
        return http.newCall(
            request(rpcUrl("process.Process", method))
                .header("Connect-Protocol-Version", "1")
                .apply {
                    // 超时由客户端处理; 这里多留一点, App 中途被杀时由 envd 兜底结束进程
                    timeoutMillis?.let { header("Connect-Timeout-Ms", (it + SERVER_TIMEOUT_MARGIN_MS).toString()) }
                }
                .header("Keepalive-Ping-Interval", KEEPALIVE_SECONDS.toString())
                // 避免代理攒够一块压缩数据才转发输出
                .header("Accept-Encoding", "identity")
                .post(wrapBody(envelope.toRequestBody(CONNECT_STREAM_MEDIA_TYPE)))
                .build()
        )
    }

    private fun rpc(service: String, method: String, message: JsonObject): JsonObject {
        val request = request(rpcUrl(service, method))
            .header("Connect-Protocol-Version", "1")
            .post(message.toBody())
            .build()
        return http.newCall(request).executeInterruptibly { response ->
            response.use {
                it.requireSuccess()
                SandboxJson.parseToJsonElement(it.body.string()).jsonObject
            }
        }
    }

    private fun pathMessage(path: String) = buildJsonObject { put("path", path) }

    private fun rpcUrl(service: String, method: String): HttpUrl =
        baseUrl.newBuilder().addPathSegment(service).addPathSegment(method).build()

    private fun filesUrl(path: String): HttpUrl =
        baseUrl.newBuilder().addPathSegment("files").addQueryParameter("path", path)
            .apply { username?.let { addQueryParameter("username", it) } }
            .build()

    private fun request(url: HttpUrl) = Request.Builder().url(url).apply {
        sandbox.envdAccessToken?.let { header("X-Access-Token", it) }
        username?.let { header("Authorization", Credentials.basic(it, "")) }
    }

    private fun Response.requireSuccess() {
        if (isSuccessful) return
        redirectError()?.let { throw it }
        val detail = body.string().errorMessage()
        throw when (code) {
            502 -> SandboxUnavailableException("Sandbox is not reachable: $detail")
            404 -> EnvdNotFoundException(detail)
            else -> SandboxRequestException(code, detail)
        }
    }

    /** 事件流总是以进程的 pid 开头 */
    private fun BufferedSource.readStartedPid(): Int {
        while (true) {
            val message = readMessage() ?: throw SandboxException("Sandbox did not start the command")
            val start = message["event"]?.jsonObject?.get("start")?.jsonObject ?: continue
            return start["pid"]?.jsonPrimitive?.intOrNull ?: 0
        }
    }

    /** 读到事件流结束, 返回退出码 */
    private fun BufferedSource.readUntilExit(onData: (JsonObject) -> Unit): Int {
        var exitCode: Int? = null
        while (true) {
            val event = (readMessage() ?: break)["event"]?.jsonObject ?: continue
            event["data"]?.let { onData(it.jsonObject) }
            // proto3 的 JSON 省略零值: 没有 exitCode 就是 0
            event["end"]?.let { exitCode = it.jsonObject["exitCode"]?.jsonPrimitive?.intOrNull ?: 0 }
        }
        return exitCode ?: throw SandboxException("Sandbox closed the connection before the command finished")
    }

    /** 读一帧流式消息; 结束帧返回 null, 其中带错误时抛出 */
    private fun BufferedSource.readMessage(): JsonObject? {
        if (exhausted()) {
            throw SandboxException("Lost the connection to the sandbox. The command may still be running")
        }
        val flags = readByte().toInt()
        val size = readInt()
        if (size !in 0..MAX_MESSAGE_BYTES) throw SandboxException("Unexpected response from the sandbox")
        val message = SandboxJson.parseToJsonElement(readUtf8(size.toLong())).jsonObject
        if (flags and END_STREAM_FLAG == 0) return message
        message["error"]?.jsonObject?.let { error ->
            val code = error.string("code")
            val detail = error.string("message") ?: code
            if (code == "not_found") throw EnvdNotFoundException(detail.orEmpty())
            throw SandboxException("Sandbox command failed: ${detail ?: "unknown error"}")
        }
        return null
    }

    private fun JsonObject.toEntry() = EnvdEntry(
        name = string("name").orEmpty(),
        path = string("path").orEmpty(),
        isDirectory = string("type") == "FILE_TYPE_DIRECTORY",
        size = string("size")?.toLongOrNull() ?: 0L,
        modifiedAt = string("modifiedTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
    )

    private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

    private fun JsonPrimitive.decodeBytes(): ByteArray = Base64.getDecoder().decode(content)

    private companion object {
        const val ENVD_PORT = 49983
        const val LEGACY_USER = "user"
        val DEFAULT_USER_VERSION = listOf(0, 4, 0)
        const val KEEPALIVE_SECONDS = 50L
        const val START_TIMEOUT_SECONDS = 60L
        const val SERVER_TIMEOUT_MARGIN_MS = 15_000L
        const val KILL_TIMEOUT_MS = 10_000L
        const val STDIN_CHUNK_BYTES = 256 * 1024
        const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024
        const val END_STREAM_FLAG = 2
        val CONNECT_STREAM_MEDIA_TYPE = "application/connect+json".toMediaType()

        val COMMAND_ENVS = mapOf("CI" to "true", "NO_COLOR" to "1", "PAGER" to "cat")
        val TERMINAL_ENVS = mapOf("TERM" to "xterm-256color", "LANG" to "C.UTF-8", "LC_ALL" to "C.UTF-8")

        // 换成新的会话和进程组再执行命令, pid 不变。已经是组长时 setsid 会 fork 并立即返回, 不能再用;
        // 精简镜像里可能没有 setsid, 这时只能终止命令本身
        val PROCESS_GROUP_WRAPPER = listOf(
            "/bin/sh",
            "-c",
            "read -r _ _ _ _ pgrp _ < /proc/\$\$/stat; " +
                "if [ \"\$pgrp\" != \"\$\$\" ] && command -v setsid >/dev/null 2>&1; then exec setsid \"\$@\"; fi; " +
                "exec \"\$@\"",
            "sh",
        )

        fun daemon(name: String, block: () -> Unit) {
            Thread({ block() }, name).apply { isDaemon = true }.start()
        }
    }
}

/** 累积输出的原始字节, 最后统一解码, 避免多字节字符被分块切断; 超出上限的部分丢弃 */
private class OutputBuffer {
    private val bytes = ByteArrayOutputStream()
    private var overflow = false

    val truncated: Boolean
        @Synchronized get() = overflow || decoded().length > MAX_OUTPUT_CHARS

    @Synchronized
    fun append(chunk: ByteArray) {
        val accepted = minOf(chunk.size, MAX_BYTES - bytes.size())
        bytes.write(chunk, 0, accepted)
        if (accepted < chunk.size) overflow = true
    }

    @Synchronized
    fun text(): String = decoded().take(MAX_OUTPUT_CHARS)

    private fun decoded() = bytes.toString(Charsets.UTF_8.name())

    private companion object {
        const val MAX_BYTES = MAX_OUTPUT_CHARS * 4
    }
}

/** 版本号为空或无法解析时按新版处理 */
internal fun String.isOlderThan(version: List<Int>): Boolean {
    val parts = trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: return false }
    version.forEachIndexed { index, expected ->
        val actual = parts.getOrElse(index) { 0 }
        if (actual != expected) return actual < expected
    }
    return false
}
