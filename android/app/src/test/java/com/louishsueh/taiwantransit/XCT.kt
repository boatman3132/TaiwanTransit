package com.louishsueh.taiwantransit

import org.junit.Assert
import java.io.File
import java.time.Instant
import kotlin.math.abs

// 單元測試由 iOS 版的 XCTest 移植過來；保留同樣的檢查函式名稱，兩邊容易對照。

/** iOS 專案裡的測試樣本（TaiwanTransitTests/Fixtures） */
object Fixture {
    fun data(name: String): ByteArray = File(System.getProperty("transit.fixtures")!!, name).readBytes()
}

fun instant(seconds: Number): Instant = Instant.ofEpochMilli((seconds.toDouble() * 1000).toLong())

/** ISO 8601 時間文字（等同 ISO8601DateFormatter） */
fun isoDate(text: String): Instant? = runCatching { java.time.OffsetDateTime.parse(text).toInstant() }.getOrNull()

/** 整數與小數、Set 與 List 內的數字一律換成同一種型別再比較 */
private fun normalized(value: Any?): Any? = when (value) {
    is Number -> value.toDouble()
    is List<*> -> value.map { normalized(it) }
    is Set<*> -> value.map { normalized(it) }.toSet()
    is Map<*, *> -> value.map { normalized(it.key) to normalized(it.value) }.toMap()
    is Pair<*, *> -> normalized(value.first) to normalized(value.second)
    is ByteArray -> value.toList()
    else -> value
}

fun XCTAssertEqual(a: Any?, b: Any?, message: String = "") = when {
    a is Set<*> && b is List<*> -> Assert.assertEquals(message, normalized(b.toSet()), normalized(a))
    a is List<*> && b is Set<*> -> Assert.assertEquals(message, normalized(b), normalized(a.toSet()))
    else -> Assert.assertEquals(message, normalized(b), normalized(a))
}

fun XCTAssertEqual(a: Number?, b: Number?, accuracy: Number, message: String = "") {
    Assert.assertNotNull(message, a)
    Assert.assertEquals(message, b!!.toDouble(), a!!.toDouble(), accuracy.toDouble())
}

fun XCTAssertNotEqual(a: Any?, b: Any?, message: String = "") = Assert.assertNotEquals(message, normalized(b), normalized(a))
fun XCTAssertTrue(value: Boolean?, message: String = "") = Assert.assertEquals(message, true, value)
fun XCTAssertFalse(value: Boolean?, message: String = "") = Assert.assertEquals(message, false, value)
fun XCTAssertNil(value: Any?, message: String = "") = Assert.assertNull(message, value)
fun XCTAssertNotNil(value: Any?, message: String = "") = Assert.assertNotNull(message, value)
fun XCTFail(message: String = ""): Nothing = throw AssertionError(message)

fun <T : Any> XCTUnwrap(value: T?, message: String = ""): T = value ?: throw AssertionError("不應為 null $message")

@Suppress("UNCHECKED_CAST")
private fun compare(a: Any?, b: Any?): Int =
    if (a is Number && b is Number) a.toDouble().compareTo(b.toDouble()) else (a as Comparable<Any?>).compareTo(b)

fun XCTAssertLessThan(a: Any?, b: Any?, message: String = "") = Assert.assertTrue("$a 應小於 $b $message", compare(a, b) < 0)
fun XCTAssertLessThanOrEqual(a: Any?, b: Any?, message: String = "") = Assert.assertTrue("$a 應小於等於 $b $message", compare(a, b) <= 0)
fun XCTAssertGreaterThan(a: Any?, b: Any?, message: String = "") = Assert.assertTrue("$a 應大於 $b $message", compare(a, b) > 0)
fun XCTAssertGreaterThanOrEqual(a: Any?, b: Any?, message: String = "") = Assert.assertTrue("$a 應大於等於 $b $message", compare(a, b) >= 0)

/** 執行後應該丟出例外；回傳那個例外 */
inline fun XCTAssertThrowsError(block: () -> Unit): Exception {
    try {
        block()
    } catch (e: Exception) {
        return e
    }
    throw AssertionError("應該要失敗")
}

val Collection<*>.count: Int get() = size
val Map<*, *>.count: Int get() = size
val String.count: Int get() = codePointCount(0, length)

fun close(a: Double, b: Double, accuracy: Double = 1e-6) = abs(a - b) <= accuracy
