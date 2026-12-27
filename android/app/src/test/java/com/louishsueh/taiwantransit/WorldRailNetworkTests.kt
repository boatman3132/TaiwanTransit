package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.transitmap.TransitMapContent
import com.louishsueh.taiwantransit.feature.transitmap.TransitMapCountry
import com.louishsueh.taiwantransit.feature.transitmap.WorldRailNetwork
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import org.junit.Test

/** 內建的日本、韓國、中國鐵路路網 */
class WorldRailNetworkTests {
    private fun network(country: TransitMapCountry): WorldRailNetwork = XCTUnwrap(WorldRailNetwork.loadBundled(country), "${country.title}路網載入失敗")

    private fun station(name: String, n: WorldRailNetwork): WorldRailNetwork.Station = XCTUnwrap(n.stations.firstOrNull { it.name == name }, "找不到 $name")

    private fun WorldRailNetwork.nameOf(index: Int?): String? = index?.let { stations[it].name }

    @Test
    fun testDecodesGooglePolyline() {
        // Google 文件的範例
        val points = WorldRailNetwork.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        XCTAssertEqual(points.map { it.lat }, listOf(38.5, 40.7, 43.252))
        XCTAssertEqual(points.map { it.lon }, listOf(-120.2, -120.95, -126.453))
    }

    @Test
    fun testJapanHasAllShinkansenAndMainLines() {
        val n = network(TransitMapCountry.japan)
        val shinkansen = n.lines.filter { it.kind == WorldRailNetwork.Line.Kind.highspeed }
        XCTAssertEqual(
            shinkansen.map { it.name }.toSet(),
            setOf("東海道新幹線", "山陽新幹線", "東北新幹線", "上越新幹線", "北陸新幹線", "北海道新幹線", "九州新幹線", "西九州新幹線"),
        )
        XCTAssertEqual(n.lines.size, 29)
        val tokaido = XCTUnwrap(n.lines.firstOrNull { it.id == "JP-HSR-TOKAIDO" })
        // 實際長度 515.4 km
        XCTAssertEqual(tokaido.lengthKm, 515.4, 2)
        XCTAssertEqual(tokaido.sequences.map { it.size }, listOf(17))
        XCTAssertEqual(n.nameOf(tokaido.sequences[0].first()), "東京")
        XCTAssertEqual(n.nameOf(tokaido.sequences[0].last()), "新大阪")
    }

    @Test
    fun testNeighborsFollowStationOrder() {
        val n = network(TransitMapCountry.japan)
        val stops = n.stops(station("名古屋", n))
        val tokaido = XCTUnwrap(stops.firstOrNull())
        XCTAssertEqual(tokaido.line.name, "東海道新幹線", "高速鐵路排最前面")
        XCTAssertEqual(tokaido.previous.map { it.name }, listOf("三河安城"))
        XCTAssertEqual(tokaido.next.map { it.name }, listOf("岐阜羽島"))
        XCTAssertTrue(stops.any { it.line.name == "中央本線" })
        // 東京是起站：沒有前一站
        XCTAssertEqual(n.stops(station("東京", n)).firstOrNull { it.line.id == "JP-HSR-TOKAIDO" }?.previous?.size, 0)
    }

    @Test
    fun testSearchAcceptsTraditionalLocalAndEnglishNames() {
        val n = network(TransitMapCountry.japan)
        for (query in listOf("新橫濱", "新横浜", "Shin-Yokohama", "shin yokohama", "新橫濱站", "新横浜駅")) {
            XCTAssertEqual(n.search(query).firstOrNull()?.name, "新橫濱", query)
        }
        XCTAssertTrue(n.search("  ").isEmpty())
        XCTAssertTrue(n.search("不存在的車站").isEmpty())
    }

