package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.theme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// MARK: 選單

private val LocalMenuDismiss = staticCompositionLocalOf<() -> Unit> { {} }

/** 選單的寬度、上下留白與圓角（同 iOS 26 的選單） */
private val menuWidth = 250.dp
private val menuPadding = 10.dp
private val menuShape = RoundedCornerShape(28.dp)

/**
 * 從按鈕展開的選單（iOS 的 `Menu`）：蓋在按鈕上，往畫面有空間的方向展開；放在按鈕的 `Box` 裡。
 */
@Composable
fun AppMenu(isOpen: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    val position = remember(density) { MenuPosition(with(density) { 8.dp.roundToPx() }) }
    AnchoredPopup(isOpen, onDismiss, position) { MenuCard(onDismiss, content = content) }
}

@Composable
private fun MenuCard(onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier
        .background(floatingBackground, menuShape, SoftShadow.system)
        .width(menuWidth)
        .heightIn(max = 480.dp)
        .verticalScroll(rememberScrollState())
        .padding(vertical = menuPadding),
) { CompositionLocalProvider(LocalMenuDismiss provides onDismiss) { content() } }

/**
 * 可以點、長按有選單的一列（iOS 的 `.contextMenu`）：長按時整個畫面變暗，這一列縮小一點浮起來，選單在它下面（放不下時在上面）。
 *
 * @param background 浮起來時的底色
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ContextMenuRow(
    onClick: () -> Unit, modifier: Modifier = Modifier, background: Color = colors.background,
    menu: @Composable ColumnScope.() -> Unit, content: @Composable () -> Unit,
) {
    val state = remember { MutableTransitionState(false) }
    val isShown = state.currentState || state.targetState
    Box(modifier.pressAndHold({ state.targetState = true }, "選單", onClick)) {
        Box(Modifier.graphicsLayer { alpha = if (isShown) 0f else 1f }) { content() }
        if (!isShown) return@Box
        val dismiss = { state.targetState = false }
        val window = LocalView.current.rootView
        val position = remember { WindowPosition() }
        Popup(position, dismiss, PopupProperties(focusable = true, clippingEnabled = false)) {
            val progress by rememberTransition(state, "context").animateFloat({ if (targetState) spring(0.8f, 500f) else tween(160) }, "progress") { if (it) 1f else 0f }
            val density = LocalDensity.current
            Box(with(density) { Modifier.size(window.width.toDp(), window.height.toDp()) }.semantics { testTagsAsResourceId = true }) {
                Box(Modifier.matchParentSize().graphicsLayer { alpha = progress.coerceIn(0f, 1f) }.background(menuScrim).press(role = null, pressedAlpha = 1f, onClick = dismiss))
                val row = position.anchor ?: return@Box
                val rowShape = RoundedCornerShape(11.dp)
                Box(
                    Modifier
                        .offset { row.topLeft }
                        .size(with(density) { row.width.toDp() }, with(density) { row.height.toDp() })
                        .graphicsLayer {
                            val scale = 1 - (1 - LIFTED_SCALE) * progress
                            scaleX = scale
                            scaleY = scale
                            shadowElevation = 24.dp.toPx() * progress.coerceIn(0f, 1f)
                            shape = rowShape
                            clip = true
                        }
                        .background(background),
                ) { content() }
                MenuCard(
                    dismiss,
                    Modifier
                        .layout { measurable, constraints ->
                            val card = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                            val margin = 16.dp.roundToPx()
                            val inset = (row.height * (1 - LIFTED_SCALE) / 2).roundToInt()
                            val below = row.bottom - inset + margin
                            val opensDown = below + card.height + margin * 3 <= constraints.maxHeight
                            val x = (row.left + row.width * (1 - LIFTED_SCALE) / 2).roundToInt().coerceIn(margin, maxOf(margin, constraints.maxWidth - margin - card.width))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                card.placeWithLayer(x, if (opensDown) below else row.top + inset - margin - card.height) {
                                    transformOrigin = TransformOrigin(0.2f, if (opensDown) 0f else 1f)
                                    scaleX = 0.35f + 0.65f * progress
                                    scaleY = 0.35f + 0.65f * progress
                                    alpha = (progress * 1.6f).coerceIn(0f, 1f)
                                }
                            }
                        },
                    menu,
                )
            }
        }
    }
}

/** 長按浮起來的那一列縮小的比例 */
private const val LIFTED_SCALE = 0.92f

