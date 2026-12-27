package com.louishsueh.taiwantransit.feature.bike.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.core.NavigationLocation
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.bike.BikeDataAge
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * App 內的 YouBike 導航：步行到最近有車的站 → 騎到離目的地最近有空位的站 → 步行到目的地。
 *
 * - 選了目的地就先規劃好（`select`）：先用幾分鐘內的數量馬上規劃，再用最新的數量確認（`confirm`）
 * - 按「開始導航」後依定位自動前進（`handle`）：到站自動換下一段
 * - 偏離路線會重新規劃；每分鐘查一次要去的站，車被借光或空位停滿時自動改到下一個最近的站
 * - 放在 App 最上層，切到其他分頁、鎖定螢幕時仍繼續（導航中才在背景使用定位）
 *
 * 只在主執行緒使用。
 */
class BikeNavigator(
    private val scope: CoroutineScope,
    private val planner: BikeTripPlanner,
    private val voice: VoiceGuide,
) {
    enum class Phase { idle, planning, failed, preview, navigating, arrived }

    var phase by mutableStateOf(Phase.idle)
        private set
    var destination by mutableStateOf<PlaceResult?>(null)
        private set

    /** 目的地就是某個站點（從站點卡片按「步行前往」）：全程步行，地圖上直接標那一站 */
    var destinationStation by mutableStateOf<BikeStation?>(null)
        private set
    var plan by mutableStateOf<BikeTripPlan?>(null)
        private set
    var legIndex by mutableIntStateOf(0)
        private set

    /** 在目前這段路線上走了多遠（公尺） */
    var offset by mutableDoubleStateOf(0.0)
        private set

    /** 規劃失敗的原因 */
    var error by mutableStateOf<String?>(null)
        private set

    /** 導航中的提示（換站、重新規劃） */
    var notice by mutableStateOf<String?>(null)
        private set

    /** 定位誤差太大（室內、地下道，或沒開「精確位置」），暫時無法判斷走到哪裡 */
    var isSignalWeak by mutableStateOf(false)
        private set
    var isReplanning by mutableStateOf(false)
        private set

    /** 預覽先用幾分鐘內的數量規劃，正在用最新的數量確認 */
    var isConfirming by mutableStateOf(false)
        private set

    private var mutedState by mutableStateOf(false)
    var isMuted: Boolean
        get() = mutedState
        set(value) {
            mutedState = value
            if (value) voice.stop()
        }

    private var location: NavigationLocation? = null
    private var work: Job? = null
    private var stationChecks: Job? = null
    private var rerouteRetry: Job? = null
    private var here: GeoPoint? = null
    private var offRouteCount = 0

    /** 路線起點常在離人一段距離的路上（例如人在大樓裡）：走上路線之前容許多這段距離 */
    private var startGap = 0.0
    private var lastReplan: Instant? = null
    private val spoken = HashSet<String>()

    /** 使用者說沒車／沒位、或查到沒有的站：這趟不再選 */
    private var noBikes = emptySet<String>()
    private var noDocks = emptySet<String>()

    // MARK: 給畫面用

    /** 導航中螢幕保持開啟 */
    val isNavigating: Boolean get() = phase == Phase.navigating

    val leg: BikeTripLeg? get() = plan?.legs?.getOrNull(legIndex)

    data class NextStep(val instruction: String, val distance: Double)

    /** 下一個指示與距離 */
    val nextStep: NextStep?
        get() {
            val next = leg?.route?.nextStep(offset) ?: return null
            return NextStep(next.value.instruction, max(0.0, next.value.offset - offset))
        }

    private val laterLegs: List<BikeTripLeg> get() = plan?.legs?.drop(legIndex + 1) ?: emptyList()

    /** 到目的地還要多久、多遠 */
    val remainingTime: Double get() = (leg?.route?.remainingTime(offset) ?: 0.0) + laterLegs.sumOf { it.route.duration }
    val remainingDistance: Double get() = (leg?.route?.remainingDistance(offset) ?: 0.0) + laterLegs.sumOf { it.route.length }

    /** 剛到借車站、還沒騎走：可以回報「這站沒車」 */
    val isAtBorrowStation: Boolean
        get() {
            val kind = leg?.kind as? BikeTripLeg.Kind.Ride ?: return false
            return isNavigating && offset < 60 && (here?.let { it.distance(kind.from.location) < nearStation } ?: true)
        }

    // MARK: 規劃

    /** 選了目的地：規劃整趟路線（導航中不會被打斷） */
    fun select(place: PlaceResult, origin: GeoPoint?) = prepare(place, null, origin)

    /** 走到某個站點（不騎車） */
    fun walk(to: BikeStation, origin: GeoPoint?) = prepare(PlaceResult(to.name, to.address, to.location), to, origin)

    /** 規劃失敗後再試一次 */
    fun retry(origin: GeoPoint?) {
        prepare(destination ?: return, destinationStation, origin)
    }

    private fun prepare(place: PlaceResult, station: BikeStation?, origin: GeoPoint?) {
        if (isNavigating) return
        work?.cancel()
        reset()
        destination = place
        destinationStation = station
        if (origin == null) {
            fail(BikeTripError(BikeTripProblem.noLocation))
            return
        }
        phase = Phase.planning
        work = scope.launch {
            try {
                val plan = if (station == null) quickPlan(origin, place) else planner.planWalk(origin, place)
                ensureActive()
                this@BikeNavigator.plan = plan
                here = origin
                phase = Phase.preview
                if (station == null) confirm(plan, origin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** 先用幾分鐘內的數量規劃；附近看起來都沒車／沒位時，再用最新的查一次 */
    private suspend fun quickPlan(origin: GeoPoint, place: PlaceResult): BikeTripPlan =
        try {
            planner.plan(origin, place, maxAge = BikeDataAge.recent)
        } catch (e: BikeTripError) {
            if (e.problem != BikeTripProblem.noBikes && e.problem != BikeTripProblem.noDocks) throw e
            planner.plan(origin, place)
        }

    /**
     * 預覽出現後，用最新的數量確認借車站、還車站；沒車／沒位了就換站。
     * 這期間使用者開始導航（`start` 會自己檢查借車站）、改成走路或關掉，就不動它。
     */
    private suspend fun confirm(first: BikeTripPlan, origin: GeoPoint) {
        isConfirming = true
        val result = try {
            Result.success(planner.refreshed(first, origin))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        currentCoroutineContext().ensureActive()
        isConfirming = false
        if (phase != Phase.preview || plan?.id != first.id) return
        result.onSuccess { fresh ->
            plan = fresh
            if (fresh.id != first.id) show("原本的站剛剛沒車或沒空位了，已重新規劃")
        }.onFailure { fail(it) }
    }

    private fun fail(e: Throwable) {
        error = e.userMessage
        phase = Phase.failed
    }

    /** 預覽時改成全程走路 */
    fun walkInstead() {
        val plan = plan ?: return
        if (phase != Phase.preview) return
        this.plan = BikeTripPlan.walking(plan.destination, plan.walkInstead ?: return)
    }

    /** 關掉預覽、結束導航 */
    fun stop() {
        work?.cancel()
        endGuidance()
        voice.stop()
        reset()
    }

    private fun reset() {
        phase = Phase.idle
        destination = null
        destinationStation = null
        plan = null
        legIndex = 0
        offset = 0.0
        error = null
        notice = null
        isSignalWeak = false
        isReplanning = false
        isConfirming = false
        here = null
        lastReplan = null
        noBikes = emptySet()
        noDocks = emptySet()
        spoken.clear()
    }

    // MARK: 開始／結束

    fun start(location: NavigationLocation) {
        val plan = plan ?: return
        if (phase != Phase.preview) return
        // 預覽的確認還沒完成就開始：下面的 `checkStation` 會自己查，不等它
        work?.cancel()
        isConfirming = false
        notice = null
        this.location = location
        phase = Phase.navigating
        beginLeg(0)
        val first = plan.legs[0]
        val station = first.station
        if (station != null) say("開始導航。先步行到${station.name}借車，${minutes(first.route.duration)}。")
        else say("開始導航，步行到${plan.destination.name}，${minutes(first.route.duration)}。")
        location.beginNavigation { handle(it.point, it.accuracy) }
        stationChecks = scope.launch {
            // 看預覽看了一陣子才開始：先確認借車站還有車
            checkStation()
            while (isActive) {
                delay(stationCheckInterval)
                checkStation()
            }
        }
    }

    private fun endGuidance() {
        stationChecks?.cancel()
        stationChecks = null
        rerouteRetry?.cancel()
        rerouteRetry = null
        location?.endNavigation()
        location = null
    }

    private fun beginLeg(index: Int) {
        legIndex = index
        offset = 0.0
        offRouteCount = 0
        spoken.clear()
        startGap = here?.let { leg?.route?.position(it)?.distance } ?: 0.0
    }

    // MARK: 沿路前進

    /** 收到新的定位 */
    fun handle(point: GeoPoint, accuracy: Double = 5.0, now: Instant = Instant.now()) {
        if (!isNavigating || accuracy < 0) return
        val weak = accuracy > maxAccuracy
        if (weak != isSignalWeak) isSignalWeak = weak
        val leg = leg
        if (weak || leg == null) return
        val position = leg.route.position(point, offset) ?: return
        here = point

        // 到了：站點旁邊，或沿路線走到底（目的地可能在大樓、公園中間，路線只到旁邊的路）
        val onRoute = position.distance <= 25
        if (point.distance(leg.target) <= arrivalRadius || (onRoute && leg.route.remainingDistance(position.offset) <= 20)) {
            advance()
            return
        }

        val limit = offRouteDistance(leg.route.mode)
        if (position.distance <= limit) startGap = 0.0
        if (position.distance > maxOf(limit, accuracy, startGap + limit)) {
            offRouteCount += 1
            if (offRouteCount >= offRouteFixes) {
                val wait = lastReplan?.let { replanInterval - now.timeIntervalSince(it) } ?: 0.0
                if (wait <= 0) {
                    lastReplan = now
                    reroute(point)
                } else {
                    retryReroute(wait)
                }
            }
            return
        }
        offRouteCount = 0
        offset = position.offset
        announceNextStep()
    }

    /** 換到下一段（自動到站，或使用者自己按「已借到車」「已還車」） */
    fun advance() {
        val plan = plan ?: return
        if (!isNavigating) return
        // 還在算的路線是給上一段用的
        work?.cancel()
        isReplanning = false
        notice = null
        val finished = legIndex
        val next = plan.legs.getOrNull(finished + 1)
        if (next == null) {
            arrive()
            return
        }
        beginLeg(finished + 1)
        when (val kind = next.kind) {
            is BikeTripLeg.Kind.Ride -> {
                say("已到達${kind.from.name}，請借車。接著騎到${kind.to.name}還車，${minutes(next.route.duration)}。")
                scope.launch { checkStation() }
            }
            BikeTripLeg.Kind.WalkToDestination -> {
                val name = plan.legs[finished].station?.name ?: "還車站"
                say("已到達$name，請還車。接著步行到${plan.destination.name}，${minutes(next.route.duration)}。")
            }
            is BikeTripLeg.Kind.WalkToBike -> Unit
        }
    }

    private fun arrive() {
        say("已到達${destination?.name ?: "目的地"}，導航結束。")
        phase = Phase.arrived
        endGuidance()
    }

    private fun announceNextStep() {
        val leg = leg ?: return
        val next = leg.route.nextStep(offset) ?: return
        val distance = next.value.offset - offset
        val prompts = promptDistances(leg.route.mode)
        val threshold = prompts.firstOrNull { distance <= it } ?: return
        if ("${next.index}-${threshold.toInt()}" in spoken) return
        // 已經很近了，較遠的那次提示就不必再講
        for (t in prompts) if (t >= threshold) spoken += "${next.index}-${t.toInt()}"
        val rounded = (distance / 10).roundToInt() * 10
        say(if (rounded >= 20) "前方 $rounded 公尺，${next.value.instruction}" else next.value.instruction)
    }

    // MARK: 重新規劃

    /** 剛重新規劃過又偏離：等間隔時間到了再算。人停下來時不會再收到定位，不能只靠下一次定位觸發 */
    private fun retryReroute(wait: Double) {
        if (rerouteRetry != null) return
        rerouteRetry = scope.launch {
            delay((wait * 1000).toLong())
            rerouteRetry = null
            val here = here
            if (!isNavigating || offRouteCount < offRouteFixes || here == null) return@launch
            lastReplan = Instant.now()
            reroute(here)
        }
    }

    /** 偏離路線：從目前位置重新算這一段 */
    private fun reroute(from: GeoPoint) {
        val current = leg ?: return
        if (isReplanning) return
        replan("已重新規劃路線") { Replanned.CurrentLeg(current, planner.route(from, current.target, current.route.mode)) }
    }

    /** 目前要去的站沒車／沒空位（使用者回報）：改到下一個最近的站 */
    fun switchStation() {
        if (!isNavigating) return
        when (val kind = leg?.kind ?: return) {
            is BikeTripLeg.Kind.WalkToBike -> changeStation(kind.station, BikeTripPlanner.Need.bike)
            // 剛到借車站還沒騎走：是借車站沒車；已經在騎：換還車站
            is BikeTripLeg.Kind.Ride ->
                if (isAtBorrowStation) changeStation(kind.from, BikeTripPlanner.Need.bike)
                else changeStation(kind.to, BikeTripPlanner.Need.dock)
            BikeTripLeg.Kind.WalkToDestination -> Unit
        }
    }

    private fun changeStation(station: BikeStation, need: BikeTripPlanner.Need) {
        val here = here ?: return
        val place = plan?.destination ?: return
        val leg = leg ?: return
        if (isReplanning) return
        if (need == BikeTripPlanner.Need.bike) {
            noBikes = noBikes + station.id
            val bikes = noBikes
            val docks = noDocks
            replan("${station.name}沒有車，已改到下一個最近的站") { Replanned.All(planner.plan(here, place, bikes, docks)) }
        } else {
            val from = (leg.kind as? BikeTripLeg.Kind.Ride ?: return).from
            noDocks = noDocks + station.id
            val docks = noDocks
            replan("${station.name}沒有空位，已改到下一個最近的站") { Replanned.FromCurrentLeg(planner.planReturn(here, from, place, docks)) }
        }
    }

    private sealed interface Replanned {
        /** 只換目前這段的路線 */
        class CurrentLeg(val leg: BikeTripLeg, val route: NavRoute) : Replanned

        /** 換掉目前這段與後面 */
        class FromCurrentLeg(val legs: List<BikeTripLeg>) : Replanned
        class All(val plan: BikeTripPlan) : Replanned
    }

    private fun replan(message: String, make: suspend () -> Replanned) {
        isReplanning = true
        work?.cancel()
        work = scope.launch {
            try {
                val result = make()
                ensureActive()
                val plan = plan
                if (!isNavigating || plan == null) return@launch
                when (result) {
                    is Replanned.CurrentLeg -> {
                        val route = result.route.arriving(result.leg.route.steps.lastOrNull()?.instruction ?: "抵達")
                        this@BikeNavigator.plan = plan.copy(
                            legs = plan.legs.mapIndexed { i, l -> if (i == legIndex) result.leg.copy(route = route) else l },
                        )
                        beginLeg(legIndex)
                    }
                    is Replanned.FromCurrentLeg -> {
                        this@BikeNavigator.plan = plan.copy(legs = plan.legs.take(legIndex) + result.legs)
                        beginLeg(legIndex)
                    }
                    is Replanned.All -> {
                        this@BikeNavigator.plan = result.plan
                        beginLeg(0)
                    }
                }
                isReplanning = false
                val name = leg?.station?.name.takeIf { result !is Replanned.CurrentLeg }
                val text = if (name != null) "$message「$name」" else message
                show(text)
                say(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isReplanning = false
                // 找不到更好的：照原本的路線繼續
                show(e.userMessage)
            }
        }
    }

    /** 查要去的那一站現在有沒有車／空位；沒有了就自動改到下一站。查不到時照原本的走。 */
    suspend fun checkStation() {
        val leg = leg ?: return
        val station = leg.station ?: return
        if (!isNavigating || isReplanning) return
        val fresh = planner.latest(station) ?: return
        // 查詢期間可能已經到站或換了路線
        if (!isNavigating || isReplanning || this.leg?.id != leg.id) return
        plan = plan?.let { p -> p.copy(legs = p.legs.mapIndexed { i, l -> if (i == legIndex) l.updating(fresh) else l }) }
        if (leg.isUsable(fresh) || (here?.distance(station.location) ?: Double.POSITIVE_INFINITY) <= nearStation) return
        changeStation(fresh, if (leg.kind is BikeTripLeg.Kind.Ride) BikeTripPlanner.Need.dock else BikeTripPlanner.Need.bike)
    }

    /** 提示顯示幾秒後自動收起 */
    private fun show(text: String) {
        notice = text
        scope.launch {
            delay(8_000)
            if (notice == text) notice = null
        }
    }

    // MARK: 語音

    private fun say(text: String) {
        if (!isMuted) voice.say(text)
    }

    companion object {
        /** 離站點或目的地多近算到了（公尺） */
        const val arrivalRadius = 30.0

        /** 離路線多遠算偏離（公尺） */
        fun offRouteDistance(mode: TravelMode): Double = if (mode == TravelMode.ride) 50.0 else 40.0

        /** 連續幾次定位都偏離才重新規劃（避免定位飄移） */
        const val offRouteFixes = 3

        /** 兩次重新規劃至少隔多久（秒） */
        const val replanInterval = 15.0

        /** 每隔多久檢查要去的站還有沒有車／空位（毫秒） */
        const val stationCheckInterval = 60_000L

        /** 已經在站點旁邊（公尺）時不自動換站：現場看得到實際狀況 */
        const val nearStation = 80.0

        /** 定位誤差超過這麼多就不採用（公尺） */
        const val maxAccuracy = 80.0

        /** 離轉彎處多遠時語音提示（公尺，由近到遠） */
        fun promptDistances(mode: TravelMode): List<Double> = if (mode == TravelMode.ride) listOf(50.0, 200.0) else listOf(30.0)

        fun minutes(seconds: Double): String = "約 ${max(1, (seconds / 60).roundToInt())} 分鐘"
    }
}
