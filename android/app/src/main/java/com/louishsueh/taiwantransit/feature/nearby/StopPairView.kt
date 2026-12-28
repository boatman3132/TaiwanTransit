package com.louishsueh.taiwantransit.feature.nearby

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.louishsueh.taiwantransit.core.ReminderManager
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.feature.rail.TRAStationDot
import com.louishsueh.taiwantransit.feature.station.StationStopRow
import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FootnoteText
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.OnReturnToForeground
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.RefreshFooter
import com.louishsueh.taiwantransit.ui.components.Refreshable
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.StandardCompare
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Stable
class StopPairModel(from: NearbyStation, to: NearbyStation) {
    var from by mutableStateOf(from)
        private set
    var to by mutableStateOf(to)
        private set
    var result by mutableStateOf<DirectBusRoutes.Result?>(null)
        private set
    var arrivals by mutableStateOf<Map<ArrivalKey, ArrivalState>>(emptyMap())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var lastUpdated by mutableStateOf<Instant?>(null)
        private set

    fun state(stop: StationRouteStop): ArrivalState? = arrivals[key(stop)] ?: if (lastUpdated == null) null else ArrivalState.Unknown

    fun swap() {
        val old = from
        from = to
        to = old
        result = null
        arrivals = emptyMap()
        lastUpdated = null
        error = null
    }

    suspend fun run(interval: Int, reminders: ReminderManager) {
        if (result == null) {
            error = null
            try {
                result = DirectBusRoutes.search(from, to)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage
                return
            }
        }
        if (result?.routes.isNullOrEmpty()) return
        while (true) {
            refresh(reminders)
            countdown = interval
            while (countdown > 0) {
                delay(1_000)
                countdown -= 1
            }
        }
    }

    suspend fun refresh(reminders: ReminderManager) {
        val routes = result?.routes
        if (routes.isNullOrEmpty()) return
        try {
            val latest = BusProviders.arrivals(routes.flatMap { listOf(it.origin.ref, it.destination.ref) })
            // 查詢途中對調了起訖站：這份結果是舊的
            if (result?.routes != routes) return
            arrivals = latest
            reminders.update(latest)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "到站時間更新失敗：${e.userMessage}"
        }
        lastUpdated = Instant.now()
    }

    companion object {
        fun key(stop: StationRouteStop) = ArrivalKey(stop.route.providerID, stop.stopID)

        /** 依到起點站的時間排序，一樣時依路線名稱 */
        fun sorted(routes: List<DirectBusRoute>, arrivals: Map<ArrivalKey, ArrivalState>): List<DirectBusRoute> =
            routes.sortedWith(
                compareBy<DirectBusRoute> { arrivals[key(it.origin)]?.sortValue ?: Int.MAX_VALUE }
                    .then { a, b -> StandardCompare.compare(a.origin.route.name, b.origin.route.name) },
            )

        /** 起點或終點目前不停靠（交管、改道）：有車也搭不到 */
        fun isSkipped(route: DirectBusRoute, arrivals: Map<ArrivalKey, ArrivalState>): Boolean =
            arrivals[key(route.origin)] == ArrivalState.NoStop || arrivals[key(route.destination)] == ArrivalState.NoStop
    }
}

/** 起訖站公車：從起點站直達終點站的所有路線，以及各自還有多久到起點站。 */
@Composable
fun StopPairView(from: NearbyStation, to: NearbyStation) {
    val environment = app
    val interval = environment.settings.refreshInterval
    val model = remember { StopPairModel(from, to) }
    /** 離開 App 再回來的次數：每次回來都立刻重新查詢 */
    var foregroundCount by remember { mutableIntStateOf(0) }
    /** 按「重試」的次數 */
    var retryCount by remember { mutableIntStateOf(0) }
    val isForeground = rememberIsForeground()
    OnReturnToForeground { foregroundCount += 1 }
    PageTask(model.from.id, model.to.id, interval, foregroundCount, retryCount, isForeground) {
        if (isForeground) model.run(interval, environment.reminders)
    }

    NavigationPage("起訖站公車") { insets ->
        Refreshable({ model.refresh(environment.reminders) }, topInset = insets.top) { StopPairList(model, insets) { retryCount += 1 } }
    }
}

