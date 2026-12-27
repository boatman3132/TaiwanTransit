package com.louishsueh.taiwantransit.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 資料下載、解析用的背景範圍：等待的畫面關掉時，已經開始的下載仍會完成並存進快取 */
val DataScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** 會丟出例外的程式碼失敗時回 null；協程被取消時照常往外丟（等同 Swift 的 `try? await`） */
inline fun <T> attempt(block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

/** 同時多個請求只執行一次，大家等同一個結果。 */
class SingleFlight<T> {
    private val mutex = Mutex()
    private var running: Deferred<T>? = null

    suspend fun run(block: suspend () -> T): T {
        val task = mutex.withLock {
            running?.takeIf { !it.isCompleted } ?: DataScope.async { block() }.also { running = it }
        }
        try {
            return task.await()
        } finally {
            if (task.isCompleted) mutex.withLock { if (running === task) running = null }
        }
    }
}
