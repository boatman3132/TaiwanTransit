package com.louishsueh.taiwantransit.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.louishsueh.taiwantransit.ui.components.Text
import kotlin.math.max

/** 放不下時把字縮小（最小到 `minScale` 倍），還是放不下才用「…」截斷 */
@Composable
fun FittingText(
    text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier,
    minScale: Float = 0.7f, maxLines: Int = 1, textAlign: TextAlign? = null,
) {
    var scale by remember(text, style) { mutableFloatStateOf(1f) }
    var isReady by remember(text, style) { androidx.compose.runtime.mutableStateOf(false) }
    Text(
        text,
        modifier.drawWithContent { if (isReady) drawContent() },
        color = color,
        style = style.copy(
            fontSize = style.fontSize * scale,
            lineHeight = if (style.lineHeight == TextUnit.Unspecified) TextUnit.Unspecified else style.lineHeight,
        ),
        maxLines = maxLines,
        softWrap = maxLines > 1,
        overflow = if (scale <= minScale) TextOverflow.Ellipsis else TextOverflow.Clip,
        textAlign = textAlign,
        onTextLayout = {
            if (it.hasVisualOverflow && scale > minScale) scale = max(minScale, scale - 0.05f) else isReady = true
        },
    )
}
