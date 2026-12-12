package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.pages.chat.ConversationListItem
import me.rerere.rikkahub.utils.toLocalString
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.uuid.Uuid

/** 会话 tab：全部会话平铺成 IM 式的行，按置顶 / 日期加小标题 */
@Composable
fun ConversationsTab(
    conversations: LazyPagingItems<ConversationListItem>,
    generatingIds: Set<Uuid>,
    selectedId: String?,
    settings: Settings,
    listState: LazyListState,
    contentPadding: PaddingValues,
    onClick: (Conversation) -> Unit,
    onTogglePinned: (Conversation) -> Unit,
    onRegenerateTitle: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
) {
    // 首次加载完成前不显示空状态，避免一闪而过
    if (conversations.itemCount == 0 && conversations.loadState.refresh is LoadState.NotLoading) {
        EmptyConversations(contentPadding)
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        items(
            count = conversations.itemCount,
            key = conversations.itemKey { item ->
                when (item) {
                    is ConversationListItem.DateHeader -> "date_${item.sortOrder}_${item.date}"
                    is ConversationListItem.PinnedHeader -> "pinned_header"
                    is ConversationListItem.Item -> item.conversation.id.toString()
                }
            },
            contentType = conversations.itemContentType { it::class },
        ) { index ->
            when (val item = conversations[index]) {
                is ConversationListItem.PinnedHeader -> GroupHeader(
                    label = stringResource(R.string.pinned_chats),
                    icon = HugeIcons.Pin,
                    first = index == 0,
                    modifier = Modifier.animateItem(),
                )

                is ConversationListItem.DateHeader -> GroupHeader(
                    label = item.label,
                    first = index == 0,
                    modifier = Modifier.animateItem(),
                )

                is ConversationListItem.Item -> {
                    ConversationRow(
                        conversation = item.conversation,
                        settings = settings,
                        generating = item.conversation.id in generatingIds,
                        selected = item.conversation.id.toString() == selectedId,
                        onClick = { onClick(item.conversation) },
                        onTogglePinned = { onTogglePinned(item.conversation) },
                        onRegenerateTitle = { onRegenerateTitle(item.conversation) },
                        onDelete = { onDelete(item.conversation) },
                        modifier = Modifier.animateItem(),
                    )
                }

                null -> Unit
            }
        }
    }
}

@Composable
private fun GroupHeader(
    label: String,
    first: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Row(
        modifier = modifier.padding(start = 16.dp, top = if (first) 4.dp else 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConversationRow(
    conversation: Conversation,
    settings: Settings,
    generating: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onTogglePinned: () -> Unit,
    onRegenerateTitle: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }
    val assistant = settings.getAssistantById(conversation.assistantId)
    val assistantName = assistant?.name?.ifBlank { null }
        ?: stringResource(R.string.assistant_page_default_assistant)

    Box(modifier = modifier) {
        ListItem(
            selected = selected,
            onClick = onClick,
            onLongClick = { showMenu = true },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent,
                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
            leadingContent = {
                // 正在回复时头像会变成旋转的饼干形状
                UIAvatar(
                    name = assistantName,
                    value = assistant?.avatar ?: Avatar.Dummy,
                    loading = generating,
                    // 头像自己会吃掉点击，转发给整行
                    onClick = onClick,
                    modifier = Modifier.size(48.dp),
                )
            },
            supportingContent = {
                // 「助手名: 最后一条消息」；正在回复时消息换成提示，还没有消息时只显示助手名
                val nameColor = MaterialTheme.colorScheme.onSurface
                val generatingColor = MaterialTheme.colorScheme.primary
                val replyingText = stringResource(R.string.home_page_replying)
                val text = remember(assistantName, conversation.preview, generating, replyingText, nameColor, generatingColor) {
                    buildAnnotatedString {
                        val message = if (generating) replyingText else conversation.preview
                        if (message.isEmpty()) {
                            append(assistantName)
                            return@buildAnnotatedString
                        }
                        withStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.Medium)) {
                            append(assistantName)
                            append(": ")
                        }
                        if (generating) {
                            withStyle(SpanStyle(color = generatingColor)) { append(message) }
                        } else {
                            append(message)
                        }
                    }
                }
                Text(
                    text = text,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Text(
                    // 和分组依据保持一致：按创建时间排序时显示创建时间
                    text = when (settings.displaySetting.conversationSortOrder) {
                        ConversationSortOrder.CREATE_TIME -> conversation.createAt
                        ConversationSortOrder.UPDATE_TIME -> conversation.updateAt
                    }.toConversationTime(conversation.isPinned),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        ) {
            Text(
                text = conversation.title.ifBlank { stringResource(R.string.chat_page_new_message) },
                style = MaterialTheme.typography.titleMedium,
                // 正在回复的会话加粗，相当于 IM 里的未读
                fontWeight = if (generating) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        ConversationMenu(
            expanded = showMenu,
            pinned = conversation.isPinned,
            onDismiss = { showMenu = false },
            onTogglePinned = onTogglePinned,
            onRegenerateTitle = onRegenerateTitle,
            onDelete = onDelete,
        )
    }
}

@Composable
private fun ConversationMenu(
    expanded: Boolean,
    pinned: Boolean,
    onDismiss: () -> Unit,
    onTogglePinned: () -> Unit,
    onRegenerateTitle: () -> Unit,
    onDelete: () -> Unit,
) {
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
            DropdownMenuItem(
                text = { Text(stringResource(if (pinned) R.string.unpin_chat else R.string.pin_chat)) },
                leadingIcon = { Icon(if (pinned) HugeIcons.PinOff else HugeIcons.Pin, null) },
                shape = MenuDefaults.itemShape(index = 0, count = 2).shape,
                onClick = {
                    onDismiss()
                    onTogglePinned()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_regenerate_title)) },
                leadingIcon = { Icon(HugeIcons.Refresh01, null) },
                shape = MenuDefaults.itemShape(index = 1, count = 2).shape,
                onClick = {
                    onDismiss()
                    onRegenerateTitle()
                },
            )
        }
        Spacer(Modifier.height(MenuDefaults.GroupSpacing))
        DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
            val errorColor = MaterialTheme.colorScheme.error
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_delete)) },
                leadingIcon = { Icon(HugeIcons.Delete01, null) },
                shape = MenuDefaults.itemShape(index = 0, count = 1).shape,
                colors = MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor),
                onClick = {
                    onDismiss()
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun EmptyConversations(contentPadding: PaddingValues) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(144.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.BubbleChat,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Text(
                text = stringResource(R.string.chat_page_no_conversations),
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
            Text(
                text = stringResource(R.string.home_page_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// 日期分组里日期已经在标题上了，行尾只显示时间；置顶分组不按日期分，不是今天的显示日期
private fun Instant.toConversationTime(pinned: Boolean): String {
    val dateTime = atZone(ZoneId.systemDefault())
    val date = dateTime.toLocalDate()
    val today = LocalDate.now()
    return if (pinned && date != today) {
        date.toLocalString(includeYear = date.year != today.year)
    } else {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault()).format(dateTime)
    }
}
