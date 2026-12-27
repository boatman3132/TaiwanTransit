package com.louishsueh.taiwantransit.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 自己畫的圖示（鈴鐺、星星、行事曆、走路的人…）：座標以字級為 1 單位 */
internal fun lineSymbols(): Map<String, DrawnSymbol> = mapOf(
    "bell" to DrawnSymbol(1.06f, 1.12f) { bellOutline() },
    "bell.fill" to DrawnSymbol(1.06f, 1.12f) {
        path { bell() }
        fill { bell() }
        fill {
            moveTo(0.38f, 0.92f)
            lineTo(0.68f, 0.92f)
            quadraticTo(0.66f, 1.07f, 0.53f, 1.07f)
            quadraticTo(0.4f, 1.07f, 0.38f, 0.92f)
            close()
        }
    },
    "bell.slash" to DrawnSymbol(1.06f, 1.12f) {
        except(bar(0.12f, 0.05f, 1.02f, 0.95f, 0.13f)) { bellOutline() }
        line(0.07f to 0.1f, 0.97f to 1f)
    },
    "star" to DrawnSymbol(1.2f, 1.16f) { path { star5(0.6f, 0.63f, 0.53f) } },
    "star.fill" to DrawnSymbol(1.2f, 1.16f) {
        path { star5(0.6f, 0.63f, 0.53f) }
        fill { star5(0.6f, 0.63f, 0.53f) }
    },
    // 上緣是實心的標題，下面是日期
    "calendar" to DrawnSymbol(1.1f, 1f) {
        roundRect(0.1f, 0.09f, 1f, 0.91f, 0.13f)
        fill {
            moveTo(0.06f, 0.28f)
            lineTo(0.06f, 0.2f)
            quadraticTo(0.06f, 0.05f, 0.21f, 0.05f)
            lineTo(0.89f, 0.05f)
            quadraticTo(1.04f, 0.05f, 1.04f, 0.2f)
            lineTo(1.04f, 0.28f)
            close()
        }
        fill {
            for ((row, columns) in listOf(1..3, 0..3, 0..2).withIndex()) for (column in columns) {
                box(0.275f + 0.158f * column, 0.375f + 0.158f * row, 0.35f + 0.158f * column, 0.45f + 0.158f * row, 0.018f)
            }
        }
    },
    "exclamationmark.triangle" to DrawnSymbol(1.12f, 1.02f) {
        path {
            moveTo(0.47f, 0.16f)
            quadraticTo(0.56f, 0.02f, 0.65f, 0.16f)
            lineTo(1f, 0.78f)
            quadraticTo(1.07f, 0.93f, 0.92f, 0.93f)
            lineTo(0.2f, 0.93f)
            quadraticTo(0.05f, 0.93f, 0.12f, 0.78f)
            close()
        }
        line(0.56f to 0.36f, 0.56f to 0.61f)
        dot(0.56f, 0.765f, 0.055f)
    },
    "square.and.arrow.up" to DrawnSymbol(1f, 1.22f) {
        path {
            moveTo(0.33f, 0.43f)
            lineTo(0.24f, 0.43f)
            quadraticTo(0.1f, 0.43f, 0.1f, 0.57f)
            lineTo(0.1f, 0.98f)
            quadraticTo(0.1f, 1.12f, 0.24f, 1.12f)
            lineTo(0.76f, 1.12f)
            quadraticTo(0.9f, 1.12f, 0.9f, 0.98f)
            lineTo(0.9f, 0.57f)
            quadraticTo(0.9f, 0.43f, 0.76f, 0.43f)
            lineTo(0.67f, 0.43f)
        }
        line(0.5f to 0.1f, 0.5f to 0.76f)
        line(0.31f to 0.28f, 0.5f to 0.1f, 0.69f to 0.28f)
    },
    // 鉛筆：細長的筆身，尾端是橡皮擦
    "pencil" to DrawnSymbol(0.94f, 0.94f) {
        fill {
            moveTo(0.09f, 0.86f)
            lineTo(0.16f, 0.69f)
            lineTo(0.66f, 0.19f)
            lineTo(0.77f, 0.3f)
            lineTo(0.27f, 0.8f)
            close()
        }
        fill {
            moveTo(0.7f, 0.15f)
            lineTo(0.75f, 0.1f)
            quadraticTo(0.8f, 0.06f, 0.85f, 0.11f)
            quadraticTo(0.9f, 0.16f, 0.86f, 0.21f)
            lineTo(0.81f, 0.26f)
            close()
        }
    },
    "number" to DrawnSymbol(1f, 1.04f) {
        line(0.42f to 0.09f, 0.27f to 0.95f)
        line(0.76f to 0.09f, 0.61f to 0.95f)
        line(0.13f to 0.36f, 0.9f to 0.36f)
        line(0.1f to 0.68f, 0.87f to 0.68f)
    },
    "speaker.wave.2.fill" to DrawnSymbol(1.2f, 0.98f) {
        speaker(0.06f)
        arc(0.5f, 0.49f, 0.26f, 0.26f, from = -42f, sweep = 84f, scale = 0.9f)
        arc(0.5f, 0.49f, 0.6f, 0.52f, from = -42f, sweep = 84f, scale = 0.9f)
    },
    "speaker.slash.fill" to DrawnSymbol(1.02f, 1.04f) {
        except(bar(0.12f, 0.05f, 0.97f, 0.9f, 0.13f)) { speaker(0.14f, 0.03f) }
        line(0.08f to 0.1f, 0.93f to 0.95f, scale = 0.85f)
    },
    // 圖釘插在圓圈裡
    "mappin" to DrawnSymbol(0.47f, 1.14f) { pin(0.235f, 0.185f, 1.1f) },
    "mappin.and.ellipse" to DrawnSymbol(1.02f, 1.18f) {
        pin(0.51f, 0.17f, 0.96f)
        arc(0.51f, 0.94f, 0.415f, 0.165f, from = -56f, sweep = 292f)
    },
    "mappin.slash" to DrawnSymbol(0.87f, 1.14f) {
        except(bar(0.12f, 0.22f, 0.84f, 0.87f, 0.12f)) { pin(0.43f, 0.185f, 1.1f) }
        line(0.07f to 0.26f, 0.79f to 0.92f, scale = 0.9f)
    },
    // 兩個箭頭繞成一圈
    "arrow.triangle.2.circlepath" to DrawnSymbol(1.28f, 1.1f) {
        arc(0.64f, 0.55f, 0.455f, 0.455f, from = -150f, sweep = 133f)
        arc(0.64f, 0.55f, 0.455f, 0.455f, from = 30f, sweep = 133f)
        fill { triangle(0.93f, 0.46f, 1.23f, 0.46f, 1.08f, 0.68f) }
        fill { triangle(0.05f, 0.64f, 0.35f, 0.64f, 0.2f, 0.42f) }
    },
    "fork.knife" to DrawnSymbol(0.8f, 1.24f) {
        for (x in listOf(0.1f, 0.225f, 0.35f)) line(x to 0.09f, x to 0.4f, scale = 0.7f)
        fill {
            moveTo(0.065f, 0.37f)
            lineTo(0.385f, 0.37f)
            quadraticTo(0.385f, 0.55f, 0.28f, 0.59f)
            lineTo(0.17f, 0.59f)
            quadraticTo(0.065f, 0.55f, 0.065f, 0.37f)
            close()
        }
        line(0.225f to 0.56f, 0.225f to 1.12f, scale = 1.25f)
        fill {
            moveTo(0.68f, 0.06f)
            quadraticTo(0.5f, 0.24f, 0.5f, 0.6f)
            quadraticTo(0.5f, 0.68f, 0.58f, 0.7f)
            lineTo(0.58f, 1.12f)
            quadraticTo(0.59f, 1.18f, 0.655f, 1.18f)
            quadraticTo(0.73f, 1.18f, 0.73f, 1.1f)
            lineTo(0.73f, 0.1f)
            quadraticTo(0.73f, 0.03f, 0.68f, 0.06f)
            close()
        }
    },
    // 橫放的鑰匙：左邊是齒，右邊是圓柄
    "key.horizontal" to DrawnSymbol(1.32f, 0.76f) {
        path {
            moveTo(0.715f, 0.24f)
            lineTo(0.21f, 0.24f)
            lineTo(0.09f, 0.37f)
            lineTo(0.21f, 0.5f)
            lineTo(0.31f, 0.41f)
            lineTo(0.41f, 0.5f)
            lineTo(0.51f, 0.41f)
            lineTo(0.61f, 0.5f)
            lineTo(0.715f, 0.5f)
            arcTo(Rect(Offset(0.94f, 0.37f), 0.28f), 152f, -304f, false)
            close()
        }
        dot(1.04f, 0.37f, 0.068f)
    },
    // 公車正面，擋風玻璃是實心的
    "bus" to DrawnSymbol(1.2f, 1.24f) {
        roundRect(0.17f, 0.09f, 1.03f, 1.03f, 0.13f)
        fill { box(0.25f, 0.2f, 0.95f, 0.69f, 0.06f) }
        dot(0.33f, 0.86f, 0.055f)
        dot(0.87f, 0.86f, 0.055f)
        line(0.51f to 0.86f, 0.69f to 0.86f, scale = 0.9f)
        fill { box(0.18f, 1.02f, 0.35f, 1.18f, 0.05f) }
        fill { box(0.85f, 1.02f, 1.02f, 1.18f, 0.05f) }
        fill { box(0.05f, 0.24f, 0.115f, 0.52f, 0.03f) }
        fill { box(1.085f, 0.24f, 1.15f, 0.52f, 0.03f) }
    },
    // 地球：亞洲、澳洲朝正面
    "globe.asia.australia.fill" to DrawnSymbol(1.1f, 1.1f) {
        within(Path().apply { addOval(Rect(Offset(0.55f, 0.55f), 0.49f)) }) {
            fill {
                moveTo(0f, 0f)
                lineTo(0.78f, 0.05f)
                lineTo(0.79f, 0.26f)
                lineTo(0.66f, 0.38f)
                lineTo(0.56f, 0.4f)
                quadraticTo(0.66f, 0.56f, 0.45f, 0.6f)
                quadraticTo(0.49f, 0.74f, 0.4f, 0.73f)
                lineTo(0.26f, 0.6f)
                lineTo(0.17f, 0.74f)
                lineTo(0f, 0.8f)
                close()
            }
            fill {
                moveTo(0.57f, 0.77f)
                lineTo(0.66f, 0.71f)
                quadraticTo(0.7f, 0.58f, 0.8f, 0.63f)
                lineTo(0.85f, 0.67f)
                lineTo(1.1f, 0.66f)
                lineTo(1.1f, 1.1f)
                lineTo(0.72f, 0.95f)
                lineTo(0.62f, 0.93f)
                close()
            }
            line(0.68f to 0.49f, 0.76f to 0.42f, width = 0.065f)
            line(0.535f to 0.72f, 0.55f to 0.66f, width = 0.065f)
            line(0.35f to 0.77f, 0.44f to 0.81f, width = 0.05f)
        }
        circle(0.55f, 0.55f, 0.468f, width = 0.066f)
    },
    "figure.walk" to DrawnSymbol(0.86f, 1.2f) { walker() },
    // 從門口走出來的人
    "figure.walk.departure" to DrawnSymbol(1.16f, 1.2f) {
        line(0.1f to 0.08f, 0.1f to 1.12f, width = 0.088f)
        walker(0.3f)
    },
    // 爬樓梯的人
    "figure.stairs" to DrawnSymbol(1.06f, 1.38f) {
        dot(0.43f, 0.17f, 0.112f)
        line(0.38f to 0.42f, 0.36f to 0.62f, width = 0.195f)
        line(0.31f to 0.38f, 0.12f to 0.47f, 0.1f to 0.65f, width = 0.088f)
        line(0.44f to 0.4f, 0.55f to 0.53f, 0.75f to 0.53f, width = 0.088f)
        line(0.38f to 0.68f, 0.62f to 0.77f, 0.54f to 1.03f, width = 0.107f)
        line(0.33f to 0.72f, 0.32f to 0.92f, 0.15f to 1.17f, width = 0.107f)
        line(0.32f to 1.31f, 0.52f to 1.31f, 0.52f to 1.18f, 0.67f to 1.18f, 0.67f to 1.05f, 0.83f to 1.05f, 0.83f to 0.93f, 0.99f to 0.93f, width = 0.065f)
    },
    // 往前滑的輪椅
    "figure.roll" to DrawnSymbol(0.93f, 1.2f) {
        dot(0.64f, 0.17f, 0.108f)
        line(0.1f to 0.38f, 0.33f to 0.27f, 0.53f to 0.37f, width = 0.098f)
        line(0.5f to 0.4f, 0.44f to 0.6f, width = 0.186f)
        line(0.44f to 0.66f, 0.68f to 0.68f, 0.72f to 0.9f, width = 0.107f)
        arc(0.39f, 0.81f, 0.31f, 0.31f, from = 20f, sweep = 205f)
        dot(0.83f, 1.07f, 0.055f)
    },
)

