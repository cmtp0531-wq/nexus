package com.nexus.agent.hand

import com.nexus.agent.gaze.ScreenPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 1.0.88 — 공중 손 제스처(에어 마우스) 수학·제스처 인식 모듈 (순수 Kotlin · Android 의존성 없는 단위 테스트 대상).
 * 1.0.89 — "손 지맘대로 움직임" 제보 수리: 고정 기준점(검지·중지 뿌리 중점) · 손 자동 중심 보정(HandAutoCenter) ·
 *          One Euro Filter(OneEuroFilter2D) · 의도 판단(HandIntentGuard)을 추가했다.
 *
 *  - MediaPipe HandLandmarker 의 21개 손 랜드마크(0=손목, 4=엄지 끝, 5=검지 뿌리, 8=검지 끝, 9=중지 뿌리, 12=중지 끝, ...).
 *  - [HandAirMath.cursorPoint] : 커서 기준점은 항상 고정된 **검지 뿌리(INDEX_MCP=5)와 중지 뿌리(MIDDLE_MCP=9)의 중점**.
 *    손가락을 폈다 접었다 하거나 엄지+검지로 집어도 손바닥 상단 뿌리는 거의 움직이지 않아
 *    커서가 툭툭 튀지 않고, 클릭하는 순간 커서가 1픽셀도 밀리지 않는다.
 *  - [HandAutoCenter] : 서비스 시작(또는 "지금 손 위치를 화면 중앙으로 맞추기") 뒤 처음 손이 안정적으로 잡힌
 *    10프레임([HandAirMath.AUTO_CENTER_FRAMES])의 평균 좌표를 사용자의 편안한 중심(0.5, 0.5)으로 자동 보정하고,
 *    그 중심 기준으로 ±[HandAirMath.AUTO_CENTER_RANGE](0.20)만 손을 움직여도 화면 전체(0..1)에 닿는다.
 *    전면 카메라는 거울이 아니므로 [mirror] 기본 true 로 좌우를 뒤집는다.
 *  - [HandIntentGuard] : 진입 안정화(첫 120ms/4프레임 보류) · 급점프(화면 35% 이상) 노이즈 무시 ·
 *    집기 직전 좌표 고정(PINCH_PRE_LOCK=0.58) · 1초 정지 보조 응시 클릭(handHoverClickEnabled).
 *  - [OneEuroFilter2D] : 정지·미세 조준 중에는 컷오프를 낮춰 손떨림을 잠재우고, 크게 움직일 때는 컷오프를 높여
 *    지연 없이 따라오는 One Euro Filter.
 *  - [HandGestureDetector] : 영화식 제스처 상태 머신.
 *      · 엄지(4) + 검지(8) 집기(Pinch) → 빠르게 폈다면 [HandAction.Click] (0.45초 쿨다운 [PINCH_COOLDOWN_MS])
 *      · 같은 집기를 0.35초([DRAG_HOLD_MS]) 넘게 유지하고 24px 이상 이동 → [HandAction.DragStart] … 손을 떼면 [HandAction.DragEnd] (드래그)
 *      · 검지(8) + 중지(12)만 펴고 위아래 이동 → [HandAction.Scroll] (+1 = 아래로/다음 내용, -1 = 위로)
 *      · 주먹(네 손가락 모두 접힘)을 0.35초([FIST_HOLD_MS]) 유지했다가 펴면 → [HandAction.Back]
 */
data class HandPoint(val x: Float, val y: Float)

/** 공중 손 제스처가 만들어 내는 동작 */
sealed interface HandAction {
    /** 집기(빠른 핀치) → 커서 자리 클릭 */
    data class Click(val x: Float, val y: Float) : HandAction
    /** 길게 집고 이동 시작 → 드래그 시작점 */
    data class DragStart(val x: Float, val y: Float) : HandAction
    /** 드래그를 놓음 → 시작점에서 끝점까지 끄는 제스처 */
    data class DragEnd(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : HandAction
    /** 두 손가락 스크롤: 방향 +1 = 아래로(다음 내용), -1 = 위로 */
    data class Scroll(val direction: Int) : HandAction
    /** 주먹 유지 후 폄 → 뒤로가기 */
    object Back : HandAction
}

object HandAirMath {
    // MediaPipe HandLandmarker 21개 랜드마크 번호
    const val WRIST = 0
    const val THUMB_IP = 3
    const val THUMB_TIP = 4
    const val INDEX_MCP = 5
    const val INDEX_PIP = 6
    const val INDEX_TIP = 8
    const val MIDDLE_MCP = 9
    const val MIDDLE_PIP = 10
    const val MIDDLE_TIP = 12
    const val RING_PIP = 14
    const val RING_TIP = 16
    const val PINKY_PIP = 18
    const val PINKY_TIP = 20
    const val LANDMARK_COUNT = 21

