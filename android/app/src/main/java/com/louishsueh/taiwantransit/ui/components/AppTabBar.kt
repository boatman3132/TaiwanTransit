package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.R
import com.louishsueh.taiwantransit.core.AppTab
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.theme

/** 分頁列高度（不含系統導覽列） */
val appTabBarHeight = 50.dp

/** 最下方分頁列：滿版、半透明，所有畫面都會顯示；地圖與列表可以延伸到分頁列後面。 */
@Composable
fun AppTabBar(bottomInset: Dp, modifier: Modifier = Modifier) {
    val background by animateColorAsState(if (app.router.mapsUnderTabBar > 0) colors.tabBarOverMap else colors.tabBar, tween(200), label = "tabBar")
    Box(modifier.fillMaxWidth().background(background).testTag("app.tabBar")) {
        Row(Modifier.fillMaxWidth().padding(bottom = bottomInset).height(appTabBarHeight)) {
            Item(AppTab.home, "首頁", symbol = "house.fill")
            Item(AppTab.search, "公車", image = R.drawable.tab_bus)
            Item(AppTab.bike, "YouBike", symbol = "bicycle")
            Item(AppTab.tra, "臺鐵", image = R.drawable.tab_tra)
            Item(AppTab.metro, "捷運", image = R.drawable.tab_metro)
        }
        Separator(color = colors.label.copy(alpha = 0.18f), thickness = (1 / LocalDensity.current.density).dp)
    }
}

/** 地圖延伸到分頁列後面的頁面：分頁列透出一點地圖的顏色 */
@Composable
fun TabBarOverMap() {
    val router = app.router
    PageAppearance(onAppear = { router.mapsUnderTabBar++ }, onDisappear = { router.mapsUnderTabBar-- })
}

@Composable
private fun RowScope.Item(tab: AppTab, title: String, symbol: String? = null, image: Int? = null) {
    val router = app.router
    val isSelected = router.tab == tab
    val color = if (isSelected) theme.accent else colors.gray
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { router.tapTab(tab) }
            .semantics { selected = isSelected }
            .testTag("tab.${tab.name}"),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(27.dp), contentAlignment = Alignment.Center) {
            if (symbol != null) Symbol(symbol, 20, tint = color)
            else if (image != null) Icon(painterResource(image), contentDescription = null, tint = color)
        }
        Text(title, color = color, style = TextStyles.fixed(10, FontWeight.Medium, 13), maxLines = 1)
    }
}
