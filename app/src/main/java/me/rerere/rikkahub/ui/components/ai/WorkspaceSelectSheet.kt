package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Codesandbox
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.boundWorkspaces
import me.rerere.rikkahub.data.model.withBoundWorkspaces
import me.rerere.rikkahub.ui.pages.extensions.workspace.statusLabel

/** 本地工作区单选, 远程工作区多选 */
@Composable
internal fun WorkspaceSelectSheet(
    assistant: Assistant,
    workspaces: List<WorkspaceEntity>,
    onUpdateAssistant: (Assistant) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (remotes, locals) = workspaces.partition { it.isRemote() }
    val bound = assistant.boundWorkspaces(workspaces)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.workspace_select),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(vertical = 8.dp),
            )

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val showSections = workspaces.distinctBy { it.type }.size > 1
                if (locals.isNotEmpty()) {
                    val boundLocal = bound.find { !it.isRemote() }
                    val selectLocal = { local: WorkspaceEntity? ->
                        if (local != boundLocal) {
                            onUpdateAssistant(
                                assistant.withBoundWorkspaces(listOfNotNull(local) + bound.filter { it.isRemote() })
                            )
                        }
                        if (remotes.isEmpty()) onDismiss()
                    }
                    if (showSections) SectionTitle(stringResource(R.string.workspace_page_type_local))
                    WorkspaceSelectRow(
                        title = stringResource(R.string.workspace_no_binding),
                        selected = boundLocal == null,
                        multiple = false,
                        onClick = { selectLocal(null) },
                    )
                    locals.forEach { workspace ->
                        WorkspaceSelectRow(
                            title = workspace.name,
                            status = workspace.statusLabel(),
                            selected = workspace.id == boundLocal?.id,
                            multiple = false,
                            onClick = { selectLocal(workspace) },
                        )
                    }
                }
                val remoteRow: @Composable (WorkspaceEntity) -> Unit = { workspace ->
                    val selected = bound.any { it.id == workspace.id }
                    WorkspaceSelectRow(
                        title = workspace.name,
                        status = workspace.statusLabel(),
                        selected = selected,
                        multiple = true,
                        onClick = {
                            val updated = if (selected) bound.filter { it.id != workspace.id } else bound + workspace
                            onUpdateAssistant(assistant.withBoundWorkspaces(updated))
                        },
                    )
                }
                val (sandboxes, servers) = remotes.partition { it.isSandbox() }
                if (showSections && servers.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.workspace_page_type_ssh))
                }
                servers.forEach { remoteRow(it) }
                if (showSections && sandboxes.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.workspace_page_type_sandbox))
                }
                sandboxes.forEach { remoteRow(it) }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // 管理工作区
            ListItem(
                leadingContent = {
                    Icon(HugeIcons.Codesandbox, contentDescription = null)
                },
                headlineContent = {
                    Text(stringResource(R.string.workspace_manage))
                },
                trailingContent = {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier
                    .clip(MaterialTheme.shapes.large)
                    .clickable { onManage() },
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun WorkspaceSelectRow(
    title: String,
    selected: Boolean,
    multiple: Boolean,
    onClick: () -> Unit,
    status: String? = null,
) {
    ListItem(
        leadingContent = {
            Icon(HugeIcons.Codesandbox, contentDescription = null)
        },
        headlineContent = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = status?.let {
            {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = {
            // 点击由整行处理
            if (multiple) {
                Switch(checked = selected, onCheckedChange = null)
            } else {
                RadioButton(selected = selected, onClick = null)
            }
        },
        colors = ListItemDefaults.colors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                Color.Transparent
            }
        ),
        modifier = Modifier
            .clip(MaterialTheme.shapes.large)
            .then(
                if (multiple) {
                    Modifier.toggleable(value = selected, role = Role.Switch) { onClick() }
                } else {
                    Modifier.selectable(selected = selected, role = Role.RadioButton) { onClick() }
                }
            ),
    )
}
