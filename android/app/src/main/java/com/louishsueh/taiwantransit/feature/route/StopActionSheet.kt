package com.louishsueh.taiwantransit.feature.route

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.AppSettings
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.FavoritesStore
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.persistence.FavoritesData
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppSheet
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormLabel
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.LabeledContent
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PlateBadge
import com.louishsueh.taiwantransit.ui.components.SheetDoneButton
import com.louishsueh.taiwantransit.ui.components.SheetHeader
import com.louishsueh.taiwantransit.ui.components.SheetSize
import com.louishsueh.taiwantransit.ui.components.Stepper
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.Toggle
import com.louishsueh.taiwantransit.ui.components.floatingSheetBackground
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.labelSeparatorStart
import com.louishsueh.taiwantransit.ui.components.rememberScope
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import kotlinx.coroutines.launch

/**
 * 長按站牌後的動作：查看此站所有路線、加入收藏、到站提醒（單次或 N 分鐘內持續）。
 *
 * @param companions 一起加入收藏的站牌（例如紅7 這站的紅7區）
 */
@Composable
fun StopActionSheet(
    route: BusRoute, stop: BusStop, direction: Int, state: ArrivalState?, vehicles: List<BusVehicle>,
    companions: List<FavoritesStore.Entry>, onDismiss: () -> Unit,
) = AppSheet(onDismiss, background = floatingSheetBackground, size = SheetSize.Medium(397.dp)) {
    val environment = app
    val favorites = environment.favorites
    val reminders = environment.reminders
    val settings = environment.settings
    val scope = rememberScope()
    val dismiss = LocalDismiss.current
    var message by remember { mutableStateOf<String?>(null) }
    // 這次提醒的設定；未調整前沿用「設定」裡的預設值
    var leadOverride by remember { mutableStateOf<Int?>(null) }
    var continuousOverride by remember { mutableStateOf<Boolean?>(null) }
    val lead = leadOverride ?: settings.reminderLeadMinutes
    val continuous = continuousOverride ?: settings.reminderContinuous
    val groupIDs = favorites.groupIDs(route, stop.id)
    val active = reminders.reminder(route, stop.id)

    Column {
        SheetHeader("站牌") { SheetDoneButton() }
        Form(LocalPageInsets.current) {
            FormSection(isFirst = true) {
                row(
                    onClick = if (!stop.location.isValid) null else ({
                        dismiss()
                        environment.router.push(Destination.StationAt(stop.name, stop.location, route.source))
                    }),
                    separatorStart = labelSeparatorStart,
                ) { FormLabel("查看此站所有路線", "list.bullet.rectangle", if (stop.location.isValid) theme.accent else colors.tertiaryLabel) }
                if (vehicles.isNotEmpty()) row {
                    Text(if (vehicles.any { it.isAtStop }) "在站公車" else "最近公車", color = secondaryText, style = TextStyles.footnote)
                    for (v in vehicles) PlateBadge(v)
                }
                message?.let { text -> row { Text(text, color = theme.accent, style = TextStyles.footnote.paragraph) } }
            }

            FormSection("收藏") {
                // 預設加入「最愛」：排在第一個；沒有「最愛」群組時也先列出，點了會新建
                if (favorites.defaultGroup == null) {
                    row(onClick = { favorites.toggleInDefaultGroup(FavoritesStore.Entry(route, stop.id, stop.name, direction, stop.location), companions) }, separatorStart = 44.7.dp) {
                        GroupLabel(FavoritesData.defaultGroupName, isAdded = false)
                    }
                }
                for (group in orderedGroups(favorites)) {
                    row(onClick = { favorites.toggle(FavoritesStore.Entry(route, stop.id, stop.name, direction, stop.location), companions, group.id) }, separatorStart = 44.7.dp) {
                        GroupLabel(group.title, isAdded = group.id in groupIDs)
                    }
                }
            }

            FormSection(
                "到站提醒",
                footer = if (active == null && continuous) "公車在 $lead 分鐘內進站時，每分鐘通知一次，直到公車進站。" else null,
            ) {
                if (active != null) {
                    row(separatorStart = labelSeparatorStart) { FormLabel(if (active.continuous) "${active.leadMinutes} 分鐘內每分鐘提醒" else "到站前 ${active.leadMinutes} 分鐘提醒", "bell.fill", colors.label) }
                    row(onClick = {
                        reminders.cancel(route, stop.id)
                        message = "已取消到站提醒"
                    }) { FormLabel("取消到站提醒", "bell.slash", colors.red) }
                } else {
                    row {
                        LabeledContent("提醒時間", "到站前 $lead 分鐘") {
                            val range = AppSettings.reminderMinuteRange
                            Stepper(lead > range.first, lead < range.last, "到站前 $lead 分鐘", { leadOverride = lead - 1 }, { leadOverride = lead + 1 })
                        }
                    }
                    row {
                        LabeledContent("$lead 分鐘內每分鐘持續提醒") {
                            Toggle(continuous, { continuousOverride = it }, description = "$lead 分鐘內每分鐘持續提醒")
                        }
                    }
                    row(onClick = {
                        scope.launch { message = reminders.set(route, stop.id, stop.name, direction, lead, continuous, state) }
                    }) { FormLabel(if (continuous) "開始持續提醒" else "到站前 $lead 分鐘提醒我", "bell") }
                }
            }
        }
    }
}

