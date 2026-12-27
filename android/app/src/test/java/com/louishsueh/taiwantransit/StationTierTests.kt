package com.louishsueh.taiwantransit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.rail.THSRNetwork
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.map.MetroRidership
import com.louishsueh.taiwantransit.ui.map.StationDetail
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationTier
import com.louishsueh.taiwantransit.ui.map.StationTierLimits
import com.louishsueh.taiwantransit.ui.map.intersects
import com.louishsueh.taiwantransit.ui.map.tier
import org.junit.Before
import org.junit.Test
import kotlin.math.ceil

/** 地圖縮小時留下哪些車站（`StationTier`） */
class StationTierTests {
    @Before
    fun setUp() = MapTestSupport.useEstimatedText()

    @Test
    fun testZoomingOutOnlyRemovesStations() {
        for (limits in listOf(StationTierLimits.metro, StationTierLimits.tra, StationTierLimits.hsr, StationTierLimits.alishan)) {
            val details = (1..1_000).map { limits.detail(atMetersPerPoint = it.toDouble()) }
            XCTAssertEqual(details.first(), StationDetail.all)
            XCTAssertEqual(details.last(), StationDetail.linesOnly)
            XCTAssertEqual(details, details.sortedDescending(), "縮小時級別只會越來越少")
        }
    }

    @Test
    fun testEachLevelKeepsTheRightTiers() {
        fun shown(detail: StationDetail) = StationTier.entries.filter(detail::shows)
        XCTAssertEqual(shown(StationDetail.all), listOf(StationTier.regular, StationTier.important, StationTier.primary))
        XCTAssertEqual(shown(StationDetail.important), listOf(StationTier.important, StationTier.primary))
        XCTAssertEqual(shown(StationDetail.primary), listOf(StationTier.primary))
        XCTAssertEqual(shown(StationDetail.linesOnly), emptyList<StationTier>())
    }

    @Test
    fun testTRATiersFollowStationGrades() {
        val stations = XCTUnwrap(TRANetwork.shared).stations
        XCTAssertTrue(stations.all { it.grade != null }, "每一站都要有等級")
        XCTAssertEqual(stations.filter { it.tier == StationTier.primary }.map { it.name }.toSet(), setOf("臺北", "臺中", "高雄", "花蓮"))
        val first = stations.filter { it.tier == StationTier.important }.map { it.name }.toSet()
        XCTAssertEqual(first.size, 28)
        XCTAssertTrue(first.containsAll(listOf("基隆", "板橋", "新竹", "嘉義", "臺南", "宜蘭", "臺東")))
    }

    @Test
    fun testHSRTiersFollowStoppingPatterns() {
        fun names(tier: StationTier) = THSRNetwork.shared.stations.filter { it.tier == tier }.map { it.name }.toSet()
        XCTAssertEqual(names(StationTier.primary), setOf("南港", "台北", "板橋", "台中", "左營"), "直達車停靠站")
        XCTAssertEqual(names(StationTier.important), setOf("桃園", "新竹", "嘉義", "台南"), "跳站車多停的站")
        XCTAssertEqual(names(StationTier.regular), setOf("苗栗", "彰化", "雲林"))
    }

    @Test
    fun testMetroTiersFollowRidershipWithinEachNetwork() {
        for (system in XCTUnwrap(MetroNetwork.loadBundled()).systems) {
            val names = system.stations.groupBy { it.name }
            val primary = names.filter { MetroRidership.shared.tier(it.value[0].id) == StationTier.primary }
            XCTAssertEqual(primary.size, ceil(names.size * 0.1).toInt(), system.name)
            for (stations in names.values) {
                XCTAssertEqual(stations.map { MetroRidership.shared.tier(it.id) }.toSet().size, 1, "轉乘站各線要同一級")
            }
        }
        for (id in listOf("TRTC-R10", "TRTC-BL12", "TRTC-BL11", "TRTC-BL18", "TYMC-A1")) {
            XCTAssertEqual(MetroRidership.shared.tier(id), StationTier.primary, id)
        }
        XCTAssertEqual(MetroRidership.shared.tier("TRTC-MK04"), StationTier.regular)
    }

    @Test
    fun testRidershipRankingSumsToSameStation() {
        val system = XCTUnwrap(MetroNetwork.loadBundled()?.systems?.firstOrNull { it.id == "TMRT" })
        val ridership = MetroRidership(system.stations.withIndex().associate { (i, s) -> s.id to i }, listOf(system))
        XCTAssertEqual(ridership.tier(system.stations.last().id), StationTier.primary)
        XCTAssertEqual(ridership.tier(system.stations.first().id), StationTier.regular)
    }

    // MARK: 站名排版

    private val region = MapTestSupport.region
    private val project = MapTestSupport::project
    private val everywhere = Rect(-1e6f, -1e6f, 1e6f, 1e6f)

    private fun candidate(id: String, lon: Double, priority: Double, lat: Double = 25.0) =
        StationNameLayout.Candidate(id = id, name = "站名$id", point = GeoPoint(lat, lon), dotSize = 11f, isKey = true, priority = priority)

    @Test
    fun testBusierStationWinsOverCloserStation() {
        val near = candidate("near", lon = 121.5, priority = 1.0)
        val busy = candidate("busy", lon = 121.5005, priority = 2.0)
        XCTAssertEqual(StationNameLayout.place(listOf(near, busy), region, project = project).map { it.id }, listOf("busy"))
    }

    @Test
    fun testBlockedNameMovesBesideTheStation() {
        val a = candidate("A", lon = 121.5, priority = 2.0)
        val b = candidate("B", lon = 121.502, priority = 1.0)
        val placed = StationNameLayout.placeAround(listOf(b, a), region, everywhere, emptyList(), badge = { Size(it.dotSize, it.dotSize) }, project = project)
        XCTAssertEqual(placed.map { it.candidate.id }, listOf("A", "B"))
        XCTAssertEqual(placed[0].offset.x, 0)
        XCTAssertGreaterThan(placed[0].offset.y, 0, "優先的站名在圓點正下方")
        XCTAssertFalse(placed[0].rect.intersects(placed[1].rect))
    }

    /** 台北車站的字不能蓋掉旁邊的西門；真的太擠時收起來的是人少的站，而且不會留下沒有站名的圓點 */
    @Test
    fun testThinningKeepsTheBusiestStations() {
        fun thin(list: List<StationNameLayout.Candidate>): Map<String, Offset> = StationNameLayout.placeAround(
            list, region, everywhere, emptyList(), badge = { Size(it.dotSize, it.dotSize) }, claimsBadge = { true }, project = project,
        ).associate { it.candidate.id to it.offset }

        val main = candidate("A", lon = 121.5, priority = 3.0)
        val below = candidate("B", lon = 121.5, priority = 2.0, lat = 24.998)
        val placed = thin(listOf(main, below))
        XCTAssertEqual(placed.keys, setOf("A", "B"))
        XCTAssertFalse(placed["A"]?.x == 0f && (placed["A"]?.y ?: 0f) > 0, "正下方是 B 的圓點，要換位置")
        XCTAssertEqual(thin(listOf(main, candidate("C", lon = 121.5005, priority = 1.0))).keys, setOf("A"), "圓點疊在一起時留人多的")
    }
}
