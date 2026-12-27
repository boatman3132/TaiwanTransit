package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

enum class SheetDetent { collapsed, half, expanded }

object BottomSheetMetrics {
    /** 拖曳把手那一條的高度（7 + 5 + 3） */
    val handleHeight = 15.dp

    /** 動作同 iOS 的 `.spring(response: 0.35, dampingFraction: 0.86)`：剛性 = (2π / 0.35)² */
    fun <T> spring() = spring<T>(dampingRatio = 0.86f, stiffness = 322f)

    /** 拖超過最高／最低段位時加阻力，不會一下子拉出很多 */
    fun rubberBand(value: Float, min: Float, max: Float, limit: Float = 30f): Float = when {
        value < min -> min - min((min - value) * 0.25f, limit)
        value > max -> max + min((value - max) * 0.25f, limit)
        else -> value
    }
}

/**
 * 抽屜目前比所在段位高出多少（px；往上拉、還沒停好時為正，停住時為 0）。
 * 內容可以據此在拖曳時調整自己（例如讓選定的列一直保持在露出範圍的正中間）。在排版或繪製階段讀取，才不會整頁重組。
 */
val LocalBottomSheetLift = compositionLocalOf<() -> Float> { { 0f } }

/** 抽屜比所在段位高出多少（px） */
private class SheetLift(private var base: Float, private var detent: SheetDetent) {
    var extra by mutableFloatStateOf(0f)
    private var job: Job? = null

    /** 換段位的當下先補上差距，畫面不會跳動（接著由 `settle` 滑過去）；同一段位的高度變了就直接跟著變 */
    fun update(base: Float, detent: SheetDetent) {
        if (detent != this.detent) extra += this.base - base
        this.base = base
        this.detent = detent
    }

    fun stop() {
        job?.cancel()
    }

    suspend fun settle() = coroutineScope {
        stop()
        if (extra != 0f) job = launch { animate(extra, 0f, animationSpec = BottomSheetMetrics.spring()) { v, _ -> extra = v } }
    }
}

/**
 * 覆蓋在地圖上的可拖曳抽屜（拖曳標題列切換高度，內容可捲動）。
 * 內容停在最下方分頁列上方（`bottomInset`），背景延伸到螢幕最下緣。
 *
 * @param above 貼在抽屜上緣、跟著抽屜移動的內容（例如地圖的資料來源）
 * @param height 各段高度：(段位, 容器高度，不含 `bottomInset`) → 抽屜高度
 */
@Composable
fun BottomSheet(
    detent: SheetDetent,
    onDetentChange: (SheetDetent) -> Unit,
    height: (SheetDetent, Dp) -> Dp,
    modifier: Modifier = Modifier,
    detents: List<SheetDetent> = SheetDetent.entries,
    bottomInset: Dp = LocalPageInsets.current.bottom,
    handleColor: Color = Color.White.copy(alpha = 0.75f),
    /** 標題列與拖曳把手的底色 */
    headerBackground: Brush = SolidColor(colors.background),
    onHeightChange: (Dp) -> Unit = {},
    above: (@Composable BoxScope.() -> Unit)? = null,
    header: @Composable () -> Unit,
    content: @Composable () -> Unit,
) = BoxWithConstraints(modifier.fillMaxSize().padding(bottom = 0.dp), contentAlignment = Alignment.BottomCenter) {
    val density = LocalDensity.current
    val total = maxHeight - bottomInset
    fun px(d: SheetDetent) = with(density) { min(height(d, total).toPx(), total.toPx()) }
    val base = px(detent)
    // 目前高度 = 段位高度 + extra：拖曳、換段位的動畫都只改 extra
    val lifted = remember { SheetLift(base, detent) }
    lifted.update(base, detent)
    LaunchedEffect(detent) { lifted.settle() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(base) { onHeightChange(with(density) { base.toDp() }) }

    val currentBase by rememberUpdatedState(base)
    val currentDetent by rememberUpdatedState(detent)
    val changeDetent by rememberUpdatedState(onDetentChange)
    val lift = remember { { lifted.extra } }
    val limit = with(density) { 30.dp.toPx() }
    val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
    val bottomPx = with(density) { bottomInset.toPx() }
    var dragged by remember { mutableFloatStateOf(0f) }

    if (above != null) {
        Box(Modifier.fillMaxWidth().offset { IntOffset(0, -(currentBase + lifted.extra + bottomPx).roundToInt()) }, content = above)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val h = (currentBase + lifted.extra + bottomPx).roundToInt().coerceIn(0, constraints.maxHeight)
                val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                layout(placeable.width, h) { placeable.place(0, 0) }
            }
            // 陰影的下緣在分頁列後面，四個角都當成圓角也看不出來
            .background(colors.background, RoundedCornerShape(18.dp), SoftShadow(12.dp, (-2).dp, 0.18f))
            .clip(shape)
            .background(colors.background),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(headerBackground)
                .draggable(
                    rememberDraggableState { delta ->
                        dragged -= delta
                        val heights = detents.map { px(it) }
                        val target = BottomSheetMetrics.rubberBand(currentBase + dragged, heights.min(), heights.max(), limit) - currentBase
                        lifted.extra = target
                    },
                    Orientation.Vertical,
                    onDragStarted = {
                        lifted.stop()
                        dragged = lifted.extra
                    },
                    onDragStopped = { velocity ->
                        // 依放手時的速度推算會停在哪裡，選最近的段位
                        val projected = currentBase + dragged - velocity * 0.18f
                        val target = detents.minBy { abs(px(it) - projected) }
                        if (target == currentDetent) scope.launch { lifted.settle() } else changeDetent(target)
                    },
                ),
        ) {
            SheetHandle(handleColor, 38.dp, PaddingValues(top = 7.dp, bottom = 3.dp))
            header()
        }
        CompositionLocalProvider(LocalBottomSheetLift provides lift) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(bottom = bottomInset)) { content() }
        }
    }
}
