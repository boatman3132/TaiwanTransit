package com.louishsueh.taiwantransit.core

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.louishsueh.taiwantransit.feature.transitmap.TransitMapCountry
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.FavoritesPersistence
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.THSRTrain
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/** 最下方分頁：首頁、公車、YouBike、臺鐵、捷運（附近站牌與設定改由首頁進入） */
enum class AppTab { home, search, bike, tra, metro }

sealed interface Destination {
    data class Route(val route: BusRoute, val focusStopID: String? = null, val direction: Int? = null) : Destination
    data class Station(val station: NearbyStation) : Destination
    data class StationAt(val name: String, val point: GeoPoint, val source: BusSource) : Destination
    data object Bike : Destination

    /** 附近站牌地圖（從首頁進入） */
    data object NearbyMap : Destination

    /** 起訖站公車：從起點站直達終點站的所有路線（在附近站牌地圖選好兩站後進入） */
    data class StopPair(val from: NearbyStation, val to: NearbyStation) : Destination

    /** 大眾運輸地圖：高鐵、臺鐵、各地捷運路網，可切換到日本、韓國、中國的鐵路（從首頁選單進入） */
    data class TransitMap(val country: TransitMapCountry) : Destination

    /** 設定（從首頁選單或提示進入） */
    data object Settings : Destination

    /** 臺鐵：起訖站查詢；高鐵：車站時刻表（左右滑動切換車站） */
    data class Rail(val system: RailSystem) : Destination

    /** 起訖站查詢（高鐵時刻表右上角進入） */
    data class RailOD(val system: RailSystem) : Destination
    data class RailResults(val system: RailSystem, val from: RailStation, val to: RailStation, val date: Instant) : Destination

    /** 起訖站查詢結果的班次詳細（停靠站） */
    data class RailTrain(
        val system: RailSystem,
        val trip: TrainTrip,
        val from: RailStation,
        val to: RailStation,
        val date: Instant,
    ) : Destination

    /** 高鐵班次詳細（每站到站時間） */
    data class THSRTrainPage(val train: THSRTrain, val stationID: String, val date: Instant) : Destination
    data object TDXSettings : Destination
    data object TRTCSettings : Destination
    data object TDXCities : Destination
    data object ThemePicker : Destination
    data object FavoriteGroups : Destination
    data object About : Destination
}

/** 導覽堆疊裡的一頁；`id` 讓同一個目的地推入兩次時也是不同的頁面 */
class PageEntry(val destination: Destination) {
    val id: Long = nextID++

    private companion object {
        var nextID = 1L
    }
}

class AppRouter(private val scope: CoroutineScope) {
    var tab by mutableStateOf(AppTab.home)
    var showSideMenu by mutableStateOf(false)
    var toast by mutableStateOf<String?>(null)

    /** 目前顯示的頁面中，地圖延伸到分頁列後面的有幾張（分頁列要透出一點地圖的顏色） */
    var mapsUnderTabBar by mutableIntStateOf(0)

    private val paths: Map<AppTab, SnapshotStateList<PageEntry>> = AppTab.entries.associateWith { mutableStateListOf() }

    /** 某個分頁的導覽堆疊（不含根畫面） */
    fun path(tab: AppTab): SnapshotStateList<PageEntry> = paths.getValue(tab)

    /** 推入目前分頁的導覽堆疊。 */
    fun push(destination: Destination) {
        path(tab).add(PageEntry(destination))
    }

    /** 回上一頁（目前分頁）；已經在最上層時回傳 false */
    fun pop(): Boolean {
        val path = path(tab)
        if (path.isEmpty()) return false
        path.removeAt(path.lastIndex)
        return true
    }

    /** 切到首頁後推入。 */
    fun openFromHome(destination: Destination) {
        showSideMenu = false
        tab = AppTab.home
        path(AppTab.home).add(PageEntry(destination))
    }

    /** 切換分頁（關閉側邊選單）。 */
    fun select(newTab: AppTab) {
        showSideMenu = false
        tab = newTab
    }

