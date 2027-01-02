package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.ScreenEventJournal
import com.nexus.agent.agent.ScreenEventJournal.Kind
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.data.CloudDocBudget
import com.nexus.agent.data.CloudSettingsGuard
import com.nexus.agent.data.SessionTombstones
import com.nexus.agent.ui.ChatTypography
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.114 — 📡 실시간 화면 변화 링 버퍼(0ms 이벤트 저널)
 *   · ScreenEventJournal: 최근 200건 / 10초 · 100ms 중복 병합(×N) · 의미 있는 진전 판정 · formatSince 텍스트 요약
 *   · NexusAccessibilityService 실시간 수집 배선 · AgentEngine 관찰·진전 판정 통합
 */
class Version1114Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private val pkg = "com.sec.android.app.camera"

    // ─────────── ① 링 버퍼 200건 / 10초 보관 한도 ───────────

    @Test
    fun ringBufferKeepsRecent200EventsWithin10SecondsFor1114() {
        assertEquals(200, ScreenEventJournal.MAX_EVENTS)
        assertEquals(10_000L, ScreenEventJournal.RETENTION_MS)
        assertEquals(100L, ScreenEventJournal.DEDUP_WINDOW_MS)

        val j = ScreenEventJournal()
        val base = 1_000_000L
        // 서로 다른 이벤트 250건 → 최근 200건만 남는다 (가장 오래된 50건 밀려남)
        for (i in 0 until 250) {
            j.add(base + i * 10L, pkg, Kind.CLICK, "btn$i")
        }
        val snap = j.snapshot()
        assertEquals(200, snap.size)
        assertEquals("btn50", snap.first().label)
        assertEquals("btn249", snap.last().label)
        assertEquals(base + 50 * 10L, snap.first().timeMs)
        assertEquals(base + 249 * 10L, snap.last().timeMs)

        // 10초가 지난 항목은 새 이벤트가 들어올 때 정리된다 (경계: 정확히 10초는 유지)
        val r = ScreenEventJournal()
        r.add(10_000L, pkg, Kind.CONTENT, "옛 이벤트")
        r.add(20_000L, pkg, Kind.CLICK, "지금")
        assertEquals("정확히 10초 된 항목은 아직 유지", 2, r.size())
        r.add(20_001L, pkg, Kind.WINDOW, "그 다음")
        assertEquals(2, r.size())
        assertTrue("10초를 넘긴 옛 이벤트는 정리", r.snapshot().none { it.label == "옛 이벤트" })
        assertTrue(r.snapshot().any { it.label == "지금" })

        // clear() 는 비운다
        r.clear()
        assertEquals(0, r.size())
        assertTrue(r.snapshot().isEmpty())
        assertEquals("", r.formatSince(0L))
    }

    // ─────────── ② 100ms 중복 병합 (×N) ───────────

    @Test
    fun duplicatesWithin100msMergeIntoCountFor1114() {
        val j = ScreenEventJournal()
        val t = 500_000L
        j.add(t, pkg, Kind.SELECT, "동영상", "false→true")
        j.add(t + 40, pkg, Kind.SELECT, "동영상", "false→true")
        j.add(t + 100, pkg, Kind.SELECT, "동영상", "false→true") // 100ms 경계: 병합
        val snap = j.snapshot()
        assertEquals("100ms 안 같은 이벤트는 한 줄로 병합", 1, snap.size)
        assertEquals(3, snap.first().count)
        assertEquals("첫 발생 시각 유지", t, snap.first().timeMs)

        val formatted = j.formatSince(t, 12)
        assertTrue("연속 중복은 (×3) 으로 압축", formatted.contains("(×3)"))
        assertEquals(1, formatted.lines().size)

        // 100ms 가 지나면 새 항목
        j.add(t + 250, pkg, Kind.SELECT, "동영상", "false→true")
        assertEquals(2, j.snapshot().size)
        assertEquals(1, j.snapshot().last().count)

        // 같은 라벨이어도 detail 이 다르면 100ms 안이라도 따로 기록
        j.add(t + 260, pkg, Kind.SELECT, "동영상", "true→false")
        assertEquals(3, j.snapshot().size)

        // 다른 이벤트 종류·다른 앱도 분리
        j.add(t + 265, pkg, Kind.CLICK, "동영상", "true→false")
        j.add(t + 270, "com.other.app", Kind.SELECT, "동영상", "true→false")
        assertEquals(5, j.snapshot().size)
    }

    // ─────────── ③ 토스트/텍스트/선택·체크/카메라 버튼 변화 formatSince 포맷 ───────────

    @Test
    fun formatSincePrintsCameraToastTextAndToggleChangesFor1114() {
        val j = ScreenEventJournal()
        val base = 10_000L
        j.add(base + 80, pkg, Kind.SELECT, "동영상", "false→true")
        j.add(base + 150, pkg, Kind.TEXT, "00:00", "text: \"00:01\"→\"00:00\"")
        j.add(base + 210, pkg, Kind.TOAST, "저장됨")
        j.add(base + 300, pkg, Kind.CLICK, "플래시")
        j.add(base + 380, pkg, Kind.CHECK, "HDR", "checked: false→true")

        val out = j.formatSince(base)
        val lines = out.lines()
        assertEquals(5, lines.size)
        assertEquals("[+0.08s] 선택 \"동영상\" (false→true)", lines[0])
        assertEquals("[+0.15s] 텍스트 \"00:00\" (text: \"00:01\"→\"00:00\")", lines[1])
        assertEquals("[+0.21s] 알림 \"저장됨\"", lines[2])
        assertEquals("[+0.30s] 클릭 \"플래시\"", lines[3])
        assertEquals("[+0.38s] 체크 \"HDR\" (checked: false→true)", lines[4])

        // sinceMs 가 기준이므로 그 이전 항목은 빠진다
        val after = j.formatSince(base + 200)
        assertEquals(3, after.lines().size)
        assertTrue(after.lines().first().startsWith("[+0.01s] 알림"))

        // 아무것도 없으면 빈 문자열
        assertEquals("", j.formatSince(base + 10_000))
        assertEquals("", j.formatSince(base, maxLines = 0))
    }

    @Test
    fun formatSinceCapsLinesAndLengthFor1114() {
        val j = ScreenEventJournal()
        val base = 50_000L
        // 20건 → 최대 12줄 (초과분은 첫 줄에 생략 표시)
        for (i in 0 until 20) {
            j.add(base + i * 200L, pkg, Kind.TEXT, "항목$i")
        }
        val limited = j.formatSince(base, maxLines = 12)
        val ll = limited.lines()
        assertEquals(12, ll.size)
        assertTrue(ll.first().startsWith("… 이전 9건 생략"))
        assertTrue(limited.contains("\"항목19\""))
        assertFalse("가장 오래된 항목은 잘린다", limited.contains("\"항목0\""))

        // 긴 라벨·상세도 줄 길이·전체 길이 상한 안으로 제한된다
        val long = ScreenEventJournal()
        val longLabel = "가".repeat(300)
        val longDetail = "나".repeat(300)
        for (i in 0 until 40) {
            long.add(base + i * 300L, pkg, Kind.TEXT, longLabel, longDetail)
        }
        val capped = long.formatSince(base, maxLines = 12)
        assertTrue("전체 길이 상한", capped.length <= ScreenEventJournal.MAX_TOTAL_CHARS)
        assertTrue("줄 수 상한", capped.lines().size <= 12)
        assertTrue("각 줄 길이 상한", capped.lines().all { it.length <= ScreenEventJournal.MAX_LINE_CHARS })
        // 저장 시점에도 라벨·상세가 잘린다
        assertTrue(long.snapshot().all { it.label.length <= ScreenEventJournal.MAX_LABEL_CHARS })
        assertTrue(long.snapshot().all { it.detail.length <= ScreenEventJournal.MAX_DETAIL_CHARS })
    }

    // ─────────── ④ hasMeaningfulProgress: 노이즈 vs 실제 변화 ───────────

    @Test
    fun meaningfulProgressDistinguishesNoiseFromRealChangesFor1114() {
        assertEquals(
            setOf(Kind.CLICK, Kind.SELECT, Kind.CHECK, Kind.TEXT, Kind.SCROLL, Kind.WINDOW, Kind.TOAST),
            ScreenEventJournal.MEANINGFUL_KINDS,
        )
        val t = 2_000_000L

        // CONTENT(시계·배터리·배경 애니메이션) 와 FOCUS 만 단독으로 뜬 경우 → 진전 아님
        val noise = ScreenEventJournal()
        noise.add(t + 10, "com.android.systemui", Kind.CONTENT, "시계 10:01→10:02")
        noise.add(t + 20, "com.foo", Kind.FOCUS, "검색 입력창")
        assertFalse("CONTENT·FOCUS 단독은 진전으로 과대 판정하지 않는다", noise.hasMeaningfulProgress(t))
        assertEquals("그래도 기록은 남는다", 2, noise.snapshot().size)
        assertFalse("since 이전 항목은 무시", noise.hasMeaningfulProgress(t + 25))

        // 진전으로 인정하는 종류 각각 → true
        for (kind in ScreenEventJournal.MEANINGFUL_KINDS) {
            val j = ScreenEventJournal()
            j.add(t, pkg, kind, "라벨", "detail")
            assertTrue("$kind 는 진전으로 인정", j.hasMeaningfulProgress(t))
            assertFalse("$kind 도 since 이후 항목이 없으면 false", j.hasMeaningfulProgress(t + 1))
        }

        // 노이즈 뒤에 실제 변화가 오면 true
        val mixed = ScreenEventJournal()
        mixed.add(t, "com.android.systemui", Kind.CONTENT, "배터리 80%")
        mixed.add(t + 30, pkg, Kind.TOAST, "저장됨")
        assertTrue("토스트가 떴으면 진전", mixed.hasMeaningfulProgress(t))
        assertFalse("토스트 이전 시각 기준이면 노이즈뿐", mixed.hasMeaningfulProgress(t + 31))

        // 카메라 시나리오: 모드 선택(false→true) + 셔터 클릭 + 타이머 텍스트
        val cam = ScreenEventJournal()
        cam.add(t + 80, pkg, Kind.SELECT, "동영상", "false→true")
        cam.add(t + 150, pkg, Kind.TEXT, "00:00", "text: \"\"→\"00:00\"")
        cam.add(t + 300, pkg, Kind.CLICK, "촬영")
        assertTrue(cam.hasMeaningfulProgress(t))
        assertTrue(cam.formatSince(t).contains("선택 \"동영상\" (false→true)"))
        assertTrue(cam.entriesSince(t + 100).none { it.kind == Kind.SELECT })
    }

    // ─────────── ⑤ NexusAccessibilityService · AgentEngine 배선 확인 ───────────

    @Test
    fun accessibilityServiceRecordsEventsIntoJournalFor1114() {
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        // 공개 헬퍼
        assertTrue(svc.contains("val screenJournal = ScreenEventJournal()"))
        assertTrue(svc.contains("fun journalMarkMs(): Long = SystemClock.uptimeMillis()"))
        assertTrue(svc.contains("fun journalSince(sinceMs: Long): String = screenJournal.formatSince(sinceMs)"))
        assertTrue(svc.contains("fun hasJournalProgressSince(sinceMs: Long): Boolean = screenJournal.hasMeaningfulProgress(sinceMs)"))
        // onAccessibilityEvent 가 버리지 않고 실시간으로 기록한다 (자기 앱 제외 · lastEventAt 유지)
        val onEvent = svc.substring(svc.indexOf("override fun onAccessibilityEvent(event: AccessibilityEvent?)"), svc.indexOf("override fun onInterrupt()"))
        assertTrue(onEvent.contains("if (event == null) return"))
        assertTrue(onEvent.contains("if (event.packageName?.toString() == packageName) return"))
        assertTrue(onEvent.contains("lastEventAt = SystemClock.uptimeMillis()"))
        assertTrue(onEvent.contains("runCatching { recordJournalEvent(event) }"))
        // 요구 이벤트 종류 전부 수집
        for (c in listOf(
            "AccessibilityEvent.TYPE_VIEW_CLICKED",
            "AccessibilityEvent.TYPE_VIEW_SELECTED",
            "AccessibilityEvent.TYPE_VIEW_FOCUSED",
            "AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED",
            "AccessibilityEvent.TYPE_VIEW_SCROLLED",
            "AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED",
            "AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED",
            "AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED",
        )) {
            assertTrue("$c 수집", svc.contains(c))
        }
        // 상태 캐시 diff: checked/selected/enabled/text/desc + beforeText
        assertTrue(svc.contains("private val nodeStates = object : LinkedHashMap<String, NodeState>"))
        assertTrue(svc.contains("private fun diffNodeState(prev: NodeState?, cur: NodeState?): String"))
        assertTrue(svc.contains("\"checked: \${prev.checked}→\${cur.checked}\""))
        assertTrue(svc.contains("\"selected: \${prev.selected}→\${cur.selected}\""))
        assertTrue(svc.contains("\"enabled: \${prev.enabled}→\${cur.enabled}\""))
        assertTrue(svc.contains("text: \\\"\${clipUi(prev.text)}\\\"→\\\"\${clipUi(cur.text)}\\\""))
        assertTrue(svc.contains("cleanUiText(event.beforeText)"))
        // 크래시 금지 + recycle 안전 처리
        assertTrue(svc.contains("recycleQuietly(src)"))
        assertTrue(svc.contains("if (android.os.Build.VERSION.SDK_INT < 33)"))
        assertTrue(svc.contains("node.recycle()"))
        assertTrue(svc.contains("catch (_: Throwable)"))
        // 노이즈 필터: 시스템 UI 콘텐츠 변화 · 일반 알림 게시 · 서브트리 변화
        assertTrue(svc.contains("if (pkg == \"com.android.systemui\") return"))
        assertTrue(svc.contains("cls.contains(\"Toast\", ignoreCase = true)"))
        assertTrue(svc.contains("AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT or"))
        assertTrue(svc.contains("if ((types and meaningfulMask) == 0) return"))
        // 창·스크롤·토스트·내용 기록 함수
        for (fn in listOf("recordToastEvent", "recordWindowEvent", "recordNodeEvent", "recordTextEvent", "recordScrollEvent", "recordContentEvent")) {
            assertTrue("$fn 배선", svc.contains("private fun $fn("))
        }
        // 기존 기능 유지
        assertTrue(svc.contains("suspend fun awaitTapSettle("))
        assertTrue(svc.contains("if (lastEventAt > eventMark)"))
        assertTrue(svc.contains("suspend fun thumbnailGrid(): IntArray?"))
    }

    @Test
    fun agentEngineUsesJournalForProgressAndObservationFor1114() {
        val eng = mainSrc("agent/AgentEngine.kt")
        // 액션 실행 직전 시각 기록
        val markIdx = eng.indexOf("val actionStartMs = svc?.journalMarkMs() ?: 0L")
        val execIdx = eng.indexOf("} else execute(action, curSnap).also { r ->")
        assertTrue("actionStartMs 기록 존재", markIdx > 0)
        assertTrue("actionStartMs 는 execute 직전에 기록", markIdx < execIdx)
        // 스냅샷 동일해도 저널 진전이 있으면 changedNow = true
        val progressIdx = eng.indexOf("svc.hasJournalProgressSince(actionStartMs)")
        assertTrue(progressIdx > 0)
        val block = eng.substring(progressIdx, (progressIdx + 600).coerceAtMost(eng.length))
        assertTrue(block.contains("if (!changedNow && journalProgress) {"))
        assertTrue(block.contains("changedNow = true"))
        assertTrue(block.contains("(실시간 이벤트 변화 감지)"))
        // obs 에 [실시간 화면 변화] 블록 첨부
        val journalIdx = eng.indexOf("svc.journalSince(actionStartMs)")
        assertTrue(journalIdx > progressIdx)
        assertTrue(eng.contains("\"\\n[실시간 화면 변화]\\n\" + journalSummary"))
        // 기존 스냅샷 · 픽셀 변화 보조 감지 유지
        assertTrue(eng.contains("var changedNow = curSnap == null || after.packageName != curSnap.packageName || after.signature != curSnap.signature"))
        assertTrue(eng.contains("val afterGrid = runCatching { svc.thumbnailGrid() }.getOrNull()"))
        assertTrue(eng.contains("val delta = PixelChange.assess(false, false, false, beforePixelGrid, afterGrid)"))
        assertTrue(eng.contains("(트리 동일 · 픽셀 변화 감지)"))
        assertTrue(eng.contains("(트리 동일 · 국소 영역 변화 감지)"))
        // 진전 판정 배선 유지: changedAfterAction → stepProgressed
        assertTrue(eng.contains("changedAfterAction = changedNow"))
        assertTrue(eng.contains("} else if (action.name !in setOf(\"done\", \"fail\") && result.ok && !loopBlocked && changedAfterAction) {"))
        // 기존 탭 검증·재시도 로직 유지
        assertTrue(eng.contains("if (result.ok && action.name in PlanFirst.TAP_ACTIONS && !changedNow && !PlanFirst.isOneShotAction(action)) {"))
        assertTrue(eng.contains("private suspend fun tapRecoveryAfterNoChange("))
    }

    // ─────────── ⑥ 1.0.113 및 이전 버전 불변식 유지 ───────────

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
    fun oldInvariantsPreservedFor1114() {
        // 1.0.113 — 삭제 묘비 · 클라우드 문서 예산 · 복호화 실패 가드
        assertEquals(200, SessionTombstones.MAX_TOMBSTONES)
        val tomb = SessionTombstones.add(emptyMap(), 7L, 1_000L)
        assertTrue(SessionTombstones.isDeleted(tomb, 7L, 500L))
        assertFalse(SessionTombstones.isDeleted(tomb, 7L, 1_001L))
        assertEquals(1_048_576, CloudDocBudget.FIRESTORE_DOC_LIMIT)
        assertEquals(700_000, CloudDocBudget.MAX_HISTORY_BYTES)
        assertFalse(CloudSettingsGuard.shouldPushLocal(CloudSettingsGuard.CloudDocKind.UNREADABLE))
        assertTrue(CloudSettingsGuard.shouldPushLocal(CloudSettingsGuard.CloudDocKind.EMPTY))

        // 1.0.113 — 다크/라이트 WCAG AA 대비 팔레트 + AmbientBackdrop 광원 축소
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFF1F1F23), LiquidGlassTokens.DARK_ELEVATED)
        assertEquals(Color(0xFFF4F4F6), LiquidGlassTokens.LIGHT_CANVAS)
        for ((name, c) in listOf(
            "Text" to DarkNexusPalette.Text, "Sub" to DarkNexusPalette.Sub,
            "Dim" to DarkNexusPalette.Dim, "Faint" to DarkNexusPalette.Faint,
        )) {
            assertTrue("다크 $name on Panel 4.5+", contrast(c, DarkNexusPalette.Panel) >= 4.5)
        }
        for ((name, c) in listOf(
            "Text" to LightNexusPalette.Text, "Sub" to LightNexusPalette.Sub,
            "Dim" to LightNexusPalette.Dim, "Faint" to LightNexusPalette.Faint,
        )) {
            assertTrue("라이트 $name on Panel 4.5+", contrast(c, LightNexusPalette.Panel) >= 4.5)
        }
        val glass = mainSrc("ui/LiquidGlass.kt")
        val ambient = glass.substring(glass.indexOf("fun AmbientBackdrop("), glass.indexOf("fun Modifier.liquidGlass("))
        assertTrue(ambient.contains("val a1 = (if (dark) 0.22f else 0.12f) * bright"))
        assertTrue(ambient.contains("val a2 = (if (dark) 0.16f else 0.08f) * bright"))
        assertTrue(ambient.contains("val a3 = (if (dark) 0.12f else 0.06f) * bright"))

        // 1.0.112 — 채팅 배치 · 물리 색분산 · Barge-in · 문장 병합 TTS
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
        // 1.0.107 — 채팅방 기억 격리 · 빈 약속 차단 · composerBeam 행렬만 회전
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        val beam = glass.substring(glass.indexOf("fun Modifier.composerBeam("), glass.indexOf("fun ThinkingShimmerText("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        // 1.0.111 — 빈 새 대화 숨김 · 삭제 확인 팝업
        val t0 = 1_700_000_000_000L
        val empty = com.nexus.agent.data.ChatSession(id = 1L, title = "새 대화", messages = emptyList(), createdAt = t0, updatedAt = t0)
        val withMsg = com.nexus.agent.data.ChatSession(
            id = 2L, title = "수학",
            messages = listOf(com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "안녕", time = t0, id = 1L)),
            createdAt = t0, updatedAt = t0,
        )
        assertEquals(listOf(2L), com.nexus.agent.data.visibleSidebarSessions(listOf(empty, withMsg)).map { it.id })
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("DeleteGuard.ask(\"대화를 삭제할까요?\""))
    }

    @Test
    fun versionBumpedTo1114AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(121, code)
        assertTrue(props.contains("versionName=1.0.121"))
        assertEquals(121, BuildConfig.VERSION_CODE)
        assertEquals("1.0.121", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.114"))
        assertTrue("1.0.114 가 1.0.113 위에 있다", readme.indexOf("## NOX 1.0.114") in 0 until readme.indexOf("## NOX 1.0.113"))
        assertTrue(readme.contains("Version1114Test.kt"))
        assertTrue(readme.contains("ScreenEventJournal"))
        assertTrue(readme.contains("hasMeaningfulProgress"))
        assertTrue(readme.contains("[실시간 화면 변화]"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1114Test.kt").isFile)
        for (v in listOf("## NOX 1.0.113", "## NOX 1.0.112", "## NOX 1.0.111", "## NOX 1.0.110", "## NOX 1.0.109", "## NOX 1.0.107")) {
            assertTrue("README 에 $v 섹션 유지", readme.contains(v))
        }
    }
}
