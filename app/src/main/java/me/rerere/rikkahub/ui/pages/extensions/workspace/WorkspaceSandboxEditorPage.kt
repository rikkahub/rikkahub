package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.DEFAULT_SANDBOX_DIR
import me.rerere.rikkahub.data.model.SandboxService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

private val IDLE_MINUTES_OPTIONS = listOf(2, 5, 10, 20)

@Composable
fun WorkspaceSandboxEditorPage(id: String?) {
    val navController = LocalNavController.current
    val vm: WorkspaceSandboxEditorVM = koinViewModel(key = "sandbox-editor-$id", parameters = { parametersOf(id) })
    val state by vm.state.collectAsStateWithLifecycle()
    val editable = !state.busy
    val creationEditable = editable && !state.hasSandbox

    LaunchedEffect(state.saved) {
        if (state.saved) navController.popBackStack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (vm.isNew) R.string.workspace_sandbox_title_new else R.string.workspace_sandbox_title_edit
                        )
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = vm::save, enabled = editable) {
                        Icon(HugeIcons.Tick02, contentDescription = stringResource(R.string.workspace_ssh_editor_save))
                    }
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                CardGroup(title = { Text(stringResource(R.string.workspace_ssh_editor_basic)) }) {
                    formItem(headlineContent = { Text(stringResource(R.string.workspace_ssh_editor_name)) }) {
                        OutlinedTextField(
                            enabled = editable,
                            value = state.name,
                            onValueChange = { value -> vm.update { it.copy(name = value) } },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(stringResource(R.string.workspace_page_type_sandbox)) },
                            singleLine = true,
                        )
                    }
                }
            }

            item {
                ServiceSection(state = state, editable = editable, creationEditable = creationEditable, vm = vm)
            }

            item {
                CardGroup(title = { Text(stringResource(R.string.workspace_sandbox_runtime)) }) {
                    formItem(
                        headlineContent = { Text(stringResource(R.string.workspace_sandbox_template)) },
                        supportingContent = { Text(stringResource(R.string.workspace_sandbox_template_desc)) },
                    ) {
                        OutlinedTextField(
                            enabled = creationEditable,
                            value = state.template,
                            onValueChange = { value -> vm.update { it.copy(template = value.trim()) } },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }
                    formItem(
                        headlineContent = { Text(stringResource(R.string.workspace_ssh_editor_working_dir)) },
                        supportingContent = { Text(stringResource(R.string.workspace_sandbox_dir_desc)) },
                    ) {
                        OutlinedTextField(
                            enabled = editable,
                            value = state.workspaceDir,
                            onValueChange = { value -> vm.update { it.copy(workspaceDir = value.trim()) } },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(DEFAULT_SANDBOX_DIR) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }
                }
            }

            item {
                CardGroup(title = { Text(stringResource(R.string.workspace_sandbox_billing)) }) {
                    formItem(
                        headlineContent = { Text(stringResource(R.string.workspace_sandbox_idle)) },
                        supportingContent = { Text(stringResource(R.string.workspace_sandbox_idle_desc)) },
                    ) {
                        ConnectedChoiceButtons(
                            options = IDLE_MINUTES_OPTIONS.filter { it >= state.minIdleMinutes },
                            selected = state.idleMinutes,
                            onSelect = { minutes -> vm.update { it.copy(idleMinutes = minutes) } },
                        ) { minutes, selected ->
                            ConnectedChoiceLabel(
                                text = stringResource(R.string.workspace_sandbox_minutes, minutes),
                                selected = selected,
                            )
                        }
                    }
                    switchItem(
                        checked = state.autoPause,
                        onCheckedChange = { checked -> vm.update { it.copy(autoPause = checked) } },
                        enabled = creationEditable,
                        headlineContent = { Text(stringResource(R.string.workspace_sandbox_auto_pause)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (state.autoPause) {
                                        R.string.workspace_sandbox_auto_pause_on_desc
                                    } else {
                                        R.string.workspace_sandbox_auto_pause_off_desc
                                    }
                                )
                            )
                        },
                    )
                }
            }

            item {
                CardGroup(title = { Text(stringResource(R.string.workspace_sandbox_network)) }) {
                    switchItem(
                        checked = state.publicAccess,
                        onCheckedChange = { checked -> vm.update { it.copy(publicAccess = checked) } },
                        enabled = creationEditable,
                        headlineContent = { Text(stringResource(R.string.workspace_sandbox_public_access)) },
                        supportingContent = { Text(stringResource(R.string.workspace_sandbox_public_access_desc)) },
                    )
                }
            }

            item {
                FilledTonalButton(
                    onClick = vm::testConnection,
                    enabled = editable,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.testing) {
                        LoadingIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                    } else {
                        Icon(
                            imageVector = if (state.verified) HugeIcons.Tick02 else HugeIcons.Connect,
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                    }
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(
                        stringResource(
                            when {
                                state.testing -> R.string.workspace_ssh_editor_connecting
                                state.verified -> R.string.workspace_ssh_editor_connected
                                else -> R.string.workspace_ssh_editor_test
                            }
                        )
                    )
                }
            }
        }
    }

    state.error?.let { error ->
        val canSaveAnyway = state.saveAnywayDraft != null
        AlertDialog(
            onDismissRequest = vm::dismissError,
            title = {
                Text(
                    stringResource(
                        if (canSaveAnyway) {
                            R.string.workspace_ssh_editor_connect_failed
                        } else {
                            R.string.workspace_ssh_editor_error
                        }
                    )
                )
            },
            text = { Text(error.text()) },
            confirmButton = {
                if (canSaveAnyway) {
                    TextButton(onClick = vm::saveAnyway) {
                        Text(stringResource(R.string.workspace_ssh_editor_save_anyway))
                    }
                } else {
                    TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.confirm)) }
                }
            },
            dismissButton = if (canSaveAnyway) {
                { TextButton(onClick = vm::dismissError) { Text(stringResource(R.string.cancel)) } }
            } else {
                null
            },
        )
    }
}