/** 「最愛」群組排第一，其餘照原順序。 */
private fun orderedGroups(favorites: FavoritesStore): List<FavoriteGroup> {
    val first = favorites.defaultGroup?.id
    return favorites.groups.sortedBy { it.id != first }
}

@Composable
private fun RowScope.GroupLabel(title: String, isAdded: Boolean) {
    Symbol(if (isAdded) "heart.fill" else "heart", 17, Modifier.padding(start = 1.4.dp, end = 0.7.dp), tint = if (isAdded) etaRed else colors.label.copy(alpha = 0.6f))
    Text(if (isAdded) "已加入「$title」" else "加入「$title」", color = theme.accent)
}

/** 路線資訊（營運業者、首末班、班距、票價…）。 */
@Composable
fun RouteInfoSheet(route: BusRoute, onDismiss: () -> Unit) = AppSheet(onDismiss, background = colors.groupedBackground, showsHandle = false, size = SheetSize.Large) {
    val context = LocalContext.current
    Box(Modifier.testTag("route.info")) {
        Form(PageInsets(60.5.dp, LocalPageInsets.current.bottom)) {
            FormSection("路線", isFirst = true) {
                row { LabeledContent("路線名稱", route.name) }
                if (route.endpointsText.isNotEmpty()) row { LabeledContent("起訖站", route.endpointsText) }
                if (route.cityName.isNotEmpty()) row { LabeledContent("區域", route.cityName) }
                row { LabeledContent("資料來源", route.source.displayName) }
            }
            if (route.details.isNotEmpty()) FormSection("營運資訊") {
                for (item in route.details) {
                    val url = item.url
                    if (url != null) {
                        row(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }) {
                            LabeledContent(item.title) { Symbol("arrow.up.right.square", 17, tint = theme.accent) }
                        }
                    } else {
                        row(padding = PaddingValues(horizontal = 16.dp, vertical = 14.67.dp)) {
                            Column(Modifier.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.title, color = secondaryText, style = TextStyles.caption)
                                Text(item.value, style = TextStyles.body.paragraph)
                            }
                        }
                    }
                }
            }
            FormSection {
                row { Text("資料僅供參考，實際以業者公告為準。", color = secondaryText, style = TextStyles.footnote) }
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.background(colors.groupedBackground.copy(alpha = 0.94f)).padding(top = 10.dp)) {
            SheetHeader("${route.name} 路線資訊") { SheetDoneButton() }
        }
    }
}
