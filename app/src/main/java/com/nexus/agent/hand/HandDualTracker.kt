package com.nexus.agent.hand

import com.nexus.agent.gaze.ScreenPoint
import kotlin.math.hypot

/**
 * 1.0.91 — 공중 손 제스처 양손(왼손/오른손) 2슬롯 추적 (순수 Kotlin · Android 의존성 없음).
 *
 *  - MediaPipe HandLandmarker 를 `setNumHands(2)` 로 두 손을 동시에 추적하고, `result.handednesses()` 로 왼손/오른손을 구분해
 *    각 손에 독립 커서(왼손 `L` · 오른손 `R`)를 준다.
 *  - 손마다 [HandDirectTracker](One Euro 필터) · [HandFingerTracker] · [HandIntentGuard] · [HandGestureDetector] · 커서 좌표 ·
 *    숨김 상태를 따로 가져, 두 손을 동시에 움직여도 커서 2개가 각자 손가락을 따라가고 클릭/제스처가 독립적으로 동작한다.
 *  - 한 손만 보이면 그 손의 커서만 표시하고, 안 보이는 손은 짧은 끊김 유예(300ms) 뒤 리셋되며
 *    0.5초([HandAirMath.HIDE_CURSOR_AFTER_MS]) 넘게 안 보이면 숨긴다.
 */

/** 사용자 기준 손 구분 */
enum class HandSide(val label: String, val korean: String) {
    LEFT("L", "왼손"),
    RIGHT("R", "오른손"),
}

/** MediaPipe 결과 한 손의 분류 정보 — handedness 라벨(모델 출력) + 이미지 x 좌표(손목) */
data class HandDetection(val handedness: String?, val x: Float)

object HandDualMath {
    /** 1.0.95 — handedness(왼손/오른손) 분류 점수가 이 값 이상인 검출만 손으로 채택한다 (1.0.94: 0.70 → 0.52 완화 — 실제 손이 걸러지지 않게) */
    const val MIN_HANDEDNESS_SCORE = 0.52f

    fun isConfidentHandedness(score: Float): Boolean = !score.isNaN() && score >= MIN_HANDEDNESS_SCORE

    /**
     * MediaPipe HandLandmarker 의 handedness 는 **미러(셀피) 입력을 가정**한다.
     * [HandAirService] 는 전면 카메라 원본(비반전) 프레임을 넣으므로 모델의 Left/Right 를 뒤집어 사용자 기준 손으로 바꾼다.
     * (모델 "Left" → 사용자 오른손 · 모델 "Right" → 사용자 왼손)
     */
    fun userSideOfLabel(mediaPipeLabel: String?): HandSide? = when (mediaPipeLabel?.trim()?.lowercase()) {
        "left" -> HandSide.RIGHT
        "right" -> HandSide.LEFT
        else -> null
    }

    /**
     * 라벨이 없거나 이상하면 이미지 x 로 추정한다.
     * 전면 카메라 원본(비반전) 이미지에서 오른쪽(x 큼)에 비친 손은 사용자의 왼손이다.
     */
    fun sideFromX(x: Float): HandSide = if (x >= 0.5f) HandSide.LEFT else HandSide.RIGHT

    /**
     * 이번 프레임 감지된 손들(최대 2)을 왼손/오른손 슬롯에 배정한다. 반환값은 side → detections 인덱스.
     *  - 한 손만 보여도 handedness(뒤집기)로 왼손/오른손 슬롯을 정확히 배정한다.
     *  - 두 손의 handedness 가 같게 나오면(중복) 이미지 x 가 큰 쪽(이미지 오른쪽)을 왼손, 작은 쪽을 오른손으로 분리한다.
     */
    fun assignSlots(detections: List<HandDetection>): Map<HandSide, Int> {
        if (detections.isEmpty()) return emptyMap()
        if (detections.size == 1) {
            val d = detections[0]
            val side = userSideOfLabel(d.handedness) ?: sideFromX(d.x)
            return mapOf(side to 0)
        }
        val a = detections[0]
        val b = detections[1]
        val sa = userSideOfLabel(a.handedness) ?: sideFromX(a.x)
        val sb = userSideOfLabel(b.handedness) ?: sideFromX(b.x)
        if (sa != sb) return mapOf(sa to 0, sb to 1)
        // 동일 handedness 중복 → 이미지 x 로 분리 (이미지 오른쪽 = 사용자 왼손)
        return if (a.x >= b.x) mapOf(HandSide.LEFT to 0, HandSide.RIGHT to 1)
        else mapOf(HandSide.LEFT to 1, HandSide.RIGHT to 0)
    }
}

