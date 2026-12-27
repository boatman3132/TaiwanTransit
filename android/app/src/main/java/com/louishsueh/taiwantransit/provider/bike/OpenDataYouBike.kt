package com.louishsueh.taiwantransit.provider.bike

import com.louishsueh.taiwantransit.model.BusDataTime
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.provider.taipei.TwinCityBus
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.util.DataScope
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max

/**
 * 各縣市政府免金鑰的 YouBike 2.0 即時開放資料（站點位置與即時數量都在同一個檔案），不經過 TDX。
 *
 * | 縣市 | 來源 | 更新 |
 * |---|---|---|
 * | 臺北、新北 | 見 `TwinCityYouBike` | 1／5 分鐘 |
 * | 桃園 | 桃園市政府資料開放平台（data.gov.tw 28228） | 即時 |
 * | 臺中 | 臺中市政府資料開放平台（data.gov.tw 136781） | 10 分鐘 |
 * | 高雄 | 高雄市政府開放資料 API（data.gov.tw 173477） | 1 分鐘 |
 *
 * 新竹市只有每年更新一次的站點清單、其他縣市沒有自己的即時資料，仍查 TDX。
 * 站點代碼一律 `ybk-<sno>`，各縣市的 sno 開頭不同（臺北 5001、新北 5002、桃園 5003、臺中 5006、高雄 5012）不會重複。
 */
object OpenDataYouBike {
    /**
     * 縣市範圍：地圖不在附近就不下載那份資料。取自 2026-12 各縣市站點的實際範圍再往外約 3 公里；
     * 新站點超出範圍時只是那一站不更新數量（站點清單仍會顯示），之後調整範圍即可。
     */
    class Region(val minLat: Double, val maxLat: Double, val minLon: Double, val maxLon: Double) {
        /** 以 point 為中心、半徑 radius 公尺的圓是否碰到這個範圍 */
        fun covers(point: GeoPoint, radius: Double): Boolean {
            val dLat = radius / 111_000
            val dLon = radius / (111_000 * max(0.2, cos(point.lat * PI / 180)))
            return point.lat + dLat >= minLat && point.lat - dLat <= maxLat &&
                point.lon + dLon >= minLon && point.lon - dLon <= maxLon
        }
    }

    /** 有自己即時開放資料的縣市（雙北另外處理） */
    class Feed(
        val city: TDXCity,
        val part: String,
        val url: String,
        /** 一個或多個矩形（縣市形狀不規則時分成幾塊，避免涵蓋到鄰近縣市） */
        val regions: List<Region>,
    ) {
        fun covers(point: GeoPoint, radius: Double): Boolean = regions.any { it.covers(point, radius) }
    }

    val taoyuan = Feed(
        TDXCity.Taoyuan, "tao-youbike",
        "https://opendata.tycg.gov.tw/api/dataset/5ca2bfc7-9ace-4719-88ae-4034b9a5a55c/resource/08274d61-edbe-419d-8fcc-7a643831283d/download",
        listOf(Region(24.76, 25.15, 120.99, 121.44)),
    )
    val taichung = Feed(
        TDXCity.Taichung, "txg-youbike",
        "https://newdatacenter.taichung.gov.tw/api/v1/no-auth/resource.download?rid=bf0fee92-9980-418c-a095-2eacf2eb49f6",
        listOf(Region(23.99, 24.46, 120.47, 121.04)),
    )
    val kaohsiung = Feed(
        TDXCity.Kaohsiung, "khh-youbike",
        "https://openapi.kcg.gov.tw/Api/Service/Get/b4dd9c40-9027-4125-8666-06bef1756092",
        listOf(
            Region(22.44, 22.95, 120.14, 120.62),
            // 北邊只有甲仙一站，單獨一塊，免得涵蓋到臺南
            Region(23.05, 23.11, 120.55, 120.62),
        ),
    )

    val feeds = listOf(taoyuan, taichung, kaohsiung)

    /** 雙北的範圍（含邊界緩衝） */
    val twinCity = Region(24.60, 25.35, 121.25, 122.05)

    /** 走開放資料、不查 TDX 的縣市 */
    val cities: Set<TDXCity> = (TwinCityBus.cities + feeds.map { it.city }).toSet()

