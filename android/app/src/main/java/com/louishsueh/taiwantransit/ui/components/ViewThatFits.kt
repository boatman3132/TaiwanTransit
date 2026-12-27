package com.louishsueh.taiwantransit.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints

/** 依序試每一種排法，用第一個寬度放得下的（都放不下用最後一個） */
@Composable
fun ViewThatFits(vararg options: @Composable () -> Unit, modifier: Modifier = Modifier) = SubcomposeLayout(modifier) { constraints ->
    for ((i, option) in options.withIndex()) {
        val measurables = subcompose(i, option)
        val width = measurables.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        if (width > constraints.maxWidth && i < options.lastIndex) continue
        val placeables = measurables.map { it.measure(constraints) }
        return@SubcomposeLayout layout(placeables.maxOfOrNull { it.width } ?: 0, placeables.maxOfOrNull { it.height } ?: 0) {
            for (p in placeables) p.place(0, 0)
        }
    }
    layout(0, 0) {}
}
