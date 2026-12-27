package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 往下拉重新整理（iOS 的 `.refreshable`）：內容跟著手指往下移，露出上面的轉圈圈；拉得夠遠就開始更新，不必放開。
 * 裡面要放可以捲動的內容。
 */
@Composable
fun Refreshable(onRefresh: suspend () -> Unit, modifier: Modifier = Modifier, topInset: Dp = 0.dp, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val refresh by rememberUpdatedState(onRefresh)
    val pull = remember(scope, density, haptic) {
        PullToRefresh(scope, density) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            refresh()
        }
    }
    // 內容快要彈回原位時轉圈圈就消失，不會留在文字後面
    val isPulled by remember(pull) { derivedStateOf { pull.points > 4 } }
    Box(modifier.clipToBounds().onSizeChanged { pull.height = it.height.toFloat() }.nestedScroll(pull)) {
        if (isPulled) RefreshSpinner(pull, Modifier.align(Alignment.TopCenter).offset(y = topInset + 15.dp))
        Box(Modifier.offset { IntOffset(0, pull.offset.roundToInt()) }, content = content)
    }
}

/** 拉動的狀態。前 60 點跟著手指走，之後越拉越緊（同 `UIScrollView`） */
private class PullToRefresh(private val scope: CoroutineScope, private val density: Float, private val refresh: suspend () -> Unit) : NestedScrollConnection {
    /** 內容往下移了多少（像素） */
    var offset by mutableFloatStateOf(0f)
        private set
    var isRefreshing by mutableStateOf(false)
        private set

    /** 可捲動內容的高度，決定拉起來多緊 */
    var height = 0f

    /** 手指拉了多遠（像素） */
    private var travel = 0f
    private var isDragging = false

    /** 這次拖曳已經更新過了：同一次拖曳只更新一次 */
    private var hasTriggered = false
    private var settling: Job? = null

    /** 往下移了幾 dp */
    val points: Float get() = offset / density
    private val rest: Float get() = REST * density

    private fun drag(amount: Float) {
        if (!isDragging) {
            isDragging = true
            hasTriggered = isRefreshing
            settling?.cancel()
            travel = travel(offset)
        }
        travel = max(0f, travel + amount)
        offset = offset(travel)
        if (points >= TRIGGER && !hasTriggered) {
            hasTriggered = true
            isRefreshing = true
            scope.launch {
                try {
                    refresh()
                } finally {
                    isRefreshing = false
                    if (!isDragging) settle(0f)
                }
            }
        }
    }

    private fun offset(travel: Float): Float {
        val extra = travel - rest
        if (extra <= 0) return travel
        val d = max(height, 1f)
        return rest + (1 - 1 / (extra * TIGHTNESS / d + 1)) * d
    }

    private fun travel(offset: Float): Float {
        val extra = offset - rest
        if (extra <= 0) return offset
        val d = max(height, extra + 1)
        return rest + extra / (d - extra) * d / TIGHTNESS
    }

    private fun settle(to: Float) {
        settling?.cancel()
        settling = scope.launch { animate(offset, to, animationSpec = tween(650, easing = decay)) { value, _ -> offset = value } }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y >= 0 || offset <= 0) return Offset.Zero
        val before = if (isDragging) travel else travel(offset)
        drag(available.y)
        return Offset(0f, travel - before)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
        drag(available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        isDragging = false
        if (offset <= 0) return Velocity.Zero
        settle(if (isRefreshing) min(rest, offset) else 0f)
        return available
    }

    private companion object {
        /** 更新時內容停在往下移幾 dp 的地方 */
        const val REST = 60f

        /** 拉到幾 dp 就開始更新 */
        const val TRIGGER = 80f
        const val TIGHTNESS = 0.55f

        /** 每 1/60 秒走完剩下的 14 % */
        val decay = Easing { (1 - exp(-5.6f * it)) / (1 - exp(-5.6f)) }
    }
}

/** 內容上方的轉圈圈：拉動時 8 根放射線順時針一根一根出現，開始更新後轉動 */
@Composable
private fun RefreshSpinner(pull: PullToRefresh, modifier: Modifier) {
    var time by remember { mutableFloatStateOf(-1f) }
    if (pull.isRefreshing || time >= 0) LaunchedEffect(pull.isRefreshing) {
        // 更新完、內容彈回去的途中繼續轉
        val start = withFrameMillis { it } - (max(0f, time) * 1000).toLong()
        while (true) withFrameMillis { time = (it - start) / 1000f }
    }
    val color = colors.label.copy(alpha = 0.59f)
    Canvas(modifier.size(30.dp).semantics { contentDescription = "正在更新" }) {
        val t = time
        if (t < 0) {
            val points = pull.points
            drawSpokes(color) { i -> ((points - 42 - 8 * i) / 60).coerceIn(0f, 1f) }
        } else rotate(min(t, 1f) * 20) {
            // 一開始每根一樣深，一秒內變成由深到淺
            drawSpokes(color) { i ->
                val age = ((t / 0.1f - i) % 8 + 8) % 8
                1 + min(t, 1f) * (max(0.1f, 0.65f - 0.08f * age) - 1)
            }
        }
    }
}
