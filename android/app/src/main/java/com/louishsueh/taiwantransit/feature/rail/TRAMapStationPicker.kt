package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.Divider
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MaxFontScale
import com.louishsueh.taiwantransit.ui.components.OnChange
import com.louishsueh.taiwantransit.ui.components.PlainTextField
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.ViewThatFits
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.blocksTouches
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.scaled
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.map.MapAttribution
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapCompass
import com.louishsueh.taiwantransit.ui.map.MapControlStyle
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapInsets
import com.louishsueh.taiwantransit.ui.map.MapLocationButton
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapScale
import com.louishsueh.taiwantransit.ui.map.NearbyCamera
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant

/** 選站的進度：點選中的車站、這一輪要選哪些站 */
@Stable
private class TRAPickerModel(val network: TRANetwork) {
    var selected by mutableStateOf<TRANetwork.Station?>(null)

    /** 目前要選的是出發站還是抵達站 */
    var step by mutableStateOf(RailTarget.from)
        private set

    /** 這一輪需要選的站（點上方的出發／抵達只改那一站） */
    private var required = setOf(RailTarget.from, RailTarget.to)

    /** 這一輪已經選好的站 */
    private var picked = emptySet<RailTarget>()
    val hasPicked: Boolean get() = picked.isNotEmpty()

    /** 點出發或抵達：這一輪只改那一站（另一站還沒選時，兩站都要選） */
    fun edit(target: RailTarget, hasOther: Boolean) {
        required = if (hasOther) setOf(target) else setOf(RailTarget.from, RailTarget.to)
        picked = emptySet()
        selected = null
        step = target
    }

    /** 選好了 `target`；這一輪要選的站都選好時回傳 true */
    fun assigned(target: RailTarget, hasBoth: Boolean): Boolean {
        selected = null
        picked = picked + target
        if (hasBoth && picked.containsAll(required)) return true
        step = if (RailTarget.from in required - picked) RailTarget.from else RailTarget.to
        return false
    }

    /** 重設成下一輪從出發站開始選 */
    fun reset() {
        picked = emptySet()
        required = setOf(RailTarget.from, RailTarget.to)
        step = RailTarget.from
        selected = null
    }
}

/** 地圖在程式移動之後、使用者自己動地圖之前：下方卡片開關時重新框住同一個範圍（同 MapKit 的 `.region`） */
internal class TRAMapFrame(private val controller: MapController) {
    private var region: MapRegion? = null
    private var hasCard = false
    private var extra = 0f

    init {
        controller.onGesture = { region = null }
    }

    fun show(region: MapRegion, animated: Boolean) {
        this.region = region
        fit(animated)
    }

    fun update(hasCard: Boolean, extra: Float) {
        if (hasCard == this.hasCard && extra == this.extra) return
        this.hasCard = hasCard
        this.extra = extra
        if (region != null) fit(animated = true)
    }

    private fun fit(animated: Boolean) {
        val region = region ?: return
        val panel = (if (hasCard) CARD_BOTTOM else BOTTOM) + extra
        controller.setRegion(region, animated) { size ->
            val insets = controller.insets
            val (top, bottom) = mapMargins(size.height, insets.top, panel + insets.bottom)
            MapInsets(top = top - insets.top, bottom = bottom - insets.bottom)
        }
    }

    companion object {
        private const val TOP = 58f
        private const val BOTTOM = 127f
        private const val CARD_BOTTOM = 513f

        /**
         * 地圖上方避開標題、下方避開卡片與查詢列，選到的車站才會落在看得到的地方。
         * 螢幕較矮或字體較大時卡片會自動縮短，留白也跟著減少，中間至少留 100 高：
         * 留白比螢幕還高的話，地圖會縮到最遠
         */
        fun mapMargins(height: Float, topInset: Float, panel: Float): Pair<Float, Float> {
            val bottom = minOf(panel, maxOf(0f, height - topInset - 130))
            return minOf(topInset + TOP, maxOf(0f, height - bottom - 100)) to bottom
        }
    }
}

