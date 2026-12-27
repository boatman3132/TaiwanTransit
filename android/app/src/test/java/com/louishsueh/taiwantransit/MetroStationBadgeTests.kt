package com.louishsueh.taiwantransit

import androidx.compose.ui.geometry.Offset
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import com.louishsueh.taiwantransit.ui.map.MetroBadgeLayout
import com.louishsueh.taiwantransit.ui.map.MetroBadgeRenderer
import com.louishsueh.taiwantransit.ui.map.MetroBadgeSize
import org.junit.Test
import kotlin.math.abs

/** 地圖上的捷運車站編號牌 */
class MetroStationBadgeTests {
    private fun content(vararg codes: String) =
        MetroBadgeContent(cells = codes.map { MetroBadgeContent.Cell(it, "#E3002C") }, isInterchange = codes.size > 1)

    @Test
    fun testCodeIsSplitIntoTwoLines() {
        XCTAssertEqual(MetroBadgeContent.lines("BL12"), listOf("BL", "12"))
        XCTAssertEqual(MetroBadgeContent.lines("R01"), listOf("R", "01"))
        XCTAssertEqual(MetroBadgeContent.lines("R22A"), listOf("R", "22A"))
        XCTAssertEqual(MetroBadgeContent.lines("103a"), listOf("103a"))
    }

    @Test
    fun testTimeBoxIsTheSameSizeForEveryStation() {
        val codeSize = MetroBadgeRenderer.size(content("R09"), MetroBadgeSize.regular)
        val interchange = content("R10", "BL12").copy(value = MetroBadgeContent.Value("25", "元"))
        val normal = content("R09").copy(value = MetroBadgeContent.Value("3", "分"))
        for (size in listOf(MetroBadgeSize.regular, MetroBadgeSize.small)) {
            XCTAssertEqual(MetroBadgeRenderer.size(interchange, size), MetroBadgeRenderer.size(normal, size))
            XCTAssertEqual(MetroBadgeRenderer.image(interchange, size).size, MetroBadgeRenderer.image(normal, size).size)
        }
        XCTAssertEqual(MetroBadgeRenderer.size(normal, MetroBadgeSize.regular), codeSize, "寫時間時框和站碼一樣大")
    }

    /** `stations`：畫面上的 x、實際往東幾公尺 */
    private fun fit(vararg stations: Pair<Int, Int>): List<Offset>? = MetroBadgeLayout.fitAll(
        stations.map { (x, meters) ->
            MetroBadgeLayout.FitItem(Offset(x.toFloat(), 100f), GeoPoint(lat = 25.0, lon = 121.5 + meters / 100_900.0), content("R10"))
        },
        MetroBadgeSize.regular,
    )

    @Test
    fun testCodesShowOnlyWhenEveryStationFits() {
        XCTAssertEqual(fit(0 to 0, 40 to 1000, 80 to 2000), listOf(Offset.Zero, Offset.Zero, Offset.Zero))
        XCTAssertNil(fit(0 to 0, 6 to 1000, 12 to 2000, 18 to 3000, 100 to 9000), "有一站放不下就全部不顯示")
    }

    /** 同一個地方的兩站（十四張的環狀線與安坑輕軌）再怎麼放大都會重疊，要把其中一個挪開 */
    @Test
    fun testStationsAtTheSamePlaceAreMovedApart() {
        val offsets = XCTUnwrap(fit(0 to 0, 2 to 30, 80 to 1200))
        XCTAssertEqual(offsets[0], Offset.Zero)
        XCTAssertGreaterThan(abs(offsets[1].x) + abs(offsets[1].y), 18)
        XCTAssertEqual(offsets[2], Offset.Zero)
    }

    @Test
    fun testOverlappingBadgesShrink() {
        val c = content("R10")
        val spots = listOf("a" to 100f, "b" to 112f, "c" to 200f).map { (id, x) -> MetroBadgeLayout.Spot(id, Offset(x, 100f), c) }
        val placed = MetroBadgeLayout.place(spots, MetroBadgeSize.regular, avoiding = emptyList())
        XCTAssertEqual(placed["a"]?.size, MetroBadgeSize.regular, "排前面的優先")
        XCTAssertNotEqual(placed["b"]?.size, MetroBadgeSize.regular)
        XCTAssertEqual(placed["c"]?.size, MetroBadgeSize.regular)
    }

    @Test
    fun testEveryBundledStationHasACode() {
        for (system in XCTUnwrap(MetroNetwork.loadBundled()).systems) {
            for (station in system.stations) XCTAssertFalse(MetroBadgeContent.lines(station.code).isEmpty(), station.name)
        }
    }
}
