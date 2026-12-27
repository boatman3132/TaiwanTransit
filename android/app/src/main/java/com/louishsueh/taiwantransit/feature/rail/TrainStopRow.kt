package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.secondaryText

/**
 * 停靠站列表的一列（臺鐵、高鐵班次詳細共用）：左邊時間軸、中間站名、右邊時間。
 *
 * @param lineAbove 往上一站的線有多深（0：不畫，第一站）；`lineBelow` 是往下一站的
 * @param isFilled 上下車站、本站：實心圓點
 * @param isPassed 列車已經開過：變淡
 * @param marker 畫在時間軸上、不跟著變淡的東西（列車位置）
 */
@Composable
fun TrainStopRow(
    color: Color, lineAbove: Float, lineBelow: Float, ringAlpha: Float, isFilled: Boolean, isPassed: Boolean, modifier: Modifier = Modifier,
    marker: (@Composable BoxScope.() -> Unit)? = null, time: @Composable RowScope.() -> Unit, title: @Composable ColumnScope.() -> Unit,
) = Box(
    modifier
        .padding(horizontal = 16.dp)
        .fillMaxWidth()
        .clipToBounds()
        .background(if (isFilled) color.copy(alpha = 0.08f) else Color.Transparent)
        .semantics(mergeDescendants = true) {},
) {
    val hollow = colors.background
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).height(IntrinsicSize.Min).alpha(if (isPassed) 0.45f else 1f),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(24.dp).fillMaxHeight().drawBehind {
                val c = center
                val radius = 7.dp.toPx()
                val line = 3.dp.toPx()
                val x = c.x - line / 2
                if (lineAbove > 0) drawRect(color.copy(alpha = lineAbove), Offset(x, 0f), Size(line, c.y - radius))
                if (lineBelow > 0) drawRect(color.copy(alpha = lineBelow), Offset(x, c.y + radius), Size(line, size.height - c.y - radius))
                drawCircle(if (isFilled) color else hollow, radius - 1, c)
                drawCircle(color.copy(alpha = ringAlpha), radius - line / 2, c, style = Stroke(line))
            },
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), content = title)
        time()
    }
    marker?.invoke(this)
}

/** 站名；上下車站、本站是粗體 */
@Composable
fun TrainStopName(name: String, isBold: Boolean, isDimmed: Boolean = false) = Text(
    name, color = if (isDimmed) secondaryText else colors.label,
    style = TextStyles.fixed(17, if (isBold) FontWeight.Bold else FontWeight.Normal, 20), maxLines = 1,
)

/** 站名後面的「上車」「下車」「本站」 */
@Composable
fun TrainStopTag(text: String, color: Color) = Text(
    text, Modifier.background(color, CircleShape).padding(horizontal = 5.dp, vertical = 1.dp),
    color = Color.White, style = TextStyles.caption2.bold, maxLines = 1,
)

/** 時刻表的時間；沒有時間（起站沒有到站、終點沒有發車）顯示「—」 */
@Composable
fun TrainStopTime(time: String?) =
    Text(time ?: "—", color = if (time == null) colors.tertiaryLabel else colors.label, style = RailTimeColumns.style, maxLines = 1)
