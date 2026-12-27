package com.louishsueh.taiwantransit.feature.metro

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.metro.MetroStation
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.ui.colorLine
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.BottomCard
import com.louishsueh.taiwantransit.ui.components.AppDialog
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.DialogButton
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.cardColor
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MapSearchHeader
import com.louishsueh.taiwantransit.ui.components.OnChange
import com.louishsueh.taiwantransit.ui.components.PageAppearance
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.SegmentedPicker
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.mapSearchBarInset
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapCornerControls
import com.louishsueh.taiwantransit.ui.map.MapInsets
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import com.louishsueh.taiwantransit.ui.map.NearbyCamera
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant

/** 使用者在這個距離（公尺）內有車站，才算在這個捷運路網附近 */
private const val NEARBY_DISTANCE = 3_000.0

/** 搜尋地點離最近的捷運站超過這個距離（公尺），就不換路網 */
private const val SEARCH_SYSTEM_DISTANCE = 30_000.0

/** 右上角兩個按鈕（列表、列車）從安全區域頂端算起的高度 */
private val topButtonsHeight = (6 + 40 + 10 + 40).dp

/** 捷運路線圖：台北、桃園機捷、台中、高雄。 */
@Composable
fun MetroView() {
    val systems = remember { MetroNetwork.loadBundled()?.systems.orEmpty() }
    if (systems.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(LocalPageInsets.current.top), contentAlignment = Alignment.Center) { ErrorStateView("無法載入捷運路網資料") }
        return
    }
    val environment = app
    val location = environment.location
    val state = remember { MetroPageState(systems) }
    val selected = state.selected
    val system = state.system
    var cardHeight by remember { mutableStateOf(0.dp) }

    PageAppearance({ state.appear(location.location) })
    // 打開地圖時還沒定位到：定位一到就拉近到附近車站（只做一次，且還沒選車站）
    LaunchedEffect(location.location) { state.locationChanged(location.location) }
    OnChange(selected) {
        // 點選車站＝設為出發站，地圖與列表顯示到各站的時間或票價
        state.origin.select(selected, state.system)
        // 換站或清除時先關卡片；同一站再點一次才打開（見 select）
        state.showsCard = false
    }
    val tdxConfigured = environment.settings.tdxConfigured
    PageTask(selected?.id) { state.origin.loadTDX(tdxConfigured) }

    // 列車位置的來源：北捷 API（即時位置），或 TDX 金鑰（依時刻表推算）
    val hasTrainSource = environment.settings.trtcConfigured || tdxConfigured
    var explainsTrains by remember { mutableStateOf(false) }
    if (explainsTrains) AppDialog(
        "列車位置需要先設定", "設定臺北捷運金鑰，可以看到即時位置與車廂擁擠度。只設定 TDX 金鑰時，依時刻表推算位置。",
        buttons = listOf(
            DialogButton("取消", DialogButton.Style.cancel) {},
            DialogButton("前往設定") { environment.router.openSettings() },
        ),
        onDismiss = { explainsTrains = false },
    )

    MapSearchHeader(
        near = { if (state.showsList) state.lastRegion?.center ?: location.effectiveLocation else state.controller.region.center }, onSelect = state::jump, onClear = { state.searchedPlace = null },
        // 列表模式的搜尋框浮在灰底上，不是地圖上
        fieldColor = if (!state.showsList) colors.material else if (colors.isDark) Color(0xFF1C1C1E) else Color(0xFFF7F7F9),
        trailing = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CircleIconButton(if (state.showsList) "map" else "list.bullet", if (state.showsList) "地圖模式" else "列表模式", Modifier.testTag("metro.mode")) { state.toggleList() }
                // 還沒有資料來源時一律是關著的樣子，按了說明要設定什麼
                if (!state.showsList) TrainToggle(state.showsTrains && hasTrainSource) { if (hasTrainSource) state.toggleTrains() else explainsTrains = true }
            }
        },
    ) {
        if (state.showsList) {
            Column(Modifier.fillMaxSize().background(colors.groupedBackground).padding(top = LocalPageInsets.current.top + mapSearchBarInset)) {
                // 切換要看哪個城市的車站
                SegmentedPicker(
                    systems, system, { it.name }, { state.changeSystem(it, location.location) },
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("metro.systemPicker"),
                )
                key(system.id) { MetroLineListView(system, state.origin, state::select) }
            }
        } else {
            MetroMapView(
                state.controller, MetroMapContent(systems, selected?.id, state.stationValues(), state.searchedPlace, colors.isDark), state.showsTrains,
                onSelect = state::select, onTapBackground = state::tapBackground,
            )
            MapCornerControls(state.controller, bottomObstruction = if (state.showsCard) cardHeight else 0.dp, topObstruction = topButtonsHeight, followsKeyboard = true)
        }

        // 浮在地圖／列表下方的車站卡片
        var last by remember { mutableStateOf<Pair<MetroStation, MetroSystem>?>(null) }
        if (state.showsCard && selected != null) last = selected to system
        BottomCard(state.showsCard && selected != null, LocalPageInsets.current.bottom, { cardHeight = it }) {
            last?.let { (station, system) -> key(station.id) { MetroStationSheet(station, system, state.origin) { state.showsCard = false } } }
        }
    }
}

