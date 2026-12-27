package com.louishsueh.taiwantransit.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.launch

private val weekdays = listOf("日", "一", "二", "三", "四", "五", "六")

/**
 * 月曆（iOS 的 `.datePickerStyle(.graphical)`）：左右滑動或按箭頭換月份，按年月標題改用滾輪選。
 *
 * @param from 可以選的最早時間，`to` 是最晚；超出範圍的日子不能點
 * @param showsTime 月曆下面多一列時間，按了跳出滾輪；沒有時間的月曆放在半透明的小面板上，標題排得比較緊、灰字比較深
 * @param arrowColor 換月份箭頭的顏色
 */
@Composable
fun GraphicalDatePicker(
    date: Instant, onChange: (Instant) -> Unit, from: Instant, to: Instant, modifier: Modifier = Modifier,
    showsTime: Boolean = true, arrowColor: Color = theme.accent,
) {
    val zone = Fmt.taipeiZone
    val selected = date.atZone(zone)
    val firstDay = from.atZone(zone).toLocalDate()
    val lastDay = to.atZone(zone).toLocalDate()
    val firstMonth = YearMonth.from(firstDay)
    val months = ChronoUnit.MONTHS.between(firstMonth, YearMonth.from(lastDay)).toInt() + 1
    val pager = rememberPagerState(ChronoUnit.MONTHS.between(firstMonth, YearMonth.from(selected)).toInt().coerceIn(0, months - 1)) { months }
    val scope = rememberCoroutineScope()
    var picksMonth by remember { mutableStateOf(false) }

    fun select(day: LocalDate, time: LocalTime) = onChange(day.atTime(time).atZone(zone).toInstant().coerceIn(from, to))

    BoxWithConstraints(modifier) {
        val cell = maxWidth / 7
        Column {
            MonthHeader(
                firstMonth.plusMonths(pager.currentPage.toLong()), picksMonth, arrowColor, pager.currentPage, months,
                Modifier.offset(y = if (showsTime) 0.dp else (-2.6).dp), { picksMonth = !picksMonth },
            ) {
                scope.launch { pager.animateScrollToPage(pager.currentPage + it) }
            }
            AnimatedContent(picksMonth, label = "month", transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) }) { showsWheel ->
                Box(Modifier.fillMaxWidth().height(30.dp + cell * 5)) {
                    if (showsWheel) {
                        MonthWheel(firstMonth.plusMonths(pager.currentPage.toLong()), firstMonth, months) { scope.launch { pager.scrollToPage(it) } }
                    } else {
                        Column {
                            Row(Modifier.padding(top = if (showsTime) 13.dp else 9.4.dp, bottom = if (showsTime) 0.dp else 3.6.dp).height(17.dp).clearAndSetSemantics {}) {
                                for (d in weekdays) {
                                    Text("週$d", Modifier.weight(1f), color = if (showsTime) colors.gray else colors.label.copy(alpha = 0.55f), style = TextStyles.fixed(13, FontWeight.SemiBold, 16), textAlign = TextAlign.Center)
                                }
                            }
                            HorizontalPager(pager, Modifier.fillMaxWidth().height(cell * 5)) { page ->
                                MonthGrid(firstMonth.plusMonths(page.toLong()), selected.toLocalDate(), firstDay, lastDay, cell, if (showsTime) 0.18f else 0.25f) { select(it, selected.toLocalTime()) }
                            }
                        }
                    }
                }
            }
            if (showsTime) TimeRow(selected.toLocalTime()) { select(selected.toLocalDate(), it) }
        }
    }
}

