package com.louishsueh.taiwantransit.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 功能按鈕圖示：線條圖示（跟隨主題色）或圖片（保留原色，例如臺鐵、高鐵、捷運標誌）。 */
sealed interface TransitIcon {
    data class Symbol(val name: String) : TransitIcon
    data class Image(val resource: Int) : TransitIcon
}

/** `size`：圖示高度（圖片依比例縮放；較寬的圖片寬度最多為高度的 1.6 倍） */
@Composable
fun TransitIconView(icon: TransitIcon, color: Color, size: Int, modifier: Modifier = Modifier, symbolSize: Int? = null) = Box(
    modifier.height(size.dp), contentAlignment = Alignment.Center,
) {
    when (icon) {
        is TransitIcon.Symbol -> Symbol(icon.name, symbolSize ?: (size * 0.8f), weight = FontWeight.Light, tint = color)
        is TransitIcon.Image -> Image(
            painterResource(icon.resource), contentDescription = null,
            Modifier.height(size.dp).widthIn(max = (size * 1.6f).dp), contentScale = ContentScale.Fit,
        )
    }
}
