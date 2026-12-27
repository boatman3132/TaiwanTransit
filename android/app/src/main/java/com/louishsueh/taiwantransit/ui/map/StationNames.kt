package com.louishsueh.taiwantransit.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.ceil
import kotlin.math.max

/**
 * 地圖上車站站名的共同樣式（YouBike、捷運、臺鐵、附近站牌、大眾運輸地圖都用這一份）：
 * 12dp 半粗體、外加一圈背景色描邊，放在車站圓點正下方 1dp。
 */
object StationNameStyle {
    val font = MapFont(12f, 600)

    /** 圓點下緣到站名上緣的距離 */
    const val gap = 1f

    /** 一行字的高度（同 iOS 的 12pt 系統字） */
    private const val LINE_HEIGHT = 15f
    private val sizes = HashMap<String, Size>()

    /** 站名標示的大小（含描邊） */
    fun labelSize(name: String): Size = sizes.getOrPut(name) { Size(ceil(MapText.width(name, font)) + 4, LINE_HEIGHT) }

    /** 站名中心在圓點中心下方多少 */
    fun centerOffset(name: String, dotSize: Float): Float = dotSize / 2 + gap + labelSize(name).height / 2

    /** 站名在螢幕上佔的範圍（`point` 是圓點中心） */
    fun rect(name: String, dotSize: Float, at: Offset): Rect {
        val size = labelSize(name)
        val top = at.y + dotSize / 2 + gap
        return Rect(at.x - size.width / 2, top, at.x + size.width / 2, top + size.height)
    }

    enum class Look { light, dark, satellite }

    /** 站名的圖：文字下面墊一層同樣的字、加粗描邊當背景，地圖上不論底色都看得清楚 */
    fun image(name: String, look: Look): MapImage {
        val size = labelSize(name)
        return MapImage("name.${look.ordinal}.$name", size) { canvas ->
            val text = if (look == Look.light) Color.Black else Color.White
            val halo = if (look == Look.light) Color.White else Color.Black
            // 中文字的視覺中心在基線上方約 0.38 字級
            val baseline = size.height / 2 + font.size * 0.365f
            MapText.drawHalo(canvas, name, size.width / 2, baseline, font, halo, font.size * 0.24f)
            MapText.draw(canvas, name, size.width / 2, baseline, font, text)
        }
    }
}

/**
 * 站名怎麼排才不會互相重疊：所有地圖用同一套規則。
 * 臺鐵、捷運、大眾運輸地圖會先依縮放程度決定留哪些車站（見 `StationTier`），再交給這裡排版。
 * - 只看畫面範圍內的車站
 * - 轉乘站、主要車站優先，其次 `priority` 高的；沒有 `priority` 時離畫面中心近的優先
 * - 跟已經放好的站名重疊就不放；最多 `limit` 個
 */
object StationNameLayout {
    data class Candidate(
        val id: String,
        val name: String,
        val point: GeoPoint,
        /** 圓點大小（站名放在圓點正下方） */
        val dotSize: Float,
        /** 轉乘站、主要車站：優先顯示 */
        val isKey: Boolean,
        /** 車站的重要程度（等級、進出站人數）：移動地圖時不會變，重疊時留下的站名才不會跳來跳去 */
        val priority: Double? = null,
    )

    class Placement(val candidate: Candidate, val offset: Offset, val rect: Rect)

    const val limit = 250

    /** 地圖範圍的半徑（中心到角落，公尺） */
    fun radius(region: MapRegion): Double {
        val corner = GeoPoint(region.center.lat + region.latitudeDelta / 2, region.center.lon + region.longitudeDelta / 2)
        return max(region.center.distance(corner), 300.0)
    }

    /** 挑出要顯示的站名（回傳順序＝優先順序）；`project` 把經緯度換成畫面上的位置 */
    fun place(
        candidates: List<Candidate>, region: MapRegion, limit: Int = this.limit, avoiding: List<Rect> = emptyList(), project: (GeoPoint) -> Offset?,
    ): List<Candidate> {
        val placed = ArrayList<Rect>()
        val result = ArrayList<Candidate>()
        for (c in ordered(candidates, region)) {
            if (result.size >= limit) break
            val p = project(c.point) ?: continue
            val rect = StationNameStyle.rect(c.name, c.dotSize, p).insetBy(-2f, -1f)
            if (placed.any { it.intersects(rect) } || avoiding.any { it.intersects(rect) }) continue
            placed.add(rect)
            result.add(c)
        }
        return result
    }

    /** 次要的站名跟旁邊的標示至少要隔這麼遠才顯示 */
    private const val SPACING = 9f

