package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.bike.BikeModel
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
import com.louishsueh.taiwantransit.util.*
import kotlin.math.*
import kotlinx.coroutines.*
import org.junit.*

/// 雙北分流：TDX 代碼 ↔ 開放資料代碼轉換、站序與附近站牌轉成 TDX 格式、新北 YouBike 解析。
class TwinCityOpenDataTests {
    fun loadStatic(): TPStaticData {
        return TPParser.buildStatic(routeData = Fixture.data("tp_route.json"),
                                 stopData = Fixture.data("tp_stop.json"),
                                 locationData = Fixture.data("tp_location.json"))
    }

    fun tdxRoute307(): BusRoute {
        return TwinCityBus.tdxRoute(XCTUnwrap(loadStatic().routes[16111]), city = TDXCity.Taipei)
    }

    @Test
    fun testTargetMapping(): Unit = runBlocking {
        val tpe = TwinCityBus.target(uid = "TPE16111")
        XCTAssertEqual(tpe?.city, TDXCity.Taipei)
        XCTAssertEqual(tpe?.id, 16111)
        XCTAssertTrue(tpe?.store === TaipeiOpenDataStore.shared)

        val nwt = TwinCityBus.target(uid = "NWT10511")
        XCTAssertEqual(nwt?.city, TDXCity.NewTaipei)
        XCTAssertEqual(nwt?.id, 10511)
        XCTAssertTrue(nwt?.store === TaipeiOpenDataStore.newTaipei)

        XCTAssertNil(TwinCityBus.target(uid = "KHH100"), "雙北以外仍查 TDX")
        XCTAssertNil(TwinCityBus.target(uid = "THB1817"), "公路客運仍查 TDX")
        XCTAssertNil(TwinCityBus.target(uid = "TPEabc"), "代碼不是數字就不分流")

        XCTAssertEqual(TwinCityBus.rawID("TPE123", city = TDXCity.Taipei), 123)
        XCTAssertNil(TwinCityBus.rawID("NWT123", city = TDXCity.Taipei))
    }

    @Test
    fun testRouteConvertedToTDXFormat(): Unit = runBlocking {
        val route = tdxRoute307()
        XCTAssertEqual(route.source, BusSource.tdx)
        XCTAssertEqual(route.providerID, "TPE16111")
        XCTAssertEqual(route.city, "Taipei")
        XCTAssertEqual(route.cityName, "臺北市")
        XCTAssertEqual(route.name, "307")
        XCTAssertEqual(TDXCity.forUID(route.providerID), TDXCity.Taipei)
        XCTAssertTrue(route.details.any { it.title == "營運業者" }, "保留開放資料的首末班、業者等資訊")
    }

    @Test
    fun testDirectionsUseTDXStopIDs(): Unit = runBlocking {
        val data = loadStatic()
        val route = tdxRoute307()
        val target = XCTUnwrap(TwinCityBus.target(uid = route.providerID))
        val dirs = XCTUnwrap(TwinCityBus.directions(route, target, data))
        XCTAssertEqual(dirs.map { it.direction }, listOf(0, 1))
        XCTAssertEqual(dirs[0].headsign, "往撫遠街")
        XCTAssertEqual(dirs[1].headsign, "往板橋")
        for (d in dirs) {
            XCTAssertTrue(d.stops.all { it.id.startsWith("TPE") && (it.id.drop(3)).toInt() != null })
            XCTAssertEqual(d.stops.map { it.sequence }, d.stops.map { it.sequence }.sorted())
            XCTAssertGreaterThan(d.shape.count, 2)
        }
        // 開放資料到站時間的 key 轉回來要對得上站序
        val raw = XCTUnwrap(data.stopsByRoute[16111]?.get(0)?.firstOrNull()?.id)
        XCTAssertEqual(dirs[0].stops.firstOrNull()?.id, "TPE" + raw)

        val missing = XCTUnwrap(TwinCityBus.target(uid = "TPE99999999"))
        XCTAssertNil(TwinCityBus.directions(route, missing, data), "開放資料沒有的路線交給 TDX")
    }

