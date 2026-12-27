package com.louishsueh.taiwantransit.feature.metro

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainLayer
import com.louishsueh.taiwantransit.model.StationExitData
import com.louishsueh.taiwantransit.model.StationExitPlan
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.provider.metro.MetroStation
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.ui.colorLine
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapBalloon
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapLine
import com.louishsueh.taiwantransit.ui.map.MapLines
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import com.louishsueh.taiwantransit.ui.map.MetroBadgeLayout
import com.louishsueh.taiwantransit.ui.map.MetroBadgeRenderer
import com.louishsueh.taiwantransit.ui.map.MetroBadgeSize
import com.louishsueh.taiwantransit.ui.map.MetroMapStyle
import com.louishsueh.taiwantransit.ui.map.MetroRidership
import com.louishsueh.taiwantransit.ui.map.SettledLayout
import com.louishsueh.taiwantransit.ui.map.StationDetail
import com.louishsueh.taiwantransit.ui.map.StationExitLayer
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.StationTierLimits
import com.louishsueh.taiwantransit.ui.map.insetBy
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.systemColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 選了出發站時，車站編號牌改寫的時間／票價 */
data class MetroStationValue(val value: MetroBadgeContent.Value, val isOrigin: Boolean)

/** 地圖要畫的內容 */
data class MetroMapContent(
    /** 全部路網（臺北・機捷、臺中、高雄）畫在同一張地圖上 */
    val systems: List<MetroSystem>,
    /** 點選的車站 ID（站名優先顯示） */
    val selectedID: String?,
    /** 車站點 ID → 框裡的時間／票價；沒選出發站時是空的（框裡寫站碼） */
    val values: Map<String, MetroStationValue>,
    val searchedPlace: PlaceResult?,
    val dark: Boolean,
)

/**
 * 捷運頁的地圖。
 *
 * 路線是圖層，車站是帶圓角的編號牌（`MetroBadgeLayout`，寫 R10、BL12…；縮小到放不下時全部改成圓點）；
 * 縮小時依進出站人數留下車站（見 `StationTier`）。
 * 選了出發站後，編號牌的框裡改寫到各站的時間或票價；出發站的牌子塗滿路線色。
 *
 * @param showsTrains 顯示行駛中的列車（右上角的按鈕開關）
 */
@Composable
fun MetroMapView(controller: MapController, content: MetroMapContent, showsTrains: Boolean, onSelect: (MetroStation) -> Unit, onTapBackground: () -> Unit) {
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    val tapBackground by rememberUpdatedState(onTapBackground)
    var network by remember { mutableStateOf<MetroMapNetwork?>(null) }
    LaunchedEffect(content.systems) { network = withContext(Dispatchers.Default) { MetroMapNetwork(content.systems) } }
    val coordinator = network?.let { n ->
        remember(n) { MetroMapCoordinator(controller, scope, n, { select(it) }, { tapBackground() }) }
    }
    MapCanvas(controller, BaseMap.muted)
    MapUserLocation(controller)
    SideEffect { coordinator?.apply(content) }
    // 在設定裡換了北捷帳密時重建，列車位置才會改用即時資料（或改回時刻表推算）
    val trtcSource = app.settings.trtcSource
    val trains = remember(content.systems, trtcSource) { MetroTrainLayer(controller, content.systems) }
    SideEffect { coordinator?.trains = trains }
    // 重建時先收起原本的列車，不然會留在地圖上
    DisposableEffect(trains) { onDispose { trains.hide() } }
    val isForeground = rememberIsForeground()
    PageTask(trains, showsTrains, isForeground) {
        if (!showsTrains) trains.hide() else if (isForeground) trains.run()
    }
}

/** 整理好的路網資料：車站點、編號牌、路線（在背景準備） */
private class MetroMapNetwork(val systems: List<MetroSystem>) {
    val dots: List<MetroMapLayout.Dot>
    val dotsByID: Map<String, MetroMapLayout.Dot>

