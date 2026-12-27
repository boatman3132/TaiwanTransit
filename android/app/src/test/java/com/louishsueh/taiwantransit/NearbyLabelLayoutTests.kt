package com.louishsueh.taiwantransit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.louishsueh.taiwantransit.feature.nearby.NearbyLabelLayout
import org.junit.Test

/** 附近站牌地圖的站名位置 */
class NearbyLabelLayoutTests {
    private val size = Size(100f, NearbyLabelLayout.labelHeight)

    private fun item(id: String, x: Float, y: Float) = NearbyLabelLayout.Item(id, Offset(x, y), size)

    private fun rect(i: NearbyLabelLayout.Item, sides: Map<String, NearbyLabelLayout.Side>): Rect =
        NearbyLabelLayout.labelRect(i.point, i.size, sides.getValue(i.id))

    private fun Rect.intersects(other: Rect) = overlaps(other)
    private fun Rect.contains(other: Rect) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    @Test
    fun testFarApartStationsKeepLabelOnTop() {
        val sides = NearbyLabelLayout.place(listOf(item("a", 100f, 300f), item("b", 300f, 600f)))
        XCTAssertEqual(sides["a"], NearbyLabelLayout.Side.top)
        XCTAssertEqual(sides["b"], NearbyLabelLayout.Side.top)
    }

    @Test
    fun testCloseStationsMoveLabelsApart() {
        // 兩個站點只差 20pt：第二個標籤不能和第一個重疊，也不能蓋住第一個站點
        val a = item("a", 200f, 300f)
        val b = item("b", 220f, 310f)
        val sides = NearbyLabelLayout.place(listOf(a, b))
        XCTAssertEqual(sides.size, 2, "每個站位都要有標籤")
        XCTAssertFalse(rect(a, sides).intersects(rect(b, sides)))
        XCTAssertFalse(rect(b, sides).intersects(Rect(200f - 12, 300f - 12, 200f + 12, 300f + 12)))
    }

    @Test
    fun testCrowdedStationsAllStillGetLabels() {
        val items = (0 until 8).map { item("s$it", 200f + it % 3 * 5, 300f + it * 4) }
        XCTAssertEqual(NearbyLabelLayout.place(items).size, 8)
    }

    @Test
    fun testNamesAvoidCoveredAreasAndScreenEdges() {
        val screen = Rect(0f, 0f, 400f, 800f)
        val searchBar = Rect(0f, 0f, 400f, 150f)
        // 站點貼著搜尋列下緣：站名不能放上方（會被搜尋列蓋住）
        val a = item("a", 200f, 160f)
        // 站點靠右邊緣：站名不能放右邊（超出畫面）
        val b = item("b", 390f, 500f)
        val sides = NearbyLabelLayout.place(listOf(a, b), bounds = screen, obstacles = listOf(searchBar))
        XCTAssertFalse(rect(a, sides).intersects(searchBar))
        XCTAssertTrue(screen.contains(rect(b, sides)))
    }

    @Test
    fun testOffsetPlacesNameNextToPin() {
        // 站名在上方時，站名底部貼著圖示上緣（中間留 gap）
        val top = NearbyLabelLayout.labelRect(Offset.Zero, size, NearbyLabelLayout.Side.top)
        XCTAssertEqual(top.bottom, -(NearbyLabelLayout.pinSize / 2 + NearbyLabelLayout.gap), 0.01)
        XCTAssertEqual(top.center.x, 0, 0.01)
        val right = NearbyLabelLayout.labelRect(Offset.Zero, size, NearbyLabelLayout.Side.right)
        XCTAssertEqual(right.left, NearbyLabelLayout.pinSize / 2 + NearbyLabelLayout.gap, 0.01)
        XCTAssertEqual(right.center.y, 0, 0.01)
    }
}
