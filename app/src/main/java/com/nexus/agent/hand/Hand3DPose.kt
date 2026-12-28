package com.nexus.agent.hand

import com.nexus.agent.gaze.ScreenPoint
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.92 — 3D 손 자세 예측 · 3D 각도 판정 · 사용자 맞춤형 손 모양(커스텀 포즈) (순수 Kotlin · Android 의존성 없음).
 *
 *  - [Vec3] : 3D 벡터. MediaPipe `worldLandmarks()`(실제 미터 단위 3D x, y, z · 손 중심이 원점)를 그대로 담는다.
 *  - [Hand3DPoseMath] : 3D 손바닥 평면 법선(`WRIST`·`INDEX_MCP`·`PINKY_MCP` 외적)으로 손의 기울기를 잰다.
 *    3D 관절 각도(MCP·PIP·DIP 의 내적 각도)로 손가락 펴짐/굽힘을 판정해 손이 카메라 쪽으로 기울어져도 2D 투영 왜곡 없이 정확하다.
 *  - [Hand3DPosePredictor] : 카메라에서 손이 기울거나 손가락이 다른 손가락/손바닥 뒤로 가려져(z 깊이 겹침 · 관절 길이 급감)
 *    위치가 찌그러질 때, 이전 프레임 3D 관절 속도(EMA)와 고정 뼈대 길이 제약(|자식-부모| = 기준 뼈 길이)으로
 *    가려진 관절의 3D 좌표를 예측·보정한다. 보정한 관절은 `predicted[j] = true` 로 표시한다.
 *  - [HandPoseSignature] : 손 크기·위치·회전에 무관한 20차원 불변 특징 벡터 — 5개 손가락의 MCP·PIP 굽힘 각도(10) +
 *    손가락 끝 간 정규화 거리 비율 5종(엄지-검지·엄지-중지·엄지-약지·엄지-소지·검지-중지) + 펴짐 상태 5.
 *  - [HandPoseMatcher] : 코사인 유사도(≥ 0.94) & 유클리드 거리(≤ 0.60) 로 같은 손 모양인지 판정.
 *  - [CustomHandPose] · [CustomHandPoseMatcher] : 사용자가 직접 찍어 등록한 손 모양(포즈) 목록과 실시간 매칭(220ms 유지 → 액션 실행).
 *  - [Hand3DProjection] : 설정 화면 3D 와이어프레임 프리뷰용 원근 투영(깊이별 선 굵기·관절 크기).
 */

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-6f) Vec3(0f, 0f, 0f) else Vec3(x / l, y / l, z / l)
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        fun of(p: HandPoint) = Vec3(p.x, p.y, p.z)
        fun dist(a: Vec3, b: Vec3): Float = (a - b).length()
        /** 두 벡터 사이 각도(도) — 0(같은 방향) ~ 180(반대 방향). 3D 내적 기반이라 회전에 불변 */
        fun angleDeg(a: Vec3, b: Vec3): Float {
            val na = a.normalized()
            val nb = b.normalized()
            if (na.length() < 0.5f || nb.length() < 0.5f) return 0f
            return Math.toDegrees(acos(na.dot(nb).coerceIn(-1f, 1f).toDouble())).toFloat()
        }
    }
}

/** 3D 관절 각도로 잰 손가락 5개(엄지·검지·중지·약지·새끼 순서)의 굽힘·폄 상태 */
class Finger3DAngles(
    /** MCP 관절 각도(도) — 손목→MCP 와 MCP→PIP 사이 */
    val mcpDeg: FloatArray,
    /** PIP 관절 각도(도) */
    val pipDeg: FloatArray,
    /** DIP(엄지는 IP) 관절 각도(도) */
    val dipDeg: FloatArray,
    /** 손가락 전체 굽힘 합(도) — 0 = 곧게 폄, 클수록 접힘 */
    val bendDeg: FloatArray,
    /** 3D 각도 기준 펴짐 여부 (bendDeg ≤ EXTEND_BEND_MAX_DEG) */
    val extended: BooleanArray,
)

