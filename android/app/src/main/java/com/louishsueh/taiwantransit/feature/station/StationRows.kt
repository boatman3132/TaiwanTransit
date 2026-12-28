package com.louishsueh.taiwantransit.feature.station

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.FavoritesStore
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.departureText
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ETAPill
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant

// 站位、站牌列表共用的小元件（距離、路線列）。

@Composable
fun DistanceChip(meters: Double, modifier: Modifier = Modifier) = Text(
    Fmt.distance(meters),
    modifier.background(colors.tertiaryFill, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
    color = colors.secondaryLabel, style = TextStyles.caption2.medium, maxLines = 1,
)

/**
 * 站位上一條路線的列（到站時間、路線、方向、收藏）。
 *
 * @param companion 同站成對的主線／區間車（紅7 ↔ 紅7區）：收藏時一起加入、一起移除
 */
@Composable
fun StationStopRow(stop: StationRouteStop, state: ArrivalState?, companion: StationRouteStop? = null, hasSeparator: Boolean = false, modifier: Modifier = Modifier) {
    val router = app.router
    val favorites = app.favorites
    Row(
        // 下面的分隔線也算在這一列的高度裡
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (hasSeparator) 7.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).press { router.push(Destination.Route(stop.route, stop.stopID, stop.direction)) },
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ETAPill(state, marksUnsure = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stop.route.name, color = colors.label, style = TextStyles.headline)
                Text(
                    listOfNotNull(stop.headsign, state?.departureText(Instant.now())).joinToString("・"),
                    color = secondaryText, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val isFavorite = favorites.isInDefaultGroup(stop.route, stop.stopID)
        Box(
            Modifier
                .size(40.dp)
                .press { favorites.toggleInDefaultGroup(stop.entry, listOfNotNull(companion?.entry)) }
                .semantics { contentDescription = if (isFavorite) "取消收藏" else "加入最愛" },
            contentAlignment = Alignment.Center,
        ) { Symbol(if (isFavorite) "heart.fill" else "heart", 20, tint = if (isFavorite) etaRed else colors.gray3) }
    }
}

private val StationRouteStop.entry: FavoritesStore.Entry
    get() = FavoritesStore.Entry(route, stopID, stopName, direction, signLocation)
