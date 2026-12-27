package com.louishsueh.taiwantransit.feature.home

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.departureText
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.ContextMenuRow
import com.louishsueh.taiwantransit.ui.components.ETAPill
import com.louishsueh.taiwantransit.ui.components.EditableRows
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.FootnoteText
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.ProminentButton
import com.louishsueh.taiwantransit.ui.components.RefreshFooter
import com.louishsueh.taiwantransit.ui.components.Separator
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberClock
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import java.time.Instant
import java.util.UUID

/** 首頁收藏群組（最愛、回家…）。 */
@Composable
fun FavoriteGroupListView(
    groupID: UUID, arrivals: Map<ArrivalKey, ArrivalState>, isEditing: Boolean,
    countdown: Int, lastUpdated: Instant?, error: String?,
) {
    val favorites = app.favorites
    val router = app.router
    val bottom = LocalPageInsets.current.bottom
    /** 已按「顯示全部」展開的站（站名） */
    var expandedStops by remember { mutableStateOf(emptySet<String>()) }

    val manual = favorites.items(groupID)
    if (manual.isEmpty()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 40.dp, bottom = bottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EmptyStateView(
                "heart.text.square", "還沒有收藏站牌",
                "在路線頁點選站牌，或在附近站牌按 ♡，就能把常搭的公車加到這裡，打開 App 就能看到到站時間。",
            )
            ProminentButton("搜尋公車路線", symbol = "magnifyingglass", Modifier.padding(top = 8.dp), onClick = { router.openSearch() })
        }
        return
    }
    // 收了好幾個站：每站分開列，各站只先顯示最快到站的幾班（編輯時照自訂順序）
    val sections = HomeViewModel.stopSections(manual, if (isEditing) emptyMap() else arrivals)
    if (isEditing) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottom)) {
            if (error != null) FootnoteText(error, Modifier.padding(horizontal = 16.dp, vertical = 15.dp), colors.rowSecondary)
            if (sections.size > 1) StopOrderEditor(groupID, sections, arrivals)
            else {
                HomeGroupLocator.mainStop(manual)?.stopName?.let { StopHeader(it, Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) }
                EditableRows(
                    manual, key = { it.id },
                    onMove = { from, to -> favorites.move(groupID, setOf(from), to) },
                    onDelete = { favorites.remove(it) },
                    separatorStart = 32.dp,
                ) { item, _ -> FavoriteRow(item, arrivals[item.key], showsStopName = false, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            }
            RefreshFooter(countdown, lastUpdated, modifier = Modifier.padding(vertical = 15.dp))
        }
        return
    }

    fun open(item: FavoriteItem) = router.push(Destination.Route(item.route, item.stopID, item.direction))

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
        if (error != null) item(key = "error") { FootnoteText(error, Modifier.padding(horizontal = 16.dp, vertical = 15.dp).animateItem(), colors.rowSecondary) }
        if (sections.size > 1) {
            sections.forEach { section ->
                val limit = HomeViewModel.collapsedCount
                val expanded = section.stopName in expandedStops
                val hidden = section.items.size - limit
                item(key = "header-${section.stopName}") {
                    StopHeader(section.stopName, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 3.dp).animateItem())
                }
                val shown = if (expanded) section.items else section.items.take(limit)
                shown.forEachIndexed { i, item ->
                    item(key = item.id) { Row(item, arrivals[item.key], i < shown.lastIndex, Modifier.animateItem(), onClick = { open(item) }) { favorites.remove(item) } }
                }
                if (hidden > 0) item(key = "more-${section.stopName}") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .press(label = section.stopName) {
                                expandedStops = if (expanded) expandedStops - section.stopName else expandedStops + section.stopName
                            }
                            .heightIn(min = 24.dp)
                            .animateItem(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Symbol(if (expanded) "chevron.up" else "chevron.down", 15, tint = theme.accent) }
                        Text(if (expanded) "收合" else "顯示全部（還有 $hidden 班）", color = theme.accent, style = TextStyles.caption.medium)
                    }
                }
            }
        } else {
            // 同一群組幾乎都是同一站的不同路線：站名只在最上面顯示一次，列表重點放在路線
            sections.first().let { section ->
                item(key = "header") { StopHeader(section.stopName, Modifier.padding(horizontal = 16.dp, vertical = 15.dp)) }
                section.items.forEachIndexed { i, item ->
                    item(key = item.id) { Row(item, arrivals[item.key], i < section.items.lastIndex, Modifier.animateItem(), onClick = { open(item) }) { favorites.remove(item) } }
                }
            }
        }
        item(key = "footer") { RefreshFooter(countdown, lastUpdated, modifier = Modifier.padding(vertical = 15.dp)) }
    }
}

