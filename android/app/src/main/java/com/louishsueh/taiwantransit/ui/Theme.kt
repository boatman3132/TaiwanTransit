package com.louishsueh.taiwantransit.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** App 主題（漸層頂部配色）。 */
data class AppTheme(
    val id: String,
    val name: String,
    val top: Color,
    val bottom: Color,
    /** 主要強調色（按鈕、選取中的分頁、路線線條） */
    val accent: Color,
    /** 漸層上的強調文字（例如選取中的方向） */
    val highlight: Color,
) {
    val gradient: Brush get() = Brush.verticalGradient(listOf(top, bottom))
    val horizontalGradient: Brush get() = Brush.horizontalGradient(listOf(top, bottom))

    companion object {
        private fun theme(id: String, name: String, top: String, bottom: String, accent: String, highlight: String) =
            AppTheme(id, name, colorHex(top), colorHex(bottom), colorHex(accent), colorHex(highlight))

        val all: List<AppTheme> = listOf(
            theme("lake", "湖水綠", "#5DBA9C", "#2F6A82", "#3D9A82", "#FFE27A"),
            theme("ocean", "海洋藍", "#5AA9E6", "#2B4E8C", "#3778C2", "#FFE27A"),
            theme("dusk", "暮光紫", "#9B86D6", "#46387A", "#7460B8", "#FFD6F2"),
            theme("sunset", "夕陽橘", "#F4A261", "#C2514A", "#D8693F", "#FFF3B0"),
            theme("forest", "森林綠", "#86BE6A", "#2E6640", "#4C9554", "#F5F7A8"),
            theme("sakura", "櫻花粉", "#F2A7BC", "#B8597B", "#C9638A", "#FFF0B3"),
            theme("night", "夜幕黑", "#59606B", "#1F2329", "#5E8FB8", "#FFE27A"),
        )

        fun with(id: String): AppTheme = all.firstOrNull { it.id == id } ?: all[0]
    }
}

val LocalAppTheme = staticCompositionLocalOf { AppTheme.all[0] }

/** 目前的 App 主題 */
val theme: AppTheme
    @Composable @ReadOnlyComposable get() = LocalAppTheme.current

/** 「#RRGGBB」→ 顏色；格式不符時為灰色 */
fun colorHex(hex: String): Color {
    val s = hex.trim().removePrefix("#")
    val value = s.toLongOrNull(16)
    if (s.length != 6 || value == null) return Color(0.5f, 0.5f, 0.5f)
    return Color(0xFF000000 or value)
}

/** 用於捷運線色（OSM 可能給 "orange" 這類名稱）。 */
fun colorLine(lineColor: String): Color =
    if (lineColor.startsWith("#")) colorHex(lineColor)
    else when (lineColor.lowercase()) {
        "orange" -> colorHex("#F8B61C")
        "red" -> colorHex("#E3002C")
        "blue" -> colorHex("#0070BD")
        "green" -> colorHex("#008659")
        else -> colorHex("#888888")
    }

val etaRed = colorHex("#E0464E")

/** 臺鐵誤點 6–9 分 */
val delayOrange = colorHex("#F08A24")
val plateBlue = colorHex("#3B7DC4")

