package com.nexus.agent

import com.nexus.agent.data.CloudCrypto
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.CrashLog
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.PluginVerifier
import com.nexus.agent.voice.WakeGate
import com.nexus.agent.voice.WakeWordMatcher
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.56 —
 * ① 호출어 매칭(WakeWordMatcher): 기본 "녹스" 변형(헤이 녹스 · 오케이 녹스 · 녹스야 · hey nox · 록스/노스/넥서스) ·
 *    문장 맨 앞에서만 매칭 · 사용자 지정 호출어(헤이 {word} · {word}야 · {word}) · 오탐 방지
 * ② 호출어 제거(stripWakeWord): "헤이 녹스 오늘 날씨 어때" → "오늘 날씨 어때" · 띄어 쓴 "야구" 보존 · 호출어만 부르면 ""
 * ③ 설정(Settings.wakeWordEnabled/wakeWord) 기본값·정리 · 설정 UI 토글/입력 필드/저장
 * ④ 상시 대기 서비스: 화자 통과 → releaseRecorder → 메인 스레드 1회 SpeechRecognizer(부분 결과·타임아웃·destroy)
 *    → 호출어면 wakeApp(initialQuery) / 아니면 조용히 복귀 · 알림 문구에 호출어 반영
 * ⑤ MainActivity: EXTRA_INITIAL_QUERY 있으면 바로 submit(query), 없으면 음성 듣기
 * ⑥ 버전 56
 */
