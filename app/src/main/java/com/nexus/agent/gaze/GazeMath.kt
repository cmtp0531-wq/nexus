package com.nexus.agent.gaze

import kotlin.math.abs
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.85 — 시선 마우스 수학 모듈 (순수 Kotlin · Android 의존성 없는 단위 테스트 대상).
 *
 *  "카메라를 사용자가 안보이게 키고 … 눈동자가 어딜 보고 있는지 예측해서 눈 2번 연속 깜박이면 클릭"
 *  "근데 고개는 그럼 너무 많이 움직여서 힘들것같음" → 기본은 **순수 눈동자(홍채) 100%** 로만 커서를 움직인다.
 *
 *  - [eyeReading] : MediaPipe FaceLandmarker(홍채 468~477 포함) 랜드마크에서 한쪽 눈의 홍채 상대 좌표를 잰다.
 *    1.0.89 — 세로는 윗눈꺼풀(159)·아랫눈꺼풀(145) 대신 고정된 눈꼬리 기준선(inner·outer 중점 높이) 대비 홍채 세로 변위를
 *    눈 너비 × 0.35([EYE_LINE_SCALE])로 정규화한다 — 눈썹·눈꺼풀이 움직여도 세로 커서가 널뛰지 않는다.
 *  - [combineEyes] : 양쪽 눈을 하나의 시선 좌표로 합친다 — 전면 카메라(거울 아님) 미러링 반영.
 *  - [heuristicNormalized] / [heuristicMap] : 보정 전에도 바로 동작하는 기본 시선 범위.
 *  - [GazeCalibration] : 중앙·좌상·우상·좌하·우하 5점 보정으로 (eyeX, eyeY) → 화면 [0..width, 0..height] 아핀 사상.
 *  - [GazeSmoother] : 적응형 EMA 스무딩 + 떨림 데드존 (작은 떨림 무시 · 빠른 이동은 즉시 따라감).
 *  - [GazeSnap] : 접근성 트리의 클릭 가능한 버튼 bounds 로 자석 스냅 (작은 아이콘도 잘 맞게).
 *  - [blendHead] : 고개 미세 보정(1.0.87 기본 0.20 = 눈동자 80% + 고개 20%, 최대 50%).
 *  - [GazeAutoCenter] : 1.0.87 자동 정면 영점 보정 — 처음 눈 뜬 15프레임 평균을 정면(0.5)으로 잡는다.
 */

/** 얼굴 랜드마크 한 점 (정규화 0..1) */
data class FacePoint(val x: Float, val y: Float)

/** 화면 픽셀 좌표 */
data class ScreenPoint(val x: Float, val y: Float)

/**
 * 한쪽 눈의 홍채 상대 위치.
 *  - horizontal: 0 = 안쪽 눈꼬리 ~ 1 = 바깥쪽 눈꼬리
 *  - vertical: 0.5 = 눈꼬리를 이은 기준선(1.0.89 부터 — 윗/아랫눈꺼풀을 쓰지 않는다). 0.5 보다 크면 아래를 본다
 */
data class EyeReading(val horizontal: Float, val vertical: Float)

/** 양안 평균 시선 좌표 (0..1 · 0.5 = 정면). x 는 사용자가 보는 오른쪽(+) 으로, y 는 아래쪽(+) 으로 커진다 */
data class GazePoint(val x: Float, val y: Float)

object GazeMath {
    // MediaPipe FaceLandmarker(468~477 홍채 포함) 얼굴 랜드마크 번호
    const val RIGHT_EYE_OUTER = 33
    const val RIGHT_EYE_INNER = 133
    const val RIGHT_EYE_TOP = 159
    const val RIGHT_EYE_BOTTOM = 145
    /** 사용자 오른쪽 눈 홍채 중심 (469~472 는 테두리) */
    const val RIGHT_IRIS_CENTER = 468

