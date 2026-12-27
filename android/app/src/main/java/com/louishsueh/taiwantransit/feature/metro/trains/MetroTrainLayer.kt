package com.louishsueh.taiwantransit.feature.metro.trains

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.louishsueh.taiwantransit.feature.metro.MetroCrowdingBar
import com.louishsueh.taiwantransit.feature.route.MapBounds
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.provider.metro.TRTCRaw
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.ui.colorLine
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.hexString
import com.louishsueh.taiwantransit.ui.map.insetBy
import com.louishsueh.taiwantransit.ui.map.strokePaint
import com.louishsueh.taiwantransit.util.DISTANT_PAST
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.epochSeconds
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 捷運地圖上行駛中的列車，照實際的行車時間沿著軌道前進。由地圖右上角的按鈕開關，
 * 開著時不管地圖縮到多小都顯示，關掉時放到多大都不顯示。
 *
 * - 臺北捷運、環狀線：北捷 API 的各站到站倒數，每 15 秒更新一次（見 `MetroLiveSolver`）
 * - 機場捷運、高雄捷運與輕軌、淡海／安坑輕軌、三鶯線：TDX 逐站時刻表（見 `MetroTimetableSolver`）
 * - 臺北捷運（環狀線除外）的車身上每節車廂一個點，顏色是擁擠程度（見 `MetroTrainCrowding`）
 * - 台中捷運、貓空纜車沒有公開的即時資料與逐站時刻表，不畫
 *
 * 使用方式：地圖停下來時呼叫 `update()`；開著、而且這一頁顯示時執行 `run()`（查資料與動畫），關掉時呼叫 `hide()`。
 */