object Hand3DPoseMath {
    /** 이 각도(도) 이하로 곧으면 펴진 손가락으로 본다 */
    const val EXTEND_BEND_MAX_DEG = 55f
    const val FINGER_COUNT = 5

    /** Finger.ORDER(엄지·검지·중지·약지·새끼) 순서의 관절 4개 [뿌리, 중간, 끝마디, 손끝] */
    val FINGER_JOINTS: Array<IntArray> = arrayOf(
        intArrayOf(HandAirMath.THUMB_CMC, HandAirMath.THUMB_MCP, HandAirMath.THUMB_IP, HandAirMath.THUMB_TIP),
        intArrayOf(HandAirMath.INDEX_MCP, HandAirMath.INDEX_PIP, HandAirMath.INDEX_DIP, HandAirMath.INDEX_TIP),
        intArrayOf(HandAirMath.MIDDLE_MCP, HandAirMath.MIDDLE_PIP, HandAirMath.MIDDLE_DIP, HandAirMath.MIDDLE_TIP),
        intArrayOf(HandAirMath.RING_MCP, HandAirMath.RING_PIP, HandAirMath.RING_DIP, HandAirMath.RING_TIP),
        intArrayOf(HandAirMath.PINKY_MCP, HandAirMath.PINKY_PIP, HandAirMath.PINKY_DIP, HandAirMath.PINKY_TIP),
    )

    /** 3D 손바닥 평면 법선 (WRIST→INDEX_MCP × WRIST→PINKY_MCP, 단위 벡터) */
    fun palmNormal(joints: List<Vec3>): Vec3 {
        if (joints.size < HandAirMath.LANDMARK_COUNT) return Vec3.ZERO
        val a = joints[HandAirMath.INDEX_MCP] - joints[HandAirMath.WRIST]
        val b = joints[HandAirMath.PINKY_MCP] - joints[HandAirMath.WRIST]
        return a.cross(b).normalized()
    }

    /** 손바닥 법선이 카메라 시선축(z)에서 기운 각도(도) — 0° = 손바닥을 카메라로 정면, 90° = 완전 옆 */
    fun tiltDeg(normal: Vec3): Float {
        val n = normal.normalized()
        if (n.length() < 0.5f) return 90f
        val a = Vec3.angleDeg(n, Vec3(0f, 0f, 1f))
        return min(a, 180f - a).coerceIn(0f, 90f)
    }

    /** 3D 관절 좌표에서 손가락 5개의 MCP·PIP·DIP 각도와 굽힘 합·펴짐 여부를 계산한다 */
    fun fingerAngles(joints: List<Vec3>): Finger3DAngles {
        val mcp = FloatArray(FINGER_COUNT)
        val pip = FloatArray(FINGER_COUNT)
        val dip = FloatArray(FINGER_COUNT)
        val bend = FloatArray(FINGER_COUNT)
        val ext = BooleanArray(FINGER_COUNT)
        if (joints.size < HandAirMath.LANDMARK_COUNT) return Finger3DAngles(mcp, pip, dip, bend, ext)
        val wrist = joints[HandAirMath.WRIST]
        for (f in 0 until FINGER_COUNT) {
            val j = FINGER_JOINTS[f]
            val root = joints[j[0]]
            val p1 = joints[j[1]]
            val p2 = joints[j[2]]
            val p3 = joints[j[3]]
            val b0 = p1 - root
            val b1 = p2 - p1
            val b2 = p3 - p2
            // MCP 굽힘: 손목→뿌리(CMC/MCP) 뼈와 뿌리→PIP 뼈 사이 각도
            mcp[f] = Vec3.angleDeg(root - wrist, b0)
            pip[f] = Vec3.angleDeg(b0, b1)
            dip[f] = Vec3.angleDeg(b1, b2)
            bend[f] = (mcp[f] + pip[f] + dip[f]).coerceAtMost(360f)
            ext[f] = bend[f] <= EXTEND_BEND_MAX_DEG
        }
        return Finger3DAngles(mcp, pip, dip, bend, ext)
    }
}

