package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.rail.RailProviders
import com.louishsueh.taiwantransit.provider.rail.RailStation
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.provider.rail.TRAMountainSeaSection
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.DemoBanner
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.Refreshable
import com.louishsueh.taiwantransit.ui.components.SegmentedPicker
import com.louishsueh.taiwantransit.ui.components.ShrinkingRow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.scaled
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Stable
private class RailResultsModel(val system: RailSystem, val from: RailStation, val to: RailStation, val date: Instant) {
    var trips by mutableStateOf<List<TrainTrip>>(emptyList())
        private set
    var isLoading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var isDemo by mutableStateOf(false)
        private set

    /** 0 全部、1 對號、2 非對號 */
    var filter by mutableIntStateOf(0)

    /** 起訖站之間會經過山海線區段才在車次後面標「山」「海」（例如臺北－基隆不標） */
    val showsTripLine = system == RailSystem.tra && TRAMountainSeaSection.passes(from.id, to.id)

    val filtered: List<TrainTrip>
        get() = when (filter) {
            1 -> trips.filter { it.isReserved }
            2 -> trips.filter { !it.isReserved }
            else -> trips
        }

    /** 選定時間之後的第一班 */
    val firstUpcomingID: String?
        get() {
            val target = Fmt.minutesOfDay(Fmt.time(date)) ?: return null
            return filtered.firstOrNull { (Fmt.minutesOfDay(it.departureTime) ?: 0) >= target }?.id
        }

    fun isPast(trip: TrainTrip): Boolean {
        if (Fmt.apiDate(date) != Fmt.apiDate(Instant.now())) return false
        val departure = Fmt.minutesOfDay(trip.departureTime) ?: return false
        return departure < (Fmt.minutesOfDay(Fmt.time(Instant.now())) ?: return false)
    }

    suspend fun load(demo: Boolean) {
        val provider = RailProviders.provider(system, demo)
        isDemo = provider.isDemo
        isLoading = trips.isEmpty()
        try {
            trips = provider.trips(from, to, date)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        } finally {
            isLoading = false
        }
    }
}

/** 起訖站查詢結果：依發車時間排列的班次，打開後捲到選定時間之後的第一班 */
@Composable
fun RailResultsView(system: RailSystem, from: RailStation, to: RailStation, date: Instant) {
    val environment = app
    val model = remember { RailResultsModel(system, from, to, date) }
    val list = rememberLazyListState()
    val separator = with(LocalDensity.current) { 1.dp.roundToPx() }
    PageTask {
        model.load(!environment.settings.tdxConfigured)
        val index = model.filtered.indexOfFirst { it.id == model.firstUpcomingID }
        if (index >= 0) {
            delay(200)
            // 前面還有「起訖站」「N 班」兩項
            // 分隔線在每列的最上面，一起捲過去
            list.animateScrollToItem(index + 2, separator)
        }
    }

    NavigationPage("${system.displayName}時刻", showsTopFade = !model.isDemo) { insets ->
        // 示範資料提示固定在頂端，捲動時也看得到
        PinnedDemoBanner(model.isDemo, insets) { inner ->
            Refreshable({ model.load(!environment.settings.tdxConfigured) }, topInset = inner.top) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = inner.top, bottom = inner.bottom + 24.dp)) {
                    item("header") { ResultsHeader(model) }
                    resultRows(model) { trip -> environment.router.push(Destination.RailTrain(system, trip, from, to, date)) }
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.resultRows(model: RailResultsModel, onOpen: (TrainTrip) -> Unit) {
    val trips = model.filtered
    val error = model.error
    when {
        model.isLoading -> item("loading") { StateCard { LoadingStateView(text = "查詢班次…") } }
        error != null -> item("error") {
            val scope = rememberCoroutineScope()
            val settings = app.settings
            StateCard { ErrorStateView(error) { scope.launch { model.load(!settings.tdxConfigured) } } }
        }
        trips.isEmpty() -> item("empty") { StateCard { EmptyStateView("train.side.front.car", "查無班次") } }
        else -> {
            val next = model.firstUpcomingID
            item("count") {
                Text(
                    "${trips.size} 班", Modifier.padding(start = 32.dp, end = 32.dp, top = 27.dp, bottom = 11.dp),
                    color = colors.secondaryLabel, style = TextStyles.headline,
                )
            }
            trips.forEachIndexed { i, trip ->
                item("${trip.id}|$i", contentType = "trip") {
                    GroupedRow(isFirst = i == 0, isLast = i == trips.lastIndex) {
                        // 點班次看停靠站
                        Box(Modifier.press { onOpen(trip) }.testTag("train.${trip.trainNo}")) {
                            TrainTripRow(trip, model.isPast(trip), isNext = trip.id == next, showsTripLine = model.showsTripLine)
                        }
                    }
                }
            }
        }
    }
}

/** 清單裡放載入中、錯誤、沒有資料的那一列 */
@Composable
private fun StateCard(content: @Composable () -> Unit) = Box(Modifier.padding(top = 35.dp)) {
    GroupedRow(isFirst = true, isLast = true) { Box(Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) { content() } }
}

/** 起訖站、日期、車種篩選 */
@Composable
private fun ResultsHeader(model: RailResultsModel) = Box(Modifier.padding(top = 35.dp)) {
    GroupedRow(isFirst = true, isLast = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(model.from.name, color = colors.label, style = TextStyles.title2.bold)
                Symbol("arrow.right", 17, tint = secondaryText)
                Text(model.to.name, color = colors.label, style = TextStyles.title2.bold)
            }
            Text(Fmt.displayDate(model.date), color = secondaryText, style = TextStyles.subheadline)
            if (model.system == RailSystem.tra) {
                SegmentedPicker(listOf(0, 1, 2), model.filter, { listOf("全部", "對號", "非對號")[it] }, { model.filter = it })
            }
        }
    }
}

