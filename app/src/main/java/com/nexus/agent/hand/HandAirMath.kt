package com.nexus.agent.hand

import com.nexus.agent.gaze.ScreenPoint
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 1.0.88 — 공중 손 제스처(에어 마우스) 수학·제스처 인식 모듈 (순수 Kotlin · Android 의존성 없는 단위 테스트 대상).
 *
 *  사용자 요청: "영화처럼 공중에서 막 하면 되는거" · "일단 눈부터 보정하고 손하는것도 따로 토글만들어".
 *
 *  - MediaPipe HandLandmarker 의 21개 손 랜드마크(0=손목, 4=엄지 끝, 8=검지 끝, 12=중지 끝, 16=약지 끝, 20=새끼 끝).
 *  - [HandAirMath.mapNormalized] : 카메라 중앙 작은 범위([SENSOR_MIN]..[SENSOR_MAX] = 0.22..0.78)만 움직여도
 *    화면 전체(0..1)에 닿도록 높은 감도로 매핑한다. 팔을 크게 들 필요 없이 손목만 살짝 움직여도 커서가 화면 끝까지 간다.
 *    전면 카메라는 거울이 아니므로 [mirror] 기본 true 로 좌우를 뒤집어 "손을 오른쪽으로 움직이면 커서도 오른쪽" 이 된다.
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

    /** 카메라 중앙 이 범위만 손이 움직여도 화면 전체(0..1)로 매핑한다 (팔 안 들게 높은 감도) */
    const val SENSOR_MIN = 0.22f
    const val SENSOR_MAX = 0.78f
    const val SENSOR_SPAN = SENSOR_MAX - SENSOR_MIN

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

    /** 엄지(4) + 검지(8) 집기 */
    fun isPinch(points: List<HandPoint>): Boolean =
        dist(points[THUMB_TIP], points[INDEX_TIP]) <= palmSize(points) * PINCH_RATIO

    /** 검지(8) + 중지(12)만 펴고 나머지 두 손가락은 접힌 두 손가락 스크롤 자세 */
    fun isTwoFingerScroll(points: List<HandPoint>): Boolean =
        indexExtended(points) && middleExtended(points) && !ringExtended(points) && !pinkyExtended(points)

    /** 주먹 — 네 손가락이 모두 접혀 있다 */
    fun isFist(points: List<HandPoint>): Boolean =
        !indexExtended(points) && !middleExtended(points) && !ringExtended(points) && !pinkyExtended(points)

    /** 커서를 움직일 손끝: 검지가 펴져 있으면 검지 끝(8), 아니면 손목(0) — 손목만 살짝 움직여도 커서가 따라온다 */
    fun cursorPoint(points: List<HandPoint>): HandPoint =
        if (indexExtended(points)) points[INDEX_TIP] else points[WRIST]

    /**
     * 카메라 정규화 좌표(0..1) → 화면 정규화 좌표(0..1).
     *  - 카메라 중앙 [SENSOR_MIN]..[SENSOR_MAX] (0.22..0.78) 범위만 움직여도 화면 0..1 끝까지 닿는다.
     *  - [mirror] 가 true(기본 · 전면 카메라)면 좌우를 뒤집는다: 손을 사용자 오른쪽 → 화면 오른쪽.
     *  - 범위 밖은 0..1 로 클램프.
     */
    fun mapNormalized(x: Float, y: Float, mirror: Boolean = true): Pair<Float, Float> {
        val mx = if (mirror) 1f - x else x
        val nx = ((mx - SENSOR_MIN) / SENSOR_SPAN).coerceIn(0f, 1f)
        val ny = ((y - SENSOR_MIN) / SENSOR_SPAN).coerceIn(0f, 1f)
        return nx to ny
    }

    fun mapToScreen(p: HandPoint, width: Float, height: Float, mirror: Boolean = true): ScreenPoint {
        val (nx, ny) = mapNormalized(p.x, p.y, mirror)
        return ScreenPoint(nx * width, ny * height)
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
