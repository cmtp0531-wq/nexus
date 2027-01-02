package com.nexus.agent

import com.nexus.agent.data.GuestIsolation
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import com.nexus.agent.sync.FirebaseSync
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.77 — 설정·API 키 증발 영구 차단
 * ① 자동 `purgeLocalAccountData()` 완전 제거 — 앱 시작/세션 만료/Auth 초기화 지연 순간에 로컬 데이터를 지우지 않는다
 *    (`GuestIsolation.shouldPurgeOnStart` 항상 false · 명시적 signOut 또는 다른 계정 로그인 PURGE_PREVIOUS 만 정리)
 * ② 설정 변경 시 로그인 여부와 무관하게 `localUpdatedAt` 선기록 · 업로드 디바운스 250ms · `onBackground()`/`flushPendingUpload()`
 * ③ 빈 클라우드가 로컬의 유효한 API 키를 덮어쓰지 않는 안전 병합 (`SettingsSync.mergeKeys`) — 명시적 삭제 ""만 예외
 * ④ `resetToDefaults()` 는 명시적 로그아웃 정리(purgeLocalAccountData)에서만 호출
 * ⑤ 버전 77 / 1.0.77
 */
class Version177Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun syncSrc() = mainSrc("sync/FirebaseSync.kt")
    private fun settingsSrc() = mainSrc("data/Settings.kt")

    // ─────────── ① 자동 purge 완전 제거 ───────────

    @Test fun startupNeverPurgesLocalData() {
        // 세션 없음 · 만료 · 재시작 · 이전 계정 흔적 · 미마이그레이션 — 어떤 조합에서도 true 가 아니다
        val combos = listOf(
            Triple(true, true, null), Triple(true, false, "uid-1"),
            Triple(false, true, null), Triple(false, true, "uid-1"),
            Triple(false, false, "uid-1"), Triple(false, false, null),
            Triple(false, false, "   "), Triple(false, true, "   "),
        )
        for ((hasUser, legacy, lastUid) in combos) {
            assertFalse(
                "shouldPurgeOnStart($hasUser, $legacy, $lastUid) 는 항상 false",
                GuestIsolation.shouldPurgeOnStart(hasAuthUser = hasUser, legacyUnmigrated = legacy, lastAccountUid = lastUid),
            )
        }

        val sync = syncSrc()
        // 시작 시 자동 삭제 진입점이 완전히 사라졌다
        assertFalse("ensureGuestIsolated() 호출이 남아 있으면 안 된다", sync.contains("ensureGuestIsolated()"))
        assertFalse("ensureGuestIsolated 함수가 남아 있으면 안 된다", sync.contains("fun ensureGuestIsolated"))
        assertFalse("시작 시 shouldPurgeOnStart 로 purge 하면 안 된다", sync.contains("GuestIsolation.shouldPurgeOnStart"))
        assertTrue("영구 보존 정책 주석", sync.contains("1.0.77"))

        // auth 리스너: 세션 만료(wasSignedIn && u == null)에는 clearUserState 로 연결만 끊는다
        val listenerIdx = sync.indexOf("auth.addAuthStateListener")
        val listenerBlock = sync.substring(listenerIdx, (listenerIdx + 1000).coerceAtMost(sync.length))
        assertTrue(listenerBlock.contains("if (wasSignedIn) clearUserState()"))
        assertFalse("세션 만료 순간에 purgeLocalAccountData() 를 호출하면 안 된다", listenerBlock.contains("purgeLocalAccountData()"))
        assertFalse("세션 만료 순간에 resetToDefaults() 를 호출하면 안 된다", listenerBlock.contains("resetToDefaults()"))

        // 1.0.113 — purgeLocalAccountData 호출은 오직 다른 계정 로그인 PURGE_PREVIOUS 하나뿐 (정의 포함 2회)
        val callCount = Regex("purgeLocalAccountData\\(\\)").findAll(sync).count()
        assertEquals("purgeLocalAccountData() 정의 + PURGE_PREVIOUS 1개 호출만 허용", 2, callCount)

        val prepareIdx = sync.indexOf("private suspend fun prepareLocalForSignIn(acc: AccountInfo)")
        assertTrue(prepareIdx > 0)
        val prepareBlock = sync.substring(prepareIdx, (prepareIdx + 900).coerceAtMost(sync.length))
        assertTrue(prepareBlock.contains("GuestIsolation.signInAction(lastUid, acc.uid, cloudEmpty)"))
        assertTrue(prepareBlock.contains("if (action == GuestIsolation.SignInLocalAction.PURGE_PREVIOUS)"))
        assertTrue(prepareBlock.contains("purgeLocalAccountData()"))

        val signOutIdx = sync.indexOf("suspend fun signOut()")
        val purgeIdx = sync.indexOf("private fun purgeLocalAccountData()")
        assertTrue(signOutIdx in 1 until purgeIdx)
        val signOutBlock = sync.substring(signOutIdx, purgeIdx)
        assertTrue("1.0.113 signOut 은 로그아웃 전에 클라우드로 백업한다", signOutBlock.contains("pushSettings(localSnapshot())"))
        assertFalse("1.0.113 signOut 은 로컬 데이터를 지우지 않는다", signOutBlock.contains("purgeLocalAccountData()"))
        // purge 후 localUpdatedAt 을 0 으로 되돌려 빈 로컬이 다른 계정 클라우드를 덮지 않게 한다
        val purgeBlock = sync.substring(purgeIdx, (purgeIdx + 2400).coerceAtMost(sync.length))
        assertTrue(purgeBlock.contains("app.settings.localUpdatedAt = 0L"))
        val resetPos = purgeBlock.indexOf("app.settings.resetToDefaults()")
        val zeroPos = purgeBlock.indexOf("app.settings.localUpdatedAt = 0L")
        assertTrue("localUpdatedAt=0 은 resetToDefaults 뒤에 와야 한다", resetPos in 0 until zeroPos)

        // GuestIsolation 정책: 다른 계정일 때만 PURGE_PREVIOUS
        assertEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS, GuestIsolation.signInAction("uid-A", "uid-B", cloudEmpty = false))
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_AND_UPLOAD, GuestIsolation.signInAction("uid-A", "uid-A", cloudEmpty = true))
        assertEquals(GuestIsolation.SignInLocalAction.KEEP_LOCAL, GuestIsolation.signInAction(null, "uid-B", cloudEmpty = false))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("fun shouldPurgeOnStart(hasAuthUser: Boolean, legacyUnmigrated: Boolean, lastAccountUid: String?): Boolean = false"))
    }

    // ─────────── ② localUpdatedAt 선기록 · 250ms · 백그라운드 flush ───────────

    @Test fun localUpdatedAtIsRecordedBeforeLoginCheckAndUploadFlushesOnBackground() {
        val sync = syncSrc()
        val scheduleIdx = sync.indexOf("fun scheduleUpload()")
        assertTrue(scheduleIdx > 0)
        val scheduleBlock = sync.substring(scheduleIdx, (scheduleIdx + 700).coerceAtMost(sync.length))
        val stampIdx = scheduleBlock.indexOf("app.settings.localUpdatedAt = System.currentTimeMillis()")
        val nullIdx = scheduleBlock.indexOf("if (_account.value == null) return")
        assertTrue("scheduleUpload 안에 localUpdatedAt 기록이 있어야 한다", stampIdx >= 0)
        assertTrue("localUpdatedAt 기록이 로그인 검사보다 먼저여야 한다", stampIdx < nullIdx && nullIdx >= 0)
        assertTrue("업로드 디바운스 250ms", scheduleBlock.contains("delay(UPLOAD_DEBOUNCE_MS)"))
        assertEquals(250L, FirebaseSync.UPLOAD_DEBOUNCE_MS)
        assertFalse("1.2초 디바운스는 제거", scheduleBlock.contains("delay(1200)"))

        assertTrue(sync.contains("fun onBackground()"))
        assertTrue(sync.contains("fun flushPendingUpload()"))
        assertTrue(sync.contains("private suspend fun runPendingUpload(gen: Long)"))
        assertTrue(sync.contains("@Volatile private var pendingUpload = false"))

        // 앱이 백그라운드로 가면 즉시 flush (Application 단계 + Activity onPause)
        assertTrue(mainSrc("NexusApp.kt").contains("sync.onBackground()"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("app.sync.flushPendingUpload()"))

        // localUpdatedAt 은 SharedPreferences 에 즉시 저장된다
        val settings = settingsSrc()
        assertTrue(settings.contains("getLong(\"cloud_updated_at\", 0L)"))
        assertTrue(settings.contains("putLong(\"cloud_updated_at\", v)"))

        // 미로그인 상태에서 저장(localUpdatedAt 기록) 후 로그인해도, 오래된 클라우드가 방금 저장한 로컬 설정을 덮지 않는다
        val localAt = 5_000L
        val cloudAt = 3_000L
        val local = SettingsSnapshot(agentName = "내 녹스", personalityPreset = "custom", keys = mapOf("key_gemini" to "AIza-valid-key"))
        val cloudOld = SettingsSnapshot(agentName = "예전 이름", keys = emptyMap())
        val mergedOldCloud = SettingsSync.merge(local, localAt, cloudOld, cloudAt)
        assertEquals("로컬이 더 최신이면 클라우드가 덮지 않는다", "내 녹스", mergedOldCloud.agentName)
        assertEquals("AIza-valid-key", mergedOldCloud.keys["key_gemini"])

        // 1.0.76 버그 재현: localUpdatedAt = 0 이면 cloudAt >= 0 이라 예전 클라우드가 이긴다 — 이제 0 으로 남지 않는다
        val buggy = SettingsSync.merge(local, 0L, cloudOld, cloudAt)
        assertEquals("(참고) 0 이면 예전 클라우드가 이긴다 — 그래서 localUpdatedAt 선기록이 핵심", "예전 이름", buggy.agentName)

        // pullAndMerge: cloud 가 비어 있으면 로컬을 그대로 올린다 (localUpdatedAt 유지)
        assertTrue(sync.contains("if (cloud == null) {\n                pushSettings(local)"))
    }

    // ─────────── ③ 빈 클라우드 API 키 덮어쓰기 방지 ───────────

    @Test fun emptyCloudKeysNeverWipeLocalValidApiKeys() {
        val localKeys = mapOf("key_gemini" to "AIza-valid", "key_openai" to "sk-valid", "key_old" to "", "key_only_local" to "local-secret")
        // ① 빈 클라우드(유효 키 0개)가 더 최신이어도, localUpdatedAt > 0 이면 로컬의 유효한 키를 보존한다
        val blankCloud = mapOf("key_gemini" to "", "key_openai" to "")
        val protectedKeys = SettingsSync.mergeKeys(localKeys, blankCloud, cloudNewer = true, localUpdatedAt = 1_000L)
        assertEquals("AIza-valid", protectedKeys["key_gemini"])
        assertEquals("sk-valid", protectedKeys["key_openai"])

        // ② 로컬에 유효 키가 없으면(전부 삭제 상태) 빈 클라우드 값이 그대로 적용된다
        val noValidLocal = mapOf("key_gemini" to "")
        val plain = SettingsSync.mergeKeys(noValidLocal, blankCloud, cloudNewer = true, localUpdatedAt = 1_000L)
        assertEquals("", plain["key_gemini"])

        // ③ 클라우드에 유효한 키가 하나 이상 있으면 명시적 삭제("")는 그대로 존중한다
        val cloudWithValidAndTombstone = mapOf("key_gemini" to "", "key_openai" to "sk-new")
        val explicitDelete = SettingsSync.mergeKeys(localKeys, cloudWithValidAndTombstone, cloudNewer = true, localUpdatedAt = 1_000L)
        assertEquals("명시적 삭제 \"\" 는 반영", "", explicitDelete["key_gemini"])
        assertEquals("최신 유효 키가 이긴다", "sk-new", explicitDelete["key_openai"])
        assertEquals("클라우드에 없는 키(로컬 전용)는 유지", "local-secret", explicitDelete["key_only_local"])

        // ④ 로컬이 더 최신이면 로컬 키가 항상 이긴다
        val localNewer = SettingsSync.mergeKeys(
            localKeys, mapOf("key_gemini" to "AIza-old"), cloudNewer = false, localUpdatedAt = 5_000L,
        )
        assertEquals("AIza-valid", localNewer["key_gemini"])

        // ⑤ localUpdatedAt == 0 이면 보호하지 않는다 (새 기기 첫 동기화에서 클라우드가 이기는 기존 동작 유지)
        val fresh = SettingsSync.mergeKeys(localKeys, blankCloud, cloudNewer = true, localUpdatedAt = 0L)
        assertEquals("", fresh["key_gemini"])
        assertEquals("", fresh["key_openai"])

        // ⑥ SettingsSync.merge 전체 경로: 빈 클라우드 스냅샷(키 전부 "")이 더 최신이어도 로컬 유효 키 보존
        val local = SettingsSnapshot(keys = localKeys)
        val cloud = SettingsSnapshot(keys = blankCloud, agentName = "클라우드")
        val merged = SettingsSync.merge(local, 2_000L, cloud, 3_000L)
        assertEquals("AIza-valid", merged.keys["key_gemini"])
        assertEquals("sk-valid", merged.keys["key_openai"])
        assertEquals("설정 값 자체는 최신 클라우드 규칙 유지", "클라우드", merged.agentName)
        assertTrue(mainSrc("data/CloudLogic.kt").contains("fun mergeKeys("))
    }

    // ─────────── ④ resetToDefaults 호출 경로 전수 검사 ───────────

    @Test fun resetToDefaultsOnlyCalledFromExplicitLogoutPurge() {
        // main 소스 전체에서 resetToDefaults() 호출은 purgeLocalAccountData 한 곳뿐이어야 한다
        val dir = rootFile("src/main/java/com/nexus/agent")
        val hits = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.flatMap { f ->
            f.readLines().mapIndexed { i, line -> Triple(f.name, i + 1, line) }
        }.filter { (name, _, line) ->
            line.contains("app.settings.resetToDefaults()") ||
                (name != "Settings.kt" && line.contains(".resetToDefaults()"))
        }.toList()
        assertEquals("resetToDefaults 호출은 purgeLocalAccountData 한 곳뿐: $hits", 1, hits.size)
        assertEquals("FirebaseSync.kt", hits[0].first)
        // 정의도 Settings.kt 한 곳
        val defs = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.count { f -> f.readText().contains("fun resetToDefaults()") }
        assertEquals(1, defs)
        // applySnapshot(정상 클라우드 복원)이 resetToDefaults 를 섞지 않는다
        val settings = settingsSrc()
        val applyIdx = settings.indexOf("fun applySnapshot(s: SettingsSnapshot)")
        assertTrue(applyIdx > 0)
        val applyBlock = settings.substring(applyIdx, (applyIdx + 3200).coerceAtMost(settings.length))
        assertFalse(applyBlock.contains("resetToDefaults"))
    }

    // ─────────── ⑤ 버전 77 ───────────

    @Test fun versionBumpedTo177() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=120"))
        assertTrue(props.contains("versionName=1.0.120"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.77"))
        assertTrue(readme.contains("Version177Test.kt"))
        assertTrue(readme.indexOf("## NOX 1.0.77") < readme.indexOf("## NOX 1.0.76"))
    }
}