/** 한 프레임 3D 손 자세 — 원본 3D 관절 · 가려짐 예측 보정 결과 · 법선 · 기울기 · 손가락 각도 */
class HandPose3D(
    /** 보정된 21개 3D 관절 (worldLandmarks 와 같은 미터 단위) */
    val joints: List<Vec3>,
    /** 입력 원본 21개 */
    val raw: List<Vec3>,
    /** 관절별 가려짐 판정 + 예측 보정 여부 */
    val predicted: BooleanArray,
    /** 3D 손바닥 평면 법선 (단위 벡터) */
    val palmNormal: Vec3,
    /** 손바닥이 카메라 시선축에서 기운 각도(도 · 0 = 정면, 90 = 옆) */
    val tiltDeg: Float,
    /** 손가락 5개 전체 굽힘 각도(도) */
    val fingerBendDeg: FloatArray,
    /** 손가락 5개 펴짐 여부 (3D 각도 기준 — 손이 기울어져도 2D 투영 왜곡 없음) */
    val extended: BooleanArray,
    /** 손가락별 MCP·PIP·DIP 각도 */
    val angles: Finger3DAngles,
)

/**
 * 1.0.92 — 3D 관절 예측기 (`worldLandmarks` · 미터 단위).
 *  - 첫 프레임에서 관절별 기준 뼈 길이(`refBone[자식]` = |자식 - 부모|)를 잡는다.
 *  - 매 프레임 관절 길이가 기준의 [OCCLUSION_BONE_RATIO](0.72) 아래로 급감하거나, 손바닥 평면에서
 *    [BEHIND_PALM_DEPTH](3.5cm) 넘게 벗어나면서 뼈가 0.92배 아래로 찌그러지면(z 깊이 겹침) 그 관절을 가려진 것으로 본다.
 *  - 가려진 관절은 이전 프레임 관절 + 관절 속도(EMA) 예측으로 방향을 잡고, **고정 뼈대 길이 제약**으로
 *    `corrected[자식] = corrected[부모] + 방향 × refBone[자식]` 보정한다. `predicted[자식] = true`.
 *  - 기준 뼈 길이는 가려지지 않고 정상 범위(0.85~1.20배)인 관측으로만 천천히(0.08) 갱신한다.
 */
