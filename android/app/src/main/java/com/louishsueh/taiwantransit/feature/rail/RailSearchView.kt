package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.AppEnvironment
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.rail.RailProviders
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.SavedRailRoute
import com.louishsueh.taiwantransit.provider.rail.SavedRailRoutes
import com.louishsueh.taiwantransit.provider.rail.THSRLine
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppSheet
import com.louishsueh.taiwantransit.ui.components.DemoBanner
import com.louishsueh.taiwantransit.ui.components.GraphicalDatePicker
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.ContextMenuRow
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.OnChange
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.SheetDoneButton
import com.louishsueh.taiwantransit.ui.components.SheetHeader
import com.louishsueh.taiwantransit.ui.components.SheetSize
import com.louishsueh.taiwantransit.ui.components.SwipeAction
import com.louishsueh.taiwantransit.ui.components.SwipeActionRow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.cardColor
import com.louishsueh.taiwantransit.ui.components.floatingSheetBackground
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class RailPickTarget { from, to }

/** 時刻查詢的內容：起訖站、日期時間、常用路線 */
@Stable
private class RailSearchModel(val system: RailSystem, private val environment: AppEnvironment) {
    var stations by mutableStateOf<List<RailStation>>(emptyList())
        private set
    var from by mutableStateOf<RailStation?>(null)
    var to by mutableStateOf<RailStation?>(null)
    var date: Instant by mutableStateOf(Instant.now())
    var departNow by mutableStateOf(true)
    var stationError by mutableStateOf<String?>(null)
        private set
    var saved by mutableStateOf<List<SavedRailRoute>>(emptyList())
        private set

    /** 查詢欄目前是自動帶入的起訖站（車站代碼）；使用者自己改過就不再自動換掉 */
    private var autoRoute: Pair<String, String>? = null

    /** 自動帶入時已經有定位了（沒有的話，第一次定位到時再依位置挑一次常用路線） */
    private var autoRouteUsedLocation = false

    val isDemo: Boolean get() = !environment.settings.tdxConfigured

    /** 地圖模式出發時間按鈕的文字 */
    val departureLabel: String
        get() {
            if (departNow) return "馬上出發"
            val isToday = Fmt.apiDate(date) == Fmt.apiDate(Instant.now())
            return DateTimeFormatter.ofPattern(if (isToday) "'今天' HH:mm" else "M/d HH:mm", Locale.TAIWAN).withZone(Fmt.taipeiZone).format(date)
        }

    fun swap() {
        val old = from
        from = to
        to = old
    }

    fun search() {
        environment.router.push(Destination.RailResults(system, from ?: return, to ?: return, if (departNow) Instant.now() else date))
    }

    suspend fun load() {
        saved = SavedRailRoutes.load(system)
        if (stations.isEmpty()) {
            try {
                stations = RailProviders.provider(system, isDemo).stations()
                stationError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stations = RailProviders.builtinStations(system)
                stationError = "車站清單載入失敗，改用內建常用車站：${e.userMessage}"
            }
        }
        if (from == null || to == null) fillSuggestedRoute()
    }

    /** 查詢欄的預設起訖站：有常用路線時，挑起點或終點離使用者最近的那條（見 `SavedRailRoutes.suggested`） */
    private fun fillSuggestedRoute() {
        val user = environment.location.location
        val route = SavedRailRoutes.suggested(saved, user, location = ::location)
        if (route != null) {
            from = route.first
            to = route.second
        } else {
            val names = if (system == RailSystem.tra) "臺北" to "高雄" else "台北" to "左營"
            from = stations.firstOrNull { it.name == names.first }
            to = stations.firstOrNull { it.name == names.second }
        }
        autoRoute = (from?.id ?: "") to (to?.id ?: "")
        autoRouteUsedLocation = user != null
    }

