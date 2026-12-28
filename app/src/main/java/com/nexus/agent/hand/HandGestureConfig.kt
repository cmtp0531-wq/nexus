package com.nexus.agent.hand

import org.json.JSONObject

/**
 * 1.0.90 — 손가락 21개 관절(마디) 추적 + 나만의 손동작 매핑 (순수 Kotlin · Android 의존성 없음).
 *
 *  - [Finger] : 엄지(1~4)·검지(5~8)·중지(9~12)·약지(13~16)·새끼(17~20) 각 손가락의 4개 마디(MCP·PIP·DIP·TIP) 번호.
 *  - [FingerJointState] : 마디마다 굽힘 정도(0f=완전 굽힘 ~ 1f=완전 펴짐) + 펴짐/굽힘/까딱 상태.
 *  - [HandFingerTracker] : HandTouch v10 방식의 히스테리시스(1.0.91 완화: EXT_ON 0.48 / EXT_OFF 0.28 / CURL_BENT 0.28 / CURL_OPEN 0.48)로
 *    1프레임 흔들림 오발을 막고, 검지 까딱(INDEX_TAP)을 검출한다. 집기(PINCH) 자세에서는 검지 굽힘을 까딱으로 보지 않고
 *    집기를 우선한다.
 *  - [HandTrigger] (입력 6종) · [HandActionType] (출력 10종 — 1.0.92: 스크롤 위/아래 추가) · [HandGestureMap] (사용자 저장 JSON 매핑).
 *
 * 1.0.92 — 기본 제스처를 **상호 배타적**으로 재설계:
 *  - PINCH : 엄지-검지 맞닿음 + 중지·약지·소지 중 최소 2개가 펴졌거나 손바닥에서 분리 (주먹과 확실히 분리)
 *  - FIST  : 엄지 포함 네 손가락 모두 굽힘 (extendedCount == 0 · 네 손가락 bent)
 *  - TWO_FINGER_SCROLL : 검지+중지만 확실히 펴짐 + 약지·소지 확실히 굽힘
 *  - OPEN_PALM : 검지·중지·약지·소지 4개 모두 확실히 펴짐 (extendedCount == 4)
 *  - INDEX_TAP · THREE_FINGERS : 기본 매핑 NONE (원하는 사용자만 설정에서 켠다)
 */

enum class Finger(val korean: String, val mcp: Int, val pip: Int, val dip: Int, val tip: Int) {
    THUMB("엄지", 1, 2, 3, 4),
    INDEX("검지", 5, 6, 7, 8),
    MIDDLE("중지", 9, 10, 11, 12),
    RING("약지", 13, 14, 15, 16),
    PINKY("새끼", 17, 18, 19, 20);

    companion object {
        val ORDER: List<Finger> = listOf(THUMB, INDEX, MIDDLE, RING, PINKY)
    }
}

enum class Joint(val korean: String) { MCP("뿌리"), PIP("중간"), DIP("끝마디"), TIP("손끝") }

/** 한 손가락의 마디별 상태 — 값은 모두 0f(완전 굽힘) ~ 1f(완전 펴짐) */
data class FingerJointState(
    val finger: Finger,
    val mcp: Float,
    val pip: Float,
    val dip: Float,
    val tip: Float,
    val extended: Boolean,
    val bent: Boolean,
    val tapping: Boolean = false,
) {
    val joints: List<Float> get() = listOf(mcp, pip, dip, tip)
    fun value(joint: Joint): Float = when (joint) {
        Joint.MCP -> mcp
        Joint.PIP -> pip
        Joint.DIP -> dip
        Joint.TIP -> tip
    }
    /** 네 마디 평균 펴짐 정도 (0..1) */
    val extension: Float get() = (mcp + pip + dip + tip) / 4f
    /** 네 마디 평균 굽힘 정도 (0..1) */
    val curl: Float get() = 1f - extension
}