@Composable
private fun StopPairList(model: StopPairModel, insets: PageInsets, onRetry: () -> Unit) {
    val result = model.result
    val error = model.error
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = insets.top + 34.dp, bottom = insets.bottom + 24.dp)) {
        item("stations") { GroupedRow(isFirst = true, isLast = true) { StationsCard(model) } }
        when {
            result != null && result.routes.isNotEmpty() -> {
                val sorted = StopPairModel.sorted(result.routes, model.arrivals)
                val (skipped, running) = sorted.partition { StopPairModel.isSkipped(it, model.arrivals) }
                item("header") { SectionTitle("${running.size} 條直達路線・到「${model.from.name}」的時間") }
                if (error != null) item("error") {
                    GroupedRow(isFirst = true, isLast = running.isEmpty()) { FootnoteText(error, Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) }
                }
                routeRows(model, running, startsCard = error == null)
                if (result.unresolved.isNotEmpty()) item("unresolved") {
                    FootnoteText("查不到站序，無法確認方向：${result.unresolved.joinToString("、")}", Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
                }
                if (skipped.isNotEmpty()) {
                    item("skipped") { SectionTitle("目前不停靠起點或終點") }
                    routeRows(model, skipped)
                }
                item("footer") { Box(Modifier.padding(top = 22.dp)) { RefreshFooter(model.countdown, model.lastUpdated) } }
            }
            else -> item("state") {
                Box(Modifier.padding(top = 35.dp)) {
                    GroupedRow(isFirst = true, isLast = true) {
                        when {
                            result != null -> EmptyStateView("bus", "沒有直達公車", emptyMessage(model, result))
                            error != null -> ErrorStateView(error, retry = onRetry)
                            else -> LoadingStateView(text = "查詢直達公車…")
                        }
                    }
                }
            }
        }
    }
}

private fun emptyMessage(model: StopPairModel, result: DirectBusRoutes.Result): String =
    if (result.unresolved.isNotEmpty()) "這些路線兩站都有停，但查不到站序，無法確認方向：${result.unresolved.joinToString("、")}"
    else "沒有公車從「${model.from.name}」直接開到「${model.to.name}」。可以對調起訖站，或回地圖改選附近的其他站。"

private fun LazyListScope.routeRows(model: StopPairModel, routes: List<DirectBusRoute>, startsCard: Boolean = true) {
    routes.forEachIndexed { i, route ->
        item("route|${route.id}", contentType = "route") {
            GroupedRow(isFirst = i == 0 && startsCard, isLast = i == routes.lastIndex, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null), separatorStart = 32.dp) {
                StationStopRow(
                    route.origin, model.state(route.origin), remember(route) { ShortTurnRoutes.companion(route.origin, model.from.stops) },
                    hasSeparator = i < routes.lastIndex,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, Modifier.padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 8.dp), color = colors.secondaryLabel, style = TextStyles.footnote)

@Composable
private fun StationsCard(model: StopPairModel) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StationName(StopPairSelection.Role.from, model.from.name)
        StationName(StopPairSelection.Role.to, model.to.name)
    }
    SwapButton("stopPair.swap", onClick = model::swap)
}

@Composable
private fun StationName(role: StopPairSelection.Role, name: String) = Row(
    Modifier.testTag(if (role == StopPairSelection.Role.from) "stopPair.from" else "stopPair.to").clearAndSetSemantics { contentDescription = "${role.title}：$name" },
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    StopPairBadge(role)
    Text(name, color = colors.label, style = TextStyles.headline)
}

