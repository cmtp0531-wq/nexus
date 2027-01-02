package com.nexus.agent

import com.nexus.agent.face.FaceIdScan
import com.nexus.agent.face.FaceLockPolicy
import com.nexus.agent.face.FaceMatch
import com.nexus.agent.face.FacePoint
import com.nexus.agent.face.FaceProfile
import com.nexus.agent.face.FaceProfileCalc
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.FaceSensitivity
import com.nexus.agent.face.RgbFrame
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.69 —
 * ① MobileFaceNet 딥러닝 임베딩(192차원) 저장·매칭: 0.85 × 임베딩 코사인 + 0.15 × 정밀 기하,
 *    타인·직교 임베딩 차단, 기하 유사도 미달 시 차단
 * ② 구버전(1.0.63~1.0.68 임베딩 없는) 프로필 안전 처리 — 잠금에 쓰지 않고 재등록 안내
 * ③ 주시(눈 뜸) 확인 · GEOMETRY_REL_TOLERANCE 0.18f · 연속 2프레임 일치 게이트
 * ④ YUV_420_888 → RGB 변환 · 회전 · 양눈 정렬 112×112 크롭 · 모델 입력 정규화
 * ⑤ assets/mobilefacenet.tflite 존재 · SHA-256 · TFLite 텐서 이름 · 빌드 설정 · 버전 69
 */
