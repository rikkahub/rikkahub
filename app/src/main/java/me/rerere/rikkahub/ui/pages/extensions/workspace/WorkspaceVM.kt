package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.workspace.RootfsInstallProgress

class WorkspaceVM(
    private val repository: WorkspaceRepository,
    private val terminalSessionManager: WorkspaceTerminalSessionManager,
    private val backgroundShellManager: BackgroundShellManager,
) : ViewModel() {
    val workspaces = repository.listFlow()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun create(name: String) {
        viewModelScope.launch {
            runCatching { repository.create(name) }
        }
    }

    fun rename(workspace: WorkspaceEntity, name: String) {
        viewModelScope.launch {
            runCatching { repository.rename(workspace.id, name) }
        }
    }

    private val _deleteFailure = MutableStateFlow<WorkspaceDeleteFailure?>(null)
    val deleteFailure = _deleteFailure.asStateFlow()

    fun dismissDeleteFailure() {
        _deleteFailure.value = null
    }

    /** [force] 为 true 时不管云沙箱有没有终止成功都删除 */
    fun delete(workspace: WorkspaceEntity, force: Boolean = false) {
        viewModelScope.launch {
            terminalSessionManager.closeWorkspace(workspace.root)
            backgroundShellManager.killWorkspace(workspace.id)
            try {
                repository.delete(workspace.id, force)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 只有终止云沙箱会走到这里, 其余类型保持原来的行为
                if (!workspace.isSandbox() || force) throw error
                _deleteFailure.value = WorkspaceDeleteFailure(
                    workspace = workspace,
                    error = error.toWorkspaceError(R.string.workspace_sandbox_delete_failed),
                )
            }
        }
    }
}

data class WorkspaceDeleteFailure(val workspace: WorkspaceEntity, val error: WorkspaceError)