internal fun Path.box(l: Float, t: Float, r: Float, b: Float, radius: Float) = addRoundRect(RoundRect(Rect(l, t, r, b), CornerRadius(radius)))

internal fun Path.triangle(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float) {
    moveTo(ax, ay)
    lineTo(bx, by)
    lineTo(cx, cy)
    close()
}

/** 五角星；`r` 是中心到尖端 */
private fun Path.star5(x: Float, y: Float, r: Float) {
    for (i in 0 until 10) {
        val radius = if (i % 2 == 0) r else r * 0.42f
        val angle = (i * 36 - 90) * PI.toFloat() / 180
        if (i == 0) moveTo(x + radius * cos(angle), y + radius * sin(angle)) else lineTo(x + radius * cos(angle), y + radius * sin(angle))
    }
    close()
}

private fun Path.bell() {
    moveTo(0.17f, 0.82f)
    quadraticTo(0.1f, 0.82f, 0.1f, 0.76f)
    quadraticTo(0.1f, 0.73f, 0.14f, 0.69f)
    cubicTo(0.23f, 0.6f, 0.23f, 0.55f, 0.24f, 0.43f)
    cubicTo(0.25f, 0.28f, 0.32f, 0.2f, 0.42f, 0.17f)
    cubicTo(0.43f, 0.05f, 0.63f, 0.05f, 0.64f, 0.17f)
    cubicTo(0.74f, 0.2f, 0.81f, 0.28f, 0.82f, 0.43f)
    cubicTo(0.83f, 0.55f, 0.83f, 0.6f, 0.92f, 0.69f)
    quadraticTo(0.96f, 0.73f, 0.96f, 0.76f)
    quadraticTo(0.96f, 0.82f, 0.89f, 0.82f)
    close()
}

