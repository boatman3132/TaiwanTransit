package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold

/** 山線、海線的小標：文字與顏色 */
object TripLineTag {
    fun shortName(tripLine: String?): String? = when (tripLine) {
        "山線" -> "山"
        "海線" -> "海"
        else -> null
    }

    val mountainColor = colorHex("#3F8A4A")
    val seaColor = colorHex("#2A78B8")
}

/** 走山線或海線的車次：車次後面的「山」「海」小標（成追線等不標） */
@Composable
fun TripLineTag(tripLine: String?, modifier: Modifier = Modifier) {
    val short = TripLineTag.shortName(tripLine) ?: return
    val color = if (short == "山") TripLineTag.mountainColor else TripLineTag.seaColor
    Text(
        short,
        modifier
            .semantics { contentDescription = tripLine ?: short }
            .border(1.dp, color, RoundedCornerShape(3.dp))
            .padding(horizontal = 3.dp, vertical = 1.dp),
        color = color, style = TextStyles.caption2.bold, maxLines = 1,
    )
}

/** 車種標籤的配色與簡稱（所有顯示車次的地方共用） */
object TrainTypeBadge {
    /** @param border 白底標籤加細黑框，放在白色畫面上才看得出邊界 */
    class Style(val background: Color, val foreground: Color, val border: Color?)

    /** 自強號（EMU3000 以外）的橘色 */
    val tzeChiangOrange = Color(234, 116, 60)

    fun isEMU3000(name: String): Boolean = "自強" in name && "3000" in name

    fun style(name: String): Style =
        if (isEMU3000(name)) Style(Color.White, Color.Black, Color.Black) else Style(color(name), Color.White, null)

    /** 班次詳細頁圓章上的單字（區、快、自、莒…） */
    fun shortName(name: String): String = when {
        "區間快" in name -> "快"
        "普悠瑪" in name -> "普"
        "太魯閣" in name -> "太"
        else -> name.take(1).ifEmpty { "車" }
    }

    fun color(name: String): Color = when {
        "普悠瑪" in name -> colorHex("#C8102E")
        "太魯閣" in name -> colorHex("#8E3A80")
        // 自強3000 的標籤是白底黑字（見 `style`）；時刻表的路線、標記等需要有色的地方用黑色
        isEMU3000(name) -> Color.Black
        "自強" in name -> tzeChiangOrange
        "莒光" in name -> colorHex("#E8A33D")
        "復興" in name -> colorHex("#5B9BD5")
        "區間" in name -> colorHex("#2E7DC9")
        "高鐵" in name -> colorHex("#E36F1E")
        else -> Color(0xFF8E8E93)
    }
}

@Composable
fun TrainTypeBadge(name: String, modifier: Modifier = Modifier) {
    val style = TrainTypeBadge.style(name)
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier
            .background(style.background, shape)
            .then(if (style.border != null) Modifier.border(1.dp, style.border, shape) else Modifier)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) { FittingText(name, TextStyles.caption.bold, style.foreground) }
}