/** 捷運頁的狀態：看哪個路網、選了哪一站、地圖停在哪裡 */
private class MetroPageState(private val systems: List<MetroSystem>) {
    val controller = MapController(wholeRegion(systems.first()))
    val origin = MetroOriginModel()

    /** 目前操作的路網（列表顯示、計算時間與票價用）；地圖上一直都畫出全部路網 */
    private var systemID by mutableStateOf(AppGroup.appDefaults.string(SYSTEM_KEY) ?: "TRTC")

    /** 已合併的路網（例如舊設定存的是「桃園機捷」）會落到合併後的路網 */
    val system: MetroSystem get() = systems.firstOrNull { it.id == systemID } ?: systems.first()
    var selected by mutableStateOf<MetroStation?>(null)
        private set
    var showsList by mutableStateOf(AppGroup.appDefaults.bool("metro.showList") ?: false)
        private set

    /** 地圖上顯示列車目前的位置（右上角的按鈕，記住上次的選擇） */
    var showsTrains by mutableStateOf(AppGroup.appDefaults.bool("metro.showTrains") ?: true)
        private set

    /** 車站浮動卡片是否顯示（關掉卡片後，地圖上到各站的時間／票價仍保留） */
    var showsCard by mutableStateOf(false)

    /** 搜尋到的地點（地圖上插紅色標記） */
    var searchedPlace by mutableStateOf<PlaceResult?>(null)

    /** 切到列表時地圖停在哪裡 */
    var lastRegion: MapRegion? = null
        private set

    /** 第一次打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去 */
    private var openedAt: Instant? = null
    private var centeredOnUser = false

    /** 已依使用者位置自動選過路網（每次開 App 只做一次，之後尊重使用者自己選的） */
    private var didAutoSelectSystem = false

    /** 只有第一次打開時定位；切到別的分頁再回來，維持原本查看的位置與縮放 */
    fun appear(user: GeoPoint?) {
        if (openedAt != null) return
        openedAt = Instant.now()
        selectNearbySystemOnce(user)
        positionCamera(user, animated = false)
    }

    fun locationChanged(user: GeoPoint?) {
        val opened = openedAt ?: return
        if (centeredOnUser || selected != null || Instant.now().timeIntervalSince(opened) >= 5) return
        selectNearbySystemOnce(user)
        positionCamera(user, animated = true)
    }

    /** 點車站：第一次只設為出發站（路網上顯示到各站的時間或票價）；再點同一站才打開浮窗 */
    fun select(station: MetroStation) {
        val stationSystem = systemOf(station)
        val current = selected
        if (current != null && systemOf(current)?.id == stationSystem?.id && current.placeName == station.placeName) {
            showsCard = true
            return
        }
        // 點到別的城市的車站：時間、票價改用那個路網計算
        if (stationSystem != null && stationSystem.id != system.id) saveSystem(stationSystem.id)
        selected = station
    }

    /** 點地圖空白處：第一次關掉卡片（保留到各站的時間／票價），再點一次才清除、回到空白圓圈 */
    fun tapBackground() {
        if (showsCard) showsCard = false else selected = null
    }

