package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.movingStops
import com.louishsueh.taiwantransit.core.stopNamesInOrder
import com.louishsueh.taiwantransit.feature.home.HomeGroupLocator
import com.louishsueh.taiwantransit.feature.home.HomeViewModel
import com.louishsueh.taiwantransit.feature.route.FocusCenteringOffset
import com.louishsueh.taiwantransit.feature.route.RouteDetailViewModel
import com.louishsueh.taiwantransit.model.*
import com.louishsueh.taiwantransit.net.*
import com.louishsueh.taiwantransit.persistence.*
import com.louishsueh.taiwantransit.provider.*
import com.louishsueh.taiwantransit.provider.bike.*
import com.louishsueh.taiwantransit.provider.metro.*
import com.louishsueh.taiwantransit.provider.rail.*
import com.louishsueh.taiwantransit.provider.taipei.*
import com.louishsueh.taiwantransit.provider.tdx.*
import com.louishsueh.taiwantransit.provider.timetable.*
import com.louishsueh.taiwantransit.ui.*
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import com.louishsueh.taiwantransit.util.*
import java.time.Instant
import java.util.UUID
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.junit.*

@Serializable
private class FlexSample(val a: FlexString, val b: FlexString, val c: FlexString? = null)

class CoreTests {

    // MARK: Gunzip

    @Test
    fun testGunzipDecompressesRealFeed(): Unit = runBlocking {
        val gz = Fixture.data("tp_estimate.json.gz")
        XCTAssertTrue(Gunzip.isGzip(gz))
        val plain = Gunzip.decompress(gz)
        val json = TransitJson.parseToJsonElement(plain.decodeToString()) as JsonObject
        XCTAssertNotNil(json["BusInfo"])
    }

    @Test
    fun testGunzipPassesThroughPlainData(): Unit = runBlocking {
        val data = """{"a":1}""".toByteArray()
        XCTAssertEqual(Gunzip.decompress(data), data)
    }

    // MARK: Formatting

    @Test
    fun testFormatting(): Unit = runBlocking {
        XCTAssertEqual(Fmt.hhmm("0440"), "04:40")
        XCTAssertEqual(Fmt.headway("0715"), "7-15 分")
        XCTAssertEqual(Fmt.headway("1010"), "10 分")
        XCTAssertNil(Fmt.headway("0000"))
        XCTAssertEqual(Fmt.distance(155.4), "155m")
        XCTAssertEqual(Fmt.distance(1234.0), "1.2km")
        XCTAssertEqual(Fmt.minutesOfDay("08:05"), 485)
        XCTAssertEqual(Fmt.duration(minutes = 135), "2 小時 15 分")
        XCTAssertEqual(Fmt.price(31), "$31")
        XCTAssertEqual(Fmt.price(1350), "$1,350")
    }

    @Test
    fun testFlexString(): Unit = runBlocking {
        val t = HTTPClient.decode<FlexSample>( """{"a": 12, "b": "34", "c": null}""".toByteArray())
        XCTAssertEqual(t.a.int, 12)
        XCTAssertEqual(t.b.int, 34)
        XCTAssertNil(t.c)
    }

    @Test
    fun testWKTParsing(): Unit = runBlocking {
        val pts = WKT.parsePoints("LINESTRING(121.5 25.0, 121.6 25.1,121.7 25.2)")
        XCTAssertEqual(pts.count, 3)
        XCTAssertEqual(pts[0], GeoPoint(lat = 25.0, lon = 121.5))
        val multi = WKT.parsePoints("MULTILINESTRING((121.5 25.0, 121.6 25.1),(121.7 25.2, 121.8 25.3))")
        XCTAssertEqual(multi.count, 4)
    }

    @Test
    fun testDistance(): Unit = runBlocking {
        val a = GeoPoint(lat = 25.0478, lon = 121.5170)
        val b = GeoPoint(lat = 25.0330, lon = 121.5654) // 台北 101 附近
        XCTAssertEqual(a.distance(to = b), 5_150, 300)
    }

    // MARK: Arrival display

