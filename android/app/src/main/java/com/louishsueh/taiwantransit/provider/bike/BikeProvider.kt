package com.louishsueh.taiwantransit.provider.bike

import com.louishsueh.taiwantransit.model.BusDataTime
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.tdx.TDXBusProvider
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRaw
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class BikeStation(
    val id: String,
    val name: String,
    val address: String,
    val location: GeoPoint,
    val distance: Double,
    val availableBikes: Int,
    val generalBikes: Int? = null,
    val electricBikes: Int? = null,
    val emptyDocks: Int,
    val capacity: Int? = null,
    val isActive: Boolean,
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant? = null,
    val systemName: String,
    /** 這次有查到可借／可還數量（查詢失敗時為 false，數量不可信，不可當成 0 台） */
    val isAvailabilityKnown: Boolean = true,
    /** 數量來自上一次查到的資料時，是那次查詢的時間（null＝這次剛查到的） */
    @Serializable(with = InstantSerializer::class) val cachedAt: Instant? = null,
) {
    /** 填入剛查到的即時數量 */
    fun applying(a: BikeAvailability): BikeStation = copy(
        availableBikes = a.availableBikes,
        generalBikes = a.generalBikes,
        electricBikes = a.electricBikes,
        emptyDocks = a.emptyDocks,
        isActive = a.isActive,
        updatedAt = a.updatedAt,
        isAvailabilityKnown = true,
        cachedAt = null,
    )

    companion object {
        /** 只有位置與名稱、還不知道數量的站點（本機站點清單用） */
        fun location(
            id: String, name: String, address: String, location: GeoPoint, capacity: Int?, systemName: String,
        ) = BikeStation(
            id = id, name = name, address = address, location = location, distance = 0.0,
            availableBikes = 0, emptyDocks = 0, capacity = capacity,
            isActive = true, systemName = systemName, isAvailabilityKnown = false,
        )
    }
}

/** 某站的即時數量（可借車輛、可還空位）。 */
data class BikeAvailability(
    val availableBikes: Int,
    val generalBikes: Int? = null,
    val electricBikes: Int? = null,
    val emptyDocks: Int,
    val isActive: Boolean,
    val updatedAt: Instant? = null,
)

/**
 * 公共自行車資料來源。站點位置很少變動，整份下載後存在手機（見 `BikeStationIndex`）；
 * 只有可借／可還數量需要即時查詢，而且只查地圖中心附近。
 */
interface BikeProvider {
    /** 站點位置分成哪幾份下載（每份分開存在手機，缺哪份才下載哪份） */
    val stationParts: List<String>

    /** 下載某一份的全部站點（位置、名稱、車位數；不含即時數量） */
    suspend fun stations(part: String): List<BikeStation>

    /**
     * 某點方圓 `radius` 公尺內各站的即時數量（站點 id → 數量）
     * @param maxAge 幾秒內下載過的整市檔案可以直接用（只有開放資料會用到）
     */
    suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double = BikeDataAge.live): Map<String, BikeAvailability>
}

object BikeProviders {
    val default: BikeProvider
        get() = if (TDXCredentialsStore.hasCredentials) TDXBikeProvider() else TaipeiYouBikeProvider.shared

    /** 這個站點的資料來自縣市政府開放資料（`OpenDataYouBike`：雙北、桃園、臺中、高雄，代碼 `ybk-<sno>`），查即時數量不必經過 TDX */
    fun isOpenData(stationID: String): Boolean = stationID.startsWith("ybk-")

    /** "YouBike2.0_捷運科技大樓站" → "捷運科技大樓站" */
    fun cleanName(raw: String): String {
        var s = raw.trim()
        for (prefix in listOf("YouBike2.0_", "YouBike1.0_", "YouBike_")) s = s.removePrefix(prefix)
        return s
    }
}

// MARK: - 臺北市 YouBike 2.0（免金鑰）