    fun toggleList() {
        if (!showsList) {
            val region = controller.region
            lastRegion = region
            // 從地圖切到列表：沒有選車站時，列表顯示地圖正在看的那個城市
            if (selected == null) nearestSystem(region.center)?.takeIf { it.second <= SEARCH_SYSTEM_DISTANCE }?.let { saveSystem(it.first) }
        } else {
            // 從列表切回地圖：回到上次的位置
            lastRegion?.let { controller.setRegion(it, animated = false) }
        }
        showList(!showsList)
    }

    fun toggleTrains() {
        showsTrains = !showsTrains
        AppGroup.appDefaults.set("metro.showTrains", showsTrains)
    }

    /** 列表上換了城市：切回地圖時看到同一個城市 */
    fun changeSystem(new: MetroSystem, user: GeoPoint?) {
        if (new.id == system.id) return
        selected = null
        saveSystem(new.id)
        lastRegion = null
        positionCamera(user, animated = false)
    }

    /** 選了搜尋結果：換到離那裡最近的捷運路網（台北・機捷／台中／高雄），地圖移到那附近並插上標記 */
    fun jump(place: PlaceResult) {
        searchedPlace = place
        val nearest = nearestSystem(place.location)
        if (nearest != null && nearest.second <= SEARCH_SYSTEM_DISTANCE && nearest.first != system.id) {
            selected = null
            saveSystem(nearest.first)
        }
        showList(false)
        controller.setRegion(MapRegion.meters(place.location, 1_000.0, 1_000.0), animated = true)
    }

    /** 選了出發站時，每站編號牌的框裡改寫的時間／票價 */
    fun stationValues(): Map<String, MetroStationValue> {
        if (origin.origin == null) return emptyMap()
        val system = system
        // 看票價時，查不到票價的站（例如要經過機場捷運）寫「?」，不要留站碼，免得「O 14」被看成 14 元；
        // 整個路網都沒有票價時才全部維持站碼
        val missing = if (origin.mode == MetroValueMode.fare && origin.hasFares) MetroBadgeContent.Value("?", "元") else null
        val result = HashMap<String, MetroStationValue>()
        for (dot in MetroMapLayout.cached(system, singleInterchangeDot = true).dots) {
            val station = system.station(dot.id) ?: continue
            val value = origin.badgeValue(station) ?: missing ?: continue
            result[dot.id] = MetroStationValue(value, origin.isOrigin(station))
        }
        return result
    }

    private fun systemOf(station: MetroStation): MetroSystem? = systems.firstOrNull { it.station(station.id) != null }

    private fun saveSystem(id: String) {
        systemID = id
        AppGroup.appDefaults.set(SYSTEM_KEY, id)
    }

    private fun showList(value: Boolean) {
        showsList = value
        AppGroup.appDefaults.set("metro.showList", value)
    }

    private fun nearestSystem(point: GeoPoint): Pair<String, Double>? =
        systems.mapNotNull { s -> s.stations.minOfOrNull { it.location.distance(point) }?.let { s.id to it } }.minByOrNull { it.second }

    /** 第一次有定位時：使用者附近有車站、但不在目前選的路網（例如人在高雄），就切到附近的路網 */
    private fun selectNearbySystemOnce(user: GeoPoint?) {
        if (didAutoSelectSystem || user == null) return
        didAutoSelectSystem = true
        val nearest = nearestSystem(user) ?: return
        if (nearest.second <= NEARBY_DISTANCE && nearest.first != system.id) saveSystem(nearest.first)
    }

    /** 使用者在這個路網附近就拉近到附近車站，否則顯示整個路網 */
    private fun positionCamera(user: GeoPoint?, animated: Boolean) {
        val region = user?.let { NearbyCamera.userRegion(it, system.stations.map { s -> s.location }, NEARBY_DISTANCE, NearbyCamera.metroSpan) }
        if (region != null) centeredOnUser = true
        // 上下各多留一點，車站不會貼著狀態列和分頁列
        controller.setRegion(region ?: wholeRegion(system), animated, MapInsets(top = 25f, bottom = 25f))
    }

