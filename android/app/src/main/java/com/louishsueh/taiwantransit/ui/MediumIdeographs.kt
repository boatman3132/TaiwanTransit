package com.louishsueh.taiwantransit.ui

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/**
 * 中文的「中等粗細」（500）。多數 Android 手機的中文字型只有一種粗細，要到 600 才會自動加粗，
 * 500 看起來和一般文字一樣細；所以在字的下面疊一層稍微錯開的同色字，補到和 iOS 差不多粗。
 */
object MediumIdeographs {
    /** 手機的中文字型本來就有中等粗細時不用補 */
    private val isMissing by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return@lazy true
        fun outline(weight: Int): FloatArray {
            val paint = Paint().apply { textSize = 100f; typeface = Typeface.create(Typeface.DEFAULT, weight, false) }
            return Path().also { paint.getTextPath("國", 0, 1, 0f, 0f, it) }.approximate(0.5f)
        }
        outline(400).contentEquals(outline(500))
    }

    /** 下面那層字本身的柔邊讓筆畫粗多少（像素） */
    private const val SOFT_EDGE = 0.4f

    /**
     * @param fitted 調整過的 `text`，沒有調整時是 null；不用加粗時原樣傳回
     * @param size 字級（dp）
     * @param pixels 字級（像素）
     */
    fun embolden(text: String, fitted: AnnotatedString?, color: Color, size: Float, pixels: Float): AnnotatedString? {
        // 半透明的字疊兩層會變深
        if (color.alpha < 1f || text.none { AutoSpacing.isIdeograph(it) } || !isMissing) return fitted
        // 筆畫要加粗多少是實際量出來的，iOS 的標題字（20 點以上）加得比較多
        val offset = (pixels * (if (size < 20) 0.014f else 0.020f) - SOFT_EDGE).coerceAtLeast(0f)
        val span = SpanStyle(shadow = Shadow(color, Offset(offset, offset), 0f))
        val base = fitted ?: AnnotatedString(text)
        return buildAnnotatedString {
            append(base)
            var i = 0
            while (i < base.length) {
                val start = i
                while (i < base.length && AutoSpacing.isIdeograph(base[i])) i++
                if (i > start) addStyle(span, start, i) else i++
            }
        }
    }
}
