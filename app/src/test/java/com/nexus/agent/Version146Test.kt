package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.VideoChat
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.CrashLog
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.UniqueIds
import com.nexus.agent.device.NoticeRules
import com.nexus.agent.device.NoxNotice
import com.nexus.agent.device.NoxNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.46 —
 * ① 카톡식 읽음 `1`·`방금 읽음` 말풍선 바닥 라인 정렬 (HomeScreen · AutomationScreen)
 * ② UI 전반의 이미지·동영상·코딩·블래키 예시 문구 전면 제거
 * ③ 최근 대화 최신순 정렬 + 이미지·동영상 스튜디오 즉시 touch + 백그라운드 완료가 순서를 뒤집지 않음
 * ④ 작업 중에도 사이드바 `새 대화`·최근 대화 선택 가능 + 안전한 전환/취소
 * ⑤ 앱 강제 종료(크래시) 방어 — UniqueIds·LazyColumn 인덱스 키·CoroutineExceptionHandler·last_crash.txt
 * ⑥ 알림 브리핑은 15분 넘게 안 지운 놓친 중요 알림만 (실시간 브리핑 금지 · 광고/시스템/진행 중 제외)
 * ⑦ 버전 46
 */
class Version146Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun mediaSrc() = src("src/main/java/com/nexus/agent/ui/MediaScreens.kt")
    private fun autoSrc() = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")
    private fun notifSrc() = src("src/main/java/com/nexus/agent/device/NoxNotificationListener.kt")

    // ─────────── 1. 읽음 `1` 말풍선 바닥 정렬 ───────────

    @Test fun readReceiptSitsOnBubbleBottomLineNotFloatingAbove() {
        val h = homeSrc()
        val userStart = h.indexOf("Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {")
        val userEnd = h.indexOf("Role.NEXUS -> {", userStart)
        assertTrue("HomeScreen 사용자 말풍선 블록을 찾는다", userStart > 0 && userEnd > userStart)
        val user = h.substring(userStart, userEnd)
        // 메타 줄(읽음 `1` + 시각)과 말풍선을 같은 Bottom 정렬 Row 에 넣는다
        assertTrue(user.contains("Row(verticalAlignment = Alignment.Bottom)"))
        assertTrue(user.contains("horizontalArrangement = Arrangement.spacedBy(3.dp)"))
        assertTrue(user.contains("modifier = Modifier.padding(end = 6.dp, bottom = 2.dp)"))
        val timeIdx = user.indexOf("Text(formatChatTime(item.time)")
        val bubbleIdx = user.indexOf(".background(NexusColors.UserBubble)")
        val replyIdx = user.indexOf("MiniAction(Glyph.REPLY, \"답장\")")
        assertTrue("읽음 표시·시각은 말풍선 왼쪽(앞)에 온다", timeIdx in 0 until bubbleIdx)
        assertTrue("답장·반응 버튼은 말풍선 아래 줄로 분리한다", replyIdx > bubbleIdx)
        // 예전처럼 읽음 표시를 padding(bottom = 1.dp) 로 시각 위에 쌓아 붕 띄우지 않는다
        assertFalse(user.contains("modifier = Modifier.padding(bottom = 1.dp)"))
        assertTrue(h.contains("ReadReceipts.isUnreadLabel(item.unreadCount)"))

        // 자동화 단톡방 TeamUserBubble 도 같은 바닥 정렬
        val a = autoSrc()
        val ts = a.indexOf("private fun TeamUserBubble(")
        val te = a.indexOf("/** AI 역할 메시지", ts)
        assertTrue(ts > 0 && te > ts)
        val body = a.substring(ts, te)
        assertTrue(body.contains("Row(verticalAlignment = Alignment.Bottom)"))
        assertTrue(body.contains("horizontalArrangement = Arrangement.spacedBy(3.dp)"))
        assertTrue(body.contains("modifier = Modifier.padding(end = 6.dp, bottom = 2.dp)"))
        val aTime = body.indexOf("Text(formatChatTime(time)")
        val aBubble = body.indexOf(".background(NexusColors.UserBubble)")
        val aReply = body.indexOf("MiniAction(Glyph.REPLY, \"답장\")")
        assertTrue(aTime in 0 until aBubble)
        assertTrue(aReply > aBubble)
        assertTrue(body.contains("ReadReceipts.groupBubbleLabel(unreadCount, justReadAt, nowMs)"))
    }

    // ─────────── 2. UI 예시·블래키 문구 전면 제거 ───────────

    @Test fun uiHasNoExamplePromptsOrBlahkey() {
        val h = homeSrc()
        val m = mediaSrc()
        val p = src("src/main/java/com/nexus/agent/ui/ProjectsScreen.kt")
        for ((name, text) in listOf("HomeScreen" to h, "MediaScreens" to m, "ProjectsScreen" to p)) {
            assertFalse("$name 에 '블래키' 예시 문구가 남으면 안 된다", text.contains("블래키"))
        }
        for ((name, text) in listOf("HomeScreen" to h, "MediaScreens" to m, "ProjectsScreen" to p)) {
            assertFalse("$name 에 '예: ' 예시 문구가 남으면 안 된다", text.contains("예: "))
        }
        assertFalse(m.contains("우주복 입은 고양이"))
        assertFalse(m.contains("suggestions"))
        assertFalse(m.contains("비 젖은 미래 도시"))

        // 깔끔한 중립 안내만 남는다
        assertTrue(h.contains("imageMode -> \"무엇이든 그려보세요\""))
        assertTrue(h.contains("videoMode -> \"무엇을 영상으로 만들어볼까요?\""))
        assertTrue(h.contains("codingMode -> \"무엇을 만들어 볼까요?\""))
        assertTrue(h.contains("writingMode -> \"무엇을 써 볼까요?\""))
        assertTrue(h.contains("learningMode -> \"무엇을 함께 공부해볼까요?\""))
        assertTrue(m.contains("placeholder = \"무엇을 그려볼까요?\""))
        assertTrue(m.contains("placeholder = \"무엇을 영상으로 만들어볼까요?\""))
        assertTrue(m.contains("ImageEmptyState(") && m.contains("VideoEmptyState("))
        assertEquals("무엇을 영상으로 만들어볼까요?", VideoChat.PLACEHOLDER)

        // Prompt 지침도 중립화 — AI 가 블래키를 연상하지 않게
        assertFalse(Prompt.SYSTEM.contains("블래키"))
        assertFalse(Prompt.SYSTEM.contains("피카츄"))
        assertTrue(Prompt.SYSTEM.contains("유명 캐릭터·포켓몬·브랜드 등 고유명사"))
    }

    // ─────────── 3. 최근 대화 최신순 정렬 · 이미지/동영상 즉시 맨 위 ───────────

    @Test fun recentConversationsAlwaysSortedNewestFirstAndImageChatTouchesTop() {
        val t = 1_700_000_000_000L
        val coding = ChatSession(id = 1L, title = "마인크래프트 만들어줘", messages = emptyList(), createdAt = t, updatedAt = t, mode = ChatSession.MODE_CODING)
        val image = ChatSession(id = 2L, title = "우주복 입은 고양이", messages = emptyList(), createdAt = t + 5_000L, updatedAt = t + 5_000L, mode = ChatSession.MODE_IMAGE)
        // 더 최근에 만든 이미지 대화가 위에 온다
        assertEquals(listOf(2L, 1L), SessionCodec.sort(listOf(coding, image)).map { it.id })
        assertEquals(listOf(2L, 1L), SessionCodec.sort(listOf(image, coding)).map { it.id })

        // updatedAt 이 같으면 더 늦게 만든/갱신한 쪽(createdAt·id)이 위
        val older = coding.copy(id = 10L, updatedAt = t + 9_000L, createdAt = t)
        val newer = image.copy(id = 11L, updatedAt = t + 9_000L, createdAt = t + 5_000L)
        assertEquals(listOf(11L, 10L), SessionCodec.sort(listOf(older, newer)).map { it.id })

        // 같은 id 중복 방어(사이드바 LazyColumn 중복 키 크래시 방지)
        val deduped = SessionCodec.sort(listOf(image, image.copy(title = "중복")))
        assertEquals(1, deduped.size)
        assertEquals("우주복 입은 고양이", deduped[0].title)

        // AI 답변이 늦게 끝나도(touch=false) 다른 방의 순서를 뒤집지 않는다 — 소스 불변식
        val e = engineSrc()
        assertTrue(e.contains("private fun persistCurrentSession(titleHint: String? = null, touch: Boolean = true)"))
        assertTrue(e.contains("val stamp = if (touch) now else cur.updatedAt"))
        assertTrue(e.contains("persistCurrentSession(touch = item.role == Role.USER)"))
        assertTrue(e.contains("persistCurrentSession(touch = false)"))

        // 이미지·동영상 스튜디오는 새 메시지 전송·생성 완료 순간 ChatSessionStore.touch 로 맨 위로 올린다
        val ic = src("src/main/java/com/nexus/agent/agent/ImageChat.kt")
        val vc = src("src/main/java/com/nexus/agent/agent/VideoChat.kt")
        assertTrue(ic.contains("app.sessionStore.touch(it, System.currentTimeMillis())"))
        assertTrue(vc.contains("app.sessionStore.touch(it, System.currentTimeMillis())"))

        val hist = historySrc()
        assertTrue(hist.contains("val ORDER: Comparator<ChatSession> = compareByDescending<ChatSession> { it.updatedAt }"))
        assertTrue(hist.contains("fun sort(sessions: List<ChatSession>): List<ChatSession> = sessions.distinctBy { it.id }.sortedWith(ORDER)"))
        assertTrue(hist.contains("fun touch(id: Long, now: Long = System.currentTimeMillis()): ChatSession?"))
        assertTrue(hist.contains("val merged = listOf(session) + cur.filterNot { it.id == session.id }"))
        // 오래된 대화 불러오기·신규 생성·백그라운드 생성 모두 정렬 헬퍼를 거친다
        assertTrue(hist.contains("_sessions.value = SessionCodec.sort(listOf(s) + _sessions.value)"))
        assertTrue(hist.contains("_sessions.value = SessionCodec.sort(merged).take(100)"))
    }

    // ─────────── 4. 작업 중에도 사이드바 대화 전환·새 대화 ───────────

    @Test fun sidebarNewChatAndSelectWorkEvenWhileRunning() {
        val h = homeSrc()
        // 사이드바 잠금 제거
        assertFalse(h.contains("SidebarRow(Glyph.PLUS, \"새 대화\", enabled = !running"))
        assertTrue(h.contains("SidebarRow(Glyph.PLUS, \"새 대화\", onClick = onNew)"))
        assertFalse(h.contains(".clickable(enabled = !running) { onSelect(s) }"))
        assertTrue(h.contains(".clickable { onSelect(s) }"))
        // 상단 ＋ 새 대화도 잠금 해제
        assertTrue(h.contains("newEnabled = true"))
        // openSessionFromList 의 running 가드 제거
        val os = h.indexOf("internal fun openSessionFromList(")
        val osEnd = h.indexOf("\n}\n", os)
        assertTrue(os > 0 && osEnd > os)
        val osBody = h.substring(os, osEnd)
        assertFalse(osBody.contains("app.agent.state.value.running"))

        // MainActivity 쪽 가드 제거
        val ma = mainSrc()
        assertFalse(ma.contains("if (!state.running && chat.any { it.role == Role.USER }) app.agent.newSession()"))
        assertTrue(ma.contains("if (state.running || chat.any { it.role == Role.USER }) app.agent.newSession()"))

        // AgentEngine: 작업 중 전환 허용 + 새 방 ID 먼저 + 이전 방 작업 취소/귀속
        val e = engineSrc()
        for (fn in listOf("fun newSession(", "fun newLocalChat()", "fun switchSession(id: Long)")) {
            val i = e.indexOf(fn)
            assertTrue("$fn 를 찾는다", i > 0)
            val head = e.substring(i, i + 500)
            assertFalse("$fn 에 작업 중 잠금(if (_state.value.running) return false)이 남으면 안 된다", head.contains("if (_state.value.running) return false"))
            // 1.0.49 — 방을 옮겨도 진행 중인 작업을 취소하지 않는다 (중지 버튼을 눌렀을 때만 취소)
            assertFalse("$fn 는 다른 방 작업을 취소하지 않는다", head.contains("cancelRunningForSwitch()"))
        }
        assertFalse(e.contains("private fun cancelRunningForSwitch()"))
        assertTrue(e.contains("private val sessionJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()"))
        assertTrue(e.contains("private val callSessionId = ThreadLocal<Long>()"))
        assertTrue(e.contains("callSessionId.asContextElement("))
        assertTrue(e.contains("private fun isStaleBackgroundCall(): Boolean"))
        assertTrue(e.contains("private fun appendToStoredSession(sessionId: Long, item: ChatItem)"))
        assertTrue(e.contains("if (isStaleBackgroundCall()) return"))
        assertTrue(e.contains("appendToStoredSession(sid, item)"))
    }

    // ─────────── 5. 앱 강제 종료(크래시) 방어 3종 ───────────

    @Test fun uniqueIdsLazyKeysAndCrashDefenses() {
        // UniqueIds: 같은 1ms 에 여러 번 불러도 항상 1 이상 증가하며 절대 겹치지 않는다
        val fixed = 1_000_000L
        UniqueIds.ensureAbove(0L)
        val ids = (1..2000).map { UniqueIds.next(fixed) }
        assertEquals(ids.size, ids.toSet().size)
        ids.zipWithNext().forEach { (a, b) -> assertTrue("단조 증가여야 한다 ($a → $b)", b > a) }
        UniqueIds.ensureAbove(9_000_000_000_000L)
        assertTrue(UniqueIds.next(fixed) > 9_000_000_000_000L)

        // ChatItem.id 기본값은 연속 생성에도 겹치지 않는다 (copy 는 id 유지)
        val items = (1..1000).map { ChatItem(Role.USER, "메시지 $it") }
        assertEquals(1000, items.map { it.id }.toSet().size)
        assertTrue(items.zipWithNext().all { (a, b) -> b.id > a.id })
        assertEquals(items[0].id, items[0].copy(text = "바꿈").id)

        // ChatSession JSON 라운드트립 — 메시지 id 보존
        val session = ChatSession(id = 7L, title = "t", messages = items.take(3), createdAt = 1L, updatedAt = 2L)
        val back = ChatSession.fromJson(session.toJson())
        assertEquals(items.take(3).map { it.id }, back.messages.map { it.id })
        val hist = historySrc()
        assertTrue(hist.contains(".put(\"id\", m.id)"))
        assertTrue(hist.contains("id = m.optLong(\"id\", 0L).takeIf { it > 0L } ?: UniqueIds.next()"))
        assertTrue(hist.contains("private fun nextId(): Long = UniqueIds.next()"))

        // LazyColumn 키 중복 방어 (인덱스 + 고유 id 포함)
        val h = homeSrc()
        val m = mediaSrc()
        val a = autoSrc()
        // 1.0.61 — key 는 세션ID_메시지ID 로 고정 (인덱스·time 제거)
        assertTrue(h.contains("key = { _, it -> \"\${sessionId}_\${it.id}\" }"))
        assertTrue(h.contains("itemsIndexed(sessions, key = { i, s -> \"\${s.id}_\$i\" })"))
        assertTrue(m.contains("key = { i, it -> \"\${i}_\${it.id}_\${it.time}\" }"))
        assertTrue(a.contains("key = { i, m -> \"team-\${session.id}-\$i-\${m.id}\" }"))
        // TeamMessage decode fallback 도 고유 id 발급
        val team = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
        assertTrue(team.contains("?: com.nexus.agent.data.UniqueIds.next()"))

        // CoroutineExceptionHandler + 전역 UncaughtExceptionHandler + last_crash.txt
        val app = appSrc()
        assertTrue(app.contains("CoroutineExceptionHandler"))
        assertTrue(app.contains("private val appCrashHandler = CoroutineExceptionHandler"))
        assertTrue(app.contains("CoroutineScope(SupervisorJob() + Dispatchers.Default + appCrashHandler)"))
        assertTrue(app.contains("Thread.setDefaultUncaughtExceptionHandler"))
        assertTrue(app.contains("Thread.getDefaultUncaughtExceptionHandler()"))
        assertTrue(app.contains("CrashLog.write(filesDir, CrashLog.format("))
        assertEquals("last_crash.txt", CrashLog.FILE_NAME)
        val tmp = File(System.getProperty("java.io.tmpdir") ?: ".", "nox-test-${System.nanoTime()}").apply { mkdirs() }
        val text = CrashLog.format("coroutine", IllegalStateException("boom"), now = 1_700_000_000_000L, threadName = "DefaultDispatcher-worker-1")
        assertTrue(text.contains("boom"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("coroutine"))
        assertTrue(text.contains("DefaultDispatcher-worker-1"))
        assertTrue(CrashLog.write(tmp, text))
        assertTrue(File(tmp, "last_crash.txt").readText().contains("boom"))
        assertEquals(text, CrashLog.read(tmp))
        tmp.deleteRecursively()
    }

    // ─────────── 6. 알림 브리핑 = 놓친 알림만 15분 뒤 ───────────

    @Test fun missedNotificationBriefingOnlyAfterDelayAndNotDismissed() {
        // 중요 알림 판정: 광고·시스템·진행 중·그룹 요약 제외
        assertTrue(NoticeRules.isImportant("com.kakao.talk", "엄마", "밥 먹어"))
        assertTrue(NoticeRules.isImportant("com.google.android.gm", "새 메일", "본문"))
        assertFalse(NoticeRules.isImportant("com.kakao.talk", "신상품 할인 광고", "지금 만나 보세요"))
        assertFalse(NoticeRules.isImportant("com.android.systemui", "새 메일", "시스템"))
        assertFalse(NoticeRules.isImportant("com.kakao.talk", "음악", "재생 중", ongoing = true))
        assertFalse(NoticeRules.isImportant("com.google.android.gm", "메일 요약", "본문", groupSummary = true))

        val now = 10_000_000_000L
        assertEquals(15 * 60_000L, NoticeRules.BRIEFING_DELAY_MS)
        val fresh = NoxNotice("com.google.android.gm", "Gmail", "새 메일", "본문", now - 5 * 60_000L, true, key = "k-fresh")
        val old = NoxNotice("com.kakao.talk", "카카오톡", "엄마", "밥 먹어", now - 20 * 60_000L, true, key = "k-old")
        val dismissed = old.copy(key = "k-dismissed", dismissed = true)
        val briefed = old.copy(key = "k-briefed", briefed = true)
        val list = listOf(fresh, old, dismissed, briefed)

        // 15분이 지난 미확인 알림만 due
        assertEquals(listOf("k-old"), NoticeRules.dueForBriefing(list, now).map { it.key })
        assertTrue("15분이 안 지난 알림은 아직 브리핑하지 않는다", NoticeRules.dueForBriefing(list, now - 6 * 60_000L).isEmpty())
        // 브리핑한 알림은 briefed 로 표시해 다시 반복하지 않는다
        val marked = NoticeRules.markBriefed(list, NoticeRules.dueForBriefing(list, now))
        assertTrue(marked.first { it.key == "k-old" }.briefed)
        assertTrue(NoticeRules.dueForBriefing(marked, now).isEmpty())
        // 사용자가 지운 알림은 dismissed 로 제외
        val dd = NoticeRules.markDismissed(list, "k-old")
        assertTrue(dd.first { it.key == "k-old" }.dismissed)
        assertTrue(NoticeRules.dueForBriefing(dd, now).isEmpty())
        // 같은 key 알림 갱신은 교체
        assertEquals(1, NoticeRules.upsert(listOf(old), old.copy(title = "엄마2"), 50).size)
        // 놓친 알림 요약문
        val md = NoticeRules.missedDigest(NoticeRules.dueForBriefing(list, now))
        assertTrue(md.contains("카카오톡"))
        assertTrue(md.contains("엄마"))
        assertTrue(NoticeRules.missedDigest(emptyList()).contains("놓친 중요 알림이 없어요"))

        // 리스너 런타임: flushDue 가 15분 지난 알림만 1회 발행, 지운 알림은 제외
        NoxNotificationListener.clear()
        NoxNotificationListener.record(old)
        assertTrue(NoxNotificationListener.flushDue(now).any { it.key == "k-old" })
        assertTrue("이미 브리핑한 알림은 다시 나오지 않는다", NoxNotificationListener.flushDue(now).isEmpty())
        NoxNotificationListener.record(fresh)
        assertTrue("5분 지난 알림은 아직 브리핑하지 않는다", NoxNotificationListener.flushDue(now).isEmpty())
        NoxNotificationListener.record(old.copy(key = "k-gone", postedAt = now - 30 * 60_000L))
        NoxNotificationListener.dismiss("k-gone")
        assertTrue("사용자가 지운 알림은 브리핑하지 않는다", NoxNotificationListener.flushDue(now).isEmpty())
        NoxNotificationListener.clear()

        // 소스 불변식: 실시간 발행 금지 · onNotificationRemoved · 제외 필터 · 1분 주기 확인
        val n = notifSrc()
        val posted = n.indexOf("override fun onNotificationPosted(")
        val removed = n.indexOf("override fun onNotificationRemoved(")
        assertTrue(posted > 0 && removed > posted)
        val postedBody = n.substring(posted, removed)
        assertFalse("도착 즉시 importantFlow 로 발행하지 않는다", postedBody.contains("_important.tryEmit("))
        assertTrue(postedBody.contains("if (ongoing) return"))
        assertTrue(postedBody.contains("if (summary) return"))
        assertTrue(postedBody.contains("NoticeRules.isAdOrSystem(pkg, title, text)"))
        assertTrue(n.contains("override fun onNotificationRemoved(sbn: StatusBarNotification?)"))
        assertTrue(n.contains("fun dismiss(key: String)"))
        assertTrue(n.contains("fun flushDue(now: Long = System.currentTimeMillis())"))
        assertTrue(n.contains("fun missedDigest("))

        val app = appSrc()
        assertTrue(app.contains("NoxNotificationListener.flushDue()"))
        assertTrue(app.contains("delay(60_000L)"))
        assertTrue(app.contains("NoxNotificationListener.importantFlow.collect"))
        assertTrue(engineSrc().contains("🔔 놓친 알림"))
        assertTrue(Prompt.SYSTEM.contains("놓친 알림"))
    }

    // ─────────── 7. 버전 46 ───────────

    @Test fun versionBumpedTo146() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 46 이상이어야 한다 (실제 $code)", code >= 46)
        assertTrue(Regex("versionName=1\\.0\\.(4[6-9]|[5-9]\\d|\\d{3,})").containsMatchIn(props))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.46"))
        assertTrue(readme.contains("UniqueIds"))
        assertTrue(readme.contains("last_crash.txt"))
        assertTrue(readme.contains("놓친 알림"))
        assertTrue(readme.contains("SessionCodec.ORDER"))
    }
}
