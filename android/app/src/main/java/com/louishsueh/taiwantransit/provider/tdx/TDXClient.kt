package com.louishsueh.taiwantransit.provider.tdx

import android.util.Log
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.HTTPResponse
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.TDXCredentials
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.util.DISTANT_PAST
import com.louishsueh.taiwantransit.util.DataScope
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.age
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.modifiedAt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import com.louishsueh.taiwantransit.util.writeAtomically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 交通部 TDX 運輸資料流通服務 API 用戶端（OAuth2 client credentials）。
 *
 * 免費會員有流量限制（資料 API 依金鑰限制每秒次數；取 Token 每個 IP 每分鐘 20 次），所以所有 TDX 請求統一在這裡控管：
 * - Token：同時多個請求只取一次，並存起來，App 重開、小工具都沿用到過期（通常一天）
 * - 排隊：請求平均間隔送出（預設每秒最多 4 次），不會一次湧出；排隊中被取消的請求不會送出
 * - 合併：同一網址同時有多個請求時只送一次
 * - 快取：依資料類型保留回應（即時到站數秒；時刻表數小時、路線站序／線型／車站／票價 7 天，這兩類也存到手機，App 重開仍可用）
 * - 預先下載：帶著 `TDXBackgroundPriority` 發出的請求會讓前景請求先走，且彼此間隔較久
 * - 429：全部請求一起暫停後自動重試；還是失敗時，若有不太舊的資料就先回舊資料
 */
