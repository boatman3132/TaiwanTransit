package com.louishsueh.taiwantransit.util

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

/** 很久以前（比較用的起始值） */
val DISTANT_PAST: Instant = Instant.ofEpochSecond(-62_135_596_800L)

/** 與另一個時間相差幾秒（晚於它為正） */
fun Instant.timeIntervalSince(other: Instant): Double =
    (epochSecond - other.epochSecond).toDouble() + (nano - other.nano) / 1e9

/** 往後 seconds 秒（可為負、可帶小數） */
fun Instant.adding(seconds: Double): Instant = plusNanos((seconds * 1e9).roundToLong())

fun Instant.adding(seconds: Int): Instant = plusSeconds(seconds.toLong())

/** 這個時間到現在過了幾秒 */
fun Instant.age(now: Instant = Instant.now()): Double = now.timeIntervalSince(this)

/** 1970 年起算的秒數（存進設定用） */
val Instant.epochSeconds: Double get() = epochSecond + nano / 1e9

fun instantOf(epochSeconds: Double): Instant = Instant.ofEpochMilli((epochSeconds * 1000).roundToLong())

/** 「5 分鐘前」「昨天」這類說法 */
fun relativeText(date: Instant, now: Instant = Instant.now()): String {
    val seconds = now.timeIntervalSince(date).toLong()
    val days = ChronoUnit.DAYS.between(date.atZone(Fmt.taipeiZone).toLocalDate(), now.atZone(Fmt.taipeiZone).toLocalDate())
    return when {
        seconds < 60 -> "剛剛"
        seconds < 3_600 -> "${seconds / 60} 分鐘前"
        days == 0L || seconds < 6 * 3_600 -> "${seconds / 3_600} 小時前"
        days == 1L -> "昨天"
        days == 2L -> "前天"
        days < 14 -> "$days 天前"
        else -> "${days / 7} 週前"
    }
}
