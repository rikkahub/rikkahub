package me.rerere.rikkahub.ui.pages.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Edit03
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.utils.plus

// 每个助手按 ID 固定分到一种形状，同一个助手在哪里看到都是同一个形状
private val AssistantShapes = listOf(
    MaterialShapes.Cookie9Sided,
    MaterialShapes.Clover4Leaf,
    MaterialShapes.Sunny,
    MaterialShapes.Cookie7Sided,
    MaterialShapes.Flower,
    MaterialShapes.Puffy,
    MaterialShapes.SoftBurst,
    MaterialShapes.Gem,
)

internal fun Assistant.expressiveShape() = AssistantShapes[(id.hashCode() and Int.MAX_VALUE) % AssistantShapes.size]

/** 助手 tab：卡片网格，点一下用这个助手开新会话 */
@Composable
fun AssistantsTab(
    settings: Settings,
    gridState: LazyGridState,
    contentPadding: PaddingValues,
    onStartChat: (Assistant) -> Unit,
    onEdit: (Assistant) -> Unit,
) {
    // 存 tag 的字符串形式，rememberSaveable 才能直接保存
    var selectedTagIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // 编辑助手时没人用的标签会被删掉，去掉已不存在的选中项，否则网格为空且可能没有筛选栏来取消
    LaunchedEffect(settings.assistantTags) {
        val validIds = settings.assistantTags.map { it.id.toString() }.toSet()
        if (selectedTagIds.any { it !in validIds }) selectedTagIds = selectedTagIds.filter { it in validIds }
    }
    val assistants = remember(settings.assistants, selectedTagIds) {
        settings.assistants.filterByTags(selectedTagIds)
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 156.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding + PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (settings.assistantTags.isNotEmpty()) {
            item(key = "tags", span = { GridItemSpan(maxLineSpan) }, contentType = "tags") {
                AssistantTagFilter(
                    settings = settings,
                    selectedTagIds = selectedTagIds,
                    onChange = { selectedTagIds = it },
                    contentPadding = PaddingValues(bottom = 8.dp),
                )
            }
        }

        items(assistants, key = { it.id }) { assistant ->
            AssistantCard(
                assistant = assistant,
                settings = settings,
                onClick = { onStartChat(assistant) },
                onEdit = { onEdit(assistant) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

/** 按标签筛选助手，[tagIds] 为空时不筛选 */
internal fun List<Assistant>.filterByTags(tagIds: List<String>): List<Assistant> =
    if (tagIds.isEmpty()) this else filter { assistant -> assistant.tags.any { it.toString() in tagIds } }

/** 助手标签筛选条：可多选，选中时按钮从胶囊变成圆角方形 */
@Composable
internal fun AssistantTagFilter(
    settings: Settings,
    selectedTagIds: List<String>,
    onChange: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = contentPadding,
    ) {
        items(settings.assistantTags, key = { it.id }) { tag ->
            val id = tag.id.toString()
            ToggleButton(
                checked = id in selectedTagIds,
                onCheckedChange = { checked ->
                    onChange(if (checked) selectedTagIds + id else selectedTagIds - id)
                },
            ) {
                Text(tag.name)
            }
        }
    }
}

@Composable
private fun AssistantCard(
    assistant: Assistant,
    settings: Settings,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }
    // 助手没单独指定模型时跟随全局聊天模型
    val model = settings.findModelById(assistant.chatModelId ?: settings.chatModelId)
    val avatarShape = assistant.expressiveShape().toShape()

    // 按下时圆角收紧，松手弹回
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed) 16.dp else 32.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(corner),
        color = MaterialTheme.colorScheme.surfaceContainer,
        interactionSource = interactionSource,
    ) {
        Box {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                UIAvatar(
                    name = name,
                    value = assistant.avatar,
                    shape = avatarShape,
                    onClick = onClick,
                    modifier = Modifier.size(88.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                if (model != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            FilledTonalIconButton(
                onClick = onEdit,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(36.dp),
            ) {
                Icon(HugeIcons.Edit03, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}