class TDXClient(
    private val http: OkHttpClient = HTTPClient.client,
    private val config: Configuration = Configuration(),
    private val loadCredentials: () -> TDXCredentials? = { TDXCredentialsStore.load() },
    private val tokenStore: TDXTokenStore = TDXTokenStore.appGroup,
    private val scope: CoroutineScope = DataScope,
) {
    data class Configuration(
        /** 兩次資料請求之間的最短間隔（秒）。免費會員約每秒 5 次，保守抓每秒 4 次。 */
        val minInterval: Double = 0.25,
        /** 遇到 429 最多重試幾次 */
        val maxRetries: Int = 2,
        /** 429 沒附 Retry-After 時的暫停秒數（每次重試加倍） */
        val backoff: Double = 1.5,
        /** 要求暫停超過這個秒數就不排隊等，直接回報（或用舊資料） */
        val maxWait: Double = 15.0,
        /** 回應快取的總大小上限（bytes） */
        val cacheByteLimit: Int = 20 * 1024 * 1024,
        /** 存到手機的回應放這裡（null = 只放記憶體） */
        val diskDirectory: File? = null,
        /** 手機上回應快取的大小上限（bytes），超過時從最舊的刪 */
        val diskByteLimit: Long = 60L * 1024 * 1024,
        /** 背景預先下載的請求彼此至少間隔幾秒 */
        val backgroundInterval: Double = 1.0,
        /** 各路徑的快取規則 */
        val cacheRule: (String) -> TDXCachePolicy.Rule = { TDXCachePolicy.rule(it) },
    )

    /** 保護下面所有狀態；只在很短的區塊裡持有，等待網路時不會占著 */
    private val lock = Any()

    // MARK: - Token

    private var token: TDXToken? = null
    private var tokenLoaded = false
    private var tokenTask: Pair<String, Deferred<TDXToken>>? = null

    suspend fun accessToken(credentials: TDXCredentials): String {
        val fingerprint = TDXToken.fingerprint(credentials)
        val task = synchronized(lock) {
            if (!tokenLoaded) {
                token = tokenStore.load()
                tokenLoaded = true
            }
            token?.let { if (it.fingerprint == fingerprint && it.expiry > Instant.now().adding(60)) return it.value }
            // 已經有人在取 Token：等同一個結果，不重複呼叫 Token 端點
            tokenTask?.takeIf { it.first == fingerprint && !it.second.isCompleted }?.second
                ?: scope.async(start = CoroutineStart.LAZY) { requestToken(credentials, fingerprint) }
                    .also { tokenTask = fingerprint to it }
        }
        try {
            val value = task.await()
            synchronized(lock) {
                if (tokenTask?.second === task) {
                    tokenTask = null
                    token = value
                    tokenStore.save(value)
                }
            }
            return value.value
        } catch (e: Exception) {
            synchronized(lock) { if (task.isCompleted && tokenTask?.second === task) tokenTask = null }
            throw e
        }
    }

    private suspend fun requestToken(credentials: TDXCredentials, fingerprint: String): TDXToken {
        val body = formBody(
            mapOf(
                "grant_type" to "client_credentials",
                "client_id" to credentials.clientID,
                "client_secret" to credentials.clientSecret,
            ),
        )
        val request = Request.Builder().url(tokenURL)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .post(body.toByteArray().toRequestBody(null))
            .build()
        // Token 端點的流量限制與資料 API 分開計算，所以不排進資料請求的隊伍
        val data = try {
            perform(request, paced = false)
        } catch (e: TransitError.Http) {
            throw if (e.code == 400) TransitError.Unauthorized else e
        }
        val raw = HTTPClient.decode<TDXRaw.TokenResponse>(data)
        return TDXToken(fingerprint, raw.access_token, Instant.now().adding(raw.expires_in ?: 3600))
    }

    private fun invalidateToken(value: String) = synchronized(lock) {
        if (token?.value != value) return
        token = null
        tokenStore.save(null)
    }

    /** 測試金鑰是否可用（一定會重新取 Token）。 */
    suspend fun verify(credentials: TDXCredentials) {
        synchronized(lock) {
            token = null
            tokenLoaded = true
            tokenStore.save(null)
        }
        accessToken(credentials)
    }

    // MARK: - 資料請求

    suspend inline fun <reified T> get(path: String, query: Map<String, String> = emptyMap()): T {
        val data = data(path, query)
        return withContext(Dispatchers.Default) { HTTPClient.decode<T>(data) }
    }

    suspend fun data(path: String, query: Map<String, String>): ByteArray {
        val credentials = loadCredentials() ?: throw TransitError.NeedsCredentials
        return cachedData(url(path, query), config.cacheRule(path), credentials)
    }

    private class CacheEntry(val data: ByteArray, val storedAt: Instant)
    private class Inflight(val task: Deferred<ByteArray>, var waiters: Int)

    private val cache = HashMap<String, CacheEntry>()
    private var cacheBytes = 0
    private val inflight = HashMap<String, Inflight>()

    private suspend fun cachedData(key: String, rule: TDXCachePolicy.Rule, credentials: TDXCredentials): ByteArray {
        if (rule.persist && synchronized(lock) { cache[key] == null }) {
            readDisk(key, rule.staleLimit)?.let { entry -> synchronized(lock) { if (cache[key] == null) insert(entry, key) } }
        }
        // 背景預先下載的低優先權要跟著請求走
        val priority: CoroutineContext = currentCoroutineContext()[TDXBackgroundPriority] ?: EmptyCoroutineContext
        val flight = synchronized(lock) {
            cache[key]?.let { if (it.storedAt.age() < rule.ttl) return it.data }
            inflight[key]?.takeIf { !it.task.isCompleted }?.also { it.waiters += 1 }
                ?: Inflight(scope.async(priority, CoroutineStart.LAZY) { fetch(key, credentials) }, 1).also { inflight[key] = it }
        }
        val data = try {
            flight.task.await()
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive) {
                waiterCancelled(key, flight)
                throw e
            }
            synchronized(lock) {
                if (inflight[key] === flight) inflight.remove(key)
                // 額度用完時，不太舊的資料總比錯誤訊息有用
                val entry = cache[key]
                if (e is TransitError.RateLimited && entry != null && entry.storedAt.age() < rule.staleLimit) return entry.data
            }
            throw e
        }
        val isFirst = synchronized(lock) {
            if (inflight[key] === flight) {
                inflight.remove(key)
                insert(CacheEntry(data, Instant.now()), key)
                true
            } else {
                false
            }
        }
        if (isFirst && rule.persist) writeDisk(data, key)
        return data
    }

    /** 等待者都取消了（例如搜尋字還在打），還在排隊的請求就不送出。 */
    private fun waiterCancelled(key: String, flight: Inflight) = synchronized(lock) {
        if (inflight[key] !== flight) return
        flight.waiters -= 1
        if (flight.waiters <= 0) {
            inflight.remove(key)
            flight.task.cancel()
        }
    }

    private fun insert(entry: CacheEntry, key: String) {
        cache[key]?.let { cacheBytes -= it.data.size }
        cache[key] = entry
        cacheBytes += entry.data.size
        if (cacheBytes <= config.cacheByteLimit) return
        // 超過上限：從最舊的開始丟
        for ((k, old) in cache.entries.sortedBy { it.value.storedAt }.map { it.key to it.value }) {
            if (cacheBytes <= config.cacheByteLimit) break
            if (k == key) continue
            cache.remove(k)
            cacheBytes -= old.data.size
        }
    }

    /** 清掉回應快取（記憶體與手機上的都清）。 */
    suspend fun clearCache() {
        synchronized(lock) {
            cache.clear()
            cacheBytes = 0
        }
        withContext(Dispatchers.IO) { config.diskDirectory?.deleteRecursively() }
    }

    // MARK: - 存到手機

    private var diskWrites = 0

    private fun diskFile(key: String): File? = config.diskDirectory?.let { File(it, sha256(key.toByteArray())) }

    private suspend fun readDisk(key: String, staleLimit: Double): CacheEntry? = withContext(Dispatchers.IO) {
        val file = diskFile(key) ?: return@withContext null
        val date = file.modifiedAt ?: return@withContext null
        if (date.age() >= staleLimit) {
            file.delete()
            return@withContext null
        }
        attempt { CacheEntry(file.readBytes(), date) }
    }

    private suspend fun writeDisk(data: ByteArray, key: String) = withContext(Dispatchers.IO) {
        val file = diskFile(key) ?: return@withContext
        attempt { file.writeAtomically(data) }
        val count = synchronized(lock) { ++diskWrites }
        if (count % 25 == 1) trimDisk()
    }

    /** 手機上的快取超過上限時，從最舊的開始刪到上限的八成。 */
    private fun trimDisk() {
        val files = config.diskDirectory?.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= config.diskByteLimit) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= config.diskByteLimit * 8 / 10) break
            total -= file.length()
            file.delete()
        }
    }

    /** 手機上已存的回應大小（bytes）與檔案數。 */
    suspend fun diskUsage(): Pair<Long, Int> = withContext(Dispatchers.IO) {
        val files = config.diskDirectory?.listFiles() ?: return@withContext 0L to 0
        files.sumOf { it.length() } to files.size
    }

    private suspend fun fetch(url: String, credentials: TDXCredentials): ByteArray {
        var retriedAuth = false
        while (true) {
            val token = accessToken(credentials)
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            try {
                return perform(request, paced = true)
            } catch (e: TransitError.Unauthorized) {
                if (retriedAuth) throw e
                // 存起來的 Token 可能已失效（例如金鑰在會員中心重新產生），換新的再試一次
                invalidateToken(token)
                retriedAuth = true
            }
        }
    }

    // MARK: - 排隊與 429 重試

    private val pacer = TDXRequestPacer(config.minInterval)

    /** 排到自己的時段再送出；遇到 429 依 Retry-After（或倍增的等待時間）暫停後重試。 */
    private suspend fun perform(request: Request, paced: Boolean): ByteArray {
        var attempt = 0
        while (true) {
            if (paced) waitForTurn()
            // 實際送出的請求（快取命中的不會到這裡）；只記路徑，不記金鑰或 Token
            Log.d("TDX", "GET ${request.url.encodedPath}")
            val response = HTTPClient.response(request, http)
            if (response.code == 429) {
                val wait = retryAfter(response) ?: (config.backoff * 2.0.pow(attempt))
                if (attempt >= config.maxRetries || wait > config.maxWait) {
                    if (paced) synchronized(lock) { pacer.pause(Instant.now().adding(min(wait, 120.0))) }
                    throw TransitError.RateLimited
                }
                attempt += 1
                if (paced) {
                    // 整個隊伍一起暫停，其他請求不會在這段時間繼續撞限制
                    synchronized(lock) { pacer.pause(Instant.now().adding(wait)) }
                } else {
                    delay((wait * 1000).toLong())
                }
                continue
            }
            HTTPClient.validate(response.code)
            return response.body
        }
    }

    /** 前景請求（使用者正在看的畫面）排隊中的數量；背景預先下載會等它們都送出 */
    private var foregroundQueued = 0
    private var lastSent = DISTANT_PAST

    private suspend fun waitForTurn() {
        val background = currentCoroutineContext()[TDXBackgroundPriority] != null
        if (background) {
            // 預先下載：讓使用者正在等的請求先走，且彼此間隔較久，不佔用額度
            while (synchronized(lock) { foregroundQueued > 0 || lastSent.age() < config.backgroundInterval }) delay(200)
        } else {
            synchronized(lock) { foregroundQueued += 1 }
        }
        try {
            while (true) {
                val now = Instant.now()
                val slot = synchronized(lock) {
                    if (pacer.pausedUntil.timeIntervalSince(now) > config.maxWait) throw TransitError.RateLimited
                    pacer.reserve(now)
                }
                val wait = slot.timeIntervalSince(now)
                if (wait > 0) delay(kotlin.math.ceil(wait * 1000).toLong())
                currentCoroutineContext().ensureActive()
                // 等待期間如果有別的請求撞到 429，就重新排到暫停之後
                val ready = synchronized(lock) {
                    val current = Instant.now()
                    (current >= pacer.pausedUntil).also { if (it) lastSent = current }
                }
                if (ready) return
            }
        } finally {
            if (!background) synchronized(lock) { foregroundQueued -= 1 }
        }
    }

    companion object {
        val shared: TDXClient by lazy {
            TDXClient(config = Configuration(diskDirectory = File(AppGroup.cacheDirectory, "TDXResponses")))
        }

        const val apiBase = "https://tdx.transportdata.tw/api/"
        const val tokenURL = "https://tdx.transportdata.tw/auth/realms/TDXConnect/protocol/openid-connect/token"
        const val registerURL = "https://tdx.transportdata.tw/register"

        /** Retry-After 標頭：秒數或 HTTP 日期。 */
        fun retryAfter(response: HTTPResponse): Double? {
            val value = response.headers["Retry-After"]?.trim()
            if (value.isNullOrEmpty()) return null
            value.toDoubleOrNull()?.let { return max(0.0, it) }
            return try {
                max(0.0, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().timeIntervalSince(Instant.now()))
            } catch (_: DateTimeParseException) {
                null
            }
        }

        // MARK: - URL helpers

        /** 百分比編碼：英數字與 -._~ 以外的都編碼 */
        private fun encode(text: String, extra: String = ""): String = buildString {
            for (byte in text.toByteArray()) {
                val c = byte.toInt().toChar()
                if (byte >= 0 && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~" || c in extra)) append(c)
                else append('%').append("%02X".format(byte.toInt() and 0xFF))
            }
        }

        fun formBody(params: Map<String, String>): String =
            params.toSortedMap().map { (k, v) -> "$k=${encode(v)}" }.joinToString("&")

        /** 路徑中的單一段（例如路線名稱「紅5」）做百分比編碼。 */
        fun segment(s: String): String = encode(s)

        fun url(path: String, query: Map<String, String>): String {
            val q = if ("\$format" in query) query else query + ("\$format" to "JSON")
            return apiBase + path + "?" + q.toSortedMap().map { (k, v) -> "${encode(k, "$")}=${encode(v)}" }.joinToString("&")
        }

        /** OData 字串常值（單引號需重複）。 */
        fun literal(s: String): String = "'" + s.replace("'", "''") + "'"
    }
}

