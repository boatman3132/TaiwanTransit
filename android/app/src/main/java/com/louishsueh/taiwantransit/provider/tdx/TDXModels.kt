package com.louishsueh.taiwantransit.provider.tdx

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import kotlinx.serialization.Serializable

/** TDX API 原始格式（欄位一律寬鬆解析，缺欄位不致整批失敗），欄位名稱照官方文件。 */
@Suppress("PropertyName", "ConstructorParameterNaming")
object TDXRaw {
    @Serializable
    class TokenResponse(val access_token: String, val expires_in: Int? = null)

    @Serializable
    data class Name(val Zh_tw: String? = null, val En: String? = null) {
        val zh: String get() = (Zh_tw ?: En ?: "").trim()
    }

    @Serializable
    data class Position(val PositionLon: Double? = null, val PositionLat: Double? = null) {
        val point: GeoPoint?
            get() {
                val p = GeoPoint(lat = PositionLat ?: return null, lon = PositionLon ?: return null)
                return if (p.isValid) p else null
            }
    }

    // MARK: Bus

    @Serializable
    class Operator(val OperatorName: Name? = null)

    @Serializable
    class Route(
        val RouteUID: String,
        val RouteName: Name,
        val DepartureStopNameZh: String? = null,
        val DestinationStopNameZh: String? = null,
        val Operators: List<Operator>? = null,
        val City: String? = null,
        val TicketPriceDescriptionZh: String? = null,
        val FareBufferZoneDescriptionZh: String? = null,
        val RouteMapImageUrl: String? = null,
    )

    @Serializable
    class Stop(
        val StopUID: String,
        val StopName: Name,
        val StopSequence: Int? = null,
        val StopPosition: Position? = null,
        val StationID: String? = null,
    )

    @Serializable
    class StopOfRoute(
        val RouteUID: String,
        val SubRouteUID: String? = null,
        val Direction: Int? = null,
        val Stops: List<Stop>,
    )

    @Serializable
    class Shape(
        val RouteUID: String? = null,
        val SubRouteUID: String? = null,
        val Direction: Int? = null,
        val Geometry: String? = null,
    )

    @Serializable
    class ETA(
        val StopUID: String? = null,
        val RouteUID: String? = null,
        val Direction: Int? = null,
        val EstimateTime: Int? = null,
        val StopStatus: Int? = null,
        val NextBusTime: String? = null,
        val PlateNumb: String? = null,
    )

    @Serializable
    class A1(
        val PlateNumb: String? = null,
        val RouteUID: String? = null,
        val Direction: Int? = null,
        val BusPosition: Position? = null,
        val Azimuth: Double? = null,
        val Speed: Double? = null,
        val GPSTime: String? = null,
        val DutyStatus: Int? = null,
    )

    @Serializable
    class A2(
        val PlateNumb: String? = null,
        val RouteUID: String? = null,
        val Direction: Int? = null,
        val StopUID: String? = null,
        val A2EventType: Int? = null,
    )

    @Serializable
    class StationStop(
        val StopUID: String,
        val StopName: Name? = null,
        val RouteUID: String,
        val RouteName: Name? = null,
    )

    @Serializable
    class Station(
        val StationUID: String,
        val StationName: Name,
        val StationPosition: Position? = null,
        val Stops: List<StationStop>? = null,
    )

    // MARK: Bike

    @Serializable
    class BikeStation(
        val StationUID: String,
        val StationName: Name,
        val StationPosition: Position? = null,
        val StationAddress: Name? = null,
        val BikesCapacity: Int? = null,
        val ServiceType: Int? = null,
    )

    @Serializable
    class BikeAvailabilityDetail(val GeneralBikes: Int? = null, val ElectricBikes: Int? = null)

    @Serializable
    class BikeAvailability(
        val StationUID: String,
        val ServiceStatus: Int? = null,
        val AvailableRentBikes: Int? = null,
        val AvailableReturnBikes: Int? = null,
        val AvailableRentBikesDetail: BikeAvailabilityDetail? = null,
        val UpdateTime: String? = null,
    )
}

/** TDX 縣市代碼。 */
@Serializable
enum class TDXCity(val zhName: String, /** TDX UID 前綴（例如 TPE10723 → Taipei） */ val uidPrefix: String) {
    Taipei("臺北市", "TPE"),
    NewTaipei("新北市", "NWT"),
    Taoyuan("桃園市", "TAO"),
    Taichung("臺中市", "TXG"),
    Tainan("臺南市", "TNN"),
    Kaohsiung("高雄市", "KHH"),
    Keelung("基隆市", "KEE"),
    Hsinchu("新竹市", "HSZ"),
    HsinchuCounty("新竹縣", "HSQ"),
    MiaoliCounty("苗栗縣", "MIA"),
    ChanghuaCounty("彰化縣", "CHA"),
    NantouCounty("南投縣", "NAN"),
    YunlinCounty("雲林縣", "YUN"),
    ChiayiCounty("嘉義縣", "CYQ"),
    Chiayi("嘉義市", "CYI"),
    PingtungCounty("屏東縣", "PIF"),
    YilanCounty("宜蘭縣", "ILA"),
    HualienCounty("花蓮縣", "HUA"),
    TaitungCounty("臺東縣", "TTT"),
    KinmenCounty("金門縣", "KIN"),
    PenghuCounty("澎湖縣", "PEN"),
    LienchiangCounty("連江縣", "LIE"),
    InterCity("公路客運", "THB"),
    ;

    /** 公車 API 路徑片段：City/Taipei 或 InterCity */
    val busPathComponent: String get() = if (this == InterCity) "InterCity" else "City/$name"

    companion object {
        val defaultSelection = listOf(Taipei, NewTaipei, InterCity)

        /** 依代碼（Taipei、NewTaipei…）取得；不認得回 null */
        fun named(rawValue: String): TDXCity? = entries.firstOrNull { it.name == rawValue }

        /** 依 UID 前三碼取得（TPE16111 → 臺北市）；不認得回 null */
        fun forUID(uid: String): TDXCity? {
            val prefix = uid.take(3).uppercase()
            return entries.firstOrNull { it.uidPrefix == prefix }
        }
    }
}

object TDXCitySettings {
    private const val key = "tdx.cities"

    fun load(): List<TDXCity> {
        val cities = (AppGroup.defaults.string(key) ?: "").split(",").mapNotNull { TDXCity.named(it) }
        return cities.ifEmpty { TDXCity.defaultSelection }
    }

    fun save(cities: List<TDXCity>) = AppGroup.defaults.set(key, cities.joinToString(",") { it.name })
}