/**
 * 臺鐵時刻查詢（臺鐵分頁的主畫面）：上方只有出發／抵達站與搜尋車站；在地圖上依序點選出發站、抵達站，選好就直接查詢時刻。
 * 點車站時，卡片上同時列出這一站接下來開出的班次（點班次看停靠站）。
 *
 * @param availableStations 目前查詢來源的車站清單（TDX 或內建），用來帶出完整車站資料
 * @param onBack 有提供時，左上角顯示返回鍵
 * @param departureLabel 出發時間按鈕上的文字（馬上出發、今天 18:30…）
 * @param onComplete 起訖站都選好了：直接查詢時刻
 * @param onOpenTrain 點車站卡片上的班次：班次、上車站（本站）、終點站
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TRAMapStationPicker(
    from: RailStation?, to: RailStation?, setFrom: (RailStation?) -> Unit, setTo: (RailStation?) -> Unit, availableStations: List<RailStation>,
    onBack: (() -> Unit)?, departureLabel: String, onPickDeparture: () -> Unit, onShowSaved: () -> Unit, onComplete: () -> Unit,
    onOpenTrain: (TrainTrip, RailStation, RailStation) -> Unit,
) {
    val network = TRANetwork.shared
    if (network == null) {
        ErrorStateView("無法載入臺鐵路網資料", Modifier.fillMaxSize().background(colors.groupedBackground))
        return
    }
    val location = app.location
    val insets = LocalPageInsets.current
    val focus = LocalFocusManager.current
    // 使用者把字體調大時，起訖站與搜尋列改成上下排，避免文字被擠成「…」
    val isLargeText = LocalDensity.current.fontScale >= 1.2f
    val listHeight = scaled(196.dp)

    val model = remember { TRAPickerModel(network) }

    /** 字體放大時，下方的卡片與查詢列多佔的高度 */
    fun extraHeight() = (if (isLargeText) 160f else 0f) + if (model.selected != null) listHeight.value - 196 else 0f

    val controller = remember {
        // 依寬度決定範圍：各種螢幕都停在看得到特等站的比例尺
        MapController(MapRegion(GeoPoint(23.75, 120.95), 1.0, 2.2)).apply {
            // 限制地圖範圍在台灣附近（最遠可看到全台路網）
            limit(MapCamera.zoom(674.0, 23.65)..MapCamera.zoom(0.92, 23.65), MapRegion(GeoPoint(23.65, 120.95), 3.2, 2.0))
        }
    }
    val frame = remember { TRAMapFrame(controller) }

    /** 第一次打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去，避免打斷使用者自己移動地圖 */
    val openedAt = remember { Instant.now() }

    /** 已經拉近到使用者附近的車站（只自動做一次） */
    var centeredOnUser by remember { mutableStateOf(false) }

    /** 正在輸入站名：先收起定位鈕與卡片，鍵盤上方才放得下搜尋結果 */
    var isSearching by remember { mutableStateOf(false) }
    // 按返回鍵收起鍵盤：同時離開輸入欄（iOS 收起鍵盤就是如此），卡片與定位鈕才會回來
    val isTyping = WindowInsets.isImeVisible
    LaunchedEffect(isTyping) { if (!isTyping) focus.clearFocus() }

    fun station(st: TRANetwork.Station) = availableStations.firstOrNull { it.id == st.id } ?: st.railStation

    /** 拉近到使用者位置附近的車站（附近 20 公里內沒有臺鐵車站時不動） */
    fun centerOnUser(animated: Boolean): Boolean {
        val user = location.location ?: return false
        var region = NearbyCamera.userRegion(user, network.stations.map { it.location }, AUTO_SELECT_DISTANCE, NearbyCamera.traSpan, NearbyCamera.traSouthShift) ?: return false
        centeredOnUser = true
        // 直接打開離使用者最近的車站，顯示接下來的班次；地圖框住使用者與這一站（顯示在卡片上方）
        val nearest = network.nearest(user)
        if (model.selected == null && !model.hasPicked && nearest != null && nearest.location.distance(user) <= AUTO_SELECT_DISTANCE) {
            model.selected = nearest
            region = NearbyCamera.region(user, listOf(nearest.location), 1, AUTO_SELECT_DISTANCE, 12_000.0) ?: region
        }
        frame.update(model.selected != null, extraHeight())
        frame.show(region, animated)
        return true
    }

    remember {
        if (!centerOnUser(animated = false)) {
            val st = from?.let { network.station(it.id) }
            if (st != null) {
                // 大約 33 公里寬：附近的小站也看得到（見 `StationTierLimits.tra`）
                val shift = 33_000 * NearbyCamera.traSouthShift / 111_000
                frame.show(MapRegion.meters(GeoPoint(st.location.lat - shift, st.location.lon), 33_000.0, 33_000.0), animated = false)
            } else {
                frame.show(MapRegion(GeoPoint(23.75, 120.95), 1.0, 2.2), animated = false)
            }
        }
        true
    }
    OnChange(location.location) {
        // 打開地圖時還沒定位到：定位一到就拉近到附近車站（只做一次，且使用者還沒開始選站）
        if (centeredOnUser || model.selected != null || model.hasPicked || Instant.now().timeIntervalSince(openedAt) >= 5) return@OnChange
        centerOnUser(animated = true)
    }
    LaunchedEffect(model.selected != null, isLargeText, listHeight) { frame.update(model.selected != null, extraHeight()) }

    fun select(st: TRANetwork.Station, zoom: Boolean) {
        model.selected = st
        focus.clearFocus()
        if (zoom) frame.show(MapRegion.meters(st.location, 12_000.0, 12_000.0), animated = true)
    }

    /** 查詢時刻，並重設成下一輪從出發站開始選 */
    fun finish() {
        model.reset()
        onComplete()
    }

    fun assign(st: TRANetwork.Station, target: RailTarget) {
        val station = station(st)
        val hasBoth = when (target) {
            RailTarget.from -> {
                val other = if (to?.id == st.id) from else to
                if (to?.id == st.id) setTo(from)
                setFrom(station)
                other != null
            }
            RailTarget.to -> {
                val other = if (from?.id == st.id) to else from
                if (from?.id == st.id) setFrom(to)
                setTo(station)
                other != null
            }
        }
        if (model.assigned(target, hasBoth)) finish()
    }

    Box(Modifier.fillMaxSize()) {
        TRAMapCanvas(controller, network, from?.id, to?.id, model.selected?.id) { select(it, zoom = false) }
        MapCompass(controller, Modifier.align(Alignment.TopEnd).padding(top = insets.top + 66.dp, end = MapControlStyle.sideMargin + 1.dp))
        if (model.selected == null) MapScale(controller, Modifier.padding(top = insets.top + 67.dp, start = 8.dp))
        TopBar(onBack, onShowSaved, Modifier.padding(top = insets.top + 6.dp, start = 12.dp, end = 12.dp))

        // 出發／抵達、搜尋車站、出發時間放在下方（分頁列上方），不擋住地圖上方的路線
        Column(
            // 上面留給標題列（搜尋時空間不夠，不用留）
            Modifier.fillMaxSize().padding(top = insets.top + if (isSearching) 0.dp else 54.dp, bottom = insets.bottom + 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        ) {
            // 定位鈕在右下角：查詢列（與車站卡片）上方
            if (!isSearching) Box(Modifier.fillMaxWidth().padding(start = 10.dp, end = MapControlStyle.sideMargin)) {
                MapAttribution(Modifier.align(Alignment.BottomStart))
                MapLocationButton(controller, Modifier.align(Alignment.BottomEnd), isRaised = true)
            }
            model.selected?.takeIf { !isSearching }?.let { st ->
                TRAStationCard(
                    st, network, model.step, availableStations, listHeight, onAssign = { assign(st, it) }, onClose = { model.selected = null }, onOpenTrain,
                    // 空間不夠時（螢幕較矮、大字體）縮短卡片裡的班次列表
                    Modifier.weight(1f, fill = false).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
            // 開著車站卡片時，超大字級先讓出高度給班次
            MaxFontScale(if (model.selected == null) Float.MAX_VALUE else 1.8f) {
                Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionSummary(
                        from, to, isLargeText, activeStep = if (model.selected == null) model.step else null,
                        onEdit = { model.edit(it, hasOther = if (it == RailTarget.from) to != null else from != null) },
                        onSwap = {
                            setFrom(to)
                            setTo(from)
                        },
                        onSearch = ::finish,
                    )
                    if (isLargeText) {
                        StationSearchBar(network, { isSearching = it }, { select(it, zoom = true) }, Modifier.weight(1f, fill = false).fillMaxWidth())
                        DepartureButton(departureLabel, onPickDeparture, Modifier.fillMaxWidth())
                    } else {
                        BoxWithConstraints {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                                StationSearchBar(network, { isSearching = it }, { select(it, zoom = true) }, Modifier.weight(1f))
                                DepartureButton(departureLabel, onPickDeparture, Modifier.widthIn(max = this@BoxWithConstraints.maxWidth - 158.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 打開地圖時，最近的車站在這個距離（公尺）內就直接顯示它的班次 */
private const val AUTO_SELECT_DISTANCE = 20_000.0

/** 浮在地圖上的圓角底板 */
@Composable
private fun Modifier.floatingBar() = blocksTouches().background(colors.material, RoundedCornerShape(12.dp), SoftShadow(4.dp, 2.dp, 0.1f))

@Composable
private fun TopBar(onBack: (() -> Unit)?, onShowSaved: () -> Unit, modifier: Modifier) = Row(
    modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
) {
    if (onBack != null) CircleIconButton("chevron.left", "返回", onClick = onBack) else Spacer(Modifier.size(40.dp))
    // 標題只是標示，字體不跟著一直放大，避免蓋到旁邊的按鈕
    MaxFontScale(1.3f) {
        FittingText("臺鐵時刻查詢", TextStyles.headline, colors.label, Modifier.background(colors.material, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp), minScale = 0.6f)
    }
    CircleIconButton("star", "常用路線", Modifier.testTag("rail.saved"), onClick = onShowSaved)
}

// MARK: 起訖站

@Composable
private fun SelectionSummary(
    from: RailStation?, to: RailStation?, isLargeText: Boolean, activeStep: RailTarget?, onEdit: (RailTarget) -> Unit, onSwap: () -> Unit, onSearch: () -> Unit,
) {
    val hasBoth = from != null && to != null

    @Composable
    fun Chip(target: RailTarget, modifier: Modifier = Modifier) {
        val isFrom = target == RailTarget.from
        SummaryChip(if (isFrom) "出發" else "抵達", if (isFrom) from else to, if (isFrom) TRAStationDot.fromColor else etaRed, activeStep == target, isLargeText, modifier) { onEdit(target) }
    }

    /** 出發、交換、抵達、查詢排成一列 */
    @Composable
    fun Inline() = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(RailTarget.from, Modifier.weight(1f))
        SwapButton("arrow.left.arrow.right", onSwap)
        Chip(RailTarget.to, Modifier.weight(1f))
        // 起訖站已經有了（預設或上次查過的）：直接查詢
        if (hasBoth) SearchButton(onSearch)
    }

    /** 大字體：出發、抵達各一列，交換鈕在右邊，查詢鈕放在最下面整列 */
    @Composable
    fun Stacked() = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Chip(RailTarget.from, Modifier.fillMaxWidth())
                Chip(RailTarget.to, Modifier.fillMaxWidth())
            }
            SwapButton("arrow.up.arrow.down", onSwap)
        }
        if (hasBoth) SearchButton(onSearch, Modifier.fillMaxWidth())
    }

    Box(Modifier.fillMaxWidth().floatingBar().padding(6.dp)) {
        // 一般字體也可能放不下（螢幕放大顯示、站名較長）：放不下就自動改成上下排
        if (isLargeText) Stacked() else ViewThatFits({ Inline() }, { Stacked() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SwapButton(symbol: String, onClick: () -> Unit) = Box(
    Modifier.press(onClick = onClick).size(30.dp).semantics { contentDescription = "交換起訖站" }, contentAlignment = Alignment.Center,
) { Symbol(symbol, 12, weight = FontWeight.Bold, tint = colors.secondaryLabel) }

@Composable
private fun SearchButton(onClick: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.press(pressedAlpha = 0.7f, onClick = onClick).testTag("rail.search").background(theme.accent, CircleShape).heightIn(min = 32.dp).padding(horizontal = 13.dp, vertical = 5.dp),
    horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
) {
    Symbol("magnifyingglass", 15, weight = FontWeight.SemiBold, tint = Color.White)
    Text("查詢", color = Color.White, style = TextStyles.subheadline.semibold, maxLines = 1, softWrap = false)
}

@Composable
private fun SummaryChip(title: String, station: RailStation?, color: Color, isActive: Boolean, isLargeText: Boolean, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier
        .press(onClick = onClick)
        .testTag("tra.map.$title")
        .semantics(mergeDescendants = true) {}
        .then(if (isActive) Modifier.border(2.dp, color, RoundedCornerShape(9.dp)) else Modifier)
        .heightIn(min = 36.dp)
        .padding(horizontal = if (isLargeText) 8.dp else 2.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp, if (isLargeText) Alignment.Start else Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
) {
    Text(title, Modifier.background(color, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White, style = TextStyles.caption2.bold, maxLines = 1, softWrap = false)
    FittingText(station?.name ?: "未選擇", TextStyles.subheadline.semibold, if (station == null) colors.secondaryLabel else colors.label, minScale = 0.6f)
}

// MARK: 搜尋車站、出發時間

@Composable
private fun StationSearchBar(network: TRANetwork, onFocus: (Boolean) -> Unit, onSelect: (TRANetwork.Station) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    var isFocused by remember { mutableStateOf(false) }
    val results = remember(query) { network.search(query).take(6) }
    val select by rememberUpdatedState<(TRANetwork.Station) -> Unit> {
        query = ""
        onSelect(it)
    }
    Column(modifier.floatingBar()) {
        // 搜尋欄在下方：結果往上展開，最符合的最靠近搜尋欄。鍵盤上方放不下時（螢幕較矮、字體較大）可以捲動，
        // 搜尋欄與起訖站才不會被擠出畫面
        if (isFocused && results.isNotEmpty()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                for (st in results.reversed()) Row(
                    Modifier.press { select(st) }.testTag("tra.map.result.${st.name}").fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(st.name, color = colors.label)
                    if (st.major) Symbol("star.fill", 11, tint = colors.orange)
                    Spacer(Modifier.weight(1f))
                    Text(st.id, color = colors.secondaryLabel, style = TextStyles.caption.monospacedDigit)
                }
            }
            Divider()
        }
        Row(Modifier.heightIn(min = 42.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol("magnifyingglass", 17, tint = colors.secondaryLabel)
            PlainTextField(
                query, { query = it }, "搜尋車站", Modifier.weight(1f).onFocusChanged {
                    isFocused = it.isFocused
                    onFocus(it.isFocused)
                }.testTag("tra.map.search"),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let(select) }),
            )
            if (query.isNotEmpty()) Symbol(
                "xmark.circle.fill", 17, Modifier.press { query = "" }.semantics { contentDescription = "清除搜尋" }, tint = theme.accent.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun DepartureButton(label: String, onClick: () -> Unit, modifier: Modifier) = Row(
    modifier.press(onClick = onClick).testTag("rail.departure").floatingBar().heightIn(min = 42.dp).padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
) {
    Symbol("clock", 15, weight = FontWeight.Medium, tint = colors.label)
    FittingText(label, TextStyles.subheadline.medium, colors.label)
}
