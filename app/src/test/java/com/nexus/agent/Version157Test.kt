package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.data.CloudExtras
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.MemoryItem
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.data.MemoryStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.57 —
 * ① 기억 범위 4단계(MemoryScope): OFF · MANUAL_ONLY · BASIC(기본) · FULL 라벨·기본값·자동추출/주입 분기
 * ② 모든 주요 AI 프롬프트에 기억 주입(Prompt.memoryBlock): OFF 면 빈 문자열, 최신순 최대 30개, 카테고리 배지, 억지 언급 금지
 * ③ MemoryItem.category(기본·취향·맥락·직접) · 1.0.56 JSON 호환 · encode/parse/mergeJson · exportJson/mergeFromCloud/onChange
 * ④ CloudExtras memory + memoryScope E2E 동기화 · ExtrasSync.merge · FirebaseSync/NexusApp 연결
 * ⑤ 대화에서 자동 기억 추출(MEMORY_EXTRACT_SYSTEM · memoryExtractUser · parseMemoryExtract · scheduleMemoryExtract)
 * ⑥ 기억 관리 UI: 기억 범위 4단계 카드·카테고리 배지·직접 추가·개별 삭제·모두 지우기
 * ⑦ ✨ 프롬프트 자동수정: 토글 제거 → InputBar 보내기 버튼 옆 전용 버튼(스피너·rewritePromptNow)
 * ⑧ 버전 57
 */
