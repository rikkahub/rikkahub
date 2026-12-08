package me.rerere.rikkahub.ui.components.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle

/**
 * 以时间线/步骤的形式展示一组思考过程。
 *
 * 适用于承载推理步骤、工具调用步骤，或两者混合的链式内容。组件支持：
 * - 在步骤较多时自动折叠，仅展示最后若干步
 * - 点击顶部控制条展开/收起全部步骤
 * - 通过 [collapsedAdaptiveWidth] 控制折叠态是否保持自适应宽度
 * - 通过 [style] 切换卡片样式和文本样式
 *
 * @param modifier 外层容器的修饰符
 * @param cardColors 卡片配色，仅 [ChainOfThoughtStyle.CARD] 使用
 * @param steps 需要渲染的步骤数据列表
 * @param collapsedVisibleCount 折叠时保留可见的尾部步骤数
 * @param collapsedAdaptiveWidth 是否在折叠态下使用内容自适应宽度（文本样式始终自适应）
 * @param style 展示样式
 * @param collapsedSummary 仅文本样式使用：提供后顶部改为一行可点击的摘要，折叠时整组只剩这一行
 *   （外加 [collapsedVisibleCount] 指定的尾部步骤，可传 0），点开后列出全部步骤
 * @param content 每个步骤的具体 UI，由 [ChainOfThoughtScope] 提供步骤构建能力
 */
@Composable
fun <T> ChainOfThought(
    modifier: Modifier = Modifier,
    cardColors: CardColors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ),
    steps: List<T>,
    collapsedVisibleCount: Int = 2,
    collapsedAdaptiveWidth: Boolean = false,
    style: ChainOfThoughtStyle = ChainOfThoughtStyle.CARD,
    collapsedSummary: (@Composable () -> Unit)? = null,
    content: @Composable ChainOfThoughtScope.(T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val canCollapse = steps.size > collapsedVisibleCount
    val visibleSteps = if (expanded || !canCollapse) {
        steps
    } else {
        steps.takeLast(collapsedVisibleCount)
    }

    val summary = collapsedSummary.takeIf { style == ChainOfThoughtStyle.TEXT }

    val body: @Composable () -> Unit = {
        // 显示展开/折叠按钮（统一在顶部）
        if (summary != null) {
            ChainOfThoughtSummaryHeader(
                expanded = expanded,
                // 所有步骤都已经露在外面（如第一步就在等待审批）时，没有可展开的内容
                onClick = if (canCollapse) {
                    { expanded = !expanded }
                } else {
                    null
                },
                summary = summary,
            )
        } else if (canCollapse) {
            ChainOfThoughtCollapseControl(
                expanded = expanded,
                hiddenCount = steps.size - collapsedVisibleCount,
                fillMaxWidth = style == ChainOfThoughtStyle.TEXT || expanded || !collapsedAdaptiveWidth,
                iconColumnWidth = style.iconColumnWidth,
                onClick = { expanded = !expanded },
            )
        }

        val lineColor = MaterialTheme.colorScheme.outlineVariant
        // 每个步骤只绘制自己的连线分段并在节点处留空，
        // 避免使用离屏合成 + BlendMode.Clear（离屏层过大时部分设备会退化，节点区域被清成黑块）。
        val stepList: @Composable (List<T>) -> Unit = { items ->
            Column {
                items.fastForEachIndexed { index, step ->
                    val isFirst = index == 0
                    val isLast = index == items.lastIndex
                    val scope = remember(isFirst, isLast, lineColor, style) {
                        ChainOfThoughtScopeImpl(
                            isFirst = isFirst,
                            isLast = isLast,
                            lineColor = lineColor,
                            style = style,
                        )
                    }
                    scope.content(step)
                }
            }
        }

        when (style) {
            ChainOfThoughtStyle.CARD -> stepList(visibleSteps)

            // 文本样式：被折叠的步骤带展开/收起动画，始终可见的尾部步骤（如等待审批）跟在后面
            ChainOfThoughtStyle.TEXT -> {
                val hiddenSteps = if (canCollapse) steps.dropLast(collapsedVisibleCount) else emptyList()
                val pinnedSteps = if (canCollapse) steps.takeLast(collapsedVisibleCount) else steps
                AnimatedVisibility(
                    visible = expanded && hiddenSteps.isNotEmpty(),
                    enter = expandVertically(
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        expandFrom = Alignment.Top,
                    ) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        shrinkTowards = Alignment.Top,
                    ) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    stepList(hiddenSteps)
                }
                stepList(pinnedSteps)
            }
        }
    }

    when (style) {
        ChainOfThoughtStyle.CARD -> Card(
            modifier = modifier,
            colors = cardColors,
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .animateContentSize(
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec()
                    ),
            ) {
                body()
            }
        }

        // 文本样式没有容器，步骤直接平铺在消息流里；尺寸变化由各处的 AnimatedVisibility / AnimatedContent 负责
        ChainOfThoughtStyle.TEXT -> Column(modifier = modifier) {
            body()
        }
    }
}

