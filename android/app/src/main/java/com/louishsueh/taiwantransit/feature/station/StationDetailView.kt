package com.louishsueh.taiwantransit.feature.station

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.ReminderManager
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.model.StationDirectionGroup
import com.louishsueh.taiwantransit.model.StationDirectionGrouping
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FootnoteText
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.OnReturnToForeground
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.RefreshFooter
import com.louishsueh.taiwantransit.ui.components.Refreshable
import com.louishsueh.taiwantransit.ui.components.SegmentedPicker
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapAttribution
import com.louishsueh.taiwantransit.ui.map.MapBalloon
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.StandardCompare
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 要看哪個站牌：已經有資料的站位，或只知道站名與位置（到了頁面再查） */
sealed interface StationInput {
    data class Station(val station: NearbyStation) : StationInput
    data class Lookup(val name: String, val point: GeoPoint, val source: BusSource) : StationInput
}

@Stable
class StationDetailModel(private val input: StationInput) {
    var station by mutableStateOf<NearbyStation?>(null)
        private set
    var arrivals by mutableStateOf<Map<ArrivalKey, ArrivalState>>(emptyMap())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var lastUpdated by mutableStateOf<Instant?>(null)
        private set
    var sortByTime by mutableStateOf(true)

    /** 只顯示某個行進方向（null＝預設第一個方向；`DirectionFilter.allID`＝全部方向） */
    var directionFilter by mutableStateOf<String?>(null)

    val title: String
        get() = station?.name ?: when (input) {
            is StationInput.Station -> input.station.name
            is StationInput.Lookup -> input.name
        }

    fun state(stop: StationRouteStop): ArrivalState? =
        arrivals[ArrivalKey(stop.route.providerID, stop.stopID)] ?: if (lastUpdated == null) null else ArrivalState.Unknown

    fun sorted(stops: List<StationRouteStop>): List<StationRouteStop> {
        if (!sortByTime) return stops
        fun value(s: StationRouteStop) = arrivals[ArrivalKey(s.route.providerID, s.stopID)]?.sortValue ?: Int.MAX_VALUE
        return stops.sortedWith(compareBy<StationRouteStop> { value(it) }.then { a, b -> StandardCompare.compare(a.route.name, b.route.name) })
    }

    suspend fun run(interval: Int, reminders: ReminderManager) {
        if (station == null) resolve()
        if (station == null) return
        while (true) {
            refresh(reminders)
            countdown = interval
            while (countdown > 0) {
                delay(1_000)
                countdown -= 1
            }
        }
    }

    suspend fun resolve() {
        when (input) {
            is StationInput.Station -> station = input.station
            is StationInput.Lookup -> try {
                val name = input.name
                val list = BusProviders.provider(input.source).nearbyStations(input.point, 120.0)
                val match = list.firstOrNull { it.name == name }
                    ?: list.firstOrNull { name in it.name || it.name in name }
                    ?: list.firstOrNull() ?: throw TransitError.NotFound
                station = match.copy(distance = 0.0)
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage
            }
        }
    }

    suspend fun refresh(reminders: ReminderManager) {
        val station = station ?: return
        try {
            arrivals = BusProviders.arrivals(station.stops.map { it.ref })
            reminders.update(arrivals)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "到站時間更新失敗：${e.userMessage}"
        }
        lastUpdated = Instant.now()
    }
}

/** 站牌詳細：此站所有路線的到站時間。 */
@Composable
fun StationDetailView(input: StationInput) {
    val environment = app
    val interval = environment.settings.refreshInterval
    val model = remember { StationDetailModel(input) }
    val scope = rememberCoroutineScope()
    /** 離開 App 再回來的次數：每次回來都立刻重新查詢 */
    var foregroundCount by remember { mutableIntStateOf(0) }
    val isForeground = rememberIsForeground()
    OnReturnToForeground { foregroundCount += 1 }
    PageTask(interval, foregroundCount, isForeground) { if (isForeground) model.run(interval, environment.reminders) }

    NavigationPage(model.title) { insets ->
        val station = model.station
        val error = model.error
        when {
            station != null -> Refreshable({ model.refresh(environment.reminders) }, topInset = insets.top) { StationList(model, station, insets) }
            error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ErrorStateView(error) { scope.launch { model.run(interval, environment.reminders) } }
            }
            else -> LoadingStateView(Modifier.fillMaxSize(), "載入站牌…")
        }
    }
}