internal fun sha256(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

// MARK: - 排隊

/** 背景預先下載：`withContext(TDXBackgroundPriority) { ... }` 裡的請求優先權較低。 */
object TDXBackgroundPriority : CoroutineContext.Element, CoroutineContext.Key<TDXBackgroundPriority> {
    override val key: CoroutineContext.Key<*> get() = this
}

/** 平均間隔排程：每個請求預約一個送出時間，彼此至少相隔 minInterval；遇到 429 時整個隊伍延後。 */
class TDXRequestPacer(private val minInterval: Double) {
    private var nextSlot: Instant = DISTANT_PAST
    var pausedUntil: Instant = DISTANT_PAST
        private set

    /** 預約下一個可送出的時間。 */
    fun reserve(now: Instant): Instant {
        val slot = maxOf(now, nextSlot, pausedUntil)
        nextSlot = slot.adding(minInterval)
        return slot
    }

    /** 在 until 之前都不再送出。 */
    fun pause(until: Instant) {
        pausedUntil = maxOf(pausedUntil, until)
        nextSlot = maxOf(nextSlot, until)
    }
}

// MARK: - 快取規則

object TDXCachePolicy {
    data class Rule(
        /** 這段時間內直接用快取，不呼叫 API */
        val ttl: Double,
        /** 遇到 429 時，這段時間內的舊資料仍可拿來顯示 */
        val staleLimit: Double,
        /** 也存到手機（App 重開、隔天都還能用） */
        val persist: Boolean = false,
    )

    private const val hour = 3600.0
    private const val day = 24 * hour

    /** 公車到站、車輛位置：自動更新最短 10 秒，快取短於它，同一輪重複的請求才會合併 */
    val realtime = Rule(ttl = 8.0, staleLimit = 120.0)

    /** 捷運進站、臺鐵列車位置（全台一份） */
    val liveBoard = Rule(ttl = 20.0, staleLimit = 180.0)

    /** 自行車可借可還數量 */
    val bikeAvailability = Rule(ttl = 30.0, staleLimit = 300.0)

    /** 附近站牌、附近自行車站：座標每次都不同，只放記憶體 */
    val nearby = Rule(ttl = hour, staleLimit = day)

    /** 「今天」的時刻表：網址不含日期，只放記憶體，避免隔天沿用到前一天的資料 */
    val today = Rule(ttl = 30 * 60.0, staleLimit = 6 * hour)

    /** 指定日期的時刻表 */
    val dailyTimetable = Rule(ttl = 3 * hour, staleLimit = 2 * day, persist = true)

    /** 路線、站序、線型、車站、票價、定期時刻表：很少變動，存手機 7 天 */
    val staticData = Rule(ttl = 7 * day, staleLimit = 30 * day, persist = true)

    fun rule(path: String): Rule = when {
        "/EstimatedTimeOfArrival" in path || "/RealTimeByFrequency" in path || "/RealTimeNearStop" in path -> realtime
        "LiveBoard" in path -> liveBoard
        "/Bike/Availability" in path -> bikeAvailability
        "/NearBy" in path -> nearby
        "/Today" in path -> today
        "/DailyTrainTimetable" in path || "/DailyTimetable" in path -> dailyTimetable
        else -> staticData
    }
}

// MARK: - Token 儲存

@Serializable
data class TDXToken(
    /** 金鑰的雜湊（換了金鑰就不沿用舊 Token；不存金鑰本身） */
    val fingerprint: String,
    val value: String,
    @Serializable(with = InstantSerializer::class) val expiry: Instant,
) {
    /** Token 不能出現在記錄檔裡 */
    override fun toString(): String = "TDXToken(…)"

    companion object {
        fun fingerprint(c: TDXCredentials): String = sha256("${c.clientID}\n${c.clientSecret}".toByteArray()).take(24)
    }
}

/** Token 存在設定裡：App 與小工具共用，重開 App 也不必重取（TDX 取 Token 也有次數限制）。 */
class TDXTokenStore(val load: () -> TDXToken?, val save: (TDXToken?) -> Unit) {
    companion object {
        private const val key = "tdx.accessToken"

        val appGroup = TDXTokenStore(
            load = { AppGroup.defaults.string(key)?.let { text -> attempt { TransitJson.decodeFromString<TDXToken>(text) } } },
            save = { token ->
                AppGroup.defaults.set(key, token?.let { TransitJson.encodeToString(TDXToken.serializer(), it) })
            },
        )

        /** 只放記憶體（測試用） */
        val memoryOnly = TDXTokenStore(load = { null }, save = {})
    }
}
