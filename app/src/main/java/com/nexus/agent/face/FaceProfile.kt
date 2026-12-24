package com.nexus.agent.face

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 1.0.63 — 자체 얼굴 학습·인식용 순수 Kotlin 모델과 계산 로직 (Android 의존성 없음 · JVM 단위 테스트 대상).
 *
 * 개인정보 원칙:
 *  - 카메라 영상·얼굴 사진 원본은 저장하지도, 외부 서버로 보내지도 않는다.
 *  - 기기에 `face_profile.json` 으로 저장되는 것은 조명 정규화된 20×20 숫자 패치 벡터와
 *    랜드마크 거리 비율 숫자뿐이다.
 */

data class FacePoint(val x: Float, val y: Float)

/** 카메라 프레임에서 잘라낸 조명 정규화 그레이스케일 패치 + 랜드마크 기하 비율 (한 장의 얼굴 샘플) */
data class FaceSample(
    /** 20×20 그리드 = 400개. 마스크 밖(타원 바깥)은 0. 평균 0 · 표준편차 1 로 정규화된 값 */
    val patch: List<Float>,
    /** 랜드마크 거리 비율 9종 (없는 특징은 0) */
    val geometry: List<Float>,
    val createdAt: Long = 0L,
    /** 학습 자세 라벨 (정면 · 왼쪽 등) */
    val pose: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("patch", JSONArray().apply { patch.forEach { put(it.toDouble()) } })
        .put("geometry", JSONArray().apply { geometry.forEach { put(it.toDouble()) } })
        .put("createdAt", createdAt)
        .put("pose", pose)

    companion object {
        fun fromJson(o: JSONObject?): FaceSample? {
            if (o == null) return null
            val pa = o.optJSONArray("patch") ?: return null
            if (pa.length() != FaceProfileCalc.PATCH_SIZE) return null
            val patch = ArrayList<Float>(pa.length())
            for (i in 0 until pa.length()) {
                val v = pa.optDouble(i, Double.NaN).toFloat()
                if (!v.isFinite()) return null
                patch += v
            }
            val ga = o.optJSONArray("geometry")
            val geometry = if (ga == null) emptyList() else (0 until ga.length()).map { i ->
                val v = ga.optDouble(i, 0.0).toFloat()
                if (v.isFinite()) v else 0f
            }
            return FaceSample(
                patch = patch,
                geometry = geometry,
                createdAt = o.optLong("createdAt", 0L),
                pose = o.optString("pose", ""),
            )
        }
    }
}

/** 1.0.63 — 내 얼굴 프로필: 여러 자세의 샘플(최대 5컷)을 모아 둔 것 */
data class FaceProfile(
    val samples: List<FaceSample>,
    val enrolledAt: Long = 0L,
    val grid: Int = FaceProfileCalc.GRID,
) {
    val sampleCount: Int get() = samples.size

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("grid", grid)
        .put("enrolledAt", enrolledAt)
        .put("samples", JSONArray().apply { samples.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject?): FaceProfile? {
            if (o == null) return null
            val arr = o.optJSONArray("samples") ?: return null
            val samples = (0 until arr.length()).mapNotNull { FaceSample.fromJson(arr.optJSONObject(it)) }
            if (samples.isEmpty()) return null
            return FaceProfile(
                samples = samples.take(FaceProfileCalc.MAX_SAMPLES),
                enrolledAt = o.optLong("enrolledAt", 0L),
                grid = o.optInt("grid", FaceProfileCalc.GRID),
            )
        }
    }
}

/** 1.0.63 — 자체 얼굴인식 감도 3단계 (엄격 · 보통 · 여유) */
enum class FaceSensitivity(val id: String, val label: String, val threshold: Float, val hint: String) {
    STRICT("strict", "엄격", 0.87f, "다른 사람을 내 얼굴로 받아들이지 않아요. 조명이 크게 바뀌면 조금 깐깐해요"),
    NORMAL("normal", "보통", 0.77f, "평소 잠금 해제에 알맞은 기본 감도예요"),
    LOOSE("loose", "여유", 0.67f, "안경·조명 변화에 잘 열리지만 다른 사람이 맞을 가능성도 조금 올라가요");

