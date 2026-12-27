package com.louishsueh.taiwantransit.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import com.louishsueh.taiwantransit.MainActivity
import com.louishsueh.taiwantransit.R
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.ArrivalTone
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.model.display
import com.louishsueh.taiwantransit.model.spokenText
import com.louishsueh.taiwantransit.ui.AppTheme
import com.louishsueh.taiwantransit.ui.AutoSpacing
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.drawSymbol

/** 小工具的版面，依桌面上的實際大小（dp）決定 */
enum class WidgetFamily {
    /** 只有一列高：第一個收藏（iOS 鎖定畫面的長方形小工具） */
    row,
    small,
    medium,
    large;

    companion object {
        fun of(width: Int, height: Int): WidgetFamily = when {
            // 一列高大約 70 到 120；小、中尺寸的內容至少要 140 才放得下
            height < 140 -> row
            width < 230 -> small
            height < 270 -> medium
            else -> large
        }

    }
}

/** 小工具在桌面上的大小（dp） */
data class WidgetSize(val width: Int, val height: Int) {
    val family: WidgetFamily get() = WidgetFamily.of(width, height)

    companion object {
        /** 桌面沒有提供大小時當作中尺寸 */
        private val default = WidgetSize(364, 170)

        fun of(context: Context, options: Bundle): WidgetSize {
            // 直向時寬是最小寬、高是最大高；橫向相反
            val isPortrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            val width = options.getInt(if (isPortrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            val height = options.getInt(if (isPortrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            return if (width <= 0 || height <= 0) default else WidgetSize(width, height)
        }
    }
}

/** 把內容排成小工具的畫面 */
class WidgetViews(private val context: Context, private val size: WidgetSize) {
    private val metrics = context.resources.displayMetrics

    fun make(entry: FavoritesEntry, family: WidgetFamily = size.family): RemoteViews = when (family) {
        WidgetFamily.row -> row(entry)
        WidgetFamily.small -> small(entry)
        WidgetFamily.medium -> medium(entry)
        WidgetFamily.large -> large(entry)
    }

    private fun views(layout: Int, entry: FavoritesEntry) = RemoteViews(context.packageName, layout).apply {
        setImageViewBitmap(R.id.gradient, gradient(AppTheme.with(entry.themeID)))
        setOnClickPendingIntent(android.R.id.background, open("home"))
    }

    // MARK: 各種大小

    private fun row(entry: FavoritesEntry) = views(R.layout.widget_row, entry).apply {
        val first = entry.rows.firstOrNull()
        if (first == null) {
            setTextViewText(R.id.stop, context.getString(R.string.app_name))
            setTextViewText(R.id.route, context.getString(R.string.widget_no_favorite_stops))
            setViewVisibility(R.id.pill_box, View.GONE)
            return@apply
        }
        setTextViewText(R.id.stop, spaced(first.item.stopName))
        setTextViewText(R.id.route, spaced("${first.item.route.name} ${first.item.headsign}"))
        setPill(first.state, isLarge = true, isOnWhite = true)
        setOnClickPendingIntent(android.R.id.background, open(first))
        setContentDescription(android.R.id.background, describe(first))
    }

    private fun small(entry: FavoritesEntry) = views(R.layout.widget_small, entry).apply {
        setHeader(entry)
        val first = entry.rows.firstOrNull()
        setViewVisibility(R.id.content, if (first == null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.pill_box, if (first == null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.empty, if (first == null) View.VISIBLE else View.GONE)
        if (first == null) return@apply
        setTextViewText(R.id.stop, spaced(first.item.stopName))
        setTextViewText(R.id.route, spaced("${first.item.route.name} ${first.item.headsign}"))
        setPill(first.state, isLarge = true, isOnWhite = true)
        setOnClickPendingIntent(android.R.id.background, open(first))
        setContentDescription(android.R.id.background, describe(first))
    }

    private fun medium(entry: FavoritesEntry) = views(R.layout.widget_medium, entry).apply {
        setHeader(entry)
        setRows(entry, 3, R.layout.widget_medium_divider) { row ->
            RemoteViews(context.packageName, R.layout.widget_medium_cell).apply {
                setTextViewText(R.id.stop, spaced(row.item.stopName))
                setTextViewText(R.id.route, spaced(row.item.route.name))
                setTextViewText(R.id.headsign, spaced(row.item.headsign))
                setPill(row.state, isLarge = false)
            }
        }
    }

    private fun large(entry: FavoritesEntry) = views(R.layout.widget_large, entry).apply {
        setHeader(entry)
        setRows(entry, 6, R.layout.widget_large_divider) { row ->
            RemoteViews(context.packageName, R.layout.widget_large_row).apply {
                setTextViewText(R.id.route, spaced("${row.item.route.name} ${row.item.headsign}"))
                setTextViewText(R.id.stop, spaced(row.item.stopName))
                setPill(row.state, isLarge = true)
            }
        }
    }

    // MARK: 共用的部分

    private fun RemoteViews.setHeader(entry: FavoritesEntry) {
        setImageViewBitmap(R.id.header_icon, symbol("bus.fill", 11f, 14f, Color.White, FontWeight.Bold))
        setTextViewText(R.id.header_group, spaced(entry.groupName))
        setTextViewText(R.id.header_time, entry.error ?: Fmt.time(entry.date))
    }

    private fun RemoteViews.setRows(entry: FavoritesEntry, limit: Int, divider: Int, cell: (FavoriteArrival) -> RemoteViews) {
        val isEmpty = entry.rows.isEmpty()
        setViewVisibility(R.id.rows, if (isEmpty) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.empty, if (isEmpty) View.VISIBLE else View.GONE)
        if (isEmpty) setImageViewBitmap(R.id.empty_icon, symbol("heart.text.square", 20f, 26f, Color(0x993C3C43)))
        removeAllViews(R.id.rows)
        entry.rows.take(limit).forEachIndexed { i, row ->
            if (i > 0) addView(R.id.rows, RemoteViews(context.packageName, divider))
            addView(
                R.id.rows,
                cell(row).apply {
                    setOnClickPendingIntent(R.id.cell, open(row))
                    setContentDescription(R.id.cell, describe(row))
                },
            )
        }
    }

    /** 到站時間的膠囊。`isOnWhite`：底下墊了白色（小尺寸），深色模式也用深色字 */
    private fun RemoteViews.setPill(state: ArrivalState?, isLarge: Boolean, isOnWhite: Boolean = false) {
        val d = (state ?: ArrivalState.Unknown).display()
        val (color, shape) = when (d.tone) {
            ArrivalTone.arriving -> R.color.widget_arriving to R.drawable.widget_pill_arriving
            ArrivalTone.approaching -> R.color.widget_approaching to R.drawable.widget_pill_approaching
            ArrivalTone.normal ->
                if (isOnWhite) R.color.widget_normal_white to R.drawable.widget_pill_normal_white else R.color.widget_normal to R.drawable.widget_pill_normal
            ArrivalTone.inactive -> R.color.widget_inactive to R.drawable.widget_pill_inactive
        }
        setInt(R.id.pill, "setBackgroundResource", shape)
        for (id in listOf(R.id.pill_note, R.id.pill_text, R.id.pill_minutes)) {
            // 桌面切換深色模式時，系統會自己換成對應的顏色
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setColor(id, "setTextColor", color) else setTextColor(id, context.getColor(color))
        }
        setViewVisibility(R.id.pill_note, if (d.note == null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.pill_text, if (d.unit != null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.pill_minutes, if (d.unit == null) View.GONE else View.VISIBLE)
        d.note?.let { setTextViewText(R.id.pill_note, it) }
        val unit = d.unit
        if (unit == null) {
            val size = if (d.note != null) (if (isLarge) 12 else 10) else (if (isLarge) 13 else 11)
            setTextViewText(R.id.pill_text, spaced(if (state == null) "--" else d.text))
            setTextViewTextSize(R.id.pill_text, TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
        } else {
            // 「3 分」：單位小一號
            val text = SpannableString("${d.text} $unit")
            text.setSpan(AbsoluteSizeSpan(5, true), d.text.length, d.text.length + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(AbsoluteSizeSpan(UNIT_SIZE, true), d.text.length + 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setTextViewText(R.id.pill_minutes, text)
            setTextViewTextSize(R.id.pill_minutes, TypedValue.COMPLEX_UNIT_DIP, if (isLarge) 22f else 17f)
        }
    }

    /** 中文和英文、數字之間空一點（同 App 裡的文字，見 `AutoSpacing`） */
    private fun spaced(text: String): CharSequence {
        val positions = AutoSpacing.positions(text)
        if (positions.isEmpty()) return text
        val result = SpannableStringBuilder(text)
        for (p in positions.asReversed()) {
            result.insert(p, " ")
            result.setSpan(RelativeSizeSpan(0.5f), p, p + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return result
    }

    private fun describe(row: FavoriteArrival) = "${row.item.route.name} ${row.item.headsign}，${row.item.stopName}，${row.state?.spokenText() ?: "尚未更新"}"

    // MARK: 點擊、圖形

    private fun open(row: FavoriteArrival) = open("favorite/${row.item.id}")

    private fun open(path: String): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(Intent.ACTION_VIEW, Uri.parse("taiwantransit://$path"), context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun symbol(name: String, size: Float, box: Float, color: Color, weight: FontWeight = FontWeight.Normal): Bitmap =
        MapImage("widget.$name", Size(box, box)) { drawSymbol(it, name, Offset(box / 2, box / 2), size, color, weight) }.bitmap(metrics.density, metrics.densityDpi)

    /** 主題的漸層底（上到下） */
    private fun gradient(theme: AppTheme): Bitmap {
        // Android 12 以上由版面裁圓角（`WidgetRoot` 樣式），拉成小工具的大小就好；更早的版本要自己照實際大小畫圓角
        val isClipped = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val width = if (isClipped) 4f else size.width.toFloat()
        val height = if (isClipped) 256f else size.height.toFloat()
        val scale = if (isClipped) 1f else 1.5f
        val radius = if (isClipped) 0f else 22f
        val bitmap = Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, height, theme.top.toArgb(), theme.bottom.toArgb(), Shader.TileMode.CLAMP) }
        Canvas(bitmap).run {
            scale(scale, scale)
            drawRoundRect(0f, 0f, width, height, radius, radius, paint)
        }
        return bitmap
    }

    private companion object {
        /** 「分」的字級 */
        const val UNIT_SIZE = 9
    }
}
