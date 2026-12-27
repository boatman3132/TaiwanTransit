package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.THSRBoard
import com.louishsueh.taiwantransit.provider.rail.THSRBoardEntry
import com.louishsueh.taiwantransit.provider.rail.THSRLine
import com.louishsueh.taiwantransit.provider.rail.THSRStation
import com.louishsueh.taiwantransit.provider.rail.THSRTimetableCache
import com.louishsueh.taiwantransit.provider.rail.THSRTimetableProviders
import com.louishsueh.taiwantransit.provider.rail.THSRTrain
import com.louishsueh.taiwantransit.ui.WordWrap
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppSheet
import com.louishsueh.taiwantransit.ui.components.DemoBanner
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.GraphicalDatePicker
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.SheetDoneButton
import com.louishsueh.taiwantransit.ui.components.SheetHeader
import com.louishsueh.taiwantransit.ui.components.SheetSize
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.floatingSheetBackground
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

object THSRTimetableView {
    const val stationKey = "thsr.stationID"
}

/** 高鐵車站時刻表：左右滑動切換車站，北上靠左、南下靠右，依時間交錯排列。 */
@Composable
fun THSRTimetableView() {
    val environment = app
    val scope = rememberCoroutineScope()
    val stations = THSRLine.stations
    val pager = rememberPagerState(remember { THSRLine.index(AppGroup.appDefaults.string(THSRTimetableView.stationKey) ?: "1000") ?: 1 }) { stations.size }
    var date by remember { mutableStateOf(Instant.now()) }
    var trains by remember { mutableStateOf<List<THSRTrain>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var isDemo by remember { mutableStateOf(false) }
    var picksDate by remember { mutableStateOf(false) }

    suspend fun load() {
        val provider = THSRTimetableProviders.provider(!environment.settings.tdxConfigured)
        isDemo = provider.isDemo
        isLoading = true
        try {
            trains = THSRTimetableCache.trains(date, provider)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        } finally {
            isLoading = false
        }
    }

    // 列表（可左右滑動換站）有顯示時，站名跟著手指移動；載入中或錯誤時直接用目前車站
    val showsPager = trains.isNotEmpty() || (!isLoading && error == null)
    val shownPager by rememberUpdatedState(showsPager)
    val settled = animateFloatAsState(pager.currentPage.toFloat(), tween(200), label = "station")
    val position: () -> Float = { if (shownPager) pager.currentPage + pager.currentPageOffsetFraction else settled.value }
    fun show(index: Int) {
        if (showsPager) scope.launch { pager.animateScrollToPage(index) } else pager.requestScrollToPage(index)
    }

    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { AppGroup.appDefaults.set(THSRTimetableView.stationKey, stations[it].id) } }
    PageTask(Fmt.apiDate(date)) { load() }

    Column(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.background(theme.horizontalGradient).padding(top = LocalPageInsets.current.top, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TitleBar(
                date, onPickDate = { picksDate = true },
                onNearest = { THSRLine.index(THSRLine.nearest(environment.location.effectiveLocation).id)?.let(::show) },
                onSearch = { environment.router.push(Destination.RailOD(RailSystem.thsr)) },
            )
            StationCarousel(stations, position, pager.currentPage, ::show)
        }
        DirectionBar()
        if (isDemo) DemoBanner(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        val message = error
        when {
            showsPager -> HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1, key = { stations[it].id }) { THSRStationBoard(stations[it], trains, date) }
            message != null && !isLoading -> ErrorStateView(message) { scope.launch { load() } }
            else -> LoadingStateView(text = "載入高鐵時刻表…")
        }
    }

    if (picksDate) AppSheet({ picksDate = false }, background = floatingSheetBackground, size = SheetSize.Medium(451.dp)) {
        val dismiss = LocalDismiss.current
        val now = remember { Instant.now() }
        SheetHeader("選擇日期", leading = {
            SheetDoneButton("今天", isBold = false) {
                date = Instant.now()
                dismiss()
            }
        }, trailing = { SheetDoneButton() })
        GraphicalDatePicker(
            date, { date = it }, now - Duration.ofDays(1), now + Duration.ofDays(45), Modifier.padding(horizontal = 16.dp).padding(top = 14.dp),
            showsTime = false, arrowColor = colors.label,
        )
    }
}

// MARK: 標題