    /** 打開時還沒定位到：第一次定位到後，若查詢欄仍是自動帶入的，依位置重新挑常用路線 */
    fun locationArrived() {
        val auto = autoRoute ?: return
        if (autoRouteUsedLocation || from?.id != auto.first || to?.id != auto.second || saved.isEmpty()) return
        fillSuggestedRoute()
    }

    private fun location(station: RailStation): GeoPoint? = when (system) {
        RailSystem.tra -> TRANetwork.shared?.station(station.id)?.location
        RailSystem.thsr -> THSRLine.stations.firstOrNull { it.id == station.id || it.name == station.name }?.location
    }

    // MARK: 常用路線

    fun use(route: SavedRailRoute) {
        from = route.from
        to = route.to
        departNow = true
        date = Instant.now()
    }

    private fun update(routes: List<SavedRailRoute>) {
        saved = routes
        SavedRailRoutes.save(routes, system)
    }

    fun save(from: RailStation, to: RailStation) = update(saved + SavedRailRoute(system, from, to, isDefault = saved.isEmpty()))
    fun setDefault(route: SavedRailRoute) = update(saved.map { it.copy(isDefault = it.id == route.id) })
    fun delete(route: SavedRailRoute) = update(saved.filter { it.id != route.id })
}

/**
 * 臺鐵／高鐵時刻查詢：起訖站、日期時間、常用路線。
 * 臺鐵有路網資料時直接以地圖選站，選好起訖站就進時刻表；高鐵（或沒有路網資料）用一般查詢表單。
 *
 * @param isRoot 作為最下方「臺鐵」分頁的根畫面（不顯示返回）
 */
@Composable
fun RailSearchView(system: RailSystem, isRoot: Boolean = false) {
    val environment = app
    val dismissPage = LocalDismiss.current
    val model = remember { RailSearchModel(system, environment) }
    var picking by remember { mutableStateOf<RailPickTarget?>(null) }
    var picksDate by remember { mutableStateOf(false) }
    var showsSaved by remember { mutableStateOf(false) }
    // 在常用路線清單點了路線：等清單關閉後再查詢
    var searchesAfterSaved by remember { mutableStateOf(false) }
    val supportsMap = remember { system == RailSystem.tra && TRANetwork.shared != null }

    PageTask { model.load() }
    OnChange(environment.location.location) { if (environment.location.location != null) model.locationArrived() }
    PageTask {
        // 預先在背景計算臺鐵地圖的車站位置，打開地圖選站時不用等
        if (supportsMap) withContext(Dispatchers.Default) { TRANetwork.sharedDisplayPoints.size }
    }

    if (supportsMap) {
        TRAMapStationPicker(
            model.from, model.to, { model.from = it }, { model.to = it }, model.stations, onBack = if (isRoot) null else dismissPage,
            departureLabel = model.departureLabel, onPickDeparture = { picksDate = true }, onShowSaved = { showsSaved = true }, onComplete = model::search,
        ) { trip, from, to -> environment.router.push(Destination.RailTrain(RailSystem.tra, trip, from, to, Instant.now())) }
    } else {
        Column(Modifier.fillMaxSize().background(colors.groupedBackground)) {
            SearchForm(model, onBack = if (isRoot) null else dismissPage, onPick = { picking = it }, onPickDate = { picksDate = true })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 35.dp, bottom = LocalPageInsets.current.bottom + 24.dp)) {
                val error = model.stationError
                if (model.isDemo) GroupedRow(isFirst = true, isLast = error == null) { DemoBanner(Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) }
                if (error != null) GroupedRow(isFirst = !model.isDemo, isLast = true, showsSeparator = false) { CardText(error) }
                SavedRoutesHeader(Modifier.padding(top = if (model.isDemo || error != null) 27.dp else 0.dp))
                SavedRoutes(model) {
                    model.use(it)
                    model.search()
                }
            }
        }
    }

    picking?.let { target ->
        RailStationPicker(model.stations, if (target == RailPickTarget.from) "出發車站" else "抵達車站", {
            if (target == RailPickTarget.from) model.from = it else model.to = it
        }) { picking = null }
    }
    if (picksDate) DepartureSheet(model) { picksDate = false }
    if (showsSaved) SavedRoutesSheet(model, {
        model.use(it)
        searchesAfterSaved = true
    }) {
        showsSaved = false
        if (searchesAfterSaved) {
            searchesAfterSaved = false
            model.search()
        }
    }
}