/** 多站群組的編輯畫面：上方拖曳調整站的上下順序，下方各站的路線可以刪除 */
@Composable
private fun StopOrderEditor(groupID: UUID, sections: List<HomeViewModel.StopSection>, arrivals: Map<ArrivalKey, ArrivalState>) {
    val favorites = app.favorites
    FootnoteText("拖曳右側 ≡ 調整站牌的上下順序", Modifier.padding(horizontal = 16.dp, vertical = 15.dp), colors.rowSecondary)
    EditableRows(
        sections, key = { it.stopName }, onMove = { from, to -> favorites.moveStops(groupID, setOf(from), to) }, separatorStart = 45.dp,
    ) { section, _ ->
        Row(
            Modifier.padding(start = 16.dp, top = 19.33.dp, bottom = 19.33.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("mappin.and.ellipse", 17, tint = secondaryText)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(section.stopName, color = colors.label, style = TextStyles.body.semibold)
                Text(
                    section.items.joinToString("、") { it.route.name }, color = secondaryText,
                    style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    FootnoteText("移除路線", Modifier.padding(start = 16.dp, end = 16.dp, top = 27.dp, bottom = 15.dp), colors.rowSecondary)
    for (section in sections) {
        StopHeader(section.stopName, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 3.dp))
        EditableRows(section.items, key = { it.id }, onDelete = { favorites.remove(it) }, separatorStart = 32.dp, separatesLast = true) { item, _ ->
            FavoriteRow(item, arrivals[item.key], showsStopName = false, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/** 圖示比文字高，但不把列撐高 */
@Composable
private fun StopHeader(name: String, modifier: Modifier = Modifier) = Row(
    modifier.semantics(mergeDescendants = true) { heading() },
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(24.dp, 18.dp), contentAlignment = Alignment.Center) {
        Symbol("mappin.and.ellipse", 19, Modifier.wrapContentSize(unbounded = true), weight = FontWeight.SemiBold, tint = colors.secondaryLabel)
    }
    Text(name, color = colors.secondaryLabel, style = TextStyles.subheadline.semibold)
}

/** 首頁左右滑動是切換分頁，所以單列不做滑動刪除：改用長按選單，或「編輯」模式的刪除鈕 */
@Composable
private fun Row(
    item: FavoriteItem, state: ArrivalState?, showsSeparator: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit, onRemove: () -> Unit,
) = Box(modifier) {
    ContextMenuRow(onClick, menu = { MenuItem("移除", "trash", isDestructive = true, onClick = onRemove) }) {
        FavoriteRow(item, state, showsStopName = false, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
    }
    // 對齊膠囊裡的文字，不佔高度
    if (showsSeparator) Separator(Modifier.align(Alignment.BottomStart).padding(start = 32.dp, end = 16.dp))
}

/** `showsStopName`：這筆的站和群組代表站不同時才顯示站名 */
@Composable
fun FavoriteRow(
    item: FavoriteItem, state: ArrivalState?, showsStopName: Boolean, modifier: Modifier = Modifier,
) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
    ETAPill(state)
    Column(Modifier.weight(1f).animateContentSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(item.route.name, color = colors.label, style = TextStyles.title3.bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val now by rememberClock(10)
        val departure = state?.departureText(now)
        Row {
            val color = colors.rowSecondary
            Text(
                item.headsign + if (showsStopName) " ・${item.stopName}" else "", Modifier.weight(1f, fill = false),
                color = color, style = TextStyles.subheadline, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (departure != null) Text(" ・$departure", color = color, style = TextStyles.subheadline, maxLines = 1, textAlign = TextAlign.Start)
        }
    }
}
