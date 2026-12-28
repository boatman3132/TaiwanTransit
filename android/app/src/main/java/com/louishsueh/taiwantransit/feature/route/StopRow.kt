package com.louishsueh.taiwantransit.feature.route

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ETAPill
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.PlateBadge
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.adding
import java.time.Instant

object StopRowMetrics {
    /** 時刻表每一列的高度 */
    val height = 64.dp
    val leadingInset = 14.dp
    val trailingInset = 10.dp
    val timelineWidth = 22.dp

    /** 兩欄時用小一號的膠囊（ETAPill compact 寬度），站名才放得下 */
    val compactPillWidth = 62.dp
    val shortTurnSpacing = 10.dp

    /** 右欄膠囊到列尾的距離（時間軸＋間距＋右邊界） */
    val shortTurnTrailingInset = timelineWidth + shortTurnSpacing + trailingInset
}

/** 有區間車時右側多一欄 */
data class ShortTurnColumn(val mainName: String, val name: String, val cell: RouteDetailViewModel.ShortTurnCell)

/**
 * 時刻表的一列站牌
 *
 * @param tripSeconds 點選前面某一站後：那一班車幾秒後到這一站
 */
@Composable
fun StopRow(
    stop: BusStop,
    state: ArrivalState?,
    vehicles: List<BusVehicle>,
    shortTurn: ShortTurnColumn?,
    tripSeconds: Int?,
    isFirst: Boolean,
    isLast: Boolean,
    isFocused: Boolean,
    isFavorite: Boolean,
    hasReminder: Boolean,
    modifier: Modifier = Modifier,
) {
    val spacing = if (shortTurn == null) 12.dp else StopRowMetrics.shortTurnSpacing
    Row(
        modifier
            .fillMaxWidth()
            .height(StopRowMetrics.height)
            .background(if (isFocused) theme.accent.copy(alpha = 0.1f) else Color.Transparent)
            .padding(start = StopRowMetrics.leadingInset, end = StopRowMetrics.trailingInset),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ETAPill(state, compact = shortTurn != null, spokenPrefix = if (shortTurn == null) "" else "${shortTurn.mainName} ", marksUnsure = true)
        Column(Modifier.weight(1f).padding(end = spacing + 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                FittingText(
                    stop.name, TextStyles.fixed(16, if (isFocused) FontWeight.SemiBold else FontWeight.Normal, 20), colors.label,
                    Modifier.weight(1f, fill = false), minScale = 0.8f, maxLines = if (tripSeconds == null) 2 else 1,
                )
                if (isFavorite) Symbol("heart.fill", 10, tint = etaRed, description = "已收藏")
                if (hasReminder) Symbol("bell.fill", 10, tint = colors.orange, description = "已設定到站提醒")
            }
            if (tripSeconds != null) {
                FittingText(
                    "此班車 ${BusTripForecast.text(tripSeconds)}・${Fmt.time(Instant.now().adding(tripSeconds.toDouble()))} 到",
                    TextStyles.fixed(12, FontWeight.SemiBold, 14).monospacedDigit, theme.accent, Modifier.testTag("tripTime"), minScale = 0.8f,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (v in vehicles.take(if (shortTurn == null) 3 else 2)) PlateBadge(v)
        }
        if (shortTurn != null) ShortTurnPill(shortTurn)
        TimelineNode(isFirst, isLast, hasBus = vehicles.isNotEmpty(), theme.accent, Modifier.width(StopRowMetrics.timelineWidth))
    }
}

@Composable
private fun ShortTurnPill(column: ShortTurnColumn) = when (val cell = column.cell) {
    is RouteDetailViewModel.ShortTurnCell.Arrival -> ETAPill(cell.state, compact = true, spokenPrefix = "${column.name} ", marksUnsure = true)
    // 區間車不停這一站
    RouteDetailViewModel.ShortTurnCell.NotServed -> Box(
        Modifier.size(StopRowMetrics.compactPillWidth, 30.dp).semantics { contentDescription = "${column.name}不停靠" }, contentAlignment = Alignment.Center,
    ) { Text("—", color = colors.gray3, style = TextStyles.fixed(14, FontWeight.SemiBold)) }
}

/** 列右邊的時間軸：直線串起每一站，有公車的站是主題色實心圓 */
@Composable
fun TimelineNode(isFirst: Boolean, isLast: Boolean, hasBus: Boolean, color: Color, modifier: Modifier = Modifier) {
    val line = colors.gray4
    val ring = if (hasBus) color else colors.gray3
    val fill = if (hasBus) color else colors.background
    Canvas(modifier.fillMaxHeight()) {
        val diameter = (if (hasBus) 18 else 13).dp.toPx()
        val width = 3.dp.toPx()
        val x = (size.width - width) / 2
        val top = (size.height - diameter) / 2
        if (!isFirst) drawRect(line, Offset(x, 0f), Size(width, top + 1))
        if (!isLast) drawRect(line, Offset(x, top + diameter - 1), Size(width, size.height - top - diameter + 1))
        drawCircle(fill, diameter / 2)
        val stroke = 2.5.dp.toPx()
        drawCircle(ring, (diameter - stroke) / 2, style = Stroke(stroke))
        if (hasBus) drawCircle(Color.White, 3.5.dp.toPx())
    }
}
