package com.louishsueh.taiwantransit.feature.rail

import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.AppSettings
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.rail.RailProviders
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.StationDeparture
import com.louishsueh.taiwantransit.provider.rail.StationDepartureUpdate
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.provider.rail.TRANextStationsHeading
import com.louishsueh.taiwantransit.provider.rail.TRAStationBoard
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ColorDot
import com.louishsueh.taiwantransit.ui.components.Divider
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.MaxFontScale
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.ShrinkingRow
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.ViewThatFits
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.blocksTouches
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberClock
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.scaled
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.theme
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 選站時要選的是出發站還是抵達站 */
enum class RailTarget { from, to }

/** 點選車站接下來的班次 */
@Stable
class TRADeparturesModel(private val network: TRANetwork, private val settings: AppSettings) {
    private var list by mutableStateOf<List<StationDeparture>>(emptyList())
    var stationID by mutableStateOf<String?>(null)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var isDemo by mutableStateOf(false)
        private set

    /** 目前顯示到哪個載入階段：只有時刻表時每欄先顯示最近 3 班，誤點資料到了再顯示全部 */
    private var stage by mutableStateOf<StationDepartureUpdate.Stage?>(null)
    var now: Instant by mutableStateOf(Instant.now())
        private set

    /** 還在第一階段（只有時刻表、每欄只顯示最近幾班） */
    val isPartial: Boolean get() = stage == StationDepartureUpdate.Stage.timetable

    suspend fun load(station: RailStation) {
        val provider = RailProviders.provider(RailSystem.tra, !settings.tdxConfigured)
        isLoading = true
        try {
            provider.stationDepartureStages(station).collect { update ->
                // 每分鐘更新時已經有這一站的完整資料：不退回「只有時刻表」的畫面（會暫時少了誤點）
                val shown = stage
                if (stationID == station.id && shown != null && update.stage < shown && update.stage == StationDepartureUpdate.Stage.timetable) return@collect
                list = update.departures
                stationID = station.id
                stage = update.stage
                isDemo = provider.isDemo
                error = null
                now = Instant.now()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (stationID != station.id) {
                list = emptyList()
                stage = null
            }
            stationID = station.id
            error = e.userMessage
        } finally {
            isLoading = false
        }
    }

    /** 依行車方向分成左右兩欄（只顯示目前這一站的資料，換站時舊資料不留著） */
    fun groups(station: String): List<TRAStationBoard.DirectionGroup> {
        if (stationID != station) return emptyList()
        val groups = TRAStationBoard.directionGroups(
            list, station, TRAStationBoard.nowMinute(now), point = { network.station(it)?.location },
            nextLongitude = { TRANextStationsHeading.longitude(station, it) }, headingNames = { TRANextStationsHeading.names(station, it) },
        )
        // 第一階段：每欄只放最近的幾班，其他班次（含已開走的）等下一階段
        return if (isPartial) groups.map { it.copy(departures = it.departures.take(FIRST_STAGE_TRAINS), past = emptyList()) } else groups
    }

    companion object {
        /** 第一階段每欄先顯示幾班 */
        private const val FIRST_STAGE_TRAINS = 3
    }
}

object TRAStationCard {
    /** 卡片能用的高度有限：再大的字會超出畫面、擠到看不見班次，上限設在這個倍率 */
    const val MAX_FONT_SCALE = 1.5f

    /** 「時間、月台、倒數」排成一行至少需要的欄寬（隨字型大小放大） */
    private val inlineRowWidth = 143.dp