@Composable
private fun TitleBar(date: Instant, onPickDate: () -> Unit, onNearest: () -> Unit, onSearch: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    @Composable
    fun Item(symbol: String, name: String, size: Int = 22, onClick: () -> Unit) = Box(
        Modifier.press(onClick = onClick).size(44.dp, 36.dp).semantics { contentDescription = name }, contentAlignment = Alignment.Center,
    ) { Symbol(symbol, size, weight = if (symbol == "chevron.left") FontWeight.SemiBold else FontWeight.Normal, tint = Color.White) }

    val dismiss = LocalDismiss.current
    Item("chevron.left", "返回", onClick = dismiss)
    Spacer(Modifier.weight(1f))
    if (Fmt.apiDate(date) != Fmt.apiDate(Instant.now())) {
        Text(
            Fmt.displayDate(date), Modifier.padding(end = 6.dp).background(Color.White.copy(alpha = 0.25f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
            color = Color.White, style = TextStyles.caption.semibold, maxLines = 1,
        )
    }
    Item("calendar", "選擇日期", onClick = onPickDate)
    Item("mappin.and.ellipse", "最近的高鐵站", onClick = onNearest)
    Item("arrow.left.arrow.right.square", "起訖站查詢", onClick = onSearch)
}

/**
 * 目前車站置中，左右露出前後站。在列表上左右滑動時，站名跟著手指一起滑動；點旁邊的站名也可以切換。
 *
 * @param position 列表目前捲到的位置（車站索引，滑到一半時是小數）
 */
@Composable
private fun StationCarousel(stations: List<THSRStation>, position: () -> Float, current: Int, onSelect: (Int) -> Unit) {
    val visible by remember { derivedStateOf { stations.indices.filter { abs(it - position()) < 1.8f } } }
    BoxWithConstraints(Modifier.fillMaxWidth().height(52.dp).clipToBounds()) {
        val gap = maxWidth * 0.44f
        for (i in visible) key(i) { CarouselLabel(stations[i].name, i, gap, position, current, onSelect) }
    }
}

/** 離中間越遠：站名越小、越淡，「高鐵」前綴淡出並讓出位置 */
@Composable
private fun BoxScope.CarouselLabel(name: String, index: Int, gap: Dp, position: () -> Float, current: Int, onSelect: (Int) -> Unit) {
    fun distance() = min(1f, abs(index - position()))
    val isNear by remember { derivedStateOf { distance() < 0.5f } }
    val style = TextStyles.fixed(26, if (isNear) FontWeight.Bold else FontWeight.Medium, 31)
    val isCurrent = index == current
    Row(
        Modifier
            .align(Alignment.Center)
            .layout { measurable, _ ->
                // 站名可以比畫面寬：一律用文字本身的寬度
                val placeable = measurable.measure(Constraints())
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .graphicsLayer {
                val t = distance()
                translationX = (index - position()) * gap.toPx()
                scaleX = 1 - 0.15f * t
                scaleY = scaleX
                alpha = 1 - 0.3f * t
            }
            .then(if (isCurrent) Modifier else Modifier.press { onSelect(index) })
            .clearAndSetSemantics {
                testTag = if (isCurrent) "thsr.currentStation" else "thsr.station.$index"
                contentDescription = if (isCurrent) "高鐵${name}站" else if (index < current) "前一站 $name" else "下一站 $name"
                if (!isCurrent) onClick {
                    onSelect(index)
                    true
                }
            },
    ) {
        Text(
            "高鐵",
            Modifier
                .layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    val width = (placeable.width * (1 - distance())).roundToInt()
                    layout(width, placeable.height) { placeable.place(width - placeable.width, 0) }
                }
                .graphicsLayer { alpha = max(0f, 1 - 2 * distance()) },
            color = Color.White, style = style, maxLines = 1, softWrap = false,
        )
        Text("${name}站", color = Color.White, style = style, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun DirectionBar() = Row(Modifier.fillMaxWidth().background(colors.background).background(theme.accent.copy(alpha = 0.85f)).padding(vertical = 8.dp)) {
    for ((symbol, name) in listOf("arrow.up" to "北上", "arrow.down" to "南下")) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            Symbol(symbol, 15, weight = FontWeight.Medium, tint = Color.White)
            Text(name, color = Color.White, style = TextStyles.subheadline.medium)
        }
    }
}

// MARK: 班次

/** 單一車站的時刻列表 */
@Composable
private fun THSRStationBoard(station: THSRStation, trains: List<THSRTrain>, date: Instant) {
    val router = app.router
    val entries = remember(station, trains) { THSRBoard.entries(station.id, trains) }
    val now = Instant.now()
    // 今天的班次：已經開走的變淡，打開時停在下一班
    val nowMinute = if (Fmt.apiDate(date) == Fmt.apiDate(now)) Fmt.minutesOfDay(Fmt.time(now)) else null
    fun next(): Int = if (nowMinute == null) -1 else entries.indexOfFirst { (Fmt.minutesOfDay(it.time) ?: 0) >= nowMinute }
    val list = rememberLazyListState(remember { max(0, next()) })
    PageTask(entries.size) {
        val index = next()
        if (index >= 0) list.scrollToItem(index)
    }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = LocalPageInsets.current.bottom + 8.dp)) {
        if (entries.isEmpty()) item("empty") { EmptyStateView("train.side.rear.car", "本日無班次") }
        itemsIndexed(entries, key = { _, e -> e.id }, contentType = { _, _ -> "train" }) { _, entry ->
            val minute = Fmt.minutesOfDay(entry.time)
            THSRBoardRow(entry, station.id, isPast = nowMinute != null && minute != null && minute < nowMinute) {
                router.push(Destination.THSRTrainPage(entry.train, station.id, date))
            }
        }
    }
}

/** 一列裡最左邊的文字在哪裡：下方的分隔線從那裡開始 */
private class LeadingEdge {
    var x by mutableFloatStateOf(Float.MAX_VALUE)
    private var row: LayoutCoordinates? = null

    fun row() = Modifier.onPlaced {
        row = it
        x = Float.MAX_VALUE
    }

    fun text() = Modifier.onPlaced { text -> row?.takeIf { it.isAttached }?.let { x = min(x, it.localPositionOf(text, Offset.Zero).x) } }
}

/** 一筆班次：北上靠左、南下靠右（圓章、車次、時間、起訖、停靠站） */
@Composable
private fun THSRBoardRow(entry: THSRBoardEntry, stationID: String, isPast: Boolean, onClick: () -> Unit) {
    val train = entry.train
    val south = train.isSouthbound
    val line = colors.separator
    val edge = remember { LeadingEdge() }
    val alignment = if (south) Alignment.End else Alignment.Start
    Box(
        Modifier
            .fillMaxWidth()
            .then(edge.row())
            .drawBehind {
                if (edge.x > size.width) return@drawBehind
                drawRect(line, Offset(edge.x, size.height - 1.dp.toPx()), Size(size.width - 16.dp.toPx() - edge.x, 1.dp.toPx()))
            }
            .press(onClick = onClick)
            .testTag("thsr.train.${train.trainNo}")
            .clearAndSetSemantics {
                contentDescription = "${if (south) "南下" else "北上"} ${train.kind.title} ${train.trainNo} 車次，${entry.time}${if (entry.isTerminating) "抵達" else "發車"}，往${train.destinationName}"
                onClick {
                    onClick()
                    true
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .alpha(if (isPast) 0.4f else 1f),
    ) {
        // 圓章與車次
        Column(
            Modifier.align(if (south) Alignment.TopEnd else Alignment.TopStart).width(64.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(58.dp).background(colorHex(train.kind.colorHex), CircleShape), contentAlignment = Alignment.Center) {
                Text(train.kind.badge, color = Color.White, style = TextStyles.fixed(30, FontWeight.Medium, 36))
            }
            Text(train.trainNo, if (south) Modifier else edge.text(), color = colorHex("#D81B60"), style = TextStyles.fixed(18, lineHeight = 21.5), maxLines = 1)
        }
        Column(
            // 圓章那邊讓開 64＋10，另一邊至少留 10
            Modifier.align(if (south) Alignment.TopEnd else Alignment.TopStart).padding(start = if (south) 10.dp else 74.dp, end = if (south) 74.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = alignment,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (south && entry.isTerminating) TerminatingTag()
                Text(
                    entry.time, Modifier.then(edge.text()).background(colorHex("#5F7D8E"), RoundedCornerShape(5.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
                    color = Color.White, style = TextStyles.fixed(22, FontWeight.Medium, 26.5).copy(fontFamily = FontFamily.Monospace), maxLines = 1,
                )
                if (!south && entry.isTerminating) TerminatingTag()
            }
            Text("往${train.destinationName}", edge.text(), color = colors.label, style = TextStyles.fixed(20, FontWeight.Medium, 24), maxLines = 1)
            // 只列本站之後還會停的站（已經開過的站不顯示）；本站是終點時沒有下一站
            val upcoming = train.stopNames(after = stationID)
            if (upcoming.isNotEmpty()) {
                Text(
                    remember(upcoming) { stopList(upcoming) }, edge.text(), color = colors.rowSecondary, style = TextStyles.caption.paragraph,
                    textAlign = if (south) TextAlign.End else TextAlign.Start, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 「板橋, 桃園, …」：排成兩行時只在站與站之間換行，第二行至少兩站（同 iOS 的換行方式） */
private fun stopList(names: List<String>): String {
    val whole = names.map { it.toList().joinToString(WordWrap.JOINER.toString()) }
    return (whole.dropLast(2) + whole.takeLast(2).joinToString(",\u00A0")).joinToString(", ")
}

@Composable
private fun TerminatingTag() = Text(
    "終點抵達", Modifier.border(1.dp, colors.rowSecondary.copy(alpha = 0.25f), CircleShape).padding(horizontal = 5.dp, vertical = 2.dp),
    color = colors.rowSecondary, style = TextStyles.caption2.semibold, maxLines = 1,
)