/**
 * 固定在標題列下方的示範資料提示（不跟著內容捲動）；`content` 收到的是扣掉提示之後要讓開的範圍。
 * 沒有提示時就是原本的頁面。
 */
@Composable
fun PinnedDemoBanner(
    isShown: Boolean, insets: PageInsets, text: String = "目前顯示示範資料（非真實班次）。設定 TDX 金鑰後即可查詢即時資料。",
    content: @Composable (PageInsets) -> Unit,
) {
    if (!isShown) return content(insets)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.background(if (colors.isDark) Color(0xFF101012) else Color(0xFFF9F9FB)).padding(top = insets.top, start = 16.dp, end = 16.dp)) {
            DemoBanner(Modifier.padding(vertical = 6.dp), text)
        }
        Box(Modifier.weight(1f)) { content(PageInsets(0.dp, insets.bottom)) }
    }
}

object TrainTripRow {
    /** 車種、時間、票價排成一列需要的寬度；隨字型大小放大 */
    val oneLineWidth = 292.dp

    /** iOS 的輔助使用超大字級從這個倍率開始 */
    const val ACCESSIBILITY_FONT_SCALE = 1.65f
}

/** @param showsTripLine 查詢的起訖站之間會經過山海線區段（竹南－彰化）時才標「山」「海」 */
@Composable
fun TrainTripRow(trip: TrainTrip, isPast: Boolean, isNext: Boolean, showsTripLine: Boolean = true) = BoxWithConstraints(
    Modifier
        .fillMaxWidth()
        .padding(start = 16.dp, end = 16.dp, top = 19.dp, bottom = 18.67.dp)
        .alpha(if (isPast) 0.4f else 1f)
        .semantics(mergeDescendants = true) {},
) {
    val tripLine = if (showsTripLine) trip.tripLine else null
    // 用固定的寬度判斷放不放得下（不看這一列的內容），整份清單的排法才會一致
    if (maxWidth >= scaled(TrainTripRow.oneLineWidth, TextStyles.title3)) OneLineTrip(trip, tripLine, isNext)
    // 大字級放不下：時間自己一行，才不會被截斷
    else StackedTrip(trip, tripLine, isNext)
}

/** 一般排法：車種在左、時間在中間、票價在右 */
@Composable
private fun OneLineTrip(trip: TrainTrip, tripLine: String?, isNext: Boolean) = Row(
    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    // 左：車種、車次、終點。固定寬度，讓每一列的時間欄對齊；隨字型大小放大
    Column(Modifier.width(scaled(64.dp)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TrainTypeBadge(trip.typeName)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            TrainNumber(trip)
            TripLineTag(tripLine)
        }
        if (trip.endingStation.isNotEmpty()) FittingText("往${trip.endingStation}", TextStyles.caption, colors.rowSecondary, minScale = 0.8f)
    }

    // 中：發車 → 抵達、所需時間、誤點
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TripTimes(trip)
        ShrinkingRow(6.dp, pinsLast = false) {
            TripDuration(trip)
            TrainAmenities(trip, scaled(11.dp, TextStyles.caption2).value, spacing = 4)
        }
    }

    // 右：票價
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
        TripFare(trip)
        if (isNext) NextMark()
    }
}

/**
 * 大字級的排法：車種、車次、終點與票價在上，時間單獨一行，所需時間在下。
 * 輔助使用的超大字級連這樣都排不下，上下兩行再各自折成兩行
 */
