package me.rerere.workspace.sandbox

import me.rerere.workspace.RemoteShell
import okio.Buffer
import okio.Pipe
import okio.buffer
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue

/**
 * sandbox 里带 PTY 的交互式 shell, 供终端使用。
 *
 * 有输入或输出时会给 sandbox 续期, 闲置后照常暂停。暂停或断网会断开连接, 但 shell 还在 sandbox 里,
 * 所以不结束终端, 等用户按键后再唤醒 sandbox 接回, 避免开着终端一直计费。
 */
class SandboxShell private constructor(
    private val sessions: SandboxSessions,
    private val workspaceId: String,
    private val config: SandboxConnectionConfig,
    private val sandboxId: String,
    private val pid: Int,
    private var columns: Int,
    private var rows: Int,
) : RemoteShell {
    private val output = Pipe(OUTPUT_BUFFER_BYTES)

    /** 每次发送要等一个来回, 先排队再合并发送; 终端在主线程写入, 不能让它等 */
    private val input = LinkedBlockingQueue<ByteArray>()

    private val exit = CompletableFuture<Int?>()

    /** 断开期间为 null */
    private var pty: E2bEnvd.Pty? = null

    @Volatile
    override var lostReason: String? = null
        private set

    override val inputStream: InputStream = output.source.buffer().inputStream()

    override val outputStream: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > 0) input.put(b.copyOfRange(off, off + len))
        }
    }

    override fun resize(columns: Int, rows: Int) {
        val pty = synchronized(this) {
            this.columns = columns
            this.rows = rows
            pty
        }
        pty?.resize(columns, rows)
    }

    override fun waitFor(): Int? = exit.get()

    /** 终止 shell。已经断开时不为此唤醒 sandbox, shell 会留到 sandbox 重置 */
    override fun close() {
        val pty = synchronized(this) {
            finish(null)
            pty.also { pty = null }
        }
        output.cancel()
        pty?.kill()
    }

    private fun finish(exitCode: Int?, reason: String? = null) {
        if (exit.isDone) return
        lostReason = reason
        exit.complete(exitCode)
        // 唤醒等待输入的线程, 让它结束
        input.put(ByteArray(0))
    }

    private fun attach(opened: E2bEnvd.Pty) {
        val closed = synchronized(this) {
            if (!exit.isDone) pty = opened
            exit.isDone
        }
        if (closed) {
            opened.kill()
            return
        }
        daemon("sandbox-shell-output") {
            try {
                val exitCode = opened.readOutput {
                    sessions.keepAlive(workspaceId, sandboxId)
                    print(it)
                }
                synchronized(this) {
                    pty = null
                    // 被信号结束时为负数
                    finish(exitCode.takeIf { it >= 0 })
                }
                output.sink.close()
            } catch (_: Exception) {
                val lost = synchronized(this) {
                    pty = null
                    !exit.isDone
                }
                if (lost) notice("Disconnected from the sandbox. Press any key to reconnect")
            }
        }
    }

    private fun sendInput() {
        while (true) {
            val first = input.take()
            if (exit.isDone) return
            val pty = synchronized(this) { pty }
            if (pty == null) {
                // 这次按键只用来重连, 不发给 shell
                input.clear()
                reconnect()
                continue
            }
            val chunk = Buffer().write(first)
            while (chunk.size < INPUT_CHUNK_BYTES) chunk.write(input.poll() ?: break)
            try {
                pty.write(chunk.readByteArray())
                sessions.keepAlive(workspaceId, sandboxId)
            } catch (_: EnvdNotFoundException) {
                // shell 刚退出, 由读取输出的线程处理
            } catch (_: Exception) {
                // 不重发, 可能已经送达
                pty.disconnect()
            }
        }
    }

    private fun reconnect() {
        notice("Reconnecting...")
        try {
            val opened = sessions.use(workspaceId, config, OPEN_TIMEOUT_MS, sandboxId) { it.connectPty(pid) }
            attach(opened)
            val (columns, rows) = synchronized(this) { columns to rows }
            // 尺寸变化才会让全屏程序重绘
            runCatching { opened.resize(columns, (rows - 1).coerceAtLeast(1)) }
            runCatching { opened.resize(columns, rows) }
        } catch (_: SandboxLostException) {
            end("The sandbox no longer exists")
        } catch (_: EnvdNotFoundException) {
            end("The shell is no longer running")
        } catch (e: Exception) {
            input.clear()
            notice("${e.message ?: e}. Press any key to retry")
        }
    }

    private fun end(reason: String) {
        synchronized(this) { finish(null, reason) }
        output.sink.close()
    }

    private fun notice(text: String) {
        // 终端已经关闭时写不进去
        runCatching { print("\r\n[$text]\r\n".toByteArray()) }
    }

    private fun print(bytes: ByteArray) = output.sink.write(Buffer().write(bytes), bytes.size.toLong())

    companion object {
        private const val OUTPUT_BUFFER_BYTES = 64 * 1024L
        private const val INPUT_CHUNK_BYTES = 32 * 1024
        private const val OPEN_TIMEOUT_MS = 30_000L

        internal fun open(
            sessions: SandboxSessions,
            workspaceId: String,
            config: SandboxConnectionConfig,
            args: List<String>,
            columns: Int,
            rows: Int,
        ): SandboxShell = sessions.use(workspaceId, config, OPEN_TIMEOUT_MS) { envd ->
            val pty = envd.startPty(args, columns, rows)
            SandboxShell(sessions, workspaceId, config, envd.sandboxId, pty.pid, columns, rows).also {
                it.attach(pty)
                daemon("sandbox-shell-input", it::sendInput)
            }
        }

        private fun daemon(name: String, block: () -> Unit) {
            Thread({ block() }, name).apply { isDaemon = true }.start()
        }
    }
}
