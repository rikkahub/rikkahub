package me.rerere.rikkahub.ui.pages.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.graphics.shapes.RoundedPolygon
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ChartColumn
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageToVideo
import me.rerere.hugeicons.stroke.InLove
import me.rerere.hugeicons.stroke.LanguageCircle
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.BackupReminderCard
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.UpdateCard
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/** IM 模式的个人页（从首页搜索栏的头像进入）：头像大标题、常用入口磁贴、工具和设置 */
@Composable
fun ProfilePage(vm: ProfileVM = koinViewModel()) {
    val settings = LocalSettings.current
    val navController = LocalNavController.current
    val updateState by vm.updateState.collectAsStateWithLifecycle()
    val onUpdateDisplaySetting = vm::updateDisplaySetting
    val nicknameEditState = useEditState<String> { nickname ->
        onUpdateDisplaySetting { it.copy(userNickname = nickname) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { contentPadding ->
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding + PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "hero") {
            ProfileHero(
                settings = settings,
                onEditNickname = { nicknameEditState.open(settings.displaySetting.userNickname) },
                onUpdateDisplaySetting = onUpdateDisplaySetting,
            )
        }

        // 提醒卡片大多数时候什么都不显示，和磁贴放在同一项里，空着时不会多出一段列表间距
        item(key = "tiles") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!BuildConfig.IS_PLAY_STORE) {
                    UpdateCard(updateState)
                }
                BackupReminderCard(
                    settings = settings,
                    onClick = { navController.navigate(Screen.Backup) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickTile(
                        icon = HugeIcons.TransactionHistory,
                        label = stringResource(R.string.chat_page_history),
                        polygon = MaterialShapes.Cookie4Sided,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = { navController.navigate(Screen.History) },
                        modifier = Modifier.weight(1f),
                    )
                    QuickTile(
                        icon = HugeIcons.InLove,
                        label = stringResource(R.string.favorite_page_title),
                        polygon = MaterialShapes.Clover4Leaf,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        onClick = { navController.navigate(Screen.Favorite) },
                        modifier = Modifier.weight(1f),
                    )
                    QuickTile(
                        icon = HugeIcons.ChartColumn,
                        label = stringResource(R.string.stats_page_title),
                        polygon = MaterialShapes.Sunny,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        onClick = { navController.navigate(Screen.Stats) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "tools") {
            CardGroup(title = { Text(stringResource(R.string.profile_page_tools)) }) {
                entry(HugeIcons.ImageToVideo, labelRes = R.string.media_creation_title) {
                    navController.navigate(Screen.MediaCreationSessions)
                }
                entry(HugeIcons.Image02, labelRes = R.string.chat_page_menu_image_generation) {
                    navController.navigate(Screen.ImageGen)
                }
                entry(HugeIcons.LanguageCircle, labelRes = R.string.chat_page_menu_ai_translator) {
                    navController.navigate(Screen.Translator)
                }
            }
        }

        item(key = "settings") {
            CardGroup {
                entry(HugeIcons.Settings03, labelRes = R.string.settings) {
                    navController.navigate(Screen.Setting)
                }
            }
        }
    }

    }

    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AlertDialog(
            onDismissRequest = { nicknameEditState.dismiss() },
            title = { Text(stringResource(R.string.chat_page_edit_nickname)) },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) },
                )
            },
            confirmButton = {
                TextButton(onClick = { nicknameEditState.confirm() }) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { nicknameEditState.dismiss() }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            },
        )
    }
}

@Composable
private fun ProfileHero(
    settings: Settings,
    onEditNickname: () -> Unit,
    onUpdateDisplaySetting: ((DisplaySetting) -> DisplaySetting) -> Unit,
) {
    val nickname = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) }
    val avatarShape = MaterialShapes.Cookie12Sided.toShape()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        UIAvatar(
            name = nickname,
            value = settings.displaySetting.userAvatar,
            shape = avatarShape,
            onUpdate = { avatar -> onUpdateDisplaySetting { it.copy(userAvatar = avatar) } },
            modifier = Modifier.size(128.dp),
        )
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onEditNickname)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = nickname,
                style = MaterialTheme.typography.displaySmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = HugeIcons.PencilEdit01,
                contentDescription = stringResource(R.string.chat_page_edit_nickname),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Greeting(
            style = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
        )
    }
}

// 常用入口磁贴：形状图标 + 文字，按下时圆角收紧
@Composable
private fun QuickTile(
    icon: ImageVector,
    label: String,
    polygon: RoundedPolygon,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed) 12.dp else 28.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )
    val iconShape = polygon.toShape()

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(corner),
        color = MaterialTheme.colorScheme.surfaceBright,
        interactionSource = interactionSource,
    ) {
        Column(
            modifier = Modifier.padding(vertical = 20.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(containerColor, iconShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(24.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun CardGroupScope.entry(icon: ImageVector, labelRes: Int, onClick: () -> Unit) = item(
    onClick = onClick,
    leadingContent = { CardGroupIcon(icon) },
    headlineContent = { Text(stringResource(labelRes)) },
)
