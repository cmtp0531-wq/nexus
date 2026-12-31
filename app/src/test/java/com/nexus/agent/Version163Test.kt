package com.nexus.agent

import com.nexus.agent.face.FaceGeometry
import com.nexus.agent.face.FaceLockPolicy
import com.nexus.agent.face.FaceMatch
import com.nexus.agent.face.FacePoint
import com.nexus.agent.face.FaceProfile
import com.nexus.agent.face.FaceProfileCalc
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.FaceSensitivity
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.63 —
 * ① 온디바이스 자체 얼굴 학습·인식 순수 엔진: 조명 정규화 20×20 패치, 랜드마크 기하 비율 9종,
 *    코사인 유사도, 다중 샘플(5컷) 매칭, 감도 3단계(엄격·보통·여유)
 * ② 카메라 프레임(Y 평면) 추출·회전 보정
 * ③ JSON 직렬화 왕복 · 이미지 원본 미저장(숫자 벡터만)
 * ④ 자체 얼굴 잠금 안전 정책(미등록 시 잠금 금지 · 오등록 시 해제 금지)
 * ⑤ 전용 화면·설정 메뉴·기존 생체인증 잠금과 분리 연결
 * ⑥ 버전 63
 */
class Version163Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun faceSrc(name: String) = src("src/main/java/com/nexus/agent/face/$name")
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")

    // ─────────── 합성 얼굴 이미지 ───────────

    private data class SynthFace(
        val faceRx: Float, val faceRy: Float,
        val eyeGap: Float, val eyeY: Float, val eyeR: Float,
        val noseLen: Float, val noseW: Float,
        val mouthGap: Float, val mouthW: Float,
        val cheekSpread: Float, val cheekY: Float,
        val earSpread: Float, val earY: Float,
        val chinY: Float,
    )

    private val personA = SynthFace(
        faceRx = 58f, faceRy = 78f, eyeGap = 46f, eyeY = -24f, eyeR = 6.5f,
        noseLen = 26f, noseW = 8.5f, mouthGap = 20f, mouthW = 30f,
        cheekSpread = 70f, cheekY = 6f, earSpread = 112f, earY = -22f, chinY = 66f,
    )
    private val personB = SynthFace(
        faceRx = 74f, faceRy = 68f, eyeGap = 62f, eyeY = -16f, eyeR = 8.5f,
        noseLen = 15f, noseW = 12f, mouthGap = 26f, mouthW = 46f,
        cheekSpread = 104f, cheekY = 4f, earSpread = 146f, earY = -14f, chinY = 64f,
    )

    private fun synthImage(
        params: SynthFace,
        size: Int = 220,
        cx: Float = 110f,
        cy: Float = 110f,
        brightness: Float = 1f,
        offset: Int = 0,
        noise: Int = 0,
        noiseSeed: Long = 1L,
        tiltDeg: Float = 0f,
    ): IntArray {
        val out = IntArray(size * size)
        val rad = Math.toRadians(tiltDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        var seed = noiseSeed * 7919L + 17L
        fun rnd(): Int {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return ((seed ushr 33) % (2 * noise + 1)).toInt() - noise
        }
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = x - cx
                val dy = y - cy
                val lx = dx * c + dy * s
                val ly = -dx * s + dy * c
                var v = faceValue(lx, ly, params)
                v = v * brightness + offset
                if (noise > 0) v += rnd()
                out[y * size + x] = v.roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    private fun faceValue(px: Float, py: Float, p: SynthFace): Float {
        val nx = px / p.faceRx
        val ny = py / p.faceRy
        val r2 = nx * nx + ny * ny
        if (r2 > 1f) return 105f
        val edge = sqrt(r2).coerceIn(0f, 1f)
        var v = 188f - 36f * edge * edge
        // 눈썹
        if (abs(py - (p.eyeY - 13f)) < 3.4f && abs(px) > p.eyeGap / 2f - 9f && abs(px) < p.eyeGap / 2f + 9f) v -= 58f
        // 눈
        for (ex in listOf(-p.eyeGap / 2f, p.eyeGap / 2f)) {
            val d = sqrt((px - ex) * (px - ex) + (py - p.eyeY) * (py - p.eyeY))
            if (d < p.eyeR) v = 36f + d * 2f
        }
        // 코
        val ntx = px / (p.noseW * 0.5f)
        val nty = (py - (p.eyeY + p.noseLen * 0.5f)) / (p.noseLen * 0.5f)
        if (ntx * ntx + nty * nty <= 1f) v -= 40f
        val tipY = p.eyeY + p.noseLen
        val ntx2 = px / (p.noseW * 0.72f)
        val nty2 = (py - tipY) / 4.2f
        if (ntx2 * ntx2 + nty2 * nty2 <= 1f) v -= 32f
        // 입
        val mouthY = p.eyeY + p.noseLen + p.mouthGap
        val mx = px / (p.mouthW * 0.5f)
        val my = (py - mouthY) / 5.2f
        if (mx * mx + my * my <= 1f) v -= 92f
        // 턱 아래 그림자
        if (abs(px) < p.mouthW * 0.32f && abs(py - (mouthY + 11f)) < 3f) v -= 14f
        // 볼 밝기
        for (cxp in listOf(-p.cheekSpread / 2f, p.cheekSpread / 2f)) {
            val d = sqrt((px - cxp) * (px - cxp) + (py - p.cheekY) * (py - p.cheekY))
            if (d < 11f) v += 10f
        }
        return v.coerceIn(0f, 255f)
    }

    private fun geomPoints(p: SynthFace, cx: Float = 110f, cy: Float = 110f): Map<String, FacePoint> {
        val mouthY = p.eyeY + p.noseLen + p.mouthGap
        return mapOf(
            FaceGeometry.LEFT_EYE to FacePoint(cx - p.eyeGap / 2f, cy + p.eyeY),
            FaceGeometry.RIGHT_EYE to FacePoint(cx + p.eyeGap / 2f, cy + p.eyeY),
            FaceGeometry.NOSE to FacePoint(cx, cy + p.eyeY + p.noseLen),
            FaceGeometry.MOUTH_LEFT to FacePoint(cx - p.mouthW / 2f, cy + mouthY),
            FaceGeometry.MOUTH_RIGHT to FacePoint(cx + p.mouthW / 2f, cy + mouthY),
            FaceGeometry.CHEEK_LEFT to FacePoint(cx - p.cheekSpread / 2f, cy + p.cheekY),
            FaceGeometry.CHEEK_RIGHT to FacePoint(cx + p.cheekSpread / 2f, cy + p.cheekY),
            FaceGeometry.EAR_LEFT to FacePoint(cx - p.earSpread / 2f, cy + p.earY),
            FaceGeometry.EAR_RIGHT to FacePoint(cx + p.earSpread / 2f, cy + p.earY),
            FaceGeometry.CHIN to FacePoint(cx, cy + p.chinY),
        )
    }

    private fun sampleFromSynth(
        params: SynthFace,
        brightness: Float = 1f,
        offset: Int = 0,
        noise: Int = 0,
        noiseSeed: Long = 1L,
        tiltDeg: Float = 0f,
        shiftX: Float = 0f,
        shiftY: Float = 0f,
        pose: String = "",
    ): FaceSample {
        val size = 220
        val cx = 110f + shiftX
        val cy = 110f + shiftY
        val img = synthImage(params, size, cx, cy, brightness, offset, noise, noiseSeed, tiltDeg)
        val side = 2f * maxOf(params.faceRx, params.faceRy) * 1.16f
        val patch = FaceProfileCalc.extractPatch(img, size, size, cx, cy, side, side, rollDegrees = tiltDeg)
        assertNotNull("합성 얼굴 패치를 뽑아야 한다", patch)
        return FaceSample(
            patch = patch!!,
            geometry = FaceProfileCalc.ratios(geomPoints(params, cx, cy)),
            createdAt = 1700000000000L,
            pose = pose,
        )
    }

    // ─────────── ① 카메라 휘도 프레임 · 회전 ───────────

    @Test fun lumaPlanesRespectStridesAndRotateLumaIsCorrect() {
        // rowStride 5 · pixelStride 1 · 3×2 (뒤쪽 패딩 99 는 무시)
        val buf = ByteBuffer.wrap(byteArrayOf(10, 20, 30, 99, 99, 40, 50, 60, 99, 99))
        val luma = FaceProfileCalc.lumaFromPlanes(buf, 3, 2, rowStride = 5, pixelStride = 1)
        assertEquals(listOf(10, 20, 30, 40, 50, 60), luma.toList())

        // pixelStride 2
        val buf2 = ByteBuffer.wrap(byteArrayOf(7, 0, 8, 0, 0, 0, 9, 0, 10, 0, 0, 0))
        val luma2 = FaceProfileCalc.lumaFromPlanes(buf2, 2, 2, rowStride = 6, pixelStride = 2)
        assertEquals(listOf(7, 8, 9, 10), luma2.toList())

        // 2×2 [[1,2],[3,4]] 시계방향 90° → [[3,1],[4,2]]
        val src2 = intArrayOf(1, 2, 3, 4)
        val r90 = FaceProfileCalc.rotateLuma(src2, 2, 2, 90)
        assertEquals(2, r90.width); assertEquals(2, r90.height)
        assertEquals(listOf(3, 1, 4, 2), r90.data.toList())
        assertEquals(listOf(4, 3, 2, 1), FaceProfileCalc.rotateLuma(src2, 2, 2, 180).data.toList())
        assertEquals(listOf(2, 4, 1, 3), FaceProfileCalc.rotateLuma(src2, 2, 2, 270).data.toList())
        assertEquals(listOf(1, 2, 3, 4), FaceProfileCalc.rotateLuma(src2, 2, 2, 0).data.toList())
        assertEquals(listOf(1, 2, 3, 4), FaceProfileCalc.rotateLuma(src2, 2, 2, -360).data.toList())

        // 3×2 → 90° 는 2×3, 다시 270° 회전하면 원본으로 돌아온다
        val src32 = intArrayOf(1, 2, 3, 4, 5, 6)
        val a = FaceProfileCalc.rotateLuma(src32, 3, 2, 90)
        assertEquals(2, a.width); assertEquals(3, a.height)
        // 원본 [[1,2,3],[4,5,6]] → 90°cw [[4,1],[5,2],[6,3]]
        assertEquals(listOf(4, 1, 5, 2, 6, 3), a.data.toList())
        val back = FaceProfileCalc.rotateLuma(a.data, a.width, a.height, 270)
        assertEquals(3, back.width); assertEquals(2, back.height)
        assertEquals(src32.toList(), back.data.toList())
    }

    // ─────────── ② 조명 정규화 패치 · 기하 비율 ───────────

    @Test fun patchIsRobustToLightingNoiseShiftAndRoll() {
        val base = sampleFromSynth(personA)
        assertEquals(FaceProfileCalc.PATCH_SIZE, base.patch.size)
        assertEquals(FaceProfileCalc.GEOMETRY_SIZE, base.geometry.size)

        // 밝기 0.72배 + +22 오프셋(조명 변화) → 정규화 후 거의 같다
        val bright = sampleFromSynth(personA, brightness = 0.72f, offset = 22)
        val cBright = FaceProfileCalc.cosine(base.patch, bright.patch)
        assertTrue("조명 정규화 코사인($cBright) ≥ 0.97", cBright >= 0.97f)

        // 노이즈 ±4
        val noisy = sampleFromSynth(personA, noise = 4, noiseSeed = 3L)
        val cNoisy = FaceProfileCalc.cosine(base.patch, noisy.patch)
        assertTrue("노이즈 코사인($cNoisy) ≥ 0.90", cNoisy >= 0.90f)

        // 위치 2px 이동
        val shifted = sampleFromSynth(personA, shiftX = 2f, shiftY = -1.5f)
        val cShift = FaceProfileCalc.cosine(base.patch, shifted.patch)
        assertTrue("이동 코사인($cShift) ≥ 0.88", cShift >= 0.88f)

        // 4° 기울어진 얼굴 + roll 보정 → 수평 얼굴과 비슷
        val tilted = sampleFromSynth(personA, tiltDeg = 4f, noise = 2, noiseSeed = 5L)
        val cTilt = FaceProfileCalc.cosine(base.patch, tilted.patch)
        assertTrue("roll 보정 코사인($cTilt) ≥ 0.88", cTilt >= 0.88f)

        // 타원 마스크: 모서리(0,0)는 0, 안쪽은 0이 아니다
        assertEquals(0f, base.patch[0], 0.0001f)
        assertEquals(0f, base.patch[FaceProfileCalc.PATCH_SIZE - 1], 0.0001f)
        assertTrue(base.patch.any { abs(it) > 0.2f })

        // 패치 밖으로 얼굴이 잘리면 null
        val img = synthImage(personA)
        assertNull(FaceProfileCalc.extractPatch(img, 220, 220, 2f, 2f, 150f, 150f))
        assertNull(FaceProfileCalc.extractPatch(img, 220, 220, 110f, 110f, 2f, 2f))
        assertNull(FaceProfileCalc.extractPatch(IntArray(10), 220, 220, 110f, 110f, 150f, 150f))

        // normalizePatch: 마스크 밖은 0 · 안쪽은 평균 0
        val raw = floatArrayOf(1f, 2f, 3f, 4f)
        val mask = booleanArrayOf(true, true, false, true)
        val norm = FaceProfileCalc.normalizePatch(raw, mask, equalize = true)
        assertEquals(0f, norm[2], 0.0001f)
        val meanInside = (norm[0] + norm[1] + norm[3]) / 3f
        assertEquals(0f, meanInside, 0.0001f)
    }

    @Test fun geometryRatiosComeFromLandmarksAndIgnoreMissing() {
        val ptsA = geomPoints(personA)
        val rA = FaceProfileCalc.ratios(ptsA)
        assertEquals(FaceProfileCalc.GEOMETRY_SIZE, rA.size)
        // 눈-코 거리 = noseLen, 눈 사이 = eyeGap
        assertEquals(personA.noseLen / personA.eyeGap, rA[0], 0.002f)
        // 입 너비
        assertEquals(personA.mouthW / personA.eyeGap, rA[2], 0.002f)
        // 양귀 너비
        assertEquals(personA.earSpread / personA.eyeGap, rA[7], 0.002f)
        // 입중심-턱 거리 (chinY - mouthY = 66 - 22 = 44)
        assertEquals(44f / personA.eyeGap, rA[8], 0.002f)

        // 같은 사람 + 작은 흔들림 → 높은 기하 유사도
        val jitter = FacePoint(2f, -1.5f)
        val jittered = geomPoints(personA).mapValues { (_, p) -> FacePoint(p.x + jitter.x, p.y + jitter.y) }
        val gSame = FaceProfileCalc.geometrySimilarity(rA, FaceProfileCalc.ratios(jittered))
        assertNotNull(gSame)
        assertTrue("같은 사람 기하 유사도($gSame) ≥ 0.85", gSame!! >= 0.85f)

        // 다른 사람 → 낮은 기하 유사도
        val rB = FaceProfileCalc.ratios(geomPoints(personB))
        val gDiff = FaceProfileCalc.geometrySimilarity(rA, rB)
        assertNotNull(gDiff)
        assertTrue("다른 사람 기하 유사도($gDiff) ≤ 0.55", gDiff!! <= 0.55f)

        // 눈이 없으면 기하 비율 없음 → null, 눈만 있으면 일부만 채운다
        val noEyes = ptsA - FaceGeometry.LEFT_EYE - FaceGeometry.RIGHT_EYE
        assertTrue(FaceProfileCalc.ratios(noEyes).all { it == 0f })
        assertNull(FaceProfileCalc.geometrySimilarity(FaceProfileCalc.ratios(noEyes), rA))
        val eyesOnly = ptsA.filterKeys { it == FaceGeometry.LEFT_EYE || it == FaceGeometry.RIGHT_EYE }
        val rEyes = FaceProfileCalc.ratios(eyesOnly)
        assertTrue(rEyes.all { it == 0f })
        assertNull(FaceProfileCalc.geometrySimilarity(rEyes, rA))
    }

    // ─────────── ③ 동일인/타인 구분 · 다중 샘플 매칭 ───────────

    @Test fun samePersonMatchesAndDifferentPersonDoesNot() {
        val aBase = sampleFromSynth(personA, pose = "정면")
        val aVariant = sampleFromSynth(personA, brightness = 0.82f, offset = 12, noise = 3, noiseSeed = 11L, shiftX = 1.5f, tiltDeg = 2f)
        val bBase = sampleFromSynth(personB, pose = "정면")

        val patchSame = FaceProfileCalc.cosine(aBase.patch, aVariant.patch)
        val patchDiff = FaceProfileCalc.cosine(aBase.patch, bBase.patch)
        assertTrue("패치 동일인($patchSame) ≥ 0.90", patchSame >= 0.90f)
        assertTrue("패치 타인($patchDiff) ≤ 0.80", patchDiff <= 0.80f)

        val simSame = FaceProfileCalc.sampleSimilarity(aBase, aVariant)
        val simDiff = FaceProfileCalc.sampleSimilarity(aBase, bBase)
        assertTrue("동일인 종합 유사도($simSame) ≥ ${FaceSensitivity.NORMAL.threshold}", simSame >= FaceSensitivity.NORMAL.threshold)
        assertTrue("타인 종합 유사도($simDiff) ≤ ${FaceSensitivity.LOOSE.threshold}", simDiff <= FaceSensitivity.LOOSE.threshold)
        assertTrue("동일인($simSame) > 타인($simDiff)", simSame > simDiff + 0.12f)

        // 기하가 없는 샘플(패치만)은 패치 코사인만으로 비교한다 (같은 패치면 1.0)
        val gMissing = FaceSample(patch = aBase.patch, geometry = emptyList())
        assertEquals(1.0f, FaceProfileCalc.sampleSimilarity(aBase, gMissing), 0.0005f)
        val gMissingVariant = FaceSample(patch = aVariant.patch, geometry = emptyList())
        assertEquals(patchSame.coerceIn(0f, 1f), FaceProfileCalc.sampleSimilarity(aBase, gMissingVariant), 0.0005f)

        // 패치가 비거나 크기가 다르면 0
        assertEquals(0f, FaceProfileCalc.sampleSimilarity(FaceSample(emptyList(), emptyList()), aBase), 0.0001f)
        assertEquals(0f, FaceProfileCalc.sampleSimilarity(FaceSample(List(10) { 1f }, emptyList()), aBase), 0.0001f)
    }

    @Test fun multiSampleProfileUsesBestAndTopTwoAverage() {
        // 5컷: 정면 + 여러 자세/조명 변형
        val samples = listOf(
            sampleFromSynth(personA, pose = "정면"),
            sampleFromSynth(personA, brightness = 0.86f, offset = 8, noise = 2, noiseSeed = 21L, shiftX = -2f, pose = "왼쪽으로 살짝"),
            sampleFromSynth(personA, brightness = 1.12f, offset = -6, noise = 2, noiseSeed = 22L, shiftX = 2f, pose = "오른쪽으로 살짝"),
            sampleFromSynth(personA, tiltDeg = 3f, noise = 3, noiseSeed = 23L, pose = "위로 살짝"),
            sampleFromSynth(personA, tiltDeg = -3f, brightness = 0.9f, offset = 5, noise = 3, noiseSeed = 24L, pose = "아래로 살짝"),
        )
        val profile = FaceProfile(samples = samples, enrolledAt = 1700000000000L)
        assertEquals(5, profile.sampleCount)

        val fresh = sampleFromSynth(personA, brightness = 0.93f, offset = 4, noise = 3, noiseSeed = 31L, shiftX = 1f, tiltDeg = 1f)
        val match = FaceProfileCalc.match(profile, fresh, FaceSensitivity.NORMAL)
        assertTrue("같은 사람은 보통 감도에서 일치해야 한다: $match", match.matched)
        assertTrue("점수 ${match.score} ≥ 0.77", match.score >= 0.77f)
        assertTrue(match.percent in 77..100)
        assertEquals(5, match.sampleCount)
        assertTrue(match.hasProfile)
        assertTrue(match.best >= match.topAverage)
        // 최고/상위 평균 공식
        assertEquals((match.best + match.topAverage) / 2f, match.score, 0.0005f)

        // 다른 사람은 일치하지 않는다
        val other = sampleFromSynth(personB, brightness = 0.95f, offset = 3, noise = 3, noiseSeed = 41L)
        val otherMatch = FaceProfileCalc.match(profile, other, FaceSensitivity.NORMAL)
        assertFalse("다른 사람은 일치하면 안 된다: $otherMatch", otherMatch.matched)
        assertTrue("다른 사람 점수(${otherMatch.score}) < 보통 기준", otherMatch.score < FaceSensitivity.NORMAL.threshold)
        assertFalse("여유 감도에서도 다른 사람은 거절: $otherMatch", FaceProfileCalc.match(profile, other, FaceSensitivity.LOOSE).matched)

        // 빈 프로필 · null 샘플 → 불일치 0점
        val none = FaceProfileCalc.match(null, fresh, FaceSensitivity.NORMAL)
        assertFalse(none.matched); assertEquals(0f, none.score, 0.0001f); assertEquals(0, none.percent); assertFalse(none.hasProfile)
        val noSample = FaceProfileCalc.match(profile, null, FaceSensitivity.NORMAL)
        assertFalse(noSample.matched); assertEquals(0, noSample.percent); assertTrue(noSample.hasProfile)
        val emptyProfile = FaceProfileCalc.match(FaceProfile(emptyList()), fresh, FaceSensitivity.NORMAL)
        assertFalse(emptyProfile.matched); assertFalse(emptyProfile.hasProfile)
    }

    @Test fun sensitivityThresholdsAndMatchBoundary() {
        val strict = FaceSensitivity.STRICT
        val normal = FaceSensitivity.NORMAL
        val loose = FaceSensitivity.LOOSE
        assertTrue(strict.threshold > normal.threshold && normal.threshold > loose.threshold)
        // 1.0.69 — MobileFaceNet 임베딩 코사인 분포 기준으로 재설정된 감도 (구버전 87/77/67)
        assertEquals(80, strict.thresholdPercent)
        assertEquals(72, normal.thresholdPercent)
        assertEquals(64, loose.thresholdPercent)
        assertEquals("strict", strict.id); assertEquals("normal", normal.id); assertEquals("loose", loose.id)
        assertEquals(FaceSensitivity.NORMAL, FaceSensitivity.fromId("알 수 없음"))
        assertEquals(FaceSensitivity.LOOSE, FaceSensitivity.fromId("loose"))
        assertEquals("strict", FaceSensitivity.validId("strict"))
        assertEquals("normal", FaceSensitivity.validId(null))

        // 경계 판정 (1.0.69 기준: 엄격 0.80 · 보통 0.72 · 여유 0.64)
        assertTrue(FaceProfileCalc.isMatch(0.80f, loose))
        assertTrue(FaceProfileCalc.isMatch(0.80f, normal))
        assertTrue(FaceProfileCalc.isMatch(0.80f, strict))
        assertFalse(FaceProfileCalc.isMatch(0.799f, strict))
        assertTrue(FaceProfileCalc.isMatch(0.72f, normal))
        assertFalse(FaceProfileCalc.isMatch(0.719f, normal))
        assertTrue(FaceProfileCalc.isMatch(0.64f, loose))
        assertFalse(FaceProfileCalc.isMatch(0.639f, loose))

        // 같은 프로필·샘플이라도 감도에 따라 결과가 달라진다: 완전히 같은 샘플은 모든 감도 통과,
        // 패치를 타인 패치와 섞어 경계 점수를 만든다
        val a = sampleFromSynth(personA)
        val b = sampleFromSynth(personB)
        val mix = List(FaceProfileCalc.PATCH_SIZE) { i -> a.patch[i] + 0.85f * b.patch[i] }
        val borderline = FaceSample(
            patch = FaceProfileCalc.normalizePatch(FloatArray(mix.size) { mix[it] }, null, equalize = false),
            geometry = a.geometry,
        )
        val profile = FaceProfile(samples = listOf(a), enrolledAt = 1L)
        val m = FaceProfileCalc.match(profile, borderline, FaceSensitivity.NORMAL)
        // 점수가 기준 사이에 있으면 보통/여유에서 다르게 판정된다
        if (m.score in loose.threshold..strict.threshold) {
            assertTrue(FaceProfileCalc.match(profile, borderline, loose).matched)
            assertFalse(FaceProfileCalc.match(profile, borderline, strict).matched)
            assertEquals(m.score >= normal.threshold, FaceProfileCalc.match(profile, borderline, normal).matched)
        }
        // 완전히 같은 샘플은 엄격에서도 통과 (점수 1.0)
        val self = FaceProfileCalc.match(profile, a, FaceSensitivity.STRICT)
        assertTrue(self.matched)
        assertEquals(1.0f, self.score, 0.001f)
        assertEquals(100, self.percent)
    }

    // ─────────── ④ JSON 직렬화 왕복 · 개인정보(이미지 미저장) ───────────

    @Test fun profileJsonRoundTripStoresOnlyNumericFeatures() {
        val s1 = sampleFromSynth(personA, pose = "정면")
        val s2 = sampleFromSynth(personA, noise = 2, noiseSeed = 7L, pose = "왼쪽으로 살짝")
        val profile = FaceProfile(samples = listOf(s1, s2), enrolledAt = 1700123456789L)

        val json = profile.toJson()
        val text = json.toString()
        val back = FaceProfile.fromJson(JSONObject(text))
        assertNotNull(back)
        assertEquals(2, back!!.sampleCount)
        assertEquals(1700123456789L, back.enrolledAt)
        assertEquals(FaceProfileCalc.GRID, back.grid)
        assertEquals(s1.pose, back.samples[0].pose)
        assertEquals(s1.patch, back.samples[0].patch)
        assertEquals(s1.geometry, back.samples[0].geometry)
        assertEquals(s2.pose, back.samples[1].pose)

        // 숫자 특징만 저장한다 — 이미지/바이너리/외부 전송 관련 키가 없다
        val allowedProfile = setOf("version", "grid", "enrolledAt", "samples")
        val keys = json.keys().asSequence().toSet()
        assertEquals(allowedProfile, keys)
        val sampleKeys = json.getJSONArray("samples").getJSONObject(0).keys().asSequence().toSet()
        assertEquals(setOf("patch", "geometry", "createdAt", "pose"), sampleKeys)
        val lower = text.lowercase()
        for (banned in listOf("base64", "jpeg", "jpg", "bitmap", "image", "data:image", "photo")) {
            assertFalse("저장 JSON 에 '$banned' 가 없어야 한다", lower.contains(banned))
        }
        // 400개 패치 + 9개 비율 숫자만 — 문자열 길이도 이미지 대비 아주 작다
        assertTrue("JSON 크기(${text.length}) 는 숫자 벡터 수준이어야 한다", text.length < 20000)

        // 잘못된 JSON 은 null
        assertNull(FaceProfile.fromJson(null))
        assertNull(FaceProfile.fromJson(JSONObject()))
        assertNull(FaceProfile.fromJson(JSONObject().put("samples", JSONArray())))
        val badPatch = JSONObject().put("patch", JSONArray().apply { repeat(10) { put(1.0) } })
        assertNull(FaceSample.fromJson(badPatch))
        // null 값이 섞인 패치(NaN 취급)도 거부한다
        val nullPatch = JSONObject().put("patch", JSONArray().apply { repeat(FaceProfileCalc.PATCH_SIZE) { put(JSONObject.NULL) } })
        assertNull(FaceSample.fromJson(nullPatch))
        assertNull(FaceSample.fromJson(null))

        // 7컷이 저장돼 있어도 최대 5컷만 사용한다
        val seven = FaceProfile(samples = List(7) { s1 })
        val capped = FaceProfile.fromJson(seven.toJson())
        assertNotNull(capped)
        assertEquals(FaceProfileCalc.MAX_SAMPLES, capped!!.sampleCount)
        assertEquals(5, FaceProfileCalc.MAX_SAMPLES)
    }

    // ─────────── ⑤ 자체 얼굴 잠금 안전 정책 ───────────

    @Test fun customFaceLockNeverLocksWithoutEnrolledProfileOrUnlocksOnMismatch() {
        // 켜져 있어도 등록된 얼굴이 없으면 자체 얼굴 잠금이 성립하지 않는다
        assertFalse(FaceLockPolicy.shouldUseCustomFace(customFaceLockEnabled = true, hasProfile = false))
        assertFalse(FaceLockPolicy.shouldUseCustomFace(customFaceLockEnabled = false, hasProfile = true))
        assertTrue(FaceLockPolicy.shouldUseCustomFace(customFaceLockEnabled = true, hasProfile = true))

        // 미등록 + 자체 잠금만 켜짐 → 앱 잠금 자체가 걸리지 않는다
        assertFalse(FaceLockPolicy.lockOnResumeEnabled(biometricLock = false, customFaceLockEnabled = true, hasProfile = false))
        // 등록 + 자체 잠금 켜짐 → 잠근다
        assertTrue(FaceLockPolicy.lockOnResumeEnabled(biometricLock = false, customFaceLockEnabled = true, hasProfile = true))
        // OS 생체인증 잠금은 그대로 별개로 동작
        assertTrue(FaceLockPolicy.lockOnResumeEnabled(biometricLock = true, customFaceLockEnabled = false, hasProfile = false))
        assertTrue(FaceLockPolicy.lockOnResumeEnabled(biometricLock = true, customFaceLockEnabled = true, hasProfile = true))

        // 미등록 상태에서는 일치 판정이 와도 절대 잠금을 풀지 않는다
        assertFalse(FaceLockPolicy.unlockOnMatch(matched = true, hasProfile = false))
        assertFalse(FaceLockPolicy.unlockOnMatch(matched = false, hasProfile = true))
        assertTrue(FaceLockPolicy.unlockOnMatch(matched = true, hasProfile = true))

        // 기존 OS 생체인증 잠금 정책은 그대로 유지된다
        assertTrue(com.nexus.agent.ui.LockPolicy.shouldLockOnResume(enabled = true, locked = false, backgroundedMs = Long.MAX_VALUE))
        assertFalse(com.nexus.agent.ui.LockPolicy.shouldLockOnResume(enabled = false, locked = true, backgroundedMs = 99_999L))
    }

    // ─────────── ⑥ 화면 · 저장소 · 설정 연결 ───────────

    @Test
    fun storeAndExtractorKeepNumbersOnlyAndUseMlKitAccurateContours() {
        val store = faceSrc("FaceProfileStore.kt")
        assertTrue(store.contains("class FaceProfileStore"))
        assertTrue(store.contains("face_profile.json"))
        assertTrue(store.contains("FaceProfileCalc.match"))
        assertTrue(store.contains("fun enroll("))
        assertTrue(store.contains("fun clear()"))
        assertTrue(store.contains("FaceProfileCalc.MAX_SAMPLES"))
        // 이미지 파일 저장·전송 코드가 없다
        for (banned in listOf("FileOutputStream", "Bitmap", "compress(", "Base64", "HttpURLConnection", "OkHttp", "upload")) {
            assertFalse("FaceProfileStore 에 '$banned' 가 없어야 한다", store.contains(banned))
        }

        val ex = faceSrc("FaceFeatureExtractor.kt")
        assertTrue(ex.contains("PERFORMANCE_MODE_ACCURATE"))
        assertTrue(ex.contains("LANDMARK_MODE_ALL"))
        assertTrue(ex.contains("CONTOUR_MODE_ALL"))
        assertTrue(ex.contains("FaceLandmark.LEFT_EYE"))
        assertTrue(ex.contains("FaceLandmark.RIGHT_EYE"))
        assertTrue(ex.contains("FaceLandmark.NOSE_BASE"))
        assertTrue(ex.contains("FaceContour.FACE"))
        assertTrue(ex.contains("FaceProfileCalc.extractPatch("))
        assertTrue(ex.contains("FaceProfileCalc.ratios("))
        for (banned in listOf("FileOutputStream", "Bitmap", "compress(", "Base64")) {
            assertFalse("FaceFeatureExtractor 에 '$banned' 가 없어야 한다", ex.contains(banned))
        }

        val cam = uiSrc("FaceCamera.kt")
        assertTrue(cam.contains("CameraSelector.DEFAULT_FRONT_CAMERA"))
        assertTrue(cam.contains("ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST"))
        assertTrue(cam.contains("FaceFeatureExtractor.lumaFromProxy(proxy)"))
        assertTrue(cam.contains("FaceFeatureExtractor.sampleFromFace"))
        assertTrue(cam.contains("PreviewView"))
    }

    @Test
    fun enrollScreenAndIndependentMenuAreWired() {
        val enroll = uiSrc("FaceEnrollScreen.kt")
        assertTrue(enroll.contains("fun FaceEnrollScreen("))
        assertTrue(enroll.contains("face_profile.json"))
        assertTrue(enroll.contains("val FACE_ENROLL_POSES"))
        assertTrue(enroll.contains("정면"))
        assertTrue(enroll.contains("왼쪽으로 살짝"))
        assertTrue(enroll.contains("오른쪽으로 살짝"))
        assertTrue(enroll.contains("위로 살짝"))
        assertTrue(enroll.contains("아래로 살짝"))
        assertTrue(enroll.contains("실시간 인식 테스트"))
        assertTrue(enroll.contains("등록되지 않은 얼굴"))
        assertTrue(enroll.contains("초기화 / 재학습"))
        assertTrue(enroll.contains("촬영 ("))
        assertTrue(enroll.contains("app.faceProfile.enroll(next)"))
        assertTrue(enroll.contains("app.faceProfile.clear()"))
        assertTrue(enroll.contains("FaceProfileCalc.match(profile, latest, sensitivity)"))
        assertTrue(enroll.contains("FaceCameraPreview("))
        assertTrue(enroll.contains("자체 얼굴인식 잠금 사용"))
        assertTrue(enroll.contains("s.customFaceLockEnabled = on"))
        assertTrue(enroll.contains("s.faceSensitivity = opt.id"))
        assertTrue(enroll.contains("카메라 영상·얼굴 사진 원본은 저장하거나 외부로 보내지 않아요"))
        assertTrue(enroll.contains("FaceSensitivity.entries"))

        val lock = uiSrc("FaceLockScreen.kt")
        assertTrue(lock.contains("fun CustomFaceLockOverlay("))
        assertTrue(lock.contains("FaceProfileCalc.match(profile, latest, sensitivity)"))
        assertTrue(lock.contains("BiometricLock.prompt("))
        assertTrue(lock.contains("기기 생체인증·화면 잠금으로 열기"))
        assertTrue(lock.contains("긴급 잠금 해제"))
        assertTrue(lock.contains("등록된 얼굴이 없으면"))
        assertTrue(lock.contains("onUnlocked()"))

        val main = uiSrc("MainActivity.kt")
        assertTrue(main.contains("FACE_ENROLL(\"내 얼굴 학습\", 2)"))
        assertTrue(main.contains("Screen.FACE_ENROLL -> LoginRequiredScreen(activity, AccountAccess.FACE, go) { FaceEnrollScreen(activity, go) }"))
        assertTrue(main.contains("FaceLockPolicy.shouldUseCustomFace(app.settings.customFaceLockEnabled, app.faceProfile.hasProfile())"))
        assertTrue(main.contains("FaceLockPolicy.lockOnResumeEnabled("))
        assertTrue(main.contains("CustomFaceLockOverlay("))
        assertTrue(main.contains("fun onCustomFaceUnlocked()"))
        assertTrue(main.contains("customFaceLock.value = true"))
        // 기존 OS 생체인증 잠금 연결은 그대로 남아 있다 (1.0.41 동작 보존)
        assertTrue(main.contains("LockPolicy.shouldLockOnResume(app.settings.biometricLock, locked.value, bgMs)"))
        assertTrue(main.contains("AppLockOverlay("))
        assertTrue(main.contains("BiometricLock.prompt("))

        val st = settingsSrc()
        assertTrue(st.contains("var customFaceLockEnabled: Boolean"))
        assertTrue(st.contains("putBoolean(\"custom_face_lock\""))
        assertTrue(st.contains("var faceSensitivity: String"))
        assertTrue(st.contains("putString(\"face_sensitivity\""))
        assertTrue(st.contains("FaceSensitivity.validId"))

        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var faceProfile: FaceProfileStore"))
        assertTrue(app.contains("faceProfile = FaceProfileStore(this)"))

        val hub = uiSrc("SettingsHub.kt")
        assertTrue(hub.contains("자체 얼굴인식 · 내 얼굴 학습"))
        assertTrue(hub.contains("go(Screen.FACE_ENROLL)"))

        val other = uiSrc("OtherScreens.kt")
        assertTrue(other.contains("fun SettingsScreen(activity: MainActivity, go: ((Screen) -> Unit)? = null)"))
        assertTrue(other.contains("자체 얼굴인식 · 내 얼굴 학습"))
        assertTrue(other.contains("내 얼굴 학습 화면 열기"))
        assertTrue(other.contains("go(Screen.FACE_ENROLL)"))
        assertTrue(other.contains("s.customFaceLockEnabled = faceLockDraft"))
        assertTrue(other.contains("s.faceSensitivity = faceSensDraft"))
        // 기존 OS 생체인증 앱 잠금 카드는 그대로 분리 유지
        assertTrue(other.contains("앱 잠금 (얼굴인식 · 생체인증)"))
    }

    // ─────────── ⑦ 버전 63 ───────────

    @Test fun versionIs163() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=103"))
        assertTrue(props.contains("versionName=1.0.103"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.63"))
        assertTrue(readme.contains("Version163Test.kt"))
    }
}