/** 한 프레임의 손 관절 스냅샷 — 설정 화면 실시간 미니 뷰와 제스처 판정이 함께 쓴다 */
data class HandJointSnapshot(
    val fingers: List<FingerJointState>,
    /** 지금 프레임에 인식된 손동작(트리거) — 없으면 null */
    val gesture: HandTrigger?,
    val pinchRatio: Float,
    val pinch: Boolean,
    /** 이번 프레임에 완성된 검지 까딱(굽혔다 60~600ms 안에 폄) */
    val indexTap: Boolean = false,
    /** 지금 검지를 굽히고 있는 중 (까딱 준비) */
    val indexTapping: Boolean = false,
    val timestampMs: Long = 0L,
    /** 1.0.91 — 어느 손인지 구분 라벨 ("왼손" · "오른손" · 기본 "") — 실시간 마디 미니 뷰에 표시 */
    val sideLabel: String = "",
    /** 1.0.92 — 이 프레임의 21개 랜드마크 (x,y,z 정규화) — 3D 프리뷰 · 특징 벡터 추출용 */
    val landmarks: List<HandPoint> = emptyList(),
    /** 1.0.92 — 3D worldLandmarks 기반 21개 관절 (예측 보정 후 · 미터 단위) — 3D 와이어프레임 프리뷰용 */
    val worldPoints: List<Vec3> = emptyList(),
    /** 1.0.92 — 가려져 예측 보정된 관절 표시 (worldPoints 와 같은 길이) */
    val predictedJoints: List<Boolean> = emptyList(),
    /** 1.0.92 — 3D 손바닥 평면 법선 (단위 벡터) */
    val palmNormal: Vec3? = null,
    /** 1.0.92 — 손바닥이 카메라 시선축에서 기운 각도(도 · 0 = 정면, 90 = 옆) */
    val tiltDeg: Float = 0f,
    /** 1.0.92 — 3D 각도 기준 손가락 5개 굽힘 각도(도) */
    val fingerBendDeg: List<Float> = emptyList(),
    /** 1.0.92 — 사용자 손 모양 등록용 20차원 특징 벡터 */
    val signature: List<Float> = emptyList(),
) {
    fun finger(f: Finger): FingerJointState =
        fingers.firstOrNull { it.finger == f } ?: FingerJointState(f, 0f, 0f, 0f, 0f, false, false)
    val gestureLabel: String get() = gesture?.label ?: "—"
}

/** 제스처 트리거(입력) 6종 */
enum class HandTrigger(val id: String, val label: String, val detail: String) {
    PINCH("PINCH", "엄지+검지 집기", "엄지와 검지를 집으면 바로 클릭 (중지·약지·소지 중 2개 이상 펴짐/분리 · 0.03초 이상 유지 시 즉시)"),
    INDEX_TAP("INDEX_TAP", "검지 까딱 (기본 꺼짐)", "검지를 굽혔다가 0.6초 안에 펴기 — 기본 매핑 없음(설정에서 켜기)"),
    TWO_FINGER_SCROLL("TWO_FINGER_SCROLL", "두 손가락 밀기 (스크롤)", "검지+중지만 펴고 약지·소지는 접은 채 위아래로 밀기"),
    THREE_FINGERS("THREE_FINGERS", "세 손가락 펴기 (기본 꺼짐)", "검지+중지+약지를 펴고 0.22초 유지 — 기본 매핑 없음(설정에서 켜기)"),
    FIST("FIST", "주먹 쥐기", "엄지 포함 네 손가락을 모두 접고 0.2초 이상 쥤다가 펴기"),
    OPEN_PALM("OPEN_PALM", "손바닥 펴기 (0.25초)", "검지·중지·약지·소지 네 손가락을 모두 펴고 0.25초 유지");

