package com.louishsueh.taiwantransit.feature.transitmap

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

/** 大眾運輸地圖可以看的國家 */
enum class TransitMapCountry(val rawValue: String, val title: String) {
    taiwan("tw", "台灣"),
    japan("jp", "日本"),
    korea("kr", "韓國"),
    china("cn", "中國");

    companion object {
        fun of(rawValue: String): TransitMapCountry? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * 內建的國外鐵路路網（`world_rail_jp.json`、`world_rail_kr.json`、`world_rail_cn.json`）：路線線型、車站與停靠順序。
 * 和 iOS 版共用同一份檔案，座標都是 WGS84。
 * - 日本：新幹線全線與 JR 在來線主要幹線，國土數值情報（鉄道データ）CC BY 4.0
 * - 韓國：高速鐵路（KTX、SRT 專用線），© OpenStreetMap contributors（ODbL），以 KORAIL、SR 公開資料核對
 * - 中國：高速鐵路，© OpenStreetMap contributors（ODbL）
 */
class WorldRailNetwork(data: ByteArray) {
    data class Station(
        val id: String,
        /** 繁體中文站名 */
        val name: String,
        /** 當地寫法（日文、韓文、簡體中文）；跟 `name` 一樣時是 null */
        val localName: String?,
        val englishName: String?,
        /** 已對齊到路線上的位置 */
        val location: GeoPoint,
        /** 縮小地圖時優先顯示站名 */
        val major: Boolean,
    )

    class Line(
        val id: String,
        val name: String,
        val localName: String?,
        val englishName: String?,
        val operatorName: String?,
        val kind: Kind,
        val color: String,
        val lengthKm: Double,
        val segments: List<List<GeoPoint>>,
        /** 依行車順序的車站（`stations` 裡的位置）；第一條是本線，其餘是支線 */
        val sequences: List<List<Int>>,
    ) {
        enum class Kind { highspeed, upgraded, conventional }
    }

    /** 車站卡片上的一條路線：這一站在這條線上的前後站 */
    class Stop(val line: Line, val previous: List<Station>, val next: List<Station>) {
        val id: String get() = line.id
    }

    val country: String
    val source: String
    val dataAsOf: String
    val lines: List<Line>
    val stations: List<Station>

    /** 車站（`stations` 裡的位置）→ 經過的路線（`lines` 裡的位置，高速鐵路在前） */
    private val linesByStation: List<List<Int>>
    private val indexByID: Map<String, Int>

    // MARK: 讀檔

    @Serializable
    private class FileContent(
        val country: String,
        val source: String,
        val dataAsOf: String,
        val lines: List<FileLine>,
        val stations: List<FileStation>,
    )

    @Serializable
    private class FileLine(
        val id: String,
        val name: String,
        val local: String? = null,
        val en: String? = null,
        @SerialName("operator") val operatorName: String? = null,
        val kind: Line.Kind,
        val color: String,
        val km: Double,
        val path: List<String>,
        val stations: List<List<Int>>,
    )

    @Serializable
    private class FileStation(
        val id: String,
        val name: String,
        val local: String? = null,
        val en: String? = null,
        val lat: Double,
        val lon: Double,
        val major: Boolean? = null,
    )

    init {
        val file = HTTPClient.decode(FileContent.serializer(), data)
        country = file.country
        source = file.source
        dataAsOf = file.dataAsOf
        stations = file.stations.map { Station(it.id, it.name, it.local, it.en, GeoPoint(it.lat, it.lon), it.major ?: false) }
        lines = file.lines.map {
            Line(
                it.id, it.name, it.local, it.en, it.operatorName, it.kind, it.color, it.km,
                it.path.map(::decodePolyline), it.stations,
            )
        }
        val serving = List(file.stations.size) { ArrayList<Int>() }
        file.lines.forEachIndexed { i, line ->
            for (s in line.stations.flatten().toSet()) serving.getOrNull(s)?.add(i)
        }
        linesByStation = serving
        indexByID = HashMap<String, Int>().also { map -> file.stations.forEachIndexed { i, s -> map.putIfAbsent(s.id, i) } }
    }

    // MARK: 查詢

    fun station(id: String): Station? = indexByID[id]?.let { stations[it] }

    fun isHighSpeed(stationAt: Int): Boolean = linesByStation[stationAt].any { lines[it].kind == Line.Kind.highspeed }

    /** 經過這一站的路線，以及各線的前後站（支線從這一站分出去時，會有兩個以上的下一站） */
    fun stops(station: Station): List<Stop> {
        val index = indexByID[station.id] ?: return emptyList()
        return linesByStation[index].map { li ->
            val line = lines[li]
            val previous = LinkedHashSet<Int>()
            val next = LinkedHashSet<Int>()
            for (seq in line.sequences) {
                seq.forEachIndexed { i, s ->
                    if (s != index) return@forEachIndexed
                    if (i > 0) previous += seq[i - 1]
                    if (i + 1 < seq.size) next += seq[i + 1]
                }
            }
            Stop(line, previous.map { stations[it] }, next.map { stations[it] })
        }
    }

    /** 用繁中、當地文字或英文站名找車站：完全相同的在前，其次是開頭相同、主要車站 */
    fun search(query: String, limit: Int = 6): List<Station> {
        val q = normalized(query)
        if (q.isEmpty()) return emptyList()
        val hits = ArrayList<Pair<Int, Station>>()
        for (st in stations) {
            val names = listOfNotNull(st.name, st.localName, st.englishName).map(::normalized)
            if (names.none { q in it }) continue
            val match = if (q in names) 0 else if (names.any { it.startsWith(q) }) 2 else 4
            hits += (match + if (st.major) 0 else 1) to st
        }
        return hits.sortedBy { it.first }.take(limit).map { it.second }
    }

    companion object {
        fun loadBundled(country: TransitMapCountry): WorldRailNetwork? {
            val data = AppResources.bytes("world_rail_${country.rawValue}.json") ?: return null
            return attempt { WorldRailNetwork(data) }
        }

        /** Google 編碼折線（1e-5 度） */
        fun decodePolyline(text: String): List<GeoPoint> {
            val result = ArrayList<GeoPoint>()
            var lat = 0
            var lon = 0
            var value = 0
            var shift = 0
            var isLat = true
            for (c in text) {
                val b = c.code - 63
                value = value or ((b and 0x1F) shl shift)
                shift += 5
                if (b >= 0x20) continue
                val delta = if (value and 1 == 1) (value shr 1).inv() else value shr 1
                if (isLat) lat += delta
                else {
                    lon += delta
                    result += GeoPoint(lat / 1e5, lon / 1e5)
                }
                isLat = !isLat
                value = 0
                shift = 0
            }
            return result
        }

        private val marks = Regex("\\p{Mn}+")

        /** 不分大小寫、全半形、變音符號 */
        private fun normalized(text: String): String {
            val folded = Normalizer.normalize(
                Normalizer.normalize(text.trim(), Normalizer.Form.NFKD).replace(marks, ""), Normalizer.Form.NFKC,
            ).lowercase(Locale.ROOT)
            val s = folded.replace("臺", "台").replace(" ", "").replace("-", "")
            for (suffix in listOf("車站", "駅", "站", "역")) if (s.length > suffix.length && s.endsWith(suffix)) return s.dropLast(suffix.length)
            return s
        }
    }
}
