package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.TabBarOverMap
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapFont
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapLine
import com.louishsueh.taiwantransit.ui.map.MapLines
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapText
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.StationTier
import com.louishsueh.taiwantransit.ui.map.StationTierLimits
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.priority
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.map.strokePaint
import com.louishsueh.taiwantransit.ui.map.tier

/** 起訖站、點選中的站（車站代碼）與底圖深淺 */
data class TRAMapContent(val from: String?, val to: String?, val selected: String?, val dark: Boolean)

/** 臺鐵選站地圖：路線、車站圓點與站名、目前位置 */
@Composable
fun TRAMapCanvas(controller: MapController, network: TRANetwork, from: String?, to: String?, selected: String?, onSelect: (TRANetwork.Station) -> Unit) {
    val coordinator = remember { TRAMapCoordinator(controller, network) }
    val content = TRAMapContent(from, to, selected, colors.isDark)
    SideEffect {
        coordinator.onSelect = onSelect
        coordinator.apply(content)
    }
    MapCanvas(controller, BaseMap.muted)
    TabBarOverMap()
    MapUserLocation(controller)
}

private class TRAMapCoordinator(private val controller: MapController, private val network: TRANetwork) {
    var onSelect: (TRANetwork.Station) -> Unit = {}
    private var content = TRAMapContent(null, null, null, false)
    private var names = emptyList<StationNameLayout.Placement>()

    init {
        controller.onCameraIdle = ::layout
        controller.onTap = ::tapped
        controller.setLines("tra.lines", 10, lines(network))
        // 限制地圖範圍在台灣附近（最遠可看到全台路網）
        controller.limitDistance(1_500.0..1_100_000.0, MapRegion(GeoPoint(23.65, 120.95), latitudeDelta = 3.2, longitudeDelta = 2.0))
    }

    fun apply(new: TRAMapContent) {
        if (new == content) return
        content = new
        layout()
    }

    private fun role(station: TRANetwork.Station): TRAStationDot.Role = when (station.id) {
        content.from -> TRAStationDot.Role.from
        content.to -> TRAStationDot.Role.to
        else -> TRAStationDot.Role.normal
    }

    private fun point(station: TRANetwork.Station) = TRANetwork.sharedDisplayPoints[station.id] ?: station.location
    private fun size(station: TRANetwork.Station) = TRAStationDot.size(station.major, role(station), station.id == content.selected)

    /** 依縮放程度留下哪些車站（起訖站、點選中的站一定留著） */
    private fun visible(): List<TRANetwork.Station> {
        val detail = StationTierLimits.tra.detail(controller.camera.metersPerPoint)
        return network.stations.filter { detail.shows(it.tier) || it.id == content.from || it.id == content.to || it.id == content.selected }
    }

    /** 站名：依 `StationNameLayout` 挑出不重疊的（起訖站最優先，其次依車站等級），正下方放不下就放旁邊，也不蓋住別站的圓點 */
    private fun layout() {
        val camera = controller.camera
        val stations = visible()
        val candidates = stations.map { s ->
            val isPicked = role(s) != TRAStationDot.Role.normal
            StationNameLayout.Candidate(s.id, s.name, point(s), size(s), isKey = isPicked || s.tier >= StationTier.important, priority = if (isPicked) 10.0 else s.priority)
        }
        val dots = candidates.map { rectAround(camera.project(it.point), Size(it.dotSize, it.dotSize)) }
        names = StationNameLayout.placeAround(
            candidates, controller.region, Rect(-10_000f, -10_000f, 20_000f, 20_000f), dots, badge = { Size(it.dotSize, it.dotSize) }, project = camera::project,
        )
        val look = if (content.dark) StationNameStyle.Look.dark else StationNameStyle.Look.light
        controller.setMarkers("tra.names", MapLevel.name, names.map { MapMarker(it.candidate.id, it.candidate.point, StationNameStyle.image(it.candidate.name, look), it.offset, label = it.candidate.name) })
        controller.setMarkers(
            "tra.stations", MapLevel.badge,
            stations.map { s ->
                val isSelected = s.id == content.selected
                val isPicked = role(s) != TRAStationDot.Role.normal
                MapMarker(
                    s.id, point(s), TRAStationDot.image(s.major, role(s), isSelected), sort = (if (isPicked) 4f else 0f) + (if (isSelected) 2f else 0f) + (if (s.major) 1f else 0f),
                    label = "${s.name}站",
                )
            },
        )
    }

    /** 點車站圓點或站名：手指附近最近的一站 */
    private fun tapped(at: Offset) {
        val camera = controller.camera
        val labels = names.associate { it.candidate.id to it.offset }
        visible().mapNotNull { s ->
            val p = camera.project(point(s))
            val distance = (p - at).getDistance()
            val isOnName = labels[s.id]?.let { rectAround(p + it, StationNameStyle.labelSize(s.name)).contains(at) } ?: false
            if (distance <= maxOf(20f, size(s) / 2 + 6) || isOnName) s to (if (isOnName) minOf(distance, 10f) else distance) else null
        }.minByOrNull { it.second }?.let { onSelect(it.first) }
    }

    companion object {
        private var cached: MapLines? = null

        fun lines(network: TRANetwork): MapLines = cached
            ?: MapLines(network.lines.flatMap { line -> line.segments.map { MapLine(it, colorHex(line.color), if (line.main) 4f else 3f) } }).also { cached = it }
    }
}

/** 臺鐵車站圓點：主要車站較大；出發／抵達站以綠、紅標示。 */
object TRAStationDot {
    enum class Role { normal, from, to }

    private val ringColor = colorHex("#1F3A68")
    val fromColor = colorHex("#2E9E5B")

    /** 畫面上圓點（或起訖標示）的大小（站名放在它正下方） */
    fun size(major: Boolean, role: Role, isSelected: Boolean): Float =
        if (role == Role.normal) (if (major) 13f else 9f) * (if (isSelected) 1.7f else 1f) else 24f * (if (isSelected) 1.2f else 1f)

    fun image(major: Boolean, role: Role, isSelected: Boolean): MapImage {
        val diameter = size(major, role, isSelected)
        val margin = 4f
        val side = diameter + margin * 2
        return MapImage("tra.dot.$major.${role.ordinal}.$isSelected", Size(side, side)) { canvas ->
            val c = side / 2
            if (role == Role.normal) {
                val ring = (if (major) 3f else 2f) * diameter / (if (major) 13f else 9f)
                canvas.drawCircle(c, c, diameter / 2 - ring / 2, fillPaint(Color.White))
                canvas.drawCircle(c, c, diameter / 2 - ring / 2, strokePaint(ringColor, ring))
                return@MapImage
            }
            val scale = diameter / 24
            val shadow = fillPaint(Color.White).apply { setShadowLayer(1.5f * scale, 0f, 0f, Color.Black.copy(alpha = 0.33f).toArgb()) }
            canvas.drawCircle(c, c, diameter / 2, shadow)
            canvas.drawCircle(c, c, diameter / 2 - 1.5f * scale, fillPaint(if (role == Role.from) fromColor else etaRed))
            canvas.drawCircle(c, c, diameter / 2 - scale, strokePaint(Color.White, 2 * scale))
            val font = MapFont(12f * scale, 700)
            MapText.draw(canvas, if (role == Role.from) "起" else "迄", c, c + font.size * 0.365f, font, Color.White)
        }
    }
}
