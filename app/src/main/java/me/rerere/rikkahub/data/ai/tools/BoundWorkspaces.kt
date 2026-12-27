package me.rerere.rikkahub.data.ai.tools

import android.util.Log
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.workspaceIds
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceShellStatus

private const val TAG = "BoundWorkspaces"

data class BoundWorkspace(
    val entity: WorkspaceEntity,
    val layout: WorkspaceLayout,
    /** 只有主工作区可以设置 */
    val cwd: String? = null,
) {
    val id: String get() = entity.id

    /**
     * 模型用来指代这个工作区的标识。带上 ID 是因为名称在改名或删除后可以被别的工作区使用，
     * 只用名称的话，历史消息和等待审批的调用会落到另一台机器上。
     */
    val label: String get() = "${entity.name}#${entity.id.take(LABEL_ID_LENGTH)}"
}

private const val LABEL_ID_LENGTH = 8
private val LABEL_ID_SUFFIX = Regex("#[0-9a-f]{$LABEL_ID_LENGTH}$")

fun workspaceNameOfLabel(label: String): String = label.replace(LABEL_ID_SUFFIX, "")

/** 主工作区在前。工具和系统提示都从这里取，保证两边一致 */
suspend fun WorkspaceRepository.readyWorkspacesOf(assistant: Assistant, workspaceCwd: String?): List<BoundWorkspace> =
    assistant.workspaceIds.mapNotNull { id ->
        val workspace = getById(id.toString()) ?: return@mapNotNull null
        val primary = id == assistant.workspaceId
        if (!primary && !workspace.isRemote()) return@mapNotNull null
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(TAG, "readyWorkspacesOf: skip workspace=$id, status=${workspace.shellStatus}")
            return@mapNotNull null
        }
        val layout = layout(workspace.id) ?: return@mapNotNull null
        BoundWorkspace(entity = workspace, layout = layout, cwd = workspaceCwd.takeIf { primary })
    }
