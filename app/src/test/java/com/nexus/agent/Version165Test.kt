package com.nexus.agent

import com.nexus.agent.data.AccountAccess
import com.nexus.agent.data.CloudCrypto
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.EmailAuthPolicy
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.sync.AccountInfo
import com.nexus.agent.sync.FirebaseSync
import com.nexus.agent.voice.VoiceProfile
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.VoiceSpeakerGate
import com.nexus.agent.voice.WakeGate
import com.nexus.agent.voice.WakeWordMatcher
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.65 —
 * ① 호출어 인식 수리: 1.2초 캡처 제거(0.3초 확인 후 바로 SpeechRecognizer) · 유사도 0.50 완화 · 타임아웃 4.2초 ·
 *    침묵 대기 1.1초 · 앞 추임새(음·어·아·저기·저·있잖아)가 붙어도 "녹스"·"헤이 녹스" 매칭
 * ② 통화·음성 메시지 "내 목소리만 듣기": VoiceSpeakerGate 정책 · SpeakerGate 사전 확인 · 설정 토글 · 상태 표시
 * ③ 구글 로그아웃 후 재로그인 계정 선택 버그 수정(prompt=select_account) · 로그아웃 버튼 항상 활성
 * ④ 이메일/비밀번호 회원가입·로그인 + 한국어 오류 안내
 * ⑤ 얼굴인식·내 목소리 프로필까지 E2E 동기화 · 로그아웃 시 계정 데이터 완전 격리 · 로그아웃 상태 기본 채팅만
 * ⑥ 버전 65
 */
