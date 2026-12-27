package com.louishsueh.taiwantransit.ui.map

import android.graphics.Rect as ViewRect
import android.os.Bundle
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper

/**
 * 讓 TalkBack 念得到、點得到地圖上的標示（站點、站名、公車…），等同 iOS 標註的 `accessibilityLabel`。
 * 每個有說明文字（`MapMarker.label`）的標示是一個虛擬的元件，需要時才算位置，平常不花力氣。
 */
internal class MarkerAccessibility(view: View, private val controller: MapController) : ExploreByTouchHelper(view) {
    private val density = view.resources.displayMetrics.density

    /** 標示 → 固定的編號：標示移動、換一批時，TalkBack 停在哪一個才不會跳掉 */
    private val ids = HashMap<String, Int>()
    private var shown: Map<Int, MapMarker> = emptyMap()

    init {
        controller.onLabelsChange = { invalidateRoot() }
    }

    private fun rect(marker: MapMarker): Rect =
        rectAround(controller.camera.project(marker.point) + marker.offset, marker.image.size * marker.scale)

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        val bounds = controller.camera.bounds
        val found = LinkedHashMap<Int, MapMarker>()
        for ((key, marker) in controller.accessibleMarkers) {
            if (bounds.contains(rect(marker).center)) found[ids.getOrPut(key) { ids.size }] = marker
        }
        shown = found
        virtualViewIds += found.keys
    }

    override fun getVirtualViewAt(x: Float, y: Float): Int {
        val at = Offset(x / density, y / density)
        if (shown.isEmpty()) getVisibleVirtualViews(ArrayList())
        return shown.entries.lastOrNull { rect(it.value).contains(at) }?.key ?: HOST_ID
    }

    override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        val marker = shown[virtualViewId]
        // 剛好被收掉的標示：系統規定一定要有內容和範圍
        node.contentDescription = marker?.label ?: ""
        val r = marker?.let(::rect) ?: Rect(0f, 0f, 1f, 1f)
        @Suppress("DEPRECATION")
        node.setBoundsInParent(ViewRect((r.left * density).toInt(), (r.top * density).toInt(), (r.right * density).toInt(), (r.bottom * density).toInt()))
        if (marker != null) node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
    }

    /** 念到時點兩下：和用手指點標示的正中間一樣 */
    override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        val marker = shown[virtualViewId] ?: return false
        if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
        val at = rect(marker).center
        controller.onTap?.invoke(at)
        controller.onConfirmedTap?.invoke(at)
        return true
    }
}