@Composable
private fun StackedTrip(trip: TrainTrip, tripLine: String?, isNext: Boolean) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    @Composable
    fun Destination() {
        if (trip.endingStation.isNotEmpty()) Text("往${trip.endingStation}", color = colors.rowSecondary, style = TextStyles.caption, maxLines = 1)
    }

    val hasAmenities = trip.wheelchair || trip.bike || trip.dining
    if (LocalDensity.current.fontScale >= TrainTripRow.ACCESSIBILITY_FONT_SCALE) {
        ShrinkingRow(6.dp, pinsLast = false, alignsBaseline = true) {
            TrainTypeBadge(trip.typeName)
            TrainNumber(trip)
            TripLineTag(tripLine)
        }
        ShrinkingRow(6.dp, pinsLast = trip.fare != null, alignsBaseline = true) {
            Destination()
            TripFare(trip)
        }
        TripTimes(trip)
        ShrinkingRow(6.dp, pinsLast = false) { TripDuration(trip) }
        if (isNext || hasAmenities) ShrinkingRow(6.dp, pinsLast = isNext) {
            TrainAmenities(trip, scaled(11.dp, TextStyles.caption2).value, spacing = 4)
            if (isNext) NextMark()
        }
    } else {
        ShrinkingRow(6.dp, pinsLast = trip.fare != null, alignsBaseline = true) {
            TrainTypeBadge(trip.typeName)
            TrainNumber(trip)
            TripLineTag(tripLine)
            Destination()
            TripFare(trip)
        }
        TripTimes(trip)
        ShrinkingRow(6.dp, pinsLast = isNext) {
            TripDuration(trip)
            TrainAmenities(trip, scaled(11.dp, TextStyles.caption2).value, spacing = 4)
            if (isNext) NextMark()
        }
    }
}

@Composable
private fun TrainNumber(trip: TrainTrip) =
    Text(trip.trainNo, color = colors.label, style = TextStyles.subheadline.semibold.monospacedDigit, maxLines = 1)

/** 發車 → 抵達。誤點時：原定時間劃掉、上方小字，下方是誤點後的時間 */
@Composable
private fun TripTimes(trip: TrainTrip) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    val time = TextStyles.title3.semibold
    DelayedTimeText(trip.departureTime, trip.delayedDepartureTime, Modifier.alignBy(LastBaseline), time, isVertical = true)
    // 圖示的中心對齊小字大寫字母高度的一半
    val arrow = scaled(12.dp, TextStyles.caption)
    val middle = with(LocalDensity.current) { (arrow * 0.35f).toPx() }
    Symbol("arrow.right", arrow.value, Modifier.alignBy { it.measuredHeight / 2 + middle.roundToInt() }, tint = colors.rowSecondary)
    DelayedTimeText(trip.arrivalTime, trip.delayedArrivalTime, Modifier.alignBy(LastBaseline), time, isVertical = true)
}

/** 所需時間、準點 */
@Composable
private fun TripDuration(trip: TrainTrip) {
    trip.durationMinutes?.let { Text(Fmt.duration(it), color = colors.rowSecondary, style = TextStyles.caption, maxLines = 1) }
    trip.delayText?.let { OnTimeCapsule(it, (trip.delayMinutes ?: 0) > 0) }
}

@Composable
private fun TripFare(trip: TrainTrip) {
    trip.fare?.let { Text(Fmt.price(it), color = colors.label, style = TextStyles.headline.monospacedDigit, maxLines = 1) }
}

@Composable
private fun NextMark() = Text("下一班", color = colors.orange, style = TextStyles.caption2.bold, maxLines = 1)

/** 「準點」膠囊 */
@Composable
fun OnTimeCapsule(text: String, isLate: Boolean = false) = Text(
    text, Modifier.background(if (isLate) etaRed else colorHex("#3BA57A"), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
    color = Color.White, style = TextStyles.caption2.semibold, maxLines = 1,
)

/** 無障礙、可攜自行車、餐車的小圖示 */
@Composable
fun TrainAmenities(trip: TrainTrip, size: Number, spacing: Int) {
    val items = listOfNotNull(
        if (trip.wheelchair) "figure.roll" to "無障礙" else null,
        if (trip.bike) "bicycle" to "可攜自行車" else null,
        if (trip.dining) "fork.knife" to "餐車" else null,
    )
    if (items.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(spacing.dp), verticalAlignment = Alignment.CenterVertically) {
        for ((symbol, name) in items) Symbol(symbol, size, Modifier.semantics { contentDescription = name }, tint = secondaryText)
    }
}
