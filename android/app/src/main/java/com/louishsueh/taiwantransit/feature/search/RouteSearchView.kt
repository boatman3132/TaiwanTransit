package com.louishsueh.taiwantransit.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.provider.tdx.TDXRouteIndex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageAppearance
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.Separator
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString

/** 最近查詢的路線（最多 12 條，新的在前） */
object RecentRoutes {
    private const val key = "search.recentRoutes"
    private const val limit = 12

    fun load(): List<BusRoute> =
        AppGroup.appDefaults.string(key)?.let { attempt { TransitJson.decodeFromString<List<BusRoute>>(it) } } ?: emptyList()

    fun adding(route: BusRoute): List<BusRoute> =
        (listOf(route) + load().filter { it.id != route.id }).take(limit).also { AppGroup.appDefaults.set(key, TransitJson.encodeToString(it)) }

    fun clear() = AppGroup.appDefaults.remove(key)
}

/** 路線搜尋（最下方「公車」分頁的根畫面；自訂數字鍵盤，含紅、藍、綠等路線前綴）。 */
@Composable
fun RouteSearchView() {
    val environment = app
    val router = environment.router
    val settings = environment.settings
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }

    var field by remember { mutableStateOf(TextFieldValue()) }
    val query = field.text
    var results by remember { mutableStateOf<List<BusRoute>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempts by remember { mutableIntStateOf(0) }
    var useSystemKeyboard by remember { mutableStateOf(false) }
    /** 查詢文字目前是全選狀態（從別的畫面返回時）：下一次輸入直接取代整串 */
    var isAllSelected by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(RecentRoutes.load()) }

    fun setQuery(text: String) {
        field = TextFieldValue(text, TextRange(text.length))
    }

    // 從路線頁、其他分頁返回：全選原本的文字，直接輸入就會蓋掉
    PageAppearance(onAppear = {
        isAllSelected = query.isNotEmpty()
        if (useSystemKeyboard && isAllSelected) {
            // 文字鍵盤：叫出鍵盤並全選
            field = field.copy(selection = TextRange(0, query.length))
            isAllSelected = false
            attempt { focus.requestFocus() }
        }
    })
    PageTask(query, attempts) {
        val q = query.trim()
        if (q.isEmpty()) {
            results = emptyList()
            error = null
            return@PageTask
        }
        delay(250)
        isSearching = true
        try {
            // 有主線時不另外列出區間車（紅7區併在紅7 裡，點進去兩者都看得到）
            results = ShortTurnRoutes.collapse(BusProviders.default.searchRoutes(q))
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        } finally {
            isSearching = false
        }
    }
    PageTask(settings.tdxConfigured) {
        // 先在背景下載勾選縣市的路線清單（已下載過就直接讀本機），打字搜尋時不必等網路
        if (settings.tdxConfigured) TDXRouteIndex.shared.prepare(settings.tdxCities)
    }

    fun open(route: BusRoute) {
        recent = RecentRoutes.adding(route)
        router.push(Destination.Route(route))
    }

    Column(Modifier.fillMaxSize().background(colors.background)) {
        // 搜尋列
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(theme.gradient)
                    .padding(top = LocalPageInsets.current.top)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .height(40.dp)
                    .background(Color.White.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val style = TextStyles.fixed(17)
                Symbol("magnifyingglass", 17, tint = Color.White.copy(alpha = 0.8f))
                if (useSystemKeyboard) {
                    BasicTextField(
                        field, { field = it },
                        Modifier.weight(1f).focusRequester(focus).testTag("search.field"),
                        textStyle = style.copy(color = Color.White),
                        singleLine = true,
                        // 游標用白色，否則與標題列漸層同色看不到
                        cursorBrush = SolidColor(Color.White),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Search,
                        ),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        decorationBox = { content ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) Text("輸入路線名稱", color = Color.White.copy(alpha = 0.7f), style = style)
                                content()
                            }
                        },
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                } else {
                    // 自訂路線鍵盤不會叫出系統游標，自己畫一個閃爍的游標
                    Row(
                        Modifier
                            .weight(1f)
                            // 點一下取消全選，接著原本的文字繼續輸入
                            .clickable(remember { MutableInteractionSource() }, null) { isAllSelected = false },
                        horizontalArrangement = Arrangement.spacedBy(1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (query.isNotEmpty()) Text(
                            query,
                            Modifier
                                .drawBehind {
                                    if (isAllSelected) drawRoundRect(
                                        Color.White.copy(alpha = 0.4f), Offset(-2.dp.toPx(), 0f),
                                        Size(size.width + 4.dp.toPx(), size.height), CornerRadius(3.dp.toPx()),
                                    )
                                }
                                .testTag("search.query")
                                .semantics { stateDescription = if (isAllSelected) "已全選" else "" },
                            color = Color.White, style = style, maxLines = 1,
                        )
                        if (!isAllSelected) BlinkingCaret(query)
                        if (query.isEmpty()) Text("輸入路線名稱", Modifier.testTag("search.query"), color = Color.White.copy(alpha = 0.7f), style = style)
                    }
                }
                if (query.isNotEmpty()) Box(
                    Modifier.press {
                        setQuery("")
                        isAllSelected = false
                    }.semantics { contentDescription = "清除" },
                ) { Symbol("xmark.circle.fill", 17, tint = Color.White.copy(alpha = 0.8f)) }
            }
        }

        Box(Modifier.weight(1f)) {
            ResultsList(
                query, results, recent, isSearching, error,
                onRetry = { attempts += 1 },
                onClearRecent = {
                    RecentRoutes.clear()
                    recent = emptyList()
                },
                onOpen = { open(it) },
            )
        }

        if (useSystemKeyboard) {
            // 緊貼在文字鍵盤上方，切回數字（路線）鍵盤不必伸手到右上角
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.secondaryBackground)
                    .padding(bottom = LocalPageInsets.current.bottom)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Key(
                    KeyStyle.function, "切換為路線鍵盤", Modifier.weight(1f).testTag("key.numberPad"), symbol = "number", text = "數字鍵盤",
                ) {
                    focusManager.clearFocus()
                    useSystemKeyboard = false
                }
            }
        } else {
            RouteKeypad(
                query, isAllSelected,
                onChange = {
                    setQuery(it)
                    isAllSelected = false
                },
                onNearby = { router.push(Destination.NearbyMap) },
                onSystemKeyboard = { useSystemKeyboard = true },
            )
        }
    }
}

