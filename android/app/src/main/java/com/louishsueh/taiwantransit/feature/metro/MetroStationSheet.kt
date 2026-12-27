package com.louishsueh.taiwantransit.feature.metro

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.metro.MetroArrival
import com.louishsueh.taiwantransit.provider.metro.MetroFare
import com.louishsueh.taiwantransit.provider.metro.MetroFareTable
import com.louishsueh.taiwantransit.provider.metro.MetroLine
import com.louishsueh.taiwantransit.provider.metro.MetroLiveService
import com.louishsueh.taiwantransit.provider.metro.MetroRouter
import com.louishsueh.taiwantransit.provider.metro.MetroSide
import com.louishsueh.taiwantransit.provider.metro.MetroStation
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.provider.metro.MetroTrainType
import com.louishsueh.taiwantransit.ui.colorLine
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.CardCloseButton
import com.louishsueh.taiwantransit.ui.components.DemoBanner
import com.louishsueh.taiwantransit.ui.components.Divider
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.FloatingCard
import com.louishsueh.taiwantransit.ui.components.GroupedRow
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.SearchableSheet
import com.louishsueh.taiwantransit.ui.components.SegmentedPicker
import com.louishsueh.taiwantransit.ui.components.SheetSectionTitle
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberClock
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.map.MapFont
import com.louishsueh.taiwantransit.ui.map.MapText
import com.louishsueh.taiwantransit.ui.map.MetroMapStyle
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** 捷運車站卡片裡和畫面無關的規則 */
object MetroStationSheet {
    /** 進站動態只列 10 分鐘內的車；更久的代表還要等很久，不顯示 */
    const val maxArrivalMinutes = 10

    /** 機場捷運（顯示開車時間與車種）班距較長，列出 30 分鐘內各車種的下一班 */
    const val maxScheduledDepartureMinutes = 30

    /** 這一站的一條路線與站碼 */
    class StationLine(val line: MetroLine, val code: String, val color: Color) {
        val id: String get() = line.id
    }

    /** @param isTerminal 這站是這條路線的端點站（只有一個方向） */
    class ArrivalGroup(val line: StationLine?, val isTerminal: Boolean) {
        var left: List<MetroArrival> = emptyList()
        var right: List<MetroArrival> = emptyList()
        val id: String get() = line?.id ?: "-"
    }

    fun stationLines(station: MetroStation, system: MetroSystem): List<StationLine> = system.stationsNamed(station.name).mapNotNull { st ->
        val line = system.lines.firstOrNull { l -> l.branches.any { st.id in it } } ?: return@mapNotNull null
        StationLine(line, st.code, colorLine(line.colorOf(st.id)))
    }

    /** 依路線分組（套用路線篩選、10 分鐘上限），每組再依方向分左右。 */
    fun arrivalGroups(board: List<MetroArrival>, lines: List<StationLine>, selectedLineID: String?, station: MetroStation, system: MetroSystem, now: Instant): List<ArrivalGroup> {
        val groups = ArrayList<ArrivalGroup>()
        val unknownSide = LinkedHashMap<String, List<MetroArrival>>()
        for (a in board) {
            if ((a.minutes ?: Int.MAX_VALUE) > (if (a.trainType != null) maxScheduledDepartureMinutes else maxArrivalMinutes)) continue
            val line = system.lineForArrival(a.lineID, station)
            if (selectedLineID != null && line?.id != selectedLineID) continue
            val item = lines.firstOrNull { it.id == line?.id }
            val key = item?.id ?: "-"
            val group = groups.firstOrNull { it.id == key } ?: ArrivalGroup(item, line != null && system.isTerminal(station, line)).also { groups += it }
            when (line?.let { system.side(a.destination, station, it) }) {
                MetroSide.left -> group.left += a
                MetroSide.right -> group.right += a
                null -> unknownSide[key] = unknownSide[key].orEmpty() + a
            }
        }
        // 找不到目的地的車：放到同路線還空著的那一側（兩側都有或都空就放左邊）
        for ((key, arrivals) in unknownSide) {
            val group = groups.first { it.id == key }
            if (group.right.isEmpty() && group.left.isNotEmpty()) group.right += arrivals else group.left += arrivals
        }
        // 路線依站碼順序；每側依分鐘數
        val sooner = Comparator<MetroArrival> { a, b -> if (a.isSooner(b, now)) -1 else if (b.isSooner(a, now)) 1 else 0 }
        for (group in groups) {
            if (group.isTerminal) {
                group.left += group.right
                group.right = emptyList()
            }
            group.left = group.left.sortedWith(sooner)
            group.right = group.right.sortedWith(sooner)
        }
        val order = lines.map { it.id }
        return groups.sortedBy { g -> order.indexOf(g.id).let { if (it < 0) 99 else it } }
    }

