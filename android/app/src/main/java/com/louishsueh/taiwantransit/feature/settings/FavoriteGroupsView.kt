package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.feature.home.GroupEditorSheet
import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.EditableRows
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormFooter
import com.louishsueh.taiwantransit.ui.components.FormLabel
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.RowPlace
import com.louishsueh.taiwantransit.ui.components.SwipeAction
import com.louishsueh.taiwantransit.ui.components.SwipeActionRow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.footer
import com.louishsueh.taiwantransit.ui.components.groupedRowHeight
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.navigationButtonBackground
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.theme

@Composable
fun FavoriteGroupsView() {
    val favorites = app.favorites
    var editing by remember { mutableStateOf<FavoriteGroup?>(null) }
    var creating by remember { mutableStateOf(false) }
    var isEditingList by remember { mutableStateOf(false) }
    NavigationPage(
        "收藏群組",
        trailing = { EditButton(isEditingList) { isEditingList = !isEditingList } },
    ) { insets ->
        Form(insets) {
            Spacer(Modifier.height(35.dp))
            val groups = favorites.groups
            val move = { from: Int, to: Int -> favorites.moveGroups(setOf(from), to) }
            val row: @Composable (FavoriteGroup, RowPlace) -> Unit = { g, place ->
                // 分隔線算在列的高度裡：編輯時疊在列的下緣，其他時候在列與列之間另外佔 1 dp
                val height = if (isEditingList || place.isLast) groupedRowHeight + 1.dp else groupedRowHeight
                Row(
                    Modifier.fillMaxWidth().press { editing = g }.heightIn(min = height)
                        .padding(start = 16.dp, end = if (isEditingList) 0.dp else 16.dp, top = 11.dp, bottom = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(g.title, color = theme.accent, style = TextStyles.body)
                    Text("${favorites.items(g.id).size} 個站牌", color = theme.accent.copy(alpha = 0.5f), style = TextStyles.body)
                }
            }
            if (isEditingList) EditableRows(
                groups, key = { it.id }, Modifier.padding(horizontal = 16.dp),
                onMove = move, onDelete = { favorites.deleteGroup(it.id) }, canDelete = { groups.size > 1 },
                background = colors.secondaryGroupedBackground, corner = 26.dp, row = row,
            )
            else EditableRows(groups, key = { it.id }, Modifier.padding(horizontal = 16.dp), onMove = move, dragsByLongPress = true) { g, place ->
                // 平常也能左滑刪除、長按拖曳
                SwipeActionRow(
                    place.isFirst, place.isLast, showsSeparator = !place.isLifted,
                    actions = if (groups.size > 1) listOf(SwipeAction("刪除", "trash", colors.red) { favorites.deleteGroup(g.id) }) else emptyList(),
                ) { row(g, place) }
            }
            FormFooter { Text("群組會顯示在首頁分頁。點選可重新命名，拖曳可調整順序。", color = colors.secondaryLabel, style = TextStyles.footnote.footer) }
            FormSection {
                row(onClick = { creating = true }) {
                    FormLabel("新增群組", "plus")
                }
            }
        }
    }
    editing?.let { GroupEditorSheet(it, onDismiss = { editing = null }) }
    if (creating) GroupEditorSheet(null, onDismiss = { creating = false })
}

/** 標題列右邊的「編輯」；編輯中變成打勾 */
@Composable
private fun EditButton(isEditing: Boolean, onClick: () -> Unit) {
    if (isEditing) Box(
        Modifier.press(onClick = onClick).size(44.dp).background(theme.accent, CircleShape).semantics { contentDescription = "完成" },
        contentAlignment = Alignment.Center,
    ) { Symbol("checkmark", 22, weight = FontWeight.Medium, tint = Color.White) }
    else Box(
        Modifier
            .press(onClick = onClick)
            .navigationButtonBackground()
            .height(44.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text("編輯", color = theme.accent, style = TextStyles.body.medium) }
}