class MetroTrainLayer(
    private val controller: MapController, private val systems: List<MetroSystem>, private val trtcConfigured: Boolean = TRTCClient.shared.isConfigured,
) {
    private class Schedule(val day: Instant, val trains: List<MetroTrainLine.ScheduledTrain>)

    private var lines: List<MetroTrainLine> = emptyList()
    private val bounds = HashMap<String, List<MapBounds>>()
    private val tracks = HashMap<String, MetroTrack>()

    /** 畫面裡有軌道的路線 */
    private var visible: List<MetroTrainLine> = emptyList()

    private val trackers = HashMap<String, MetroTrainTracker>()
    private var lastLive = DISTANT_PAST
    private var lastLiveAttempt = DISTANT_PAST
    private var crowding: Pair<Instant, TRTCRaw.Crowding>? = null
    private val crowdingMatcher = HashMap<String, MetroTrainCrowding>()

    /** 列車 → 各車廂擁擠度（從車頭起排） */
    private var cars: Map<String, List<Int>> = emptyMap()

    /** 路線 → 今天的列車 */
    private val schedules = HashMap<String, Schedule>()
    private val scheduleAttempts = HashMap<String, Instant>()

    /** 畫在地圖上的列車 */
    private var shown: Map<String, MapMarker> = emptyMap()
    private var scale = scale(controller.camera.metersPerPoint)

    // MARK: 開始、停止

    fun update() {
        scale = scale(controller.camera.metersPerPoint)
        updateVisibleLines()
    }

    suspend fun run() {
        prepare()
        coroutineScope {
            launch {
                while (true) {
                    refreshIfNeeded()
                    delay(1_000)
                }
            }
            // 列車在畫面上每秒只移動幾點，每秒 30 次就很順
            while (true) {
                step()
                delay(33)
            }
        }
    }

    fun hide() {
        shown = emptyMap()
        controller.remove(LAYER)
    }

    /** 第一次開啟時才接軌道（在背景算） */
    private suspend fun prepare() {
        if (lines.isEmpty()) {
            lines = withContext(Dispatchers.Default) { systems.flatMap { system -> system.lines.mapNotNull { MetroTrainLine(it, system, trtcConfigured) } } }
            for (line in lines) {
                for (track in line.tracks) tracks[track.id] = track
                bounds[line.id] = line.tracks.map { it.path.bounds }
            }
        }
        update()
    }

    private fun updateVisibleLines() {
        val camera = controller.camera
        val corners = listOf(camera.bounds.topLeft, camera.bounds.topRight, camera.bounds.bottomLeft, camera.bounds.bottomRight).map { MapPoint(camera.unproject(it)) }
        val x = corners.minOf { it.x }..corners.maxOf { it.x }
        val y = corners.minOf { it.y }..corners.maxOf { it.y }
        visible = lines.filter { line ->
            bounds[line.id].orEmpty().any { it.minX <= x.endInclusive && it.maxX >= x.start && it.minY <= y.endInclusive && it.maxY >= y.start }
        }
    }

    // MARK: 資料

    private suspend fun refreshIfNeeded() {
        val now = Instant.now()
        val needed = visible
        if (needed.any { it.source == MetroTrainLine.Source.live } && now.timeIntervalSince(lastLiveAttempt) >= refreshInterval) {
            lastLiveAttempt = now
            coroutineScope {
                val crowdingResult = async { attempt { TRTCClient.shared.crowdingInfo() } }
                attempt { TRTCClient.shared.trackInfo() }?.let { apply(it) }
                // 擁擠度抓不到不影響列車位置
                crowdingResult.await()?.let { crowding = Instant.now() to it }
            }
            updateCrowding()
        }
        for (line in needed) {
            val source = line.source as? MetroTrainLine.Source.timetable ?: continue
            if (!TDXCredentialsStore.hasCredentials) continue
            val day = MetroTrainLine.serviceDay(now).midnight
            if (schedules[line.id]?.day == day || now.timeIntervalSince(scheduleAttempts[line.id] ?: DISTANT_PAST) < retryInterval) continue
            scheduleAttempts[line.id] = now
            val raw = attempt { MetroTrainLine.timetable(line.line.id, source.operator, now) } ?: continue
            schedules[line.id] = Schedule(day, withContext(Dispatchers.Default) { line.scheduledTrains(raw, now) })
        }
    }

    /** 倒數一次給全路網：所有即時路線一起更新，移動地圖時馬上就有車 */
    private suspend fun apply(snapshot: TRTCRaw.TrackSnapshot) {
        val live = lines.filter { it.source == MetroTrainLine.Source.live }
        val now = Instant.now()
        val observations = withContext(Dispatchers.Default) { live.map { it.observations(snapshot, now) } }
        // 中斷太久：不接續舊的位置
        if (now.timeIntervalSince(lastLive) > staleLimit) trackers.clear()
        lastLive = now
        live.forEachIndexed { i, line -> trackers.getOrPut(line.id) { MetroTrainTracker() }.update(observations[i], now.epochSeconds) }
    }

    private fun updateCrowding() {
        val now = Instant.now()
        val (date, value) = crowding ?: return
        if (now.timeIntervalSince(date) > crowdingStaleLimit) {
            cars = emptyMap()
            return
        }
        val result = HashMap<String, List<Int>>()
        for (line in lines) {
            if (line.source != MetroTrainLine.Source.live) continue
            val trains = trackers[line.id]?.trains.orEmpty().mapNotNull { train ->
                val track = tracks[train.group.substringBefore('>')] ?: return@mapNotNull null
                MetroTrainCrowding.Train("${line.id}#${train.id}", train.number, train.plan, track, train.group.substringAfter('>'))
            }
            result += crowdingMatcher.getOrPut(line.id) { MetroTrainCrowding() }.cars(trains, value, line.system, now)
        }
        cars = result
    }

    // MARK: 動畫

    private class Shown(val id: String, val group: String, val meters: Double, val isForward: Boolean)

    private fun trains(now: Instant): List<Shown> {
        val t = now.epochSeconds
        val liveIsFresh = now.timeIntervalSince(lastLive) <= staleLimit
        return visible.flatMap { line ->
            if (line.source == MetroTrainLine.Source.live) {
                val tracker = trackers[line.id].takeIf { liveIsFresh } ?: return@flatMap emptyList()
                tracker.positions(t).map { Shown("${line.id}#${it.train.id}", it.train.group, it.meters, it.train.plan.isForward) }
            } else {
                schedules[line.id]?.trains.orEmpty().mapIndexedNotNull { i, train ->
                    if (train.plan.isRunning(t)) Shown("${line.id}#$i", train.group, train.plan.position(t), train.plan.isForward) else null
                }
            }
        }
    }

    private fun step() {
        val camera = controller.camera
        // 畫面外多留一點，移動地圖時車已經在那裡
        val area = camera.bounds.insetBy(-camera.size.width * 0.2f, -camera.size.height * 0.2f)
        val new = LinkedHashMap<String, MapMarker>()
        var changed = false
        for (train in trains(Instant.now())) {
            val track = tracks[train.group.substringBefore('>')] ?: continue
            val s = train.meters / track.path.metersPerMapPoint
            val point = track.path.pointAt(s).geo
            val at = camera.project(point)
            if (!area.contains(at)) continue
            val bearing = (track.path.bearingAt(s, 25 / track.path.metersPerMapPoint) ?: 0.0) + (if (train.isForward) 0 else 180)
            val marker = MapMarker(
                train.id, point, MetroTrainImage.image(colorLine(track.color), cars[train.id].orEmpty()), rotation = bearing.toFloat(), scale = scale.toFloat(),
                label = spoken(track, train.group.substringAfter('>'), cars[train.id].orEmpty()),
            )
            // 在螢幕上移動不到這麼多就不必更新位置：縮小時上百班車也不費力
            val old = shown[train.id]
            val isSame = old != null && old.image == marker.image && old.scale == marker.scale && abs(old.rotation - marker.rotation) < 0.5f &&
                (camera.project(old.point) - at).getDistance() < 0.25f
            if (!isSame) changed = true
            new[train.id] = if (isSame) old!! else marker
        }
        if (!changed && new.size == shown.size) return
        shown = new
        controller.setMarkers(LAYER, MapLevel.train, new.values.toList(), mapAligned = true)
    }

    private fun spoken(track: MetroTrack, destination: String, cars: List<Int>): String = "${track.lineName}列車，往$destination" +
        (if (cars.isEmpty()) "" else "，從車頭起" + cars.withIndex().joinToString("、") { (i, level) -> "第${i + 1}節${MetroCrowdingBar.title(level)}" })

    companion object {
        private const val LAYER = "metro.trains"

        /** 放大到每點這麼多公尺以內時列車是原本的大小（士林、芝山兩站同時在畫面上時約 3），再縮小就跟著變小 */
        const val fullSizeMetersPerPoint = 4.5

        /** 縮到整個路網時列車最小縮成幾倍，還看得出位置與方向 */
        const val minScale = 0.45

        /** 北捷倒數每 15 秒更新一次 */
        const val refreshInterval = 15.0

        /** 即時資料中斷這麼久就收起列車，不再推算 */
        const val staleLimit = 90.0

        /** 時刻表下載失敗後多久再試 */
        const val retryInterval = 60.0

        /** 擁擠度這麼久沒更新成功就不顯示 */
        const val crowdingStaleLimit = 180.0

        /** 地圖每點幾公尺 → 列車縮成幾倍 */
        fun scale(metersPerPoint: Double): Double = (fullSizeMetersPerPoint / metersPerPoint).pow(0.42).coerceIn(minScale, 1.0)
    }
}

