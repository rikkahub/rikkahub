package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.toMetadata
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.rikkahub.utils.generateUnifiedDiff
import me.rerere.workspace.WorkspaceCapabilities
import me.rerere.workspace.WorkspaceFileEntry
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceManager
import org.koin.java.KoinJavaComponent.getKoin
import java.io.ByteArrayOutputStream
import kotlin.uuid.Uuid

private const val SHELL_TIMEOUT_MAX_SECONDS = 600L
private const val MAX_READ_FILE_BYTES = 8L * 1024 * 1024

val WorkspaceToolDefaultApprovals: Map<String, Boolean> = mapOf(
    "workspace_read_file" to false,
    "workspace_write_file" to false,
    "workspace_edit_file" to false,
    "workspace_shell" to true,
)

/** 直接写文件的工具, 只在支持 [WorkspaceCapabilities.fileWriteTools] 的工作区提供 */
val WorkspaceFileWriteToolNames: Set<String> = setOf("workspace_write_file", "workspace_edit_file")

fun resolveWorkspaceToolApproval(name: String, overrides: Map<String, Boolean>): Boolean =
    overrides[name] ?: WorkspaceToolDefaultApprovals[name] ?: false

/** 有多个工作区时，工具多一个必填的 workspace 参数，由模型指明在哪个里执行 */
fun createWorkspaceTools(
    workspaces: List<BoundWorkspace>,
    workspaceRepository: WorkspaceRepository,
    conversationId: Uuid? = null,
    backgroundShellManager: BackgroundShellManager? = null,
): List<Tool> {
    if (workspaces.isEmpty()) return emptyList()
    val selectable = workspaces.size > 1
    val all = WorkspaceTargets(workspaces, selectable)
    val writable = WorkspaceTargets(workspaces.filter { it.entity.capabilities().fileWriteTools }, selectable)
    // 后台命令按会话归属, 没有会话时不提供
    val background = backgroundShellManager
        ?.takeIf { workspaces.any { it.entity.capabilities().backgroundShell } }
        ?.let { manager -> conversationId?.let { BackgroundShell(manager, it) } }

    return buildList {
        add(createReadFileTool(all, workspaceRepository))
        if (writable.workspaces.isNotEmpty()) {
            add(createWriteFileTool(writable, workspaceRepository))
            add(createEditFileTool(writable, workspaceRepository))
        }
        add(createShellTool(all, workspaceRepository, background))
        if (background != null) {
            add(createShellOutputTool(background))
            add(createShellKillTool(background))
        }
    }
}

/** [workspaces] 只含当前工具支持的, 所以是否需要指明工作区由 [selectable] 决定, 不能看数量 */
internal class WorkspaceTargets(val workspaces: List<BoundWorkspace>, val selectable: Boolean) {
    private val labels: String get() = workspaces.joinToString { "\"${it.label}\"" }

    /**
     * 标识对不上时报错而不是退回默认工作区:
     * 上下文里可能留有已解绑或改名的工作区, 命令不能因此跑到另一台机器上。
     */
    fun resolve(input: JsonElement): BoundWorkspace {
        val label = input.jsonObject.string("workspace")?.takeIf { it.isNotBlank() }
        if (label == null) {
            if (!selectable) return workspaces.single()
            error("workspace is required. Available workspaces for this tool: $labels")
        }
        return workspaces.find { it.label == label }
            ?: error("Workspace \"$label\" is not available for this tool. Available workspaces: $labels")
    }

    /** 找不到目标工作区的调用执行时必然报错, 不必先让用户审批 */
    fun needsApproval(
        toolName: String,
        input: JsonElement,
        extraCheck: (BoundWorkspace) -> Boolean = { false },
    ): Boolean {
        val workspace = runCatching { resolve(input) }.getOrNull() ?: return false
        return resolveWorkspaceToolApproval(toolName, workspace.entity.toolApprovalOverrides()) || extraCheck(workspace)
    }