@Suppress("PropertyName", "ConstructorParameterNaming")
object YouBikeRaw {
    @Serializable
    class Station(
        val sno: FlexString = FlexString(),
        val sna: String? = null,
        val ar: String? = null,
        val act: FlexString? = null,
        val Quantity: FlexString? = null,
        val available_rent_bikes: FlexString? = null,
        val available_return_bikes: FlexString? = null,
        val latitude: FlexString? = null,
        val longitude: FlexString? = null,
        val srcUpdateTime: String? = null,
    ) {
        val point: GeoPoint get() = GeoPoint(lat = latitude?.double ?: 0.0, lon = longitude?.double ?: 0.0)
    }
}

object YouBikeCache {
    const val url = "https://tcgbusfs.blob.core.windows.net/dotapp/youbike/v2/youbike_immediate.json"
    private val file = OpenDataFileCache { HTTPClient.decode<List<YouBikeRaw.Station>>(HTTPClient.get(url)) }

    suspend fun stations(maxAge: Double = BikeDataAge.live): List<YouBikeRaw.Station> = file.value(maxAge)
}

/** 免金鑰：各縣市政府的 YouBike 2.0 開放資料（雙北、桃園、臺中、高雄，不經過 TDX；見 `OpenDataYouBike`）。 */
class TaipeiYouBikeProvider : BikeProvider {
    override val stationParts: List<String> get() = OpenDataYouBike.parts

    override suspend fun stations(part: String): List<BikeStation> = OpenDataYouBike.stations(part)

    override suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double): Map<String, BikeAvailability> =
        OpenDataYouBike.availability(point, radius, maxAge)

    companion object {
        val shared = TaipeiYouBikeProvider()

        /** 臺北市檔案 → 只有位置的站點清單 */
        fun locations(raw: List<YouBikeRaw.Station>): List<BikeStation> = raw.mapNotNull { s ->
            val p = s.point
            if (!p.isValid) return@mapNotNull null
            BikeStation.location(
                id = "ybk-${s.sno.value}", name = BikeProviders.cleanName(s.sna ?: s.sno.value),
                address = s.ar?.trim() ?: "", location = p, capacity = s.Quantity?.int, systemName = "YouBike 2.0",
            )
        }

        fun map(raw: List<YouBikeRaw.Station>, point: GeoPoint, radius: Double, limit: Int = 40): List<BikeStation> =
            raw.mapNotNull { s ->
                val p = s.point
                if (!p.isValid) return@mapNotNull null
                val d = p.distance(point)
                if (d > radius) return@mapNotNull null
                BikeStation(
                    id = "ybk-${s.sno.value}",
                    name = BikeProviders.cleanName(s.sna ?: s.sno.value),
                    address = s.ar?.trim() ?: "",
                    location = p,
                    distance = d,
                    availableBikes = s.available_rent_bikes?.int ?: 0,
                    emptyDocks = s.available_return_bikes?.int ?: 0,
                    capacity = s.Quantity?.int,
                    isActive = (s.act?.value ?: "1") == "1",
                    updatedAt = BusDataTime.parse(s.srcUpdateTime),
                    systemName = "YouBike 2.0",
                )
            }.sortedBy { it.distance }.take(limit)
    }
}

// MARK: - TDX 公共自行車（全台；有開放資料的縣市不查 TDX）

/**
 * 有金鑰時的全台公共自行車。雙北、桃園、臺中、高雄的站點位置與即時數量改查縣市政府開放資料（`OpenDataYouBike`），
 * 不佔 TDX 流量；其他縣市（新竹、苗栗、彰化、嘉義、臺南、屏東、臺東、金門）才查 TDX。
 */
class TDXBikeProvider(private val client: TDXClient = TDXClient.shared) : BikeProvider {
    override val stationParts: List<String>
        get() = OpenDataYouBike.parts + bikeCities.filter { it !in openDataCities }.map { partPrefix + it.name }

