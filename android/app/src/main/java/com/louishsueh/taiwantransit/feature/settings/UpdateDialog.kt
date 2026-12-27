package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.louishsueh.taiwantransit.core.AppReleases
import com.louishsueh.taiwantransit.core.AppUpdater
import com.louishsueh.taiwantransit.ui.components.AppDialog
import com.louishsueh.taiwantransit.ui.components.DialogButton
import com.louishsueh.taiwantransit.util.Fmt

/** 查到新版本時問使用者要不要更新 */
@Composable
internal fun UpdateDialog() {
    val release = (AppUpdater.state as? AppUpdater.State.Available)?.release ?: return
    if (!AppUpdater.asks) return
    val context = LocalContext.current
    val close = { AppUpdater.asks = false }
    AppDialog(
        "有新版本 ${release.version}",
        listOf("下載大小 ${Fmt.bytes(release.size)}", AppReleases.summary(release.notes)).filter { it.isNotEmpty() }.joinToString("\n\n"),
        buttons = listOf(
            DialogButton("先不要", DialogButton.Style.cancel, action = close),
            DialogButton("更新") {
                close()
                AppUpdater.download(context, release)
            },
        ),
        onDismiss = close,
    )
}
