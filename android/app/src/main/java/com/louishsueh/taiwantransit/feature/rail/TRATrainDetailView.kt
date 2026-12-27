package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.rail.RailProviders
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.TrainRun
import com.louishsueh.taiwantransit.provider.rail.TrainStop
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.Refreshable
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Stable
private class TRATrainDetailModel(val trip: TrainTrip, val from: RailStation, val to: RailStation, val date: Instant) {
    /** 每次打開都是簡易時刻表（只從上車站開始列）；點「詳細時刻」才列出整班車並同時顯示到站與發車 */
    var isDetailed by mutableStateOf(false)

    /** 簡易時刻表中，使用者點了「顯示上車前的 N 站」 */
    var showsEarlierStops by mutableStateOf(false)
    var run by mutableStateOf<TrainRun?>(null)
        private set
    var isLoading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var isDemo by mutableStateOf(false)
        private set
    var now: Instant by mutableStateOf(Instant.now())

    val stops: List<TrainStop> get() = run?.stops ?: trip.stops
    val isToday: Boolean get() = Fmt.apiDate(date) == Fmt.apiDate(now)
    val fromIndex: Int? get() = stops.indexOfFirst { it.stationID == from.id }.takeIf { it >= 0 }
    val toIndex: Int? get() = stops.indexOfLast { it.stationID == to.id }.takeIf { it >= 0 }
    val delay: Int get() = run?.live?.delayMinutes ?: trip.delayMinutes ?: 0
    val hasDelayData: Boolean get() = run?.live != null || trip.delayMinutes != null

    /** 上車站的停靠月台（快到站時 TDX 才會給） */
    val platform: String? get() = if (isToday) run?.platform else null

    /** 列表從第幾站開始顯示：簡易時刻表隱藏上車站之前的站 */
    val firstVisibleIndex: Int get() = if (isDetailed || showsEarlierStops) 0 else fromIndex ?: 0

    private val nowMinute: Int? get() = Fmt.minutesOfDay(Fmt.time(now))
    private val liveIndex: Int? get() = run?.live?.let { live -> stops.indexOfFirst { it.stationID == live.stationID }.takeIf { it >= 0 } }

    /** 依時間（今天）判斷這站是否已開過；有即時位置時以即時位置為準 */
    fun isPassed(index: Int): Boolean {
        if (!isToday) return false
        val live = run?.live
        val at = liveIndex
        if (live != null && at != null) return index < at || (index == at && live.status == 2)
        val minute = stops[index].time?.let(Fmt::minutesOfDay) ?: return false
        return minute + delay < (nowMinute ?: return false)
    }

    /**
     * 列車圖示所在的區間：第 g 站與第 g+1 站之間的線上。
     * 即時位置「已離站」→ 該站之後的區間；「進站中」「停靠中」→ 該站之前的區間（剛從前一站開過來）。
     * 沒有即時位置時依時刻推算：最後開過的站之後的區間。
     */
    val trainGap: Int?
        get() {
            if (!isToday || stops.size < 2) return null
            val lastGap = stops.size - 2
            val live = run?.live
            val at = liveIndex
            if (live != null && at != null) return (if (live.status == 2) at else at - 1).coerceIn(0, lastGap)
            return minOf(trainIndex ?: return null, lastGap)
        }

    /** 列車目前所在（或剛離開）的車站 */
    private val trainIndex: Int?
        get() {
            if (!isToday) return null
            if (run?.live != null) return liveIndex
            val now = nowMinute ?: return null
            val first = stops.firstOrNull()?.time?.let(Fmt::minutesOfDay) ?: return null
            val last = stops.last().let { it.arrival ?: it.time }?.let(Fmt::minutesOfDay) ?: return null
            if (now < first || now > last + delay) return null
            return stops.indexOfLast { stop -> (stop.arrival ?: stop.departure)?.let(Fmt::minutesOfDay)?.let { it + delay <= now } ?: false }.takeIf { it >= 0 }
        }

    /** 今天有誤點、且列車還沒開到這站：時間改顯示誤點後的時間 */
    fun showsDelay(index: Int): Boolean = isToday && delay > 0 && !isPassed(index) && index >= (trainIndex ?: 0)

    fun delayed(time: String): String? = TrainTrip.shift(time, delay)