    const val LEFT_EYE_INNER = 362
    const val LEFT_EYE_OUTER = 263
    const val LEFT_EYE_TOP = 386
    const val LEFT_EYE_BOTTOM = 374
    /** 사용자 왼쪽 눈 홍채 중심 (474~477 은 테두리) */
    const val LEFT_IRIS_CENTER = 473

    // 1.0.85 — 고개 미세 보정(선택 · gazeHeadMix > 0 일 때만)용 랜드마크
    const val NOSE_TIP = 1
    const val CHEEK_A = 234
    const val CHEEK_B = 454
    const val FOREHEAD = 10
    const val CHIN = 152

    /**
     * 1.0.87 — 현실적인 홍채 이동 범위: MediaPipe 홍채 중심(468·473)은 가로 ±0.10, 세로 ±0.065 정도만 움직인다.
     * 보정 전 기본 시선 범위: 정면(0.5)에서 홍채 비율이 ±이 값만큼 움직이면 화면 끝에 닿는다.
     */
    const val DEFAULT_RANGE_X = 0.10f
    const val DEFAULT_RANGE_Y = 0.065f

    /** 1.0.87 — 자동 정면 영점 보정에 쓰는 첫 눈 뜬 프레임 수 */
    const val AUTO_ZERO_FRAMES = 15

    /**
     * 1.0.89 — 눈꼬리 기준선과 홍채의 세로 변위를 눈 너비의 이 비율로 정규화한다.
     * 눈꺼풀 사이 높이(≈ 눈 너비의 0.35배)와 같은 눈금이라 1.0.87 의 세로 범위(DEFAULT_RANGE_Y)를 그대로 쓴다.
     */
    const val EYE_LINE_SCALE = 0.35f

    /**
     * 1.0.89 — 한쪽 눈의 홍채 상대 위치를 잰다.
     * - horizontal: 안쪽 눈꼬리(inner) → 바깥쪽 눈꼬리(outer) 방향으로 정규화 (음수·1 초과는 약간 허용 후 클램프)
     * - vertical: **고정된 눈꼬리 기준선** ((inner.y + outer.y) × 0.5) 대비 홍채(iris.y)의 세로 변위를
     *   눈 너비(|outer.x − inner.x|) × [EYE_LINE_SCALE](0.35) 로 나눠 정규화:
     *     v = 0.5 + (iris.y − eyeLineY) / (eyeWidth × 0.35)
     *   윗눈꺼풀(159)·아랫눈꺼풀(145)은 눈썹을 치켜뜨리거나 찡그릴 때 함께 움직여 "홍채가 아니라 윗눈썹을
     *   따라간다"는 제보를 만들었으므로 더 이상 쓰지 않는다 — 눈꺼풀·눈썹이 움직여도 세로 시선은 그대로다.
     */
    fun eyeReading(iris: FacePoint, inner: FacePoint, outer: FacePoint): EyeReading {
        val hDen = outer.x - inner.x
        val eyeWidth = abs(hDen)
        val h = if (eyeWidth < 1e-4f) 0.5f else (iris.x - inner.x) / hDen
        val eyeLineY = (inner.y + outer.y) * 0.5f
        val v = if (eyeWidth < 1e-4f) 0.5f else 0.5f + (iris.y - eyeLineY) / (eyeWidth * EYE_LINE_SCALE)
        return EyeReading(h.coerceIn(-0.5f, 1.5f), v.coerceIn(-0.5f, 1.5f))
    }

    /**
     * 양쪽 눈을 하나의 시선 좌표로 합친다 — 전면 카메라(거울 아님) 미러링 반영.
     *  - 사용자 오른쪽 눈(화면 왼쪽 · 33/133/468): 바깥쪽(33)으로 갈수록(h 증가) 사용자가 오른쪽을 본다.
     *  - 사용자 왼쪽 눈(화면 오른쪽 · 362/263/473): 안쪽(362)으로 갈수록(h 감소) 사용자가 오른쪽을 본다 → 1 - h.
     *  → gaze.x = 평균(right.h, 1 - left.h). 정면이면 0.5, 사용자가 오른쪽을 보면 0.5 보다 커진다.
     *  → gaze.y = 평균(두 눈의 vertical). 아래를 보면 0.5 보다 커진다.
     */
    fun combineEyes(right: EyeReading, left: EyeReading): GazePoint =
        GazePoint(
            x = ((right.horizontal + (1f - left.horizontal)) * 0.5f).coerceIn(0f, 1f),
            y = ((right.vertical + left.vertical) * 0.5f).coerceIn(0f, 1f),
        )

