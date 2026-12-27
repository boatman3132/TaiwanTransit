package com.louishsueh.taiwantransit

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.core.view.WindowCompat
import com.louishsueh.taiwantransit.core.AppEnvironment

class MainActivity : ComponentActivity() {
    private lateinit var environment: AppEnvironment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        environment = AppEnvironment.get(application, intent.extras)
        environment.permissions.attach(this)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        setContent {
            val isDark = isSystemInDarkTheme()
            LaunchedEffect(isDark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
            // 導航中螢幕保持亮著（和其他導航 App 一樣）
            val isNavigating = environment.bikeNavigator.isNavigating
            LaunchedEffect(isNavigating) {
                if (isNavigating) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            RootView(environment, onExit = { moveTaskToBack(true) })
        }
        environment.location.start()
        // 從「最近使用的 App」重新打開時，不要再開一次上次的連結
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    override fun onDestroy() {
        environment.permissions.detach(this)
        super.onDestroy()
    }

    /** taiwantransit://... 連結；自動化測試也可以用啟動參數 deeplink 直接開啟指定畫面 */
    private fun open(intent: Intent) {
        val url = intent.getStringExtra("deeplink")?.let(Uri::parse) ?: intent.data ?: return
        environment.router.handle(url)
    }
}
