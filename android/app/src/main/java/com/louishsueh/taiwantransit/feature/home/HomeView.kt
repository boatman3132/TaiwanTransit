package com.louishsueh.taiwantransit.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppMenu
import com.louishsueh.taiwantransit.ui.components.AppSheet
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.OnReturnToForeground
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlainTextField
import com.louishsueh.taiwantransit.ui.components.SheetDoneButton
import com.louishsueh.taiwantransit.ui.components.SheetHeader
import com.louishsueh.taiwantransit.ui.components.SheetSize
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.floatingSheetBackground
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.rememberScope
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.launch

/** 打開 App 後多久內允許依定位自動切換分頁（秒） */
private const val autoSelectWindow = 15.0

/** 回到背景超過這麼久再回來，視為重新打開 App（秒） */
private const val reopenAfter = 3 * 60.0

/** 首頁分頁：每個收藏群組一頁（一定至少有一個群組） */
@Composable
fun HomeView() {
    val environment = app
    val router = environment.router
    val settings = environment.settings
    val favorites = environment.favorites
    val reminders = environment.reminders
    val location = environment.location
    val scope = rememberScope()

    val model = remember { HomeViewModel() }
    /** 目前的分頁；還沒選（剛打開）時顯示第一個群組 */
    var selectedTab by remember { mutableStateOf<UUID?>(null) }
    var editingGroup by remember { mutableStateOf<FavoriteGroup?>(null) }
    var creatingGroup by remember { mutableStateOf(false) }
    var isEditingList by remember { mutableStateOf(false) }
    /** 離開 App 再回來的次數：每次回來都立刻重新查詢到站時間 */
    var foregroundCount by remember { mutableIntStateOf(0) }
    /** 依位置自動選群組的期限：打開 App 後這段時間內，定位更新了就重新判斷；使用者自己切換分頁就停止 */
    var autoSelectUntil by remember { mutableStateOf<Instant?>(null) }
    /** 代表站位置的快取（key：路線 ID#站牌 ID） */
    val mainStopLocations = remember { HashMap<String, GeoPoint>() }

    val groups = favorites.groups
    // 沒選過或選的群組不見了，就用第一個群組
    val currentTab = selectedTab?.takeIf { favorites.group(it) != null } ?: groups.firstOrNull()?.id

    /** 取每個群組的代表站（收藏最多路線的那站），切到離目前位置最近的群組。 */
    suspend fun autoSelectByLocation() {
        fun isAllowed() = autoSelectUntil?.let { Instant.now() < it } ?: false
        val here = location.location
        if (!isAllowed() || here == null) return
        val stops = favorites.groups.mapNotNull { group ->
            val items = favorites.items(group.id)
            val main = HomeGroupLocator.mainStop(items) ?: return@mapNotNull null
            val point = mainStopLocations["${main.route.id}#${main.stopID}"] ?: HomeGroupLocator.location(main, items)?.also {
                mainStopLocations["${main.route.id}#${main.stopID}"] = it
                favorites.setLocation(it, main)
            }
            point?.let { HomeGroupLocator.Stop(group.id, it) }
        }
        // 查站牌位置期間使用者可能已經自己切換分頁
        if (isAllowed()) HomeGroupLocator.nearestGroup(stops, here)?.let { selectedTab = it }
    }

    fun startAutoSelect() {
        autoSelectUntil = Instant.now().adding(autoSelectWindow)
        scope.launch { autoSelectByLocation() }
    }

    /** 使用者自己切換分頁後就不再自動切換 */
    fun choose(id: UUID) {
        if (id != currentTab) autoSelectUntil = null
        selectedTab = id
    }

    OnReturnToForeground { foregroundCount += 1 }
    PageTask(settings.refreshInterval, foregroundCount, rememberIsForeground()) {
        model.runRefreshLoop(settings.refreshInterval, { favorites.allItems }, reminders)
    }
    LaunchedEffect(Unit) {
        // 打開 App 時，有收藏就直接顯示第一個有站牌的群組（一開即看到站時間）；只在啟動時做一次
        selectedTab = (favorites.groups.firstOrNull { favorites.items(it.id).isNotEmpty() } ?: favorites.groups.firstOrNull())?.id
        // 再依目前位置，切到使用者可能正在等車的那個群組
        startAutoSelect()
    }
    val isForeground = rememberIsForeground()
    var backgroundedAt by remember { mutableStateOf<Instant?>(null) }
    LaunchedEffect(isForeground) {
        if (!isForeground) backgroundedAt = Instant.now()
        else {
            backgroundedAt?.let { if (Instant.now().timeIntervalSince(it) >= reopenAfter) startAutoSelect() }
            backgroundedAt = null
        }
    }
    LaunchedEffect(location.location) { autoSelectByLocation() }
    LaunchedEffect(currentTab) { isEditingList = false }

    Column(Modifier.fillMaxSize().background(colors.background)) {
        // 標題列
        Column(Modifier.fillMaxWidth().background(theme.gradient).padding(top = LocalPageInsets.current.top)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.press { router.showSideMenu = true }.size(36.dp).semantics { contentDescription = "選單" },
                    contentAlignment = Alignment.Center,
                ) { Symbol("line.3.horizontal", 22, weight = FontWeight.Medium, tint = Color.White) }
                // 搜尋公車路線在最下方的「公車」分頁
                Box(Modifier.weight(1f).height(38.dp).semantics { heading() }, contentAlignment = Alignment.Center) {
                    Text("搭車通", color = Color.White, style = TextStyles.fixed(18, FontWeight.SemiBold))
                }
                Box {
                    var showsMenu by remember { mutableStateOf(false) }
                    Box(
                        Modifier.press { showsMenu = true }.size(36.dp).semantics { contentDescription = "更多" }.testTag("home.more"),
                        contentAlignment = Alignment.Center,
                    ) { Symbol("ellipsis", 20, weight = FontWeight.Bold, tint = Color.White) }
                    AppMenu(showsMenu, { showsMenu = false }) {
                        MenuItem("新增收藏群組", "folder.badge.plus") { creatingGroup = true }
                        currentTab?.let { favorites.group(it) }?.let { g ->
                            MenuItem(if (isEditingList) "完成編輯" else "編輯「${g.name}」", "arrow.up.arrow.down") { isEditingList = !isEditingList }
                        }
                        MenuItem("重新整理", "arrow.clockwise") { scope.launch { model.refreshArrivals(favorites.allItems, reminders) } }
                        MenuItem("設定", "gearshape") { router.push(Destination.Settings) }
                    }
                }
            }
            HomeTabBar(
                currentTab, Modifier.padding(top = 12.dp),
                onSelect = { choose(it) }, onEdit = { editingGroup = it }, onAdd = { creatingGroup = true },
            )
        }

        // 各收藏群組排成一頁一頁，整體左右滑動就能切換分頁（和上方分頁列同步）
        val pager = rememberPagerState { groups.size }
        val index = groups.indexOfFirst { it.id == currentTab }
        LaunchedEffect(index, groups.size) {
            if (index >= 0 && index != pager.targetPage) pager.animateScrollToPage(index)
        }
        LaunchedEffect(pager) {
            // 手指滑到另一頁停下來時
            snapshotFlow { pager.settledPage }.collect { page ->
                if (!pager.isScrollInProgress) favorites.groups.getOrNull(page)?.let { if (selectedTab != null) choose(it.id) }
            }
        }
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { groups.getOrNull(it)?.id ?: it }) { page ->
            val group = groups.getOrNull(page) ?: return@HorizontalPager
            // 只有目前這頁跟著「編輯」狀態，旁邊預先載入的頁面維持一般模式
            FavoriteGroupListView(
                group.id, model.arrivals, isEditing = isEditingList && currentTab == group.id,
                countdown = model.countdown, lastUpdated = model.lastUpdated, error = model.arrivalsError,
            )
        }
    }

    editingGroup?.let { group -> GroupEditorSheet(group, onDismiss = { editingGroup = null }) }
    if (creatingGroup) GroupEditorSheet(null, onDismiss = { creatingGroup = false }) { choose(it.id) }
}