    /** 랜드마크 목록에서 양안 홍채 시선 좌표를 바로 계산한다 (인덱스가 모자라면 null) */
    fun gazeFromLandmarks(points: List<FacePoint>): GazePoint? {
        if (points.size <= LEFT_IRIS_CENTER) return null
        val rIris = points[RIGHT_IRIS_CENTER]
        val lIris = points[LEFT_IRIS_CENTER]
        val right = eyeReading(rIris, points[RIGHT_EYE_INNER], points[RIGHT_EYE_OUTER])
        val left = eyeReading(lIris, points[LEFT_EYE_INNER], points[LEFT_EYE_OUTER])
        return combineEyes(right, left)
    }

    /**
     * 1.0.85 — 고개(얼굴) 중심 기준 코끝 위치 (0.5 = 정면). 고개 미세 보정 옵션을 켰을 때만 섞는다.
     *  - 기본값 gazeHeadMix = 0f 이면 전혀 쓰지 않는다 (고개를 움직여야 하는 피로 없음).
     */
    fun headRatio(points: List<FacePoint>): GazePoint? {
        if (points.size <= CHIN) return null
        val nose = points[NOSE_TIP]
        val a = points[CHEEK_A]
        val b = points[CHEEK_B]
        val top = points[FOREHEAD]
        val chin = points[CHIN]
        val w = b.x - a.x
        val h = chin.y - top.y
        val hx = if (abs(w) < 1e-4f) 0.5f else ((nose.x - a.x) / w).coerceIn(0f, 1f)
        val vy = if (abs(h) < 1e-4f) 0.5f else ((nose.y - top.y) / h).coerceIn(0f, 1f)
        // 세로는 코끝이 이마~턱의 약 55~65% 지점이 정면이므로 0.5 기준 보정
        return GazePoint(hx, (vy * 1.6f - 0.3f).coerceIn(0f, 1f))
    }

    /** 순수 눈동자 시선 [eye] 와 고개 비율 [head] 을 [headMix] 비율로 섞는다 (0 = 눈동자만, 최대 0.50 · 기본 0.20) */
    fun blendHead(eye: GazePoint, head: GazePoint?, headMix: Float): GazePoint {
        val w = headMix.coerceIn(0f, 0.50f)
        if (head == null || w <= 0f) return eye
        return GazePoint(
            x = (eye.x * (1f - w) + head.x * w).coerceIn(0f, 1f),
            y = (eye.y * (1f - w) + head.y * w).coerceIn(0f, 1f),
        )
    }

    /** 보정 전 기본 사상: 정면(0.5) → 화면 중앙, ±DEFAULT_RANGE 만큼 눈동자가 움직이면 화면 끝 */
    fun heuristicNormalized(gaze: GazePoint): Pair<Float, Float> {
        val nx = (0.5f + (gaze.x - 0.5f) / (2f * DEFAULT_RANGE_X)).coerceIn(0f, 1f)
        val ny = (0.5f + (gaze.y - 0.5f) / (2f * DEFAULT_RANGE_Y)).coerceIn(0f, 1f)
        return nx to ny
    }

    fun heuristicMap(gaze: GazePoint, width: Float, height: Float): ScreenPoint {
        val (nx, ny) = heuristicNormalized(gaze)
        return ScreenPoint(nx * width, ny * height)
    }
}

/** 5점 보정 샘플 하나: 화면의 [anchorX],[anchorY] 비율(0..1) 지점을 쳐다봤을 때 잰 눈동자 좌표 */
data class CalibrationSample(val anchorX: Float, val anchorY: Float, val eyeX: Float, val eyeY: Float)

