package com.louishsueh.taiwantransit.model

import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.max

enum class ArrivalTone {
    /** 進站中（紅） */
    arriving,

    /** 將到站（綠） */
    approaching,

    /** 一般分鐘數（灰） */
    normal,

    /** 未發車、末班駛離等（淡灰） */
    inactive,
}

data class ArrivalDisplay(
    val text: String,
    val unit: String?,
    val tone: ArrivalTone,
    /** 上面多一行小字，標明不是即時資料（「尚未發車」） */
    val note: String? = null,
    /** 平常不一定會開的班次：外框畫成虛線 */
    val isUnsure: Boolean = false,
)

/** 倒數幾分鐘到站。推算的時間沒有準到能說「進站中」，最少是 1 分 */
fun ScheduledArrival.minutesLeft(now: Instant): Int = max(1, arrival.timeIntervalSince(now).toInt() / 60)

/** 60 秒內顯示「進站中」，180 秒內顯示「將到站」。 */
const val ARRIVING_THRESHOLD = 60
const val APPROACHING_THRESHOLD = 180

/** `marksUnsure`：平常不一定會開的班次要不要標出來（路線頁與站牌頁才標，收藏與小工具維持「尚未發車」） */
fun ArrivalState.display(now: Instant = Instant.now(), marksUnsure: Boolean = false): ArrivalDisplay = when (this) {
    is ArrivalState.Seconds -> when {
        value < ARRIVING_THRESHOLD -> ArrivalDisplay("進站中", null, ArrivalTone.arriving)
        value < APPROACHING_THRESHOLD -> ArrivalDisplay("將到站", null, ArrivalTone.approaching)
        else -> ArrivalDisplay("${value / 60}", "分", ArrivalTone.normal)
    }
    is ArrivalState.NotDeparted ->
        if (next != null && next > now) ArrivalDisplay(Fmt.time(next), null, ArrivalTone.normal)
        else ArrivalDisplay("未發車", null, ArrivalTone.inactive)
    is ArrivalState.Scheduled -> {
        val isUnsure = marksUnsure && arrival.isUnsure
        ArrivalDisplay(
            "預估${arrival.minutesLeft(now)}分", null, ArrivalTone.normal,
            note = if (isUnsure) "不一定開" else "尚未發車", isUnsure = isUnsure,
        )
    }
    ArrivalState.NoStop -> ArrivalDisplay("不停靠", null, ArrivalTone.inactive)
    ArrivalState.LastBusPassed -> ArrivalDisplay("末班駛離", null, ArrivalTone.inactive)
    ArrivalState.NotOperating -> ArrivalDisplay("未營運", null, ArrivalTone.inactive)
    ArrivalState.Unknown -> ArrivalDisplay("--", null, ArrivalTone.inactive)
}

/** 排序用：越快到站越小。 */
val ArrivalState.sortValue: Int
    get() = when (this) {
        is ArrivalState.Seconds -> value
        is ArrivalState.NotDeparted ->
            if (next != null) 100_000 + max(0, next.timeIntervalSince(Instant.now()).toInt()) else 200_000
        // 有預計到站時間，就和即時到站的車一起依時間排
        is ArrivalState.Scheduled -> max(0, arrival.arrival.timeIntervalSince(Instant.now()).toInt())
        ArrivalState.NoStop -> 300_000
        ArrivalState.LastBusPassed -> 400_000
        ArrivalState.NotOperating -> 500_000
        ArrivalState.Unknown -> 600_000
    }

val ArrivalState.secondsValue: Int? get() = (this as? ArrivalState.Seconds)?.value

/** 還有車會來：有預估時間，或還沒發車 */
val ArrivalState.isRunning: Boolean
    get() = when (this) {
        is ArrivalState.Seconds, is ArrivalState.NotDeparted, is ArrivalState.Scheduled -> true
        ArrivalState.NoStop, ArrivalState.LastBusPassed, ArrivalState.NotOperating, ArrivalState.Unknown -> false
    }

/** 依時刻表推算的班次（還沒發車） */
val ArrivalState.scheduledValue: ScheduledArrival? get() = (this as? ArrivalState.Scheduled)?.arrival

/** 「17:20 發車」：還沒發車、推算得出來的班次，列在路線名稱旁邊；其他狀態回 null */
fun ArrivalState.departureText(now: Instant = Instant.now()): String? {
    val s = scheduledValue ?: return null
    return if (s.departure > now) "${Fmt.time(s.departure)} 發車" else null
}

/** 給語音、無障礙與通知使用的完整描述。 */
fun ArrivalState.spokenText(now: Instant = Instant.now(), marksUnsure: Boolean = false): String {
    scheduledValue?.let {
        return listOfNotNull(
            departureText(now) ?: "尚未發車", "預估 ${it.minutesLeft(now)} 分鐘後到站",
            if (marksUnsure && it.isUnsure) "這班車平常不一定會開" else null,
        ).joinToString("，")
    }
    val d = display(now)
    return if (d.unit != null) "${d.text} ${d.unit}鐘" else d.text
}