    /** 站點位置分成哪幾份（雙北兩份＋各縣市一份） */
    val parts: List<String> = TwinCityYouBike.parts + feeds.map { it.part }

    fun feed(part: String): Feed? = feeds.firstOrNull { it.part == part }

    // MARK: - 查詢

    suspend fun stations(part: String): List<BikeStation> {
        if (part in TwinCityYouBike.parts) return TwinCityYouBike.stations(part)
        val feed = feed(part) ?: throw TransitError.NotFound
        return OpenYouBikeCache.stations(feed).mapNotNull { location(it) }
    }

    /**
     * 某點附近的即時數量：只下載附近有站點的縣市；各縣市分開查，一邊失敗不影響其他（全部失敗才丟錯）。
     * 不在任何有開放資料的縣市附近時回空的。
     * @param maxAge 幾秒內下載過的檔案可以直接用。
     */
    suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double = BikeDataAge.live): Map<String, BikeAvailability> {
        val needed = feeds.filter { it.covers(point, radius) && isNeeded(it.part, point, radius) }
        val sources = buildList<suspend () -> Map<String, BikeAvailability>> {
            if (twinCity.covers(point, radius)) add { TwinCityYouBike.availability(point, radius, maxAge) }
            for (feed in needed) add { availability(OpenYouBikeCache.stations(feed, maxAge), point, radius) }
        }
        return mergeAll(sources)
    }

    /**
     * 要不要下載這一份：手機裡的站點清單說這份在範圍內一站都沒有，就不必抓
     * （縣市範圍是方形，在臺北市中心也會碰到新北的範圍）。還沒有站點清單時照抓。
     */
    suspend fun isNeeded(part: String, point: GeoPoint, radius: Double, index: BikeStationIndex = BikeStationIndex.shared): Boolean =
        index.hasStations(part, point, radius) ?: true

    /** 這個點附近有沒有開放資料可查（有的話就不必問 TDX） */
    fun covers(point: GeoPoint, radius: Double): Boolean = twinCity.covers(point, radius) || feeds.any { it.covers(point, radius) }

    // MARK: - 轉換（純函式）

    private val timeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.US)

    /** 三種包法：直接是陣列（臺中）、`{"retVal":[…]}`（桃園）、`{"data":{"retVal":[…]}}`（高雄） */
    fun decode(data: ByteArray): List<OpenYouBikeRaw.Station> =
        attempt { HTTPClient.decode<List<OpenYouBikeRaw.Station>>(data) }
            ?: attempt { HTTPClient.decode<OpenYouBikeRaw.Wrapped>(data) }?.let { it.retVal ?: it.data?.retVal }
            ?: throw TransitError.BadResponse

    fun location(s: OpenYouBikeRaw.Station): BikeStation? = s.point?.let { p ->
        BikeStation.location(
            id = "ybk-${s.sno.value}", name = BikeProviders.cleanName(s.sna ?: s.sno.value), address = s.ar?.trim() ?: "",
            location = p, capacity = s.tot?.int, systemName = "YouBike 2.0",
        )
    }

    fun availability(raw: List<OpenYouBikeRaw.Station>, point: GeoPoint, radius: Double): Map<String, BikeAvailability> {
        val result = HashMap<String, BikeAvailability>()
        for (s in raw) {
            val p = s.point ?: continue
            if (p.distance(point) > radius) continue
            result["ybk-${s.sno.value}"] = BikeAvailability(
                availableBikes = s.sbi?.int ?: 0,
                generalBikes = s.sbi_detail?.yb2,
                electricBikes = s.sbi_detail?.eyb,
                emptyDocks = s.bemp?.int ?: 0,
                isActive = (s.act?.value ?: "1") == "1",
                updatedAt = s.mday?.let { BusDataTime.parseLocal(it, timeFormatter) },
            )
        }
        return result
    }
}

/** 幾個來源同時查、合併結果（先列的優先）；一邊失敗不影響其他，全部都沒結果才丟第一個錯 */
internal suspend fun mergeAll(sources: List<suspend () -> Map<String, BikeAvailability>>): Map<String, BikeAvailability> {
    val results = coroutineScope {
        sources.map { source ->
            async {
                try {
                    source() to null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyMap<String, BikeAvailability>() to e
                }
            }
        }.awaitAll()
    }
    val merged = HashMap<String, BikeAvailability>()
    for ((map, _) in results) for ((id, value) in map) merged.putIfAbsent(id, value)
    if (merged.isEmpty()) results.firstNotNullOfOrNull { it.second }?.let { throw it }
    return merged
}