@Composable
private fun StationList(model: StationDetailModel, station: NearbyStation, insets: PageInsets) {
    val groups = remember(station) { StationDirectionGrouping.group(station.stops) }
    val showGroups = groups.size > 1
    // 同方向再依下一站細分；只有一個方向、下一站也都相同時不分段
    val singleSplit = remember(groups) { if (showGroups) emptyList() else StationDirectionGrouping.byNextStop(groups.firstOrNull()?.stops ?: station.stops) }
    val showSections = showGroups || singleSplit.size > 1
    val active = DirectionFilter.resolve(model.directionFilter, groups)
    val plain = groups.firstOrNull()?.stops ?: station.stops

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = insets.top + 34.dp, bottom = insets.bottom + 24.dp)) {
        item("map") { StationSummary(station) }
        item("filter") {
            Column(Modifier.padding(start = 32.dp, end = 32.dp, top = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SegmentedPicker(listOf(true, false), model.sortByTime, { if (it) "依到站時間" else "依路線" }, { model.sortByTime = it })
                if (showGroups) DirectionFilterBar(groups, active) { model.directionFilter = it }
            }
        }
        val error = model.error
        if (error != null || !showSections) {
            item("gap") { Spacer(Modifier.height(14.dp)) }
            val count = (if (error != null) 1 else 0) + if (showSections) 0 else plain.size
            if (error != null) item("error") {
                GroupedRow(isFirst = true, isLast = count == 1) { FootnoteText(error, Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) }
            }
            if (!showSections) stopRows(model, station, plain, "all", startsCard = error == null)
        } else {
            item("gap") { Spacer(Modifier.height(12.dp)) }
        }
        if (showGroups) {
            for (group in groups) {
                if (active != DirectionFilter.allID && group.id != active) continue
                for (sub in StationDirectionGrouping.byNextStop(group.stops)) {
                    val key = "${group.id}|${sub.id}"
                    item("header|$key") { DirectionSectionHeader(group.title, group.bearing, sub.nextStopName, sub.stops.size) }
                    stopRows(model, station, sub.stops, key)
                }
            }
        } else if (showSections) {
            for (sub in singleSplit) {
                item("header|${sub.id}") { DirectionSectionHeader(null, null, sub.nextStopName, sub.stops.size) }
                stopRows(model, station, sub.stops, sub.id)
            }
        }
        item("footer") { Box(Modifier.padding(top = 22.dp)) { RefreshFooter(model.countdown, model.lastUpdated) } }
    }
    LaunchedEffect(groups) {
        val selected = model.directionFilter
        if (selected != null && selected != DirectionFilter.allID && groups.none { it.id == selected }) model.directionFilter = null
    }
}

private fun LazyListScope.stopRows(model: StationDetailModel, station: NearbyStation, stops: List<StationRouteStop>, section: String, startsCard: Boolean = true) {
    val sorted = model.sorted(stops)
    val seen = HashSet<String>()
    sorted.forEachIndexed { i, stop ->
        // 同一站有時列了兩次同一條路線：鍵不能重複
        val key = "$section|${stop.id}".let { if (seen.add(it)) it else "$it|$i" }
        item(key, contentType = "stop") {
            GroupedRow(isFirst = i == 0 && startsCard, isLast = i == sorted.lastIndex, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null), separatorStart = 32.dp) {
                StationStopRow(
                    stop, model.state(stop), remember(stop, station) { ShortTurnRoutes.companion(stop, station.stops) },
                    hasSeparator = i < sorted.lastIndex,
                )
            }
        }
    }
}

