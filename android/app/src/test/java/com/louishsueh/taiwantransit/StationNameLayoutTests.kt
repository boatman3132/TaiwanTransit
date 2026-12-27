package com.louishsueh.taiwantransit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapFont
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapText
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import org.junit.Before
import org.junit.Test

/** 所有地圖共用的站名規則（`StationNameLayout`） */
class StationNameLayoutTests {
    private val region = MapTestSupport.region
    private val project = MapTestSupport::project

    @Before
    fun setUp() = MapTestSupport.useEstimatedText()

    private fun candidate(id: String, lat: Double, lon: Double, key: Boolean = false) =
        StationNameLayout.Candidate(id = id, name = "站名$id", point = GeoPoint(lat, lon), dotSize = 11f, isKey = key)

    @Test
    fun testOverlappingNamesKeepOnlyOne() {
        val a = candidate("A", lat = 25.0, lon = 121.5)
        val b = candidate("B", lat = 25.0, lon = 121.5005) // 畫面上只差 5pt
        val shown = StationNameLayout.place(listOf(a, b), region, project = project)
        XCTAssertEqual(shown.map { it.id }, listOf("A"))
    }

    @Test
    fun testKeyStationWinsOverCloserStation() {
        val near = candidate("near", lat = 25.0, lon = 121.5)
        val key = candidate("key", lat = 25.0, lon = 121.5005, key = true)
        val shown = StationNameLayout.place(listOf(near, key), region, project = project)
        XCTAssertEqual(shown.map { it.id }, listOf("key"))
    }

    @Test
    fun testFarApartNamesAllShow() {
        val names = (0 until 5).map { candidate("$it", lat = 25.0 - it * 0.004, lon = 121.5) }
        val shown = StationNameLayout.place(names, region, project = project)
        XCTAssertEqual(shown.map { it.id }.toSet(), names.map { it.id }.toSet())
    }

    @Test
    fun testStationsOutsideTheMapAreSkipped() {
        val inside = candidate("in", lat = 25.0, lon = 121.5)
        val outside = candidate("out", lat = 26.0, lon = 121.5)
        val shown = StationNameLayout.place(listOf(inside, outside), region, project = project)
        XCTAssertEqual(shown.map { it.id }, listOf("in"))
    }

    @Test
    fun testObstaclesHideNames() {
        val a = candidate("A", lat = 25.0, lon = 121.5)
        val blocker = StationNameStyle.rect(name = a.name, dotSize = a.dotSize, at = project(a.point))
        val shown = StationNameLayout.place(listOf(a), region, avoiding = listOf(blocker), project = project)
        XCTAssertTrue(shown.isEmpty())
    }

    @Test
    fun testNameSitsJustBelowTheDot() {
        val rect = StationNameStyle.rect(name = "台北車站", dotSize = 15f, at = Offset(100f, 100f))
        XCTAssertEqual(rect.top, 100 + 7.5 + StationNameStyle.gap)
        XCTAssertEqual(rect.center.x, 100, 0.01)
    }

    // MARK: 太擠時收掉次要的站名（iOS 版由 MapKit 自己收）

    /** 一點代表 1 公尺的地圖，畫面中央是（25, 121.5） */
    private val camera = MapCamera(GeoPoint(25.0, 121.5), zoom = MapCamera.zoom(1.0, 25.0), bearing = 0.0, size = Size(400f, 800f))

    /** 畫面上 `at` 這個位置、寬 60 高 15 的站名 */
    private fun name(id: String, at: Offset) = MapMarker(id, camera.unproject(at), MapImage("test", Size(60f, 15f)) {})

    private fun shown(vararg names: MapMarker, required: List<Rect> = emptyList()) = StationNameLayout.declutter(camera, names.toList(), required).map { it.id }

    @Test
    fun testCrowdedNamesAreRemovedFromTheNorth() {
        val south = name("south", Offset(200f, 420f))
        val north = name("north", Offset(200f, 400f)) // 只隔 5 點
        XCTAssertEqual(shown(north, south), listOf("south"), "由南往北放，太近的後放、不顯示")
        val far = name("far", Offset(200f, 390f)) // 隔 15 點
        XCTAssertEqual(shown(far, south), listOf("south", "far"))
        val beside = name("beside", Offset(262f, 420f)) // 左右只隔 2 點
        XCTAssertEqual(shown(beside, south).size, 1)
    }

    @Test
    fun testRemovedNamesDoNotBlockOthers() {
        val south = name("south", Offset(200f, 440f))
        val middle = name("middle", Offset(200f, 420f))
        val north = name("north", Offset(200f, 400f))
        XCTAssertEqual(shown(north, middle, south), listOf("south", "north"), "中間那個沒顯示，北邊的就放得下")
    }

    @Test
    fun testRequiredMarkersHideNames() {
        val a = name("a", Offset(200f, 400f))
        XCTAssertEqual(shown(a, required = listOf(Rect(150f, 380f, 250f, 390f))), emptyList<String>())
        XCTAssertEqual(shown(a, required = listOf(Rect(150f, 340f, 250f, 380f))), listOf("a"))
    }

    /** 中文和英數之間會多留一點空（同 iOS 26 的系統字型） */
    @Test
    fun testMixedNamesAreWider() {
        val font = MapFont(12f, 600)
        XCTAssertEqual(MapText.width("台北", font), 24, 0.01)
        XCTAssertEqual(MapText.width("台北101", font), 24 + 3 * 0.58 * 12 + 12 / 8.0, 0.01)
    }
}
