package com.louishsueh.taiwantransit.provider.metro

import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.persistence.KeyValueStore
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.SingleFlight
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 臺北捷運公司 API 帳號密碼（由北捷核發給 API 會員）。
 *
 * 使用者可以在「設定 › 臺北捷運金鑰」填自己的帳密；沒填時用建置時內建的那組（公開發佈的安裝檔沒有）。
 * 內建的帳密放在 `TaiwanTransit/Resources/TRTCAPI.plist`（不進版本控制，與 iOS 版共用），內含 `Username`、`Password` 兩個字串。
 * 檔案不存在或欄位空白時視為未設定，北捷進站動態改回 TDX。
 */
class TRTCCredentials(username: String, password: String) {
    val username = username.trim()
    val password = password.trim()
    val isComplete: Boolean get() = username.isNotEmpty() && password.isNotEmpty()

    /** 不讓密碼出現在記錄檔 */
    override fun toString() = "TRTCCredentials(username=…, password=…)"
}

object TRTCCredentialsStore {
    private const val resourceName = "TRTCAPI.plist"

    fun load(): TRTCCredentials? = AppResources.bytes(resourceName)?.let { parse(String(it)) }

    /** 讀 XML 格式的 plist 裡的帳號與密碼 */
    fun parse(plist: String): TRTCCredentials? {
        fun value(key: String): String? =
            Regex("<key>$key</key>\\s*<string>([^<]*)</string>").find(plist)?.groupValues?.get(1)?.let { TRTCClient.xmlUnescaped(it) }

        val credentials = TRTCCredentials(value("Username") ?: return null, value("Password") ?: return null)
        return credentials.takeIf { it.isComplete }
    }

    private val loaded by lazy { keepBundled(load()) }

    /** UI 測試不打北捷 API（畫面維持固定的示範狀態）；要看列車的測試用啟動參數 `metro.liveInTests` 打開 */
    private val bundled: TRTCCredentials? get() = if (AppGroup.isUITesting && AppGroup.appDefaults.bool("metro.liveInTests") != true) null else loaded

    /** 使用者自己填的帳密 */
    fun saved(defaults: KeyValueStore = AppGroup.defaults): TRTCCredentials? = read("trtc", defaults)

    fun save(credentials: TRTCCredentials?, defaults: KeyValueStore = AppGroup.defaults) = write("trtc", credentials, defaults)

    /**
     * 內建的帳密在手機裡也留一份：從自己建置的版本更新成公開版（沒有內建）之後照樣能用，不必重新輸入。
     *
     * @return 這一版內建的帳密；沒有內建時是先前留下的那一份
     */
    fun keepBundled(bundled: TRTCCredentials?, defaults: KeyValueStore = AppGroup.defaults): TRTCCredentials? {
        if (bundled == null) return read("trtc.bundled", defaults)
        write("trtc.bundled", bundled, defaults)
        return bundled
    }

    private fun read(prefix: String, defaults: KeyValueStore): TRTCCredentials? {
        val username = defaults.string("$prefix.username") ?: return null
        val password = defaults.string("$prefix.password") ?: return null
        return TRTCCredentials(username, password).takeIf { it.isComplete }
    }

    private fun write(prefix: String, credentials: TRTCCredentials?, defaults: KeyValueStore) {
        if (credentials != null && credentials.isComplete) {
            defaults.set("$prefix.username", credentials.username)
            defaults.set("$prefix.password", credentials.password)
        } else {
            defaults.remove("$prefix.username")
            defaults.remove("$prefix.password")
        }
    }

    /** 實際使用的帳密：自己填的優先 */
    val current: TRTCCredentials? get() = saved() ?: bundled

    enum class Source { none, builtIn, user }

    val source: Source get() = if (saved() != null) Source.user else if (bundled != null) Source.builtIn else Source.none
}

@Suppress("PropertyName", "ConstructorParameterNaming")
object TRTCRaw {
    /** 列車到站資訊（TrackInfo）：全路網每站每個方向最近一班車 */
    @Serializable
    data class Track(
        val TrainNumber: String? = null,
        val StationName: String? = null,
        val DestinationName: String? = null,
        /** 「01:28」（分:秒）或「列車進站」 */
        val CountDown: String? = null,
        val NowDateTime: String? = null,
    )