class Version169Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun faceSrc(name: String) = src("src/main/java/com/nexus/agent/face/$name")
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")

    // ─────────── 합성 임베딩 · 샘플 도구 ───────────

    private fun unit(index: Int, size: Int = FaceProfileCalc.EMBEDDING_SIZE): List<Float> =
        List(size) { i -> if (i == index) 1f else 0f }

    /** e0 과 코사인 [c] 를 갖는 단위 벡터 (직교 방향 e1 성분 포함) */
    private fun vecWithCosine(c: Float): List<Float> {
        val s = kotlin.math.sqrt((1.0 - c.toDouble() * c).coerceAtLeast(0.0)).toFloat()
        return List(FaceProfileCalc.EMBEDDING_SIZE) { i ->
            when (i) {
                0 -> c
                1 -> s
                else -> 0f
            }
        }
    }

    private fun flatGeometry(v: Float = 1f): List<Float> = List(FaceProfileCalc.GEOMETRY_SIZE) { v }

    private fun legacySample(patchSeed: Float = 1f, geometry: List<Float> = flatGeometry()): FaceSample {
        // patch 400개: 서로 다른 seed 로 코사인을 다르게 만든다 (구버전 패치 경로 테스트용)
        val patch = List(FaceProfileCalc.PATCH_SIZE) { i -> if (i % 2 == 0) patchSeed else -patchSeed }
        return FaceSample(patch = patch, geometry = geometry, createdAt = 1700000000000L, pose = "정면")
    }

    private fun embSample(
        embedding: List<Float>,
        geometry: List<Float> = flatGeometry(),
        eyesOpen: Boolean = true,
        pose: String = "정면",
    ): FaceSample = FaceSample(
        patch = List(FaceProfileCalc.PATCH_SIZE) { i -> if (i % 2 == 0) 1f else -1f },
        geometry = geometry,
        createdAt = 1700000000000L,
        pose = pose,
        embedding = embedding,
        eyesOpen = eyesOpen,
    )

    // ─────────── ① 임베딩 직렬화 · 하위 호환 ───────────

    @Test
    fun embeddingJsonRoundTripAndLegacyBackwardCompatibility() {
        val emb = (0 until FaceProfileCalc.EMBEDDING_SIZE).map { i -> (i + 1) / 192f }
        val norm = FaceProfileCalc.l2Normalize(emb.toFloatArray())
        assertEquals(FaceProfileCalc.EMBEDDING_SIZE, norm.size)

        val s = embSample(norm)
        val json = s.toJson()
        // 임베딩이 있는 새 샘플은 embedding 키로 192개 숫자를 저장한다
        assertEquals(FaceProfileCalc.EMBEDDING_SIZE, json.getJSONArray("embedding").length())
        val back = FaceSample.fromJson(JSONObject(json.toString()))
        assertNotNull(back)
        assertEquals(norm, back!!.embedding)
        assertEquals(s.patch, back.patch)
        assertEquals(s.geometry, back.geometry)
        assertEquals("정면", back.pose)
        // eyesOpen 은 런타임 전용 — JSON 에 저장하지 않는다
        assertFalse(json.has("eyesOpen"))
        // 이미지/바이너리 키가 없고 숫자만 있다
        val lower = json.toString().lowercase()
        for (banned in listOf("base64", "jpeg", "jpg", "png", "bitmap", "data:image")) {
            assertFalse("저장 JSON 에 '$banned' 가 없어야 한다", lower.contains(banned))
        }

        // 구버전(1.0.63~1.0.68) JSON: embedding 키가 없어도 그대로 읽고 빈 임베딩으로 표시한다
        val oldJson = JSONObject()
            .put("patch", JSONArray().apply { s.patch.forEach { put(it.toDouble()) } })
            .put("geometry", JSONArray().apply { s.geometry.forEach { put(it.toDouble()) } })
            .put("createdAt", 1700000000000L)
            .put("pose", "정면")
        assertFalse(oldJson.has("embedding"))
        val old = FaceSample.fromJson(oldJson)
        assertNotNull(old)
        assertTrue(old!!.embedding.isEmpty())
        assertTrue(old.eyesOpen)
        assertEquals(1f, FaceProfileCalc.cosine(old.patch, s.patch), 0.0001f)

        // 구버전 샘플은 toJson 에 embedding 키를 만들지 않는다 (1.0.68 이하와 JSON 모양 동일)
        val legacyJson = legacySample().toJson()
        assertEquals(setOf("patch", "geometry", "createdAt", "pose"), legacyJson.keys().asSequence().toSet())

        // 깨진 임베딩(개수 부족·NaN)은 없는 것으로 취급해 구버전 프로필과 같은 안전 경로(잠금 안 함)로 보낸다
        val shortEmb = JSONObject(oldJson.toString()).put("embedding", JSONArray().apply { repeat(10) { put(0.1) } })
        val shortBack = FaceSample.fromJson(shortEmb)
        assertNotNull(shortBack)
        assertTrue(shortBack!!.embedding.isEmpty())
        val nanEmb = JSONObject(oldJson.toString()).put("embedding", JSONArray().apply {
            repeat(FaceProfileCalc.EMBEDDING_SIZE) { put(if (it == 3) JSONObject.NULL else 0.05) }
        })
        val nanBack = FaceSample.fromJson(nanEmb)
        assertNotNull(nanBack)
        assertTrue(nanBack!!.embedding.isEmpty())

        // 프로필 왕복: 임베딩 샘플 + 구버전 샘플이 섞여도 각각 보존된다
        val profile = FaceProfile(samples = listOf(s, legacySample()), enrolledAt = 1700123456789L)
        val pBack = FaceProfile.fromJson(JSONObject(profile.toJson().toString()))
        assertNotNull(pBack)
        assertEquals(2, pBack!!.sampleCount)
        assertEquals(norm, pBack.samples[0].embedding)
        assertTrue(pBack.samples[1].embedding.isEmpty())
        assertTrue(pBack.hasValidEmbedding)
        assertEquals(FaceProfileCalc.GRID, pBack.grid)
    }

    // ─────────── ② MobileFaceNet 임베딩 매칭 ───────────

    @Test
    fun embeddingMatchingPassesSamePersonAndBlocksOthers() {
        // 감도 3단계는 MobileFaceNet 코사인 분포 기준 엄격 0.80 / 보통 0.72 / 여유 0.64
        assertEquals(0.80f, FaceSensitivity.STRICT.threshold, 0.0001f)
        assertEquals(0.72f, FaceSensitivity.NORMAL.threshold, 0.0001f)
        assertEquals(0.64f, FaceSensitivity.LOOSE.threshold, 0.0001f)
        assertEquals(80, FaceSensitivity.STRICT.thresholdPercent)
        assertEquals(72, FaceSensitivity.NORMAL.thresholdPercent)
        assertEquals(64, FaceSensitivity.LOOSE.thresholdPercent)
        assertTrue(FaceSensitivity.STRICT.threshold > FaceSensitivity.NORMAL.threshold)
        assertTrue(FaceSensitivity.NORMAL.threshold > FaceSensitivity.LOOSE.threshold)

        val enrolled = embSample(unit(0))
        val profile = FaceProfile(samples = listOf(enrolled), enrolledAt = 1L)
        assertTrue(FaceProfileCalc.hasValidEmbeddingProfile(profile))
        assertTrue(FaceCalculation.isValidEmbedding(unit(0)))

        // 동일인: 실측 동일인 중위 수준(코사인 0.83) → 0.85×0.83 + 0.15×1.0 = 0.8555 ≥ 보통(0.72)·엄격(0.80)
        val same = embSample(vecWithCosine(0.83f))
        val mSame = FaceProfileCalc.match(profile, same, FaceSensitivity.NORMAL)
        assertTrue("동일인 임베딩은 통과해야 한다: $mSame", mSame.matched)
        assertTrue(mSame.embeddingUsed)
        assertEquals(0.85f * 0.83f + 0.15f * 1.0f, mSame.score, 0.001f)
        assertEquals(86, mSame.percent)
        assertTrue(FaceProfileCalc.match(profile, same, FaceSensitivity.STRICT).matched)
        assertTrue(FaceProfileCalc.match(profile, same, FaceSensitivity.LOOSE).matched)

        // 타인(실측 타인 최고 수준 코사인 0.20): 0.85×0.20 + 0.15×1.0 = 0.32 → 어떤 감도에서도 차단
        val impostorTop = embSample(vecWithCosine(0.20f))
        val mImp = FaceProfileCalc.match(profile, impostorTop, FaceSensitivity.LOOSE)
        assertFalse("타인 임베딩(코사인 0.20)은 여유 감도에서도 거부해야 한다: $mImp", mImp.matched)
        assertEquals(0.85f * 0.20f + 0.15f, mImp.score, 0.001f)
        assertFalse(FaceProfileCalc.match(profile, impostorTop, FaceSensitivity.NORMAL).matched)

        // 직교 임베딩(코사인 0): 기하가 100% 같아도 0.15 점 → 절대 통과 못 함
        val orthogonal = embSample(unit(1))
        val mOrth = FaceProfileCalc.match(profile, orthogonal, FaceSensitivity.LOOSE)
        assertFalse(mOrth.matched)
        assertEquals(0.15f, mOrth.score, 0.001f)
        assertTrue("기하만으로는 0.15 를 넘지 못한다", mOrth.score < FaceSensitivity.LOOSE.threshold)

        // 반대 방향(코사인 -1)은 0 으로 눌러 0점에 가깝다
        val opposite = embSample(unit(0).map { -it })
        assertEquals(0.15f, FaceProfileCalc.match(profile, opposite, FaceSensitivity.LOOSE).score, 0.001f)

        // 코사인 0.60: 0.85×0.60 + 0.15 = 0.66 → 여유(0.64)만 간신히 통과, 보통·엄격은 거부
        val borderline = embSample(vecWithCosine(0.60f))
        assertTrue(FaceProfileCalc.match(profile, borderline, FaceSensitivity.LOOSE).matched)
        assertFalse(FaceProfileCalc.match(profile, borderline, FaceSensitivity.NORMAL).matched)
        assertFalse(FaceProfileCalc.match(profile, borderline, FaceSensitivity.STRICT).matched)

        // 기하 유사도가 EMBEDDING_GEOMETRY_FLOOR 미만이면 임베딩이 같아도 차단(0점)
        val mismatchGeom = flatGeometry(3f)
        val badGeom = FaceSample(
            patch = enrolled.patch, geometry = mismatchGeom, createdAt = 1L,
            pose = "정면", embedding = unit(0),
        )
        val g = FaceProfileCalc.geometrySimilarity(enrolled.geometry, mismatchGeom)
        assertNotNull(g)
        assertTrue("기하 유사도($g) < ${FaceProfileCalc.EMBEDDING_GEOMETRY_FLOOR}", g!! < FaceProfileCalc.EMBEDDING_GEOMETRY_FLOOR)
        assertEquals(0f, FaceProfileCalc.sampleSimilarity(enrolled, badGeom), 0.0001f)
        assertFalse(FaceProfileCalc.match(profile, badGeom, FaceSensitivity.LOOSE).matched)

        // 한쪽에만 임베딩이 있으면 비교 불가 → 0점 (구버전 패치로 슬쩍 통과 방지)
        val noEmb = legacySample()
        assertEquals(0f, FaceProfileCalc.sampleSimilarity(enrolled, noEmb), 0.0001f)
        assertFalse(FaceProfileCalc.match(profile, noEmb, FaceSensitivity.LOOSE).matched)

        // isValidEmbedding: 차원이 다르거나 0벡터·비유한값이면 false
        assertFalse(FaceProfileCalc.isValidEmbedding(emptyList()))
        assertFalse(FaceProfileCalc.isValidEmbedding(List(10) { 1f }))
        assertFalse(FaceProfileCalc.isValidEmbedding(List(FaceProfileCalc.EMBEDDING_SIZE) { 0f }))
        assertFalse(FaceProfileCalc.isValidEmbedding(List(FaceProfileCalc.EMBEDDING_SIZE) { i -> if (i == 0) Float.NaN else 1f }))
        assertNull(FaceProfileCalc.embeddingSimilarity(unit(0), listOf(1f)))
        // l2Normalize 결과는 단위 길이
        val n = FaceProfileCalc.l2Normalize(FloatArray(FaceProfileCalc.EMBEDDING_SIZE) { 3f })
        var sum = 0.0
        for (v in n) sum += v.toDouble() * v
        assertEquals(1.0, sum, 1e-4)
        assertTrue(FaceProfileCalc.l2Normalize(FloatArray(FaceProfileCalc.EMBEDDING_SIZE) { 0f }).isEmpty())
    }

    /** 테스트 헬퍼 별칭 (가독성) */
    private object FaceCalculation {
        fun isValidEmbedding(e: List<Float>) = FaceProfileCalc.isValidEmbedding(e)
    }

    // ─────────── ③ 구버전 프로필 안전 처리 ───────────

    @Test
    fun legacyProfileWithoutEmbeddingNeverLocksAndAsksReenroll() {
        val legacyProfile = FaceProfile(samples = listOf(legacySample(), legacySample(0.8f)), enrolledAt = 1L)
        assertFalse(FaceProfileCalc.hasValidEmbeddingProfile(legacyProfile))
        assertFalse(legacyProfile.hasValidEmbedding)
        assertFalse(FaceProfileCalc.hasValidEmbeddingProfile(null))
        assertFalse(FaceProfileCalc.hasValidEmbeddingProfile(FaceProfile(emptyList())))

        // 구버전 프로필은 잠금에 쓰지 않는다 → 잠그지 않고 바로 통과 (잠금 먹통 방지)
        assertFalse(FaceLockPolicy.shouldUseCustomFace(customFaceLockEnabled = true, hasProfile = legacyProfile.hasValidEmbedding))
        assertFalse(FaceLockPolicy.canLockWithFace(true, legacyProfile))
        assertTrue(FaceLockPolicy.needsReenroll(hasAnyProfile = true, hasValidEmbeddingProfile = false))
        assertFalse(FaceLockPolicy.needsReenroll(hasAnyProfile = false, hasValidEmbeddingProfile = false))
        assertFalse(FaceLockPolicy.needsReenroll(hasAnyProfile = true, hasValidEmbeddingProfile = true))
        // 잠금 화면 우회(shouldBypassWithoutProfile) · 미등록이면 해제 판정 금지
        assertTrue(FaceIdScan.shouldBypassWithoutProfile(hasProfile = false, alreadyUnlocked = false))
        assertFalse(FaceIdScan.shouldUnlock(hasProfile = false, matched = true, alreadyUnlocked = false))
        // 유효한 임베딩 프로필이면 잠금 사용
        val good = FaceProfile(samples = listOf(embSample(unit(0))), enrolledAt = 1L)
        assertTrue(FaceLockPolicy.canLockWithFace(true, good))
        assertTrue(FaceLockPolicy.shouldUseCustomFace(true, good.hasValidEmbedding))

        // 구버전 프로필 match(): 패치 비교로 동작하되 기준을 +0.10 더 엄격하게 적용한다
        val samePatch = legacySample(1f)
        val m = FaceProfileCalc.match(legacyProfile, samePatch, FaceSensitivity.NORMAL)
        assertFalse(m.embeddingUsed)
        assertEquals(FaceSensitivity.NORMAL.threshold + FaceProfileCalc.LEGACY_THRESHOLD_PENALTY, m.threshold, 0.0001f)
        assertEquals(0.90f, FaceSensitivity.STRICT.threshold + FaceProfileCalc.LEGACY_THRESHOLD_PENALTY, 0.0001f)
        assertTrue("같은 패치는 1.0 점이라 구버전 기준도 통과: $m", m.matched)
        val otherPatch = legacySample(-1f)
        assertFalse(FaceProfileCalc.match(legacyProfile, otherPatch, FaceSensitivity.LOOSE).matched)

        // 유효 임베딩 프로필이 하나라도 있으면 잠금 가능, 섞인 구버전 샘플은 임베딩 비교에서 0점
        val mixed = FaceProfile(samples = listOf(embSample(unit(0)), legacySample()), enrolledAt = 1L)
        assertTrue(FaceProfileCalc.hasValidEmbeddingProfile(mixed))
        assertEquals(0f, FaceProfileCalc.sampleSimilarity(mixed.samples[1], embSample(unit(0))), 0.0001f)

        // 소스 연결: 저장소는 유효 임베딩 프로필만 hasProfile=true, 학습은 눈 뜸+임베딩만, 화면은 재등록 안내
        val store = faceSrc("FaceProfileStore.kt")
        assertTrue(store.contains("FaceProfileCalc.hasValidEmbeddingProfile(_profile.value)"))
        assertTrue(store.contains("fun hasAnyProfile()"))
        assertTrue(store.contains("fun needsReenroll()"))
        assertTrue(store.contains("it.eyesOpen"))
        assertTrue(store.contains("FaceProfileCalc.isValidEmbedding(it.embedding)"))
        val enroll = uiSrc("FaceEnrollScreen.kt")
        assertTrue(enroll.contains("보안 강화를 위해 얼굴을 다시 등록해 주세요"))
        assertTrue(enroll.contains("재등록 필요"))
        assertTrue(enroll.contains("FaceProfileCalc.hasValidEmbeddingProfile(profile)"))
        assertTrue(enroll.contains("눈을 뜨고 화면을 봐 주세요"))
        assertTrue(enroll.contains("!sample.eyesOpen"))
        assertTrue(enroll.contains("FaceProfileCalc.isValidEmbedding(sample.embedding)"))
        val lock = uiSrc("FaceLockScreen.kt")
        assertTrue(lock.contains("FaceProfileCalc.hasValidEmbeddingProfile(it)"))
        assertTrue(lock.contains("FaceIdScan.gateMatch(rawMatch, matchStreak)"))
        assertTrue(lock.contains("FaceIdScan.nextStreak(matchStreak"))
        assertTrue(lock.contains("eyesOpen = latest?.eyesOpen ?: true"))
    }

    // ─────────── ④ 주시(눈 뜸) · 엄격한 기하 · 연속 2프레임 게이트 ───────────

    @Test
    fun eyesOpenGeometryToleranceAndConsecutiveFrameGate() {
        // 기하 허용 오차 0.40 → 0.18 로 강화
        assertEquals(0.18f, FaceProfileCalc.GEOMETRY_REL_TOLERANCE, 0.0001f)
        val a = flatGeometry(1f)
        val rel15 = flatGeometry(1.15f)   // 상대 오차 = 0.15 / 1.15 ≈ 0.130 (0.18 안)
        val rel25 = flatGeometry(1.25f)   // 상대 오차 = 0.25 / 1.25 = 0.20  (0.18 밖)
        val g15 = FaceProfileCalc.geometrySimilarity(a, rel15)!!
        val g25 = FaceProfileCalc.geometrySimilarity(a, rel25)!!
        assertTrue("상대오차 0.130 은 0.18 안이라 0 보다 커야 한다: $g15", g15 > 0f)
        assertEquals(1f - (0.15f / 1.15f) / 0.18f, g15, 0.0005f)
        assertEquals("상대오차 0.20 은 0.18 밖이라 0", 0f, g25, 0.0001f)
        // 1.0.68 이전 허용 오차 0.40 이었다면 0.20 차이도 0.5 점으로 통과했을 것 — 강화 확인
        assertTrue((1f - 0.20f / 0.40f) > 0.4f)

        // 눈 뜸 확률: 양쪽 모두 0.45 이상이어야 통과, null 은 열린 것으로 간주
        assertEquals(0.45f, FaceProfileCalc.EYE_OPEN_THRESHOLD, 0.0001f)
        assertTrue(FaceProfileCalc.eyesOpen(0.9f, 0.8f))
        assertTrue(FaceProfileCalc.eyesOpen(0.45f, 0.45f))
        assertFalse(FaceProfileCalc.eyesOpen(0.44f, 0.9f))
        assertFalse(FaceProfileCalc.eyesOpen(0.9f, 0.44f))
        assertTrue(FaceProfileCalc.eyesOpen(null, null))
        assertFalse(FaceProfileCalc.eyesOpen(null, 0.10f))
        assertFalse(FaceProfileCalc.eyesOpen(0.10f, null))
        // 잠금 해제·학습 모두 이 판정을 쓴다
        val ex = faceSrc("FaceFeatureExtractor.kt")
        assertTrue(ex.contains("CLASSIFICATION_MODE_ALL"))
        assertTrue(ex.contains("leftEyeOpenProbability"))
        assertTrue(ex.contains("rightEyeOpenProbability"))
        assertTrue(ex.contains("fun rgbFromProxy("))
        assertTrue(ex.contains("alignFaceCrop(rgbFrame, eyeA, eyeB)"))
        assertTrue(ex.contains("MobileFaceNet.embedCrop(context, crop)"))
        assertTrue(ex.contains("eyesOpen = open"))
        val cam = uiSrc("FaceCamera.kt")
        assertTrue(cam.contains("FaceFeatureExtractor.rgbFromProxy(proxy)"))
        assertTrue(cam.contains("FaceFeatureExtractor.sampleFromFace(it, frame, rgbFrame, appContext)"))

        // 눈을 감은 샘플은 임베딩이 100% 같아도 일치하지 않는다
        val profile = FaceProfile(samples = listOf(embSample(unit(0))), enrolledAt = 1L)
        val closed = embSample(unit(0), eyesOpen = false)
        val mc = FaceProfileCalc.match(profile, closed, FaceSensitivity.LOOSE)
        assertFalse(mc.matched)
        assertFalse(mc.eyesOpen)
        assertTrue(mc.score > 0.99f)

        // 연속 2프레임(약 0.2초) 일치 게이트
        assertEquals(2, FaceIdScan.REQUIRED_CONSECUTIVE_MATCHES)
        assertTrue(FaceIdScan.CONFIRM_WINDOW_MS >= 180L)
        assertEquals(1, FaceIdScan.nextStreak(0, matched = true, eyesOpen = true))
        assertEquals(2, FaceIdScan.nextStreak(1, matched = true, eyesOpen = true))
        assertEquals(0, FaceIdScan.nextStreak(2, matched = false, eyesOpen = true))
        assertEquals(0, FaceIdScan.nextStreak(0, matched = true, eyesOpen = false))
        assertFalse(FaceIdScan.isConfirmed(1))
        assertTrue(FaceIdScan.isConfirmed(2))

        val matched1 = FaceMatch(true, 0.9f, 0.9f, 0.9f, 0.72f, 1, true)
        assertFalse("1프레임 스침은 확정되지 않는다", FaceIdScan.gateMatch(matched1, 0).matched)
        assertFalse("1프레임 스침은 확정되지 않는다", FaceIdScan.gateMatch(matched1, 1).matched)
        assertTrue("2프레임 연속 일치라야 확정", FaceIdScan.gateMatch(matched1, 2).matched)
        assertFalse(FaceIdScan.gateMatch(matched1.copy(matched = false), 3).matched)

        // 상태 기계: 눈 감음 → EYES_CLOSED, 첫 일치 프레임 → CONFIRMING
        assertEquals(
            FaceIdScan.Phase.EYES_CLOSED,
            FaceIdScan.phase(true, true, true, true, false, false, eyesOpen = false, confirming = false),
        )
        assertTrue(FaceIdScan.statusText(FaceIdScan.Phase.EYES_CLOSED).contains("눈을 뜨고 화면을 봐 주세요"))
        assertEquals(FaceIdScan.Tone.WARN, FaceIdScan.tone(FaceIdScan.Phase.EYES_CLOSED))
        assertTrue(FaceIdScan.showsScanAnimation(FaceIdScan.Phase.EYES_CLOSED))
        assertEquals(
            FaceIdScan.Phase.CONFIRMING,
            FaceIdScan.phase(true, true, true, true, false, false, eyesOpen = true, confirming = true),
        )
        assertEquals(FaceIdScan.Tone.SCANNING, FaceIdScan.tone(FaceIdScan.Phase.CONFIRMING))
        assertTrue(FaceIdScan.statusText(FaceIdScan.Phase.CONFIRMING).contains("얼굴 확인 중"))
        // 기존 상태는 그대로
        assertEquals(FaceIdScan.Phase.MISMATCH, FaceIdScan.phase(true, true, true, true, false, false))
        assertEquals(FaceIdScan.Phase.UNLOCKED, FaceIdScan.phase(true, true, true, true, true, false))

        // 프레임 시퀀스: 일치→일치 만 확정, 일치→불일치·눈 감음이면 확정되지 않음
        fun runFrames(frames: List<Pair<Boolean, Boolean>>): Boolean {
            var streak = 0
            var unlocked = false
            for ((matched, eyes) in frames) {
                streak = FaceIdScan.nextStreak(streak, matched, eyes)
                val gated = FaceIdScan.gateMatch(FaceMatch(matched, 0.9f, 0.9f, 0.9f, 0.72f, 1, true, eyesOpen = eyes), streak)
                if (FaceIdScan.shouldUnlock(true, gated.matched, unlocked)) unlocked = true
            }
            return unlocked
        }
        assertTrue(runFrames(listOf(true to true, true to true)))
        assertFalse(runFrames(listOf(true to true, false to true, true to true)))
        assertFalse(runFrames(listOf(true to false, true to false)))
        assertFalse(runFrames(listOf(true to true, true to false)))
        assertTrue(runFrames(listOf(true to true, true to true, false to true)))

        // 1.0.68 잠금 해제 구조(LaunchedEffect(unlockedSent) 250ms 유지)는 그대로 보존
        val lock = uiSrc("FaceLockScreen.kt")
        assertTrue(lock.contains("LaunchedEffect(match.matched, profile) {"))
        assertTrue(lock.contains("FaceIdScan.shouldUnlock(profile != null, match.matched, unlockedSent)"))
        assertTrue(lock.contains("LaunchedEffect(unlockedSent) {"))
        assertTrue(lock.contains("delay(FaceIdScan.SUCCESS_HOLD_MS)"))
    }

    // ─────────── ⑤ RGB 변환 · 회전 · 양눈 정렬 · 모델 입력 정규화 ───────────

    @Test
    fun rgbConversionRotationAlignmentAndModelNormalization() {
        // YUV 2×2 (평면형 pixelStride=1, rowStride=2): 회색 Y=128 U=V=128 → 0x808080
        fun planes(vararg v: Int): ByteBuffer = ByteBuffer.wrap(ByteArray(v.size) { v[it].toByte() })
        val gray = FaceProfileCalc.rgbFromPlanes(
            planes(128, 128, 128, 128), 2, 1,
            planes(128, 128, 128, 128), 2, 1,
            planes(128, 128, 128, 128), 2, 1,
            2, 2,
        )
        assertEquals(2, gray.width); assertEquals(2, gray.height)
        assertTrue(gray.pixels.all { it == 0x808080 })

        // 흰색(Y=255,U=V=128) · 순수 검정(Y=0,U=V=128) · 빨강(Y=76,U=85,V=255)
        val whiteBlack = FaceProfileCalc.rgbFromPlanes(
            planes(255, 0, 255, 0), 2, 1,
            planes(128, 128, 128, 128), 2, 1,
            planes(128, 128, 128, 128), 2, 1,
            2, 2,
        )
        assertEquals(0xFFFFFF, whiteBlack.pixels[0])
        assertEquals(0x000000, whiteBlack.pixels[1])
        val red = FaceProfileCalc.rgbFromPlanes(
            planes(76, 76, 76, 76), 2, 1,
            planes(85, 85, 85, 85), 2, 1,
            planes(255, 255, 255, 255), 2, 1,
            2, 2,
        )
        val r = (red.pixels[0] ushr 16) and 0xFF
        val g = (red.pixels[0] ushr 8) and 0xFF
        val b = red.pixels[0] and 0xFF
        assertTrue("빨강 R=$r", r >= 250)
        assertTrue("빨강 G=$g", g <= 5)
        assertTrue("빨강 B=$b", b <= 5)

        // rowStride/pixelStride(세미플래너 NV21 식: Y pixelStride=1 rowStride=5, UV pixelStride=2 rowStride=6) 를 지킨다
        val yBuf = planes(255, 0, 0, 0, 0, 0, 255, 0, 0, 0) // 2×2: (255,0),(0,255)
        val uvBuf = planes(128, 128, 0, 0, 0, 0)              // 모두 중성
        val strided = FaceProfileCalc.rgbFromPlanes(
            yBuf, 5, 1, uvBuf, 6, 2, uvBuf, 6, 2, 2, 2,
        )
        assertEquals(0xFFFFFF, strided.pixels[0])
        assertEquals(0x000000, strided.pixels[1])
        assertEquals(0x000000, strided.pixels[2])
        assertEquals(0xFFFFFF, strided.pixels[3])

        // rotateRgb 는 rotateLuma 와 같은 시계 방향 규칙
        val rgb22 = RgbFrame(2, 2, intArrayOf(1, 2, 3, 4))
        assertEquals(listOf(3, 1, 4, 2), FaceProfileCalc.rotateRgb(rgb22, 90).pixels.toList())
        assertEquals(listOf(4, 3, 2, 1), FaceProfileCalc.rotateRgb(rgb22, 180).pixels.toList())
        assertEquals(listOf(2, 4, 1, 3), FaceProfileCalc.rotateRgb(rgb22, 270).pixels.toList())
        assertEquals(listOf(1, 2, 3, 4), FaceProfileCalc.rotateRgb(rgb22, -360).pixels.toList())
        val rgb32 = RgbFrame(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        val r90 = FaceProfileCalc.rotateRgb(rgb32, 90)
        assertEquals(2, r90.width); assertEquals(3, r90.height)
        assertEquals(listOf(4, 1, 5, 2, 6, 3), r90.pixels.toList())
        assertEquals(listOf(1, 2, 3, 4, 5, 6), FaceProfileCalc.rotateRgb(r90, 270).pixels.toList())

        // 모델 입력 정규화: (c - 128) / 128
        val norm = FaceProfileCalc.normalizeRgbForModel(intArrayOf(0x808080, 0x000000, 0xFFFFFF, 0xFF0000))
        assertEquals(12, norm.size)
        assertEquals(0f, norm[0], 0.0001f); assertEquals(0f, norm[1], 0.0001f); assertEquals(0f, norm[2], 0.0001f)
        assertEquals(-1f, norm[3], 0.0001f); assertEquals(-1f, norm[4], 0.0001f); assertEquals(-1f, norm[5], 0.0001f)
        assertEquals((255 - 128) / 128f, norm[6], 0.0001f)
        assertEquals((255 - 128) / 128f, norm[7], 0.0001f)
        assertEquals((255 - 128) / 128f, norm[8], 0.0001f)
        assertEquals((255 - 128) / 128f, norm[9], 0.0001f)
        assertEquals(-1f, norm[10], 0.0001f); assertEquals(-1f, norm[11], 0.0001f)

        // 양눈 정렬: 왼눈 = 빨간 점(60,80), 오른눈 = 파란 점(160,100) — 살짝 기울고 거리가 먼 얼굴
        val w = 240
        val h = 240
        val px = IntArray(w * h) { 0x202020 }
        fun dot(cx: Int, cy: Int, color: Int, r: Int = 3) {
            for (y in cy - r..cy + r) for (x in cx - r..cx + r) if (x in 0 until w && y in 0 until h) px[y * w + x] = color
        }
        dot(60, 80, 0xFF0000)
        dot(160, 100, 0x0000FF)
        val frame = RgbFrame(w, h, px)
        val crop = FaceProfileCalc.alignFaceCrop(frame, FacePoint(60f, 80f), FacePoint(160f, 100f))
        assertNotNull(crop)
        assertEquals(FaceProfileCalc.ALIGN_SIZE, crop!!.size)
        assertEquals(FaceProfileCalc.ALIGN_SIZE * FaceProfileCalc.ALIGN_SIZE, crop.pixels.size)
        // 표준 눈 위치: 왼눈 (38.29, 51.70) · 오른눈 (73.53, 51.50) 근처가 각각 빨강·파랑이어야 한다
        fun nearColor(cx: Int, cy: Int, wantRed: Boolean): Boolean {
            var ok = false
            for (y in cy - 2..cy + 2) for (x in cx - 2..cx + 2) {
                val p = crop.pixels[y * FaceProfileCalc.ALIGN_SIZE + x]
                val r = (p ushr 16) and 0xFF
                val b = p and 0xFF
                if (wantRed && r > 150 && b < 80) ok = true
                if (!wantRed && b > 150 && r < 80) ok = true
            }
            return ok
        }
        assertTrue("정렬 후 왼눈 자리가 빨강", nearColor(38, 52, true))
        assertTrue("정렬 후 오른눈 자리가 파랑", nearColor(74, 52, false))
        // 두 눈의 크롭 좌표 거리가 템플릿 거리(≈35.24) 와 비슷하고 눈 선이 수평이다
        assertEquals(38.2946f, FaceProfileCalc.ALIGN_LEFT_X, 0.001f)
        assertEquals(51.6963f, FaceProfileCalc.ALIGN_LEFT_Y, 0.001f)
        assertEquals(73.5318f, FaceProfileCalc.ALIGN_RIGHT_X, 0.001f)
        assertEquals(51.5014f, FaceProfileCalc.ALIGN_RIGHT_Y, 0.001f)
        // 잘못된 입력은 null
        assertNull(FaceProfileCalc.alignFaceCrop(frame, FacePoint(10f, 10f), FacePoint(10f, 10f)))
        assertNull(FaceProfileCalc.alignFaceCrop(RgbFrame(0, 0, IntArray(0)), FacePoint(1f, 1f), FacePoint(5f, 1f)))
    }

    // ─────────── ⑥ assets/mobilefacenet.tflite · 빌드 설정 · 버전 69 ───────────

    @Test
    fun mobileFaceNetAssetGradleAndVersion69() {
        val asset = rootFile("src/main/assets/mobilefacenet.tflite")
        assertTrue("assets/mobilefacenet.tflite 가 있어야 한다", asset.isFile)
        val bytes = asset.readBytes()
        assertEquals("모델 크기", 5233552, bytes.size)
        // TFLite flatbuffer 식별자 TFL3
        assertEquals("TFL3", String(bytes, 4, 4, Charsets.US_ASCII))
        // 모델 파일 SHA-256 고정 (내려받은 그대로인지 검증)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("be4bc7cfc53f7bc336d0f28b1ab92535f618c913a422b683210750f6b5354854", sha)
        // 텐서 이름이 파일 안에 있다 (python3 flatbuffer 파싱 결과: input [1,112,112,3] float32 → embeddings [1,192] float32)
        val raw = String(bytes, Charsets.ISO_8859_1)
        assertTrue(raw.contains("embeddings"))
        assertTrue(raw.contains("input"))
        assertTrue(raw.contains("TOCO Converted."))

        // 모델 계약 상수
        assertEquals(192, FaceProfileCalc.EMBEDDING_SIZE)
        assertEquals(112, FaceProfileCalc.ALIGN_SIZE)

        val mfn = faceSrc("MobileFaceNet.kt")
        assertTrue(mfn.contains("const val ASSET_NAME = \"mobilefacenet.tflite\""))
        assertTrue(mfn.contains("FaceProfileCalc.ALIGN_SIZE"))
        assertTrue(mfn.contains("FaceProfileCalc.EMBEDDING_SIZE"))
        assertTrue(mfn.contains("FaceProfileCalc.normalizeRgbForModel(crop.pixels)"))
        assertTrue(mfn.contains("FaceProfileCalc.l2Normalize(out[0])"))
        assertTrue(mfn.contains("import org.tensorflow.lite.Interpreter"))
        assertTrue(mfn.contains("assets.openFd(ASSET_NAME)"))
        // 이미지 저장·전송 코드 없음
        for (banned in listOf("Bitmap", "compress(", "Base64", "HttpURLConnection", "OkHttp", "upload", "FileOutputStream")) {
            assertFalse("MobileFaceNet 에 '$banned' 가 없어야 한다", mfn.contains(banned))
        }

        val gradle = rootFile("app/build.gradle.kts").let { if (it.exists()) it else rootFile("build.gradle.kts") }.readText()
        assertTrue(gradle.contains("org.tensorflow:tensorflow-lite:2.16.1"))
        assertTrue(gradle.contains("noCompress += listOf(\"tflite\", \"task\")"))

        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=125"))
        assertTrue(props.contains("versionName=1.0.125"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.69"))
        assertTrue(readme.contains("Version169Test.kt"))
        assertTrue(readme.contains("## NOX 1.0.68"))
        assertTrue(readme.contains("mobilefacenet.tflite"))
        assertEquals(125, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
    }
}
