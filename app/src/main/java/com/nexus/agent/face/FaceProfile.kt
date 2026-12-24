package com.nexus.agent.face

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 1.0.63 — 자체 얼굴 학습·인식용 순수 Kotlin 모델과 계산 로직 (Android 의존성 없음 · JVM 단위 테스트 대상).
 * 1.0.69 — MobileFaceNet(TFLite) 딥러닝 임베딩(192차원)과 양눈 정렬 112×112 RGB 크롭, 눈 뜸(주시) 검사를 추가.
 *
 * 개인정보 원칙:
 *  - 카메라 영상·얼굴 사진 원본은 저장하지도, 외부 서버로 보내지도 않는다.
 *  - 기기에 `face_profile.json` 으로 저장되는 것은 조명 정규화된 20×20 숫자 패치 벡터,
 *    랜드마크 거리 비율 숫자, MobileFaceNet 192차원 임베딩 숫자뿐이다.
 */

data class FacePoint(val x: Float, val y: Float)

/** 카메라 프레임에서 잘라낸 조명 정규화 그레이스케일 패치 + 랜드마크 기하 비율 + 딥러닝 임베딩 (한 장의 얼굴 샘플) */
data class FaceSample(
    /** 20×20 그리드 = 400개. 마스크 밖(타원 바깥)은 0. 평균 0 · 표준편차 1 로 정규화된 값 */
    val patch: List<Float>,
    /** 랜드마크 거리 비율 9종 (없는 특징은 0) */
    val geometry: List<Float>,
    val createdAt: Long = 0L,
    /** 학습 자세 라벨 (정면 · 왼쪽 등) */
    val pose: String = "",
    /** 1.0.69 — MobileFaceNet 192차원 L2 정규화 임베딩. 1.0.63~1.0.68 구버전 프로필에는 없다(빈 목록) */
    val embedding: List<Float> = emptyList(),
    /** 1.0.69 — ML Kit 눈 뜸 확률 검사를 통과했는지 (런타임 전용 · JSON 에 저장하지 않음) */
    val eyesOpen: Boolean = true,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("patch", JSONArray().apply { patch.forEach { put(it.toDouble()) } })
            .put("geometry", JSONArray().apply { geometry.forEach { put(it.toDouble()) } })
            .put("createdAt", createdAt)
            .put("pose", pose)
        // 1.0.69 — 임베딩이 있는 새 샘플만 저장한다. 구버전 프로필과의 JSON 호환을 위해 빈 임베딩은 키를 만들지 않는다
        if (embedding.isNotEmpty()) {
            o.put("embedding", JSONArray().apply { embedding.forEach { put(it.toDouble()) } })
        }
        return o
    }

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
            // 1.0.69 — 임베딩은 없거나(구버전) 192개 유한값이어야 한다. 깨진 임베딩은 없는 것으로 취급해 안전하게 재등록을 유도한다
            val ea = o.optJSONArray("embedding")
            var embedding: List<Float> = emptyList()
            if (ea != null && ea.length() == FaceProfileCalc.EMBEDDING_SIZE) {
                val list = ArrayList<Float>(ea.length())
                var ok = true
                for (i in 0 until ea.length()) {
                    val v = ea.optDouble(i, Double.NaN).toFloat()
                    if (!v.isFinite()) { ok = false; break }
                    list += v
                }
                if (ok && FaceProfileCalc.isValidEmbedding(list)) embedding = list
            }
            return FaceSample(
                patch = patch,
                geometry = geometry,
                createdAt = o.optLong("createdAt", 0L),
                pose = o.optString("pose", ""),
                embedding = embedding,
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

    /** 1.0.69 — 잠금에 쓸 수 있는 MobileFaceNet 임베딩이 하나 이상 있는지 */
    val hasValidEmbedding: Boolean get() = FaceProfileCalc.hasValidEmbeddingProfile(this)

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

/**
 * 1.0.63 — 자체 얼굴인식 감도 3단계 (엄격 · 보통 · 여유)
 * 1.0.69 — 20×20 패치(타인 0.70~0.85) 대신 MobileFaceNet 임베딩 코사인 유사도 기준으로 재설정.
 *  실제 공개 인물 사진 13장 실측: 동일인 0.63~0.87, 타인 최고 0.20 (평균 0.02).
 *  임베딩 85% + 정밀 기하 15% 종합 점수 기준이며, 타인 최고점(0.20)보다 충분히 높게 잡아 엄격하게 유지한다.
 */
enum class FaceSensitivity(val id: String, val label: String, val threshold: Float, val hint: String) {
    STRICT("strict", "엄격", 0.80f, "다른 사람을 내 얼굴로 받아들이지 않아요. 조명이 크게 바뀌면 조금 깐깐해요"),
    NORMAL("normal", "보통", 0.72f, "평소 잠금 해제에 알맞은 기본 감도예요"),
    LOOSE("loose", "여유", 0.64f, "안경·조명 변화에 잘 열리지만 다른 사람이 맞을 가능성도 조금 올라가요");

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
    /** 1.0.69 — 이번 프레임이 눈 뜸(주시) 검사를 통과했는지. 눈을 감았으면 일치하지 않는다 */
    val eyesOpen: Boolean = true,
    /** 1.0.69 — MobileFaceNet 임베딩으로 비교했는지 (false 면 구버전 패치 비교) */
    val embeddingUsed: Boolean = false,
) {
    val percent: Int get() = (score * 100f).roundToInt().coerceIn(0, 100)
    val thresholdPercent: Int get() = (threshold * 100f).roundToInt()
}

/** 1.0.63 — 회전 적용된 그레이스케일 카메라 프레임 */
class LumaFrame(val width: Int, val height: Int, val data: IntArray)

/** 1.0.69 — 회전 보정된 RGB 카메라 프레임 (픽셀 하나 = 0xRRGGBB, 알파 없음) */
class RgbFrame(val width: Int, val height: Int, val pixels: IntArray)

/** 1.0.69 — 양눈 기준으로 정렬된 112×112 RGB 얼굴 크롭 (모델 입력 직전 메모리에서만 쓰고 즉시 폐기) */
class RgbCrop(val size: Int, val pixels: IntArray)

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
 * 1.0.69 —
 *  - MobileFaceNet 임베딩이 있는 샘플끼리: 0.85 × 임베딩 코사인 유사도 + 0.15 × 정밀 기하 유사도.
 *    기하 유사도가 [EMBEDDING_GEOMETRY_FLOOR] 보다 낮으면 감점이 아니라 차단(0점)한다.
 *  - 구버전(임베딩 없는 20×20 패치) 샘플끼리: 기존 0.70 × 패치 + 0.30 × 기하. 단 기하 허용 오차를 0.18 로 대폭 강화.
 *  - 프로필 매칭 점수 = 0.50 × 최고 유사도 + 0.50 × 상위 2개 평균 유사도.
 */
object FaceProfileCalc {
    const val GRID = 20
    const val PATCH_SIZE = GRID * GRID
    const val GEOMETRY_SIZE = 9
    const val MAX_SAMPLES = 5
    const val TOP_K = 2
    const val PATCH_WEIGHT = 0.70f
    const val GEOMETRY_WEIGHT = 0.30f
    /** 1.0.69 — MobileFaceNet 임베딩 차원 (mobilefacenet.tflite 출력 [1, 192] 실측 확인) */
    const val EMBEDDING_SIZE = 192
    /** 1.0.69 — 양눈 정렬 크롭 한 변 (mobilefacenet.tflite 입력 [1, 112, 112, 3] 실측 확인) */
    const val ALIGN_SIZE = 112
    /** 1.0.69 — 임베딩이 있는 샘플의 종합 유사도 가중치 (임베딩 85% + 정밀 기하 15%) */
    const val EMBEDDING_WEIGHT = 0.85f
    const val EMBEDDING_GEOMETRY_WEIGHT = 0.15f
    /** 1.0.69 — 임베딩이 같아도 기하 비율이 이보다 어긋나면 타인으로 보고 차단한다 */
    const val EMBEDDING_GEOMETRY_FLOOR = 0.30f
    /** 1.0.69 — 구버전 패치 프로필은 같은 감도에서도 이만큼 더 엄격하게(재학습 유도). 잠금에는 아예 쓰지 않는다 */
    const val LEGACY_THRESHOLD_PENALTY = 0.10f
    /** 1.0.69 — 양눈 기준 정렬 목표 좌표 (ArcFace 112×112 2점 템플릿) */
    const val ALIGN_LEFT_X = 38.2946f
    const val ALIGN_LEFT_Y = 51.6963f
    const val ALIGN_RIGHT_X = 73.5318f
    const val ALIGN_RIGHT_Y = 51.5014f
    /** 1.0.69 — MobileFaceNet 원작 구현과 동일한 픽셀 정규화: (c - 128) / 128 */
    const val MODEL_PIXEL_MEAN = 128f
    const val MODEL_PIXEL_SCALE = 128f
    /** 1.0.69 — 눈 뜸(주시) 확률 최소치 (양쪽 눈 모두 이 값 이상이어야 유효한 샘플) */
    const val EYE_OPEN_THRESHOLD = 0.45f
    /** 타원 마스크 안쪽에서 실제로 샘플링된 비율이 이보다 낮으면 얼굴이 잘린 것으로 보고 거부 */
    const val MIN_PATCH_VALID_RATIO = 0.55f
    /** 1.0.69 — 기하 비율 상대 오차가 이 값이면 유사도 0 (1.0.68 이전 0.40 → 0.18 로 강화) */
    const val GEOMETRY_REL_TOLERANCE = 0.18f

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

    // ─────────── 1.0.69 — YUV_420_888 → RGB 변환 · 회전 · 양눈 정렬 크롭 ───────────

    private fun u8At(dup: ByteBuffer, limit: Int, idx: Int): Int = if (idx in 0 until limit) dup.get(idx).toInt() and 0xFF else 0

    /**
     * 1.0.69 — YUV_420_888(Y/U/V 평면 · 각자 rowStride/pixelStride)을 RGB 로 변환한다 (BT.601 full range).
     * 반환 픽셀은 0xRRGGBB. 얼굴 사진은 어디에도 저장하지 않고 메모리에서만 쓴다.
     */
    fun rgbFromPlanes(
        yBuffer: ByteBuffer, yRowStride: Int, yPixelStride: Int,
        uBuffer: ByteBuffer, uRowStride: Int, uPixelStride: Int,
        vBuffer: ByteBuffer, vRowStride: Int, vPixelStride: Int,
        width: Int, height: Int,
    ): RgbFrame {
        if (width <= 0 || height <= 0) return RgbFrame(0, 0, IntArray(0))
        val yDup = yBuffer.duplicate(); val yLimit = yDup.limit()
        val uDup = uBuffer.duplicate(); val uLimit = uDup.limit()
        val vDup = vBuffer.duplicate(); val vLimit = vDup.limit()
        val out = IntArray(width * height)
        val cw = (width + 1) / 2
        val ch = (height + 1) / 2
        for (y in 0 until height) {
            val yRow = y * yRowStride
            val uvRow = y / 2
            val uRow = uvRow * uRowStride
            val vRow = uvRow * vRowStride
            for (x in 0 until width) {
                val yv = u8At(yDup, yLimit, yRow + x * yPixelStride)
                val cx = (x / 2).coerceAtMost(cw - 1)
                val uvIdxU = uRow + cx * uPixelStride
                val uvIdxV = vRow + cx * vPixelStride
                val u = u8At(uDup, uLimit, uvIdxU) - 128
                val v = u8At(vDup, vLimit, uvIdxV) - 128
                val r = (yv + 1.402f * v).roundToInt().coerceIn(0, 255)
                val g = (yv - 0.344136f * u - 0.714136f * v).roundToInt().coerceIn(0, 255)
                val b = (yv + 1.772f * u).roundToInt().coerceIn(0, 255)
                out[y * width + x] = (r shl 16) or (g shl 8) or b
            }
        }
        return RgbFrame(width, height, out)
    }

    /** RGB 프레임을 시계 방향으로 degrees(0/90/180/270) 회전한다 (rotateLuma 와 같은 규칙) */
    fun rotateRgb(src: RgbFrame, degrees: Int): RgbFrame {
        val w = src.width
        val h = src.height
        val deg = ((degrees % 360) + 360) % 360
        if (w <= 0 || h <= 0 || src.pixels.size < w * h) return RgbFrame(w, h, src.pixels.copyOf())
        if (deg == 0) return RgbFrame(w, h, src.pixels.copyOf())
        val p = src.pixels
        if (deg == 180) {
            val out = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) out[y * w + x] = p[(h - 1 - y) * w + (w - 1 - x)]
            return RgbFrame(w, h, out)
        }
        val nw = h
        val nh = w
        val out = IntArray(w * h)
        if (deg == 90) {
            for (y in 0 until nh) for (x in 0 until nw) {
                out[y * nw + x] = p[(h - 1 - x) * w + y]
            }
            return RgbFrame(nw, nh, out)
        }
        if (deg == 270) {
            for (y in 0 until nh) for (x in 0 until nw) {
                out[y * nw + x] = p[x * w + (w - 1 - y)]
            }
            return RgbFrame(nw, nh, out)
        }
        return RgbFrame(w, h, p.copyOf())
    }

    private fun redOf(px: Int): Float = ((px ushr 16) and 0xFF).toFloat()
    private fun greenOf(px: Int): Float = ((px ushr 8) and 0xFF).toFloat()
    private fun blueOf(px: Int): Float = (px and 0xFF).toFloat()

    private fun bilinearRgb(frame: RgbFrame, x: Float, y: Float): Int {
        val w = frame.width
        val h = frame.height
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val p00 = frame.pixels[y0 * w + x0]
        val p10 = frame.pixels[y0 * w + x1]
        val p01 = frame.pixels[y1 * w + x0]
        val p11 = frame.pixels[y1 * w + x1]
        fun mix(a: Float, b: Float, c: Float, d: Float): Int =
            (((a * (1f - fx) + b * fx) * (1f - fy) + (c * (1f - fx) + d * fx) * fy).roundToInt()).coerceIn(0, 255)
        val r = mix(redOf(p00), redOf(p10), redOf(p01), redOf(p11))
        val g = mix(greenOf(p00), greenOf(p10), greenOf(p01), greenOf(p11))
        val b = mix(blueOf(p00), blueOf(p10), blueOf(p01), blueOf(p11))
        return (r shl 16) or (g shl 8) or b
    }

    /**
     * 1.0.69 — 양눈(eyeA = 화면 왼쪽 눈, eyeB = 화면 오른쪽 눈)을 표준 위치([ALIGN_LEFT_X/Y], [ALIGN_RIGHT_X/Y])로
     * 옮기는 닮음 변환(회전 + 균일 축소/확대 + 이동)으로 112×112 RGB 크롭을 만든다.
     * 눈 선이 수평이 되고 눈 간격이 표준 비율에 맞춰지므로 고개를 기울이거나 카메라와 거리가 달라도 정렬된다.
     * 원본 영상은 저장하지 않고 이 FloatArray(모델 입력)를 만드는 데만 쓴다.
     */
    fun alignFaceCrop(rgb: RgbFrame, eyeA: FacePoint, eyeB: FacePoint, size: Int = ALIGN_SIZE): RgbCrop? {
        if (size < 16 || rgb.width <= 0 || rgb.height <= 0) return null
        if (rgb.pixels.size < rgb.width * rgb.height) return null
        val dx = eyeB.x - eyeA.x
        val dy = eyeB.y - eyeA.y
        val srcLen = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (srcLen < 2f) return null
        val tdx = ALIGN_RIGHT_X - ALIGN_LEFT_X
        val tdy = ALIGN_RIGHT_Y - ALIGN_LEFT_Y
        val dstLen = hypot(tdx.toDouble(), tdy.toDouble()).toFloat()
        val k = size / ALIGN_SIZE.toFloat()
        val scale = (dstLen / srcLen) * k
        if (scale <= 1e-4f || !scale.isFinite()) return null
        val theta = atan2(tdy.toDouble(), tdx.toDouble()) - atan2(dy.toDouble(), dx.toDouble())
        val c = cos(theta).toFloat()
        val s = sin(theta).toFloat()
        val inv = 1f / scale
        val tx = ALIGN_LEFT_X * k
        val ty = ALIGN_LEFT_Y * k
        val out = IntArray(size * size)
        val maxX = (rgb.width - 1).toFloat()
        val maxY = (rgb.height - 1).toFloat()
        for (py in 0 until size) {
            for (px in 0 until size) {
                val rx = px - tx
                val ry = py - ty
                // 역변환: p = eyeA + (1/scale) · R(-theta) · (q - T)
                val sx = eyeA.x + (c * rx + s * ry) * inv
                val sy = eyeA.y + (-s * rx + c * ry) * inv
                out[py * size + px] = if (sx < 0f || sy < 0f || sx > maxX || sy > maxY) 0 else bilinearRgb(rgb, sx, sy)
            }
        }
        return RgbCrop(size, out)
    }

    /** 1.0.69 — 정렬된 RGB 픽셀(0xRRGGBB)을 MobileFaceNet 원작과 같은 (c - 128) / 128 로 정규화해 NCHW 없이 [H, W, 3] 로 펼친다 */
    fun normalizeRgbForModel(pixels: IntArray): FloatArray {
        val out = FloatArray(pixels.size * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            out[i * 3] = (r - MODEL_PIXEL_MEAN) / MODEL_PIXEL_SCALE
            out[i * 3 + 1] = (g - MODEL_PIXEL_MEAN) / MODEL_PIXEL_SCALE
            out[i * 3 + 2] = (b - MODEL_PIXEL_MEAN) / MODEL_PIXEL_SCALE
        }
        return out
    }

    // ─────────── 1.0.69 — 임베딩 · 주시(눈 뜸) 검증 ───────────

    /** 192차원 유한값 임베딩인지 (구버전 프로필의 빈 목록은 false) */
    fun isValidEmbedding(e: List<Float>): Boolean {
        if (e.size != EMBEDDING_SIZE) return false
        var norm = 0.0
        for (v in e) {
            if (!v.isFinite()) return false
            norm += v.toDouble() * v
        }
        return norm > 1e-6
    }

    /** 이 프로필이 MobileFaceNet 임베딩을 가진 샘플을 하나 이상 포함하는지 (1.0.63~1.0.68 구버전 프로필은 false) */
    fun hasValidEmbeddingProfile(profile: FaceProfile?): Boolean =
        profile != null && profile.samples.any { isValidEmbedding(it.embedding) }

    /** L2 정규화. 영벡터·비유한값이면 빈 목록 */
    fun l2Normalize(v: FloatArray): List<Float> {
        var sum = 0.0
        for (x in v) {
            if (!x.isFinite()) return emptyList()
            sum += x.toDouble() * x
        }
        if (sum <= 1e-12) return emptyList()
        val inv = (1.0 / sqrt(sum)).toFloat()
        return v.map { it * inv }
    }

    /** 1.0.69 — 두 임베딩의 코사인 유사도 (-1~1). 192차원이 아니거나 비유한값이면 null */
    fun embeddingSimilarity(a: List<Float>, b: List<Float>): Float? {
        if (!isValidEmbedding(a) || !isValidEmbedding(b)) return null
        val c = cosine(a, b)
        return if (c.isFinite()) c else null
    }

    /** 1.0.69 — 양쪽 눈 뜸 확률이 모두 기준 이상인지. ML Kit 이 확률을 주지 않으면(null) 열린 것으로 본다 */
    fun eyesOpen(left: Float?, right: Float?, threshold: Float = EYE_OPEN_THRESHOLD): Boolean {
        val l = left ?: 1f
        val r = right ?: 1f
        return l >= threshold && r >= threshold
    }

    /**
     * 얼굴 중심·크기·기울기(roll)를 기준으로 얼굴 타원 안쪽을 grid×grid 로 다시 샘플링한다.
     * - rollDegrees 만큼 기울어진 얼굴도 눈 선이 수평이 되도록 역보정한다.
     * - 타원 바깥(모서리 배경)은 통계에서 제외하고 0 으로 둔다.
     * - 히스토그램 평활화(순위 기반) + 평균 0 · 표준편차 1 정규화로 조명 변화를 흡수한다.
     * (1.0.69 부터 1차 비교는 MobileFaceNet 임베딩이 맡고, 이 패치는 구버전 호환 · 보조 특징으로 남는다)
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

    /**
     * 두 샘플의 종합 유사도 0~1.
     * 1.0.69 —
     *  - 양쪽 모두 MobileFaceNet 임베딩이 있으면: 0.85 × 임베딩 코사인 + 0.15 × 정밀 기하.
     *    기하 유사도가 [EMBEDDING_GEOMETRY_FLOOR] 미만이면 0 (차단).
     *    한쪽에만 임베딩이 있으면 비교 불가 → 0 (구버전 패치로 슬쩍 통과하는 것 방지).
     *  - 둘 다 임베딩이 없는 구버전 샘플이면: 기존 0.70 × 패치 + 0.30 × 기하 (기하 허용 오차 0.18 로 강화).
     */
    fun sampleSimilarity(a: FaceSample, b: FaceSample): Float {
        val aEmb = isValidEmbedding(a.embedding)
        val bEmb = isValidEmbedding(b.embedding)
        if (aEmb || bEmb) {
            if (!aEmb || !bEmb) return 0f
            val e = embeddingSimilarity(a.embedding, b.embedding) ?: return 0f
            val cos01 = e.coerceIn(0f, 1f)
            val g = geometrySimilarity(a.geometry, b.geometry)
            if (g != null && g < EMBEDDING_GEOMETRY_FLOOR) return 0f
            return if (g == null) cos01 else (EMBEDDING_WEIGHT * cos01 + EMBEDDING_GEOMETRY_WEIGHT * g).coerceIn(0f, 1f)
        }
        if (a.patch.isEmpty() || b.patch.isEmpty() || a.patch.size != b.patch.size) return 0f
        val p = cosine(a.patch, b.patch).coerceIn(0f, 1f)
        val g = geometrySimilarity(a.geometry, b.geometry)
        return if (g == null) p else (PATCH_WEIGHT * p + GEOMETRY_WEIGHT * g).coerceIn(0f, 1f)
    }

    fun isMatch(score: Float, sensitivity: FaceSensitivity): Boolean = score >= sensitivity.threshold

    /** 1.0.69 — 점수와 기준값 직접 비교 */
    fun isMatch(score: Float, threshold: Float): Boolean = score >= threshold

    /** 프로필의 다중 샘플과 비교해 최고/상위 평균 점수와 일치 여부를 돌려준다 */
    fun match(profile: FaceProfile?, sample: FaceSample?, sensitivity: FaceSensitivity = FaceSensitivity.NORMAL): FaceMatch {
        val baseThreshold = sensitivity.threshold
        if (profile == null || profile.samples.isEmpty() || sample == null) {
            return FaceMatch(
                matched = false, score = 0f, best = 0f, topAverage = 0f,
                threshold = baseThreshold, sampleCount = profile?.samples?.size ?: 0,
                hasProfile = profile != null && profile.samples.isNotEmpty(),
                eyesOpen = sample?.eyesOpen ?: true,
                embeddingUsed = false,
            )
        }
        val embProfile = hasValidEmbeddingProfile(profile)
        // 1.0.69 — 구버전(임베딩 없는) 프로필은 훨씬 엄격한 기준 + 재등록 유도. 잠금 화면은 이 프로필을 아예 쓰지 않는다
        val threshold = if (embProfile) baseThreshold else (baseThreshold + LEGACY_THRESHOLD_PENALTY).coerceAtMost(0.98f)
        val eyes = sample.eyesOpen
        val sims = profile.samples.map { sampleSimilarity(it, sample) }.sortedDescending()
        val best = sims.first().coerceIn(0f, 1f)
        val k = minOf(TOP_K, sims.size)
        val topAvg = (sims.take(k).sum() / k).coerceIn(0f, 1f)
        val score = (0.5f * best + 0.5f * topAvg).coerceIn(0f, 1f)
        val matched = eyes && isMatch(score, threshold)
        return FaceMatch(
            matched = matched, score = score, best = best, topAverage = topAvg,
            threshold = threshold, sampleCount = profile.samples.size, hasProfile = true,
            eyesOpen = eyes,
            embeddingUsed = embProfile && isValidEmbedding(sample.embedding),
        )
    }
}

