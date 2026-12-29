package com.nexus.agent.hand

import com.nexus.agent.gaze.ScreenPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 1.0.88 — 공중 손 제스처(에어 마우스) 수학·제스처 인식 모듈 (순수 Kotlin · Android 의존성 없는 단위 테스트 대상).
 * 1.0.89 — 고정 기준점(검지·중지 뿌리 중점) · One Euro Filter · 의도 판단(HandIntentGuard).
 * 1.0.90 — HandTouch v10 이식: 터치패드 상대 이동(HandRelativeMover · 레거시) · 손가락 마디별 히스테리시스 추적 ·
 *          1초 응시 유지 클릭(hover) 완전 제거 · 나만의 손동작 매핑(HandGestureDetector + HandGestureMap).
 * 1.0.91 — **직접 손가락 추적(HandDirectTracker · 절대 매핑)** 으로 전환: 검지 끝(INDEX_TIP=8)이 가리키는 위치 그대로
 *          커서가 따라가고 카메라 유효 박스를 화면 전체에 1:1 매핑 + 항상 화면 안으로 클램프(화면 밖으로 안 나감).
 *          `OneEuroFilter2D`(minCutoff 2.4 · beta 15 · dCutoff 1.2) · 핀치 클릭 직후에만 잠깐 고정(CLICK_FREEZE_MS 100ms) ·
 *          `isTrackingBlocked` 완화(가장자리 0.01..0.99 · 아래 0.98 · 옆 손바닥 0.15 · 코앞 >0.45 · 너무 멂 <0.035) ·
 *          제스처 기준 완화(PINCH_RATIO 0.50/해제 0.62 · EXT_ON 0.48/EXT_OFF 0.28 · CURL_BENT 0.28/CURL_OPEN 0.48 ·
 *          주먹 0.20초 · 손바닥 0.25초 · 세 손가락 0.22초) · 진입 게이트 100ms/3프레임 · 핀치 즉시 클릭(PINCH_MIN_MS 30ms ·
 *          PINCH_MAX_CLICK_MS 1200ms · pinchStartCursor 에서 1회 발사) · `HandIntentGuard` 핀치 잠금 최대 150ms.
 * 1.0.92 — **오탐 차단 + 겹치지 않는 제스처**:
 *          · `OneEuroFilter2D` 를 120fps 보간과 맞춰 튜닝(minCutoff 1.8 · beta 20 · dCutoff 1.0 — 정지 지터는 더 잡고
 *            빠른 이동은 즉각 반응).
 *          · 해부학적 손 구조 검증 `isPlausibleHand`(손바닥 길이 0.045~0.48 · 손바닥 삼각형 비율 · 4손가락 뼈 길이 합
 *            0.35~3.5 × palmLen) + 새 손은 `HandPresenceGate`(연속 3프레임 통과)로만 채택.
 *          · `HandHeadFilter`/`HeadExclusionBox` — FaceLandmarker 얼굴 영역을 위 0.45 · 좌우 0.15 · 아래 0.12 확장한
 *            머리/얼굴 제외 박스에 손이 닿으면(깊이 비율 포함) 즉시 차단.
 *          · 제스처 상호 배타 재설계: PINCH(엄지-검지 + 중지·약지·소지 중 2개 이상 펴짐/분리) · FIST(엄지 포함 모두 굽힘) ·
 *            TWO_FINGER_SCROLL(검지+중지 펴짐 + 약지·소지 굽힘) · OPEN_PALM(네 손가락 모두 펴짐) · INDEX_TAP/THREE_FINGERS 기본 NONE ·
 *            제스처 전환 쿨다운 `GESTURE_SWITCH_COOLDOWN_MS`.
 *
 *  - MediaPipe HandLandmarker 의 21개 손 랜드마크(0=손목, 4=엄지 끝, 5=검지 뿌리, 8=검지 끝, 9=중지 뿌리, 12=중지 끝, ...).
 *  - 1.0.91 부터 커서 추적점은 **검지 끝(INDEX_TIP=8)** 이며, 카메라에서 손가락이 가리키는 위치를 화면에 1:1 절대 매핑한다.
 *  - 1.0.90 의 상대 이동(터치패드) [HandRelativeMover] 와 고정 기준점 `cursorPoint`(MCP 중점)는 레거시·단위 테스트 호환용으로 남겨 둔다.
 */
data class HandPoint(val x: Float, val y: Float, val z: Float = 0f)

/** 공중 손 제스처가 만들어 내는 동작 */
sealed interface HandAction {
    /** 클릭 */
    data class Click(val x: Float, val y: Float) : HandAction
    /** 더블 클릭 (INDEX_TAP 기본 매핑) */
    data class DoubleClick(val x: Float, val y: Float) : HandAction
    /** 길게 눌러 드래그 시작점 */
    data class DragStart(val x: Float, val y: Float) : HandAction
    /** 드래그를 놓음 → 시작점에서 끝점까지 끄는 제스처 */
    data class DragEnd(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : HandAction
    /** 길게 누르기 드래그 (DRAG 액션으로 매핑된 한 번짜리 제스처) */
    data class LongPress(val x: Float, val y: Float) : HandAction
    /** 두 손가락 스크롤: 방향 +1 = 아래로(다음 내용), -1 = 위로 */
    data class Scroll(val direction: Int) : HandAction
    /** 1.0.94 — 노트북 터치패드식 거리 비례 연속 스크롤: dyPx > 0 = 아래로(다음 내용), < 0 = 위로 */
    data class ScrollDelta(val x: Float, val y: Float, val dyPx: Float) : HandAction
    /** 뒤로가기 */
    object Back : HandAction
    /** 홈 화면 */
    object Home : HandAction
    /** 녹스 음성 부르기 */
    object WakeNox : HandAction
}

object HandAirMath {
    // MediaPipe HandLandmarker 21개 랜드마크 번호
    const val WRIST = 0
    const val THUMB_CMC = 1
    const val THUMB_MCP = 2
    const val THUMB_IP = 3
    const val THUMB_TIP = 4
    const val INDEX_MCP = 5
    const val INDEX_PIP = 6
    const val INDEX_DIP = 7
    const val INDEX_TIP = 8
    const val MIDDLE_MCP = 9
    const val MIDDLE_PIP = 10
    const val MIDDLE_DIP = 11
    const val MIDDLE_TIP = 12
    const val RING_MCP = 13
    const val RING_PIP = 14
    const val RING_DIP = 15
    const val RING_TIP = 16
    const val PINKY_MCP = 17
    const val PINKY_PIP = 18
    const val PINKY_DIP = 19
    const val PINKY_TIP = 20
    const val LANDMARK_COUNT = 21

    // ── 1.0.90 — HandTouch v10 상대 이동(터치패드) 상수 ──
    // ── 1.0.91 — 직접 손가락 추적(절대 매핑) 상수 ──
    /** 직접 추적 기준 박스 — 감도 1.0 일 때 카메라 [0.15..0.85] 가 화면 전체에 1:1 대응 */
    const val DIRECT_BOX_MIN = 0.15f
    const val DIRECT_BOX_MAX = 0.85f
    /** 감도 1.0 기준 유효 박스 반폭 — 감도가 올라가면 박스가 좁아져 손을 조금만 움직여도 화면 끝까지 닿는다 */
    const val DIRECT_REF_HALF = 0.35f
    /** 유효 박스 반폭 범위 — 감도 3.0 → 0.15, 감도 0.5 → 0.70 */
    const val DIRECT_MIN_HALF = 0.15f
    const val DIRECT_MAX_HALF = 0.70f
    /** 화면 가장자리 여백(px) — 커서는 항상 [24..w-24] × [24..h-24] 안에 머문다 */
    const val DIRECT_EDGE_MARGIN_PX = 24f
    /**
     * 직접 손가락 추적용 One Euro Filter (정규화 0..1 좌표) — 1.0.92 120fps 보간과 맞춘 튜닝.
     * 정지 상태의 미세 떨림은 더 세게 잡고(minCutoff 2.4 → 1.8) 빠르게 움직일 때는 더 즉각 반응한다(beta 15 → 20).
     */
    const val DIRECT_MIN_CUTOFF = 1.8f
    const val DIRECT_BETA = 20f
    const val DIRECT_D_CUTOFF = 1.0f

    // ── 1.0.92 — 해부학적 손 구조 검증(isPlausibleHand) 상수 ──
    /** 손바닥 길이(손목 0 ~ 중지 뿌리 9) 유효 범위 (3D · 미터/정규화 좌표) */
    const val PLAUSIBLE_PALM_MIN = 0.045f
    const val PLAUSIBLE_PALM_MAX = 0.48f
    /** 손바닥 삼각형(손목·검지MCP·소지MCP) 가로 폭 / 손바닥 길이 비율 범위 */
    const val PLAUSIBLE_PALM_WIDTH_MIN = 0.30f
    const val PLAUSIBLE_PALM_WIDTH_MAX = 1.30f
    /** 손목~검지MCP · 손목~소지MCP 변 길이 / 손바닥 길이 최소 비율 */
    const val PLAUSIBLE_PALM_SIDE_MIN = 0.45f
    /** 손가락 뼈대 길이 합(뿌리→중간→끝마디→손끝) / 손바닥 길이 비율 범위 */
    const val PLAUSIBLE_FINGER_BONE_MIN = 0.35f
    const val PLAUSIBLE_FINGER_BONE_MAX = 3.5f
    /** 1.0.94 — worldLandmarks(미터 단위 3D) 손바닥 길이(손목 0 ~ 중지 뿌리 9) 실제 사람 손 범위 4cm~22cm */
    const val PLAUSIBLE_PALM_3D_MIN = 0.04f
    const val PLAUSIBLE_PALM_3D_MAX = 0.22f
    /** 1.0.94 — 3D 손바닥 가로 폭 / 손바닥 길이 비율 범위 (3D) */
    const val PLAUSIBLE_PALM_3D_WIDTH_MIN = 0.30f
    const val PLAUSIBLE_PALM_3D_WIDTH_MAX = 1.35f
    /** 1.0.94 — 3D 손가락 뼈대 길이 합 / 손바닥 길이 비율 범위 (3D) */
    const val PLAUSIBLE_3D_FINGER_BONE_MIN = 0.40f
    const val PLAUSIBLE_3D_FINGER_BONE_MAX = 3.3f
    /** 1.0.94 — 21개 관절 최대 pairwise 거리 / 손바닥 길이 범위 (관절 간 분산 · 너무 뭉치거나 펑퍼짐하면 오탐) */
    const val PLAUSIBLE_SPREAD_MIN = 0.50f
    const val PLAUSIBLE_SPREAD_MAX = 4.60f
    /** 1.0.94 — 가장 가까운 두 관절 사이 거리 / 손바닥 길이 최소값 (관절이 한 점에 뭉개진 오탐 차단 · 엄지+검지 집기처럼 정상적으로 붙은 관절은 통과) */
    const val PLAUSIBLE_MIN_JOINT_GAP = 0.012f
    /** 1.0.94 — 자기교차 검증: 손목~중지MCP 축과 검지/소지 MCP 방향의 최소 코사인 (같은 쪽에 몰리면 손이 아니다) */
    const val PLAUSIBLE_AXIS_COS_MIN = 0.30f
    /** 1.0.94 — allJointsCollapsed: 21개 관절 최대 분산 / 손바닥 길이가 이 값 미만이면 완전히 찌그러진 것 */
    const val COLLAPSED_SPREAD_RATIO = 0.60f
    /** 1.0.94 — allJointsCollapsed: 네 손가락 끝이 손바닥 안에서 이 비율보다 좁게 겹치면 비현실적 */
    const val COLLAPSED_TIP_SPREAD_RATIO = 0.06f
    /** 1.0.94 — allJointsCollapsed: 손끝이 손바닥 중심에서 이 비율 × 손바닥 길이 안에 있으면 "손바닥 안쪽" */
    const val COLLAPSED_TIP_INSIDE_RATIO = 0.90f

