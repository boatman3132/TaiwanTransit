package com.louishsueh.taiwantransit.feature.nearby

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.ui.map.rectAround
import kotlin.math.ceil

/**
 * 站名的擺放：每個站名試上、下、右、左四個位置，選跟已放好的站名與其他站點重疊最少的；
 * 近的站位先選。不會隱藏任何站名（真的擠不下時選重疊最少的位置）。
 */
object NearbyLabelLayout {
    enum class Side { top, bottom, right, left }

    data class Item(val id: String, val point: Offset, val size: Size)

    const val pinSize = 22f
    const val gap = 2f
    const val nameFontSize = 12f
    const val labelHeight = 16f

    /** 估計站名大小（中文字約一個字寬、英數約半個字寬，加上描邊） */
    fun labelSize(station: NearbyStation): Size {
        val width = station.name.sumOf { (if (it.code < 128) nameFontSize * 0.6f else nameFontSize).toDouble() }
        return Size(ceil(width).toFloat() + 4, labelHeight)
    }

    /** 站名中心相對站點中心的位移 */
    fun offset(side: Side, labelSize: Size): Offset {
        val half = pinSize / 2
        return when (side) {
            Side.top -> Offset(0f, -(half + gap + labelSize.height / 2))
            Side.bottom -> Offset(0f, half + gap + labelSize.height / 2)
            Side.right -> Offset(half + gap + labelSize.width / 2, 0f)
            Side.left -> Offset(-(half + gap + labelSize.width / 2), 0f)
        }
    }

    /** 站名在螢幕上的位置（站點在 `point`） */
    fun labelRect(point: Offset, size: Size, side: Side): Rect = rectAround(point + offset(side, size), size)

    /** `items` 依優先順序（先放的先選位置）。`bounds` 外與 `obstacles` 內的部分都算重疊。 */
    fun place(items: List<Item>, bounds: Rect? = null, obstacles: List<Rect> = emptyList()): Map<String, Side> {
        val pins = items.map { rectAround(it.point, Size(pinSize, pinSize)) }
        val placed = ArrayList<Rect>()
        val result = LinkedHashMap<String, Side>()
        items.forEachIndexed { index, item ->
            var best = Side.top
            var least = Float.POSITIVE_INFINITY
            for (side in Side.entries) {
                val rect = labelRect(item.point, item.size, side)
                var overlap = 0f
                for (other in placed) overlap += area(rect, other)
                pins.forEachIndexed { j, pin -> if (j != index) overlap += area(rect, pin) }
                for (o in obstacles) overlap += area(rect, o)
                if (bounds != null) overlap += rect.width * rect.height - area(rect, bounds)
                if (overlap < least) {
                    best = side
                    least = overlap
                }
                if (overlap == 0f) break
            }
            result[item.id] = best
            placed.add(labelRect(item.point, item.size, best))
        }
        return result
    }

    /** 兩個範圍重疊的面積 */
    private fun area(a: Rect, b: Rect): Float {
        val r = a.intersect(b)
        return if (r.width <= 0 || r.height <= 0) 0f else r.width * r.height
    }
}