    /** 點最下方分頁列：切換分頁；點目前所在的分頁則回到該分頁的最上層（與系統分頁列相同）。 */
    fun tapTab(newTab: AppTab) {
        showSideMenu = false
        if (tab != newTab) {
            tab = newTab
            return
        }
        path(newTab).clear()
    }

    /** 切到「公車」分頁並回到搜尋畫面。 */
    fun openSearch() {
        showSideMenu = false
        reset(AppTab.search)
    }

    /** 目前分頁的根畫面上方有沒有推入其他頁面（路線頁會自己顯示提示訊息） */
    val isShowingPushedPage: Boolean get() = path(tab).isNotEmpty()

    /** 在目前分頁打開設定，可接著打開子頁（例如 TDX 金鑰）。 */
    fun openSettings(sub: Destination? = null) {
        showSideMenu = false
        push(Destination.Settings)
        if (sub != null) push(sub)
    }

    fun showToast(message: String) {
        toast = message
        scope.launch {
            delay(2_500)
            if (toast == message) toast = null
        }
    }

    /** 切到某個分頁，堆疊換成指定的頁面 */
    private fun reset(newTab: AppTab, vararg destinations: Destination) {
        tab = newTab
        val path = path(newTab)
        path.clear()
        path.addAll(destinations.map { PageEntry(it) })
    }

    // MARK: Deep links（taiwantransit://...，也方便自動化測試）

    fun handle(url: Uri) {
        if (url.scheme != "taiwantransit") return
        val parts = url.pathSegments.orEmpty()
        showSideMenu = false
        when (url.host.orEmpty()) {
            "route" -> parts.firstOrNull()?.let { openRoute(it) }
            "search" -> openSearch()
            "tab" -> when (parts.firstOrNull()) {
                // 附近站牌放在公車分頁（路線鍵盤最下排）
                "map" -> reset(AppTab.search, Destination.NearbyMap)
                "search" -> openSearch()
                "bike" -> tab = AppTab.bike
                "tra" -> tab = AppTab.tra
                "metro" -> tab = AppTab.metro
                "settings" -> reset(AppTab.home, Destination.Settings)
                else -> tab = AppTab.home
            }
            "bike" -> reset(AppTab.bike)
            "rail" ->
                if (parts.firstOrNull() == "thsr") reset(AppTab.home, Destination.Rail(RailSystem.thsr))
                else reset(AppTab.tra)
            "transitmap" -> reset(
                AppTab.home,
                Destination.TransitMap(parts.firstOrNull()?.let { TransitMapCountry.of(it) } ?: TransitMapCountry.taiwan),
            )
            "settings" -> when (parts.firstOrNull()) {
                "tdx" -> reset(AppTab.home, Destination.Settings, Destination.TDXSettings)
                "trtc" -> reset(AppTab.home, Destination.Settings, Destination.TRTCSettings)
                "theme" -> reset(AppTab.home, Destination.Settings, Destination.ThemePicker)
                else -> reset(AppTab.home, Destination.Settings)
            }
            "home" -> reset(AppTab.home)
            "favorite" -> {
                // 小工具點擊：開啟收藏站牌所在的路線
                val id = parts.firstOrNull()?.let { attempt { UUID.fromString(it) } }
                val item = id?.let { FavoritesPersistence.load().items.firstOrNull { f -> f.id == id } }
                if (item != null) reset(AppTab.home, Destination.Route(item.route, item.stopID, item.direction))
                else reset(AppTab.home)
            }
        }
    }

    fun openRoute(name: String) {
        scope.launch {
            try {
                val routes = BusProviders.default.searchRoutes(name)
                val route = routes.firstOrNull { it.name == name } ?: routes.firstOrNull()
                if (route == null) {
                    showToast("找不到路線 $name")
                    return@launch
                }
                reset(AppTab.home, Destination.Route(route))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(e.userMessage)
            }
        }
    }
}