    // ── 1.0.92 — 겹치지 않는 제스처 구분 상수 ──
    /** 집기(PINCH)에서 중지·약지·소지가 "손바닥과 분리" 되었다고 보는 손끝 거리 비율 (중지뿌리 기준) */
    const val PINCH_SEPARATED_RATIO = 0.72f
    /** 집기(PINCH)로 인정하려면 중지·약지·소지 중 최소 이만큼은 펴졌거나 분리돼 있어야 주먹과 구분된다 */
    const val PINCH_OTHER_MIN = 2

    /** 한 프레임 최대 이동량 (px) — 1.0.90 상대 이동(터치패드) 레거시 상수 */
    const val MAX_STEP = 85f
    /** 미세 떨림 데드존 (정규화 좌표 0.0012) */
    const val DEADZONE = 0.0012f
    /** 천천히 움직일 때 이동 배율 (× 감도) */
    const val GAIN_SLOW = 2.5f
    /** 빠르게 움직일 때 이동 배율 (× 감도) — 천천히 2.5배, 빠르게 11.5배 */
    const val GAIN_FAST = 9.0f
    /** 속도 정규화 기준 (정규화 좌표/초) */
    const val SPEED_REF = 0.35f
    /** 정규화 좌표용 One Euro Filter 기본값 (HandTouch v10 CamService.OneEuro 와 동일) */
    const val NORM_MIN_CUTOFF = 1.8f
    const val NORM_BETA = 12f
    const val NORM_D_CUTOFF = 1.2f
    /** 1.0.91 — 클릭(핀치 즉시 발사) 직후 커서를 잠깐 고정하는 시간 (200ms → 100ms: 클릭 직후에만 짧게) */
    const val CLICK_FREEZE_MS = 100L

    // ── 1.0.90 — 커서 숨김 · 얼굴 만지기/턱 괴기 필터 ──
    /** 손이 이 시간(0.5초) 넘게 안 보이면 커서를 화면에서 숨긴다 (300ms 끊김 유예와 별개) */
    const val HIDE_CURSOR_AFTER_MS = 500L
    /** 손이 카메라 코앞(얼굴 만지기) — 손바닥 크기가 이보다 크면 보류 (1.0.91: 0.42 → 0.45, 진짜 코앞만) */
    const val HAND_NEAR_PALM_MAX = 0.45f
    /** 손이 너무 멀리 — 손바닥 크기가 이보다 작으면 보류 (1.0.91: 0.045 → 0.035, 먼 노이즈만) */
    const val HAND_FAR_PALM_MIN = 0.035f
    /** 카메라 맨 아래(턱 괴기) — 손목/손바닥 중심 y 가 이보다 아래면 보류 (1.0.91: 0.90 → 0.98) */
    const val EDGE_BOTTOM_Y = 0.98f
    /** 카메라 좌우 가장자리 (1.0.91: 0.06/0.94 → 0.01/0.99 — 화면 끝 버튼을 누를 때 차단되지 않는다) */
    const val EDGE_X_MIN = 0.01f
    const val EDGE_X_MAX = 0.99f
    /** 손바닥이 완전히 옆으로 돌아갔을 때(중지 뿌리–손목 투영 거리가 찌그러짐) 최소 비율 (1.0.91: 0.35 → 0.15) */
    const val PALM_PROJECTION_MIN = 0.15f
    /** 2D 합성 손일 때 손가락 뿌리 가로 폭 / 손바닥 세로 길이 최소 비율 */
    const val SIDE_PALM_MIN_RATIO = 0.12f
    /** 주먹 판정 접힘 비율 상한 (HandTouch v10 fold < 1.05) */
    const val FIST_FOLD_MAX = 1.05f

    /** 1.0.89 — 손 자동 중심 보정 상수 (레거시 수학 테스트 유지 · 1.0.90 서비스는 상대 이동이라 쓰지 않는다) */
    const val AUTO_CENTER_FRAMES = 10
    const val AUTO_CENTER_RANGE = 0.20f

    /** 엄지 끝–검지 끝 거리가 손바닥 크기(손목→중지 뿌리)의 이 비율 이하면 집기 (1.0.91: 0.42 → 0.50) */
    const val PINCH_RATIO = 0.50f
    /** 집기 해제 히스테리시스 — 이 비율을 넘어서야 집기를 푼다 (1.0.91: 0.62) */
    const val PINCH_RELEASE_RATIO = 0.62f
    /** 1.0.91 — 주먹과 집기 구분: 집기는 검지 끝이 손바닥 안에 감추이지 않고 밖으로 나와 있어야 한다 (손목→검지끝 / 손바닥 크기 ≥ 이 값) */
    const val PINCH_INDEX_OUT_MIN = 1.0f
    /** 핀치 클릭 최소 유지 시간 (1.0.91: 60ms → 30ms — 집은 채 유지하면 즉시 발사) */
    const val PINCH_MIN_MS = 30L
    /** 핀치 클릭 최대 유지 시간 (1.0.91: 600ms → 1,200ms — 천천히 집었다 떼도 클릭이 씹히지 않는다) */
    const val PINCH_MAX_CLICK_MS = 1200L
    /** 클릭 쿨다운 (0.45초) */
    const val PINCH_COOLDOWN_MS = 450L
    /** 집고 이 시간 넘게 유지 + [DRAG_MOVE_PX] 이상 이동하면 드래그 */
    const val DRAG_HOLD_MS = 350L
    const val DRAG_MOVE_PX = 24f
    /** 주먹을 이만큼 유지했다가 펴면 뒤로가기 (1.0.91: 350ms → 200ms) */
    const val FIST_HOLD_MS = 200L
    const val BACK_COOLDOWN_MS = 700L
    /** 두 손가락 스크롤이 한 번 발생하는 세로 이동량 (카메라 정규화 좌표 · 1.0.91: 0.06 → 0.045 — 더 매끄럽게) */
    const val SCROLL_STEP = 0.045f
    /** 손가락이 펴졌는지 판정: 끝이 손목에서 PIP 관절보다 이 배수 이상 멀면 편 것 */
    const val EXTEND_RATIO = 1.08f

    fun isUsable(points: List<HandPoint>?): Boolean {
        if (points == null || points.size < LANDMARK_COUNT) return false
        for (i in 0 until LANDMARK_COUNT) {
            val p = points[i]
            if (!p.x.isFinite() || !p.y.isFinite() || !p.z.isFinite()) return false
        }
        return true
    }

    /** 한 손가락 뼈대 길이 합 (MCP→PIP + PIP→DIP + DIP→TIP · 3D) */
    fun fingerBoneLength(points: List<HandPoint>, finger: Finger): Float =
        dist3(points[finger.mcp], points[finger.pip]) +
            dist3(points[finger.pip], points[finger.dip]) +
            dist3(points[finger.dip], points[finger.tip])

    /**
     * 1.0.92 — 해부학적 손 구조 검증. 손이 아닌 물체(얼굴·벽·이불·옷 등)를 MediaPipe 가 손으로 잘못 잡은 것을 걸러낸다.
     *  ① 손바닥 길이(손목 0 ~ 중지 뿌리 9 · 3D)가 `PLAUSIBLE_PALM_MIN(0.045) .. PLAUSIBLE_PALM_MAX(0.48)` 안
     *  ② 손목·검지MCP·소지MCP 삼각형이 찌그러지지 않음 — 가로 폭(검지MCP~소지MCP) / 손바닥 길이 비율
     *     `0.30 .. 1.30`, 두 변(손목~검지MCP · 손목~소지MCP) / 손바닥 길이 ≥ 0.45
     *  ③ 검지·중지·약지·소지의 뼈대 합이 각각 `palmLen × 0.35` 이상, `palmLen × 3.5` 이하
     */
    fun isPlausibleHand(points: List<HandPoint>?): Boolean {
        if (!isUsable(points)) return false
        val pts = points!!
        val wrist = pts[WRIST]
        val palmLen = dist3(wrist, pts[MIDDLE_MCP])
        if (palmLen < PLAUSIBLE_PALM_MIN || palmLen > PLAUSIBLE_PALM_MAX) return false
        val width = dist3(pts[INDEX_MCP], pts[PINKY_MCP])
        val widthRatio = width / palmLen
        if (widthRatio < PLAUSIBLE_PALM_WIDTH_MIN || widthRatio > PLAUSIBLE_PALM_WIDTH_MAX) return false
        val sideIndex = dist3(wrist, pts[INDEX_MCP]) / palmLen
        val sidePinky = dist3(wrist, pts[PINKY_MCP]) / palmLen
        if (sideIndex < PLAUSIBLE_PALM_SIDE_MIN || sidePinky < PLAUSIBLE_PALM_SIDE_MIN) return false
        for (f in listOf(Finger.INDEX, Finger.MIDDLE, Finger.RING, Finger.PINKY)) {
            val bone = fingerBoneLength(pts, f)
            val ratio = bone / palmLen
            if (ratio < PLAUSIBLE_FINGER_BONE_MIN || ratio > PLAUSIBLE_FINGER_BONE_MAX) return false
        }
        // 1.0.94 — 관절 간 최소/최대 분산: 21개 관절이 한 점에 뭉개지거나 비현실적으로 펑퍼짐한 오탐 차단
        var maxPair = 0f
        var minPair = Float.MAX_VALUE
        for (i in 0 until LANDMARK_COUNT) {
            for (j in i + 1 until LANDMARK_COUNT) {
                val d = dist3(pts[i], pts[j])
                if (d > maxPair) maxPair = d
                if (d < minPair) minPair = d
            }
        }
        if (maxPair / palmLen < PLAUSIBLE_SPREAD_MIN || maxPair / palmLen > PLAUSIBLE_SPREAD_MAX) return false
        if (minPair / palmLen < PLAUSIBLE_MIN_JOINT_GAP) return false
        // 1.0.94 — 자기교차: 손목~중지MCP 축과 검지·소지 MCP 방향이 일관되지 않으면(같은 쪽으로 꺾임) 오탐
        val vx = pts[MIDDLE_MCP].x - wrist.x
        val vy = pts[MIDDLE_MCP].y - wrist.y
        val ix = pts[INDEX_MCP].x - wrist.x
        val iy = pts[INDEX_MCP].y - wrist.y
        val px = pts[PINKY_MCP].x - wrist.x
        val py = pts[PINKY_MCP].y - wrist.y
        val vLen = hypot(vx, vy)
        val iLen = hypot(ix, iy)
        val pLen = hypot(px, py)
        if (vLen <= 1e-5f || iLen <= 1e-5f || pLen <= 1e-5f) return false
        val cosIndex = (vx * ix + vy * iy) / (vLen * iLen)
        val cosPinky = (vx * px + vy * py) / (vLen * pLen)
        if (cosIndex < PLAUSIBLE_AXIS_COS_MIN || cosPinky < PLAUSIBLE_AXIS_COS_MIN) return false
        val crossIndex = vx * iy - vy * ix
        val crossPinky = vx * py - vy * px
        if (crossIndex * crossPinky > 0f) return false
        return true
    }