    /** 距離進站還有幾秒（無條件進位：剩 0.3 秒仍顯示 00:01，到了才顯示「進站」） */
    fun countdownSeconds(to: Instant, now: Instant): Int = max(0, ceil(to.timeIntervalSince(now)).toInt())

    /** 88 →「01:28」；0 →「進站」 */
    fun countdownText(seconds: Int): String = if (seconds <= 0) "進站" else "%02d:%02d".format(seconds / 60, seconds % 60)

    /** 「機場第二航廈站」→「機場第二航廈」（欄位較窄）；「台北車站」這類「車站」保留 */
    fun shortName(name: String): String = if (name.endsWith("站") && !name.endsWith("車站") && name.length > 2) name.dropLast(1) else name
}

/**
 * 捷運車站浮動卡片（像 YouBike 站點卡片）：切換旅程時間／票價、選擇目的地、進站動態。
 *
 * @param onClose 按右上角關閉（地圖上到各站的時間／票價會保留）
 */
@Composable
fun MetroStationSheet(station: MetroStation, system: MetroSystem, origin: MetroOriginModel, onClose: () -> Unit) {
    val settings = app.settings
    val lines = remember(station.id, system) { MetroStationSheet.stationLines(station, system) }
    var destination by remember { mutableStateOf<MetroStation?>(null) }
    var pickingDestination by remember { mutableStateOf(false) }

    /** 轉乘站點了某條路線的站碼：進站動態只顯示這條路線（null = 全部） */
    var selectedLineID by remember { mutableStateOf<String?>(null) }

    FloatingCard(Modifier.testTag("metro.card")) {
        Row(Modifier.heightIn(min = 30.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            LineBadges(lines, selectedLineID) { selectedLineID = it }
            Row(Modifier.weight(1f).padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                FittingText(station.placeName, TextStyles.title3.bold, colors.label, Modifier.weight(1f, fill = false))
                if (origin.tdxLoading) Spinner(size = 14)
            }
            CardCloseButton("metro.card.close", onClose)
        }
        // 內容不多時卡片依內容高度；選了目的地等內容變長時才可捲動
        Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // 進站動態放第一個：打開車站卡片最想知道的是下一班車
            LiveSection(station, system, lines, selectedLineID, settings.tdxConfigured, settings.trtcConfigured)

            SegmentedPicker(MetroValueMode.entries, origin.mode, { it.title }, { origin.mode = it }, Modifier.testTag("metro.valueMode"))

            if (origin.mode == MetroValueMode.fare && !origin.hasFares && !origin.tdxLoading) {
                DemoBanner(text = "${origin.fareUnavailableReason}。點此前往設定。", dismissesSheet = true)
            }

            Row(
                Modifier
                    .press { pickingDestination = true }
                    .testTag("metro.pickDestination")
                    .fillMaxWidth()
                    .background(theme.accent.copy(alpha = 0.1f), RoundedCornerShape(10.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("flag.checkered", 17, tint = theme.accent)
                Text(destination?.let { "目的地：${it.placeName}" } ?: "選擇目的地", Modifier.weight(1f), color = theme.accent, style = TextStyles.body)
                Symbol("chevron.right", 12, tint = theme.accent)
            }

            // 切換旅程時間／票價時不重新查詢
            val details = rememberDestinationDetails(station, destination, system, settings.tdxConfigured)
            destination?.let { if (origin.mode == MetroValueMode.time) JourneySection(station, it, system, origin, details) else FareSection(station, it, system, origin, details, settings.tdxConfigured) }
        }
    }
    if (pickingDestination) MetroStationPicker(system, exclude = station.placeName, onPick = { destination = it }, onDismiss = { pickingDestination = false })
}

/** 站碼；轉乘站可點選，只看那條路線的進站動態（再點一次取消） */
@Composable
private fun LineBadges(lines: List<MetroStationSheet.StationLine>, selected: String?, onSelect: (String?) -> Unit) {
    for (item in lines) {
        if (lines.size == 1) {
            LineCodeBadge(item.code, item.color)
            continue
        }
        val isSelected = selected == item.id
        val alpha by animateFloatAsState(if (selected != null && !isSelected) 0.3f else 1f, tween(150), label = "badge")
        val frame by animateFloatAsState(if (isSelected) 0.6f else 0f, tween(150), label = "frame")
        val outline = colors.label.copy(alpha = frame)
        Box(
            Modifier
                .press(label = if (isSelected) "顯示全部路線" else "只看${item.line.name}") { onSelect(if (isSelected) null else item.id) }
                .semantics { this.selected = isSelected }
                .heightIn(min = 34.dp),
            contentAlignment = Alignment.Center,
        ) {
            LineCodeBadge(
                item.code, item.color,
                Modifier.drawBehind {
                    // 選到的路線：牌子外圍 2 的框
                    val out = 2.dp.toPx()
                    drawRoundRect(outline, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), CornerRadius(6.dp.toPx()), Stroke(1.5.dp.toPx()))
                }.alpha(alpha),
            )
        }
    }
}

// MARK: - 旅程時間、票價

/** 選了目的地後查到的資料 */
private class DestinationDetails {
    var fares by mutableStateOf<List<MetroFare>>(emptyList())
    var tdxTravelMinutes by mutableStateOf<Int?>(null)

    /** 北捷 API 的旅程時間（臺北捷運路網內兩站） */
    var trtcTravelMinutes by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    var isLoading by mutableStateOf(false)
}

@Composable
private fun rememberDestinationDetails(station: MetroStation, destination: MetroStation?, system: MetroSystem, tdxConfigured: Boolean): DestinationDetails {
    val details = remember(destination) { DestinationDetails() }
    PageTask(destination, tdxConfigured) {
        if (destination == null || destination.name == station.name || !tdxConfigured) return@PageTask
        if (MetroFareTable.official(station, destination, system) != null) return@PageTask
        details.isLoading = true
        try {
            val result = MetroLiveService.fares(station, destination, system)
            if (result != null) {
                details.fares = result.fares
                details.tdxTravelMinutes = result.travelMinutes
            } else {
                details.error = "起訖站分屬不同營運單位（例如臺北捷運與機場捷運），需分段購票，請分別查詢。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            details.error = e.userMessage
        } finally {
            details.isLoading = false
        }
    }
    PageTask(destination) {
        if (destination == null || destination.name == station.name) return@PageTask
        details.trtcTravelMinutes = attempt { MetroLiveService.trtcTravelMinutes(station, destination, system) }
    }
    return details
}

/** 旅程時間（內建路網估算，有 TDX 時另顯示官方旅行時間） */
@Composable
private fun JourneySection(station: MetroStation, to: MetroStation, system: MetroSystem, origin: MetroOriginModel, details: DestinationDetails) {
    val journey = remember(station.id, to.id, system) { MetroRouter.journey(system, station, to) }
    if (journey == null) {
        Text("查無路線（兩站不在同一路網）", color = colors.secondaryLabel, style = TextStyles.footnote)
        return
    }
    Column(
        Modifier.fillMaxWidth().background(colors.secondaryBackground, RoundedCornerShape(12.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val minutes = details.trtcTravelMinutes ?: details.tdxTravelMinutes ?: origin.minutes(to) ?: journey.estimatedMinutes
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("約 $minutes 分鐘", Modifier.alignByBaseline(), color = colors.label, style = TextStyles.title3.bold)
            Text(
                if (details.trtcTravelMinutes != null) "（北捷旅程時間）" else if (details.tdxTravelMinutes != null || origin.hasOfficialMinutes(to)) "（TDX 旅行時間）" else "（依站數估算）",
                Modifier.alignByBaseline(), color = colors.secondaryLabel, style = TextStyles.caption,
            )
        }
        Text("經過 ${journey.totalStops} 站・轉乘 ${journey.transfers} 次", color = colors.secondaryLabel, style = TextStyles.subheadline)
        journey.legs.forEachIndexed { index, leg ->
            if (leg.transferBefore > 0) TransferLabel(if (index > 0) journey.legs[index - 1].to else station.placeName, leg.from, leg.transferBefore)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(6.dp, 44.dp).background(colorLine(leg.color), RoundedCornerShape(3.dp)))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(leg.lineName, color = colors.label, style = TextStyles.subheadline.semibold)
                    Text("${leg.from} → ${leg.to}（${leg.stops} 站）", color = colors.secondaryLabel, style = TextStyles.caption)
                }
            }
        }
        if (journey.transferAfter > 0) TransferLabel(journey.legs.lastOrNull()?.to ?: station.placeName, to.placeName, journey.transferAfter)
    }
}

