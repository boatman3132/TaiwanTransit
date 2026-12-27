package com.louishsueh.taiwantransit.ui.components

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.rail.THSRNetwork
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale
import java.util.UUID

/** 搜尋到的地點（名稱、地址、座標）。 */
data class PlaceResult(
    val name: String,
    val address: String,
    val location: GeoPoint,
    val id: UUID = UUID.randomUUID(),
)

/**
 * 地點搜尋：捷運站、店家、景點、路名。
 * 內建的捷運、臺鐵、高鐵車站直接在手機裡找，其他用 OpenStreetMap 的地點搜尋（Photon，免金鑰）。
 */
object PlaceSearch {
    /** 台灣（含離島）的範圍 */
    val taiwanRegion = MapRegion(GeoPoint(23.7, 120.95), latitudeDelta = 4.5, longitudeDelta = 3.5)

    /** 先找目前位置附近（60 公里內）的結果；找不到再找全台灣（或 `fallback` 的範圍）。 */
    suspend fun search(query: String, near: GeoPoint, fallback: MapRegion = taiwanRegion): List<PlaceResult> {
        val nearby = run(query, near, MapRegion.meters(near, 60_000.0), fallback)
        if (nearby.isNotEmpty()) return nearby
        return run(query, near, fallback, fallback)
    }

    private suspend fun run(query: String, near: GeoPoint, region: MapRegion, fallback: MapRegion): List<PlaceResult> = coroutineScope {
        val stations = async { stations(query, near, region, fallback) }
        val places = async {
            val found = attempt { photon(query, near, region) } ?: emptyList()
            // 開放地圖上「臺」「台」兩種寫法都有，搜尋時卻當成不同的字：找不到就換另一種寫法再找一次
            val other = otherSpelling(query)
            if (found.isNotEmpty() || other == null) found else attempt { photon(other, near, region) } ?: emptyList()
        }
        merged(stations.await() + places.await())
    }

    /** 同名、位置很近的只留一個（同一座車站在開放地圖上常有好幾個點） */
    fun merged(places: List<PlaceResult>): List<PlaceResult> {
        val result = ArrayList<PlaceResult>()
        for (p in places) {
            val name = simplified(p.name)
            if (result.none { simplified(it.name) == name && it.location.distance(p.location) < 400 }) result += p
        }
        return result
    }

    /** 「臺」換成「台」，或反過來；沒有這個字時是 null */
    fun otherSpelling(query: String): String? = when {
        '臺' in query -> query.replace('臺', '台')
        '台' in query -> query.replace('台', '臺')
        else -> null
    }

    private fun simplified(name: String): String = name.replace("臺", "台").replace(" ", "")

    // MARK: 內建車站

    private class Station(val name: String, val kind: String, val location: GeoPoint)

    private val bundled: List<Station> by lazy {
        val metro = MetroNetwork.loadBundled(merged = false)?.systems.orEmpty().flatMap { system ->
            system.uniqueStations.map { Station(it.name, "${system.name}車站", it.location) }
        }
        val rail = TRANetwork.shared?.stations.orEmpty().map { Station("${it.name}車站", "臺鐵", it.location) }
        val highSpeed = THSRNetwork.shared.stations.map { Station("高鐵${it.name}站", "台灣高鐵", it.location) }
        metro + rail + highSpeed
    }

    /** `region` 裡的車站；站名完全相同時，更遠的（`fallback` 裡）也算，例如在台北搜尋「新竹」 */
    internal suspend fun stations(query: String, near: GeoPoint, region: MapRegion, fallback: MapRegion = region): List<PlaceResult> = withContext(Dispatchers.Default) {
        val q = stationKey(query)
        if (q.length < 2) return@withContext emptyList()
        fun isSame(station: Station) = stationKey(station.name).let { it == q || it.removePrefix("高鐵") == q }
        bundled.filter { q in stationKey(it.name) && (region.contains(it.location) || isSame(it) && fallback.contains(it.location)) }
            .sortedWith(compareBy({ !isSame(it) }, { it.location.distance(near) }))
            .take(3)
            .map { PlaceResult(it.name, it.kind, it.location) }
    }

