package com.louishsueh.taiwantransit.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager as SystemLocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.louishsueh.taiwantransit.feature.bike.BikeHistory
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.bike.BikeProvider
import com.louishsueh.taiwantransit.provider.bike.BikeProviders
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.provider.bike.BikeStationIndex
import com.louishsueh.taiwantransit.util.epochSeconds
import com.louishsueh.taiwantransit.util.instantOf
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * App 在背景時，約每半小時更新一次使用者附近 YouBike 站點的可借／可還數量，存進 `BikeHistory`：
 * 下次打開 YouBike 地圖，還沒連上網就先看得到最近的數量。
 *
 * 省電、省流量的做法：
 * - 用系統的 WorkManager：時間由 Android 決定（會和其他工作併在一起做），半小時是最短間隔，不保證準時；
 *   電量不足、省電模式、開啟數據節省時不會執行
 * - 不開 GPS：用最後一次知道的位置。使用者允許「一律允許」取用位置時，另外問一次粗略位置（基地台、Wi-Fi），位置才會跟著人走
 * - 縣市開放資料是整市一個檔案（臺北＋新北約 1.7 MB），所以預設只在 Wi-Fi 更新
 */
object BikeBackgroundRefresh {
    private const val workName = "bikeRefresh"

    /** 間隔（秒） */
    const val interval = 30 * 60.0

    /** 更新使用者方圓多少公尺內的站（開放資料下載的是整市檔案，多存幾站不會多耗流量） */
    const val radius = 1_000.0

    private object Key {
        const val enabled = "bike.background.enabled"
        const val cellular = "bike.background.cellular"
        const val lastRun = "bike.background.lastRun"
        const val lastCount = "bike.background.lastCount"
        const val lat = "location.last.lat"
        const val lon = "location.last.lon"
    }

    // MARK: 設定

    /** 預設開啟 */
    var isEnabled: Boolean
        get() = AppGroup.defaults.bool(Key.enabled) ?: true
        set(value) = AppGroup.defaults.set(Key.enabled, value)

    /** 沒有 Wi-Fi 時也用行動網路更新；預設關閉 */
    var allowsCellular: Boolean
        get() = AppGroup.defaults.bool(Key.cellular) ?: false
        set(value) = AppGroup.defaults.set(Key.cellular, value)

    data class LastRun(val date: Instant, val count: Int)

    /** 上一次在背景更新成功的時間與站數（設定頁顯示） */
    val lastRun: LastRun?
        get() = AppGroup.defaults.double(Key.lastRun)?.let { LastRun(instantOf(it), AppGroup.defaults.int(Key.lastCount) ?: 0) }

    // MARK: 位置（只存在手機裡）

    fun saveLocation(p: GeoPoint) {
        AppGroup.defaults.set(Key.lat, p.lat)
        AppGroup.defaults.set(Key.lon, p.lon)
    }

    val savedLocation: GeoPoint?
        get() {
            val lat = AppGroup.defaults.double(Key.lat) ?: return null
            val lon = AppGroup.defaults.double(Key.lon) ?: return null
            return GeoPoint(lat, lon).takeIf { it.isValid }
        }

    // MARK: 排程

    /** App 進到背景時排定；關掉這個功能時取消 */
    fun schedule(context: Context) {
        if (AppGroup.isUITesting) return
        val manager = WorkManager.getInstance(context)
        if (!isEnabled) {
            manager.cancelUniqueWork(workName)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (allowsCellular) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<BikeRefreshWorker>(interval.toLong(), TimeUnit.SECONDS)
            .setInitialDelay(interval.toLong(), TimeUnit.SECONDS)
            .setConstraints(constraints)
            .build()
        manager.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** 距離上次背景更新夠久了嗎（留 5 分鐘彈性，系統提早一點叫醒時也算） */
    fun isDue(last: Instant?, now: Instant): Boolean = last == null || now.timeIntervalSince(last) >= interval - 5 * 60

    /** 系統叫醒 App 執行 */
    suspend fun refreshIfDue(context: Context) {
        // App 正開著：地圖自己會更新
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        // 從沒打開過 YouBike 地圖的人不必更新
        if (!isEnabled || !isDue(lastRun?.date, Instant.now()) || !BikeHistory.defaultFile.exists()) return
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isPowerSaveMode || !canUseCurrentNetwork(context)) return
        coarseLocation(context)?.let { saveLocation(it) }
        val here = savedLocation ?: return
        try {
            val stations = BikeStationIndex.shared.stations(BikeProviders.default).stations
            val count = refresh(here, stations, BikeProviders.default, BikeHistory.defaultFile, Instant.now())
            if (count == 0) return
            AppGroup.defaults.set(Key.lastRun, Instant.now().epochSeconds)
            AppGroup.defaults.set(Key.lastCount, count)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 沒有網路、逾時：下一次再試
        }
    }

    /** 查一次附近的數量並存檔，回傳更新了幾站 */
    suspend fun refresh(around: GeoPoint, stations: List<BikeStation>, provider: BikeProvider, file: File, now: Instant): Int {
        val nearby = BikeStationIndex.stations(stations, around, radius, Int.MAX_VALUE)
        if (nearby.isEmpty()) return 0
        val fresh = provider.availability(around, radius)
        currentCoroutineContext().ensureActive()
        val updated = nearby.mapNotNull { s -> fresh[s.id]?.let { s.applying(it) } }
        val history = BikeHistory.load(file)
        history.record(updated, now)
        history.save(file)
        return updated.size
    }

    // MARK: 網路、位置

    private fun canUseCurrentNetwork(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return canUse(
            isExpensive = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            isConstrained = manager.isActiveNetworkMetered &&
                manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            allowsCellular = allowsCellular,
        )
    }

    /** `isExpensive`：行動網路、個人熱點；`isConstrained`：數據節省模式 */
    fun canUse(isExpensive: Boolean, isConstrained: Boolean, allowsCellular: Boolean): Boolean =
        !isConstrained && (allowsCellular || !isExpensive)

    /** 允許「一律允許」時，問一次粗略位置（基地台、Wi-Fi；不開 GPS）；拿不到就用上次的 */
    @SuppressLint("MissingPermission")
    private suspend fun coarseLocation(context: Context): GeoPoint? {
        fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) return null
        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as SystemLocationManager
        if (SystemLocationManager.NETWORK_PROVIDER !in manager.getProviders(true)) return null
        return withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { continuation ->
                val cancel = CancellationSignal()
                continuation.invokeOnCancellation { cancel.cancel() }
                LocationManagerCompat.getCurrentLocation(
                    manager, SystemLocationManager.NETWORK_PROVIDER, cancel, ContextCompat.getMainExecutor(context),
                ) { l -> if (continuation.isActive) continuation.resume(l?.let { GeoPoint(it.latitude, it.longitude) }) }
            }
        }
    }
}

class BikeRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        BikeBackgroundRefresh.refreshIfDue(applicationContext)
        return Result.success()
    }
}
