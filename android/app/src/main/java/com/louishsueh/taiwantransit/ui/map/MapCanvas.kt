package com.louishsueh.taiwantransit.ui.map

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.LocalPageActive
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil

/** 地圖畫面：底圖加上 `controller` 裡設定好的線、點、標示。`isInteractive = false`：不能拖曳縮放，手勢留給外面的清單 */
@Composable
fun MapCanvas(controller: MapController, baseMap: BaseMap, modifier: Modifier = Modifier, isInteractive: Boolean = true) = BoxWithConstraints(modifier.fillMaxSize()) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val dark = colors.isDark
    val page = LocalPageInsets.current
    controller.insets = MapInsets(top = page.top.value, bottom = page.resting.value)
    controller.resize(
        Size(maxWidth.value, maxHeight.value), density.density, (density.density * 160).toInt(),
    )

    val holder = remember { MapHolder(context, controller, BaseMapStyle.landColor(baseMap, dark), isInteractive) }
    LaunchedEffect(baseMap, dark) { holder.setStyle(baseMap, dark) }

    // 頁面被蓋住、切到別的分頁、App 在背景時停止畫
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var isForeground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) isForeground = true
            if (event == Lifecycle.Event.ON_STOP) isForeground = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val isActive = LocalPageActive.current && isForeground
    LaunchedEffect(isActive) { holder.setActive(isActive) }
    DisposableEffect(Unit) { onDispose { holder.destroy() } }

    AndroidView(
        { holder.container }, Modifier.fillMaxSize().background(landColor(baseMap, dark)),
        update = { holder.onTouch = { focus.clearFocus() } },
    )
}

private fun landColor(map: BaseMap, dark: Boolean): Color = Color(android.graphics.Color.parseColor(BaseMapStyle.landColor(map, dark)))

/** 管理 MapView 的生命週期、手勢 */
private class MapHolder(private val context: Context, private val controller: MapController, land: String, isInteractive: Boolean) : ComponentCallbacks {
    private val view: AccessibleMapView

    /** 放進畫面裡的元件：不能操作的地圖外面多包一層，觸控都不往地圖送 */
    val container: View
    var onTouch: () -> Unit = {}
    private var map: MapLibreMap? = null
    private var isActive = false
    private var isDestroyed = false
    private var wanted: Pair<BaseMap, Boolean>? = null

    init {
        MapSetup.prepare(context)
        view = AccessibleMapView(
            context, controller,
            MapLibreMapOptions.createFromAttributes(context)
                // 用 TextureView：換頁時跟著畫面一起移動，上面才疊得了 Compose 的東西
                .textureMode(true)
                .camera(controller.initialPosition)
                .compassEnabled(false).logoEnabled(false).attributionEnabled(false).tiltGesturesEnabled(false)
                .foregroundLoadColor(android.graphics.Color.parseColor(land)),
        )
        container = if (isInteractive) view else UntouchableLayout(context).apply { addView(view) }
        view.onCreate(null)
        listenToTouches()
        view.getMapAsync { map ->
            if (isDestroyed) return@getMapAsync
            this.map = map
            controller.attach(map)
            applyStyle()
        }
        context.registerComponentCallbacks(this)
    }

    fun setStyle(map: BaseMap, dark: Boolean) {
        if (wanted == map to dark) return
        wanted = map to dark
        applyStyle()
    }

    private fun applyStyle() {
        val map = map ?: return
        val (base, dark) = wanted ?: return
        controller.styleWillChange()
        map.setStyle(Style.Builder().fromJson(BaseMapStyle.json(base, dark))) { style ->
            if (wanted != base to dark) return@setStyle
            RoadShields.add(style, dark, view.resources.displayMetrics.density, view.resources.displayMetrics.densityDpi)
            controller.styleLoaded(style)
        }
    }

    fun setActive(active: Boolean) {
        if (active == isActive || isDestroyed) return
        isActive = active
        if (active) {
            view.onStart()
            view.onResume()
        } else {
            view.onPause()
            view.onStop()
        }
    }

    fun destroy() {
        if (isDestroyed) return
        setActive(false)
        isDestroyed = true
        context.unregisterComponentCallbacks(this)
        controller.detach()
        map = null
        view.onDestroy()
    }

    /** 點一下、長按自己判斷；拖曳、縮放、點兩下仍交給 MapLibre（這裡都回傳 false） */
    @SuppressLint("ClickableViewAccessibility")
    private fun listenToTouches() {
        val density = view.resources.displayMetrics.density
        fun at(e: MotionEvent) = Offset(e.x / density, e.y / density)
        var hadSecondFinger = false
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!hadSecondFinger) controller.onTap?.invoke(at(e))
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!hadSecondFinger) controller.onConfirmedTap?.invoke(at(e))
                return false
            }

            override fun onLongPress(e: MotionEvent) {
                if (!hadSecondFinger) controller.onLongPress?.invoke(at(e))
            }
        })
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    hadSecondFinger = false
                    controller.touched()
                    onTouch()
                }
                MotionEvent.ACTION_POINTER_DOWN -> hadSecondFinger = true
            }
            detector.onTouchEvent(event)
            false
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("系統仍會呼叫")
    override fun onLowMemory() {
        if (!isDestroyed) view.onLowMemory()
    }
}

/** 地圖元件；標示都是畫在地圖裡的圖，另外告訴 TalkBack 有哪些標示（見 `MarkerAccessibility`） */
@SuppressLint("ViewConstructor")
private class AccessibleMapView(context: Context, controller: MapController, options: MapLibreMapOptions) : MapView(context, options) {
    private val markers = MarkerAccessibility(this, controller)

    init {
        // MapLibre 預設的說明是英文
        contentDescription = "地圖"
        // 用實體鍵盤操作時，系統會在取得焦點的元件上蓋一層灰色，整張地圖都變暗
        defaultFocusHighlightEnabled = false
        ViewCompat.setAccessibilityDelegate(this, markers)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = markers.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)
}

private class UntouchableLayout(context: Context) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
}

/** 第一次用地圖前的設定 */
internal object MapSetup {
    private var isDone = false

    fun prepare(context: Context) {
        if (isDone) return
        isDone = true
        MapLibre.getInstance(context.applicationContext)
        // MapLibre 預設會把套件名稱放進 User-Agent；改用和其他連線一樣的通用名稱
        HttpRequestUtil.setOkHttpClient(
            OkHttpClient.Builder()
                .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", HTTPClient.userAgent).build()) }
                .build(),
        )
    }
}
