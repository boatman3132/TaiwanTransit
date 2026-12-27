package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.SearchableSheet
import com.louishsueh.taiwantransit.ui.components.SheetSectionTitle
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.theme

/** 選車站的抽屜：依縣市分組（內建車站清單沒有縣市，就是一整組），下方可以搜尋 */
@Composable
fun RailStationPicker(stations: List<RailStation>, title: String, onPick: (RailStation) -> Unit, onDismiss: () -> Unit) =
    SearchableSheet(title, "搜尋車站", "rail.station.search", onDismiss) { query, dismiss ->
        group(filter(stations, query)).forEachIndexed { g, (city, list) ->
            item("city.$city") { SheetSectionTitle(city, isFirst = g == 0) }
            itemsIndexed(list, key = { _, s -> s.id }, contentType = { _, _ -> "station" }) { i, station ->
                GroupedRow(isFirst = i == 0, isLast = i == list.lastIndex) {
                    Box(
                        Modifier
                            .press {
                                onPick(station)
                                dismiss()
                            }
                            .testTag("rail.station.${station.id}")
                            .fillMaxWidth()
                            .height(groupedRowHeight)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { Text(station.name, color = theme.accent, style = TextStyles.body, maxLines = 1) }
                }
            }
        }
    }

private fun filter(stations: List<RailStation>, query: String): List<RailStation> {
    val q = query.trim()
    if (q.isEmpty()) return stations
    val alternative = q.replace('台', '臺')
    return stations.filter { q in it.name || alternative in it.name || it.id.startsWith(q) }
}

private fun group(stations: List<RailStation>): List<Pair<String, List<RailStation>>> {
    val cities = stations.groupBy { it.city ?: "" }
    if (cities.size <= 1) return listOf("" to stations)
    return cities.entries.sortedBy { it.key }.map { (city, list) -> city.ifEmpty { "其他" } to list }
}
