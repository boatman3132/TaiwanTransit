package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.PageEntry
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/**
 * 頁面內容要讓開的範圍：上方是狀態列，下方是分頁列＋系統導覽列（鍵盤打開時是鍵盤）。
 *
 * @param resting 鍵盤收起來時的下方高度。地圖用這個決定要框住哪裡：選搜尋結果時鍵盤還開著，但馬上就會收起來
 */
data class PageInsets(val top: Dp, val bottom: Dp, val resting: Dp = bottom)

val LocalPageInsets = compositionLocalOf { PageInsets(0.dp, 0.dp) }

/** 這一頁是不是正顯示在最上面（所在的分頁被選取、上面沒有推入其他頁面） */
val LocalPageActive = compositionLocalOf { true }

/** 關掉這一頁：推入的頁面是回上一頁，抽屜是收起來 */
val LocalDismiss = staticCompositionLocalOf<() -> Unit> { {} }

/** 頁面顯示期間執行（等同 iOS 的 `.task(id:)`）：離開頁面或 `key` 改變時取消，回到頁面時重新開始 */
@Composable
fun PageTask(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val active = LocalPageActive.current
    val current by rememberUpdatedState(block)
    LaunchedEffect(active, *keys) { if (active) current() }
}

/** 頁面出現、離開時各執行一次（等同 iOS 的 `onAppear`／`onDisappear`） */
@Composable
fun PageAppearance(onAppear: () -> Unit = {}, onDisappear: () -> Unit = {}) {
    val active = LocalPageActive.current
    val appear by rememberUpdatedState(onAppear)
    val disappear by rememberUpdatedState(onDisappear)
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        appear()
        try {
            awaitCancellation()
        } finally {
            disappear()
        }
    }
}

/** `value` 改變時執行（第一次出現時不執行） */
@Composable
fun OnChange(value: Any?, action: suspend () -> Unit) {
    var isFirst by remember { mutableStateOf(true) }
    LaunchedEffect(value) {
        if (isFirst) isFirst = false else action()
    }
}

// MARK: 導覽堆疊

private val pushEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

@Stable
private class StackedPage(val entry: PageEntry, shown: Boolean) {
    /** 0：完全在畫面右邊外面，1：蓋滿畫面 */
    val progress = Animatable(if (shown) 1f else 0f)
    var isLeaving by mutableStateOf(false)
}

/**
 * 一個分頁的導覽堆疊：推入的頁面從右邊滑進來，返回時滑出去（動作同 iOS）。
 * 被蓋住的頁面保留在記憶體裡（捲動位置、地圖都還在），只是不畫出來。
 */
@Composable
fun PageStack(
    entries: List<PageEntry>,
    isSelected: Boolean,
    onPop: () -> Unit,
    modifier: Modifier = Modifier,
    root: @Composable () -> Unit,
    page: @Composable (PageEntry) -> Unit,
) {
    val pages = remember { mutableStateListOf<StackedPage>() }
    val scope = rememberCoroutineScope()
    val target = entries.toList()
    LaunchedEffect(target) {
        val ids = target.mapTo(HashSet()) { it.id }
        val known = pages.mapTo(HashSet()) { it.entry.id }
        val added = target.filter { it.id !in known }
        val removed = pages.filter { it.entry.id !in ids && !it.isLeaving }
        // 只有「在最上面推入一頁」「從最上面拿掉」才有動畫；整疊換掉（連結開啟）時直接換
        val animatesPush = isSelected && added.size == 1 && target.last() === added.first()
        val animatesPop = isSelected && added.isEmpty() && removed.isNotEmpty()
        for (e in added) {
            val p = StackedPage(e, shown = !animatesPush)
            pages.add(p)
            if (animatesPush) scope.launch {
                p.progress.animateTo(1f, tween(380, easing = pushEasing))
                // 被整疊換掉的舊頁面：新頁面蓋滿後才移除
                pages.removeAll { it.isLeaving && it.progress.value == 1f && !it.progress.isRunning && it.entry.id !in ids }
            }
        }
        if (animatesPop) {
            val top = removed.last()
            // 一次退好幾層（點分頁列回最上層）：中間的直接拿掉，只有最上面那頁滑出去
            pages.removeAll { it in removed && it !== top }
            top.isLeaving = true
            scope.launch {
                top.progress.animateTo(0f, tween(320, easing = pushEasing))
                pages.remove(top)
            }
        } else if (removed.isNotEmpty()) {
            if (animatesPush) for (p in removed) p.isLeaving = true else pages.removeAll(removed)
        }
        // 推入後順序要和堆疊相同
        val order = target.withIndex().associate { it.value.id to it.index }
        if (added.isNotEmpty()) pages.sortBy { order[it.entry.id] ?: -1 }
    }
    // 第一次顯示、還沒跑上面的整理時，最上層的頁面就已經算在最上面
    val topID = target.lastOrNull()?.id
    Box(modifier.fillMaxSize()) {
        StackLayer(above = pages.getOrNull(0), own = null) {
            CompositionLocalProvider(LocalPageActive provides (isSelected && topID == null)) { root() }
        }
        pages.forEachIndexed { i, p ->
            key(p.entry.id) {
                StackLayer(above = pages.getOrNull(i + 1), own = p) {
                    CompositionLocalProvider(
                        LocalPageActive provides (isSelected && topID == p.entry.id),
                        LocalDismiss provides onPop,
                    ) { page(p.entry) }
                }
            }
        }
    }
}

