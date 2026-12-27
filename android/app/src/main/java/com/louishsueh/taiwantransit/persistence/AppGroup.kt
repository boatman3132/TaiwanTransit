package com.louishsueh.taiwantransit.persistence

import android.content.Context
import java.io.File

/** App 與小工具共用的設定儲存區。 */
object AppGroup {
    /**
     * UI 自動化測試（啟動 Intent 帶 uiTesting=true）：收藏、設定、TDX 金鑰改存到獨立的測試儲存區，
     * 測試清空資料時不會動到使用者自己的收藏與金鑰。
     */
    @Volatile
    var isUITesting = false

    private var stores: Stores = Stores.memory()

    private class Stores(
        val shared: KeyValueStore,
        val app: KeyValueStore,
        val uiTestShared: KeyValueStore,
        val uiTestApp: KeyValueStore,
        val cache: File,
    ) {
        companion object {
            /** 沒有 Android 環境時（單元測試）：放在記憶體與暫存資料夾 */
            fun memory() = Stores(
                MemoryStore(), MemoryStore(), MemoryStore(), MemoryStore(),
                File(System.getProperty("java.io.tmpdir") ?: ".", "taiwantransit-cache"),
            )
        }
    }

    fun initialize(context: Context) {
        fun store(name: String) = PreferencesStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))
        stores = Stores(
            shared = store("shared"),
            app = store("app"),
            uiTestShared = store("uitest"),
            uiTestApp = store("uitest.app"),
            cache = context.cacheDir,
        )
    }

    /** App 與小工具共用的設定（收藏、主題、TDX 金鑰） */
    val defaults: KeyValueStore get() = if (isUITesting) stores.uiTestShared else stores.shared

    /** 只有 App 用的設定（最近搜尋、常用臺鐵路線、捷運系統等） */
    val appDefaults: KeyValueStore get() = if (isUITesting) stores.uiTestApp else stores.app

    /** 清空測試儲存區（只在 UI 測試模式下有作用） */
    fun resetUITestStorage() {
        if (!isUITesting) return
        stores.uiTestShared.clear()
        stores.uiTestApp.clear()
    }

    val cacheDirectory: File get() = stores.cache.apply { mkdirs() }
}
