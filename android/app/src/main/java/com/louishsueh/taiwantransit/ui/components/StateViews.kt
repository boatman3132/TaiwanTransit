package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 轉圈圈（同 iOS）：8 根放射線，每 0.1 秒亮下一根，亮過的慢慢變淡。`size` 是直徑，一般 20、小的 14 */
@Composable
fun Spinner(modifier: Modifier = Modifier, size: Int = 20, color: Color = theme.accent, description: String = "載入中") {
    val turn = rememberInfiniteTransition(label = "spinner").animateFloat(0f, 16f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "spinner")
    // 一圈分 16 步，只有換一步時才重畫
    val step by remember(turn) { derivedStateOf { turn.value.toInt() % 16 } }
    Canvas(modifier.size(size.dp).semantics { contentDescription = description }) {
        drawSpokes(color) { i -> maxOf(0.27f, 0.84f - 0.0715f * ((step - 2 * i + 16) % 16)) }
    }
}

/** 畫 8 根放射線；`alpha(i)` 是從正上方順時針數第 i 根的濃度 */
internal fun DrawScope.drawSpokes(color: Color, alpha: (Int) -> Float) {
    val radius = size.minDimension / 2
    val isSmall = size.minDimension < 18.dp.toPx()
    val width = size.minDimension / if (isSmall) 7 else 8
    val length = size.minDimension * if (isSmall) 0.286f else 0.331f
    for (i in 0 until 8) rotate(i * 45f) {
        drawLine(
            color, Offset(center.x, center.y - radius + width / 2), Offset(center.x, center.y - radius + length - width / 2),
            strokeWidth = width, cap = StrokeCap.Round, alpha = alpha(i),
        )
    }
}

@Composable
fun LoadingStateView(modifier: Modifier = Modifier, text: String = "載入中…") = Column(
    modifier.fillMaxWidth().heightIn(min = 160.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Spinner()
    Text(text, color = secondaryText, style = TextStyles.footnote)
}

@Composable
fun ErrorStateView(message: String, modifier: Modifier = Modifier, retry: (() -> Unit)? = null) {
    val router = app.router
    val needsCredentials = message == TransitError.NeedsCredentials.message || message == TransitError.Unauthorized.message
    Column(
        modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 180.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol(if (needsCredentials) "key.horizontal" else "exclamationmark.triangle", 32, tint = secondaryText)
        Text(message, Modifier.padding(horizontal = 24.dp), color = secondaryText, style = TextStyles.subheadline.paragraph, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (retry != null) BorderedButton("重試", onClick = retry)
            if (needsCredentials) ProminentButton("前往設定", onClick = { router.openSettings(Destination.TDXSettings) })
        }
    }
}

@Composable
fun EmptyStateView(symbol: String, title: String, message: String? = null, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().heightIn(min = 200.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Symbol(symbol, 36, tint = colors.tertiaryLabel)
    Text(title, color = secondaryText, style = TextStyles.headline)
    if (message != null) {
        Text(message, Modifier.padding(horizontal = 32.dp), color = secondaryText, style = TextStyles.footnote.paragraph, textAlign = TextAlign.Center)
    }
}

/** 頁面底部的「N 秒後更新」。 */
@Composable
fun RefreshFooter(countdown: Int, lastUpdated: Instant? = null, source: String? = null, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
) {
    val style = TextStyles.caption2.monospacedDigit
    val color = colors.secondaryLabel
    Symbol("arrow.clockwise", 11, tint = color)
    Text(if (countdown > 0) "$countdown 秒後更新" else "更新中…", color = color, style = style)
    if (lastUpdated != null) Text("・${Fmt.time(lastUpdated)} 已更新", color = color, style = style)
    if (source != null) Text("・$source", color = color, style = style)
}

/** 頂部提示訊息。 */
@Composable
fun ToastView(message: String, modifier: Modifier = Modifier) = Box(modifier.padding(horizontal = 24.dp)) {
    Text(
        message,
        Modifier
            .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = Color.White, style = TextStyles.subheadline.paragraph, textAlign = TextAlign.Center,
    )
}

/**
 * 示範資料提示列。
 *
 * @param destination 點了打開哪一個設定頁；null 是設定的首頁（有好幾種來源可以選時）
 * @param dismissesSheet 放在抽屜裡時先關閉抽屜再打開設定頁，避免抽屜蓋在設定頁上
 */
@Composable
fun DemoBanner(
    modifier: Modifier = Modifier,
    text: String = "目前顯示示範資料（非真實班次）。設定 TDX 金鑰後即可查詢即時資料。",
    destination: Destination? = Destination.TDXSettings,
    dismissesSheet: Boolean = false,
) {
    val environment = app
    val dismiss = LocalDismiss.current
    val color = colorHex("#7A5B00")
    Row(
        modifier
            .fillMaxWidth()
            .press {
                if (dismissesSheet) {
                    dismiss()
                    environment.scope.launch {
                        delay(350)
                        environment.router.openSettings(destination)
                    }
                } else {
                    environment.router.openSettings(destination)
                }
            }
            .background(colorHex("#FFF4CC"), RoundedCornerShape(10.dp))
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol("info.circle.fill", 13, tint = color)
        // 文字和箭頭之間是兩個間距
        Text(text, Modifier.weight(1f).padding(end = 8.dp), color = color, style = TextStyles.footnote.paragraph)
        Symbol("chevron.right", 12, Modifier.padding(top = 1.3.dp), tint = color)
    }
}

/** 每 `seconds` 秒更新一次的現在時間；所有地方都在同一個時刻一起更新 */
@Composable
fun rememberClock(seconds: Int): State<Instant> {
    val active = LocalPageActive.current
    return produceState(Instant.now(), seconds, active) {
        value = Instant.now()
        while (active) {
            val step = seconds * 1000L
            delay(step - System.currentTimeMillis() % step)
            value = Instant.now()
        }
    }
}

/** App 是不是在前景（`ON_START` 到 `ON_STOP`） */
@Composable
fun rememberIsForeground(): Boolean {
    val owner = LocalLifecycleOwner.current
    var isForeground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isForeground = true
                Lifecycle.Event.ON_STOP -> isForeground = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return isForeground
}

/**
 * 離開 App（進到背景）再回來時執行一次，例如立刻重新查詢到站時間，不用等倒數完。
 * 只是拉下通知中心不算離開。
 */
@Composable
fun OnReturnToForeground(action: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(action)
    DisposableEffect(owner) {
        var wasInBackground = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) wasInBackground = true
            if (event == Lifecycle.Event.ON_START && wasInBackground) {
                wasInBackground = false
                current()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

/** 圓點分隔用的小圓 */
@Composable
fun ColorDot(color: Color, size: Int, modifier: Modifier = Modifier) = Box(modifier.size(size.dp).background(color, CircleShape))

/** 在事件處理裡啟動工作用的範圍（頁面關掉就取消） */
@Composable
fun rememberScope() = rememberCoroutineScope()
