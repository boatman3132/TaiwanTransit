package com.louishsueh.taiwantransit.model

import com.louishsueh.taiwantransit.util.Fmt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** 公車資料來源。 */
@Serializable
enum class BusSource {
    /** 臺北市公車動態開放資料（免金鑰） */
    @SerialName("taipeiOpenData")
    taipeiOpenData,

    /** 交通部 TDX 運輸資料流通服務（需金鑰，全台） */
    @SerialName("tdx")
    tdx;

    val displayName: String
        get() = when (this) {
            taipeiOpenData -> "臺北市開放資料"
            tdx -> "TDX 全台資料"
        }
}

/** 路線資訊頁面上的一列資料，例如「營運業者：大都會客運」。 */
@Serializable
data class InfoItem(val title: String, val value: String) {
    val id: String get() = title
    val url: String? get() = value.takeIf { it.startsWith("http") }
}

/** 公車路線。 */
@Serializable
data class BusRoute(
    val source: BusSource,
    /** 資料來源內的路線代碼（臺北開放資料：route Id；TDX：RouteUID） */
    val providerID: String,
    val name: String,
    val departure: String,
    val destination: String,
    /** TDX 縣市代碼（例如 Taipei、NewTaipei、InterCity） */
    val city: String,
    val cityName: String,
    val operatorName: String,
    val details: List<InfoItem> = emptyList(),
) {
    val id: String get() = "${source.name}:$providerID"

    /** 方向顯示文字，0 = 去程（往終點），1 = 返程（往起點）。 */
    fun headsign(direction: Int): String = when (direction) {
        0 -> if (destination.isEmpty()) "去程" else "往$destination"
        1 -> if (departure.isEmpty()) "返程" else "往$departure"
        else -> "環狀線"
    }

    val endpointsText: String
        get() = if (departure.isEmpty() && destination.isEmpty()) cityName else "$departure ⇄ $destination"
}

/** 公車站牌（單一路線、單一方向上的一個站位）。 */
@Serializable
data class BusStop(
    val id: String,
    val name: String,
    val location: GeoPoint,
    val sequence: Int,
    val stationID: String? = null,
) {
    /** 虛擬站：公車動態系統在國道、快速道路上設的定位點，公車不停靠，例如「國道3號50Km(虛擬站不停靠)」 */
    val isVirtual: Boolean get() = name.contains("虛擬站")
}

/** 路線的一個行駛方向。 */
data class RouteDirection(
    val direction: Int,
    val headsign: String,
    val stops: List<BusStop>,
    val shape: List<GeoPoint>,
) {
    val id: Int get() = direction
}

data class RouteDetail(val route: BusRoute, val directions: List<RouteDirection>)

/** 路線頁略過的站（虛擬站、官方標「不停靠」的站）：記下每一站換成哪一個實際停靠的站。 */
data class SkippedStops(
    /** 方向 → 略過的站 ID → 前一個實際停靠的站 ID（前面沒有站就用下一個） */
    val replacements: Map<Int, Map<String, String>> = emptyMap(),
) {
    fun realStopID(stopID: String, direction: Int?): String {
        if (direction != null) replacements[direction]?.get(stopID)?.let { return it }
        return replacements.values.firstNotNullOfOrNull { it[stopID] } ?: stopID
    }

    /** 回報在略過的站的公車改列在前一個實際停靠的站（剛離開那一站），時刻表上才看得到這台車 */
    fun relocate(vehicles: List<BusVehicle>): List<BusVehicle> {
        if (replacements.isEmpty()) return vehicles
        return vehicles.map { bus ->
            val stopID = bus.stopID ?: return@map bus
            val real = realStopID(stopID, bus.direction)
            if (real == stopID) bus else bus.copy(stopID = real, isAtStop = false)
        }
    }

    companion object {
        /**
         * 拿掉站序裡不停靠的站（預設是虛擬站）；整個方向都不停靠時不動。
         * 線型不動：沒有軌跡的路線用站牌連線時，國道上的轉折還是照虛擬站的位置畫。
         */
        fun remove(
            detail: RouteDetail,
            isSkipped: (BusStop, Int) -> Boolean = { stop, _ -> stop.isVirtual },
        ): Pair<RouteDetail, SkippedStops> {
            val replacements = mutableMapOf<Int, Map<String, String>>()
            val directions = detail.directions.map { d ->
                val real = d.stops.filter { !isSkipped(it, d.direction) }
                val first = real.firstOrNull()
                if (real.size == d.stops.size || first == null) return@map d
                val map = mutableMapOf<String, String>()
                var previous = first.id
                for (stop in d.stops) {
                    if (isSkipped(stop, d.direction)) map[stop.id] = previous else previous = stop.id
                }
                replacements[d.direction] = map
                d.copy(stops = real)
            }
            return detail.copy(directions = directions) to SkippedStops(replacements)
        }
    }
}

/** 預估到站狀態。 */
sealed interface ArrivalState {
    /** 預估秒數 */
    data class Seconds(val value: Int) : ArrivalState

