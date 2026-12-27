package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.LocalInListRow
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.theme

/** 設定類頁面：灰底，內容是一組一組的白色圓角卡片 */
@Composable
fun Form(insets: PageInsets, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = insets.top, bottom = insets.bottom + 24.dp),
        content = content,
    )
}

/** 一整段說明文字的列：上下留白比一般的列多 */
val paragraphRowPadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp)

class FormSectionScope {
    internal class Item(val onClick: (() -> Unit)?, val padding: PaddingValues, val separatorStart: Dp, val content: @Composable RowScope.() -> Unit)

    internal val items = ArrayList<Item>()

    /** 一列；有 `onClick` 時整列都可以點。下面的分隔線從文字開始的地方畫起：開頭有圖示時用 `separatorStart` 指定 */
    fun row(
        onClick: (() -> Unit)? = null,
        padding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 9.5.dp),
        separatorStart: Dp = 16.dp,
        content: @Composable RowScope.() -> Unit,
    ) {
        items += Item(onClick, padding, separatorStart, content)
    }
}

/** 一組設定：標題、白色圓角卡片、下方說明 */
@Composable
fun FormSection(
    header: String? = null,
    footer: String? = null,
    isFirst: Boolean = false,
    footerContent: (@Composable () -> Unit)? = null,
    content: FormSectionScope.() -> Unit,
) {
    val scope = FormSectionScope().apply(content)
    if (scope.items.isEmpty()) return
    if (header != null) {
        // 浮動抽屜裡的第一組離標題列比較近
        val top = if (!isFirst) 27.dp else if (isOnGlass) 9.dp else 19.dp
        Text(
            header, Modifier.padding(start = 32.dp, end = 32.dp, top = top, bottom = 11.dp),
            color = colors.secondaryLabel, style = TextStyles.headline,
        )
    } else {
        Spacer(Modifier.height(35.dp))
    }
    FormCard {
        scope.items.forEachIndexed { i, item ->
            if (i > 0) Separator(Modifier.padding(start = scope.items[i - 1].separatorStart, end = 16.dp))
            // 分隔線算在上面那一列的高度裡，最後一列沒有分隔線但一樣高
            FormRow(item, if (i == scope.items.lastIndex) groupedRowHeight + 1.dp else groupedRowHeight)
        }
    }
    if (footer != null || footerContent != null) FormFooter {
        if (footerContent != null) footerContent()
        else Text(footer!!, color = colors.secondaryLabel, style = TextStyles.footnote.footer)
    }
}

/** 卡片下方的說明文字：下方比較靠近下一組，少佔 12 點 */
@Composable
fun FormFooter(content: @Composable () -> Unit) = Box(
    Modifier
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, (placeable.height - 12.dp.roundToPx()).coerceAtLeast(0)) { placeable.place(0, 0) }
        }
        .padding(start = 32.dp, end = 32.dp, top = 8.dp),
) { content() }

/** 卡片的底色；沒有指定時是白色（深色模式深灰） */
val LocalFormCardColor = compositionLocalOf { Color.Unspecified }

/** 目前在浮動抽屜（灰底）上：iOS 毛玻璃上的次要文字、開關、加減按鈕是另一組顏色 */
internal val isOnGlass: Boolean @Composable get() = LocalFormCardColor.current.isSpecified

internal val cardColor: Color @Composable get() = LocalFormCardColor.current.takeOrElse { colors.secondaryGroupedBackground }

/** 白色圓角卡片 */
@Composable
fun FormCard(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier
        .padding(horizontal = 16.dp)
        .fillMaxWidth()
        .clip(RoundedCornerShape(26.dp))
        .background(cardColor),
    content = content,
)

@Composable
private fun FormRow(item: FormSectionScope.Item, minHeight: Dp) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val background by animateColorAsState(if (pressed) colors.gray4.copy(alpha = if (colors.isDark) 1f else 0.7f) else Color.Transparent, label = "row")
    var modifier = Modifier.fillMaxWidth().background(background)
    if (item.onClick != null) modifier = modifier.clickable(interaction, null, role = Role.Button, onClick = item.onClick)
    CompositionLocalProvider(LocalContentColor provides colors.label, LocalInListRow provides true) {
        ProvideTextStyle(TextStyles.body) {
            Row(
                modifier.heightIn(min = minHeight).padding(item.padding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = item.content,
            )
        }
    }
}

/** `FormLabel` 的文字從卡片左邊算起的位置，下面的分隔線從這裡開始 */
val labelSeparatorStart = 48.dp

/** 圖示＋文字的一列（iOS 的 `Label`）：圖示對齊同一欄 */
@Composable
fun FormLabel(text: String, symbol: String, color: Color = theme.accent) {
    Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Symbol(symbol, 19.2f, tint = color) }
    Text(text, Modifier.padding(start = 8.dp), color = color)
}

