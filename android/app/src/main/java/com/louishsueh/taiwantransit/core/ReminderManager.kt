package com.louishsueh.taiwantransit.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.secondsValue
import com.louishsueh.taiwantransit.util.DISTANT_PAST
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant

/** 把提醒交給系統在指定時間發出（實作見 `AlarmReminderNotifier`） */
interface ReminderNotifier {
    /** 確認有通知權限；沒問過就先問使用者 */
    suspend fun requestAuthorization(): Boolean

    /** `fireIn` 秒後發出通知；同一個 `notificationID` 再排一次會取代前一個 */
    fun add(notificationID: String, threadID: String, title: String, body: String, fireIn: Double)

    /** 移除還沒發出的通知 */
    fun removePending(notificationIDs: Collection<String>)
}

/**
 * 到站提醒：依預估到站時間排程本機通知，App 每次更新到站時間時重新排程。
 *
 * 兩種模式：
 * - 單次：公車到站前 N 分鐘通知一次。
 * - 持續：公車進入 N 分鐘內後，每分鐘通知一次，直到進站。
 */
class ReminderManager(private val notifier: ReminderNotifier, private val now: () -> Instant = Instant::now) {
    data class Reminder(
        val route: BusRoute,
        val stopID: String,
        val stopName: String,
        val direction: Int,
        val leadMinutes: Int,
        /** N 分鐘內每分鐘持續提醒 */
        val continuous: Boolean = false,
    ) {
        val id: String get() = id(route, stopID)
    }

    var active by mutableStateOf<Map<String, Reminder>>(emptyMap())
        private set

    /** 每個提醒目前排定的通知（識別碼 → 預計發送時間） */
    private val planned = HashMap<String, Map<String, Instant>>()

    /** 每個提醒最近一則已送出通知的時間 */
    private val lastFired = HashMap<String, Instant>()

    fun isActive(route: BusRoute, stopID: String): Boolean = id(route, stopID) in active

    fun reminder(route: BusRoute, stopID: String): Reminder? = active[id(route, stopID)]

    fun cancel(route: BusRoute, stopID: String) {
        val id = id(route, stopID)
        active = active - id
        clearPending(id)
        lastFired.remove(id)
    }

    /** 設定提醒；回傳要顯示給使用者的訊息。 */
    suspend fun set(
        route: BusRoute, stopID: String, stopName: String, direction: Int, leadMinutes: Int,
        continuous: Boolean = false, current: ArrivalState?,
    ): String {
        if (!notifier.requestAuthorization()) return "請到「設定」開啟本 App 的通知權限，才能使用到站提醒。"
        val reminder = Reminder(route, stopID, stopName, direction, leadMinutes, continuous)
        clearPending(reminder.id)
        lastFired.remove(reminder.id)
        active = active + (reminder.id to reminder)
        val seconds = current?.secondsValue
            ?: return "已設定提醒：公車目前尚未發車，發車後會依到站時間通知你（需保持 App 開啟）。"
        schedule(reminder, seconds)
        if (continuous) {
            return if (seconds <= leadMinutes * 60) "公車已在 $leadMinutes 分鐘內，進站前每分鐘提醒你。"
            else "公車進入 $leadMinutes 分鐘內後，每分鐘提醒你一次，直到進站。"
        }
        return if (seconds <= leadMinutes * 60) "公車即將到站！" else "將在公車到站前約 $leadMinutes 分鐘通知你。"
    }

    /** 以最新到站時間重新排程。 */
    fun update(arrivals: Map<ArrivalKey, ArrivalState>) {
        for (reminder in active.values.toList()) {
            val seconds = arrivals[ArrivalKey(reminder.route.providerID, reminder.stopID)]?.secondsValue ?: continue
            schedule(reminder, seconds)
        }
    }

    private fun schedule(r: Reminder, etaSeconds: Int) =
        if (r.continuous) scheduleContinuous(r, etaSeconds) else scheduleOnce(r, etaSeconds)

    private fun scheduleOnce(r: Reminder, etaSeconds: Int) {
        val minutes = maxOf(0, etaSeconds / 60)
        val where = "${r.route.headsign(r.direction)}・${r.stopName}"
        val body = if (minutes <= r.leadMinutes) "$where 公車快到了，準備上車！" else "$where 約 ${r.leadMinutes} 分鐘後到站"
        val fireIn = maxOf(1.0, (etaSeconds - r.leadMinutes * 60).toDouble())
        clearPending(r.id)
        notifier.add(r.id, r.id, "${r.route.name} 即將到站", body, fireIn)
        if (fireIn <= 1) {
            // 已送出「即將到站」通知，提醒結束
            active = active - r.id
            planned.remove(r.id)
        }
    }

    /**
     * 進入 N 分鐘內後，每個整分鐘點（剩 k 分鐘，k = N…1）各發一則；
     * 已經在 N 分鐘內時，先立即發一則目前剩餘時間。
     */
    private fun scheduleContinuous(r: Reminder, etaSeconds: Int) {
        val now = now()
        // 先前排定、時間已過的通知視為已送出
        planned[r.id]?.values?.filter { it <= now }?.maxOrNull()?.let { past ->
            lastFired[r.id] = maxOf(lastFired[r.id] ?: DISTANT_PAST, past)
        }
        clearPending(r.id)

        val fires = ArrayList<Pair<Double, Int>>()
        if (etaSeconds <= r.leadMinutes * 60) fires += 1.0 to maxOf(0, etaSeconds / 60)
        for (k in r.leadMinutes downTo 1) {
            val fireIn = (etaSeconds - k * 60).toDouble()
            if (fireIn > 1) fires += fireIn to k
        }

        // 與上一則（或彼此）間隔太近的略過
        var last = lastFired[r.id]
        val plan = HashMap<String, Instant>()
        val where = "${r.route.headsign(r.direction)}・${r.stopName}"
        for ((fireIn, minutesLeft) in fires) {
            val date = now.adding(fireIn)
            if (last != null && date.timeIntervalSince(last) < minGap) continue
            val notificationID = "${r.id}#$minutesLeft"
            val body = if (minutesLeft <= 0) "$where 公車即將進站，準備上車！" else "$where 約 $minutesLeft 分鐘後進站"
            notifier.add(notificationID, r.id, "${r.route.name} 即將進站", body, fireIn)
            plan[notificationID] = date
            last = date
        }
        planned[r.id] = plan

        if (etaSeconds < 60) {
            // 已到最後一分鐘：這則送出後提醒結束
            active = active - r.id
            planned.remove(r.id)
            lastFired.remove(r.id)
        }
    }

    /** 移除這個提醒所有尚未送出的通知（單次與持續模式的識別碼都清掉）。 */
    private fun clearPending(id: String) {
        val ids = listOf(id) + (0..AppSettings.reminderMinuteRange.last).map { "$id#$it" } + planned[id]?.keys.orEmpty()
        notifier.removePending(ids)
        planned.remove(id)
    }

    companion object {
        /** 持續提醒兩則通知之間至少間隔多久（避免每次更新到站時間都立刻再發一則） */
        const val minGap = 50.0

        private fun id(route: BusRoute, stopID: String) = "${route.id}#$stopID"
    }
}