/**
 * 1.0.85 — 5점 시선 보정.
 * 중앙·좌상·우상·좌하·우하 5곳에서 잰 (eyeX, eyeY) 와 화면 비율 좌표의 관계를 최소제곱 아핀 변환으로 푼다:
 *   screenX = a0 + a1*(ex-0.5) + a2*(ey-0.5)
 *   screenY = b0 + b1*(ex-0.5) + b2*(ey-0.5)
 * 어떤 눈동자 좌표든 화면 [0..width, 0..height] 로 사상하며, 가장자리로는 클램프한다.
 */
class GazeCalibration(val samples: List<CalibrationSample>) {

    private val ax: FloatArray
    private val ay: FloatArray
    val valid: Boolean

    init {
        val fit = fitAffine(samples)
        valid = fit != null
        ax = fit?.first ?: floatArrayOf(0.5f, 0f, 0f)
        ay = fit?.second ?: floatArrayOf(0.5f, 0f, 0f)
    }

    /** 눈동자 좌표 → 화면 비율(0..1) */
    fun mapNormalized(gaze: GazePoint): Pair<Float, Float> {
        val dx = gaze.x - 0.5f
        val dy = gaze.y - 0.5f
        val nx = (ax[0] + ax[1] * dx + ax[2] * dy).coerceIn(0f, 1f)
        val ny = (ay[0] + ay[1] * dx + ay[2] * dy).coerceIn(0f, 1f)
        return nx to ny
    }

    fun map(gaze: GazePoint, width: Float, height: Float): ScreenPoint {
        if (!valid) return GazeMath.heuristicMap(gaze, width, height)
        val (nx, ny) = mapNormalized(gaze)
        return ScreenPoint(nx * width, ny * height)
    }

    fun toJson(): String {
        val arr = JSONArray()
        samples.forEach { s ->
            arr.put(
                JSONObject()
                    .put("ax", s.anchorX.toDouble()).put("ay", s.anchorY.toDouble())
                    .put("ex", s.eyeX.toDouble()).put("ey", s.eyeY.toDouble())
            )
        }
        return JSONObject().put("version", 1).put("samples", arr).toString()
    }