@Composable
private fun TransferLabel(from: String, to: String, minutes: Double) = Row(
    Modifier.padding(start = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val time = "約 ${minutes.roundToInt()} 分鐘"
    Symbol(if (from == to) "arrow.triangle.swap" else "figure.walk", 12, tint = colors.orange)
    Text(if (from == to) "在 $from 轉乘（$time）" else "從 $from 步行到 $to（$time）", color = colors.orange, style = TextStyles.caption.paragraph)
}

/** 票價（臺北捷運用內建的官方票價表，其他用 TDX；未設定金鑰時輕軌、三鶯線以距離估算） */
@Composable
private fun FareSection(
    station: MetroStation, to: MetroStation, system: MetroSystem, origin: MetroOriginModel, details: DestinationDetails, tdxConfigured: Boolean,
) = Column(
    Modifier.background(colors.secondaryBackground, RoundedCornerShape(12.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val error = details.error
    val official = remember(station.id, to.id, system) { MetroFareTable.official(station, to, system) }
    when {
        to.name == station.name -> Text("步行就能到，不需要車資", color = colors.secondaryLabel, style = TextStyles.footnote)
        official != null -> {
            FareRow("全票", official.full)
            Divider()
            FareRow("優惠票", official.concession)
            Text(remember(station.id, to.id, system) { officialFareNote(station, to, system) }, color = colors.secondaryLabel, style = TextStyles.caption.paragraph)
        }
        !tdxConfigured -> {
            val estimate = origin.fare(to)
            val info = origin.destinations[to.placeName]
            if (estimate != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("約 \$${estimate.price}", Modifier.alignByBaseline(), color = colors.label, style = TextStyles.title3.bold.monospacedDigit)
                    Text(
                        "（成人單程，依路網距離 ${"%.1f".format(info?.distanceKm ?: 0.0)} 公里估算）", Modifier.alignByBaseline(),
                        color = colors.secondaryLabel, style = TextStyles.caption.paragraph,
                    )
                }
                DemoBanner(text = "精確票價（含各票種）需要 TDX 金鑰。點此前往設定。", dismissesSheet = true)
            } else {
                // 沒有估算票價時的原因說明
                val reason = if ("A" in info?.fareLines.orEmpty()) "機場捷運票價" else "票價查詢"
                DemoBanner(text = "${reason}需要 TDX 金鑰。點此前往設定。", dismissesSheet = true)
            }
        }
        details.isLoading -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() }
        error != null -> Text(error, color = colors.secondaryLabel, style = TextStyles.footnote.paragraph)
        details.fares.isEmpty() -> Text("查無票價資料", color = colors.secondaryLabel, style = TextStyles.footnote)
        else -> for (fare in details.fares) {
            FareRow(fare.label, fare.price)
            Divider()
        }
    }
}

@Composable
private fun FareRow(label: String, price: Int) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.weight(1f), color = colors.label, style = TextStyles.body)
    Text("\$$price", color = colors.label, style = TextStyles.headline.monospacedDigit)
}

