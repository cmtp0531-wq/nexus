package com.nexus.agent

import com.nexus.agent.data.GuestIsolation
import com.nexus.agent.ui.Screen
import com.nexus.agent.ui.VOICE_ENROLL_STEPS
import com.nexus.agent.voice.RingBuffer
import com.nexus.agent.voice.VoiceMatchSensitivity
import com.nexus.agent.voice.VoiceProfile
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.WakeDiag
import com.nexus.agent.voice.WakeDiagnostics
import com.nexus.agent.voice.WakeGate
import com.nexus.agent.voice.WakeTemplate
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.67 —
 * ① 업데이트 시 로컬 API 키·설정 강제 삭제 방지 (`GuestIsolation` · `FirebaseSync`)
 * ② 목소리 학습 전용 화면 `Screen.VOICE_ENROLL` · 5단계 가이드 · 실시간 음량 게이지 · 재녹음 · 실시간 테스트(감도)
 * ③ 12밴드 로그 스펙트럼 · 피치 표준편차 · 호출어 음향 시그니처(`WakeTemplate`) · 다중 샘플 `mergeProfiles` · similarity
 * ④ 상시 링버퍼(1.8초) · 직전 0.5초 + 직후 1.0초 무잘림 확보 · 템플릿 즉시 깨우기(`WakeGate.fastWakeAllowed`) · `WakeDiagnostics`
 * ⑤ 버전 67
 */
