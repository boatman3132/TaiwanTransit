package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors

/**
 * 從清單裡挑一個的抽屜：上方是標題與「取消」，下方可以搜尋；`list` 依搜尋文字列出內容，挑好了呼叫 `dismiss`。
 * 點了搜尋欄，標題列就收起來，搜尋欄旁邊出現「✕」：按了才清掉文字、回到原來的樣子，捲動清單只會收鍵盤。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchableSheet(title: String, prompt: String, searchTag: String, onDismiss: () -> Unit, list: LazyListScope.(query: String, dismiss: () -> Unit) -> Unit) =
    AppSheet(onDismiss, background = colors.groupedBackground, showsHandle = false, size = SheetSize.Large) {
        val dismiss = LocalDismiss.current
        val focus = LocalFocusManager.current
        val bottom = LocalPageInsets.current.bottom
        val state = rememberLazyListState()
        var query by remember { mutableStateOf("") }
        var isSearching by remember { mutableStateOf(false) }
        val top by animateDpAsState(if (isSearching) 23.dp else 77.dp, label = "top")
        val isTyping = WindowInsets.isImeVisible
        LaunchedEffect(state.isScrollInProgress) { if (state.isScrollInProgress) focus.clearFocus() }
        Box(Modifier.fillMaxSize().imePadding()) {
            LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(top = top, bottom = bottom + 90.dp)) { list(query, dismiss) }
            AnimatedVisibility(!isSearching, enter = fadeIn() + slideInVertically { -it }, exit = fadeOut() + slideOutVertically { -it }) {
                Box(Modifier.background(colors.groupedBackground.copy(alpha = 0.94f)).padding(top = 10.dp, bottom = 6.dp)) {
                    SheetHeader(title, leading = { SheetDoneButton("取消", isBold = false, onClick = dismiss) }, trailing = {})
                }
            }
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = if (isTyping) 12.dp else 28.dp)
                    .padding(bottom = if (isTyping) 12.dp else maxOf(28.dp, bottom + 8.dp)),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SearchCapsule(query, { query = it }, prompt, Modifier.testTag(searchTag).onFocusChanged { if (it.isFocused) isSearching = true }, Modifier.weight(1f))
                if (isSearching) NavigationCircleButton("xmark", "取消搜尋", size = 48.dp) {
                    query = ""
                    isSearching = false
                    focus.clearFocus()
                }
            }
        }
    }

/** 清單裡一組的標題；沒有標題的那一組只留空白 */
@Composable
fun SheetSectionTitle(title: String, isFirst: Boolean) {
    if (title.isEmpty()) Spacer(Modifier.height(27.dp))
    else Text(
        title, Modifier.padding(start = 32.dp, top = if (isFirst) 3.dp else 27.dp, bottom = if (isFirst) 11.dp else 10.dp), color = colors.secondaryLabel,
        style = TextStyles.headline, maxLines = 1,
    )
}

/** 抽屜下方的膠囊形搜尋欄 */
@Composable
private fun SearchCapsule(query: String, onChange: (String) -> Unit, prompt: String, field: Modifier, modifier: Modifier) = Row(
    modifier
        .fillMaxWidth()
        .height(48.dp)
        .navigationButtonBackground()
        .padding(horizontal = 18.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Symbol("magnifyingglass", 18, tint = colors.label)
    PlainTextField(
        query, onChange, prompt, field.weight(1f), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), placeholderColor = colors.label.copy(alpha = 0.55f),
    )
    if (query.isNotEmpty()) {
        Symbol("xmark.circle.fill", 18, Modifier.press { onChange("") }.semantics { contentDescription = "清除文字" }, tint = colors.label)
    }
}
