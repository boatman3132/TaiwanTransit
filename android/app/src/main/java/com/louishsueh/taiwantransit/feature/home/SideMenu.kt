package com.louishsueh.taiwantransit.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.R
import com.louishsueh.taiwantransit.core.AppRouter
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.feature.transitmap.TransitMapCountry
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.TransitIcon
import com.louishsueh.taiwantransit.ui.components.TransitIconView
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.theme

private class SideMenuItem(val id: String, val title: String, val icon: TransitIcon, val action: (AppRouter) -> Unit)

/** 公車、YouBike、臺鐵、捷運已在最下方分頁列，這裡不重複列出（附近站牌在公車分頁的鍵盤最下排） */
private val items = listOf(
    SideMenuItem("transitMap", "大眾運輸地圖", TransitIcon.Symbol("map")) { it.openFromHome(Destination.TransitMap(TransitMapCountry.taiwan)) },
    SideMenuItem("thsr", "高鐵時刻", TransitIcon.Image(R.drawable.logo_thsr)) { it.openFromHome(Destination.Rail(RailSystem.thsr)) },
    SideMenuItem("groups", "管理收藏群組", TransitIcon.Symbol("folder")) { it.openFromHome(Destination.FavoriteGroups) },
    SideMenuItem("theme", "主題顏色", TransitIcon.Symbol("paintpalette")) { it.openFromHome(Destination.ThemePicker) },
    SideMenuItem("settings", "設定", TransitIcon.Symbol("gearshape")) { it.openFromHome(Destination.Settings) },
    SideMenuItem("about", "關於與資料來源", TransitIcon.Symbol("info.circle")) { it.openFromHome(Destination.About) },
)

/** 首頁左側選單。 */
@Composable
fun SideMenu(isOpen: Boolean, topInset: Dp, bottomInset: Dp) {
    val router = app.router
    val close = { router.showSideMenu = false }
    val spec = tween<Float>(220, easing = LinearOutSlowInEasing)
    val slide = tween<androidx.compose.ui.unit.IntOffset>(220, easing = LinearOutSlowInEasing)
    AnimatedVisibility(isOpen, enter = fadeIn(spec), exit = fadeOut(spec)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "關閉選單", onClick = close),
        )
    }
    AnimatedVisibility(isOpen, enter = slideInHorizontally(slide) { -it }, exit = slideOutHorizontally(slide) { -it }) {
        Column(
            Modifier
                .width(290.dp)
                .fillMaxHeight()
                .background(colors.background)
                .pointerInput(Unit) {
                    var total = 0f
                    detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total < -60.dp.toPx()) close() }) { _, x -> total += x }
                },
        ) {
            Column(
                Modifier.fillMaxWidth().background(theme.gradient).padding(start = 22.dp, end = 22.dp, top = maxOf(70.dp, topInset + 24.dp), bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Symbol("bus.fill", 30, Modifier.padding(bottom = 4.dp), tint = Color.White)
                Text("搭車通", color = Color.White, style = TextStyles.title2.bold)
                Text("公車・捷運・臺鐵・高鐵・YouBike", color = Color.White.copy(alpha = 0.85f), style = TextStyles.caption)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 8.dp + bottomInset)) {
                for (item in items) {
                    Row(
                        Modifier.fillMaxWidth().press { item.action(router) }.testTag("menu.${item.id}").height(50.dp).padding(horizontal = 22.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
                            TransitIconView(item.icon, theme.accent, 22, symbolSize = 17)
                        }
                        Text(item.title, color = colors.label, style = TextStyles.body)
                    }
                }
            }
        }
    }
}
