package com.louishsueh.taiwantransit.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** 地圖四周被其他東西擋住的範圍（狀態列、分頁列、浮動卡片），單位 dp */
data class MapInsets(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f)

/**
 * 地圖目前的位置、縮放、旋轉。
 * 「座標 ↔ 畫面位置」都用它算，不經過地圖元件：排站名、判斷點到哪裡用得到，測試也能用。長度單位一律是 dp（同 iOS 的 pt）。
 */
data class MapCamera(
    /** 整個地圖正中央（包含被分頁列等擋住的範圍）的座標 */
    val center: GeoPoint,
    val zoom: Double,
    /** 地圖旋轉角度（度）：畫面正上方朝向哪個方位 */
    val bearing: Double = 0.0,
    val size: Size = Size.Zero,
) {
    private val origin = MapPoint(center)

    /** 一個螢幕點等於多少地圖點 */
    val unit: Double = MapPoint.worldSize / (TILE * 2.0.pow(zoom))
    private val cosB = cos(bearing * PI / 180)
    private val sinB = sin(bearing * PI / 180)

    /** 一個螢幕點等於多少公尺 */
    val metersPerPoint: Double get() = MapPoint.metersPerPoint(center.lat) * unit

    val bounds: Rect get() = Rect(Offset.Zero, size)

    fun project(p: GeoPoint): Offset = project(MapPoint(p))

    fun project(p: MapPoint): Offset {
        val dx = (p.x - origin.x) / unit
        val dy = (p.y - origin.y) / unit
        return Offset(
            (size.width / 2 + dx * cosB + dy * sinB).toFloat(),
            (size.height / 2 - dx * sinB + dy * cosB).toFloat(),
        )
    }

    fun unproject(o: Offset): GeoPoint = mapPoint(o).geo

    fun mapPoint(o: Offset): MapPoint {
        val x = (o.x - size.width / 2).toDouble()
        val y = (o.y - size.height / 2).toDouble()
        return MapPoint(origin.x + (x * cosB - y * sinB) * unit, origin.y + (x * sinB + y * cosB) * unit)
    }

    /** 畫面上看得到的範圍（扣掉 `insets` 擋住的部分）；地圖旋轉時是包住它的正向方框 */
    fun region(insets: MapInsets = MapInsets()): MapRegion {
        val r = Rect(insets.left, insets.top, max(size.width - insets.right, insets.left + 1), max(size.height - insets.bottom, insets.top + 1))
        val corners = listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight).map { unproject(it) }
        val box = MapRegion.enclosing(corners) ?: MapRegion(center, 0.0, 0.0)
        return box.copy(center = unproject(r.center))
    }

    /** 移動鏡頭，讓 `point` 出現在扣掉 `insets` 之後的正中間 */
    fun centered(on: GeoPoint, insets: MapInsets): MapCamera {
        return placing(on, Offset((insets.left + size.width - insets.right) / 2, (insets.top + size.height - insets.bottom) / 2))
    }

    /** 移動鏡頭，讓 `point` 出現在畫面上的 `at` */
    fun placing(point: GeoPoint, at: Offset): MapCamera {
        val middle = Offset(size.width / 2, size.height / 2)
        return copy(center = copy(center = point).unproject(middle + (middle - at)))
    }

    companion object {
        /** 圖磚邊長（dp）：縮放 0 級時整個世界這麼寬 */
        const val TILE = 512.0

        /** 整個 `region` 都放得進畫面（扣掉 `insets`）的鏡頭，`region` 的中心在正中間 */
        fun fitting(region: MapRegion, size: Size, insets: MapInsets = MapInsets(), bearing: Double = 0.0): MapCamera {
            val w = max(size.width - insets.left - insets.right, 1f)
            val h = max(size.height - insets.top - insets.bottom, 1f)
            val x = max(region.longitudeDelta, 1e-7) / 360
            val y = max(mercatorY(region.south) - mercatorY(region.north), 1e-10)
            val zoom = log2(min(w / (TILE * x), h / (TILE * y))).coerceIn(0.0, 20.0)
            return MapCamera(region.center, zoom, bearing, size).centered(region.center, insets)
        }

        /** 這個緯度上，一個螢幕點等於 `metersPerPoint` 公尺時的縮放級數 */
        fun zoom(metersPerPoint: Double, latitude: Double): Double =
            log2(MapPoint.metersPerPoint(latitude) * MapPoint.worldSize / (TILE * metersPerPoint))
    }
}

/** 兩個方框有沒有重疊（邊緣剛好碰到不算，同 iOS 的 `CGRect.intersects`） */
fun Rect.intersects(other: Rect): Boolean = left < other.right && other.left < right && top < other.bottom && other.top < bottom

/** 往內縮（負值往外擴） */
fun Rect.insetBy(dx: Float, dy: Float): Rect = Rect(left + dx, top + dy, right - dx, bottom - dy)

/** 以 `center` 為中心的方框 */
fun rectAround(center: Offset, size: Size): Rect =
    Rect(center.x - size.width / 2, center.y - size.height / 2, center.x + size.width / 2, center.y + size.height / 2)