/** 長按選單出現時，整個畫面變暗的顏色 */
private val menuScrim: Color @Composable get() = if (colors.isDark) Color.Black.copy(alpha = 0.48f) else Color(0x33080523)

/** 蓋住整個畫面的浮動視窗，順便記下那一列在畫面上的位置 */
private class WindowPosition : PopupPositionProvider {
    var anchor by mutableStateOf<IntRect?>(null)

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        anchor = anchorBounds
        return IntOffset.Zero
    }
}

/** 浮在畫面上的選單、確認泡泡的底色 */
private val floatingBackground: Color @Composable get() = if (colors.isDark) colors.secondaryBackground else Color(0xFFFAFAF9)

private abstract class AnchoredPosition : PopupPositionProvider {
    /** 展開動畫從哪裡開始（占整塊大小的比例） */
    var origin by mutableStateOf(TransformOrigin(1f, 0f))
}

/** 從按鈕旁邊放大出現、縮小消失的浮動視窗；四周留有畫陰影的空間（`menuShadowInset`），`position` 要扣掉 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun AnchoredPopup(isOpen: Boolean, onDismiss: () -> Unit, position: AnchoredPosition, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = isOpen
    if (!state.currentState && !state.targetState && state.isIdle) return
    val dismiss by rememberUpdatedState(onDismiss)
    Popup(position, onDismiss, PopupProperties(focusable = true, clippingEnabled = false)) {
        val transition = rememberTransition(state, "popup")
        val progress by transition.animateFloat({ if (targetState) spring(0.8f, 600f) else tween(140) }, "progress") { if (it) 1f else 0f }
        Box(
            Modifier
                .graphicsLayer {
                    transformOrigin = position.origin
                    scaleX = 0.35f + 0.65f * progress
                    scaleY = 0.35f + 0.65f * progress
                    alpha = (progress * 1.6f).coerceIn(0f, 1f)
                }
                .semantics { testTagsAsResourceId = true },
        ) {
            // 陰影的範圍也算外面，點了就關閉
            Box(Modifier.matchParentSize().pointerInput(position) { detectTapGestures { dismiss() } })
            Box(Modifier.padding(menuShadowInset).blocksTouches()) { content() }
        }
    }
}

/** 選單四周留給陰影的邊（定位時扣掉） */
private val menuShadowInset = 40.dp

private class MenuPosition(private val margin: Int) : AnchoredPosition() {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // `popupContentSize` 含四邊的陰影空間
        val inset = (popupContentSize.width - contentWidth(popupContentSize.width)) / 2
        val width = popupContentSize.width - inset * 2
        val height = popupContentSize.height - inset * 2
        val onRight = anchorBounds.center.x * 2 >= windowSize.width
        val x = (if (onRight) anchorBounds.right - width else anchorBounds.left).coerceIn(margin, maxOf(margin, windowSize.width - margin - width))
        val below = anchorBounds.top
        val above = anchorBounds.bottom - height
        val opensDown = below + height <= windowSize.height - margin * 4 || above < margin * 4
        origin = TransformOrigin(
            ((anchorBounds.center.x - x + inset) / popupContentSize.width.toFloat()).coerceIn(0f, 1f),
            (inset / popupContentSize.height.toFloat()).let { if (opensDown) it else 1 - it },
        )
        return IntOffset(x - inset, (if (opensDown) below else above) - inset)
    }

    /** 扣掉陰影空間後的寬度 */
    private fun contentWidth(total: Int): Int = (total * (menuWidth / (menuWidth + menuShadowInset * 2))).roundToInt()
}