// 图标列宽度，折叠控制条、步骤图标和展开内容的缩进都按它对齐
private val ChainOfThoughtStyle.iconColumnWidth
    get() = when (this) {
        ChainOfThoughtStyle.CARD -> 24.dp
        ChainOfThoughtStyle.TEXT -> 20.dp
    }

/**
 * 文本样式的摘要行：摘要文字 + 紧跟的箭头，整行点击展开/收起整组步骤。
 * [onClick] 为 null 时没有可展开的步骤，不显示箭头也不响应点击。
 */
@Composable
private fun ChainOfThoughtSummaryHeader(
    expanded: Boolean,
    onClick: (() -> Unit)?,
    summary: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp)
            .padding(end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            summary()
        }
        if (onClick != null) {
            RotatingChevron(expanded = expanded)
        }
    }
}

/** 文本样式的箭头：收起时朝右，展开时旋转到朝下 */
@Composable
private fun RotatingChevron(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
    )
    Icon(
        imageVector = HugeIcons.ArrowRight01,
        contentDescription = null,
        modifier = Modifier
            .size(14.dp)
            .rotate(rotation),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ChainOfThoughtCollapseControl(
    expanded: Boolean,
    hiddenCount: Int,
    fillMaxWidth: Boolean,
    iconColumnWidth: Dp,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧：图标区域，和步骤图标对齐
        Box(
            modifier = Modifier.width(iconColumnWidth),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }

        // 右侧：文字区域（8.dp 间距后开始，和步骤 label 对齐）
        Text(
            modifier = Modifier.padding(start = 8.dp),
            text = if (expanded) {
                stringResource(R.string.chain_of_thought_collapse)
            } else {
                stringResource(R.string.chain_of_thought_show_more_steps, hiddenCount)
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * [ChainOfThought] 内部使用的步骤渲染作用域。
 *
 * 通过该作用域可以声明单个步骤的图标、标题、附加信息以及可展开内容，
 * 并复用统一的时间线布局与交互行为。
 */
interface ChainOfThoughtScope {
    /** 当前展示样式，步骤组件据此选择文字样式和颜色，见 [stepLabelTextStyle] 等辅助函数 */
    val style: ChainOfThoughtStyle

    /**
     * 声明一个非受控步骤，由组件内部管理展开/折叠状态。
     *
     * @param icon 步骤图标
     * @param label 步骤标题区域
     * @param extra 标题右侧的附加信息
     * @param onClick 自定义点击行为；设置后优先于展开/折叠逻辑
     * @param collapsedAdaptiveWidth 是否在折叠且内容隐藏时使用自适应宽度
     * @param content 步骤展开后显示的内容；为 `null` 时步骤不可展开
     */
    @Composable
    fun ChainOfThoughtStep(
        icon: (@Composable () -> Unit)? = null,
        label: (@Composable () -> Unit),
        extra: (@Composable () -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        collapsedAdaptiveWidth: Boolean = false,
        content: (@Composable () -> Unit)? = null,
    )

    /**
     * 声明一个受控步骤，由外部传入展开状态。
     *
     * 适合需要与外部状态联动的场景，例如“推理中预览 / 完成后收起”。
     *
     * @param expanded 当前是否处于展开状态
     * @param onExpandedChange 展开状态变化回调
     * @param icon 步骤图标
     * @param label 步骤标题区域
     * @param extra 标题右侧的附加信息
     * @param onClick 自定义点击行为；设置后优先于展开/折叠逻辑
     * @param collapsedAdaptiveWidth 是否在折叠且内容隐藏时使用自适应宽度
     * @param contentVisible 是否展示内容区域，可与 [expanded] 解耦
     * @param content 步骤内容；为 `null` 时步骤不可展开
     */
    @Composable
    fun ControlledChainOfThoughtStep(
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        icon: (@Composable () -> Unit)? = null,
        label: (@Composable () -> Unit),
        extra: (@Composable () -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        collapsedAdaptiveWidth: Boolean = false,
        contentVisible: Boolean = expanded,
        content: (@Composable () -> Unit)? = null,
    )
}

/** 步骤标题的文字样式：卡片样式为加粗的 titleSmall，文本样式为常规字重的 bodyMedium */
val ChainOfThoughtScope.stepLabelTextStyle: TextStyle
    @Composable get() = when (style) {
        ChainOfThoughtStyle.CARD -> MaterialTheme.typography.titleSmall
        ChainOfThoughtStyle.TEXT -> MaterialTheme.typography.bodyMedium
    }

/** 步骤标题的最大行数，文本样式只显示一行 */
val ChainOfThoughtScope.stepLabelMaxLines: Int
    get() = when (style) {
        ChainOfThoughtStyle.CARD -> 2
        ChainOfThoughtStyle.TEXT -> 1
    }

/**
 * 步骤标题及附加信息的颜色。
 *
 * @param failed 步骤是否失败；只有文本样式会显示为红色
 */
@Composable
fun ChainOfThoughtScope.stepLabelColor(failed: Boolean = false): Color = when (style) {
    ChainOfThoughtStyle.CARD -> MaterialTheme.colorScheme.secondary
    ChainOfThoughtStyle.TEXT -> if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 步骤图标的着色。
 *
 * @param cardTint 卡片样式下使用的颜色
 * @param failed 步骤是否失败；只有文本样式会显示为红色
 */
@Composable
fun ChainOfThoughtScope.stepIconTint(
    cardTint: Color = LocalContentColor.current.copy(alpha = 0.7f),
    failed: Boolean = false,
): Color = when (style) {
    ChainOfThoughtStyle.CARD -> cardTint
    ChainOfThoughtStyle.TEXT -> if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 步骤展开内容的底块：文本样式没有卡片衬底，纯文本内容放进浅色圆角块里和正文区分开；
 * 卡片样式直接展示内容。自带底块的内容（代码、diff 等）不需要再包一层。
 */
@Composable
fun ChainOfThoughtScope.StepContentBlock(content: @Composable () -> Unit) {
    when (style) {
        ChainOfThoughtStyle.CARD -> content()
        ChainOfThoughtStyle.TEXT -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            content()
        }
    }
}

private class ChainOfThoughtScopeImpl(
    private val isFirst: Boolean,
    private val isLast: Boolean,
    private val lineColor: Color,
    override val style: ChainOfThoughtStyle,
) : ChainOfThoughtScope {
    @Composable
    override fun ChainOfThoughtStep(
        icon: @Composable (() -> Unit)?,
        label: @Composable (() -> Unit),
        extra: @Composable (() -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        content: @Composable (() -> Unit)?
    ) {
        var expanded by remember { mutableStateOf(false) }
        ChainOfThoughtStepContent(
            icon = icon,
            label = label,
            extra = extra,
            onClick = onClick,
            collapsedAdaptiveWidth = collapsedAdaptiveWidth,
            expanded = expanded,
            onExpandedChange = { expanded = it },
            contentVisible = expanded,
            content = content,
        )
    }

    @Composable
    override fun ControlledChainOfThoughtStep(
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        icon: @Composable (() -> Unit)?,
        label: @Composable (() -> Unit),
        extra: @Composable (() -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        contentVisible: Boolean,
        content: @Composable (() -> Unit)?
    ) {
        ChainOfThoughtStepContent(
            icon = icon,
            label = label,
            extra = extra,
            onClick = onClick,
            collapsedAdaptiveWidth = collapsedAdaptiveWidth,
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            contentVisible = contentVisible,
            content = content,
        )
    }

    @Composable
    private fun ChainOfThoughtStepContent(
        icon: @Composable (() -> Unit)?,
        label: @Composable (() -> Unit),
        extra: @Composable (() -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: @Composable (() -> Unit)?
    ) {
        when (style) {
            ChainOfThoughtStyle.CARD -> CardStepContent(
                icon = icon,
                label = label,
                extra = extra,
                onClick = onClick,
                collapsedAdaptiveWidth = collapsedAdaptiveWidth,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                contentVisible = contentVisible,
                content = content,
            )

            ChainOfThoughtStyle.TEXT -> TextStepContent(
                icon = icon,
                label = label,
                extra = extra,
                onClick = onClick,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                contentVisible = contentVisible,
                content = content,
            )
        }
    }

    /** 文本样式：图标 + 文字 + 紧跟在文字后面的箭头，步骤之间不画连线，展开内容左侧带一条竖线 */
    @Composable
    private fun TextStepContent(
        icon: @Composable (() -> Unit)?,
        label: @Composable (() -> Unit),
        extra: @Composable (() -> Unit)?,
        onClick: (() -> Unit)?,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: @Composable (() -> Unit)?
    ) {
        val hasContent = content != null
        val showContent = contentVisible && hasContent
        val iconColumnWidth = style.iconColumnWidth

        Column {
            // 整行可点击；文字不撑满（weight fill = false），箭头仍紧跟在文字后面
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onClick != null) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { onClick() }
                        } else if (hasContent) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { onExpandedChange(!expanded) }
                        } else {
                            Modifier
                        }
                    )
                    .padding(vertical = 4.dp)
                    .padding(end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(iconColumnWidth),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icon != null) {
                        Box(
                            modifier = Modifier.size(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            icon()
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                    }
                }

                // 不撑满，让箭头紧跟在文字后面；文字过长时再收缩
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    label()
                }

                if (extra != null) {
                    extra()
                }

                // onClick 打开详情，箭头始终朝右；可展开的步骤随展开状态旋转
                if (onClick != null || hasContent) {
                    RotatingChevron(expanded = onClick == null && expanded)
                }
            }

            // 展开内容：左侧竖线对齐图标中心，内容与文字对齐
            AnimatedVisibility(
                visible = showContent,
                enter = expandVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    expandFrom = Alignment.Top,
                ) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            val x = (iconColumnWidth / 2).toPx()
                            drawLine(
                                color = lineColor,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                        .padding(start = iconColumnWidth + 8.dp, top = 2.dp, bottom = 8.dp)
                ) {
                    content?.invoke()
                }
            }
        }
    }

    /** 卡片样式：步骤之间用竖线串成时间线 */
    @Composable
    private fun CardStepContent(
        icon: @Composable (() -> Unit)?,
        label: @Composable (() -> Unit),
        extra: @Composable (() -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: @Composable (() -> Unit)?
    ) {
        val hasContent = content != null
        val shouldFillMaxWidth = !collapsedAdaptiveWidth || contentVisible

        Column(
            modifier = Modifier.then(
                if (shouldFillMaxWidth) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier
                }
            ),
        ) {
            // Label 行：Icon + Label + Extra + 指示器
            Row(
                modifier = Modifier
                    .drawBehind {
                        // 节点上下的连线分段，节点（20.dp）区域留空
                        val x = 12.dp.toPx()
                        val centerY = size.height / 2
                        val gap = 10.dp.toPx()
                        val strokeWidth = 1.dp.toPx()
                        if (!isFirst) {
                            drawLine(
                                color = lineColor,
                                start = Offset(x, 0f),
                                end = Offset(x, centerY - gap),
                                strokeWidth = strokeWidth,
                            )
                        }
                        if (!isLast) {
                            drawLine(
                                color = lineColor,
                                start = Offset(x, centerY + gap),
                                end = Offset(x, size.height),
                                strokeWidth = strokeWidth,
                            )
                        }
                    }
                    .then(
                        if (shouldFillMaxWidth) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (onClick != null) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { onClick() }
                        } else if (hasContent) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { onExpandedChange(!expanded) }
                        } else {
                            Modifier
                        }
                    )
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.width(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier.size(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (icon != null) {
                            Box(
                                modifier = Modifier.size(14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                icon()
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                        }
                    }
                }

                // Label
                Box(
                    modifier = Modifier.then(
                        if (shouldFillMaxWidth) {
                            Modifier.weight(1f)
                        } else {
                            Modifier
                        }
                    )
                ) {
                    label()
                }

                // Extra
                if (extra != null) {
                    extra()
                }

                // 指示器：onClick 显示向右箭头，content 显示展开/折叠箭头
                if (onClick != null) {
                    Icon(
                        imageVector = HugeIcons.ArrowRight01,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (hasContent) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 展开内容（缩进对齐 label）
            if (contentVisible && hasContent) {
                Box(
                    modifier = Modifier
                        .then(
                            if (shouldFillMaxWidth) {
                                Modifier.fillMaxWidth()
                            } else {
                                Modifier
                            }
                        )
                        .drawBehind {
                            if (!isLast) {
                                val x = 12.dp.toPx()
                                drawLine(
                                    color = lineColor,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            }
                        }
                        .padding(start = 32.dp, top = 4.dp, bottom = 8.dp)
                ) {
                    content()
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ChainOfThoughtCardPreview() {
    ChainOfThoughtPreviewContent(ChainOfThoughtStyle.CARD)
}

@Preview(showBackground = true)
@Composable
private fun ChainOfThoughtTextPreview() {
    ChainOfThoughtPreviewContent(ChainOfThoughtStyle.TEXT)
}

@Composable
private fun ChainOfThoughtPreviewContent(style: ChainOfThoughtStyle) {
    // 定义步骤数据类
    data class StepData(
        val label: String,
        val icon: ImageVector?,
        val status: String?,
        val hasContent: Boolean = false,
        val hasOnClick: Boolean = false,
        val controlled: Boolean = false,
    )

    MaterialTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text("Chain of thought")
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier.padding(innerPadding),
            ) {
                // 受控状态示例
                var controlledExpanded by remember { mutableStateOf(false) }

                ChainOfThought(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    steps = listOf(
                        StepData("Searching the web", HugeIcons.Search01, "3 results", hasContent = true),
                        StepData("Reading documents", HugeIcons.Sparkles, "Completed", hasOnClick = true),
                        StepData(
                            "Analyzing results (controlled)",
                            HugeIcons.Sparkles,
                            "In progress",
                            hasContent = true,
                            controlled = true
                        ),
                        StepData("Step without icon", null, null),
                        StepData("Final step", HugeIcons.Sparkles, "Done"),
                    ),
                    collapsedVisibleCount = if (style == ChainOfThoughtStyle.TEXT) 0 else 2,
                    style = style,
                    collapsedSummary = {
                        Text(
                            text = "Thought for 5s · Used 3 tools",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                ) { step ->
                    val iconComposable: (@Composable () -> Unit)? = step.icon?.let {
                        {
                            Icon(
                                imageVector = it,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                tint = stepIconTint(cardTint = MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                    val labelComposable: @Composable () -> Unit = {
                        Text(
                            text = step.label,
                            style = stepLabelTextStyle,
                            color = stepLabelColor(),
                            maxLines = stepLabelMaxLines,
                        )
                    }
                    val extraComposable: (@Composable () -> Unit)? = step.status?.let {
                        {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val onClickHandler: (() -> Unit)? = if (step.hasOnClick) {
                        { /* Open bottom sheet */ }
                    } else null
                    val contentComposable: (@Composable () -> Unit)? = if (step.hasContent) {
                        {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (step.label.contains("Search")) {
                                    listOf(
                                        "example.com - Example Domain",
                                        "docs.example.com - Documentation",
                                        "blog.example.com - Blog Post"
                                    ).forEach { result ->
                                        Text(
                                            text = "• $result",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "This is expandable content showing detailed analysis. " +
                                            "It can contain multiple lines of text, code snippets, " +
                                            "or any other composable content.",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    } else null

                    if (step.controlled) {
                        // 受控版本
                        ControlledChainOfThoughtStep(
                            expanded = controlledExpanded,
                            onExpandedChange = { controlledExpanded = it },
                            icon = iconComposable,
                            label = labelComposable,
                            extra = extraComposable,
                            onClick = onClickHandler,
                            content = contentComposable,
                        )
                    } else {
                        // 非受控版本
                        ChainOfThoughtStep(
                            icon = iconComposable,
                            label = labelComposable,
                            extra = extraComposable,
                            onClick = onClickHandler,
                            content = contentComposable,
                        )
                    }
                }
            }
        }
    }
}