@Composable
private fun ResultsList(
    query: String, results: List<BusRoute>, recent: List<BusRoute>, isSearching: Boolean, error: String?,
    onRetry: () -> Unit, onClearRecent: () -> Unit, onOpen: (BusRoute) -> Unit,
) {
    val settings = app.settings
    val list = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    // 捲動時收起文字鍵盤
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) focusManager.clearFocus() }
    LazyColumn(Modifier.fillMaxSize(), list) {
        if (query.isBlank()) {
            if (recent.isNotEmpty()) {
                item(key = "recent") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 32.4.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("最近查詢", color = colors.secondaryLabel, style = TextStyles.headline)
                        TextButton("清除", style = TextStyles.caption, onClick = onClearRecent)
                    }
                }
                items(recent, key = { it.id }) { RouteRow(it, onOpen) }
            } else {
                item(key = "hint") {
                    Text(
                        "用下方鍵盤輸入路線，例如「307」、「紅5」、「藍1」。\n資料來源：${settings.busSourceDescription}",
                        Modifier.padding(horizontal = 16.dp, vertical = 14.5.dp),
                        color = colors.rowSecondary, style = TextStyles.footnote.paragraph,
                    )
                    Separator(Modifier.padding(horizontal = 16.dp))
                }
            }
        } else if (error != null) {
            item(key = "error") { ErrorStateView(error, retry = onRetry) }
        } else if (isSearching && results.isEmpty()) {
            item(key = "loading") { LoadingStateView(text = "搜尋中…") }
        } else if (results.isEmpty()) {
            item(key = "empty") {
                EmptyStateView(
                    "bus", "找不到「$query」",
                    if (settings.tdxConfigured) "試試其他關鍵字，或到設定調整查詢縣市。" else "免金鑰模式只涵蓋臺北市聯營公車；設定 TDX 金鑰可查詢全台路線。",
                )
            }
        } else {
            items(results, key = { it.id }) { RouteRow(it, onOpen) }
        }
    }
}

