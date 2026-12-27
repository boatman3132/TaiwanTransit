package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.metro.MetroOriginModel
import com.louishsueh.taiwantransit.feature.metro.MetroValueMode
import com.louishsueh.taiwantransit.feature.metro.MetroStationSheet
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

class MetroTests {
    fun network(): MetroNetwork {
        return XCTUnwrap(MetroNetwork.loadBundled(), "內建捷運路網載入失敗")
    }

    @Test
    fun testRawBundledDataHasFourSystems(): Unit = runBlocking {
        val raw = XCTUnwrap(MetroNetwork.loadBundled(merged = false))
        XCTAssertEqual(raw.systems.map { it.id }, listOf("TRTC", "TYMC", "TMRT", "KRTC"))
    }

    @Test
    fun testTamsuiUsesTheRegisteredOutlineWithMixedBorders(): Unit = runBlocking {
        val data = XCTUnwrap(StationExitData.bundledByKey["TRTC|淡水"])
        // 刻意換中心點，官方輪廓與出口都應保留地理座標。
        val plan = StationExitPlan(station = data, center = GeoPoint.taipeiMainStation)
        val footprint = XCTUnwrap(plan.footprints.firstOrNull())
        XCTAssertEqual(plan.footprints, data.footprints)
        XCTAssertTrue(plan.concourses.isEmpty() && plan.passages.isEmpty())
        XCTAssertEqual(plan.exits.map { it.ref }, listOf("1", "2", "3"))
        for (style in listOf(StationFootprint.Edge.solid, StationFootprint.Edge.dashed, StationFootprint.Edge.open)) {
            val count = footprint.edges.filter { it == style }.count
            XCTAssertGreaterThan(count, 0)
            XCTAssertEqual(footprint.lines(style).sumOf { it.count - 1 }, count)
        }
    }

    /// 北捷官方出入口座標補上的車站：單一出口的站顯示「出口」，多出口的照官方編號
    @Test
    fun testOfficialTRTCExitsFillPreviouslyMissingStations(): Unit = runBlocking {
        for (name in listOf("中山國中", "六張犁", "辛亥", "萬芳醫院", "新店", "景安", "台北橋", "三重國小")) {
            val data = XCTUnwrap(StationExitData.bundledByKey["TRTC|${name}"], name)
            XCTAssertEqual(data.exits.map { it.ref }, listOf("出口"), name)
        }
        val industrialPark = XCTUnwrap(StationExitData.bundledByKey["TRTC|新北產業園區"])
        XCTAssertFalse(industrialPark.exits.isEmpty())
        XCTAssertEqual(StationExitData.bundledByKey["TRTC|忠孝敦化"]?.exits?.map { it.ref }, listOf("1", "2", "3", "4", "5", "6", "7", "8"))
        XCTAssertEqual(StationExitData.bundledByKey["TRTC|象山"]?.exits?.map { it.ref }, listOf("1", "2", "3"))
    }

    /// 信義線東延段：象山 R02 仍在，終點廣慈/奉天宮是 R01
    @Test
    fun testXinyiLineEndsXiangshanThenGuangci(): Unit = runBlocking {
        val raw = XCTUnwrap(MetroNetwork.loadBundled(merged = false))
        val trtc = XCTUnwrap(raw.systems.firstOrNull { it.id == "TRTC" })
        val codes = trtc.stations.reversed().associate { it.name to it.code }
        XCTAssertEqual(codes["象山"], "R02")
        XCTAssertEqual(codes["廣慈/奉天宮"], "R01")
    }

    /// 新北投支線、小碧潭支線用自己的顏色畫線、標站
    @Test
    fun testBranchLinesHaveTheirOwnColour(): Unit = runBlocking {
        val trtc = XCTUnwrap(network().systems.firstOrNull())
        val red = XCTUnwrap(trtc.lines.firstOrNull { it.id == "R" })
        val green = XCTUnwrap(trtc.lines.firstOrNull { it.id == "G" })
        XCTAssertEqual(red.colorOf("TRTC-R22A"), "#FD92A3")
        XCTAssertEqual(red.colorOf("TRTC-R22"), red.color)
        XCTAssertEqual(green.colorOf("TRTC-G03A"), "#CFDB00")
        XCTAssertEqual(green.colorOf("TRTC-G03"), green.color)
        for (line in listOf(red, green)) {
            XCTAssertEqual(line.styledPaths.count, 2)
            XCTAssertFalse(line.styledPaths[1].segments.isEmpty())
        }
        val layout = MetroMapLayout(system = trtc)
        XCTAssertEqual(layout.dots.firstOrNull { it.stationIDs.contains("TRTC-R22A") }?.lineColors, listOf("#FD92A3"))
        XCTAssertEqual(layout.dots.firstOrNull { it.stationIDs.contains("TRTC-G03A") }?.lineColors, listOf("#CFDB00"))
    }

