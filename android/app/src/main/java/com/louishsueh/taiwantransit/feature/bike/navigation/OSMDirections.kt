package com.louishsueh.taiwantransit.feature.bike.navigation

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.util.DataScope
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

/**
 * OpenStreetMap 的步行／單車路線（FOSSGIS 提供的 OSRM 服務，免金鑰；連不上時改用同單位的 Valhalla）。
 *
 * 使用規定是每秒最多一次請求，所以同時要查的幾段（例如三個候選站的步行路線）合併成一次：
 * 把每段的起訖點依序當成途經點，再取出奇數段；兩次請求至少隔 1 秒。
 */
class OSMDirections(private val get: suspend (String) -> ByteArray = { HTTPClient.get(it) }) : DirectionsProvider {
    private class Pending(val from: GeoPoint, val to: GeoPoint) {
        val result = CompletableDeferred<NavRoute>()
    }

    private val lock = Any()
    private val waiting = HashMap<TravelMode, MutableList<Pending>>()
    private val turn = Mutex()
    private var lastRequest = 0L

    override suspend fun route(from: GeoPoint, to: GeoPoint, mode: TravelMode): NavRoute {
        val pending = Pending(from, to)
        val startsBatch = synchronized(lock) {
            val list = waiting.getOrPut(mode) { ArrayList() }
            list += pending
            list.size == 1
        }
        if (startsBatch) DataScope.launch { send(mode) }
        return pending.result.await()
    }

    private suspend fun send(mode: TravelMode) {
        // 等一下，讓同時要查的一起送
        delay(40)
        while (true) {
            val batch = turn.withLock {
                val wait = lastRequest + minInterval - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                lastRequest = System.currentTimeMillis()
                synchronized(lock) {
                    val list = waiting.getValue(mode)
                    val batch = list.take(maxPairs)
                    // 留著一個佔位，等這批送完再看有沒有新的
                    if (list.size > maxPairs) list.subList(0, maxPairs).clear() else waiting.remove(mode)
                    batch
                }
            }
            val routes = attempt { osrm(batch, mode) } ?: attempt { valhalla(batch, mode) }
            batch.forEachIndexed { i, p ->
                val route = routes?.getOrNull(i)
                if (route != null) p.result.complete(route)
                else p.result.completeExceptionally(BikeTripError(BikeTripProblem.noRoute))
            }
            if (synchronized(lock) { waiting[mode].isNullOrEmpty() || batch.size < maxPairs }) return
        }
    }

    // MARK: OSRM

    private suspend fun osrm(batch: List<Pending>, mode: TravelMode): List<NavRoute?> {
        val profile = if (mode == TravelMode.ride) "routed-bike" else "routed-foot"
        val points = batch.flatMap { listOf(it.from, it.to) }.joinToString(";") { coordinate(it) }
        val data = get("https://routing.openstreetmap.de/$profile/route/v1/driving/$points?overview=false&steps=true&geometries=polyline6&continue_straight=false")
        return parseOSRM(data, mode, batch.size)
    }

    // MARK: Valhalla（備援）

    private suspend fun valhalla(batch: List<Pending>, mode: TravelMode): List<NavRoute?> {
        val request = ValhallaRequest(
            locations = batch.flatMap { listOf(it.from, it.to) }.map { ValhallaRequest.Location(it.lat, it.lon) },
            costing = if (mode == TravelMode.ride) "bicycle" else "pedestrian",
        )
        val url = "https://valhalla1.openstreetmap.de/route".toHttpUrl().newBuilder()
            .addQueryParameter("json", TransitJson.encodeToString(ValhallaRequest.serializer(), request)).build()
        return parseValhalla(get(url.toString()), mode, batch.size)
    }