    /** 1.0.89 — 손 자동 중심 보정: 처음 안정적으로 잡힌 이 프레임 수의 평균을 사용자의 중심(0.5, 0.5)으로 삼는다 */
    const val AUTO_CENTER_FRAMES = 10
    /** 1.0.89 — 자동 보정된 중심에서 이만큼(±)만 손을 움직여도 화면 끝(0 또는 1)에 닿는다 */
    const val AUTO_CENTER_RANGE = 0.20f

    /** 엄지 끝–검지 끝 거리가 손바닥 크기(손목→중지 뿌리)의 이 비율 이하면 집기 */
    const val PINCH_RATIO = 0.42f
    /** 클릭 쿨다운 (0.45초) */
    const val PINCH_COOLDOWN_MS = 450L
    /** 집고 이 시간 넘게 유지 + [DRAG_MOVE_PX] 이상 이동하면 드래그 */
    const val DRAG_HOLD_MS = 350L
    const val DRAG_MOVE_PX = 24f
    /** 주먹을 이만큼 유지했다가 펴면 뒤로가기 */
    const val FIST_HOLD_MS = 350L
    const val BACK_COOLDOWN_MS = 700L
    /** 두 손가락 스크롤이 한 번 발생하는 세로 이동량 (카메라 정규화 좌표) */
    const val SCROLL_STEP = 0.06f
    /** 손가락이 펴졌는지 판정: 끝이 손목에서 PIP 관절보다 이 배수 이상 멀면 편 것 */
    const val EXTEND_RATIO = 1.08f

    fun isUsable(points: List<HandPoint>?): Boolean = points != null && points.size >= LANDMARK_COUNT

    fun dist(a: HandPoint, b: HandPoint): Float = hypot(a.x - b.x, a.y - b.y)

    /** 손 크기 기준값 — 손목(0)에서 중지 뿌리(9)까지 */
    fun palmSize(points: List<HandPoint>): Float = dist(points[WRIST], points[MIDDLE_MCP]).coerceAtLeast(1e-4f)

    /** 손가락 끝(tip)이 손목에서 PIP 관절보다 뚜렷하게 멀리 있으면 펴진 것이다 (방향에 무관) */
    fun fingerExtended(points: List<HandPoint>, tip: Int, pip: Int): Boolean {
        val wrist = points[WRIST]
        val tipD = dist(points[tip], wrist)
        val pipD = dist(points[pip], wrist)
        return tipD > pipD * EXTEND_RATIO
    }

    fun indexExtended(points: List<HandPoint>): Boolean = fingerExtended(points, INDEX_TIP, INDEX_PIP)
    fun middleExtended(points: List<HandPoint>): Boolean = fingerExtended(points, MIDDLE_TIP, MIDDLE_PIP)
    fun ringExtended(points: List<HandPoint>): Boolean = fingerExtended(points, RING_TIP, RING_PIP)
    fun pinkyExtended(points: List<HandPoint>): Boolean = fingerExtended(points, PINKY_TIP, PINKY_PIP)

    /** 엄지 끝(4)–검지 끝(8) 거리를 손 크기로 나눈 비율 — 집기 판정(0.42)과 사전 잠금(0.58)의 기준 */
    fun pinchRatio(points: List<HandPoint>): Float =
        dist(points[THUMB_TIP], points[INDEX_TIP]) / palmSize(points)

    /** 엄지(4) + 검지(8) 집기 */
    fun isPinch(points: List<HandPoint>): Boolean = pinchRatio(points) <= PINCH_RATIO

    /** 검지(8) + 중지(12)만 펴고 나머지 두 손가락은 접힌 두 손가락 스크롤 자세 */
    fun isTwoFingerScroll(points: List<HandPoint>): Boolean =
        indexExtended(points) && middleExtended(points) && !ringExtended(points) && !pinkyExtended(points)

    /** 주먹 — 네 손가락이 모두 접혀 있다 */
    fun isFist(points: List<HandPoint>): Boolean =
        !indexExtended(points) && !middleExtended(points) && !ringExtended(points) && !pinkyExtended(points)