/** @param isSelected 可以選擇的項目：前面留一格打勾（null 表示一般動作，沒有這一格） */
@Composable
fun MenuItem(
    title: String, symbol: String? = null, isSelected: Boolean? = null, isDestructive: Boolean = false,
    enabled: Boolean = true, tag: String? = null, onClick: () -> Unit,
) {
    val dismiss = LocalMenuDismiss.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val color = if (!enabled) colors.tertiaryLabel else if (isDestructive) colors.red else colors.label
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .background(if (pressed) colors.tertiaryFill else Color.Transparent, RoundedCornerShape(18.dp))
            .clickable(interaction, null, enabled = enabled, role = Role.Button) {
                dismiss()
                onClick()
            }
            .then(if (isSelected != null) Modifier.semantics { selected = isSelected } else Modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .heightIn(min = 42.dp)
            .padding(start = if (isSelected != null) 7.dp else 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSelected != null) {
            Box(Modifier.width(if (symbol != null) 22.dp else 30.dp), contentAlignment = Alignment.CenterStart) {
                if (isSelected) Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) { Symbol("checkmark", 13, weight = FontWeight.SemiBold, tint = color) }
            }
        }
        if (symbol != null) {
            Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                // 刪除之類的項目只有文字是紅色
                Symbol(symbol, 17, tint = if (!enabled) color else theme.accent)
            }
            Spacer(Modifier.width(8.dp))
        }
        Text(title, color = color, style = TextStyles.body)
    }
}

@Composable
fun MenuDivider() = Separator(Modifier.padding(horizontal = 18.dp, vertical = 5.dp))

@Composable
fun MenuTitle(title: String) = Text(
    title, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = colors.secondaryLabel, style = TextStyles.footnote,
)

// MARK: 對話框

class DialogButton(val title: String, val style: Style = Style.normal, val enabled: Boolean = true, val action: () -> Unit) {
    enum class Style { normal, cancel, destructive }
}

/** 確認、輸入用的對話框；`text` 不是 null 時有一個輸入欄位 */
@Composable
fun AppDialog(
    title: String,
    message: String? = null,
    text: TextFieldValue? = null,
    onTextChange: (TextFieldValue) -> Unit = {},
    placeholder: String = "",
    buttons: List<DialogButton>,
    onDismiss: () -> Unit,
) = Dialog(onDismiss) {
    Column(
        Modifier
            .widthIn(max = 320.dp)
            .background(if (colors.isDark) colors.secondaryBackground else Color(0xFFFBFBFC), RoundedCornerShape(30.dp))
            .padding(16.dp),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = colors.label, style = TextStyles.headline)
            if (message != null) Text(message, color = colors.secondaryLabel, style = TextStyles.subheadline.paragraph)
        }
        if (text != null) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            BasicTextField(
                text, onTextChange,
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .background(colors.tertiaryFill, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp)
                    .focusRequester(focus)
                    .testTag("dialog.text"),
                textStyle = TextStyles.body.copy(color = colors.label), singleLine = true, cursorBrush = SolidColor(theme.accent),
                decorationBox = { field ->
                    if (text.text.isEmpty()) Text(placeholder, color = colors.tertiaryLabel, style = TextStyles.body)
                    field()
                },
            )
        }
        // 兩個以內並排（取消在左），三個以上直排
        val isRow = buttons.size <= 2 && buttons.all { it.title.length <= 6 }
        if (isRow) {
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (b in buttons.sortedBy { it.style != DialogButton.Style.cancel }) DialogButtonView(b, Modifier.weight(1f), onDismiss)
            }
        } else {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (b in buttons.sortedBy { it.style == DialogButton.Style.cancel }) DialogButtonView(b, Modifier.fillMaxWidth(), onDismiss)
            }
        }
    }
}

@Composable
private fun DialogButtonView(button: DialogButton, modifier: Modifier, onDismiss: () -> Unit) {
    val color = when {
        !button.enabled -> colors.tertiaryLabel
        button.style == DialogButton.Style.destructive -> colors.red
        button.style == DialogButton.Style.cancel -> colors.label
        else -> theme.accent
    }
    Box(
        modifier
            .press(button.enabled) {
                onDismiss()
                button.action()
            }
            .background(colors.tertiaryFill, RoundedCornerShape(24.dp))
            .heightIn(min = 46.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            button.title, color = color, textAlign = TextAlign.Center,
            style = if (button.style == DialogButton.Style.cancel) TextStyles.body else TextStyles.body.medium,
        )
    }
}

// MARK: 確認泡泡

private val confirmationWidth = 239.dp
private val confirmationArrow = 13.dp