/** 列右邊的「>」 */
@Composable
fun DisclosureIndicator(modifier: Modifier = Modifier) =
    Symbol("chevron.right", 14, modifier.padding(start = 4.dp, end = 2.dp), weight = FontWeight.SemiBold, tint = colors.tertiaryLabel)

/** 一個像素高的分隔線（iOS 的 `Divider`） */
@Composable
fun Divider(modifier: Modifier = Modifier) = Separator(modifier, colors.divider, (1 / LocalDensity.current.density).dp)

/** 清單裡列與列之間的分隔線 */
@Composable
fun Separator(modifier: Modifier = Modifier, color: Color = colors.separator, thickness: Dp = 1.dp) =
    Box(modifier.fillMaxWidth().height(thickness).background(color))

/** 標題在左、數值在右的一列 */
@Composable
fun RowScope.LabeledContent(title: String, value: String? = null, content: (@Composable RowScope.() -> Unit)? = null) {
    Text(title)
    Spacer(Modifier.weight(1f))
    if (value != null) Text(value, color = if (isOnGlass) colors.label.copy(alpha = if (colors.isDark) 0.6f else 0.55f) else colors.secondaryLabel)
    content?.invoke(this)
}

/** 開關 */
@Composable
fun Toggle(isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, description: String? = null) {
    val track by animateColorAsState(if (isOn) theme.accent else if (isOnGlass) colors.label.copy(alpha = 0.285f) else colors.gray3, label = "track")
    val x by animateDpAsState(if (isOn) 24.dp else 2.dp, label = "knob")
    Box(
        modifier
            // 開關的右緣比同一欄的文字、按鈕再出去一點
            .offset(x = 2.dp)
            .size(63.dp, 28.dp)
            .clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Switch) { onChange(!isOn) }
            .semantics {
                toggleableState = ToggleableState(isOn)
                if (description != null) contentDescription = description
            }
            .background(if (enabled) track else track.copy(alpha = 0.5f), CircleShape),
    ) {
        Box(Modifier.offset(x, 2.dp).size(37.dp, 24.dp).shadow(1.dp, CircleShape).background(Color.White, CircleShape))
    }
}

/** 加減按鈕 */
@Composable
fun Stepper(canDecrement: Boolean, canIncrement: Boolean, label: String, onDecrement: () -> Unit, onIncrement: () -> Unit, modifier: Modifier = Modifier) {
    val background = if (isOnGlass) colors.label.copy(alpha = if (colors.isDark) 0.076f else 0.04f) else colors.tertiaryFill
    Row(
        modifier.size(93.dp, 32.dp).clip(CircleShape).background(background).semantics { stateDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepperHalf("minus", "減少", canDecrement, Modifier.weight(1f), onDecrement)
        Box(Modifier.width(1.dp).height(24.dp).background(if (isOnGlass) colors.label.copy(alpha = 0.11f) else colors.gray3, CircleShape))
        StepperHalf("plus", "增加", canIncrement, Modifier.weight(1f), onIncrement)
    }
}

@Composable
private fun StepperHalf(symbol: String, description: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier.fillMaxHeight().press(enabled, onClick = onClick).semantics { contentDescription = description },
    contentAlignment = Alignment.Center,
) { Symbol(symbol, 16, weight = FontWeight.Medium, tint = if (enabled) colors.label else colors.tertiaryLabel) }

/** 單行輸入欄位（沒有外框，放在 `FormSection` 的列裡） */
@Composable
fun PlainTextField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    style: androidx.compose.ui.text.TextStyle = TextStyles.body,
    color: Color = colors.label,
    placeholderColor: Color = colors.tertiaryLabel,
    enabled: Boolean = true,
) = BasicTextField(
    value, onChange, modifier,
    enabled = enabled,
    textStyle = style.copy(color = color),
    singleLine = true,
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    visualTransformation = visualTransformation,
    cursorBrush = SolidColor(theme.accent),
    decorationBox = { field ->
        Box(contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, color = placeholderColor, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            field()
        }
    },
)

/** 「目前選的值 ⌃⌄」：點了跳出選單 */
@Composable
fun <T> MenuPicker(
    selection: T, options: List<T>, title: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            // 選單開著時蓋住按鈕：按鈕先隱藏，才不會從圓角旁露出來
            Modifier.alpha(if (isOpen) 0f else 1f).press { isOpen = true }.padding(end = 1.7.dp, top = 5.7.dp, bottom = 5.7.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title(selection), color = theme.accent)
            Symbol("chevron.up.chevron.down", 13, weight = FontWeight.Medium, tint = theme.accent)
        }
        AppMenu(isOpen, { isOpen = false }) {
            for (option in options) MenuItem(title(option), isSelected = option == selection) { onSelect(option) }
        }
    }
}
