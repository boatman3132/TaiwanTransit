package com.louishsueh.taiwantransit.provider.bike

import com.louishsueh.taiwantransit.model.BusDataTime
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.util.FlexString
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 新北市資料開放平台（data.ntpc.gov.tw）YouBike 2.0 即時資料原始格式。 */
@Suppress("PropertyName", "ConstructorParameterNaming")
object NTPCYouBikeRaw {
    @Serializable
    class Station(
        val sno: FlexString = FlexString(),
        val sna: String? = null,
        val ar: String? = null,
        val act: FlexString? = null,
        val tot_quantity: FlexString? = null,
        val sbi_quantity: FlexString? = null,
        val bemp: FlexString? = null,
        val yb2_quantity: FlexString? = null,
        val eyb_quantity: FlexString? = null,
        val lat: FlexString? = null,
        val lng: FlexString? = null,
        val mday: String? = null,
    ) {
        val point: GeoPoint get() = GeoPoint(lat = lat?.double ?: 0.0, lon = lng?.double ?: 0.0)
    }
}

/** 新北市 YouBike 2.0（新北市資料開放平台，免金鑰，分頁下載，每頁 1000 站）。 */
object NTPCYouBikeCache {
    const val datasetURL = "https://data.ntpc.gov.tw/api/datasets/010e5b15-3823-4b20-b401-b1cf000550c5/json"
    const val pageSize = 1000

    /** 最多下載幾頁（目前約 1,600 站，2 頁） */
    const val maxPages = 6

    fun pageURL(page: Int): String = "$datasetURL?page=$page&size=$pageSize"

    private val file = OpenDataFileCache { download { HTTPClient.get(it) } }

    suspend fun stations(maxAge: Double = BikeDataAge.live): List<NTPCYouBikeRaw.Station> = file.value(maxAge)

    /** 前兩頁同時下載（目前剛好兩頁），第二頁也滿了才繼續往後抓 */
    suspend fun download(get: suspend (String) -> ByteArray): List<NTPCYouBikeRaw.Station> = coroutineScope {
        suspend fun load(page: Int): List<NTPCYouBikeRaw.Station> = HTTPClient.decode(get(pageURL(page)))
        val first = async { load(0) }
        val second = async { load(1) }
        var last = second.await()
        val all = ArrayList(first.await() + last)
        var page = 2
        while (last.size == pageSize && page < maxPages) {
            last = load(page)
            all += last
            page += 1
        }
        all
    }
}

/**
 * 雙北 YouBike：臺北市資料大平台（一個檔案）＋新北市資料開放平台（分頁），站點位置與即時數量都不經過 TDX。
 * 站點代碼一律 `ybk-<sno>`（兩市的 sno 不重複：臺北 5001…、新北 5002…）。
 */
object TwinCityYouBike {
    const val taipeiPart = "taipei-youbike"
    const val newTaipeiPart = "ntpc-youbike"
    val parts = listOf(taipeiPart, newTaipeiPart)

    private val ntpcTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)

    suspend fun stations(part: String): List<BikeStation> = when (part) {
        taipeiPart -> TaipeiYouBikeProvider.locations(YouBikeCache.stations())
        newTaipeiPart -> NTPCYouBikeCache.stations().mapNotNull { location(it) }
        else -> throw TransitError.NotFound
    }

    /** 雙北某點附近的即時數量；兩市分開查，一邊失敗不影響另一邊（兩邊都失敗才丟錯） */
    suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double = BikeDataAge.live): Map<String, BikeAvailability> {
        val sources = ArrayList<suspend () -> Map<String, BikeAvailability>>()
        if (OpenDataYouBike.isNeeded(taipeiPart, point, radius)) sources += {
            TaipeiYouBikeProvider.map(YouBikeCache.stations(maxAge), point, radius, limit = Int.MAX_VALUE).associate { s ->
                s.id to BikeAvailability(
                    availableBikes = s.availableBikes, emptyDocks = s.emptyDocks, isActive = s.isActive, updatedAt = s.updatedAt,
                )
            }
        }
        if (OpenDataYouBike.isNeeded(newTaipeiPart, point, radius)) sources += {
            availability(NTPCYouBikeCache.stations(maxAge), point, radius)
        }
        return mergeAll(sources)
    }

    fun location(s: NTPCYouBikeRaw.Station): BikeStation? {
        val p = s.point
        if (!p.isValid) return null
        return BikeStation.location(
            id = "ybk-${s.sno.value}", name = BikeProviders.cleanName(s.sna ?: s.sno.value),
            address = s.ar?.trim() ?: "", location = p, capacity = s.tot_quantity?.int, systemName = "YouBike 2.0",
        )
    }

    fun availability(raw: List<NTPCYouBikeRaw.Station>, point: GeoPoint, radius: Double): Map<String, BikeAvailability> {
        val result = HashMap<String, BikeAvailability>()
        for (s in raw) {
            val p = s.point
            if (!p.isValid || p.distance(point) > radius) continue
            result["ybk-${s.sno.value}"] = BikeAvailability(
                availableBikes = s.sbi_quantity?.int ?: 0,
                generalBikes = s.yb2_quantity?.int,
                electricBikes = s.eyb_quantity?.int,
                emptyDocks = s.bemp?.int ?: 0,
                isActive = (s.act?.value ?: "1") == "1",
                updatedAt = s.mday?.let { BusDataTime.parseLocal(it, ntpcTimeFormatter) },
            )
        }
        return result
    }
}
