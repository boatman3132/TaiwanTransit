package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.LocalInListRow
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text

/** 一般清單一列的高度（加上 1 dp 的分隔線，每列間隔同 iOS 的 52.33） */
val groupedRowHeight = 51.33.dp

/** 圓角卡片裡的一列，給 `LazyColumn` 用：很長的清單一列一列載入，只有第一列和最後一列有圓角 */
@Composable
fun GroupedRow(
    isFirst: Boolean, isLast: Boolean, modifier: Modifier = Modifier, separatorStart: Dp = 16.dp, separatorEnd: Dp = 16.dp,
    showsSeparator: Boolean = true, background: Color = cardColor, content: @Composable () -> Unit,
) {
    val top = if (isFirst) 26.dp else 0.dp
    val bottom = if (isLast) 26.dp else 0.dp
    Column(
        modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(background),
    ) {
        if (!isFirst && showsSeparator) Separator(Modifier.padding(start = separatorStart, end = separatorEnd))
        CompositionLocalProvider(LocalInListRow provides true, content)
    }
}

/** 並排的幾個選項擇一（iOS 的分段控制） */
@Composable
fun <T> SegmentedPicker(options: List<T>, selection: T, title: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) = BoxWithConstraints(
    modifier.fillMaxWidth().height(32.dp).background(colors.tertiaryFill, CircleShape).padding(vertical = 2.dp),
) {
    val width = maxWidth / options.size.coerceAtLeast(1)
    val position by animateFloatAsState(options.indexOf(selection).coerceAtLeast(0).toFloat(), label = "segment")
    Box(
        Modifier
            .offset(x = width * position)
            .width(width)
            .padding(horizontal = 2.dp)
            .fillMaxHeight()
            .shadow(1.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.2f), spotColor = Color.Black.copy(alpha = 0.2f))
            .background(if (colors.isDark) Color(0xFF636366) else Color.White, CircleShape),
    )
    Row(Modifier.fillMaxSize()) {
        for (option in options) {
            Box(
                Modifier.weight(1f).fillMaxHeight().press(role = Role.Tab) { onSelect(option) }.semantics { selected = option == selection },
                contentAlignment = Alignment.Center,
            ) { 
                // 高度固定，字也不跟著放大（和 iOS 一樣），才不會被裁掉
                Text(title(option), color = colors.label, style = TextStyles.fixed(13, if (option == selection) FontWeight.SemiBold else FontWeight.Medium, 16), maxLines = 1)
             }
        }
    }
}