class Hand3DPosePredictor(
    private val occlusionBoneRatio: Float = OCCLUSION_BONE_RATIO,
    private val boneRefEma: Float = BONE_REF_EMA,
    private val velEma: Float = VEL_EMA,
    private val behindPalmDepth: Float = BEHIND_PALM_DEPTH,
    private val maxPredictMs: Float = MAX_PREDICT_MS,
) {
    companion object {
        const val JOINT_COUNT = 21
        /** 관절 길이가 기준 뼈 길이의 이 비율 아래로 급감하면 가려짐/찌그러짐 */
        const val OCCLUSION_BONE_RATIO = 0.72f
        /** 기준 뼈 길이 갱신 EMA 계수 */
        const val BONE_REF_EMA = 0.08f
        /** 관절 속도 EMA 계수 */
        const val VEL_EMA = 0.6f
        /** 손바닥 평면에서 이 거리(미터) 넘게 벗어나고 뼈가 함께 찌그러지면 z 깊이 겹침으로 본다 */
        const val BEHIND_PALM_DEPTH = 0.035f
        /** 예측 외삽 최대 시간 (ms) */
        const val MAX_PREDICT_MS = 120f
        /** 기준 뼈 길이를 갱신해도 되는 관측 비율 범위 */
        const val BONE_UPDATE_MIN_RATIO = 0.85f
        const val BONE_UPDATE_MAX_RATIO = 1.20f
        /** 관절 속도 상한 (m/s) — 이상치 외삽 방지 */
        const val MAX_JOINT_SPEED_M_S = 4f

        /** 뼈대 부모 관절 (parent[j] < j — 0=손목 루트) */
        val PARENT: IntArray = intArrayOf(-1, 0, 1, 2, 3, 0, 5, 6, 7, 0, 9, 10, 11, 9, 13, 14, 15, 13, 17, 18, 19)
    }

    private var refBone = FloatArray(0)
    private var prev: List<Vec3> = emptyList()
    private val vel = Array(JOINT_COUNT) { Vec3.ZERO }
    private var lastAt = 0L

    val hasReference: Boolean get() = refBone.isNotEmpty()

    fun reset() {
        refBone = FloatArray(0)
        prev = emptyList()
        for (i in 0 until JOINT_COUNT) vel[i] = Vec3.ZERO
        lastAt = 0L
    }

    /** 참조용 — 현재 관절별 기준 뼈 길이(미터) */
    fun referenceBone(joint: Int): Float = refBone.getOrElse(joint) { 0f }

    /**
     * 한 프레임 3D 관절을 갱신한다. [world] 가 없거나 21개가 아니면 null.
     */
    fun update(nowMs: Long, world: List<Vec3>?): HandPose3D? {
        if (world == null || world.size < JOINT_COUNT) return null
        val raw = world.subList(0, JOINT_COUNT).toList()
        val normal = Hand3DPoseMath.palmNormal(raw)
        val tilt = Hand3DPoseMath.tiltDeg(normal)
        if (refBone.isEmpty() || prev.isEmpty()) {
            // 첫 프레임 — 기준 뼈 길이를 잡고 그대로 돌려준다 (예측 보정 없음)
            refBone = FloatArray(JOINT_COUNT) { j -> if (PARENT[j] < 0) 0f else Vec3.dist(raw[j], raw[PARENT[j]]) }
            prev = raw
            lastAt = nowMs
            for (i in 0 until JOINT_COUNT) vel[i] = Vec3.ZERO
            val angles = Hand3DPoseMath.fingerAngles(raw)
            return HandPose3D(raw, raw, BooleanArray(JOINT_COUNT), normal, tilt, angles.bendDeg, angles.extended, angles)
        }
        val dtMs = if (lastAt <= 0L) 33f else (nowMs - lastAt).coerceIn(8L, 120L).toFloat()
        lastAt = nowMs
        val dtSec = dtMs / 1000f
        val corrected = raw.toMutableList()
        val predicted = BooleanArray(JOINT_COUNT)
        val wrist = raw[HandAirMath.WRIST]

        // ① 가려짐 판정 + 예측/보정 (parent[j] < j 라 앞에서부터 처리하면 보정된 부모를 바로 쓴다)
        for (j in 1 until JOINT_COUNT) {
            val p = PARENT[j]
            val curLen = Vec3.dist(raw[j], raw[p])
            val ref = refBone[j]
            val collapsed = ref > 1e-5f && curLen < ref * occlusionBoneRatio
            val signed = (raw[j] - wrist).dot(normal)
            val behind = j >= HandAirMath.INDEX_MCP && abs(signed) > behindPalmDepth && curLen < ref * 0.92f
            if (collapsed || behind) {
                val prevJ = prev.getOrNull(j) ?: raw[j]
                val prevP = prev.getOrNull(p) ?: raw[p]
                val parentPoint = if (predicted[p]) corrected[p] else raw[p]
                val prevDir = (prevJ - prevP).normalized()
                val curDir = (raw[j] - raw[p]).normalized()
                var dir = if (prevDir.length() > 0.5f) prevDir else curDir
                if (dir.length() < 0.5f) dir = Vec3(0f, -1f, 0f)
                // 이전 프레임 관절 속도(EMA) 외삽 방향 — 뼈가 찌그러진(collapsed) 경우엔 직전 뼈 방향을 이어 간다
                val guess = prevJ + vel[j] * (dtMs.coerceAtMost(maxPredictMs) / 1000f)
                val guessDir = (guess - parentPoint).normalized()
                val useDir = if (!collapsed && guessDir.length() > 0.5f) guessDir else dir
                // 고정 뼈대 길이 제약: |corrected[j] - 부모| = 기준 뼈 길이
                corrected[j] = parentPoint + useDir * ref
                predicted[j] = true
            }
        }

        // ② 기준 뼈 길이 갱신 — 가려지지 않고 정상 범위인 관측만
        for (j in 1 until JOINT_COUNT) {
            if (predicted[j]) continue
            val curLen = Vec3.dist(raw[j], raw[PARENT[j]])
            val ref = refBone[j]
            if (ref > 1e-5f && curLen >= ref * BONE_UPDATE_MIN_RATIO && curLen <= ref * BONE_UPDATE_MAX_RATIO) {
                refBone[j] = ref + (curLen - ref) * boneRefEma
            }
        }

        // ③ 관절 속도 EMA (보정된 좌표 기준 — 다음 프레임 예측에 쓴다)
        for (j in 0 until JOINT_COUNT) {
            val inst = (corrected[j] - prev[j]) * (1f / dtSec)
            vel[j] = vel[j] + (inst - vel[j]) * velEma
            val sp = vel[j].length()
            if (sp > MAX_JOINT_SPEED_M_S) vel[j] = vel[j] * (MAX_JOINT_SPEED_M_S / sp)
        }
        prev = corrected.toList()
        val angles = Hand3DPoseMath.fingerAngles(corrected)
        return HandPose3D(corrected, raw, predicted, normal, tilt, angles.bendDeg, angles.extended, angles)
    }
}

