package com.louishsueh.taiwantransit.ui.map

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.LocationManager
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageAppearance
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.mapSearchBarInset
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.theme
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest

/** 各地圖共用的按鈕位置：「回到目前位置」在右下角（單手拇指按得到），指北針留在右上角搜尋列下方。 */
object MapControlStyle {
    val buttonSize = 46.dp
    val sideMargin = 14.dp

    /** 定位鈕離下方分頁列（或浮動卡片）的距離 */
    val bottomMargin = 14.dp

    /** 指北針離地圖頂端的距離：在浮動搜尋列下方 */
    val compassTop = 118.dp

    /** 指北針與上方導航指示的間距 */
    val compassGap = 10.dp

    /** 按定位鈕時，地圖比這個還遠就拉近（公尺／點），同 MapKit */
    const val followMetersPerPoint = 4.35
}

/**
 * 地圖上的定位鈕、指北針與資料來源。放在地圖頁的 `Box` 裡、浮動卡片下面。
 *
 * @param bottomObstruction 下方浮動卡片佔掉的高度（分頁列另外算），定位鈕會移到卡片上方
 * @param topObstruction 上方浮動內容（導航指示）從安全區域頂端算起佔掉的高度，指北針會移到它下面
 * @param baseMap 目前的底圖（衛星圖的資料來源不同，文字也要改成白色）
 * @param followsKeyboard 鍵盤打開時移到鍵盤上方；不然就留在原地被鍵盤蓋住
 * @param showsScale 縮放時在搜尋列下方顯示比例尺
 */
@Composable
fun BoxScope.MapCornerControls(
    controller: MapController, bottomObstruction: Dp = 0.dp, topObstruction: Dp = 0.dp, compassTop: Dp = MapControlStyle.compassTop, baseMap: BaseMap = BaseMap.muted,
    followsKeyboard: Boolean = false, showsLocation: Boolean = true, showsScale: Boolean = false,
) {
    val page = LocalPageInsets.current
    val base = if (followsKeyboard) page.bottom else page.resting
    val bottom by animateDpAsState(base + MapControlStyle.bottomMargin + bottomObstruction, tween(250), label = "location")
    val below = if (topObstruction > 0.dp) page.top + topObstruction + MapControlStyle.compassGap else 0.dp
    val top by animateDpAsState(maxOf(compassTop, below), tween(250), label = "compass")
    MapCompass(controller, Modifier.align(Alignment.TopEnd).padding(top = top, end = MapControlStyle.sideMargin + 1.dp))
    if (showsLocation) MapLocationButton(controller, Modifier.align(Alignment.BottomEnd).padding(bottom = bottom, end = MapControlStyle.sideMargin))
    if (showsScale) MapScale(controller, Modifier.padding(top = page.top + mapSearchBarInset, start = MapControlStyle.sideMargin - mapScaleInset))
    MapAttribution(Modifier.align(Alignment.BottomStart).padding(bottom = base + bottomObstruction + 4.dp, start = 10.dp), isSatellite = baseMap == BaseMap.hybrid)
}

/**
 * 「回到目前位置」：按一下跟著位置，再按一下轉到面向的方向，再按一下停止跟隨
 *
 * @param isRaised 白底、有陰影的樣式，跟隨時也是白底（附近站牌、臺鐵選站；iOS 的 SwiftUI 地圖用的是另一種按鈕）
 */
@Composable
fun MapLocationButton(controller: MapController, modifier: Modifier = Modifier, isRaised: Boolean = false) {
    val location = app.location
    val tracking = controller.tracking
    // 還沒有定位：轉圈等待，再按一次取消
    val isWaiting = tracking != MapTracking.none && location.liveLocation == null && location.location == null
    val isFilled = tracking != MapTracking.none && !isWaiting && !isRaised
    Box(
        modifier
            .size(MapControlStyle.buttonSize)
            .then(if (isRaised) Modifier.background(colors.material, CircleShape, SoftShadow(4.dp, 1.dp, 0.12f)).padding(1.dp) else Modifier)
            .background(if (isFilled) theme.accent else if (isRaised && !colors.isDark) Color(0xFFF9FCF6) else colors.thickMaterial, CircleShape)
            .press(label = "目前位置") {
                if (tracking == MapTracking.none) location.start(asksAgain = true)
                controller.tracking = when {
                    tracking == MapTracking.none -> MapTracking.follow
                    tracking == MapTracking.follow && !isWaiting -> MapTracking.followWithHeading
                    else -> MapTracking.none
                }
                if (tracking == MapTracking.followWithHeading) controller.resetNorth()
            }
            .testTag("map.userLocation"),
        contentAlignment = Alignment.Center,
    ) {
        if (isWaiting) Spinner(color = colors.secondaryLabel) else Symbol(
            when (tracking) {
                MapTracking.none -> "location"
                MapTracking.follow -> "location.fill"
                MapTracking.followWithHeading -> "location.north.line.fill"
            },
            17, weight = FontWeight.Medium, tint = if (isFilled) Color.White else theme.accent,
        )
    }
}

