package com.nexus.agent

import com.nexus.agent.agent.ArtifactRoute
import com.nexus.agent.agent.ArtifactRouting
import com.nexus.agent.agent.ReplyHistory
import com.nexus.agent.agent.ReplyPolicy
import com.nexus.agent.agent.Role
import com.nexus.agent.data.Settings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.97 — 💬 아티팩트 오류 수정 오전송 수리 · 카톡식 답장 헤드업 알림
 *
 *  ① ArtifactRouting — 요청한 아티팩트 방으로만 라우팅 · 다른 방이면 switchSession 필요 · team 방/없는 방 차단
 *  ② ReplyPolicy.shouldNotify — 포그라운드 같은 방 스킵 · 다른 방/백그라운드 발송 · quickAck/USER/SYSTEM/통화 중 제외 · 기본값 true
 *  ③ ReplyPolicy.cleanPreview · notificationId · ReplyHistory 3개 스택
 *  ④ MessagingStyle · IMPORTANCE_HIGH · EXTRA_SESSION_ID · addChat 알림 배선 · MainActivity 알림 탭 이동
 *  ⑤ callSessionId 바인딩 · launchProcessing(sid) · ArtifactViewer sessionId 전달 · ChatCodeCard/자동화 방 id
 *  ⑥ 버전 97 / 1.0.97 · README ## NOX 1.0.97
 */
