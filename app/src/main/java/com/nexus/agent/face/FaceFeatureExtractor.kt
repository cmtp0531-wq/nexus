package com.nexus.agent.face

import android.content.Context
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * 1.0.63 — ML Kit 얼굴 감지(정확 모드 · 모든 랜드마크 · 모든 윤곽선) 결과와 카메라 휘도 프레임을
 * [FaceSample] 로 바꾸는 추출기. 여기서 나온 숫자 벡터만 저장·비교되며 이미지 원본은 어디에도 남지 않는다.
 * 1.0.69 — 눈 뜸 분류(CLASSIFICATION_MODE_ALL) 추가 · YUV_420_888 → RGB 변환 · 양눈 정렬 112×112 크롭으로
 *          MobileFaceNet 192차원 임베딩을 뽑는다(원본 픽셀은 메모리에서 즉시 폐기).
 */
object FaceFeatureExtractor {
    /** 프레임 짧은 변 대비 얼굴 박스 최소 비율 (너무 멀거나 작은 얼굴은 거부) */
    const val MIN_FACE_SIZE_RATIO = 0.16f
    const val MIN_EYE_DIST_PX = 10f
    const val MAX_ROLL_DEGREES = 30f
    const val CROP_SCALE = 1.16f
    /** 1.0.69 — 눈 뜸 확률 기준 (양쪽 눈 모두 이 값 이상이어야 유효 샘플) */
    const val EYE_OPEN_THRESHOLD = FaceProfileCalc.EYE_OPEN_THRESHOLD

    fun detectorOptions(): FaceDetectorOptions = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
        // 1.0.69 — 눈 뜸(주시) 확인을 위해 얼굴 분류(눈 뜸·미소 확률)를 켠다
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.15f)
        .build()

    fun detector(): FaceDetector = FaceDetection.getClient(detectorOptions())

    /** ImageProxy 의 Y 평면을 꺼내 회전 보정된 휘도 프레임으로 만든다 */
    fun lumaFromProxy(proxy: ImageProxy): LumaFrame? {
        val plane = proxy.planes.firstOrNull() ?: return null
        val raw = FaceProfileCalc.lumaFromPlanes(
            plane.buffer, proxy.width, proxy.height, plane.rowStride, plane.pixelStride,
        )
        return FaceProfileCalc.rotateLuma(raw, proxy.width, proxy.height, proxy.imageInfo.rotationDegrees)
    }

    /** 1.0.69 — ImageProxy 의 Y/U/V 평면을 RGB 로 바꾸고 회전 보정한다 (메모리 전용 · 저장 안 함) */
    fun rgbFromProxy(proxy: ImageProxy): RgbFrame? {
        val planes = proxy.planes
        if (planes.size < 3) return null
        val y = planes[0]
        val u = planes[1]
        val v = planes[2]
        val raw = FaceProfileCalc.rgbFromPlanes(
            y.buffer, y.rowStride, y.pixelStride,
            u.buffer, u.rowStride, u.pixelStride,
            v.buffer, v.rowStride, v.pixelStride,
            proxy.width, proxy.height,
        )
        return FaceProfileCalc.rotateRgb(raw, proxy.imageInfo.rotationDegrees)
    }

    /** 1.0.69 — ML Kit 얼굴 분류의 눈 뜸 확률로 주시 여부를 판정한다 */
    fun eyesOpen(face: Face): Boolean =
        FaceProfileCalc.eyesOpen(face.leftEyeOpenProbability, face.rightEyeOpenProbability, EYE_OPEN_THRESHOLD)

    /** ML Kit Face 한 개에서 패치 벡터 + 기하 비율 + MobileFaceNet 임베딩을 뽑는다. 품질이 부족하면 null */
    fun sampleFromFace(
        face: Face,
        frame: LumaFrame,
        rgbFrame: RgbFrame? = null,
        context: Context? = null,
        pose: String = "",
        now: Long = System.currentTimeMillis(),
    ): FaceSample? {
        val box = face.boundingBox
        val minSide = minOf(frame.width, frame.height) * MIN_FACE_SIZE_RATIO
        if (box.width() < minSide || box.height() < minSide) return null
        val le = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return null
        val re = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return null
        val eyeA = if (le.x <= re.x) FacePoint(le.x, le.y) else FacePoint(re.x, re.y)
        val eyeB = if (le.x <= re.x) FacePoint(re.x, re.y) else FacePoint(le.x, le.y)
        val dx = eyeB.x - eyeA.x
        val dy = eyeB.y - eyeA.y
        val eyeDist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (eyeDist < MIN_EYE_DIST_PX) return null
        val roll = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (abs(roll) > MAX_ROLL_DEGREES) return null
        val side = max(box.width(), box.height()) * CROP_SCALE
        val cx = box.exactCenterX()
        val cy = box.exactCenterY()
        val patch = FaceProfileCalc.extractPatch(
            frame.data, frame.width, frame.height, cx, cy, side, side, rollDegrees = roll,
        ) ?: return null

        val points = HashMap<String, FacePoint>()
        points[FaceGeometry.LEFT_EYE] = eyeA
        points[FaceGeometry.RIGHT_EYE] = eyeB
        face.getLandmark(FaceLandmark.NOSE_BASE)?.position?.let { points[FaceGeometry.NOSE] = FacePoint(it.x, it.y) }
        val ml = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
        val mr = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
        if (ml != null && mr != null) {
            val left = if (ml.x <= mr.x) ml else mr
            val right = if (ml.x <= mr.x) mr else ml
            points[FaceGeometry.MOUTH_LEFT] = FacePoint(left.x, left.y)
            points[FaceGeometry.MOUTH_RIGHT] = FacePoint(right.x, right.y)
        }
        val cheeks = listOfNotNull(
            face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position,
            face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position,
        ).sortedBy { it.x }
        if (cheeks.size == 2) {
            points[FaceGeometry.CHEEK_LEFT] = FacePoint(cheeks[0].x, cheeks[0].y)
            points[FaceGeometry.CHEEK_RIGHT] = FacePoint(cheeks[1].x, cheeks[1].y)
        }
        val ears = listOfNotNull(
            face.getLandmark(FaceLandmark.LEFT_EAR)?.position,
            face.getLandmark(FaceLandmark.RIGHT_EAR)?.position,
        ).sortedBy { it.x }
        if (ears.size == 2) {
            points[FaceGeometry.EAR_LEFT] = FacePoint(ears[0].x, ears[0].y)
            points[FaceGeometry.EAR_RIGHT] = FacePoint(ears[1].x, ears[1].y)
        }
        face.getContour(FaceContour.FACE)?.points?.maxByOrNull { it.y }?.let {
            points[FaceGeometry.CHIN] = FacePoint(it.x, it.y)
        }
        val geometry = FaceProfileCalc.ratios(points)

        // 1.0.69 — 주시(눈 뜸) 검사. 눈을 감고 있으면 임베딩 뽑기를 건너뛰고 eyesOpen=false 로 돌려준다
        val open = eyesOpen(face)
        var embedding: List<Float> = emptyList()
        if (open && rgbFrame != null && context != null) {
            val crop = FaceProfileCalc.alignFaceCrop(rgbFrame, eyeA, eyeB)
            embedding = MobileFaceNet.embedCrop(context, crop) ?: emptyList()
        }
        return FaceSample(
            patch = patch,
            geometry = geometry,
            createdAt = now,
            pose = pose,
            embedding = embedding,
            eyesOpen = open,
        )
    }
}