/**
 * 1.0.92 — 사용자 맞춤형 손 모양 특징 벡터 (20차원 · 손 크기·위치·회전 불변).
 *  [0..9]  : 5개 손가락(엄지·검지·중지·약지·새끼) MCP·PIP 굽힘 각도 / 180
 *  [10..14]: 손가락 끝 정규화 거리 비율 / 2.5 — 엄지-검지 · 엄지-중지 · 엄지-약지 · 엄지-소지 · 검지-중지
 *  [15..19]: 펴짐 상태 — 펴짐 1.0 / 굽힘 0.15
 */
object HandPoseSignature {
    const val DIM = 20
    const val FINGER_COUNT = 5
    const val EXTENDED_ON = 1f
    const val EXTENDED_OFF = 0.15f
    const val DISTANCE_SCALE = 2.5f
    val TIP_PAIRS: Array<IntArray> = arrayOf(
        intArrayOf(HandAirMath.THUMB_TIP, HandAirMath.INDEX_TIP),
        intArrayOf(HandAirMath.THUMB_TIP, HandAirMath.MIDDLE_TIP),
        intArrayOf(HandAirMath.THUMB_TIP, HandAirMath.RING_TIP),
        intArrayOf(HandAirMath.THUMB_TIP, HandAirMath.PINKY_TIP),
        intArrayOf(HandAirMath.INDEX_TIP, HandAirMath.MIDDLE_TIP),
    )

    /** 3D 관절(pose · world 우선) 또는 HandPoint(x,y,z) 에서 20차원 특징 벡터를 뽑는다. 입력이 없으면 빈 목록 */
    fun extract(points: List<HandPoint>? = null, world: List<Vec3>? = null, pose: HandPose3D? = null): List<Float> {
        val joints3: List<Vec3> = when {
            pose != null && pose.joints.size >= HandAirMath.LANDMARK_COUNT -> pose.joints
            world != null && world.size >= HandAirMath.LANDMARK_COUNT -> world.subList(0, HandAirMath.LANDMARK_COUNT).toList()
            points != null && points.size >= HandAirMath.LANDMARK_COUNT -> points.take(HandAirMath.LANDMARK_COUNT).map { Vec3(it.x, it.y, it.z) }
            else -> return emptyList()
        }
        val palm = Vec3.dist(joints3[HandAirMath.WRIST], joints3[HandAirMath.MIDDLE_MCP]).coerceAtLeast(1e-5f)
        val angles = pose?.angles ?: Hand3DPoseMath.fingerAngles(joints3)
        val out = FloatArray(DIM)
        for (f in 0 until FINGER_COUNT) {
            out[f * 2] = (angles.mcpDeg[f] / 180f).coerceIn(0f, 1f)
            out[f * 2 + 1] = (angles.pipDeg[f] / 180f).coerceIn(0f, 1f)
        }
        for (k in TIP_PAIRS.indices) {
            val d = Vec3.dist(joints3[TIP_PAIRS[k][0]], joints3[TIP_PAIRS[k][1]]) / palm
            out[10 + k] = (d / DISTANCE_SCALE).coerceIn(0f, 1f)
        }
        for (f in 0 until FINGER_COUNT) out[15 + f] = if (angles.extended[f]) EXTENDED_ON else EXTENDED_OFF
        return out.toList()
    }
}

