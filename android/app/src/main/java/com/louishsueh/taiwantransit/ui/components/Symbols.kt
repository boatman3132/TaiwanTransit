package com.louishsueh.taiwantransit.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 圖示。名稱沿用 iOS 版的 SF Symbols 名稱，方便兩邊對照；圖形都是自己畫的（SF Symbols 只能用在 Apple 的平台上）。
 * `size` 是字級（同 iOS 的 `.font(.system(size:))`），圖示會比字級大一點。
 */
@Composable
fun Symbol(
    name: String,
    size: Number,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal,
    tint: Color = LocalContentColor.current,
    description: String? = null,
) {
    val points = size.toFloat()
    val semantics = if (description != null) modifier.semantics { contentDescription = description } else modifier
    val drawn = DrawnSymbol.named(name)
    Canvas(semantics.size((drawn.width * points).dp, (drawn.height * points).dp)) { drawSymbol(drawn, points.dp.toPx(), strokeRatio(weight), tint) }
}

/** 同 `Symbol`，但畫在別的畫布上（地圖標示）；座標單位由畫布決定 */
class SymbolImage(name: String, private val points: Float, private val weight: FontWeight = FontWeight.Normal) {
    private val drawn = DrawnSymbol.named(name)
    val size = Size(drawn.width * points, drawn.height * points)

    fun draw(scope: DrawScope, tint: Color) = scope.drawSymbol(drawn, points, strokeRatio(weight), tint)
}

/** 線條粗細（字級的幾倍） */
internal fun strokeRatio(weight: FontWeight): Float = when {
    weight.weight <= 300 -> 0.07f
    weight.weight <= 400 -> 0.092f
    weight.weight <= 500 -> 0.106f
    weight.weight <= 600 -> 0.128f
    weight.weight <= 700 -> 0.148f
    else -> 0.17f
}

/**
 * 自己畫的圖示：座標以字級為 1 單位。
 *
 * @param scale 整個圖示再放大幾倍（線條粗細不變）
 * @param lines 線條粗細是一般的幾倍：外框類的圖示線條比箭頭、勾勾細一點
 */