    /**
     * 1.0.94 — worldLandmarks(미터 단위 3D) 기반 해부학적 손 검증.
     * 2D [isPlausibleHand] 를 먼저 통과한 손에 대해:
     *  ① 3D 손바닥 길이(손목 0 ~ 중지 뿌리 9)가 실제 사람 손 크기 `0.04m..0.22m`
     *  ② 3D 손바닥 가로 폭 / 손바닥 길이 `0.30..1.35`, 손목~검지MCP · 손목~소지MCP 변 ≥ 0.45×손바닥
     *  ③ 4손가락 3D 뼈대 길이 합 / 손바닥 길이 `0.40..3.3`
     *  ④ 21개 관절 최대/최소 분산과 자기교차(손목~중지MCP 축 vs 검지·소지 MCP 방향) — 2D 와 3D 모두 검사
     *  배경·이불·얼굴은 3D 길이/비율이 실제 손 범위에서 벗어나는 오탐이 많아 이 검증으로 걸러진다.
     */
    fun isPlausibleHand3D(points: List<HandPoint>?, world: List<Vec3>?): Boolean {
        if (!isPlausibleHand(points)) return false
        if (world == null || world.size < LANDMARK_COUNT) return false
        for (p in world) if (!p.x.isFinite() || !p.y.isFinite() || !p.z.isFinite()) return false
        val wrist = world[WRIST]
        val middle = world[MIDDLE_MCP]
        val palm = (middle - wrist).length()
        if (palm < PLAUSIBLE_PALM_3D_MIN || palm > PLAUSIBLE_PALM_3D_MAX) return false
        val width = (world[PINKY_MCP] - world[INDEX_MCP]).length()
        val widthRatio = width / palm
        if (widthRatio < PLAUSIBLE_PALM_3D_WIDTH_MIN || widthRatio > PLAUSIBLE_PALM_3D_WIDTH_MAX) return false
        val sideIndex = (world[INDEX_MCP] - wrist).length() / palm
        val sidePinky = (world[PINKY_MCP] - wrist).length() / palm
        if (sideIndex < PLAUSIBLE_PALM_SIDE_MIN || sidePinky < PLAUSIBLE_PALM_SIDE_MIN) return false
        for (f in listOf(Finger.INDEX, Finger.MIDDLE, Finger.RING, Finger.PINKY)) {
            val bone = (world[f.pip] - world[f.mcp]).length() +
                (world[f.dip] - world[f.pip]).length() +
                (world[f.tip] - world[f.dip]).length()
            val ratio = bone / palm
            if (ratio < PLAUSIBLE_3D_FINGER_BONE_MIN || ratio > PLAUSIBLE_3D_FINGER_BONE_MAX) return false
        }
        var maxPair = 0f
        var minPair = Float.MAX_VALUE
        for (i in 0 until LANDMARK_COUNT) {
            for (j in i + 1 until LANDMARK_COUNT) {
                val d = (world[i] - world[j]).length()
                if (d > maxPair) maxPair = d
                if (d < minPair) minPair = d
            }
        }
        if (maxPair / palm < PLAUSIBLE_SPREAD_MIN || maxPair / palm > PLAUSIBLE_SPREAD_MAX) return false
        if (minPair / palm < PLAUSIBLE_MIN_JOINT_GAP) return false
        val axis = middle - wrist
        val idx = world[INDEX_MCP] - wrist
        val pnk = world[PINKY_MCP] - wrist
        val axisLen = axis.length()
        if (axisLen <= 1e-5f) return false
        val cosIndex = axis.dot(idx) / (axisLen * idx.length().coerceAtLeast(1e-6f))
        val cosPinky = axis.dot(pnk) / (axisLen * pnk.length().coerceAtLeast(1e-6f))
        if (cosIndex < PLAUSIBLE_AXIS_COS_MIN || cosPinky < PLAUSIBLE_AXIS_COS_MIN) return false
        if (axis.cross(idx).dot(axis.cross(pnk)) > 0f) return false
        return true
    }

    /**
     * 1.0.94 — 21개 관절이 완전히 비현실적으로 찌그러졌거나 네 손가락 끝이 손바닥 안쪽에서
     * 서로 겹쳐 있는지 — 새 손을 4프레임 게이트에서 즉시 기각하는 용도.
     *  - 최대 관절 간 거리 / 손바닥 길이 < [COLLAPSED_SPREAD_RATIO](0.60) → 모든 관절이 한 점에 뭉개짐
     *  - 네 손끝이 손바닥 중심 [COLLAPSED_TIP_INSIDE_RATIO](0.90)×손바닥 안에 있으면서 손끝끼리 퍼짐이
     *    [COLLAPSED_TIP_SPREAD_RATIO](0.06)×손바닥 미만 → 손가락 끝이 손바닥 안에 말도 안 되게 겹침
     * 정상 주먹·집기 자세는 손끝 퍼짐이 1×손바닥 이상 남으므로 걸리지 않는다.
     */
    fun allJointsCollapsed(points: List<HandPoint>?): Boolean {
        if (!isUsable(points)) return true
        val pts = points!!
        val palmLen = dist3(pts[WRIST], pts[MIDDLE_MCP])
        if (palmLen < 1e-4f) return true
        var maxPair = 0f
        for (i in 0 until LANDMARK_COUNT) {
            for (j in i + 1 until LANDMARK_COUNT) {
                val d = dist3(pts[i], pts[j])
                if (d > maxPair) maxPair = d
            }
        }
        if (maxPair / palmLen < COLLAPSED_SPREAD_RATIO) return true
        val tips = intArrayOf(INDEX_TIP, MIDDLE_TIP, RING_TIP, PINKY_TIP)
        var tipSpread = 0f
        for (a in tips.indices) {
            for (b in a + 1 until tips.size) {
                val d = dist3(pts[tips[a]], pts[tips[b]])
                if (d > tipSpread) tipSpread = d
            }
        }
        val center = cursorPoint(pts)
        val allInside = tips.all { dist3(pts[it], center) < palmLen * COLLAPSED_TIP_INSIDE_RATIO }
        if (allInside && tipSpread / palmLen < COLLAPSED_TIP_SPREAD_RATIO) return true
        return false
    }

    /** 손가락 끝이 손바닥 중심(중지 뿌리 9)에서 손바닥 길이의 [ratio] 배 이상 떨어져 있으면 손바닥과 분리된 것 */
    fun fingerSeparatedFromPalm(points: List<HandPoint>, finger: Finger, ratio: Float = PINCH_SEPARATED_RATIO): Boolean =
        dist(points[finger.tip], points[MIDDLE_MCP]) / palmSize(points) >= ratio

    fun dist(a: HandPoint, b: HandPoint): Float = hypot(a.x - b.x, a.y - b.y)

    fun dist3(a: HandPoint, b: HandPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** 손 크기 기준값 — 손목(0)에서 중지 뿌리(9)까지 (2D 정규화 거리) */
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

    /** 손끝이 손바닥(중지 뿌리 9)에서 얼마나 가까운지 — 주먹 접힘 비율 (HandTouch v10: < 1.05) */
    fun foldRatio(points: List<HandPoint>): Float {
        val size = palmSize(points)
        val sum = dist(points[MIDDLE_MCP], points[INDEX_TIP]) +
            dist(points[MIDDLE_MCP], points[MIDDLE_TIP]) +
            dist(points[MIDDLE_MCP], points[RING_TIP]) +
            dist(points[MIDDLE_MCP], points[PINKY_TIP])
        return sum / 4f / size
    }

    /**
     * 1.0.90 — 관절의 곧은 정도(코사인). 1에 가까울수록 곧게 폄, 0 근처면 직각, 음수면 접음.
     * a→b→c 순서의 두 뼈 벡터 (b-a)·(c-b) / (|b-a|·|c-b|). z 가 있으면 3D 로 계산해 손을 돌려도 정확하다.
     */
    fun cosAngle(a: HandPoint, b: HandPoint, c: HandPoint): Float {
        val v1x = b.x - a.x; val v1y = b.y - a.y; val v1z = b.z - a.z
        val v2x = c.x - b.x; val v2y = c.y - b.y; val v2z = c.z - b.z
        val dot = v1x * v2x + v1y * v2y + v1z * v2z
        val n1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
        val n2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)
        return dot / (n1 * n2).coerceAtLeast(1e-6f)
    }

    /** HandTouch v10 `straight(tip)`: 손가락이 곧은 정도 — MCP→PIP 와 PIP→TIP 사이 코사인 */
    fun fingerStraight(points: List<HandPoint>, finger: Finger): Float =
        cosAngle(points[finger.mcp], points[finger.pip], points[finger.tip])

    /**
     * 1.0.90 — 손가락 4개 마디(MCP·PIP·DIP·TIP)의 펴짐/굽힘 정도 (각각 0f=완전 굽힘 ~ 1f=완전 펴짐).
     *  - MCP: 손목→뿌리 와 뿌리→PIP 각도, PIP: 뿌리→PIP 와 PIP→DIP, DIP: PIP→DIP 와 DIP→TIP.
     *  - TIP: 손목에서 손끝까지 직선 거리 / 뼈 길이 합 (곧게 펴면 1, 접히면 작아진다).
     * 각도는 `(cos + 1) / 2` 로 0..1 정규화한다.
     */
    fun fingerJointValues(points: List<HandPoint>, finger: Finger): FloatArray {
        val wrist = points[WRIST]
        val mcp = points[finger.mcp]
        val pip = points[finger.pip]
        val dip = points[finger.dip]
        val tip = points[finger.tip]
        val mcpV = ((cosAngle(wrist, mcp, pip) + 1f) * 0.5f).coerceIn(0f, 1f)
        val pipV = ((cosAngle(mcp, pip, dip) + 1f) * 0.5f).coerceIn(0f, 1f)
        val dipV = ((cosAngle(pip, dip, tip) + 1f) * 0.5f).coerceIn(0f, 1f)
        val chain = dist(wrist, mcp) + dist(mcp, pip) + dist(pip, dip) + dist(dip, tip)
        val tipV = if (chain <= 1e-5f) 0f else (dist(wrist, tip) / chain).coerceIn(0f, 1f)
        return floatArrayOf(mcpV, pipV, dipV, tipV)
    }

    /**
     * 1.0.91 — 얼굴 만지기 · 턱 괴기 · 스치는 손 차단 필터 (과도한 차단 완화판).
     *  - `palmSize` 가 진짜 코앞(> 0.45) 이거나 너무 먼 노이즈(< 0.035)
     *  - 손목/손바닥 중심이 카메라 맨 아래(y > 0.98 — 턱 괴기) 또는 극단적인 가장자리(x < 0.01 · x > 0.99)
     *  - 손바닥이 완전히 옆으로 돌아갔거나(2D/3D 투영 비율 < 0.15 — 살짝 기울인 손은 통과)
     *  - 주먹과 핀치가 비정상적으로 겹칠 때(접힘 비율은 주먹인데 검지가 중간 각도인데도 핀치)
     * 이면 true — 서비스는 이 프레임의 커서 이동·제스처 발동을 모두 보류한다.
     * 1.0.90 에서는 가장자리 x 0.06/0.94 · 아래 0.90 · 옆 손바닥 0.35 · 코앞 0.42 때문에 화면 끝 버튼을 누르거나
     * 손을 살짝 기울여도 차단되어 모션이 전부 끊겼다 → 1.0.91 에서 진짜 얼굴 만지기/먼 노이즈만 남기고 대폭 완화했다.
     */
    fun isPalmTooNearOrFar(points: List<HandPoint>): Boolean {
        val s = palmSize(points)
        return s > HAND_NEAR_PALM_MAX || s < HAND_FAR_PALM_MIN
    }