private fun SymbolPen.bellOutline() {
    path { bell() }
    arc(0.53f, 0.87f, 0.155f, 0.155f, from = 4f, sweep = 172f)
}

/** 喇叭；`x` 是左緣 */
private fun SymbolPen.speaker(x: Float, y: Float = 0f) = fill {
    moveTo(x + 0.08f, y + 0.31f)
    lineTo(x + 0.19f, y + 0.31f)
    lineTo(x + 0.42f, y + 0.09f)
    quadraticTo(x + 0.51f, y + 0.02f, x + 0.51f, y + 0.13f)
    lineTo(x + 0.51f, y + 0.85f)
    quadraticTo(x + 0.51f, y + 0.96f, x + 0.42f, y + 0.89f)
    lineTo(x + 0.19f, y + 0.67f)
    lineTo(x + 0.08f, y + 0.67f)
    quadraticTo(x, y + 0.67f, x, y + 0.59f)
    lineTo(x, y + 0.39f)
    quadraticTo(x, y + 0.31f, x + 0.08f, y + 0.31f)
    close()
}

/** 大頭針：圓頭左上方有一點反光，針身往下收細 */
private fun SymbolPen.pin(x: Float, r: Float, tip: Float) {
    val y = r + 0.045f
    fill {
        fillType = PathFillType.EvenOdd
        addOval(Rect(Offset(x, y), r))
        addOval(Rect(Offset(x - r * 0.3f, y - r * 0.3f), r * 0.29f))
    }
    fill {
        moveTo(x - 0.045f, y + r - 0.02f)
        lineTo(x + 0.045f, y + r - 0.02f)
        lineTo(x + 0.04f, tip - 0.2f)
        quadraticTo(x + 0.03f, tip - 0.03f, x, tip)
        quadraticTo(x - 0.03f, tip - 0.03f, x - 0.04f, tip - 0.2f)
        close()
    }
}

/** 走路的人；`x` 是往右移多少 */
private fun SymbolPen.walker(x: Float = 0f) {
    dot(x + 0.47f, 0.17f, 0.112f)
    line(x + 0.42f to 0.42f, x + 0.4f to 0.61f, width = 0.195f)
    line(x + 0.35f to 0.38f, x + 0.17f to 0.48f, x + 0.14f to 0.66f, width = 0.088f)
    line(x + 0.49f to 0.41f, x + 0.59f to 0.53f, x + 0.76f to 0.53f, width = 0.088f)
    line(x + 0.42f to 0.66f, x + 0.54f to 0.82f, x + 0.67f to 1.1f, width = 0.107f)
    line(x + 0.37f to 0.7f, x + 0.33f to 0.88f, x + 0.14f to 1.11f, width = 0.107f)
}
