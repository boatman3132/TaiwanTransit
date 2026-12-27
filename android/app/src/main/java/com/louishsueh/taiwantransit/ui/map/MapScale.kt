package com.louishsueh.taiwantransit.ui.map

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** 比例尺的刻度：每一格 `step` 公尺，共 `count` 格 */
data class MapRuler(val step: Double, val count: Int) {
    val total: Double get() = step * count

    /** 每個刻度的數字；單位寫在最後一個後面 */
    val labels: List<String>
        get() {
            val unit = if (total >= 1000) 1000 else 1
            return (0..count).map { String.format(Locale.US, "%.2f", step * it / unit).trimEnd('0').trimEnd('.') }
        }
    val unitName: String get() = if (total >= 1000) "公里" else "公尺"

    companion object {
        /** 總長不超過 `width` 點的刻度裡最長的：2 或 3 格，每格是 1、2.5、5 的 10 的次方倍 */
        fun fitting(metersPerPoint: Double, width: Double = 130.0): MapRuler {
            val room = metersPerPoint * width
            val power = floor(log10(room))
            return (-1..0).flatMap { p -> listOf(1.0, 2.5, 5.0).flatMap { s -> listOf(2, 3).map { MapRuler(s * 10.0.pow(power + p), it) } } }
                .filter { it.total <= room }.maxBy { it.total }
        }
    }
}

/** 尺的左端離元件左緣的距離：「0」以左端為中心，左半邊要有地方寫 */
internal val mapScaleInset = 10.dp

/** 比例尺：使用者縮放地圖時出現，停下來就淡出 */
@Composable
fun MapScale(controller: MapController, modifier: Modifier = Modifier) {
    val isShown = controller.isZooming
    val opacity by animateFloatAsState(if (isShown) 1f else 0f, tween(if (isShown) 150 else 300), label = "scale")
    if (opacity == 0f) return
    val dark = colors.isDark
    // 深淺相間的格子；淺色模式從深的開始，深色模式相反
    val (first, second) = if (dark) Color.White.copy(alpha = 0.6f) to Color.Black.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.6f) to Color.White.copy(alpha = 0.85f)
    Canvas(modifier.size(180.dp, 20.dp).graphicsLayer { alpha = opacity }) {
        val scale = controller.metersPerPoint
        val ruler = MapRuler.fitting(scale)
        val start = mapScaleInset.toPx()
        val segment = (ruler.step / scale).toFloat().dp.toPx()
        val bar = Rect(start, 15.dp.toPx(), start + segment * ruler.count, 19.dp.toPx())
        val shape = Path().apply { addRoundRect(RoundRect(bar, CornerRadius(bar.height / 2))) }
        clipPath(shape) {
            for (i in 0 until ruler.count) {
                drawRect(if (i % 2 == 0) first else second, Offset(start + segment * i, bar.top), Size(segment, bar.height))
            }
        }
        val line = 1.dp.toPx()
        drawRoundRect(
            Color.Black.copy(alpha = 0.8f), Offset(bar.left - line / 2, bar.top - line / 2), Size(bar.width + line, bar.height + line), CornerRadius((bar.height + line) / 2), Stroke(line),
        )
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10.dp.toPx()
            strokeWidth = 1.8.dp.toPx()
            strokeJoin = Paint.Join.ROUND
            typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT
        }
        val labels = ruler.labels
        labels.forEachIndexed { i, label ->
            val x = start + segment * i - text.measureText(label) / 2
            val string = if (i == labels.lastIndex) "$label ${ruler.unitName}" else label
            // 先描邊再填色，壓在地圖的線條上也看得清楚
            text.style = Paint.Style.STROKE
            text.color = (if (dark) Color.Black.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.6f)).toArgb()
            drawContext.canvas.nativeCanvas.drawText(string, x, 10.4.dp.toPx(), text)
            text.style = Paint.Style.FILL
            text.color = (if (dark) Color.White else Color.Black.copy(alpha = 0.8f)).toArgb()
            drawContext.canvas.nativeCanvas.drawText(string, x, 10.4.dp.toPx(), text)
        }
    }
}