    /** 韓國：三條高速線；站間營業距離取自 SR 公開資料 */
    @Test
    fun testKoreaLines() {
        val n = network(TransitMapCountry.korea)
        XCTAssertEqual(
            n.lines.filter { it.kind == WorldRailNetwork.Line.Kind.highspeed }.map { it.name }.toSet(), setOf("京釜高速線", "湖南高速線", "水西平澤高速線"),
        )
        XCTAssertEqual(n.lines.size, 16)
        XCTAssertEqual(n.stations.size, 295)
        val honam = XCTUnwrap(n.lines.firstOrNull { it.name == "湖南高速線" })
        XCTAssertEqual(honam.lengthKm, 182.4, 3)
        val gyeongbu = XCTUnwrap(n.lines.firstOrNull { it.name == "京釜線" })
        XCTAssertEqual(gyeongbu.lengthKm, 441.7, 5)
        XCTAssertEqual(n.nameOf(gyeongbu.sequences.firstOrNull()?.firstOrNull()), "首爾")
        XCTAssertEqual(n.nameOf(gyeongbu.sequences.firstOrNull()?.lastOrNull()), "釜山")
        // 五松是京釜、湖南高速線與忠北線的交會站
        XCTAssertEqual(n.stops(station("五松", n)).map { it.line.name }.toSet(), setOf("京釜高速線", "湖南高速線", "忠北線"))
        // 高速線與一般鐵路共用的車站只有一筆
        XCTAssertEqual(n.stops(station("益山", n)).map { it.line.name }.toSet(), setOf("湖南高速線", "湖南線", "全羅線", "長項線"))
        XCTAssertEqual(n.stations.count { it.name == "釜山" }, 1)
        for ((query, name) in listOf("首爾" to "首爾", "서울역" to "首爾", "Gangneung" to "江陵", "安東" to "安東")) {
            XCTAssertEqual(n.search(query).firstOrNull()?.name, name, query)
        }
        for (query in listOf("釜山", "부산", "부산역", "Busan", "釜山站")) XCTAssertEqual(n.search(query).firstOrNull()?.name, "釜山", query)
    }

    /** 每一站都在所屬路線上、序列裡的位置都有效、座標在該國範圍內 */
    @Test
    fun testEveryStationSitsOnItsLines() {
        val bounds = mapOf(
            TransitMapCountry.japan to Pair(30.0..46.0, 128.0..146.0),
            TransitMapCountry.korea to Pair(34.0..38.7, 126.0..130.0),
            TransitMapCountry.china to Pair(17.0..54.0, 73.0..135.0),
        )
        for ((country, box) in bounds) {
            val n = network(country)
            XCTAssertFalse(n.source.isEmpty())
            XCTAssertEqual(n.stations.map { it.id }.toSet().size, n.stations.size)
            for (line in n.lines) {
                XCTAssertFalse(line.segments.isEmpty(), line.name)
                XCTAssertTrue(line.segments.all { it.size >= 2 }, line.name)
                XCTAssertTrue(line.segments.all { seg -> seg.all { it.lat in box.first && it.lon in box.second } }, line.name)
                for (seq in line.sequences) {
                    XCTAssertTrue(seq.all { it in n.stations.indices }, line.name)
                    for (i in seq) {
                        val p = n.stations[i].location
                        val d = MetroMapLayout.snap(p, line.segments, Double.POSITIVE_INFINITY).distance(p)
                        XCTAssertLessThan(d, 300, "${line.name} ${n.stations[i].name} 離路線 ${d.toInt()} 公尺")
                    }
                }
            }
            XCTAssertTrue(n.stations.all { n.stops(it).isNotEmpty() }, "有車站不屬於任何路線")
        }
    }

    @Test
    fun testMapContentCoversWholeNetwork() {
        for (country in TransitMapCountry.entries - TransitMapCountry.taiwan) {
            val n = network(country)
            val content = TransitMapContent(n)
            XCTAssertEqual(content.marks.size, n.stations.size)
            XCTAssertEqual(content.dotGroups.sumOf { it.marks.size }, n.stations.size)
            XCTAssertFalse(content.railways.isEmpty())
            XCTAssertTrue(n.stations.all { MapTestSupport.contains(content.boundary, it.location) })
        }
    }

    // iOS 版的 testRailwayDrawsOnlyVisibleRuns 檢查自己畫鐵道線時只畫畫面內的路段；Android 版由地圖元件裁切，沒有這段程式。
}
