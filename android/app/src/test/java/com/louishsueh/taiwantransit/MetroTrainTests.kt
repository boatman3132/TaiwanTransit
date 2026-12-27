package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.metro.trains.MetroLiveSolver
import com.louishsueh.taiwantransit.feature.metro.trains.MetroRunTimes
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTimetableSolver
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainCrowding
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainImage
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainLayer
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainLine
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainPlan
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainTracker
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.provider.metro.MetroLiveService
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.metro.TDXMetroRaw
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.provider.metro.TRTCRaw
import com.louishsueh.taiwantransit.provider.metro.TRTCRow
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.epochSeconds
import java.time.Instant
import kotlin.math.abs
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer
import org.junit.Test

/** 捷運地圖上行駛中的列車：軌道、即時倒數與時刻表推算、更新時的銜接 */
class MetroTrainTests {
    private fun line(id: String, system: String = "TRTC", trtc: Boolean = true): MetroTrainLine {
        val metro = XCTUnwrap(network.systems.firstOrNull { it.id == system })
        return XCTUnwrap(MetroTrainLine(XCTUnwrap(metro.lines.firstOrNull { it.id == id }), metro, trtc))
    }

    // MARK: 軌道

    /** 每條線相鄰兩站之間的軌道長度合理：沒有繞路、沒有斷掉 */
    @Test
    fun testTracksFollowTheLineBetweenStations() {
        for (system in network.systems) {
            val byCode = system.stations.reversed().associate { it.code + it.name to it.location }
            for (metro in system.lines) {
                val line = MetroTrainLine(metro, system, true) ?: continue
                XCTAssertEqual(line.tracks.size, metro.branches.size, metro.name)
                for (track in line.tracks) for (i in 1 until track.codes.size) {
                    val a = XCTUnwrap(byCode[track.codes[i - 1] + track.names[i - 1]])
                    val b = XCTUnwrap(byCode[track.codes[i] + track.names[i]])
                    val length = track.stationMeters[i] - track.stationMeters[i - 1]
                    val straight = a.distance(b)
                    XCTAssertGreaterThan(length, straight * 0.8 - 80, "${metro.name} ${track.names[i - 1]}→${track.names[i]}")
                    XCTAssertLessThan(length, straight * 1.8 + 150, "${metro.name} ${track.names[i - 1]}→${track.names[i]}")
                    val p = track.path.pointAt(track.stationMeters[i] / track.path.metersPerMapPoint).geo
                    XCTAssertLessThan(p.distance(b), 150, "${metro.name} ${track.names[i]} 不在軌道上")
                }
            }
        }
    }

    @Test
    fun testEveryLiveSegmentHasOfficialRunTime() {
        val times = MetroRunTimes.shared
        for (id in MetroLiveService.trtcLiveLineIDs) for (track in line(id).tracks) for ((a, b) in track.codes.zipWithNext()) {
            XCTAssertTrue(times.runSeconds["$a>$b"] != null || times.runSeconds["$b>$a"] != null, "$a-$b")
        }
    }

    // MARK: 站間行駛

    @Test
    fun testSpeedProfileStartsAndStopsAtRest() {
        // 1.1 公里、94 秒：最高速約時速 50 公里
        val d = 1_100.0
        val t = 94.0
        fun at(elapsed: Double) = MetroTrainPlan.travelled(distance = d, duration = t, elapsed = elapsed)
        XCTAssertEqual(at(0.0), 0)
        XCTAssertEqual(at(t), d, 0.01)
        XCTAssertEqual(at(t / 2), d / 2, 0.01)
        val speeds = (0 until 94).map { at(it + 1.0) - at(it.toDouble()) }
        XCTAssertLessThan(speeds[0], 1)
        XCTAssertLessThan(speeds[93], 1)
        XCTAssertEqual(speeds.max() * 3.6, 49, 4)
        // 時間不夠用正常加速度時仍準時到
        XCTAssertEqual(MetroTrainPlan.travelled(distance = 1_000.0, duration = 40.0, elapsed = 40.0), 1_000, 0.01)
    }

    // MARK: 即時倒數

    private val leg = MetroLiveSolver.Leg(
        meters = listOf(0.0, 1_000.0, 2_000.0, 3_000.0, 4_000.0), runs = listOf(90.0, 90.0, 90.0, 90.0), dwells = listOf(25.0, 25.0, 25.0, 25.0, 25.0),
    )