    /// 貓空纜車：四站，動物園站跟文湖線轉乘，搭到貓空約 3 段
    @Test
    fun testMaokongGondola(): Unit = runBlocking {
        val trtc = XCTUnwrap(network().systems.firstOrNull())
        val mk = XCTUnwrap(trtc.lines.firstOrNull { it.id == "MK" })
        XCTAssertEqual(mk.branches, listOf(listOf("TRTC-MK01", "TRTC-MK02", "TRTC-MK03", "TRTC-MK04")))
        val zoo = XCTUnwrap(trtc.station("TRTC-BR01"))
        XCTAssertEqual((trtc.linesServing(zoo).map { it.id }).toSet(), listOf("BR", "MK"))
        val maokong = XCTUnwrap(trtc.station("TRTC-MK04"))
        val journey = XCTUnwrap(MetroRouter.journey(trtc, zoo, maokong))
        XCTAssertEqual(journey.legs.map { it.lineID }, listOf("MK"))
        XCTAssertEqual(journey.totalStops, 3)
        // 纜車票價另計，不用捷運公式估算
        XCTAssertFalse(MetroFareEstimator.canEstimate(system = trtc, lines = setOf("BR", "MK")))
    }

    /// 地下街出口：中山、東區、西門、台北地下街都有出口，而且不會跟捷運站出口重疊（東區 1–8 就是忠孝敦化站出口）
    @Test
    fun testUndergroundMallExits(): Unit = runBlocking {
        val malls = (UndergroundMall.bundled.map { Pair(it.name, it) }).toMap()
        XCTAssertEqual(malls["中山地下街"]?.exits?.map { it.ref }, listOf("R1", "R2", "R4", "R5", "R7", "R9", "R10", "R10"))
        XCTAssertEqual(malls["東區地下街"]?.exits?.map { it.ref }, (9..17).map { "${it}" })
        XCTAssertEqual(malls["西門地下街"]?.exits?.count, 5)
        XCTAssertTrue(malls["台北地下街"]?.exits?.any { it.ref == "Y1" } ?: false)
        val stationExits = (StationExitData.bundled?.stations ?: emptyList()).flatMap { it.exits }
        XCTAssertFalse(stationExits.isEmpty())
        for (mall in malls.values) {
            for (exit in mall.exits) {
                val nearest = stationExits.map { it.location.distance(to = exit.location) }.minOrNull() ?: Double.POSITIVE_INFINITY
                XCTAssertGreaterThan(nearest, 10, "${mall.name} ${exit.ref} 跟捷運站出口重疊")
            }
        }
    }

    @Test
    fun testBundledNetworkIsComplete(): Unit = runBlocking {
        val net = network()
        // 臺北捷運與桃園機場捷運合併成同一張圖
        XCTAssertEqual(net.systems.map { it.id }, listOf("TRTC", "TMRT", "KRTC"))
        val trtc = XCTUnwrap(net.systems.firstOrNull())
        XCTAssertEqual(trtc.name, "台北捷運・機捷")
        XCTAssertEqual((trtc.lines.map { it.id }).toSet(), listOf("BR", "R", "G", "O", "BL", "Y", "V", "K", "LB", "MK", "A"))
        XCTAssertEqual(trtc.stations.filter { it.tdxOperator == "TYMC" }.count, 22)
        for (system in net.systems) {
            val ids = (system.stations.map { it.id }).toSet()
            for (line in system.lines) {
                XCTAssertFalse(line.branches.isEmpty())
                XCTAssertFalse(line.segments.isEmpty(), "${system.id} ${line.id} 沒有線型")
                for (branch in line.branches) {
                    XCTAssertGreaterThanOrEqual(branch.count, 2)
                    for (sid in branch) { XCTAssertTrue(ids.contains(sid), "${sid} 不在車站清單") }
                }
            }
            XCTAssertTrue(system.stations.all { !it.code.isEmpty() && it.location.isValid })
        }
    }

    @Test
    fun testTransferStationLines(): Unit = runBlocking {
        val trtc = XCTUnwrap(network().systems.firstOrNull { it.id == "TRTC" })
        val mainStation = XCTUnwrap(trtc.stations.firstOrNull { it.name == "台北車站" })
        XCTAssertEqual((trtc.linesServing(mainStation).map { it.id }).toSet(), listOf("BL", "R", "A"))
    }

    @Test
    fun testAirportLineTransferStations(): Unit = runBlocking {
        val system = trtc()
        fun lines(name: String): Set<String> {
            return (system.linesServing(XCTUnwrap(system.stations.firstOrNull { it.name == name }, name)).map { it.id }).toSet()
        }
        XCTAssertEqual(lines("三重"), listOf("O", "A"))
        XCTAssertEqual(lines("新北產業園區"), listOf("Y", "A"))
        // 地圖上轉乘站只畫一個點
        XCTAssertEqual(system.uniqueStations.filter { it.name == "台北車站" }.count, 1)
    }

