package com.louishsueh.taiwantransit.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.persistence.FavoritesPersistence
import com.louishsueh.taiwantransit.ui.AppTheme
import com.louishsueh.taiwantransit.ui.ThemedContent
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.NavigationCircleButton
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.theme
import java.util.UUID

/** 「編輯小工具」：選擇這個小工具要顯示哪一個收藏群組 */
class WidgetConfigActivity : ComponentActivity() {
    private var widgetID = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetID = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, result())
        if (widgetID == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val data = FavoritesPersistence.load()
        val selected = WidgetSettings.groupID(widgetID) ?: FavoritesProvider.defaultGroup(data)?.id
        enableEdgeToEdge()
        setContent {
            ThemedContent(AppTheme.with(AppGroup.defaults.string("settings.theme") ?: "")) {
                val bars = WindowInsets.systemBars.asPaddingValues()
                CompositionLocalProvider(LocalPageInsets provides PageInsets(bars.calculateTopPadding(), bars.calculateBottomPadding())) {
                    GroupPicker(data.groups, selected, { group -> data.items(group).size }, ::choose, ::finish)
                }
            }
        }
    }

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetID)

    private fun choose(group: UUID) {
        WidgetUpdater.changeGroup(applicationContext, widgetID, group)
        setResult(RESULT_OK, result())
        finish()
    }
}

@Composable
private fun GroupPicker(groups: List<FavoriteGroup>, selected: UUID?, count: (UUID) -> Int, onChoose: (UUID) -> Unit, onCancel: () -> Unit) {
    NavigationPage("選擇收藏群組", leading = { NavigationCircleButton("xmark", "取消", onClick = onCancel) }) { insets ->
        Form(insets) {
            FormSection("群組", "小工具會顯示這個收藏群組的到站時間。", isFirst = true) {
                for (group in groups) row(onClick = { onChoose(group.id) }) {
                    Text(group.title, Modifier.weight(1f), color = colors.label, style = TextStyles.body)
                    Text("${count(group.id)} 個站牌", color = colors.secondaryLabel, style = TextStyles.body)
                    if (group.id == selected) Symbol("checkmark", 17, weight = FontWeight.SemiBold, tint = theme.accent, description = "目前選擇")
                }
            }
        }
    }
}