/** 1.0.92 — 손 모양 유사도(코사인 ≥ 0.94 & 유클리드 ≤ 0.60) */
object HandPoseMatcher {
    const val COSINE_MIN = 0.94f
    const val EUCLID_MAX = 0.60f

    fun cosine(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val den = sqrt(na) * sqrt(nb)
        return if (den <= 1e-9f) 0f else dot / den
    }

    fun euclid(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || a.size != b.size) return Float.MAX_VALUE
        var s = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            s += d * d
        }
        return sqrt(s)
    }

    fun matches(a: List<Float>?, b: List<Float>?): Boolean {
        if (a == null || b == null || a.isEmpty() || a.size != b.size) return false
        return cosine(a, b) >= COSINE_MIN && euclid(a, b) <= EUCLID_MAX
    }

    /** 켜져 있는 커스텀 포즈 중 임계치를 통과하는 가장 비슷한 것 (코사인 최대 → 유클리드 최소) */
    fun bestMatch(signature: List<Float>?, poses: List<CustomHandPose>): CustomHandPose? {
        if (signature == null || signature.isEmpty()) return null
        var best: CustomHandPose? = null
        var bestCos = -1f
        var bestEuclid = Float.MAX_VALUE
        for (p in poses) {
            if (!p.enabled || p.signature.size != signature.size) continue
            val c = cosine(signature, p.signature)
            val e = euclid(signature, p.signature)
            if (c >= COSINE_MIN && e <= EUCLID_MAX) {
                if (c > bestCos + 1e-5f || (abs(c - bestCos) <= 1e-5f && e < bestEuclid)) {
                    best = p
                    bestCos = c
                    bestEuclid = e
                }
            }
        }
        return best
    }
}

/**
 * 1.0.92 — 사용자가 직접 카메라 앞에서 찍어 등록한 손 모양(커스텀 포즈).
 *  - [signature] : [HandPoseSignature.extract] 의 20차원 특징 벡터
 *  - [action] : 이 모양을 220ms 유지하면 실행할 액션 (HandActionType → 런타임 HandAction 으로 변환)
 *  - JSON 배열로 `Settings.handCustomPosesJson`(키 `hand_custom_poses`)에 저장·계정 동기화된다.
 */