/** 指北針：地圖轉動時才出現，紅色箭頭指向北方，中間是畫面上方的方位；按一下轉回北方在上 */
@Composable
fun MapCompass(controller: MapController, modifier: Modifier = Modifier) {
    val bearing = controller.bearing
    if (abs(LocationManager.angleDelta(0.0, bearing)) < 1) return
    val label = colors.label
    Box(
        modifier
            .size(44.dp)
            .background(colors.thickMaterial, CircleShape, SoftShadow(4.dp, 1.dp, 0.12f))
            .press(label = "指北針，轉回北方在上") {
                if (controller.tracking == MapTracking.followWithHeading) controller.tracking = MapTracking.follow
                controller.resetNorth()
            }
            .testTag("map.compass"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(44.dp)) {
            rotate(-bearing.toFloat()) {
                val c = center
                for (i in 0 until 12) {
                    if (i == 0) continue
                    val isMain = i % 3 == 0
                    rotate(i * 30f) {
                        drawLine(
                            label.copy(alpha = if (isMain) 0.85f else 0.3f), Offset(c.x, 3.2.dp.toPx()), Offset(c.x, (if (isMain) 7.2 else 6.8).dp.toPx()), 1.2.dp.toPx(),
                        )
                    }
                }
                drawPath(
                    Path().apply {
                        moveTo(c.x, 2.4.dp.toPx())
                        lineTo(c.x + 3.4.dp.toPx(), 8.2.dp.toPx())
                        lineTo(c.x - 3.4.dp.toPx(), 8.2.dp.toPx())
                        close()
                    },
                    Color(0xFFFF3B30),
                )
            }
        }
        val names = listOf("北", "東北", "東", "東南", "南", "西南", "西", "西北")
        val name = names[(((bearing % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]
        Text(name, color = label, style = TextStyles.fixed(if (name.length == 1) 16 else 11.5, FontWeight.SemiBold))
    }
}

/** 圖資來源（使用條件規定要標示）；按一下打開版權說明 */
@Composable
fun MapAttribution(modifier: Modifier = Modifier, isSatellite: Boolean = false) {
    val context = LocalContext.current
    val dark = colors.isDark || isSatellite
    Text(
        if (isSatellite) "© 國土測繪中心 © OpenMapTiles © OpenStreetMap" else "© OpenMapTiles © OpenStreetMap",
        modifier.press(label = "地圖資料來源") {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }.padding(vertical = 3.dp).semantics { contentDescription = "地圖資料來源：${if (isSatellite) "內政部國土測繪中心、" else ""}OpenMapTiles、OpenStreetMap" },
        color = if (isSatellite) Color.White else if (dark) Color(0xFFB8C2D0) else Color(0xFF6B6B6B),
        style = TextStyles.fixed(8.5).copy(shadow = Shadow(if (dark) Color(0xFF101822) else Color.White, blurRadius = 4f)),
    )
}

// MARK: 目前位置

/** 「目前位置」圖示：藍色圓點＋手機朝向的扇形（像手電筒光束） */
internal object UserLocationMarker {
    /** TalkBack 念出來的內容；`heading` 是手機朝向（度，正北 0） */
    fun label(heading: Double?): String {
        if (heading == null) return "目前位置"
        val names = listOf("北", "東北", "東", "東南", "南", "西南", "西", "西北")
        return "目前位置，面向${names[(((heading % 360 + 360 + 22.5) / 45).toInt()) % 8]}方"
    }

    val dotColor = Color(0xFF007AFF)
    const val DOT = 16f
    const val BEAM = 50f
    const val SPREAD = 70f

    val dot = MapImage("user.dot", Size(30f, 30f)) { canvas ->
        val shadow = fillPaint(Color.White).apply { setShadowLayer(2.4f, 0f, 1f, Color.Black.copy(alpha = 0.3f).toArgb()) }
        canvas.drawCircle(15f, 15f, DOT / 2 + 3, shadow)
        canvas.drawCircle(15f, 15f, DOT / 2, fillPaint(dotColor))
    }

    val beam = MapImage("user.beam", Size(BEAM * 2, BEAM * 2)) { canvas ->
        val p = fillPaint(dotColor)
        p.shader = android.graphics.RadialGradient(
            BEAM, BEAM, BEAM, intArrayOf(dotColor.copy(alpha = 0.6f).toArgb(), dotColor.copy(alpha = 0.6f).toArgb(), dotColor.copy(alpha = 0f).toArgb()),
            floatArrayOf(0f, DOT / 2 / BEAM, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawArc(0f, 0f, BEAM * 2, BEAM * 2, -90 - SPREAD / 2, SPREAD, true, p)
    }
}

/** 在地圖上畫「目前位置」，並依 `controller.tracking` 讓地圖跟著走。放在地圖頁裡就會生效。 */
@Composable
fun MapUserLocation(controller: MapController, isVisible: Boolean = true) {
    val location = app.location
    PageAppearance({ location.beginHeadingUpdates() }, { location.endHeadingUpdates() })
    val shown = remember { UserLocationAnimation() }

    // 位置改變時平順移過去；角度一律走最短的那一邊
    PageTask(isVisible) {
        snapshotFlow { (location.liveLocation ?: location.location) to location.heading }.collectLatest { (point, heading) ->
            if (point == null || !isVisible) {
                controller.setMarkers("user.beam", MapLevel.userLocation, emptyList(), mapAligned = true)
                controller.setMarkers("user.dot", MapLevel.userLocation, emptyList(), order = 1f)
                return@collectLatest
            }
            shown.animate(point, heading) { at, angle ->
                controller.setMarkers(
                    "user.beam", MapLevel.userLocation, if (angle == null) emptyList() else listOf(MapMarker("beam", at, UserLocationMarker.beam, rotation = angle.toFloat())),
                    mapAligned = true,
                )
                controller.setMarkers("user.dot", MapLevel.userLocation, listOf(MapMarker("dot", at, UserLocationMarker.dot, label = UserLocationMarker.label(heading))), order = 1f)
            }
        }
    }

    // 跟著位置走
    val tracking = controller.tracking
    LaunchedEffect(controller) {
        controller.onUserGesture = { controller.tracking = MapTracking.none }
    }
    PageTask(tracking) {
        if (tracking == MapTracking.none) return@PageTask
        var isFirst = true
        snapshotFlow { (location.liveLocation ?: location.location) to (if (tracking == MapTracking.followWithHeading) location.heading else null) }.collectLatest { (point, heading) ->
            // 剛剛已經改成不跟隨（例如按了「全程」）：不要蓋掉那次移動
            if (point == null || controller.tracking != tracking) return@collectLatest
            controller.follow(point, heading, zoomsIn = isFirst)
            isFirst = false
            if (!controller.canReach(point)) controller.tracking = MapTracking.none
        }
    }
}

private class UserLocationAnimation {
    private var point: GeoPoint? = null
    private var angle: Double? = null
    private val progress = Animatable(0f)

    suspend fun animate(to: GeoPoint, heading: Double?, update: (GeoPoint, Double?) -> Unit) {
        val from = point ?: to
        val fromAngle = angle ?: heading
        val turn = if (heading == null || fromAngle == null) 0.0 else LocationManager.angleDelta(fromAngle, heading)
        val moved = from.distance(to)
        if (moved > 500 || (moved < 0.5 && abs(turn) < 0.5)) {
            point = to
            angle = heading
            update(to, heading)
            return
        }
        progress.snapTo(0f)
        progress.animateTo(1f, tween(if (moved < 0.5) 150 else 600, easing = LinearEasing)) {
            val f = value.toDouble()
            val at = GeoPoint(from.lat + (to.lat - from.lat) * f, from.lon + (to.lon - from.lon) * f)
            val a = if (heading == null || fromAngle == null) null else fromAngle + turn * f
            point = at
            angle = a
            update(at, a)
        }
    }
}
