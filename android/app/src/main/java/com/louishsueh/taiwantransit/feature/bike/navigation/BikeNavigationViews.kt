package com.louishsueh.taiwantransit.feature.bike.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.feature.bike.BikeMapNavigation
import com.louishsueh.taiwantransit.feature.bike.BikeMarker
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppConfirmation
import com.louishsueh.taiwantransit.ui.components.BorderedButton
import com.louishsueh.taiwantransit.ui.components.CardCloseButton
import com.louishsueh.taiwantransit.ui.components.FloatingCard
import com.louishsueh.taiwantransit.ui.components.DialogButton
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.ProminentButton
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.blocksTouches
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberClock
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.adding
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

val TravelMode.icon: String get() = if (this == TravelMode.ride) "bicycle" else "figure.walk"
val TravelMode.verb: String get() = if (this == TravelMode.ride) "騎車" else "步行"
val TravelMode.color: Color get() = if (this == TravelMode.ride) BikeMapNavigation.rideColor else BikeMapNavigation.walkColor

/** 導航指示對應的圖示（依文字裡的關鍵字判斷） */
object ManeuverIcon {
    fun name(instruction: String): String {
        fun has(vararg words: String) = words.any { instruction.contains(it, ignoreCase = true) }
        return when {
            instruction.startsWith("抵達") -> "flag.checkered"
            has("迴轉", "回轉", "u-turn") -> "arrow.uturn.left"
            has("稍向左", "稍左", "靠左", "slight left", "keep left") -> "arrow.up.left"
            has("稍向右", "稍右", "靠右", "slight right", "keep right") -> "arrow.up.right"
            has("左轉", "向左", "left") -> "arrow.turn.up.left"
            has("右轉", "向右", "right") -> "arrow.turn.up.right"
            has("階梯", "樓梯", "stairs") -> "figure.stairs"
            else -> "arrow.up"
        }
    }
}

private fun minutesText(seconds: Double): String = "${max(1, (seconds / 60).roundToInt())} 分"

/** 幾點會到（每分鐘重新算） */
@Composable
private fun arrivalText(seconds: Double): String {
    val now by rememberClock(60)
    return "約 ${Fmt.time(now.adding(seconds))} 抵達"
}

/** 選了目的地後的卡片：規劃中 → 三段行程與「開始導航」 */
@Composable
fun BikeTripCard(navigator: BikeNavigator, onStart: () -> Unit, onOverview: () -> Unit, onRetry: () -> Unit, onClose: () -> Unit) = FloatingCard(Modifier.testTag("bike.trip")) {
    val destination = navigator.destination
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(destination?.name.orEmpty(), color = colors.label, style = TextStyles.headline.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!destination?.address.isNullOrEmpty()) {
                Text(destination?.address.orEmpty(), color = colors.secondaryLabel, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        CardCloseButton("bike.trip.close", onClose)
    }

    when (navigator.phase) {
        BikeNavigator.Phase.planning -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner()
            Text(
                if (navigator.destinationStation == null) "正在找最近的 YouBike 站、規劃路線…" else "正在規劃步行路線…",
                color = colors.secondaryLabel, style = TextStyles.subheadline,
            )
        }
        BikeNavigator.Phase.failed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Symbol("exclamationmark.triangle", 15, tint = colors.secondaryLabel)
            Text(navigator.error ?: "無法規劃路線", Modifier.weight(1f), color = colors.secondaryLabel, style = TextStyles.subheadline.paragraph)
            TextButton("重試", style = TextStyles.subheadline.semibold, onClick = onRetry)
        }
        else -> navigator.plan?.let { TripSummary(navigator, it, onStart, onOverview) }
    }
}

@Composable
private fun TripSummary(navigator: BikeNavigator, plan: BikeTripPlan, onStart: () -> Unit, onOverview: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(minutesText(plan.duration), Modifier.alignByBaseline(), color = colors.label, style = TextStyles.fixed(26, FontWeight.SemiBold, 31).monospacedDigit)
        Text(
            "${Fmt.distance(plan.distance)}・${arrivalText(plan.duration)}", Modifier.alignByBaseline().weight(1f), color = colors.secondaryLabel, style = TextStyles.subheadline,
        )
        if (navigator.isConfirming) Spinner(Modifier.align(Alignment.CenterVertically), size = 14, description = "正在更新車輛數")
    }
    navigator.notice?.let { Text(it, color = colors.orange, style = TextStyles.footnote.paragraph) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (leg in plan.legs) TripLegRow(leg, plan.destination.name)
    }
    plan.walkInstead?.let { walk ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("直接走路約 ${minutesText(walk.duration)}，比騎車快", Modifier.weight(1f), color = colors.secondaryLabel, style = TextStyles.footnote.paragraph)
            TextButton("改成走路", Modifier.testTag("bike.trip.walk"), style = TextStyles.footnote.semibold) { navigator.walkInstead() }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BorderedButton("看全程", "map", Modifier.height(40.dp).testTag("bike.trip.overview"), small = true, onClick = onOverview)
        ProminentButton("開始導航", "location.north.fill", Modifier.weight(1f).height(40.dp).testTag("bike.trip.start"), small = true, onClick = onStart)
    }
}

