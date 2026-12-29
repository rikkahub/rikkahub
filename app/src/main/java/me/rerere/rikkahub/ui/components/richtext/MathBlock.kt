package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.takeOrElse
import me.rerere.bettertext.latex.LatexBlock
import me.rerere.bettertext.text.BetterText
import me.rerere.bettertext.text.ComposableInline
import me.rerere.bettertext.text.appendInline

private const val FORMULA_ID = "formula"

/**
 * 块级公式，居中显示，太宽时横向滚动；字号和颜色默认跟随当前文字样式
 *
 * 选择容器只认 [BetterText]，直接放 [LatexBlock] 会选不中，所以把公式作为行内元素放进 [BetterText]：
 * 长按选中整个公式，复制得到 `$$` 包裹的源码，和行内公式一致。
 */
@Composable
fun MathBlock(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified
) {
    val style = LocalTextStyle.current
    val formulaSize = fontSize.takeOrElse { style.fontSize }
    val color = style.color.takeOrElse { LocalContentColor.current }
    val text = remember(latex) {
        buildAnnotatedString { appendInline(FORMULA_ID, altText = "$$" + latex.trim() + "$$") }
    }
    val inlineContent = remember(latex, formulaSize, color) {
        mapOf(
            FORMULA_ID to ComposableInline {
                LatexBlock(latex = latex, fontSize = formulaSize, color = color)
            }
        )
    }
    BetterText(
        text = text,
        modifier = modifier.padding(8.dp),
        style = TextStyle(fontSize = formulaSize, color = color),
        inlineContent = inlineContent,
    )
}
