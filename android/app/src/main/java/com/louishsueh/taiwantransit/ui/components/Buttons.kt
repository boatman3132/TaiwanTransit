package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.theme

/** 可以點的東西：按住時變淡（iOS 按鈕的回饋方式，不用 Android 的水波紋） */
fun Modifier.press(
    enabled: Boolean = true,
    label: String? = null,
    role: Role? = Role.Button,
    pressedAlpha: Float = 0.45f,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (pressed && enabled) pressedAlpha else 1f, label = "press")
    alpha(alpha)
        .clickable(interaction, indication = null, enabled = enabled, onClickLabel = label, role = role, onClick = onClick)
}

/** 浮在地圖上的卡片：點在卡片上不會穿到底下的地圖 */
fun Modifier.blocksTouches(): Modifier = pointerInput(Unit) {}

/** 同 `press`，另外長按會打開選單 */
fun Modifier.pressAndHold(onLongClick: () -> Unit, longClickLabel: String? = null, onClick: () -> Unit): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (pressed) 0.6f else 1f, label = "press")
    alpha(alpha).combinedClickable(
        interaction, indication = null, role = Role.Button,
        onLongClickLabel = longClickLabel, onLongClick = onLongClick, onClick = onClick,
    )
}

/** 圓形浮動按鈕（地圖上的關閉、更多、定位）。 */
@Composable
fun CircleIconButton(symbol: String, description: String, modifier: Modifier = Modifier, size: Int = 40, onClick: () -> Unit) {
    Box(
        modifier
            .press(onClick = onClick)
            .size(size.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(symbol, size * 0.42f, weight = FontWeight.SemiBold, tint = Color.White)
    }
}

/** 主要按鈕：強調色底、白字、膠囊形 */
@Composable
fun ProminentButton(
    text: String? = null,
    symbol: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = theme.accent,
    small: Boolean = false,
    shape: Shape = CircleShape,
    onClick: () -> Unit,
    content: (@Composable RowScope.() -> Unit)? = null,
) = FilledButton(text, symbol, modifier, enabled, if (enabled) tint else colors.tertiaryFill, if (enabled) Color.White else colors.tertiaryLabel, small, shape, onClick, content)

/** 次要按鈕：淡強調色底、強調色字 */
@Composable
fun BorderedButton(
    text: String? = null,
    symbol: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = theme.accent,
    small: Boolean = false,
    shape: Shape = CircleShape,
    onClick: () -> Unit,
    content: (@Composable RowScope.() -> Unit)? = null,
) = FilledButton(
    text, symbol, modifier, enabled,
    if (enabled) tint.copy(alpha = if (colors.isDark) 0.24f else 0.18f) else colors.tertiaryFill,
    if (enabled) tint else colors.tertiaryLabel, small, shape, onClick, content,
)

@Composable
private fun FilledButton(
    text: String?, symbol: String?, modifier: Modifier, enabled: Boolean, background: Color, foreground: Color,
    small: Boolean, shape: Shape, onClick: () -> Unit, content: (@Composable RowScope.() -> Unit)?,
) {
    val style = if (small) TextStyles.subheadline.semibold else TextStyles.body
    CompositionLocalProvider(LocalContentColor provides foreground) {
        Row(
            modifier
                .press(enabled, pressedAlpha = 0.7f, onClick = onClick)
                .clip(shape)
                .background(background)
                .defaultMinSize(minHeight = if (small) 32.dp else 34.dp)
                .padding(horizontal = if (small) 12.5.dp else 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProvideTextStyle(style) {
                if (symbol != null) Symbol(symbol, style.fontSize.value, weight = style.fontWeight ?: FontWeight.Normal)
                if (text != null) Text(text, maxLines = 1)
                content?.invoke(this)
            }
        }
    }
}

/** 只有文字的按鈕（強調色） */
@Composable
fun TextButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = theme.accent,
    style: androidx.compose.ui.text.TextStyle = TextStyles.body,
    onClick: () -> Unit,
) = Text(
    text, modifier.press(enabled, onClick = onClick),
    color = if (enabled) color else colors.tertiaryLabel, style = style, maxLines = 1,
)
