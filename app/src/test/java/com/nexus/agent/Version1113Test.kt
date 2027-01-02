package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.ChatSessionMerge
import com.nexus.agent.data.ChatSessionStore
import com.nexus.agent.data.CloudDocBudget
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.CloudSettingsGuard
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.GuestIsolation
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.SessionTombstones
import com.nexus.agent.ui.ChatTypography
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.113 — 🗑️ 대화 삭제 부활 버그 수리(삭제 묘비 Tombstone 클라우드 동기화)
 *   · 로그아웃/같은 계정 재로그인 API 키·설정 증발 차단 (백업 후 로컬 보존 · 복호화 실패 덮어쓰기 금지 · 1MiB 문서 예산)
 *   · 글씨 저대비 가독성 복구 (다크/라이트 팔레트 · AmbientBackdrop 광원 축소)
 */
class Version1113Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private val t0 = 1_700_000_000_000L
    private fun m(id: Long, role: Role, text: String, at: Long) = ChatItem(role, text, time = at, id = id)
    private fun session(id: Long, title: String, msgs: List<ChatItem>, updatedAt: Long) =
        ChatSession(id, title, msgs, t0, updatedAt)

    // ─────────── ① 묘비(tombstone)로 클라우드 합집합 부활 차단 ───────────

    @Test
    fun tombstoneBlocksResurrectionInCloudUnionMergeFor1113() {
        val deletedAt = t0 + 1_000
        val room = session(7L, "지운 방", listOf(m(101L, Role.USER, "안녕", t0 + 10)), t0 + 500)
        val cloudJson = SessionCodec.encode(listOf(room))
        val localJson = "[]"

        // 묘비: id 7 을 deletedAt 에 삭제
        val tomb = SessionTombstones.add(emptyMap(), 7L, deletedAt)
        assertTrue(tomb.containsKey(7L))
        assertTrue("묘비 시각 이후 갱신 안 된 세션은 삭제로 판정", SessionTombstones.isDeleted(tomb, 7L, room.updatedAt))
        assertFalse("묘비 시각보다 더 나중에 갱신된 세션은 새 활동으로 살린다", SessionTombstones.isDeleted(tomb, 7L, deletedAt + 1))

        // 로컬에서 지운 뒤 클라우드 합집합 병합을 해도 되살아나지 않는다
        val merged1 = SessionCodec.decode(ExtrasSync.mergeHistory(localJson, cloudJson, deletedSessions = tomb))
        assertTrue("지운 방이 클라우드에서 부활하면 안 된다", merged1.isEmpty())
        // 로컬에 아직 사본이 남아 있는 순간에도 묘비가 이긴다 (양방향)
        val merged2 = SessionCodec.decode(ExtrasSync.mergeHistory(cloudJson, cloudJson, deletedSessions = tomb))
        assertTrue(merged2.isEmpty())
        // 묘비 이후 새 갱신이 있으면 유지
        val newer = room.copy(updatedAt = deletedAt + 10)
        val merged3 = SessionCodec.decode(ExtrasSync.mergeHistory(SessionCodec.encode(listOf(newer)), cloudJson, deletedSessions = tomb))
        assertEquals(listOf(7L), merged3.map { it.id })

        // JSONObject 수준에서도 묘비에 덮인 세션이 제외된다
        val mergedJson = ExtrasSync.mergeHistory(cloudJson, "[]", deletedSessions = mapOf(7L to deletedAt))
        assertEquals(0, org.json.JSONArray(mergedJson).length())

        // ChatSessionMerge 자체(순수 병합)는 유지되지만, 세션 생존 여부는 묘비로 결정된다
        assertEquals(1, ChatSessionMerge.merge(room, room.copy(updatedAt = t0 + 600)).messages.size)
    }

    @Test
    fun tombstoneMapMergeTakesLatestDeletionAndPrunesLimitsFor1113() {
        // id 별 더 최신 deletedAt(max) 채택
        val a = SessionTombstones.encode(mapOf(1L to 100L, 2L to 200L))
        val b = SessionTombstones.encode(mapOf(2L to 900L, 3L to 300L))
        val merged = SessionTombstones.parse(SessionTombstones.merge(a, b))
        assertEquals(100L, merged[1L])
        assertEquals(900L, merged[2L])
        assertEquals(300L, merged[3L])

        // 깨진 JSON·0 값은 버린다
        assertTrue(SessionTombstones.parse("not json").isEmpty())
        assertTrue(SessionTombstones.parse("""{"1":0,"-2":10,"x":20}""").isEmpty())

        // 최근 200개 유지
        val many = (1L..250L).associateWith { t0 + it }
        val pruned = SessionTombstones.prune(many, now = t0 + 250)
        assertEquals(SessionTombstones.MAX_TOMBSTONES, pruned.size)
        assertEquals(200, SessionTombstones.MAX_TOMBSTONES)
        assertTrue(pruned.containsKey(250L))
        assertFalse("가장 오래된 묘비는 밀려난다", pruned.containsKey(1L))

        // 90일 지난 묘비는 정리된다
        val day = 24L * 60 * 60 * 1000
        val old = t0 - 95 * day
        val kept = SessionTombstones.prune(mapOf(1L to old, 2L to t0), now = t0)
        assertFalse(kept.containsKey(1L))
        assertTrue(kept.containsKey(2L))
    }

    // ─────────── ② 다른 기기 삭제 전파 · CloudExtras 직렬화 ───────────

    @Test
    fun tombstoneSyncsAcrossDevicesAndSerializesInCloudExtrasFor1113() {
        val deletedAt = t0 + 5_000
        val room3 = session(3L, "지운 방", listOf(m(301L, Role.USER, "지워질 대화", t0 + 10)), t0 + 100)
        val room4 = session(4L, "남는 방", listOf(m(401L, Role.USER, "남을 대화", t0 + 20)), t0 + 200)
        val deletedJson = SessionTombstones.encode(mapOf(3L to deletedAt))

        // 기기 A 가 지운 묘비가 클라우드에 있으면 기기 B 로컬에서도 지워지고 합집합으로 부활하지 않는다
        val cloudDeleted = ExtrasSync.mergeDeletedSessions("{}", deletedJson)
        val tomb = SessionTombstones.parse(cloudDeleted)
        assertTrue(SessionTombstones.isDeleted(tomb, 3L, room3.updatedAt))
        val mergedHistory = ExtrasSync.mergeHistory(SessionCodec.encode(listOf(room3, room4)), "[]", deletedSessions = tomb)
        assertEquals(listOf(4L), SessionCodec.decode(mergedHistory).map { it.id })

        // CloudExtras 에 묘비가 직렬화·역직렬화된다
        val extrasA = CloudExtras(
            historyJson = SessionCodec.encode(listOf(room4)),
            historyAt = deletedAt,
            deletedSessionsJson = deletedJson,
            deletedSessionsAt = deletedAt,
        )
        val restored = CloudExtras.fromJson(extrasA.toJson())!!
        assertEquals(deletedJson, restored.deletedSessionsJson)
        assertEquals(deletedAt, restored.deletedSessionsAt)
        assertTrue(extrasA.toJson().contains("\"deletedSessions\""))

        // 예전 클라우드 문서(필드 없음)도 "{}" 기본으로 호환
        val legacy = CloudExtras.fromJson("""{"history":"[]","historyAt":1}""")!!
        assertEquals(SessionTombstones.EMPTY, legacy.deletedSessionsJson)
        assertEquals(0L, legacy.deletedSessionsAt)

        // ExtrasSync.merge: 묘비 합집합 + 대화 기록에서 삭제 방 제외
        val cloud = CloudExtras(
            historyJson = SessionCodec.encode(listOf(room3, room4)),
            historyAt = t0,
            deletedSessionsJson = SessionTombstones.EMPTY,
            deletedSessionsAt = 0L,
        )
        val deviceB = CloudExtras(
            historyJson = SessionCodec.encode(listOf(room3)),
            historyAt = t0,
            deletedSessionsJson = SessionTombstones.EMPTY,
            deletedSessionsAt = 0L,
        )
        val merged = ExtrasSync.merge(deviceB, CloudExtras(
            historyJson = cloud.historyJson, historyAt = cloud.historyAt,
            deletedSessionsJson = SessionTombstones.merge(cloud.deletedSessionsJson, deletedJson),
            deletedSessionsAt = deletedAt,
        ))
        assertTrue(merged.deletedSessionsJson.contains("\"3\""))
        assertEquals(listOf(4L), SessionCodec.decode(merged.historyJson).map { it.id })

        // 내 기기의 삭제 묘비가 클라우드보다 최신/누락이면 되돌려 올리기 필요
        assertTrue(ExtrasSync.hasLocalOnlyDeletedSessions(deletedJson, SessionTombstones.EMPTY))
        assertFalse(ExtrasSync.hasLocalOnlyDeletedSessions(deletedJson, deletedJson))
        assertTrue(ExtrasSync.hasLocalOnlyDeletedSessions(
            SessionTombstones.encode(mapOf(3L to deletedAt + 100)),
            deletedJson,
        ))

        // ChatSessionStore 소스 배선 — 묘비 영구 저장·부활 차단·전파
        val hist = mainSrc("data/HistoryStore.kt")
        assertTrue(hist.contains("private val deletedFile = File(context.filesDir, \"chat_deleted.json\")"))
        assertTrue(hist.contains("deleted = SessionTombstones.add(deleted, id, now)"))
        assertTrue(hist.contains("saveDeleted()"))
        assertTrue(hist.contains("fun deletedSessionsJson(): String = SessionTombstones.encode(deleted)"))
        assertTrue(hist.contains("fun applyTombstones(mergedJson: String): Boolean"))
        assertTrue(hist.contains("fun mergeFromCloud(cloudJson: String, deletedMap: Map<Long, Long>): Boolean"))
        assertTrue(hist.contains("SessionTombstones.isDeleted(deletedMap, c.id, c.updatedAt)"))
        val storeIdx = hist.indexOf("class ChatSessionStore(")
        val exportStart = hist.indexOf("fun exportJsonForCloud(", storeIdx)
        val exportBlock = hist.substring(exportStart, hist.indexOf("private fun load()", exportStart))
        assertTrue(exportBlock.contains("SessionTombstones.isDeleted(deleted, it.id, it.updatedAt)"))
        // clear() 는 묘비도 함께 비운다 (로그아웃 시 다른 계정 복원 보호)
        val clearStart = hist.indexOf("fun clear()", storeIdx)
        val clearBlock = hist.substring(clearStart, hist.indexOf("fun setActive(", clearStart))
        assertTrue(clearBlock.contains("deleted = emptyMap()"))
    }

    // ─────────── ③ 비삭제 세션은 1.0.112 처럼 union 병합 보존 ───────────

    @Test
    fun nonDeletedSessionsStillUnionMergeFor1113() {
        val room1 = session(1L, "같은 방", listOf(
            m(101L, Role.USER, "공통 질문", t0 + 1),
            m(201L, Role.USER, "기기A 추가", t0 + 3),
        ), t0 + 100)
        val room2 = session(1L, "같은 방", listOf(
            m(101L, Role.USER, "공통 질문", t0 + 1),
            m(301L, Role.USER, "기기B 추가", t0 + 2),
        ), t0 + 100)
        val other = session(9L, "다른 방", listOf(m(901L, Role.USER, "남의 방", t0 + 5)), t0 + 5)
        val tomb = mapOf(777L to t0 + 9_999) // 관계없는 방 묘비

        val merged = SessionCodec.decode(ExtrasSync.mergeHistory(
            SessionCodec.encode(listOf(room1, other)),
            SessionCodec.encode(listOf(room2)),
            deletedSessions = tomb,
        ))
        assertEquals(2, merged.size)
        val same = merged.first { it.id == 1L }
        assertEquals(listOf(101L, 301L, 201L), same.messages.map { it.id })
        assertTrue("삭제되지 않은 다른 방도 보존", merged.any { it.id == 9L })
        // 역방향도 동일 union
        val rev = SessionCodec.decode(ExtrasSync.mergeHistory(
            SessionCodec.encode(listOf(room2)), SessionCodec.encode(listOf(room1)), deletedSessions = tomb,
        ))
        assertEquals(same.messages.map { it.id }, rev.first { it.id == 1L }.messages.map { it.id })
    }

    // ─────────── ④ AgentEngine.deleteSession 수리 · 즉시 업로드 배선 ───────────

    @Test
    fun agentEngineDeleteSessionAllowsOtherRoomWhileRunningAndUploadsTombstoneFor1113() {
        val eng = mainSrc("agent/AgentEngine.kt")
        val block = eng.substring(eng.indexOf("fun deleteSession(id: Long): Boolean"), eng.indexOf("fun syncActiveSessionId("))
        // 다른 방이 실행 중이어도 삭제할 방 자체가 실행 중이 아니면 허용
        assertTrue(block.contains("val wasActive = _activeSessionId.value == id"))
        assertTrue(block.contains("val targetRunning = sessionJobs[id]?.isActive == true || (wasActive && _state.value.running)"))
        assertTrue(block.contains("if (targetRunning) return false"))
        assertFalse("다른 방 실행만으로 전체 삭제를 막던 가드 제거", block.contains("if (_state.value.running) return false"))
        // 삭제 → 즉시 클라우드 업로드 → (보고 있던 방이면) 다음 방 전환
        val delIdx = block.indexOf("app.sessionStore.delete(id)")
        val pushIdx = block.indexOf("runCatching { app.sync.onHistoryDeleted() }")
        val switchIdx = block.indexOf("if (wasActive) {")
        assertTrue(delIdx in 0 until pushIdx)
        assertTrue(pushIdx in 0 until switchIdx)

        // FirebaseSync: 삭제 직후 디바운스 없이 flush 하는 onHistoryDeleted
        val sync = mainSrc("sync/FirebaseSync.kt")
        assertTrue(sync.contains("fun onHistoryDeleted()"))
        val fn = sync.substring(sync.indexOf("fun onHistoryDeleted()"), sync.indexOf("fun onTurnFinished()"))
        assertTrue(fn.contains("prefs.edit().putLong(\"history_at\", now).putLong(\"deleted_sessions_at\", now).apply()"))
        assertTrue(fn.contains("scheduleUpload()"))
        assertTrue(fn.contains("flushPendingUpload()"))
        // 병합 적용 배선: 다른 기기 묘비 반영 + pushBack
        assertTrue(sync.contains("app.sessionStore.applyTombstones(merged.deletedSessionsJson)"))
        assertTrue(sync.contains("if (ExtrasSync.hasLocalOnlyDeletedSessions(local.deletedSessionsJson, cloud.deletedSessionsJson)) pushBack = true"))
        assertTrue(sync.contains("deletedSessionsJson = app.sessionStore.deletedSessionsJson(),"))
        // 기존 1.0.112 pull/push 배선 유지
        assertTrue(sync.contains("runCatching { app.sync.onChatVisible() }") || eng.contains("runCatching { app.sync.onChatVisible() }"))
        assertTrue(sync.contains("if (merged.historyJson != local.historyJson) app.sessionStore.mergeFromCloud(merged.historyJson)"))
    }

    // ─────────── ⑤ 로그아웃/재로그인 데이터 증발 차단 ───────────

    @Test
    fun signOutBacksUpBeforeClearingAndKeepsLocalDataFor1113() {
        val sync = mainSrc("sync/FirebaseSync.kt")
        val signOutStart = sync.indexOf("suspend fun signOut()")
        val purgeIdx = sync.indexOf("private fun purgeLocalAccountData()")
        assertTrue(signOutStart > 0 && purgeIdx > signOutStart)
        val block = sync.substring(signOutStart, purgeIdx)

        // 1) auth.signOut() 전에 현재 로컬 스냅샷을 클라우드에 강제 백업
        val backupIdx = block.indexOf("pushSettings(localSnapshot())")
        val authIdx = block.indexOf("auth.signOut()")
        assertTrue("signOut 은 클라우드 백업을 먼저 시도한다", backupIdx > 0 && backupIdx < authIdx)
        assertTrue(block.contains("withTimeoutOrNull(SIGNOUT_BACKUP_TIMEOUT_MS)"))
        assertTrue(block.contains("로그아웃 백업 실패 — 로컬 설정 보존됨"))
        // 2) signOut 에서 로컬 데이터를 지우지 않는다 (같은 계정 재로그인 시 그대로 병합 복원)
        assertFalse("signOut 이 purgeLocalAccountData() 를 호출하면 API 키·설정이 사라진다", block.contains("purgeLocalAccountData()"))
        assertTrue(sync.contains("const val SIGNOUT_BACKUP_TIMEOUT_MS = 8_000L"))

        // purgeLocalAccountData() 호출은 다른 계정 로그인 PURGE_PREVIOUS 한 곳뿐 (정의 포함 2회)
        val callCount = Regex("purgeLocalAccountData\\(\\)").findAll(sync).count()
        assertEquals("purgeLocalAccountData() 정의 + PURGE_PREVIOUS 1개 호출만 허용", 2, callCount)
        val prepareIdx = sync.indexOf("private suspend fun prepareLocalForSignIn(acc: AccountInfo)")
        val prepareBlock = sync.substring(prepareIdx, (prepareIdx + 1_200).coerceAtMost(sync.length))
        assertTrue(prepareBlock.contains("if (action == GuestIsolation.SignInLocalAction.PURGE_PREVIOUS)"))
        assertTrue(prepareBlock.contains("purgeLocalAccountData()"))

        // 같은 계정 재로그인은 절대 purge 하지 않는다 (KEEP_LOCAL/KEEP_AND_UPLOAD)
        assertNotEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS,
            GuestIsolation.signInAction("uid-same", "uid-same", cloudEmpty = false))
        assertNotEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS,
            GuestIsolation.signInAction("uid-same", "uid-same", cloudEmpty = true))
        // 다른 계정은 PURGE_PREVIOUS (이전 계정 데이터 격리 유지)
        assertEquals(GuestIsolation.SignInLocalAction.PURGE_PREVIOUS,
            GuestIsolation.signInAction("uid-a", "uid-b", cloudEmpty = false))

        // 로그아웃 시 묘비 타임스탬프 정리는 purge 때만
        assertTrue(sync.contains(".remove(\"deleted_sessions_at\")"))
    }

    // ─────────── ⑥ 복호화 실패 클라우드를 빈 로컬로 덮어쓰지 않는다 ───────────

    @Test
    fun cloudUnreadableGuardNeverOverwritesCloudWithEmptyLocalFor1113() {
        // 문서 상태 판정 (순수 로직)
        assertEquals(CloudSettingsGuard.CloudDocKind.EMPTY,
            CloudSettingsGuard.classify(exists = false, hasEncPayload = false, hasPlainSettings = false, cloudDecoded = false))
        assertEquals(CloudSettingsGuard.CloudDocKind.EMPTY,
            CloudSettingsGuard.classify(exists = true, hasEncPayload = false, hasPlainSettings = false, cloudDecoded = false))
        assertEquals(CloudSettingsGuard.CloudDocKind.VALID,
            CloudSettingsGuard.classify(exists = true, hasEncPayload = true, hasPlainSettings = false, cloudDecoded = true))
        // enc_payload 가 있는데 복호화 실패 → 절대 덮어쓰면 안 되는 UNREADABLE
        assertEquals(CloudSettingsGuard.CloudDocKind.UNREADABLE,
            CloudSettingsGuard.classify(exists = true, hasEncPayload = true, hasPlainSettings = false, cloudDecoded = false))
        assertEquals(CloudSettingsGuard.CloudDocKind.UNREADABLE,
            CloudSettingsGuard.classify(exists = true, hasEncPayload = false, hasPlainSettings = true, cloudDecoded = false))
        assertTrue(CloudSettingsGuard.shouldPushLocal(CloudSettingsGuard.CloudDocKind.EMPTY))
        assertFalse(CloudSettingsGuard.shouldPushLocal(CloudSettingsGuard.CloudDocKind.UNREADABLE))
        assertFalse(CloudSettingsGuard.shouldPushLocal(CloudSettingsGuard.CloudDocKind.VALID))
        assertTrue(CloudSettingsGuard.isUnreadable(CloudSettingsGuard.CloudDocKind.UNREADABLE))
        assertTrue(CloudSettingsGuard.UNREADABLE_MESSAGE.contains("복호화 실패"))
        assertTrue(CloudSettingsGuard.UNREADABLE_MESSAGE.contains("보존"))

        val sync = mainSrc("sync/FirebaseSync.kt")
        val pull = sync.substring(sync.indexOf("private suspend fun pullAndMerge()"), sync.indexOf("suspend fun syncNow()"))
        assertTrue(pull.contains("CloudSettingsGuard.classify("))
        assertTrue(pull.contains("if (CloudSettingsGuard.isUnreadable(cloudKind)) {"))
        assertTrue(pull.contains("_syncStatus.value = CloudSettingsGuard.UNREADABLE_MESSAGE"))
        assertTrue(pull.contains("return"))
        // 가드가 pushSettings(local) 보다 먼저다 — 복호화 실패 시 절대 호출되지 않는다
        val guardIdx = pull.indexOf("if (CloudSettingsGuard.isUnreadable(cloudKind))")
        val pushLocalIdx = pull.indexOf("pushSettings(local)")
        assertTrue("복호화 실패 가드가 빈 로컬 push 보다 앞서야 한다", guardIdx in 1 until pushLocalIdx)
        val between = pull.substring(guardIdx, pushLocalIdx)
        assertTrue(between.contains("return"))
        // 진짜 빈 새 계정(cloud == null)일 때만 로컬을 올리는 기존 1.0.167 계약은 유지
        assertTrue(pull.contains("if (cloud == null) {\n                pushSettings(local)"))

        val syncNow = sync.substring(sync.indexOf("suspend fun syncNow()"), sync.indexOf("fun onForeground()"))
        assertTrue(syncNow.contains("CloudSettingsGuard.classify("))
        assertTrue(syncNow.contains("if (CloudSettingsGuard.isUnreadable(cloudKind)) {"))
        assertTrue(syncNow.contains("_syncStatus.value = CloudSettingsGuard.UNREADABLE_MESSAGE"))
    }

    // ─────────── ⑦ Firestore 1MiB 문서 예산 — 설정·API 키가 대화 기록 때문에 실패하지 않는다 ───────────

    @Test
    fun cloudDocBudgetKeepsSettingsAndKeysUnderFirestoreLimitFor1113() {
        assertEquals(1_048_576, CloudDocBudget.FIRESTORE_DOC_LIMIT)
        assertTrue(CloudDocBudget.SAFE_DOC_CHARS < CloudDocBudget.FIRESTORE_DOC_LIMIT)
        assertTrue(CloudDocBudget.SAFE_DOC_CHARS >= 800_000)
        assertEquals(700_000, CloudDocBudget.MAX_HISTORY_BYTES)

        // CloudCrypto "v1:" + Base64(IV12 + ciphertext + tag16) 길이 공식
        assertEquals(3 + ((100 + 12 + 16 + 2) / 3) * 4, CloudDocBudget.encryptedChars(100))
        assertEquals(0, CloudDocBudget.historyBytesBudget(100_000, 100_000))
        assertEquals(0, CloudDocBudget.extrasPlainBytes(0))

        val settingsEnc = CloudDocBudget.encryptedChars(120_000) // 큰 설정+키 평문 120KB
        val extraChars = CloudDocBudget.extrasBudgetChars(settingsEnc)
        val plainBudget = CloudDocBudget.extrasPlainBytes(extraChars)
        // 기본 history 상한은 1.0.112 하드 상한(700KB) 이하이면서 0보다 크다
        val defHist = CloudDocBudget.defaultHistoryBytes()
        assertTrue(defHist in 50_000..700_000)
        // 기본 예산 계산과 실제 계산식이 일치 (설정 예약분 기준)
        assertEquals(defHist, CloudDocBudget.historyBytesBudget(
            CloudDocBudget.DEFAULT_EXTRA_BASE_BYTES,
            CloudDocBudget.extrasPlainBytes(CloudDocBudget.SAFE_DOC_CHARS - CloudDocBudget.SETTINGS_RESERVE_CHARS),
        ))
        // 기본 history 를 실제로 채워도 extras 평문이 예산 안에 들어간다
        val extrasPlain = CloudDocBudget.DEFAULT_EXTRA_BASE_BYTES + CloudDocBudget.escapedBytes(defHist) + 3
        assertTrue("대화 기록을 채워도 extras 평문이 문서 예산 안", extrasPlain <= plainBudget)
        val total = settingsEnc + CloudDocBudget.encryptedChars(extrasPlain)
        assertTrue("설정 암호문 + extras 암호문 합계가 안전 한도 안", CloudDocBudget.fits(settingsEnc, CloudDocBudget.encryptedChars(extrasPlain)))
        assertTrue(total <= CloudDocBudget.SAFE_DOC_CHARS)
        assertFalse(CloudDocBudget.fits(CloudDocBudget.SAFE_DOC_CHARS, 1))

        // 소스 배선: pushSettings 가 enc_payload 길이로 기록 예산을 계산하고, 초과 시 실패를 드러낸다
        val sync = mainSrc("sync/FirebaseSync.kt")
        assertTrue(sync.contains("val extrasBudget = CloudDocBudget.extrasBudgetChars(encPayload.length)"))
        assertTrue(sync.contains("CloudDocBudget.extrasPlainBytes(extrasBudget)"))
        assertTrue(sync.contains("CloudDocBudget.historyBytesBudget(baseBytes, plainBudget)"))
        assertTrue(sync.contains("app.sessionStore.exportJsonForCloud(histBudget)"))
        assertTrue(sync.contains("while (!CloudDocBudget.fits(encPayload.length, encExtras.length) && histBudget > 0 && shrink < 8)"))
        assertTrue(sync.contains("throw IllegalStateException(\"클라우드 문서 용량 초과"))
        // HistoryStore: 기본 exportJsonForCloud 도 문서 예산으로 한 번 더 제한
        val hist = mainSrc("data/HistoryStore.kt")
        assertTrue(hist.contains("val limit = minOf(maxBytes, CloudDocBudget.defaultHistoryBytes())"))
        assertTrue(hist.contains("fun exportJsonForCloud(maxBytes: Int = CLOUD_HISTORY_MAX_BYTES): String"))
        assertEquals(700_000, ChatSessionStore.CLOUD_HISTORY_MAX_BYTES)
    }

    // ─────────── ⑧ 글씨 저대비 가독성 복구 ───────────

    private fun lum(c: Color): Double {
        fun ch(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else Math.pow((d + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val l1 = maxOf(lum(a), lum(b))
        val l2 = minOf(lum(a), lum(b))
        return (l1 + 0.05) / (l2 + 0.05)
    }

    @Test
    fun contrastTokensReadableInDarkAndLightFor1113() {
        // 다크: 배경/카드 어둡게 · 글자 밝게 (회색 위 회색 금지)
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFF1F1F23), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        assertEquals(Color(0xFFC8C8D0), LiquidGlassTokens.DARK_TEXT_SECONDARY)
        assertEquals(Color(0xFFBEBEC8), LiquidGlassTokens.DARK_TEXT_DIM)
        assertEquals(Color(0xFF9C9CA6), LiquidGlassTokens.DARK_TEXT_FAINT)
        // 라이트: 흰 카드 · 진한 글자
        assertEquals(Color(0xFFF4F4F6), LiquidGlassTokens.LIGHT_CANVAS)
        assertEquals(Color(0xFF1C1C1E), LiquidGlassTokens.LIGHT_TEXT)
        assertEquals(Color(0xFF4A4A52), LiquidGlassTokens.LIGHT_TEXT_SECONDARY)
        assertEquals(Color(0xFF55555D), LiquidGlassTokens.LIGHT_TEXT_DIM)
        assertEquals(Color(0xFF686870), LiquidGlassTokens.LIGHT_TEXT_FAINT)
        // 팔레트가 토큰을 그대로 따른다
        assertEquals(LiquidGlassTokens.DARK_CANVAS, DarkNexusPalette.Bg)
        assertEquals(LiquidGlassTokens.DARK_ELEVATED, DarkNexusPalette.Panel)
        assertEquals(LiquidGlassTokens.TEXT_PRIMARY, DarkNexusPalette.Text)
        assertEquals(LiquidGlassTokens.DARK_TEXT_SECONDARY, DarkNexusPalette.Sub)
        assertEquals(LiquidGlassTokens.DARK_TEXT_DIM, DarkNexusPalette.Dim)
        assertEquals(LiquidGlassTokens.DARK_TEXT_FAINT, DarkNexusPalette.Faint)
        assertEquals(LiquidGlassTokens.LIGHT_CANVAS, LightNexusPalette.Bg)
        assertEquals(Color.White, LightNexusPalette.Panel)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT_SECONDARY, LightNexusPalette.Sub)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT_DIM, LightNexusPalette.Dim)
        assertEquals(LiquidGlassTokens.LIGHT_TEXT_FAINT, LightNexusPalette.Faint)

        // 다크 팔레트 대비 — 카드(#1F1F23)와 배경(#141416) 모두에서 WCAG AA 4.5:1 이상
        for ((name, c) in listOf(
            "Text" to DarkNexusPalette.Text, "Sub" to DarkNexusPalette.Sub,
            "Dim" to DarkNexusPalette.Dim, "Faint" to DarkNexusPalette.Faint,
        )) {
            assertTrue("다크 $name on Panel 대비 4.5+ (실제 ${contrast(c, DarkNexusPalette.Panel)})",
                contrast(c, DarkNexusPalette.Panel) >= 4.5)
            assertTrue("다크 $name on Bg 대비 4.5+ (실제 ${contrast(c, DarkNexusPalette.Bg)})",
                contrast(c, DarkNexusPalette.Bg) >= 4.5)
        }
        assertTrue(contrast(DarkNexusPalette.Text, DarkNexusPalette.Panel) >= 7.0)
        // 옛 저대비 회색(#4F4F55 · #5A5A60 · #6E6E74)보다 확실히 밝다
        assertTrue(lum(DarkNexusPalette.Faint) > lum(Color(0xFF5A5A60)))
        assertTrue(lum(DarkNexusPalette.Dim) > lum(Color(0xFF6E6E74)))

        // 라이트 팔레트 대비 — 흰 카드와 #F4F4F6 배경 모두에서 4.5:1 이상
        for ((name, c) in listOf(
            "Text" to LightNexusPalette.Text, "Sub" to LightNexusPalette.Sub,
            "Dim" to LightNexusPalette.Dim, "Faint" to LightNexusPalette.Faint,
        )) {
            assertTrue("라이트 $name on Panel 대비 4.5+ (실제 ${contrast(c, LightNexusPalette.Panel)})",
                contrast(c, LightNexusPalette.Panel) >= 4.5)
            assertTrue("라이트 $name on Bg 대비 4.5+ (실제 ${contrast(c, LightNexusPalette.Bg)})",
                contrast(c, LightNexusPalette.Bg) >= 4.5)
        }
        assertTrue(contrast(LightNexusPalette.Faint, LightNexusPalette.Bg) >= 4.5)

        // 유리 표면 위 보조 텍스트 알파도 올렸다 (0.62/0.40/0.28 → 0.86/0.72/0.58)
        assertTrue(LiquidGlassTokens.TEXT_SECONDARY_ALPHA >= 0.80f)
        assertTrue(LiquidGlassTokens.TEXT_DIM_ALPHA >= 0.70f)
        assertTrue(LiquidGlassTokens.TEXT_FAINT_ALPHA >= 0.55f)

        // AmbientBackdrop: 우측 하단 회색 글로우 알파 대폭 축소
        val g = mainSrc("ui/LiquidGlass.kt")
        val ambient = g.substring(g.indexOf("fun AmbientBackdrop("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(ambient.contains("val a1 = (if (dark) 0.22f else 0.12f) * bright"))
        assertTrue(ambient.contains("val a2 = (if (dark) 0.16f else 0.08f) * bright"))
        assertTrue(ambient.contains("val a3 = (if (dark) 0.12f else 0.06f) * bright"))
        assertFalse("옛 밝은 광원 알파 제거", ambient.contains("if (dark) 0.62f else 0.34f"))
        assertFalse(ambient.contains("if (dark) 0.54f else 0.30f"))
    }

    // ─────────── ⑨ 이전 버전 불변식 보존 + 버전·README ───────────

    @Test
    fun oldInvariantsPreservedFor1113() {
        // 1.0.112 — 채팅 배치 토큰 · 진짜 R/G/B 색분산 · Barge-in 300ms · 문장 병합 TTS
        assertEquals(52, ChatTypography.HEADER_HEIGHT_DP)
        assertEquals(760, ChatTypography.READING_MAX_WIDTH_DP)
        assertEquals(0.85f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.0001f)
        assertEquals(0.75f, LiquidGlassTokens.REFRACTION_STRENGTH, 0.0001f)
        assertTrue(LIQUID_GLASS_AGSL.contains("half4 sR = content.eval(uvR);"))
        assertFalse(LIQUID_GLASS_AGSL.contains("prismRainbow"))
        assertEquals(300L, BargeInGate.START_GRACE_MS)
        assertEquals(40, VoiceTuning.NATURAL_MIN_CHARS)
        // 1.0.111 — 스크롤 엣지 페이드 토큰
        assertEquals(116.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_TOP)
        assertEquals(172.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM)
        // 1.0.110 — 두꺼운 베벨 굴절
        // 1.0.116 — 중앙 확대 제거 · 테두리 베벨 pow(max(t,0.0001),3.0) 굽힘
        assertTrue(LIQUID_GLASS_AGSL.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float zoom = 1.0;"))
        assertFalse(LIQUID_GLASS_AGSL.contains("centerZoom = mix("))
        // 1.0.109 — uniform 선행 호출
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        for (name in listOf("\"resolution\"", "\"touchPos\"", "\"rippleProgress\"", "\"cornerRadius\"", "\"refractionBand\"", "\"refractionStrength\"", "\"chromaticStrength\"", "\"specularStrength\"", "\"causticStrength\"")) {
            assertTrue("$name 선행 호출", cache.indexOf("setFloatUniform($name") in 1 until createIdx)
        }
        // 1.0.107 — 3대 구조적 불변식
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        // 빈 새 대화 숨김 · 삭제 확인 팝업 유지
        val empty = ChatSession(id = 1L, title = "새 대화", messages = emptyList(), createdAt = t0, updatedAt = t0)
        val withMsg = ChatSession(id = 2L, title = "수학", messages = listOf(m(1L, Role.USER, "안녕", t0)), createdAt = t0, updatedAt = t0)
        assertEquals(listOf(2L), com.nexus.agent.data.visibleSidebarSessions(listOf(empty, withMsg)).map { it.id })
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("DeleteGuard.ask(\"대화를 삭제할까요?\""))
    }

    @Test
    fun versionBumpedTo1113AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(124, code)
        assertTrue(props.contains("versionName=1.0.124"))
        assertEquals(124, BuildConfig.VERSION_CODE)
        assertEquals("1.0.124", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.113"))
        assertTrue(readme.indexOf("## NOX 1.0.113") < readme.indexOf("## NOX 1.0.112"))
        assertTrue(readme.contains("Version1113Test.kt"))
        assertTrue(readme.contains("SessionTombstones"))
        assertTrue(readme.contains("deletedSessionsJson"))
        assertTrue(readme.contains("CloudSettingsGuard"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1113Test.kt").isFile)
        for (v in listOf("## NOX 1.0.112", "## NOX 1.0.111", "## NOX 1.0.110", "## NOX 1.0.109", "## NOX 1.0.107")) {
            assertTrue("README 에 $v 섹션 유지", readme.contains(v))
        }
    }
}