    fun isAtCameraEdge(points: List<HandPoint>): Boolean {
        fun edge(p: HandPoint) = p.y > EDGE_BOTTOM_Y || p.x < EDGE_X_MIN || p.x > EDGE_X_MAX
        val wrist = points[WRIST]
        val palm = cursorPoint(points)
        return edge(wrist) || edge(palm)
    }

    fun isPalmSideOn(points: List<HandPoint>): Boolean {
        val wrist = points[WRIST]
        val mcp = points[MIDDLE_MCP]
        val dx = mcp.x - wrist.x
        val dy = mcp.y - wrist.y
        val dz = mcp.z - wrist.z
        val d3 = sqrt(dx * dx + dy * dy + dz * dz)
        val d2 = hypot(dx, dy)
        if (d3 <= 1e-4f) return true
        // 실제 카메라 랜드마크(z 존재): 2D 투영 / 3D 거리 비율이 0.35 미만이면 손바닥이 옆으로 꺾임
        if (abs(dz) > 1e-3f) return (d2 / d3) < PALM_PROJECTION_MIN
        // 2D 합성 손: 손가락 뿌리(5·9·13·17) 가로 폭 / 손바닥 세로 길이
        val xs = listOf(points[INDEX_MCP].x, points[MIDDLE_MCP].x, points[RING_MCP].x, points[PINKY_MCP].x)
        val width = (xs.max() - xs.min())
        return (width / d2.coerceAtLeast(1e-4f)) < SIDE_PALM_MIN_RATIO
    }

    fun isAmbiguousFistPinch(points: List<HandPoint>): Boolean {
        val fold = foldRatio(points)
        val fistLike = !indexExtended(points) && !middleExtended(points) && !ringExtended(points) &&
            !pinkyExtended(points) && fold < FIST_FOLD_MAX
        if (!fistLike || !isPinch(points)) return false
        // 접힘 비율은 주먹인데 검지가 "애매하게" 굽혀진 중간 각도면 주먹·핀치가 겹친 비정상 자세
        val s = fingerStraight(points, Finger.INDEX)
        return s >= HandFingerTracker.CURL_BENT && s <= HandFingerTracker.EXT_ON
    }

    fun isTrackingBlocked(points: List<HandPoint>?): Boolean {
        if (!isUsable(points)) return false
        val pts = points!!
        return isPalmTooNearOrFar(pts) || isAtCameraEdge(pts) || isPalmSideOn(pts) || isAmbiguousFistPinch(pts)
    }

    /**
     * 커서 기준점: 항상 **검지 뿌리(INDEX_MCP=5)와 중지 뿌리(MIDDLE_MCP=9)의 중점**.
     * 손가락을 폈다 접었다 하거나 집어도 손바닥 상단 뿌리는 거의 움직이지 않는다.
     */
    fun cursorPoint(points: List<HandPoint>): HandPoint {
        val a = points[INDEX_MCP]
        val b = points[MIDDLE_MCP]
        return HandPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
    }
}

/**
 * 1.0.92 — 머리/얼굴 제외 박스 (정규화 카메라 좌표).
 * FaceLandmarker 얼굴 윤곽(minX..maxX · minY..maxY)을 위 `TOP_EXPAND` 0.45 · 좌우 `SIDE_EXPAND` 0.15 ·
 * 아래(턱/목) `BOTTOM_EXPAND` 0.12 만큼 확장한 영역. 이 안에 주요 손 랜드마크가 들어오고 깊이 조건을 만족하면
 * 머리·얼굴을 만지는 손으로 보고 즉시 차단한다.
 */
data class HeadExclusionBox(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    /** 확장 전 얼굴 높이(정규화 y) — 손 깊이(얼굴 대비 손바닥 크기) 비율 판정용 */
    val faceHeight: Float,
    /** 확장 전 얼굴 너비(정규화 x) */
    val faceWidth: Float,
) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    fun contains(x: Float, y: Float): Boolean = x in minX..maxX && y in minY..maxY
}

object HandHeadFilter {
    /** 얼굴 위쪽(이마/머리카락) 확장 — 얼굴 높이의 45% */
    const val TOP_EXPAND = 0.45f
    /** 얼굴 좌우 확장 — 얼굴 너비의 15% */
    const val SIDE_EXPAND = 0.15f
    /** 얼굴 아래(턱/목) 확장 — 얼굴 높이의 12% */
    const val BOTTOM_EXPAND = 0.12f
    /** 얼굴 좌표 캐시(lastHeadBox) 유효 시간 */
    const val CACHE_TTL_MS = 1500L
    /** 얼굴 좌표 갱신 주기 — 5~6프레임마다 1번 (약 250~300ms 간격) */
    const val FACE_UPDATE_EVERY_FRAMES = 5
    const val FACE_UPDATE_INTERVAL_MS = 250L
    /** 손이 얼굴을 만지는지 보는 주요 랜드마크 — 검지 끝 8 · 엄지 끝 4 · 손목 0 · 중지 뿌리 9 */
    val KEY_LANDMARKS: IntArray = intArrayOf(
        HandAirMath.INDEX_TIP, HandAirMath.THUMB_TIP, HandAirMath.WRIST, HandAirMath.MIDDLE_MCP,
    )
    /** 손바닥 3D 길이 / 얼굴 높이 비율 — 이 범위가 얼굴과 같은 깊이대(접촉)다. 이보다 크면 손이 카메라 쪽으로 더 가깝다 */
    const val TOUCH_DEPTH_MIN = 0.25f
    const val TOUCH_DEPTH_MAX = 1.10f

    /** 얼굴 윤곽을 머리/이마·턱/목까지 확장한 제외 박스를 만든다 */
    fun headExclusionBox(faceMinX: Float, faceMinY: Float, faceMaxX: Float, faceMaxY: Float): HeadExclusionBox {
        val w = (faceMaxX - faceMinX).coerceAtLeast(1e-4f)
        val h = (faceMaxY - faceMinY).coerceAtLeast(1e-4f)
        return HeadExclusionBox(
            minX = faceMinX - w * SIDE_EXPAND,
            minY = faceMinY - h * TOP_EXPAND,
            maxX = faceMaxX + w * SIDE_EXPAND,
            maxY = faceMaxY + h * BOTTOM_EXPAND,
            faceHeight = h,
            faceWidth = w,
        )
    }

    /** 캐시한 얼굴 박스가 아직 유효한지 (1500ms) */
    fun isFresh(nowMs: Long, lastBoxAt: Long): Boolean = lastBoxAt > 0L && nowMs - lastBoxAt <= CACHE_TTL_MS

    /** 이번 카메라 프레임에 얼굴 좌표를 갱신할 차례인지 — 5~6프레임마다(250ms 간격) 1번 */
    fun shouldUpdateFace(frameIndex: Int, nowMs: Long, lastFaceAt: Long): Boolean {
        if (frameIndex % FACE_UPDATE_EVERY_FRAMES != 0) return false
        return lastFaceAt <= 0L || nowMs - lastFaceAt >= FACE_UPDATE_INTERVAL_MS
    }

    /**
     * 1.0.92 — 손이 머리/얼굴에 닿았는지.
     *  ① 주요 랜드마크(검지 끝 8 · 엄지 끝 4 · 손목 0 · 중지 뿌리 9) 중 하나라도 [box] 안에 들어 있고
     *  ② 깊이 조건 — 얼굴 높이 대비 손바닥 3D 길이 비율이 `TOUCH_DEPTH_MIN..TOUCH_DEPTH_MAX` 안(얼굴과 같은 깊이대)이면
     *     머리·얼굴을 만지는 손으로 본다. 이 비율보다 크면 손이 얼굴보다 카메라 쪽으로 훨씬 가까운 공중 제스처 손,
     *     작으면 얼굴보다 멀리 있는 손으로 보고 차단하지 않는다.
     *  얼굴이 카메라에 안 잡혔으면 box 가 null → 항상 false (손만 비추면 정상 인식).
     */
    fun isHandTouchingHead(points: List<HandPoint>?, box: HeadExclusionBox?): Boolean {
        if (box == null || points == null || points.size < HandAirMath.LANDMARK_COUNT) return false
        val inside = KEY_LANDMARKS.count { k -> box.contains(points[k].x, points[k].y) }
        if (inside < 1) return false
        val palm3 = HandAirMath.dist3(points[HandAirMath.WRIST], points[HandAirMath.MIDDLE_MCP])
        val depthRatio = palm3 / box.faceHeight.coerceAtLeast(1e-4f)
        return depthRatio in TOUCH_DEPTH_MIN..TOUCH_DEPTH_MAX
    }
}

/**
 * 1.0.94 — 새로 나타난 손 진입 게이트 (순수 Kotlin · 단위 테스트 대상).
 *  - `isPlausibleHand` · `allJointsCollapsed` · `isPlausibleHand3D` 를 연속 [REQUIRED_FRAMES](4) 프레임 통과해야 손으로 채택한다
 *    → MediaPipe LIVE_STREAM 이 한 번 오탐을 잡으면 tracking 으로 계속 물고 가는 고착까지 차단.
 *  - 한 프레임이라도 해부학적 검증에 실패하면 연속 카운트를 0으로 되돌린다.
 *  - [REJECT_LIMIT](2) 프레임 연속으로 실패하면 [shouldEvict] 가 true — 서비스가 그 슬롯을 즉시 초기화하고 커서를 숨긴다
 *    (손이 잠깐 사라진 뒤 holdMs 유예 중이라도 오탐이 두 프레임 연속 잡히면 잔류하지 않는다).
 *  - 손이 잠깐(≤ [holdMs] 300ms) 안 잡혀 카메라 프레임이 비어도 이미 채택된 손은 유지한다.
 */
class HandPresenceGate(
    private val requiredFrames: Int = REQUIRED_FRAMES,
    private val holdMs: Long = HandIntentGuard.LOST_GRACE_MS,
) {
    companion object {
        /** 새 손은 이만큼 연속으로 손 구조 검증을 통과해야 한다 (1.0.94: 3 → 4프레임) */
        const val REQUIRED_FRAMES = 4
        /** 1.0.94 — 손 구조 검증에 이만큼 연속 실패하면 슬롯을 즉시 초기화·커서 숨김 */
        const val REJECT_LIMIT = 2
    }

    var streak: Int = 0
        private set
    var lastFrameAt: Long = -1L
        private set
    var admitted: Boolean = false
        private set
    /** 1.0.94 — 연속으로 손 구조 검증에 실패한 횟수 */
    var rejectStreak: Int = 0
        private set

    fun reset() {
        streak = 0
        lastFrameAt = -1L
        admitted = false
        rejectStreak = 0
    }

    /** 1.0.94 — 연속 실패가 [REJECT_LIMIT] 에 도달해 이 슬롯을 즉시 비워야 하는지 */
    val shouldEvict: Boolean get() = rejectStreak >= REJECT_LIMIT

    /** 한 프레임 관찰 — [plausible] 가 이번 프레임 손 구조 검증을 통과했는지 */
    fun onFrame(nowMs: Long, plausible: Boolean): Boolean {
        lastFrameAt = nowMs
        if (!plausible) {
            streak = 0
            admitted = false
            rejectStreak++
            return false
        }
        rejectStreak = 0
        streak++
        if (streak >= requiredFrames) admitted = true
        return admitted
    }

    /** 이번 프레임에 이 손이 안 잡혔을 때 — 유예 시간 안이면 이미 채택된 손을 유지 */
    fun onAbsent(nowMs: Long): Boolean {
        if (!admitted) return false
        if (lastFrameAt >= 0L && nowMs - lastFrameAt > holdMs) {
            streak = 0
            admitted = false
            return false
        }
        return admitted
    }
}