data class CustomHandPose(
    val id: String,
    val name: String,
    val signature: List<Float>,
    val action: HandActionType = HandActionType.CLICK,
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("action", action.id)
        o.put("enabled", enabled)
        val arr = JSONArray()
        signature.forEach { arr.put(it.toDouble()) }
        o.put("signature", arr)
        return o
    }

    /** 이 포즈의 액션을 커서 좌표와 함께 실행할 HandAction 으로 바꾼다 (NONE 이면 null) */
    fun toHandAction(x: Float, y: Float): HandAction? = action.toHandAction(x, y)

    companion object {
        const val MAX_POSES = 24
        const val MAX_NAME_LENGTH = 40

        fun parse(o: JSONObject?): CustomHandPose? {
            o ?: return null
            val id = o.optString("id", "").trim().take(64)
            val name = o.optString("name", "").trim().take(MAX_NAME_LENGTH)
            if (id.isEmpty() || name.isEmpty()) return null
            val arr = o.optJSONArray("signature") ?: return null
            if (arr.length() != HandPoseSignature.DIM) return null
            val sig = ArrayList<Float>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.optDouble(i, Double.NaN).toFloat()
                if (v.isNaN() || v.isInfinite()) return null
                sig += v.coerceIn(0f, 1f)
            }
            val action = HandActionType.fromId(o.optString("action", "")) ?: HandActionType.CLICK
            val enabled = o.optBoolean("enabled", true)
            return CustomHandPose(id, name, sig, action, enabled)
        }

        fun listFromJson(raw: String?): List<CustomHandPose> {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || !t.startsWith("[")) return emptyList()
            val arr = runCatching { JSONArray(t) }.getOrNull() ?: return emptyList()
            val out = ArrayList<CustomHandPose>()
            for (i in 0 until arr.length()) {
                if (out.size >= MAX_POSES) break
                val p = parse(arr.optJSONObject(i)) ?: continue
                if (out.none { it.id == p.id }) out += p
            }
            return out
        }

        fun listToJson(list: List<CustomHandPose>): String {
            val arr = JSONArray()
            list.take(MAX_POSES).forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        /** 비어 있거나 깨진 JSON 이면 "[]" — 저장·동기화 전에 항상 정리한다 */
        fun clean(raw: String?): String = listToJson(listFromJson(raw))
    }
}

/**
 * 1.0.92 — 커스텀 손 모양 실시간 매칭기.
 *  - 매 프레임 [HandPoseSignature] 와 등록된 포즈를 비교해(코사인 ≥ 0.94 & 유클리드 ≤ 0.60) 가장 비슷한 후보를 고른다.
 *  - 같은 후보가 [HOLD_MS](220ms) 연속으로 유지되면 그 포즈의 [CustomHandPose.toHandAction] 을 1회 발사한다.
 *  - 계속 유지해도 중복 발사하지 않고, [COOLDOWN_MS](900ms) 안에는 다시 발사하지 않는다.
 *  - 기본 제스처가 발동한 프레임은 [suppress] 로 후보를 비워 이중 발동을 막는다.
 */
class CustomHandPoseMatcher {
    companion object {
        const val HOLD_MS = 220L
        const val COOLDOWN_MS = 900L
    }

    var poses: List<CustomHandPose> = emptyList()
    var activePoseId: String? = null
        private set
    private var candidateId: String? = null
    private var candidateSince = -1L
    private var fired = false
    private var lastFiredAt = Long.MIN_VALUE / 4

    fun reset() {
        activePoseId = null
        candidateId = null
        candidateSince = -1L
        fired = false
        lastFiredAt = Long.MIN_VALUE / 4
    }

    /** 기본 제스처가 이번 프레임에 발동 — 커스텀 후보를 비워 이중 발동을 막는다 */
    fun suppress() {
        activePoseId = null
        candidateId = null
        candidateSince = -1L
        fired = false
    }

    /** 한 프레임 처리 — 발사할 액션이 있으면 HandAction, 아니면 null */
    fun update(nowMs: Long, signature: List<Float>?, cursor: ScreenPoint): HandAction? {
        if (signature == null || signature.isEmpty()) {
            activePoseId = null
            candidateId = null
            candidateSince = -1L
            fired = false
            return null
        }
        val best = HandPoseMatcher.bestMatch(signature, poses)
        if (best == null) {
            activePoseId = null
            candidateId = null
            candidateSince = -1L
            fired = false
            return null
        }
        activePoseId = best.id
        if (candidateId != best.id) {
            candidateId = best.id
            candidateSince = nowMs
            fired = false
        }
        if (!fired && nowMs - candidateSince >= HOLD_MS && nowMs - lastFiredAt >= COOLDOWN_MS) {
            fired = true
            lastFiredAt = nowMs
            return best.toHandAction(cursor.x, cursor.y)
        }
        return null
    }
}

/**
 * 1.0.92 — 설정 화면 3D 손 와이어프레임 프리뷰용 원근 투영 (순수 Kotlin).
 *  - 손 중심(손목·중지뿌리 중점)으로 옮기고 손바닥 길이를 1 로 정규화한 뒤 yaw·pitch 회전 → 원근 투영한다.
 *  - 카메라 가까이(z 작음)일수록 scale 이 커져 선 굵기·관절 구 크기·명암을 깊이에 따라 바꿀 수 있다.
 */
