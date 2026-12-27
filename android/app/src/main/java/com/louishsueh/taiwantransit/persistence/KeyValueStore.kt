package com.louishsueh.taiwantransit.persistence

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** 簡單的設定儲存（等同 iOS 的 UserDefaults）；測試時換成放在記憶體裡的版本。 */
interface KeyValueStore {
    fun string(key: String): String?
    fun bool(key: String): Boolean?
    fun int(key: String): Int?
    fun double(key: String): Double?

    /** 值為 null 時刪除 */
    fun set(key: String, value: Any?)
    fun clear()

    fun remove(key: String) = set(key, null)
}

class PreferencesStore(private val preferences: SharedPreferences) : KeyValueStore {
    override fun string(key: String): String? = value(key) as? String
    override fun bool(key: String): Boolean? = value(key) as? Boolean
    override fun int(key: String): Int? = value(key) as? Int
    override fun double(key: String): Double? = (value(key) as? String)?.toDoubleOrNull()

    private fun value(key: String): Any? = preferences.all[key]

    override fun set(key: String, value: Any?) {
        val editor = preferences.edit()
        when (value) {
            null -> editor.remove(key)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            // SharedPreferences 沒有 Double，存成文字才不會失去精度
            is Double -> editor.putString(key, value.toString())
            is String -> editor.putString(key, value)
            else -> throw IllegalArgumentException("不支援的設定型別：${value::class}")
        }
        editor.apply()
    }

    override fun clear() = preferences.edit().clear().apply()
}

class MemoryStore : KeyValueStore {
    private val values = ConcurrentHashMap<String, Any>()

    override fun string(key: String): String? = values[key] as? String
    override fun bool(key: String): Boolean? = values[key] as? Boolean
    override fun int(key: String): Int? = values[key] as? Int
    override fun double(key: String): Double? = values[key] as? Double

    override fun set(key: String, value: Any?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    override fun clear() = values.clear()
}