    /**
     * 1.0.89 — 커서 기준점: 항상 **검지 뿌리(INDEX_MCP=5)와 중지 뿌리(MIDDLE_MCP=9)의 중점**.
     *  1.0.88 은 검지가 펴지면 검지 끝(8), 접히면 손목(0)을 써서 손가락을 접을 때마다 커서가 화면을 가로질러 튀었고,
     *  엄지+검지로 집는 동안 검지 끝이 엄지 쪽으로 끌려와 클릭 순간 커서가 버튼 밖으로 밀렸다.
     *  손바닥 상단 뿌리(5·9)는 어떤 손가락을 구부리거나 집어도 흔들리지 않는다.
     */
    fun cursorPoint(points: List<HandPoint>): HandPoint {
        val a = points[INDEX_MCP]
        val b = points[MIDDLE_MCP]
        return HandPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
    }
}

/**
 * 1.0.89 — 손 자동 중심 보정 (HandAutoCenter · 순수 Kotlin).
 *
 * 서비스 시작(또는 "지금 손 위치를 화면 중앙으로 맞추기") 뒤 처음 [frames](10)프레임의 평균 좌표를
 * 사용자가 편하게 손을 두는 중심으로 잡고, 그 중심을 화면 중앙(0.5, 0.5)에 놓는다.
 * 중심에서 ±[HandAirMath.AUTO_CENTER_RANGE](0.20)만 움직여도 화면 전체(0..1)에 닿는다.
 *  - 표본을 모으는 동안(ready 전)에는 호출한 쪽이 커서를 중앙에 머물게 한다.
 *  - [mapNormalized] 의 [mirror] 기본 true(전면 카메라)는 좌우를 뒤집어 "손을 오른쪽으로 → 커서도 오른쪽" 으로 만든다.
 */
class HandAutoCenter(val frames: Int = HandAirMath.AUTO_CENTER_FRAMES) {
    var count: Int = 0
        private set
    var centerX: Float = 0.5f
        private set
    var centerY: Float = 0.5f
        private set

    private var sumX: Float = 0f
    private var sumY: Float = 0f

    val ready: Boolean get() = count >= frames

    fun reset() {
        count = 0
        sumX = 0f
        sumY = 0f
        centerX = 0.5f
        centerY = 0.5f
    }

    /** 한 프레임 관찰한다. 표본이 다 모이면 true( 중심은 평균으로 갱신 ) */
    fun observe(p: HandPoint): Boolean {
        if (count < frames) {
            sumX += p.x
            sumY += p.y
            count++
            centerX = sumX / count
            centerY = sumY / count
        }
        return ready
    }

    /** 자동 보정된 중심 기준 매핑: 중심 → (0.5, 0.5), 중심 ±0.20 → 화면 끝 0 / 1, 범위 밖은 클램프 */
    fun mapNormalized(p: HandPoint, mirror: Boolean = true): Pair<Float, Float> {
        val span = HandAirMath.AUTO_CENTER_RANGE * 2f
        val mx = if (mirror) 1f - p.x else p.x
        val cx = if (mirror) 1f - centerX else centerX
        val nx = (0.5f + (mx - cx) / span).coerceIn(0f, 1f)
        val ny = (0.5f + (p.y - centerY) / span).coerceIn(0f, 1f)
        return nx to ny
    }

