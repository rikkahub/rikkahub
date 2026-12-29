package me.rerere.workspace.sandbox

import me.rerere.workspace.WorkspaceBackend
import me.rerere.workspace.WorkspaceCommandResult
import me.rerere.workspace.WorkspaceConfig
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspacePathExistsException
import me.rerere.workspace.WorkspaceStorageArea
import me.rerere.workspace.child
import me.rerere.workspace.fileName
import me.rerere.workspace.normalizeAbsolute
import me.rerere.workspace.parentPath
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * 云 sandbox 里的工作区。
 *
 * 存储区映射: [WorkspaceStorageArea.FILES] 为工作目录, [WorkspaceStorageArea.LINUX] 为根目录。
 */
class SandboxWorkspaceBackend(
    private val sessions: SandboxSessions,
    private val id: String,
    private val config: SandboxConnectionConfig,
    private val workspaceConfig: WorkspaceConfig = WorkspaceConfig(),
) : WorkspaceBackend {
    override val layout = layoutOf(config.workspaceDir)

    private val workspaceDir = layout.workspaceDir

    // E2B 协议约定用 bash 执行命令, 不需要连接就能确定
    override fun shell(): String = SHELL

    override fun listFiles(area: WorkspaceStorageArea, path: String): List<WorkspaceFileEntry> {
        val dir = resolve(area, path)
        // 还没有 sandbox 就没有文件, 不必为了浏览而创建
        if (!sessions.exists(id)) return emptyList()
        val entries = try {
            use { it.list(dir) }
        } catch (e: EnvdNotFoundException) {
            // 工作目录在首次写入或执行命令时才创建
            if (dir == workspaceDir) return emptyList()
            throw notFound(path)
        }
        return entries
            .map { it.toEntry(relativePath(area, dir.child(it.name))) }
            .sortedWith(compareBy<WorkspaceFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .take(workspaceConfig.maxListEntries)
    }

    override fun readText(path: String): String {
        val file = resolve(WorkspaceStorageArea.FILES, path)
        return use { envd ->
            val size = envd.requireFile(file, path).size
            require(size <= workspaceConfig.maxReadBytes) { "File is too large to read: $size bytes" }
            ByteArrayOutputStream().also { envd.download(file, it) }.toString(Charsets.UTF_8.name())
        }
    }

    override fun writeText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= workspaceConfig.maxWriteBytes) {
            "Content is too large to write: ${bytes.size} bytes"
        }
        val file = resolve(WorkspaceStorageArea.FILES, path)
        return write(file, bytes, overwrite, path, relativePath(WorkspaceStorageArea.FILES, file))
    }

    override fun importFile(
        area: WorkspaceStorageArea,
        destinationPath: String,
        fileName: String,
        inputStream: InputStream,
    ): WorkspaceFileEntry {
        val targetPath = if (destinationPath.isBlank()) fileName else "$destinationPath/$fileName"
        val file = resolve(area, targetPath)
        return inputStream.use { input ->
            use(TRANSFER_TIMEOUT_MS) { envd ->
                val target = envd.resolveConflict(file)
                try {
                    envd.upload(target, StreamBody(input))
                } catch (e: SandboxException) {
                    // 输入流已经读过一部分, 不能重新连接后再传一次
                    throw if (e.mayBePaused()) SandboxException(e.message.orEmpty(), e) else e
                }
                envd.stat(target).toEntry(relativePath(area, target))
            }
        }
    }

    override fun createDirectory(area: WorkspaceStorageArea, path: String): WorkspaceFileEntry {
        val dir = resolve(area, path)
        return use { envd ->
            if (envd.statOrNull(dir) != null) throw WorkspacePathExistsException(path)
            envd.makeDir(dir)
            envd.stat(dir).toEntry(relativePath(area, dir))
        }
    }

    override fun fileSize(area: WorkspaceStorageArea, path: String): Long {
        val file = resolve(area, path)
        return use { it.requireFile(file, path).size }
    }

    override fun exportFile(area: WorkspaceStorageArea, path: String, outputStream: OutputStream) =
        export(resolve(area, path), path, outputStream)

    override fun deleteFile(area: WorkspaceStorageArea, path: String, recursive: Boolean): Boolean {
        require(path.isNotBlank() && path != ".") { "Refusing to delete workspace root" }
        val target = resolve(area, path)
        require(target != areaRoot(area)) { "Refusing to delete workspace root" }
        return use { envd ->
            val entry = envd.statOrNull(target) ?: return@use false
            require(!entry.isDirectory || recursive) { "Directory delete requires recursive = true" }
            envd.remove(target)
            true
        }
    }

    override fun absoluteFileSize(path: String): Long {
        val file = normalizeAbsolute(path)
        return use { it.requireFile(file, path).size }
    }

    override fun exportAbsoluteFile(path: String, outputStream: OutputStream) =
        export(normalizeAbsolute(path), path, outputStream)

    override fun writeAbsoluteText(path: String, text: String, overwrite: Boolean): WorkspaceFileEntry {
        val file = normalizeAbsolute(path)
        return write(file, text.toByteArray(Charsets.UTF_8), overwrite, path, file)
    }

    override fun localFile(area: WorkspaceStorageArea, path: String): File? = null

    override fun localAbsoluteFile(path: String): File? = null

    override fun executeCommand(
        command: String,
        cwd: String,
        timeoutMillis: Long,
        stdin: ByteArray?,
    ): WorkspaceCommandResult {
        val workingDir = normalizeAbsolute(layout.absolutePath(WorkspaceStorageArea.FILES, cwd))
        val script = "mkdir -p -- \"\$1\" && cd -- \"\$2\" && eval \"\$3\""
        val args = listOf(SHELL, "-l", "-c", script, "rikkahub", workspaceDir, workingDir, command)
        return use(timeoutMillis) { it.exec(args, timeoutMillis, stdin) }
    }

    /** 打开交互式终端, 还没有 sandbox 时会创建 */
    fun openShell(columns: Int, rows: Int): SandboxShell {
        val script = "mkdir -p -- \"\$1\" && cd -- \"\$1\"; exec \"\$0\" -i -l"
        return SandboxShell.open(sessions, id, config, listOf(SHELL, "-c", script, SHELL, workspaceDir), columns, rows)
    }

    /** 先传到临时文件再在 sandbox 内覆盖: 上传中断不会留下残缺的目标文件, 也保留原有的权限和软链 */
    private fun write(
        file: String,
        bytes: ByteArray,
        overwrite: Boolean,
        displayPath: String,
        entryPath: String,
    ): WorkspaceFileEntry = use { envd ->
        val temp = "/tmp/.rikkahub-${UUID.randomUUID()}"
        envd.upload(temp, bytes.toRequestBody())
        val script = """
            if [ "$3" != true ] && [ -e "$2" ]; then code=$EXISTS_EXIT_CODE
            else mkdir -p -- "$4" && cat -- "$1" > "$2"; code=$?; fi
            rm -f -- "$1"; exit ${'$'}code
        """.trimIndent()
        val result = envd.exec(
            listOf("/bin/sh", "-c", script, "sh", temp, file, overwrite.toString(), file.parentPath()),
            DEFAULT_TIMEOUT_MS,
        )
        require(result.exitCode != EXISTS_EXIT_CODE) { "File already exists: $displayPath" }
        if (result.timedOut) throw SandboxException("Timed out writing $displayPath")
        if (result.exitCode != 0) throw SandboxException("Failed to write $displayPath: ${result.stderr.trim()}")
        WorkspaceFileEntry(
            path = entryPath,
            name = file.fileName(),
            isDirectory = false,
            sizeBytes = bytes.size.toLong(),
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun export(file: String, displayPath: String, outputStream: OutputStream) {
        outputStream.use { output ->
            use(TRANSFER_TIMEOUT_MS) { envd ->
                envd.requireFile(file, displayPath)
                envd.download(file, output)
            }
        }
    }

    private fun <T> use(operationMillis: Long = DEFAULT_TIMEOUT_MS, block: (E2bEnvd) -> T): T =
        sessions.use(id, config, operationMillis, block = block)

    private fun E2bEnvd.statOrNull(path: String): EnvdEntry? = try {
        stat(path)
    } catch (_: EnvdNotFoundException) {
        null
    }

    private fun E2bEnvd.requireFile(path: String, displayPath: String): EnvdEntry {
        val entry = statOrNull(path) ?: throw IllegalArgumentException("File does not exist: $displayPath")
        require(!entry.isDirectory) { "Path is not a file: $displayPath" }
        return entry
    }

    private fun E2bEnvd.resolveConflict(path: String): String {
        if (statOrNull(path) == null) return path
        val name = path.fileName()
        val stem = name.substringBeforeLast('.', name)
        val ext = if (stem == name) "" else name.substring(stem.length)
        return generateSequence(1) { it + 1 }
            .map { path.parentPath().child("$stem ($it)$ext") }
            .first { statOrNull(it) == null }
    }

    private fun notFound(path: String) = IllegalArgumentException("Path does not exist: $path")

    private fun areaRoot(area: WorkspaceStorageArea): String = when (area) {
        WorkspaceStorageArea.FILES -> workspaceDir
        WorkspaceStorageArea.LINUX -> "/"
    }

    private fun resolve(area: WorkspaceStorageArea, path: String): String {
        val root = areaRoot(area)
        val relative = path.replace('\\', '/').trim().trimStart('/')
        val resolved = normalizeAbsolute(if (relative.isEmpty()) root else "$root/$relative")
        require(root == "/" || resolved == root || resolved.startsWith("$root/")) {
            "Path escapes workspace root: $path"
        }
        return resolved
    }

    private fun relativePath(area: WorkspaceStorageArea, path: String): String =
        path.removePrefix(areaRoot(area)).trimStart('/')

    private fun EnvdEntry.toEntry(path: String) = WorkspaceFileEntry(
        path = path,
        name = name,
        isDirectory = isDirectory,
        sizeBytes = if (isDirectory) 0L else size,
        updatedAt = modifiedAt,
    )

    private class StreamBody(private val input: InputStream) : RequestBody() {
        override fun contentType() = null

        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            sink.writeAll(input.source())
        }
    }

    companion object {
        private const val SHELL = "/bin/bash"
        private const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val TRANSFER_TIMEOUT_MS = 5 * 60_000L
        private const val EXISTS_EXIT_CODE = 73

        /** 不需要连接即可得到的目录约定, 供界面展示路径使用 */
        fun layoutOf(workspaceDir: String): WorkspaceLayout {
            val dir = normalizeAbsolute(workspaceDir)
            return WorkspaceLayout(workspaceDir = dir, writableRoots = listOf(dir, "/tmp"))
        }
    }
}