    @Test
    fun testApplyShapesKeepsStopsAndFallsBack(): Unit = runBlocking {
        val stops = listOf(BusStop(id = "TPE1", name = "A", location = GeoPoint(lat = 25.0, lon = 121.5), sequence = 1, stationID = null),
                     BusStop(id = "TPE2", name = "B", location = GeoPoint(lat = 25.1, lon = 121.6), sequence = 2, stationID = null))
        val dirs = listOf(RouteDirection(direction = 0, headsign = "往B", stops = stops, shape = stops.map { it.location }),
                    RouteDirection(direction = 1, headsign = "往A", stops = stops.reversed(), shape = stops.reversed().map { it.location }))
        val shapes = HTTPClient.decode<List<TDXRaw.Shape>>( """[{"Direction":0,"Geometry":"LINESTRING(121.5 25.0, 121.55 25.05, 121.6 25.1)"}]""".toByteArray())
        val result = TDXBusProvider.applyShapes(shapes, dirs)
        XCTAssertEqual(result[0].shape.count, 3, "有線型就用 TDX 線型")
        XCTAssertEqual(result[1].shape.count, 2, "沒有線型的方向維持站牌連線")
        XCTAssertEqual(result[0].stops, stops)
    }

    @Test
    fun testNearbyStationsConvertedAndMerged(): Unit = runBlocking {
        val data = loadStatic()
        val anyStop = XCTUnwrap(data.stopsByRoute[16111]?.get(0)?.get(10))
        val taipei = TaipeiOpenDataProvider.nearby(point = anyStop.location, radius = 300.0, data = data)
            .map { TwinCityBus.tdxStation(it, city = TDXCity.Taipei) }
        XCTAssertFalse(taipei.isEmpty())
        val first = XCTUnwrap(taipei.firstOrNull())
        XCTAssertTrue(first.id.startsWith("TPE-"))
        val stop307 = XCTUnwrap(first.stops.firstOrNull { it.route.name == "307" })
        XCTAssertEqual(stop307.route.providerID, "TPE16111")
        XCTAssertTrue(stop307.stopID.startsWith("TPE"))
        XCTAssertEqual(stop307.ref.route.source, BusSource.tdx)

        // 新北資料同一路口的站位：同名合併，路線合在一起
        val ntpc = first.copy(id = "NWT-x", distance = first.distance + 5, stops = listOf(StationRouteStop(route = BusRoute(source = BusSource.tdx, providerID = "NWT10511", name = "639", departure = "東昇公園",
                                                       destination = "捷運北門站", city = "NewTaipei", cityName = "新北市", operatorName = ""),
                                       stopID = "NWT37557", stopName = first.name, direction = 0)))
        val merged = TwinCityBus.merge(taipei + listOf(ntpc))
        XCTAssertEqual(merged.count, taipei.count)
        val m = XCTUnwrap(merged.firstOrNull())
        XCTAssertEqual(m.id, first.id)
        XCTAssertEqual(m.signCount, first.signCount + 1)
        XCTAssertTrue(m.stops.any { it.route.providerID == "NWT10511" })
        XCTAssertEqual(merged.map { it.distance }, merged.map { it.distance }.sorted())
    }

    // MARK: - 路線軌跡

    val shapeSample = """[{"UniRouteId":"0100030700","RouteID":16111,"SubRouteID":-1,"GoBack":0,"utime":"2025-09-18 16:18:59",
  "wkt":"LINESTRING (121.45196581772416 25.022597768187424, 121.452 25.023, 121.46 25.03)"},
 {"UniRouteId":"0100030700","RouteID":16111,"SubRouteID":-1,"GoBack":1,"utime":"2025-09-18 16:19:32",
  "wkt":"LINESTRING (121.56569998202451 25.065265537121562, 121.55 25.06)"},
 {"UniRouteId":"0100030701","RouteID":16111,"SubRouteID":161111,"GoBack":0,"utime":"2025-09-18",
  "wkt":"LINESTRING (121.0 25.0, 121.1 25.1, 121.2 25.2, 121.3 25.3)"},
 {"RouteID":"10511","SubRouteID":"-1","GoBack":"1","wkt":"LINESTRING (121.51 25.05, 121.41 24.98)"},
 {"RouteID":99,"SubRouteID":-1,"GoBack":0,"wkt":"LINESTRING (121.5 25.0)"},
 {"RouteID":98,"SubRouteID":-1,"GoBack":0}]"""