/**
 * 從上往下看的列車：路線色車身、白框，車頭有擋風玻璃。靠行駛方向的右側，對向兩班車交會時並排、不會疊在一起。
 * 有擁擠度資料時，車身上每節車廂一個有色圓點，從車頭排到車尾。
 */
internal object MetroTrainImage {
    /** 沒有擁擠度資料時的車身 */
    private val body = Size(10f, 28f)

    /** 車廂圓點的直徑、間隔，以及車頭（擋風玻璃）佔的長度 */
    private const val DOT = 5f
    private const val DOT_SPACING = 6f
    private const val NOSE = 7.5f

    /** 車身中心離軌道中心多遠（右側） */
    private const val SIDE_OFFSET = 5.5f

    /** 白框和陰影留的邊 */
    private const val MARGIN = 4f

    /** 車身長度跟著車廂數（文湖線 4 節、其他 6 節） */
    fun length(cars: Int): Float = if (cars == 0) body.height else NOSE + cars * DOT_SPACING + 1.5f

    /** 各節車廂圓點的中心在圖上的位置，從車頭起排 */
    fun dots(cars: Int): List<Offset> =
        List(cars) { i -> Offset((SIDE_OFFSET + body.width / 2 + MARGIN) + SIDE_OFFSET, MARGIN + NOSE + i * DOT_SPACING + DOT / 2) }

    /** 車頭朝上；圖的中心是軌道中心，轉彎時繞著軌道轉 */
    fun image(color: Color, cars: List<Int>): MapImage {
        val length = length(cars.size)
        val size = Size((SIDE_OFFSET + body.width / 2 + MARGIN) * 2, length + MARGIN * 2)
        return MapImage("train.${color.hexString}.${cars.joinToString("")}", size) { canvas ->
            val rect = RectF(size.width / 2 + SIDE_OFFSET - body.width / 2, MARGIN, size.width / 2 + SIDE_OFFSET + body.width / 2, MARGIN + length)
            canvas.drawRoundRect(rect, 4f, 4f, fillPaint(color).apply { setShadowLayer(1.5f, 0f, 0f, Color.Black.copy(alpha = 0.35f).toArgb()) })
            canvas.drawRoundRect(rect, 4f, 4f, strokePaint(Color.White, 1.5f))
            canvas.drawRoundRect(rect.left + 2.2f, rect.top + 2.5f, rect.right - 2.2f, rect.top + 6f, 1.2f, 1.2f, fillPaint(Color.White))
            for ((dot, level) in dots(cars.size).zip(cars)) {
                canvas.drawCircle(dot.x, dot.y, DOT / 2, fillPaint(MetroTrainCrowding.color(level)))
                // 白邊：綠線上的綠點、黃線上的黃點也看得出來
                canvas.drawCircle(dot.x, dot.y, DOT / 2, strokePaint(Color.White, 0.8f))
            }
        }
    }
}
