package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Codesandbox
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.Pause
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.workspace.sandbox.SandboxStatus

@Composable
internal fun WorkspaceSandboxCard(
    workspace: WorkspaceEntity,
    state: SandboxUiState,
    onPause: () -> Unit,
    onReset: () -> Unit,
    onEdit: () -> Unit,
) {
    val settings = workspace.sandboxSettings()
    var showResetDialog by remember { mutableStateOf(false) }
    CardGroup(title = { Text(stringResource(R.string.workspace_page_type_sandbox)) }) {
        item(
            leadingContent = { CardGroupIcon(HugeIcons.Codesandbox) },
            headlineContent = { Text(stringResource(R.string.workspace_sandbox_status)) },
            supportingContent = {
                Text(
                    text = state.error?.text() ?: state.status.label(),
                    color = if (state.error != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
        )
        item(
            leadingContent = { CardGroupIcon(HugeIcons.Folder01) },
            headlineContent = { Text(stringResource(R.string.workspace_ssh_editor_working_dir)) },
            supportingContent = { Text(settings?.workspaceDir ?: "-") },
        )
        item(
            leadingContent = { CardGroupIcon(HugeIcons.Clock01) },
            headlineContent = { Text(stringResource(R.string.workspace_sandbox_idle)) },
            supportingContent = {
                Text(settings?.let { stringResource(R.string.workspace_sandbox_minutes, it.idleMinutes) } ?: "-")
            },
        )
        if (state.status == SandboxStatus.RUNNING) {
            item(
                onClick = onPause.takeIf { !state.busy },
                leadingContent = { CardGroupIcon(HugeIcons.Pause) },
                headlineContent = { Text(stringResource(R.string.workspace_sandbox_pause)) },
                supportingContent = { Text(stringResource(R.string.workspace_sandbox_pause_desc)) },
            )
        }
        if (workspace.sandboxId != null) {
            item(
                onClick = { showResetDialog = true }.takeIf { !state.busy },
                leadingContent = { CardGroupIcon(HugeIcons.Refresh03) },
                headlineContent = { Text(stringResource(R.string.workspace_sandbox_reset)) },
                supportingContent = { Text(stringResource(R.string.workspace_sandbox_reset_desc)) },
            )
        }
        item(
            onClick = onEdit,
            leadingContent = { CardGroupIcon(HugeIcons.PencilEdit01) },
            headlineContent = { Text(stringResource(R.string.workspace_sandbox_title_edit)) },
            supportingContent = {
                Text(settings?.service?.label() ?: stringResource(R.string.workspace_detail_ssh_config_missing))
            },
        )
    }

    RikkaConfirmDialog(
        show = showResetDialog,
        title = stringResource(R.string.workspace_sandbox_reset),
        confirmText = stringResource(R.string.workspace_sandbox_reset),
        dismissText = stringResource(R.string.common_cancel),
        onConfirm = {
            showResetDialog = false
            onReset()
        },
        onDismiss = { showResetDialog = false },
    ) {
        Text(stringResource(R.string.workspace_sandbox_reset_confirm))
    }
}

@Composable
private fun SandboxStatus?.label(): String = stringResource(
    when (this) {
        null -> R.string.workspace_detail_loading
        SandboxStatus.NONE -> R.string.workspace_sandbox_status_none
        SandboxStatus.RUNNING -> R.string.workspace_sandbox_status_running
        SandboxStatus.PAUSED -> R.string.workspace_sandbox_status_paused
        SandboxStatus.LOST -> R.string.workspace_sandbox_status_lost
    }
)