    companion object {
        /** 5점 보정 지점: 중앙, 좌상, 우상, 좌하, 우하 (화면 비율 0..1) */
        val ANCHORS: List<Pair<Float, Float>> = listOf(
            0.50f to 0.50f,
            0.15f to 0.15f,
            0.85f to 0.15f,
            0.15f to 0.85f,
            0.85f to 0.85f,
        )
        val ANCHOR_LABELS: List<String> = listOf("중앙", "왼쪽 위", "오른쪽 위", "왼쪽 아래", "오른쪽 아래")
        const val MIN_SAMPLES = 4

        /** 5점 샘플로 최소제곱 아핀 변환을 푼다. 점이 부족하거나 한 직선 위에 모여 풀 수 없으면 null */
        fun fit(samples: List<CalibrationSample>): GazeCalibration? =
            if (samples.size >= MIN_SAMPLES && fitAffine(samples) != null) GazeCalibration(samples) else null

        fun fromJson(raw: String?): GazeCalibration? {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty()) return null
            return runCatching {
                val o = JSONObject(t)
                val arr = o.optJSONArray("samples") ?: return null
                val list = mutableListOf<CalibrationSample>()
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    list += CalibrationSample(
                        s.optDouble("ax", 0.5).toFloat(), s.optDouble("ay", 0.5).toFloat(),
                        s.optDouble("ex", 0.5).toFloat(), s.optDouble("ey", 0.5).toFloat(),
                    )
                }
                if (list.size < MIN_SAMPLES) null else fit(list)?.takeIf { it.valid }
            }.getOrNull()
        }

        /** 정규방정식(3×3)을 가우스 소거로 풀어 (X 변환 계수, Y 변환 계수) 를 돌려준다 */
        private fun fitAffine(samples: List<CalibrationSample>): Pair<FloatArray, FloatArray>? {
            if (samples.size < 3) return null
            val m = Array(3) { DoubleArray(3) }
            val vx = DoubleArray(3)
            val vy = DoubleArray(3)
            for (s in samples) {
                val f = doubleArrayOf(1.0, (s.eyeX - 0.5f).toDouble(), (s.eyeY - 0.5f).toDouble())
                for (i in 0..2) {
                    for (j in 0..2) m[i][j] += f[i] * f[j]
                    vx[i] += f[i] * s.anchorX.toDouble()
                    vy[i] += f[i] * s.anchorY.toDouble()
                }
            }
            // 아핀 계수가 비정상적으로 커지지 않게 아주 약한 정칙화(ridge)
            for (i in 1..2) m[i][i] += 1e-6
            val wx = solve3(m, vx) ?: return null
            val wy = solve3(m, vy) ?: return null
            // 기울기가 0 에 가까우면(눈동자를 전혀 못 읽음) 보정으로 보지 않는다
            if (hypot(wx[1], wx[2]) < 1e-4 || hypot(wy[1], wy[2]) < 1e-4) return null
            return floatArrayOf(wx[0].toFloat(), wx[1].toFloat(), wx[2].toFloat()) to
                floatArrayOf(wy[0].toFloat(), wy[1].toFloat(), wy[2].toFloat())
        }

        private fun solve3(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
            val a = Array(3) { a0[it].copyOf() }
            val b = b0.copyOf()
            for (col in 0..2) {
                var pivot = col
                for (r in col + 1..2) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
                if (abs(a[pivot][col]) < 1e-12) return null
                val tmpA = a[col]; a[col] = a[pivot]; a[pivot] = tmpA
                val tmpB = b[col]; b[col] = b[pivot]; b[pivot] = tmpB
                for (r in col + 1..2) {
                    val f = a[r][col] / a[col][col]
                    for (c in col..2) a[r][c] -= f * a[col][c]
                    b[r] -= f * b[col]
                }
            }
            val x = DoubleArray(3)
            for (r in 2 downTo 0) {
                var sum = b[r]
                for (c in r + 1..2) sum -= a[r][c] * x[c]
                x[r] = sum / a[r][r]
            }
            return x
        }
    }
}

/**
 * 1.0.85 — 적응형 EMA 스무딩 + 떨림 데드존 (One-Euro 스타일 속도 적응형).
 * 1.0.87 — 데드존 5→6px, minAlpha 0.22→0.28, speedRef 1200→900 으로 튜닝:
 *  작은 떨림은 더 확실히 잡고, 시선을 옮길 때는 쫀득하고 빠르게 따라온다.
 *  - 목표가 현재 커서에서 [deadzonePx] 안쪽이면 무시한다 (작은 떨림·미세 흔들림 차단).
 *  - 빠르게 시선을 옮길 때는 속도에 비례해 [maxAlpha](≈0.95) 로 거의 즉시 따라가고,
 *    천천히 움직일 때는 [minAlpha](≈0.28) 로 부드럽게 따라간다.
 */
class GazeSmoother(
    private val minAlpha: Float = 0.28f,
    private val maxAlpha: Float = 0.95f,
    private val speedRefPxPerSec: Float = 900f,
    private val deadzonePx: Float = 6f,
) {
    var current: ScreenPoint? = null
        private set

    fun reset(p: ScreenPoint) {
        current = p
    }

    fun update(target: ScreenPoint, dtMs: Float): ScreenPoint {
        val cur = current
        if (cur == null) {
            current = target
            return target
        }
        val dx = target.x - cur.x
        val dy = target.y - cur.y
        val dist = hypot(dx, dy)
        if (dist <= deadzonePx) return cur
        val dtSec = dtMs.coerceAtLeast(1f) / 1000f
        val speed = dist / dtSec
        val k = (speed / speedRefPxPerSec).coerceIn(0f, 1f)
        val alpha = (minAlpha + (maxAlpha - minAlpha) * k).coerceIn(minAlpha, maxAlpha)
        val next = ScreenPoint(cur.x + dx * alpha, cur.y + dy * alpha)
        current = next
        return next
    }
}

