package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.louishsueh.taiwantransit.ui.LocalInListRow
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.secondaryText
import kotlin.math.sign

/**
 * 編輯模式的清單：左邊紅色減號（點了整列往左滑開，再按「刪除」）、右邊「≡」拖曳排序。
 *
 * @param onMove `(from, to)`：把第 from 項移到（移動前的）第 to 項前面；null 時不能排序
 * @param separatorStart 分隔線從內容（減號右邊）的左緣算起、在哪裡開始；疊在列的下緣，不佔高度
 * @param separatesLast 最後一列下面也畫分隔線
 * @param corner 第一列上方、最後一列下方的圓角（整個清單是一張卡片時）
 * @param dragsByLongPress 不在編輯模式時：沒有「≡」，長按整列就能拖曳（圓角、列與列之間的分隔線由 `row` 依照 `RowPlace` 自己畫）
 */
@Composable
fun <T> EditableRows(
    items: List<T>,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    onMove: ((Int, Int) -> Unit)? = null,
    onDelete: ((T) -> Unit)? = null,
    canDelete: (T) -> Boolean = { true },
    separatorStart: Dp = 16.dp,
    separatesLast: Boolean = false,
    background: Color = Color.Transparent,
    corner: Dp = 0.dp,
    dragsByLongPress: Boolean = false,
    row: @Composable (T, RowPlace) -> Unit,
) {
    val heights = remember { mutableStateMapOf<Any, Int>() }
    var dragging by remember { mutableStateOf<Any?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    /** 手指按在列的哪裡（0…1）：拿起來的那一列以這裡為中心放大 */
    var grip by remember { mutableFloatStateOf(0.5f) }
    var confirming by remember { mutableStateOf<Any?>(null) }
    val haptic = LocalHapticFeedback.current
    val page = if (dragsByLongPress || background.alpha > 0) colors.groupedBackground else colors.background
    val currentItems by rememberUpdatedState(items)
    val move by rememberUpdatedState(onMove)

    fun height(i: Int) = (heights[key(currentItems[i])] ?: 0).toFloat()

    /** 目前拖到第幾項的位置 */
    fun target(from: Int): Int {
        var index = from
        var left = dragOffset
        while (left > 0 && index + 1 < currentItems.size && left > height(index + 1) / 2) left -= height(++index)
        while (left < 0 && index > 0 && -left > height(index - 1) / 2) left += height(--index)
        return index
    }

    fun startDrag(id: Any, at: Float) {
        grip = at
        dragOffset = 0f
        dragging = id
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun endDrag(id: Any, isCancelled: Boolean = false) {
        val start = currentItems.indexOfFirst { key(it) == id }
        val end = if (start >= 0 && !isCancelled) target(start) else start
        dragging = null
        dragOffset = 0f
        if (start >= 0 && end != start) move?.invoke(start, if (end > start) end + 1 else end)
    }

    fun drag(change: PointerInputChange, amount: Float) {
        change.consume()
        dragOffset += amount
    }

    Column(modifier) {
        val from = items.indexOfFirst { key(it) == dragging }
        val to = if (from >= 0) target(from) else -1
        items.forEachIndexed { i, item ->
            val id = key(item)
            key(id) {
                val isDragged = i == from
                val shift = when {
                    from < 0 || isDragged -> 0f
                    i in (from + 1)..to -> -height(from)
                    i in to until from -> height(from)
                    else -> 0f
                }
                val place = when {
                    isDragged -> RowPlace(isFirst = false, isLast = false, isLifted = true)
                    else -> (i + sign(shift).toInt()).let { RowPlace(isFirst = it == 0, isLast = it == items.lastIndex, isLifted = false) }
                }
                val animated by animateFloatAsState(shift, label = "reorder")
                val deletes = onDelete != null && canDelete(item)
                val openWidth = with(LocalDensity.current) { swipeActionsWidth(1, (heights[id] ?: 0).toDp()).toPx() }
                val slide by animateFloatAsState(if (confirming == id) openWidth else 0f, slideSpring, label = "delete")
                val isNextOpen = i < items.lastIndex && confirming == key(items[i + 1])
                val hidesSeparator = dragsByLongPress || isDragged || slide > 0 || isNextOpen || (i == items.lastIndex && !separatesLast)
                val separator = if (hidesSeparator) null else colors.separator
                SlidingRow(
                    slide, listOf(SwipeAction("刪除", "trash", colors.red) { onDelete?.invoke(item) }),
                    background = if (isDragged && !dragsByLongPress) background.takeIf { it.alpha > 0 } ?: colors.background else background,
                    Modifier
                        .zIndex(if (isDragged) 1f else 0f)
                        .onSizeChanged { heights[id] = it.height }
                        .then(
                            if (!dragsByLongPress) Modifier
                            else Modifier.pointerInput(id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { startDrag(id, it.x / size.width) }, onDragEnd = { endDrag(id) }, onDragCancel = { endDrag(id, isCancelled = true) },
                                ) { change, amount -> drag(change, amount.y) }
                            },
                        )
                        .graphicsLayer {
                            translationY = if (isDragged) dragOffset else if (from < 0) 0f else animated
                            // 拿起來的那一列：直角、有陰影，移動時稍微透明（拖曳中不能增減修飾，手勢會斷掉，所以只改數值）
                            if (isDragged) {
                                transformOrigin = TransformOrigin(grip, 0.5f)
                                scaleX = LIFTED_SCALE
                                scaleY = LIFTED_SCALE
                                shadowElevation = 10.dp.toPx()
                                ambientShadowColor = Color.Black.copy(alpha = 0.6f)
                                spotShadowColor = Color.Black.copy(alpha = 0.6f)
                            }
                        }
                        // 半透明的列底下墊一層頁面的底色，陰影才不會從裡面透出來
                        .drawBehind { if (isDragged) drawRect(page) }
                        .graphicsLayer { alpha = if (isDragged && dragOffset != 0f) 0.8f else 1f }
                        .drawWithContent {
                            drawContent()
                            if (separator == null) return@drawWithContent
                            val start = (if (deletes) deleteWidth + separatorStart else separatorStart).toPx()
                            val end = 16.dp.toPx()
                            drawRect(separator, Offset(start, size.height - 1.dp.toPx()), Size(size.width - start - end, 1.dp.toPx()))
                        }
                        .animateContentSize(),
                    top = if (place.isFirst) corner else 0.dp, bottom = if (place.isLast) corner else 0.dp, onClose = { confirming = null },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (deletes) {
                            Box(
                                Modifier
                                    .press { confirming = if (confirming == id) null else id }
                                    .width(deleteWidth)
                                    .padding(start = 17.dp, end = 1.dp, top = 8.dp, bottom = 8.dp)
                                    .size(22.dp)
                                    .background(colors.red, CircleShape)
                                    .semantics { contentDescription = "刪除" },
                                contentAlignment = Alignment.Center,
                            ) { Symbol("minus", 13, weight = FontWeight.Bold, tint = Color.White) }
                        }
                        Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalInListRow provides true) { row(item, place) } }
                        if (onMove != null && !dragsByLongPress) {
                            Box(
                                Modifier
                                    .semantics {
                                        contentDescription = "拖曳調整順序"
                                        customActions = listOf(
                                            CustomAccessibilityAction("往上移") {
                                                if (i > 0) move?.invoke(i, i - 1)
                                                i > 0
                                            },
                                            CustomAccessibilityAction("往下移") {
                                                if (i < items.lastIndex) move?.invoke(i, i + 2)
                                                i < items.lastIndex
                                            },
                                        )
                                    }
                                    .pointerInput(id) {
                                        detectVerticalDragGestures(
                                            onDragStart = { startDrag(id, 0.94f) }, onDragEnd = { endDrag(id) }, onDragCancel = { endDrag(id, isCancelled = true) },
                                        ) { change, amount -> drag(change, amount) }
                                    }
                                    .padding(start = 10.dp, end = 17.dp, top = 14.dp, bottom = 14.dp),
                            ) { ReorderHandle() }
                        }
                    }
                }
            }
        }
    }
}

/** 一列在清單裡的位置；拖曳中是放開後會在的位置，`isLifted` 是手指拿著的那一列 */
data class RowPlace(val isFirst: Boolean, val isLast: Boolean, val isLifted: Boolean)

/** 拿起來拖曳的那一列放大幾倍 */
private const val LIFTED_SCALE = 1.033f

/** 紅色減號那一欄的寬度 */
private val deleteWidth = 40.dp

/** 拖曳排序的把手「≡」 */
@Composable
private fun ReorderHandle() {
    val color = colors.gray3
    Canvas(Modifier.size(22.dp, 11.dp)) {
        val width = 1.2.dp.toPx()
        for (y in listOf(width / 2, size.height / 2, size.height - width / 2)) drawLine(color, Offset(0f, y), Offset(size.width, y), width)
    }
}

/** 直向排列的說明文字 */
@Composable
fun FootnoteText(text: String, modifier: Modifier = Modifier, color: Color = secondaryText) = Text(text, modifier, color = color, style = TextStyles.footnote.paragraph)