class Version157Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
    private fun cloudSrc() = src("src/main/java/com/nexus/agent/data/CloudLogic.kt")
    private fun syncSrc() = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")

    // ─────────── ① 기억 범위 4단계 ───────────

    @Test fun memoryScopeHasFourLevelsWithLabelsAndDefaults() {
        assertEquals(4, MemoryScope.entries.size)
        assertEquals(listOf(MemoryScope.OFF, MemoryScope.MANUAL_ONLY, MemoryScope.BASIC, MemoryScope.FULL), MemoryScope.ORDER)
        assertEquals("기억 안 함", MemoryScope.OFF.label)
        assertEquals("직접 추가만", MemoryScope.MANUAL_ONLY.label)
        assertEquals("기본 정보·취향", MemoryScope.BASIC.label)
        assertEquals("전체 맥락", MemoryScope.FULL.label)
        // 설명 문구
        for (s in MemoryScope.entries) assertTrue("설명이 있어야 함: $s", s.description.length >= 10)
        // 자동 저장/주입 분기
        assertFalse(MemoryScope.OFF.autoSave); assertFalse(MemoryScope.OFF.inject)
        assertFalse(MemoryScope.MANUAL_ONLY.autoSave); assertTrue(MemoryScope.MANUAL_ONLY.inject)
        assertTrue(MemoryScope.BASIC.autoSave); assertTrue(MemoryScope.BASIC.inject)
        assertTrue(MemoryScope.FULL.autoSave); assertTrue(MemoryScope.FULL.inject)
        assertFalse(MemoryScope.autoExtracts(MemoryScope.OFF))
        assertFalse(MemoryScope.autoExtracts(MemoryScope.MANUAL_ONLY))
        assertTrue(MemoryScope.autoExtracts(MemoryScope.BASIC))
        assertTrue(MemoryScope.autoExtracts(MemoryScope.FULL))
        // 기본값 BASIC · 알 수 없는 저장값은 BASIC · 대소문자 무관
        assertEquals(MemoryScope.BASIC, MemoryScope.DEFAULT)
        assertEquals(MemoryScope.BASIC, MemoryScope.fromName(null))
        assertEquals(MemoryScope.BASIC, MemoryScope.fromName(""))
        assertEquals(MemoryScope.BASIC, MemoryScope.fromName("BOGUS"))
        assertEquals(MemoryScope.FULL, MemoryScope.fromName("full"))
        assertEquals(MemoryScope.OFF, MemoryScope.fromName(" off "))
        assertEquals(MemoryScope.MANUAL_ONLY, MemoryScope.fromName("MANUAL_ONLY"))

        // Settings 에 저장 (기본 BASIC)
        val s = settingsSrc()
        assertTrue(s.contains("enum class MemoryScope"))
        assertTrue(s.contains("var memoryScope: MemoryScope"))
        assertTrue(s.contains("p.getString(\"memory_scope\", MemoryScope.DEFAULT.name)"))
        assertTrue(s.contains("p.edit().putString(\"memory_scope\", v.name).apply()"))
        assertTrue(s.contains("var onMemoryScopeChange: (() -> Unit)?"))
        // 1.0.55 의 자동수정 토글 설정은 제거됐다
        assertFalse(s.contains("var autoRewritePrompt"))
        assertFalse(s.contains("AUTO_REWRITE_PROMPT_DEFAULT"))
    }

    // ─────────── ② 모든 답변에 기억 주입 ───────────

    @Test fun memoryBlockBlockedWhenOffAndInjectedOtherwise() {
        val items = (1..35).map { i -> MemoryItem(i.toLong(), "기억 $i", i * 1000L, if (i % 3 == 0) MemoryStore.CATEGORY_TASTE else MemoryStore.CATEGORY_BASIC) }
        // OFF 면 항목이 있어도 빈 문자열
        assertEquals("", Prompt.memoryBlock(MemoryScope.OFF, items))
        // MANUAL_ONLY · BASIC · FULL 모두 주입 (최신순 최대 30개)
        for (scope in listOf(MemoryScope.MANUAL_ONLY, MemoryScope.BASIC, MemoryScope.FULL)) {
            val block = Prompt.memoryBlock(scope, items)
            assertTrue(block.contains("# 저장된 사용자 정보"))
            assertTrue(block.contains("억지로 언급하거나 나열하지 마라"))
            assertTrue(block.contains("기억 35"))
            assertTrue(block.contains("기억 6"))   // 35 - 30 + 1 = 6 부터 최신 30개
            assertFalse(block.contains("기억 5\n")) // 5 이하는 잘린다
            assertFalse(block.contains("[기억 1]"))
            assertEquals(30, block.lines().count { it.startsWith("- [") })
            // 최신이 위에
            assertTrue(block.indexOf("기억 35") < block.indexOf("기억 6"))
            // 카테고리 배지
            assertTrue(block.contains("[기본]"))
            assertTrue(block.contains("[취향]"))
            assertTrue(block.contains("기억 33"))
        }
        // 빈 목록이면 빈 문자열
        assertEquals("", Prompt.memoryBlock(MemoryScope.FULL, emptyList()))
        // 저장된 기억이 아닌 임시 정보는 넣지 않는다 — 블록에는 항목만
        assertEquals(30, Prompt.MEMORY_PROMPT_MAX_ITEMS)
        // 알 수 없는 카테고리는 "직접" 배지로 정리
        val odd = Prompt.memoryBlock(MemoryScope.BASIC, listOf(MemoryItem(1, "이름은 승후", 1L, "이상한값")))
        assertTrue(odd.contains("[직접] 이름은 승후"))
    }

    @Test fun memoryBlockIsInjectedIntoAllMajorPrompts() {
        val e = engineSrc()
        // 공통 헬퍼: 1.0.107 — SessionIsolation 게이트(채팅방 격리)를 통과할 때만 기억 블록을 붙인다
        assertTrue(e.contains("private fun memoryBlock(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        assertTrue(e.contains("SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)"))
        assertTrue(e.contains("private fun memorySuffix(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        // 일반 대화 · 초고속 대화 · 로컬 AI (goal 기준 게이트)
        assertTrue(e.contains("val withMemory = withVault + memorySuffix(userText, allowGlobalMemory)"))
        assertTrue(e.contains("Prompt.multiBubbleInstruction() + memorySuffix(userText, allowGlobalMemory) + gemBlockNow"))
        assertTrue(e.contains("val mem = memoryBlock(userText, allowGlobalMemory).take(600)"))
        // 학습 · 글쓰기 · 검색/심층리서치
        assertTrue(e.contains("val sys = withGem + memorySuffix(goal) + (if (personality.isEmpty())"))
        assertTrue(e.contains("}.trim() + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        assertTrue(e.contains("ttsScript()).trim() + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        // 코딩(설계·코드·패치·비평·수정)
        assertTrue(e.contains("Prompt.codingPlanSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        assertTrue(e.contains("Prompt.codingPatchSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        assertTrue(e.contains("Prompt.codingCodeSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        assertTrue(e.contains("Prompt.codingCriticSystem(app.settings.agentNameOr()) + rulesExtra + memorySuffix(goal)"))
        assertTrue(e.contains("Prompt.codingPatchSystem(app.settings.agentNameOr()) + rulesExtra + memorySuffix(goal)"))
        // 깊게 생각하기(병렬 분석 · 종합)
        assertTrue(e.contains("DeepThink.systemPrompt(agentName, job.perspective) + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        assertTrue(e.contains("DeepThink.synthSystem(agentName) + \"\\n\\n\" + ttsScript() + gemBlock() + memorySuffix(goal) + projectSuffix()"))
        // 화면 조작: 1.0.107 — 목표가 명시적으로 요청했을 때만 기억 목록을 넣는다
        assertTrue(e.contains("if (!SessionIsolation.shouldInjectGlobalMemory(goal, app.settings.crossChatMemory, app.settings.memoryScope)) emptyList()"))
        assertTrue(e.contains("Prompt.systemWith(app.settings.personalityInstruction(), app.settings.agentNameOr(), gem),"))
        // 1.0.85 — 시스템 프롬프트를 deviceStepSystem(전체+초간결 지시 / 2스텝째부터 초간결)으로 감싼다
        assertTrue(e.contains("Prompt.deviceStepSystem("))
        // memorySuffix 호출이 여러 프롬프트에 흩어져 있다
        assertTrue(e.substringAfter("private fun chatSystem").substringBefore("private fun isQuickCandidate").contains("memorySuffix(userText, allowGlobalMemory)"))
    }

    // ─────────── ③ MemoryItem 카테고리 · 클라우드 병합 ───────────

    @Test fun memoryCategoriesCompatAndJsonMerge() {
        // 1.0.56 이전 JSON(category 없음)은 "직접" 으로 호환
        val old = """[{"id":1,"text":"이름은 승후","time":100}]"""
        val parsedOld = MemoryStore.parseJson(old)
        assertEquals(1, parsedOld.size)
        assertEquals("이름은 승후", parsedOld[0].text)
        assertEquals(MemoryStore.CATEGORY_DIRECT, parsedOld[0].category)

        // 새 항목 왕복 · 모르는 카테고리는 "직접"
        val encoded = MemoryStore.encode(listOf(
            MemoryItem(1, "화산중 1학년", 10, MemoryStore.CATEGORY_BASIC),
            MemoryItem(2, "블래키 좋아함", 20, MemoryStore.CATEGORY_TASTE),
            MemoryItem(3, "NOX 앱 작업 중", 30, MemoryStore.CATEGORY_CONTEXT),
            MemoryItem(4, "직접 메모", 40, MemoryStore.CATEGORY_DIRECT),
            MemoryItem(5, "이상한 값", 50, "모름"),
        ))
        val back = MemoryStore.parseJson(encoded)
        assertEquals(listOf("기본", "취향", "맥락", "직접", "직접"), back.map { it.category })
        assertEquals("기본", MemoryStore.cleanCategory("기본"))
        assertEquals("직접", MemoryStore.cleanCategory(""))
        assertEquals("직접", MemoryStore.cleanCategory(null))
        // 빈 글은 버린다
        assertEquals(0, MemoryStore.parseJson("""[{"id":1,"text":"  ","time":1}]""").size)
        assertEquals(0, MemoryStore.parseJson("not json").size)

        // 클라우드 병합: 글자 기준 중복 제거 · 더 최근 time 우선 · 새 글 추가 · time 오름차순
        val local = MemoryStore.encode(listOf(
            MemoryItem(1, "이름은 승후", 10, MemoryStore.CATEGORY_BASIC),
            MemoryItem(2, "기숙사 생활", 20, MemoryStore.CATEGORY_BASIC),
        ))
        val cloud = MemoryStore.encode(listOf(
            MemoryItem(3, "이름은 승후", 30, MemoryStore.CATEGORY_BASIC),
            MemoryItem(4, "블래키 좋아함", 25, MemoryStore.CATEGORY_TASTE),
        ))
        val merged = MemoryStore.parseJson(MemoryStore.mergeJson(local, cloud))
        assertEquals(3, merged.size)
        assertEquals(listOf("기숙사 생활", "블래키 좋아함", "이름은 승후"), merged.map { it.text })
        assertEquals(30L, merged.first { it.text == "이름은 승후" }.time)
        // 최신 time 이 아닌 쪽이 이기지 않는다
        val mergedRev = MemoryStore.parseJson(MemoryStore.mergeJson(cloud, local))
        assertEquals(30L, mergedRev.first { it.text == "이름은 승후" }.time)
        assertEquals(3, mergedRev.size)
        // 최대 60개 유지
        val manyLocal = MemoryStore.encode((1..70).map { MemoryItem(it.toLong(), "항목 $it", it.toLong()) })
        assertEquals(60, MemoryStore.parseJson(MemoryStore.mergeJson(manyLocal, "[]")).size)

        // MemoryStore 소스: category 저장·exportJson·mergeFromCloud·onChange 훅
        val h = historySrc()
        assertTrue(h.contains("data class MemoryItem("))
        assertTrue(h.contains("val category: String = MemoryStore.CATEGORY_DIRECT"))
        assertTrue(h.contains("fun add(text: String, category: String = CATEGORY_DIRECT)"))
        assertTrue(h.contains("\"category\""))
        assertTrue(h.contains("o.optString(\"category\", CATEGORY_DIRECT)"))
        assertTrue(h.contains("fun exportJson(): String = encode(_items.value)"))
        assertTrue(h.contains("fun mergeFromCloud(cloudJson: String): Boolean"))
        assertTrue(h.contains("var onChange: (() -> Unit)? = null"))
        assertTrue(h.contains("notifyChange()"))
    }

    // ─────────── ④ CloudExtras E2E 동기화 ───────────

    @Test fun cloudExtrasSyncsMemoryAndScope() {
        val memoryJson = MemoryStore.encode(listOf(MemoryItem(1, "이름은 승후", 10, MemoryStore.CATEGORY_BASIC)))
        val extras = CloudExtras(
            plugins = mapOf("weather" to true), pluginsAt = 1L,
            vaultJson = "[]", vaultAt = 2L,
            historyJson = "[]", historyAt = 3L,
            memoryJson = memoryJson, memoryAt = 400L,
            memoryScope = MemoryScope.FULL.name, memoryScopeAt = 500L,
        )
        val round = CloudExtras.fromJson(extras.toJson())!!
        assertEquals(memoryJson, round.memoryJson)
        assertEquals(400L, round.memoryAt)
        assertEquals(MemoryScope.FULL.name, round.memoryScope)
        assertEquals(500L, round.memoryScopeAt)
        // 클라우드에 memory 필드가 없던 1.0.56 문서도 기본값으로 안전하게 읽는다
        val legacy = CloudExtras.fromJson("""{"plugins":{},"pluginsAt":0,"vault":"[]","vaultAt":0,"history":"[]","historyAt":0}""")!!
        assertEquals("[]", legacy.memoryJson)
        assertEquals(MemoryScope.BASIC.name, legacy.memoryScope)
        // 범위 값이 이상하면 BASIC 으로 정리
        assertEquals(MemoryScope.BASIC.name, CloudExtras.fromJson("""{"memoryScope":"BOGUS"}""")!!.memoryScope)

        // 병합: 더 최근에 바뀐 기억·범위가 이긴다
        val local = CloudExtras(memoryJson = "[]", memoryAt = 100L, memoryScope = MemoryScope.BASIC.name, memoryScopeAt = 100L)
        val cloud = extras.copy(memoryAt = 400L, memoryScopeAt = 500L)
        val m = ExtrasSync.merge(local, cloud)
        assertEquals(memoryJson, m.memoryJson)
        assertEquals(400L, m.memoryAt)
        assertEquals(MemoryScope.FULL.name, m.memoryScope)
        assertEquals(500L, m.memoryScopeAt)
        val m2 = ExtrasSync.merge(cloud, local)
        assertEquals(memoryJson, m2.memoryJson) // cloud 쪽이 더 최근
        assertEquals(MemoryScope.FULL.name, m2.memoryScope)
        assertEquals("[local]" to 100L, ExtrasSync.mergeMemory("[local]", 100L, "cloud", 100L))

        val c = cloudSrc()
        assertTrue(c.contains("val memoryJson: String = \"[]\""))
        assertTrue(c.contains("val memoryScope: String = MemoryScope.BASIC.name"))
        assertTrue(c.contains(".put(\"memory\", memoryJson)"))
        assertTrue(c.contains(".put(\"memoryScope\", memoryScope)"))
        assertTrue(c.contains("fun mergeMemory("))

        val f = syncSrc()
        assertTrue(f.contains("fun onMemoryChanged()"))
        assertTrue(f.contains("fun onMemoryScopeChanged()"))
        assertTrue(f.contains("memoryJson = app.memory.exportJson()"))
        assertTrue(f.contains("memoryScope = app.settings.memoryScope.name"))
        assertTrue(f.contains("app.memory.mergeFromCloud(cloud.memoryJson)"))
        assertTrue(f.contains("app.settings.memoryScope = scope"))
        val a = appSrc()
        assertTrue(a.contains("memory.onChange = { sync.onMemoryChanged() }"))
        assertTrue(a.contains("settings.onMemoryScopeChange = { sync.onMemoryScopeChanged() }"))
    }

    // ─────────── ⑤ 대화에서 자동 기억 추출 ───────────

    @Test fun autoMemoryExtractionPromptAndParsing() {
        val sys = Prompt.MEMORY_EXTRACT_SYSTEM
        assertTrue(sys.contains("최대 2줄"))
        assertTrue(sys.contains("기본"))
        assertTrue(sys.contains("취향"))
        assertTrue(sys.contains("맥락"))
        assertTrue(sys.contains("NONE"))
        assertTrue(sys.contains("이미 기억 목록에 있는"))

        val existing = listOf("이름은 승후", "화산중 1학년")
        val fullUser = Prompt.memoryExtractUser(MemoryScope.FULL, "나 오늘 NOX 1.0.57 만드는 중이야", "좋아, 이어서 하자", existing)
        assertTrue(fullUser.contains("전체 맥락"))
        assertTrue(fullUser.contains("이름은 승후"))
        assertTrue(fullUser.contains("NOX 1.0.57"))
        val basicUser = Prompt.memoryExtractUser(MemoryScope.BASIC, "나 블래키 좋아해", "귀엽다", existing)
        assertTrue(basicUser.contains("기본적인 정보"))
        assertTrue(basicUser.contains("(겹치지 않게)"))

        // BASIC: 기본·취향만, 맥락은 버리고, 최대 2줄
        val basic = Prompt.parseMemoryExtract(
            "기본: 화산중에 다니는 1학년\n취향: 블래키를 좋아함\n맥락: NOX 앱을 만드는 중",
            MemoryScope.BASIC,
        )
        assertEquals(listOf("화산중에 다니는 1학년" to "기본", "블래키를 좋아함" to "취향"), basic)
        // FULL: 맥락까지 2줄
        val full = Prompt.parseMemoryExtract("맥락: NOX 1.0.57을 개발 중\n취향: 이무진 노래를 즐겨 들음", MemoryScope.FULL)
        assertEquals(listOf("NOX 1.0.57을 개발 중" to "맥락", "이무진 노래를 즐겨 들음" to "취향"), full)
        // 머리 기호·번호·따옴표 정리
        val dirty = Prompt.parseMemoryExtract("- 1. \"기본: 키가 큼\"\n* 취향: 축구 좋아함", MemoryScope.BASIC)
        assertTrue(dirty.any { it.first.contains("키가 큼") && it.second == "기본" })
        // NONE · 없음 · 빈 값 · 자동 추출 불가 범위는 빈 목록
        assertEquals(0, Prompt.parseMemoryExtract("NONE", MemoryScope.BASIC).size)
        assertEquals(0, Prompt.parseMemoryExtract("없음", MemoryScope.FULL).size)
        assertEquals(0, Prompt.parseMemoryExtract("", MemoryScope.FULL).size)
        assertEquals(0, Prompt.parseMemoryExtract("기본: 이름은 승후", MemoryScope.OFF).size)
        assertEquals(0, Prompt.parseMemoryExtract("기본: 이름은 승후", MemoryScope.MANUAL_ONLY).size)
        // 너무 긴 문장은 버린다
        assertEquals(0, Prompt.parseMemoryExtract("기본: " + "가".repeat(200), MemoryScope.BASIC).size)
        // 중복 줄 제거
        assertEquals(1, Prompt.parseMemoryExtract("기본: 같은 내용\n기본: 같은 내용", MemoryScope.BASIC).size)
        // 카테고리 없이 온 줄은 범위에 따라 기본 / 맥락으로 보정
        assertEquals("기본", Prompt.parseMemoryExtract("이름은 승후", MemoryScope.BASIC).first().second)
        assertEquals("맥락", Prompt.parseMemoryExtract("이름은 승후", MemoryScope.FULL).first().second)

        // AgentEngine 연결: BASIC || FULL 일 때만, 대화 종료 후 백그라운드 경량 AI 로 추출 → app.memory.add(text, category)
        val e = engineSrc()
        assertTrue(e.contains("private fun scheduleMemoryExtract(answer: String)"))
        assertTrue(e.contains("if (!MemoryScope.autoExtracts(scope)) return"))
        assertTrue(e.contains("Prompt.MEMORY_EXTRACT_SYSTEM"))
        assertTrue(e.contains("Prompt.memoryExtractUser(scope, userText, ans, existing)"))
        assertTrue(e.contains("Prompt.parseMemoryExtract(reply.text, scope)"))
        assertTrue(e.contains("app.memory.add(text, category)"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("attemptTimeoutMs = 6_000L"))
        assertTrue(e.contains("if (app.router.isOffline()) return@runCatching"))
        // finishChat(일반·학습·글쓰기·검색) 과 finishDeepThink 종료 시 호출
        assertTrue(e.contains("if (status == \"done\" && !onlyReaction) scheduleMemoryExtract(display)"))
        assertTrue(e.contains("if (status == \"done\") scheduleMemoryExtract(display)"))
    }

    // ─────────── ⑥ 기억 관리 UI ───────────

    @Test fun memoryScreenHasScopeCardsBadgesAndControls() {
        val o = otherSrc()
        assertTrue(o.contains("fun MemoryScreen(activity: MainActivity)"))
        assertTrue(o.contains("\"기억 범위\""))
        assertTrue(o.contains("MemoryScope.ORDER.forEach"))
        assertTrue(o.contains("app.settings.memoryScope = s"))
        assertTrue(o.contains("s.label"))
        assertTrue(o.contains("s.description"))
        assertTrue(o.contains("val scope = app.settings.memoryScope"))
        assertTrue(o.contains("val ver by app.settings.version.collectAsState()"))
        // 카테고리 배지
        assertTrue(o.contains("MemoryStore.CATEGORY_TASTE"))
        assertTrue(o.contains("MemoryStore.CATEGORY_CONTEXT"))
        assertTrue(o.contains("MemoryStore.CATEGORY_DIRECT"))
        assertTrue(o.contains("Text(m.category"))
        // 직접 추가 · 개별 삭제 · 모두 지우기 유지
        assertTrue(o.contains("app.memory.add(input, MemoryStore.CATEGORY_DIRECT)"))
        assertTrue(o.contains("app.memory.delete(m.id)"))
        assertTrue(o.contains("app.memory.clear()"))
        assertTrue(o.contains("\"모두 지우기\""))
    }

    // ─────────── ⑦ ✨ 프롬프트 자동수정: 토글 제거 → 전용 버튼 ───────────

    @Test fun autoRewriteToggleRemovedAndInputBarButtonAdded() {
        // 토글 UI·설정·전송 시 자동 치환 제거
        for (s in listOf(settingsSrc(), homeSrc(), otherSrc(), engineSrc())) {
            assertFalse("자동수정 토글이 남아 있으면 안 됨", s.contains("autoRewritePrompt"))
            assertFalse("토글 UI 라벨이 남아 있으면 안 됨", s.contains("ToggleRow(\"✨ 프롬프트 자동수정\""))
            assertFalse(s.contains("AbilityToggleRow(Glyph.PENCIL, \"✨ 프롬프트 자동수정\""))
        }
        val e = engineSrc()
        assertFalse(e.contains("app.settings.autoRewritePrompt"))
        assertFalse(e.contains("markRefinedPrompt("))
        // 전송은 항상 원문 그대로 startInternal 로 들어간다
        assertTrue(e.contains("private fun start(goal: String, attachments: List<ChatAttachment> = emptyList(), echoUser: Boolean = true"))
        // 1.0.85 — 화면 전환 확인 응답 처리 뒤 원래 요청(resolvedGoal)으로 startInternal 호출
        assertTrue(e.contains("startInternal(resolvedGoal, attachments, echoUser, replyToId, replyToSender, replyToText, voiceInput)"))

        // rewritePromptNow: 오프라인·빈 입력·실패면 원문 그대로, 기존 다듬기 로직 재사용
        assertTrue(e.contains("suspend fun rewritePromptNow(input: String): String"))
        assertTrue(e.contains("if (runCatching { app.router.isOffline() }.getOrDefault(false)) return t"))
        assertTrue(e.contains("runCatching { refinePrompt(t) }"))
        assertTrue(e.contains("kotlinx.coroutines.withTimeoutOrNull(Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS)"))
        assertTrue(e.contains("Prompt.cleanAutoRewrite(t, out)"))

        // InputBar: 보내기 버튼 바로 옆 전용 컴팩트 원형 버튼 + 스피너
        val h = homeSrc()
        assertTrue(h.contains("onRewrite: (() -> Unit)? = null,"))
        assertTrue(h.contains("rewriting: Boolean = false,"))
        assertTrue(h.contains("val canRewrite = input.isNotBlank() && !running && !rewriting"))
        assertTrue(h.contains("CircularProgressIndicator"))
        assertTrue(h.contains("Glyph.PENCIL, onRewrite, size = 34.dp"))
        assertTrue(h.contains("enabled = canRewrite"))
        assertTrue(h.contains("if (onRewrite != null) {"))
        // ChatColumn: 버튼을 누르면 rewritePromptNow 로 다듬어 입력창(onInput)에 채운다
        assertTrue(h.contains("fun rewriteInput()"))
        assertTrue(h.contains("app.agent.rewritePromptNow(source)"))
        assertTrue(h.contains("onInput(refined)"))
        assertTrue(h.contains("onRewrite = { rewriteInput() }"))
        assertTrue(h.contains("rewriting = rewriting,"))
        // 토글 대신 promptAssist 토글은 그대로 유지
        assertTrue(h.contains("AbilityToggleRow(Glyph.DEEP, \"✨ 프롬프트 보조\""))
        assertTrue(otherSrc().contains("ToggleRow(\"✨ 프롬프트 보조\""))
        // 기존 다듬기 프롬프트 로직은 재사용한다
        assertTrue(promptSrc().contains("fun cleanAutoRewrite(original: String, candidate: String?): String"))
        assertTrue(promptSrc().contains("val PROMPT_AUTO_REWRITE_SYSTEM"))
        assertNotEquals("", Prompt.PROMPT_AUTO_REWRITE_SYSTEM)
    }

    // ─────────── ⑧ 버전 57 ───────────

    @Test fun versionIs157() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=107"))
        assertTrue(props.contains("versionName=1.0.107"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.57"))
        assertTrue(readme.contains("Version157Test.kt"))
    }
}