/** 1.0.94 — 터치패드 스크롤 한 단계의 결과 (dyPx > 0 = 아래로/다음 내용, < 0 = 위로) */
data class TouchpadScrollStep(val dyPx: Float, val anchorY: Float, val fingerY: Float)

/**
 * 1.0.94 — 노트북 터치패드식 거리 비례 연속 스크롤 엔진 (순수 Kotlin · 단위 테스트 대상).
 *
 * 두 손가락 V(검지+중지 · [HandTrigger.TWO_FINGER_SCROLL])가 잡히면:
 *  - 첫 프레임에 기준 Y좌표 `anchorY` 를 잡고, 매 프레임 `deltaY = prevY - fingerY`(손을 위로 올리면 +)를 누적한다.
 *  - 누적 이동이 데드존 [DEADZONE](0.008 · 카메라 정규화 좌표)을 넘으면 그 이동 거리에 비례한 화면 px
 *    `movedNorm × screenH × GAIN_PX(2.4) × sensitivity` 를 pending 에 더한다 — 조금 움직이면 조금, 크게 움직이면 많이 스크롤.
 *  - 기본 방향(자연스러운 스크롤 [naturalScroll] = true): 손가락을 위로(y 감소) 올리면 `dyPx > 0` = 아래 내용 보기,
 *    아래로 내리면 `dyPx < 0` = 위 내용 보기 (노트북 터치패드 표준). false 면 방향을 반전한다.
 *  - 스크롤이 뚝뚝 끊기지 않게 [SMOOTH_INTERVAL_MS](100ms) 마다 한 번만 방출하고, 그 사이 이동은 pending 에 쌓아 두었다가
 *    다음 방출 때 한꺼번에 내보낸다. 한 번에 내보내는 상한은 [MAX_EMIT_PX](560px) 이고 넘친 분은 다음 방출로 이월한다
 *    (전체 이동 거리가 보존되어 거리 비례가 유지된다).
 *  - 300ms 넘게 프레임이 오지 않으면 손이 끊긴 것으로 보고 다음 프레임을 새 anchor 로 잡는다.
 */
class HandTouchpadScroller(
    var sensitivity: Float = 1f,
    var naturalScroll: Boolean = true,
) {
    companion object {
        /** 손가락 미세 떨림을 무시하는 데드존 (정규화 좌표 · 누적 이동량 기준) */
        const val DEADZONE = 0.008f
        /** 연속 스크롤 방출 간격 (약 10Hz · 90~120ms 범위의 부드러운 스크롤) */
        const val SMOOTH_INTERVAL_MS = 100L
        /** 정규화 이동량 → 화면 px 배율 (× screenH × sensitivity) */
        const val GAIN_PX = 2.4f
        /** 한 번 방출의 최소 px — 이보다 작으면 다음 프레임으로 미룬다 */
        const val MIN_EMIT_PX = 4f
        /** 한 번 방출의 최대 px — 넘친 분은 pending 에 남겨 다음 방출로 이월 */
        const val MAX_EMIT_PX = 560f
        const val MIN_SCREEN_H = 320f
        /** 이 시간 넘게 손이 안 잡히면 스크롤 제스처가 끊긴 것으로 본다 */
        const val MAX_INACTIVE_MS = 300L
    }

    var anchorY: Float? = null
        private set
    var lastEmitAt: Long = Long.MIN_VALUE / 4
        private set
    var lastEmittedPx: Float = 0f
        private set

    private var prevY: Float = 0f
    private var accumulatedY: Float = 0f
    private var pendingPx: Float = 0f
    private var lastFrameAt: Long = 0L

    fun reset() {
        anchorY = null
        prevY = 0f
        accumulatedY = 0f
        pendingPx = 0f
        lastFrameAt = 0L
        lastEmitAt = Long.MIN_VALUE / 4
        lastEmittedPx = 0f
    }

    /**
     * 두 손가락의 현재 세로 위치 [fingerY](카메라 정규화 0..1 · 위가 0)를 받아 이번 프레임에 내보낼 스크롤 px 를 돌려준다.
     * 첫 프레임 · 간격이 끊긴 프레임은 anchorY 만 잡고 null 을 돌려준다.
     */
    fun onFrame(nowMs: Long, fingerY: Float, screenH: Float): TouchpadScrollStep? {
        if (!fingerY.isFinite()) return null
        val anchor = anchorY
        if (anchor == null || nowMs - lastFrameAt > MAX_INACTIVE_MS) {
            reset()
            anchorY = fingerY
            prevY = fingerY
            lastFrameAt = nowMs
            return null
        }
        lastFrameAt = nowMs
        val deltaY = prevY - fingerY // 손을 위로 올리면 + (y 감소)
        prevY = fingerY
        accumulatedY += deltaY
        if (abs(accumulatedY) <= DEADZONE) return null
        val movedNorm = accumulatedY
        accumulatedY = 0f
        val h = screenH.coerceAtLeast(MIN_SCREEN_H)
        val gain = GAIN_PX * sensitivity.coerceIn(0.2f, 3.0f)
        val sign = if (naturalScroll) 1f else -1f
        pendingPx += movedNorm * h * gain * sign
        val elapsed = if (lastEmitAt <= 0L) Long.MAX_VALUE else nowMs - lastEmitAt
        if (elapsed < SMOOTH_INTERVAL_MS) return null
        if (abs(pendingPx) < MIN_EMIT_PX) return null
        val out = pendingPx.coerceIn(-MAX_EMIT_PX, MAX_EMIT_PX)
        pendingPx -= out
        lastEmitAt = nowMs
        lastEmittedPx = out
        return TouchpadScrollStep(out, anchor, fingerY)
    }
}

/**
 * 1.0.89 — 손 자동 중심 보정 (순수 Kotlin · 레거시).
 * 1.0.90 부터 커서는 절대 좌표 매핑이 아니라 [HandRelativeMover] 상대 이동(터치패드)을 쓰므로 서비스에서 쓰지 않는다.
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
        count = 0; sumX = 0f; sumY = 0f; centerX = 0.5f; centerY = 0.5f
    }

    fun observe(p: HandPoint): Boolean {
        if (count < frames) {
            sumX += p.x; sumY += p.y; count++
            centerX = sumX / count; centerY = sumY / count
        }
        return ready
    }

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
 * One Euro Filter (2D · 순수 Kotlin · Casiez et al.).
 * 속도에 따라 컷오프 주파수를 바꾼다: cutoff = minCutoff + beta × |dx/dt|
 */