    fun required(vararg names: String): List<String> =
        if (selectable) listOf("workspace") + names else names.toList()

    fun putWorkspaceProperty(builder: JsonObjectBuilder) {
        if (!selectable) return
        builder.put("workspace", buildJsonObject {
            put("type", "string")
            put("enum", buildJsonArray { workspaces.forEach { add(it.label) } })
            put(
                "description",
                "Identifier of the workspace to operate in. Workspace directories: " +
                    workspaces.joinToString { "${it.label} = ${it.layout.workspaceDir}" }
            )
        })
    }

    fun putPathProperty(builder: JsonObjectBuilder) {
        builder.put("path", buildJsonObject {
            put("type", "string")
            put(
                "description",
                if (selectable) {
                    "Absolute path inside the selected workspace."
                } else {
                    "Absolute path inside Rootfs. Use ${workspaces.single().layout.workspaceDir} for the workspace files area."
                }
            )
        })
    }

    fun describeFileTool(action: String): String =
        if (selectable) {
            "$action in the workspace selected with the workspace parameter. Paths must be absolute inside that workspace."
        } else {
            "$action using the assistant's bound workspace Rootfs. Paths must be absolute inside Rootfs. " +
                "Use ${workspaces.single().layout.workspaceDir} for the workspace files area."
        }
}

private val IMAGE_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico",
)

private fun String.isImagePath(): Boolean =
    substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

private fun createReadFileTool(
    targets: WorkspaceTargets,
    workspaceRepository: WorkspaceRepository,
) = Tool(
    name = "workspace_read_file",
    description = targets.describeFileTool("Read a file") +
        " Supports UTF-8 text files and image files (png, jpg, jpeg, gif, webp, bmp, svg, heic, heif, avif, ico).",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                targets.putWorkspaceProperty(this)
                targets.putPathProperty(this)
            },
            required = targets.required("path"),
        )
    },
    needsApproval = { targets.needsApproval("workspace_read_file", it) },
    execute = {
        val workspaceId = targets.resolve(it).id
        val path = it.jsonObject.absolutePath("path")
        if (path.isImagePath()) {
            workspaceRepository.readImageInRootfs(workspaceId, path)
        } else {
            val text = workspaceRepository.readTextInRootfs(workspaceId, path)
            listOf(
                UIMessagePart.Text(
                    buildJsonObject {
                        put("path", path)
                        put("text", text)
                    }.toString()
                )
            )
        }
    },
)

private fun createWriteFileTool(
    targets: WorkspaceTargets,
    workspaceRepository: WorkspaceRepository,
) = Tool(
    name = "workspace_write_file",
    description = targets.describeFileTool("Write a UTF-8 text file"),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                targets.putWorkspaceProperty(this)
                targets.putPathProperty(this)
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "UTF-8 text content to write")
                })
                put("overwrite", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Whether to overwrite an existing file. Defaults to true.")
                })
            },
            required = targets.required("path", "text"),
        )
    },
    needsApproval = { input ->
        targets.needsApproval("workspace_write_file", input) { input.pathOutsideWritableRoots(it.layout, "path") }
    },
    execute = {
        val workspaceId = targets.resolve(it).id
        val params = it.jsonObject
        val path = params.absolutePath("path")
        val text = params.string("text") ?: error("text is required")
        val overwrite = params["overwrite"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
        val entry = workspaceRepository.writeAbsoluteText(workspaceId, path, text, overwrite)
        listOf(UIMessagePart.Text(entry.toJson().toString()))
    },
)