/**
 * 1.0.87 — 자동 정면 영점 보정(Auto Zero-Offset).
 *
 * 서비스 시작(또는 "정면 다시 맞추기") 뒤 처음 눈 뜬 [frames](15)프레임의 시선 평균을
 * 정면(0.5, 0.5)으로 잡는다. 태블릿을 내려다보는 각도나 카메라 위치 때문에 눈동자 중심이
 * 0.5 에서 치우쳐 있어도 화면 중앙이 정면이 되어 화면 구석구석까지 닿는다.
 *  - 표본을 모으는 동안에는 (0.5, 0.5) 를 돌려줘 커서가 화면 중앙에 머문다.
 *  - 표본이 다 차면 [centered] 로 (0.5 + gaze − center) 를 돌려준다.
 */
class GazeAutoCenter(val frames: Int = GazeMath.AUTO_ZERO_FRAMES) {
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

    /** 한 프레임 관찰하고 영점 적용된 시선 좌표를 돌려준다 */
    fun observe(gaze: GazePoint): GazePoint {
        if (count < frames) {
            sumX += gaze.x
            sumY += gaze.y
            count++
            centerX = sumX / count
            centerY = sumY / count
            if (count < frames) return GazePoint(0.5f, 0.5f)
        }
        return centered(gaze)
    }

    /** 현재 영점 기준으로 시선을 (0.5, 0.5) 정면화한다 */
    fun centered(gaze: GazePoint): GazePoint {
        if (count == 0) return gaze
        return GazePoint(
            x = (0.5f + gaze.x - centerX).coerceIn(0f, 1f),
            y = (0.5f + gaze.y - centerY).coerceIn(0f, 1f),
        )
    }
}

/** 자석 스냅 대상 하나 (접근성 트리의 클릭 가능한 버튼 bounds) */
data class SnapTarget(val centerX: Float, val centerY: Float, val width: Float = 0f, val height: Float = 0f) {
    fun contains(x: Float, y: Float): Boolean =
        width > 0f && height > 0f && abs(x - centerX) <= width / 2f && abs(y - centerY) <= height / 2f
}

/**
 * 1.0.85 — 자석 스냅(Snap-to-Item): 시선 커서 [radiusPx] 안에 클릭 가능한 버튼이 있으면
 * 그 중심 쪽으로 부드럽게 당겨 작은 아이콘도 잘 맞게 한다.
 */
object GazeSnap {
    /** 자석 반경 기본값 (dp) */
    const val DEFAULT_RADIUS_DP = 40f
    /** 반경 가장자리에서 당기는 최대 비율 */
    const val PULL_STRENGTH = 0.55f
    /** 버튼 안에 들어왔을 때 중심으로 강하게 당기는 비율 */
    const val INSIDE_PULL = 0.75f

    fun nearest(cursor: ScreenPoint, targets: List<SnapTarget>, radiusPx: Float): SnapTarget? =
        targets.asSequence()
            .filter { t ->
                hypot(t.centerX - cursor.x, t.centerY - cursor.y) <= radiusPx || t.contains(cursor.x, cursor.y)
            }
            .minByOrNull { hypot(it.centerX - cursor.x, it.centerY - cursor.y) }

    fun snap(cursor: ScreenPoint, targets: List<SnapTarget>, radiusPx: Float): ScreenPoint {
        val t = nearest(cursor, targets, radiusPx) ?: return cursor
        val dx = t.centerX - cursor.x
        val dy = t.centerY - cursor.y
        val d = hypot(dx, dy)
        if (d <= 0.001f) return cursor
        val factor = if (t.contains(cursor.x, cursor.y)) INSIDE_PULL
        else (PULL_STRENGTH * (1f - d / radiusPx)).coerceIn(0f, PULL_STRENGTH)
        return ScreenPoint(cursor.x + dx * factor, cursor.y + dy * factor)
    }
}
