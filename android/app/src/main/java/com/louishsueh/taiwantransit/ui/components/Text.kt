package com.louishsueh.taiwantransit.ui.components

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import com.louishsueh.taiwantransit.ui.MediumIdeographs
import com.louishsueh.taiwantransit.ui.TextFit
import com.louishsueh.taiwantransit.ui.WordWrap
import kotlin.math.roundToInt

/**
 * 文字。和 Material 的 `Text` 一樣，差別在高度剛好是「行數 × 行高」：
 * Android 的中文字型本身比較高，行高設得比它小時，系統會在第一行上面、最後一行下面自動加高，
 * 中文就會比英文、數字高一截，版面也比 iOS 鬆。字的大小、字距也調成和 iOS 一樣（見 `TextFit`）。
 * 限制行數而放不下時，結尾預設是「…」，和 SwiftUI 的 `lineLimit` 一樣；直接切掉的話，「02:42」會變成「02:4」。
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    textAlign: TextAlign? = null,
    overflow: TextOverflow? = null,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val shown = if (color.isSpecified) color else if (style.color.isSpecified) style.color else LocalContentColor.current
    val size = with(LocalDensity.current) { style.fontSize.toDp().value }
    val fitted = remember(text, size, style.fontWeight, style.fontFeatureSettings, style.fontFamily, style.isParagraph, style.isFooter) {
        TextFit.fit(
            if (style.isParagraph) WordWrap.keepWords(text) else if (style.isFooter) WordWrap.keepEnding(text) else text,
            size, style.fontWeight?.weight ?: 400,
            isTabular = style.fontFeatureSettings == "tnum", isMonospaced = style.fontFamily == FontFamily.Monospace,
        )
    }
    val pixels = with(LocalDensity.current) { style.fontSize.toPx() }
    val annotated = remember(fitted, shown) {
        val visible = opaqueEmoji(text, fitted.text, shown)
        if (style.fontWeight == FontWeight.Medium) MediumIdeographs.embolden(text, visible, shown, size, pixels) else visible
    }
    val ending = overflow ?: if (maxLines == Int.MAX_VALUE || !softWrap) TextOverflow.Clip else TextOverflow.Ellipsis
    val adjusted = if (fitted.text != null) style else style.copy(fontSize = style.fontSize * fitted.whole.scale, letterSpacing = fitted.whole.spacing.em)
    if (annotated == null) androidx.compose.material3.Text(
        text, modifier.exactLines(style), color = color, style = adjusted, textAlign = textAlign,
        overflow = ending, softWrap = softWrap, maxLines = maxLines, minLines = minLines, onTextLayout = onTextLayout ?: remember { {} },
    ) else androidx.compose.material3.Text(
        // 念出來、測試找字時仍用原本的文字
        annotated, modifier.semantics { this.text = AnnotatedString(text) }.exactLines(style), color = color, style = adjusted, textAlign = textAlign,
        overflow = ending, softWrap = softWrap, maxLines = maxLines, minLines = minLines, onTextLayout = onTextLayout ?: remember { {} },
    )
}

/** 只有一行時的高度是字級的幾倍 */
private const val SINGLE_LINE = 1.19f

/** 表情符號不跟著半透明的文字變淡：Android 會把文字顏色的透明度套到表情符號上，iOS 不會 */
private fun opaqueEmoji(text: String, fitted: AnnotatedString?, color: Color): AnnotatedString? {
    if (color.alpha == 1f || text.none { it.isHighSurrogate() }) return fitted
    val base = fitted ?: AnnotatedString(text)
    return buildAnnotatedString {
        append(base)
        for (m in emoji.findAll(base.text)) addStyle(SpanStyle(color = color.copy(alpha = 1f)), m.range.first, m.range.last + 1)
    }
}

/** 表情符號，連同膚色、組合用的字元 */
private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}\\x{20E3}]+")

/**
 * 高度改成「行數 × 行高」，多出來的部分上下平均往外凸，不佔版面。
 * 行距比較大的段落（`.paragraph`）和 iOS 一樣：第一行上面、最後一行下面沒有多出來的行距
 */
private fun Modifier.exactLines(style: TextStyle): Modifier = if (!style.lineHeight.isSpecified) this else layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val line = style.lineHeight.toPx()
    val extra = (line - style.fontSize.toPx() * SINGLE_LINE).takeIf { it > style.fontSize.toPx() * 0.1f } ?: 0f
    // 自動加高的部分不到一行，所以取整數就是行數
    val lines = (placeable.height / line + 0.02f).toInt().coerceAtLeast(1)
    val height = (lines * line - extra).roundToInt().coerceIn(constraints.minHeight, constraints.maxHeight)
    val y = ((lines * line - extra - placeable.height) / 2 - if (extra > 0) style.fontSize.toPx() * 0.02f else 0f).roundToInt()
    layout(
        placeable.width, height,
        mapOf(FirstBaseline to placeable[FirstBaseline] + y, LastBaseline to placeable[LastBaseline] + y),
    ) { placeable.place(0, y) }
}