@Composable
private fun ServiceSection(
    state: WorkspaceSandboxEditorState,
    editable: Boolean,
    creationEditable: Boolean,
    vm: WorkspaceSandboxEditorVM,
) {
    CardGroup(title = { Text(stringResource(R.string.workspace_sandbox_service)) }) {
        if (state.hasSandbox) {
            item(
                headlineContent = { Text(state.service.label()) },
                supportingContent = { Text(stringResource(R.string.workspace_sandbox_locked)) },
            )
        } else {
            formItem {
                ConnectedChoiceButtons(
                    options = SandboxService.entries,
                    selected = state.service,
                    onSelect = vm::selectService,
                ) { service, selected ->
                    ConnectedChoiceLabel(text = service.label(), selected = selected)
                }
                when (state.service) {
                    SandboxService.E2B -> Unit
                    SandboxService.QWEN -> SectionHint(stringResource(R.string.workspace_sandbox_qwen_hint))
                    SandboxService.CUSTOM -> SectionHint(stringResource(R.string.workspace_sandbox_custom_hint))
                }
            }
        }
        if (state.service == SandboxService.CUSTOM) {
            formItem(headlineContent = { Text(stringResource(R.string.workspace_sandbox_api_url)) }) {
                OutlinedTextField(
                    enabled = creationEditable,
                    value = state.apiUrl,
                    onValueChange = { value -> vm.update { it.copy(apiUrl = value.trim()) } },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("https://api.example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
            formItem(headlineContent = { Text(stringResource(R.string.workspace_sandbox_domain)) }) {
                OutlinedTextField(
                    enabled = creationEditable,
                    value = state.domain,
                    onValueChange = { value -> vm.update { it.copy(domain = value.trim()) } },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        }
        formItem(headlineContent = { Text(stringResource(R.string.workspace_sandbox_api_key)) }) {
            SecretTextField(
                enabled = editable,
                value = state.apiKey,
                onValueChange = { value -> vm.update { it.copy(apiKey = value.trim()) } },
                placeholder = stringResource(R.string.workspace_ssh_editor_saved_keep).takeIf { state.hasSavedApiKey },
            )
        }
    }
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SandboxService.label(): String = when (this) {
    SandboxService.E2B -> "E2B"
    SandboxService.QWEN -> stringResource(R.string.workspace_sandbox_service_qwen)
    SandboxService.CUSTOM -> stringResource(R.string.workspace_sandbox_service_custom)
}