class Version156Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun serviceSrc() = src("src/main/java/com/nexus/agent/voice/AlwaysOnVoiceService.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")

    // ─────────── ① 호출어 매칭 ───────────

    @Test fun defaultWakeWordMatchesCommonCalls() {
        for (t in listOf(
            "녹스", "녹스야", "녹스아", "녹스!", "녹쓰", "록스", "노스", "넥서스",
            "헤이 녹스", "헤이 녹스야", "오케이 녹스", "야 녹스", "하이 녹스",
            "hey nox", "Hey Nox!", "ok nox", "okay nox", "nox", "NOX",
            "헤이 녹스 오늘 날씨 어때", "녹스야 유튜브 틀어줘", "녹스 유튜브 틀어줘",
        )) {
            assertTrue("호출어로 매칭돼야 함: $t", WakeWordMatcher.matches(t))
            assertTrue("기본값 명시 매칭: $t", WakeWordMatcher.matches(t, "녹스"))
        }
    }

    @Test fun defaultWakeWordDoesNotFalseTriggerOnOrdinarySpeech() {
        for (t in listOf(
            "오늘 날씨 어때", "유튜브 틀어줘", "안녕", "뭐 해", "밥 먹었어",
            "오늘 녹스 어때", "그거 녹스야?", "저기 녹스가 있어", "노스페이스 어때",
            "", "   ", "ㅋㅋㅋㅋ",
        )) {
            assertFalse("호출어가 아니어야 함: $t", WakeWordMatcher.matches(t))
        }
    }

    @Test fun customWakeWordMatchesFlexibleForms() {
        for (t in listOf(
            "자비스", "자비스야", "자비스아", "헤이 자비스", "헤이 자비스야", "hey 자비스",
            "okay 자비스", "자비스 오늘 날씨 어때", "헤이 자비스 오늘 날씨 어때",
        )) {
            assertTrue("사용자 호출어로 매칭돼야 함: $t", WakeWordMatcher.matches(t, "자비스"))
        }
        // 기본 호출어는 사용자 지정 호출어일 때 매칭되지 않는다
        assertFalse(WakeWordMatcher.matches("헤이 녹스", "자비스"))
        assertFalse(WakeWordMatcher.matches("녹스야", "자비스"))
        assertFalse(WakeWordMatcher.matches("오늘 날씨 어때", "자비스"))
        // 비어 있는 호출어 설정은 기본 "녹스"로 돌아간다
        assertEquals("녹스", WakeWordMatcher.effectiveWakeWord(""))
        assertEquals("녹스", WakeWordMatcher.effectiveWakeWord("   "))
        assertEquals("녹스", WakeWordMatcher.effectiveWakeWord(null))
        assertTrue(WakeWordMatcher.matches("헤이 녹스", ""))
        // 대소문자·공백·문장부호 정규화
        assertEquals("heynox", WakeWordMatcher.normalize("Hey, Nox!"))
        assertEquals("녹스야", WakeWordMatcher.normalize(" 녹스 야 "))
    }

    // ─────────── ② 호출어 제거 ───────────

    @Test fun stripWakeWordExtractsCommandAfterWakeWord() {
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("헤이 녹스 오늘 날씨 어때"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("오케이 녹스 오늘 날씨 어때"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("녹스야 오늘 날씨 어때"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("녹스 오늘 날씨 어때"))
        assertEquals("유튜브 틀어줘", WakeWordMatcher.stripWakeWord("헤이 녹스, 유튜브 틀어줘"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("녹스! 오늘 날씨 어때"))
        assertEquals("what's the weather", WakeWordMatcher.stripWakeWord("hey nox what's the weather"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("헤이 자비스 오늘 날씨 어때", "자비스"))
        // 띄어 쓴 명령 첫 글자(야구)는 호칭 조사로 먹지 않는다
        assertEquals("야구 보여줘", WakeWordMatcher.stripWakeWord("녹스 야구 보여줘"))
        // 호출어만 불렀으면 빈 문자열 (앱은 깨어나서 음성 듣기를 시작)
        assertEquals("", WakeWordMatcher.stripWakeWord("녹스"))
        assertEquals("", WakeWordMatcher.stripWakeWord("헤이 녹스"))
        assertEquals("", WakeWordMatcher.stripWakeWord("녹스야"))
        assertEquals("", WakeWordMatcher.stripWakeWord("오케이 녹스!"))
        // 호출어가 없으면 원문을 그대로 돌려준다
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("오늘 날씨 어때"))
    }

    // ─────────── ③ 설정 · 설정 UI ───────────

    @Test fun wakeWordSettingsDefaultsAndUi() {
        val s = settingsSrc()
        assertTrue(s.contains("var wakeWordEnabled: Boolean"))
        assertTrue(s.contains("p.getBoolean(\"wake_word_enabled\", WAKE_WORD_ENABLED_DEFAULT)"))
        assertTrue(s.contains("const val WAKE_WORD_ENABLED_DEFAULT = true"))
        assertTrue(s.contains("var wakeWord: String"))
        assertTrue(s.contains("const val WAKE_WORD_DEFAULT = \"녹스\""))
        assertTrue(s.contains("fun cleanWakeWord(v: String?): String"))
        assertTrue(s.contains("?: WAKE_WORD_DEFAULT"))
        // 기본값이 비면 "녹스" 유지
        assertEquals("녹스", com.nexus.agent.data.Settings.cleanWakeWord(""))
        assertEquals("녹스", com.nexus.agent.data.Settings.cleanWakeWord(null))
        assertEquals("자비스", com.nexus.agent.data.Settings.cleanWakeWord("  자비스  "))

        val o = otherSrc()
        assertTrue(o.contains("var wakeWordEnabledDraft by remember { mutableStateOf(s.wakeWordEnabled) }"))
        assertTrue(o.contains("var wakeWordDraft by remember { mutableStateOf(s.wakeWord) }"))
        assertTrue(o.contains("ToggleRow(\"호출어로 깨우기\""))
        assertTrue(o.contains("OutlinedTextField("))
        assertTrue(o.contains("label = { Text(\"호출어 (기본 ") && o.contains("WAKE_WORD_DEFAULT"))
        assertTrue(o.contains("처럼 부르면 깨어나요"))
        assertTrue(o.contains("s.wakeWordEnabled = wakeWordEnabledDraft"))
        assertTrue(o.contains("s.wakeWord = wakeWordDraft"))
        assertTrue(o.contains("AlwaysOnVoiceService.sync(activity)"))
    }

    // ─────────── ④ 상시 대기 서비스 ───────────

    @Test fun serviceChecksWakeWordWithSingleSpeechRecognizer() {
        val svc = serviceSrc()
        // 기존 1단계 절전 루프 · 화자 확인 유지
        assertTrue(svc.contains("WakeGate.dbOf(poll, 0, n)"))
        assertTrue(svc.contains("WakeGate.speakerMatches(similarity, hasProfile = profile != null)"))
        // 화자 통과 후 호출어 확인
        assertTrue(svc.contains("if (settings.wakeWordEnabled)"))
        assertTrue(svc.contains("releaseRecorder()"))
        assertTrue(svc.contains("listenForWakeWord(settings.wakeWord)"))
        assertTrue(svc.contains("wakeApp(check.query)"))
        assertTrue(svc.contains("wakeApp(\"\")"))
        // 메인 스레드 1회 SpeechRecognizer · 부분 결과 즉시 반응 · 타임아웃 · 정리
        assertTrue(svc.contains("withContext(Dispatchers.Main)"))
        assertTrue(svc.contains("SpeechRecognizer.createSpeechRecognizer"))
        assertTrue(svc.contains("RecognizerIntent.EXTRA_PARTIAL_RESULTS, true"))
        assertTrue(svc.contains("override fun onPartialResults"))
        assertTrue(svc.contains("WakeWordMatcher.matches(text, word)"))
        assertTrue(svc.contains("WakeWordMatcher.stripWakeWord(text, word)"))
        assertTrue(svc.contains("WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS"))
        assertTrue(svc.contains("mainHandler.postDelayed(timeout, WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS)"))
        assertTrue(svc.contains("current.destroy()"))
        assertTrue(svc.contains("override fun onError(error: Int)"))
        assertTrue(svc.contains("cont.invokeOnCancellation"))
        // 호출어가 아니면 깨우지 않고 조용히 복귀
        assertTrue(svc.contains("WakeGate.NON_WAKE_COOLDOWN_MS"))
        assertFalse(svc.contains("else wakeApp()"))
        // 초기 명령 전달 extra
        assertTrue(svc.contains("const val EXTRA_INITIAL_QUERY"))
        assertTrue(svc.contains("putExtra(EXTRA_INITIAL_QUERY, initialQuery)"))
        // 알림 문구에 호출어 반영
        assertTrue(svc.contains("WakeGate.notificationText("))
        assertTrue(svc.contains("runningInstance?.refreshNotification()"))
        assertTrue(WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS in 3_500L..5_000L)
        assertTrue(WakeGate.notificationText(52, true, "녹스").contains("호출어 '녹스' 부르면"))
        assertTrue(WakeGate.notificationText(52, true, "").contains("호출어 '녹스' 부르면"))
        assertTrue(WakeGate.notificationText(60, true, "자비스").contains("호출어 '자비스' 부르면"))
        assertTrue(WakeGate.notificationText(52, true, "녹스").contains("52dB"))
        assertTrue(WakeGate.notificationText(52, false, "녹스").contains("dB 이상 말하면"))
    }

    // ─────────── ④-2 화면 밖 · 잠금 화면 호출 ───────────

    @Test fun wakeFromOutsideLockedScreenPermissionsAndFallback() {
        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertTrue(manifest.contains("android.permission.USE_FULL_SCREEN_INTENT"))
        assertTrue(manifest.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))

        val svc = serviceSrc()
        // 화면이 꺼져도 감시 루프 생존 (부분 wake lock 획득/해제)
        assertTrue(svc.contains("PowerManager.PARTIAL_WAKE_LOCK"))
        assertTrue(svc.contains("acquirePartialWakeLock()"))
        assertTrue(svc.contains("releasePartialWakeLock()"))
        assertTrue(svc.contains("lock.acquire(AlwaysOnKeep.WAKE_LOCK_TIMEOUT_MS)"))
        assertTrue(svc.contains("it.release()"))
        // 화면 꺼짐/잠금이면 잠깐 화면을 밝힌다
        assertTrue(svc.contains("PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP"))
        assertTrue(svc.contains("lock.acquire(ms)"))
        assertTrue(svc.contains("wakeScreenUpTo()"))
        // 앱이 앞에 있거나 오버레이 권한이 있으면 즉시 액티비티를 올린다
        assertTrue(svc.contains("android.provider.Settings.canDrawOverlays(this)"))
        assertTrue(svc.contains("NexusApp.isAppInForeground"))
        assertTrue(svc.contains("runCatching { startActivity(intent) }.isSuccess"))
        // 권한 없이 백그라운드면: 명령이 있을 때 백그라운드에서 agent 로 바로 답하거나
        // 고우선순위 전체 화면 인텐트 알림으로 연다
        // 1.0.71 — MainActivity 전체 화면 대신 서비스 내부 연속 음성통화 + 플로팅 패널
        assertTrue(svc.contains("startVoiceCallOnMain(initialQuery)"))
        assertTrue(svc.contains("floatingPanelIntent(initialQuery)"))
        assertTrue(svc.contains("Intent(this, FloatingVoiceActivity::class.java)"))
        assertTrue(svc.contains("showWakeNotification(initialQuery)"))
        assertTrue(svc.contains("NotificationManager.IMPORTANCE_HIGH"))
        assertTrue(svc.contains(".setFullScreenIntent(pi, true)"))
        assertTrue(svc.contains("const val WAKE_NOTIF_ID"))
        assertTrue(svc.contains("const val SCREEN_WAKE_MS = 5_000L"))
        assertTrue(svc.contains("const val WAKE_FALLBACK_DELAY_MS"))

        // MainActivity: 잠금화면 위 표시 + 화면 켜짐
        val m = mainSrc()
        assertTrue(m.contains("if (intent?.action == AlwaysOnVoiceService.ACTION_WAKE) showOnLockScreen()"))
        assertTrue(m.contains("private fun showOnLockScreen()"))
        assertTrue(m.contains("setShowWhenLocked(true)"))
        assertTrue(m.contains("setTurnScreenOn(true)"))
        assertTrue(m.contains("FLAG_SHOW_WHEN_LOCKED"))
        assertTrue(m.contains("FLAG_TURN_SCREEN_ON"))
        assertTrue(m.contains("showOnLockScreen()"))
        assertTrue(m.contains("@Volatile var lastWakeHandledAt: Long = 0L"))

        // 설정 UI: 화면 밖 호출 허용 버튼 · 배터리 최적화 끄기 버튼
        val o = otherSrc()
        assertTrue(o.contains("Settings.canDrawOverlays(activity)"))
        assertTrue(o.contains("ACTION_MANAGE_OVERLAY_PERMISSION"))
        assertTrue(o.contains("package:\${activity.packageName}"))
        assertTrue(o.contains("화면 밖 호출 허용 (다른 앱 위에 표시)"))
        assertTrue(o.contains("화면 밖 호출 가능"))
        assertTrue(o.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertTrue(o.contains("배터리 최적화 끄기 (화면 꺼져도 유지)"))
        assertTrue(o.contains("isIgnoringBatteryOptimizations"))
    }

    // ─────────── ⑤ MainActivity 깨우기 인텐트 ───────────

    @Test fun mainActivitySendsInitialQueryOrStartsListening() {
        val m = mainSrc()
        assertTrue(m.contains("private var pendingVoiceQuery = \"\""))
        assertTrue(m.contains("intent.getStringExtra(AlwaysOnVoiceService.EXTRA_INITIAL_QUERY)"))
        assertTrue(m.contains("intent.removeExtra(AlwaysOnVoiceService.EXTRA_INITIAL_QUERY)"))
        assertTrue(m.contains("if (query.isNotBlank()) {"))
        assertTrue(m.contains("app.agent.submit(query)"))
        assertTrue(m.contains("startListening()"))
        assertTrue(m.contains("!app.agent.state.value.running"))
    }

    // ─────────── ⑥-2 앱을 꺼도 상시 대기 유지 ───────────

    @Test fun appSwipeAwayKeepsAlwaysOnService() {
        val manifest = src("src/main/AndroidManifest.xml")
        val svcBlock = manifest.substringAfter("AlwaysOnVoiceService", "")
        assertTrue("stopWithTask=false", svcBlock.take(200).contains("android:stopWithTask=\"false\""))
        val svc = serviceSrc()
        assertTrue(svc.contains("return START_STICKY"))
        assertTrue(svc.contains("override fun onTaskRemoved(rootIntent: Intent?)"))
        assertTrue(svc.contains("startService(Intent(this, AlwaysOnVoiceService::class.java))"))
        assertTrue(svc.contains("AlwaysOnKeep.shouldKeepAfterTaskRemoved(settings.alwaysOnVoice, settings.floatingCallButton, micGranted(this))"))
    }

    // ─────────── ⑥-3 보안: 평문 차단 · E2E 암호화 · 크래시 로그 마스킹 ───────────

    @Test fun securityCleartextBlockedAndE2eCryptoWorks() {
        val manifest = src("src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        val nsc = src("src/main/res/xml/network_security_config.xml")
        assertTrue(nsc.contains("cleartextTrafficPermitted=\"false\""))
        assertTrue(nsc.contains("127.0.0.1"))
        assertTrue(nsc.contains("localhost"))

        // AES-256-GCM 왕복 · 다른 uid 실패 · 변조 실패 · 평문 미노출
        val plain = "{\"keys\":{\"key_openai\":\"sk-test-secret-1234567890\"},\"settings\":{\"a\":1}}"
        val enc = CloudCrypto.encryptForUid(plain, "uid-A")
        assertTrue(CloudCrypto.isEncrypted(enc))
        assertTrue(enc.startsWith(CloudCrypto.PREFIX))
        assertFalse("암호문에 평문 노출 금지", enc.contains("sk-test"))
        assertFalse(enc.contains("key_openai"))
        assertEquals(plain, CloudCrypto.decryptForUid(enc, "uid-A"))
        // 같은 uid 는 다른 기기에서도 같은 키로 복호화된다
        assertEquals(plain, CloudCrypto.decrypt(enc, CloudCrypto.deriveKey("uid-A")))
        // 다른 계정(uid)으로는 열 수 없다
        assertEquals(null, CloudCrypto.decryptForUid(enc, "uid-B"))
        // 변조된 암호문은 null
        val tampered = enc.dropLast(4) + "AAAA"
        assertEquals(null, CloudCrypto.decryptForUid(tampered, "uid-A"))
        assertEquals(null, CloudCrypto.decryptForUid(null, "uid-A"))
        // 매번 다른 IV 로 암호화
        val enc2 = CloudCrypto.encryptForUid(plain, "uid-A")
        assertFalse(enc == enc2)
        assertEquals(plain, CloudCrypto.decryptForUid(enc2, "uid-A"))

        // FirebaseSync 는 enc_payload/enc_extras 로 올리고 복호화하며, 기존 평문 문서도 읽는다
        val sync = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
        assertTrue(sync.contains("CloudCrypto.encryptForUid"))
        assertTrue(sync.contains("\"enc_payload\" to encPayload"))
        assertTrue(sync.contains("\"enc_extras\" to encExtras"))
        assertTrue(sync.contains("CloudCrypto.decryptForUid(enc, uid)"))
        assertTrue(sync.contains("doc.getString(\"settings\")"))
        assertFalse("API 키 평문 업로드 금지", sync.contains("\"keys\" to snap.keys"))

        // CrashLog 마스킹
        val leaked = "key sk-abcdefghijklmnop1234 google AIzaSyABCDEFGHIJKLMNOPQRSTUVWXYZ12345 gh ghp_ABCDEFGHIJKLMNOPQRSTUVWX Bearer eyJhbGciOiJIUzI1NiJ9.payload"
        val masked = CrashLog.maskSecrets(leaked)
        assertFalse(masked.contains("sk-abcdefghijklmnop"))
        assertFalse(masked.contains("AIzaSyABCDEFGHIJKLMNOPQRSTUVWXYZ"))
        assertFalse(masked.contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX"))
        assertFalse(masked.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(masked.contains("MASKED"))
        assertEquals("평범한 로그 문장입니다", CrashLog.maskSecrets("평범한 로그 문장입니다"))
        val formatted = CrashLog.format("test", RuntimeException("auth failed ghp_ABCDEFGHIJKLMNOPQRSTUVWX end"))
        assertFalse(formatted.contains("ghp_ABCDEFGHIJKLMNOPQRSTUVWX"))
    }

    // ─────────── ⑥-4 같은 계정 전체 동기화 (플러그인 · 금고 · 대화 기록) ───────────

    @Test fun extrasSyncMergesPluginsVaultHistoryAndEncrypts() {
        // CloudExtras JSON 왕복
        val e = CloudExtras(
            plugins = mapOf("github" to true, "notion" to false),
            pluginsAt = 100L,
            vaultJson = "[{\"site\":\"naver\",\"username\":\"u\",\"password\":\"p\"}]",
            vaultAt = 200L,
            historyJson = "[{\"id\":1,\"title\":\"A\",\"messages\":[],\"createdAt\":10,\"updatedAt\":20}]",
            historyAt = 300L,
        )
        val back = CloudExtras.fromJson(e.toJson())!!
        assertEquals(e, back)
        // 암호화해도 평문이 그대로 보이지 않는다
        val encExtras = CloudCrypto.encryptForUid(e.toJson(), "uid-extras")
        assertFalse(encExtras.contains("naver"))
        assertEquals(e, CloudExtras.fromJson(CloudCrypto.decryptForUid(encExtras, "uid-extras")))

        // 플러그인 상태: 더 최근에 바꾼 쪽이 통째로 이긴다
        val localPlugins = mapOf("github" to false, "canva" to true)
        val cloudPlugins = mapOf("github" to true, "notion" to true)
        assertEquals(cloudPlugins, ExtrasSync.mergePlugins(localPlugins, 10L, cloudPlugins, 20L))
        assertEquals(localPlugins, ExtrasSync.mergePlugins(localPlugins, 30L, cloudPlugins, 20L))
        // 금고: 최신 시각 쪽
        assertEquals("[cloud]" to 20L, ExtrasSync.mergeVault("[local]", 10L, "[cloud]", 20L))
        assertEquals("[local]" to 30L, ExtrasSync.mergeVault("[local]", 30L, "[cloud]", 20L))
        // 대화방: id 별 updatedAt 최신 + 합집합 · 최신순 · 한도
        val localHist = "[{\"id\":1,\"title\":\"old\",\"updatedAt\":10},{\"id\":2,\"title\":\"only-local\",\"updatedAt\":50}]"
        val cloudHist = "[{\"id\":1,\"title\":\"new\",\"updatedAt\":30},{\"id\":3,\"title\":\"only-cloud\",\"updatedAt\":40}]"
        val mergedHist = org.json.JSONArray(ExtrasSync.mergeHistory(localHist, cloudHist))
        assertEquals(3, mergedHist.length())
        assertEquals(2L, mergedHist.getJSONObject(0).getLong("id"))
        assertEquals(3L, mergedHist.getJSONObject(1).getLong("id"))
        assertEquals("new", mergedHist.getJSONObject(2).getString("title"))
        assertEquals(1, org.json.JSONArray(ExtrasSync.mergeHistory(localHist, cloudHist, maxSessions = 1)).length())

        // 동기화 훅 연결
        val plugins = src("src/main/java/com/nexus/agent/data/Plugins.kt")
        assertTrue(plugins.contains("var onChange: (() -> Unit)? = null"))
        assertTrue(plugins.contains("fun applyStates(map: Map<String, Boolean>)"))
        assertTrue(plugins.contains("onChange?.invoke()"))
        val vault = src("src/main/java/com/nexus/agent/data/VaultStore.kt")
        assertTrue(vault.contains("onChange?.invoke()"))
        assertTrue(vault.contains("fun applyJson(json: String?)"))
        assertTrue(vault.contains("fun exportJson(): String"))
        val hist = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
        assertTrue(hist.contains("var onChange: (() -> Unit)? = null"))
        assertTrue(hist.contains("fun mergeFromCloud(cloudJson: String): Boolean"))
        assertTrue(hist.contains("fun exportJson(): String"))
        assertTrue(hist.contains("if (!suppressOnChange) onChange?.invoke()"))
        val appSrc = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(appSrc.contains("plugins.onChange = { sync.onPluginsChanged() }"))
        assertTrue(appSrc.contains("vault.onChange = { sync.onVaultChanged() }"))
        assertTrue(appSrc.contains("sessionStore.onChange = { sync.onHistoryChanged() }"))
        val sync = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
        assertTrue(sync.contains("fun onPluginsChanged()"))
        assertTrue(sync.contains("fun onVaultChanged()"))
        assertTrue(sync.contains("fun onHistoryChanged()"))
        assertTrue(sync.contains("app.plugins.applyStates(merged.plugins)"))
        assertTrue(sync.contains("app.vault.applyJson(merged.vaultJson)"))
        assertTrue(sync.contains("app.sessionStore.mergeFromCloud(merged.historyJson)"))
        assertTrue(sync.contains("ExtrasSync.merge(local, cloud)"))
    }

    // ─────────── ⑥-5 플러그인 연동 수리 (인앱 WebView 로그인 · 토큰 연결 확인) ───────────

    @Test fun pluginsInAppLoginAndTokenCheck() {
        val screen = src("src/main/java/com/nexus/agent/ui/PluginsScreen.kt")
        assertTrue(screen.contains("webLoginOpen = true"))
        assertTrue(screen.contains("AlertDialog("))
        assertTrue(screen.contains("AndroidView("))
        assertTrue(screen.contains("WebView(ctx)"))
        assertTrue(screen.contains("CookieManager.getInstance()"))
        assertTrue(screen.contains("setAcceptThirdPartyCookies"))
        assertTrue(screen.contains("loadUrl(def.url"))
        assertTrue(screen.contains("app.plugins.setWebLinked(def.id, true)"))
        assertTrue(screen.contains("PluginVerifier.verify(app.http, def.id, kn, token)"))
        assertTrue(screen.contains("\"연결 테스트\""))
        assertTrue(screen.contains("\"웹 로그인 연동됨\""))
        assertTrue(screen.contains("\"Google 재연결 필요\""))
        assertTrue(screen.contains("\"연결 확인됨\""))
        assertTrue(screen.contains("\"연결 실패\""))
        val plugins = src("src/main/java/com/nexus/agent/data/Plugins.kt")
        assertTrue(plugins.contains("fun isWebLinked(id: String): Boolean"))
        assertTrue(plugins.contains("fun setWebLinked(id: String, on: Boolean)"))
        assertTrue(plugins.contains("val linked: kotlinx.coroutines.flow.StateFlow<Set<String>>"))

        // 토큰 형식 검사
        assertEquals(null, PluginVerifier.formatCheck("key_github", "ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ"))
        assertEquals(null, PluginVerifier.formatCheck("key_github", "github_pat_1234567890_abcdefghij"))
        assertTrue(PluginVerifier.formatCheck("key_github", "wrong") != null)
        assertEquals(null, PluginVerifier.formatCheck("key_slack", "xoxb-1234567890-abcdef"))
        assertTrue(PluginVerifier.formatCheck("key_slack", "bad") != null)
        assertEquals(null, PluginVerifier.formatCheck("key_notion", "ntn_1234567890abcdef"))
        assertTrue(PluginVerifier.formatCheck("key_notion", "bad") != null)
        assertEquals(null, PluginVerifier.formatCheck("key_webhook", "https://example.com/hook"))
        assertTrue(PluginVerifier.formatCheck("key_webhook", "ftp://x") != null)
        assertTrue(PluginVerifier.formatCheck("key_github", "") != null)

        // 네트워크 없이 확인 가능한 기본 검증 (빈 토큰은 실패)
        val bad = kotlinx.coroutines.runBlocking { PluginVerifier.verify(okhttp3.OkHttpClient(), "notion", "key_notion", "") }
        assertFalse(bad.ok)
        val good = kotlinx.coroutines.runBlocking { PluginVerifier.verify(okhttp3.OkHttpClient(), "slack", "key_slack", "xoxb-1234567890-abcdef") }
        assertTrue(good.ok)
    }

    // ─────────── ⑦ 버전 56 ───────────

    @Test fun versionIs156() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=100"))
        assertTrue(props.contains("versionName=1.0.100"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.56"))
        assertTrue(readme.contains("Version156Test.kt"))
    }
}
