package com.louishsueh.taiwantransit.ui.map

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.louishsueh.taiwantransit.ui.components.SymbolImage
import com.louishsueh.taiwantransit.ui.systemColors

/** 把圖示（名稱同 `Symbol`）畫到地圖標示上，中心在 `center`；`size` 是字級 */
fun drawSymbol(canvas: Canvas, name: String, center: Offset, size: Float, color: Color, weight: FontWeight = FontWeight.Normal) {
    val symbol = SymbolImage(name, size, weight)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas), symbol.size) {
        translate(center.x - symbol.size.width / 2, center.y - symbol.size.height / 2) { symbol.draw(this, color) }
    }
}

/**
 * 地圖上的圖釘（iOS 的 `Marker`）：彩色圓球加白邊，尖端指著地點，名稱寫在下面。
 * 標示的中心對齊地點，所以圖的下半部留給名稱。
 */
object MapBalloon {
    /** 圓球含白邊的直徑、裡面彩色部分的直徑、球心離尖端多遠 */
    private const val OUTER = 31.4f
    private const val INNER = 26.7f
    private const val HEIGHT = 19.2f
    private const val MARGIN = 6f
    private val font = MapFont(11f, 600)

    /** 名稱中心在尖端下方多遠 */
    private const val TITLE_OFFSET = 12.5f

    private val pinHeight = HEIGHT + OUTER / 2 + MARGIN

    fun pin(symbol: String, color: Color): MapImage = MapImage("balloon.$symbol.${color.hexString}", Size(OUTER + MARGIN * 2, pinHeight + MARGIN)) { canvas ->
        val x = OUTER / 2 + MARGIN
        val y = OUTER / 2 + MARGIN
        val r = OUTER / 2
        val tip = y + HEIGHT
        val shape = Path().apply {
            // 圓球的下緣往尖端收成一個小尾巴
            arcTo(RectF(x - r, y - r, x + r, y + r), 120f, 300f)
            quadTo(x + 2.6f, y + r - 0.6f, x + 0.9f, tip - 0.7f)
            quadTo(x, tip + 0.6f, x - 0.9f, tip - 0.7f)
            quadTo(x - 2.6f, y + r - 0.6f, x - r * 0.5f, y + r * 0.866f)
            close()
        }
        canvas.drawPath(shape, fillPaint(Color.White).apply { setShadowLayer(4f, 0f, 2f, Color.Black.copy(alpha = 0.32f).toArgb()) })
        val (top, bottom) = shades(color)
        val gradient = fillPaint(color).apply {
            shader = LinearGradient(0f, y - INNER / 2, 0f, y + INNER / 2, top.toArgb(), bottom.toArgb(), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(x, y, INNER / 2, gradient)
        drawSymbol(canvas, symbol, Offset(x, y), 13f, Color.White, FontWeight.SemiBold)
    }

    /** 圓球上緣、下緣的顏色：紅色用系統圖釘的紅，其他顏色上面亮一點、下面暗一點 */
    private fun shades(color: Color): Pair<Color, Color> {
        if (color == systemColors(false).red || color == systemColors(true).red) return Color(0xFFFE7A7C) to Color(0xFFDF020E)
        fun scaled(k: Float) = Color(minOf(color.red * k, 1f), minOf(color.green * k, 1f), minOf(color.blue * k, 1f))
        return scaled(1.18f) to scaled(0.82f)
    }

    /** 圖釘中心相對地點的位移 */
    val pinOffset = Offset(0f, -(pinHeight - MARGIN) / 2)

    private fun title(name: String, dark: Boolean): MapImage {
        val width = MapText.width(name, font) + 6
        return MapImage("balloon.title.$dark.$name", Size(width, 16f)) { canvas ->
            val baseline = 8 + font.size * 0.365f
            MapText.drawHalo(canvas, name, width / 2, baseline, font, if (dark) Color(0xFF1B2430) else Color.White, 3f)
            MapText.draw(canvas, name, width / 2, baseline, font, if (dark) Color(0xFFF2F2F2) else Color(0xFF2A2A2A))
        }
    }

    /** 圖釘和下面的名稱（名稱太長時截短） */
    fun markers(id: String, point: com.louishsueh.taiwantransit.model.GeoPoint, name: String, symbol: String, color: Color, dark: Boolean): List<MapMarker> {
        val short = if (name.length > 16) name.take(15) + "…" else name
        return listOf(
            MapMarker("$id.title", point, title(short, dark), Offset(0f, TITLE_OFFSET)),
            MapMarker(id, point, pin(symbol, color), pinOffset, sort = 1f, label = name),
        )
    }
}
