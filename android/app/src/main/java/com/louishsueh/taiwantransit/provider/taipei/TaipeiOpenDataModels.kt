package com.louishsueh.taiwantransit.provider.taipei

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.InfoItem
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.Gunzip
import com.louishsueh.taiwantransit.util.WKT
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.serialization.Serializable
import java.time.Instant

/** 臺北市公車動態資訊開放資料（https://tcgbusfs.blob.core.windows.net/blobbus/）原始格式，欄位名稱照原始檔。 */
@Suppress("PropertyName", "ConstructorParameterNaming")
object TPRaw {
    @Serializable
    class Envelope<T>(val BusInfo: List<T>)

    @Serializable
    class Route(
        val Id: FlexString = FlexString(),
        val nameZh: String? = null,
        val departureZh: String? = null,
        val destinationZh: String? = null,
        val providerName: String? = null,
        val pathAttributeId: FlexString? = null,
        val goFirstBusTime: String? = null,
        val goLastBusTime: String? = null,
        val backFirstBusTime: String? = null,
        val backLastBusTime: String? = null,
        val holidayGoFirstBusTime: String? = null,
        val holidayGoLastBusTime: String? = null,
        val holidayBackFirstBusTime: String? = null,
        val holidayBackLastBusTime: String? = null,
        val peakHeadway: String? = null,
        val offPeakHeadway: String? = null,
        val holidayPeakHeadway: String? = null,
        val holidayOffPeakHeadway: String? = null,
        val headwayDesc: String? = null,
        val ticketPriceDescriptionZh: String? = null,
        val segmentBufferZh: String? = null,
        val roadMapUrl: String? = null,
    )

    @Serializable
    class Stop(
        val Id: FlexString = FlexString(),
        val routeId: FlexString = FlexString(),
        val nameZh: String? = null,
        val seqNo: FlexString? = null,
        val goBack: FlexString? = null,
        val longitude: FlexString? = null,
        val latitude: FlexString? = null,
        val stopLocationId: FlexString? = null,
    )

    @Serializable
    class Estimate(
        val RouteID: FlexString = FlexString(),
        val StopID: FlexString = FlexString(),
        val EstimateTime: FlexString = FlexString(),
        val GoBack: FlexString? = null,
    )

    /** 路線軌跡（GetBusShape.gz）：每筆是一條路線一個方向的 WKT 線型。 */
    @Serializable
    class Shape(
        val RouteID: FlexString = FlexString(),
        val SubRouteID: FlexString? = null,
        val GoBack: FlexString? = null,
        val wkt: String? = null,
    )

    @Serializable
    class Bus(
        val BusID: FlexString? = null,
        val CarType: FlexString? = null,
        val RouteID: FlexString? = null,
        val GoBack: FlexString? = null,
        val Longitude: FlexString? = null,
        val Latitude: FlexString? = null,
        val Azimuth: FlexString? = null,
        val Speed: FlexString? = null,
        val DataTime: FlexString? = null,
        val DutyStatus: FlexString? = null,
    )

    @Serializable
    class BusEvent(
        val BusID: FlexString? = null,
        val CarType: FlexString? = null,
        val RouteID: FlexString? = null,
        val GoBack: FlexString? = null,
        val StopID: FlexString? = null,
        val CarOnStop: FlexString? = null,
        val DataTime: FlexString? = null,
    )

    @Serializable
    class StopLocation(
        val id: FlexString = FlexString(),
        val name: String? = null,
        val lon: FlexString? = null,
        val lat: FlexString? = null,
    )
}

/** 一個實體站位（多條路線共用）。 */
data class TPLocation(val id: Int, val name: String, val point: GeoPoint)

data class TPStopMeta(val stopID: Int, val routeID: Int, val direction: Int, val name: String)

