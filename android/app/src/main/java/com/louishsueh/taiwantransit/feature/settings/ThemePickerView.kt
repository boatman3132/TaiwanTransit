package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.ui.AppTheme
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.press

@Composable
fun ThemePickerView() = NavigationPage("主題顏色", background = colors.background) { insets ->
    val settings = app.settings
    LazyVerticalGrid(
        GridCells.Adaptive(100.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = insets.top + 16.dp, bottom = insets.bottom + 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(AppTheme.all, key = { it.id }) { t ->
            val isSelected = settings.themeID == t.id
            Column(
                Modifier.press { settings.themeID = t.id }.semantics(mergeDescendants = true) { selected = isSelected },
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().height(120.dp).background(t.gradient, RoundedCornerShape(16.dp))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth().height(10.dp).background(Color.White.copy(alpha = 0.35f), CircleShape))
                        Text("12°", color = Color.White, style = TextStyles.fixed(24, FontWeight.Thin, 29))
                        Box(Modifier.size(22.dp, 3.dp).background(t.highlight, CircleShape))
                    }
                    if (isSelected) Symbol("checkmark.circle.fill", 22, Modifier.align(Alignment.TopEnd).padding(8.dp), tint = Color.White)
                }
                Text(t.name, color = colors.label, style = TextStyles.subheadline)
            }
        }
    }
}