    /** 尚未發車（可能附下一班發車時間） */
    data class NotDeparted(val next: Instant?) : ArrivalState

    /** 尚未發車，依公告時刻表推算的班次 */
    data class Scheduled(val arrival: ScheduledArrival) : ArrivalState

    /** 交管不停靠 */
    data object NoStop : ArrivalState

    /** 末班車已過 */
    data object LastBusPassed : ArrivalState

    /** 今日未營運 */
    data object NotOperating : ArrivalState

    /** 無資料 */
    data object Unknown : ArrivalState
}

/** 依公告時刻表推算的一班公車（公車還沒從起站發車，官方沒有預估到站時間時用）。 */
data class ScheduledArrival(
    /** 起站發車時間 */
    val departure: Instant,
    /** 預計到這一站的時間 */
    val arrival: Instant,
    /** 發車的站名 */
    val origin: String,
    /** 發車時間怎麼來的 */
    val basis: Basis = Basis.timetable,
    /** 這班平常不一定會開（過去有不少日子這個時間沒有車） */
    val isUnsure: Boolean = false,
) {
    enum class Basis {
        /** 公告的時刻表 */
        timetable,

        /** 沒有公告時刻：用過去幾天實際發車的規律推算 */
        history,

        /** 連歷史紀錄都沒有：用公告班距，或去程開到再接著開推算 */
        estimate,
    }
}

data class StopArrival(
    val routeProviderID: String,
    val stopID: String,
    val direction: Int?,
    val state: ArrivalState,
)

/** 路線上的公車。 */
data class BusVehicle(
    val plate: String,
    val direction: Int?,
    val location: GeoPoint?,
    /** 公車目前所在（或剛離開）的站牌 */
    val stopID: String?,
    val isAtStop: Boolean,
    /** 低地板／無障礙車輛 */
    val isAccessible: Boolean,
    val heading: Double?,
    /** 這筆位置的 GPS 時間（資料可能晚 10～30 秒才拿到，推算目前位置時要扣掉） */
    val updatedAt: Instant? = null,
    /** 車機回報的瞬間速度（公里／小時） */
    val speed: Double? = null,
    /** 車機回報在 `stopID` 這一站進站（`isAtStop`）或離站的時間；只有雙北開放資料才有 */
    val stopTime: Instant? = null,
) {
    val id: String get() = plate
}

/** 公車動態資料的時間格式 */
object BusDataTime {
    private val taipei = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** 臺北市資料的「2026-11-29 12:53:56」（臺灣時間）或 TDX 的 ISO 8601（2026-11-29T12:53:56+08:00） */
    fun parse(text: String?): Instant? {
        val t = text?.trim()
        if (t.isNullOrEmpty()) return null
        if ('T' in t) return Fmt.parseISO(t)
        return parseLocal(t.replace('/', '-'), taipei)
    }

    /** 臺灣時間的文字 → 時間；格式不符回 null */
    fun parseLocal(text: String, formatter: DateTimeFormatter): Instant? = try {
        LocalDateTime.parse(text.trim(), formatter).atZone(Fmt.taipeiZone).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
}

/** 站位上的一條路線（附近站牌、站牌詳細頁使用）。 */
@Serializable
data class StationRouteStop(
    val route: BusRoute,
    val stopID: String,
    val stopName: String,
    val direction: Int,
    /** 公車在此站的行進方位角（度，正北 0、順時針）；由前後站位置推算，沒有站序資料時為 null */
    val heading: Double? = null,
    /** 下一站名稱（終點站為 null） */
    val nextStopName: String? = null,
    /** 實體站牌位置（同名站位合併後，用來分辨馬路兩側的站牌） */
    val signLocation: GeoPoint? = null,
) {
    val id: String get() = "${route.id}#$stopID"
    val headsign: String get() = route.headsign(direction)
    val ref: StopRef get() = StopRef(route, stopID, direction)
}

/** 附近站位（同名站牌合併）。 */
data class NearbyStation(
    val id: String,
    val name: String,
    val location: GeoPoint,
    val distance: Double,
    /** 合併的實體站牌數 */
    val signCount: Int,
    val stops: List<StationRouteStop>,
)

/** 路線一個方向依序停靠的站牌代碼（起訖站查詢用來判斷先到哪一站）。 */
data class StopSequence(val direction: Int, val stopIDs: List<String>)

/** 查詢到站時間用的參照（路線 + 站牌 + 方向）。 */
@Serializable
data class StopRef(val route: BusRoute, val stopID: String, val direction: Int)

/** 到站時間查表用 key。 */
data class ArrivalKey(val routeProviderID: String, val stopID: String)

/** 以 (路線, 站牌) 建立查表；同站多筆（子路線）時取最早到站。 */
fun List<StopArrival>.keyed(): Map<ArrivalKey, ArrivalState> {
    val map = HashMap<ArrivalKey, ArrivalState>()
    for (a in this) {
        val k = ArrivalKey(a.routeProviderID, a.stopID)
        val existing = map[k]
        if (existing != null && existing.sortValue <= a.state.sortValue) continue
        map[k] = a.state
    }
    return map
}