    /** 站名下方的說明：上車後多久抵達（只顯示時間長度） */
    fun subtitle(index: Int): String? {
        val f = fromIndex ?: return null
        if (index == f) return null
        val origin = stops[f].time?.let(Fmt::minutesOfDay) ?: return null
        val minute = stops[index].let { it.arrival ?: it.departure }?.let(Fmt::minutesOfDay) ?: return null
        var difference = minute - origin
        if (difference < -720) difference += 1440
        // 上車後多久抵達：只顯示時間長度（例如「1 小時 20 分」「15 分」）
        return when {
            difference > 0 -> Fmt.duration(difference)
            difference < 0 -> "上車前 ${Fmt.duration(-difference)}"
            else -> null
        }
    }

    /** 上車站到下車站的線比較深 */
    fun lineAlpha(a: Int, b: Int): Float {
        val f = fromIndex ?: return 0.5f
        val t = toIndex ?: return 0.5f
        return if (a >= f && b <= t) 0.85f else 0.3f
    }

    fun isInRide(index: Int): Boolean = index in (fromIndex ?: 0)..(toIndex ?: stops.lastIndex)

    /** 下車站的抵達時間：從車站時刻表點進來的班次沒有附抵達時間，改用停靠站資料 */
    val rideArrival: String
        get() = trip.arrivalTime.ifEmpty { toIndex?.let { i -> stops[i].let { it.arrival ?: it.departure } } ?: "—" }

    val rideDuration: Int?
        get() {
            trip.durationMinutes?.let { return it }
            val d = Fmt.minutesOfDay(trip.departureTime) ?: return null
            val a = Fmt.minutesOfDay(rideArrival) ?: return null
            return if (a >= d) a - d else a + 1440 - d
        }

    val routeTitle: String
        get() {
            val start = trip.startingStation?.ifEmpty { null } ?: stops.firstOrNull()?.name ?: from.name
            val end = trip.endingStation.ifEmpty { null } ?: stops.lastOrNull()?.name ?: to.name
            return "$start → $end・${trip.typeName}"
        }

    suspend fun load(demo: Boolean) {
        val provider = RailProviders.provider(RailSystem.tra, demo)
        isDemo = provider.isDemo
        isLoading = true
        try {
            run = provider.trainRun(trip, from, to, date)
            error = null
            now = Instant.now()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        } finally {
            isLoading = false
        }
    }
}

/**
 * 臺鐵班次詳細：整班車的停靠站與到站／發車時間（版面同高鐵班次詳細），標示上車站、下車站與列車目前位置。
 */
@Composable
fun TRATrainDetailView(trip: TrainTrip, from: RailStation, to: RailStation, date: Instant) {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    val model = remember { TRATrainDetailModel(trip, from, to, date) }
    val list = rememberLazyListState()
    PageTask {
        model.load(!settings.tdxConfigured)
        // 列出整班車且停靠站很多時，捲到上車站附近
        val index = model.fromIndex
        if (model.firstVisibleIndex == 0 && index != null && index > 5) {
            delay(150)
            // 前面還有「班次資料」「停靠站」兩項；上車站放在畫面上方三成的地方
            list.animateScrollToItem(index + 2, -(list.layoutInfo.viewportSize.height * 0.3f).toInt())
        }
    }
    PageTask {
        // 每 30 秒更新「已過站」與預估位置
        while (true) {
            delay(30_000)
            model.now = Instant.now()
        }
    }

    NavigationPage("${trip.trainNo} 車次", showsTopFade = !model.isDemo) { insets ->
        PinnedDemoBanner(model.isDemo, insets, "示範資料：停靠站與時間依路網推算，非真實時刻。設定 TDX 金鑰後顯示真實停靠站。") { inner ->
            Refreshable({ model.load(!settings.tdxConfigured) }, topInset = inner.top) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = inner.top, bottom = inner.bottom + 24.dp)) {
                    item("header") { TrainHeader(model) }
                    item("title") {
                        val stops = model.stops
                        RailStopsHeader(if (stops.isEmpty()) "停靠站" else "停靠站 （${stops.size} 站）", model.isDetailed, theme.accent) { model.isDetailed = !model.isDetailed }
                    }
                    stopRows(model) { scope.launch { model.load(!settings.tdxConfigured) } }
                }
            }
        }
    }
}