/** 各縣市 YouBike 2.0 開放資料共同格式（欄位名稱與 YouBike 官方一致；型別、`sbi_detail` 寫法各縣市不同）。 */
@Suppress("PropertyName", "ConstructorParameterNaming")
object OpenYouBikeRaw {
    @Serializable
    class Wrapped(val retVal: List<Station>? = null, val data: Inner? = null) {
        @Serializable
        class Inner(val retVal: List<Station>? = null)
    }

    @Serializable
    class Station(
        val sno: FlexString = FlexString(),
        val sna: String? = null,
        val ar: String? = null,
        val act: FlexString? = null,
        val tot: FlexString? = null,
        val sbi: FlexString? = null,
        val bemp: FlexString? = null,
        val lat: FlexString? = null,
        val lng: FlexString? = null,
        val mday: String? = null,
        val sbi_detail: Detail? = null,
    ) {
        val point: GeoPoint?
            get() = GeoPoint(lat = lat?.double ?: 0.0, lon = lng?.double ?: 0.0).takeIf { it.isValid }
    }

    /** 可借車輛細分：`{"yb2":"14","eyb":"9"}`（桃園、高雄）或 `"4,0"`（臺中，依序 2.0、2.0E） */
    @Serializable(with = DetailSerializer::class)
    data class Detail(val yb2: Int?, val eyb: Int?)

    object DetailSerializer : KSerializer<Detail> {
        override val descriptor = buildClassSerialDescriptor("Detail")

        override fun deserialize(decoder: Decoder): Detail {
            val element = (decoder as JsonDecoder).decodeJsonElement()
            if (element is JsonObject) {
                fun number(key: String) = (element[key] as? JsonPrimitive)?.contentOrNull?.let { FlexString(it).int }
                return Detail(number("yb2"), number("eyb"))
            }
            val parts = ((element as? JsonPrimitive)?.contentOrNull ?: "").split(",").filter { it.isNotEmpty() }.map { it.trim().toIntOrNull() }
            return Detail(parts.getOrNull(0), parts.getOrNull(1))
        }

        override fun serialize(encoder: Encoder, value: Detail) = throw UnsupportedOperationException("只讀不寫")
    }
}

/** 即時數量多新才可以用（秒） */
object BikeDataAge {
    /** 地圖、確認站點：整份檔案 30 秒內重用 */
    const val live = 30.0

    /** 規劃路線：3 分鐘內的數量先拿來挑站，不必等下載；挑好後再用最新的確認（見 `BikeNavigator`） */
    const val recent = 180.0
}

/**
 * 一份開放資料檔案的記憶體快取：還夠新就重用；同時多個請求只下載一次
 * （規劃路線時，地圖、借車站、還車站會同時要同一個檔案，各抓一份會互搶頻寬）。
 */
class OpenDataFileCache<T>(private val now: () -> Instant = Instant::now, private val load: suspend () -> T) {
    private val lock = Any()
    private var cached: Pair<Instant, T>? = null
    private var task: Deferred<T>? = null

    /** @param maxAge 幾秒內下載過的可以直接用 */
    suspend fun value(maxAge: Double = BikeDataAge.live): T {
        val running = synchronized(lock) {
            cached?.let { (date, value) -> if (now().timeIntervalSince(date) < maxAge) return value }
            task?.takeIf { !it.isCompleted } ?: DataScope.async(start = CoroutineStart.LAZY) {
                load().also { value -> synchronized(lock) { cached = now() to value } }
            }.also { task = it }
        }
        return running.await()
    }
}

/** 桃園、臺中、高雄各一份 */
object OpenYouBikeCache {
    private val files = OpenDataYouBike.feeds.associate { feed ->
        feed.part to OpenDataFileCache { OpenDataYouBike.decode(HTTPClient.get(feed.url)) }
    }

    suspend fun stations(feed: OpenDataYouBike.Feed, maxAge: Double = BikeDataAge.live): List<OpenYouBikeRaw.Station> =
        (files[feed.part] ?: throw TransitError.NotFound).value(maxAge)
}