    @Test
    fun testParseShapesKeepsMainRoutesOnly(): Unit = runBlocking {
        val shapes = TPParser.parseShapes(shapeSample.toByteArray())
        XCTAssertEqual(shapes[16111]?.get(0)?.count, 3)
        XCTAssertEqual(shapes[16111]?.get(1)?.count, 2)
        XCTAssertEqual(shapes[16111]?.get(0)?.firstOrNull()?.lat ?: 0, 25.0226, 0.0001, "WKT 是經度在前")
        XCTAssertEqual(shapes[16111]?.get(0)?.firstOrNull()?.lon ?: 0, 121.4520, 0.0001)
        XCTAssertEqual(shapes[10511]?.get(1)?.count, 2, "代碼是字串也能讀")
        XCTAssertNil(shapes[99], "只有一點不算線型")
        XCTAssertNil(shapes[98], "沒有 wkt 略過")

        val wrapped = TPParser.parseShapes("""{"BusInfo":${shapeSample}}""".toByteArray())
        XCTAssertEqual(wrapped[16111]?.get(0)?.count, 3, "外層有 BusInfo 也能讀")
    }

    @Test
    fun testOpenDataShapesAppliedToDirections(): Unit = runBlocking {
        val data = loadStatic()
        val route = tdxRoute307()
        val target = XCTUnwrap(TwinCityBus.target(uid = route.providerID))
        val dirs = XCTUnwrap(TwinCityBus.directions(route, target, data))
        val shapes = TPParser.parseShapes(shapeSample.toByteArray())

        val full = TwinCityBus.applyShapes(shapes[16111], dirs)
        XCTAssertFalse(full.second, "兩個方向都有軌跡就不必查 TDX")
        XCTAssertEqual(full.first.map { it.shape.count }, listOf(3, 2))
        XCTAssertEqual(full.first.map { it.stops }, dirs.map { it.stops }, "站序不變")

        val half = TwinCityBus.applyShapes(mapOf(0 to shapes[16111]!![0]!!), dirs)
        XCTAssertTrue(half.second, "缺一個方向就向 TDX 補")
        XCTAssertEqual(half.first[1].shape, dirs[1].shape, "缺的方向維持站牌連線")

        XCTAssertTrue(TwinCityBus.applyShapes(null, dirs).second, "下載失敗也能顯示站牌連線")
    }

    // MARK: - YouBike

    val ntpcSample = """[{"scity":"新北市","sna":"YouBike2.0_下庄市場","sarea":"八里區","ar":"舊城路21號(前)","sno":"500201001",
  "tot_quantity":"20","sbi_quantity":"4","mday":"20261201T101903","lat":"25.14678","lng":"121.3999","bemp":"15",
  "act":"1","yb2_quantity":"3","eyb_quantity":"1"},
 {"scity":"新北市","sna":"YouBike2.0_八里行政中心","sarea":"八里區","ar":"十三行路","sno":"500201002",
  "tot_quantity":"20","sbi_quantity":"13","mday":"20261201T101903","lat":"25.15397","lng":"121.40721","bemp":"7",
  "act":"0","yb2_quantity":"11","eyb_quantity":"2"},
 {"sno":"500201999","sna":"YouBike2.0_沒有座標","lat":"","lng":""}]"""

