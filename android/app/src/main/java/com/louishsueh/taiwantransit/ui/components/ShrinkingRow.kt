package com.louishsueh.taiwantransit.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ShrinkingRow {
    /** 要縮小成幾倍才放得下（放得下時是 1） */
    fun scale(widths: List<Float>, gaps: Float, available: Float): Float {
        val total = widths.sum()
        if (total <= 0f || total + gaps <= available) return 1f
        return max(0f, available - gaps) / total
    }
}

/**
 * 排成一行的內容：放不下時整行等比例縮小，不會只擠扁其中一個。高度維持原來的，左右兩欄的列高才會一致。
 *
 * @param pinsLast 最後一個靠右對齊
 * @param alignsBaseline 依文字基線對齊；預設上下置中
 */
@Composable
fun ShrinkingRow(
    spacing: Dp, pinsLast: Boolean, modifier: Modifier = Modifier, alignsBaseline: Boolean = false, content: @Composable () -> Unit,
) = Layout(content, modifier) { measurables, constraints ->
    val items = measurables.map { it.measure(Constraints()) }
    val widths = items.map { it.width.toFloat() }
    val gap = spacing.toPx()
    val gaps = gap * max(0, items.size - 1)
    val ideal = ceil(widths.sum() + gaps).toInt()
    val width = if (pinsLast && constraints.hasBoundedWidth) constraints.maxWidth else min(ideal, constraints.maxWidth)
    val scale = ShrinkingRow.scale(widths, gaps, width.toFloat())

    /** 對齊線到上緣的距離 */
    fun line(item: Placeable): Float {
        val baseline = item[FirstBaseline]
        return if (alignsBaseline && baseline != AlignmentLine.Unspecified) baseline.toFloat() else item.height / 2f
    }
    val above = items.maxOfOrNull { line(it) } ?: 0f
    val below = items.maxOfOrNull { it.height - line(it) } ?: 0f
    val height = ceil(above + below).toInt()
    layout(constraints.constrainWidth(width), constraints.constrainHeight(height)) {
        // 縮小後在原本的高度裡上下置中
        val center = height / 2f + (above - below) / 2 * scale
        var x = 0f
        for ((i, item) in items.withIndex()) {
            val shown = item.width * scale
            if (pinsLast && i == items.lastIndex) x = max(x, width - shown)
            val top = (center - line(item)).roundToInt()
            if (scale == 1f) item.place(x.roundToInt(), top)
            else item.placeWithLayer(x.roundToInt(), top) {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, if (item.height > 0) line(item) / item.height else 0.5f)
            }
            x += shown + gap
        }
    }
}