/** 行程的一段：步行／騎車、時間、到哪裡、站點目前的數量 */
@Composable
private fun TripLegRow(leg: BikeTripLeg, destination: String) {
    val title = when (val kind = leg.kind) {
        is BikeTripLeg.Kind.WalkToBike -> "借車：${kind.station.name}"
        is BikeTripLeg.Kind.Ride -> "還車：${kind.to.name}"
        BikeTripLeg.Kind.WalkToDestination -> destination
    }
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).background(leg.route.mode.color, CircleShape), contentAlignment = Alignment.Center) {
            Symbol(leg.route.mode.icon, 14, weight = FontWeight.SemiBold, tint = Color.White)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, color = colors.label, style = TextStyles.subheadline.medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${leg.route.mode.verb} ${minutesText(leg.route.duration)}・${Fmt.distance(leg.route.length)}",
                color = colors.secondaryLabel, style = TextStyles.caption,
            )
        }
        StationCount(leg)
    }
}

/** 借車站「可借 N」、還車站「空位 N」 */
@Composable
private fun StationCount(leg: BikeTripLeg, modifier: Modifier = Modifier) {
    val (text, color) = when (val kind = leg.kind) {
        is BikeTripLeg.Kind.WalkToBike -> "可借 ${kind.station.availableBikes}" to BikeMarker.color(kind.station.availableBikes, kind.station.isActive, colors.isDark)
        is BikeTripLeg.Kind.Ride ->
            "空位 ${kind.to.emptyDocks}" to if (kind.to.emptyDocks <= 3) BikeMarker.dockColor(kind.to.emptyDocks, kind.to.isActive, colors.isDark) else colors.label
        BikeTripLeg.Kind.WalkToDestination -> return
    }
    Text(text, modifier, color = color, style = TextStyles.subheadline.semibold.monospacedDigit)
}