    /**
     * 一欄放不下「時間、月台、倒數」時（窄手機、大字級），月台移到倒數上方。
     * 那一行本來就留給誤點班次劃掉的原定時間，列高不變。整張表用同一種排法，左右兩欄才對得齊
     */
    @Composable
    fun stacksPlatform(width: Dp, columns: Int): Boolean {
        val visible = minOf(columns, 2)
        return (width - columnGap * (visible - 1)) / visible < scaled(inlineRowWidth, TextStyles.title3)
    }
}

/**
 * 點選的車站：設為出發／抵達，並列出接下來開出的班次（點班次看停靠站）。
 *
 * @param listHeight 班次列表的高度上限；空間不夠時會更矮
 */
@Composable
fun TRAStationCard(
    station: TRANetwork.Station, network: TRANetwork, step: RailTarget, availableStations: List<RailStation>, listHeight: Dp,
    onAssign: (RailTarget) -> Unit, onClose: () -> Unit, onOpenTrain: (TrainTrip, RailStation, RailStation) -> Unit, modifier: Modifier = Modifier,
) {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    val model = remember { TRADeparturesModel(network, settings) }
    fun railStation(id: String): RailStation? = availableStations.firstOrNull { it.id == id } ?: network.station(id)?.railStation
    val here = railStation(station.id) ?: station.railStation

    // 載入並每分鐘更新（「幾分後」與誤點）
    val isForeground = rememberIsForeground()
    PageTask(station.id, isForeground) {
        while (isForeground) {
            model.load(here)
            delay(60_000)
        }
    }

    @Composable
    fun TitleRow(showsIcons: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        StationTitle(station.name)
        Spacer(Modifier.weight(1f).width(4.dp))
        AssignButtons(step, showsIcons, onAssign)
        CloseButton(onClose)
    }

    MaxFontScale(TRAStationCard.MAX_FONT_SCALE) {
        Column(
            modifier
                .blocksTouches()
                .background(colors.material, RoundedCornerShape(18.dp), SoftShadow(8.dp, 2.dp, 0.15f))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 站名右側直接放「設為出發／設為抵達」；放不下時（站名長或大字體）先拿掉圖示、再縮小這一行的字，
            // 還是放不下才改到下一行：多佔一行，矮的手機就看不到班次了
            ViewThatFits({ TitleRow(showsIcons = true) }, { TitleRow(showsIcons = false) }, {
                MaxFontScale(1.15f) { TitleRow(showsIcons = false) }
            }, {
                MaxFontScale(1f) { TitleRow(showsIcons = false) }
            }, {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StationTitle(station.name)
                        Spacer(Modifier.weight(1f))
                        CloseButton(onClose)
                    }
                    AssignButtons(step, showsIcons = true, onAssign)
                }
            }, modifier = Modifier.fillMaxWidth())
            Departures(model, station, listHeight, Modifier.weight(1f, fill = false), onRetry = { scope.launch { model.load(here) } }) { d ->
                val id = d.destinationID ?: ""
                onOpenTrain(d.trip(), here, railStation(id) ?: RailStation(id, d.destinationName))
            }
        }
    }
}

@Composable
private fun StationTitle(name: String) =
    Text(name, Modifier.semantics { contentDescription = "${name}站" }, color = colors.label, style = TextStyles.title2.bold, maxLines = 1, softWrap = false)

@Composable
private fun CloseButton(onClose: () -> Unit) =
    Symbol("xmark.circle.fill", 20, Modifier.press(onClick = onClose).semantics { contentDescription = "關閉" }, tint = theme.accent.copy(alpha = 0.5f))

@Composable
private fun AssignButtons(step: RailTarget, showsIcons: Boolean, onAssign: (RailTarget) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    @Composable
    fun Item(target: RailTarget, title: String, symbol: String, color: Color, tag: String) {
        // 不是這一步要選的那個淡一點（底色與文字分別變淡，同 iOS）
        val alpha = if (step == target) 1f else 0.75f
        Row(
            Modifier
                .press(pressedAlpha = 0.7f) { onAssign(target) }
                .testTag(tag)
                .semantics(mergeDescendants = true) { contentDescription = "${title}站" }
                .background(color.copy(alpha = alpha), CircleShape)
                .heightIn(min = 28.dp)
                .padding(horizontal = 11.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showsIcons) Symbol(symbol, scaled(13.dp, TextStyles.footnote).value, weight = FontWeight.SemiBold, tint = Color.White.copy(alpha = alpha))
            Text(title, Modifier.clearAndSetSemantics {}, color = Color.White.copy(alpha = alpha), style = TextStyles.footnote.semibold, maxLines = 1, softWrap = false)
        }
    }
    Item(RailTarget.from, "設為出發", "figure.walk.departure", TRAStationDot.fromColor, "tra.map.setFrom")
    Item(RailTarget.to, "設為抵達", "flag.checkered", etaRed, "tra.map.setTo")
}

// MARK: 接下來的班次

