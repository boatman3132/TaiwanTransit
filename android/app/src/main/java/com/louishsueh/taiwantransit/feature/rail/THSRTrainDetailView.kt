package com.louishsueh.taiwantransit.feature.rail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.rail.THSRStopTime
import com.louishsueh.taiwantransit.provider.rail.THSRTimetableCache
import com.louishsueh.taiwantransit.provider.rail.THSRTimetableProviders
import com.louishsueh.taiwantransit.provider.rail.THSRTrain
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.rememberClock
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 高鐵班次詳細：每一站的到站／發車時間，並標示從目前車站出發所需時間。
 *
 * @param stationID 從哪一站點進來（標示為「本站」）
 */
@Composable
fun THSRTrainDetailView(train: THSRTrain, stationID: String, date: Instant) =
    NavigationPage("${train.trainNo} 車次") { insets -> THSRTrainStops(train, stationID, date, insets) }

@Composable
private fun THSRTrainStops(train: THSRTrain, stationID: String, date: Instant, insets: PageInsets) {
    val defaults = AppGroup.appDefaults
    // 預設只顯示發車時間；點「詳細時刻」同時顯示到站與發車，下次打開記得這個選擇
    var isDetailed by remember { mutableStateOf(defaults.bool(RailTimeColumns.storageKey) ?: false) }
    val now by rememberClock(30)
    val nowMinute = if (Fmt.apiDate(date) == Fmt.apiDate(now)) Fmt.minutesOfDay(Fmt.time(now)) else null
    val color = colorHex(train.kind.colorHex)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = insets.top, bottom = insets.bottom + 24.dp)) {
        item("header") { TrainHeader(train, date) }
        item("title") {
            RailStopsHeader("停靠站", isDetailed, theme.accent) {
                isDetailed = !isDetailed
                defaults.set(RailTimeColumns.storageKey, isDetailed)
            }
        }
        // 只列出有停靠的車站（通過不停的站不顯示）
        itemsIndexed(train.stops, key = { _, s -> s.stationID }, contentType = { _, _ -> "stop" }) { i, stop ->
            GroupedRow(isFirst = i == 0, isLast = i == train.stops.lastIndex, showsSeparator = false) {
                val isCurrent = stop.stationID == stationID
                val minute = stop.time?.let(Fmt::minutesOfDay)
                val isFirst = i == 0
                TrainStopRow(
                    color, if (isFirst) 0f else 0.5f, if (i == train.stops.lastIndex) 0f else 0.5f, 1f, isFilled = isCurrent,
                    isPassed = nowMinute != null && minute != null && minute < nowMinute, modifier = Modifier.testTag("train.stop.${stop.stationID}"),
                    time = {
                        // 起站沒有抵達時間
                        val arrival = if (isFirst) null else stop.arrival
                        when {
                            isDetailed -> {
                                RailTimeCell { TrainStopTime(stop.arrival) }
                                RailTimeCell { TrainStopTime(stop.departure) }
                            }
                            // 上車站：抵達與發車都顯示（列車起站沒有抵達）
                            isCurrent -> RailBoardingTimeCell(arrival?.let { { TrainStopTime(it) } }) { TrainStopTime(stop.departure) }
                            // 其他站只顯示抵達；列車起站沒有抵達時間，改顯示發車時間
                            else -> RailTimeCell { TrainStopTime(arrival ?: stop.departure) }
                        }
                    },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TrainStopName(stop.stationName, isBold = isCurrent)
                        if (isCurrent) TrainStopTag("本站", color)
                    }
                    relativeText(train, stop, stationID)?.let { Text(it, color = colors.rowSecondary, style = TextStyles.caption2, maxLines = 1) }
                }
            }
        }
    }
}

/** 相對本站的時間：之後的站只顯示時間長度（例如「45 分」「1 小時 20 分」），與臺鐵一致 */
private fun relativeText(train: THSRTrain, stop: THSRStopTime, stationID: String): String? {
    if (stop.stationID == stationID) return null
    val origin = train.stop(stationID)?.time?.let(Fmt::minutesOfDay) ?: return null
    val minute = (stop.arrival ?: stop.departure)?.let(Fmt::minutesOfDay) ?: return null
    val difference = minute - origin
    return when {
        difference > 0 -> Fmt.duration(difference)
        difference < 0 -> "本站前 ${Fmt.duration(-difference)}"
        else -> null
    }
}

@Composable
private fun TrainHeader(train: THSRTrain, date: Instant) = Column(Modifier.padding(top = 35.dp)) {
    val note = train.note
    val secondary = colors.rowSecondary
    GroupedRow(isFirst = true, isLast = note == null) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 19.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(52.dp).background(colorHex(train.kind.colorHex), CircleShape).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                Text(train.kind.badge, color = Color.White, style = TextStyles.fixed(26, FontWeight.Medium, 31))
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${train.trainNo} 車次", color = colors.label, style = TextStyles.title3.bold, maxLines = 1)
                    AccentCapsule(if (train.isSouthbound) "南下" else "北上")
                }
                Text("${train.originName} → ${train.destinationName}・${train.kind.title}", color = secondary, style = TextStyles.subheadline)
                Text(Fmt.displayDate(date), color = secondary, style = TextStyles.caption, maxLines = 1)
            }
        }
    }
    if (note != null) GroupedRow(isFirst = false, isLast = true) {
        Text(note, Modifier.padding(horizontal = 16.dp, vertical = 15.dp), color = secondary, style = TextStyles.footnote.paragraph)
    }
}

/** 車次後面的淡色膠囊（「南下」「山線」） */
@Composable
fun AccentCapsule(text: String) = Text(
    text, Modifier.background(theme.accent.copy(alpha = 0.15f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
    color = theme.accent, style = TextStyles.caption.semibold, maxLines = 1,
)

/** 從高鐵起訖站查詢結果進入班次詳細：載入當天班表後顯示該車次的停靠站。 */
@Composable
fun THSRTrainLoaderView(trainNo: String, stationID: String, date: Instant) {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    var train by remember { mutableStateOf<THSRTrain?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try {
            val found = THSRTimetableCache.trains(date, THSRTimetableProviders.provider(!settings.tdxConfigured)).firstOrNull { it.trainNo == trainNo }
            train = found
            error = if (found == null) "找不到 $trainNo 車次的停靠站資料" else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        }
    }

    PageTask { if (train == null) load() }
    NavigationPage("$trainNo 車次") { insets ->
        val loaded = train
        val message = error
        if (loaded != null) THSRTrainStops(loaded, stationID, date, insets)
        else Box(Modifier.fillMaxSize().padding(top = insets.top, bottom = insets.bottom), contentAlignment = Alignment.Center) {
            if (message != null) ErrorStateView(message) { scope.launch { load() } } else LoadingStateView(text = "載入停靠站…")
        }
    }
}