/**
 * 確認用的泡泡（iOS 26 的 `confirmationDialog`）：標題與直排的按鈕，點外面就是取消。
 *
 * 放在按鈕、卡片所在的 `Box` 裡：泡泡在它正上方、箭頭朝下指著它。`atBottom` 是 true 時浮在畫面最下方、箭頭朝上（詢問的是整個畫面的事）。
 */
@Composable
fun AppConfirmation(isOpen: Boolean, title: String, buttons: List<DialogButton>, onDismiss: () -> Unit, atBottom: Boolean = false) {
    val density = LocalDensity.current
    val position = remember(density, atBottom) { ConfirmationPosition(atBottom, with(density) { menuShadowInset.roundToPx() }, with(density) { 44.dp.roundToPx() }) }
    AnchoredPopup(isOpen, onDismiss, position) {
        Column(
            Modifier
                .background(floatingBackground, ConfirmationShape(atBottom), SoftShadow.system)
                .width(confirmationWidth)
                .padding(top = if (atBottom) confirmationArrow else 0.dp, bottom = if (atBottom) 0.dp else confirmationArrow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, Modifier.padding(top = 5.dp, bottom = 7.dp), color = colors.label, style = TextStyles.body.paragraph, textAlign = TextAlign.Center)
            for (b in buttons) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .press(b.enabled) {
                            onDismiss()
                            b.action()
                        }
                        .height(48.dp)
                        .background(colors.secondaryFill, CircleShape)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FittingText(b.title, TextStyles.body, if (b.style == DialogButton.Style.destructive) colors.red else theme.accent)
                }
            }
        }
    }
}

private class ConfirmationPosition(private val atBottom: Boolean, private val inset: Int, private val bottom: Int) : AnchoredPosition() {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val edge = inset / popupContentSize.height.toFloat()
        origin = TransformOrigin(0.5f, if (atBottom) edge else 1 - edge)
        val center = if (atBottom) windowSize.width / 2 else anchorBounds.center.x
        // 放在整頁的 `Box` 裡：`anchorBounds` 是整個畫面（`windowSize` 不含狀態列、導覽列）
        val y = if (atBottom) anchorBounds.bottom - bottom - popupContentSize.height + inset else anchorBounds.top - popupContentSize.height + inset
        return IntOffset(center - popupContentSize.width / 2, y)
    }
}

/** 從按鈕跳出的小面板（iOS 的 popover）：在按鈕上方，放不下時在下方；放在按鈕的 `Box` 裡，點外面關閉 */
@Composable
fun AppPopover(isOpen: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val position = remember(density) { with(density) { PopoverPosition(menuShadowInset.roundToPx(), 9.dp.roundToPx(), 8.dp.roundToPx()) } }
    AnchoredPopup(isOpen, onDismiss, position) {
        Box(Modifier.background(floatingBackground, RoundedCornerShape(30.dp), SoftShadow.system)) { content() }
    }
}

private class PopoverPosition(private val inset: Int, private val gap: Int, private val margin: Int) : AnchoredPosition() {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val width = popupContentSize.width - inset * 2
        val height = popupContentSize.height - inset * 2
        val onRight = anchorBounds.center.x * 2 >= windowSize.width
        val x = (if (onRight) anchorBounds.right - width else anchorBounds.left).coerceIn(margin, maxOf(margin, windowSize.width - margin - width))
        val opensUp = anchorBounds.top - gap - height >= margin
        val y = if (opensUp) anchorBounds.top - gap - height else anchorBounds.bottom + gap
        origin = TransformOrigin(
            ((anchorBounds.center.x - x + inset) / popupContentSize.width.toFloat()).coerceIn(0f, 1f),
            (inset / popupContentSize.height.toFloat()).let { if (opensUp) 1 - it else it },
        )
        return IntOffset(x - inset, y - inset)
    }
}

