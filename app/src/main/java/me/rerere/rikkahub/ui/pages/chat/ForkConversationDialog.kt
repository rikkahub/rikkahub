package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Package01
import me.rerere.rikkahub.R

/** 分支点之前压缩过上下文时，选择新会话带多少历史；点选项直接创建 */
@Composable
internal fun ForkConversationDialog(
    onDismiss: () -> Unit,
    onFork: (fromLastCheckpoint: Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.create_fork)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                SegmentedListItem(
                    onClick = { onFork(true) },
                    shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
                    leadingContent = { Icon(HugeIcons.Package01, contentDescription = null) },
                    supportingContent = { Text(stringResource(R.string.chat_page_fork_from_checkpoint_desc)) },
                ) {
                    Text(stringResource(R.string.chat_page_fork_from_checkpoint))
                }
                SegmentedListItem(
                    onClick = { onFork(false) },
                    shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
                    leadingContent = { Icon(HugeIcons.LeftToRightListBullet, contentDescription = null) },
                    supportingContent = { Text(stringResource(R.string.chat_page_fork_full_desc)) },
                ) {
                    Text(stringResource(R.string.chat_page_fork_full))
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
