package com.nexus.agent

import com.nexus.agent.agent.DeepJob
import com.nexus.agent.agent.DeepOpinion
import com.nexus.agent.agent.DeepThink
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScheduleTools
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.data.RepeatMode
import com.nexus.agent.data.Schedule
import com.nexus.agent.ui.Screen
import com.nexus.agent.ui.workspaceItems
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * NOX 1.0.24 — 깊게 생각하기(다중 AI 병렬 종합) · 채팅 안 예약 능력 · 사이드바 메뉴 정리 테스트.
 */
class Version124Test {

    // ─────────── 깊게 생각하기 ───────────

    @Test fun deepThinkPlanUsesDistinctModelsUpToSix() {
        val five = (1..5).map { ChainItem("p$it", "model-$it", vision = false) }
        val jobs = DeepThink.plan(five)
        assertEquals(5, jobs.size)
        assertEquals(listOf("논리", "비판", "창의", "실용", "검증"), jobs.map { it.perspective })
        assertEquals(5, jobs.map { it.item.key }.distinct().size)

        val six = (1..6).map { ChainItem("p$it", "model-$it", vision = false) }
        val sixJobs = DeepThink.plan(six)
        assertEquals(6, sixJobs.size)
        assertEquals(6, sixJobs.map { it.item.modelId }.distinct().size)
    }

    @Test fun deepThinkFillsFiveRunsWithPerspectivesWhenModelsAreFew() {
        val two = listOf(ChainItem("a", "m1", false), ChainItem("b", "m2", false))
        val jobs = DeepThink.plan(two)
        assertEquals(5, jobs.size)
        assertEquals(listOf("논리", "비판", "창의", "실용", "검증"), jobs.map { it.perspective })
        assertEquals(5, jobs.map { it.perspective }.distinct().size)
        assertTrue(jobs.all { it.item.key == "a/m1" || it.item.key == "b/m2" })

        // 모델이 하나뿐이어도 5개 관점으로 5번 추론한다
        val one = DeepThink.plan(listOf(ChainItem("a", "only", false)))
        assertEquals(5, one.size)
        assertEquals(5, one.map { it.perspective }.distinct().size)
        assertTrue(one.all { it.item.key == "a/only" })

        // 꺼진 모델은 제외하고, 후보가 없으면 빈 목록
        val mixed = DeepThink.plan(listOf(ChainItem("a", "m1", false), ChainItem("b", "m2", false, enabled = false)))
        assertEquals(5, mixed.size)
        assertTrue(mixed.all { it.item.key == "a/m1" })
        assertTrue(DeepThink.plan(emptyList()).isEmpty())
    }

    @Test fun deepThinkTitlesAndPrompts() {
        assertEquals("깊게 생각하기 · 5개 AI 병렬 분석 중", DeepThink.progressTitle(5, true))
        assertEquals("깊게 생각하기 · 완료 (5개 AI 참여)", DeepThink.progressTitle(5, false, 5))
        assertEquals("참여 AI 분석 5건", DeepThink.participantsTitle(5))

        val critic = DeepThink.systemPrompt("NOX", "비판")
        assertTrue(critic.contains("비판"))
        assertTrue(critic.contains("NOX"))
        assertTrue(DeepThink.systemPrompt("NOX", "논리").contains("논리"))

        val synth = DeepThink.synthSystem("NOX")
        assertTrue(synth.contains("핵심 합의"))
        assertTrue(synth.contains("다른 관점"))
        assertTrue(synth.contains("최종 결론"))

        val ops = listOf(
            DeepOpinion("논리", "모델A", "가장 합리적인 답은 A다.\n근거는 이렇다."),
            DeepOpinion("비판", "모델B", "반론: A에는 위험이 있다."),
        )
        val user = DeepThink.synthUser("어느 쪽이 맞을까?", ops)
        assertTrue(user.contains("어느 쪽이 맞을까?"))
        assertTrue(user.contains("[논리] 모델A"))
        assertTrue(user.contains("[비판] 모델B"))
        assertTrue(user.contains("2건"))

        val job = DeepJob(ChainItem("a", "m", false), "창의")
        val op = DeepThink.opinionFrom(job, "Model X", "첫 줄 요약 [mood:HAPPY]\n자세한 내용")
        assertEquals("창의", op.perspective)
        assertEquals("Model X", op.model)
        assertEquals("첫 줄 요약", op.summary)
        assertFalse(op.text.contains("[mood:"))
        assertEquals("가나다…", DeepThink.summaryOf("가나다라마바사", max = 3))
        assertEquals("보완", DeepThink.perspectiveAt(5))
        assertEquals("검증", DeepThink.perspectiveAt(4))
    }

    @Test fun deepThinkQuestionDetection() {
        assertTrue(DeepThink.isQuestion("AI가 일자리를 대체할까?"))
        assertTrue(DeepThink.isQuestion("개츠비의 초록 불빛을 어떻게 해석해야 할까"))
        assertTrue(DeepThink.isQuestion("이 문장 분석해줘"))
        assertFalse(DeepThink.isQuestion("유튜브 열어줘"))
        assertFalse(DeepThink.isQuestion("카카오톡 보내줘"))
        assertFalse(DeepThink.isQuestion(""))
    }