@Composable
private fun RouteRow(route: BusRoute, onOpen: (BusRoute) -> Unit) = Column(Modifier.testTag("route.${route.name}")) {
    Row(
        Modifier.fillMaxWidth().press { onOpen(route) }.padding(horizontal = 16.dp, vertical = 14.7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FittingText(
            route.name, TextStyles.fixed(20, FontWeight.SemiBold), colors.label,
            Modifier.widthIn(min = 72.dp, max = 150.dp), minScale = 0.6f,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(route.endpointsText, color = colors.label, style = TextStyles.subheadline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(route.cityName, route.operatorName).filter { it.isNotEmpty() }.joinToString("・"),
                color = colors.rowSecondary, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Separator(Modifier.padding(horizontal = 16.dp))
}

/** 仿系統文字游標：每 0.5 秒亮暗切換；內容改變時重新從「亮」開始，打字時游標不會消失。 */
@Composable
private fun BlinkingCaret(resetKey: String) {
    var isOn by remember { mutableStateOf(true) }
    LaunchedEffect(resetKey) {
        isOn = true
        while (true) {
            delay(500)
            isOn = !isOn
        }
    }
    Spacer(Modifier.width(2.dp).height(22.dp).background(if (isOn) Color.White else Color.Transparent, RoundedCornerShape(1.dp)))
}

// MARK: - 路線鍵盤

private enum class KeyStyle { digit, prefix, function }

/** 路線鍵盤：左側路線前綴（兩頁），右側數字。 */
object RouteKeypad {
    val prefixPages = listOf(
        listOf("紅", "藍", "綠", "棕", "橘", "小", "幹線", "市民"),
        listOf("F", "R", "快", "內科", "南軟", "跳蛙", "通勤", "觀光"),
    )
    val digits = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))

    /** 顏色路線的按鍵用該顏色當底色 */
    val prefixColors = mapOf(
        "紅" to Color(0.89f, 0.22f, 0.21f),
        "藍" to Color(0.12f, 0.44f, 0.82f),
        "綠" to Color(0.18f, 0.60f, 0.31f),
        "棕" to Color(0.55f, 0.35f, 0.23f),
        "橘" to Color(0.95f, 0.52f, 0.08f),
    )

    /** 文字全選中時，輸入會取代整串 */
    fun inserting(new: String, text: String, isAllSelected: Boolean): String = if (isAllSelected) new else text + new

    /** 文字全選中時，刪除鍵清空 */
    fun deleting(text: String, isAllSelected: Boolean): String = if (isAllSelected) "" else text.dropLast(1)
}

/** @param onNearby 最下排中間的「附近站牌」：打開附近站牌地圖 */
@Composable
private fun RouteKeypad(
    text: String, isAllSelected: Boolean, onChange: (String) -> Unit, onNearby: () -> Unit, onSystemKeyboard: () -> Unit,
) {
    var page by remember { mutableIntStateOf(0) }
    val prefixes = RouteKeypad.prefixPages[page]
    fun insert(new: String) = onChange(RouteKeypad.inserting(new, text, isAllSelected))
    Column(
        Modifier
            .fillMaxWidth()
            // 背景延伸到最下方分頁列後面，避免分頁列下方露出一條白邊
            .background(colors.secondaryBackground)
            .padding(bottom = LocalPageInsets.current.bottom)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (row in 0 until 4) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (prefix in prefixes.subList(row * 2, row * 2 + 2)) {
                    Key(KeyStyle.prefix, prefix, Modifier.weight(1f).testTag("key.$prefix"), text = prefix, fill = RouteKeypad.prefixColors[prefix]) {
                        insert(prefix)
                    }
                }
                if (row < 3) {
                    for (d in RouteKeypad.digits[row]) Key(KeyStyle.digit, d, Modifier.weight(1f).testTag("key.$d"), text = d) { insert(d) }
                } else {
                    Key(KeyStyle.function, "清除全部", Modifier.weight(1f).testTag("key.C"), text = "C", isLarge = true) { onChange("") }
                    Key(KeyStyle.digit, "0", Modifier.weight(1f).testTag("key.0"), text = "0") { insert("0") }
                    Key(KeyStyle.function, "刪除", Modifier.weight(1f).testTag("key.delete"), symbol = "delete.left", isLarge = true) {
                        onChange(RouteKeypad.deleting(text, isAllSelected))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key(KeyStyle.function, "更多路線", Modifier.weight(1f).testTag("key.more"), symbol = "arrow.left.arrow.right", text = "更多路線") {
                page = (page + 1) % RouteKeypad.prefixPages.size
            }
            Key(KeyStyle.function, "附近站牌", Modifier.weight(1f).testTag("key.nearby"), symbol = "mappin.and.ellipse", text = "附近站牌", onClick = onNearby)
            Key(KeyStyle.function, "文字鍵盤", Modifier.weight(1f).testTag("key.keyboard"), symbol = "keyboard", text = "文字鍵盤", onClick = onSystemKeyboard)
        }
    }
}

/** `fill`：指定底色（顏色路線按鍵），文字改用白色。 */
@Composable
private fun Key(
    style: KeyStyle, description: String, modifier: Modifier = Modifier, symbol: String? = null, text: String? = null,
    fill: Color? = null, isLarge: Boolean = false, onClick: () -> Unit,
) {
    val color = if (fill != null) Color.White else if (style == KeyStyle.prefix) theme.accent else colors.label
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .press(onClick = onClick)
            .height(44.dp)
            // 按鍵下緣 1 點的陰影
            .drawBehind {
                drawRoundRect(Color.Black.copy(alpha = 0.12f), Offset(0f, 1.dp.toPx()), size, CornerRadius(8.dp.toPx()))
            }
            .background(fill ?: if (style == KeyStyle.function) colors.gray5 else colors.background, shape)
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) Symbol(symbol, if (isLarge) 20 else 14, tint = color)
        if (text != null) Text(
            text, color = color, maxLines = 1,
            style = when {
                style == KeyStyle.digit -> TextStyles.fixed(22)
                style == KeyStyle.prefix || isLarge -> TextStyles.fixed(17, FontWeight.Medium)
                else -> TextStyles.fixed(14)
            },
        )
    }
}