/** 官方票價的說明。最快的走法有一段搭機場捷運時，票價表上的是全程搭臺北捷運的價錢，要講清楚 */
private fun officialFareNote(from: MetroStation, to: MetroStation, system: MetroSystem): String {
    val source = "優惠票適用敬老卡、愛心卡、愛心陪伴卡、臺北市與新北市兒童。票價來自臺北捷運公司，${MetroFareTable.shared?.effectiveText} 起適用。"
    val usesAirportLine = MetroRouter.journey(system, from, to)?.legs.orEmpty().any { it.lineID == "A" }
    return if (usesAirportLine) "這是全程搭臺北捷運的票價；最快的走法會搭機場捷運，票價另計。\n$source" else source
}

// MARK: - 進站動態（北捷 API；其他營運單位用 TDX）

@Composable
private fun LiveSection(
    station: MetroStation, system: MetroSystem, lines: List<MetroStationSheet.StationLine>, selectedLineID: String?, tdxConfigured: Boolean, trtcConfigured: Boolean,
) {
    var board by remember { mutableStateOf<List<MetroArrival>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var isLoaded by remember { mutableStateOf(false) }

    // 有沒有進站資料來源：臺北捷運的車站用北捷 API（不需 TDX 金鑰），其他車站需要 TDX 金鑰
    val isCovered = remember(station.id, system) { MetroLiveService.isCoveredByTRTC(station, system) }
    val usesTRTC = trtcConfigured && isCovered
    val hasSource = tdxConfigured || usesTRTC
    val isForeground = rememberIsForeground()
    PageTask(hasSource, isForeground) {
        if (!hasSource || !isForeground) return@PageTask
        var quickRetries = 0
        while (true) {
            try {
                board = MetroLiveService.stationBoard(station, system)
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage
            }
            isLoaded = true
            // 轉乘站某條路線一筆資料都沒有（多半是 TDX 一次查太多被擋），5 秒後先補查，最多 3 次
            // （北捷 API 一次回傳全路網，有快取，補查不會多打）
            val covered = board.mapNotNullTo(HashSet()) { system.lineForArrival(it.lineID, station)?.id }
            val isRetry = lines.any { it.id !in covered } && quickRetries < 3
            if (isRetry) quickRetries += 1
            // 北捷 API 精確到秒：10 秒更新一次，倒數到「進站」的車才不會停留太久（北捷資料也有 10 秒快取）
            delay(if (isRetry) 5_000 else if (usesTRTC) 10_000 else 30_000)
        }
    }

    val selected = lines.firstOrNull { it.id == selectedLineID }
    val groups = remember(board, selectedLineID, lines) { MetroStationSheet.arrivalGroups(board, lines, selectedLineID, station, system, Instant.now()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("進站動態", Modifier.alignByBaseline(), color = colors.label, style = TextStyles.headline)
            Row(Modifier.weight(1f).alignByBaseline()) {
                if (selected != null) Text(selected.line.name, color = selected.color, style = TextStyles.subheadline, maxLines = 1)
                else if (lines.size > 1) Text("點站碼只看單一路線", color = colors.secondaryLabel, style = TextStyles.caption, maxLines = 1)
            }
            if (hasSource && !isLoaded) Spinner(Modifier.align(Alignment.CenterVertically), 14)
        }
        val message = error
        when {
            // 臺北捷運的車站有兩種來源可以選，打開設定的首頁
            !hasSource && isCovered -> DemoBanner(text = "進站動態需要臺北捷運金鑰或 TDX 金鑰，點此前往設定。", destination = null, dismissesSheet = true)
            !hasSource -> DemoBanner(text = "進站動態需要 TDX 金鑰。點此前往設定。", dismissesSheet = true)
            message != null -> Text(message, color = colors.secondaryLabel, style = TextStyles.footnote.paragraph)
            isLoaded && groups.isEmpty() -> Text(
                if (board.isEmpty()) "目前沒有列車資訊" else "${MetroStationSheet.maxArrivalMinutes} 分鐘內沒有列車", color = colors.secondaryLabel, style = TextStyles.footnote,
            )
            else -> for (group in groups) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // 好幾條路線一起顯示時標出路線
                if (groups.size > 1 && group.line != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp, 4.dp).background(group.line.color, CircleShape))
                        Text(group.line.line.name, color = colors.secondaryLabel, style = TextStyles.caption.semibold)
                    }
                }
                // 不同方向分左右兩側；端點站只有一個方向，全部放左側
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ArrivalColumn(group.left, showsEmpty = !group.isTerminal)
                    ArrivalColumn(group.right, showsEmpty = !group.isTerminal)
                }
            }
        }
    }
}

