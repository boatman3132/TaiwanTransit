package com.louishsueh.taiwantransit.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.louishsueh.taiwantransit.ui.AutoSpacing
import java.util.Locale
import kotlin.math.ceil

/** 地圖標示用的一張圖。內容由 `key` 決定，同一個 `key` 只畫一次；`draw` 畫在左上角為原點、以 dp 為單位的畫布上。 */
class MapImage(val key: String, val size: Size, val draw: (Canvas) -> Unit) {
    override fun equals(other: Any?): Boolean = other is MapImage && other.key == key
    override fun hashCode(): Int = key.hashCode()

    fun bitmap(density: Float, dpi: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(ceil(size.width * density).toInt().coerceAtLeast(1), ceil(size.height * density).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.density = dpi
        val canvas = Canvas(bitmap)
        canvas.scale(density, density)
        draw(canvas)
        return bitmap
    }
}

/** 地圖標示上的字型 */
data class MapFont(val size: Float, val weight: Int = 400, val tabular: Boolean = false)

/** 量文字、畫文字（地圖標示都畫成圖，不經過 Compose） */
object MapText {
    /** 量寬度的方法；單元測試沒有 Android 的字型，會換成估算 */
    var measurer: (String, MapFont) -> Float = { text, font -> paint(font).measureText(text) }

    private val paints = HashMap<MapFont, Paint>()

    private fun paint(font: MapFont): Paint = paints.getOrPut(font) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = font.size
            typeface = typeface(font)
            textLocale = Locale.TRADITIONAL_CHINESE
            if (font.tabular) fontFeatureSettings = "tnum"
            // 字級以 dp 為單位、畫布另外放大：關掉對齊像素的微調，寬度才會跟放大後一致
            hinting = Paint.HINTING_OFF
            isLinearText = true
        }
    }

    private fun typeface(font: MapFont): Typeface =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(Typeface.SANS_SERIF, font.weight, false)
        else Typeface.create(Typeface.SANS_SERIF, if (font.weight >= 600) Typeface.BOLD else Typeface.NORMAL)

    fun width(text: String, font: MapFont): Float = measurer(text, font) + AutoSpacing.positions(text).size * AutoSpacing.GAP * font.size

    /** `baseline`：文字基線的 y；`x`：文字中心 */
    fun draw(canvas: Canvas, text: String, x: Float, baseline: Float, font: MapFont, color: Color) {
        val p = paint(font)
        p.style = Paint.Style.FILL
        p.color = color.toArgb()
        drawSpaced(canvas, text, x, baseline, p, font)
    }

    /** 文字的描邊（畫在文字下面當背景）；`width`：線寬 */
    fun drawHalo(canvas: Canvas, text: String, x: Float, baseline: Float, font: MapFont, color: Color, width: Float) {
        val p = paint(font)
        p.style = Paint.Style.STROKE
        p.strokeWidth = width
        p.strokeJoin = Paint.Join.ROUND
        p.color = color.toArgb()
        drawSpaced(canvas, text, x, baseline, p, font)
    }

    /** 中文和英文、數字之間空一點（見 `AutoSpacing`） */
    private fun drawSpaced(canvas: Canvas, text: String, x: Float, baseline: Float, p: Paint, font: MapFont) {
        val positions = AutoSpacing.positions(text)
        if (positions.isEmpty()) {
            p.textAlign = Paint.Align.CENTER
            canvas.drawText(text, x, baseline, p)
            return
        }
        p.textAlign = Paint.Align.LEFT
        var left = x - width(text, font) / 2
        for ((start, end) in (listOf(0) + positions).zip(positions + text.length)) {
            canvas.drawText(text, start, end, left, baseline, p)
            left += p.measureText(text, start, end) + AutoSpacing.GAP * font.size
        }
    }
}

/** 填色用的筆 */
fun fillPaint(color: Color): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    this.color = color.toArgb()
}

/** 描線用的筆 */
fun strokePaint(color: Color, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = width
    this.color = color.toArgb()
}

/** 「#RRGGBB」（地圖樣式、圖片名稱用） */
val Color.hexString: String get() = "#%06X".format(toArgb() and 0xFFFFFF)

/** 「rgba(…)」：含透明度，給地圖樣式用 */
val Color.css: String
    get() = if (alpha >= 1f) hexString else {
        val c = toArgb()
        "rgba(${c shr 16 and 255},${c shr 8 and 255},${c and 255},${"%.3f".format(Locale.US, alpha)})"
    }
