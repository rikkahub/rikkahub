package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.UIAvatar

/**
 * IM 模式新建会话前选择助手。首页的会话不按助手区分，直接沿用「当前助手」用户看不出会用哪个，所以每次都问一下。
 * 当前助手排在第一个并高亮，其余保持用户排好的顺序。
 */
@Composable
fun NewChatAssistantSheet(
    settings: Settings,
    onSelect: (Assistant) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()
    var selectedTagIds by remember { mutableStateOf(emptyList<String>()) }
    val assistants = remember(settings.assistants, settings.assistantId, selectedTagIds) {
        val (current, others) = settings.assistants
            .filterByTags(selectedTagIds)
            .partition { it.id == settings.assistantId }
        current + others
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Text(
            text = stringResource(R.string.home_page_choose_assistant),
            style = MaterialTheme.typography.titleLargeEmphasized,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
        )
        if (settings.assistantTags.isNotEmpty()) {
            AssistantTagFilter(
                settings = settings,
                selectedTagIds = selectedTagIds,
                onChange = { selectedTagIds = it },
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            itemsIndexed(assistants, key = { _, it -> it.id }) { index, assistant ->
                AssistantOption(
                    assistant = assistant,
                    settings = settings,
                    current = assistant.id == settings.assistantId,
                    index = index,
                    count = assistants.size,
                    onClick = {
                        // 先等弹窗收起再跳转，避免弹窗跟着页面一起消失
                        scope.launch { sheetState.hide() }.invokeOnCompletion { onSelect(assistant) }
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun AssistantOption(
    assistant: Assistant,
    settings: Settings,
    current: Boolean,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }
    // 助手没单独指定模型时跟随全局聊天模型
    val model = settings.findModelById(assistant.chatModelId ?: settings.chatModelId)

    ListItem(
        selected = current,
        onClick = onClick,
        modifier = modifier,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        leadingContent = {
            UIAvatar(
                name = name,
                value = assistant.avatar,
                shape = assistant.expressiveShape().toShape(),
                // 头像自己会吃掉点击，转发给整行
                onClick = onClick,
                modifier = Modifier.size(40.dp),
            )
        },
        supportingContent = model?.let {
            { Text(it.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        trailingContent = if (current) {
            { Icon(HugeIcons.Tick02, contentDescription = null) }
        } else {
            null
        },
    ) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