    fun mapToScreen(p: HandPoint, width: Float, height: Float, mirror: Boolean = true): ScreenPoint {
        val (nx, ny) = mapNormalized(p, mirror)
        return ScreenPoint(nx * width, ny * height)
    }
}

/**
 * 1.0.89 — One Euro Filter (2D · 순수 Kotlin · Casiez et al.).
 *
 * 속도(도함수)에 따라 컷오프 주파수를 바꾼다:
 *   cutoff = minCutoff + beta × |dx/dt|
 *  - 정지·미세 조준 중(속도 ~ 0)에는 컷오프가 [minCutoff] 로 낮아져 손떨림을 잠재운다.
 *  - 크게 움직일 때는 컷오프가 속도에 비례해 올라가 지연 없이 따라온다.
 * 좌표 단위는 픽셀(화면 좌표)이며 dtSec 는 프레임 간 시간(초)이다.
 */
class OneEuroFilter2D(
    val minCutoff: Float = DEFAULT_MIN_CUTOFF,
    val beta: Float = DEFAULT_BETA,
    val dCutoff: Float = DEFAULT_D_CUTOFF,
) {
    companion object {
        /** 정지 시 컷오프 (Hz) — 낮을수록 손떨림을 강하게 잠재운다 */
        const val DEFAULT_MIN_CUTOFF = 0.5f
        /** 속도(px/s)에 비례해 컷오프를 올리는 계수 */
        const val DEFAULT_BETA = 0.008f
        /** 도함수(속도) 저역 통과 컷오프 (Hz) */
        const val DEFAULT_D_CUTOFF = 1.0f

        /** 지수 평활 계수: alpha = 1 / (1 + tau / dt), tau = 1 / (2π × cutoff) */
        fun alpha(cutoff: Float, dtSec: Float): Float {
            val c = cutoff.coerceAtLeast(1e-3f)
            val tau = 1f / (2f * PI.toFloat() * c)
            return 1f / (1f + tau / dtSec.coerceAtLeast(1e-4f))
        }
    }

    private var initialized = false
    private var prevX = 0f
    private var prevY = 0f
    private var filteredX = 0f
    private var filteredY = 0f
    private var dx = 0f
    private var dy = 0f

    /** 현재 필터된 위치 */
    val current: ScreenPoint get() = ScreenPoint(filteredX, filteredY)

    fun reset() {
        initialized = false
        prevX = 0f
        prevY = 0f
        filteredX = 0f
        filteredY = 0f
        dx = 0f
        dy = 0f
    }

    /** 지정한 위치에서 필터 상태를 새로 시작한다 (핀치 잠금 해제·자동 중심 리셋 뒤 튐 방지) */
    fun reset(x: Float, y: Float) {
        initialized = true
        prevX = x
        prevY = y
        filteredX = x
        filteredY = y
        dx = 0f
        dy = 0f
    }

    fun filter(x: Float, y: Float, dtSec: Float): ScreenPoint {
        val dt = dtSec.coerceIn(1f / 240f, 0.25f)
        if (!initialized) {
            reset(x, y)
            return ScreenPoint(x, y)
        }
        val rawDx = (x - prevX) / dt
        val rawDy = (y - prevY) / dt
        val aD = alpha(dCutoff, dt)
        dx += (rawDx - dx) * aD
        dy += (rawDy - dy) * aD
        val cutoffX = minCutoff + beta * abs(dx)
        val cutoffY = minCutoff + beta * abs(dy)
        filteredX += (x - filteredX) * alpha(cutoffX, dt)
        filteredY += (y - filteredY) * alpha(cutoffY, dt)
        prevX = x
        prevY = y
        return ScreenPoint(filteredX, filteredY)
    }
}

/** 의도 판단 결과 한 프레임 */
data class HandIntentResult(
    /** 이번 프레임에 커서가 겨눌 좌표 (핀치 잠금 중에는 고정 앵커 · 급점프 무시 시 직전 좌표) */
    val cursor: ScreenPoint,
    /** true 면 움직임을 붙잡은 것(핀치 잠금 등) — 서비스는 필터 없이 [cursor] 를 그대로 표시 */
    val held: Boolean = false,
    /** 급점프라서 노이즈로 무시한 프레임 */
    val jumpRejected: Boolean = false,
    /** 집기 사전 잠금(앵커) 중 */
    val pinchLocked: Boolean = false,
    /** 보조 응시 클릭 발동 — [hoverClickAt] 자리를 클릭한다 */
    val hoverClick: Boolean = false,
    /** 보조 응시 클릭이 겨눈 좌표(호버 시작 시점의 커서) */
    val hoverClickAt: ScreenPoint? = null,
    /** 보조 응시 클릭 진행률 0..1 (커서 주위 링 표시용) */
    val hoverProgress: Float = 0f,
)

/**
 * 1.0.89 — 공중 손 제스처 의도 판단 (HandIntentGuard · 순수 Kotlin).
 *
 * "손이 지맘대로 움직인다" → 무엇이 사용자의 진짜 의도인지 판단한다:
 *  ① **진입 안정화**: 손이 막 카메라에 들어온 뒤 첫 [ENTRY_STABLE_MS](120ms) · [ENTRY_STABLE_FRAMES](4프레임) 동안은
 *     움직임·제스처 실행을 보류해 진입 순간의 점프를 막는다.
 *  ② **급점프 무시**: 프레임 간 거리가 화면 대각선의 [JUMP_RATIO](35%) 이상이면 순간이동 노이즈로 보고 무시한다.
 *     같은 자리에서 연속 2프레임 확인되면(일관성) 진짜 이동으로 인정해 커서가 갇히지 않는다.
 *  ③ **집기 사전 잠금**: 엄지–검지 거리 비율이 [PINCH_PRE_LOCK](0.58) 이하로 들어오는 순간의 커서 좌표를
 *     앵커로 고정해, 집는 동안 손이 미세하게 흔들려도 처음 겨눈 버튼이 클릭된다. 손가락을 펴거나(비율 ≥ [PINCH_RELEASE])
 *     앵커에서 [PINCH_ANCHOR_BREAK_PX] 넘게 크게 움직이면(드래그 의도) 잠금을 풀고 커서가 따라온다.
 *  ④ **보조 응시 클릭**: 버튼(같은 스냅 대상) 또는 한 자리 주변 [hoverRadiusPx] 안에 [HOVER_CLICK_MS](1.0초) 가만히
 *     멈추면 집기 없이도 클릭된다(토글 handHoverClickEnabled 로 끌 수 있음). 클릭 뒤 [HOVER_COOLDOWN_MS] 쿨다운.
 *  ⑤ **손 끊김 유예**: [LOST_GRACE_MS](300ms) 미만으로 손이 잠깐 안 잡혔을 때는 서비스가 리셋하지 않고
 *     직전 상태를 유지한다. 이 시간 안에 손이 다시 잡히면 [onHand] 가 곧바로 true — 120ms 진입 안정화를 다시 기다리지 않는다.
 *     [LOST_GRACE_MS] 를 넘겨 다시 잡힐 때만 새 손으로 보고 진입 안정화를 처음부터 다시 한다.
 */
class HandIntentGuard(
    private val jumpLimitPx: Float,
    hoverClickEnabled: Boolean = true,
    private val hoverClickMs: Long = HOVER_CLICK_MS,
    private val hoverRadiusPx: Float = HOVER_RADIUS_PX,
    private val pinchAnchorBreakPx: Float = PINCH_ANCHOR_BREAK_PX,
) {
    companion object {
        /** 손이 막 들어온 뒤 이 시간 동안은 움직임/제스처 실행을 보류 */
        const val ENTRY_STABLE_MS = 120L
        const val ENTRY_STABLE_FRAMES = 4
        /** 화면 대각선의 이 비율 이상 순간이동하면 노이즈로 본다 */
        const val JUMP_RATIO = 0.35f
        /** 연속 확인된 점프가 진짜 이동인지 판정하는 일관성 비율 (첫 점프 위치와 이만큼 안이면 같은 이동) */
        const val JUMP_CONFIRM_RATIO = 0.5f
        /** 집기 시작 직전(엄지–검지 거리 / 손 크기) — 이 순간 좌표를 고정한다 */
        const val PINCH_PRE_LOCK = 0.58f
        /** 손가락을 다시 벌리면(비율 ≥ 이 값) 잠금 해제 — 히스테리시스 */
        const val PINCH_RELEASE = 0.72f
        /** 앵커에서 이만큼 넘게 움직이면 드래그 의도로 보고 잠금 해제 */
        const val PINCH_ANCHOR_BREAK_PX = 24f
        /** 같은 자리에 이 시간(1.0초) 머물면 보조 클릭 */
        const val HOVER_CLICK_MS = 1000L
        /** 보조 클릭 뒤 재무장까지 쿨다운 */
        const val HOVER_COOLDOWN_MS = 900L
        /** 같은 자리로 보는 반경 (px) */
        const val HOVER_RADIUS_PX = 36f
        /** 1.0.89 — 손 끊김 유예: 이 시간(ms) 미만으로 손이 잠깐 안 잡혔을 때는 리셋·재대기 없이 이어서 움직인다 */
        const val LOST_GRACE_MS = 300L

        /** 화면 크기(px)에서 급점프 한계 거리 = 화면 대각선 × 35% */
        fun jumpLimit(screenW: Float, screenH: Float): Float = hypot(screenW, screenH) * JUMP_RATIO
    }

    /** 보조 응시 클릭 사용 여부 (설정 handHoverClickEnabled 와 동기화) */
    var hoverClickEnabled: Boolean = hoverClickEnabled

    private var entryAt = -1L
    var entryFrames: Int = 0
        private set
    var entryReady: Boolean = false
        private set

    /** 마지막으로 손이 잡힌 시각 (uptimeMillis) — 서비스가 손 끊김 유예(LOST_GRACE_MS)를 판단한다 */
    var lastPresentAt: Long = -1L
        private set

    private var lastAccepted: ScreenPoint? = null
    private var pendingJump: ScreenPoint? = null
    private var pinchAnchorPoint: ScreenPoint? = null

    private var hoverStartAt = -1L
    private var hoverAnchorPoint: ScreenPoint? = null
    private var hoverKey: Any? = null
    private var hoverArmed = true
    private var lastHoverClickAt = Long.MIN_VALUE / 4

    val pinchLocked: Boolean get() = pinchAnchorPoint != null

    /** 모든 상태 초기화 (서비스 시작 · "지금 손 위치를 화면 중앙으로 맞추기") */
    fun reset() {
        entryAt = -1L
        entryFrames = 0
        entryReady = false
        lastPresentAt = -1L
        lastAccepted = null
        pendingJump = null
        pinchAnchorPoint = null
        clearHover()
        hoverArmed = true
        lastHoverClickAt = Long.MIN_VALUE / 4
    }

    /** 300ms 넘게 손이 화면 밖으로 사라짐 — 진입 안정화·핀치 잠금·호버를 초기화한다 (자동 중심 보정은 유지) */
    fun onHandLost() {
        entryAt = -1L
        entryFrames = 0
        entryReady = false
        lastPresentAt = -1L
        lastAccepted = null
        pendingJump = null
        pinchAnchorPoint = null
        clearHover()
    }

    /**
     * 손이 보이는 매 프레임 호출. 처음 [ENTRY_STABLE_MS]·[ENTRY_STABLE_FRAMES] 가 지나기 전에는 false —
     * 그동안 서비스는 커서를 움직이지 않고 제스처도 실행하지 않는다.
     *
     * 1.0.89 — 손 끊김 유예: 직전에 손이 잡혔던 시각([lastPresentAt])에서 [LOST_GRACE_MS] 미만으로 안 잡혔던 것이면
     * (빠른 움직임·1~2프레임 가림) 진입 안정화를 다시 시작하지 않고 **즉시 true** 로 이어서 움직인다.
     * [LOST_GRACE_MS] 이상 안 잡혔던 손은 새 손으로 보고 120ms/4프레임 안정화를 다시 거친다.
     */
    fun onHand(nowMs: Long): Boolean {
        val last = lastPresentAt
        if (entryAt < 0L) {
            entryAt = nowMs
            entryFrames = 0
        } else if (last >= 0L && nowMs - last >= LOST_GRACE_MS) {
            // 300ms 넘게 손이 없었다 — 새 손으로 보고 진입 안정화를 다시 시작
            entryAt = nowMs
            entryFrames = 0
            entryReady = false
        }
        lastPresentAt = nowMs
        entryFrames++
        entryReady = entryFrames >= ENTRY_STABLE_FRAMES && nowMs - entryAt >= ENTRY_STABLE_MS
        return entryReady
    }

    /**
     * 한 프레임 의도 판단.
     * @param pinchRatio 엄지–검지 거리 / 손 크기 ([HandAirMath.pinchRatio])
     * @param target 이번 프레임 겨누는 화면 좌표 (자동 중심 매핑 + 자석 스냅)
     * @param current 지금 화면에 보이는 커서 좌표 (핀치 잠금 앵커 · 호버 기준)
     * @param targetKey 스냅된 버튼 키 (없으면 null)
     * @param frozen 주먹·두 손가락 스크롤처럼 커서를 멈춘 자세
     */
    fun update(
        nowMs: Long,
        pinchRatio: Float,
        target: ScreenPoint,
        current: ScreenPoint,
        targetKey: Any? = null,
        frozen: Boolean = false,
    ): HandIntentResult {
        if (!entryReady) return HandIntentResult(current, held = true)

        // ⓪ 주먹·두 손가락 자세 — 커서 정지, 잠금·호버 해제
        if (frozen) {
            pinchAnchorPoint = null
            pendingJump = null
            lastAccepted = target
            clearHover()
            return HandIntentResult(current, held = true)
        }

        // ① 집기 사전 잠금 — 비율이 PINCH_PRE_LOCK 이하로 떨어지는 순간의 커서를 고정
        val anchor = pinchAnchorPoint
        if (anchor != null) {
            if (pinchRatio >= PINCH_RELEASE) {
                pinchAnchorPoint = null
                lastAccepted = anchor
                pendingJump = null
                clearHover()
                return HandIntentResult(anchor)
            }
            val drift = hypot(target.x - anchor.x, target.y - anchor.y)
            if (drift <= pinchAnchorBreakPx) {
                return HandIntentResult(anchor, held = true, pinchLocked = true)
            }
            // 크게 움직이면 드래그 의도 — 잠금을 풀고 커서가 따라온다
            pinchAnchorPoint = null
            pendingJump = null
            lastAccepted = target
            clearHover()
            return HandIntentResult(target)
        }
        if (pinchRatio <= PINCH_PRE_LOCK) {
            pinchAnchorPoint = current
            pendingJump = null
            clearHover()
            return HandIntentResult(current, held = true, pinchLocked = true)
        }

        // ② 급점프 노이즈 무시 — 화면 35% 이상 순간이동은 버리고, 같은 자리에서 연속 확인되면 인정한다
        val last = lastAccepted
        var accepted = target
        var jumpRejected = false
        var confirmedJump = false
        if (last != null && hypot(target.x - last.x, target.y - last.y) > jumpLimitPx) {
            val pending = pendingJump
            if (pending != null && hypot(target.x - pending.x, target.y - pending.y) <= jumpLimitPx * JUMP_CONFIRM_RATIO) {
                lastAccepted = target
                pendingJump = null
                confirmedJump = true
            } else {
                pendingJump = target
                accepted = last
                jumpRejected = true
            }
        } else {
            pendingJump = null
            lastAccepted = target
        }
        if (jumpRejected || confirmedJump || !hoverClickEnabled) {
            clearHover()
            return HandIntentResult(accepted, jumpRejected = jumpRejected)
        }

        // ③ 보조 응시 클릭 — 같은 버튼(또는 한 자리 반경) 위에 1.0초 머물면 클릭
        if (!hoverArmed) {
            if (nowMs - lastHoverClickAt < HOVER_COOLDOWN_MS) {
                if (!sameHoverSpot(accepted, targetKey)) clearHover()
                return HandIntentResult(accepted)
            }
            hoverArmed = true
        }
        if (hoverStartAt < 0L || !sameHoverSpot(accepted, targetKey)) {
            hoverStartAt = nowMs
            hoverAnchorPoint = accepted
            hoverKey = targetKey
            return HandIntentResult(accepted)
        }
        val heldMs = nowMs - hoverStartAt
        if (heldMs >= hoverClickMs) {
            hoverArmed = false
            lastHoverClickAt = nowMs
            val at = hoverAnchorPoint ?: accepted
            hoverStartAt = -1L
            return HandIntentResult(accepted, hoverClick = true, hoverClickAt = at)
        }
        return HandIntentResult(accepted, hoverProgress = (heldMs.toFloat() / hoverClickMs).coerceIn(0f, 1f))
    }

    private fun sameHoverSpot(p: ScreenPoint, key: Any?): Boolean {
        if (key != null && hoverKey == key) return true
        val a = hoverAnchorPoint ?: return false
        return hypot(p.x - a.x, p.y - a.y) <= hoverRadiusPx
    }

    private fun clearHover() {
        hoverStartAt = -1L
        hoverAnchorPoint = null
        hoverKey = null
    }
}

/**
 * 1.0.88 — 공중 손 제스처 상태 머신 (순수 Kotlin · 단위 테스트 대상).
 *  한 프레임마다 [update] 로 (현재 시각, 손 랜드마크 21개 또는 null, 현재 커서 픽셀 좌표)를 주면
 *  그 프레임에 실행할 [HandAction] 하나(없으면 null)를 돌려준다.
 */
class HandGestureDetector(
    private val dragMovePx: Float = HandAirMath.DRAG_MOVE_PX,
    private val scrollStep: Float = HandAirMath.SCROLL_STEP,
) {
    /** 지금 길게 집어 드래그 중인지 */
    var dragging: Boolean = false
        private set

    private var pinchActive = false
    private var pinchStartedAt = 0L
    private var pinchStartCursor: ScreenPoint? = null
    private var lastClickAt = Long.MIN_VALUE / 4
    private var lastBackAt = Long.MIN_VALUE / 4
    private var fistSince = -1L
    private var scrollAnchorY: Float? = null

    /** 손을 아예 내리거나 서비스가 꺼질 때 상태를 초기화한다 */
    fun reset() {
        dragging = false
        pinchActive = false
        pinchStartedAt = 0L
        pinchStartCursor = null
        lastClickAt = Long.MIN_VALUE / 4
        lastBackAt = Long.MIN_VALUE / 4
        fistSince = -1L
        scrollAnchorY = null
    }

    fun update(nowMs: Long, rawPoints: List<HandPoint>?, cursor: ScreenPoint): HandAction? {
        val points: List<HandPoint>? = rawPoints
        if (points == null || !HandAirMath.isUsable(points)) {
            // 손이 화면 밖으로 사라짐 — 진행 중이던 드래그는 놓은 것으로 처리(클릭은 하지 않는다)
            fistSince = -1L
            scrollAnchorY = null
            if (pinchActive) {
                val start = pinchStartCursor
                val wasDrag = dragging
                pinchActive = false
                pinchStartCursor = null
                dragging = false
                if (wasDrag) {
                    return HandAction.DragEnd(start?.x ?: cursor.x, start?.y ?: cursor.y, cursor.x, cursor.y)
                }
            }
            return null
        }

        val pts: List<HandPoint> = points
        // ① 주먹 — 350ms 유지했다가 폈을 때 뒤로가기
        if (HandAirMath.isFist(pts)) {
            if (fistSince < 0L) fistSince = nowMs
            // 주먹 동안에는 다른 제스처를 취소한다 (집기 오인으로 클릭/드래그가 끼지 않게)
            val start = pinchStartCursor
            val wasDrag = dragging
            pinchActive = false
            pinchStartCursor = null
            dragging = false
            scrollAnchorY = null
            if (wasDrag) return HandAction.DragEnd(start?.x ?: cursor.x, start?.y ?: cursor.y, cursor.x, cursor.y)
            return null
        }
        if (fistSince >= 0L) {
            val held = nowMs - fistSince
            fistSince = -1L
            if (held >= HandAirMath.FIST_HOLD_MS && nowMs - lastBackAt >= HandAirMath.BACK_COOLDOWN_MS) {
                lastBackAt = nowMs
                pinchActive = false
                pinchStartCursor = null
                dragging = false
                scrollAnchorY = null
                return HandAction.Back
            }
        }

        // ② 두 손가락(검지+중지) 펴고 위아래 이동 → 스크롤 (드래그/집기 중이 아닐 때)
        if (!pinchActive && HandAirMath.isTwoFingerScroll(pts)) {
            val y = (pts[HandAirMath.INDEX_TIP].y + pts[HandAirMath.MIDDLE_TIP].y) * 0.5f
            val anchor = scrollAnchorY
            if (anchor == null) {
                scrollAnchorY = y
                return null
            }
            val delta = y - anchor
            if (abs(delta) >= scrollStep) {
                // 손을 위로(y 감소) → 다음 내용(아래로) 스크롤 +1, 손을 아래로 → 위로 스크롤 -1
                scrollAnchorY = y
                return HandAction.Scroll(if (delta < 0f) 1 else -1)
            }
            return null
        } else if (!HandAirMath.isTwoFingerScroll(pts)) {
            scrollAnchorY = null
        }

        // ③ 엄지+검지 집기 → 짧게 집으면 클릭(0.45초 쿨다운), 0.35초 넘게 집고 24px 이상 이동하면 드래그
        val pinch = HandAirMath.isPinch(pts)
        if (pinch) {
            if (!pinchActive) {
                pinchActive = true
                pinchStartedAt = nowMs
                pinchStartCursor = cursor
                dragging = false
            }
            val start = pinchStartCursor
            if (!dragging && start != null) {
                val moved = hypot(cursor.x - start.x, cursor.y - start.y)
                if (nowMs - pinchStartedAt >= HandAirMath.DRAG_HOLD_MS && moved >= dragMovePx) {
                    dragging = true
                    return HandAction.DragStart(start.x, start.y)
                }
            }
            return null
        }
        if (pinchActive) {
            pinchActive = false
            val start = pinchStartCursor
            pinchStartCursor = null
            if (dragging) {
                dragging = false
                return HandAction.DragEnd(start?.x ?: cursor.x, start?.y ?: cursor.y, cursor.x, cursor.y)
            }
            val held = nowMs - pinchStartedAt
            if (held <= HandAirMath.DRAG_HOLD_MS && nowMs - lastClickAt >= HandAirMath.PINCH_COOLDOWN_MS) {
                lastClickAt = nowMs
                return HandAction.Click(cursor.x, cursor.y)
            }
        }
        return null
    }
}
