package com.louishsueh.taiwantransit.ui.components

import android.graphics.Paint
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** iOS 的 `.shadow(color: .black.opacity(opacity), radius: radius, y: y)` */
@Immutable
data class SoftShadow(val radius: Dp, val y: Dp, val opacity: Float) {
    val color get() = Color.Black.copy(alpha = opacity)

    companion object {
        /** 浮在地圖上的卡片 */
        val card = SoftShadow(14.dp, 4.dp, 0.18f)

        /** 標題列與抽屜上的按鈕、選單、泡泡：iOS 由系統畫，數值是從畫面量出來的 */
        val system = SoftShadow(20.dp, 8.dp, 0.1f)
    }
}

/** 有陰影的底色：陰影和 iOS 一樣往四周均勻散開（Android 內建的 `shadow` 幾乎只在下方，也不能指定模糊程度） */
fun Modifier.background(color: Color, shape: Shape = CircleShape, shadow: SoftShadow): Modifier {
    // Android 8 的硬體加速畫不出這種陰影，用內建的代替
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return shadow(shadow.radius * 0.85f, shape, clip = false).background(color, shape)
    return drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        // 圓角矩形直接畫比較省；四個角都用左上角的半徑
        val corner = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius ?: CornerRadius.Zero
        val path = (outline as? Outline.Generic)?.path?.asAndroidPath()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            // iOS 的半徑是模糊的標準差，Android 的標準差是半徑 × 0.577
            setShadowLayer(shadow.radius.toPx() / 0.577f, 0f, shadow.y.toPx(), shadow.color.toArgb())
        }
        onDrawBehind {
            val canvas = drawContext.canvas.nativeCanvas
            if (path != null) canvas.drawPath(path, paint) else canvas.drawRoundRect(0f, 0f, size.width, size.height, corner.x, corner.y, paint)
        }
    }
}