    val thresholdPercent: Int get() = (threshold * 100f).roundToInt()

    companion object {
        fun fromId(id: String?): FaceSensitivity = entries.firstOrNull { it.id == id } ?: NORMAL
        fun validId(id: String?): String = fromId(id).id
    }
}

/** 1.0.63 — 얼굴 비교 결과 */
data class FaceMatch(
    val matched: Boolean,
    /** 0~1 최종 점수 (최고 유사도 50% + 상위 2개 평균 50%) */
    val score: Float,
    val best: Float,
    val topAverage: Float,
    val threshold: Float,
    val sampleCount: Int,
    val hasProfile: Boolean,
) {
    val percent: Int get() = (score * 100f).roundToInt().coerceIn(0, 100)
    val thresholdPercent: Int get() = (threshold * 100f).roundToInt()
}

/** 1.0.63 — 회전 적용된 그레이스케일 카메라 프레임 */
class LumaFrame(val width: Int, val height: Int, val data: IntArray)

/** 1.0.63 — 기하 비율에 쓰는 랜드마크 키 (이름은 화면 기준 왼쪽/오른쪽) */
object FaceGeometry {
    const val LEFT_EYE = "leftEye"
    const val RIGHT_EYE = "rightEye"
    const val NOSE = "nose"
    const val MOUTH_LEFT = "mouthLeft"
    const val MOUTH_RIGHT = "mouthRight"
    const val CHEEK_LEFT = "cheekLeft"
    const val CHEEK_RIGHT = "cheekRight"
    const val EAR_LEFT = "earLeft"
    const val EAR_RIGHT = "earRight"
    const val CHIN = "chin"
}

/**
 * 1.0.63 — 온디바이스 얼굴 특징 추출 · 유사도 · 다중 샘플 매칭 (순수 Kotlin).
 *
 * 얼굴 샘플 하나의 유사도 = 0.70 × 패치 코사인 유사도 + 0.30 × 기하 비율 유사도.
 * 프로필 매칭 점수 = 0.50 × 최고 유사도 + 0.50 × 상위 2개 평균 유사도.
 */
object FaceProfileCalc {
    const val GRID = 20
    const val PATCH_SIZE = GRID * GRID
    const val GEOMETRY_SIZE = 9
    const val MAX_SAMPLES = 5
    const val TOP_K = 2
    const val PATCH_WEIGHT = 0.70f
    const val GEOMETRY_WEIGHT = 0.30f
    /** 타원 마스크 안쪽에서 실제로 샘플링된 비율이 이보다 낮으면 얼굴이 잘린 것으로 보고 거부 */
    const val MIN_PATCH_VALID_RATIO = 0.55f
    /** 기하 비율 상대 오차가 이 값이면 유사도 0 */
    const val GEOMETRY_REL_TOLERANCE = 0.40f

    /** YUV_420_888 Y 평면(휘도)을 rowStride/pixelStride 를 고려해 복사한다 */
    fun lumaFromPlanes(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int = 1,
    ): IntArray {
        val out = IntArray(width * height)
        if (width <= 0 || height <= 0) return out
        val dup = buffer.duplicate()
        val limit = dup.limit()
        for (y in 0 until height) {
            val row = y * rowStride
            for (x in 0 until width) {
                val idx = row + x * pixelStride
                out[y * width + x] = if (idx in 0 until limit) dup.get(idx).toInt() and 0xFF else 0
            }
        }
        return out
    }