    /**
     * 太擠時再收掉一些次要的站名（[names]）：由南往北一個一個看，跟一定顯示的標示（[required]）
     * 或已經留下的站名隔不到 [SPACING] 就不顯示。
     *
     * iOS 版是 MapKit 自己收的（站名標註的 `displayPriority` 是 `.defaultLow`），這裡依它的結果訂出同樣的規則；
     * 沒有這一步，國外路網、公車路線的站名會多出一半，還會蓋住車站圓點。
     */
    fun declutter(camera: MapCamera, names: List<MapMarker>, required: List<Rect>): List<MapMarker> {
        val taken = required.mapTo(ArrayList()) { it.insetBy(-SPACING, -SPACING) }
        return names.sortedBy { it.point.lat }.filter { name ->
            val rect = rectAround(camera.project(name.point) + name.offset, name.image.size)
            val fits = taken.none { it.intersects(rect) }
            if (fits) taken += rect.insetBy(-SPACING, -SPACING)
            fits
        }
    }

    /** 畫面附近的車站，依優先順序排好 */
    private fun ordered(candidates: List<Candidate>, region: MapRegion): List<Candidate> {
        val maxDistance = radius(region) * 1.15
        return candidates
            .map { Pair(it, it.point.distance(region.center)) }
            .filter { it.second <= maxDistance }
            .sortedWith(
                Comparator { a, b ->
                    if (a.first.isKey != b.first.isKey) return@Comparator if (a.first.isKey) -1 else 1
                    val p = a.first.priority
                    val q = b.first.priority
                    if (p != null && q != null && p != q) return@Comparator q.compareTo(p)
                    a.second.compareTo(b.second)
                },
            )
            .map { it.first }
    }

    /**
     * 依優先順序一個一個放，正下方被擋住時改放四周找得到空位的地方；真的放不下才不顯示。
     * 回傳站名中心相對車站點的位移。
     *
     * @param badge 車站點上的圓點或編號牌多大
     * @param shift 編號牌挪開了多少（站名跟著牌子走）
     * @param avoiding 站名要避開的範圍
     * @param claimsBadge 這一站的圓點也要一起排。圓點或站名有一個放不下，整站就不放（縮小地圖時用：留下的車站一定有站名，擠的地方留優先的站）
     */
    fun placeAround(
        candidates: List<Candidate>, region: MapRegion, bounds: Rect, avoiding: List<Rect>, badge: (Candidate) -> Size, shift: (Candidate) -> Offset = { Offset.Zero },
        claimsBadge: (Candidate) -> Boolean = { false }, project: (GeoPoint) -> Offset?,
    ): List<Placement> {
        class Spot(val candidate: Candidate, val point: Offset, val badge: Rect, val claims: Boolean) {
            val claimed = this.badge.insetBy(-1.5f, -1.5f)
        }

        val spots = ordered(candidates, region).mapNotNull { c ->
            val p = project(c.point) ?: return@mapNotNull null
            if (!bounds.contains(p)) return@mapNotNull null
            Spot(c, p, rectAround(p, badge(c)), claimsBadge(c))
        }
        val taken = ArrayList<Rect>()
        val result = ArrayList<Placement>()
        spots.forEachIndexed { i, spot ->
            val c = spot.candidate
            val p = spot.point
            if (spot.claims && taken.any { it.intersects(spot.claimed) }) return@forEachIndexed
            val label = StationNameStyle.labelSize(c.name)
            val moved = shift(c)
            val below = Offset(0f, if (moved == Offset.Zero) StationNameStyle.centerOffset(c.name, c.dotSize) else (spot.badge.height + label.height) / 2)
            // 還沒排的站裡，站名會蓋到的第一個（最重要的）；盡量選都不會蓋到的位置，不然就蓋最不重要的
            var best: Placement? = null
            var bestCovers = -1
            for (base in listOf(below) + MetroMapStyle.nameOffsets(label, spot.badge.size)) {
                val offset = base + moved
                val rect = rectAround(p + offset, label)
                if (taken.any { it.intersects(rect) } || avoiding.any { it.intersects(rect) }) continue
                var covers = Int.MAX_VALUE
                for (j in i + 1 until spots.size) if (spots[j].claims && spots[j].claimed.intersects(rect)) {
                    covers = j
                    break
                }
                if (covers > bestCovers) {
                    best = Placement(c, offset, rect)
                    bestCovers = covers
                }
                if (covers == Int.MAX_VALUE) break
            }
            val found = best ?: return@forEachIndexed
            taken.add(found.rect)
            if (spot.claims) taken.add(spot.badge)
            result.add(found)
        }
        return result
    }
}