/** 한 손 슬롯의 한 프레임 처리 결과 */
data class HandSlotResult(
    val side: HandSide,
    val cursor: ScreenPoint,
    /** 이 손의 커서를 화면에 표시해야 하는지 (손이 안 보이고 0.5초 지났으면 false) */
    val visible: Boolean,
    val snap: HandJointSnapshot? = null,
    val action: HandAction? = null,
    val movedPx: Float = 0f,
    val blocked: Boolean = false,
    /** 이번 프레임에 끊김 리셋(300ms 초과)이 일어났는지 — 서비스가 대기 링·진행률을 지운다 */
    val reset: Boolean = false,
)

/**
 * 1.0.91 — 한 손(왼손 또는 오른손)의 독립 추적 상태.
 *  - 손마다 자기만의 [HandDirectTracker](One Euro 필터) · [HandFingerTracker](마디 히스테리시스) · [HandIntentGuard](진입 게이트·핀치 잠금) ·
 *    [HandGestureDetector](제스처) · 커서 좌표 · 숨김 상태를 가진다 → 두 손을 동시에 써도 서로 간섭하지 않는다.
 *  - [process] 는 프레임마다 그 손의 포인트(없으면 null)를 받아 커서·스냅샷·액션을 돌려준다.
 *  - 진입 게이트(100ms/3프레임) 동안에는 커서를 손가락 위치로 미리 맞춰 두고 제스처·클릭만 보류한다(손을 들자마자 즉시 반응).
 *  - 손이 300ms([HandIntentGuard.LOST_GRACE_MS]) 넘게 사라지면 상태를 리셋하고, 500ms([HandAirMath.HIDE_CURSOR_AFTER_MS])
 *    넘게 안 보이면 hidden=true(커서 숨김). 다시 잡히면 즉시 hidden=false.
 *  - 커서 고정은 핀치 클릭 직후 [HandAirMath.CLICK_FREEZE_MS](100ms) 동안만 — 드래그·스크롤·주먹 등 다른 모션 중에도 커서는 손을 계속 따라간다.
 *
 * 1.0.92 — 3D 자세 예측·커스텀 손 모양 배선:
 *  - [pose3d] (`Hand3DPosePredictor`)가 worldLandmarks(있으면)로 가려진 관절을 예측·보정하고 3D 각도로 손가락 펴짐을 판정한다.
 *  - 스냅샷에 landmarks · worldPoints · predictedJoints · palmNormal · tiltDeg · fingerBendDeg · signature 를 실어
 *    설정 화면 3D 와이어프레임 프리뷰와 "내 손 모양 잡기" 캡처에 쓴다.
 *  - [customMatcher] (`CustomHandPoseMatcher`)가 사용자가 등록한 손 모양(포즈)과 유사도(코사인 ≥ 0.94 & 유클리드 ≤ 0.60)를
 *    비교해 220ms 유지되면 그 포즈의 액션을 실행한다. 기본 제스처가 발동한 프레임에는 suppress 로 이중 발동을 막는다.
 *  - [block] · process(headBlocked=true)는 머리/얼굴을 만지는 손을 **즉시** 차단한다 (커서 숨김 + 상태 리셋 + 제스처 무시).
 */
class HandSlot(val side: HandSide) {
    val direct = HandDirectTracker()
    val tracker = HandFingerTracker()
    val guard = HandIntentGuard()
    val detector = HandGestureDetector()
    /** 1.0.92 — 3D 관절 예측기 (worldLandmarks 기반 가려진 관절 보정 + 3D 각도) */
    val pose3d = Hand3DPosePredictor()
    /** 1.0.92 — 사용자 맞춤형 손 모양 실시간 매칭기 */
    val customMatcher = CustomHandPoseMatcher()

    var cursorPos: ScreenPoint = ScreenPoint(0f, 0f)
        private set
    var hidden: Boolean = true
        private set
    var lastClickAt: Long = Long.MIN_VALUE / 4
        private set
    /** 1.0.92 — 이 손의 마지막 20차원 손 모양 특징 벡터 ("내 손 모양 잡기" 캡처용) */
    var lastSignature: List<Float> = emptyList()
        private set