class Version165Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun voiceSrc(name: String) = src("src/main/java/com/nexus/agent/voice/$name")
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")
    private fun dataSrc(name: String) = src("src/main/java/com/nexus/agent/data/$name")
    private fun syncSrc() = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
    private fun settingsSrc() = dataSrc("Settings.kt")
    private fun otherSrc() = uiSrc("OtherScreens.kt")

    // ─────────── ① 호출어 인식 수리 ───────────

    @Test fun wakeGateRelaxedForReliableWakeWord() {
        assertEquals(0.50f, WakeGate.MIN_SIMILARITY, 0.0001f)
        assertEquals(4_200L, WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS)
        assertTrue("짧은 확인 시간은 0.25~0.35초", WakeGate.SHORT_CONFIRM_MS in 250L..350L)
        assertEquals(16000 * WakeGate.SHORT_CONFIRM_MS.toInt() / 1000, WakeGate.shortConfirmSamples())
        assertEquals(19200, WakeGate.captureSamples()) // 호출어 OFF 경로의 1.2초 캡처는 유지
        assertEquals(3200, WakeGate.pollSamples())

        // 완화된 기준: 0.50 이상이면 내 목소리
        assertTrue(WakeGate.speakerMatches(0.50f, hasProfile = true))
        assertTrue(WakeGate.speakerMatches(0.55f, hasProfile = true))
        assertFalse(WakeGate.speakerMatches(0.49f, hasProfile = true))
        assertTrue(WakeGate.speakerMatches(null, hasProfile = false))
        assertFalse(WakeGate.speakerMatches(null, hasProfile = true))

        // 짧은 조각(0.3초) 판정: 유효 프레임이 잡히면 비교하고, 모자라면 막지 않는다
        assertTrue(WakeGate.shortSpeakerMatches(0.10f, hasProfile = true, validFrames = 0))
        assertTrue(WakeGate.shortSpeakerMatches(0.10f, hasProfile = true, validFrames = WakeGate.MIN_SHORT_FRAMES - 1))
        assertFalse(WakeGate.shortSpeakerMatches(0.30f, hasProfile = true, validFrames = 3))
        assertTrue(WakeGate.shortSpeakerMatches(0.55f, hasProfile = true, validFrames = 3))
        assertTrue(WakeGate.shortSpeakerMatches(null, hasProfile = false, validFrames = 0))
    }

    @Test fun wakeWordServiceListensImmediatelyWithoutFullCapture() {
        val svc = voiceSrc("AlwaysOnVoiceService.kt")
        val wakeIdx = svc.indexOf("if (settings.wakeWordEnabled)")
        // 1.0.84 — 미디어 재생 중 분기(templateOk 후보일 때만 인식기 확인) 뒤의 정상 호출어 경로 인식 지점
        val listenIdx = svc.indexOf("listenForWakeWord(settings.wakeWord)", svc.indexOf("val confirm = ShortArray(shortLen)", wakeIdx))
        assertTrue("호출어 분기 존재", wakeIdx > 0)
        assertTrue("0.3초 확인 샘플 길이를 먼저 만든다", svc.contains("val shortLen = WakeGate.shortConfirmSamples()"))
        assertTrue("호출어 분기에서 0.3초 확인 샘플을 쓴다", svc.contains("val confirm = ShortArray(shortLen)"))
        val wakeBranch = svc.substring(wakeIdx, listenIdx)
        assertTrue("호출어 인식 전에 녹음기를 먼저 놓는다", wakeBranch.contains("releaseRecorder()"))
        assertTrue("호출어 분기에서 shortSpeakerMatches 로 짧게 화자 확인", wakeBranch.contains("WakeGate.shortSpeakerMatches("))
        // 호출어 분기 안에는 1.2초 캡처 루프(capLen)가 없어야 한다
        assertFalse("호출어 경로는 1.2초 캡처를 기다리지 않는다", wakeBranch.contains("WakeGate.captureSamples()"))
        assertFalse("호출어 경로는 capLen 캡처 루프를 쓰지 않는다", wakeBranch.contains("capture = ShortArray(capLen)"))
        // 호출어 OFF 경로의 1.2초 화자 비교는 그대로 유지
        val offIdx = svc.indexOf("WakeGate.speakerMatches(similarity, hasProfile = profile != null)")
        assertTrue(offIdx > listenIdx)
        assertTrue(svc.contains("EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L"))
    }

    @Test
    fun wakeWordMatcherCatchesLeadingFillers() {
        for (t in listOf(
            "음 녹스", "음 녹스야", "어 녹스", "어 녹스야", "아 녹스", "아 헤이 녹스",
            "저기 녹스야", "저기요 녹스야", "저 녹스", "있잖아 녹스야", "그러니까 녹스",
            "어 음 녹스야", "음 헤이 녹스", "어, 헤이 녹스", "음... 녹스 오늘 날씨 어때",
            "어 녹스 유튜브 틀어줘",
        )) {
            assertTrue("앞 추임새가 붙어도 호출어로 잡아야 함: $t", WakeWordMatcher.matches(t))
            assertTrue("기본 호출어 명시: $t", WakeWordMatcher.matches(t, "녹스"))
        }
        // 사용자 지정 호출어에도 추임새 허용
        assertTrue(WakeWordMatcher.matches("어 자비스", "자비스"))
        assertTrue(WakeWordMatcher.matches("음 헤이 자비스", "자비스"))

        // 호출어를 떼면 뒤 명령만 남는다
        assertEquals("", WakeWordMatcher.stripWakeWord("음 녹스야"))
        assertEquals("", WakeWordMatcher.stripWakeWord("어... 녹스"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("어, 헤이 녹스 오늘 날씨 어때"))
        assertEquals("유튜브 틀어줘", WakeWordMatcher.stripWakeWord("음 녹스 유튜브 틀어줘"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("저기 녹스야 오늘 날씨 어때"))
        assertEquals("", WakeWordMatcher.stripWakeWord("있잖아 녹스"))

        // 오탐 방지는 유지: 호출어가 문장 중간에 있거나 다른 낱말의 일부면 호출어가 아니다
        for (t in listOf(
            "오늘 녹스 어때", "그거 녹스야?", "저기 녹스가 있어", "노스페이스 어때", "음악 틀어줘",
            "이거 녹스야?", "어제 녹스 봤어", "", "   ",
        )) {
            assertFalse("호출어가 아니어야 함: $t", WakeWordMatcher.matches(t))
        }
    }

    // ─────────── ② 통화·음성 메시지 내 목소리만 듣기 ───────────

    @Test fun voiceSpeakerGatePolicy() {
        // 필터 활성 조건: 설정 ON + 프로필 등록됨
        assertTrue(VoiceSpeakerGate.shouldFilter(true, true))
        assertFalse(VoiceSpeakerGate.shouldFilter(false, true))
        assertFalse(VoiceSpeakerGate.shouldFilter(true, false))
        assertFalse(VoiceSpeakerGate.shouldFilter(false, false))

        // 프로필 미등록 → 항상 통과
        assertTrue(VoiceSpeakerGate.allows(true, false, 0.10f, 20))
        // 설정 OFF → 항상 통과
        assertTrue(VoiceSpeakerGate.allows(false, true, 0.10f, 20))
        // 타인 유사도 < 임계값 → 차단
        assertFalse(VoiceSpeakerGate.allows(true, true, 0.30f, 20))
        assertFalse(VoiceSpeakerGate.allows(true, true, 0.49f, 20))
        // 내 목소리 유사도 >= 임계값 → 통과
        assertTrue(VoiceSpeakerGate.allows(true, true, 0.50f, 20))
        assertTrue(VoiceSpeakerGate.allows(true, true, 0.85f, 20))
        // 판단 근거 부족(유효 프레임 부족 · 유사도 없음) → 막지 않는다
        assertTrue(VoiceSpeakerGate.allows(true, true, 0.10f, VoiceSpeakerGate.MIN_VALID_FRAMES - 1))
        assertTrue(VoiceSpeakerGate.allows(true, true, null, 20))
        assertEquals(0.50f, VoiceSpeakerGate.FILTER_THRESHOLD, 0.0001f)

        // PCM 샘플 직접 비교 — 내 목소리 프로필과 같으면 통과, 완전히 다른 프로필이면 차단
        val mine = sine(150.0, 1.0)
        val myProfile = VoiceProfileCalc.extract(mine, 16000)
        assertTrue(myProfile.frames > 0)
        assertTrue(VoiceSpeakerGate.allowsSamples(true, true, myProfile, sine(150.0, 0.6), 16000))
        // 피치·스펙트럼 밴드가 정반대인 프로필 → 유사도가 0.50 미만이라 차단
        val opposite = VoiceProfile(
            avgPitchHz = 380f, zcr = myProfile.zcr,
            bands = listOf(0f, 0f, 0f, 0f, 0f, 1f), rms = 1000f, frames = 20,
        )
        val sim = VoiceProfileCalc.similarity(VoiceProfileCalc.extract(sine(150.0, 0.6), 16000), opposite)
        assertTrue("정반대 프로필 유사도($sim) < 0.50", sim < VoiceSpeakerGate.FILTER_THRESHOLD)
        assertFalse(VoiceSpeakerGate.allowsSamples(true, true, opposite, sine(150.0, 0.6), 16000))
        // 필터 OFF / 프로필 없음 → 통과
        assertTrue(VoiceSpeakerGate.allowsSamples(false, true, opposite, sine(150.0, 0.6), 16000))
        assertTrue(VoiceSpeakerGate.allowsSamples(true, false, null, sine(150.0, 0.6), 16000))

        // 상태 문구
        assertEquals("내 목소리만 듣기", VoiceSpeakerGate.statusLabel(true, true))
        assertTrue(VoiceSpeakerGate.statusLabel(true, false).contains("미등록"))
        assertEquals("", VoiceSpeakerGate.statusLabel(false, true))

        // PCM 바이트(리틀엔디언) → ShortArray
        val shorts = VoiceSpeakerGate.pcmBytesToShorts(byteArrayOf(0x34, 0x12, 0xFF.toByte(), 0xFF.toByte(), 0x01))
        assertEquals(2, shorts.size)
        assertEquals(0x1234.toShort(), shorts[0])
        assertEquals((-1).toShort(), shorts[1])
    }

    @Test fun callAndVoiceInputApplySpeakerGate() {
        val main = uiSrc("MainActivity.kt")
        assertTrue(main.contains("private val speakerGate by lazy { SpeakerGate(this, app.voiceProfile, { app.settings.voiceOnlyFilterEnabled }) }"))
        assertTrue(main.contains("VoiceSpeakerGate.shouldFilter(app.settings.voiceOnlyFilterEnabled, app.voiceProfile.hasProfile())"))
        assertTrue(main.contains("speakerGate.awaitMyVoice()"))
        assertTrue(main.contains("VoiceSpeakerGate.Result.PASS"))
        assertTrue(main.contains("if (!speech.isListeningOrStarting) speech.start()"))
        assertTrue(main.contains("private fun cancelGate()"))
        // 통화 종료·음소거·듣기 중지에서 게이트 정리
        assertTrue(main.contains("cancelGate()"))

        val gate = voiceSrc("VoiceSpeakerGate.kt")
        assertTrue(gate.contains("class SpeakerGate("))
        assertTrue(gate.contains("AudioRecord("))
        assertTrue(gate.contains("AudioFormat.ENCODING_PCM_16BIT"))
        assertTrue(gate.contains("VoiceSpeakerGate.allowsSamples("))
        assertTrue(gate.contains("rec.release()"))

        // 설정 · 설정 UI
        val s = settingsSrc()
        assertTrue(s.contains("var voiceOnlyFilterEnabled: Boolean"))
        assertTrue(s.contains("p.getBoolean(\"voice_only_filter_enabled\", VOICE_ONLY_FILTER_DEFAULT)"))
        assertTrue(s.contains("const val VOICE_ONLY_FILTER_DEFAULT = true"))
        val o = otherSrc()
        assertTrue(o.contains("전화·음성메시지에 내 목소리만 듣기"))
        assertTrue(o.contains("s.voiceOnlyFilterEnabled = it"))
        assertTrue(o.contains("VoiceSpeakerGate.statusLabel(s.voiceOnlyFilterEnabled, voiceProfile != null)"))
        // 통화 화면 · 채팅 입력창 상태 표시 (1.0.106 채팅 입력창은 듣는 중 문구를 "듣고 있어"로 최소화)
        assertTrue(uiSrc("LiveCallScreen.kt").contains("VoiceSpeakerGate.statusLabel(app.settings.voiceOnlyFilterEnabled, voiceProfile != null)"))
        assertTrue(uiSrc("HomeScreen.kt").contains("listening -> \"듣고 있어\""))
    }

    // ─────────── ③ 구글 계정 전환 버그 수정 ───────────

    @Test fun googleLoginAlwaysShowsAccountPickerAfterLogout() {
        assertEquals(mapOf("prompt" to "select_account"), FirebaseSync.googleOAuthParams())
        assertEquals(emptyMap<String, String>(), FirebaseSync.googleOAuthParams(selectAccount = false))
        assertEquals("prompt", FirebaseSync.GOOGLE_PROMPT_PARAM)
        assertEquals("select_account", FirebaseSync.GOOGLE_SELECT_ACCOUNT)

        val sync = syncSrc()
        assertTrue(sync.contains("private fun googleProvider(selectAccount: Boolean = true): OAuthProvider"))
        assertTrue(sync.contains("googleOAuthParams(selectAccount).forEach { (k, v) -> builder.addCustomParameter(k, v) }"))
        assertTrue(sync.contains("const val GOOGLE_PROVIDER_ID = \"google.com\""))
        // 로그인은 계정 선택 화면을 강제하고(refresh 만 선택 화면 없이), 로그아웃 버튼은 syncing 중에도 활성
        assertTrue(sync.contains("auth.startActivityForSignInWithProvider(activity, googleProvider()).await()"))
        assertTrue(sync.contains("googleProvider(selectAccount = false)"))

        val cloud = uiSrc("CloudScreen.kt")
        val logoutIdx = cloud.indexOf("ClaudeButton(\"로그아웃\"")
        assertTrue(logoutIdx > 0)
        val logoutBlock = cloud.substring(logoutIdx, (logoutIdx + 700).coerceAtMost(cloud.length))
        assertFalse("로그아웃 버튼이 syncing 상태에 막히면 안 된다", logoutBlock.contains("enabled = !syncing"))
        assertTrue(logoutBlock.contains("app.sync.signOut()"))
    }

    // ─────────── ④ 이메일/비밀번호 회원가입 · 로그인 ───────────

    private class FirebaseAuthWeakPasswordException : RuntimeException("The given password is invalid")
    private class FirebaseAuthUserCollisionException : RuntimeException("The email address is already in use by another account.")
    private class FirebaseAuthInvalidCredentialsException : RuntimeException("The supplied auth credential is incorrect, malformed or has expired.")
    private class FirebaseAuthInvalidUserException : RuntimeException("There is no user record corresponding to this identifier.")
    private class FirebaseAuthOperationNotAllowed : RuntimeException("OPERATION_NOT_ALLOWED")

    @Test fun emailAuthValidationAndKoreanErrors() {
        // 이메일 형식
        assertEquals("이메일을 입력해 주세요", EmailAuthPolicy.validateEmail("   "))
        assertTrue(EmailAuthPolicy.validateEmail("not-an-email")!!.contains("형식"))
        assertTrue(EmailAuthPolicy.validateEmail("a@b")!!.contains("형식"))
        assertEquals(null, EmailAuthPolicy.validateEmail("leeseunghu2@gmail.com"))
        assertEquals(null, EmailAuthPolicy.validateEmail("  user.name+tag@school.kr  "))

        // 비밀번호 길이 (Firebase 최소 6자)
        assertEquals("비밀번호를 입력해 주세요", EmailAuthPolicy.validatePassword(""))
        assertTrue(EmailAuthPolicy.validatePassword("12345")!!.contains("6자"))
        assertEquals(null, EmailAuthPolicy.validatePassword("123456"))
        assertTrue(EmailAuthPolicy.validateLogin("bad", "123456")!!.contains("형식"))
        assertEquals(null, EmailAuthPolicy.validateLogin("me@example.com", "abcdef"))

        // 회원가입: 비밀번호 확인 일치 · 닉네임 길이
        assertTrue(EmailAuthPolicy.validateSignUp("me@example.com", "abcdef", "abcdeg")!!.contains("달라요"))
        assertEquals(null, EmailAuthPolicy.validateSignUp("me@example.com", "abcdef", "abcdef", "승후"))
        assertTrue(EmailAuthPolicy.validateSignUp("me@example.com", "abcdef", "abcdef", "가".repeat(41))!!.contains("닉네임"))

        // Firebase Auth 오류 → 한국어 안내
        assertTrue(EmailAuthPolicy.messageFor(FirebaseAuthWeakPasswordException()).contains("비밀번호가 너무 약해요"))
        assertTrue(EmailAuthPolicy.messageFor(FirebaseAuthUserCollisionException()).contains("이미 가입된 이메일"))
        assertTrue(EmailAuthPolicy.messageFor(FirebaseAuthInvalidCredentialsException()).contains("이메일 또는 비밀번호가 맞지 않아요"))
        assertTrue(EmailAuthPolicy.messageFor(FirebaseAuthInvalidUserException()).contains("가입되지 않은 이메일"))
        assertTrue(EmailAuthPolicy.messageFor(FirebaseAuthOperationNotAllowed()).contains("이메일 로그인이 아직 켜져 있지 않아요"))
        assertTrue(EmailAuthPolicy.messageFor(RuntimeException("network error occurred")).contains("네트워크"))
        assertTrue(EmailAuthPolicy.messageFor(RuntimeException("TOO_MANY_ATTEMPTS_TRY_LATER")).contains("시도가 너무 많아요"))
        assertTrue(EmailAuthPolicy.messageFor(RuntimeException("user-disabled")).contains("사용 중지"))
        assertTrue(EmailAuthPolicy.messageFor(null).isNotBlank())

        // FirebaseSync · CloudScreen 연결
        val sync = syncSrc()
        assertTrue(sync.contains("suspend fun signUpWithEmail(email: String, password: String, displayName: String = \"\"): AccountInfo"))
        assertTrue(sync.contains("auth.createUserWithEmailAndPassword(e, password).await()"))
        assertTrue(sync.contains("user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName(name).build()).await()"))
        assertTrue(sync.contains("suspend fun signInWithEmail(email: String, password: String): AccountInfo"))
        assertTrue(sync.contains("auth.signInWithEmailAndPassword(e, password).await()"))
        assertTrue(sync.contains("EmailAuthPolicy.messageFor(ex)"))

        val cloud = uiSrc("CloudScreen.kt")
        assertTrue(cloud.contains("EmailAuthPolicy.validateSignUp(email, password, passwordConfirm, nickname)"))
        assertTrue(cloud.contains("EmailAuthPolicy.validateLogin(email, password)"))
        assertTrue(cloud.contains("app.sync.signUpWithEmail(email, password, nickname)"))
        assertTrue(cloud.contains("app.sync.signInWithEmail(email, password)"))
        assertTrue(cloud.contains("회원가입"))
        assertTrue(cloud.contains("닉네임 · 이름 (선택)"))
        assertTrue(cloud.contains("Google로 로그인 (메일·드라이브 연동)"))
        assertTrue(cloud.contains("PasswordVisualTransformation()"))
    }

    // ─────────── ⑤ 얼굴·목소리 프로필 E2E 동기화 · 로그아웃 격리 · 기본 채팅만 ───────────

    @Test fun cloudExtrasSyncsFaceAndVoiceProfilesWithE2E() {
        val extras = CloudExtras(
            plugins = mapOf("github" to true),
            pluginsAt = 10L,
            vaultJson = "[]",
            vaultAt = 20L,
            historyJson = "[]",
            historyAt = 30L,
            memoryJson = "[]",
            memoryAt = 40L,
            memoryScope = "FULL",
            memoryScopeAt = 50L,
            faceProfileJson = "{\"samples\":[{\"patch\":[1,2,3]}],\"enrolledAt\":123}",
            faceProfileAt = 60L,
            voiceProfileJson = "{\"avgPitchHz\":135.5,\"zcr\":0.1,\"bands\":[0.2,0.2,0.2,0.2,0.1,0.1],\"rms\":900.0,\"frames\":30}",
            voiceProfileAt = 70L,
        )
        val back = CloudExtras.fromJson(extras.toJson())
        assertNotNull(back)
        assertEquals(extras, back)
        assertEquals(extras.faceProfileJson, back!!.faceProfileJson)
        assertEquals(extras.voiceProfileJson, back.voiceProfileJson)
        assertEquals(60L, back.faceProfileAt)
        assertEquals(70L, back.voiceProfileAt)

        // 예전(1.0.64 이전) 페이로드에는 없어도 기본값으로 읽힌다
        val legacy = CloudExtras.fromJson("""{"plugins":{},"pluginsAt":0,"vault":"[]","vaultAt":0,"history":"[]","historyAt":0}""")!!
        assertEquals("", legacy.faceProfileJson)
        assertEquals(0L, legacy.faceProfileAt)
        assertEquals("", legacy.voiceProfileJson)
        assertEquals(0L, legacy.voiceProfileAt)

        // E2E 암호화 페이로드에 얼굴·목소리 원문이 그대로 드러나지 않는다
        val enc = CloudCrypto.encryptForUid(extras.toJson(), "uid-face")
        assertFalse(enc.contains("avgPitchHz"))
        assertFalse(enc.contains("samples"))
        assertEquals(extras, CloudExtras.fromJson(CloudCrypto.decryptForUid(enc, "uid-face")))

        // LWW 병합: 더 최근에 바꾼 쪽이 이긴다
        val older = CloudExtras(faceProfileJson = "old", faceProfileAt = 10L, voiceProfileJson = "oldv", voiceProfileAt = 10L)
        val newer = CloudExtras(faceProfileJson = "new", faceProfileAt = 20L, voiceProfileJson = "newv", voiceProfileAt = 20L)
        assertEquals("new" to 20L, ExtrasSync.mergeProfile(older.faceProfileJson, older.faceProfileAt, newer.faceProfileJson, newer.faceProfileAt))
        assertEquals("newv" to 20L, ExtrasSync.mergeProfile(newer.voiceProfileJson, newer.voiceProfileAt, older.voiceProfileJson, older.voiceProfileAt))
        val merged = ExtrasSync.merge(older, newer)
        assertEquals("new", merged.faceProfileJson)
        assertEquals("newv", merged.voiceProfileJson)
        val mergedBack = ExtrasSync.merge(newer, older)
        assertEquals("new", mergedBack.faceProfileJson)
        assertEquals("newv", mergedBack.voiceProfileJson)

        // FirebaseSync · 저장소 연결
        val sync = syncSrc()
        assertTrue(sync.contains("faceProfileJson = app.faceProfile.exportJson()"))
        assertTrue(sync.contains("voiceProfileJson = app.voiceProfile.exportJson()"))
        assertTrue(sync.contains("app.faceProfile.applyJson(merged.faceProfileJson)"))
        assertTrue(sync.contains("app.voiceProfile.applyJson(merged.voiceProfileJson)"))
        assertTrue(sync.contains("fun onFaceProfileChanged()"))
        assertTrue(sync.contains("fun onVoiceProfileChanged()"))
        val face = src("src/main/java/com/nexus/agent/face/FaceProfileStore.kt")
        assertTrue(face.contains("fun exportJson(): String"))
        assertTrue(face.contains("fun applyJson(json: String?)"))
        val voice = voiceSrc("VoiceProfileStore.kt")
        assertTrue(voice.contains("fun exportJson(): String"))
        assertTrue(voice.contains("fun applyJson(json: String?)"))
        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("faceProfile.onChange = { sync.onFaceProfileChanged() }"))
        assertTrue(app.contains("voiceProfile.onChange = { sync.onVoiceProfileChanged() }"))
    }

    @Test fun allSettingsAreIncludedInAccountSnapshot() {
        val snap = SettingsSnapshot(
            agentName = "녹스",
            voiceFeedback = "progress",
            themeMode = "light",
            remoteBrowserUrl = "https://browser.example.com",
            notificationWatch = false,
            typecastVoiceId = "tc_voice",
            typecastVoiceName = "발키리",
            typecastModel = "ssfm-v31",
            typecastEmotion = "happy",
            codingMode = true,
            deepThink = true,
            writingMode = true,
            searchMode = "deep",
            imageMode = true,
            learningMode = true,
            videoMode = false,
            videoAspect = "9:16",
            videoSeconds = 8,
            promptAssistEnabled = false,
            imageModel = "gemini-2.5-flash-image",
            imageEngine = "cloudflare",
            systemTtsVoice = "male_tone",
            biometricLock = true,
            customFaceLockEnabled = true,
            faceSensitivity = "loose",
            offlineNeuralTts = true,
            offlineSpeakerId = 7,
            alwaysOnVoice = true,
            wakeDbThreshold = 61,
            wakeWordEnabled = true,
            wakeWord = "자비스",
            voiceOnlyFilterEnabled = false,
            freeTeamRolesJson = "[{\"name\":\"역할\"}]",
            keys = mapOf("key_gemini" to "secret-gemini", "key_groq" to "secret-groq"),
        )
        val json = snap.settingsJson()
        val back = SettingsSnapshot.fromSettingsJson(json, snap.keys)!!
        assertEquals(snap.sanitized(), back)
        assertEquals("https://browser.example.com", back.remoteBrowserUrl)
        assertFalse(back.notificationWatch)
        assertEquals("ssfm-v31", back.typecastModel)
        assertEquals("happy", back.typecastEmotion)
        assertTrue(back.codingMode && back.deepThink && back.writingMode)
        assertEquals("deep", back.searchMode)
        assertTrue(back.imageMode && back.learningMode && !back.videoMode)
        assertEquals("9:16", back.videoAspect)
        assertEquals(8, back.videoSeconds)
        assertFalse(back.promptAssistEnabled)
        assertEquals("cloudflare", back.imageEngine)
        assertEquals("male_tone", back.systemTtsVoice)
        assertTrue(back.biometricLock && back.customFaceLockEnabled)
        assertEquals("loose", back.faceSensitivity)
        assertTrue(back.offlineNeuralTts)
        assertEquals(7, back.offlineSpeakerId)
        assertTrue(back.alwaysOnVoice)
        assertEquals(61, back.wakeDbThreshold)
        assertTrue(back.wakeWordEnabled)
        assertEquals("자비스", back.wakeWord)
        assertFalse(back.voiceOnlyFilterEnabled)
        assertEquals("[{\"name\":\"역할\"}]", back.freeTeamRolesJson)
        assertEquals(snap.keys, back.keys)

        // 예전 스냅샷(새 필드 없음)도 기본값으로 안전하게 읽힌다
        val old = SettingsSnapshot.fromSettingsJson("""{"agentName":"NOX","routingMode":"auto"}""", emptyMap())!!
        assertTrue(old.voiceOnlyFilterEnabled)
        assertEquals("녹스", old.wakeWord)
        assertFalse(old.customFaceLockEnabled)

        // Settings.snapshot/applySnapshot 이 모든 필드를 싣고 복원하는지 소스 확인
        val s = settingsSrc()
        assertTrue(s.contains("voiceOnlyFilterEnabled = voiceOnlyFilterEnabled"))
        assertTrue(s.contains("customFaceLockEnabled = customFaceLockEnabled"))
        assertTrue(s.contains("wakeWordEnabled = wakeWordEnabled"))
        assertTrue(s.contains("e.putBoolean(\"voice_only_filter_enabled\", c.voiceOnlyFilterEnabled)"))
        assertTrue(s.contains("e.putBoolean(\"custom_face_lock\", c.customFaceLockEnabled)"))
        assertTrue(s.contains("e.putString(\"wake_word\", cleanWakeWord(c.wakeWord))"))
    }

    @Test fun logoutClearsAccountDataAndRestrictsToBasicChat() {
        // 로그아웃 상태 정책: 기본 채팅만 허용
        val loggedOut: AccountInfo? = null
        val loggedIn = AccountInfo("uid-1", "me@example.com", "나")
        assertTrue(AccountAccess.isLoggedOutRestricted(loggedOut))
        assertFalse(AccountAccess.isLoggedOutRestricted(loggedIn))
        assertTrue(AccountAccess.canUse(AccountAccess.BASIC_CHAT, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.API_KEYS, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.VAULT, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.PLUGINS, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.REMOTE, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.FACE, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.VOICE, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.MODELS, loggedOut))
        assertFalse(AccountAccess.canUse(AccountAccess.MEMORY, loggedOut))
        assertTrue(AccountAccess.canUse(AccountAccess.API_KEYS, loggedIn))
        assertTrue(AccountAccess.canUse(AccountAccess.FACE, loggedIn))
        assertTrue(AccountAccess.canUse(AccountAccess.VAULT, loggedIn))
        assertTrue(AccountAccess.LOGIN_REQUIRED_MESSAGE.contains("계정별"))
        assertTrue(AccountAccess.featureLabel(AccountAccess.API_KEYS).contains("API 키"))

        // 1.0.113 — signOut 은 로컬을 지우기 전에 클라우드로 백업하고 로컬 데이터를 보존한다 (API 키 증발 방지)
        val sync = syncSrc()
        val signOutIdx = sync.indexOf("suspend fun signOut()")
        val purgeIdx = sync.indexOf("private fun purgeLocalAccountData()")
        assertTrue(signOutIdx > 0 && purgeIdx > signOutIdx)
        val signOutBlock = sync.substring(signOutIdx, purgeIdx)
        assertTrue(signOutBlock.contains("pushSettings(localSnapshot())"))
        assertFalse(signOutBlock.contains("purgeLocalAccountData()"))
        val purgeBlock = sync.substring(purgeIdx, (purgeIdx + 1200).coerceAtMost(sync.length))
        for (call in listOf(
            "app.secure.clearAll()", "app.settings.resetToDefaults()", "app.sessionStore.clear()",
            "app.memory.clear()", "app.voiceProfile.clear()", "app.faceProfile.clear()",
            "app.plugins.clearForLogout()", "app.vault.clear()", "app.agent.clearChat()",
        )) {
            assertTrue("로그아웃 정리에서 $call 를 호출해야 한다", purgeBlock.contains(call))
        }
        // 각 저장소의 초기화 API
        assertTrue(dataSrc("SecureStore.kt").contains("fun clearAll()"))
        assertTrue(dataSrc("Plugins.kt").contains("fun clearForLogout()"))
        assertTrue(settingsSrc().contains("fun resetToDefaults()"))
        val resetIdx = settingsSrc().indexOf("fun resetToDefaults()")
        val resetBlock = settingsSrc().substring(resetIdx, (resetIdx + 700).coerceAtMost(settingsSrc().length))
        assertTrue(resetBlock.contains("p.edit().clear().apply()"))
        assertTrue(resetBlock.contains("device_name"))

        // 로그아웃 상태 UI 잠금: 계정 귀속 화면은 로그인 안내로, 설정 허브 카드도 숨김
        val main = uiSrc("MainActivity.kt")
        assertTrue(main.contains("LoginRequiredScreen(activity, AccountAccess.API_KEYS, go) { ModelsScreen(activity) }"))
        assertTrue(main.contains("LoginRequiredScreen(activity, AccountAccess.VOICE, go) { SettingsScreen(activity, go) }"))
        assertTrue(main.contains("LoginRequiredScreen(activity, AccountAccess.FACE, go) { FaceEnrollScreen(activity, go) }"))
        assertTrue(main.contains("LoginRequiredScreen(activity, AccountAccess.PLUGINS, go) { PluginsScreen(activity, go) }"))
        assertTrue(main.contains("LoginRequiredScreen(activity, AccountAccess.MEMORY, go) { MemoryScreen(activity) }"))
        val gate = uiSrc("AccountGate.kt")
        assertTrue(gate.contains("fun LoginRequiredScreen("))
        assertTrue(gate.contains("fun LoginRequiredCard("))
        assertTrue(gate.contains("AccountAccess.LOGIN_REQUIRED_MESSAGE"))
        assertTrue(gate.contains("go(Screen.CLOUD)"))
        val hub = uiSrc("SettingsHub.kt")
        assertTrue(hub.contains("LoginRequiredCard(activity, go)"))
        assertTrue(hub.contains("if (account != null) {"))
        // 로그아웃 상태 도구 차단: 에이전트 플러그인
        val engine = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(engine.contains("if (app.sync.account.value == null) return emptyList()"))
        assertTrue(engine.contains("if (app.sync.account.value == null) return \"\""))
    }

    // ─────────── ⑥ 버전 65 ───────────

    @Test fun versionBumpedTo165() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=121"))
        assertTrue(props.contains("versionName=1.0.121"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.65"))
        assertTrue(readme.contains("## NOX 1.0.64"))
    }

    private fun sine(freqHz: Double, seconds: Double, amp: Double = 9000.0): ShortArray {
        val sr = 16000
        val n = (sr * seconds).toInt()
        return ShortArray(n) { i -> (sin(2.0 * PI * freqHz * i / sr) * amp).roundToInt().toShort() }
    }
}