private fun LazyListScope.stopRows(model: TRATrainDetailModel, onRetry: () -> Unit) {
    val stops = model.stops
    val error = model.error
    if (stops.isEmpty()) {
        item("state") {
            GroupedRow(isFirst = true, isLast = true) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) {
                    if (error != null && !model.isLoading) ErrorStateView(error, retry = onRetry) else LoadingStateView(text = "載入停靠站…")
                }
            }
        }
        return
    }
    val first = model.firstVisibleIndex
    val isLoading = model.isLoading
    if (first > 0) item("earlier") {
        GroupedRow(isFirst = true, isLast = false, modifier = Modifier.animateItem()) {
            Row(
                Modifier.press { model.showsEarlierStops = true }.testTag("train.showEarlierStops").fillMaxWidth().padding(start = 50.dp, top = 18.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("chevron.up", 13, weight = FontWeight.SemiBold, tint = theme.accent)
                Text("顯示上車前的 $first 站", color = theme.accent, style = TextStyles.footnote.semibold, maxLines = 1)
            }
        }
    }
    for (index in first..stops.lastIndex) item("stop-$index", contentType = "stop") {
        GroupedRow(isFirst = index == 0, isLast = index == stops.lastIndex && !isLoading, modifier = Modifier.animateItem(), showsSeparator = false) { StopRow(model, index) }
    }
    if (isLoading) item("loading") {
        GroupedRow(isFirst = false, isLast = true, showsSeparator = false) {
            Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) { Spinner() }
        }
    }
}

// MARK: 班次資料

@Composable
private fun TrainHeader(model: TRATrainDetailModel) = Column(Modifier.padding(top = 35.dp)) {
    val trip = model.trip
    val secondary = colors.rowSecondary
    GroupedRow(isFirst = true, isLast = false) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val style = TrainTypeBadge.style(trip.typeName)
            Box(
                Modifier
                    .size(52.dp)
                    .background(style.background, CircleShape)
                    .then(if (style.border != null) Modifier.border(1.5.dp, style.border, CircleShape) else Modifier)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) { Text(TrainTypeBadge.shortName(trip.typeName), color = style.foreground, style = TextStyles.fixed(24, FontWeight.Medium, 29)) }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${trip.trainNo} 車次", color = colors.label, style = TextStyles.title3.bold, maxLines = 1)
                    trip.tripLine?.let { AccentCapsule(it) }
                    // 誤點時不另外標示晚幾分（時間已改成誤點後的時間並依晚幾分鐘上色）
                    if (model.isToday && model.delay <= 0 && model.hasDelayData) OnTimeCapsule("準點")
                }
                Text(model.routeTitle, color = secondary, style = TextStyles.subheadline)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Fmt.displayDate(model.date), color = secondary, style = TextStyles.caption, maxLines = 1)
                    TrainAmenities(trip, 12, spacing = 8)
                }
            }
        }
    }
    val note = trip.note
    GroupedRow(isFirst = false, isLast = note == null, separatorStart = 30.dp) { RideRow(model) }
    if (note != null) GroupedRow(isFirst = false, isLast = true) {
        Text(note, Modifier.padding(horizontal = 16.dp, vertical = 15.dp), color = secondary, style = TextStyles.footnote.paragraph)
    }
}

/** 這趟乘車：上車 → 下車、所需時間、票價 */
@Composable
private fun RideRow(model: TRATrainDetailModel) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp).semantics(mergeDescendants = true) {},
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val secondary = colors.rowSecondary
    // 今天有誤點就把原定時間劃掉（上方小字），下方顯示誤點後的時間（依晚幾分鐘上色）
    @Composable
    fun Time(time: String) = DelayedTimeText(time, if (model.isToday) model.delayed(time) else null, style = TextStyles.title3.semibold, isVertical = true)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(model.from.name, color = colors.label, style = TextStyles.subheadline.semibold, maxLines = 1)
        Time(model.trip.departureTime)
        model.platform?.let { PlatformChip(it, TrainTypeBadge.color(model.trip.typeName)) }
    }
    Symbol("arrow.right", 17, tint = secondary)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(model.to.name, color = colors.label, style = TextStyles.subheadline.semibold, maxLines = 1)
        Time(model.rideArrival)
    }
    Spacer(Modifier.weight(1f))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.End) {
        model.rideDuration?.let { Text(Fmt.duration(it), color = secondary, style = TextStyles.subheadline) }
        model.trip.fare?.let { Text(Fmt.price(it), color = secondary, style = TextStyles.subheadline.semibold.monospacedDigit, maxLines = 1) }
    }
}