    @Test
    fun testArrivalDisplay(): Unit = runBlocking {
        XCTAssertEqual(ArrivalState.Seconds(30).display().text, "進站中")
        XCTAssertEqual(ArrivalState.Seconds(30).display().tone, ArrivalTone.arriving)
        XCTAssertEqual(ArrivalState.Seconds(150).display().text, "將到站")
        XCTAssertEqual(ArrivalState.Seconds(150).display().tone, ArrivalTone.approaching)
        XCTAssertEqual(ArrivalState.Seconds(330).display(), ArrivalDisplay(text = "5", unit = "分", tone = ArrivalTone.normal))
        XCTAssertEqual(ArrivalState.NotDeparted(null).display().text, "未發車")
        XCTAssertEqual(ArrivalState.LastBusPassed.display().text, "末班駛離")
        XCTAssertEqual(ArrivalState.NotOperating.display().text, "未營運")
        XCTAssertLessThan(ArrivalState.Seconds(999).sortValue, ArrivalState.NotDeparted(null).sortValue)
    }

    @Test
    fun testArrivalKeyedPrefersEarliest(): Unit = runBlocking {
        val list = listOf(
            StopArrival(routeProviderID = "R", stopID = "S", direction = 0, state = ArrivalState.Seconds(600)),
            StopArrival(routeProviderID = "R", stopID = "S", direction = 0, state = ArrivalState.Seconds(120)),
            StopArrival(routeProviderID = "R", stopID = "T", direction = 0, state = ArrivalState.NotOperating))
        val keyed = list.keyed()
        XCTAssertEqual(keyed[ArrivalKey(routeProviderID = "R", stopID = "S")], ArrivalState.Seconds(120))
        XCTAssertEqual(keyed[ArrivalKey(routeProviderID = "R", stopID = "T")], ArrivalState.NotOperating)
    }

    @Test
    fun testSearchRanking(): Unit = runBlocking {
        fun r(n: String): BusRoute {
            return BusRoute(source = BusSource.taipeiOpenData, providerID = n, name = n, departure = "", destination = "", city = "Taipei", cityName = "", operatorName = "")
        }
        val ranked = RouteSearchRanking.rank(listOf(r("1307"), r("307西藏三民"), r("307"), r("紅3"), r("30")), keyword = "307")
        XCTAssertEqual(ranked.map { it.name }, listOf("307", "307西藏三民", "1307"))
    }