    @Test
    fun testJourneyToAirportUsesAirportLineTiming(): Unit = runBlocking {
        val system = trtc()
        val from = XCTUnwrap(system.stations.firstOrNull { it.name == "南港展覽館" })
        val to = XCTUnwrap(system.stations.firstOrNull { it.name == "機場第一航廈" })
        val j = XCTUnwrap(MetroRouter.journey(system, from, to))
        XCTAssertEqual(j.legs.lastOrNull()?.lineID, "A")
        XCTAssertEqual(j.transfers, 1)
        // 板南線 11 站×2 分＋轉乘機捷 10 分＋機捷 11 站×4 分
        XCTAssertEqual(j.estimatedMinutes, 76)
        val dests = MetroGraph(system = system).destinations(from)
        XCTAssertEqual(dests["機場第一航廈"]?.estimatedMinutes, j.estimatedMinutes)
    }

    /// 機捷台北車站（A1）與北捷台北車站分開算：中間轉乘 10 分鐘，之後的機捷各站跟著加
    @Test
    fun testAirportTaipeiStationNeedsTransferTime(): Unit = runBlocking {
        val system = trtc()
        fun st(id: String): MetroStation { return XCTUnwrap(system.station(id), id) }
        val minquan = st("TRTC-R13")
val main = st("TRTC-R10")
val a1 = st("TYMC-A1")
val a2 = st("TYMC-A2")
        val taishan = XCTUnwrap(system.stations.firstOrNull { it.code == "A6" })
        val graph = MetroGraph(system = system)

        // 站數估算：地圖（MetroGraph）與卡片（MetroRouter）一致
        val dests = graph.destinations(minquan)
        XCTAssertEqual(dests["台北車站"]?.minutes, 6)
        XCTAssertEqual(dests["機捷台北車站"]?.minutes, 16)
        for (origin in listOf(minquan, main, a1)) {
            val dests = graph.destinations(origin)
            for (to in system.stations) {
                val j = XCTUnwrap(MetroRouter.journey(system, origin, to))
                XCTAssertEqual(j.estimatedMinutes, dests[to.placeName]?.minutes, "${origin.placeName}→${to.placeName}")
            }
        }

        // 兩個台北車站之間用走的；從北捷台北車站到機捷各站多 10 分鐘，從機捷站出發不用
        val walk = XCTUnwrap(MetroRouter.journey(system, main, a1))
        XCTAssertTrue(walk.legs.isEmpty())
        XCTAssertEqual(walk.estimatedMinutes, 10)
        XCTAssertEqual(graph.destinations(main)[taishan.name]?.minutes, 10 + 5 * 4)
        XCTAssertEqual(graph.destinations(a1)[taishan.name]?.minutes, 5 * 4)
        XCTAssertEqual(graph.destinations(a1)["台北車站"]?.minutes, 10)

        // 北捷官方時間：台北車站 6 分照用，機捷沒有官方時間的站接著加
        val official = graph.minutes(minquan, mapOf("TRTC-R10" to 6, "TRTC-BL12" to 6, "TRTC-O15" to 11))
        XCTAssertEqual(official["台北車站"], 6)
        XCTAssertEqual(official["機捷台北車站"], 16)
        XCTAssertEqual(official["三重"], 11)
        // 三重轉乘 5 分＋機捷 4 站，比繞到台北車站快
        XCTAssertEqual(official[taishan.name], 11 + 5 + 4 * 4)

        // 從機捷站出發：台北橋在三重轉乘比走去北捷快，不套用「先走 10 分鐘」的官方時間
        val bridge = XCTUnwrap(system.stations.firstOrNull { it.name == "台北橋" })
        val fromA1 = graph.minutes(a1, mapOf(bridge.id to 24, "TRTC-R11" to 12, a2.id to 5))
        XCTAssertEqual(fromA1["中山"], 12)
        XCTAssertEqual(fromA1["三重"], 5)
        XCTAssertLessThan(XCTUnwrap(fromA1["台北橋"]), 24)
        XCTAssertNil(MetroLiveService.walkMinutes(from = a1, boarding = main, alighting = bridge, to = bridge, system = system))
        XCTAssertEqual(MetroLiveService.walkMinutes(from = a1, boarding = main, alighting = minquan, to = minquan, system = system), 10)
        XCTAssertEqual(MetroLiveService.walkMinutes(from = minquan, boarding = minquan, alighting = main, to = a1, system = system), 10)
        XCTAssertEqual(MetroLiveService.walkMinutes(from = minquan, boarding = minquan, alighting = main, to = main, system = system), 0)
        // 一般轉乘維持 5 分鐘
        XCTAssertEqual(MetroTiming.transferMinutes(st("TRTC-R13"), st("TRTC-O11")), 5)
    }

