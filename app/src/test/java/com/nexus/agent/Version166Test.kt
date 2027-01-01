package com.nexus.agent

import com.nexus.agent.data.AccountAccess
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.EmailAuthPolicy
import com.nexus.agent.data.GuestIsolation
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SyncSummary
import com.nexus.agent.sync.AccountInfo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.66 —
 * ① 게스트(로그아웃/초기) vs 로그인 계정 완전 분리: 시작 시 잔여 데이터 정리 · deviceName=Build.MODEL 초기화
 * ② 미로그인 상태 UI: SettingsHub · CloudScreen · Sidebar/TopBar · + 시트에 로그인/회원가입 + 기본 채팅만
 * ③ 미로그인 상태 Face ID/생체 잠금 절대 미작동
 * ④ 클라우드 저장 확인(SyncSummary) 계산과 표시 · 로그인 직후 동기화 즉시 갱신
 * ⑤ OPERATION_NOT_ALLOWED 영문 원문의 간결한 한국어 안내 (말줄임/잘림 수정)
 * ⑥ 버전 66
 */
class Version166Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun uiSrc(name: String) = src("src/main/java/com/nexus/agent/ui/$name")
    private fun dataSrc(name: String) = src("src/main/java/com/nexus/agent/data/$name")
    private fun syncSrc() = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
    private fun settingsSrc() = dataSrc("Settings.kt")

    // ─────────── ① 게스트 완전 격리 ───────────

    @Test fun guestIsolationPolicyPurgesLegacyAndPreviousAccountResidue() {
        // 1.0.77 — 앱 시작 시 자동 삭제 영구 폐지: 어떤 조합에서도 shouldPurgeOnStart 는 true 가 아니다
        //           (세션 만료 · Auth 초기화 지연 · 재시작 순간에 로컬 설정·API 키를 지우지 않는다)
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = true, legacyUnmigrated = true, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = true, legacyUnmigrated = false, lastAccountUid = "uid-1"))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = true, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = true, lastAccountUid = "uid-1"))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = false, lastAccountUid = "uid-1"))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = false, lastAccountUid = null))
        assertFalse(GuestIsolation.shouldPurgeOnStart(hasAuthUser = false, legacyUnmigrated = false, lastAccountUid = "   "))
        assertEquals("guest_purged_v66", GuestIsolation.KEY_PURGED_V66)
        assertEquals("last_account_uid", GuestIsolation.KEY_LAST_ACCOUNT_UID)

        // FirebaseSync: 1.0.77 — 시작 시 자동 정리 경로 완전 제거
        val sync = syncSrc()
        assertFalse("시작 시 게스트 자동 격리 호출이 없어야 한다", sync.contains("ensureGuestIsolated()"))
        assertFalse("자동 삭제 함수가 없어야 한다", sync.contains("private fun ensureGuestIsolated()"))
        assertFalse("시작 시 shouldPurgeOnStart 로 purge 하는 경로가 없어야 한다", sync.contains("GuestIsolation.shouldPurgeOnStart(auth.currentUser == null, legacyUnmigrated, lastUid)"))
        assertTrue(sync.contains("GuestIsolation.KEY_LAST_ACCOUNT_UID"))
        // 로그인 계정이 사라지는 순간(세션 만료 포함)에는 연결만 끊는다 (로컬 데이터는 보존)
        val listenerIdx = sync.indexOf("auth.addAuthStateListener")
        val listenerBlock = sync.substring(listenerIdx, (listenerIdx + 900).coerceAtMost(sync.length))
        assertTrue(listenerBlock.contains("if (wasSignedIn) clearUserState()"))
        assertFalse("세션 만료 시 purgeLocalAccountData 를 호출하면 안 된다", listenerBlock.contains("purgeLocalAccountData()"))
        val signOutIdx = sync.indexOf("suspend fun signOut()")
        val purgeIdx = sync.indexOf("private fun purgeLocalAccountData()")
        assertTrue(signOutIdx in 1 until purgeIdx)
        // 1.0.113 — signOut 은 로컬을 지우지 않고 클라우드 백업 후 보존한다
        assertTrue("signOut 은 로그아웃 전에 클라우드로 백업한다", sync.substring(signOutIdx, purgeIdx).contains("pushSettings(localSnapshot())"))
        assertFalse("signOut 은 로컬 데이터를 지우지 않는다", sync.substring(signOutIdx, purgeIdx).contains("purgeLocalAccountData()"))

        // 정리 대상: API 키 · 설정 · 금고 · 기억 · 대화방 · 얼굴/목소리 프로필 · 플러그인 · 에이전트 채팅
        val purgeBlock = sync.substring(purgeIdx, (purgeIdx + 2400).coerceAtMost(sync.length))
        for (call in listOf(
            "app.secure.clearAll()", "app.settings.resetToDefaults()", "app.sessionStore.clear()",
            "app.memory.clear()", "app.voiceProfile.clear()", "app.faceProfile.clear()",
            "app.plugins.clearForLogout()", "app.vault.clear()", "app.agent.clearChat()",
            "GuestIsolation.KEY_LAST_ACCOUNT_UID", "GuestIsolation.KEY_PURGED_V66",
        )) {
            assertTrue("게스트 격리 정리에서 $call 를 호출해야 한다", purgeBlock.contains(call))
        }

        // 로그인/가입: 이전 계정 흔적이 있을 때만 정리하고, 로컬 키·설정은 안전하게 유지한다
        for (fn in listOf("suspend fun signIn(activity: Activity)", "suspend fun signUpWithEmail(", "suspend fun signInWithEmail(")) {
            val i = sync.indexOf(fn)
            assertTrue("$fn 존재", i > 0)
            val block = sync.substring(i, (i + 2600).coerceAtMost(sync.length))
            assertTrue("$fn 는 prepareLocalForSignIn(acc) 로 로컬 데이터를 안전하게 정리", block.contains("prepareLocalForSignIn(acc)"))
            assertTrue("$fn 는 onSignedIn(acc) 를 호출", block.contains("onSignedIn(acc)"))
            assertTrue("$fn 는 awaitInitialSync() 를 호출", block.contains("awaitInitialSync()"))
            assertTrue("$fn 는 suppressAuthListener 로 중복 처리 방지", block.contains("suppressAuthListener = true"))
        }
        assertTrue(sync.contains("private suspend fun awaitInitialSync()"))
        assertTrue(sync.contains("withTimeoutOrNull(INITIAL_SYNC_WAIT_MS) { initialSyncJob?.join() }"))
        assertEquals(15_000L, com.nexus.agent.sync.FirebaseSync.INITIAL_SYNC_WAIT_MS)
    }

    @Test fun resetToDefaultsClearsDeviceNameToBuildModel() {
        val s = settingsSrc()
        val resetIdx = s.indexOf("fun resetToDefaults()")
        assertTrue(resetIdx > 0)
        val resetBlock = s.substring(resetIdx, (resetIdx + 800).coerceAtMost(s.length))
        assertTrue(resetBlock.contains("p.edit().clear().apply()"))
        assertTrue("기기 이름을 Build.MODEL 기본값으로 초기화해야 한다", resetBlock.contains("e.putString(\"device_name\", defaultDeviceName())"))
        assertFalse("이전 기기 이름을 유지하면 안 된다", resetBlock.contains("keepDeviceName"))
        assertTrue(s.contains("fun defaultDeviceName(): String = runCatching { Build.MODEL }"))
        // 기기 이름 getter 는 저장값이 없거나 비면 기기 모델명으로 돌아간다
        assertTrue(s.contains("p.getString(\"device_name\", null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName()"))
        // 게스트 정리 결과 '승후의 폰' 같은 이름이 device_name 에 남지 않는다 (clear 후 defaultDeviceName 저장)
        val clearPos = resetBlock.indexOf("p.edit().clear().apply()")
        val putPos = resetBlock.indexOf("e.putString(\"device_name\", defaultDeviceName())")
        assertTrue(putPos > clearPos)
    }

    // ─────────── ② 미로그인 UI 비노출 ───────────

    @Test fun settingsHubShowsOnlyLoginCardWhenLoggedOut() {
        assertFalse(AccountAccess.showsSettingsHub(null))
        assertTrue(AccountAccess.showsSettingsHub(AccountInfo("uid-1", "me@example.com", "나")))
        assertFalse(AccountAccess.showsDeviceInfo(null))
        assertTrue(AccountAccess.showsDeviceInfo(AccountInfo("uid-1", "me@example.com", "나")))

        val hub = uiSrc("SettingsHub.kt")
        val nullBranchIdx = hub.indexOf("if (account == null) {")
        val loginIdx = hub.indexOf("LoginRequiredCard(activity, go)", nullBranchIdx)
        val loggedInIdx = hub.indexOf("if (account != null) {", nullBranchIdx)
        assertTrue(nullBranchIdx > 0 && loginIdx > nullBranchIdx && loggedInIdx > loginIdx)
        // 로그아웃 분기에는 로그인 카드 말고 아무 설정 카드도 없어야 한다
        val loggedOutBlock = hub.substring(nullBranchIdx, loggedInIdx)
        assertTrue(loggedOutBlock.contains("LoginRequiredCard(activity, go)"))
        for (hidden in listOf("StatusSummaryCard", "ThemeModeCard", "GroupBox", "GroupRow", "암호화 로그인 금고", "API 키 · 고급 설정", "자체 얼굴인식", "에이전트 이름·성격·음성", "작업 기록", "예약")) {
            assertFalse("로그아웃 상태에서 '$hidden' 이 보이면 안 된다", loggedOutBlock.contains(hidden))
        }
        // 로그인 분기에는 모든 설정 카드·메뉴가 들어 있다 (로그인하면 즉시 복원)
        val endIdx = hub.indexOf("// 1.0.66 — if (account != null) 끝")
        assertTrue(endIdx > loggedInIdx)
        val loggedInBlock = hub.substring(loggedInIdx, endIdx)
        for (shown in listOf(
            "StatusSummaryCard", "ThemeModeCard", "알림 감시", "암호화 로그인 금고", "API 키 · 고급 설정",
            "자체 얼굴인식 · 내 얼굴 학습", "에이전트 이름·성격·음성", "구글 계정 · 동기화 · 원격 제어",
            "플러그인", "예약", "기억", "작업 기록", "최근 작업 단계",
        )) {
            assertTrue("로그인 상태에서 '$shown' 이 보여야 한다", loggedInBlock.contains(shown))
        }
    }

    @Test fun cloudScreenHidesDeviceAndRemoteCardsWhenLoggedOut() {
        val cloud = uiSrc("CloudScreen.kt")
        // 로그아웃 분기는 이메일 로그인/회원가입 + Google 로그인만
        val nullIdx = cloud.indexOf("if (account == null) {")
        val elseIdx = cloud.indexOf("val acc = account!!", nullIdx)
        assertTrue(nullIdx > 0 && elseIdx > nullIdx)
        val loggedOutBlock = cloud.substring(nullIdx, elseIdx)
        assertTrue(loggedOutBlock.contains("이메일"))
        assertTrue(loggedOutBlock.contains("회원가입"))
        assertTrue(loggedOutBlock.contains("Google로 로그인 (메일·드라이브 연동)"))
        for (hidden in listOf("이 기기", "기기 이름", "기기 ID", "원격 제어 인증", "연결된 기기", "클라우드 저장 확인")) {
            assertFalse("로그아웃 CloudScreen 에 '$hidden' 이 보이면 안 된다", loggedOutBlock.contains(hidden))
        }
        // 이 기기 · 원격 제어 인증 · 연결된 기기 · 받은 원격 명령은 account != null 가드 안에만 있다
        val guardIdx = cloud.indexOf("if (account != null) {")
        assertTrue(guardIdx > elseIdx)
        for (card in listOf("SectionCard(\"이 기기\"", "SectionCard(\n            \"원격 제어 인증 (메일 6자리 코드)\"", "SectionCard(\n            \"연결된 기기\"", "받은 원격 명령")) {
            val i = cloud.indexOf(card)
            assertTrue("'$card' 카드 존재", i > 0)
            assertTrue("'$card' 는 account != null 가드 뒤에 있어야 한다", i > guardIdx)
        }
        assertTrue(cloud.contains("// 1.0.66 — if (account != null) 끝"))
        // 기기 정보(모델 · 기기 ID) 표시도 가드 안
        val deviceInfoIdx = cloud.indexOf("모델: \${Build.MODEL}")
        assertTrue(deviceInfoIdx > guardIdx)
    }

    @Test fun homeAndSidebarShowOnlyBasicChatAndLoginWhenLoggedOut() {
        val home = uiSrc("HomeScreen.kt")
        val main = uiSrc("MainActivity.kt")
        // MainActivity 가 account 상태를 사이드바 loggedIn 으로 넘긴다
        assertTrue(main.contains("val account by app.sync.account.collectAsState()"))
        assertTrue(main.contains("val loggedIn = account != null"))
        assertTrue(main.contains("loggedIn = loggedIn,"))
        // 사이드바: 게스트면 스튜디오/에이전트&설정 메뉴와 테마 토글을 숨기고 로그인 · 회원가입만
        assertTrue(home.contains("loggedIn: Boolean = true,"))
        val groupIdx = home.indexOf("sidebarGroups.forEach")
        val guardBeforeGroup = home.lastIndexOf("if (loggedIn) {", groupIdx)
        assertTrue("sidebarGroups 는 loggedIn 가드 안에 있어야 한다", guardBeforeGroup > 0 && groupIdx - guardBeforeGroup < 200)
        assertTrue(home.contains("SidebarRow(Glyph.CLOUD, \"로그인 · 회원가입\", active = activeScreen == Screen.CLOUD) { onOpen(Screen.CLOUD) }"))
        assertTrue(home.contains("if (loggedIn) SidebarThemeToggle()"))
        // 상단: 모델 선택 대신 로그인 · 회원가입 칩, 음성 토글 숨김
        assertTrue(home.contains("if (loggedIn) ModelChip(activity) else GuestLoginChip(onLogin)"))
        assertTrue(home.contains("private fun GuestLoginChip(onClick: () -> Unit)"))
        // 1.0.106 — 게스트 로그인 버튼은 글자 대신 아이콘(접근성 설명) — 로그인 문구는 사이드바/도구 시트에 유지
        assertTrue(home.contains("contentDescription = \"로그인 · 회원가입\""))
        assertTrue(home.contains("SidebarRow(Glyph.CLOUD, \"로그인 · 회원가입\""))
        assertTrue(home.contains("loggedIn = loggedIn,"))
        assertTrue(home.contains("onLogin = { go(Screen.CLOUD) }"))
        // 에이전트(Gem) 헤더 · 계정 능력 토글 · 예약은 게스트에서 숨김
        assertTrue(home.contains("if (loggedIn) GemHeaderRow(gems = gems, activeGem = activeGem, running = state.running, onSelect = onSelectGem, onManage = { go(Screen.AGENT) })"))
        assertTrue(home.contains("!loggedIn -> \"로그인하면 AI 대화를 시작할 수 있어요\" to Screen.CLOUD"))
        val toolsIdx = home.indexOf("ToolRow(Glyph.SCHEDULE, \"예약하기\"")
        assertTrue(toolsIdx > 0)
        val abilityGuard = home.lastIndexOf("if (loggedIn) {", toolsIdx)
        assertTrue("능력 토글·예약은 loggedIn 가드 안", abilityGuard > 0)
        assertTrue(home.contains("ToolRow(Glyph.CLOUD, \"로그인 · 회원가입\""))
        assertTrue(home.contains("로그인하면 글쓰기 · 검색 · 이미지 · 동영상 · 코딩 · 예약 능력이 열려요"))
        // ChatColumn 도 loggedIn 을 받는다
        assertTrue(home.contains("loggedIn: Boolean = true,\n    send: () -> Unit,"))
    }

    // ─────────── ③ 미로그인 시 Face ID/생체 잠금 절대 미작동 ───────────

    @Test fun faceLockNeverRunsWhenLoggedOut() {
        assertFalse(AccountAccess.lockAllowed(null))
        assertTrue(AccountAccess.lockAllowed(AccountInfo("uid-1", "me@example.com", "나")))

        val main = uiSrc("MainActivity.kt")
        val resumeIdx = main.indexOf("override fun onResume()")
        val resumeBlock = main.substring(resumeIdx, (resumeIdx + 1900).coerceAtMost(main.length))
        assertTrue(resumeBlock.contains("val lockAllowed = AccountAccess.lockAllowed(app.sync.account.value)"))
        assertTrue(resumeBlock.contains("val customFaceActive = lockAllowed && FaceLockPolicy.shouldUseCustomFace(app.settings.customFaceLockEnabled, app.faceProfile.hasProfile())"))
        assertTrue(resumeBlock.contains("else if (lockAllowed && LockPolicy.shouldLockOnResume(app.settings.biometricLock, locked.value, bgMs)) lockApp()"))
        assertTrue("게스트면 잠금 상태를 즉시 해제", resumeBlock.contains("(!lockAllowed || (!customFaceActive && !app.settings.biometricLock)) && locked.value"))
        // lockApp 자체도 게스트면 절대 잠그지 않는다
        val lockIdx = main.indexOf("fun lockApp()")
        val lockBlock = main.substring(lockIdx, (lockIdx + 500).coerceAtMost(main.length))
        assertTrue(lockBlock.contains("if (!AccountAccess.lockAllowed(app.sync.account.value)) {"))
        assertTrue(lockBlock.contains("locked.value = false"))
        assertTrue(lockBlock.contains("customFaceLock.value = false"))
        assertTrue(lockBlock.contains("return"))
    }

    // ─────────── ④ 클라우드 저장 확인 (SyncSummary) ───────────

    @Test fun syncSummaryCountsWhatIsActuallySavedInCloud() {
        val snap = SettingsSnapshot(
            agentName = "녹스",
            keys = mapOf("key_gemini" to "secret-1", "key_groq" to "", "key_openrouter" to "secret-2"),
        )
        val extras = CloudExtras(
            plugins = mapOf("github" to true, "notion" to false, "canva" to true),
            vaultJson = "[{\"site\":\"naver\",\"username\":\"u\",\"password\":\"p\",\"note\":\"\"}]",
            historyJson = "[{\"id\":1,\"title\":\"대화1\"},{\"id\":2,\"title\":\"대화2\"}]",
            memoryJson = "[{\"id\":1,\"text\":\"a\"},{\"id\":2,\"text\":\"b\"},{\"id\":3,\"text\":\"c\"}]",
            faceProfileJson = "{\"version\":1,\"samples\":[{\"patch\":[1]},{\"patch\":[2]}]}",
            voiceProfileJson = "{\"avgPitchHz\":135.5,\"zcr\":0.1,\"bands\":[0.2,0.2,0.2,0.2,0.1,0.1],\"rms\":900.0,\"frames\":30}",
        )
        val sum = SyncSummary.from(snap, extras, syncedAt = 1_700_000_000_000L, synced = true, deviceName = "SM-X810")
        assertTrue(sum.synced)
        assertTrue(sum.settingsSaved)
        assertEquals(2, sum.apiKeyCount) // 빈 값(삭제 표시)은 세지 않는다
        assertTrue(sum.faceRegistered)
        assertEquals(2, sum.faceCuts)
        assertTrue(sum.voiceRegistered)
        assertEquals(3, sum.memoryCount)
        assertEquals(2, sum.pluginCount) // 켜진 플러그인만
        assertEquals(1, sum.vaultCount)
        assertEquals(2, sum.sessionCount)
        assertEquals(1_700_000_000_000L, sum.lastSyncAt)
        assertEquals("SM-X810", sum.updatedByDeviceName)

        // 아직 저장된 것이 없으면 모두 비어 있고 synced=false
        val empty = SyncSummary.from(null, null)
        assertFalse(empty.synced)
        assertFalse(empty.settingsSaved)
        assertEquals(0, empty.apiKeyCount)
        assertFalse(empty.faceRegistered)
        assertEquals(0, empty.faceCuts)
        assertFalse(empty.voiceRegistered)
        assertEquals(0, empty.memoryCount)
        assertEquals(0, empty.pluginCount)
        assertEquals(0, empty.vaultCount)
        assertEquals(0, empty.sessionCount)

        // 얼굴 미등록 · 목소리 미등록 · 깨진 JSON 도 안전하게 0/false
        val noProfile = SyncSummary.from(SettingsSnapshot(), CloudExtras(faceProfileJson = "", voiceProfileJson = "{}"))
        assertFalse(noProfile.faceRegistered)
        assertEquals(0, noProfile.faceCuts)
        assertFalse(noProfile.voiceRegistered)
        assertEquals(0, SyncSummary.countFaceCuts("not json"))
        assertEquals(0, SyncSummary.countFaceCuts("{\"samples\":[]}"))
        assertFalse(SyncSummary.isVoiceRegistered(""))
        assertFalse(SyncSummary.isVoiceRegistered("{\"frames\":0}"))
        assertTrue(SyncSummary.isVoiceRegistered("{\"frames\":12}"))
        assertEquals(0, SyncSummary.countArray(null))
        assertEquals(0, SyncSummary.countArray("[]"))
        assertEquals(0, SyncSummary.countArray("{\"a\":1}"))
        assertEquals(2, SyncSummary.countArray("[1,2]"))

        // FirebaseSync 가 StateFlow 로 노출하고 실제 저장/복원 직후 요약을 갱신한다
        val sync = syncSrc()
        assertTrue(sync.contains("val syncSummary: StateFlow<SyncSummary> = _syncSummary"))
        assertTrue(sync.contains("_syncSummary.value = SyncSummary.from("))
        assertTrue(sync.contains("publishSummary(snap, extras, now)"))
        assertTrue(sync.contains("publishSummary(merged, ExtrasSync.merge(localAfter, cloudExtras), cloudAt)"))
        assertTrue(sync.contains("publishSummary(merged, ExtrasSync.merge(localExtras(), cloudExtras), cloudAt)"))
        assertTrue(sync.contains("_syncSummary.value = SyncSummary()"))

        // CloudScreen: 로그인됨 카드에 "클라우드 저장 확인" 영역으로 칩 표시
        val cloud = uiSrc("CloudScreen.kt")
        assertTrue(cloud.contains("val summary by app.sync.syncSummary.collectAsState()"))
        assertTrue(cloud.contains("클라우드 저장 확인"))
        assertTrue(cloud.contains("CloudSaveChip(\"설정\", if (summary.settingsSaved) \"저장됨\" else \"없음\", summary.settingsSaved)"))
        assertTrue(cloud.contains("CloudSaveChip(\"API 키\", \"\${summary.apiKeyCount}개\""))
        assertTrue(cloud.contains("CloudSaveChip(\"얼굴인식\", if (summary.faceRegistered) \"\${summary.faceCuts}컷\" else \"미등록\", summary.faceRegistered)"))
        assertTrue(cloud.contains("CloudSaveChip(\"목소리\", if (summary.voiceRegistered) \"등록됨\" else \"미등록\", summary.voiceRegistered)"))
        assertTrue(cloud.contains("CloudSaveChip(\"기억\", \"\${summary.memoryCount}개\""))
        assertTrue(cloud.contains("CloudSaveChip(\"플러그인\", \"\${summary.pluginCount}개\""))
        assertTrue(cloud.contains("CloudSaveChip(\"금고\", \"\${summary.vaultCount}개\""))
        assertTrue(cloud.contains("CloudSaveChip(\"대화방\", \"\${summary.sessionCount}개\""))
        assertTrue(cloud.contains("private fun CloudSaveChip(label: String, value: String, ok: Boolean)"))
    }

    // ─────────── ⑤ OPERATION_NOT_ALLOWED 한국어 안내 ───────────

    @Test fun operationNotAllowedEnglishMessageBecomesConciseKorean() {
        // 실제 캡처에서 보이던 Firebase 원문 그대로
        val raw = "This operation is not allowed. This may be because the given sign-in provider is disabled for this " +
            "Firebase project. Enable it in the Firebase console, under the sign-in method tab of the Auth service."
        val msg = EmailAuthPolicy.messageFor(RuntimeException(raw))
        assertTrue(msg.contains("이메일 로그인이 아직 켜져 있지 않아요"))
        assertFalse("영문 원문이 남으면 안 된다", msg.contains("This operation"))
        assertFalse("일반 오류 문구로 빠지면 안 된다", msg.contains("로그인하지 못했어요"))
        assertTrue("간결해야 한다 (${msg.length}자)", msg.length <= 80)

        // 코드 형태 · 다른 영문 변형도 모두 같은 안내
        for (raw2 in listOf(
            "OPERATION_NOT_ALLOWED",
            "operation-not-allowed",
            "The given sign-in provider is disabled for this Firebase project.",
            "Sign-in provider is disabled for this Firebase project.",
        )) {
            val m = EmailAuthPolicy.messageFor(RuntimeException(raw2))
            assertTrue("변형 '$raw2' → 한국어 안내", m.contains("이메일 로그인이 아직 켜져 있지 않아요"))
        }

        // 일반 오류도 160자에서 단어 중간을 자르지 않는다
        val longRaw = "Something unexpected happened while contacting the authentication server " + "word ".repeat(60)
        val generic = EmailAuthPolicy.messageFor(RuntimeException(longRaw))
        assertTrue(generic.startsWith("로그인하지 못했어요."))
        assertTrue(generic.length < 140)
        assertTrue(generic.endsWith("…"))
        assertFalse("공백 뒤에 말줄임이 붙으면 단어를 잘못 자른 것", generic.endsWith(" …"))
        assertEquals("알 수 없는 오류", EmailAuthPolicy.briefRaw(""))
        assertEquals("알 수 없는 오류", EmailAuthPolicy.briefRaw(null))
        assertTrue(EmailAuthPolicy.briefRaw(longRaw).length <= 101)
        assertTrue(EmailAuthPolicy.messageFor(null).isNotBlank())
    }

    // ─────────── ⑥ 버전 66 ───────────

    @Test fun versionBumpedTo166() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=117"))
        assertTrue(props.contains("versionName=1.0.117"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.66"))
        assertTrue(readme.contains("## NOX 1.0.65"))
        assertTrue(readme.contains("Version166Test.kt"))
    }
}