    private var lastSeenAt: Long = -1L
    private var lostResetDone: Boolean = false
    private var neverSeenSince: Long = 0L
    private var lastEnrichedSnap: HandJointSnapshot? = null

    /** 처음 상태(서비스 시작·재바인딩): 커서를 화면 중앙에 두고 숨긴다 */
    fun resetAt(center: ScreenPoint, hide: Boolean = true) {
        resetAllState()
        cursorPos = center
        hidden = hide
        lastSeenAt = -1L
        lostResetDone = false
        neverSeenSince = 0L
        lastClickAt = Long.MIN_VALUE / 4
    }

    /** "지금 손 위치를 화면 중앙으로 맞추기": 추적 상태를 비우고 커서를 중앙에 표시한다 */
    fun recenter(center: ScreenPoint) {
        resetAllState()
        cursorPos = center
        hidden = false
        lastSeenAt = -1L
        lostResetDone = false
        neverSeenSince = 0L
        lastClickAt = Long.MIN_VALUE / 4
    }

    private fun resetAllState() {
        guard.reset()
        tracker.reset()
        detector.reset()
        direct.reset()
        pose3d.reset()
        customMatcher.reset()
        lastSignature = emptyList()
        lastEnrichedSnap = null
    }

    /**
     * 1.0.92 — 머리/얼굴을 만지는 손 등 즉시 차단 — 커서를 바로 숨기고 추적·제스처 상태를 모두 비운다.
     * (process(headBlocked=true) 와 같은 가지를 타는 편의 함수)
     */
    fun block(nowMs: Long): HandSlotResult = process(nowMs, null, 0f, 0f, 0f, null, headBlocked = true)

    /**
     * 1.0.95 — 손 구조 검증(isPlausibleHand · isPlausibleHand3D · allJointsCollapsed)에 연속 4회 실패했을 때
     * holdMs 유예를 기다리지 않고 그 슬롯을 즉시 초기화하고 커서를 숨긴다 (오탐 잔류 방지).
     */
    fun evict(): HandSlotResult {
        resetAllState()
        hidden = true
        lastSeenAt = -1L
        lostResetDone = false
        neverSeenSince = 0L
        return HandSlotResult(side, cursorPos, visible = false, reset = true)
    }

    /** 테스트용 — 핀치 클릭 직후 고정 시각을 직접 설정할 때 쓴다 */
    fun markClickedAt(nowMs: Long) {
        lastClickAt = nowMs
    }

