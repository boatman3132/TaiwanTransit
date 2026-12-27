package com.louishsueh.taiwantransit.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathOperation
import kotlin.math.atan2
import kotlin.math.hypot

/** 兩點之間圓頭的粗線 */
internal fun bar(x0: Float, y0: Float, x1: Float, y1: Float, width: Float): Path {
    val length = hypot(x1 - x0, y1 - y0) + width
    val matrix = Matrix()
    matrix.translate((x0 + x1) / 2, (y0 + y1) / 2)
    matrix.rotateZ(Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat())
    return Path().apply {
        addRoundRect(RoundRect(Rect(-length / 2, -width / 2, length / 2, width / 2), CornerRadius(width / 2)))
        transform(matrix)
    }
}

/** 實心圓，中間挖空。`glyph` 以圓心為原點、字級的百分之一為單位（座標太小時路徑運算的誤差會太大） */
private fun disc(vararg glyph: Path): DrawnSymbol {
    var shape = Path().apply { addOval(Rect(Offset.Zero, 50f)) }
    for (part in glyph) shape = Path.combine(PathOperation.Difference, shape, part)
    val matrix = Matrix()
    matrix.translate(0.585f, 0.57f)
    matrix.scale(0.01f, 0.01f)
    shape.transform(matrix)
    return DrawnSymbol(1.17f, 1.14f) {
        fill {
            fillType = shape.fillType
            addPath(shape)
        }
    }
}

/** 自己畫的實心圖示（列車側面、旗子、垃圾桶…）：座標以字級為 1 單位 */
internal fun solidSymbols(): Map<String, DrawnSymbol> = mapOf(
    "xmark.circle.fill" to disc(bar(-15.5f, -15.5f, 15.5f, 15.5f, 8.5f), bar(15.5f, -15.5f, -15.5f, 15.5f, 8.5f)),
    "checkmark.circle.fill" to disc(bar(-19f, 3.5f, -5.8f, 19f, 8.5f), bar(-5.8f, 19f, 19f, -17f, 8.5f)),
    "info.circle.fill" to disc(
        Path().apply { addOval(Rect(Offset(-0.5f, -24f), 6.5f)) },
        bar(-9f, -5f, 1f, -5f, 8f), bar(1f, -5f, 1f, 24f, 8f), bar(-9.5f, 24.5f, 11.5f, 24.5f, 8f),
    ),
    // 列車側面：車頭朝右，擋風玻璃是斜的
    "train.side.front.car" to DrawnSymbol(1.4f, 0.86f) {
        fill {
            fillType = PathFillType.EvenOdd
            moveTo(0.17f, 0.05f)
            lineTo(0.72f, 0.05f)
            cubicTo(1.0f, 0.05f, 1.12f, 0.34f, 1.27f, 0.47f)
            cubicTo(1.42f, 0.62f, 1.34f, 0.81f, 1.14f, 0.81f)
            lineTo(0.17f, 0.81f)
            quadraticTo(0.06f, 0.81f, 0.06f, 0.7f)
            lineTo(0.06f, 0.16f)
            quadraticTo(0.06f, 0.05f, 0.17f, 0.05f)
            close()
            moveTo(0.59f, 0.22f)
            lineTo(0.78f, 0.22f)
            cubicTo(0.93f, 0.22f, 1.0f, 0.34f, 1.1f, 0.44f)
            quadraticTo(1.12f, 0.48f, 1.07f, 0.48f)
            lineTo(0.61f, 0.48f)
            quadraticTo(0.57f, 0.48f, 0.57f, 0.44f)
            lineTo(0.57f, 0.24f)
            quadraticTo(0.57f, 0.22f, 0.59f, 0.22f)
            close()
        }
    },
    "train.side.rear.car" to DrawnSymbol(1.3f, 0.86f) {
        fill {
            fillType = PathFillType.EvenOdd
            moveTo(0.33f, 0.05f)
            lineTo(1.14f, 0.05f)
            quadraticTo(1.25f, 0.05f, 1.25f, 0.16f)
            lineTo(1.25f, 0.7f)
            quadraticTo(1.25f, 0.81f, 1.14f, 0.81f)
            lineTo(0.16f, 0.81f)
            quadraticTo(0.05f, 0.81f, 0.05f, 0.7f)
            lineTo(0.05f, 0.52f)
            lineTo(0.18f, 0.15f)
            quadraticTo(0.21f, 0.05f, 0.33f, 0.05f)
            close()
            moveTo(0.27f, 0.22f)
            lineTo(0.38f, 0.22f)
            lineTo(0.38f, 0.47f)
            lineTo(0.19f, 0.47f)
            close()
            box(0.52f, 0.22f, 1.08f, 0.47f, 0.04f)
        }
    },
    // 格子旗
    "flag.checkered" to DrawnSymbol(1.02f, 1.08f) {
        line(0.13f to 0.13f, 0.13f to 1.0f, scale = 0.8f)
        path {
            moveTo(0.13f, 0.16f)
            cubicTo(0.38f, 0.02f, 0.6f, 0.24f, 0.93f, 0.13f)
            lineTo(0.93f, 0.66f)
            cubicTo(0.6f, 0.78f, 0.38f, 0.54f, 0.13f, 0.7f)
        }
        fill {
            for ((column, row) in listOf(0 to 1, 1 to 0, 1 to 2, 2 to 1, 3 to 0, 3 to 2)) {
                val l = 0.13f + 0.2f * column
                val lift = listOf(0f, -0.02f, 0.03f, 0.01f)[column]
                addRect(Rect(l, 0.13f + lift + 0.19f * row, l + 0.2f, 0.13f + lift + 0.19f * (row + 1)))
            }
        }
    },
    // 垃圾桶：蓋子、提把、三條線
    "trash" to DrawnSymbol(1.04f, 1.18f) {
        line(0.07f to 0.28f, 0.97f to 0.28f)
        line(0.35f to 0.26f, 0.35f to 0.09f, 0.69f to 0.09f, 0.69f to 0.26f)
        line(0.17f to 0.3f, 0.22f to 1.09f, 0.82f to 1.09f, 0.87f to 0.3f)
        line(0.37f to 0.45f, 0.39f to 0.92f, scale = 0.75f)
        line(0.52f to 0.45f, 0.52f to 0.92f, scale = 0.75f)
        line(0.67f to 0.45f, 0.65f to 0.92f, scale = 0.75f)
    },
    "trash.fill" to DrawnSymbol(1.04f, 1.18f) {
        line(0.07f to 0.28f, 0.97f to 0.28f)
        line(0.35f to 0.26f, 0.35f to 0.09f, 0.69f to 0.09f, 0.69f to 0.26f)
        fill {
            fillType = PathFillType.EvenOdd
            moveTo(0.13f, 0.28f)
            lineTo(0.91f, 0.28f)
            lineTo(0.87f, 1.03f)
            quadraticTo(0.86f, 1.13f, 0.76f, 1.13f)
            lineTo(0.28f, 1.13f)
            quadraticTo(0.18f, 1.13f, 0.17f, 1.03f)
            close()
            box(0.33f, 0.44f, 0.4f, 0.95f, 0.035f)
            box(0.485f, 0.44f, 0.555f, 0.95f, 0.035f)
            box(0.64f, 0.44f, 0.71f, 0.95f, 0.035f)
        }
    },
)