private fun createEditFileTool(
    targets: WorkspaceTargets,
    workspaceRepository: WorkspaceRepository,
) = Tool(
    name = "workspace_edit_file",
    description = targets.describeFileTool("Edit a UTF-8 text file") +
        " Provide old_text and new_text. By default old_text must occur exactly once; set replace_all=true to replace every occurrence." +
        " If no exact match is found, whitespace-tolerant line matching is attempted automatically.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                targets.putWorkspaceProperty(this)
                targets.putPathProperty(this)
                put("old_text", buildJsonObject {
                    put("type", "string")
                    put("description", "Exact text to replace")
                })
                put("new_text", buildJsonObject {
                    put("type", "string")
                    put("description", "Replacement text")
                })
                put("replace_all", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Whether to replace every occurrence. Defaults to false.")
                })
            },
            required = targets.required("path", "old_text", "new_text"),
        )
    },
    needsApproval = { input ->
        targets.needsApproval("workspace_edit_file", input) { input.pathOutsideWritableRoots(it.layout, "path") }
    },
    execute = {
        val workspaceId = targets.resolve(it).id
        val params = it.jsonObject
        val path = params.absolutePath("path")
        val oldText = params.string("old_text") ?: error("old_text is required")
        val newText = params.string("new_text") ?: error("new_text is required")
        val replaceAll = params["replace_all"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
        require(oldText.isNotEmpty()) { "old_text must not be empty" }

        val original = workspaceRepository.readTextInRootfs(workspaceId, path)
        // 逐级尝试 exact -> line_trimmed -> block_anchor 替换器, 见 TextReplacers.kt
        val result = try {
            replaceText(original, oldText, newText, replaceAll)
        } catch (e: IllegalArgumentException) {
            error("${e.message} (path: $path)")
        }
        val entry = workspaceRepository.writeAbsoluteText(workspaceId, path, result.updated, overwrite = true)
        val diff = generateUnifiedDiff(original, result.updated, entry.path)
        listOf(
            UIMessagePart.Text(
                text = buildJsonObject {
                    put("path", entry.path)
                    put("replacements", result.replacements)
                    if (result.strategy != ExactReplacer.name) put("matchStrategy", result.strategy)
                    put("sizeBytes", entry.sizeBytes)
                    put("updatedAt", entry.updatedAt)
                }.toString(),
                // diff 存入 metadata 供 UI 渲染 diff view, 不会随工具结果发送给 API
                metadata = diff?.let { d -> DiffMetadata(diff = d).toMetadata() },
            )
        )
    },
)

private class BackgroundShell(val manager: BackgroundShellManager, val conversationId: Uuid)

private val BoundWorkspace.shellCwd: String?
    get() = cwd?.let(layout::relativeToWorkspace)

