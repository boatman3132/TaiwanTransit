package com.louishsueh.taiwantransit.ui.components

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors

/**
 * 浮在地圖上的卡片底（站點詳情、導航、捷運與國外車站共用）
 *
 * @param shadesContent 卡片裡的方塊、按鈕、文字也有陰影
 */
@Composable
fun FloatingCard(
    modifier: Modifier = Modifier, radius: Int = 20, spacing: Int = 12, shadow: SoftShadow = SoftShadow.card, shadesContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    modifier
        .fillMaxWidth()
        .background(colors.background, RoundedCornerShape(radius.dp), shadow)
        .blocksTouches()
        .padding(16.dp)
        .then(if (shadesContent) Modifier.contentShadow(shadow) else Modifier),
    verticalArrangement = Arrangement.spacedBy(spacing.dp), content = content,
)

/** 內容的陰影，和卡片的一樣：照整片內容的輪廓畫，捲動時被切掉的邊緣也有。Android 12 以前的手機沒有模糊效果，不畫 */
@Composable
private fun Modifier.contentShadow(style: SoftShadow): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
    val content = rememberGraphicsLayer()
    val shadow = rememberGraphicsLayer()
    return drawWithContent {
        content.record { this@drawWithContent.drawContent() }
        val blur = style.radius.toPx() / 0.577f
        shadow.renderEffect = BlurEffect(blur, blur, TileMode.Decal)
        shadow.colorFilter = ColorFilter.tint(style.color)
        shadow.record { drawLayer(content) }
        translate(top = style.y.toPx()) { drawLayer(shadow) }
        drawLayer(content)
    }
}

/** 卡片右上角的關閉鈕 */
@Composable
fun CardCloseButton(tag: String, onClose: () -> Unit) = Box(
    Modifier.press(onClick = onClose).size(30.dp).background(colors.tertiaryFill, CircleShape).testTag(tag).semantics { contentDescription = "關閉" },
    contentAlignment = Alignment.Center,
) { Symbol("xmark", 13, weight = FontWeight.Bold, tint = colors.secondaryLabel) }

/** 從下方滑進來的浮動卡片；`bottom`：下面要讓開的高度（分頁列），`onHeight`：卡片連同留白的高度（定位鈕要移到卡片上方） */
@Composable
fun BoxScope.BottomCard(isShown: Boolean, bottom: Dp, onHeight: (Dp) -> Unit, content: @Composable () -> Unit) {
    val move = spring(0.88f, 400f, IntOffset.VisibilityThreshold)
    AnimatedVisibility(
        isShown, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
        enter = slideInVertically(move) { it } + fadeIn(), exit = slideOutVertically(move) { it } + fadeOut(spring(stiffness = Spring.StiffnessMedium)),
    ) {
        Box(Modifier.reportsHeight(onHeight).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) { content() }
    }
}