    companion object {
        val ALL: List<HandTrigger> = listOf(PINCH, INDEX_TAP, TWO_FINGER_SCROLL, THREE_FINGERS, FIST, OPEN_PALM)
        fun fromId(id: String?): HandTrigger? = ALL.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** 할당 가능한 액션(출력) 10종 — 1.0.92: 스크롤 위/아래(SCROLL_UP/SCROLL_DOWN) 추가 */
enum class HandActionType(val id: String, val label: String) {
    CLICK("CLICK", "클릭"),
    DOUBLE_CLICK("DOUBLE_CLICK", "더블 클릭"),
    DRAG("DRAG", "길게 눌러 드래그"),
    SCROLL("SCROLL", "스크롤"),
    SCROLL_UP("SCROLL_UP", "스크롤 위로"),
    SCROLL_DOWN("SCROLL_DOWN", "스크롤 아래로"),
    BACK("BACK", "뒤로가기"),
    HOME("HOME", "홈 화면"),
    WAKE_NOX("WAKE_NOX", "녹스 음성 부르기"),
    NONE("NONE", "사용 안 함");

    /** 이 액션을 커서 좌표와 함께 실행할 [HandAction] 으로 바꾼다 (NONE 이면 null) */
    fun toHandAction(x: Float, y: Float): HandAction? = when (this) {
        CLICK -> HandAction.Click(x, y)
        DOUBLE_CLICK -> HandAction.DoubleClick(x, y)
        DRAG -> HandAction.LongPress(x, y)
        SCROLL, SCROLL_DOWN -> HandAction.Scroll(1)
        SCROLL_UP -> HandAction.Scroll(-1)
        BACK -> HandAction.Back
        HOME -> HandAction.Home
        WAKE_NOX -> HandAction.WakeNox
        NONE -> null
    }

    companion object {
        val ALL: List<HandActionType> = listOf(CLICK, DOUBLE_CLICK, DRAG, SCROLL, SCROLL_UP, SCROLL_DOWN, BACK, HOME, WAKE_NOX, NONE)
        fun fromId(id: String?): HandActionType? = ALL.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/**
 * 1.0.90 — 나만의 손동작 매핑 (트리거 → 액션).
 * 기본값 (1.0.92 — 겹침·오작동 없는 상호 배타 4종 + 꺼 둔 2종):
 *   PINCH→CLICK · TWO_FINGER_SCROLL→SCROLL · FIST→BACK · OPEN_PALM→WAKE_NOX ·
 *   INDEX_TAP→NONE · THREE_FINGERS→NONE (원하는 사용자만 설정에서 켠다).
 * JSON 은 `{"PINCH":"CLICK",...}` 형태로 Settings `hand_gesture_map` 에 저장되고 계정 동기화된다.
 */
data class HandGestureMap(val bindings: Map<HandTrigger, HandActionType> = DEFAULT_BINDINGS) {
    fun actionFor(trigger: HandTrigger): HandActionType = bindings[trigger] ?: HandActionType.NONE

    fun with(trigger: HandTrigger, action: HandActionType): HandGestureMap =
        HandGestureMap(bindings + (trigger to action))

    fun toJson(): String {
        val o = JSONObject()
        HandTrigger.ALL.forEach { t -> o.put(t.id, actionFor(t).id) }
        return o.toString()
    }

    fun describe(trigger: HandTrigger): String = "${trigger.label} → ${actionFor(trigger).label}"

    companion object {
        val DEFAULT_BINDINGS: Map<HandTrigger, HandActionType> = mapOf(
            HandTrigger.PINCH to HandActionType.CLICK,
            HandTrigger.INDEX_TAP to HandActionType.NONE,
            HandTrigger.TWO_FINGER_SCROLL to HandActionType.SCROLL,
            HandTrigger.FIST to HandActionType.BACK,
            HandTrigger.THREE_FINGERS to HandActionType.NONE,
            HandTrigger.OPEN_PALM to HandActionType.WAKE_NOX,
        )
        val DEFAULT_JSON: String by lazy { HandGestureMap().toJson() }

        fun default(): HandGestureMap = HandGestureMap()

        /** 비어 있거나 깨진 JSON 이면 기본 매핑. 없는 트리거는 기본값으로 채운다 */
        fun fromJson(raw: String?): HandGestureMap {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || !t.startsWith("{")) return HandGestureMap()
            val o = runCatching { JSONObject(t) }.getOrNull() ?: return HandGestureMap()
            val m = DEFAULT_BINDINGS.toMutableMap()
            HandTrigger.ALL.forEach { trig ->
                HandActionType.fromId(o.optString(trig.id, ""))?.let { m[trig] = it }
            }
            return HandGestureMap(m)
        }

        fun clean(raw: String?): String = fromJson(raw).toJson()
    }
}

/**
 * 1.0.90 — 손가락 마디별 히스테리시스 추적기 (HandTouch v10 이식).
 *
 *  - 펴짐: 켤 때 [EXT_ON] 0.55 초과, 끌 때 [EXT_OFF] 0.30 아래로 내려가야 꺼진다.
 *  - 굽힘/까딱: [CURL_BENT] 0.20 아래면 굽힘 진입, [CURL_OPEN] 0.48 위면 펴짐(까딱 완료).
 *  - 검지 까딱(INDEX_TAP): 검지만 편 자세("point")에서 검지를 굽혔다가 60~600ms 안에 펴면 tap.
 *    굽힌 동안에는 다른 제스처(주먹 등)를 보류해 오발을 막는다.
 */
class HandFingerTracker {
    companion object {
        // 1.0.91 완화 — 자연스러운 손모양이 바로 잡히도록 (0.55/0.30/0.20/0.48 → 0.48/0.28/0.28/0.48)
        const val EXT_ON = 0.48f
        const val EXT_OFF = 0.28f
        const val CURL_BENT = 0.28f
        const val CURL_OPEN = 0.48f
        const val TAP_MIN_MS = 60L
        const val TAP_MAX_MS = 600L
        const val POINTING_AFTER_MS = 350L
        const val POINTING_MIN_MS = 150L
        const val MAX_BENT_HOLD_MS = 4000L
    }

    private val extOn = BooleanArray(Finger.ORDER.size)
    private val bentOn = BooleanArray(Finger.ORDER.size)
    private var indexBent = false
    private var indexBentAt = 0L
    private var pointSince = 0L
    private var lastPointAt = Long.MIN_VALUE / 4
    private var wasPointPose = false

    /** 1.0.92 — INDEX_TAP 매핑이 NONE(기본)이면 검지 까딱 판정을 끈다 — 주먹·집기 동작을 막지 않게 */
    var indexTapEnabled: Boolean = true
    /** 1.0.92 — 마지막 프레임에서 확실히 굽혀진 손가락 수(검지·중지·약지·소지) · 펴진 손가락 수 */
    var curledCount: Int = 0
        private set
    var extendedCount: Int = 0
        private set
    /** 1.0.92 — 지난 프레임의 계산된 제스처(트리거) — 프레임 간 중복 검사용 */
    var gesture: HandTrigger? = null
        private set

    var lastSnapshot: HandJointSnapshot? = null
        private set

    fun reset() {
        extOn.fill(false)
        bentOn.fill(false)
        indexBent = false
        indexBentAt = 0L
        pointSince = 0L
        lastPointAt = Long.MIN_VALUE / 4
        wasPointPose = false
        curledCount = 0
        extendedCount = 0
        gesture = null
        lastSnapshot = null
    }

    fun update(nowMs: Long, points: List<HandPoint>?): HandJointSnapshot? {
        if (points == null || !HandAirMath.isUsable(points)) {
            reset()
            return null
        }
        val rawJoints = Finger.ORDER.associateWith { HandAirMath.fingerJointValues(points, it) }
        val straight = Finger.ORDER.associateWith { HandAirMath.fingerStraight(points, it) }
        Finger.ORDER.forEachIndexed { i, f ->
            val s = straight.getValue(f)
            extOn[i] = if (extOn[i]) s > EXT_OFF else s > EXT_ON
            bentOn[i] = if (bentOn[i]) s < CURL_OPEN else s < CURL_BENT
        }

        val index = Finger.INDEX.ordinal
        val middle = Finger.MIDDLE.ordinal
        val ring = Finger.RING.ordinal
        val pinky = Finger.PINKY.ordinal
        val thumb = Finger.THUMB.ordinal

        val ratio = HandAirMath.pinchRatio(points)
        val fold = HandAirMath.foldRatio(points)
        val size = HandAirMath.palmSize(points)
        val pinch = ratio <= HandAirMath.PINCH_RATIO
        // 1.0.91 — 엄지·검지 끝이 가까워도 검지 끝이 손바닥 안에 감춰진 주먹 자세는 집기가 아니다 (indexTipDist ≥ 1.0 이면 집기)
        val indexOut = HandAirMath.dist(points[HandAirMath.WRIST], points[HandAirMath.INDEX_TIP]) / size
        // 1.0.92 — PINCH 는 엄지-검지가 맞닿고 + 중지·약지·소지 중 최소 2개가 펴졌거나 손바닥에서 분리돼 있어야 주먹과 확실히 구분된다
        val pinchOthersOpen = listOf(Finger.MIDDLE, Finger.RING, Finger.PINKY).count { f ->
            val i = f.ordinal
            extOn[i] || HandAirMath.dist(points[f.tip], points[HandAirMath.MIDDLE_MCP]) / size >= HandAirMath.PINCH_SEPARATED_RATIO
        }
        val pinchGesture = pinch && indexOut >= HandAirMath.PINCH_INDEX_OUT_MIN && pinchOthersOpen >= HandAirMath.PINCH_OTHER_MIN

        // ── 검지 까딱(INDEX_TAP) ── 검지 하나만 편 자세에서 검지를 굽혔다가 펴면 완성 (집기 자세에서는 보지 않는다)
        val pointPose = extOn[index] && !extOn[middle] && !extOn[ring] && !extOn[pinky]
        if (pointPose && !wasPointPose) pointSince = nowMs
        if (pointPose) lastPointAt = nowMs
        wasPointPose = pointPose
        val indexStraight = straight.getValue(Finger.INDEX)
        val wasPointing = (pointPose || nowMs - lastPointAt < POINTING_AFTER_MS) && nowMs - pointSince > POINTING_MIN_MS
        var indexTap = false
        if (!indexTapEnabled || pinch) {
            // 1.0.91 — 집기 자세에서 검지를 굽히는 것은 INDEX_TAP 이 아니다 (핀치 클릭과 이중 발동 방지)
            // 1.0.92 — INDEX_TAP 매핑이 NONE 이면 아예 판정하지 않는다
            indexBent = false
        } else {
            if (!indexBent && wasPointing && indexStraight < CURL_BENT) {
                indexBent = true
                indexBentAt = nowMs
            }
            if (indexBent) {
                if (indexStraight > CURL_OPEN) {
                    val held = nowMs - indexBentAt
                    indexBent = false
                    if (held in TAP_MIN_MS..TAP_MAX_MS) indexTap = true
                } else if (nowMs - indexBentAt > MAX_BENT_HOLD_MS) {
                    indexBent = false
                }
            }
        }

        val states = ArrayList<FingerJointState>(Finger.ORDER.size)
        Finger.ORDER.forEachIndexed { i, f ->
            val j = rawJoints.getValue(f)
            states += FingerJointState(
                finger = f,
                mcp = j[0], pip = j[1], dip = j[2], tip = j[3],
                extended = extOn[i],
                bent = bentOn[i],
                tapping = f == Finger.INDEX && indexBent,
            )
        }

        // 1.0.92 — 상호 배타 제스처 판정 (겹치고 헷갈리던 기본 동작 정리)
        //   OPEN_PALM: 검지·중지·약지·소지 4개 모두 확실히 펴짐 (extendedCount == 4)
        //   TWO_FINGER_SCROLL: 검지+중지 확실히 펴짐 + 약지·소지 확실히 굽힘
        //   THREE_FINGERS: 검지+중지+약지 펴짐 + 소지 굽힘 (기본 NONE)
        //   FIST: 엄지 포함 네 손가락 모두 굽힘 (extendedCount == 0 · 네 손가락 bent)
        val ext4 = (if (extOn[index]) 1 else 0) + (if (extOn[middle]) 1 else 0) + (if (extOn[ring]) 1 else 0) + (if (extOn[pinky]) 1 else 0)
        val bent4 = (if (bentOn[index]) 1 else 0) + (if (bentOn[middle]) 1 else 0) + (if (bentOn[ring]) 1 else 0) + (if (bentOn[pinky]) 1 else 0)
        extendedCount = ext4
        curledCount = bent4
        val fist = ext4 == 0 && bent4 == 4 && !extOn[thumb] && fold < HandAirMath.FIST_FOLD_MAX
        val two = extOn[index] && extOn[middle] && !extOn[ring] && !extOn[pinky] && bentOn[ring] && bentOn[pinky]
        val three = extOn[index] && extOn[middle] && extOn[ring] && !extOn[pinky] && bentOn[pinky]
        val open = ext4 == 4
        val gesture = when {
            pinchGesture -> HandTrigger.PINCH
            indexTap || indexBent -> HandTrigger.INDEX_TAP
            open -> HandTrigger.OPEN_PALM
            two -> HandTrigger.TWO_FINGER_SCROLL
            three -> HandTrigger.THREE_FINGERS
            fist -> HandTrigger.FIST
            else -> null
        }
        this.gesture = gesture
        val snap = HandJointSnapshot(
            fingers = states,
            gesture = gesture,
            pinchRatio = ratio,
            pinch = pinchGesture,
            indexTap = indexTap,
            indexTapping = indexBent,
            timestampMs = nowMs,
            landmarks = points,
        )
        lastSnapshot = snap
        return snap
    }
}