@Composable
private fun Departures(
    model: TRADeparturesModel, station: TRANetwork.Station, listHeight: Dp, modifier: Modifier, onRetry: () -> Unit, onOpen: (StationDeparture) -> Unit,
) {
    val groups = model.groups(station.id)
    val secondary = colors.secondaryLabel
    Column(modifier.testTag("tra.map.departures"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (model.isDemo) Text(
            "示範資料", Modifier.border(1.dp, colors.orange.copy(alpha = 0.7f), CircleShape).padding(horizontal = 5.dp, vertical = 1.dp),
            color = colors.orange, style = TextStyles.caption2.semibold, maxLines = 1,
        )
        val error = model.error
        if (groups.isEmpty()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    model.isLoading || model.stationID != station.id -> {
                        Spinner(size = 14)
                        Text("載入班次…", color = secondary, style = TextStyles.caption)
                    }
                    error != null -> {
                        Text(error, Modifier.weight(1f), color = secondary, style = TextStyles.caption.paragraph, maxLines = 2)
                        TextButton("重試", style = TextStyles.caption.semibold, onClick = onRetry)
                    }
                    else -> Text("今天已無從本站開出的班次", color = secondary, style = TextStyles.caption)
                }
            }
        } else {
            DirectionColumns(groups, model, station.id, listHeight, Modifier.weight(1f, fill = false), onOpen)
            if (model.isPartial) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    Spinner(size = 14)
                    Text("載入其他班次與誤點…", color = secondary, style = TextStyles.caption2)
                }
            }
        }
    }
}

/** 欄與欄之間的距離（分隔線左右各 8） */
private val columnGap = 17.dp
private val hairline: Dp @Composable get() = (1 / LocalDensity.current.density).dp

/** 每欄一個行車方向。有支線的車站（例如中洲、二水）超過兩欄：一次顯示兩欄，左右滑動看其他欄 */
@Composable
private fun DirectionColumns(
    groups: List<TRAStationBoard.DirectionGroup>, model: TRADeparturesModel, stationID: String, listHeight: Dp, modifier: Modifier, onOpen: (StationDeparture) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacksPlatform = TRAStationCard.stacksPlatform(maxWidth, groups.size)
        if (groups.size <= 2) {
            ColumnsBody(groups, model, stationID, listHeight, null, stacksPlatform, Modifier.fillMaxWidth(), onOpen)
            return@BoxWithConstraints
        }
        val columnWidth = maxOf(80.dp, (maxWidth - columnGap) / 2)
        val step = with(LocalDensity.current) { (columnWidth + columnGap).toPx() }
        val scroll = rememberScrollState()
        LaunchedEffect(stationID) { scroll.scrollTo(0) }
        val snap = remember(scroll, step) { ColumnSnap(scroll, step) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f, fill = false).horizontalScroll(scroll, flingBehavior = rememberSnapFlingBehavior(snap))) {
                ColumnsBody(
                    groups, model, stationID, listHeight, columnWidth, stacksPlatform, Modifier.width(columnWidth * groups.size + columnGap * (groups.size - 1)), onOpen,
                )
            }
            // 頁面點：看得出右邊還有支線欄
            val page = (scroll.value / step).roundToInt().coerceIn(0, groups.size - 2)
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "共 ${groups.size} 個方向，左右滑動切換" },
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) { for (i in 0 until groups.size - 1) ColorDot(if (i == page) theme.accent else colors.secondaryLabel.copy(alpha = 0.35f), 6) }
        }
    }
}

/** 多欄左右滑動時停在欄的邊界上 */
private class ColumnSnap(private val scroll: ScrollState, private val step: Float) : SnapLayoutInfoProvider {
    override fun calculateSnapOffset(velocity: Float): Float {
        val position = scroll.value / step
        val target = if (velocity > 400) ceil(position) else if (velocity < -400) floor(position) else position.roundToInt().toFloat()
        return target * step - scroll.value
    }
}

/**
 * 欄位標題與班次，標題固定在上方，各欄一起捲動。
 * 已開走的班次排在上方（淡色），一開始捲到下一班；往上滑才看得到。
 *
 * @param columnWidth 有值時每欄固定寬度，用在可左右滑動的多欄
 * @param stacksPlatform 月台放在倒數上方
 */