/** 圓角泡泡，中間有箭頭（`pointsUp`：箭頭在上方） */
private class ConfirmationShape(private val pointsUp: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val arrow = confirmationArrow.toPx()
        val half = 15.dp.toPx()
        val c = size.width / 2
        val tip = if (pointsUp) 0f else size.height
        val base = if (pointsUp) arrow else size.height - arrow
        val body = Path().apply {
            addRoundRect(RoundRect(0f, if (pointsUp) arrow else 0f, size.width, if (pointsUp) size.height else size.height - arrow, CornerRadius(34.dp.toPx())))
        }
        // 箭頭的兩側是平順接上泡泡的弧線
        val pointer = Path().apply {
            moveTo(c - half, base)
            cubicTo(c - half * 0.55f, base, c - half * 0.35f, tip, c, tip)
            cubicTo(c + half * 0.35f, tip, c + half * 0.55f, base, c + half, base)
            close()
        }
        Outline.Generic(Path.combine(PathOperation.Union, body, pointer))
    }

    override fun equals(other: Any?) = other is ConfirmationShape && other.pointsUp == pointsUp
    override fun hashCode() = pointsUp.hashCode()
}

/** 輸入欄位的初始內容：游標在最後面 */
fun textFieldValue(text: String) = TextFieldValue(text, TextRange(text.length))

// MARK: 抽屜

/** 抽屜的大小 */
sealed interface SheetSize {
    /** 內容多高就多高 */
    data object Fitting : SheetSize

    /** 幾乎整個畫面，只露出狀態列 */
    data object Large : SheetSize

    /** 浮在畫面下方的卡片：先開 `height` 高，內容往上捲時再長高到半個畫面 */
    data class Medium(val height: Dp? = null) : SheetSize
}

/** 從下方升起的抽屜（iOS 的 `.sheet`）；`opensHalf`：先開一半，往上拉才全開 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    opensHalf: Boolean = false,
    background: Color = colors.background,
    showsHandle: Boolean = true,
    size: SheetSize = SheetSize.Fitting,
    content: @Composable () -> Unit,
) {
    val isFloating = size is SheetSize.Medium
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = !opensHalf)
    val scope = rememberCoroutineScope()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 在抽屜外面量：抽屜自己的視窗一開始還沒有大小
    val screen = with(LocalDensity.current) { LocalView.current.rootView.height.toDp() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = if (isFloating) RectangleShape else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (isFloating) Color.Transparent else background,
        contentColor = colors.label,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.28f),
        dragHandle = if (showsHandle && !isFloating) ({ SheetHandle() }) else null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        val dismiss: () -> Unit = {
            scope.launch {
                state.hide()
                if (state.currentValue == SheetValue.Hidden) onDismiss()
            }
        }
        CompositionLocalProvider(
            LocalDismiss provides dismiss,
            // 浮動抽屜捲到底時，最後一張卡片下面多留一點（iOS 是避開主畫面橫條的高度）
            LocalPageInsets provides PageInsets(0.dp, if (isFloating) 27.dp else bottom),
            LocalPageActive provides true,
        ) {
            Box(Modifier.semantics { testTagsAsResourceId = true }) {
                when (size) {
                    SheetSize.Fitting -> content()
                    SheetSize.Large -> {
                        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                        Box(Modifier.fillMaxWidth().height(screen - top - if (showsHandle) 17.dp else 0.dp)) { content() }
                    }
                    is SheetSize.Medium -> FloatingSheet(size.height, screen / 2 + 14.dp, background, showsHandle, bottom, content)
                }
            }
        }
    }
}

/** 浮動抽屜的底色：iOS 是毛玻璃，Android 沒辦法把後面的畫面變模糊，用不透明的淺灰（半透明會透出後面的字） */
val floatingSheetBackground: Color
    @Composable get() = if (colors.isDark) Color(0xFF222222) else Color(0xFFECECEC)

/**
 * 浮在畫面下方、四個角都是圓的卡片（iOS 半高抽屜的樣子）。
 * 內容照整個畫面的寬度排版，再整個縮小到左右各留 8 點：文字、按鈕都比平常小一點，iOS 也是這樣。
 */
