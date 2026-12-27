package com.louishsueh.taiwantransit.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 文字樣式：字級、單行的高度和 iOS 的系統樣式相同，跟著手機的「字型大小」縮放。
 * 會折成好幾行的文字用 `.paragraph`（行距大一點）。
 */
object TextStyles {
    val largeTitle = style(34, 41)
    val title = style(28, 33)
    val title2 = style(22, 26)
    val title3 = style(20, 24)
    val headline = style(17, 20, FontWeight.SemiBold)
    val body = style(17, 20)
    val callout = style(16, 19)
    val subheadline = style(15, 18)
    val footnote = style(13, 16)
    val caption = style(12, 14)
    val caption2 = style(11, 13)

    private fun style(size: Int, lineHeight: Int, weight: FontWeight = FontWeight.Normal) =
        base.copy(fontSize = size.sp, lineHeight = lineHeight.sp, fontWeight = weight)

    /** 固定大小的字（不跟著字型大小縮放，例如到站時間膠囊、地圖上的標示） */
    @Composable
    @ReadOnlyComposable
    fun fixed(size: Number, weight: FontWeight = FontWeight.Normal, lineHeight: Number? = null): TextStyle {
        val density = LocalDensity.current
        return with(density) {
            base.copy(
                fontSize = size.toFloat().dp.toSp(),
                lineHeight = lineHeight?.toFloat()?.dp?.toSp() ?: TextUnit.Unspecified,
                fontWeight = weight,
            )
        }
    }
}

/** 跟著手機的「字型大小」縮放的長度，和 `relativeTo` 這種文字放大一樣多（iOS 的 `@ScaledMetric(relativeTo:)`） */
@Composable
@ReadOnlyComposable
fun scaled(length: Dp, relativeTo: TextStyle = TextStyles.subheadline): Dp =
    with(LocalDensity.current) { length * (relativeTo.fontSize.toDp() / relativeTo.fontSize.value.dp) }

/**
 * 台灣的漢字寫法：手機語言不是繁體中文時也要用正確的字形。
 * `TextMotion.Animated`：字寬、字距不取整數像素（和 iOS 一樣），不然每個字都差一點，整行就會差好幾點
 */
private val base = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    localeList = LocaleList("zh-TW"),
    textMotion = TextMotion.Animated,
)

fun TextStyle.weight(weight: FontWeight): TextStyle = copy(fontWeight = weight)
val TextStyle.medium: TextStyle get() = weight(FontWeight.Medium)
val TextStyle.semibold: TextStyle get() = weight(FontWeight.SemiBold)
val TextStyle.bold: TextStyle get() = weight(FontWeight.Bold)

/** 會折成好幾行的文字：行距同 iOS 的中文內文（只有一行時高度不變，見 `Text`） */
val TextStyle.paragraph: TextStyle get() = copy(lineHeight = fontSize * PARAGRAPH)
internal val TextStyle.isParagraph: Boolean get() = lineHeight == fontSize * PARAGRAPH
private const val PARAGRAPH = 1.384f

/** 表單卡片下方的說明文字：行距比段落小 */
val TextStyle.footer: TextStyle get() = copy(lineHeight = fontSize * FOOTER)
internal val TextStyle.isFooter: Boolean get() = lineHeight == fontSize * FOOTER
private const val FOOTER = 1.243f

/** 數字等寬（倒數、時間不會左右跳動） */
val TextStyle.monospacedDigit: TextStyle get() = copy(fontFeatureSettings = "tnum")