    // ─────────── 채팅 안 예약 능력 ───────────

    @Test fun scheduleTimeParsingCoversKoreanExpressions() {
        assertEquals(21 to 30, ScheduleTools.parseTime("매일 밤 9시 반에 영단어 테스트 해줘"))
        assertEquals(8 to 0, ScheduleTools.parseTime("내일 아침 8시에 날씨 알려줘"))
        assertEquals(7 to 30, ScheduleTools.parseTime("오전 7시 30분"))
        assertEquals(19 to 0, ScheduleTools.parseTime("저녁 7시"))
        assertEquals(21 to 45, ScheduleTools.parseTime("21:45"))
        assertEquals(9 to 15, ScheduleTools.parseTime("아홉 시 15분"))
        assertEquals(0 to 0, ScheduleTools.parseTime("밤 12시"))
        assertEquals(12 to 0, ScheduleTools.parseTime("낮 12시"))
        assertNull(ScheduleTools.parseTime("안녕 반가워"))
    }

    @Test fun scheduleRepeatAndDayOffset() {
        assertEquals(RepeatMode.DAILY, ScheduleTools.repeatOf("매일 밤 9시 반에 영단어 테스트 해줘"))
        assertEquals(RepeatMode.WEEKDAYS, ScheduleTools.repeatOf("평일 아침 7시에 숙제 알려줘"))
        assertEquals(RepeatMode.WEEKENDS, ScheduleTools.repeatOf("주말 9시에 날씨 알려줘"))
        assertEquals(RepeatMode.ONCE, ScheduleTools.repeatOf("내일 아침 8시에 날씨 알려줘"))

        assertEquals(RepeatMode.DAILY, ScheduleTools.parseRepeat("daily"))
        assertEquals(RepeatMode.WEEKDAYS, ScheduleTools.parseRepeat("weekdays"))
        assertEquals(RepeatMode.WEEKENDS, ScheduleTools.parseRepeat("weekends"))
        assertEquals(RepeatMode.ONCE, ScheduleTools.parseRepeat("once"))
        assertNull(ScheduleTools.parseRepeat(""))

        assertEquals(1, ScheduleTools.dayOffsetOf("내일 아침 8시"))
        assertEquals(2, ScheduleTools.dayOffsetOf("모레 저녁"))
        assertEquals(1, ScheduleTools.dayOffsetOf("tomorrow 8am"))
        assertEquals(0, ScheduleTools.dayOffsetOf("오늘 저녁"))
    }

    @Test fun scheduleFirstRunAndTitle() {
        val tz = TimeZone.getTimeZone("Asia/Seoul")
        val now = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 20, 1, 40, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val first = ScheduleTools.firstRunAt(8, 0, 1, now, tz)
        assertNotNull(first)
        val c = Calendar.getInstance(tz).apply { timeInMillis = first!! }
        assertEquals(21, c.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, c.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, c.get(Calendar.MINUTE))
        assertNull(ScheduleTools.firstRunAt(8, 0, 0, now, tz))

        assertEquals("영단어 테스트", ScheduleTools.deriveTitle("매일 밤 9시 반에 영단어 테스트 해줘"))
        assertEquals("날씨", ScheduleTools.deriveTitle("내일 아침 8시에 날씨 알려줘"))
        assertEquals("예약", ScheduleTools.deriveTitle("매일 밤 9시 반에"))
    }

    @Test fun scheduleSpecFromArgsAndRouting() {
        val tz = TimeZone.getTimeZone("Asia/Seoul")
        val now = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 20, 1, 40, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val args = JSONObject().put("title", "영단어 테스트").put("prompt", "오늘 배운 영단어 10개로 테스트 내줘")
            .put("hour", 21).put("minute", 30).put("repeat", "daily")
        val spec = ScheduleTools.specFromArgs(args, "매일 밤 9시 반에 영단어 테스트 해줘", now)!!
        assertEquals("영단어 테스트", spec.title)
        assertEquals(21, spec.hour)
        assertEquals(30, spec.minute)
        assertEquals(RepeatMode.DAILY, spec.repeat)
        assertEquals(0, spec.dayOffset)

        // 모델이 hour/minute 을 빼먹어도 문장에서 시각을 읽어 낸다
        val fallback = ScheduleTools.specFromArgs(
            JSONObject().put("prompt", "매일 밤 9시 반에 영단어 테스트 해줘"),
            "매일 밤 9시 반에 영단어 테스트 해줘", now,
        )!!
        assertEquals(21, fallback.hour)
        assertEquals(30, fallback.minute)
        assertEquals(RepeatMode.DAILY, fallback.repeat)

        // 내일 아침 8시 → dayOffset 1
        val tomorrow = ScheduleTools.specFromArgs(
            JSONObject().put("prompt", "날씨 알려줘").put("hour", 8).put("minute", 0).put("repeat", "once").put("date", "tomorrow"),
            "내일 아침 8시에 날씨 알려줘", now,
        )!!
        assertEquals(8, tomorrow.hour)
        assertEquals(0, tomorrow.minute)
        assertEquals(RepeatMode.ONCE, tomorrow.repeat)
        assertEquals(1, tomorrow.dayOffset)

        assertNull(ScheduleTools.specFromArgs(JSONObject().put("prompt", "알 수 없는 요청"), "알 수 없는 요청", now))

        // 라우팅 판별
        assertTrue(ScheduleTools.isScheduleRequest("매일 밤 9시 반에 영단어 테스트 해줘"))
        assertTrue(ScheduleTools.isScheduleRequest("내일 아침 8시에 날씨 알려줘"))
        assertTrue(ScheduleTools.isScheduleRequest("아까 예약 취소해"))
        assertTrue(ScheduleTools.isScheduleRequest("예약 목록 보여줘"))
        assertFalse(ScheduleTools.isScheduleRequest("오늘 날씨 어때"))
        assertFalse(ScheduleTools.isScheduleRequest("유튜브 열어줘"))
    }