    private fun stationKey(name: String): String {
        val s = simplified(name.trim())
        for (suffix in listOf("捷運站", "車站", "站")) if (s.length > suffix.length + 1 && s.endsWith(suffix)) return s.dropLast(suffix.length)
        return s
    }

    // MARK: Photon

    private suspend fun photon(query: String, near: GeoPoint, region: MapRegion): List<PlaceResult> {
        fun number(v: Double) = String.format(Locale.US, "%.5f", v)
        val url = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "10")
            // 只給大約位置（約 1 公里），足夠讓近的結果排在前面
            .addQueryParameter("lat", String.format(Locale.US, "%.2f", near.lat))
            .addQueryParameter("lon", String.format(Locale.US, "%.2f", near.lon))
            .addQueryParameter("bbox", listOf(region.west, region.south, region.east, region.north).joinToString(",") { number(it) })
            .build()
        return parse(HTTPClient.get(url.toString()))
    }

    /** 這個位置是哪裡：最近的地點名稱（沒有名稱時用路名與門牌）與地址 */
    suspend fun reverse(point: GeoPoint): PlaceResult? {
        val url = "https://photon.komoot.io/reverse".toHttpUrl().newBuilder()
            .addQueryParameter("lat", String.format(Locale.US, "%.6f", point.lat))
            .addQueryParameter("lon", String.format(Locale.US, "%.6f", point.lon))
            .addQueryParameter("limit", "1")
            .build()
        return parseReverse(HTTPClient.get(url.toString()), point)
    }

    fun parseReverse(data: ByteArray, point: GeoPoint): PlaceResult? {
        val p = HTTPClient.decode<PhotonResponse>(data).features.firstOrNull()?.properties ?: return null
        val name = p.name?.takeIf { it.isNotBlank() } ?: p.road ?: return null
        return PlaceResult(name, p.address(name), point)
    }

    fun parse(data: ByteArray): List<PlaceResult> =
        HTTPClient.decode<PhotonResponse>(data).features.mapNotNull { f ->
            val name = f.properties.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val c = f.geometry.coordinates.takeIf { it.size >= 2 } ?: return@mapNotNull null
            PlaceResult(name, f.properties.address(name), GeoPoint(c[1], c[0]))
        }

    @Serializable
    private class PhotonResponse(val features: List<Feature> = emptyList()) {
        @Serializable
        class Feature(val properties: Properties, val geometry: Geometry)

        @Serializable
        class Geometry(val coordinates: List<Double> = emptyList())

        @Serializable
        class Properties(
            val name: String? = null,
            val street: String? = null,
            val housenumber: String? = null,
            val district: String? = null,
            val city: String? = null,
            val county: String? = null,
            val state: String? = null,
            val country: String? = null,
            val countrycode: String? = null,
        ) {
            /** 路名加門牌 */
            val road: String?
                get() = street?.let { s -> s.replace(';', '、') + (housenumber?.let { if (it.endsWith("號") || countrycode != "TW") it else "${it}號" } ?: "") }

            /** 台灣的寫法：縣市、區、路、號連在一起，例如「臺北市大安區復興南路一段47號」 */
            fun address(placeName: String): String {
                val region = city ?: county ?: state
                val road = street?.takeIf { it != placeName }?.replace(';', '、')
                if (countrycode == "TW") {
                    val number = housenumber?.takeIf { road != null }?.let { if (it.endsWith("號")) it else "${it}號" }
                    return listOfNotNull(region, district?.takeIf { it != region }, road, number).joinToString("")
                }
                return listOfNotNull(road, district, region, country).distinct().joinToString("・")
            }
        }
    }
}
