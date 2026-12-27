package com.louishsueh.taiwantransit.ui.components

import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private val wheelRow = 32.dp

/** 滾輪的半徑：每一格約轉 23 度，看得到前後各三格 */
private val wheelRadius = 79.dp
val wheelHeight = 204.dp

/**
 * 上下滾動選擇的滾輪（同 iOS）：中間那格是選取的項目，前後的字隨著轉到背面變扁、變淡。
 *
 * @param isLooping 轉到最後一項後接著第一項
 * @param isEnabled 不能選的項目顯示得更淡，停在上面會自動轉回原本的項目
 */
@Composable
fun WheelPicker(
    count: Int, selection: Int, onSelect: (Int) -> Unit, title: (Int) -> String, description: String, modifier: Modifier = Modifier,
    isLooping: Boolean = false, isEnabled: (Int) -> Boolean = { true }, alignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    val loops = if (isLooping) 400 else 1
    val start = count * (loops / 2) + selection
    val state = rememberLazyListState(start)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    val enabled by rememberUpdatedState(isEnabled)
    val current by rememberUpdatedState(selection)

    LaunchedEffect(state) {
        // 轉動時每過一格輕輕震一下；停下來才算選好
        var last = state.centered()
        snapshotFlow { state.centered() to state.isScrollInProgress }.distinctUntilChanged().collect { (index, isMoving) ->
            if (index != last && isMoving) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            last = index
            if (isMoving) return@collect
            val item = index.mod(count)
            if (item == current) return@collect
            if (enabled(item)) select(item) else scope.launch { state.animateScrollToItem(index - item + current) }
        }
    }
    LaunchedEffect(selection) {
        val index = state.centered()
        if (!state.isScrollInProgress && index.mod(count) != selection) state.scrollToItem(index - index.mod(count) + selection)
    }

    LazyColumn(
        modifier.fillMaxWidth().height(wheelHeight).clearAndSetSemantics {
            contentDescription = description
            stateDescription = title(selection)
            progressBarRangeInfo = ProgressBarRangeInfo(selection.toFloat(), 0f..(count - 1).toFloat(), count - 2)
            setProgress { value ->
                val item = value.roundToInt().coerceIn(0, count - 1)
                if (isEnabled(item)) onSelect(item)
                isEnabled(item)
            }
        },
        state, contentPadding = PaddingValues(vertical = (wheelHeight - wheelRow) / 2),
        flingBehavior = rememberSnapFlingBehavior(state), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(count * loops, contentType = { 0 }) { i ->
            val item = i % count
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(wheelRow)
                    .graphicsLayer {
                        val row = wheelRow.toPx()
                        val offset = (i - state.firstVisibleItemIndex) * row - state.firstVisibleItemScrollOffset
                        val angle = offset / wheelRadius.toPx()
                        if (abs(angle) > 1.5f) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val isCenter = (1 - abs(offset) / row).coerceIn(0f, 1f)
                        translationY = sin(angle) * wheelRadius.toPx() - offset
                        scaleX = 1 + 0.12f * isCenter
                        scaleY = cos(angle) * (1 + 0.12f * isCenter)
                        transformOrigin = TransformOrigin(
                            when (alignment) {
                                Alignment.Start -> 0f
                                Alignment.End -> 1 - 45.dp.toPx() / size.width
                                else -> 0.5f
                            },
                            0.5f,
                        )
                        alpha = (0.45f * cos(angle) + 0.55f * isCenter) * (if (isEnabled(item)) 1f else 0.35f + 0.3f * isCenter)
                    }
                    .press(role = null, pressedAlpha = 1f) { scope.launch { state.animateScrollToItem(i) } },
                contentAlignment = when (alignment) {
                    Alignment.Start -> Alignment.CenterStart
                    Alignment.End -> Alignment.CenterEnd
                    else -> Alignment.Center
                },
            ) { Text(title(item), color = colors.label, style = TextStyles.fixed(21, lineHeight = 26).monospacedDigit, maxLines = 1) }
        }
    }
}

/** 停在（或最接近）中間的是第幾項 */
private fun LazyListState.centered(): Int {
    val first = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex } ?: return firstVisibleItemIndex
    return if (firstVisibleItemScrollOffset * 2 > first.size) firstVisibleItemIndex + 1 else firstVisibleItemIndex
}