// MARK: 查詢表單

@Composable
private fun SearchForm(model: RailSearchModel, onBack: (() -> Unit)?, onPick: (RailPickTarget) -> Unit, onPickDate: () -> Unit) = Column(
    Modifier.background(theme.gradient).padding(top = LocalPageInsets.current.top).padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    val box = Color.White.copy(alpha = 0.18f)
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
        Text(model.system.title, Modifier.semantics { heading() }, color = Color.White, style = TextStyles.headline)
        if (onBack != null) Box(
            Modifier.align(Alignment.CenterStart).press(onClick = onBack).size(36.dp).semantics { contentDescription = "返回" }, contentAlignment = Alignment.Center,
        ) { Symbol("chevron.left", 20, weight = FontWeight.SemiBold, tint = Color.White) }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun RowScope.StationBox(title: String, station: RailStation?, tag: String, onClick: () -> Unit) = Column(
            Modifier.weight(1f).press(onClick = onClick).testTag(tag).height(70.dp).background(box, shape),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = Color.White.copy(alpha = 0.8f), style = TextStyles.caption)
            Text(station?.name ?: "選擇", color = Color.White, style = TextStyles.title3.semibold, maxLines = 1)
        }
        StationBox("出發車站", model.from, "rail.from") { onPick(RailPickTarget.from) }
        Box(Modifier.press(onClick = model::swap).size(34.dp).semantics { contentDescription = "交換起訖站" }, contentAlignment = Alignment.Center) {
            Symbol("arrow.left.arrow.right", 18, weight = FontWeight.SemiBold, tint = Color.White)
        }
        StationBox("抵達車站", model.to, "rail.to") { onPick(RailPickTarget.to) }
    }

    Row(
        Modifier.press(onClick = onPickDate).testTag("rail.departure").fillMaxWidth().height(46.dp).background(box, shape), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(Fmt.displayDate(model.date), color = Color.White, style = TextStyles.subheadline, maxLines = 1) }
        Box(Modifier.size(1.dp, 26.dp).background(Color.White.copy(alpha = 0.35f)))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Text(if (model.departNow) "馬上出發" else "${Fmt.time(model.date)} 出發", color = Color.White, style = TextStyles.subheadline, maxLines = 1)
        }
    }

    val isReady = model.from != null && model.to != null
    Row(
        Modifier.press(isReady, onClick = model::search).testTag("rail.search").alpha(if (isReady) 1f else 0.6f).fillMaxWidth().height(46.dp).background(Color.White, CircleShape),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("magnifyingglass", 17, weight = FontWeight.SemiBold, tint = theme.accent)
        Text("查詢時刻", color = theme.accent, style = TextStyles.headline)
    }

    Text(
        if (model.isDemo) "未設定 TDX 金鑰：查詢結果為示範資料" else "查詢結果僅供參考，實際以${model.system.displayName}公告為準",
        color = Color.White.copy(alpha = 0.8f), style = TextStyles.caption2,
    )
}

// MARK: 出發時間

@Composable
private fun DepartureSheet(model: RailSearchModel, onDismiss: () -> Unit) = AppSheet(onDismiss, showsHandle = false, size = SheetSize.Large) {
    val dismiss = LocalDismiss.current
    val now = remember { Instant.now() }
    Column {
        Box(Modifier.padding(top = 10.dp)) {
            SheetHeader("出發時間", leading = {
                SheetDoneButton("馬上出發", isBold = false) {
                    model.date = Instant.now()
                    model.departNow = true
                    dismiss()
                }
            }, trailing = {
                SheetDoneButton {
                    model.departNow = false
                    dismiss()
                }
            })
        }
        GraphicalDatePicker(
            model.date, { model.date = it }, now - Duration.ofDays(1), now + Duration.ofDays(60), Modifier.padding(horizontal = 16.dp).padding(top = 33.dp),
        )
    }
}