private fun createShellTool(
    targets: WorkspaceTargets,
    workspaceRepository: WorkspaceRepository,
    background: BackgroundShell? = null,
) = Tool(
    name = "workspace_shell",
    description = buildString {
        val defaultCwd = targets.workspaces.first().shellCwd
        if (targets.selectable) {
            append("Run a shell command in the workspace selected with the workspace parameter. ")
            append("Use cwd for a path relative to that workspace's directory. ")
        } else {
            append(
                "Run a shell command in the assistant's bound workspace Rootfs. The workspace files area is mounted at ${targets.workspaces.single().layout.workspaceDir}. "
            )
            append("Use cwd for a path relative to the workspace files root. ")
            if (!defaultCwd.isNullOrBlank()) {
                append("Defaults to '$defaultCwd'. ")
            }
        }
        if (background != null) {
            append(
                "Set run_in_background for long-running commands such as dev servers, watchers or long builds; " +
                    "processes left running with `&` are killed when the command returns. "
            )
        }
        if (!targets.selectable) append("Requires Rootfs to be installed and ready.")
    }.trim(),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                targets.putWorkspaceProperty(this)
                put("command", buildJsonObject {
                    put("type", "string")
                    put("description", "Shell command to run")
                })
                put("description", buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        "Clear, concise description of what this command does in active voice, usually 5-10 words, " +
                            "written in the user's language. It is shown to the user in place of the raw command."
                    )
                })
                put("cwd", buildJsonObject {
                    val defaultCwd = targets.workspaces.first().shellCwd
                    put("type", "string")
                    put(
                        "description",
                        when {
                            targets.selectable ->
                                "Working directory relative to the selected workspace's directory. " +
                                    "Defaults to that workspace's current working directory."

                            !defaultCwd.isNullOrBlank() ->
                                "Working directory relative to the workspace files root. Defaults to '$defaultCwd'."

                            else -> "Working directory relative to the workspace files root. Defaults to root."
                        }
                    )
                })
                put("timeout", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        buildString {
                            append("Command timeout in seconds. Defaults to 30, max $SHELL_TIMEOUT_MAX_SECONDS.")
                            if (background != null) append(" Ignored when running in the background.")
                        }
                    )
                })
                if (background != null) {
                    put("run_in_background", buildJsonObject {
                        put("type", "boolean")
                        put(
                            "description",
                            "Start the command in the background and return a task id immediately instead of waiting for it. " +
                                "You will be notified with its exit code and the last lines of its output when it finishes, so do not poll it. " +
                                "Use workspace_shell_output to check on it earlier and workspace_shell_kill to stop it. Defaults to false." +
                                if (targets.selectable) {
                                    " Only supported in: ${targets.workspaces.filter { it.entity.capabilities().backgroundShell }.joinToString { it.label }}."
                                } else {
                                    ""
                                }
                        )
                    })
                }
            },
            required = targets.required("command"),
        )
    },
    needsApproval = { targets.needsApproval("workspace_shell", it) },
    execute = {
        val params = it.jsonObject
        val workspace = targets.resolve(it)
        val command = params.string("command") ?: error("command is required")
        val cwd = workspace.layout.relativeToWorkspace(params.string("cwd") ?: workspace.shellCwd.orEmpty())
        val runInBackground = params.string("run_in_background")?.toBooleanStrictOrNull() ?: false
        val output = if (runInBackground && background != null) {
            require(workspace.entity.capabilities().backgroundShell) {
                "run_in_background is not supported in workspace \"${workspace.label}\""
            }
            background.manager.start(background.conversationId, workspace.id, command, cwd).toJson()
        } else {
            val timeoutMillis = params.string("timeout")?.toLongOrNull()
                ?.coerceIn(1L, SHELL_TIMEOUT_MAX_SECONDS)
                ?.times(1_000L)
                ?: WorkspaceManager.DEFAULT_COMMAND_TIMEOUT_MS
            val result = workspaceRepository.executeCommand(workspace.id, command, cwd, timeoutMillis)
            buildJsonObject {
                put("exitCode", result.exitCode)
                put("stdout", result.stdout)
                put("stderr", result.stderr)
                put("timedOut", result.timedOut)
                if (result.truncated) put("truncated", true)
            }
        }
        listOf(UIMessagePart.Text(output.toString()))
    },
)