    @Test
    fun testHeadsign(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.tdx, providerID = "TPE1", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "臺北市", operatorName = "")
        XCTAssertEqual(route.headsign(direction = 0), "往撫遠街")
        XCTAssertEqual(route.headsign(direction = 1), "往板橋")
    }

    // MARK: Favorites persistence

    @Test
    fun testFavoritesRoundTrip(): Unit = runBlocking {
        val defaults = MemoryStore()
        XCTAssertEqual(FavoritesPersistence.load(defaults).groups.count, 2)
        val route = BusRoute(source = BusSource.taipeiOpenData, providerID = "16111", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "雙北", operatorName = "臺北客運")
        val data = FavoritesData.initial.let { it.copy(items = it.items + FavoriteItem(id = UUID.randomUUID(), groupID = FavoritesData.favoritesGroupID, route = route, stopID = "153800", stopName = "行政院", direction = 0, addedAt = Instant.now())) }
        FavoritesPersistence.save(data, defaults)
        val loaded = FavoritesPersistence.load(defaults)
        XCTAssertEqual(loaded.items.count, 1)
        XCTAssertEqual(loaded.items.firstOrNull()?.headsign, "往撫遠街")
        XCTAssertEqual(loaded.items(FavoritesData.homeGroupID).count, 0)
    }

    @Test
    fun testDefaultGroupFoundByName() {
        val (data, id) = FavoritesData.initial.ensuringDefaultGroup()
        XCTAssertEqual(id, FavoritesData.favoritesGroupID)
        XCTAssertEqual(data.groups.count, 2)

        // 原本的「最愛」被改名後，會新建一個「最愛」放在最前面
        val changed = data.copy(groups = listOf(data.groups[0].copy(name = "上班")) + data.groups.drop(1))
        val (withNew, newID) = changed.ensuringDefaultGroup()
        XCTAssertNotEqual(newID, FavoritesData.favoritesGroupID)
        XCTAssertEqual(withNew.groups.map { it.name }, listOf("最愛", "上班", "回家"))
        XCTAssertEqual(withNew.ensuringDefaultGroup().second, newID)

        // 使用者自己建的「最愛」（不是原本的 ID）也算
        val renamed = FavoritesData(groups = listOf(FavoriteGroup(UUID.randomUUID(), "回家"), FavoriteGroup(UUID.randomUUID(), "最愛", "⭐️")), items = emptyList())
        val (same, sameID) = renamed.ensuringDefaultGroup()
        XCTAssertEqual(sameID, renamed.groups[1].id)
        XCTAssertEqual(same.groups.count, 2)
    }

    // MARK: TDX helpers

    @Test
    fun testTDXURLEncoding(): Unit = runBlocking {
        val url = XCTUnwrap(TDXClient.url(path = "basic/v2/Bus/Route/City/Taipei/${TDXClient.segment("紅5")}",
                                              query = mapOf("\$filter" to "contains(RouteName/Zh_tw,'紅5')", "\$top" to "10")))
        val s = url.toString()
        XCTAssertTrue(s.startsWith("https://tdx.transportdata.tw/api/basic/v2/Bus/Route/City/Taipei/%E7%B4%855?"))
        XCTAssertTrue(s.contains("\$format=JSON"))
        XCTAssertTrue(s.contains("\$top=10"))
        XCTAssertTrue(s.contains("\$filter=contains%28RouteName%2FZh_tw%2C%27%E7%B4%855%27%29"))
        XCTAssertEqual(TDXClient.literal("O'Neil"), "'O''Neil'")
    }

    @Test
    fun testTDXCityFromUID(): Unit = runBlocking {
        XCTAssertEqual(TDXCity.forUID("TPE10723"), TDXCity.Taipei)
        XCTAssertEqual(TDXCity.forUID("NWT157462"), TDXCity.NewTaipei)
        XCTAssertEqual(TDXCity.forUID("THB1815"), TDXCity.InterCity)
        XCTAssertNil(TDXCity.forUID("XYZ1"))
        XCTAssertEqual(TDXCity.InterCity.busPathComponent, "InterCity")
        XCTAssertEqual(TDXCity.Kaohsiung.busPathComponent, "City/Kaohsiung")
    }

    @Test
    fun testChunked(): Unit = runBlocking {
        XCTAssertEqual(listOf(1, 2, 3, 4, 5).chunked(2), listOf(listOf(1, 2), listOf(3, 4), listOf(5)))
    }

}

// MARK: - 虛擬站

class VirtualStopTests {
    fun stop(id: String, name: String, lon: Double): BusStop {
        return BusStop(id = id, name = name, location = GeoPoint(lat = 25.0, lon = lon), sequence = 0, stationID = null)
    }

    fun bus(plate: String, at: String?, direction: Int?): BusVehicle {
        val stopID = at
        return BusVehicle(plate = plate, direction = direction, location = null, stopID = stopID, isAtStop = true, isAccessible = false, heading = null)
    }

    private val detail: RouteDetail get() {
        val stops = listOf(stop("a", "國道3號50Km(虛擬站不停靠)", lon = 121.1), stop("b", "大學城", lon = 121.2),
                     stop("c", "國道3號46Km(虛擬站不停靠)", lon = 121.3), stop("d", "國道3號42Km(虛擬站不停靠)", lon = 121.4),
                     stop("e", "鄧公里", lon = 121.5))
        val route = BusRoute(source = BusSource.tdx, providerID = "NWT1", name = "932", departure = "", destination = "",
                             city = "NewTaipei", cityName = "", operatorName = "")
        return RouteDetail(route = route, directions = listOf(
            RouteDirection(direction = 0, headsign = "", stops = stops, shape = stops.map { it.location }),
            RouteDirection(direction = 1, headsign = "", stops = listOf(stop("z", "大學城", lon = 121.2)), shape = emptyList())))
    }

