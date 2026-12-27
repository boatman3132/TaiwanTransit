package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.SystemColors
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.delayOrange
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.util.Fmt

/** 誤點時間的規則：晚幾分鐘、用什麼顏色 */
object DelayedTimeText {
    /** 誤點程度：2 分內不算（原色）、3–5 分黃、6–9 分橘、10 分以上紅 */
    enum class DelayLevel {
        minor, yellow, orange, red;

        companion object {
            operator fun invoke(minutes: Int): DelayLevel = when {
                minutes <= 2 -> minor
                minutes <= 5 -> yellow
                minutes <= 9 -> orange
                else -> red
            }
        }
    }

    /** 誤點分鐘數對應的顏色 */
    fun color(minutes: Int, normal: Color, colors: SystemColors): Color = when (DelayLevel(minutes)) {
        DelayLevel.minor -> normal
        DelayLevel.yellow -> colors.delayYellow
        DelayLevel.orange -> delayOrange
        DelayLevel.red -> etaRed
    }

    /** 原定與誤點後時間相差幾分鐘（跨午夜也算得對） */
    fun minutes(from: String, to: String): Int {
        val a = Fmt.minutesOfDay(from) ?: return 0
        val b = Fmt.minutesOfDay(to) ?: return 0
        return ((b - a) % 1440 + 1440) % 1440
    }
}

/**
 * 臺鐵誤點時的時間（所有顯示車次時間的地方共用）：
 * 原定時間加刪除線（灰色、小一點），旁邊或上方是誤點後的時間；沒有誤點就照原時間顯示。
 * 誤點後時間的顏色依晚幾分鐘而定：2 分內原色、3–5 分黃、6–9 分橘、10 分以上紅。
 *
 * @param scheduled 原定時間
 * @param delayed 誤點後的時間（null：沒有誤點）
 * @param style 時間的字型（誤點後的時間也用這個）
 * @param scheduledStyle 被劃掉的原定時間的字型
 * @param isVertical 原定時間與誤點後時間直排（原定在上）；否則左右並排
 * @param alignment 直排時兩行的對齊方式
 * @param normalColor 沒誤點時的顏色
 */
@Composable
fun DelayedTimeText(
    scheduled: String,
    delayed: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyles.body.semibold,
    scheduledStyle: TextStyle = TextStyles.caption,
    isVertical: Boolean = false,
    alignment: Alignment.Horizontal = Alignment.Start,
    normalColor: Color = colors.label,
) {
    if (delayed == null || delayed == scheduled) {
        Text(scheduled, modifier, color = normalColor, style = style.monospacedDigit, maxLines = 1)
        return
    }
    val color = DelayedTimeText.color(DelayedTimeText.minutes(scheduled, delayed), normalColor, colors)
    val crossed = scheduledStyle.monospacedDigit.copy(textDecoration = TextDecoration.LineThrough)
    val described = modifier.clearAndSetSemantics { contentDescription = "原定 $scheduled，誤點後 $delayed" }
    if (isVertical) {
        Column(described, horizontalAlignment = alignment) {
            Text(scheduled, color = secondaryText, style = crossed, maxLines = 1)
            Text(delayed, color = color, style = style.monospacedDigit, maxLines = 1)
        }
    } else {
        Row(described, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(scheduled, Modifier.alignByBaseline(), color = secondaryText, style = crossed, maxLines = 1)
            Text(delayed, Modifier.alignByBaseline(), color = color, style = style.monospacedDigit, maxLines = 1)
        }
    }
}
