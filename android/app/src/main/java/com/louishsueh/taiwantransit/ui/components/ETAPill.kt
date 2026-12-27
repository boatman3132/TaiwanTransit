package com.louishsueh.taiwantransit.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.ArrivalTone
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.display
import com.louishsueh.taiwantransit.model.scheduledValue
import com.louishsueh.taiwantransit.model.spokenText
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.plateBlue
import com.louishsueh.taiwantransit.ui.theme
import java.time.Instant

/**
 * 到站時間膠囊：進站中（紅）、將到站（綠）、N 分（灰）、未發車（淡灰）；
 * 還沒發車但時刻表推算得出來時，寫「尚未發車」「預估 N 分」兩行，N 是倒數幾分鐘到站。
 * `spokenPrefix`：語音朗讀時加在前面的文字（兩欄並列時的路線名稱）
 */
@Composable
fun ETAPill(state: ArrivalState?, modifier: Modifier = Modifier, compact: Boolean = false, spokenPrefix: String = "") {
    if (state?.scheduledValue != null) {
        // 推算的倒數會自己往下數。所有膠囊都在同一個時刻一起更新，前後站的分鐘數才不會對不起來
        val now by rememberClock(10)
        Pill(state, modifier, compact, spokenPrefix, now)
    } else {
        Pill(state, modifier, compact, spokenPrefix, Instant.now())
    }
}

@Composable
private fun Pill(state: ArrivalState?, modifier: Modifier, compact: Boolean, spokenPrefix: String, now: Instant) {
    val d = (state ?: ArrivalState.Unknown).display(now)
    val color = when (d.tone) {
        ArrivalTone.arriving -> etaRed
        ArrivalTone.approaching -> theme.accent
        ArrivalTone.normal -> etaNormalGray
        ArrivalTone.inactive -> colors.gray2
    }
    Box(
        modifier
            .size(if (compact) 62.dp else 74.dp, if (compact) 30.dp else 36.dp)
            .background(colors.background, CircleShape)
            .border(1.6.dp, color.copy(alpha = color.alpha * if (d.tone == ArrivalTone.inactive) 0.6f else 0.95f), CircleShape)
            .clearAndSetSemantics { contentDescription = spokenPrefix + (state?.spokenText(now) ?: "載入中") },
        contentAlignment = Alignment.Center,
    ) {
        val note = d.note
        when {
            state == null -> Spinner(size = 14)
            // 推算的時間：上面小字「尚未發車」、下面大一點的「預估12分」，和官方即時資料分開
            note != null -> Column(
                Modifier.padding(horizontal = 5.dp), verticalArrangement = Arrangement.spacedBy((-1).dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(note, color = color.copy(alpha = 0.8f), style = TextStyles.fixed(if (compact) 8 else 9, FontWeight.Medium, if (compact) 10 else 11), maxLines = 1)
                FittingText(d.text, TextStyles.fixed(if (compact) 11 else 13, FontWeight.SemiBold, if (compact) 14 else 16).monospacedDigit, color, minScale = 0.8f)
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                val style = if (d.unit != null) TextStyles.fixed(if (compact) 19 else 23) else TextStyles.fixed(if (compact) 12 else 14, FontWeight.SemiBold)
                FittingText(d.text, style.monospacedDigit, color, Modifier.alignByBaseline(), minScale = 0.7f)
                d.unit?.let { Text(it, Modifier.alignByBaseline(), color = color, style = TextStyles.fixed(if (compact) 9 else 11, FontWeight.Medium)) }
            }
        }
    }
}

/** 一般分鐘數：淺色模式深灰；深色模式改淺灰，黑底上才看得清楚 */
val etaNormalGray: Color
    @Composable get() = if (colors.isDark) Color(0.86f, 0.86f, 0.86f) else Color(0xFF555555)

/** 車牌標籤（藍底，低地板車輛附輪椅圖示）。 */
@Composable
fun PlateBadge(vehicle: BusVehicle, modifier: Modifier = Modifier) = Row(
    modifier
        .background(plateBlue, RoundedCornerShape(4.dp))
        .padding(horizontal = 5.dp, vertical = 3.dp)
        .clearAndSetSemantics {
            contentDescription = "${if (vehicle.isAccessible) "低地板公車" else "公車"} ${vehicle.plate}${if (vehicle.isAtStop) " 在站" else ""}"
        },
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (vehicle.isAccessible) Symbol("figure.roll", 9, weight = FontWeight.Bold, tint = Color.White)
    Text(vehicle.plate, color = Color.White, style = TextStyles.fixed(11, FontWeight.SemiBold, 13).monospacedDigit, maxLines = 1)
}
