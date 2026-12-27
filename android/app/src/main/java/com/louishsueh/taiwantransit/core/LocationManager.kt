package com.louishsueh.taiwantransit.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as SystemLocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

/** 導航中的一次定位；`accuracy` 是誤差（公尺） */
class NavigationFix(val point: GeoPoint, val accuracy: Double)

/** 導航需要的定位功能（測試時換成假的） */
interface NavigationLocation {
    fun beginNavigation(handler: (NavigationFix) -> Unit)
    fun endNavigation()
}

/** 定位：App 一打開就開始（`start()` 在 App 啟動時呼叫），各頁面不必等到自己出現才定位。 */
class LocationManager(
    private val context: Context,
    private val permissions: PermissionRequester,
    private val scope: CoroutineScope,
) : NavigationLocation {
    enum class Authorization { notDetermined, denied, whenInUse, always }

    var authorization by mutableStateOf(currentAuthorization())
        private set

    /** 實際定位；尚未取得或未授權時為 null */
    var location by mutableStateOf<GeoPoint?>(null)

    /** 每次定位的位置（`location` 移動 30 公尺才更新一次）；地圖上的「目前位置」圓點用 */
    var liveLocation by mutableStateOf<GeoPoint?>(null)
        private set

    /**
     * 手機朝向（度；正北為 0、順時針）。沒有指南針或尚未校正時為 null。
     * 只有地圖上的「目前位置」標記讀取，且只在有地圖顯示時才更新（見 `beginHeadingUpdates()`）。
     */
    var heading by mutableStateOf<Double?>(null)
        private set

    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as SystemLocationManager
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    /** 目前有幾個地圖需要手機朝向；歸零時停止更新以省電 */
    private var headingClients = 0

    /** 導航中：每次定位都直接交給它（不受下面 30 公尺才更新一次的限制） */
    private var navigationHandler: ((NavigationFix) -> Unit)? = null
    private var isUpdating = false
    private var isInBackground = false
    private var lastFix: Location? = null

    init {
        useRecentCachedLocation()
    }

    /** 系統記得的上一次位置夠新（15 分鐘內）就先拿來用，不必等這次定位完成；新的定位一到就會更新 */
    @SuppressLint("MissingPermission")
    private fun useRecentCachedLocation() {
        if (!isAuthorized || location != null) return
        val cached = providers().mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return
        if (cached.age > cachedLocationMaxAge) return
        location = GeoPoint(cached.latitude, cached.longitude)
    }

    /** 定位不可用時以臺北車站為預設位置 */
    val effectiveLocation: GeoPoint get() = location ?: GeoPoint.taipeiMainStation

    val isAuthorized: Boolean get() = authorization == Authorization.whenInUse || authorization == Authorization.always

    /** `asksAgain`：使用者自己按了定位鈕；之前拒絕過也再問一次（問過兩次後，系統不會再跳出詢問視窗） */
    fun start(asksAgain: Boolean = false) {
        refreshAuthorization()
        when (authorization) {
            Authorization.notDetermined -> scope.launch { requestWhenInUse() }
            Authorization.whenInUse, Authorization.always -> startUpdating()
            Authorization.denied -> if (asksAgain) scope.launch { requestWhenInUse() }
        }
    }

    private suspend fun requestWhenInUse() {
        val isAnswered = permissions.request(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        // 詢問視窗還沒回答就被關掉（例如點了通知）：下次再問
        if (isAnswered) AppGroup.appDefaults.set(KEY_ASKED, true)
        refreshAuthorization()
        if (isAuthorized) startUpdating()
    }

    /** 使用者可能在系統設定裡改了權限 */
    fun refreshAuthorization() {
        val new = currentAuthorization()
        if (new != authorization) authorization = new
        // 「只允許這次」過期後，下次打開再問一次
        if (isAuthorized && AppGroup.appDefaults.bool(KEY_ASKED) == true) AppGroup.appDefaults.set(KEY_ASKED, false)
    }

    private fun currentAuthorization(): Authorization {
        val granted = permissions.isGranted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            permissions.isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
        return when {
            !granted -> if (AppGroup.appDefaults.bool(KEY_ASKED) == true) Authorization.denied else Authorization.notDetermined
            // Android 9 以前沒有分開的背景權限
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> Authorization.always
            permissions.isGranted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> Authorization.always
            else -> Authorization.whenInUse
        }
    }

    /** 請使用者允許「一律允許」取用位置（YouBike 背景更新用）；Android 11 以上會打開系統的權限頁 */
    suspend fun requestAlways() {
        if (!isAuthorized) requestWhenInUse()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isAuthorized) {
            permissions.request(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
        refreshAuthorization()
    }

    // MARK: 定位

    /** 可以用的定位來源：Android 12 以上用系統整合好的 fused，其他用 GPS＋網路 */
    private fun providers(): List<String> {
        val fine = permissions.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val all = manager.allProviders
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SystemLocationManager.FUSED_PROVIDER in all) {
            return listOf(SystemLocationManager.FUSED_PROVIDER)
        }
        return listOfNotNull(
            SystemLocationManager.GPS_PROVIDER.takeIf { fine && it in all },
            SystemLocationManager.NETWORK_PROVIDER.takeIf { it in all },
        )
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = received(l)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("舊版 Android 會呼叫")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @SuppressLint("MissingPermission")
    private fun startUpdating() {
        if (!isAuthorized) return
        useRecentCachedLocation()
        val navigating = navigationHandler != null
        val interval = if (navigating) 1_000L else 5_000L
        val distance = if (navigating) 5f else 25f
        manager.removeUpdates(listener)
        for (provider in providers()) runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val request = LocationRequest.Builder(interval)
                    .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateDistanceMeters(distance)
                    .build()
                manager.requestLocationUpdates(provider, request, ContextCompat.getMainExecutor(context), listener)
            } else {
                manager.requestLocationUpdates(provider, interval, distance, listener, Looper.getMainLooper())
            }
        }
        isUpdating = true
    }

    private fun stopUpdating() {
        if (!isUpdating) return
        manager.removeUpdates(listener)
        isUpdating = false
    }

    private fun received(l: Location) {
        if (!isBetter(l)) return
        lastFix = l
        val point = GeoPoint(l.latitude, l.longitude)
        liveLocation = point
        BikeBackgroundRefresh.saveLocation(point)
        // 剛開始時系統會先給一個舊的位置，不拿來導航
        if (l.age < 10) navigationHandler?.invoke(NavigationFix(point, if (l.hasAccuracy()) l.accuracy.toDouble() else 5.0))
        val current = location
        if (current != null && current.distance(point) < 30) return
        location = point
    }

    /** 同時收 GPS 與網路定位時，不讓誤差很大的網路定位蓋掉剛收到的 GPS */
    private fun isBetter(l: Location): Boolean {
        val last = lastFix ?: return true
        val seconds = (l.elapsedRealtimeNanos - last.elapsedRealtimeNanos) / 1e9
        if (seconds > 20) return true
        if (seconds < -1) return false
        return l.accuracy <= max(last.accuracy * 1.5f, last.accuracy + 20)
    }

    // MARK: 前景、背景

    /** 進到背景：關掉 GPS 與指南針；導航中 GPS 繼續開著 */
    fun enterBackground() {
        isInBackground = true
        if (navigationHandler == null) stopUpdating()
        sensors.unregisterListener(headingListener)
    }

    /** 回到前景：恢復定位；有地圖正在顯示時恢復指南針 */
    fun enterForeground() {
        isInBackground = false
        refreshAuthorization()
        if (isAuthorized) startUpdating()
        if (headingClients > 0) startHeading()
    }

    // MARK: 導航（見 `BikeNavigator`）

    /**
     * 開始導航：提高定位精度，鎖定螢幕或切到其他 App 時也繼續定位（用前景服務，通知列會顯示導航中）。
     * 一定要在 App 開著時呼叫，「使用 App 期間」的權限就夠用。
     */
    override fun beginNavigation(handler: (NavigationFix) -> Unit) {
        navigationHandler = handler
        if (!isAuthorized) return
        startUpdating()
        runCatching { ContextCompat.startForegroundService(context, Intent(context, NavigationService::class.java)) }
    }

    /** 結束導航：恢復平常省電的定位方式；這時 App 在背景的話直接關掉 GPS */
    override fun endNavigation() {
        if (navigationHandler == null) return
        navigationHandler = null
        context.stopService(Intent(context, NavigationService::class.java))
        if (isInBackground) stopUpdating() else startUpdating()
    }

    // MARK: 手機朝向

    /** 地圖顯示「目前位置」時呼叫，與 `endHeadingUpdates()` 成對使用 */
    fun beginHeadingUpdates() {
        headingClients += 1
        if (headingClients == 1 && !isInBackground) startHeading()
    }

    fun endHeadingUpdates() {
        if (headingClients == 0) return
        headingClients -= 1
        if (headingClients == 0) sensors.unregisterListener(headingListener)
    }

    private fun startHeading() {
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) ?: return
        sensors.registerListener(headingListener, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    private val headingListener = object : SensorEventListener {
        private val matrix = FloatArray(9)

        override fun onSensorChanged(event: SensorEvent) {
            // 誤差超過 90 度：指南針資料無效（例如受磁場干擾）
            if (event.values.size > 4 && event.values[4] > PI / 2) {
                heading = null
                return
            }
            SensorManager.getRotationMatrixFromVector(matrix, event.values.copyOf(minOf(event.values.size, 4)))
            val magnetic = screenHeading(matrix)
            val here = location
            // 有定位時換算成正北，否則用磁北
            val declination = if (here == null) 0.0 else GeomagneticField(
                here.lat.toFloat(), here.lon.toFloat(), 0f, System.currentTimeMillis(),
            ).declination.toDouble()
            val value = (magnetic + declination + 360) % 360
            val current = heading
            if (current != null && abs(angleDelta(current, value)) < 2) return
            heading = value
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    companion object {
        /** 上一次的位置最多可以多舊（秒） */
        const val cachedLocationMaxAge = 15 * 60.0
        private const val KEY_ASKED = "location.asked"

        private val Location.age: Double get() = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1e9

        /**
         * 手機面向哪裡（度）。平放時看手機頂端指的方向，拿直時看背面鏡頭對著的方向；
         * 兩個方向的水平分量加起來，任何傾斜角度都連續、不會忽然翻轉。`r` 是旋轉矩陣（手機座標 → 東、北、上）。
         */
        fun screenHeading(r: FloatArray): Double {
            val east = r[1] - r[2]
            val north = r[4] - r[5]
            return (atan2(east.toDouble(), north.toDouble()) * 180 / PI + 360) % 360
        }

        /** 從 a 轉到 b 的最短角度差（-180...180） */
        fun angleDelta(a: Double, b: Double): Double {
            var d = (b - a) % 360
            if (d > 180) d -= 360 else if (d < -180) d += 360
            return d
        }
    }
}