internal class DrawnSymbol(
    private val rawWidth: Float, private val rawHeight: Float, val scale: Float = 1f, val lines: Float = 1f, val draw: SymbolPen.() -> Unit,
) {
    val width get() = rawWidth * scale
    val height get() = rawHeight * scale

    private fun fitted(scale: Float, lines: Float) = DrawnSymbol(rawWidth, rawHeight, scale, lines, draw)

    companion object {
        /** 各圖示的大小、線條校正（倍率） */
        private val fits: Map<String, Pair<Float, Float>> = mapOf(
            "arrow.clockwise" to (0.96f to 0.86f), "arrow.down" to (0.97f to 0.95f), "arrow.left" to (0.97f to 0.93f),
            "arrow.left.arrow.right" to (0.99f to 0.92f), "arrow.left.arrow.right.square" to (0.91f to 0.88f), "arrow.right" to (0.97f to 0.93f),
            "arrow.triangle.swap" to (0.96f to 0.96f), "arrow.triangle.turn.up.right.diamond" to (1.09f to 0.86f),
            "arrow.turn.up.left" to (0.99f to 0.95f), "arrow.turn.up.right" to (0.99f to 0.95f), "arrow.up" to (0.97f to 0.94f),
            "arrow.up.arrow.down" to (0.99f to 0.91f), "arrow.up.left" to (0.96f to 0.94f), "arrow.up.right" to (0.97f to 0.94f),
            "arrow.up.right.square" to (0.85f to 0.87f), "arrow.uturn.left" to (1.0f to 0.94f), "bell" to (0.98f to 0.84f),
            "bell.fill" to (0.98f to 1.0f), "bell.slash" to (0.98f to 0.77f), "bicycle" to (1.0f to 0.78f), "bus.fill" to (0.98f to 1.0f),
            "calendar" to (0.98f to 0.97f), "checkmark" to (0.98f to 1.02f), "chevron.down" to (0.97f to 0.98f), "chevron.left" to (0.96f to 0.99f),
            "chevron.right" to (0.96f to 1.0f), "chevron.up" to (0.97f to 0.99f), "chevron.up.chevron.down" to (0.96f to 1.0f),
            "clock" to (1.01f to 0.88f), "delete.left" to (0.99f to 0.87f), "ellipsis" to (0.88f to 1.0f),
            "exclamationmark.triangle" to (1.01f to 0.87f), "figure.roll" to (0.95f to 1.0f), "figure.stairs" to (0.98f to 1.0f),
            "figure.walk.departure" to (0.98f to 1.0f), "flag.checkered" to (0.98f to 1.0f), "flag.fill" to (0.98f to 1.0f),
            "folder" to (1.0f to 0.91f), "folder.badge.plus" to (0.99f to 0.95f), "gearshape" to (1.03f to 0.78f), "heart" to (0.91f to 0.86f),
            "heart.fill" to (0.94f to 1.0f), "heart.text.square" to (0.97f to 0.9f), "info.circle" to (1.0f to 0.9f),
            "key.horizontal" to (1.0f to 0.87f), "keyboard" to (0.97f to 0.96f), "line.3.horizontal" to (0.99f to 0.85f),
            "list.bullet" to (1.01f to 0.91f), "list.bullet.rectangle" to (0.77f to 0.89f), "location" to (0.99f to 0.82f),
            "location.fill" to (0.97f to 1.0f), "location.north.line.fill" to (0.93f to 1.0f), "magnifyingglass" to (0.94f to 0.97f),
            "map" to (0.96f to 0.87f), "mappin.and.ellipse" to (0.98f to 0.97f), "mappin.slash" to (0.97f to 1.0f), "minus" to (0.88f to 0.97f),
            "number" to (0.99f to 0.95f), "paintpalette" to (0.97f to 0.89f), "plus" to (0.88f to 0.96f), "plus.circle" to (1.01f to 0.89f),
            "signpost.right" to (0.94f to 0.88f), "speaker.slash.fill" to (0.98f to 1.0f), "square.and.arrow.up" to (0.99f to 0.85f),
            "star" to (1.0f to 0.78f), "star.fill" to (0.98f to 1.0f), "train.side.front.car" to (1.04f to 1.0f),
            "train.side.rear.car" to (1.03f to 1.0f), "trash" to (0.99f to 0.85f), "trash.fill" to (0.98f to 1.0f), "xmark" to (1.04f to 0.96f),
        )

        val all: Map<String, DrawnSymbol> by lazy {
            (build() + solidSymbols() + lineSymbols()).mapValues { (name, symbol) -> fits[name]?.let { symbol.fitted(it.first, it.second) } ?: symbol }
        }

        fun named(name: String): DrawnSymbol = all[name] ?: all.getValue("info.circle")

        private fun build(): Map<String, DrawnSymbol> {
            val chevronRight = DrawnSymbol(0.58f, 0.93f) { line(0.09f to 0.08f, 0.49f to 0.465f, 0.09f to 0.85f) }
            val chevronDown = DrawnSymbol(0.93f, 0.58f) { line(0.08f to 0.09f, 0.465f to 0.49f, 0.85f to 0.09f) }
            val arrow = DrawnSymbol(1f, 1f) {
                line(0.08f to 0.5f, 0.92f to 0.5f)
                line(0.58f to 0.16f, 0.92f to 0.5f, 0.58f to 0.84f)
            }
            val diagonal = DrawnSymbol(0.9f, 0.9f) {
                line(0.12f to 0.78f, 0.78f to 0.12f)
                line(0.24f to 0.12f, 0.78f to 0.12f, 0.78f to 0.66f)
            }
            val turnRight = DrawnSymbol(1.03f, 0.86f) {
                path {
                    moveTo(0.1f, 0.77f)
                    lineTo(0.1f, 0.66f)
                    cubicTo(0.1f, 0.46f, 0.2f, 0.37f, 0.4f, 0.37f)
                    lineTo(0.92f, 0.37f)
                }
                line(0.65f to 0.09f, 0.94f to 0.37f, 0.65f to 0.65f)
            }
            val swap = DrawnSymbol(1.2f, 1.3f) {
                line(0.17f to 0.36f, 1.03f to 0.36f)
                line(0.44f to 0.105f, 0.17f to 0.36f, 0.44f to 0.615f)
                line(0.17f to 0.94f, 1.03f to 0.94f)
                line(0.76f to 0.685f, 1.03f to 0.94f, 0.76f to 1.195f)
            }
            // 資料夾：左上角有標籤，上緣下面一條線
            fun SymbolPen.folder() {
                path {
                    moveTo(0.12f, 0.24f)
                    quadraticTo(0.12f, 0.1f, 0.26f, 0.1f)
                    lineTo(0.4f, 0.1f)
                    quadraticTo(0.46f, 0.1f, 0.5f, 0.135f)
                    quadraticTo(0.56f, 0.19f, 0.63f, 0.19f)
                    lineTo(1.01f, 0.19f)
                    quadraticTo(1.14f, 0.19f, 1.14f, 0.32f)
                    lineTo(1.14f, 0.78f)
                    quadraticTo(1.14f, 0.91f, 1.01f, 0.91f)
                    lineTo(0.25f, 0.91f)
                    quadraticTo(0.12f, 0.91f, 0.12f, 0.78f)
                    close()
                }
                line(0.26f to 0.345f, 1f to 0.345f, scale = 0.8f)
            }
            fun ring(inside: SymbolPen.() -> Unit) = DrawnSymbol(1.16f, 1.16f) {
                circle(0.58f, 0.58f, 0.455f)
                inside()
            }
            return mapOf(
                "info.circle" to ring {
                    dot(0.58f, 0.355f, 0.066f)
                    line(0.49f to 0.52f, 0.59f to 0.52f, 0.59f to 0.8f, scale = 0.85f)
                    line(0.47f to 0.805f, 0.71f to 0.805f, scale = 0.85f)
                },
                "folder" to DrawnSymbol(1.26f, 1.02f) { folder() },
                "folder.badge.plus" to DrawnSymbol(1.46f, 1.06f) {
                    // 右上角的圓形加號和資料夾之間留一圈空白
                    except(Path().apply { addOval(Rect(Offset(1.17f, 0.32f), 0.31f)) }) { folder() }
                    fill {
                        fillType = PathFillType.EvenOdd
                        addOval(Rect(Offset(1.17f, 0.32f), 0.25f))
                        plus(1.17f, 0.32f, 0.15f, 0.035f)
                    }
                },
                // 折成三折的地圖
                "map" to DrawnSymbol(1.2f, 1.12f) {
                    line(
                        0.11f to 0.3f, 0.42f to 0.1f, 0.75f to 0.28f, 1.08f to 0.12f, 1.08f to 0.82f, 0.75f to 1.01f, 0.42f to 0.84f, 0.11f to 0.99f,
                        0.11f to 0.3f,
                    )
                    line(0.42f to 0.1f, 0.42f to 0.84f)
                    line(0.75f to 0.28f, 0.75f to 1.01f)
                },
                // 八個齒的齒輪
                "gearshape" to DrawnSymbol(1.16f, 1.16f) {
                    path {
                        for (i in 0 until 8) for ((degrees, r) in listOf(-25f to 0.365f, -11f to 0.485f, 11f to 0.485f, 25f to 0.365f)) {
                            val a = (i * 45 + degrees) * PI.toFloat() / 180
                            val x = 0.58f + r * cos(a)
                            val y = 0.58f + r * sin(a)
                            if (i == 0 && degrees < -20) moveTo(x, y) else lineTo(x, y)
                        }
                        close()
                    }
                    circle(0.58f, 0.58f, 0.15f)
                },
                "paintpalette" to DrawnSymbol(1.3f, 1.1f) {
                    path {
                        moveTo(0.72f, 0.1f)
                        cubicTo(1.03f, 0.1f, 1.22f, 0.26f, 1.22f, 0.43f)
                        cubicTo(1.22f, 0.6f, 1.08f, 0.66f, 0.97f, 0.69f)
                        cubicTo(0.89f, 0.71f, 0.89f, 0.75f, 0.94f, 0.8f)
                        cubicTo(1.03f, 0.9f, 0.95f, 1f, 0.7f, 1f)
                        cubicTo(0.35f, 1f, 0.09f, 0.81f, 0.09f, 0.55f)
                        cubicTo(0.09f, 0.28f, 0.36f, 0.1f, 0.72f, 0.1f)
                        close()
                    }
                    dot(0.31f, 0.55f, 0.075f)
                    dot(0.48f, 0.36f, 0.095f)
                    dot(0.73f, 0.3f, 0.08f)
                    dot(0.95f, 0.36f, 0.065f)
                    circle(0.65f, 0.71f, 0.1f)
                },
                "clock" to ring { line(0.58f to 0.27f, 0.58f to 0.6f, 0.34f to 0.6f, scale = 0.9f) },
                "plus.circle" to ring {
                    line(0.58f to 0.38f, 0.58f to 0.78f)
                    line(0.38f to 0.58f, 0.78f to 0.58f)
                },
                "arrow.clockwise" to DrawnSymbol(1f, 1.14f) {
                    arc(0.5f, 0.66f, 0.4f, 0.4f, from = 2f, sweep = 286f)
                    line(0.46f to 0.06f, 0.69f to 0.29f, 0.46f to 0.52f)
                },
                "arrow.left.arrow.right.square" to DrawnSymbol(1.1f, 1.1f) {
                    roundRect(0.1f, 0.1f, 1f, 1f, 0.13f)
                    line(0.35f to 0.41f, 0.76f to 0.41f, scale = 0.8f)
                    line(0.48f to 0.28f, 0.35f to 0.41f, 0.48f to 0.54f, scale = 0.8f)
                    line(0.35f to 0.69f, 0.76f to 0.69f, scale = 0.8f)
                    line(0.63f to 0.56f, 0.76f to 0.69f, 0.63f to 0.82f, scale = 0.8f)
                },
                // 轉彎路牌：菱形裡一個右轉箭頭
                "arrow.triangle.turn.up.right.diamond" to DrawnSymbol(1.2f, 1.2f) {
                    path { diamond(0.6f, 0.6f, 0.52f, 0.1f) }
                    path {
                        moveTo(0.45f, 0.8f)
                        lineTo(0.45f, 0.64f)
                        quadraticTo(0.45f, 0.51f, 0.58f, 0.51f)
                        lineTo(0.7f, 0.51f)
                    }
                    fill { triangle(0.7f, 0.39f, 0.87f, 0.51f, 0.7f, 0.63f) }
                },
                "arrow.triangle.turn.up.right.diamond.fill" to DrawnSymbol(1.2f, 1.2f, scale = 1.13f) {
                    val arrow = Path().apply {
                        val points = listOf(0.45f to 0.78f, 0.45f to 0.62f, 0.48f to 0.54f, 0.56f to 0.51f, 0.7f to 0.51f)
                        for ((from, to) in points.zipWithNext()) addPath(bar(from.first, from.second, to.first, to.second, 0.07f))
                        // 和線條同方向繞，重疊的地方才不會變成實心
                        triangle(0.7f, 0.63f, 0.87f, 0.51f, 0.7f, 0.39f)
                    }
                    except(arrow) {
                        fill { diamond(0.6f, 0.6f, 0.52f, 0.1f) }
                        path { diamond(0.6f, 0.6f, 0.5f, 0.1f) }
                    }
                },
                // 彎彎的路線，兩端各一個箭頭
                "arrow.triangle.swap" to DrawnSymbol(1.1f, 1.12f) {
                    path {
                        moveTo(0.18f, 0.84f)
                        lineTo(0.18f, 0.34f)
                        cubicTo(0.18f, 0.08f, 0.5f, 0.08f, 0.5f, 0.34f)
                        lineTo(0.5f, 0.78f)
                        cubicTo(0.5f, 1.04f, 0.88f, 1.04f, 0.88f, 0.78f)
                        lineTo(0.88f, 0.3f)
                    }
                    fill { triangle(0.03f, 0.8f, 0.33f, 0.8f, 0.18f, 1.06f) }
                    fill { triangle(0.73f, 0.32f, 1.03f, 0.32f, 0.88f, 0.06f) }
                },
                "chevron.right" to chevronRight,
                "chevron.left" to chevronRight.mirrored(),
                "chevron.down" to chevronDown,
                "chevron.up" to chevronDown.flipped(),
                "chevron.up.chevron.down" to DrawnSymbol(0.75f, 1.06f) {
                    line(0.08f to 0.38f, 0.375f to 0.1f, 0.67f to 0.38f)
                    line(0.08f to 0.68f, 0.375f to 0.96f, 0.67f to 0.68f)
                },
                "xmark" to DrawnSymbol(0.86f, 0.86f) {
                    line(0.1f to 0.1f, 0.76f to 0.76f)
                    line(0.76f to 0.1f, 0.1f to 0.76f)
                },
                "plus" to DrawnSymbol(0.94f, 0.94f) {
                    line(0.47f to 0.06f, 0.47f to 0.88f)
                    line(0.06f to 0.47f, 0.88f to 0.47f)
                },
                "minus" to DrawnSymbol(0.94f, 0.94f) { line(0.06f to 0.47f, 0.88f to 0.47f) },
                "checkmark" to DrawnSymbol(0.95f, 0.98f) { line(0.1f to 0.53f, 0.36f to 0.86f, 0.86f to 0.11f) },
                "magnifyingglass" to DrawnSymbol(1.1f, 1.1f) {
                    circle(0.46f, 0.46f, 0.36f)
                    line(0.73f to 0.73f, 1.01f to 1.01f)
                },
                "line.3.horizontal" to DrawnSymbol(1.1f, 0.62f) {
                    for (y in listOf(0.1f, 0.31f, 0.52f)) line(0.09f to y, 1.01f to y)
                },
                "ellipsis" to DrawnSymbol(1.1f, 0.3f) { for (x in listOf(0.15f, 0.55f, 0.95f)) dot(x, 0.15f, 0.108f) },
                "list.bullet" to DrawnSymbol(1.1f, 0.81f) {
                    for (y in listOf(0.115f, 0.405f, 0.695f)) {
                        dot(0.115f, y, 0.065f)
                        line(0.33f to y, 1f to y)
                    }
                },
                "list.bullet.rectangle" to DrawnSymbol(1.5f, 1.15f) {
                    roundRect(0.05f, 0.05f, 1.45f, 1.1f, 0.18f)
                    for ((i, y) in listOf(0.3f, 0.48f, 0.67f, 0.85f).withIndex()) {
                        dot(0.29f, y, 0.055f)
                        line(0.48f to y, (if (i % 2 == 0) 1.2f else 0.9f) to y, scale = 0.72f)
                    }
                },
                "arrow.right" to arrow,
                "arrow.left" to arrow.rotated(180f),
                "arrow.down" to arrow.rotated(90f),
                "arrow.up" to arrow.rotated(270f),
                "arrow.up.right" to diagonal,
                "arrow.up.left" to diagonal.mirrored(),
                "arrow.turn.up.right" to turnRight,
                "arrow.turn.up.left" to turnRight.mirrored(),
                "arrow.uturn.left" to DrawnSymbol(1.03f, 1f) {
                    path {
                        moveTo(0.12f, 0.36f)
                        lineTo(0.66f, 0.36f)
                        cubicTo(1.03f, 0.36f, 1.03f, 0.91f, 0.66f, 0.91f)
                        lineTo(0.36f, 0.91f)
                    }
                    line(0.38f to 0.09f, 0.1f to 0.36f, 0.38f to 0.63f)
                },
                "arrow.left.arrow.right" to swap,
                "arrow.up.arrow.down" to DrawnSymbol(1.3f, 1.2f) {
                    line(0.36f to 1.03f, 0.36f to 0.17f)
                    line(0.105f to 0.44f, 0.36f to 0.17f, 0.615f to 0.44f)
                    line(0.94f to 0.17f, 0.94f to 1.03f)
                    line(0.685f to 0.76f, 0.94f to 1.03f, 1.195f to 0.76f)
                },
                "delete.left" to DrawnSymbol(1.17f, 1f) {
                    path {
                        moveTo(0.44f, 0.09f)
                        lineTo(0.96f, 0.09f)
                        quadraticTo(1.08f, 0.09f, 1.08f, 0.21f)
                        lineTo(1.08f, 0.79f)
                        quadraticTo(1.08f, 0.91f, 0.96f, 0.91f)
                        lineTo(0.44f, 0.91f)
                        quadraticTo(0.38f, 0.91f, 0.33f, 0.86f)
                        lineTo(0.11f, 0.56f)
                        quadraticTo(0.06f, 0.5f, 0.11f, 0.44f)
                        lineTo(0.33f, 0.14f)
                        quadraticTo(0.38f, 0.09f, 0.44f, 0.09f)
                        close()
                    }
                    line(0.52f to 0.33f, 0.86f to 0.67f)
                    line(0.86f to 0.33f, 0.52f to 0.67f)
                },
                "keyboard" to DrawnSymbol(1.36f, 0.88f) {
                    roundRect(0.1f, 0.09f, 1.26f, 0.79f, 0.12f)
                    for (i in 0 until 6) for (y in listOf(0.27f, 0.43f)) dot(0.27f + 0.164f * i, y, 0.05f)
                    dot(0.27f, 0.6f, 0.05f)
                    dot(1.09f, 0.6f, 0.05f)
                    line(0.45f to 0.6f, 0.91f to 0.6f)
                },
                "arrow.up.right.square" to DrawnSymbol(1.1f, 1.1f) {
                    roundRect(0.07f, 0.07f, 1.03f, 1.03f, 0.16f)
                    line(0.36f to 0.74f, 0.72f to 0.38f)
                    line(0.42f to 0.36f, 0.74f to 0.36f, 0.74f to 0.68f)
                },
                "signpost.right" to DrawnSymbol(1.2f, 1.17f) {
                    path {
                        moveTo(0.2f, 0.22f)
                        lineTo(0.82f, 0.22f)
                        quadraticTo(0.87f, 0.22f, 0.91f, 0.26f)
                        lineTo(1.07f, 0.41f)
                        quadraticTo(1.11f, 0.45f, 1.07f, 0.49f)
                        lineTo(0.91f, 0.64f)
                        quadraticTo(0.87f, 0.68f, 0.82f, 0.68f)
                        lineTo(0.2f, 0.68f)
                        quadraticTo(0.1f, 0.68f, 0.1f, 0.58f)
                        lineTo(0.1f, 0.32f)
                        quadraticTo(0.1f, 0.22f, 0.2f, 0.22f)
                        close()
                    }
                    line(0.55f to 0.08f, 0.55f to 0.2f)
                    line(0.55f to 0.7f, 0.55f to 1.06f)
                    line(0.34f to 1.07f, 0.76f to 1.07f)
                },
                "flag.fill" to DrawnSymbol(1.13f, 1.1f) {
                    line(0.16f to 0.16f, 0.16f to 1.02f, scale = 0.85f)
                    fill {
                        moveTo(0.12f, 0.16f)
                        cubicTo(0.38f, -0.02f, 0.62f, 0.24f, 0.96f, 0.12f)
                        quadraticTo(1.02f, 0.11f, 1.02f, 0.17f)
                        lineTo(1.02f, 0.68f)
                        quadraticTo(1.02f, 0.72f, 0.98f, 0.74f)
                        cubicTo(0.66f, 0.88f, 0.42f, 0.6f, 0.12f, 0.74f)
                        close()
                    }
                },
                // 電車正面：上方目的地牌、車窗、車燈，下面是軌道
                "tram.fill" to DrawnSymbol(1.08f, 1.32f) {
                    fill {
                        fillType = PathFillType.EvenOdd
                        moveTo(0.33f, 0.05f)
                        quadraticTo(0.54f, 0.02f, 0.75f, 0.05f)
                        quadraticTo(0.88f, 0.08f, 0.91f, 0.24f)
                        quadraticTo(0.95f, 0.5f, 0.95f, 0.88f)
                        quadraticTo(0.95f, 1.04f, 0.8f, 1.04f)
                        lineTo(0.28f, 1.04f)
                        quadraticTo(0.13f, 1.04f, 0.13f, 0.88f)
                        quadraticTo(0.13f, 0.5f, 0.17f, 0.24f)
                        quadraticTo(0.2f, 0.08f, 0.33f, 0.05f)
                        close()
                        addRoundRect(RoundRect(Rect(0.39f, 0.13f, 0.69f, 0.19f), CornerRadius(0.03f)))
                        addRoundRect(RoundRect(Rect(0.23f, 0.29f, 0.85f, 0.7f), CornerRadius(0.07f)))
                        addOval(Rect(Offset(0.315f, 0.865f), 0.068f))
                        addOval(Rect(Offset(0.765f, 0.865f), 0.068f))
                    }
                    line(0.3f to 1.06f, 0.2f to 1.24f, scale = 0.95f)
                    line(0.78f to 1.06f, 0.88f to 1.24f, scale = 0.95f)
                    line(0.26f to 1.16f, 0.82f to 1.16f, scale = 0.7f)
                },
                // 公車正面：擋風玻璃、車燈、保險桿、輪子、兩側後照鏡
                "bus.fill" to DrawnSymbol(1.18f, 1.2f) {
                    fill {
                        fillType = PathFillType.EvenOdd
                        addRoundRect(RoundRect(Rect(0.12f, 0.05f, 1.06f, 1.04f), CornerRadius(0.17f)))
                        addRoundRect(RoundRect(Rect(0.23f, 0.17f, 0.95f, 0.68f), CornerRadius(0.07f)))
                        addOval(Rect(Offset(0.3f, 0.85f), 0.065f))
                        addOval(Rect(Offset(0.88f, 0.85f), 0.065f))
                        addRoundRect(RoundRect(Rect(0.45f, 0.805f, 0.73f, 0.895f), CornerRadius(0.045f)))
                    }
                    fill {
                        addRoundRect(RoundRect(Rect(0.14f, 0.95f, 0.33f, 1.16f), CornerRadius(0.05f)))
                        addRoundRect(RoundRect(Rect(0.85f, 0.95f, 1.04f, 1.16f), CornerRadius(0.05f)))
                        addRoundRect(RoundRect(Rect(0.02f, 0.25f, 0.1f, 0.52f), CornerRadius(0.04f)))
                        addRoundRect(RoundRect(Rect(1.08f, 0.25f, 1.16f, 0.52f), CornerRadius(0.04f)))
                    }
                },
                // 定位箭頭：指向右上方；「面向方向」是朝上、箭頭前面多一條短線
                "location" to DrawnSymbol(1.06f, 1.06f) { path { arrowhead() } },
                "location.fill" to DrawnSymbol(1.06f, 1.06f) {
                    fill { arrowhead() }
                    path { arrowhead() }
                },
                "location.north.fill" to DrawnSymbol(0.9f, 1.14f) {
                    fill { north(0.1f, 1.04f) }
                    path { north(0.1f, 1.04f) }
                },
                "location.north.line.fill" to DrawnSymbol(0.9f, 1.32f) {
                    fill { north(0.44f, 1.22f) }
                    path { north(0.44f, 1.22f) }
                    line(0.45f to 0.1f, 0.45f to 0.24f)
                },
                "heart" to DrawnSymbol(1.16f, 1.05f) { path { heart(0.08f, 0.09f, 1f, 0.88f) } },
                "heart.fill" to DrawnSymbol(1.16f, 1.05f) { fill { heart(0.05f, 0.06f, 1.06f, 0.94f) } },
                "heart.text.square" to DrawnSymbol(0.94f, 0.94f) {
                    roundRect(0.05f, 0.05f, 0.89f, 0.89f, 0.12f)
                    fill { heart(0.2f, 0.18f, 0.27f, 0.24f) }
                    line(0.24f to 0.55f, 0.72f to 0.55f, scale = 0.75f)
                    line(0.24f to 0.71f, 0.6f to 0.71f, scale = 0.75f)
                },
                "house.fill" to DrawnSymbol(1.22f, 1.12f) {
                    line(0.07f to 0.52f, 0.61f to 0.09f, 1.15f to 0.52f, scale = 1.05f)
                    fill { addRoundRect(RoundRect(Rect(0.92f, 0.12f, 1.05f, 0.4f), CornerRadius(0.03f))) }
                    fill {
                        fillType = PathFillType.EvenOdd
                        moveTo(0.61f, 0.27f)
                        lineTo(1.02f, 0.6f)
                        lineTo(1.02f, 0.97f)
                        quadraticTo(1.02f, 1.07f, 0.92f, 1.07f)
                        lineTo(0.3f, 1.07f)
                        quadraticTo(0.2f, 1.07f, 0.2f, 0.97f)
                        lineTo(0.2f, 0.6f)
                        close()
                        addRect(Rect(0.5f, 0.72f, 0.72f, 1.07f))
                    }
                },
                "bicycle" to DrawnSymbol(1.64f, 1.04f) {
                    circle(0.34f, 0.7f, 0.28f)
                    circle(1.3f, 0.7f, 0.28f)
                    line(0.34f to 0.7f, 0.62f to 0.36f, 1.13f to 0.36f, 0.78f to 0.7f, 0.34f to 0.7f)
                    line(0.78f to 0.7f, 0.58f to 0.2f)
                    line(0.46f to 0.17f, 0.7f to 0.17f)
                    line(1.3f to 0.7f, 1.06f to 0.09f, 0.92f to 0.09f)
                    dot(0.78f, 0.7f, 0.07f)
                },
            )
        }

        private fun Path.arrowhead() {
            moveTo(0.96f, 0.12f)
            lineTo(0.1f, 0.53f)
            lineTo(0.53f, 0.545f)
            lineTo(0.56f, 0.97f)
            close()
        }

        /** 朝上的箭頭；`top`、`bottom` 是尖端、下緣的高度 */
        private fun Path.north(top: Float, bottom: Float) {
            moveTo(0.45f, top)
            lineTo(0.12f, bottom)
            lineTo(0.45f, bottom - 0.26f)
            lineTo(0.78f, bottom)
            close()
        }

        /** 加號的外框；`r` 是中心到端點、`w` 是線條粗細的一半 */
        private fun Path.plus(x: Float, y: Float, r: Float, w: Float) {
            moveTo(x - w, y - r)
            for ((dx, dy) in listOf(w to -r, w to -w, r to -w, r to w, w to w, w to r, -w to r, -w to w, -r to w, -r to -w, -w to -w)) lineTo(x + dx, y + dy)
            close()
        }

        /** 四個角是圓的菱形；`r` 是中心到角的距離、`c` 是圓角從角往回多遠開始 */
        private fun Path.diamond(x: Float, y: Float, r: Float, c: Float) {
            moveTo(x - c, y - r + c)
            quadraticTo(x, y - r, x + c, y - r + c)
            lineTo(x + r - c, y - c)
            quadraticTo(x + r, y, x + r - c, y + c)
            lineTo(x + c, y + r - c)
            quadraticTo(x, y + r, x - c, y + r - c)
            lineTo(x - r + c, y + c)
            quadraticTo(x - r, y, x - r + c, y - c)
            close()
        }

        private fun Path.heart(x: Float, y: Float, w: Float, h: Float) {
            moveTo(x + w / 2, y + h)
            cubicTo(x + w * 0.1f, y + h * 0.72f, x, y + h * 0.5f, x, y + h * 0.3f)
            cubicTo(x, y + h * 0.1f, x + w * 0.13f, y, x + w * 0.27f, y)
            cubicTo(x + w * 0.38f, y, x + w * 0.46f, y + h * 0.06f, x + w / 2, y + h * 0.17f)
            cubicTo(x + w * 0.54f, y + h * 0.06f, x + w * 0.62f, y, x + w * 0.73f, y)
            cubicTo(x + w * 0.87f, y, x + w, y + h * 0.1f, x + w, y + h * 0.3f)
            cubicTo(x + w, y + h * 0.5f, x + w * 0.9f, y + h * 0.72f, x + w / 2, y + h)
            close()
        }
    }

    private fun mirrored() = transformed { p -> Offset(rawWidth - p.x, p.y) }
    private fun flipped() = transformed { p -> Offset(p.x, rawHeight - p.y) }
    private fun rotated(degrees: Float) = DrawnSymbol(rawWidth, rawHeight, scale, lines) {
        val base = this
        with(scope) { rotate(degrees, Offset(rawWidth * unit / 2, rawHeight * unit / 2)) { draw(SymbolPen(this, base.unit, base.stroke, base.color)) } }
    }

    private fun transformed(map: (Offset) -> Offset) = DrawnSymbol(rawWidth, rawHeight, scale, lines) {
        draw(SymbolPen(scope, unit, stroke, color, map))
    }
}