private fun createShellOutputTool(background: BackgroundShell) = Tool(
    name = "workspace_shell_output",
    description = """
        Read the output of a background command started by workspace_shell with run_in_background.
        Returns the combined stdout and stderr produced since the previous read, the command status,
        and the exit code once it has finished. You are notified automatically when a background command
        finishes, so only use this when you need its output before then, such as checking that a server started.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("task_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Task id returned by workspace_shell")
                })
                put("wait", buildJsonObject {
                    put("type", "integer")
                    put(
                        "description",
                        "Seconds to wait for the command to finish before returning. Defaults to 0 (return immediately), max $SHELL_TIMEOUT_MAX_SECONDS."
                    )
                })
            },
            required = listOf("task_id"),
        )
    },
    execute = {
        val params = it.jsonObject
        val taskId = params.string("task_id") ?: error("task_id is required")
        val waitMillis = (params.string("wait")?.toLongOrNull() ?: 0L)
            .coerceIn(0L, SHELL_TIMEOUT_MAX_SECONDS) * 1_000L
        val result = background.manager.readOutput(background.conversationId, taskId, waitMillis)
        listOf(
            UIMessagePart.Text(
                result.task.toJson {
                    put("output", result.output)
                    if (result.skippedBytes > 0) {
                        put("skippedBytes", result.skippedBytes)
                        put("note", "Earlier output was omitted. The full log is at ${result.task.logPath}.")
                    }
                }.toString()
            )
        )
    },
)

private fun createShellKillTool(background: BackgroundShell) = Tool(
    name = "workspace_shell_kill",
    description = "Stop a background command started by workspace_shell with run_in_background, together with every process it started.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("task_id", buildJsonObject {
                    put("type", "string")
                    put("description", "Task id returned by workspace_shell")
                })
            },
            required = listOf("task_id"),
        )
    },
    execute = {
        val taskId = it.jsonObject.string("task_id") ?: error("task_id is required")
        val task = background.manager.kill(background.conversationId, taskId)
        listOf(UIMessagePart.Text(task.toJson().toString()))
    },
)

private fun BackgroundShellTask.toJson(extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("taskId", id)
    put("status", status.name.lowercase())
    exitCode?.let { put("exitCode", it) }
    put("logPath", logPath)
    extra()
}

private fun kotlinx.serialization.json.JsonObject.string(name: String): String? =
    this[name]?.jsonPrimitive?.contentOrNull

private suspend fun WorkspaceRepository.readTextInRootfs(
    workspaceId: String,
    path: String,
): String = readRootfsBuffer(workspaceId, path).toString(Charsets.UTF_8.name())

/**
 * 按环境内绝对路径读入内存。路径映射交给工作区后端, 本地工作区由它统一处理
 * /workspace、bind mount 与 Rootfs 内部路径。
 */
private suspend fun WorkspaceRepository.readRootfsBuffer(
    workspaceId: String,
    path: String,
): ByteArrayOutputStream {
    val size = absoluteFileSize(workspaceId, path)
    require(size <= MAX_READ_FILE_BYTES) {
        "File is too large to read: $path (${size / 1024 / 1024}MB, max ${MAX_READ_FILE_BYTES / 1024 / 1024}MB). Use shell commands like head, tail, or grep to read parts of it."
    }
    return ByteArrayOutputStream(size.toInt()).also { exportAbsoluteFile(workspaceId, path, it) }
}

private suspend fun WorkspaceRepository.readImageInRootfs(
    workspaceId: String,
    path: String,
): List<UIMessagePart> {
    val bytes = readRootfsBuffer(workspaceId, path).toByteArray()

    val filesManager = getKoin().get<FilesManager>()
    val uris = filesManager.createChatFilesByByteArrays(listOf(bytes))
    return listOf(
        UIMessagePart.Image(url = uris.first().toString()),
        UIMessagePart.Text(
            buildJsonObject {
                put("path", path)
                put("description", "Image file read successfully")
            }.toString()
        ),
    )
}

private fun kotlinx.serialization.json.JsonObject.absolutePath(name: String): String {
    val path = string(name)?.replace('\\', '/')?.trim() ?: error("$name is required")
    require(path.isNotBlank()) { "$name is required" }
    require(path.startsWith("/")) { "$name must be an absolute path inside Rootfs" }
    require(!path.contains('\u0000')) { "$name contains invalid character" }
    return path
}

// 免强制审批的可写安全区由工作区后端给出, 本地为工作区文件目录、临时目录和技能目录
private fun kotlinx.serialization.json.JsonElement.pathOutsideWritableRoots(
    layout: WorkspaceLayout,
    name: String,
): Boolean =
    runCatching {
        !layout.isWritable(jsonObject.absolutePath(name))
    }.getOrDefault(true)

private fun WorkspaceFileEntry.toJson() = buildJsonObject {
    put("path", path)
    put("name", name)
    put("isDirectory", isDirectory)
    put("sizeBytes", sizeBytes)
    put("updatedAt", updatedAt)
}