    /** 第 2 站比第 1 站早到：前一班車已經開過第 1 站，在兩站之間 */
    @Test
    fun testTurningPointsAreTrains() {
        val trains = MetroLiveSolver.trains(
            listOf(
                MetroLiveSolver.Arrival(0, 300.0), MetroLiveSolver.Arrival(1, 200.0, "102"),
                MetroLiveSolver.Arrival(2, 45.0, "101"), MetroLiveSolver.Arrival(3, 160.0, "101"),
            ),
            leg, now = 0.0,
        )
        val running = trains.filter { it.plan.isRunning(0.0) }
        XCTAssertEqual(running.map { it.number }, listOf("102", "101"), "起點的下一班（5 分鐘後開）還不畫")
        XCTAssertEqual(running[0].plan.position(0.0), 0, "200 秒後才到、行駛只要 90 秒：還停在起點")
        XCTAssertEqual(running[1].plan.position(0.0), 1_500, 1, "90 秒的路還剩 45 秒：剛好一半")
        XCTAssertEqual(running[1].plan.position(50.0), 2_000, "停站")
        XCTAssertEqual(running[1].plan.position(160.0), 3_000)
    }

    /** 「列車進站」：依下一站的倒數判斷還停著或已經開走 */
    @Test
    fun testTrainWaitsAtStationUntilItHasToLeave() {
        val trains = MetroLiveSolver.trains(listOf(MetroLiveSolver.Arrival(1, 0.0, "101"), MetroLiveSolver.Arrival(2, 100.0, "101")), leg, now = 0.0)
        XCTAssertEqual(trains[0].plan.position(9.0), 1_000)
        XCTAssertGreaterThan(trains[0].plan.position(20.0), 1_000)
        XCTAssertEqual(trains[0].plan.position(100.0), 2_000)
    }

    @Test
    fun testDifferentTrainNumbersAreDifferentTrains() {
        val trains = MetroLiveSolver.trains(listOf(MetroLiveSolver.Arrival(1, 30.0, "1"), MetroLiveSolver.Arrival(2, 200.0, "2")), leg, now = 0.0)
        XCTAssertEqual(trains.map { it.number }, listOf("1", "2"))
    }

    /** 每列：車次號、車站、終點、倒數 */
    private fun snapshot(vararg rows: List<String>, at: Instant) =
        TRTCRaw.TrackSnapshot(rows.map { (number, station, destination, countdown) -> TRTCRaw.Track(number, station, destination, countdown, null) }, at)

    /** 2026-12-22 12:18 的實際資料：112 次停在劍潭，2 分 11 秒後到士林 */
    @Test
    fun testRealCountdownsPlaceTheTrainAtJiantan() {
        val red = line("R")
        val now = Instant.now()
        val found = red.observations(
            snapshot(
                listOf("113", "圓山站", "淡水站", "07:51"), listOf("112", "劍潭站", "淡水站", "列車進站"),
                listOf("112", "士林站", "淡水站", "02:11"), listOf("112", "芝山站", "淡水站", "03:58"), at = now,
            ),
            now,
        )
        val train = XCTUnwrap(found.firstOrNull { it.number == "112" })
        val track = red.tracks[0]
        val t = now.epochSeconds
        fun meters(name: String) = track.stationMeters[track.names.indexOf(name)]
        XCTAssertEqual(train.plan.position(t), meters("劍潭"), 1)
        XCTAssertEqual(train.plan.position(t + 30), meters("劍潭"), 1, "士林還有 1 分 41 秒，行駛只要 95 秒")
        XCTAssertEqual(train.plan.position(t + 131), meters("士林"), 1)
        XCTAssertEqual(train.plan.position(t + 238), meters("芝山"), 1)
    }

    /** 往南勢角的車來自迴龍、蘆洲兩邊：同一班車只畫一次，而且在自己的分支上 */
    @Test
    fun testZhongheXinluTrainsStayOnTheirBranch() {
        val now = Instant.now()
        val found = line("O").observations(
            snapshot(
                listOf("410", "台北橋站", "南勢角站", "03:00"), listOf("436", "三重國小站", "南勢角站", "列車進站"),
                listOf("436", "大橋頭站", "南勢角站", "02:36"), listOf("436", "民權西路站", "南勢角站", "04:15"), at = now,
            ),
            now,
        )
        XCTAssertEqual(found.count { it.number == "436" }, 1)
        XCTAssertTrue(XCTUnwrap(found.firstOrNull { it.number == "436" }).group.contains("O54"))
    }