    @Test fun scheduleListAndDeleteMatching() {
        val tz = TimeZone.getTimeZone("Asia/Seoul")
        val s1 = Schedule(1L, "영단어 테스트", "영단어 테스트 해줘", 21, 30, RepeatMode.DAILY, true, 100L, 0, 5000L, "", 0)
        val s2 = Schedule(2L, "아침 날씨", "날씨 알려줘", 8, 0, RepeatMode.ONCE, true, 200L, 0, 6000L, "", 0)
        val items = listOf(s2, s1) // 최신이 앞

        assertEquals("영단어 테스트", ScheduleTools.matchForDelete(items, null, "영단어")!!.title)
        assertEquals("아침 날씨", ScheduleTools.matchForDelete(items, 2L, "영단어")!!.title)
        assertEquals("아침 날씨", ScheduleTools.matchForDelete(items, null, "아까 예약")!!.title)
        assertEquals("아침 날씨", ScheduleTools.matchForDelete(items, null, "")!!.title)
        assertNull(ScheduleTools.matchForDelete(items, null, "없는 이름"))

        val text = ScheduleTools.listText(items, 1000L, tz)
        assertTrue(text.contains("#1"))
        assertTrue(text.contains("영단어 테스트"))
        assertTrue(text.contains("21:30"))
        assertTrue(text.contains("매일"))
        assertTrue(ScheduleTools.listText(emptyList(), 1000L, tz).contains("예약이 없"))
        val desc = ScheduleTools.describe(s1, 1000L, tz)
        assertTrue(desc.contains("21:30"))
        assertTrue(desc.contains("매일"))
        assertTrue(desc.contains("켜짐"))
    }

    @Test fun promptKnowsScheduleTools() {
        val create = Prompt.parse("""{"thought":"예약","action":"create_schedule","args":{"title":"영단어","prompt":"영단어 테스트","hour":21,"minute":30,"repeat":"daily"}}""")
        assertNotNull(create)
        assertEquals("create_schedule", create!!.name)
        assertEquals("list_schedules", Prompt.parse("""{"action":"list_schedules","args":{}}""")!!.name)
        assertEquals("delete_schedule", Prompt.parse("""{"action":"delete_schedule","args":{"id":3}}""")!!.name)
        assertTrue(Prompt.SYSTEM.contains("create_schedule"))
        assertTrue(Prompt.SYSTEM.contains("list_schedules"))
        assertTrue(Prompt.SYSTEM.contains("delete_schedule"))
        assertTrue(Prompt.SYSTEM.contains("예약 도구"))
    }

    // ─────────── 사이드바 메뉴 정리 (1.0.24) ───────────

    @Test fun sidebarWorkspaceMenuKeepsCodingAndDropsScheduleAndCamera() {
        val titles = workspaceItems.map { it.title }
        // `</> 코딩` 메뉴는 사이드바에 유지 — 탭하면 코딩 능력이 켜진 새 채팅이 열린다
        assertTrue(titles.contains("코딩"))
        assertTrue(workspaceItems.any { it.screen == Screen.CODE && it.glyph == com.nexus.agent.ui.Glyph.CODE })
        // 예약은 채팅 능력으로만 동작 → 사이드바 메뉴에서 제거
        assertFalse(titles.contains("예약"))
        assertTrue(workspaceItems.none { it.screen == Screen.SCHEDULES })
        // 라이브 카메라는 전화(음성 통화) 화면으로 통합 → 사이드바 메뉴에서 제거
        assertFalse(titles.contains("라이브 카메라"))
        // 1.0.34 에서 `자동화`(멀티 에이전트 협업실) 메뉴가 추가돼 9 → 10개
        assertTrue(titles.contains("자동화"))
        assertEquals(10, workspaceItems.size)
    }
}
