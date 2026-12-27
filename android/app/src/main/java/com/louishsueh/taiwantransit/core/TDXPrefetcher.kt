package com.louishsueh.taiwantransit.core

import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.bike.BikeStationIndex
import com.louishsueh.taiwantransit.provider.bike.TDXBikeProvider
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.SavedRailRoute
import com.louishsueh.taiwantransit.provider.rail.SavedRailRoutes
import com.louishsueh.taiwantransit.provider.rail.TDXRailProvider
import com.louishsueh.taiwantransit.provider.tdx.TDXBackgroundPriority
import com.louishsueh.taiwantransit.provider.tdx.TDXBusProvider
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.provider.tdx.TDXCitySettings
import com.louishsueh.taiwantransit.provider.tdx.TDXRouteIndex
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * App 啟動後在背景預先下載很少變動的 TDX 資料並存到手機；之後用到時直接讀本機，不必再呼叫 API。
 *
 * - 公車：勾選縣市的路線清單（搜尋用）、收藏路線的站序與線型（路線動態頁）
 * - 臺鐵：車站清單、常用路線今天的時刻表與票價
 * - 高鐵：有常用路線時，下載今天整天的時刻表（所有起訖站、車站時刻表、班次停靠站共用）
 * - 公共自行車：全部站點位置（YouBike 頁移動地圖時直接在本機找站點）
 *
 * 背景請求優先權較低（使用者正在等的請求先走，彼此至少間隔 1 秒），已經存過、還沒過期的資料不會重複下載。
 */
object TDXPrefetcher {
    /** 啟動後先等一下，讓首頁的到站時間先載入（毫秒） */
    private const val startDelay = 4_000L

    /** 每個系統最多預先下載幾條常用路線 */
    const val maxRailRoutes = 3

    data class Plan(val cities: List<TDXCity>, val busRoutes: List<BusRoute>, val railRoutes: List<SavedRailRoute>)

    /** 要預先下載哪些資料（收藏只取 TDX 來源的路線，重複的只算一次）。 */
    fun plan(favorites: List<FavoriteItem>, cities: List<TDXCity>, savedRail: Map<RailSystem, List<SavedRailRoute>>): Plan {
        val routes = favorites.map { it.route }.filter { it.source == BusSource.tdx }.distinctBy { it.id }
        val rail = RailSystem.entries.flatMap { system ->
            val list = savedRail[system] ?: emptyList()
            // 預設路線排最前面
            (list.filter { it.isDefault } + list.filter { !it.isDefault }).take(maxRailRoutes)
        }
        return Plan(cities, routes, rail)
    }

    suspend fun run(favorites: List<FavoriteItem>) {
        if (!TDXCredentialsStore.hasCredentials || AppGroup.isUITesting) return
        delay(startDelay)
        val plan = plan(favorites, TDXCitySettings.load(), RailSystem.entries.associateWith { SavedRailRoutes.load(it) })
        withContext(TDXBackgroundPriority) {
            TDXRouteIndex.shared.prepare(plan.cities)
            for (route in plan.busRoutes) {
                ensureActive()
                attempt { TDXBusProvider.shared.routeDetail(route) }
            }
            ensureActive()
            attempt { TDXRailProvider(RailSystem.tra).stations() }
            val today = Instant.now()
            for (r in plan.railRoutes) {
                ensureActive()
                TDXRailProvider(r.system).prefetch(r.from, r.to, today)
            }
            // 公共自行車全部站點位置（已下載、未滿 7 天就不會再查）
            ensureActive()
            BikeStationIndex.shared.stations(TDXBikeProvider())
        }
    }
}