    @Test
    fun testFuxingToNangangSplitsBannanAndWenhu() {
        val now = Instant.now()
        val rows = snapshot(listOf("", "忠孝復興站", "南港展覽館站", "00:40"), listOf("220", "忠孝復興站", "南港展覽館站", "列車進站"), at = now)
        XCTAssertEqual(line("BL").observations(rows, now).map { it.number }, listOf("220"))
        XCTAssertEqual(line("BR").observations(rows, now).map { it.number }, listOf(null))
    }

    // MARK: 更新時的銜接

    private fun plan(vararg meters: Double, startingAt: Double) = MetroTrainPlan(
        meters.mapIndexed { i, m -> MetroTrainPlan.Stop(m, arrive = startingAt + i * 100, depart = startingAt + i * 100 + 20) },
    )

    @Test
    fun testCorrectionsNeverMoveTrainsBackwards() {
        val tracker = MetroTrainTracker()
        tracker.update(listOf(MetroTrainTracker.Observation("a", "1", plan(0.0, 1_000.0, 2_000.0, startingAt = 0.0))), now = 0.0)
        val id = tracker.trains[0].id
        var last = XCTUnwrap(tracker.positions(60.0).firstOrNull()).meters
        // 新資料說車慢了 15 秒
        tracker.update(listOf(MetroTrainTracker.Observation("a", "1", plan(0.0, 1_000.0, 2_000.0, startingAt = 15.0))), now = 60.0)
        XCTAssertEqual(tracker.trains.map { it.id }, listOf(id))
        for (i in 0..110) {
            val s = XCTUnwrap(tracker.positions(60 + i * 0.5).firstOrNull()).meters
            XCTAssertGreaterThanOrEqual(s, last)
            XCTAssertLessThan(s - last, 20, "沒有跳動")
            last = s
        }
        XCTAssertEqual(last, 1_000, 1)
    }

    @Test
    fun testMissingTrainIsRemovedButLastLegRunsToTheTerminal() {
        val tracker = MetroTrainTracker()
        tracker.update(
            listOf(
                MetroTrainTracker.Observation("a", "1", plan(0.0, 1_000.0, 2_000.0, startingAt = 0.0)),
                MetroTrainTracker.Observation("b", "2", plan(0.0, 1_000.0, 2_000.0, 3_000.0, startingAt = 0.0)),
            ),
            now = 100.0,
        )
        tracker.update(emptyList(), now = 140.0)
        XCTAssertEqual(tracker.trains.map { it.group }, listOf("a"))
        tracker.update(emptyList(), now = 300.0)
        XCTAssertTrue(tracker.trains.isEmpty())
    }

    // MARK: 時刻表

    @Test
    fun testTimetableDeparturesBecomeTrips() {
        // 兩班車、中間站多一班從那站開始的車；最後一站是終點
        val plans = MetroTimetableSolver.plans(
            departures = mapOf(0 to listOf(0.0, 600.0), 1 to listOf(120.0, 420.0, 720.0), 2 to listOf(240.0, 540.0, 840.0)),
            meters = listOf(0.0, 1_200.0, 2_400.0, 3_600.0),
        )
        XCTAssertEqual(plans.size, 3)
        XCTAssertEqual(plans.map { it.stops.size }.sorted(), listOf(3, 4, 4))
        XCTAssertEqual(plans.count { it.isRunning(60.0) }, 1)
    }

    private fun timetables(rows: List<String>) = HTTPClient.decode<List<TDXMetroRaw.StationTimeTable>>("[${rows.joinToString(",")}]".toByteArray())