    @Test
    fun testNewTaipeiYouBikeParsing(): Unit = runBlocking {
        val raw = HTTPClient.decode<List<NTPCYouBikeRaw.Station>>( ntpcSample.toByteArray())
        val stations = raw.mapNotNull(TwinCityYouBike::location)
        XCTAssertEqual(stations.map { it.id }, listOf("ybk-500201001", "ybk-500201002"), "沒有座標的站略過")
        XCTAssertEqual(stations[0].name, "下庄市場")
        XCTAssertEqual(stations[0].capacity, 20)
        XCTAssertFalse(stations[0].isAvailabilityKnown)

        val center = GeoPoint(lat = 25.14678, lon = 121.3999)
        val near = TwinCityYouBike.availability(raw, center, 300.0)
        XCTAssertEqual((near.keys).toList(), listOf("ybk-500201001"), "只回範圍內的站")
        val a = XCTUnwrap(near["ybk-500201001"])
        XCTAssertEqual(a.availableBikes, 4)
        XCTAssertEqual(a.generalBikes, 3)
        XCTAssertEqual(a.electricBikes, 1)
        XCTAssertEqual(a.emptyDocks, 15)
        XCTAssertTrue(a.isActive)
        XCTAssertNotNil(a.updatedAt)

        val wide = TwinCityYouBike.availability(raw, center, 2000.0)
        XCTAssertEqual(wide["ybk-500201002"]?.isActive, false)
    }

    @Test
    fun testTaipeiYouBikeLocationsMatchAvailabilityIDs(): Unit = runBlocking {
        val raw = HTTPClient.decode<List<YouBikeRaw.Station>>( Fixture.data("youbike.json"))
        val locations = TaipeiYouBikeProvider.locations(raw)
        val first = XCTUnwrap(locations.firstOrNull())
        val live = TaipeiYouBikeProvider.map(raw, first.location, 10.0)
        XCTAssertEqual(live.firstOrNull()?.id, first.id, "站點清單與即時數量的代碼要一致")
    }

    @Test
    fun testBikePartsUseOpenDataForTwinCities(): Unit = runBlocking {
        val parts = TDXBikeProvider().stationParts
        XCTAssertEqual((parts.take(2)).toList(), TwinCityYouBike.parts)
        XCTAssertFalse(parts.contains("tdx-Taipei"))
        XCTAssertFalse(parts.contains("tdx-NewTaipei"))
        XCTAssertFalse(parts.contains("tdx-Taichung"), "臺中改用市府開放資料")
        XCTAssertTrue(parts.contains("tdx-Tainan"), "沒有開放資料的縣市仍查 TDX")
        XCTAssertEqual(TaipeiYouBikeProvider.shared.stationParts, OpenDataYouBike.parts, "免金鑰也有新北、桃園、臺中、高雄 YouBike")
    }

    @Test
    fun testFreeSourceDecision(): Unit = runBlocking {
        val p = GeoPoint(lat = 25.04, lon = 121.5)
        val open = BikeStation.location(id = "ybk-500101001", name = "A", address = "", location = p, capacity = 10, systemName = "YouBike 2.0")
        val tdx = BikeStation.location(id = "TAO1234", name = "B", address = "", location = p, capacity = 10, systemName = "YouBike 2.0")
        XCTAssertTrue(BikeModel.isFreeSource(listOf(tdx), false), "沒有金鑰一律用開放資料")
        XCTAssertTrue(BikeModel.isFreeSource(listOf(open), true), "畫面上全是雙北站點：不等 5 秒")
        XCTAssertFalse(BikeModel.isFreeSource(listOf(open, tdx), true), "有外縣市站點照 TDX 規則")
        XCTAssertFalse(BikeModel.isFreeSource(emptyList(), true))

        XCTAssertEqual(BikeModel.queryRadius(4000.0, true), 4000, "開放資料查整個畫面")
        XCTAssertEqual(BikeModel.queryRadius(300.0, true), BikeModel.fetchRadius)
        XCTAssertEqual(BikeModel.queryRadius(4000.0, false), BikeModel.fetchRadius, "TDX 只查中心 1 公里")
    }
}