class Version197Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")

    // ─────────── ① ArtifactRouting ───────────

    private val homeRooms = listOf(1L to "general", 2L to "coding", 9L to "team")

    @Test
    fun artifactFixRoutesToOriginalRoomAndSwitchesWhenNeeded() {
        // 방 1을 보고 있는데 방 2의 아티팩트를 고치라고 하면 반드시 방 2로 전환 후 보낸다
        val r = ArtifactRouting.resolve(2L, 1L, homeRooms)
        assertTrue(r is ArtifactRoute.Use)
        r as ArtifactRoute.Use
        assertEquals(2L, r.sessionId)
        assertTrue(r.switchNeeded)

        // 이미 그 방을 보고 있으면 전환 불필요
        val same = ArtifactRouting.resolve(2L, 2L, homeRooms) as ArtifactRoute.Use
        assertEquals(2L, same.sessionId)
        assertFalse(same.switchNeeded)

        // 방 id 가 없으면(null) 지금 보고 있는 방으로
        val fallback = ArtifactRouting.resolve(null, 1L, homeRooms) as ArtifactRoute.Use
        assertEquals(1L, fallback.sessionId)
        assertFalse(fallback.switchNeeded)

        // 다른 방(1)에서 방 2를 열었고 그 사이 활성 방이 바뀐 경우에도 sessionId 를 우선한다
        val fromOther = ArtifactRouting.resolve(2L, 1L, homeRooms) as ArtifactRoute.Use
        assertEquals(2L, fromOther.sessionId)
        assertTrue(fromOther.switchNeeded)
    }

    @Test
    fun artifactFixBlocksTeamRoomAndNeverLeaksToActiveHomeRoom() {
        // 자동화 협업실(mode="team") 방 9 — 지금 보고 있는 홈 방 1로 조용히 새면 안 된다
        val team = ArtifactRouting.resolve(9L, 1L, homeRooms)
        assertTrue(team is ArtifactRoute.Blocked)
        assertEquals(ArtifactRouting.TEAM_BLOCK_MESSAGE, (team as ArtifactRoute.Blocked).message)

        // 활성 방 자체가 team 이면(비정상 상태) 역시 막는다
        val activeTeam = ArtifactRouting.resolve(null, 9L, homeRooms)
        assertTrue(activeTeam is ArtifactRoute.Blocked)

        // 없는 방 id — 엉뚱한 방으로 보내지 않고 막는다
        val missing = ArtifactRouting.resolve(777L, 1L, homeRooms)
        assertTrue(missing is ArtifactRoute.Blocked)
        assertEquals(ArtifactRouting.MISSING_BLOCK_MESSAGE, (missing as ArtifactRoute.Blocked).message)

        // 방 id 도 활성 방도 없음
        assertTrue(ArtifactRouting.resolve(null, null, homeRooms) is ArtifactRoute.Blocked)
        assertTrue(ArtifactRouting.resolve(0L, 1L, homeRooms) is ArtifactRoute.Blocked)
    }

    // ─────────── ② ReplyPolicy.shouldNotify ───────────

    private fun should(
        enabled: Boolean = true,
        role: Role = Role.NEXUS,
        quickAck: Boolean = false,
        call: Boolean = false,
        fg: Boolean = false,
        sameChat: Boolean = false,
        sid: Long = 1L,
        perm: Boolean = true,
    ) = ReplyPolicy.shouldNotify(enabled, role, quickAck, call, fg, sameChat, sid, perm)

    @Test
    fun replyNotifyPolicyForegroundSameChatAndBackground() {
        // 앱 포그라운드 + 그 방을 보고 있음 → 카톡처럼 안 띄움
        assertFalse(should(fg = true, sameChat = true))
        // 백그라운드(화면 꺼짐·다른 앱) → 띄움
        assertTrue(should(fg = false, sameChat = false))
        assertTrue(should(fg = false, sameChat = true))
        // 앱 포그라운드지만 다른 채팅방/다른 화면을 보고 있음 → 띄움
        assertTrue(should(fg = true, sameChat = false))
    }

    @Test
    fun replyNotifyPolicyExcludesNonAnswersAndDisabledStates() {
        // Role.USER / SYSTEM · 착수 퀵애크는 답장 알림이 아니다
        assertFalse(should(role = Role.USER))
        assertFalse(should(role = Role.SYSTEM))
        assertFalse(should(quickAck = true))
        // 통화 중 · 설정 꺼짐 · 권한 없음 · 잘못된 방 id
        assertFalse(should(call = true))
        assertFalse(should(enabled = false))
        assertFalse(should(perm = false))
        assertFalse(should(sid = 0L))
        assertFalse(should(sid = -1L))
        // 실제 NOX 본 답변 + 백그라운드 → 발송
        assertTrue(should(sid = 42L))
    }

    @Test
    fun replyNotifyDefaultsAndChannelConstants() {
        assertEquals("nox_reply", ReplyPolicy.CHANNEL_ID)
        assertEquals("nox_replies", ReplyPolicy.GROUP_KEY)
        assertEquals("com.nexus.agent.extra.REPLY_SESSION_ID", ReplyPolicy.EXTRA_SESSION_ID)
        assertEquals(3, ReplyPolicy.MAX_STACK)
        assertTrue(Settings.REPLY_NOTIFICATIONS_DEFAULT)
        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var replyNotifications: Boolean"))
        assertTrue(settings.contains("p.getBoolean(\"reply_notifications\", REPLY_NOTIFICATIONS_DEFAULT)"))
        assertTrue(settings.contains("const val REPLY_NOTIFICATIONS_DEFAULT = true"))
        // 기존 설정(알림 감시 등)은 그대로 유지
        assertTrue(settings.contains("var notificationWatch: Boolean"))
        assertTrue(settings.contains("NOTIFICATION_WATCH_DEFAULT = true"))
    }

    // ─────────── ③ 미리보기 · 알림 id · 스택 ───────────

    @Test
    fun replyPreviewCleansMarkdownCodeAndTags() {
        val raw = "[mood:smile]<audio src=\"x\">안녕!</audio>\n```kotlin\nfun main() {}\n```\n**굵게** [링크](https://example.com) `코드`"
        val p = ReplyPolicy.cleanPreview(raw)
        assertFalse(p.contains("mood"))
        assertFalse(p.contains("<audio"))
        assertFalse(p.contains("```"))
        assertFalse(p.contains("https://"))
        assertTrue(p.contains("[코드]"))
        assertTrue(p.contains("안녕!"))
        assertTrue(p.contains("굵게"))
        assertTrue(p.contains("링크"))
        assertTrue(p.contains("코드"))
        assertFalse(p.contains("\n"))

        val tts = "[tts_script]숨은 대본[/tts_script]화면에 보이는 답"
        assertEquals("화면에 보이는 답", ReplyPolicy.cleanPreview(tts))

        val long = "가".repeat(300)
        val cut = ReplyPolicy.cleanPreview(long)
        assertTrue(cut.length <= ReplyPolicy.PREVIEW_MAX)
        assertTrue(cut.endsWith("…"))
        assertEquals("", ReplyPolicy.cleanPreview("   "))
    }

    @Test
    fun replyNotificationIdIsStableAndSessionDistinct() {
        assertEquals(ReplyPolicy.notificationId(7L), ReplyPolicy.notificationId(7L))
        assertNotEquals(ReplyPolicy.notificationId(7L), ReplyPolicy.notificationId(8L))
        assertEquals(ReplyPolicy.notificationId(5L), ReplyPolicy.notificationId((1L shl 32) or 5L) xor 1)
    }

    @Test
    fun replyHistoryStacksLatestThreePerSession() {
        ReplyHistory.clearAll()
        ReplyHistory.push(1L, ReplyHistory.Line("첫째", 1L))
        ReplyHistory.push(1L, ReplyHistory.Line("둘째", 2L))
        ReplyHistory.push(1L, ReplyHistory.Line("셋째", 3L))
        ReplyHistory.push(1L, ReplyHistory.Line("넷째", 4L))
        val lines = ReplyHistory.snapshot(1L)
        assertEquals(listOf("둘째", "셋째", "넷째"), lines.map { it.text })
        // 다른 방은 따로 쌓인다
        ReplyHistory.push(2L, ReplyHistory.Line("다른 방", 5L))
        assertEquals(1, ReplyHistory.snapshot(2L).size)
        assertEquals(3, ReplyHistory.snapshot(1L).size)
        ReplyHistory.clear(1L)
        assertTrue(ReplyHistory.snapshot(1L).isEmpty())
        assertTrue(ReplyHistory.snapshot(2L).isNotEmpty())
        ReplyHistory.clearAll()
    }

    // ─────────── ④ 알림 배선 ───────────

    @Test
    fun replyNotifierUsesHighChannelMessagingStyleAndSessionIntent() {
        val n = mainSrc("agent/ReplyNotifier.kt")
        assertTrue(n.contains("NotificationManager.IMPORTANCE_HIGH"))
        assertTrue(n.contains("NotificationCompat.MessagingStyle"))
        assertTrue(n.contains("MessagingStyle.Message"))
        assertTrue(n.contains("setGroup(GROUP_KEY)"))
        assertTrue(n.contains("EXTRA_SESSION_ID"))
        assertTrue(n.contains("putExtra(EXTRA_SESSION_ID, sessionId)"))
        assertTrue(n.contains("PendingIntent.getActivity"))
        assertTrue(n.contains("Manifest.permission.POST_NOTIFICATIONS"))
        assertTrue(n.contains("Category.MESSAGE") || n.contains("CATEGORY_MESSAGE"))
        assertTrue(n.contains("NotificationManagerCompat.from(ctx).notify("))
        assertTrue(n.contains("fun cancel(ctx: Context, sessionId: Long)"))

        val app = mainSrc("NexusApp.kt")
        assertTrue(app.contains("ReplyNotifier.ensureChannel(this)"))
        assertTrue(app.contains("var activeScreenName: String"))
        assertTrue(app.contains("var viewingHomeSessionId: Long"))

        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("handleReplyNotificationIntent(intent)"))
        assertTrue(main.contains("onNewIntent"))
        assertTrue(main.contains("ReplyPolicy.sessionFromIntent(intent)"))
        assertTrue(main.contains("val pendingReplySession"))
        assertTrue(main.contains("app.agent.syncActiveSessionId(sid)"))
        assertTrue(main.contains("if (opened) screen = Screen.HOME"))
        assertTrue(main.contains("ReplyNotifier.cancel(activity, sid)"))
        assertTrue(main.contains("NexusApp.activeScreenName = screen.name"))
        assertTrue(main.contains("NexusApp.viewingHomeSessionId = if (screen == Screen.HOME)"))
    }

    @Test
    fun engineAddChatNotifiesBeforeStaleRoutingAndKeepsTargetSession() {
        val e = engineSrc()
        val addChat = e.substring(e.indexOf("fun addChat(item: ChatItem)"), e.indexOf("private fun notifyReply"))
        assertTrue(addChat.contains("if (item.role == Role.NEXUS && !item.quickAck) notifyReply(sid, item)"))
        assertTrue(addChat.contains("routeStaleBackgroundChat(item)"))
        // 백그라운드에서 끝난 다른 방 답장도 알림이 뜨도록 라우팅 전에 호출한다
        assertTrue(addChat.indexOf("notifyReply(sid, item)") < addChat.indexOf("routeStaleBackgroundChat(item)"))
        assertTrue(e.contains("private fun notifyReply(sid: Long, item: ChatItem)"))
        assertTrue(e.contains("ReplyNotifier.notifyReply(app, sid, item.text, item.time)"))

        // 아티팩트 라우팅 · 원래 방 전환 · 대기 코루틴 바인딩
        assertTrue(e.contains("ArtifactRouting.resolve("))
        assertTrue(e.contains("if (_activeSessionId.value != targetSid)"))
        assertTrue(e.contains("if (!switchSession(targetSid))"))
        assertTrue(e.contains("app.appScope.launch(callSessionId.asContextElement(targetSid))"))
        assertTrue(e.contains("combine(_activeSessionId, _state) { id, st -> id == targetSid && !st.running }"))
        assertTrue(e.contains("startArtifactFix(name, source, msg, targetSid)"))
        assertTrue(e.contains("private inline fun <T> withRoom(sid: Long, block: () -> T): T"))
        assertTrue(e.contains("private fun launchProcessing(forSid: Long? = null, block: suspend () -> Unit): Job"))
        assertTrue(e.contains("job = launchProcessing(sid) { runCoding(msg, conversation) }"))
        assertTrue(e.contains("fun submitArtifactEdit(name: String, source: String, instruction: String, sessionId: Long?): Boolean"))
        assertTrue(e.contains("fun submitArtifactError(name: String, source: String, error: String, sessionId: Long?): Boolean"))
        assertTrue(e.contains("var lastArtifactFixNotice: String"))
    }

    // ─────────── ⑤ 뷰어·카드 sessionId 전달 ───────────

    @Test
    fun artifactViewerAndCardsPassOriginalSessionId() {
        val v = mainSrc("ui/ArtifactViewer.kt")
        assertTrue(v.contains("val sessionId: Long? = null"))
        assertTrue(v.contains("fun open(name: String, source: String, startTab: ViewerTab = ViewerTab.PREVIEW, sessionId: Long? = null)"))
        assertTrue(v.contains("ArtifactRequest(name, source, startTab, sessionId)"))
        assertTrue(v.contains("a.agent.submitArtifactError(request.name, request.source, msg, request.sessionId)"))
        assertTrue(v.contains("a.agent.submitArtifactEdit(request.name, request.source, ins, request.sessionId)"))
        assertTrue(v.contains("lastArtifactFixNotice"))

        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("fun ChatCodeCard(block: CodeBlock, index: Int, go: (Screen) -> Unit, sessionId: Long? = null)"))
        assertTrue(home.contains("ArtifactSheet.open(name, block.code, if (artifact) ViewerTab.PREVIEW else ViewerTab.CODE, sid)"))
        assertTrue(home.contains("sessionId = sessionId"))
        assertTrue(home.contains("ChatCodeCard(part.block, codeNo, go, sessionId)"))

        val auto = mainSrc("ui/AutomationScreen.kt")
        assertTrue(auto.contains("sessionId = session.chatId.takeIf { it > 0L } ?: 0L"))
        assertTrue(auto.contains("ChatCodeCard(part.block, codeNo, go, sessionId)"))
        assertTrue(auto.contains("ChatCodeCard(remember(m.id, art) { CodeBlock(art.lang, art.code) }, codeNo, go, sessionId)"))

        val studio = mainSrc("ui/StudioScreens.kt")
        assertTrue(studio.contains("ArtifactSheet.open(f.name, text"))
        assertTrue(studio.contains("sessionId = null"))

        val rich = mainSrc("ui/RichBlocks.kt")
        assertTrue(rich.contains("fun InlineWidgetCard(title: String, source: String, sessionId: Long? = null)"))
        assertTrue(rich.contains("sessionId = sid"))

        // 자동화 협업실 방은 AgentEngine 이 건드리지 않는다
        assertTrue(mainSrc("agent/ArtifactRouting.kt").contains("AutomationChatGuard.canAgentUseRoom(mode)"))
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("app.settings.replyNotifications"))
        assertTrue(hub.contains("답장 알림 (카톡식)"))
    }

    // ─────────── ⑥ 버전 97 · README ───────────

    @Test
    fun versionBumpedTo197AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(103, code)
        assertTrue(props.contains("versionName=1.0.103"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.97"))
        assertTrue(readme.contains("Version197Test.kt"))
        assertTrue(readme.contains("ArtifactRouting"))
        assertTrue(readme.contains("ReplyNotifier"))
        assertTrue(readme.contains("MessagingStyle"))
        assertTrue(readme.contains("replyNotifications"))
        assertTrue("1.0.97 이 1.0.96 위에 있다", readme.indexOf("## NOX 1.0.97") in 0 until readme.indexOf("## NOX 1.0.96"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version197Test.kt").isFile)
        assertEquals(103, BuildConfig.VERSION_CODE)
        assertEquals("1.0.103", BuildConfig.VERSION_NAME)
    }
}