    @Test
    fun testDanhaiBlueCoastLineReachesFishermansWharf(): Unit = runBlocking {
        val system = trtc()
        fun st(name: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.name == name }, name) }
        // 藍海線：紅樹林 → 濱海沙崙 → 台北海洋大學 → 沙崙 → 淡水漁人碼頭（不必轉乘）
        val j = XCTUnwrap(MetroRouter.journey(system, st("紅樹林"), st("淡水漁人碼頭")))
        XCTAssertEqual(j.transfers, 0)
        XCTAssertEqual(j.totalStops, 11)
        XCTAssertEqual(j.legs.firstOrNull()?.lineID, "V")
        // 綠山線的崁頂到漁人碼頭要經過濱海沙崙
        val k = XCTUnwrap(MetroRouter.journey(system, st("崁頂"), st("淡水漁人碼頭")))
        XCTAssertEqual(k.totalStops, 5)
        XCTAssertTrue(st("沙崙").location.isValid)
    }

    @Test
    fun testArrivalSidesSplitByDirection(): Unit = runBlocking {
        val system = trtc()
        fun st(name: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.name == name }, name) }
        val taipei = st("台北車站")
        val red = XCTUnwrap(system.lineForArrival("R", taipei))
        XCTAssertEqual(red.id, "R")
        // 往淡水、北投在右；往大安、廣慈/奉天宮在左
        XCTAssertEqual(system.side("淡水", taipei, red), MetroSide.right)
        XCTAssertEqual(system.side("北投", taipei, red), MetroSide.right)
        XCTAssertEqual(system.side("大安", taipei, red), MetroSide.left)
        XCTAssertEqual(system.side("廣慈/奉天宮", taipei, red), MetroSide.left)
        XCTAssertEqual(system.side("淡水站", taipei, red), MetroSide.right)
        XCTAssertNil(system.side("不存在", taipei, red))
        // 板南線：往南港展覽館（BL23）在右、往頂埔（BL01）在左
        val blue = XCTUnwrap(system.lineForArrival("BL", taipei))
        XCTAssertEqual(system.side("南港展覽館", taipei, blue), MetroSide.right)
        XCTAssertEqual(system.side("頂埔", taipei, blue), MetroSide.left)
        // 端點站：機場捷運台北車站（A1）只有一個方向；淡水信義線台北車站不是
        val airport = XCTUnwrap(system.lineForArrival("A", taipei))
        XCTAssertTrue(system.isTerminal(taipei, airport))
        XCTAssertFalse(system.isTerminal(taipei, red))
        XCTAssertTrue(system.isTerminal(st("淡水"), red))
        // 北投是新北投支線的頭，但在主線中間，不算端點站
        XCTAssertFalse(system.isTerminal(st("北投"), red))
        // 不經過這一站的路線不會被配到
        XCTAssertNil(system.lineForArrival("BR", taipei))
    }

    @Test
    fun testNoFareEstimateAcrossAirportLine(): Unit = runBlocking {
        val system = trtc()
        val origin = XCTUnwrap(system.stations.firstOrNull { it.name == "台北車站" })
        val dests = MetroGraph(system = system).destinations(origin)
        val airport = XCTUnwrap(dests["機場第一航廈"])
        XCTAssertTrue(airport.fareLines.contains("A"))
        XCTAssertFalse(MetroFareEstimator.canEstimate(system = system, lines = airport.fareLines))
        XCTAssertTrue(MetroFareEstimator.canEstimate(system = system, lines = XCTUnwrap(dests["淡水"]).fareLines))
    }

    @Test
    fun testTDXOperatorPairing(): Unit = runBlocking {
        val system = trtc()
        fun st(name: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.name == name }, name) }
        // 台北車站→機場：用機捷站碼 A1 查 TYMC
        val pair = XCTUnwrap(MetroLiveService.commonOperatorPair(from = st("台北車站"), to = st("機場第一航廈"), system = system))
        XCTAssertEqual(pair.first.code, "A1")
        XCTAssertEqual(pair.first.tdxOperator, "TYMC")
        XCTAssertEqual(pair.second.code, "A12")
        // 淡水→機場：沒有共同營運單位
        XCTAssertNil(MetroLiveService.commonOperatorPair(from = st("淡水"), to = st("機場第一航廈"), system = system))
        // 台北車站跨兩個營運單位，各查一次
        XCTAssertEqual((MetroLiveService.originsByOperator(st("台北車站"), system = system).map { it.tdxOperator }).toSet(), listOf("TRTC", "TYMC"))
    }

    @Test
    fun testJourneyWithTransfer(): Unit = runBlocking {
        val trtc = XCTUnwrap(network().systems.firstOrNull { it.id == "TRTC" })
        val from = XCTUnwrap(trtc.stations.firstOrNull { it.name == "西門" })
        val to = XCTUnwrap(trtc.stations.firstOrNull { it.name == "動物園" })
        val j = XCTUnwrap(MetroRouter.journey(trtc, from, to))
        XCTAssertGreaterThanOrEqual(j.transfers, 1)
        XCTAssertEqual(j.legs.firstOrNull()?.from, "西門")
        XCTAssertEqual(j.legs.lastOrNull()?.to, "動物園")
        XCTAssertGreaterThan(j.estimatedMinutes, 20)
        XCTAssertLessThan(j.estimatedMinutes, 70)
    }

    @Test
    fun testJourneySameLine(): Unit = runBlocking {
        val trtc = XCTUnwrap(network().systems.firstOrNull { it.id == "TRTC" })
        val from = XCTUnwrap(trtc.stations.firstOrNull { it.code == "BL01" })
        val to = XCTUnwrap(trtc.stations.firstOrNull { it.code == "BL05" })
        val j = XCTUnwrap(MetroRouter.journey(trtc, from, to))
        XCTAssertEqual(j.transfers, 0)
        XCTAssertEqual(j.totalStops, 4)
    }

    // MARK: 從某站到所有車站

    fun trtc(): MetroSystem {
        return XCTUnwrap(network().systems.firstOrNull { it.id == "TRTC" })
    }

    @Test
    fun testDestinationsFromMainStationCoverWholeNetwork(): Unit = runBlocking {
        val system = trtc()
        val origin = XCTUnwrap(system.stations.firstOrNull { it.name == "台北車站" })
        val dests = MetroGraph(system = system).destinations(origin)
        // 每個車站都算得到
        XCTAssertEqual((dests.keys).toSet(), (system.stations.map { it.placeName }).toSet())
        // 出發站
        XCTAssertEqual(dests["台北車站"]?.stops, 0)
        XCTAssertEqual(dests["台北車站"]?.distanceKm ?: -1, 0, 0.001)
        // 同線直達：台北車站 → 淡水（R10→R28，18 站，免轉乘）
        val tamsui = XCTUnwrap(dests["淡水"])
        XCTAssertEqual(tamsui.stops, 18)
        XCTAssertEqual(tamsui.transfers, 0)
        XCTAssertEqual(tamsui.estimatedMinutes, 36)
        // 起點在轉乘站，往板南線方向不算轉乘
        XCTAssertEqual(dests["南港展覽館"]?.transfers, 0)
        XCTAssertEqual(dests["南港展覽館"]?.stops, 11)
        // 需轉乘
        XCTAssertGreaterThanOrEqual(dests["動物園"]?.transfers ?: 0, 1)
    }

    @Test
    fun testDestinationsMatchSingleJourney(): Unit = runBlocking {
        val system = trtc()
        val origin = XCTUnwrap(system.stations.firstOrNull { it.name == "南港展覽館" })
        val dests = MetroGraph(system = system).destinations(origin)
        val tamsuiStation = XCTUnwrap(system.stations.firstOrNull { it.name == "淡水" })
        val journey = XCTUnwrap(MetroRouter.journey(system, origin, tamsuiStation))
        XCTAssertEqual(dests["淡水"]?.stops, journey.totalStops)
        XCTAssertEqual(dests["淡水"]?.transfers, journey.transfers)
        XCTAssertEqual(dests["淡水"]?.estimatedMinutes, journey.estimatedMinutes)
    }

    @Test
    fun testFareEstimateRules(): Unit = runBlocking {
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 0.0), 20)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 5.0), 20)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 5.1), 25)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 8.0), 25)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 8.1), 30)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 29.0), 60)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = 120.0), 65)
    }

    @Test
    fun testFareEstimatesAreReasonable(): Unit = runBlocking {
        val system = trtc()
        val origin = XCTUnwrap(system.stations.firstOrNull { it.name == "台北車站" })
        val dests = MetroGraph(system = system).destinations(origin)
        // 相鄰站最低票價
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = XCTUnwrap(dests["善導寺"]).distanceKm), 20)
        // 台北車站→淡水實際票價 50 元，路網距離約 21 公里
        val tamsuiKm = XCTUnwrap(dests["淡水"]).distanceKm
        XCTAssertEqual(tamsuiKm, 21, 3)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm = tamsuiKm), 50, 5)
        // 票價隨距離遞增
        val near = MetroFareEstimator.taipei(distanceKm = XCTUnwrap(dests["中山"]).distanceKm)
        XCTAssertLessThanOrEqual(near, MetroFareEstimator.taipei(distanceKm = tamsuiKm))
    }

    @Test
    fun testTDXFaresFromOriginMapping(): Unit = runBlocking {
        val system = trtc()
        val json = """[{"OriginStationID":"BL12","DestinationStationID":"BL13","Fares":[{"TicketType":1,"FareClass":1,"Price":20},{"TicketType":3,"FareClass":4,"Price":8}],"TravelTime":2},
 {"OriginStationID":"BL12","DestinationStationID":"BL23","Fares":[{"TicketType":3,"FareClass":1,"Price":30},{"TicketType":1,"FareClass":1,"Price":35}],"TravelTime":21},
 {"OriginStationID":"BL12","DestinationStationID":"ZZ99","Fares":[{"TicketType":1,"FareClass":1,"Price":99}]}]"""
        val raw = HTTPClient.decode<List<TDXMetroRaw.ODFare>>( json.toByteArray())
        val result = MetroLiveService.mapOrigin(raw, system = system, operator = "TRTC")
        XCTAssertEqual(result.fares["善導寺"], 20)
        XCTAssertEqual(result.fares["南港展覽館"], 35) // 單程票優先於電子票證
        XCTAssertEqual(result.minutes["南港展覽館"], 21)
        XCTAssertEqual(result.fares.count, 2) // 未知站碼略過
    }

    // MARK: 地圖站點對齊

    @Test
    fun testSnapProjectsOntoSegment(): Unit = runBlocking {
        // 東西向線段，點在線北邊約 11 公尺
        val seg = listOf(GeoPoint(lat = 25.0, lon = 121.50), GeoPoint(lat = 25.0, lon = 121.51))
        val p = GeoPoint(lat = 25.0001, lon = 121.505)
        val s = MetroMapLayout.snap(p, listOf(seg))
        XCTAssertEqual(s.lat, 25.0, 1e-7)
        XCTAssertEqual(s.lon, 121.505, 1e-7)
        // 太遠（> 80 公尺）不移動
        val far = GeoPoint(lat = 25.01, lon = 121.505)
        XCTAssertEqual(MetroMapLayout.snap(far, listOf(seg)), far)
    }

    @Test
    fun testEveryDotSitsOnItsLineCenterline(): Unit = runBlocking {
        for (system in network().systems) {
            val layout = MetroMapLayout(system = system)
            val lineOf = HashMap<String, MetroLine>()
            for (line in system.lines) { for (b in line.branches) { for (sid in b) { if (!(lineOf[sid] == null)) continue; lineOf[sid] = line } } }
            for (dot in layout.dots) {
                for (sid in dot.stationIDs) {
                    val line = XCTUnwrap(lineOf[sid])
                    val onLine = MetroMapLayout.snap(dot.point, line.segments, Double.POSITIVE_INFINITY)
                    // 單站點應完全在線上；多線合併點（月台相距 ≤35m）距各線不超過 20 公尺
                    val tolerance = if (dot.stationIDs.count == 1) 0.5 else 20
                    XCTAssertLessThanOrEqual(dot.point.distance(to = onLine), tolerance,
                                             "${system.id} ${dot.name}（${sid}）偏離 ${line.id} 線 ${(dot.point.distance(to = onLine)).toInt()} 公尺")
                }
            }
        }
    }

    /// 轉乘站合成一點時，各線不相交的車站（南港展覽館、十四張）每條線上都要有圓點
    @Test
    fun testSingleInterchangeDotCoversEveryLine(): Unit = runBlocking {
        for (system in network().systems) {
            val layout = MetroMapLayout(system = system, singleInterchangeDot = true)
            val lineOf = HashMap<String, MetroLine>()
            for (line in system.lines) { for (b in line.branches) { for (sid in b) { if (!(lineOf[sid] == null)) continue; lineOf[sid] = line } } }
            XCTAssertEqual((layout.dots.flatMap { it.stationIDs }).toSet(), (system.stations.map { it.id }).toSet(), system.id)
            for (dot in layout.dots) {
                for (sid in dot.stationIDs) {
                    val line = XCTUnwrap(lineOf[sid])
                    XCTAssertLessThanOrEqual(MetroMapLayout.distance(dot.point, line.segments), 35,
                                             "${system.id} ${dot.name}（${sid}）的圓點不在 ${line.id} 線上")
                }
            }
        }
        val trtc = MetroMapLayout(system = trtc(), singleInterchangeDot = true)
        XCTAssertGreaterThanOrEqual(trtc.dots.filter { it.name == "南港展覽館" }.count, 2)
        XCTAssertGreaterThanOrEqual(trtc.dots.filter { it.name == "十四張" }.count, 2)
    }

    @Test
    fun testEveryStationAppearsExactlyOnceAndOnePrimaryPerName(): Unit = runBlocking {
        for (system in network().systems) {
            val layout = MetroMapLayout(system = system)
            val ids = layout.dots.flatMap { it.stationIDs }
            XCTAssertEqual(ids.count, system.stations.count, system.id)
            XCTAssertEqual((ids).toSet(), (system.stations.map { it.id }).toSet(), system.id)
            for (name in (system.stations.map { it.name }).toSet()) {
                XCTAssertEqual(layout.dots.filter { it.name == name && it.isPrimary }.count, 1, "${name} 主要站點數量不對")
            }
        }
    }

    @Test
    fun testFarApartTransferPlatformsAreLinked(): Unit = runBlocking {
        val layout = MetroMapLayout(system = trtc())
        // 台北車站三條線月台相距數百公尺：各線各一點，並以轉乘線連接
        val main = layout.dots.filter { it.name == "台北車站" }
        XCTAssertGreaterThanOrEqual(main.count, 2)
        XCTAssertTrue(main.all { it.isInterchange })
        val link = XCTUnwrap(layout.links.firstOrNull { it.id == "link-台北車站" })
        XCTAssertEqual(link.points.count, main.count)
        // 一般站不會有轉乘線
        XCTAssertNil(layout.links.firstOrNull { it.id == "link-善導寺" })
        XCTAssertFalse(XCTUnwrap(layout.dots.firstOrNull { it.name == "善導寺" }).isInterchange)
    }

    @Test
    fun testMetroFareMapping(): Unit = runBlocking {
        val raw = HTTPClient.decode<List<TDXMetroRaw.ODFare>>( """[{"Fares":[{"TicketType":1,"FareClass":1,"Price":25},{"TicketType":3,"FareClass":1,"Price":25},{"TicketType":3,"FareClass":4,"Price":10}],"TravelTime":18}]""".toByteArray())
        val fares = MetroLiveService.mapFares(raw)
        XCTAssertEqual(fares.map { it.label }, listOf("單程票・成人", "電子票證・成人", "電子票證・敬老"))
        XCTAssertEqual(raw.firstOrNull()?.TravelTime, 18)
    }

    @Test
    fun testStationBoardFromTimetableAndLive(): Unit = runBlocking {
        val json = """[
  {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"淡水"},
   "ServiceDay":{"Monday":1,"Tuesday":1,"Wednesday":1,"Thursday":1,"Friday":1,"Saturday":0,"Sunday":0},
   "Timetables":[{"DepartureTime":"17:58"},{"DepartureTime":"18:04"},{"DepartureTime":"18:10"}]},
  {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"淡水"},
   "ServiceDay":{"Monday":0,"Tuesday":0,"Wednesday":0,"Thursday":0,"Friday":0,"Saturday":1,"Sunday":1},
   "Timetables":[{"DepartureTime":"18:01"}]},
  {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"北投"},
   "ServiceDay":{"Monday":true,"Tuesday":true,"Wednesday":true,"Thursday":true,"Friday":true,"Saturday":true,"Sunday":true},
   "Timetables":[{"DepartureTime":"18:12"}]},
  {"LineID":"R","StationID":"R16","Direction":1,"DestinationStationName":{"Zh_tw":"廣慈/奉天宮"},
   "Timetables":[{"DepartureTime":"18:03"},{"DepartureTime":"00:20"}]},
  {"LineID":"R","StationID":"R16","Direction":1,"DestinationStationName":{"Zh_tw":"大安"},
   "Timetables":[{"DepartureTime":"07:30"}]}
]"""
        val raw = HTTPClient.decode<List<TDXMetroRaw.StationTimeTable>>( json.toByteArray())
        // 2026-12-01（星期二）18:00 臺灣時間
        val now = XCTUnwrap(isoDate("2026-12-01T18:00:00+08:00"))
        val board = MetroLiveService.nextDepartures(raw, now = now)
        // 星期二不用週末時刻表；「大安」今天已沒有班次
        XCTAssertEqual(board.map { it.destination }, listOf("廣慈/奉天宮", "淡水", "北投"))
        XCTAssertEqual(board.map { it.minutes }, listOf(3, 4, 12))
        XCTAssertTrue(board.all { !it.isLive })

        // 凌晨 00:10 仍算前一天的營運日：00:20 的末班車還有 10 分
        val lateNight = XCTUnwrap(isoDate("2026-12-02T00:10:00+08:00"))
        XCTAssertEqual(MetroLiveService.nextDepartures(raw, now = lateNight).map { it.minutes }, listOf(10))

        // 即時資料優先（站名有無「站」字都算同一個目的地），其餘由時刻表補上
        val live = listOf(MetroArrival(lineID = "R", destination = "淡水站", minutes = 0))
        val merged = MetroLiveService.merge(live = live, scheduled = board)
        XCTAssertEqual(merged.map { it.destination }, listOf("淡水站", "廣慈/奉天宮", "北投"))
        XCTAssertEqual(merged.map { it.isLive }, listOf(true, false, false))
    }

    // MARK: 官方票價表

    private fun place(name: String, system: MetroSystem): MetroStation = XCTUnwrap(system.stations.firstOrNull { it.placeName == name }, name)

    /** 臺北捷運與環狀線的每一站都在票價表裡，來回同價，優惠票是全票的四折 */
    @Test
    fun testOfficialFareTableCoversEveryStation() {
        val system = trtc()
        val table = XCTUnwrap(MetroFareTable.shared)
        XCTAssertTrue(Regex("20\\d\\d/\\d{1,2}/\\d{1,2}").matches(table.effectiveText), table.effectiveText)
        val names = system.stations.filter { MetroLiveService.isTRTCLive(it, system) }.map { it.name }.distinct()
        XCTAssertGreaterThan(names.size, 100)
        names.forEachIndexed { i, a ->
            XCTAssertNil(table.fare(a, a))
            for (b in names.take(i)) {
                val fare = XCTUnwrap(table.fare(a, b), "$a→$b")
                XCTAssertEqual(table.fare(b, a), fare)
                XCTAssertTrue(fare.full in 20..65, "$a→$b $fare")
                XCTAssertEqual(fare.concession * 5, fare.full * 2, "$a→$b $fare")
            }
        }
    }

    /** 與臺北捷運公司公布的票價表核對幾組；機場捷運、輕軌、三鶯線、貓纜與其他城市不適用 */
    @Test
    fun testOfficialFares() {
        val system = trtc()
        fun fare(a: String, b: String): Int? = MetroFareTable.official(place(a, system), place(b, system), system)?.full
        XCTAssertEqual(fare("台北車站", "西門"), 20)
        XCTAssertEqual(fare("台北車站", "三重"), 25)
        XCTAssertEqual(fare("台北車站", "淡水"), 50)
        // 用距離公式會算成 60 元
        XCTAssertEqual(fare("六張犁", "淡水"), 55)
        XCTAssertEqual(fare("南港展覽館", "淡水"), 65)
        // 環狀線（新北捷運營運）與臺北捷運是同一套票價
        XCTAssertEqual(fare("新北產業園區", "大坪林"), 40)
        XCTAssertEqual(fare("新北產業園區", "西門"), 30)
        // 從機捷台北車站走到北捷再上車
        XCTAssertEqual(fare("機捷台北車站", "西門"), 20)
        // 兩站都在機場捷運上：搭的是機捷
        XCTAssertNil(fare("機捷台北車站", "三重"))
        XCTAssertNil(fare("三重", "新北產業園區"))
        XCTAssertNil(fare("台北車站", "機場第一航廈"))
        XCTAssertNil(fare("紅樹林", "淡水漁人碼頭"))
        XCTAssertNil(fare("動物園", "貓空"))
        val other = XCTUnwrap(MetroNetwork.loadBundled()?.systems?.firstOrNull { it.id == "TMRT" })
        XCTAssertNil(MetroFareTable.official(other.stations[0], other.stations[1], other))
    }

    /** 地圖、列表上的票價：官方票價表優先，不在表裡的輕軌才估算 */
    @Test
    fun testOriginModelUsesOfficialFares() {
        val system = trtc()
        val model = MetroOriginModel()
        model.mode = MetroValueMode.fare
        model.select(place("六張犁", system), system)
        XCTAssertEqual(model.label(place("淡水", system)), "$55")
        XCTAssertEqual(model.fare(place("淡水", system))?.isEstimate, false)
        XCTAssertEqual(model.fare(place("淡水漁人碼頭", system))?.isEstimate, true)
        XCTAssertNil(model.fare(place("機場第一航廈", system)))
        model.select(place("機場第一航廈", system), system)
        XCTAssertNil(model.fare(place("淡水", system)), "換出發站後不能留著上一站的票價")
        XCTAssertFalse(model.hasFares)
    }

    @Test
    fun testMapShowsDifferentTimesForBothTaipeiStations(): Unit = runBlocking {
        val system = trtc()
        val model = MetroOriginModel()
        model.select(XCTUnwrap(system.station("TRTC-R13")), system)
        val main = XCTUnwrap(system.station("TRTC-R10"))
        val a1 = XCTUnwrap(system.station("TYMC-A1"))
        XCTAssertEqual(model.label(main), "6分")
        XCTAssertEqual(model.label(a1), "16分")
        model.select(main, system)
        XCTAssertTrue(model.isOrigin(main))
        XCTAssertFalse(model.isOrigin(a1))
        XCTAssertEqual(model.label(a1), "10分")
    }

    @Test
    fun testAirportLineShowsTrainTypeAndDepartureTime(): Unit = runBlocking {
        val json = """[
  {"LineID":"A","StationID":"A1","DestinationStationName":{"Zh_tw":"機場第二航廈站"},
   "ServiceDay":{"Monday":true,"Tuesday":true,"Wednesday":true,"Thursday":true,"Friday":true,"Saturday":false,"Sunday":false},
   "Timetables":[{"DepartureTime":"17:15","TrainType":2},{"DepartureTime":"17:30","TrainType":2},{"DepartureTime":"17:20","TrainType":1}]},
  {"LineID":"A","StationID":"A1","DestinationStationName":{"Zh_tw":"老街溪站"},
   "Timetables":[{"DepartureTime":"17:08","TrainType":1},{"DepartureTime":"17:23","TrainType":1}]}
]"""
        val raw = HTTPClient.decode<List<TDXMetroRaw.StationTimeTable>>(json.toByteArray())
        val now = XCTUnwrap(isoDate("2026-12-01T17:10:30+08:00"))
        val board = MetroLiveService.nextDepartures(raw, now = now)
        // 每個目的地、每個車種各一班
        XCTAssertEqual(board.map { it.destination }, listOf("機場第二航廈站", "機場第二航廈站", "老街溪站"))
        XCTAssertEqual(board.map { it.trainType }, listOf(MetroTrainType.express, MetroTrainType.commuter, MetroTrainType.commuter))
        XCTAssertEqual(board.map { it.minutes }, listOf(5, 10, 13))
        val express = XCTUnwrap(isoDate("2026-12-01T17:15:00+08:00"))
        XCTAssertEqual(board.firstOrNull()?.departure, express)

        // 機場捷運以時刻表為準（有車種、開車時間），即時資料不覆蓋
        val live = listOf(MetroArrival(lineID = "A", destination = "機場第二航廈站", minutes = 0))
        val merged = MetroLiveService.merge(live = live, scheduled = board)
        XCTAssertEqual(merged.size, 3)
        XCTAssertTrue(merged.all { it.trainType != null })

        // 欄位較窄時去掉「站」字，但「台北車站」不能變成「台北車」
        XCTAssertEqual(MetroStationSheet.shortName("機場第二航廈站"), "機場第二航廈")
        XCTAssertEqual(MetroStationSheet.shortName("台北車站"), "台北車站")
        XCTAssertEqual(MetroStationSheet.shortName("老街溪站"), "老街溪")
    }
}
