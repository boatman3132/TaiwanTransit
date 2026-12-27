package com.louishsueh.taiwantransit.ui.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** 「字型大小」的上限：調得更大時，`content` 裡仍以 `max` 倍排版（iOS 的 `.dynamicTypeSize(...)`） */
@Composable
fun MaxFontScale(max: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val limited = remember(density, context, max) {
        if (density.fontScale <= max) density
        // 用系統的換算表（Android 14 起，字越大放大得越少），不是直接乘上倍率
        else Density(context.createConfigurationContext(Configuration(context.resources.configuration).apply { fontScale = max }))
    }
    CompositionLocalProvider(LocalDensity provides limited, content = content)
}