    /** 車站編號牌：位置、站碼（依優先順序：轉乘站、端點站、其他站） */
    val badgeItems: List<MetroBadgeLayout.Item>
    val lines: MapLines
    val links: MapLines?
    val linkCores: MapLines?
    val exitStations: List<StationExitLayer.Station>

    init {
        // 各路網分開排版（不同城市有同名的車站，例如臺北、臺中的「市政府」），再放在一起
        val layouts = systems.map { it to MetroMapLayout.cached(it, singleInterchangeDot = true) }
        dots = layouts.flatMap { it.second.dots }
        dotsByID = dots.associateBy { it.id }
        badgeItems = layouts.flatMap { (system, layout) -> badgeItems(system, layout) }
        lines = MapLines(systems.flatMap { it.lines }.flatMap { line -> line.styledPaths.flatMap { p -> p.segments.filter { it.size >= 2 }.map { MapLine(it, colorLine(p.color), MetroMapStyle.lineWidth) } } })
        // 轉乘通道：黑框白芯
        val passages = layouts.flatMap { it.second.links }
        links = if (passages.isEmpty()) null else MapLines(passages.map { MapLine(it.points, Color.Black.copy(alpha = 0.7f), 7f) })
        linkCores = if (passages.isEmpty()) null else MapLines(passages.map { MapLine(it.points, Color.White, 3f) })
        // 有站體資料的車站點：合併的路網要對到原本的路網 ID，台北捷運、機捷的「台北車站」各有站體
        exitStations = systems.flatMap { system ->
            MetroMapLayout.cached(system).dots.mapNotNull { dot ->
                val data = StationExitData.metroKey(dot.stationIDs, dot.name, system.id)?.let { StationExitData.bundledByKey[it] } ?: return@mapNotNull null
                val point = dotsByID[dot.id]?.point ?: dot.point
                StationExitLayer.Station(dot.id, MetroMapLayout.displayName(dot.id, dot.name), point, StationExitPlan(data, point))
            }
        }
    }

    private fun badgeItems(system: MetroSystem, layout: MetroMapLayout): List<MetroBadgeLayout.Item> {
        val terminals = system.lines.flatMap { it.branches }.flatMapTo(HashSet()) { listOfNotNull(it.firstOrNull(), it.lastOrNull()) }
        fun rank(dot: MetroMapLayout.Dot) = if (dot.isInterchange) 0 else if (dot.stationIDs.any { it in terminals }) 1 else 2
        return layout.dots.sortedBy { rank(it) }.map {
            MetroBadgeLayout.Item(
                it.id, it.name, it.point, MetroBadgeContent(it, system), system.id, MetroRidership.shared.tier(it), MetroRidership.shared.priority(it),
            )
        }
    }
}