    companion object {
        val shared: OSMDirections by lazy { OSMDirections() }

        /** 兩次請求至少隔多久（毫秒；服務規定每秒最多一次） */
        private const val minInterval = 1_000L

        /** 一次最多合併幾段 */
        private const val maxPairs = 10

        private fun coordinate(p: GeoPoint) = String.format(Locale.US, "%.6f,%.6f", p.lon, p.lat)

        /** OSRM 的每一步是「在這步的起點做動作，再沿線型前進」；換成「走完一段線型後做動作」 */
        fun parseOSRM(data: ByteArray, mode: TravelMode, count: Int): List<NavRoute?> {
            val response = HTTPClient.decode<OSRMResponse>(data)
            val legs = response.routes?.firstOrNull()?.legs ?: return emptyList()
            return (0 until count).map { i ->
                val leg = legs.getOrNull(i * 2) ?: return@map null
                val steps = leg.steps
                val segments = steps.dropLast(1).mapIndexed { k, step ->
                    val next = steps[k + 1]
                    NavRoute.Segment(
                        ManeuverText.osrm(next.maneuver.type, next.maneuver.modifier, next.name, next.maneuver.exit),
                        decodePolyline6(step.geometry),
                    )
                }
                NavRoute(mode, segments, leg.duration).takeIf { it.points.isNotEmpty() }
            }
        }

        fun parseValhalla(data: ByteArray, mode: TravelMode, count: Int): List<NavRoute?> {
            val legs = HTTPClient.decode<ValhallaResponse>(data).trip?.legs ?: return emptyList()
            return (0 until count).map { i ->
                val leg = legs.getOrNull(i * 2) ?: return@map null
                val shape = decodePolyline6(leg.shape)
                val segments = leg.maneuvers.dropLast(1).mapIndexed { k, m ->
                    val next = leg.maneuvers[k + 1]
                    val from = m.begin_shape_index.coerceIn(0, shape.size)
                    val to = (m.end_shape_index + 1).coerceIn(from, shape.size)
                    NavRoute.Segment(ManeuverText.valhalla(next.type, next.street_names?.firstOrNull()), shape.subList(from, to))
                }
                NavRoute(mode, segments, leg.summary.time).takeIf { it.points.isNotEmpty() }
            }
        }

        /** 編碼折線（1e-6 度） */
        fun decodePolyline6(text: String): List<GeoPoint> {
            val result = ArrayList<GeoPoint>()
            var lat = 0L
            var lon = 0L
            var value = 0L
            var shift = 0
            var isLat = true
            for (c in text) {
                val b = c.code - 63
                value = value or ((b and 0x1F).toLong() shl shift)
                shift += 5
                if (b >= 0x20) continue
                val delta = if (value and 1L == 1L) (value shr 1).inv() else value shr 1
                if (isLat) lat += delta
                else {
                    lon += delta
                    result += GeoPoint(lat / 1e6, lon / 1e6)
                }
                isLat = !isLat
                value = 0
                shift = 0
            }
            return result
        }
    }

    @Serializable
    private class OSRMResponse(val routes: List<Route>? = null) {
        @Serializable
        class Route(val legs: List<Leg>)

        @Serializable
        class Leg(val steps: List<Step>, val duration: Double)

        @Serializable
        class Step(val geometry: String, val name: String = "", val maneuver: Maneuver)

        @Serializable
        class Maneuver(val type: String, val modifier: String? = null, val exit: Int? = null)
    }

    @Serializable
    private class ValhallaRequest(val locations: List<Location>, val costing: String, val directions_type: String = "maneuvers") {
        @Serializable
        class Location(val lat: Double, val lon: Double, val type: String = "break")
    }

    @Serializable
    private class ValhallaResponse(val trip: Trip? = null) {
        @Serializable
        class Trip(val legs: List<Leg>)

        @Serializable
        class Leg(val maneuvers: List<Maneuver>, val shape: String, val summary: Summary)

        @Serializable
        class Summary(val time: Double)

        @Serializable
        class Maneuver(
            val type: Int,
            val street_names: List<String>? = null,
            val begin_shape_index: Int,
            val end_shape_index: Int,
        )
    }
}

/** 把路線服務的動作代碼寫成中文指示（寫法同 iOS 版用的 Apple 地圖，例如「右轉進入復興南路一段」） */
object ManeuverText {
    const val arrive = "抵達目的地"

    fun osrm(type: String, modifier: String?, name: String, exit: Int?): String {
        val turn = when (modifier) {
            "uturn" -> "迴轉"
            "sharp right", "right" -> "右轉"
            "slight right" -> "稍向右轉"
            "slight left" -> "稍向左轉"
            "sharp left", "left" -> "左轉"
            else -> null
        }
        return when (type) {
            "arrive" -> arrive
            "depart" -> "出發"
            // 只是換了路名、還是直直走：不必提示
            "new name", "notification" -> if (turn == null || modifier?.startsWith("slight") == true) "" else into(turn, name)
            "roundabout", "rotary" -> into("進入圓環，從第 ${exit ?: 1} 個出口離開", name)
            "exit roundabout", "exit rotary" -> ""
            "fork" -> when {
                modifier?.contains("left") == true -> into("靠左", name)
                modifier?.contains("right") == true -> into("靠右", name)
                else -> into("直行", name)
            }
            else -> if (turn == null) (if (name.isEmpty() || type == "continue") "" else into("直行", name)) else into(turn, name)
        }
    }

    fun valhalla(type: Int, name: String?): String {
        val street = name ?: ""
        return when (type) {
            1, 2, 3 -> "出發"
            4, 5, 6 -> arrive
            9 -> into("稍向右轉", street)
            10, 11, 18, 20 -> into("右轉", street)
            12, 13 -> into("迴轉", street)
            14, 15, 19, 21 -> into("左轉", street)
            16 -> into("稍向左轉", street)
            23 -> into("靠右", street)
            24 -> into("靠左", street)
            26 -> "進入圓環"
            27 -> into("離開圓環", street)
            39 -> "搭電梯"
            40 -> "走階梯"
            41 -> "搭電扶梯"
            // 路名改變、繼續直行：不必提示
            else -> ""
        }
    }

    private fun into(action: String, name: String): String = if (name.isEmpty()) action else "${action}進入$name"
}