@Composable
private fun StackLayer(above: StackedPage?, own: StackedPage?, content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    val covered = above?.progress?.value ?: 0f
                    // 被上面的頁面完全蓋住：不畫
                    if (covered >= 1f) return@layout
                    val shown = own?.progress?.value ?: 1f
                    val x = (1 - shown) * placeable.width - covered * placeable.width * 0.3f
                    placeable.placeWithLayer(x.roundToInt(), 0)
                }
            }
            .drawWithContent {
                drawContent()
                val covered = above?.progress?.value ?: 0f
                if (covered > 0f) drawRect(Color.Black.copy(alpha = 0.12f * covered))
            },
    ) { content() }
}

/** 只在 `visible` 時畫出來，但一直留在記憶體裡（分頁切換用） */
fun Modifier.placedWhen(visible: Boolean): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { if (visible) placeable.place(0, 0) }
}

// MARK: 有標題列的頁面

/** 標題列（不含狀態列）佔的高度 */
val navigationBarHeight = 54.dp

/**
 * iOS 樣式的標題列頁面：左上角圓形返回鈕、標題置中，內容可以捲到標題列後面。
 *
 * @param showsTopFade 捲到標題列後面的內容漸漸淡掉；標題列下方固定放了其他東西時不用
 */
@Composable
fun NavigationPage(
    title: String,
    modifier: Modifier = Modifier,
    background: Color = colors.groupedBackground,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showsTopFade: Boolean = true,
    content: @Composable (PageInsets) -> Unit,
) {
    val insets = LocalPageInsets.current
    val dismiss = LocalDismiss.current
    Box(modifier.fillMaxSize().background(background)) {
        content(insets.copy(top = insets.top + navigationBarHeight))
        if (showsTopFade) Box(
            Modifier
                .fillMaxWidth()
                .height(insets.top + navigationBarHeight + 10.dp)
                .background(Brush.verticalGradient(0f to background, 0.72f to background.copy(alpha = 0.92f), 1f to background.copy(alpha = 0f))),
        )
        Box(Modifier.fillMaxWidth().padding(top = insets.top).height(44.dp).padding(horizontal = 16.dp)) {
            Box(Modifier.align(Alignment.CenterStart)) {
                if (leading != null) leading() else NavigationCircleButton("chevron.left", "返回", onClick = dismiss)
            }
            Text(
                title, Modifier.align(Alignment.Center).padding(horizontal = 56.dp).testTag("page.title").semantics { heading() },
                color = colors.label, style = TextStyles.headline, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (trailing != null) Box(Modifier.align(Alignment.CenterEnd)) { trailing() }
        }
    }
}

/** 標題列上的圓形按鈕（白底、淡陰影） */
@Composable
fun NavigationCircleButton(symbol: String, description: String, modifier: Modifier = Modifier, tint: Color = colors.label, size: Dp = 44.dp, onClick: () -> Unit) {
    Box(
        modifier
            .press(onClick = onClick)
            .size(size)
            .navigationButtonBackground()
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        // 「‹」的視覺重心偏右，往左一點才像在正中間
        Symbol(symbol, 22, weight = FontWeight.Medium, tint = tint, modifier = if (symbol == "chevron.left") Modifier.offset(x = (-1.5).dp) else Modifier)
    }
}

/** 標題列按鈕的底：白底圓角、淡陰影 */
@Composable
fun Modifier.navigationButtonBackground(): Modifier =
    background(if (colors.isDark) colors.tertiaryBackground else Color(0xFFFCFCFE), CircleShape, SoftShadow.system)