/**
 * 1.0.63 — 자체 얼굴 잠금 정책 (순수 Kotlin · 단위 테스트 대상).
 *  - 자체 얼굴 잠금은 OS BiometricPrompt 잠금(`biometricLock`)과 별개다.
 *  - 학습된 얼굴 프로필이 없으면 자체 얼굴 잠금이 켜져 있어도 절대 잠그지 않는다(잠금 먹통 방어).
 *  - 등록된 얼굴이 없을 때는 매칭으로 잠금을 풀지 않는다.
 * 1.0.69 — 1.0.63~1.0.68 에서 등록한 임베딩 없는 구버전 프로필은 잠금에 쓰지 않는다(재등록 안내 · 잠금 먹통 방지).
 */
object FaceLockPolicy {
    fun shouldUseCustomFace(customFaceLockEnabled: Boolean, hasProfile: Boolean): Boolean =
        customFaceLockEnabled && hasProfile

    fun lockOnResumeEnabled(biometricLock: Boolean, customFaceLockEnabled: Boolean, hasProfile: Boolean): Boolean =
        biometricLock || shouldUseCustomFace(customFaceLockEnabled, hasProfile)

    fun unlockOnMatch(matched: Boolean, hasProfile: Boolean): Boolean = matched && hasProfile

    /** 1.0.69 — 얼굴은 등록돼 있지만 MobileFaceNet 임베딩이 없어 재등록이 필요한 구버전 프로필인지 */
    fun needsReenroll(hasAnyProfile: Boolean, hasValidEmbeddingProfile: Boolean): Boolean =
        hasAnyProfile && !hasValidEmbeddingProfile

    /** 1.0.69 — 잠금에 쓸 수 있는 유효한(임베딩 포함) 프로필이 있는지 */
    fun canLockWithFace(customFaceLockEnabled: Boolean, profile: FaceProfile?): Boolean =
        shouldUseCustomFace(customFaceLockEnabled, FaceProfileCalc.hasValidEmbeddingProfile(profile))
}