    /** 車站代號清單（GetStationList）：路徑查詢用的 SID 與站碼對照 */
    @Serializable
    data class Station(val SID: String? = null, val SCODE: String? = null, val SCNAME: String? = null)

    /** 一次抓到的全路網列車到站資訊；fetchedAt 是收到回應的時間（倒數秒數以這個時間或資料時間為起點） */
    data class TrackSnapshot(val tracks: List<Track>, val fetchedAt: Instant)

    /** 車廂擁擠度：1 舒適、2 正常、3 略擠、4 擁擠（每節車廂一個數字，依 1 號車起排） */
    data class Crowding(
        /** 高運量（淡水信義、松山新店、中和新蘆、板南線）：車次號 → 各車廂擁擠度 */
        val byTrainNumber: Map<String, List<Int>> = emptyMap(),
        /** 文湖線：每班車最近一次記錄（北捷到站資料沒有文湖線車次號，靠位置對應） */
        val wenhu: List<WenhuTrain> = emptyList(),
    )

    /** 文湖線列車最近一次經過的車站與擁擠度 */
    data class WenhuTrain(
        val trainNumber: String,
        /** 上行：站碼數字遞增（往南港展覽館）；下行：遞減（往動物園） */
        val upward: Boolean,
        /** 站碼數字（BR10 → 10） */
        val stationNumber: Int,
        val updated: Instant,
        val cars: List<Int>,
    )

    /** 搭乘路徑及旅程時間（GetRecommandRoute） */
    @Serializable
    data class Route(
        val EntryStationID: String? = null,
        val ExitStationID: String? = null,
        /** 「台北車站-中山-雙連-…」 */
        val Path: String? = null,
        val Time: FlexString? = null,
        val TransferStations: String? = null,
    )
}

/** 擁擠度 API 每筆資料：欄位名稱各支 API 不同（Cart1L…、Car1…），統一當字串表讀 */
typealias TRTCRow = Map<String, FlexString?>

/**
 * 臺北捷運公司 API 用戶端（SOAP）。
 *
 * 回應本體是一段 JSON，後面接著空的 SOAP 封套；帳號密碼錯誤時 JSON 是一個字串（例如「您的帳號或密碼錯誤!」）。
 * - 列車到站：一次回傳全路網，快取幾秒供各車站共用，同時多個請求只送一次
 * - 車站代號清單：不需帳密，App 執行期間只抓一次
 */