@Composable
private fun FloatingSheet(height: Dp?, half: Dp, background: Color, showsHandle: Boolean, bottom: Dp, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val growth = remember(height, half) { SheetGrowth(with(density) { (height ?: half).toPx() }, with(density) { maxOf(half, height ?: 0.dp).toPx() }) }
    val shape = RoundedCornerShape(39.5.dp)
    Column(
        Modifier
            .padding(start = 8.dp, end = 8.dp, bottom = maxOf(8.dp, bottom))
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val width = constraints.maxWidth
                val h = growth.height.roundToInt().coerceAtMost(constraints.maxHeight)
                val scale = width / (width + 16.dp.toPx())
                growth.scale = scale
                val placeable = measurable.measure(Constraints.fixed((width / scale).roundToInt(), (h / scale).roundToInt()))
                layout(width, h) {
                    placeable.placeWithLayer(0, 0) {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
                }
            }
            .nestedScroll(growth)
            .clip(shape)
            .background(background)
            .border(0.5.dp, if (colors.isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.7f), shape),
    ) {
        // 沒有把手時，標題列的位置不變
        if (showsHandle) SheetHandle(if (colors.isDark) colors.gray else colors.gray2, padding = PaddingValues(top = 5.dp, bottom = 1.5.dp))
        else Spacer(Modifier.height(11.5.dp))
        // 裡面的卡片是比底色深一點（深色模式亮一點）的灰；先和底色混好，左滑的列蓋得住後面的按鈕
        val tint = if (colors.isDark) Color.White.copy(alpha = 0.055f) else Color.Black.copy(alpha = 0.075f)
        CompositionLocalProvider(LocalFormCardColor provides tint.compositeOver(background)) { content() }
    }
}

/** 內容往上捲時先把抽屜拉高，拉到最高後才捲內容；往下拉時反過來 */
private class SheetGrowth(private val min: Float, private val max: Float) : NestedScrollConnection {
    var height by mutableFloatStateOf(min)

    /** 內容縮小的比例：內容裡捲動 1 點，畫面上是 `scale` 點 */
    var scale = 1f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0 || height >= max || source != NestedScrollSource.UserInput) return Offset.Zero
        val used = (-available.y * scale).coerceAtMost(max - height)
        height += used
        return Offset(0f, -used / scale)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0 || height <= min || source != NestedScrollSource.UserInput) return Offset.Zero
        val used = (available.y * scale).coerceAtMost(height - min)
        height -= used
        return Offset(0f, used / scale)
    }
}

@Composable
fun SheetHandle(color: Color = colors.gray3, width: Dp = 36.dp, padding: PaddingValues = PaddingValues(top = 6.dp, bottom = 6.dp)) = Box(
    Modifier.fillMaxWidth().padding(padding), contentAlignment = Alignment.Center,
) { Box(Modifier.size(width, 5.dp).background(color, RoundedCornerShape(3.dp))) }

/** 抽屜右上角的「完成」 */
@Composable
fun SheetDoneButton(text: String = "完成", isBold: Boolean = true, onClick: () -> Unit = LocalDismiss.current) {
    // 浮動抽屜（灰底）上的按鈕是深一點的灰，沒有陰影；一般抽屜是白色加陰影
    val isOnGlass = isOnGlass
    Box(
        Modifier
            .press(onClick = onClick)
            .height(44.dp)
            .then(if (isOnGlass) Modifier.background(Color.Black.copy(alpha = if (colors.isDark) 0.22f else 0.03f), CircleShape) else Modifier.navigationButtonBackground())
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = theme.accent, style = if (isBold) TextStyles.body.semibold else TextStyles.body) }
}

/** 抽屜上方的標題列：標題置中，右上角關閉（或自訂的按鈕） */
@Composable
fun SheetHeader(title: String, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val dismiss = LocalDismiss.current
    var isClosing by remember { mutableStateOf(false) }
    // 浮動抽屜的標題列比較靠上，總高度相同
    val isFloating = isOnGlass
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = if (isFloating) 4.dp else 6.dp, bottom = if (isFloating) 11.5.dp else 6.dp).heightIn(min = 44.dp)) {
        if (leading != null) Box(Modifier.align(Alignment.CenterStart)) { leading() }
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 60.dp), color = colors.label, style = TextStyles.headline, maxLines = 1)
        Box(Modifier.align(Alignment.CenterEnd)) {
            if (trailing != null) trailing()
            else NavigationCircleButton("xmark", "關閉") {
                if (!isClosing) {
                    isClosing = true
                    dismiss()
                }
            }
        }
    }
}