@Composable
private fun RowScope.ArrivalColumn(arrivals: List<MetroArrival>, showsEmpty: Boolean) = Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (arrivals.isEmpty() && showsEmpty) {
        Box(Modifier.height(28.dp), contentAlignment = Alignment.Center) {
            Text("${MetroStationSheet.maxArrivalMinutes} 分內無車", color = colors.tertiaryLabel, style = TextStyles.caption)
        }
    }
    for (a in arrivals) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val type = a.trainType
            val arrival = a.arrival
            if (type != null && a.departure != null) {
                // 機場捷運：直接顯示開車時間與車種
                TimeCapsule(Fmt.time(a.departure), 52, colors.secondaryLabel)
                Column(Modifier.weight(1f, fill = false).semantics(mergeDescendants = true) {}) {
                    Text(type.title, color = if (type == MetroTrainType.express) Color(0.55f, 0.24f, 0.62f) else Color(0f, 0.45f, 0.75f), style = TextStyles.caption2.bold)
                    FittingText("往 ${MetroStationSheet.shortName(a.destination)}", TextStyles.subheadline, colors.label)
                }
            } else {
                if (arrival != null) {
                    // 北捷 API 精確到秒：每秒倒數
                    val now by rememberClock(1)
                    val seconds = MetroStationSheet.countdownSeconds(arrival, now)
                    TimeCapsule(MetroStationSheet.countdownText(seconds), 58, if (seconds <= 60) etaRed else colors.secondaryLabel)
                } else {
                    TimeCapsule(a.minutes?.let { if (it <= 0) "進站" else "$it 分" } ?: "--", 52, if ((a.minutes ?: 9) <= 1) etaRed else colors.secondaryLabel)
                }
                FittingText("往 ${a.destination}", TextStyles.subheadline, colors.label, Modifier.weight(1f, fill = false))
            }
            if (!a.isLive && type == null) {
                Symbol("calendar", 10, Modifier.semantics { contentDescription = "時刻表推算" }, tint = colors.secondaryLabel)
            }
        }
        // 車廂擁擠度：每節車廂一條
        a.cars?.takeIf { it.isNotEmpty() }?.let { MetroCrowdingBar(it) }
    }
}