    @Test
    fun testVirtualStopsAreRemovedButShapeIsKept(): Unit = runBlocking {
        val (result, _) = SkippedStops.remove(detail)
        XCTAssertEqual(result.directions[0].stops.map { it.id }, listOf("b", "e"))
        XCTAssertEqual(result.directions[0].shape.count, 5, "路線照樣沿著國道畫")
        XCTAssertEqual(result.directions[1], detail.directions[1])
    }

    @Test
    fun testBusAtVirtualStopMovesToPreviousRealStop(): Unit = runBlocking {
        val (_, skipped) = SkippedStops.remove(detail)
        val moved = skipped.relocate(listOf(bus("1", at = "d", direction = 0), bus("2", at = "a", direction = 0),
                                      bus("3", at = "e", direction = 0), bus("4", at = "c", direction = null),
                                      bus("5", at = null, direction = 0)))
        XCTAssertEqual(moved.map { it.stopID }, listOf("b", "b", "e", "b", null), "前面沒有實際停靠的站時用下一站")
        XCTAssertEqual(moved.map { it.isAtStop }, listOf(false, false, true, false, true))
    }


    @Test
    fun testFavoritesSortedByArrival(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.tdx, providerID = "TPE1", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "臺北市", operatorName = "")
        fun item(stop: String): FavoriteItem {
            return FavoriteItem(id = UUID.randomUUID(), groupID = FavoritesData.favoritesGroupID, route = route, stopID = stop, stopName = stop, direction = 0, addedAt = Instant.now())
        }
        val items = listOf("A", "B", "C", "D", "E").map(::item)
        val arrivals: Map<ArrivalKey, ArrivalState> = mapOf(
            items[0].key to ArrivalState.Seconds(600),
            items[1].key to ArrivalState.NotOperating,
            items[2].key to ArrivalState.Seconds(30),
            // D 沒有資料
            items[4].key to ArrivalState.Seconds(600))
        val sorted = HomeViewModel.sortedByArrival(items, arrivals)
        XCTAssertEqual(sorted.map { it.stopID }, listOf("C", "A", "E", "B", "D"))
        // 還沒有任何到站資料時維持原順序
        XCTAssertEqual(HomeViewModel.sortedByArrival(items, emptyMap()).map { it.stopID }, listOf("A", "B", "C", "D", "E"))
    }

    @Test
    fun testFavoritesGroupedByStop(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.tdx, providerID = "TPE1", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "臺北市", operatorName = "")
        fun item(stopID: String, name: String): FavoriteItem {
            return FavoriteItem(id = UUID.randomUUID(), groupID = FavoritesData.favoritesGroupID, route = route, stopID = stopID, stopName = name, direction = 0, addedAt = Instant.now())
        }
        // 自訂順序：士林、劍潭、士林、捷運站、劍潭
        val items = listOf(item("1", "士林"), item("2", "劍潭"), item("3", "士林"), item("4", "捷運站"), item("5", "劍潭"))
        val arrivals: Map<ArrivalKey, ArrivalState> = mapOf(
            items[0].key to ArrivalState.Seconds(600),
            items[2].key to ArrivalState.Seconds(60),
            items[1].key to ArrivalState.Seconds(300),
            items[4].key to ArrivalState.Seconds(120))
        val sections = HomeViewModel.stopSections(items, arrivals)
        // 站的順序照第一次出現的位置；每站內最快到站在前
        XCTAssertEqual(sections.map { it.stopName }, listOf("士林", "劍潭", "捷運站"))
        XCTAssertEqual(sections[0].items.map { it.stopID }, listOf("3", "1"))
        XCTAssertEqual(sections[1].items.map { it.stopID }, listOf("5", "2"))
        XCTAssertEqual(sections[2].items.map { it.stopID }, listOf("4"))
        XCTAssertTrue(HomeViewModel.stopSections(emptyList(), emptyMap()).isEmpty())
    }

    @Test
    fun testFavoritesMoveStops(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.tdx, providerID = "TPE1", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "臺北市", operatorName = "")
        fun item(stopID: String, name: String): FavoriteItem {
            return FavoriteItem(id = UUID.randomUUID(), groupID = FavoritesData.favoritesGroupID, route = route, stopID = stopID, stopName = name, direction = 0, addedAt = Instant.now())
        }
        // 自訂順序：士林國中、捷運士林站交錯加入
        val items = listOf(item("1", "士林國中"), item("2", "捷運士林站"), item("3", "士林國中"), item("4", "陽明高中"), item("5", "捷運士林站"))
        XCTAssertEqual(items.stopNamesInOrder, listOf("士林國中", "捷運士林站", "陽明高中"))

        // 捷運士林站拖到最上面：同一站的路線整批移動，站內順序不變
        val moved = items.movingStops(setOf(1), 0)
        XCTAssertEqual(moved.map { it.stopID }, listOf("2", "5", "1", "3", "4"))
        XCTAssertEqual(HomeViewModel.stopSections(moved, emptyMap()).map { it.stopName }, listOf("捷運士林站", "士林國中", "陽明高中"))

        // 士林國中拖到最下面
        XCTAssertEqual(items.movingStops(setOf(0), 3).stopNamesInOrder,
                       listOf("捷運士林站", "陽明高中", "士林國中"))
    }

    @Test
    fun testHomeGroupLocatorPicksMainStopAndNearestGroup(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.tdx, providerID = "TPE1", name = "307", departure = "板橋", destination = "撫遠街", city = "Taipei", cityName = "臺北市", operatorName = "")
        fun item(stop: String, name: String): FavoriteItem {
            return FavoriteItem(id = UUID.randomUUID(), groupID = UUID.randomUUID(), route = route, stopID = stop, stopName = name, direction = 0, addedAt = Instant.now())
        }
        // 「陽明高中」三條路線（不同站牌 ID）比「士林」多 → 代表站是陽明高中
        val items = listOf(item("1", "士林"), item("2", "陽明高中"), item("3", "陽明高中"), item("4", "陽明高中"))
        XCTAssertEqual(HomeGroupLocator.mainStop(items)?.stopName, "陽明高中")
        XCTAssertEqual(HomeGroupLocator.mainStop(listOf(item("1", "A"), item("2", "B")))?.stopName, "A")
        XCTAssertNil(HomeGroupLocator.mainStop(emptyList()))

        val near = UUID.randomUUID()
        val far = UUID.randomUUID()
        val here = GeoPoint(lat = 25.0950, lon = 121.5250)
        val stops = listOf(
            HomeGroupLocator.Stop(far, GeoPoint(lat = 25.0930, lon = 121.5260)), // 約 240 m
            HomeGroupLocator.Stop(near, GeoPoint(lat = 25.0952, lon = 121.5251)), // 約 25 m
        )
        XCTAssertEqual(HomeGroupLocator.nearestGroup(stops, here), near)
        // 都超過 1 公里就不自動切換
        XCTAssertNil(HomeGroupLocator.nearestGroup(stops, GeoPoint(lat = 25.0478, lon = 121.5170)))
    }

    @Test
    fun testFocusStaysCenteredWhileDraggingSheet(): Unit = runBlocking {
        val row = 64f
        val content = row * 30 + 60
        val center = row * 10 + row / 2          // 第 11 站
        fun onScreen(visible: Float, rest: Float): Float {
            // 定位的站在露出範圍中的高度＝中心 − 停住時的捲動位置 ＋ 位移
            val resting = FocusCenteringOffset.scrollOffset(center, rest, content)
            val shift = FocusCenteringOffset.shift(center, rest,
                                                   visible, content)
            return center - resting + shift
        }
        // 從第一段往上拉、從第二段往下拉，站都在露出範圍的正中間
        for (visible in listOf(64f, 100f, 200f, 320f)) {
            XCTAssertEqual(onScreen(visible, rest = row), visible / 2, 0.01)
            XCTAssertEqual(onScreen(visible, rest = row * 5), visible / 2, 0.01)
        }
        // 停住時不位移
        XCTAssertEqual(FocusCenteringOffset.shift(center, row, row, content), 0f)
        // 沒有定位的站不位移
        XCTAssertEqual(FocusCenteringOffset.shift(null, row, 164f, content), 0f)
        // 第一站：上面沒有站可以露出，列表不往下移（不露出空白）
        XCTAssertEqual(FocusCenteringOffset.shift(row / 2, row, row * 5, content), 0f)
    }

    @Test
    fun testUnservedStopsAreHiddenUntilServedAgain(): Unit = runBlocking {
        val stops = listOf(stop("a", "福林國小", lon = 121.530), stop("b", "士林官邸(中正)", lon = 121.533), stop("c", "泰北國際雙語學校", lon = 121.535))
        val route = BusRoute(source = BusSource.taipeiOpenData, providerID = "557", name = "557", departure = "", destination = "",
                             city = "Taipei", cityName = "", operatorName = "")
        val full = RouteDetail(route = route, directions = listOf(RouteDirection(direction = 0, headsign = "", stops = stops, shape = stops.map { it.location })))
        val model = RouteDetailViewModel(route, "b", 0)
        model.fullDetail = full
        model.detail = full

        model.arrivals = mapOf("a" to ArrivalState.Seconds(60), "b" to ArrivalState.NoStop, "c" to ArrivalState.Seconds(300))
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops?.map { it.id }, listOf("a", "c"))
        XCTAssertEqual(model.currentDirection?.shape?.size, 3, "路線線型不變")
        XCTAssertEqual(model.focusStopID, "c", "定位換到最近的站")
        XCTAssertEqual(model.unservedFocusMoves, 1)

        model.arrivals = model.arrivals + ("b" to ArrivalState.Seconds(120))
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops?.map { it.id }, listOf("a", "b", "c"))
        XCTAssertEqual(model.focusStopID, "c")

        model.arrivals = mapOf("a" to ArrivalState.NoStop, "b" to ArrivalState.NoStop, "c" to ArrivalState.NoStop)
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops?.size, 3, "整個方向都不停靠時照樣列出")
    }

    @Test
    fun testStopsSkippedByRemainingBuses(): Unit = runBlocking {
        val stops = (0 until 6).map { stop("$it", "站$it", lon = 121.5 + it * 0.01) }
        fun unserved(states: List<ArrivalState>): List<String> {
            return RouteDetailViewModel.unservedStopIDs(stops, stops.map { it.id }.zip(states).toMap()).sorted()
        }
        // 北環幹線 21:05：遠雄商舟大樓 27 分，士科路、文承承信路口末班駛離，兒童新樂園 35 秒
        XCTAssertEqual(unserved(listOf(ArrivalState.Seconds(1556), ArrivalState.Seconds(1596), ArrivalState.LastBusPassed, ArrivalState.LastBusPassed, ArrivalState.Seconds(35), ArrivalState.Seconds(90))), listOf("2", "3"))
        XCTAssertEqual(unserved(listOf(ArrivalState.NotDeparted(null), ArrivalState.LastBusPassed, ArrivalState.Seconds(30), ArrivalState.Seconds(60), ArrivalState.Seconds(90), ArrivalState.Seconds(120))), listOf("1"))
        // 末班車已經開到第 3 站：前兩站沒有車了，照樣顯示
        XCTAssertEqual(unserved(listOf(ArrivalState.LastBusPassed, ArrivalState.LastBusPassed, ArrivalState.LastBusPassed, ArrivalState.Seconds(30), ArrivalState.Seconds(60), ArrivalState.Seconds(90))), emptyList<Any>())
        XCTAssertEqual(unserved(List(6) { ArrivalState.LastBusPassed }), emptyList<Any>())
        // 暫時裁撤的站標「未營運」；整條路線今天都沒開就不略過
        XCTAssertEqual(unserved(listOf(ArrivalState.NotOperating, ArrivalState.Seconds(30), ArrivalState.Seconds(60), ArrivalState.NotOperating, ArrivalState.Seconds(90), ArrivalState.Seconds(120))), listOf("0", "3"))
        XCTAssertEqual(unserved(List(6) { ArrivalState.NotOperating }), emptyList<Any>())
    }

    @Test
    fun testMetroLayerForRouteMapHasNoTRAStations(): Unit = runBlocking {
        XCTAssertFalse(TransitStationMark.metro.isEmpty())
        XCTAssertTrue(TransitStationMark.metro.all { it.id.startsWith("metro-") })
        XCTAssertGreaterThan(TransitStationMark.all.size, TransitStationMark.metro.size)
        XCTAssertFalse(TransitMapLayers.metroLines.lines.isEmpty())
    }
}
