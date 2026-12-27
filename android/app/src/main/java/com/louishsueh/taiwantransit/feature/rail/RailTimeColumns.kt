package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.ViewThatFits
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.secondaryText

/**
 * 臺鐵／高鐵班次詳細的時刻欄位：預設精簡顯示（上車站顯示抵達與發車，其他站只顯示抵達），
 * 點「顯示詳細時刻」才每站都分兩欄顯示到站與發車。
 * 高鐵班次詳細會記住上次的選擇；臺鐵班次詳細每次都從簡易時刻表開始（並隱藏上車站之前的站）。
 */
object RailTimeColumns {
    const val storageKey = "rail.detailedTimes"
    val columnWidth = 56.dp

    /** 時刻表的等寬字 */
    val style: TextStyle @Composable get() = TextStyles.fixed(16, lineHeight = 19).copy(fontFamily = FontFamily.Monospace)
    val smallStyle: TextStyle @Composable get() = TextStyles.fixed(11, lineHeight = 13).copy(fontFamily = FontFamily.Monospace)
}

/**
 * 停靠站列表的標題列：左邊「停靠站」，中間切換按鈕，右邊欄位名稱。
 * 平常依原本的字體大小排成一行；螢幕較窄或字體較大放不下時，標題與按鈕一起縮小，都不會被切掉
 */
@Composable
fun RailStopsHeader(title: String, detailed: Boolean, tint: Color, onToggle: () -> Unit) {
    @Composable
    fun Content(shrinks: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = secondaryText
        val minScale = if (shrinks) 0.3f else 1f
        FittingText(title, TextStyles.caption, color, Modifier.weight(1f), minScale)
        FittingText(
            if (detailed) "顯示簡易時刻" else "顯示詳細時刻", TextStyles.caption.semibold, tint,
            Modifier
                .then(if (shrinks) Modifier.weight(1f, fill = false) else Modifier)
                .press(onClick = onToggle)
                .testTag("rail.detailedTimes")
                .semantics { contentDescription = if (detailed) "顯示簡易時刻" else "顯示每站詳細的到站與發車時間" }
                .background(tint.copy(alpha = 0.15f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            minScale,
        )
        // 欄位寬度固定：字體很大時縮小
        for (name in if (detailed) listOf("到站", "發車") else listOf("時刻表")) {
            FittingText(name, TextStyles.caption, color, Modifier.width(RailTimeColumns.columnWidth), minScale = 0.3f, textAlign = TextAlign.Center)
        }
    }
    ViewThatFits({ Content(shrinks = false) }, { Content(shrinks = true) }, modifier = Modifier.fillMaxWidth().padding(start = 66.dp, end = 32.dp, top = 28.dp, bottom = 10.dp))
}

/** 時間欄：固定寬度，時間置中 */
@Composable
fun RailTimeCell(time: @Composable () -> Unit) = Box(Modifier.width(RailTimeColumns.columnWidth), contentAlignment = Alignment.Center) { time() }

/**
 * 精簡模式的上車站：同時顯示進站與發車。「進站」「發車」小字放在時間左側，時間仍對齊時刻表欄。
 *
 * @param arrival 進站時間；上車站是列車起站時沒有（null），只顯示發車
 */
@Composable
fun RailBoardingTimeCell(arrival: (@Composable () -> Unit)?, departure: @Composable () -> Unit) = Column(
    Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.End,
) {
    if (arrival != null) LabeledTime("進站", arrival)
    LabeledTime("發車", departure)
}

@Composable
private fun LabeledTime(label: String, time: @Composable () -> Unit) = Row(
    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, color = secondaryText, style = TextStyles.fixed(10, FontWeight.SemiBold, 12))
    RailTimeCell(time)
}
