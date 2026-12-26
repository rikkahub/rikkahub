package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpStatus
import me.rerere.rikkahub.data.ai.mcp.forTheme
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.extendColors

/** MCP Server 头像，右下角圆点用颜色表示连接状态。服务器没有提供图标或加载失败时显示名称首字母。 */
@Composable
fun McpServerAvatar(
    server: McpServerConfig,
    status: McpStatus,
    modifier: Modifier = Modifier,
) {
    val name = server.commonOptions.name
    val iconSrc = server.commonOptions.serverInfo?.icons?.forTheme(LocalDarkMode.current)?.src
    var loaded by remember(iconSrc) { mutableStateOf(false) }

    Box(modifier = modifier.size(40.dp)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (!loaded) {
                    if (name.isBlank()) {
                        Icon(HugeIcons.McpServer, null)
                    } else {
                        Text(
                            text = name.take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                if (iconSrc != null) {
                    AsyncImage(
                        model = iconSrc,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        onSuccess = { loaded = true },
                        onError = { loaded = false },
                    )
                }
            }
        }
        McpStatusDot(
            status = status,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 3.dp, y = 3.dp),
        )
    }
}

/** 连接状态圆点，外圈描边把它和头像图片隔开。 */
@Composable
private fun McpStatusDot(status: McpStatus, modifier: Modifier = Modifier) {
    val color = when (status) {
        McpStatus.Idle -> MaterialTheme.colorScheme.outline
        McpStatus.Connected -> MaterialTheme.extendColors.green6
        McpStatus.Connecting,
        is McpStatus.Reconnecting,
        McpStatus.Authorizing -> MaterialTheme.extendColors.blue6

        is McpStatus.NeedsAuthorization -> MaterialTheme.extendColors.orange6
        is McpStatus.Error -> MaterialTheme.extendColors.red6
    }
    Box(
        modifier = modifier
            .size(14.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, CircleShape)
            .padding(2.dp)
            .background(color, CircleShape),
    )
}
