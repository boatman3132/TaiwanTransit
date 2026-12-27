package com.louishsueh.taiwantransit.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.map.MapRegion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 浮動搜尋列佔用的高度（上方 6 ＋搜尋框 42 ＋間距），列表等內容用來往下讓開 */
val mapSearchBarInset = 56.dp

/**
 * 地圖上的地點搜尋框：輸入地名、捷運站、店家、景點（例如「忠孝復興」「小巨蛋」），選了結果就交給 `onSelect` 移動地圖。
 *
 * @param near 優先找這附近的結果
 * @param fallbackRegion 附近找不到時改找的範圍（預設全台灣）
 * @param bundledResults App 內建資料裡的結果（例如日本、韓國、中國的車站），排在地點搜尋結果前面
 */
@Composable
fun PlaceSearchField(
    near: () -> GeoPoint,
    onSelect: (PlaceResult) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜尋地點、捷運站、店家、景點",
    background: Color = colors.material,
    onClear: () -> Unit = {},
    fallbackRegion: MapRegion = PlaceSearch.taiwanRegion,
    bundledResults: (String) -> List<PlaceResult> = { emptyList() },
) {
    var text by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<PlaceResult>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val bundled by rememberUpdatedState(bundledResults)
    val fallback by rememberUpdatedState(fallbackRegion)

    suspend fun search() {
        val q = text.trim()
        if (q.isEmpty()) return
        isSearching = true
        try {
            val own = bundled(q)
            if (own.isNotEmpty()) results = own
            results = own + PlaceSearch.search(q, near(), fallback)
        } finally {
            isSearching = false
        }
    }

    fun choose(place: PlaceResult) {
        text = place.name
        results = emptyList()
        focus.clearFocus()
        onSelect(place)
    }

    // 打字時稍等一下再搜尋，不必每打一個字就查
    LaunchedEffect(text) {
        if (!isFocused || text.trim().length < 2) return@LaunchedEffect
        delay(350)
        search()
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(background, CircleShape, SoftShadow(6.dp, 2.dp, 0.12f))
                .padding(start = 13.dp, end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(9.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("magnifyingglass", 17, tint = colors.secondaryLabel)
            PlainTextField(
                text, { text = it }, placeholder,
                Modifier.weight(1f).onFocusChanged { isFocused = it.isFocused }.testTag("place.search"),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    scope.launch {
                        search()
                        // 直接按搜尋：跳到第一個結果
                        results.firstOrNull()?.let { choose(it) }
                    }
                }),
            )
            if (isSearching) {
                Spinner(size = 14)
            } else if (text.isNotEmpty()) {
                Symbol(
                    "xmark.circle.fill", 15,
                    Modifier.press {
                        text = ""
                        results = emptyList()
                        onClear()
                    }.semantics { contentDescription = "清除搜尋" },
                    tint = theme.accent.copy(alpha = 0.5f),
                )
            }
        }
        if (isFocused && results.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.material),
            ) {
                for (place in results.take(6)) {
                    Column(
                        Modifier.fillMaxWidth().press { choose(place) }.padding(horizontal = 14.dp, vertical = 9.dp).testTag("place.result"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(place.name, color = colors.label, style = TextStyles.subheadline.medium.paragraph)
                        if (place.address.isNotEmpty()) {
                            Text(place.address, color = colors.secondaryLabel, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Divider()
                }
            }
        }
    }
}

/**
 * 地圖頁上方的浮動搜尋列：地圖鋪滿到頂端，搜尋框與圓形按鈕直接浮在地圖上（沒有色帶底色）。
 * 地圖以外、需要讓出搜尋列空間的內容（例如列表）請加上 `mapSearchBarInset` 的上方留白。
 */
@Composable
fun MapSearchHeader(
    near: () -> GeoPoint,
    onSelect: (PlaceResult) -> Unit,
    modifier: Modifier = Modifier,
    fieldColor: Color = colors.material,
    onClear: () -> Unit = {},
    fallbackRegion: MapRegion = PlaceSearch.taiwanRegion,
    bundledResults: (String) -> List<PlaceResult> = { emptyList() },
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) = Box(modifier.fillMaxSize()) {
    content()
    Row(
        Modifier.fillMaxWidth().padding(top = LocalPageInsets.current.top + 6.dp, start = 14.dp, end = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        PlaceSearchField(near, onSelect, Modifier.weight(1f), background = fieldColor, onClear = onClear, fallbackRegion = fallbackRegion, bundledResults = bundledResults)
        trailing?.invoke()
    }
}

/** 量出浮動卡片的高度（含上下留白），讓定位鈕移到卡片上方 */
@Composable
fun Modifier.reportsHeight(onChange: (Dp) -> Unit): Modifier {
    val density = LocalDensity.current
    return onSizeChanged { onChange(with(density) { it.height.toDp() }) }
}