class Version167Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun voiceSrc(name: String) = src("src/main/java/com/nexus/agent/voice/$name")
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")
    private fun dataSrc(name: String) = src("src/main/java/com/nexus/agent/data/$name")
    private fun syncSrc() = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")

    // ─────────── ① GuestIsolation 업데이트 보존 ───────────

    @Test fun updateNeverWipesLocalDataWithoutPreviousLogin() {
        // 1.0.77 — 영구 보존 정책: 1.0.66/1.0.67 에 남아 있던 시작 시 자동 삭제 판단은 이제 어떤 경우에도 true 가 아니다
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = true, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = true, lastAccountUid = "   "))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = false, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = false, lastAccountUid = "uid-1"))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = true, lastAccountUid = "uid-1"))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = true, legacyUnmigrated = true, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = true, legacyUnmigrated = true, lastAccountUid = "uid-1"))

        // 로그인/가입 직후 로컬 처리 정책
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_AND_UPLOAD, GuestIsolation.signInAction(null, "uid-new", cloudEmpty = true))
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_LOCAL, GuestIsolation.signInAction(null, "uid-old", cloudEmpty = false))
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_LOCAL, GuestIsolation.signInAction("   ", "uid-old", cloudEmpty = false))
        // 이전 계정 흔적이 있으면 다른 계정일 때만 이전 계정 데이터를 지운다
        assertEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS, GuestIsolation.signInAction("uid-A", "uid-B", cloudEmpty = true))
        assertEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS, GuestIsolation.signInAction("uid-A", "uid-B", cloudEmpty = false))
        // 같은 계정 재로그인은 지우지 않는다 (빈 클라우드면 유지 + 업로드, 있으면 병합)
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_AND_UPLOAD, GuestIsolation.signInAction("uid-A", "uid-A", cloudEmpty = true))
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_LOCAL, GuestIsolation.signInAction("uid-A", "uid-A", cloudEmpty = false))

        assertFalse(GuestIsolation.signInShouldPurge(null, "uid-new"))
        assertFalse(GuestIsolation.signInShouldPurge("uid-A", "uid-A"))
        assertTrue(GuestIsolation.signInShouldPurge("uid-A", "uid-B"))

        val sync = syncSrc()
        // 로그인/가입 3경로 모두 prepareLocalForSignIn(acc) 로 안전하게 처리한다 (무조건 purge 하지 않는다)
        for (fn in listOf("suspend fun signIn(activity: Activity)", "suspend fun signUpWithEmail(", "suspend fun signInWithEmail(")) {
            val i = sync.indexOf(fn)
            assertTrue("$fn 존재", i > 0)
            val block = sync.substring(i, (i + 2600).coerceAtMost(sync.length))
            assertTrue("$fn 는 prepareLocalForSignIn(acc) 를 호출", block.contains("prepareLocalForSignIn(acc)"))
            assertFalse("$fn 는 로컬 데이터를 무조건 purgeLocalAccountData() 하지 않는다", block.contains("purgeLocalAccountData()\n            onSignedIn"))
        }
        assertTrue(sync.contains("private suspend fun prepareLocalForSignIn(acc: AccountInfo)"))
        assertTrue(sync.contains("GuestIsolation.signInAction(lastUid, acc.uid, cloudEmpty)"))
        assertTrue(sync.contains("if (action == GuestIsolation.SignInLocalAction.PURGE_PREVIOUS)"))
        assertTrue(sync.contains("doc.getString(\"enc_payload\").isNullOrBlank() && doc.getString(\"settings\").isNullOrBlank()"))
        // 빈 계정(cloud == null)이면 첫 동기화가 로컬 스냅샷을 그대로 올린다
        assertTrue(sync.contains("if (cloud == null) {\n                pushSettings(local)"))
        // 1.0.77 — 시작 시 자동 정리 경로 제거 · 명시적 signOut 정리는 유지
        assertFalse(sync.contains("ensureGuestIsolated()"))
        assertFalse(sync.contains("GuestIsolation.shouldPurgeOnStart(auth.currentUser == null, legacyUnmigrated, lastUid)"))
        val signOutIdx = sync.indexOf("suspend fun signOut()")
        val purgeIdx = sync.indexOf("private fun purgeLocalAccountData()")
        assertTrue(signOutIdx in 1 until purgeIdx)
        // 1.0.113 — signOut 은 로컬을 지우지 않고 클라우드 백업 후 보존한다
        assertTrue(sync.substring(signOutIdx, purgeIdx).contains("pushSettings(localSnapshot())"))
        assertFalse(sync.substring(signOutIdx, purgeIdx).contains("purgeLocalAccountData()"))
        // GuestIsolation 정책 문서화 주석
        val cloud = dataSrc("CloudLogic.kt")
        assertTrue(cloud.contains("fun signInAction(lastAccountUid: String?, newAccountUid: String, cloudEmpty: Boolean): SignInLocalAction"))
        assertTrue("1.0.77 — shouldPurgeOnStart 는 항상 false", cloud.contains("fun shouldPurgeOnStart(hasAuthUser: Boolean, legacyUnmigrated: Boolean, lastAccountUid: String?): Boolean = false"))
    }

    // ─────────── ③ 목소리 특징 고도화 ───────────

    private fun tone(freq: Double, seconds: Double, amp: Double = 9000.0, harmonics: Int = 4): ShortArray {
        val sr = 16000
        val n = (sr * seconds).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / sr
            var v = 0.0
            for (h in 1..harmonics) v += sin(2.0 * PI * freq * h * t) / h
            (v / 1.6 * amp).roundToInt().coerceIn(-32767, 32767).toShort()
        }
    }

    private fun concat(vararg parts: ShortArray): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var p = 0
        for (part in parts) {
            part.copyInto(out, p)
            p += part.size
        }
        return out
    }

    @Test fun voiceProfileUsesTwelveLogBandsAndPitchStd() {
        assertEquals(12, VoiceProfileCalc.BAND_COUNT)
        val centers = VoiceProfileCalc.BAND_CENTERS
        assertEquals(12, centers.size)
        assertEquals(80.0, centers.first(), 0.5)
        assertEquals(4000.0, centers.last(), 0.5)
        // 로그 간격: 인접 밴드 비율이 일정하다
        val ratio = centers[1] / centers[0]
        for (i in 2 until centers.size) assertEquals("로그 간격 밴드 $i", ratio, centers[i] / centers[i - 1], 1e-6)

        val steady = VoiceProfileCalc.extract(tone(130.0, 1.0), 16000)
        assertTrue(steady.frames > 20)
        assertEquals("밴드 12종", 12, steady.bands.size)
        assertEquals("밴드 비율 합 = 1", 1f, steady.bands.sum(), 0.01f)
        assertTrue("낮은 목소리는 낮은 밴드 에너지가 크다", steady.bands.first() > steady.bands.last())
        assertTrue("일정한 톤은 피치 표준편차가 작다: ${steady.pitchStdHz}", steady.pitchStdHz in 0f..25f)

        // 두 피치가 섞이면 표준편차가 커진다
        val varied = VoiceProfileCalc.extract(concat(tone(110.0, 0.5), tone(220.0, 0.5)), 16000)
        assertTrue("피치가 변하면 표준편차가 커야 한다: ${varied.pitchStdHz}", varied.pitchStdHz > steady.pitchStdHz + 5f)

        // 같은 목소리(약간 다른 녹음)는 높은 유사도, 다른 피치 목소리는 낮은 유사도
        val same = VoiceProfileCalc.extract(tone(132.0, 1.0, amp = 8200.0), 16000)
        val other = VoiceProfileCalc.extract(tone(370.0, 1.0), 16000)
        val simSame = VoiceProfileCalc.similarity(steady, same)
        val simOther = VoiceProfileCalc.similarity(steady, other)
        assertTrue("같은 목소리 유사도($simSame) ≥ 0.85", simSame >= 0.85f)
        assertTrue("다른 목소리 유사도($simOther) < 0.60", simOther < 0.60f)
        assertTrue("자기 자신 유사도 1", VoiceProfileCalc.similarity(steady, steady) >= 0.99f)

        // JSON 왕복 — 새 필드 + 기존 필드 유지
        val tpl = VoiceProfileCalc.extractWakeTemplate(tone(180.0, 0.8), 16000)
        assertNotNull(tpl)
        val withTpl = steady.copy(wakeTemplates = listOf(tpl!!))
        val json = withTpl.toJson()
        assertTrue(json.has("avgPitchHz") && json.has("zcr") && json.has("bands") && json.has("rms") && json.has("frames"))
        assertTrue(json.has("pitchStdHz") && json.has("wakeTemplates"))
        val back = VoiceProfile.fromJson(json)
        assertNotNull(back)
        assertEquals(withTpl.avgPitchHz, back!!.avgPitchHz, 0.01f)
        assertEquals(withTpl.pitchStdHz, back.pitchStdHz, 0.01f)
        assertEquals(12, back.bands.size)
        assertEquals(withTpl.frames, back.frames)
        assertEquals(1, back.wakeTemplates.size)
        assertEquals(tpl.seq, back.wakeTemplates[0].seq)

        // 1.0.66 이하 6밴드 JSON 하위 호환
        val legacy = JSONObject("{\"avgPitchHz\":135.5,\"zcr\":0.1,\"bands\":[0.2,0.2,0.2,0.2,0.1,0.1],\"rms\":900.0,\"frames\":30}")
        val old = VoiceProfile.fromJson(legacy)
        assertNotNull(old)
        assertEquals(6, old!!.bands.size)
        assertEquals(0f, old.pitchStdHz, 0.0001f)
        assertTrue(old.wakeTemplates.isEmpty())
        // 옛 6밴드 프로필과 새 12밴드 프로필도 비교 가능 (밴드 수가 달라도 12로 리샘플)
        val legacySim = VoiceProfileCalc.similarity(steady.copy(bands = listOf(1f, 0f, 0f, 0f, 0f, 0f)), steady)
        assertTrue("밴드 수가 달라도 0~1 범위", legacySim in 0f..1f)
    }

    @Test fun mergeProfilesWeightsByFramesAndDropsOutliers() {
        val bandsA = List(12) { if (it < 3) 0.30f else if (it < 6) 0.0333f else 0f }
        val bandsB = List(12) { if (it in 3..5) 0.30f else if (it < 3) 0.0333f else 0f }
        val a = VoiceProfile(avgPitchHz = 120f, zcr = 0.10f, bands = bandsA, rms = 1000f, frames = 20, pitchStdHz = 10f)
        val b = VoiceProfile(avgPitchHz = 140f, zcr = 0.20f, bands = bandsB, rms = 2000f, frames = 30, pitchStdHz = 20f)
        val silent = VoiceProfile(avgPitchHz = 0f, zcr = 0f, bands = List(12) { 1f / 12f }, rms = 0f, frames = 0)
        val tooShort = VoiceProfile(avgPitchHz = 100f, zcr = 0.5f, bands = bandsA, rms = 500f, frames = VoiceProfileCalc.MIN_ENROLL_FRAMES - 1)

        val merged = VoiceProfileCalc.mergeProfiles(listOf(a, silent, b, tooShort))
        assertEquals("무음 · 너무 짧은 발화는 걸러지고 프레임 합만 남는다", 50, merged.frames)
        assertEquals("프레임 수 가중 평균 피치", (120f * 20 + 140f * 30) / 50f, merged.avgPitchHz, 0.01f)
        assertEquals("프레임 수 가중 평균 ZCR", (0.10f * 20 + 0.20f * 30) / 50f, merged.zcr, 0.001f)
        assertEquals("프레임 수 가중 평균 RMS", (1000f * 20 + 2000f * 30) / 50f, merged.rms, 0.1f)
        assertEquals("밴드 합 = 1", 1f, merged.bands.sum(), 0.01f)
        assertEquals("밴드 12개", 12, merged.bands.size)
        assertTrue("피치 분포 표준편차가 합쳐진다: ${merged.pitchStdHz}", merged.pitchStdHz > 10f)
        // 밴드 가중: A(0..2), B(3..5), B 가중치가 더 크므로 3~5 밴드가 0~2 밴드보다 크다
        assertTrue(merged.bands[4] > merged.bands[1])

        // 모두 이상치면 frames=0 빈 프로필
        val empty = VoiceProfileCalc.mergeProfiles(listOf(silent, tooShort))
        assertEquals(0, empty.frames)
        assertEquals(12, empty.bands.size)

        // 실제 추출 샘플 병합 + 호출어 템플릿 보존
        val s1 = VoiceProfileCalc.extract(tone(130.0, 0.6), 16000)
        val s2 = VoiceProfileCalc.extract(tone(150.0, 0.9), 16000)
        val tpl = WakeTemplate(8, 12, List(96) { 1f / 96f }, 700)
        val real = VoiceProfileCalc.mergeProfiles(listOf(s1, s2.copy(wakeTemplates = listOf(tpl)), VoiceProfileCalc.extract(ShortArray(8000), 16000)))
        assertEquals(s1.frames + s2.frames, real.frames)
        assertEquals(1, real.wakeTemplates.size)
        assertTrue(real.avgPitchHz in 130f..150f)
    }

    @Test fun wakeTemplateExtractionAndMatching() {
        val wakeA = tone(180.0, 0.75)
        val wakeB = tone(184.0, 0.68, amp = 8200.0)
        // 다른 말(높은 주파수 대역에 몰린 소리)
        val other = concat(tone(2800.0, 0.4, harmonics = 1), tone(3400.0, 0.4, harmonics = 1))

        val tplA = VoiceProfileCalc.extractWakeTemplate(wakeA, 16000)
        val tplB = VoiceProfileCalc.extractWakeTemplate(wakeB, 16000)
        val tplOther = VoiceProfileCalc.extractWakeTemplate(other, 16000)
        assertNotNull(tplA)
        assertNotNull(tplB)
        assertNotNull(tplOther)
        assertEquals(8, tplA!!.zones)
        assertEquals(12, tplA.bands)
        assertEquals(96, tplA.seq.size)
        assertTrue(tplA.durationMs > 0)
        // 각 구간의 밴드 분포 합 ≈ 1
        for (z in 0 until 8) {
            var s = 0f
            for (b in 0 until 12) s += tplA.seq[z * 12 + b]
            assertEquals("구간 $z 정규화", 1f, s, 0.02f)
        }
        val same = VoiceProfileCalc.templateCosine(tplA, tplB!!)
        val diff = VoiceProfileCalc.templateCosine(tplA, tplOther!!)
        assertTrue("같은 호출어 템플릿 유사도($same) ≥ 0.85", same >= 0.85f)
        assertTrue("다른 말 템플릿 유사도($diff) < 0.72", diff < 0.72f)
        assertTrue("자기 자신 템플릿 = 1", VoiceProfileCalc.templateCosine(tplA, tplA) >= 0.999f)

        // 무음 · 너무 짧은 발화는 템플릿 없음
        assertNull(VoiceProfileCalc.extractWakeTemplate(ShortArray(16000), 16000))
        assertNull(VoiceProfileCalc.extractWakeTemplate(tone(180.0, 0.06), 16000))

        // 프로필에 템플릿을 담고 샘플 오디오로 비교
        val base = VoiceProfileCalc.extract(tone(130.0, 1.0), 16000)
        val profile = base.copy(wakeTemplates = listOf(tplA))
        val simB = VoiceProfileCalc.templateSimilarity(wakeB, profile)
        val simOther = VoiceProfileCalc.templateSimilarity(other, profile)
        assertNotNull(simB)
        assertNotNull(simOther)
        assertTrue("등록 호출어와 같은 발화는 높다: $simB", simB!! >= 0.85f)
        assertTrue("다른 말은 낮다: $simOther", simOther!! < 0.72f)
        assertNull("템플릿 미등록 프로필이면 null", VoiceProfileCalc.templateSimilarity(wakeB, base))
        assertNull("발화가 없으면 null", VoiceProfileCalc.templateSimilarity(ShortArray(8000), profile))

        // 템플릿 JSON 왕복
        val back = WakeTemplate.fromJson(tplA.toJson())
        assertNotNull(back)
        assertEquals(tplA.seq, back!!.seq)
        assertEquals(tplA.zones, back.zones)
        assertEquals(tplA.bands, back.bands)
        assertNull(WakeTemplate.fromJson(JSONObject("{\"zones\":8,\"bands\":12,\"seq\":[1,2]}")))
    }

    // ─────────── ④ 링버퍼 · 템플릿 즉시 깨우기 · 진단 ───────────

    @Test fun ringBufferKeepsPreAndPostTriggerAudioWithoutTruncation() {
        // 기본 크기: 16kHz × 1.8초 = 28800 샘플 · 직전 0.5초 8000 · 직후 1.0초 16000
        assertEquals(1_800L, WakeGate.RING_BUFFER_MS)
        assertEquals(500L, WakeGate.PRE_TRIGGER_MS)
        assertEquals(1_000L, WakeGate.POST_TRIGGER_MS)
        assertEquals(28_800, WakeGate.ringSamples())
        assertEquals(8_000, WakeGate.preTriggerSamples())
        assertEquals(16_000, WakeGate.postTriggerSamples())

        // 원형 버퍼 기본 동작
        val rb = RingBuffer(10)
        rb.write(ShortArray(5) { (it + 1).toShort() })
        assertEquals(5, rb.size)
        assertArrayEqualsShort(shortArrayOf(3, 4, 5), rb.snapshotLast(3))
        rb.write(ShortArray(7) { (it + 6).toShort() }) // 6..12
        assertEquals(10, rb.size)
        assertArrayEqualsShort(shortArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 12), rb.snapshotLast(10))
        assertArrayEqualsShort(shortArrayOf(9, 10, 11, 12), rb.snapshotLast(4))
        assertEquals("요청보다 버퍼에 적은 샘플만 돌려준다", 10, rb.snapshotLast(100).size)
        assertEquals(0, rb.snapshotLast(0).size)
        rb.clear()
        assertEquals(0, rb.size)
        assertEquals(0, rb.snapshotLast(5).size)

        // 시나리오: 이전 오디오가 차 있는 링버퍼에 큰 소리 트리거(200ms) → 직후 1.0초를 이어 읽는다
        val ring = RingBuffer(WakeGate.ringSamples())
        ring.write(ShortArray(24_000) { 1 })   // 이전 1.5초
        ring.write(ShortArray(3_200) { 2 })    // 감지 폴링 200ms (트리거 순간)
        repeat(5) { k -> ring.write(ShortArray(3_200) { (3 + k).toShort() }) } // 직후 1.0초 (200ms × 5)
        val window = ring.snapshotLast(WakeGate.preTriggerSamples() + WakeGate.postTriggerSamples())
        assertEquals("직전 0.5초 + 직후 1.0초 = 1.5초(24000 샘플)가 잘림 없이 나온다", 24_000, window.size)
        assertEquals("앞쪽 0.3초는 트리거 이전 오디오", 4_800, window.count { it == 1.toShort() })
        assertEquals("트리거 폴링 0.2초가 그대로 이어진다", 3_200, window.count { it == 2.toShort() })
        assertEquals("직후 1.0초의 마지막 조각까지 보존", 3_200, window.count { it == 7.toShort() })
        assertEquals(7.toShort(), window.last())
    }

    private fun assertArrayEqualsShort(expected: ShortArray, actual: ShortArray) {
        assertEquals("배열 길이", expected.size, actual.size)
        for (i in expected.indices) assertEquals("인덱스 $i", expected[i], actual[i])
    }

    @Test fun fastWakeAndDiagnosticsPolicy() {
        // 1.0.83 — 무음·잡음 오작동 차단: 템플릿 0.83 · 화자 0.62 · 유효 프레임 6+
        assertEquals(0.83f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(0.62f, WakeGate.FAST_SPEAKER_THRESHOLD, 0.0001f)
        assertFalse(WakeGate.fastWakeAllowed(0.90f, 0.75f, hasProfile = true))
        assertTrue(WakeGate.fastWakeAllowed(0.62f, 0.85f, hasProfile = true, validFrames = 6))
        assertTrue(WakeGate.fastWakeAllowed(0.80f, 0.93f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.50f, 0.95f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.90f, 0.70f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.90f, 0.82f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.90f, 0.95f, hasProfile = true, validFrames = 5))
        assertFalse(WakeGate.fastWakeAllowed(0.90f, 0.95f, hasProfile = false))
        assertFalse(WakeGate.fastWakeAllowed(null, 0.95f, hasProfile = true))
        assertFalse(WakeGate.fastWakeAllowed(0.90f, null, hasProfile = true))

        // 템플릿이 없거나 미등록이면 기존 SpeechRecognizer 확인으로 넘어간다
        assertTrue(WakeGate.shouldConfirmWithRecognizer(0.10f, hasProfile = true, hasWakeTemplate = false))
        assertTrue(WakeGate.shouldConfirmWithRecognizer(0.10f, hasProfile = false, hasWakeTemplate = true))
        assertTrue(WakeGate.shouldConfirmWithRecognizer(null, hasProfile = true, hasWakeTemplate = true))
        assertTrue(WakeGate.shouldConfirmWithRecognizer(0.55f, hasProfile = true, hasWakeTemplate = true))
        // 다른 목소리로 확인되면 인식도 하지 않고 막는다
        assertFalse(WakeGate.shouldConfirmWithRecognizer(0.30f, hasProfile = true, hasWakeTemplate = true))

        // 사유 문구
        assertTrue(WakeGate.fastWakeReason(0.30f, 0.90f, true).contains("다른 목소리"))
        assertTrue(WakeGate.fastWakeReason(0.70f, 0.50f, true).contains("호출어 유사도 부족"))
        assertTrue(WakeGate.fastWakeReason(0.45f, 0.90f, true).contains("다른 목소리"))
        assertTrue(WakeGate.fastWakeReason(0.70f, null, true).contains("호출어 구간"))
        assertTrue(WakeGate.fastWakeReason(null, null, false).contains("미등록"))
        assertTrue(WakeGate.fastWakeReason(0.70f, 0.90f, true).contains("일치"))

        // WakeDiagnostics 저장 · 요약 · JSON 왕복
        WakeDiag.reset()
        assertNull(WakeDiag.latest())
        assertTrue(WakeDiag.summary(null).contains("아직 감지 기록이 없어요"))
        val d = WakeDiagnostics(
            atMillis = 1_700_000_000_000L, db = 61.4, speakerSimilarity = 0.74f, templateSimilarity = 0.81f,
            result = WakeDiag.RESULT_WOKE_TEMPLATE, reason = "호출어 템플릿 일치", heard = "헤이 녹스",
        )
        WakeDiag.record(d)
        assertEquals(d, WakeDiag.latest())
        val summary = WakeDiag.summary(d, java.util.TimeZone.getTimeZone("UTC"))
        assertTrue(summary.contains("마지막 감지"))
        assertTrue(summary.contains("61dB"))
        assertTrue(summary.contains("화자 74%"))
        assertTrue(summary.contains("호출어 81%"))
        assertTrue(summary.contains(WakeDiag.RESULT_WOKE_TEMPLATE))
        assertTrue(summary.contains("헤이 녹스"))
        assertEquals("—", WakeDiag.pct(null))
        assertEquals("74%", WakeDiag.pct(0.74f))
        val json = d.toJson()
        val back = WakeDiagnostics.fromJson(json)
        assertNotNull(back)
        assertEquals(d.db, back!!.db, 0.001)
        assertEquals(0.74f, back.speakerSimilarity!!, 0.001f)
        assertEquals(0.81f, back.templateSimilarity!!, 0.001f)
        assertEquals(WakeDiag.RESULT_WOKE_TEMPLATE, back.result)
        assertNull(WakeDiagnostics.fromJson(JSONObject("{}")))
        WakeDiag.reset()

        // 서비스 소스: 링버퍼 상시 유지 · 1차 템플릿 즉시 깨우기 · 진단 기록 · 2차 SpeechRecognizer 폴백
        val svc = voiceSrc("AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("val ring = RingBuffer(WakeGate.ringSamples())"))
        assertTrue(svc.contains("ring.write(poll, 0, n)"))
        assertTrue(svc.contains("ring.snapshotLast(pre + post)"))
        assertTrue(svc.contains("WakeGate.preTriggerSamples()"))
        assertTrue(svc.contains("WakeGate.postTriggerSamples()"))
        assertTrue(svc.contains("WakeGate.fastWakeAllowed(speaker, template, hasProfile = true, validFrames = sample.frames)"))
        assertTrue(svc.contains("VoiceProfileCalc.templateSimilarity(window, profile)"))
        assertTrue(svc.contains("WakeDiag.RESULT_WOKE_TEMPLATE"))
        assertTrue(svc.contains("WakeDiag.record("))
        assertTrue(svc.contains("WakeGate.shouldConfirmWithRecognizer("))
        assertTrue(svc.contains("if (profile != null && profile.wakeTemplates.isNotEmpty())"))
        assertTrue(svc.contains("listenForWakeWord(settings.wakeWord)"))
        assertTrue(svc.contains("WakeDiag.RESULT_WOKE_SPEAKER"))
        // 링버퍼 · 템플릿 매칭은 순수 Kotlin 파일
        assertTrue(voiceSrc("RingBuffer.kt").contains("class RingBuffer(val capacity: Int)"))
        assertTrue(voiceSrc("WakeDiagnostics.kt").contains("data class WakeDiagnostics("))
    }

    // ─────────── ② 목소리 학습 전용 화면 · 실시간 테스트 ───────────

    @Test fun voiceEnrollScreenCoversFiveGuidedStepsAndLiveTest() {
        assertEquals(5, VOICE_ENROLL_STEPS.size)
        assertEquals(
            listOf(
                "안녕하세요, 오늘도 좋은 하루 보내세요",
                "지금 몇 시야? 오늘 날씨 알려줘",
                "헤이 녹스",
                "녹스야",
                "헤이 녹스, 오늘 일정 확인해 줘",
            ),
            VOICE_ENROLL_STEPS.map { it.text },
        )
        // 3~5단계(호출어)만 호출어 음향 시그니처를 함께 학습한다
        assertEquals(listOf(false, false, true, true, true), VOICE_ENROLL_STEPS.map { it.wake })

        // Screen.VOICE_ENROLL 신설 + MainActivity 연결 (로그인 필요 · AccountAccess.VOICE)
        val main = uiSrc("MainActivity.kt")
        assertTrue(main.contains("VOICE_ENROLL(\"내 목소리 학습\", 2)"))
        assertTrue(main.contains("Screen.VOICE_ENROLL -> LoginRequiredScreen(activity, AccountAccess.VOICE, go) { VoiceEnrollScreen(activity, go) }"))
        assertEquals(2, Screen.VOICE_ENROLL.depth)
        assertEquals(Screen.SETTINGS, Screen.VOICE_ENROLL.parent)

        // 진입점: OtherScreens "상시 마이크 대기" 섹션 + SettingsHub 바로가기
        val other = uiSrc("OtherScreens.kt")
        assertTrue(other.contains("go(Screen.VOICE_ENROLL)"))
        assertTrue(other.contains("목소리 학습 · 실시간 테스트 화면 열기"))
        assertTrue(other.contains("호출어 감지 상태: "))
        assertTrue(other.contains("WakeDiag.summary(lastWake)"))
        val hub = uiSrc("SettingsHub.kt")
        assertTrue(hub.contains("go(Screen.VOICE_ENROLL)"))
        assertTrue(hub.contains("내 목소리 학습 · 실시간 테스트"))
        assertTrue(hub.contains("val voiceProfile by app.voiceProfile.profile.collectAsState()"))

        // 전용 화면 소스: 5단계 가이드 · 실시간 음량 게이지 · 재녹음 · 저장 · 실시간 테스트 · 감도
        val screen = uiSrc("VoiceEnrollScreen.kt")
        for (needle in listOf(
            "VOICE_ENROLL_STEPS", "recordSample(seconds = 3.2f, withWakeTemplate = VOICE_ENROLL_STEPS[i].wake)",
            "app.voiceProfile.saveSamples(next.filterNotNull())", "liveLevel", "liveDb", "LinearProgressIndicator",
            "이 단계 다시 녹음", "처음부터", "app.voiceProfile.liveTest(p, sensitivity)",
            "내 목소리 테스트 시작", "내 목소리 테스트 중지", "VoiceMatchSensitivity.entries",
            "일치율 \${r.percent}%", "기준 \${sensitivity.label} \${sensitivity.thresholdPercent}% 이상",
        )) {
            assertTrue("VoiceEnrollScreen 에 '$needle' 가 있어야 한다", screen.contains(needle))
        }

        // 저장소: 단계별 녹음 · 다중 샘플 저장 · 실시간 테스트 루프 · 최소 발화 프레임 검사
        val store = voiceSrc("VoiceProfileStore.kt")
        assertTrue(store.contains("suspend fun recordSample(seconds: Float = 3.2f, withWakeTemplate: Boolean = false)"))
        assertTrue(store.contains("fun saveSamples(samples: List<VoiceProfile>)"))
        assertTrue(store.contains("suspend fun liveTest("))
        assertTrue(store.contains("MIN_ENROLL_FRAMES"))
        assertTrue(store.contains("recorded.copyOf(read)"))
        assertTrue(store.contains("VoiceProfileCalc.extractWakeTemplate(captured, sr)"))
        assertTrue("저장 시 onName 변경 알림(onChange) 으로 클라우드 동기화", store.contains("if (!suppressOnChange) onChange?.invoke()"))
    }

    @Test fun voiceMatchSensitivityAndLiveTestEvaluation() {
        assertEquals(3, VoiceMatchSensitivity.entries.size)
        assertEquals("strict", VoiceMatchSensitivity.STRICT.id)
        assertEquals("normal", VoiceMatchSensitivity.NORMAL.id)
        assertEquals("lenient", VoiceMatchSensitivity.LENIENT.id)
        assertEquals("엄격", VoiceMatchSensitivity.STRICT.label)
        assertEquals("보통", VoiceMatchSensitivity.NORMAL.label)
        assertEquals("여유", VoiceMatchSensitivity.LENIENT.label)
        assertTrue(VoiceMatchSensitivity.STRICT.threshold > VoiceMatchSensitivity.NORMAL.threshold)
        assertTrue(VoiceMatchSensitivity.NORMAL.threshold > VoiceMatchSensitivity.LENIENT.threshold)
        assertEquals(72, VoiceMatchSensitivity.STRICT.thresholdPercent)
        assertEquals(60, VoiceMatchSensitivity.NORMAL.thresholdPercent)
        assertEquals(50, VoiceMatchSensitivity.LENIENT.thresholdPercent)
        assertEquals(VoiceMatchSensitivity.NORMAL, VoiceMatchSensitivity.fromId("??"))
        assertEquals(VoiceMatchSensitivity.LENIENT, VoiceMatchSensitivity.fromId("lenient"))

        val mine = VoiceProfileCalc.extract(tone(140.0, 1.0), 16000)
        val mineAgain = VoiceProfileCalc.extract(tone(142.0, 0.8, amp = 8300.0), 16000)
        val other = VoiceProfileCalc.extract(tone(360.0, 1.0), 16000)
        val silent = VoiceProfileCalc.extract(ShortArray(8000), 16000)

        val rMine = VoiceProfileCalc.evaluateTest(mineAgain, mine, VoiceMatchSensitivity.NORMAL, db = 58.0)
        assertTrue("내 목소리는 통과: ${rMine.similarity}", rMine.matched)
        assertEquals((rMine.similarity * 100f).roundToInt(), rMine.percent)
        assertTrue(rMine.percent >= 85)
        assertEquals(58.0, rMine.db, 0.001)
        assertTrue(rMine.validFrames > 0)

        val rOther = VoiceProfileCalc.evaluateTest(other, mine, VoiceMatchSensitivity.LENIENT, db = 60.0)
        assertFalse("다른 목소리는 여유 감도에서도 거절", rOther.matched)
        assertTrue(rOther.percent < 50)

        val rSilent = VoiceProfileCalc.evaluateTest(silent, mine, VoiceMatchSensitivity.LENIENT)
        assertFalse(rSilent.matched)
        assertEquals(0, rSilent.percent)
        assertEquals(0, rSilent.validFrames)

        // 감도가 다르면 같은 점수라도 통과 기준이 달라진다 (score ≈ 0.67 가정)
        val base = VoiceProfile(
            avgPitchHz = 150f, zcr = 0.12f, bands = List(12) { if (it == 2) 1f else 0f },
            rms = 1000f, frames = 30, pitchStdHz = 20f,
        )
        val mid = base.copy(
            avgPitchHz = 190f, zcr = 0.15f, pitchStdHz = 25f,
            bands = List(12) { if (it == 2) 0.6f else if (it == 3) 0.4f else 0f },
        )
        val simMid = VoiceProfileCalc.similarity(mid, base)
        assertTrue("중간 점수대($simMid)", simMid in 0.5f..0.8f)
        val strict = VoiceProfileCalc.evaluateTest(mid, base, VoiceMatchSensitivity.STRICT)
        val normal = VoiceProfileCalc.evaluateTest(mid, base, VoiceMatchSensitivity.NORMAL)
        val lenient = VoiceProfileCalc.evaluateTest(mid, base, VoiceMatchSensitivity.LENIENT)
        assertFalse("엄격 감도(72%)에서는 기준 미만", strict.matched)
        assertTrue("보통 감도(60%)에서는 통과", normal.matched)
        assertTrue("여유 감도(50%)에서는 통과", lenient.matched)
        assertFalse("여유 감도가 엄격보다 항상 관대", strict.matched && !lenient.matched)
    }

    // ─────────── ⑤ 버전 67 ───────────

    @Test fun versionBumpedTo167() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=113"))
        assertTrue(props.contains("versionName=1.0.113"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.67"))
        assertTrue(readme.contains("## NOX 1.0.66"))
        assertTrue(readme.contains("Version167Test.kt"))
    }
}
