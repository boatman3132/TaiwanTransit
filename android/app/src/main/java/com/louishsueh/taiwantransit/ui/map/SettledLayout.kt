package com.louishsueh.taiwantransit.ui.map

import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 地圖停下來後重排站名、編號牌。平常馬上排；跟著使用者移動時地圖一直在變，最多每秒排一次。 */
class SettledLayout(private val controller: MapController, private val scope: CoroutineScope, private val layout: () -> Unit) {
    private var last = Instant.MIN
    private var pending: Job? = null

    /** 地圖停下來時呼叫 */
    fun settle() {
        pending?.cancel()
        val wait = if (last == Instant.MIN) 0.0 else 1 - Instant.now().timeIntervalSince(last)
        if (controller.tracking == MapTracking.none || wait <= 0) {
            now()
            return
        }
        pending = scope.launch {
            delay((wait * 1000).toLong())
            now()
        }
    }

    /** 內容有變：馬上重排 */
    fun now() {
        last = Instant.now()
        layout()
    }
}