    fun process(
        nowMs: Long,
        pts: List<HandPoint>?,
        screenW: Float,
        screenH: Float,
        sensitivity: Float,
        world: List<Vec3>? = null,
        headBlocked: Boolean = false,
    ): HandSlotResult {
        val before = cursorPos
        // 1.0.92 — 머리/얼굴 제외 박스에 닿은 손: 그 프레임 즉시 차단 (커서 숨김 + 제스처·클릭 전면 무시)
        if (headBlocked) {
            resetAllState()
            hidden = true
            return HandSlotResult(side, cursorPos, false, blocked = true)
        }
        if (!HandAirMath.isUsable(pts) || pts == null) {
            // ── 이 손이 안 보이는 프레임 ──
            if (lastSeenAt < 0L) {
                if (neverSeenSince == 0L) neverSeenSince = nowMs
                if (nowMs - neverSeenSince >= HandAirMath.HIDE_CURSOR_AFTER_MS) hidden = true
                return HandSlotResult(side, cursorPos, !hidden)
            }
            val gone = nowMs - lastSeenAt
            // 300ms 미만의 짧은 끊김(1~2프레임 가림)은 직전 상태 유지 (커서·마지막 스냅샷 그대로)
            if (gone < HandIntentGuard.LOST_GRACE_MS) {
                return HandSlotResult(side, cursorPos, !hidden, snap = lastEnrichedSnap ?: tracker.lastSnapshot?.copy(sideLabel = side.korean))
            }
            var didReset = false
            if (!lostResetDone) {
                lostResetDone = true
                didReset = true
                guard.onHandLost()
                tracker.reset()
                detector.reset()
                direct.reset()
                pose3d.reset()
                customMatcher.reset()
                lastSignature = emptyList()
                lastEnrichedSnap = null
            }
            if (gone >= HandAirMath.HIDE_CURSOR_AFTER_MS) hidden = true
            return HandSlotResult(side, cursorPos, !hidden, reset = didReset)
        }

        // ── 이 손이 보이는 프레임 ──
        neverSeenSince = 0L
        lastSeenAt = nowMs
        lostResetDone = false
        if (hidden) hidden = false // 손이 다시 인식되면 이 손의 커서를 즉시 표시
        if (HandAirMath.isTrackingBlocked(pts)) {
            guard.onHandLost()
            tracker.reset()
            detector.reset()
            direct.reset()
            pose3d.reset()
            customMatcher.reset()
            lastSignature = emptyList()
            lastEnrichedSnap = null
            hidden = true
            return HandSlotResult(side, cursorPos, false, blocked = true)
        }

        // 1.0.92 — INDEX_TAP 이 NONE(기본)이면 검지 까딱 판정을 꺼서 주먹·집기 동작을 막지 않는다
        tracker.indexTapEnabled = detector.map.actionFor(HandTrigger.INDEX_TAP) != HandActionType.NONE
        val snap = tracker.update(nowMs, pts)?.copy(sideLabel = side.korean)
        // 1.0.92 — 3D 자세 예측(가려진 관절 보정·3D 각도) + 20차원 손 모양 특징 벡터
        val pose = if (world != null && world.size >= HandAirMath.LANDMARK_COUNT) pose3d.update(nowMs, world) else null
        val signature = if (snap != null) HandPoseSignature.extract(pts, world, pose) else emptyList()
        lastSignature = signature
        val enriched = snap?.copy(
            landmarks = pts,
            worldPoints = pose?.joints ?: world?.take(HandAirMath.LANDMARK_COUNT)?.toList().orEmpty(),
            predictedJoints = pose?.predicted?.toList().orEmpty(),
            palmNormal = pose?.palmNormal,
            tiltDeg = pose?.tiltDeg ?: 0f,
            fingerBendDeg = pose?.fingerBendDeg?.toList().orEmpty(),
            signature = signature,
        )
        if (enriched != null) lastEnrichedSnap = enriched
        val tip = pts[HandAirMath.INDEX_TIP]
        val clickFreeze = nowMs - lastClickAt < HandAirMath.CLICK_FREEZE_MS
        // 1.0.91 — 직접 손가락 추적: 검지 끝이 가리키는 절대 위치 그대로 (핀치 클릭 직후에만 잠깐 고정)
        val predicted = direct.update(nowMs, tip.x, tip.y, screenW, screenH, sensitivity, freeze = clickFreeze)

        if (!guard.onHand(nowMs)) {
            // 진입 게이트(100ms/3프레임): 커서는 손가락 위치로 미리 맞춰 두되 제스처·클릭만 보류
            cursorPos = predicted
            return HandSlotResult(
                side = side, cursor = predicted, visible = !hidden, snap = enriched,
                movedPx = hypot(predicted.x - before.x, predicted.y - before.y),
            )
        }

        val ratio = HandAirMath.pinchRatio(pts)
        val intent = guard.update(nowMs, ratio, predicted, cursorPos, frozen = false)
        val next = intent.cursor
        cursorPos = next
        // 1.0.94 — 화면 높이를 넘겨 노트북 터치패드식 거리 비례 연속 스크롤(ScrollDelta)을 받는다
        val action = detector.detect(nowMs, pts, enriched, next, blocked = false, screenHeightPx = screenH)
        // 1.0.92 — 기본 제스처가 발동하지 않은 프레임에만 커스텀 손 모양(포즈) 매칭을 시도한다
        val finalAction: HandAction? = if (action != null) {
            customMatcher.suppress()
            action
        } else {
            customMatcher.update(nowMs, signature, next)
        }
        when (finalAction) {
            is HandAction.Click, is HandAction.DoubleClick, is HandAction.LongPress -> lastClickAt = nowMs
            else -> {}
        }
        return HandSlotResult(
            side = side,
            cursor = next,
            visible = !hidden,
            snap = enriched,
            action = finalAction,
            movedPx = hypot(next.x - before.x, next.y - before.y),
        )
    }
}