/** 處理過的靜態資料（路線、站牌、站位）。 */
class TPStaticData(
    val routes: Map<Int, BusRoute>,
    /** pathAttributeId → route Id（車輛資料的 RouteID 有時是 pathAttributeId） */
    val pathToRoute: Map<Int, Int>,
    /** route Id → 方向 → 依序的站牌 */
    val stopsByRoute: Map<Int, Map<Int, List<BusStop>>>,
    val stopMeta: Map<Int, TPStopMeta>,
    val locations: List<TPLocation>,
    /** 站位 id → 站牌 id */
    val stopsByLocation: Map<Int, List<Int>>,
    val loadedAt: Instant,
) {
    fun routeIDForVehicle(raw: Int): Int? = if (routes.containsKey(raw)) raw else pathToRoute[raw]
}

object TPParser {
    fun estimateState(raw: String): ArrivalState {
        val v = raw.trim().toIntOrNull() ?: return ArrivalState.Unknown
        return when {
            v >= 0 -> ArrivalState.Seconds(v)
            v == -1 -> notDeparted
            v == -2 -> ArrivalState.NoStop
            v == -3 -> ArrivalState.LastBusPassed
            v == -4 -> ArrivalState.NotOperating
            else -> ArrivalState.Unknown
        }
    }

    private val notDeparted = ArrivalState.NotDeparted(null)

    fun makeRoute(r: TPRaw.Route, id: Int): BusRoute {
        val details = ArrayList<InfoItem>()
        fun add(title: String, value: String?) {
            val v = value?.trim()
            if (!v.isNullOrEmpty()) details.add(InfoItem(title, v))
        }
        fun range(first: String?, last: String?): String? {
            val a = Fmt.hhmm(first) ?: return null
            val b = Fmt.hhmm(last) ?: return null
            return "$a – $b"
        }
        add("營運業者", r.providerName)
        add("去程首末班（平日）", range(r.goFirstBusTime, r.goLastBusTime))
        add("返程首末班（平日）", range(r.backFirstBusTime, r.backLastBusTime))
        add("去程首末班（假日）", range(r.holidayGoFirstBusTime, r.holidayGoLastBusTime))
        add("返程首末班（假日）", range(r.holidayBackFirstBusTime, r.holidayBackLastBusTime))
        add("尖峰班距", Fmt.headway(r.peakHeadway))
        add("離峰班距", Fmt.headway(r.offPeakHeadway))
        add("假日尖峰班距", Fmt.headway(r.holidayPeakHeadway))
        add("假日離峰班距", Fmt.headway(r.holidayOffPeakHeadway))
        add("班距說明", r.headwayDesc)
        add("票價", r.ticketPriceDescriptionZh)
        add("分段緩衝區", r.segmentBufferZh)
        add("路線圖", r.roadMapUrl)

        return BusRoute(
            source = BusSource.taipeiOpenData,
            providerID = id.toString(),
            name = r.nameZh?.trim() ?: id.toString(),
            departure = r.departureZh?.trim() ?: "",
            destination = r.destinationZh?.trim() ?: "",
            city = "Taipei",
            cityName = "雙北",
            operatorName = r.providerName?.trim() ?: "",
            details = details,
        )
    }