internal class SymbolPen(
    val scope: DrawScope, val unit: Float, val stroke: Float, val color: Color,
    private val map: ((Offset) -> Offset)? = null,
) {
    private fun at(x: Float, y: Float): Offset {
        val p = Offset(x, y)
        return (map?.invoke(p) ?: p) * unit
    }

    private fun style(scale: Float = 1f) = Stroke(stroke * unit * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)

    /** `width`：固定的粗細（字級的幾倍），不跟著字重變 */
    fun line(vararg points: Pair<Float, Float>, scale: Float = 1f, width: Float? = null) {
        val path = Path()
        points.forEachIndexed { i, (x, y) ->
            val p = at(x, y)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        scope.drawPath(path, color, style = if (width == null) style(scale) else Stroke(width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    fun circle(x: Float, y: Float, r: Float, width: Float? = null) =
        scope.drawCircle(color, r * unit, at(x, y), style = if (width == null) style() else Stroke(width * unit))

    fun dot(x: Float, y: Float, r: Float) = scope.drawCircle(color, r * unit, at(x, y))

    /** 橢圓的一段（角度從右邊起算，順時針） */
    fun arc(x: Float, y: Float, rx: Float, ry: Float, from: Float, sweep: Float, scale: Float = 1f) = scope.drawArc(
        color, from, sweep, useCenter = false, Offset(x - rx, y - ry) * unit, Size(rx * 2 * unit, ry * 2 * unit), style = style(scale),
    )

    /** 畫 `content`，但 `hole` 的範圍留空 */
    fun except(hole: Path, content: SymbolPen.() -> Unit) = clip(hole, ClipOp.Difference, content)

    /** 只畫 `content` 在 `area` 裡面的部分 */
    fun within(area: Path, content: SymbolPen.() -> Unit) = clip(area, ClipOp.Intersect, content)

    private fun clip(area: Path, operation: ClipOp, content: SymbolPen.() -> Unit) {
        val scaled = Path().apply {
            addPath(area)
            transform(Matrix().apply { scale(unit, unit) })
        }
        scope.clipPath(scaled, operation) { SymbolPen(this, unit, stroke, color).content() }
    }

    fun roundRect(l: Float, t: Float, r: Float, b: Float, radius: Float) = scope.drawRoundRect(
        color, Offset(l, t) * unit, Size((r - l) * unit, (b - t) * unit), CornerRadius(radius * unit), style = style(),
    )

    fun path(build: Path.() -> Unit) = drawUnit(build) { drawPath(it, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    fun fill(build: Path.() -> Unit) = drawUnit(build) { drawPath(it, color) }

    /** 路徑以字級為單位寫，畫的時候整個放大（左右相反的圖示用負的倍率） */
    private fun drawUnit(build: Path.() -> Unit, draw: DrawScope.(Path) -> Unit) {
        val origin = at(0f, 0f)
        val corner = at(1f, 1f)
        with(scope) {
            withTransform({
                translate(origin.x, origin.y)
                scale(corner.x - origin.x, corner.y - origin.y, Offset.Zero)
            }) { draw(Path().apply(build)) }
        }
    }
}

internal fun DrawScope.drawSymbol(symbol: DrawnSymbol, unit: Float, stroke: Float, color: Color) {
    symbol.draw(SymbolPen(this, unit * symbol.scale, stroke * symbol.lines / symbol.scale, color))
}