    @Test
    fun testAirportExpressSkipsStationsAndRunsWithTimetable() {
        val airport = line("A")
        XCTAssertEqual(airport.source, MetroTrainLine.Source.timetable(operator = "TYMC"))
        val raw = timetables(
            listOf("A1" to "08:00", "A3" to "08:08", "A8" to "08:21", "A12" to "08:36").map { (code, time) ->
                """{"RouteID":"A-2","LineID":"A","StationID":"$code","Direction":0,"DestinationStaionID":"A13",
                    "Timetables":[{"DepartureTime":"$time","ArrivalTime":"$time","TrainType":2}]}"""
            },
        )
        val now = XCTUnwrap(isoDate("2026-12-22T08:08:00+08:00"))
        val trains = airport.scheduledTrains(raw, now)
        XCTAssertEqual(trains.size, 1)
        XCTAssertEqual(trains[0].plan.stops.size, 5, "A1、A3、A8、A12、終點 A13")
        val track = airport.tracks[0]
        XCTAssertEqual(trains[0].plan.position(now.epochSeconds), track.stationMeters[track.codes.indexOf("A3")], 1)
    }

    /** 2026-12-22（平日）08:00～09:14 的 TDX 時刻表片段：機捷普通車與直達車、淡海輕軌兩個分支 */
    private fun realTimetable(line: String): List<TDXMetroRaw.StationTimeTable> {
        val rows = Fixture.data("metro_timetable_sample.txt").decodeToString().lines().filter { it.isNotEmpty() }.map { it.split(",") }.filter { it[0] == line }
        return timetables(
            rows.map { r ->
                val times = r[6].split(" ").mapNotNull { it.toIntOrNull() }
                    .map { m -> """{"DepartureTime":"%02d:%02d","TrainType":${r[5]}}""".format(8 + m / 60, m % 60) }
                """{"RouteID":"${r[1]}","LineID":"${r[0]}","Direction":${r[2]},"DestinationStaionID":"${r[3]}","StationID":"${r[4]}","Timetables":[${times.joinToString(",")}]}"""
            },
        )
    }

    /** 淡海輕軌 08:40：18、27 分從崁頂開的，和 30 分從漁人碼頭開的，共 3 班在路上 */
    @Test
    fun testRealTimetablesBecomePlausibleTrains() {
        val now = XCTUnwrap(isoDate("2026-12-22T08:40:00+08:00"))
        val t = now.epochSeconds
        for ((id, expected) in listOf("A" to 6..12, "V" to 3..3)) {
            val trains = line(id).scheduledTrains(realTimetable(id), now)
            val running = trains.count { it.plan.isRunning(t) }
            XCTAssertTrue(running in expected, "$id $running")
            for (train in trains) for ((a, b) in train.plan.stops.zipWithNext()) {
                XCTAssertGreaterThan(b.arrive, a.depart, id)
                XCTAssertGreaterThanOrEqual(b.depart, b.arrive, id)
                XCTAssertLessThan(abs(b.meters - a.meters) / (b.arrive - a.depart), 33, "$id 平均時速超過 120 公里")
            }
        }
        // 淡海輕軌兩個分支的車各走各的軌道
        XCTAssertEqual(line("V").scheduledTrains(realTimetable("V"), now).map { it.group }.toSet().size, 2)
    }

    @Test
    fun testLoopLineRunsBothWaysFromLizihnei() {
        val track = XCTUnwrap(line("C", system = "KRTC").tracks.firstOrNull())
        XCTAssertEqual(listOf(track.codes.first(), track.codes.last()), listOf("C1", "C1"))
        val up = XCTUnwrap(MetroTrainLine.order(track, "C1", emptySet(), "0"))
        val down = XCTUnwrap(MetroTrainLine.order(track, "C1", emptySet(), "1"))
        XCTAssertEqual(track.codes[up[1]], "C2")
        XCTAssertEqual(track.codes[down[1]], "C37")
    }

    // MARK: 車廂擁擠度

    private fun crowdingSample(): Pair<TRTCRaw.Crowding, TRTCRaw.TrackSnapshot> {
        val tracks = TRTCClient.decode<List<TRTCRaw.Track>>(Fixture.data("trtc_trackinfo_crowding.txt").decodeToString())
        val ex = TRTCClient.decode<List<TRTCRow>>(Fixture.data("trtc_carweight_ex.txt").decodeToString())
        val br = TRTCClient.decodeResult(ListSerializer(serializer<TRTCRow>()), "getCarWeightBRInfo", Fixture.data("trtc_carweight_br.txt").decodeToString())
        val date = XCTUnwrap(TRTCClient.parseTime(tracks.firstOrNull()?.NowDateTime))
        return TRTCRaw.Crowding(TRTCClient.highCapacityCrowding(ex), TRTCClient.wenhuCrowding(br)) to TRTCRaw.TrackSnapshot(tracks, date)
    }