/** 上車月台，例如「1A 月台」 */
@Composable
private fun PlatformChip(platform: String, color: Color) = Text(
    "$platform 月台", Modifier.border(1.dp, color, CircleShape).padding(horizontal = 5.dp, vertical = 1.dp).testTag("train.platform"),
    color = color, style = TextStyles.caption2.bold, maxLines = 1,
)

// MARK: 停靠站

@Composable
private fun StopRow(model: TRATrainDetailModel, index: Int) {
    val stops = model.stops
    val stop = stops[index]
    val color = TrainTypeBadge.color(model.trip.typeName)
    val isFrom = index == model.fromIndex
    val isTo = index == model.toIndex
    val gap = model.trainGap
    // 圖示畫在站與站之間的線上（不蓋在站的圓圈上），中心對齊兩列的交界：前一站這列畫上半、下一站那列畫下半，接成一個。
    // 前一站被隱藏時上半不會畫出來，下半也不畫
    val marker: (@Composable BoxScope.() -> Unit)? = when {
        gap == index -> ({ TrainMarker(Modifier.align(Alignment.BottomStart).offset(2.dp, trainMarkerSize / 2)) })
        gap != null && gap + 1 == index && index > model.firstVisibleIndex -> ({ TrainMarker(Modifier.align(Alignment.TopStart).offset(2.dp, -trainMarkerSize / 2)) })
        else -> null
    }
    val inRide = model.isInRide(index)
    TrainStopRow(
        color,
        lineAbove = if (index == model.firstVisibleIndex) 0f else model.lineAlpha(index - 1, index),
        lineBelow = if (index == stops.lastIndex) 0f else model.lineAlpha(index, index + 1),
        ringAlpha = if (inRide) 1f else 0.45f, isFilled = isFrom || isTo, isPassed = model.isPassed(index),
        modifier = Modifier.testTag("train.stop.${stop.stationID}"), marker = marker,
        time = {
            // 起站不顯示到站、終點站不顯示發車（TDX 兩者給相同時間）
            // 誤點時：列車還沒開到的站直接顯示誤點後的時間（紅字）
            val arrival = if (index == 0) null else stop.arrival
            val departure = if (index == stops.lastIndex) null else stop.departure
            val late = model.showsDelay(index)
            when {
                model.isDetailed -> {
                    RailTimeCell { StopTime(arrival, model, late) }
                    RailTimeCell { StopTime(departure, model, late) }
                }
                // 上車站：抵達與發車都顯示
                isFrom -> RailBoardingTimeCell(arrival?.let { { StopTime(it, model, late) } }) { StopTime(departure, model, late) }
                // 其他站只顯示抵達；列車起站沒有抵達時間，改顯示發車時間
                else -> RailTimeCell { StopTime(arrival ?: departure, model, late) }
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            TrainStopName(stop.name, isBold = isFrom || isTo, isDimmed = !inRide)
            // 臺北  1A 月台  上車
            if (isFrom) {
                model.platform?.let { PlatformChip(it, color) }
                TrainStopTag("上車", color)
            }
            if (isTo) TrainStopTag("下車", color)
        }
        model.subtitle(index)?.let { Text(it, color = colors.rowSecondary, style = TextStyles.caption2, maxLines = 1) }
    }
}

/** 停靠站的時間：誤點時原定時間劃掉（上方小字），下方是誤點後的時間（依晚幾分鐘上色） */
@Composable
private fun StopTime(time: String?, model: TRATrainDetailModel, late: Boolean) =
    if (time == null) TrainStopTime(null)
    else DelayedTimeText(
        time, if (late) model.delayed(time) else null, style = RailTimeColumns.style, scheduledStyle = RailTimeColumns.smallStyle,
        isVertical = true, alignment = Alignment.CenterHorizontally,
    )

private val trainMarkerSize = 20.dp

@Composable
private fun TrainMarker(modifier: Modifier) = Box(modifier.size(trainMarkerSize).background(etaRed, CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
    Symbol("train.side.front.car", 10, weight = FontWeight.Bold, tint = Color.White)
}