@Composable
private fun ColumnsBody(
    groups: List<TRAStationBoard.DirectionGroup>, model: TRADeparturesModel, stationID: String, listHeight: Dp, columnWidth: Dp?, stacksPlatform: Boolean,
    modifier: Modifier, onOpen: (StationDeparture) -> Unit,
) {
    val pastCount = groups.maxOf { it.past.size }
    val rowCount = pastCount + maxOf(1, groups.maxOf { it.departures.size })
    val list = rememberLazyListState(pastCount)
    // 第二階段補上已開走的班次（排在上方）後，仍停在下一班
    LaunchedEffect(stationID, model.isPartial) { list.scrollToItem(pastCount) }
    val second = rememberClock(1)
    val nowMinute = TRAStationBoard.nowMinute(model.now)
    val line = colors.divider
    val thin = hairline
    // 每一班都和「誤點（多一行劃掉的原定時間）」的班次一樣高：左右兩欄不論哪邊有誤點，都對得齊
    val rowHeight = with(LocalDensity.current) { TextStyles.caption2.lineHeight.toDp() * 2 + TextStyles.body.lineHeight.toDp() } + 12.dp + thin

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(columnGap), verticalAlignment = Alignment.Bottom) {
            for (g in groups) DirectionHeader(g, if (columnWidth != null) Modifier.width(columnWidth) else Modifier.weight(1f))
        }
        Divider()
        LazyColumn(Modifier.weight(1f, fill = false).then(if (rowCount <= 2) Modifier.heightIn(max = listHeight) else Modifier.height(listHeight)), list) {
            items(rowCount, contentType = { "row" }) { index ->
                Row(
                    Modifier.fillMaxWidth().height(rowHeight).drawBehind {
                        // 欄與欄之間的直線
                        val gap = columnGap.toPx()
                        val width = (size.width - gap * (groups.size - 1)) / groups.size
                        for (i in 1 until groups.size) drawRect(line, Offset(i * (width + gap) - gap / 2, 0f), Size(thin.toPx(), size.height))
                    },
                    horizontalArrangement = Arrangement.spacedBy(columnGap),
                ) {
                    for (g in groups) Box(if (columnWidth != null) Modifier.width(columnWidth) else Modifier.weight(1f)) {
                        // 已開走的班次比另一欄少時，上方留空白，讓各欄的下一班對齊
                        val departed = g.past.getOrNull(index - (pastCount - g.past.size))
                        val next = g.departures.getOrNull(index - pastCount)
                        val d = if (index < pastCount) departed else next
                        if (d != null) {
                            DepartureRow(d, departed != null && index < pastCount, stacksPlatform, nowMinute, second) { onOpen(d) }
                            if (d !== g.departures.lastOrNull()) Divider(Modifier.align(Alignment.BottomCenter))
                        } else if (index == pastCount && g.departures.isEmpty()) {
                            Text("今天已無班次", Modifier.padding(vertical = 8.dp), color = colors.secondaryLabel, style = TextStyles.caption)
                        }
                    }
                }
            }
        }
    }
}

/** 「北上」「南下」與下方的「往○○・○○」同樣是強調色、同樣大小 */
@Composable
private fun DirectionHeader(group: TRAStationBoard.DirectionGroup, modifier: Modifier) = Column(modifier.semantics(mergeDescendants = true) { heading() }) {
    val style = TextStyles.footnote.bold
    val bound = group.bound
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        if (bound != null) Symbol(if (bound == TRAStationBoard.DirectionGroup.Bound.north) "arrow.up" else "arrow.down", scaled(13.dp, TextStyles.footnote).value, weight = FontWeight.Bold, tint = theme.accent)
        FittingText(group.title, style, theme.accent, minScale = 0.75f)
    }
    group.subtitle?.let { FittingText(it, style, theme.accent, minScale = 0.75f) }
}

/** 窄欄位的一班車：開車時間（誤點時原定時間劃掉）與發車倒數／車種、車次與終點 */
@Composable
private fun DepartureRow(d: StationDeparture, isDeparted: Boolean, stacksPlatform: Boolean, nowMinute: Int, clock: State<Instant>, onClick: () -> Unit) {
    val delayed = d.delayedDepartureTime
    val minutes = if (isDeparted) null else TRAStationBoard.minutesUntil(d, nowMinute)
    val description = listOfNotNull(
        "${d.typeName} ${d.trainNo} 車次${d.tripLine?.let { "（$it）" } ?: ""}", "往${d.destinationName}", "${delayed ?: d.departureTime} 開車",
        d.platform?.let { "第 $it 月台" }, if (isDeparted) "已發車" else null,
        minutes?.let { if (it < 2) "即將發車" else if (it < 3) "進站中" else "$it 分後" }, if (delayed != null) "原定 ${d.departureTime}" else null,
    ).joinToString("，")
    DepartureContent(
        d, isDeparted, stacksPlatform, showsCountdown = minutes != null, clock,
        Modifier
            .press(onClick = onClick)
            .testTag("tra.map.departure.${d.trainNo}")
            .clearAndSetSemantics {
                contentDescription = description
                onClick {
                    onClick()
                    true
                }
            }
            .fillMaxWidth()
            .fillMaxHeight()
            .alpha(if (isDeparted) 0.45f else 1f),
    )
}

