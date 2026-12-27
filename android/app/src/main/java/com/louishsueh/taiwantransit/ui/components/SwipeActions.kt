package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.LocalInListRow
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.theme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** 左滑後出現的一個按鈕；`color` 沒給就是主題色 */
class SwipeAction(val title: String, val symbol: String, val color: Color? = null, val action: () -> Unit)

private val buttonGap = 10.dp

/** 矮的列「圖示＋文字」排成一排，高的列圖示在上、文字在下 */
private fun isShort(rowHeight: Dp) = rowHeight < 56.dp

/** 露出 `count` 個按鈕要滑開多寬 */
internal fun swipeActionsWidth(count: Int, rowHeight: Dp): Dp = ((if (isShort(rowHeight)) 74.dp else 60.dp) + buttonGap) * count + buttonGap

/** 目前滑開的那一列（同時只會有一列），和它上緣在畫面上的位置 */
private var openRow by mutableStateOf<Any?>(null)
private var openTop by mutableFloatStateOf(0f)

/**
 * 卡片裡可以左滑的一列（iOS 的 `swipeActions`）：右邊露出按鈕，按住的那一列變成灰底。
 * 一口氣滑到底直接執行最右邊的動作。`actions` 是空的時候不能滑。
 */
@Composable
fun SwipeActionRow(
    isFirst: Boolean, isLast: Boolean, actions: List<SwipeAction>, modifier: Modifier = Modifier, showsSeparator: Boolean = true, content: @Composable () -> Unit,
) {
    val token = remember { Any() }
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val current by rememberUpdatedState(actions)
    val density = LocalDensity.current
    val opened = with(density) { swipeActionsWidth(actions.size, size.height.toDp()).toPx() }

    suspend fun settle(to: Float) = offset.animateTo(to, slideSpring)
    fun close() {
        if (openRow === token) openRow = null
        scope.launch { settle(0f) }
    }
    LaunchedEffect(openRow) { if (openRow !== token && offset.value != 0f) settle(0f) }

    val isMoved = offset.value != 0f
    var bottomEdge by remember { mutableFloatStateOf(0f) }
    // 滑開的那一列上下都沒有分隔線
    val isNextOpen by remember { derivedStateOf { openRow != null && openRow !== token && abs(bottomEdge - openTop) < 2 } }
    SlidingRow(
        -offset.value, actions, cardColor,
        modifier
            .onSizeChanged { size = it }
            .onGloballyPositioned {
                val top = it.positionInRoot().y
                bottomEdge = top + it.size.height
                if (openRow === token) openTop = top
            }
            .draggable(
                rememberDraggableState { scope.launch { offset.snapTo((offset.value + it).coerceIn(-size.width.toFloat(), 0f)) } },
                Orientation.Horizontal,
                enabled = actions.isNotEmpty(),
                onDragStarted = {
                    openTop = bottomEdge - size.height
                    openRow = token
                },
                onDragStopped = { velocity ->
                    when {
                        offset.value < -size.width * 0.65f -> {
                            settle(-size.width.toFloat())
                            current.last().action()
                            close()
                        }
                        velocity < -600 || (velocity < 600 && offset.value < -opened / 2) -> settle(-opened)
                        else -> close()
                    }
                },
            )
            .semantics {
                customActions = actions.map { a ->
                    CustomAccessibilityAction(a.title) {
                        a.action()
                        true
                    }
                }
            },
        top = if (isFirst) 26.dp else 0.dp, bottom = if (isLast) 26.dp else 0.dp, onClose = ::close,
    ) {
        CompositionLocalProvider(LocalInListRow provides true, content)
        if (!isLast) {
            if (isMoved || isNextOpen || !showsSeparator) Spacer(Modifier.height(1.dp)) else Separator(Modifier.padding(horizontal = 16.dp))
        }
    }
}

internal val slideSpring = spring<Float>(0.85f, 500f)

/**
 * 往左滑開 `cut` 像素的一列：左緣留在原位、右緣縮進來變成圓角，內容往左移出去，右邊露出按鈕。
 *
 * @param top 左上角（沒滑開時也是右上角）的圓角，跟著卡片
 * @param onClose 滑開時點這一列、按了按鈕都會收回去
 */
@Composable
internal fun SlidingRow(
    cut: Float, actions: List<SwipeAction>, background: Color, modifier: Modifier = Modifier, top: Dp = 0.dp, bottom: Dp = 0.dp,
    onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val isMoved = cut > 0
    var height by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxWidth().onSizeChanged { height = it.height }) {
        if (isMoved) Box(Modifier.matchParentSize()) {
            val rowHeight = with(LocalDensity.current) { height.toDp() }
            Row(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = buttonGap, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(buttonGap),
            ) {
                for (a in actions) SwipeButton(a, isShort(rowHeight)) {
                    onClose()
                    a.action()
                }
            }
        }
        val color by animateColorAsState(if (isMoved) colors.gray5 else background, label = "row")
        Box(
            Modifier
                .graphicsLayer {
                    clip = isMoved || top > 0.dp || bottom > 0.dp
                    val corner = 26.dp.toPx()
                    shape = SlidingShape(cut, top.toPx(), bottom.toPx(), if (isMoved) corner else top.toPx(), if (isMoved) corner else bottom.toPx())
                }
                .background(color),
        ) {
            Column(Modifier.offset { IntOffset(-cut.roundToInt(), 0) }, content = content)
            // 滑開時點這一列只是收回去
            if (isMoved) Box(Modifier.matchParentSize().press(role = null, pressedAlpha = 1f, onClick = onClose))
        }
    }
}

/** 右邊少掉 `cut` 的圓角方塊，左右兩側的圓角分開給 */
private class SlidingShape(
    private val cut: Float, private val topLeft: Float, private val bottomLeft: Float, private val topRight: Float, private val bottomRight: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Rounded(
        RoundRect(
            Rect(0f, 0f, (size.width - cut).coerceAtLeast(0f), size.height),
            CornerRadius(topLeft), CornerRadius(topRight), CornerRadius(bottomRight), CornerRadius(bottomLeft),
        ),
    )
}

@Composable
private fun SwipeButton(action: SwipeAction, isShort: Boolean, onClick: () -> Unit) {
    val color = action.color ?: theme.accent
    val button = Modifier.press(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = action.title }
    if (isShort) Row(
        button.size(74.dp, 44.dp).background(color, CircleShape),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(action.symbol, 13, tint = Color.White)
        Text(action.title, color = Color.White, style = TextStyles.footnote, maxLines = 1)
    }
    else Column(button.width(60.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f).background(color, CircleShape), contentAlignment = Alignment.Center) {
            Symbol(action.symbol, 18, tint = Color.White)
        }
        Text(action.title, color = colors.secondaryLabel, style = TextStyles.footnote, maxLines = 1)
    }
}