    private fun crowdingTrains(line: MetroTrainLine, snapshot: TRTCRaw.TrackSnapshot): List<MetroTrainCrowding.Train> =
        line.observations(snapshot, snapshot.fetchedAt).mapIndexed { i, o ->
            val (track, destination) = o.group.split(">", limit = 2)
            MetroTrainCrowding.Train("$i", o.number, o.plan, line.tracks.first { it.id == track }, destination)
        }

    /** 真實資料：有車次號的車都有 6 節車廂的擁擠度，環狀線沒有 */
    @Test
    fun testHighCapacityTrainsGetSixCars() {
        val (crowding, snapshot) = crowdingSample()
        for (id in listOf("R", "BL", "G", "O")) {
            val line = line(id)
            val trains = crowdingTrains(line, snapshot)
            val cars = MetroTrainCrowding().cars(trains, crowding, line.system, snapshot.fetchedAt)
            XCTAssertGreaterThan(trains.size, 5, id)
            for (train in trains) {
                val number = train.number ?: continue
                XCTAssertEqual(cars[train.id], crowding.byTrainNumber[number], "$id $number")
                XCTAssertEqual(cars[train.id]?.size, 6, "$id $number")
            }
        }
        val y = line("Y")
        XCTAssertTrue(MetroTrainCrowding().cars(crowdingTrains(y, snapshot), crowding, y.system, snapshot.fetchedAt).isEmpty())
    }

    /** 文湖線：4 節車廂、同一組車不會對到兩班；對上之後即使推算不出來也跟著同一組車 */
    @Test
    fun testWenhuTrainsKeepTheirMatch() {
        val (crowding, snapshot) = crowdingSample()
        val line = line("BR")
        val trains = crowdingTrains(line, snapshot)
        val matcher = MetroTrainCrowding()
        val cars = matcher.cars(trains, crowding, line.system, snapshot.fetchedAt)
        XCTAssertGreaterThan(cars.size, trains.size / 3)
        XCTAssertTrue(cars.values.all { it.size == 4 })
        // 時間往後 10 分鐘，單靠時刻已經對不到，仍沿用原本的對應
        val later = snapshot.fetchedAt.adding(600.0)
        XCTAssertEqual(matcher.cars(trains, crowding, line.system, later), cars)
        XCTAssertLessThan(MetroTrainCrowding().cars(trains, crowding, line.system, later).size, cars.size)
    }

    /** 車身長度跟著車廂數；顏色和擁擠度不同時不能共用同一張圖（圓點的顏色另外在手機上測，見 `MapImageTests`） */
    @Test
    fun testTrainImageFollowsTheCars() {
        val red = androidx.compose.ui.graphics.Color.Red
        XCTAssertGreaterThan(MetroTrainImage.length(6), MetroTrainImage.length(4))
        XCTAssertEqual(MetroTrainImage.image(red, listOf(1, 2, 3, 4)).key == MetroTrainImage.image(red, listOf(1, 2, 3, 3)).key, false)
        XCTAssertEqual(MetroTrainImage.image(red, emptyList()).size.height, MetroTrainImage.length(0) + 8)
    }

    // MARK: 開關（開著時縮到全臺灣也顯示、關著時放到最大也不顯示，在畫面測試裡檢查，見 `TaiwanTransitUITests`）

    @Test
    fun testTrainsShrinkWithTheMapButStayVisible() {
        XCTAssertEqual(MetroTrainLayer.scale(1.0), 1)
        XCTAssertEqual(MetroTrainLayer.scale(3.0), 1)
        XCTAssertLessThan(MetroTrainLayer.scale(14.0), 0.7)
        XCTAssertEqual(MetroTrainLayer.scale(1_000.0), MetroTrainLayer.minScale)
    }

    @Test
    fun testLinesWithoutPublicDataHaveNoTrains() {
        for (system in network.systems) for (metro in system.lines) {
            XCTAssertEqual(MetroTrainLine.source(metro, true) == null, system.id == "TMRT" || metro.id == "MK", metro.name)
        }
    }

    companion object {
        private val network = MetroNetwork.loadBundled()!!
    }
}