    fun buildStatic(routeData: ByteArray, stopData: ByteArray, locationData: ByteArray): TPStaticData {
        val routeMap = HashMap<Int, BusRoute>()
        val pathMap = HashMap<Int, Int>()
        for (r in HTTPClient.decode<TPRaw.Envelope<TPRaw.Route>>(routeData).BusInfo) {
            val id = r.Id.int ?: continue
            r.pathAttributeId?.int?.let { pathMap[it] = id }
            if (id !in routeMap) routeMap[id] = makeRoute(r, id)
        }

        val byRoute = HashMap<Int, HashMap<Int, MutableList<BusStop>>>()
        val meta = HashMap<Int, TPStopMeta>()
        val byLocation = HashMap<Int, MutableList<Int>>()
        // 同一個站名、站位代碼會出現在很多條路線上：共用同一個字串，省記憶體
        val names = HashMap<String, String>()
        fun shared(text: String): String = names.getOrPut(text) { text }
        for (s in HTTPClient.decode<TPRaw.Envelope<TPRaw.Stop>>(stopData).BusInfo) {
            val sid = s.Id.int ?: continue
            val rid = s.routeId.int ?: continue
            if (rid !in routeMap) continue
            val dir = s.goBack?.int ?: 0
            val name = shared(s.nameZh?.trim() ?: "")
            val locID = s.stopLocationId?.int
            byRoute.getOrPut(rid) { HashMap() }.getOrPut(dir) { ArrayList() }.add(
                BusStop(
                    id = sid.toString(), name = name,
                    location = GeoPoint(lat = s.latitude?.double ?: 0.0, lon = s.longitude?.double ?: 0.0),
                    sequence = s.seqNo?.int ?: 0,
                    stationID = locID?.let { shared(it.toString()) },
                ),
            )
            meta[sid] = TPStopMeta(sid, rid, dir, name)
            if (locID != null) byLocation.getOrPut(locID) { ArrayList() }.add(sid)
        }
        for (dirs in byRoute.values) for (list in dirs.values) list.sortBy { it.sequence }

        val locations = HTTPClient.decode<TPRaw.Envelope<TPRaw.StopLocation>>(locationData).BusInfo.mapNotNull { l ->
            val id = l.id.int ?: return@mapNotNull null
            val p = GeoPoint(lat = l.lat?.double ?: 0.0, lon = l.lon?.double ?: 0.0)
            if (p.isValid) TPLocation(id, shared(l.name?.trim() ?: ""), p) else null
        }
        return TPStaticData(routeMap, pathMap, byRoute, meta, locations, byLocation, Instant.now())
    }

    /** route Id → stop Id → 狀態 */
    fun parseEstimates(data: ByteArray): Map<Int, Map<Int, ArrivalState>> {
        val map = HashMap<Int, HashMap<Int, ArrivalState>>()
        for (e in HTTPClient.decode<TPRaw.Envelope<TPRaw.Estimate>>(data).BusInfo) {
            val r = e.RouteID.int ?: continue
            val s = e.StopID.int ?: continue
            val state = estimateState(e.EstimateTime.value)
            val stops = map.getOrPut(r) { HashMap() }
            val existing = stops[s]
            if (existing != null && existing.sortValue <= state.sortValue) continue
            stops[s] = state
        }
        return map
    }

    /**
     * route Id → 方向（0 去程、1 返程）→ 線型座標。只取主路線（SubRouteID 為 -1 或沒填），支線略過。
     * 檔案本身是陣列；保險起見也接受 `{"BusInfo": [...]}` 外層。
     */
    fun parseShapes(data: ByteArray): Map<Int, Map<Int, List<GeoPoint>>> {
        val list = if (isArray(data)) HTTPClient.decode<List<TPRaw.Shape>>(data)
        else HTTPClient.decode<TPRaw.Envelope<TPRaw.Shape>>(data).BusInfo
        val map = HashMap<Int, HashMap<Int, List<GeoPoint>>>()
        for (s in list) {
            val r = s.RouteID.int ?: continue
            val wkt = s.wkt ?: continue
            val sub = s.SubRouteID?.int
            if (sub != null && sub != -1) continue
            val dir = s.GoBack?.int ?: 0
            if (map[r]?.containsKey(dir) == true) continue
            val points = WKT.parsePoints(wkt)
            if (points.size >= 2) map.getOrPut(r) { HashMap() }[dir] = points
        }
        return map
    }

    /** JSON 的第一個字元（略過 BOM 與空白）是不是「[」 */
    private fun isArray(data: ByteArray): Boolean = attempt {
        Gunzip.stream(data).use { stream ->
            var c = stream.read()
            while (c in intArrayOf(0xEF, 0xBB, 0xBF, 0x20, 0x0A, 0x0D, 0x09)) c = stream.read()
            c == '['.code
        }
    } ?: false
}