    override suspend fun stations(part: String): List<BikeStation> {
        if (part in OpenDataYouBike.parts) return OpenDataYouBike.stations(part)
        val city = part.removePrefix(partPrefix)
        return client.get<List<TDXRaw.BikeStation>>("basic/v2/Bike/Station/City/$city", mapOf("\$select" to stationFields))
            .mapNotNull { station(it) }
    }

    /**
     * 先查開放資料（只下載地圖附近縣市的檔案）；附近有開放資料的站點就不查 TDX
     * （在這些縣市以外，或開放資料暫時查不到時才查 TDX）。
     * 與沒有開放資料的縣市交界處（例如桃園／新竹），那一側的站點這時不會更新數量，地圖上沿用上一次查到的數量。
     */
    override suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double): Map<String, BikeAvailability> {
        attempt { OpenDataYouBike.availability(point, radius, maxAge) }?.takeIf { it.isNotEmpty() }?.let { return it }
        return availability(
            client.get<List<TDXRaw.BikeAvailability>>(
                "advanced/v2/Bike/Availability/NearBy",
                mapOf(
                    "\$spatialFilter" to TDXBusProvider.spatialFilter(point, radius),
                    "\$select" to availabilityFields,
                    "\$top" to "1000",
                ),
            ),
        )
    }

    companion object {
        /** 有公共自行車的縣市（有開放資料的走開放資料，其餘每個縣市從 TDX 下載一份站點位置） */
        val bikeCities = listOf(
            TDXCity.Taipei, TDXCity.NewTaipei, TDXCity.Taoyuan, TDXCity.Hsinchu, TDXCity.HsinchuCounty, TDXCity.MiaoliCounty,
            TDXCity.Taichung, TDXCity.ChanghuaCounty, TDXCity.Chiayi, TDXCity.ChiayiCounty, TDXCity.Tainan, TDXCity.Kaohsiung,
            TDXCity.PingtungCounty, TDXCity.TaitungCounty, TDXCity.KinmenCounty,
        )
        const val partPrefix = "tdx-"

        /** 站點清單只取需要的欄位，檔案小很多 */
        const val stationFields = "StationUID,StationName,StationPosition,StationAddress,BikesCapacity,ServiceType"
        const val availabilityFields = "StationUID,ServiceStatus,AvailableRentBikes,AvailableReturnBikes,AvailableRentBikesDetail,UpdateTime"

        /** 走開放資料、不查 TDX 的縣市 */
        val openDataCities: Set<TDXCity> get() = OpenDataYouBike.cities

        fun station(s: TDXRaw.BikeStation): BikeStation? = s.StationPosition?.point?.let { p ->
            BikeStation.location(
                id = s.StationUID, name = BikeProviders.cleanName(s.StationName.zh), address = s.StationAddress?.zh ?: "",
                location = p, capacity = s.BikesCapacity, systemName = serviceName(s.ServiceType),
            )
        }

        fun availability(raw: List<TDXRaw.BikeAvailability>): Map<String, BikeAvailability> {
            val result = LinkedHashMap<String, BikeAvailability>()
            for (a in raw) {
                result.putIfAbsent(
                    a.StationUID,
                    BikeAvailability(
                        availableBikes = a.AvailableRentBikes ?: 0,
                        generalBikes = a.AvailableRentBikesDetail?.GeneralBikes,
                        electricBikes = a.AvailableRentBikesDetail?.ElectricBikes,
                        emptyDocks = a.AvailableReturnBikes ?: 0,
                        isActive = (a.ServiceStatus ?: 1) == 1,
                        updatedAt = Fmt.parseISO(a.UpdateTime),
                    ),
                )
            }
            return result
        }

        fun serviceName(type: Int?): String = when (type) {
            1 -> "YouBike 1.0"
            2 -> "YouBike 2.0"
            3 -> "YouBike 2.0E"
            else -> "公共自行車"
        }
    }
}