class TRTCClient(
    private val http: OkHttpClient = HTTPClient.client,
    private val loadCredentials: () -> TRTCCredentials? = { TRTCCredentialsStore.current },
    private val now: () -> Instant = { Instant.now() },
) {
    val isConfigured: Boolean get() = loadCredentials() != null

    /** 用指定的帳密實際查一次列車到站資訊；帳密錯誤時丟出錯誤 */
    suspend fun verify(credentials: TRTCCredentials) {
        TRTCClient(http, { credentials }, now).trackInfo()
    }

    /** 換帳密後丟掉用舊帳密抓的資料 */
    fun clearCache() {
        tracks = null
        crowding = null
    }

    // MARK: - 列車到站

    @Volatile
    private var tracks: TRTCRaw.TrackSnapshot? = null
    private val tracksFlight = SingleFlight<TRTCRaw.TrackSnapshot>()

    suspend fun trackInfo(): TRTCRaw.TrackSnapshot {
        tracks?.let { if (now().timeIntervalSince(it.fetchedAt) < trackInfoTTL) return it }
        val c = loadCredentials() ?: throw TransitError.NeedsCredentials
        return tracksFlight.run {
            val value: List<TRTCRaw.Track> = call(trackInfoURL, envelope("getTrackInfo", auth(c)))
            TRTCRaw.TrackSnapshot(value, now()).also { tracks = it }
        }
    }

    // MARK: - 車廂擁擠度

    @Volatile
    private var crowding: Pair<Instant, TRTCRaw.Crowding>? = null
    private val crowdingFlight = SingleFlight<TRTCRaw.Crowding>()

    /** 高運量與文湖線車廂擁擠度；其中一支失敗時仍回傳另一支的資料。 */
    suspend fun crowdingInfo(): TRTCRaw.Crowding {
        crowding?.let { (date, value) -> if (now().timeIntervalSince(date) < crowdingTTL) return value }
        val c = loadCredentials() ?: throw TransitError.NeedsCredentials
        return crowdingFlight.run {
            supervisorScope {
                val high = async { call<List<TRTCRow>>(carWeightURL, envelope("getCarWeightByInfoEx", auth(c))) }
                val wenhu = async { callResult<List<TRTCRow>>(carWeightBRURL, "getCarWeightBRInfo", envelope("getCarWeightBRInfo", auth(c))) }
                var firstError: Exception? = null
                suspend fun rows(wait: suspend () -> List<TRTCRow>): List<TRTCRow>? = try {
                    wait()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    firstError = firstError ?: e
                    null
                }
                val h = rows { high.await() }
                val w = rows { wenhu.await() }
                if (h == null && w == null) throw firstError ?: TransitError.BadResponse
                TRTCRaw.Crowding(highCapacityCrowding(h ?: emptyList()), wenhuCrowding(w ?: emptyList())).also { crowding = now() to it }
            }
        }
    }

    // MARK: - 路徑及旅程時間

    @Volatile
    private var stations: List<TRTCRaw.Station>? = null
    private val stationsFlight = SingleFlight<List<TRTCRaw.Station>>()
    private val routes = ConcurrentHashMap<String, TRTCRaw.Route>()

    suspend fun stationList(): List<TRTCRaw.Station> = stations ?: stationsFlight.run {
        call<List<TRTCRaw.Station>>(routeURL, envelope("GetStationList", emptyMap())).also { stations = it }
    }

    /** 兩站（站碼，例如 BL12、O11）之間的建議路徑與旅程時間；站碼不在北捷清單裡時回傳 null。 */
    suspend fun route(fromCode: String, toCode: String): TRTCRaw.Route? {
        val key = "$fromCode>$toCode"
        routes[key]?.let { return it }
        val c = loadCredentials() ?: throw TransitError.NeedsCredentials
        val list = stationList()
        val entry = list.firstOrNull { it.SCODE == fromCode }?.SID ?: return null
        val exit = list.firstOrNull { it.SCODE == toCode }?.SID ?: return null
        val body = envelope(
            "GetRecommandRoute",
            mapOf("entrySid" to entry, "exitSid" to exit, "username" to c.username, "password" to c.password),
        )
        return call<TRTCRaw.Route>(routeURL, body).also { routes[key] = it }
    }

    // MARK: - SOAP

    private fun auth(c: TRTCCredentials) = mapOf("userName" to c.username, "passWord" to c.password)

    private suspend inline fun <reified T> call(url: String, body: String): T = decode(serializer<T>(), post(url, body))

    /** 結果放在 SOAP 封套的 `<方法Result>` 欄位裡（JSON 經過 XML 跳脫）的 API，例如文湖線擁擠度。 */
    private suspend inline fun <reified T> callResult(url: String, method: String, body: String): T =
        decodeResult(serializer<T>(), method, post(url, body))

    private suspend fun post(url: String, body: String): String {
        val request = Request.Builder().url(url)
            .header("Content-Type", "text/xml; charset=utf-8")
            .post(body.toByteArray().toRequestBody(null))
            .build()
        val response = HTTPClient.response(request, http)
        HTTPClient.validate(response.code)
        return String(response.body)
    }

    companion object {
        val shared by lazy { TRTCClient() }

        /** 北捷 API 的使用規範與會員申請方式 */
        const val registerURL = "https://www.metro.taipei/cp.aspx?n=BDEB860F2BE3E249"
        const val trackInfoURL = "https://api.metro.taipei/metroapi/TrackInfo.asmx"
        const val routeURL = "https://ws.metro.taipei/trtcBeaconBE/RouteControl.asmx"
        const val carWeightURL = "https://api.metro.taipei/metroapi/CarWeight.asmx"
        const val carWeightBRURL = "https://api.metro.taipei/metroapi/CarWeightBR.asmx"

        /** 列車到站資訊的快取秒數（北捷每隔數秒更新） */
        const val trackInfoTTL = 10.0

        /** 擁擠度快取秒數（北捷約每站更新一次） */
        const val crowdingTTL = 20.0

        /** 「Cart1L」…「Cart6L」或「Car1」…「Car6」依序取出（1~4 以外的值視為沒有資料） */
        fun carLevels(row: TRTCRow): List<Int> {
            val levels = ArrayList<Int>()
            for (i in 1..8) {
                val v = (row["Cart${i}L"] ?: row["Car$i"])?.int ?: break
                levels += if (v in 1..4) v else 0
            }
            return if (levels.any { it > 0 }) levels else emptyList()
        }

        fun highCapacityCrowding(rows: List<TRTCRow>): Map<String, List<Int>> {
            val result = HashMap<String, List<Int>>()
            for (row in rows) {
                val number = row["TrainNumber"]?.value?.trim()
                val cars = carLevels(row)
                if (!number.isNullOrEmpty() && cars.isNotEmpty()) result[number] = cars
            }
            return result
        }

        /** 文湖線資料含每班車經過最近幾站的記錄，只留每班車最新的一筆。 */
        fun wenhuCrowding(rows: List<TRTCRow>): List<TRTCRaw.WenhuTrain> {
            val latest = HashMap<String, TRTCRaw.WenhuTrain>()
            for (row in rows) {
                val number = row["TrainNumber"]?.value
                val direction = row["DU"]?.value
                if (number.isNullOrEmpty() || (direction != "上行" && direction != "下行")) continue
                val n = row["StationID"]?.value?.takeIf { it.startsWith("BR") }?.drop(2)?.toIntOrNull() ?: continue
                val updated = parseTime(row["UpdateTime"]?.value) ?: continue
                val cars = carLevels(row)
                if (cars.isEmpty()) continue
                val old = latest[number]
                if (old == null || old.updated < updated) latest[number] = TRTCRaw.WenhuTrain(number, direction == "上行", n, updated, cars)
            }
            return latest.values.sortedBy { it.trainNumber }
        }

        private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        /** 北捷資料時間「2026-12-09 09:39:06」（臺北時間） */
        fun parseTime(text: String?): Instant? = try {
            text?.let { LocalDateTime.parse(it.trim(), timeFormatter).atZone(Fmt.taipeiZone).toInstant() }
        } catch (_: DateTimeParseException) {
            null
        }

        fun <T> decodeResult(strategy: DeserializationStrategy<T>, method: String, text: String): T {
            val start = text.indexOf("<${method}Result>")
            val end = text.indexOf("</${method}Result>", max(start, 0))
            // 沒有結果欄位時，可能和其他 API 一樣把 JSON 放在封套前面
            if (start < 0 || end < 0) return decode(strategy, text)
            return decode(strategy, xmlUnescaped(text.substring(start + method.length + "<Result>".length, end)))
        }

        private fun max(a: Int, b: Int) = if (a > b) a else b

        /** SOAP 1.1 請求本體；參數依字母排序（北捷不在意順序，排序只為了測試穩定）。 */
        fun envelope(method: String, params: Map<String, String>): String {
            val fields = params.toSortedMap().map { (k, v) -> "<$k>${xmlEscaped(v)}</$k>" }.joinToString("")
            val inner = if (fields.isEmpty()) "<$method xmlns=\"http://tempuri.org/\" />"
            else "<$method xmlns=\"http://tempuri.org/\">$fields</$method>"
            return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<soap:Envelope xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
                "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" " +
                "xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">" +
                "<soap:Body>$inner</soap:Body></soap:Envelope>"
        }

        fun xmlEscaped(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")

        fun xmlUnescaped(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        inline fun <reified T> decode(text: String): T = decode(serializer<T>(), text)

        /** 取出 SOAP 封套前面的 JSON 再解碼；JSON 是字串時代表北捷回報錯誤（例如帳密錯誤）。 */
        fun <T> decode(strategy: DeserializationStrategy<T>, text: String): T {
            val json = text.substringBefore("<?xml").trim()
            if (json.isEmpty()) throw TransitError.BadResponse
            if (json.startsWith("\"")) {
                val message = attempt { HTTPClient.decode<String>(json.toByteArray()) } ?: throw TransitError.BadResponse
                // 有的 API 把 JSON 陣列再包成字串（例如板南線擁擠度）
                attempt { HTTPClient.decode(strategy, message.toByteArray()) }?.let { return it }
                if ("帳號" in message || "密碼" in message) throw TransitError.Service("臺北捷運 API 帳號或密碼錯誤。")
                throw TransitError.Service("臺北捷運 API：$message")
            }
            return HTTPClient.decode(strategy, json.toByteArray())
        }
    }
}