class OneEuroFilter2D(
    val minCutoff: Float = DEFAULT_MIN_CUTOFF,
    val beta: Float = DEFAULT_BETA,
    val dCutoff: Float = DEFAULT_D_CUTOFF,
) {
    companion object {
        const val DEFAULT_MIN_CUTOFF = 0.5f
        const val DEFAULT_BETA = 0.008f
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

    val current: ScreenPoint get() = ScreenPoint(filteredX, filteredY)

    fun reset() {
        initialized = false
        prevX = 0f; prevY = 0f; filteredX = 0f; filteredY = 0f; dx = 0f; dy = 0f
    }

    fun reset(x: Float, y: Float) {
        initialized = true
        prevX = x; prevY = y; filteredX = x; filteredY = y; dx = 0f; dy = 0f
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

/**
 * 1.0.90 — HandTouch v10 상대 이동(터치패드) 커서 이동기 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - 절대 좌표 매핑이 아니다: 직전 프레임 대비 필터된 이동량(dx, dy)에 속도 적응 배율을 곱해 커서를 옮긴다.
 *  - 속도 적응 배율: gain = sensitivity × (2.5 + 9.0 × norm), norm = speed / (0.35 + speed) → 천천히 2.5배, 빠르게 11.5배.
 *  - 미세 떨림은 DEADZONE(0.0012) 으로 무시하고, 한 프레임 이동량은 ±MAX_STEP(85px) 로 제한한다.
 *  - 손을 뗐다 다시 넣으면 [reset] 뒤 첫 프레임은 기준점만 잡고 커서를 움직이지 않는다(절대 위치 튐 0).
 *  - One Euro Filter(정규화 좌표용: minCutoff 1.8 · beta 12 · dCutoff 1.2)로 손떨림을 잡는다.
 */
class HandRelativeMover(
    private val maxStepPx: Float = HandAirMath.MAX_STEP,
    private val deadzone: Float = HandAirMath.DEADZONE,
) {
    companion object {
        const val SLOW_GAIN = HandAirMath.GAIN_SLOW
        const val FAST_GAIN = HandAirMath.GAIN_FAST
        const val SPEED_REF = HandAirMath.SPEED_REF
    }

    private val filter = OneEuroFilter2D(HandAirMath.NORM_MIN_CUTOFF, HandAirMath.NORM_BETA, HandAirMath.NORM_D_CUTOFF)
    private var hasLast = false
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var lastFilteredX = 0f
    private var lastFilteredY = 0f
    private var speed = 0f
    private var lastAt = 0L

    val lastSpeed: Float get() = speed

    /** 손이 사라졌거나 화면이 꺼졌다 켜졌을 때 — 필터와 기준점을 모두 비운다 (다음 손은 그 자리에서 시작) */
    fun reset() {
        hasLast = false
        speed = 0f
        lastAt = 0L
        filter.reset()
    }

    /**
     * 한 프레임 이동량을 커서에 반영한다.
     * @param normX,normY 검지·중지 뿌리 중점 (정규화 0..1 · 이미 좌우 미러 적용)
     * @param screenW,screenH 화면 픽셀 크기
     * @param sensitivity 상대 이동 감도 (0.5x~3.0x · 기본 1.5x)
     * @param freeze true 면 이번 프레임은 커서를 움직이지 않는다 (클릭 직후 · 핀치 잠금 · 제스처 자세)
     */
    fun update(
        nowMs: Long,
        normX: Float,
        normY: Float,
        screenW: Float,
        screenH: Float,
        sensitivity: Float,
        cursor: ScreenPoint,
        freeze: Boolean = false,
    ): ScreenPoint {
        if (!hasLast) {
            hasLast = true
            lastRawX = normX; lastRawY = normY
            lastAt = nowMs
            val f = filter.filter(normX, normY, 1f / 30f)
            lastFilteredX = f.x; lastFilteredY = f.y
            speed = 0f
            return cursor
        }
        val dtMs = (nowMs - lastAt).coerceIn(8L, 120L)
        val dt = dtMs / 1000f
        val f = filter.filter(normX, normY, dt)
        val dx = f.x - lastFilteredX
        val dy = f.y - lastFilteredY
        lastFilteredX = f.x; lastFilteredY = f.y
        val inst = hypot(normX - lastRawX, normY - lastRawY) / dt
        speed += (inst - speed) * 0.4f
        lastRawX = normX; lastRawY = normY
        lastAt = nowMs
        if (freeze) return cursor
        val norm = (speed / (SPEED_REF + speed)).coerceIn(0f, 1f)
        val gain = sensitivity * (SLOW_GAIN + FAST_GAIN * norm)
        var moveX = if (abs(dx) > deadzone) dx * screenW * gain else 0f
        var moveY = if (abs(dy) > deadzone) dy * screenH * gain else 0f
        moveX = moveX.coerceIn(-maxStepPx, maxStepPx)
        moveY = moveY.coerceIn(-maxStepPx, maxStepPx)
        return ScreenPoint(
            (cursor.x + moveX).coerceIn(4f, (screenW - 4f).coerceAtLeast(4f)),
            (cursor.y + moveY).coerceIn(4f, (screenH - 4f).coerceAtLeast(4f)),
        )
    }
}

/**
 * 1.0.91 — 직접 손가락 추적(절대 매핑) 커서 이동기 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - 1.0.90 의 상대 이동(터치패드 [HandRelativeMover])을 대신해 [HandAirService] 기본 경로가 쓰는 추적기다.
 *    (HandRelativeMover 클래스는 레거시·단위 테스트 호환용으로 그대로 남긴다.)
 *  - 검지 끝([HandAirMath.INDEX_TIP] = 8)이 카메라에서 가리키는 위치 그대로 커서가 1:1 로 따라간다(절대 매핑 · 좌우 미러).
 *  - 유효 박스: 감도 1.0 이면 중앙 [DIRECT_BOX_MIN..DIRECT_BOX_MAX] ([0.15..0.85]) 가 화면 전체에 대응하고, 감도 [sensitivity] 가
 *    올라가면 박스 반폭이 [HandAirMath.DIRECT_REF_HALF] / sensitivity 로 좁아져 손을 조금만 움직여도 화면 끝까지 닿는다
 *    (반폭 0.15~0.70 으로 클램프).
 *  - 화면 매핑은 가장자리 여백 24px 을 뺀 [24..w-24] × [24..h-24] 에 1:1 로 맞추고 항상 coerceIn 으로 화면 안에 가둔다.
 *  - 정규화 좌표(0..1)에 [OneEuroFilter2D](minCutoff 2.4 · beta 15 · dCutoff 1.2) 를 걸어 손떨림만 잡고 지연 없이 따라온다.
 *  - freeze=true(핀치 클릭 직후 잠깐)면 직전 출력 좌표를 그대로 돌려주고 필터를 멈춘다. 고정이 풀리면 손가락의 현재 위치로
 *    필터를 다시 심어(절대 매핑이라 어긋남 없음) 곧바로 따라붙는다.
 */
class HandDirectTracker(
    private val edgeMarginPx: Float = HandAirMath.DIRECT_EDGE_MARGIN_PX,
) {
    companion object {
        const val SENSITIVITY_MIN = 0.5f
        const val SENSITIVITY_MAX = 3.0f
    }

    private val filter = OneEuroFilter2D(
        HandAirMath.DIRECT_MIN_CUTOFF,
        HandAirMath.DIRECT_BETA,
        HandAirMath.DIRECT_D_CUTOFF,
    )
    private var initialized = false
    private var wasFrozen = false
    private var lastAt = 0L
    private var lastOutput: ScreenPoint? = null

    val current: ScreenPoint? get() = lastOutput
    val isInitialized: Boolean get() = initialized

    /** 감도에 따른 유효 박스 반폭 — 감도 1.0 이면 0.35([0.15..0.85]), 감도 ↑ → 박스 ↓ (조금만 움직여도 화면 끝까지) */
    fun effectiveHalf(sensitivity: Float): Float {
        val s = sensitivity.coerceIn(SENSITIVITY_MIN, SENSITIVITY_MAX)
        return (HandAirMath.DIRECT_REF_HALF / s).coerceIn(HandAirMath.DIRECT_MIN_HALF, HandAirMath.DIRECT_MAX_HALF)
    }

    /** 검지 끝의 카메라 정규화 좌표(x,y) → 화면 0..1 절대 매핑 (전면 카메라 좌우 미러 · 박스 밖은 0/1 로 클램프) */
    fun mapNormalized(x: Float, y: Float, sensitivity: Float, mirror: Boolean = true): Pair<Float, Float> {
        val half = effectiveHalf(sensitivity)
        val mx = if (mirror) 1f - x else x
        val nx = ((mx - (0.5f - half)) / (2f * half)).coerceIn(0f, 1f)
        val ny = ((y - (0.5f - half)) / (2f * half)).coerceIn(0f, 1f)
        return nx to ny
    }

    /** 손가락 위치를 화면 픽셀에 1:1 매핑 — 항상 [margin .. w-margin] × [margin .. h-margin] 안으로 클램프 */
    fun mapToScreen(x: Float, y: Float, screenW: Float, screenH: Float, sensitivity: Float, mirror: Boolean = true): ScreenPoint {
        val (nx, ny) = mapNormalized(x, y, sensitivity, mirror)
        val w = screenW.coerceAtLeast(edgeMarginPx * 2f + 1f)
        val h = screenH.coerceAtLeast(edgeMarginPx * 2f + 1f)
        val px = edgeMarginPx + nx * (w - edgeMarginPx * 2f)
        val py = edgeMarginPx + ny * (h - edgeMarginPx * 2f)
        return ScreenPoint(px.coerceIn(edgeMarginPx, w - edgeMarginPx), py.coerceIn(edgeMarginPx, h - edgeMarginPx))
    }

    fun reset() {
        initialized = false
        wasFrozen = false
        lastAt = 0L
        lastOutput = null
        filter.reset()
    }

    /**
     * 한 프레임 직접 추적.
     * @param tipX,tipY 검지 끝([HandAirMath.INDEX_TIP])의 카메라 정규화 좌표 (미러 전 원본)
     * @param freeze true 면 이번 프레임 커서를 직전 좌표에 고정한다 (핀치 클릭 직후 잠깐 · CLICK_FREEZE_MS)
     */
    fun update(
        nowMs: Long,
        tipX: Float,
        tipY: Float,
        screenW: Float,
        screenH: Float,
        sensitivity: Float,
        freeze: Boolean = false,
        mirror: Boolean = true,
    ): ScreenPoint {
        val (nx, ny) = mapNormalized(tipX, tipY, sensitivity, mirror)
        val target = toScreen(nx, ny, screenW, screenH)
        if (freeze) {
            if (initialized) {
                wasFrozen = true
                return lastOutput ?: target
            }
            filter.reset(nx, ny)
            initialized = true
            wasFrozen = true
            lastAt = nowMs
            lastOutput = target
            return target
        }
        if (!initialized || wasFrozen) {
            // 첫 프레임 · 고정 해제 직후: 손가락의 현재 절대 위치로 필터를 다시 심는다 (이전 좌표에서 끌려오지 않음)
            wasFrozen = false
            filter.reset(nx, ny)
            initialized = true
            lastAt = nowMs
            lastOutput = target
            return target
        }
        val dt = ((nowMs - lastAt).coerceIn(8L, 120L)) / 1000f
        val f = filter.filter(nx, ny, dt)
        lastAt = nowMs
        val out = toScreen(f.x.coerceIn(0f, 1f), f.y.coerceIn(0f, 1f), screenW, screenH)
        lastOutput = out
        return out
    }

    private fun toScreen(nx: Float, ny: Float, screenW: Float, screenH: Float): ScreenPoint {
        val w = screenW.coerceAtLeast(edgeMarginPx * 2f + 1f)
        val h = screenH.coerceAtLeast(edgeMarginPx * 2f + 1f)
        val px = edgeMarginPx + nx.coerceIn(0f, 1f) * (w - edgeMarginPx * 2f)
        val py = edgeMarginPx + ny.coerceIn(0f, 1f) * (h - edgeMarginPx * 2f)
        return ScreenPoint(px.coerceIn(edgeMarginPx, w - edgeMarginPx), py.coerceIn(edgeMarginPx, h - edgeMarginPx))
    }
}

/** 의도 판단 결과 한 프레임 */
data class HandIntentResult(
    /** 이번 프레임에 커서가 겨눌 좌표 (핀치 잠금 중에는 고정 앵커 · 진입 보류 중에는 직전 좌표) */
    val cursor: ScreenPoint,
    /** true 면 움직임을 붙잡은 것(핀치 잠금 · 진입 보류) — 서비스는 움직이지 않는다 */
    val held: Boolean = false,
    /** 집기 사전 잠금(앵커) 중 */
    val pinchLocked: Boolean = false,
)

/**
 * 1.0.90 — 공중 손 제스처 의도 판단 (HandIntentGuard · 순수 Kotlin).
 *
 * 1.0.89 의 1초 응시 유지 클릭(hover)은 **완전히 제거**했다.
 *  - ① **진입 활성화 게이트**: 손이 새로 들어온 뒤 최소 [ENTRY_STABLE_MS](100ms) · [ENTRY_STABLE_FRAMES](3프레임) 이상
 *    안정적으로 잡혀야 커서 이동·제스처를 허용한다 (1.0.91: 250ms/6프레임 → 100ms/3프레임 — 손을 들자마자 즉시 반응).
 *  - ② **집기 사전 잠금**: 엄지–검지 거리 비율이 [PINCH_PRE_LOCK](0.58) 이하로 들어오는 순간의 커서를 앵커로 고정해
 *    집는 동안 손이 미세하게 흔들려도 처음 겨눈 버튼이 클릭된다. 손을 펴면(비율 ≥ [PINCH_RELEASE] 0.62) 또는
 *    앵커에서 [PINCH_ANCHOR_BREAK_PX](24px) 넘게 움직이면(드래그 의도) 잠금을 푼다.
 *    1.0.91 — 잠금은 [PINCH_LOCK_MAX_MS](150ms) 동안만 유지해 집은 채 손을 움직이면 곧바로 다시 손가락을 따라간다.
 *  - ③ **손 끊김 유예**: [LOST_GRACE_MS](300ms) 미만으로 손이 잠깐 안 잡혔을 때는 서비스가 리셋하지 않고
 *    직전 상태를 유지하며, 이 시간 안에 다시 잡히면 [onHand] 가 곧바로 true 로 이어서 움직인다.
 */
class HandIntentGuard(
    private val pinchAnchorBreakPx: Float = PINCH_ANCHOR_BREAK_PX,
) {
    companion object {
        /** 손이 막 들어온 뒤 이 시간 동안은 움직임/제스처 실행을 보류 (1.0.91: 250ms/6프레임 → 100ms/3프레임) */
        const val ENTRY_STABLE_MS = 100L
        const val ENTRY_STABLE_FRAMES = 3
        /** 집기 시작 직전(엄지–검지 거리 / 손 크기) — 이 순간 좌표를 고정한다 */
        const val PINCH_PRE_LOCK = 0.58f
        /** 손가락을 다시 벌리면(비율 ≥ 이 값) 잠금 해제 — 히스테리시스 (1.0.91: 0.72 → 0.62) */
        const val PINCH_RELEASE = 0.62f
        /** 앵커에서 이만큼 넘게 움직이면 드래그 의도로 보고 잠금 해제 */
        const val PINCH_ANCHOR_BREAK_PX = 24f
        /** 1.0.91 — 집기 사전 잠금은 이 시간(150ms) 까지만 유지한다 — 집은 채 움직여도 커서가 계속 멈춰 있지 않게 */
        const val PINCH_LOCK_MAX_MS = 150L
        /** 1.0.89/1.0.90 — 손 끊김 유예 300ms */
        const val LOST_GRACE_MS = 300L
    }

    private var entryAt = -1L
    var entryFrames: Int = 0
        private set
    var entryReady: Boolean = false
        private set

    /** 마지막으로 손이 잡힌 시각 (uptimeMillis) — 서비스가 손 끊김 유예(LOST_GRACE_MS)를 판단한다 */
    var lastPresentAt: Long = -1L
        private set

    private var pinchAnchorPoint: ScreenPoint? = null
    private var pinchAnchorAt = 0L

    val pinchLocked: Boolean get() = pinchAnchorPoint != null

    fun reset() {
        entryAt = -1L
        entryFrames = 0
        entryReady = false
        lastPresentAt = -1L
        pinchAnchorPoint = null
        pinchAnchorAt = 0L
    }

    /** 300ms 넘게 손이 화면 밖으로 사라짐 — 진입 안정화·핀치 잠금을 초기화한다 */
    fun onHandLost() {
        entryAt = -1L
        entryFrames = 0
        entryReady = false
        lastPresentAt = -1L
        pinchAnchorPoint = null
        pinchAnchorAt = 0L
    }

    /**
     * 손이 보이는 매 프레임 호출. 처음 [ENTRY_STABLE_MS]·[ENTRY_STABLE_FRAMES] 가 지나기 전에는 false —
     * 그동안 서비스는 커서를 움직이지 않고 제스처도 실행하지 않는다.
     * [LOST_GRACE_MS] 미만의 짧은 끊김 뒤에는 즉시 true 로 이어서 움직인다.
     */
    fun onHand(nowMs: Long): Boolean {
        val last = lastPresentAt
        if (entryAt < 0L) {
            entryAt = nowMs
            entryFrames = 0
        } else if (last >= 0L && nowMs - last >= LOST_GRACE_MS) {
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
     * @param target 이번 프레임 상대 이동으로 계산된 커서 예정 좌표
     * @param current 지금 화면에 보이는 커서 좌표 (핀치 잠금 앵커)
     * @param frozen 주먹·스크롤 등 커서를 멈춘 자세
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

        if (frozen) {
            pinchAnchorPoint = null
            pinchAnchorAt = 0L
            return HandIntentResult(current, held = true)
        }

        val anchor = pinchAnchorPoint
        if (anchor != null) {
            if (pinchRatio >= PINCH_RELEASE) {
                pinchAnchorPoint = null
                pinchAnchorAt = 0L
                return HandIntentResult(current)
            }
            // 1.0.91 — 잠금은 PINCH_LOCK_MAX_MS(150ms) 까지만: 집은 채 손을 움직여도 곧바로 다시 따라간다
            if (nowMs - pinchAnchorAt > PINCH_LOCK_MAX_MS) {
                pinchAnchorPoint = null
                pinchAnchorAt = 0L
                return HandIntentResult(target)
            }
            val drift = hypot(target.x - anchor.x, target.y - anchor.y)
            if (drift <= pinchAnchorBreakPx) {
                return HandIntentResult(anchor, held = true, pinchLocked = true)
            }
            pinchAnchorPoint = null
            pinchAnchorAt = 0L
            return HandIntentResult(target)
        }
        if (pinchRatio <= PINCH_PRE_LOCK) {
            pinchAnchorPoint = current
            pinchAnchorAt = nowMs
            return HandIntentResult(current, held = true, pinchLocked = true)
        }
        return HandIntentResult(target)
    }
}

/**
 * 1.0.90 — 공중 손 제스처 상태 머신 (순수 Kotlin · 단위 테스트 대상).
 *
 * [HandFingerTracker] 의 마디별 히스테리시스 스냅샷으로 6가지 트리거(PINCH · INDEX_TAP · TWO_FINGER_SCROLL ·
 * THREE_FINGERS · FIST · OPEN_PALM)를 감지하고 [map] 으로 사용자가 정한 액션(CLICK · DOUBLE_CLICK · DRAG ·
 * SCROLL · BACK · HOME · WAKE_NOX · NONE)으로 바꿔 [HandAction] 을 돌려준다.
 *
 *
 * 1.0.91 — 제스처 기준 완화 + 집기 즉시 클릭:
 *  - PINCH: CLICK/DOUBLE_CLICK 매핑이면 집은 채 [HandAirMath.PINCH_MIN_MS](30ms) 만 유지해도 pinchStartCursor 로 즉시 1회 발사
 *    (pinchFired 로 손을 뗄 때 중복 클릭 방지 · [HandAirMath.PINCH_COOLDOWN_MS] 450ms 쿨다운). 600ms 넘게 집어도(최대 1,200ms) 씹히지 않는다.
 *    DRAG 매핑일 때만 기존처럼 0.35초 이상 집고 24px 이상 이동하면 드래그 시작.
 *  - INDEX_TAP: 검지 하나 편 자세에서 굽혔다가 60~600ms 안에 펴면 트리거 — 집기(PINCH) 자세에서는 검지 굽힘을 까딱으로 보지 않는다.
 *  - TWO_FINGER_SCROLL: SCROLL 로 매핑되면 밀 때마다 스크롤(이동량 0.045 — 더 매끄럽게), 다른 액션이면 220ms 유지 후 한 번 발동.
 *  - THREE_FINGERS: 220ms 유지 후 한 번 발동 (900ms 쿨다운).
 *  - FIST: 주먹 200ms 이상 유지했다가 펴면 발동 (700ms 쿨다운).
 *  - OPEN_PALM: 다섯 손가락 모두 펴고 250ms 유지하면 한 번 발동 (1.2초 쿨다운).
 */
class HandGestureDetector(
    var map: HandGestureMap = HandGestureMap.default(),
    private val dragMovePx: Float = HandAirMath.DRAG_MOVE_PX,
    private val scrollStep: Float = HandAirMath.SCROLL_STEP,
) {
    companion object {
        /** 세 손가락처럼 "유지 후 발동" 자세가 안정돼야 하는 시간 (1.0.91: 250ms → 220ms) */
        const val POSE_STABLE_MS = 220L
        /** 세 손가락 펴기 유지 시간 (1.0.91: 0.22초) */
        const val THREE_FINGERS_HOLD_MS = 220L
        const val POSE_COOLDOWN_MS = 900L
        /** 손바닥 펴기 유지 시간 · 쿨다운 (1.0.91: 400ms → 250ms) */
        const val OPEN_PALM_HOLD_MS = 250L
        const val OPEN_PALM_COOLDOWN_MS = 1200L
        /** 검지 까딱 쿨다운 */
        const val TAP_COOLDOWN_MS = 250L
        /** 1.0.92 — 제스처 전환 쿨다운: 한 동작이 발동한 뒤 이 시간(450ms) 안에는 다른 제스처가 튀어 발동하지 않는다 */
        const val GESTURE_SWITCH_COOLDOWN_MS = 450L
    }

    val tracker = HandFingerTracker()
    val snapshot: HandJointSnapshot? get() = tracker.lastSnapshot
    /** 1.0.94 — 노트북 터치패드식 거리 비례 연속 스크롤 엔진 */
    val touchpadScroller = HandTouchpadScroller()
    /** 1.0.94 — 터치패드 스크롤 감도 (설정 handScrollSensitivity · 0.3×~3.0×) */
    var scrollSensitivity: Float = 1f
    /** 1.0.94 — 자연스러운 스크롤 토글 (true: 손가락 위로 = 아래 내용 보기) */
    var scrollNaturalScroll: Boolean = true

    /** 지금 길게 집어 드래그 중인지 */
    var dragging: Boolean = false
        private set

    private var pinchActive = false
    private var pinchFired = false
    private var pinchStartedAt = 0L
    private var pinchStartCursor: ScreenPoint? = null
    private var lastPinchAt = Long.MIN_VALUE / 4
    private var lastTapAt = Long.MIN_VALUE / 4
    private var lastFistAt = Long.MIN_VALUE / 4
    private var lastThreeAt = Long.MIN_VALUE / 4
    private var lastPalmAt = Long.MIN_VALUE / 4
    private var fistSince = -1L
    private var threeSince = -1L
    private var threeFired = false
    private var openSince = -1L
    private var openFired = false
    private var scrollAnchorY: Float? = null
    private var scrollStableSince = -1L
    private var scrollFired = false
    /** 1.0.92 — 마지막으로 발동한 제스처와 시각 (전환 쿨다운용) */
    private var lastFireTrigger: HandTrigger? = null
    private var lastFireAt = Long.MIN_VALUE / 4

    fun reset() {
        tracker.reset()
        dragging = false
        pinchActive = false
        pinchFired = false
        pinchStartedAt = 0L
        pinchStartCursor = null
        lastPinchAt = Long.MIN_VALUE / 4
        lastTapAt = Long.MIN_VALUE / 4
        lastFistAt = Long.MIN_VALUE / 4
        lastThreeAt = Long.MIN_VALUE / 4
        lastPalmAt = Long.MIN_VALUE / 4
        fistSince = -1L
        threeSince = -1L
        threeFired = false
        openSince = -1L
        openFired = false
        scrollAnchorY = null
        scrollStableSince = -1L
        scrollFired = false
        touchpadScroller.reset()
        lastFireTrigger = null
        lastFireAt = Long.MIN_VALUE / 4
    }

    /** 1.0.94 — 전환 쿨다운 통과 여부만 확인하고 발동을 기록한다 (ScrollDelta 처럼 mapped() 대신 직접 동작을 만드는 경로용) */
    private fun allowFire(trigger: HandTrigger, nowMs: Long): Boolean {
        val prev = lastFireTrigger
        if (prev != null && prev != trigger && nowMs - lastFireAt < GESTURE_SWITCH_COOLDOWN_MS) return false
        lastFireTrigger = trigger
        lastFireAt = nowMs
        return true
    }

    /**
     * 1.0.92 — 제스처 발동 공통 경로: 전환 쿨다운을 확인하고 발동을 기록한다.
     *  - 직전에 **다른** 제스처가 발동한 뒤 [GESTURE_SWITCH_COOLDOWN_MS] 가 지나기 전에는 다른 제스처가 튀어 발동하지 않는다
     *    (한 동작을 하다가 다른 제스처로 튀는 오작동 방지). 같은 제스처의 반복(스크롤 이어 밀기 등)은 막지 않는다.
     *  - 매핑이 NONE 이면 null (아무 동작 없음).
     */
    private fun fire(trigger: HandTrigger, x: Float, y: Float, nowMs: Long, dir: Int = 0): HandAction? {
        val prev = lastFireTrigger
        if (prev != null && prev != trigger && nowMs - lastFireAt < GESTURE_SWITCH_COOLDOWN_MS) return null
        val act = mapped(trigger, x, y, dir) ?: return null
        lastFireTrigger = trigger
        lastFireAt = nowMs
        return act
    }

    /**
     * 한 프레임 처리.
     * @param blocked 얼굴 만지기/턱 괴기 필터([HandAirMath.isTrackingBlocked]) — true 면 이번 프레임 동작을 모두 보류
     */
    fun update(
        nowMs: Long,
        rawPoints: List<HandPoint>?,
        cursor: ScreenPoint,
        blocked: Boolean = false,
        /** 1.0.94 — 화면 높이(px) · 0 이면 레거시 고정 SCROLL_STEP 경로 */
        screenHeightPx: Float = 0f,
    ): HandAction? {
        val pts = rawPoints
        // 1.0.92 — INDEX_TAP 이 NONE(기본)이면 검지 까닥 판정을 꺼서 주먹·집기 동작을 막지 않는다
        tracker.indexTapEnabled = map.actionFor(HandTrigger.INDEX_TAP) != HandActionType.NONE
        val snap = if (blocked || pts == null || !HandAirMath.isUsable(pts)) {
            tracker.update(nowMs, null)
            null
        } else tracker.update(nowMs, pts)
        return detect(nowMs, pts, snap, cursor, blocked, screenHeightPx)
    }

    /**
     * 서비스가 직접 [HandFingerTracker] 를 갱신해 넘겨주는 경로 — 같은 프레임의 스냅샷으로
     * 커서 이동 보류 여부와 실시간 마디 미니 뷰를 함께 쓴다.
     */
    fun detect(
        nowMs: Long,
        pts: List<HandPoint>?,
        snap: HandJointSnapshot?,
        cursor: ScreenPoint,
        blocked: Boolean = false,
        /** 1.0.94 — 화면 높이(px) · 0 이면 레거시 고정 SCROLL_STEP 경로(단위 테스트 호환) */
        screenHeightPx: Float = 0f,
    ): HandAction? {
        if (blocked || pts == null || !HandAirMath.isUsable(pts) || snap == null) {
            cancelPoseStates()
            if (pinchActive) {
                val start = pinchStartCursor
                val wasDrag = dragging
                pinchActive = false
                pinchFired = false
                pinchStartCursor = null
                dragging = false
                if (wasDrag) return HandAction.DragEnd(start?.x ?: cursor.x, start?.y ?: cursor.y, cursor.x, cursor.y)
            }
            return null
        }

        // ⓪ 1.0.91 — 엄지+검지 집기(PINCH)를 가장 먼저 처리한다.
        //   - CLICK/DOUBLE_CLICK 매핑: PINCH_MIN_MS(30ms) 만 집은 채 유지해도 pinchStartCursor 로 즉시 1회 발사(pinchFired).
        //     손을 떼는 순간 좌표가 흔들리거나 600ms 넘게 집었다는 이유로 클릭이 씹히지 않는다.
        //   - DRAG 매핑: 기존처럼 DRAG_HOLD_MS 이상 집고 dragMovePx 이상 이동하면 DragStart → 놓으면 DragEnd.
        val pinchNow = snap.pinch || (pinchActive && snap.pinchRatio <= HandAirMath.PINCH_RELEASE_RATIO)
        val mappedPinch = map.actionFor(HandTrigger.PINCH)
        if (pinchNow) {
            if (!pinchActive) {
                pinchActive = true
                pinchStartedAt = nowMs
                pinchStartCursor = cursor
                pinchFired = false
                dragging = false
            }
            val start = pinchStartCursor ?: cursor
            if (mappedPinch == HandActionType.DRAG) {
                val moved = hypot(cursor.x - start.x, cursor.y - start.y)
                if (!dragging && nowMs - pinchStartedAt >= HandAirMath.DRAG_HOLD_MS && moved >= dragMovePx) {
                    dragging = true
                    return HandAction.DragStart(start.x, start.y)
                }
                return null
            }
            // 집은 상태가 PINCH_MIN_MS 이상 유지되는 즉시 — 집은 순간 겨눴던 pinchStartCursor 자리로 1회 발사
            if (!pinchFired && mappedPinch != HandActionType.NONE &&
                nowMs - pinchStartedAt >= HandAirMath.PINCH_MIN_MS &&
                nowMs - lastPinchAt >= HandAirMath.PINCH_COOLDOWN_MS
            ) {
                val act = fire(HandTrigger.PINCH, start.x, start.y, nowMs)
                if (act != null) {
                    pinchFired = true
                    lastPinchAt = nowMs
                    return act
                }
                return null
            }
            return null
        }
        if (pinchActive) {
            pinchActive = false
            val start = pinchStartCursor
            pinchStartCursor = null
            if (dragging) {
                dragging = false
                pinchFired = false
                return HandAction.DragEnd(start?.x ?: cursor.x, start?.y ?: cursor.y, cursor.x, cursor.y)
            }
            val wasFired = pinchFired
            pinchFired = false
            // 떼기 방식 폴백 — 즉시 발사 경로에서 아직 안 나갔고(쿨다운 등) 유지 시간이 범위 안이면 여기서 1회
            if (!wasFired) {
                val held = nowMs - pinchStartedAt
                if (held in HandAirMath.PINCH_MIN_MS..HandAirMath.PINCH_MAX_CLICK_MS &&
                    nowMs - lastPinchAt >= HandAirMath.PINCH_COOLDOWN_MS
                ) {
                    val act = fire(HandTrigger.PINCH, start?.x ?: cursor.x, start?.y ?: cursor.y, nowMs)
                    if (act != null) {
                        lastPinchAt = nowMs
                        return act
                    }
                }
            }
        }

        // ① 검지 까딱 — 굽혔다가 60~600ms 안에 펴면 INDEX_TAP 완성. 1.0.92: 기본 매핑이 NONE 이면 판정하지 않는다
        if (map.actionFor(HandTrigger.INDEX_TAP) != HandActionType.NONE) {
            if (snap.indexTap) {
                cancelPinch()
                if (nowMs - lastTapAt >= TAP_COOLDOWN_MS) {
                    val act = fire(HandTrigger.INDEX_TAP, cursor.x, cursor.y, nowMs)
                    if (act != null) {
                        lastTapAt = nowMs
                        return act
                    }
                }
                return null
            }
            // 굽히는 동안에는 다른 포즈/제스처를 모두 보류한다 (주먹 오발 방지 — HandTouch v10)
            if (snap.indexTapping) {
                cancelPinch()
                fistSince = -1L
                scrollAnchorY = null
                scrollStableSince = -1L
                scrollFired = false
                return null
            }
        }

        val gesture = snap.gesture

        // ② 주먹 — 200ms 유지했다가 펴면 발동 (700ms 쿨다운)
        if (gesture == HandTrigger.FIST) {
            if (fistSince < 0L) fistSince = nowMs
            cancelPinch()
            scrollAnchorY = null
            scrollStableSince = -1L
            scrollFired = false
            threeSince = -1L
            threeFired = false
            openSince = -1L
            openFired = false
            return null
        }
        if (fistSince >= 0L) {
            val held = nowMs - fistSince
            fistSince = -1L
            if (held >= HandAirMath.FIST_HOLD_MS && nowMs - lastFistAt >= HandAirMath.BACK_COOLDOWN_MS) {
                val act = fire(HandTrigger.FIST, cursor.x, cursor.y, nowMs)
                if (act != null) {
                    lastFistAt = nowMs
                    return act
                }
            }
        }

        // ③ 두 손가락(검지+중지) 밀기 — 기본은 스크롤, 다른 액션이면 250ms 유지 후 한 번 발동
        // 1.0.94 — SCROLL 계열은 노트북 터치패드식 거리 비례 연속 스크롤(HandTouchpadScroller)로 처리한다
        if (gesture == HandTrigger.TWO_FINGER_SCROLL) {
            cancelPinch()
            threeSince = -1L
            threeFired = false
            openSince = -1L
            openFired = false
            val y = (pts[HandAirMath.INDEX_TIP].y + pts[HandAirMath.MIDDLE_TIP].y) * 0.5f
            val mappedScroll = map.actionFor(HandTrigger.TWO_FINGER_SCROLL)
            val isScroll = mappedScroll == HandActionType.SCROLL ||
                mappedScroll == HandActionType.SCROLL_DOWN || mappedScroll == HandActionType.SCROLL_UP
            if (isScroll) {
                if (screenHeightPx > 0f) {
                    // 1.0.94 — 실제 서비스 경로: 손가락 이동 거리에 비례한 연속 터치패드 스크롤
                    touchpadScroller.sensitivity = scrollSensitivity
                    touchpadScroller.naturalScroll = if (mappedScroll == HandActionType.SCROLL_UP) !scrollNaturalScroll else scrollNaturalScroll
                    val step = touchpadScroller.onFrame(nowMs, y, screenHeightPx)
                    if (step == null) return null
                    if (!allowFire(HandTrigger.TWO_FINGER_SCROLL, nowMs)) return null
                    return HandAction.ScrollDelta(cursor.x, cursor.y, step.dyPx)
                }
                // 레거시(화면 높이 미지정 · 단위 테스트 호환): 고정 SCROLL_STEP 단위
                val anchor = scrollAnchorY
                if (anchor == null) {
                    scrollAnchorY = y
                    scrollStableSince = nowMs
                    return null
                }
                val delta = y - anchor
                if (abs(delta) >= scrollStep) {
                    scrollAnchorY = y
                    // 손을 위로(y 감소) → 다음 내용(아래로) 스크롤 +1, 손을 아래로 → 위로 스크롤 -1
                    return fire(HandTrigger.TWO_FINGER_SCROLL, cursor.x, cursor.y, nowMs, if (delta < 0f) 1 else -1)
                }
                return null
            }
            touchpadScroller.reset()
            if (scrollStableSince < 0L) scrollStableSince = nowMs
            if (!scrollFired && nowMs - scrollStableSince >= POSE_STABLE_MS) {
                val act = fire(HandTrigger.TWO_FINGER_SCROLL, cursor.x, cursor.y, nowMs)
                if (act != null) {
                    scrollFired = true
                    return act
                }
                return null
            }
            return null
        } else {
            scrollAnchorY = null
            scrollStableSince = -1L
            scrollFired = false
            touchpadScroller.reset()
        }

        // ④ 세 손가락 — 220ms 유지 후 한 번 발동
        if (gesture == HandTrigger.THREE_FINGERS) {
            cancelPinch()
            openSince = -1L
            openFired = false
            if (threeSince < 0L) {
                threeSince = nowMs
                threeFired = false
            }
            if (!threeFired && nowMs - threeSince >= THREE_FINGERS_HOLD_MS && nowMs - lastThreeAt >= POSE_COOLDOWN_MS) {
                val act = fire(HandTrigger.THREE_FINGERS, cursor.x, cursor.y, nowMs)
                if (act != null) {
                    threeFired = true
                    lastThreeAt = nowMs
                    return act
                }
                return null
            }
            return null
        } else {
            threeSince = -1L
            threeFired = false
        }

        // ⑤ 손바닥 펴기 — 다섯 손가락 모두 펴고 250ms 유지하면 한 번 발동
        if (gesture == HandTrigger.OPEN_PALM) {
            cancelPinch()
            if (openSince < 0L) {
                openSince = nowMs
                openFired = false
            }
            if (!openFired && nowMs - openSince >= OPEN_PALM_HOLD_MS && nowMs - lastPalmAt >= OPEN_PALM_COOLDOWN_MS) {
                val act = fire(HandTrigger.OPEN_PALM, cursor.x, cursor.y, nowMs)
                if (act != null) {
                    openFired = true
                    lastPalmAt = nowMs
                    return act
                }
                return null
            }
            return null
        } else {
            openSince = -1L
            openFired = false
        }

        // ⑥ 1.0.91 부터 집기(PINCH)는 맨 위 ⓪ 에서 처리한다 — 여기서는 다시 처리하지 않는다.
        return null
    }

    /** 트리거를 사용자가 정한 액션으로 바꾼다. NONE 이면 null(아무 동작도 하지 않는다) */
    fun mapped(trigger: HandTrigger, x: Float, y: Float, dir: Int = 0): HandAction? =
        when (map.actionFor(trigger)) {
            HandActionType.CLICK -> HandAction.Click(x, y)
            HandActionType.DOUBLE_CLICK -> HandAction.DoubleClick(x, y)
            HandActionType.DRAG -> HandAction.LongPress(x, y)
            HandActionType.SCROLL, HandActionType.SCROLL_DOWN -> HandAction.Scroll(if (dir != 0) dir else 1)
            HandActionType.SCROLL_UP -> HandAction.Scroll(if (dir != 0) dir else -1)
            HandActionType.BACK -> HandAction.Back
            HandActionType.HOME -> HandAction.Home
            HandActionType.WAKE_NOX -> HandAction.WakeNox
            HandActionType.NONE -> null
        }

    private fun cancelPinch() {
        if (pinchActive) {
            pinchActive = false
            pinchFired = false
            pinchStartCursor = null
            dragging = false
        }
    }

    private fun cancelPoseStates() {
        fistSince = -1L
        threeSince = -1L
        threeFired = false
        openSince = -1L
        openFired = false
        scrollAnchorY = null
        scrollStableSince = -1L
        scrollFired = false
        touchpadScroller.reset()
    }
}