/** 小地圖、站牌數與路線數 */
@Composable
private fun StationSummary(station: NearbyStation) {
    val controller = remember { MapController(MapRegion.meters(station.location, 350.0)) }
    val accent = theme.accent
    val dark = colors.isDark
    LaunchedEffect(accent, dark) {
        controller.setMarkers("station", MapLevel.busStop, MapBalloon.markers("station", station.location, station.name, "bus.fill", accent, dark))
    }
    GroupedRow(isFirst = true, isLast = true) {
        CompositionLocalProvider(LocalPageInsets provides PageInsets(0.dp, 0.dp)) {
            Box(Modifier.fillMaxWidth().height(140.dp)) {
                MapCanvas(controller, BaseMap.standard, isInteractive = false)
                MapUserLocation(controller)
                MapAttribution(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 1.dp))
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = groupedRowHeight + 1.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.padding(start = 3.dp, end = 10.dp)) { Symbol("signpost.right", 15, tint = colors.secondaryLabel) }
            Text("${station.signCount} 個站牌・${station.stops.size} 條路線", color = colors.secondaryLabel, style = TextStyles.footnote)
            Spacer(Modifier.weight(1f))
            if (station.distance > 0) DistanceChip(station.distance)
        }
    }
}

/** 行進方向篩選的規則 */
object DirectionFilter {
    const val allID = "__all__"

    /** 使用者沒選、或選的方向已不存在時，預設第一個方向 */
    fun resolve(selection: String?, groups: List<StationDirectionGroup>): String {
        if (selection != null && (selection == allID || groups.any { it.id == selection })) return selection
        return groups.firstOrNull()?.id ?: allID
    }
}

/** 行進方向篩選：往東、往西…、全部方向（預設選第一個方向，「全部方向」放最後） */
@Composable
private fun DirectionFilterBar(groups: List<StationDirectionGroup>, active: String, onSelect: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    for (g in groups) DirectionChip(g.title, g.bearing, g.stops.size, active == g.id) { onSelect(g.id) }
    DirectionChip("全部方向", null, groups.sumOf { it.stops.size }, active == DirectionFilter.allID) { onSelect(DirectionFilter.allID) }
}

@Composable
private fun DirectionChip(title: String, bearing: Double?, count: Int, isSelected: Boolean, onClick: () -> Unit) {
    val color = if (isSelected) Color.White else colors.label
    Row(
        Modifier
            .press(onClick = onClick)
            .semantics { selected = isSelected }
            .background(if (isSelected) theme.accent else colors.secondaryGroupedBackground, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (bearing != null) Symbol("location.north.fill", 10, Modifier.rotate(bearing.toFloat()), tint = color)
        Text(title, color = color, style = TextStyles.footnote.medium)
        Text("$count", color = if (isSelected) Color.White.copy(alpha = 0.8f) else colors.secondaryLabel, style = TextStyles.footnote.medium)
    }
}

/** 分段標題：箭頭＋往東＋下一站（同方向依下一站分開，每段各自標出下一站）；`title` 是方向名稱，只有一個方向時為 null */
@Composable
private fun DirectionSectionHeader(title: String?, bearing: Double?, nextStopName: String?, count: Int) = Row(
    Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    if (bearing != null) Symbol("location.north.fill", 11, Modifier.rotate(bearing.toFloat()), tint = theme.accent)
    if (title != null) Text(title, color = colors.secondaryLabel, style = TextStyles.subheadline.semibold)
    if (nextStopName != null) {
        Text("下一站", color = colors.tertiaryLabel, style = TextStyles.caption)
        Text(
            nextStopName, Modifier.weight(1f), color = if (title == null) colors.secondaryLabel else colors.tertiaryLabel,
            style = if (title == null) TextStyles.subheadline.semibold else TextStyles.caption.semibold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    } else {
        Text(
            if (title == null) "終點站或下一站不明" else "・終點站或下一站不明", Modifier.weight(1f),
            color = colors.tertiaryLabel, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    Text("$count 條", color = colors.tertiaryLabel, style = TextStyles.caption)
}