@Composable
private fun SwapButton(tag: String, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.testTag(tag).press(enabled, onClick = onClick).size(44.dp).semantics { contentDescription = "對調起訖站" },
    contentAlignment = Alignment.Center,
) { Symbol("arrow.up.arrow.down", 17, weight = FontWeight.SemiBold, tint = if (enabled) theme.accent else colors.tertiaryLabel) }

val StopPairSelection.Role.title: String get() = if (this == StopPairSelection.Role.from) "起點" else "終點"

/** 顏色與標示字同臺鐵地圖選站 */
val StopPairSelection.Role.badge: String get() = if (this == StopPairSelection.Role.from) "起" else "迄"
val StopPairSelection.Role.color: Color get() = if (this == StopPairSelection.Role.from) TRAStationDot.fromColor else etaRed

/** 起點（綠）、終點（紅）的圓形標示；字的大小不跟系統字級放大，才不會超出圓形 */
@Composable
private fun StopPairBadge(role: StopPairSelection.Role) = Box(Modifier.size(24.dp).background(role.color, CircleShape), contentAlignment = Alignment.Center) {
    Text(role.badge, color = Color.White, style = TextStyles.caption.copy(fontSize = (12 / LocalDensity.current.fontScale).sp, fontWeight = FontWeight.Bold))
}

/** 附近站牌地圖下方的選站面板：依序點地圖上的起點、終點。 */
@Composable
fun StopPairPanel(
    selection: StopPairSelection, onChange: (StopPairSelection) -> Unit, onSearch: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
) = Column(
    modifier.fillMaxWidth().background(colors.material, RoundedCornerShape(16.dp), SoftShadow(6.dp, 2.dp, 0.15f)).padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            selection.note ?: "選起訖站，查直達公車", Modifier.weight(1f),
            color = if (selection.note == null) colors.secondaryLabel else etaRed, style = TextStyles.footnote.medium,
        )
        TextButton("結束", Modifier.testTag("stopPair.close"), style = TextStyles.footnote.semibold, onClick = onClose)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PanelRow(StopPairSelection.Role.from, selection.from, selection, onChange)
            PanelRow(StopPairSelection.Role.to, selection.to, selection, onChange)
        }
        SwapButton("stopPair.panelSwap", enabled = selection.from != null || selection.to != null) { onChange(selection.swapped()) }
    }
    if (selection.pair != null) {
        Box(
            Modifier.testTag("stopPair.search").press(onClick = onSearch).fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(theme.accent),
            contentAlignment = Alignment.Center,
        ) { Text("查詢直達公車", color = Color.White, style = TextStyles.subheadline.semibold) }
    }
}

@Composable
private fun PanelRow(role: StopPairSelection.Role, station: NearbyStation?, selection: StopPairSelection, onChange: (StopPairSelection) -> Unit) {
    val isActive = selection.active == role
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (isActive) role.color.copy(alpha = 0.14f) else Color.Transparent, shape)
            .border(1.dp, if (isActive) role.color.copy(alpha = 0.6f) else Color.Transparent, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .testTag(if (role == StopPairSelection.Role.from) "stopPair.pickFrom" else "stopPair.pickTo")
                .press { onChange(selection.copy(active = role, note = null)) }
                .semantics {
                    contentDescription = "${role.title}：${station?.name ?: "尚未選擇"}"
                    selected = isActive
                }
                .heightIn(min = 40.dp)
                .padding(start = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            StopPairBadge(role)
            Text(
                station?.name ?: "點地圖上的站牌選${role.title}", color = if (station == null) colors.secondaryLabel else colors.label,
                style = if (station == null) TextStyles.subheadline else TextStyles.subheadline.semibold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (station != null) {
            Box(
                Modifier.press { onChange(selection.clear(role)) }.width(40.dp).height(40.dp).semantics { contentDescription = "清除${role.title}" },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark.circle.fill", 17, tint = colors.secondaryLabel) }
        }
    }
}