private class MetroMapCoordinator(
    private val controller: MapController, scope: CoroutineScope, private val network: MetroMapNetwork,
    private val onSelect: (MetroStation) -> Unit, private val onTapBackground: () -> Unit,
) {
    var trains: MetroTrainLayer? = null
    private var content: MetroMapContent? = null

    /** 放大到車站時的出口標示 */
    private val exits = StationExitLayer(controller, network.exitStations, showsStationBody = false, showsUndergroundMalls = network.systems.any { it.id == "TRTC" })
    private val labels = SettledLayout(controller, scope, ::layout)

    /** 目前畫在地圖上的編號牌、車站點，以及其中不管縮多小都要留著的 */
    private var badges: Map<String, MetroBadgeLayout.Placement> = emptyMap()
    private var visibleDots: Set<String> = emptySet()
    private var pinnedDots: Set<String> = emptySet()
    private var values: Map<String, MetroStationValue> = emptyMap()

    /** 縮小到只留部分車站時，轉乘通道一起隱藏 */
    private var showsLinks = false
    private var handledTap = false

    init {
        controller.onCameraIdle = {
            trains?.update()
            labels.settle()
        }
        // 點到車站：放開手指就處理；點空白處：確定不是雙擊放大才處理
        controller.onTap = { at ->
            val station = nearestStation(at)
            handledTap = station != null
            if (station != null) onSelect(station)
        }
        controller.onConfirmedTap = { at ->
            if (!handledTap) nearestStation(at)?.let(onSelect) ?: onTapBackground()
        }
        controller.setLines("metro.lines", ORDER_LINES, network.lines)
    }

    fun apply(new: MetroMapContent) {
        val old = content
        if (new == old) return
        content = new
        values = new.values
        if (old?.searchedPlace != new.searchedPlace || old?.dark != new.dark) {
            val place = new.searchedPlace
            controller.setMarkers(
                "metro.place", MapLevel.bus,
                if (place == null) emptyList() else MapBalloon.markers("place", place.location, place.name, "mappin", systemColors(new.dark).red, new.dark),
            )
        }
        if (old == null || old.selectedID != new.selectedID || old.values != new.values || old.dark != new.dark) labels.now()
    }

    // MARK: 標註

    /** 地圖停下來、換出發站時：先放車站編號牌，站名再避開編號牌與出口 */
    private fun layout() {
        val camera = controller.camera
        val exitRects = exits.update()
        val detail = StationTierLimits.metro.detail(camera.metersPerPoint)
        val thinned = updateVisibleDots(detail)
        val badgeRects = updateBadges(detail).map { it.insetBy(1f, 1f) }
        if (thinned != null) {
            showNames(thinned.associate { it.candidate.id to it.offset })
            return
        }
        val fixed = exits.placeNames(exitRects + badgeRects).filterKeys { it in network.dotsByID }
        val moved = StationNameLayout.placeAround(
            network.dots.filter { it.isPrimary && it.id !in fixed }.map { nameCandidate(it, badges[it.id]?.rect?.height ?: MetroMapStyle.lineWidth) },
            controller.region, camera.bounds, badgeRects + exitRects + fixed.values.map { it.rect },
            badge = { badges[it.id]?.rect?.size ?: Size(it.dotSize, it.dotSize) }, shift = { badges[it.id]?.offset ?: Offset.Zero }, project = camera::project,
        )
        showNames(fixed.mapValues { it.value.offset } + moved.associate { it.candidate.id to it.offset })
    }

    /** 點選的車站標站名的點（轉乘站另一條線的點也算）：同一個路網裡同名的第一個點 */
    private fun selectedDotID(): String? {
        val id = content?.selectedID ?: return null
        val system = network.systems.firstOrNull { it.station(id) != null } ?: return null
        val own = MetroMapLayout.cached(system, singleInterchangeDot = true).dots
        val dot = own.firstOrNull { id in it.stationIDs } ?: return null
        return own.firstOrNull { it.name == dot.name && it.isPrimary }?.id
    }

    private fun nameCandidate(dot: MetroMapLayout.Dot, dotSize: Float) = StationNameLayout.Candidate(
        dot.id, dot.name, dot.point, dotSize, isKey = true, priority = if (dot.id in pinnedDots) 10.0 else MetroRidership.shared.priority(dot),
    )

    /**
     * 決定這個縮放程度留下哪些車站（見 `StationTier`）；點選的車站、出發站一直留著。
     * 縮小後依進出站人數一站一站放，圓點（或時間的框）和站名有一個放不下就整站不畫；回傳站名的位置。
     * 全部車站都顯示時回傳 null（站名之後再避開編號牌、出口）
     */
    private fun updateVisibleDots(detail: StationDetail): List<StationNameLayout.Placement>? {
        val dots = network.dots
        pinnedDots = dots.filter { it.isPrimary && values[it.id]?.isOrigin == true }.mapTo(HashSet()) { it.id } + listOfNotNull(selectedDotID())
        if (detail == StationDetail.all) {
            visibleDots = network.dotsByID.keys
            return null
        }
        val box = MetroBadgeContent(emptyList(), isInterchange = false, value = MetroBadgeContent.Value("", ""))
        val kept = dots.filter { it.id in pinnedDots || detail.shows(MetroRidership.shared.tier(it)) }
        val sizes = kept.associate { dot ->
            dot.id to if (dot.id in values) MetroBadgeRenderer.size(box, MetroBadgeSize.small)
            else MetroBadgeRenderer.size(MetroBadgeContent(emptyList(), dot.isInterchange), MetroBadgeSize.dot)
        }
        val placed = StationNameLayout.placeAround(
            kept.map { nameCandidate(it, sizes.getValue(it.id).height) }, controller.region, EVERYWHERE, emptyList(),
            badge = { sizes[it.id] ?: Size.Zero }, claimsBadge = { true }, project = controller.camera::project,
        )
        visibleDots = placed.mapTo(HashSet()) { it.candidate.id }
        return placed
    }

    /**
     * 車站編號牌：沒選出發站時寫站碼（整個路網都放得下才寫，否則全部是圓點）；選了就改寫時間／票價，
     * 出發站最優先，其次是進出站人數多的
     */
    private fun updateBadges(detail: StationDetail): List<Rect> {
        var items = network.badgeItems.filter { it.id in visibleDots }
        if (values.isNotEmpty()) {
            val (origin, others) = items.map { item ->
                val v = values[item.id] ?: return@map item
                item.copy(content = item.content.copy(value = v.value, isOrigin = v.isOrigin))
            }.partition { it.content.isOrigin }
            items = origin + others.sortedByDescending { it.priority }
        }
        // 時間／票價：縮小到整個市區時用小一號的框，才放得下比較多站
        val isFull = detail == StationDetail.all
        badges = MetroBadgeLayout.allOrDots(controller.camera, items, showsCodes = isFull, valueSize = if (isFull) MetroBadgeSize.regular else MetroBadgeSize.small)
        controller.setMarkers("metro.badges", MapLevel.badge, MetroBadgeLayout.markers(badges, items))
        if (isFull != showsLinks && network.links != null && network.linkCores != null) {
            showsLinks = isFull
            if (isFull) {
                controller.setLines("metro.links", ORDER_LINES + 1, network.links)
                controller.setLines("metro.linkCores", ORDER_LINES + 2, network.linkCores)
            } else {
                controller.remove("metro.links")
                controller.remove("metro.linkCores")
            }
        }
        return badges.values.map { it.rect }
    }

    /** `offsets`：要顯示的站名（站名中心相對車站點的位移） */
    private fun showNames(offsets: Map<String, Offset>) {
        val look = if (content?.dark == true) StationNameStyle.Look.dark else StationNameStyle.Look.light
        controller.setMarkers(
            "metro.names", MapLevel.name,
            offsets.mapNotNull { (id, offset) -> network.dotsByID[id]?.let { MapMarker(id, it.point, StationNameStyle.image(it.name, look), offset, label = it.name) } },
        )
    }

    // MARK: 點擊

    /** 用點擊位置找車站：點在編號牌上，或離車站中心 22 內最近的（縮小時收起來的車站不能點） */
    private fun nearestStation(at: Offset): MetroStation? {
        val camera = controller.camera
        val id = visibleDots.mapNotNull { id ->
            val badge = badges[id]
            val p = camera.project(network.dotsByID.getValue(id).point) + (badge?.offset ?: Offset.Zero)
            val distance = (p - at).getDistance()
            if (distance <= 22 || badge != null && rectAround(p, badge.rect.size).contains(at)) id to distance else null
        }.minByOrNull { it.second }?.first ?: return null
        return network.systems.firstNotNullOfOrNull { it.station(id) }
    }

    private companion object {
        const val ORDER_LINES = 10
        val EVERYWHERE = Rect(-1e6f, -1e6f, 1e6f, 1e6f)
    }
}
