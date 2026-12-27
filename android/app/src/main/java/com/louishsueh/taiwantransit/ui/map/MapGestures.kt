package com.louishsueh.taiwantransit.ui.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.PointF
import android.view.animation.DecelerateInterpolator
import org.maplibre.android.gestures.RotateGestureDetector
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.abs

/**
 * 兩指轉動地圖，照 iOS 地圖的手感：轉超過幾度就開始跟著手指轉，轉多慢都可以，縮放時也能同時轉。
 * （MapLibre 預設要轉得夠快才開始，縮放時一律不能轉。縮放的門檻在 `res/values/map_gestures.xml`）
 */
internal class MapRotation private constructor(
    private val map: MapLibreMap,
    private val onBegin: () -> Unit,
    private val onEnd: () -> Unit,
) : RotateGestureDetector.OnRotateGestureListener {
    private val gestures = map.gesturesManager
    private var startBearing = 0.0
    private var startDelta = 0f
    private var focus = PointF()
    private var inertia: ValueAnimator? = null

    override fun onRotateBegin(detector: RotateGestureDetector): Boolean {
        val needed = if (gestures.standardScaleGestureDetector.isInProgress) WHILE_ZOOMING else ALONE
        if (abs(detector.deltaSinceStart) < needed || !map.uiSettings.isRotateGesturesEnabled) return false
        stop()
        map.cancelTransitions()
        startBearing = map.cameraPosition.bearing
        startDelta = detector.deltaSinceStart
        onBegin()
        return true
    }

    override fun onRotate(detector: RotateGestureDetector, rotationDegreesSinceLast: Float, rotationDegreesSinceFirst: Float): Boolean {
        focus = PointF(detector.focalPoint.x, detector.focalPoint.y)
        rotate(startBearing + detector.deltaSinceStart - startDelta)
        return true
    }

    /** 放手時還在轉：再滑一小段才停 */
    override fun onRotateEnd(detector: RotateGestureDetector, velocityX: Float, velocityY: Float, angularVelocity: Float) {
        val from = startBearing + detector.deltaSinceStart - startDelta
        val velocity = lastVelocity
        if (abs(velocity) < MIN_SPEED) return onEnd()
        val glide = velocity.coerceIn(-MAX_SPEED, MAX_SPEED) * GLIDE_SECONDS / 2
        inertia = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (GLIDE_SECONDS * 1000).toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { rotate(from + glide * it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    inertia = null
                    onEnd()
                }
            })
            start()
        }
    }

    /** 又碰到地圖、換頁：不要再滑 */
    fun stop() {
        inertia?.cancel()
    }

    private var lastBearing = 0.0
    private var lastTime = 0L

    /** 目前轉多快（度／秒） */
    private var lastVelocity = 0.0
        get() = if (android.os.SystemClock.uptimeMillis() - lastTime > 60) 0.0 else field

    private fun rotate(bearing: Double) {
        val now = android.os.SystemClock.uptimeMillis()
        val seconds = (now - lastTime) / 1000.0
        if (seconds > 0.2) lastVelocity = 0.0 else if (seconds > 0) lastVelocity = lastVelocity * 0.4 + (bearing - lastBearing) / seconds * 0.6
        lastBearing = bearing
        lastTime = now
        map.setFocalBearing(bearing, focus.x, focus.y, 0)
    }

    companion object {
        /** 要轉幾度才開始（量自 iOS 地圖）；縮放時手指難免歪一點，要轉得更多 */
        private const val ALONE = 5f
        private const val WHILE_ZOOMING = 10.5f

        /** 放手後的滑行：至少要這麼快（度／秒）才滑、最快算到多少、滑多久 */
        private const val MIN_SPEED = 40.0
        private const val MAX_SPEED = 360.0
        private const val GLIDE_SECONDS = 0.35

        fun install(map: MapLibreMap, onBegin: () -> Unit, onEnd: () -> Unit): MapRotation {
            map.uiSettings.isDisableRotateWhenScaling = false
            map.uiSettings.isIncreaseScaleThresholdWhenRotating = false
            return MapRotation(map, onBegin, onEnd).also {
                map.gesturesManager.rotateGestureDetector.angleThreshold = ALONE
                map.gesturesManager.setRotateGestureListener(it)
            }
        }
    }
}