    private companion object {
        const val SYSTEM_KEY = "metro.system"

        /** 看得到整個路網的範圍，四周留一點空白 */
        fun wholeRegion(system: MetroSystem): MapRegion {
            val points = system.stations.map { MapPoint(it.location) }
            val left = points.minOf { it.x }
            val right = points.maxOf { it.x }
            val top = points.minOf { it.y }
            val bottom = points.maxOf { it.y }
            val dx = (right - left) * 0.08 + 500
            val dy = (bottom - top) * 0.08 + 500
            return MapRegion.enclosing(listOf(MapPoint(left - dx, top - dy).geo, MapPoint(right + dx, bottom + dy).geo)) ?: MapRegion.meters(system.stations.first().location, 11_000.0, 5_600.0)
        }
    }
}

/** 開關地圖上的列車位置：開著時是主題色，關著時跟其他按鈕一樣是灰底、圖示加斜線 */
@Composable
private fun TrainToggle(isOn: Boolean, onToggle: () -> Unit) = Box(
    Modifier
        .press(onClick = onToggle)
        .size(40.dp)
        .background(if (isOn) theme.accent else Color.Black.copy(alpha = 0.45f), CircleShape)
        .testTag("metro.trains")
        .semantics {
            contentDescription = "顯示列車目前位置"
            stateDescription = if (isOn) "開啟" else "關閉"
        },
    contentAlignment = Alignment.Center,
) {
    Symbol("tram.fill", 17, weight = FontWeight.SemiBold, tint = Color.White.copy(alpha = if (isOn) 1f else 0.75f))
    if (!isOn) Box(Modifier.rotate(-45f).size(2.dp, 25.dp).background(Color.White, CircleShape))
}

/** 列表模式：每條路線依序列出車站；選了出發站時，右側顯示到各站的時間或票價。 */
@Composable
private fun MetroLineListView(system: MetroSystem, origin: MetroOriginModel, onSelect: (MetroStation) -> Unit) {
    // 主線＋支線（去除重複）
    val lines = remember(system) { system.lines.map { line -> line to line.branches.flatten().distinct().mapNotNull { system.station(it) } } }
    LazyColumn(
        Modifier.fillMaxSize(), rememberLazyListState(), contentPadding = PaddingValues(bottom = LocalPageInsets.current.bottom + 20.dp),
    ) {
        lines.forEachIndexed { index, (line, stations) ->
            item("line.${line.id}", contentType = "line") {
                Row(
                    Modifier.padding(start = 32.dp, end = 32.dp, top = if (index == 0) 6.5.dp else 27.5.dp, bottom = 10.dp).heightIn(min = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(26.dp, 8.dp).background(colorLine(line.color), CircleShape))
                    Text("${line.id}  ${line.name}", color = colors.secondaryLabel, style = TextStyles.subheadline.semibold, maxLines = 1)
                }
            }
            itemsIndexed(stations, key = { _, st -> "${line.id}.${st.id}" }, contentType = { _, _ -> "station" }) { i, st ->
                val isOrigin = origin.isOrigin(st)
                GroupedRow(
                    isFirst = i == 0, isLast = i == stations.lastIndex, separatorStart = 16.dp + LineCodeBadge.textInset(st.code),
                    background = if (isOrigin) theme.accent.copy(alpha = 0.1f) else cardColor,
                ) {
                    Row(
                        Modifier
                            .press { onSelect(st) }
                            .testTag("metro.row.${st.code}")
                            .fillMaxWidth()
                            .height(groupedRowHeight)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineCodeBadge(st.code, colorLine(line.colorOf(st.id)))
                        Text(st.placeName, Modifier.padding(start = 12.dp).weight(1f), color = colors.label, style = TextStyles.body, maxLines = 1)
                        for (other in remember(system, st.id) { system.linesServing(st).filter { it.id != line.id } }) {
                            Box(Modifier.padding(start = 12.dp).size(9.dp).background(colorLine(other.color), CircleShape))
                        }
                        origin.label(st)?.let {
                            Text(
                                it, Modifier.padding(start = 12.dp).widthIn(min = 44.dp), color = if (isOrigin) theme.accent else secondaryText,
                                style = TextStyles.subheadline.semibold.monospacedDigit, textAlign = TextAlign.End, maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