/** 膠囊形外框裡的時間 */
@Composable
private fun TimeCapsule(text: String, width: Int, color: Color) = Box(
    Modifier.size(width.dp, 28.dp).border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center,
) { Text(text, color = colors.label, style = TextStyles.subheadline.semibold.monospacedDigit, maxLines = 1) }

// MARK: - 選擇目的地

@Composable
private fun MetroStationPicker(system: MetroSystem, exclude: String, onPick: (MetroStation) -> Unit, onDismiss: () -> Unit) =
    SearchableSheet("選擇目的地", "站名或站碼", "metro.station.search", onDismiss) { query, dismiss ->
        var isFirst = true
        for (line in system.lines) {
            // 路線上的車站（主線＋支線去重，依序），套用搜尋條件
            val stations = line.branches.flatten().distinct().mapNotNull { system.station(it) }
                .filter { it.placeName != exclude && (query.isEmpty() || query in it.placeName || it.code.contains(query, ignoreCase = true)) }
            if (stations.isEmpty()) continue
            val isFirstLine = isFirst
            isFirst = false
            item("line.${line.id}") { SheetSectionTitle(line.name, isFirstLine) }
            itemsIndexed(stations, key = { _, st -> "${line.id}.${st.id}" }, contentType = { _, _ -> "station" }) { i, st ->
                GroupedRow(isFirst = i == 0, isLast = i == stations.lastIndex, separatorStart = 16.dp + LineCodeBadge.textInset(st.code)) {
                    Row(
                        Modifier
                            .press {
                                onPick(st)
                                dismiss()
                            }
                            .testTag("metro.station.${st.code}")
                            .fillMaxWidth()
                            .height(groupedRowHeight)
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineCodeBadge(st.code, colorLine(line.colorOf(st.id)))
                        Text(st.placeName, color = theme.accent, style = TextStyles.body, maxLines = 1)
                    }
                }
            }
        }
    }

