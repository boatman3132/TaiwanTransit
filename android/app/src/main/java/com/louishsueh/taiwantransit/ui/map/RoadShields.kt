package com.louishsueh.taiwantransit.ui.map

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import org.maplibre.android.maps.Style
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 底圖上的圖示：國道（梅花）、省道（藍色盾牌）、縣市道（白色方牌）的編號牌，單行道箭頭，鄉鎮市區的小圓點 */
internal object RoadShields {
    fun add(style: Style, dark: Boolean, density: Float, dpi: Int) {
        for (image in listOf(national(dark), provincial, county(dark), oneway(dark), placeDot(dark))) style.addImage(image.key, image.bitmap(density, dpi))
    }

    private fun national(dark: Boolean) = MapImage(BaseMapStyle.SHIELD_NATIONAL, Size(23f, 23f)) { canvas ->
        val petals = Path()
        for (i in 0 until 5) {
            val a = -PI / 2 + i * 2 * PI / 5
            petals.addCircle((11.5 + 5 * cos(a)).toFloat(), (11.8 + 5 * sin(a)).toFloat(), 5.2f, Path.Direction.CW)
        }
        canvas.drawPath(petals, strokePaint(Color.White, 2.6f))
        canvas.drawPath(petals, strokePaint(Color(0xFF7DB37D), 1.4f))
        canvas.drawPath(petals, fillPaint(if (dark) Color(0xFFE9F3E6) else Color.White))
        canvas.drawCircle(11.5f, 11.8f, 5.5f, fillPaint(if (dark) Color(0xFFE9F3E6) else Color.White))
    }

    private val provincial = MapImage(BaseMapStyle.SHIELD_PROVINCIAL, Size(24f, 21f)) { canvas ->
        shield(canvas, 0f, Color.White)
        shield(canvas, 0.9f, Color(0xFF1767E0))
        val p = strokePaint(Color.White, 0.9f)
        canvas.drawPath(shieldPath(2.3f), p)
    }

    private fun shield(canvas: Canvas, inset: Float, color: Color) = canvas.drawPath(shieldPath(inset), fillPaint(color))

    /** 上寬下窄、圓角的三角形盾牌 */
    private fun shieldPath(inset: Float) = Path().apply {
        val l = inset
        val t = inset
        val r = 24f - inset
        val b = 21f - inset
        moveTo(l + 4f, t + 0.6f)
        quadTo(12f, t - 0.6f, r - 4f, t + 0.6f)
        quadTo(r - 0.2f, t + 1.2f, r - 0.2f, t + 5f)
        quadTo(r - 0.6f, t + 9f, r - 4f, b - 4.2f)
        quadTo(r - 7f, b, 12f, b)
        quadTo(l + 7f, b, l + 4f, b - 4.2f)
        quadTo(l + 0.6f, t + 9f, l + 0.2f, t + 5f)
        quadTo(l + 0.2f, t + 1.2f, l + 4f, t + 0.6f)
        close()
    }

    private fun county(dark: Boolean) = MapImage(BaseMapStyle.SHIELD_COUNTY, Size(26f, 16f)) { canvas ->
        val box = RectF(1f, 1f, 25f, 15f)
        canvas.drawRoundRect(box, 3f, 3f, fillPaint(if (dark) Color(0xFFD8DEE8) else Color.White))
        canvas.drawRoundRect(box, 3f, 3f, strokePaint(if (dark) Color(0xFF8392A3) else Color(0xFF9A9A9A), 1.2f))
    }

    private fun oneway(dark: Boolean) = MapImage(BaseMapStyle.ONEWAY, Size(12f, 5f)) { canvas ->
        val p = strokePaint(if (dark) Color(0xFFB4C1D4) else Color(0xFFA9ACB1), 0.9f)
        canvas.drawLine(0.6f, 2.5f, 10.5f, 2.5f, p)
        canvas.drawLine(8.4f, 0.8f, 11f, 2.5f, p)
        canvas.drawLine(8.4f, 4.2f, 11f, 2.5f, p)
    }

    private fun placeDot(dark: Boolean) = MapImage(BaseMapStyle.PLACE_DOT, Size(7f, 7f)) { canvas ->
        canvas.drawCircle(3.5f, 3.5f, 3.2f, fillPaint(if (dark) Color(0xFF1A2434) else Color.White))
        canvas.drawCircle(3.5f, 3.5f, 2.1f, fillPaint(if (dark) Color(0xFF8392A3) else Color(0xFF9A9693)))
    }
}