/** 系統語意色：數值和 iOS 的 UIColor.label、systemGroupedBackground 等相同，兩個版本看起來才會一樣。 */
data class SystemColors(
    val isDark: Boolean,
    val background: Color,
    val secondaryBackground: Color,
    val tertiaryBackground: Color,
    val groupedBackground: Color,
    val secondaryGroupedBackground: Color,
    val tertiaryGroupedBackground: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val quaternaryLabel: Color,
    /** 清單裡列與列之間的線 */
    val separator: Color,
    /** 一般的細分隔線（iOS 的 `Divider`） */
    val divider: Color,
    val opaqueSeparator: Color,
    val gray: Color,
    val gray2: Color,
    val gray3: Color,
    val gray4: Color,
    val gray5: Color,
    val gray6: Color,
    val fill: Color,
    val secondaryFill: Color,
    val tertiaryFill: Color,
    val quaternaryFill: Color,
    val red: Color,
    val orange: Color,
    val yellow: Color,
    val green: Color,
    val teal: Color,
    val cyan: Color,
    val blue: Color,
    val indigo: Color,
    val purple: Color,
    val pink: Color,
    val brown: Color,
    /** 臺鐵誤點 3–5 分：淺色模式用深一點的黃，白底上才看得清楚 */
    val delayYellow: Color,
    /**
     * 浮在地圖上的卡片、搜尋列（iOS 的 regularMaterial）。Android 沒有背景模糊：改成幾乎不透明、
     * 帶一點地圖的顏色，看起來和 iOS 接近，地圖上的字也不會透出來干擾
     */
    val material: Color,

    /** 地圖上的圓形按鈕（systemThickMaterial） */
    val thickMaterial: Color,

    /** 分頁列（thinMaterial）；`tabBarOverMap`：地圖延伸到分頁列後面的頁面 */
    val tabBar: Color,
    val tabBarOverMap: Color,
) {
    /** 清單的列裡的次要文字：文字顏色的一半 */
    val rowSecondary: Color get() = label.copy(alpha = 0.5f)

    companion object {
        val light = SystemColors(
            isDark = false,
            background = Color(0xFFFFFFFF),
            secondaryBackground = Color(0xFFF2F2F7),
            tertiaryBackground = Color(0xFFFFFFFF),
            groupedBackground = Color(0xFFF2F2F7),
            secondaryGroupedBackground = Color(0xFFFFFFFF),
            tertiaryGroupedBackground = Color(0xFFF2F2F7),
            label = Color(0xFF000000),
            secondaryLabel = Color(0x993C3C43),
            tertiaryLabel = Color(0x4C3C3C43),
            quaternaryLabel = Color(0x2D3C3C43),
            separator = Color(0x17000000),
            divider = Color(0x4A3C3C43),
            opaqueSeparator = Color(0xFFC6C6C8),
            gray = Color(0xFF8E8E93),
            gray2 = Color(0xFFAEAEB2),
            gray3 = Color(0xFFC7C7CC),
            gray4 = Color(0xFFD1D1D6),
            gray5 = Color(0xFFE5E5EA),
            gray6 = Color(0xFFF2F2F7),
            fill = Color(0x33787880),
            secondaryFill = Color(0x28787880),
            tertiaryFill = Color(0x1E767680),
            quaternaryFill = Color(0x14747480),
            red = Color(0xFFFF383C),
            orange = Color(0xFFFF8D28),
            yellow = Color(0xFFFFCC00),
            green = Color(0xFF34C759),
            teal = Color(0xFF00C3D0),
            cyan = Color(0xFF00C0E8),
            blue = Color(0xFF0088FF),
            indigo = Color(0xFF6155F5),
            purple = Color(0xFFCB30E0),
            pink = Color(0xFFFF2D55),
            brown = Color(0xFFAC7F5E),
            delayYellow = Color(0.80f, 0.62f, 0.0f),
            material = Color(0xFAF2F5EE),
            thickMaterial = Color(0xF5F7F9F6),
            tabBar = Color(0xFFF5F5F5),
            tabBarOverMap = Color(0xFBE7EDE3),
        )
        val dark = SystemColors(
            isDark = true,
            background = Color(0xFF000000),
            secondaryBackground = Color(0xFF1C1C1E),
            tertiaryBackground = Color(0xFF2C2C2E),
            groupedBackground = Color(0xFF000000),
            secondaryGroupedBackground = Color(0xFF1C1C1E),
            tertiaryGroupedBackground = Color(0xFF2C2C2E),
            label = Color(0xFFFFFFFF),
            secondaryLabel = Color(0x99EBEBF5),
            tertiaryLabel = Color(0x4CEBEBF5),
            quaternaryLabel = Color(0x28EBEBF5),
            separator = Color(0x1FFFFFFF),
            divider = Color(0x99545458),
            opaqueSeparator = Color(0xFF38383A),
            gray = Color(0xFF8E8E93),
            gray2 = Color(0xFF636366),
            gray3 = Color(0xFF48484A),
            gray4 = Color(0xFF3A3A3C),
            gray5 = Color(0xFF2C2C2E),
            gray6 = Color(0xFF1C1C1E),
            fill = Color(0x5B787880),
            secondaryFill = Color(0x51787880),
            tertiaryFill = Color(0x3D767680),
            quaternaryFill = Color(0x2D747480),
            red = Color(0xFFFF4245),
            orange = Color(0xFFFF9230),
            yellow = Color(0xFFFFD600),
            green = Color(0xFF30D158),
            teal = Color(0xFF00D2E0),
            cyan = Color(0xFF3CD3FE),
            blue = Color(0xFF0091FF),
            indigo = Color(0xFF6D7CFF),
            purple = Color(0xFFDB34F2),
            pink = Color(0xFFFF375F),
            brown = Color(0xFFB78A66),
            delayYellow = Color(1.0f, 0.84f, 0.04f),
            material = Color(0xF926373C),
            thickMaterial = Color(0xF521272A),
            tabBar = Color(0xFF1F1F1F),
            tabBarOverMap = Color(0xFA243C40),
        )
    }
}

/** 不在 Compose 裡（畫地圖標示）時用的系統語意色 */
fun systemColors(isDark: Boolean): SystemColors = if (isDark) SystemColors.dark else SystemColors.light

val LocalSystemColors = staticCompositionLocalOf { SystemColors.light }

/** 目前在清單的列裡（SwiftUI 的 `List`、`Form`） */
val LocalInListRow = staticCompositionLocalOf { false }

/** 次要文字的顏色，同 SwiftUI 的 `.secondary`：清單的列裡是文字顏色的一半，其他地方是系統的灰色 */
val secondaryText: Color @Composable get() = if (LocalInListRow.current) colors.rowSecondary else colors.secondaryLabel

/** 目前（淺色／深色）的系統語意色 */
val colors: SystemColors
    @Composable @ReadOnlyComposable get() = LocalSystemColors.current

@Composable
@ReadOnlyComposable
fun systemColorsForDevice(): SystemColors = systemColors(isSystemInDarkTheme())