/** 站碼（「R10」），底色是路線色 */
@Composable
fun LineCodeBadge(code: String, color: Color, modifier: Modifier = Modifier) = Box(
    modifier.defaultMinSize(minWidth = 34.dp, minHeight = 22.dp).background(color, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp), contentAlignment = Alignment.Center,
) {
    // 很淺的線色（淡海輕軌的淺粉紅、環狀線黃）白字看不清楚，改用深色字
    Text(code, color = if (MetroMapStyle.isLight(color)) Color.Black.copy(alpha = 0.8f) else Color.White, style = TextStyles.fixed(11, FontWeight.Bold, 13), maxLines = 1)
}

object LineCodeBadge {
    /** 站碼的字離牌子左邊多遠（清單的分隔線從字的左邊開始） */
    fun textInset(code: String) = max(5f, (34 - MapText.width(code, MapFont(11f, 700))) / 2).dp
}

/** 車廂擁擠度：每節車廂一條橫條（1 號車在左），顏色表示擁擠程度。 */
@Composable
fun MetroCrowdingBar(levels: List<Int>) = Row(
    Modifier
        .widthIn(max = (levels.size * 22).dp)
        .fillMaxWidth()
        .clearAndSetSemantics { contentDescription = "車廂擁擠度：" + levels.mapIndexed { i, level -> "${i + 1} 號車${MetroCrowdingBar.title(level)}" }.joinToString("、") },
    horizontalArrangement = Arrangement.spacedBy(2.dp),
) {
    for (level in levels) Box(Modifier.weight(1f).height(6.dp).background(MetroCrowdingBar.color(level) ?: colors.secondaryLabel.copy(alpha = 0.18f), RoundedCornerShape(2.dp)))
}

object MetroCrowdingBar {
    /** 1 舒適（綠）、2 正常（黃）、3 略擠（紅）、4 擁擠（深紅）；沒有資料是 null（灰色） */
    fun color(level: Int): Color? = when (level) {
        1 -> Color(0.20f, 0.70f, 0.35f)
        2 -> Color(0.98f, 0.76f, 0.10f)
        3 -> Color(0.90f, 0.22f, 0.21f)
        4 -> Color(0.55f, 0.05f, 0.10f)
        else -> null
    }

    fun title(level: Int): String = when (level) {
        1 -> "舒適"
        2 -> "正常"
        3 -> "略擠"
        4 -> "擁擠"
        else -> "無資料"
    }
}