// MARK: 常用路線

/** 地圖模式：常用路線清單（點路線直接查詢） */
@Composable
private fun SavedRoutesSheet(model: RailSearchModel, onSelect: (SavedRailRoute) -> Unit, onDismiss: () -> Unit) =
    AppSheet(onDismiss, background = floatingSheetBackground, size = SheetSize.Medium()) {
        val dismiss = LocalDismiss.current
        SheetHeader("常用路線", trailing = { SheetDoneButton("關閉") })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 34.dp, bottom = LocalPageInsets.current.bottom + 24.dp)) {
            SavedRoutes(model) {
                onSelect(it)
                dismiss()
            }
        }
    }

@Composable
private fun SavedRoutesHeader(modifier: Modifier) = Row(
    modifier.padding(start = 32.dp, end = 32.dp, bottom = 8.5.dp).heightIn(min = 22.dp).semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically,
) {
    Symbol("star.fill", 16, tint = colors.label)
    Text("常用路線", Modifier.padding(start = 16.5.dp), color = colors.label, style = TextStyles.subheadline.semibold)
}

@Composable
private fun SavedRoutes(model: RailSearchModel, onSelect: (SavedRailRoute) -> Unit) {
    val routes = model.saved
    val from = model.from
    val to = model.to
    val canAdd = from != null && to != null && routes.none { it.from == from && it.to == to }
    if (routes.isEmpty()) GroupedRow(isFirst = true, isLast = !canAdd) { CardText("按「加入常用」儲存目前的起訖站，下次一鍵查詢。") }
    routes.forEachIndexed { i, route ->
        key(route.id) {
            SwipeActionRow(
                isFirst = i == 0, isLast = i == routes.lastIndex && !canAdd,
                listOf(SwipeAction("預設", "star.fill") { model.setDefault(route) }, SwipeAction("刪除", "trash.fill") { model.delete(route) }),
                Modifier.padding(horizontal = 16.dp),
            ) { SavedRouteRow(route, model) { onSelect(route) } }
        }
    }
    if (from != null && to != null && canAdd) GroupedRow(isFirst = false, isLast = true) {
        Row(
            Modifier.press { model.save(from, to) }.testTag("rail.save").fillMaxWidth().height(groupedRowHeight).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Symbol("plus.circle", 20, tint = theme.accent) }
            Text("加入常用：${from.name} → ${to.name}", Modifier.padding(start = 16.dp), color = theme.accent, style = TextStyles.body, maxLines = 1)
        }
    }
}

/** 一條常用路線；長按可以設為預設、刪除 */
@Composable
private fun SavedRouteRow(route: SavedRailRoute, model: RailSearchModel, onClick: () -> Unit) = ContextMenuRow(
    onClick, Modifier.testTag("rail.saved.${route.id}"), background = cardColor,
    menu = {
        MenuItem("設為預設", "star") { model.setDefault(route) }
        MenuItem("刪除", "trash", isDestructive = true) { model.delete(route) }
    },
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${route.from.name} → ${route.to.name}", color = colors.label, style = TextStyles.body.medium, maxLines = 1)
            Text("馬上出發", color = secondaryText, style = TextStyles.caption)
        }
        Spacer(Modifier.weight(1f))
        if (route.isDefault) Text(
            "預設", Modifier.background(theme.accent, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp), color = Color.White, style = TextStyles.caption.semibold,
        )
    }
}

@Composable
private fun CardText(text: String) = Box(Modifier.heightIn(min = groupedRowHeight).padding(horizontal = 16.dp, vertical = 15.dp), contentAlignment = Alignment.CenterStart) {
    Text(text, color = secondaryText, style = TextStyles.footnote.paragraph)
}