/** 一班車的內容：開車時間與發車倒數／車種、車次與終點 */
@Composable
internal fun DepartureContent(
    d: StationDeparture, isDeparted: Boolean, stacksPlatform: Boolean, showsCountdown: Boolean, clock: State<Instant>, modifier: Modifier = Modifier,
) {
    val delayed = d.delayedDepartureTime
    val secondary = colors.secondaryLabel
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // 預計發車時間靠左；誤點時原定時間劃掉、以小字放在上方，下方是誤點後的時間。
            // 時間一定要完整，空間不夠時縮小右邊的倒數
            DelayedTimeText(d.departureTime, delayed, Modifier.alignBy(LastBaseline), scheduledStyle = TextStyles.caption2, isVertical = true)
            // 出發月台緊接在時間後面（快到站、月台確定後才有）
            if (!stacksPlatform) d.platform?.let { PlatformTag(it, Modifier.alignBy(LastBaseline)) }
            Spacer(Modifier.weight(1f))
            Column(Modifier.alignBy(LastBaseline), verticalArrangement = Arrangement.spacedBy(1.dp), horizontalAlignment = Alignment.End) {
                if (stacksPlatform) d.platform?.let { PlatformTag(it, Modifier) }
                if (isDeparted) FittingText("已發車", TextStyles.caption, secondary, minScale = 0.5f)
                else if (showsCountdown) CountdownLabel(d, clock)
            }
        }
        // 開往方向與車次同一行、靠右對齊（對齊上方的發車倒數）；空間不夠時整行一起縮小
        ShrinkingRow(4.dp, pinsLast = d.destinationName.isNotEmpty()) {
            val style = TrainTypeBadge.style(d.typeName)
            val shape = RoundedCornerShape(4.dp)
            Box(
                Modifier
                    .background(style.background, shape)
                    .then(if (style.border != null) Modifier.border(1.dp, style.border, shape) else Modifier)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) { Text(d.typeName, color = style.foreground, style = TextStyles.caption2.bold, maxLines = 1) }
            Text(d.trainNo, color = colors.label, style = TextStyles.caption.semibold.monospacedDigit, maxLines = 1)
            // 走山線／海線的車次，車次後面標「山」「海」
            TripLineTag(d.tripLine)
            if (d.destinationName.isNotEmpty()) Text("往${d.destinationName}", color = secondary, style = TextStyles.caption, maxLines = 1)
        }
    }
}

/** 出發月台的小標籤，例如「2A 月台」 */
@Composable
private fun PlatformTag(platform: String, modifier: Modifier) {
    val color = colors.secondaryLabel
    Row(
        modifier.border(1.dp, color.copy(alpha = color.alpha * 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(platform, Modifier.alignByBaseline(), color = color, style = TextStyles.caption.bold.monospacedDigit, maxLines = 1)
        Text("月台", Modifier.alignByBaseline(), color = color, style = TextStyles.fixed(9, FontWeight.SemiBold, 11), maxLines = 1)
    }
}

/**
 * 發車倒數：X分鐘後，每秒重算（只重畫這段文字）；不到 3 分鐘「進站中」、不到 2 分鐘「即將發車」。
 * 只有「即將發車」微微閃爍（關閉動畫效果時不閃）。
 */
@Composable
private fun CountdownLabel(d: StationDeparture, clock: State<Instant>) {
    val seconds = TRAStationBoard.secondsUntil(d, TRAStationBoard.nowSecond(clock.value)) ?: 0
    val state = TRAStationBoard.Countdown.of(seconds)
    val blinks = state == TRAStationBoard.Countdown.departing && !isReducingMotion()
    FittingText(
        state.text, TextStyles.caption.semibold.monospacedDigit, if (seconds <= 180) etaRed else colors.secondaryLabel,
        if (blinks) blinking() else Modifier, minScale = 0.5f,
    )
}

@Composable
private fun blinking(): Modifier {
    val alpha = rememberInfiniteTransition("blink").animateFloat(1f, 0.35f, infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse), "alpha")
    return Modifier.graphicsLayer { this.alpha = alpha.value }
}

/** 使用者在系統設定關掉了動畫 */
@Composable
private fun isReducingMotion(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}
