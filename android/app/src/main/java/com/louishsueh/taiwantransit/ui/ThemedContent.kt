package com.louishsueh.taiwantransit.ui

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.louishsueh.taiwantransit.ui.components.TextStyles

/** 套用 App 主題與系統的淺色／深色 */
@Composable
fun ThemedContent(theme: AppTheme, content: @Composable () -> Unit) {
    val systemColors = systemColorsForDevice()
    CompositionLocalProvider(
        LocalAppTheme provides theme,
        LocalSystemColors provides systemColors,
        LocalContentColor provides systemColors.label,
        LocalTextStyle provides TextStyles.body,
        LocalTextSelectionColors provides TextSelectionColors(theme.accent, theme.accent.copy(alpha = 0.3f)),
        content = content,
    )
}
