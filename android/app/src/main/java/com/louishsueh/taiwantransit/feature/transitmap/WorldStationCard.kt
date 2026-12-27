package com.louishsueh.taiwantransit.feature.transitmap

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.FloatingCard
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.ViewThatFits
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.theme

/** 日本、韓國、中國車站的卡片：站名（繁中、當地文字、英文）、經過的路線，以及各線的前後站（點了就移過去） */
@Composable
fun WorldStationCard(station: WorldRailNetwork.Station, stops: List<WorldRailNetwork.Stop>, onSelect: (WorldRailNetwork.Station) -> Unit, onClose: () -> Unit) =
    FloatingCard(Modifier.testTag("world.stationCard"), radius = 18, spacing = 10, shadow = SoftShadow(12.dp, 2.dp, 0.18f), shadesContent = false) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(station.name, color = colors.label, style = TextStyles.title3.bold.paragraph)
                // 韓文字型的「・」是窄的，Android 會換成全形
                val isKorean = station.localName?.any { it in '\uAC00'..'\uD7A3' } == true
                val otherNames = listOfNotNull(station.localName, station.englishName).joinToString(if (isKorean) " · " else "・")
                if (otherNames.isNotEmpty()) Text(otherNames, color = colors.secondaryLabel, style = TextStyles.subheadline.paragraph)
            }
            Symbol("xmark.circle.fill", 22, Modifier.press(onClick = onClose).testTag("world.stationCard.close").semantics { contentDescription = "關閉" }, tint = colors.secondaryLabel)
        }
        // 經過很多條線的大站（例如上海虹橋）：超過高度就可以捲動
        Column(Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState()).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (stop in stops) StopRow(stop, onSelect)
        }
    }

@Composable
private fun StopRow(stop: WorldRailNetwork.Stop, onSelect: (WorldRailNetwork.Station) -> Unit) {
    val color = colorHex(stop.line.color)
    Column(
        // 左邊一條路線色的直條，跟內容一樣高
        Modifier.drawBehind { drawRoundRect(color, size = Size(5.dp.toPx(), size.height), cornerRadius = CornerRadius(2.5.dp.toPx())) }.padding(start = 15.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stop.line.name, color = colors.label, style = TextStyles.subheadline.semibold)
        stop.line.operatorName?.let { Text(it, color = colors.secondaryLabel, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        // 前後站放得下就排同一列；分岔站或長站名放不下時分兩列
        ViewThatFits(
            { Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { BothNeighbors(stop, onSelect) } },
            { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { BothNeighbors(stop, onSelect) } },
        )
    }
}

@Composable
private fun BothNeighbors(stop: WorldRailNetwork.Stop, onSelect: (WorldRailNetwork.Station) -> Unit) {
    Neighbors("往前一站", stop.previous, "arrow.left", onSelect)
    Neighbors("往後一站", stop.next, "arrow.right", onSelect)
}

@Composable
private fun Neighbors(label: String, stations: List<WorldRailNetwork.Station>, symbol: String, onSelect: (WorldRailNetwork.Station) -> Unit) {
    if (stations.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol(symbol, 12, tint = colors.secondaryLabel)
        for (st in stations) {
            Text(
                st.name, Modifier.press { onSelect(st) }.semantics { contentDescription = "$label ${st.name}" }, color = theme.accent, style = TextStyles.subheadline,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
