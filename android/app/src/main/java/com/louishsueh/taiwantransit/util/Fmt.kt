package com.louishsueh.taiwantransit.util

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.roundToInt

object Fmt {
    val taipeiZone: ZoneId = ZoneId.of("Asia/Taipei")

    fun distance(meters: Double): String {
        if (meters < 1000) return "${meters.roundToInt()}m"
        return String.format(Locale.US, "%.1fkm", meters / 1000)
    }

    /** "0440" → "04:40" */
    fun hhmm(raw: String?): String? {
        val text = raw?.trim()
        if (text.isNullOrEmpty()) return null
        if (text.length == 4 && text.toIntOrNull() != null) return "${text.take(2)}:${text.takeLast(2)}"
        return text
    }

    /** "0715" → "7-15 分" */
    fun headway(raw: String?): String? {
        val text = raw?.trim()
        if (text.isNullOrEmpty()) return null
        val a = text.take(2).toIntOrNull()
        val b = text.takeLast(2).toIntOrNull()
        if (text.length != 4 || a == null || b == null) return text
        if (a == 0 && b == 0) return null
        return if (a == b) "$a 分" else "$a-$b 分"
    }

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(taipeiZone)
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US).withZone(taipeiZone)
    private val displayDateFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd EEE", Locale.TAIWAN).withZone(taipeiZone)

    fun time(date: Instant): String = timeFormatter.format(date)
    fun apiDate(date: Instant): String = dateFormatter.format(date)
    fun displayDate(date: Instant): String = displayDateFormatter.format(date)

    private val monthDayTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.TAIWAN).withZone(taipeiZone)

    /** 「7月25日 08:05」 */
    fun monthDayTime(date: Instant): String = monthDayTimeFormatter.format(date)

    /** 有千分位的數字（1,350） */
    fun number(value: Int): String = String.format(Locale.US, "%,d", value)

    /** 票價（$1,350） */
    fun price(value: Int): String = "$${number(value)}"

    /** 檔案大小，例如「1.7 MB」 */
    fun bytes(count: Long): String = when {
        count < 1_000 -> "$count 位元組"
        count < 1_000_000 -> "${count / 1_000} KB"
        count < 1_000_000_000 -> String.format(Locale.US, "%.1f MB", count / 1e6)
        else -> String.format(Locale.US, "%.2f GB", count / 1e9)
    }

    fun parseISO(string: String?): Instant? {
        if (string.isNullOrEmpty()) return null
        return try {
            OffsetDateTime.parse(string).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /** "08:05" → 從午夜起算的分鐘數 */
    fun minutesOfDay(hhmm: String): Int? {
        val parts = hhmm.split(":").filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return h * 60 + m
    }

    fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        if (h == 0) return "$m 分"
        return if (m == 0) "$h 小時" else "$h 小時 $m 分"
    }

    /** 分鐘數 → "HH:mm" */
    fun clock(minutes: Int): String = String.format(Locale.US, "%02d:%02d", (minutes / 60) % 24, minutes % 60)
}

/** 空字串（含只有空白）時為 null */
fun String.nonEmpty(): String? = if (isBlank()) null else this