// MARK: - 分頁列

@Composable
private fun HomeTabBar(
    selected: UUID?, modifier: Modifier, onSelect: (UUID) -> Unit, onEdit: (FavoriteGroup) -> Unit, onAdd: () -> Unit,
) {
    val favorites = app.favorites
    val groups = favorites.groups
    val scroll = rememberScrollState()
    /** 每個分頁在列上的位置：切換時捲到畫面中間 */
    val centers = remember { mutableStateMapOf<UUID, Int>() }
    LaunchedEffect(selected) {
        val center = centers[selected ?: return@LaunchedEffect] ?: return@LaunchedEffect
        scroll.animateScrollTo((center - scroll.viewportSize / 2).coerceIn(0, scroll.maxValue))
    }
    Row(
        modifier.fillMaxWidth().height(40.dp).horizontalScroll(scroll).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (group in groups) {
            val isSelected = selected == group.id
            var showsMenu by remember(group.id) { mutableStateOf(false) }
            Box(Modifier.onGloballyPositioned { centers[group.id] = (it.positionInParent().x + it.size.width / 2).toInt() }) {
                TabLabel(
                    if (isSelected) "${group.title} ▾" else group.title, isSelected,
                    Modifier.press { if (isSelected) showsMenu = true else onSelect(group.id) },
                )
                AppMenu(showsMenu, { showsMenu = false }) {
                    MenuItem("重新命名", "pencil") { onEdit(group) }
                    MenuItem("新增群組", "plus") { onAdd() }
                    if (groups.size > 1) MenuItem("刪除群組", "trash", isDestructive = true) {
                        // 刪掉目前的群組後，改顯示旁邊的群組
                        val i = groups.indexOf(group)
                        (groups.getOrNull(i + 1) ?: groups.getOrNull(i - 1))?.let { onSelect(it.id) }
                        favorites.deleteGroup(group.id)
                    }
                }
            }
        }
        Box(Modifier.press(onClick = onAdd).padding(bottom = 8.dp).semantics { contentDescription = "新增群組" }) {
            Symbol("plus", 14, weight = FontWeight.SemiBold, tint = Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun TabLabel(title: String, isSelected: Boolean, modifier: Modifier) = Column(
    modifier, verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(
        title, color = if (isSelected) theme.highlight else Color.White.copy(alpha = 0.72f),
        style = TextStyles.fixed(16, if (isSelected) FontWeight.SemiBold else FontWeight.Normal, 19), maxLines = 1,
    )
    Box(Modifier.size(26.dp, 3.dp).background(if (isSelected) theme.highlight else Color.Transparent, CircleShape))
}

// MARK: - 群組編輯

private val emojiOptions = listOf("", "🏠", "🏢", "🏫", "❤️", "⭐️", "🌙", "🛒", "🏥", "🚉")

@Composable
fun GroupEditorSheet(group: FavoriteGroup?, onDismiss: () -> Unit, onCreate: (FavoriteGroup) -> Unit = {}) {
    val favorites = app.favorites
    AppSheet(onDismiss, background = floatingSheetBackground, showsHandle = false, size = SheetSize.Medium()) {
        val dismiss = LocalDismiss.current
        var name by remember { mutableStateOf(group?.name ?: "") }
        var emoji by remember { mutableStateOf(group?.emoji ?: "") }
        Column {
            SheetHeader(
                if (group == null) "新增群組" else "編輯群組",
                leading = { SheetDoneButton("取消", isBold = false, onClick = dismiss) },
                trailing = {
                    SheetDoneButton {
                        if (group != null) favorites.rename(group.id, name, emoji) else onCreate(favorites.addGroup(name, emoji))
                        dismiss()
                    }
                },
            )
            Form(LocalPageInsets.current) {
                FormSection("群組名稱", isFirst = true) {
                    row { PlainTextField(name, { name = it }, "例如：上班", Modifier.weight(1f).testTag("group.name")) }
                }
                FormSection("圖示") {
                    row(padding = PaddingValues(horizontal = 16.dp, vertical = 15.dp)) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (e in emojiOptions) {
                                Box(
                                    Modifier
                                        .press { emoji = e }
                                        .size(44.dp)
                                        .background(if (emoji == e) theme.accent.copy(alpha = 0.2f) else colors.secondaryBackground, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center,
                                ) { Text(e.ifEmpty { "無" }, color = colors.label, style = if (e.isEmpty()) TextStyles.footnote else TextStyles.title2) }
                            }
                        }
                    }
            }
            }
        }
    }
}
