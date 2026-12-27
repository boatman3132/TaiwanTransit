package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import kotlin.math.abs

@Serializable
enum class RailSystem(val rawValue: String, val displayName: String) {
    @SerialName("tra")
    tra("tra", "臺鐵"),

    @SerialName("thsr")
    thsr("thsr", "高鐵");

    val title: String get() = "${displayName}時刻查詢"
}

@Serializable
data class RailStation(val id: String, val name: String, val city: String? = null)

data class RailFare(val label: String, val price: Int)

/** 列車在某站的到站／發車時間 */
data class TrainStop(val stationID: String, val name: String, val arrival: String?, val departure: String?) {
    /** 本站時間：有發車時間用發車時間，否則用到站時間（終點站） */
    val time: String? get() = departure ?: arrival
}

/** 列車目前位置（TDX 列車即時位置） */
data class TrainLivePosition(
    val stationID: String,
    val stationName: String,
    /** 0 進站中、1 在站上、2 已離站 */
    val status: Int,
    val delayMinutes: Int,
) {
    val statusText: String
        get() = when (status) {
            0 -> "進站中"
            1 -> "停靠中"
            else -> "已離站"
        }
}

/** 一班列車的完整停靠站（班次詳細頁使用） */
data class TrainRun(
    val stops: List<TrainStop>,
    val live: TrainLivePosition?,
    /** 上車站的停靠月台（例如「2」「3A」）；只有快到站的列車 TDX 才會給，還沒確定時為 null */
    val platform: String? = null,
)

data class TrainTrip(
    val trainNo: String,
    val typeName: String,
    val typeCode: String? = null,
    val departureTime: String,
    val arrivalTime: String,
    val endingStation: String,
    val note: String? = null,
    val delayMinutes: Int? = null,
    val fare: Int? = null,
    val wheelchair: Boolean = false,
    val bike: Boolean = false,
    val dining: Boolean = false,
    /** 停靠站（查詢結果附帶；詳細頁會再補齊整條路線） */
    val stops: List<TrainStop> = emptyList(),
    val startingStation: String? = null,
    /** 山線／海線／成追線 */
    val tripLine: String? = null,
) {
    val id: String get() = trainNo

    val durationMinutes: Int?
        get() {
            val d = Fmt.minutesOfDay(departureTime) ?: return null
            val a = Fmt.minutesOfDay(arrivalTime) ?: return null
            return if (a >= d) a - d else a + 24 * 60 - d
        }

    /** 是否為對號列車（自強、莒光、普悠瑪、太魯閣、高鐵） */
    val isReserved: Boolean get() = reservedKeywords.any { it in typeName }

    /** 準點時顯示「準點」；誤點時不另外標示（時間直接改成誤點後的時間，依晚幾分鐘上色） */
    val delayText: String? get() = if (delayMinutes != null && delayMinutes <= 0) "準點" else null

    /** 有誤點時，誤點後的發車／抵達時間（準點或沒有誤點資料時為 null） */
    val delayedDepartureTime: String? get() = shift(departureTime, delayMinutes)
    val delayedArrivalTime: String? get() = shift(arrivalTime, delayMinutes)

    companion object {
        private val reservedKeywords = listOf("自強", "莒光", "普悠瑪", "太魯閣", "高鐵", "觀光")

        /** "23:50" 晚 15 分 → "00:05"；沒有誤點回傳 null */
        fun shift(time: String, minutes: Int?): String? {
            if (minutes == null || minutes <= 0) return null
            return Fmt.clock((Fmt.minutesOfDay(time) ?: return null) + minutes)
        }
    }
}

/** 常用路線（起訖站）。 */
@Serializable
data class SavedRailRoute(
    val system: RailSystem,
    val from: RailStation,
    val to: RailStation,
    val isDefault: Boolean = false,
) {
    val id: String get() = "${system.rawValue}:${from.id}>${to.id}"
}

/** 常用路線的儲存位置（臺鐵、高鐵各一份）。 */
object SavedRailRoutes {
    fun key(system: RailSystem): String = "rail.saved.${system.rawValue}"

    private val serializer = ListSerializer(SavedRailRoute.serializer())

    fun load(system: RailSystem): List<SavedRailRoute> {
        val text = AppGroup.appDefaults.string(key(system)) ?: return emptyList()
        return attempt { TransitJson.decodeFromString(serializer, text) } ?: emptyList()
    }

    fun save(routes: List<SavedRailRoute>, system: RailSystem) =
        AppGroup.appDefaults.set(key(system), TransitJson.encodeToString(serializer, routes))