object Hand3DProjection {
    data class Projected(val x: Float, val y: Float, val depth: Float, val scale: Float)

    /** 21개 관절 뼈대 연결 (0=손목 · 손바닥 · 손가락 5개 체인) */
    val BONES: List<Pair<Int, Int>> = listOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,
        0 to 5, 5 to 6, 6 to 7, 7 to 8,
        5 to 9, 9 to 10, 10 to 11, 11 to 12,
        9 to 13, 13 to 14, 14 to 15, 15 to 16,
        13 to 17, 17 to 18, 18 to 19, 19 to 20,
        0 to 17,
    )
    const val FOCAL = 2.6f
    const val DISTANCE = 3.2f
    const val FILL = 0.40f
    /** 손가락이 위로 향하도록 화면 중심에서 아래로 살짝 민 비율 */
    const val PIVOT_Y_SHIFT = 0.12f

    /** 손 중심 이동 + 손바닥 길이 1 정규화 */
    fun normalize(joints: List<Vec3>): List<Vec3> {
        if (joints.size < HandAirMath.LANDMARK_COUNT) return emptyList()
        val w = joints[HandAirMath.WRIST]
        val m = joints[HandAirMath.MIDDLE_MCP]
        val cx = (w.x + m.x) * 0.5f
        val cy = (w.y + m.y) * 0.5f
        val cz = (w.z + m.z) * 0.5f
        val palm = Vec3.dist(w, m).coerceAtLeast(1e-5f)
        return joints.take(HandAirMath.LANDMARK_COUNT).map { Vec3((it.x - cx) / palm, (it.y - cy) / palm, (it.z - cz) / palm) }
    }

    /** Y축(yaw) → X축(pitch) 회전 */
    fun rotate(p: Vec3, yawDeg: Float, pitchDeg: Float): Vec3 {
        val yaw = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitch = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val cy = kotlin.math.cos(yaw)
        val sy = kotlin.math.sin(yaw)
        val x1 = p.x * cy + p.z * sy
        val z1 = -p.x * sy + p.z * cy
        val cp = kotlin.math.cos(pitch)
        val sp = kotlin.math.sin(pitch)
        val y2 = p.y * cp - z1 * sp
        val z2 = p.y * sp + z1 * cp
        return Vec3(x1, y2, z2)
    }

    fun project(
        joints: List<Vec3>,
        width: Float,
        height: Float,
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
        focal: Float = FOCAL,
        distance: Float = DISTANCE,
    ): List<Projected> {
        val norm = normalize(joints)
        if (norm.isEmpty() || width <= 0f || height <= 0f) return emptyList()
        val base = min(width, height) * FILL
        val cx = width * 0.5f
        val cy = height * 0.5f + height * PIVOT_Y_SHIFT
        return norm.map { raw ->
            val r = rotate(raw, yawDeg, pitchDeg)
            val persp = focal / (distance + r.z).coerceAtLeast(0.5f)
            Projected(cx + r.x * persp * base, cy + r.y * persp * base, r.z, persp)
        }
    }
}

/** 1.0.92 — 스냅샷에서 3D 프리뷰용 21개 관절을 꺼낸다 (worldLandmarks 있으면 그것, 없으면 landmarks 의 x,y,z) */
object Hand3DModel {
    fun joints3D(snap: HandJointSnapshot?): List<Vec3> {
        snap ?: return emptyList()
        if (snap.worldPoints.size >= HandAirMath.LANDMARK_COUNT) return snap.worldPoints
        val lm = snap.landmarks
        if (lm.size < HandAirMath.LANDMARK_COUNT) return emptyList()
        val w = lm[HandAirMath.WRIST]
        return lm.take(HandAirMath.LANDMARK_COUNT).map { Vec3(it.x - w.x, it.y - w.y, it.z - w.z) }
    }
}
