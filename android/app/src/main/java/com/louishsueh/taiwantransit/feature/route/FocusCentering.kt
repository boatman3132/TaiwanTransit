package com.louishsueh.taiwantransit.feature.route

import kotlin.math.max
import kotlin.math.min

/**
 * 抽屜移動時移動整個時刻表，讓定位的站一直停在露出範圍的正中間。
 *
 * 列表的捲動位置是依 `scrolledHeight`（某一段抽屜的露出高度）排好的；抽屜拖曳、放開、收合展開時，
 * 露出高度改變，只用位移補上差距。位移與抽屜高度在同一次排版裡變化，所以整段過程都對得上，
 * 不會像「抽屜先動、列表再捲」那樣跳一下。抽屜停穩後由路線頁把位移換成真正的捲動。
 */
object FocusCenteringOffset {
    /**
     * 露出 `visible` 高度時，列表要往下移多少（負值往上）
     *
     * @param focusCenter 定位的站在列表內容中的中心高度；沒有定位的站為 null
     * @param scrolledHeight 列表目前捲動位置所依據的露出高度
     * @param contentHeight 列表內容的總高度
     */
    fun shift(focusCenter: Float?, scrolledHeight: Float, visible: Float, contentHeight: Float): Float {
        if (focusCenter == null || visible == scrolledHeight) return 0f
        return scrollOffset(focusCenter, scrolledHeight, contentHeight) - scrollOffset(focusCenter, visible, contentHeight)
    }

    /** 露出 `visible` 高度時，讓定位的站在正中間的捲動位置（不超出列表頭尾） */
    fun scrollOffset(focusCenter: Float, visible: Float, contentHeight: Float): Float =
        max(min(focusCenter - visible / 2, contentHeight - visible), 0f)
}