    /**
     * 依使用者目前位置挑一條常用路線放進查詢欄：起點或終點離使用者最近的那條；
     * 最近的是終點就反過來（例如人在公司附近，帶出回家的方向）。
     * 沒有位置、找不到車站座標，或最近的車站也超過 `maxDistance`（公尺）時，用預設路線（沒有預設就用第一條）。
     * 同樣近時：起點是這一站的優先，再來是預設路線，最後依清單順序。
     */
    fun suggested(
        routes: List<SavedRailRoute>, user: GeoPoint?, maxDistance: Double = 30_000.0,
        location: (RailStation) -> GeoPoint?,
    ): Pair<RailStation, RailStation>? {
        val fallback = (routes.firstOrNull { it.isDefault } ?: routes.firstOrNull())?.let { it.from to it.to }
        if (user == null) return fallback
        class Option(val from: RailStation, val to: RailStation, val distance: Double, val reversed: Boolean, val isDefault: Boolean)

        var best: Option? = null
        fun consider(o: Option) {
            val b = best
            val isBetter = when {
                b == null -> true
                abs(o.distance - b.distance) > 1 -> o.distance < b.distance
                o.reversed != b.reversed -> !o.reversed
                o.isDefault != b.isDefault -> o.isDefault
                else -> false
            }
            if (isBetter) best = o
        }
        for (r in routes) {
            location(r.from)?.let { consider(Option(r.from, r.to, it.distance(user), false, r.isDefault)) }
            location(r.to)?.let { consider(Option(r.to, r.from, it.distance(user), true, r.isDefault)) }
        }
        val found = best
        return if (found != null && found.distance <= maxDistance) found.from to found.to else fallback
    }
}

interface RailProvider {
    val system: RailSystem
    val isDemo: Boolean
    suspend fun stations(): List<RailStation>
    suspend fun trips(from: RailStation, to: RailStation, date: Instant): List<TrainTrip>
    suspend fun fares(from: RailStation, to: RailStation): List<RailFare>

    /** 班次詳細：整條路線的停靠站與目前位置 */
    suspend fun trainRun(trip: TrainTrip, from: RailStation, to: RailStation, date: Instant): TrainRun

    /** 某站今天開出的班次（車站時刻表，附即時誤點；依開車時間排序） */
    suspend fun stationDepartures(station: RailStation): List<StationDeparture>

    /**
     * 分階段載入某站的班次：先給只有時刻表的資料（很快就能先顯示最近幾班），再陸續補上誤點、山線／海線。
     * 沒有分階段的資料來源一次給完整結果。
     */
    fun stationDepartureStages(station: RailStation): Flow<StationDepartureUpdate> = flow {
        emit(StationDepartureUpdate(StationDepartureUpdate.Stage.complete, stationDepartures(station)))
    }
}

/** 分階段載入車站時刻表的其中一步 */
data class StationDepartureUpdate(val stage: Stage, val departures: List<StationDeparture>) {
    enum class Stage {
        /** 只有時刻表（還沒有誤點） */
        timetable,

        /** 加上即時誤點 */
        live,

        /** 全部完成（含山線／海線） */
        complete,
    }
}

object RailProviders {
    fun provider(system: RailSystem, demo: Boolean): RailProvider =
        if (demo) DemoRailProvider(system) else TDXRailProvider(system)

    /** 內建常用車站（未設定 TDX 金鑰時的示範與預設值；有金鑰時會改用 TDX 完整清單）。 */
    fun builtinStations(system: RailSystem): List<RailStation> = when (system) {
        RailSystem.tra -> listOf(
            "0900" to "基隆", "0990" to "松山", "1000" to "臺北", "1010" to "萬華", "1020" to "板橋",
            "1080" to "桃園", "1100" to "中壢", "1210" to "新竹", "3160" to "苗栗", "3300" to "臺中",
            "3360" to "彰化", "4080" to "嘉義", "4220" to "臺南", "4400" to "高雄", "5000" to "屏東",
            "7000" to "花蓮", "7190" to "宜蘭", "6000" to "臺東",
        )
        RailSystem.thsr -> listOf(
            "0990" to "南港", "1000" to "台北", "1010" to "板橋", "1020" to "桃園", "1030" to "新竹",
            "1035" to "苗栗", "1040" to "台中", "1043" to "彰化", "1047" to "雲林", "1050" to "嘉義",
            "1060" to "台南", "1070" to "左營",
        )
    }.map { RailStation(it.first, it.second) }
}

/** 依時間（"HH:mm"）排序用的分鐘數；讀不出來當 0 */
internal fun minuteOrZero(time: String): Int = Fmt.minutesOfDay(time) ?: 0