/** 「2026年12月 ›」和換月份的箭頭 */
@Composable
private fun MonthHeader(
    month: YearMonth, isOpen: Boolean, arrowColor: Color, page: Int, months: Int, modifier: Modifier, onToggle: () -> Unit, onMove: (Int) -> Unit,
) = Row(
    modifier.fillMaxWidth().height(44.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    val angle by animateFloatAsState(if (isOpen) 90f else 0f, label = "chevron")
    Row(
        Modifier.press(label = if (isOpen) "顯示月曆" else "選擇年份與月份", onClick = onToggle).height(44.dp).testTag("date.month"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${month.year}年${month.monthValue}月", color = if (isOpen) theme.accent else colors.label, style = TextStyles.headline)
        Symbol("chevron.right", 13, Modifier.rotate(angle), weight = FontWeight.Bold, tint = theme.accent)
    }
    Spacer(Modifier.weight(1f))
    if (isOpen) return@Row
    for ((symbol, name, step) in listOf(Triple("chevron.left", "上個月", -1), Triple("chevron.right", "下個月", 1))) {
        val enabled = page + step in 0 until months
        Box(
            Modifier.press(enabled) { onMove(step) }.size(width = 45.dp, height = 44.dp).semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) { Symbol(symbol, 20, weight = FontWeight.SemiBold, tint = if (enabled) arrowColor else colors.tertiaryLabel) }
    }
}

/** 一個月的日子；不管幾個星期高度都一樣，星期多的月份排得比較密 */
@Composable
private fun MonthGrid(month: YearMonth, selection: LocalDate, first: LocalDate, last: LocalDate, cell: Dp, disabledAlpha: Float, onSelect: (LocalDate) -> Unit) {
    val lead = month.atDay(1).dayOfWeek.value % 7
    val weeks = (lead + month.lengthOfMonth() + 6) / 7
    val today = LocalDate.now(Fmt.taipeiZone)
    val circle = minOf(44.dp, cell * 0.83f)
    Column(Modifier.height(cell * 5)) {
        for (week in 0 until weeks) Row(Modifier.fillMaxWidth().weight(1f)) {
            for (column in 0 until 7) {
                val number = week * 7 + column - lead + 1
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    if (number !in 1..month.lengthOfMonth()) return@Box
                    val day = month.atDay(number)
                    val isSelected = day == selection
                    val enabled = day in first..last
                    val accent = theme.accent
                    Box(
                        Modifier
                            .press(enabled) { onSelect(day) }
                            .semantics {
                                contentDescription = "${day.monthValue}月${number}日，週${weekdays[column]}"
                                selected = isSelected
                            }
                            .size(circle)
                            .background(if (!isSelected) Color.Transparent else if (day == today) accent else accent.copy(alpha = 0.12f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        val color = when {
                            !enabled -> colors.label.copy(alpha = disabledAlpha)
                            isSelected && day == today -> Color.White
                            isSelected || day == today -> accent
                            else -> colors.label
                        }
                        Text("$number", Modifier.clearAndSetSemantics {}, color = color, style = TextStyles.fixed(20, if (isSelected) FontWeight.SemiBold else FontWeight.Normal, 24))
                    }
                }
            }
        }
    }
}

/** 年、月兩個滾輪；沒有可選日子的月份比較淡，轉不過去 */
@Composable
private fun MonthWheel(month: YearMonth, first: YearMonth, months: Int, onSelect: (Int) -> Unit) {
    fun page(m: YearMonth) = ChronoUnit.MONTHS.between(first, m).toInt()
    val last = first.plusMonths((months - 1).toLong())
    val firstYear = first.year - 5
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        WheelSelection(Modifier.padding(horizontal = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(23.dp)) {
            WheelPicker(
                last.year + 6 - firstYear, month.year - firstYear,
                // 換了年份而月份超出範圍時，移到最接近的月份
                { onSelect(page(YearMonth.of(firstYear + it, month.monthValue)).coerceIn(0, months - 1)) },
                { "${firstYear + it}年" }, "年", Modifier.weight(181f),
                isEnabled = { firstYear + it in first.year..last.year }, alignment = Alignment.End,
            )
            WheelPicker(
                12, month.monthValue - 1, { onSelect(page(YearMonth.of(month.year, it + 1))) }, { "${it + 1}月" }, "月", Modifier.weight(166f),
                isLooping = true, isEnabled = { page(YearMonth.of(month.year, it + 1)) in 0 until months }, alignment = Alignment.Start,
            )
        }
    }
}

/** 滾輪中間標示選取項目的灰色長條 */
@Composable
private fun WheelSelection(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(34.dp).background(colors.tertiaryFill, CircleShape))

/** 時間：按右邊的膠囊跳出時、分兩個滾輪 */
@Composable
private fun TimeRow(time: LocalTime, onChange: (LocalTime) -> Unit) = Row(
    Modifier.fillMaxWidth().height(47.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    var isOpen by remember { mutableStateOf(false) }
    Text("時間", color = colors.label, style = TextStyles.headline)
    Spacer(Modifier.weight(1f))
    Box {
        Box(
            Modifier.press { isOpen = true }.testTag("date.time").height(36.dp).background(colors.tertiaryFill, CircleShape).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("%02d:%02d".format(time.hour, time.minute), color = if (isOpen) theme.accent else colors.label, style = TextStyles.body.monospacedDigit)
        }
        AppPopover(isOpen, { isOpen = false }) {
            Box(Modifier.width(232.dp).height(wheelHeight), contentAlignment = Alignment.Center) {
                WheelSelection(Modifier.padding(horizontal = 16.dp))
                Row(Modifier.padding(start = 36.dp, end = 45.dp)) {
                    WheelPicker(24, time.hour, { onChange(time.withHour(it)) }, { "%02d".format(it) }, "時", Modifier.weight(1f), isLooping = true)
                    WheelPicker(60, time.minute, { onChange(time.withMinute(it)) }, { "%02d".format(it) }, "分", Modifier.weight(1f), isLooping = true)
                }
            }
        }
    }
}