    /** Gray 프레임을 시계 방향으로 degrees(0/90/180/270) 회전한다 */
    fun rotateLuma(src: IntArray, w: Int, h: Int, degrees: Int): LumaFrame {
        val deg = ((degrees % 360) + 360) % 360
        if (deg == 0 || src.size < w * h) return LumaFrame(w, h, src.copyOf())
        if (deg == 180) {
            val out = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) out[y * w + x] = src[(h - 1 - y) * w + (w - 1 - x)]
            return LumaFrame(w, h, out)
        }
        val nw = h
        val nh = w
        val out = IntArray(w * h)
        if (deg == 90) {
            for (y in 0 until nh) for (x in 0 until nw) {
                // dst(x,y) = src(x_s = y, y_s = h - 1 - x)
                out[y * nw + x] = src[(h - 1 - x) * w + y]
            }
            return LumaFrame(nw, nh, out)
        }
        if (deg == 270) {
            for (y in 0 until nh) for (x in 0 until nw) {
                // dst(x,y) = src(x_s = w - 1 - y, y_s = x)
                out[y * nw + x] = src[x * w + (w - 1 - y)]
            }
            return LumaFrame(nw, nh, out)
        }
        return LumaFrame(w, h, src.copyOf())
    }

    /**
     * 얼굴 중심·크기·기울기(roll)를 기준으로 얼굴 타원 안쪽을 grid×grid 로 다시 샘플링한다.
     * - rollDegrees 만큼 기울어진 얼굴도 눈 선이 수평이 되도록 역보정한다.
     * - 타원 바깥(모서리 배경)은 통계에서 제외하고 0 으로 둔다.
     * - 히스토그램 평활화(순위 기반) + 평균 0 · 표준편차 1 정규화로 조명 변화를 흡수한다.
     */
    fun extractPatch(
        luma: IntArray,
        width: Int,
        height: Int,
        centerX: Float,
        centerY: Float,
        cropWidth: Float,
        cropHeight: Float,
        rollDegrees: Float = 0f,
        grid: Int = GRID,
        equalize: Boolean = true,
    ): List<Float>? {
        if (width <= 0 || height <= 0 || luma.size < width * height) return null
        if (grid < 4 || grid > 64) return null
        if (cropWidth < 4f || cropHeight < 4f) return null
        val theta = Math.toRadians(rollDegrees.toDouble())
        val cosT = cos(theta).toFloat()
        val sinT = sin(theta).toFloat()
        val raw = FloatArray(grid * grid)
        val mask = BooleanArray(grid * grid)
        var valid = 0
        val maxX = (width - 1).toFloat()
        val maxY = (height - 1).toFloat()
        val halfW = cropWidth * 0.5f
        val halfH = cropHeight * 0.5f
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                val u = ((gx + 0.5f) / grid - 0.5f) * cropWidth
                val v = ((gy + 0.5f) / grid - 0.5f) * cropHeight
                val eu = u / halfW
                val ev = v / halfH
                if (eu * eu + ev * ev > 1.0f) continue
                // 얼굴이 roll 만큼 시계방향으로 기울어져 있으므로 역회전해 샘플링한다
                val dx = u * cosT - v * sinT
                val dy = u * sinT + v * cosT
                val sx = centerX + dx
                val sy = centerY + dy
                if (sx < 0f || sy < 0f || sx > maxX || sy > maxY) continue
                val idx = gy * grid + gx
                raw[idx] = bilinear(luma, width, height, sx, sy)
                mask[idx] = true
                valid++
            }
        }
        if (valid < (grid * grid * MIN_PATCH_VALID_RATIO).toInt()) return null
        return normalizePatch(raw, mask, equalize)
    }

    private fun bilinear(luma: IntArray, w: Int, h: Int, x: Float, y: Float): Float {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val a = luma[y0 * w + x0].toFloat()
        val b = luma[y0 * w + x1].toFloat()
        val c = luma[y1 * w + x0].toFloat()
        val d = luma[y1 * w + x1].toFloat()
        return (a * (1f - fx) + b * fx) * (1f - fy) + (c * (1f - fx) + d * fx) * fy
    }

    /** 패치 정규화: 순위 기반 히스토그램 평활화(선택) → 평균 0 · 표준편차 1 */
    fun normalizePatch(raw: FloatArray, mask: BooleanArray? = null, equalize: Boolean = true): List<Float> {
        val n = raw.size
        val present = BooleanArray(n) { i -> mask == null || mask[i] }
        val count = present.count { it }
        if (count == 0) return List(n) { 0f }
        val values = FloatArray(n)
        if (equalize) {
            val sorted = ArrayList<Float>(count)
            for (i in 0 until n) if (present[i]) sorted += raw[i]
            sorted.sort()
            val denom = (count - 1).coerceAtLeast(1).toFloat()
            for (i in 0 until n) {
                if (!present[i]) continue
                var lo = 0
                var hi = sorted.size
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (sorted[mid] <= raw[i]) lo = mid + 1 else hi = mid
                }
                values[i] = ((lo - 1).coerceAtLeast(0) / denom).coerceIn(0f, 1f)
            }
        } else {
            for (i in 0 until n) if (present[i]) values[i] = raw[i]
        }
        var sum = 0.0
        for (i in 0 until n) if (present[i]) sum += values[i]
        val mean = (sum / count).toFloat()
        var varSum = 0.0
        for (i in 0 until n) if (present[i]) {
            val d = values[i] - mean
            varSum += d.toDouble() * d
        }
        val std = sqrt(varSum / count).toFloat()
        val out = ArrayList<Float>(n)
        for (i in 0 until n) {
            out += when {
                !present[i] -> 0f
                std <= 1e-6f -> 0f
                else -> (values[i] - mean) / std
            }
        }
        return out
    }

    /**
     * 랜드마크 거리 비율 9종. 눈 사이 거리 d 로 정규화한다.
     * [0] 눈중심-코  [1] 코-입중심  [2] 입 너비  [3] 눈중심-입중심  [4] 양볼 너비
     * [5] 왼눈-왼볼 [6] 오른눈-오른볼 [7] 양귀 너비 [8] 입중심-턱
     */
    fun ratios(points: Map<String, FacePoint>): List<Float> {
        val out = FloatArray(GEOMETRY_SIZE)
        val eyeL = points[FaceGeometry.LEFT_EYE]
        val eyeR = points[FaceGeometry.RIGHT_EYE]
        if (eyeL == null || eyeR == null) return out.toList()
        val d = dist(eyeL, eyeR)
        if (d < 1e-3f) return out.toList()
        val midEyes = mid(eyeL, eyeR)
        val mouthL = points[FaceGeometry.MOUTH_LEFT]
        val mouthR = points[FaceGeometry.MOUTH_RIGHT]
        val mouthCenter = when {
            mouthL != null && mouthR != null -> mid(mouthL, mouthR)
            mouthL != null -> mouthL
            mouthR != null -> mouthR
            else -> null
        }
        val nose = points[FaceGeometry.NOSE]
        if (nose != null) {
            out[0] = dist(midEyes, nose) / d
            if (mouthCenter != null) out[1] = dist(nose, mouthCenter) / d
        }
        if (mouthL != null && mouthR != null) out[2] = dist(mouthL, mouthR) / d
        if (mouthCenter != null) out[3] = dist(midEyes, mouthCenter) / d
        val cheekL = points[FaceGeometry.CHEEK_LEFT]
        val cheekR = points[FaceGeometry.CHEEK_RIGHT]
        if (cheekL != null && cheekR != null) out[4] = dist(cheekL, cheekR) / d
        if (cheekL != null) out[5] = dist(eyeL, cheekL) / d
        if (cheekR != null) out[6] = dist(eyeR, cheekR) / d
        val earL = points[FaceGeometry.EAR_LEFT]
        val earR = points[FaceGeometry.EAR_RIGHT]
        if (earL != null && earR != null) out[7] = dist(earL, earR) / d
        val chin = points[FaceGeometry.CHIN]
        if (mouthCenter != null && chin != null) out[8] = dist(mouthCenter, chin) / d
        return out.toList()
    }

    private fun dist(a: FacePoint, b: FacePoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    private fun mid(a: FacePoint, b: FacePoint): FacePoint = FacePoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)

    /** 기하 비율 유사도 0~1. 비교 가능한 비율이 하나도 없으면 null */
    fun geometrySimilarity(a: List<Float>, b: List<Float>): Float? {
        val n = minOf(a.size, b.size, GEOMETRY_SIZE)
        var sum = 0f
        var count = 0
        for (i in 0 until n) {
            val x = a[i]
            val y = b[i]
            if (x <= 0f || y <= 0f || !x.isFinite() || !y.isFinite()) continue
            val rel = abs(x - y) / maxOf(x, y).coerceAtLeast(1e-4f)
            sum += (1f - rel / GEOMETRY_REL_TOLERANCE).coerceIn(0f, 1f)
            count++
        }
        if (count == 0) return null
        return sum / count
    }

    fun cosine(a: List<Float>, b: List<Float>): Float {
        val n = minOf(a.size, b.size)
        if (n == 0) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until n) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        val denom = sqrt(na * nb)
        if (denom <= 1e-9) return 0f
        return (dot / denom).coerceIn(-1.0, 1.0).toFloat()
    }

    /** 두 샘플의 종합 유사도 0~1 (패치 70% + 기하 30%) */
    fun sampleSimilarity(a: FaceSample, b: FaceSample): Float {
        if (a.patch.isEmpty() || b.patch.isEmpty() || a.patch.size != b.patch.size) return 0f
        val p = cosine(a.patch, b.patch).coerceIn(0f, 1f)
        val g = geometrySimilarity(a.geometry, b.geometry)
        return if (g == null) p else (PATCH_WEIGHT * p + GEOMETRY_WEIGHT * g).coerceIn(0f, 1f)
    }

    fun isMatch(score: Float, sensitivity: FaceSensitivity): Boolean = score >= sensitivity.threshold

    /** 프로필의 다중 샘플과 비교해 최고/상위 평균 점수와 일치 여부를 돌려준다 */
    fun match(profile: FaceProfile?, sample: FaceSample?, sensitivity: FaceSensitivity = FaceSensitivity.NORMAL): FaceMatch {
        val threshold = sensitivity.threshold
        if (profile == null || profile.samples.isEmpty() || sample == null) {
            return FaceMatch(
                matched = false, score = 0f, best = 0f, topAverage = 0f,
                threshold = threshold, sampleCount = profile?.samples?.size ?: 0, hasProfile = profile != null && profile.samples.isNotEmpty(),
            )
        }
        val sims = profile.samples.map { sampleSimilarity(it, sample) }.sortedDescending()
        val best = sims.first().coerceIn(0f, 1f)
        val k = minOf(TOP_K, sims.size)
        val topAvg = (sims.take(k).sum() / k).coerceIn(0f, 1f)
        val score = (0.5f * best + 0.5f * topAvg).coerceIn(0f, 1f)
        return FaceMatch(
            matched = isMatch(score, sensitivity), score = score, best = best, topAverage = topAvg,
            threshold = threshold, sampleCount = profile.samples.size, hasProfile = true,
        )
    }
}

/**
 * 1.0.63 — 자체 얼굴 잠금 정책 (순수 Kotlin · 단위 테스트 대상).
 *  - 자체 얼굴 잠금은 OS BiometricPrompt 잠금(`biometricLock`)과 별개다.
 *  - 학습된 얼굴 프로필이 없으면 자체 얼굴 잠금이 켜져 있어도 절대 잠그지 않는다(잠금 먹통 방어).
 *  - 등록된 얼굴이 없을 때는 매칭으로 잠금을 풀지 않는다.
 */
object FaceLockPolicy {
    fun shouldUseCustomFace(customFaceLockEnabled: Boolean, hasProfile: Boolean): Boolean =
        customFaceLockEnabled && hasProfile

    fun lockOnResumeEnabled(biometricLock: Boolean, customFaceLockEnabled: Boolean, hasProfile: Boolean): Boolean =
        biometricLock || shouldUseCustomFace(customFaceLockEnabled, hasProfile)

    fun unlockOnMatch(matched: Boolean, hasProfile: Boolean): Boolean = matched && hasProfile
}