/** 導航中畫面上方的指示：還有多遠、要做什麼 */
@Composable
fun BikeGuidanceBanner(navigator: BikeNavigator, modifier: Modifier = Modifier) {
    val leg = navigator.leg ?: return
    val next = navigator.nextStep ?: return
    val status = when {
        navigator.isReplanning -> "正在重新規劃路線…"
        navigator.isSignalWeak -> "定位訊號不夠準確，走到空曠處會自動恢復"
        else -> navigator.notice
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(leg.route.mode.color, RoundedCornerShape(18.dp), SoftShadow(10.dp, 3.dp, 0.2f))
            .blocksTouches()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.testTag("bike.nav.step").semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(42.dp), contentAlignment = Alignment.Center) {
                Symbol(ManeuverIcon.name(next.instruction), 30, weight = FontWeight.Bold, tint = Color.White)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(Fmt.distance(round(next.distance / 10) * 10), color = Color.White, style = TextStyles.fixed(28, FontWeight.Bold, 34).monospacedDigit)
                Text(next.instruction, color = Color.White, style = TextStyles.headline.paragraph, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (status != null) {
            Row(Modifier.testTag("bike.nav.notice"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (navigator.isReplanning) Spinner(size = 14, color = Color.White)
                Text(status, color = Color.White, style = TextStyles.footnote.medium.paragraph)
            }
        }
    }
}

/**
 * 導航中畫面下方的卡片：目前這段、剩餘時間與操作
 *
 * @param isOverview 地圖正在顯示全程（不是跟著使用者）
 */
@Composable
fun BikeGuidanceCard(navigator: BikeNavigator, isOverview: Boolean, onToggleOverview: () -> Unit, onEnd: () -> Unit) {
    val plan = navigator.plan ?: return
    val leg = navigator.leg ?: return
    var confirmsEnd by remember { mutableStateOf(false) }
    Box {
        FloatingCard(Modifier.testTag("bike.nav")) {
            TripProgress(plan, navigator.legIndex)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(legTitle(navigator, leg, plan), Modifier.weight(1f).alignByBaseline(), color = colors.label, style = TextStyles.headline.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!navigator.isAtBorrowStation) StationCount(leg, Modifier.alignByBaseline())
            }
            Text(
                "剩 ${minutesText(navigator.remainingTime)}・${Fmt.distance(navigator.remainingDistance)}・${arrivalText(navigator.remainingTime)}",
                Modifier.testTag("bike.nav.remaining"), color = colors.secondaryLabel, style = TextStyles.subheadline.monospacedDigit,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Control("結束", "xmark", "end", tint = etaRed) { confirmsEnd = true }
                Control(if (isOverview) "跟隨" else "全程", if (isOverview) "location.north.fill" else "map", "overview", onClick = onToggleOverview)
                Control(if (navigator.isMuted) "靜音中" else "語音", if (navigator.isMuted) "speaker.slash.fill" else "speaker.wave.2.fill", "mute") {
                    navigator.isMuted = !navigator.isMuted
                }
                if (leg.station != null) {
                    val isRiding = leg.kind is BikeTripLeg.Kind.Ride && !navigator.isAtBorrowStation
                    Control(if (isRiding) "沒位換站" else "沒車換站", "arrow.triangle.2.circlepath", "switch", enabled = !navigator.isReplanning) { navigator.switchStation() }
                }
                doneTitle(navigator, leg)?.let { Control(it, "checkmark", "done", tint = leg.route.mode.color) { navigator.advance() } }
            }
        }
        AppConfirmation(confirmsEnd, "要結束導航嗎？", listOf(DialogButton("結束導航", DialogButton.Style.destructive, action = onEnd)), onDismiss = { confirmsEnd = false })
    }
}

private fun legTitle(navigator: BikeNavigator, leg: BikeTripLeg, plan: BikeTripPlan): String = when (val kind = leg.kind) {
    is BikeTripLeg.Kind.WalkToBike -> "步行到「${kind.station.name}」借車"
    is BikeTripLeg.Kind.Ride -> if (navigator.isAtBorrowStation) "在「${kind.from.name}」借車後出發" else "騎到「${kind.to.name}」還車"
    BikeTripLeg.Kind.WalkToDestination -> "步行到「${plan.destination.name}」"
}

private fun doneTitle(navigator: BikeNavigator, leg: BikeTripLeg): String? = when (leg.kind) {
    is BikeTripLeg.Kind.WalkToBike -> "已借到車"
    is BikeTripLeg.Kind.Ride -> if (navigator.isAtBorrowStation) null else "已還車"
    BikeTripLeg.Kind.WalkToDestination -> "已抵達"
}

/** 步行 → 騎車 → 步行，目前這段用顏色標出 */
@Composable
private fun TripProgress(plan: BikeTripPlan, current: Int) = Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    plan.legs.forEachIndexed { i, leg ->
        val color = if (i == current) leg.route.mode.color else colors.tertiaryLabel
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(if (i < current) "checkmark" else leg.route.mode.icon, 12, weight = FontWeight.Bold, tint = color)
            Box(Modifier.weight(1f).height(4.dp).background(color, CircleShape))
        }
    }
}

@Composable
private fun RowScope.Control(title: String, icon: String, tag: String, tint: Color = colors.label, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) tint else colors.tertiaryLabel
    Column(
        Modifier
            .weight(1f)
            .press(enabled, onClick = onClick)
            .heightIn(min = 50.dp)
            .background(colors.secondaryBackground, RoundedCornerShape(12.dp))
            .testTag("bike.nav.$tag"),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(20.dp), contentAlignment = Alignment.Center) { Symbol(icon, 17, weight = FontWeight.SemiBold, tint = color) }
        FittingText(title, TextStyles.caption2.medium, color = color, minScale = 0.8f)
    }
}

/** 抵達目的地 */
@Composable
fun BikeArrivedCard(name: String, onDone: () -> Unit) = FloatingCard {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol("flag.checkered", 22, tint = theme.accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("已抵達", color = colors.label, style = TextStyles.headline)
            Text(name, color = colors.secondaryLabel, style = TextStyles.subheadline.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        ProminentButton("完成", modifier = Modifier.testTag("bike.nav.finish"), small = true, onClick = onDone)
    }
}
