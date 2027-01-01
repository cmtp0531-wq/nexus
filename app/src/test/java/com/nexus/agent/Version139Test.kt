package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.nexus.agent.agent.Prompt
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.ui.ChartPoint
import com.nexus.agent.ui.DarkNexusPalette
import com.nexus.agent.ui.LightNexusPalette
import com.nexus.agent.ui.NexusColors
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.ui.WIDGET_HEIGHT_DP
import com.nexus.agent.ui.blendPalettes
import com.nexus.agent.ui.widgetHtml
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.39 —
 * ① 리치 출력 명령어: {boxstart} 무제한 문서 박스 · {quiz_mc}/{quiz_sa} 인터랙티브 퀴즈 · {chart} 도표 ·
 *    {callout}/{steps}/{spoiler} · {widget}/{sim} 인라인 인터랙티브 시뮬레이션
 * ② Prompt.RICH_FORMAT_GUIDE (성실 작성 · 퀴즈 · 도표 · 물리/수학 시뮬레이션 위젯 지침)
 * ③ VoiceTuning 리치 태그·HTML 음성 스트립
 * ④ 라이트/다크/시스템 테마 + 동적 팔레트 (NexusPalette · blendPalettes · Settings.themeMode)
 * ⑤ 버전 39
 */
class Version139Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun richSrc() = src("src/main/java/com/nexus/agent/ui/RichBlocks.kt")
    private fun markdownSrc() = src("src/main/java/com/nexus/agent/ui/MarkdownText.kt")
    private fun themeSrc() = src("src/main/java/com/nexus/agent/ui/Theme.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")

    // ─────────── 1. {boxstart} ... {boxend} 분량 무제한 문서 박스 ───────────

    @Test fun boxBlockParsesTitleDefaultAndUltraLongBody() {
        val blocks = RichBlockParser.parse("앞 글\n{boxstart:나의 소설}\n첫 문단입니다.\n둘째 문단입니다.\n{boxend}\n뒤 글")
        assertEquals(3, blocks.size)
        assertEquals(RichBlock.Text("앞 글"), blocks[0])
        val box = blocks[1] as RichBlock.BoxDoc
        assertEquals("나의 소설", box.title)
        assertEquals("첫 문단입니다.\n둘째 문단입니다.", box.body)
        assertEquals(RichBlock.Text("뒤 글"), blocks[2])

        // 제목을 생략하면 기본 제목
        val def = RichBlockParser.parse("{boxstart}제목 없는 문서{/boxstart}").single() as RichBlock.BoxDoc
        assertEquals("작성 문서", def.title)
        assertEquals("제목 없는 문서", def.body)

        // 책 한 권 분량(50,000자 초과)도 한 글자도 잃지 않고 보존
        val para = "이 문단은 아주 긴 소설의 한 줄입니다. 생략하지 않고 끝까지 씁니다. ".repeat(10) + "\n"
        val longBody = para.repeat(200).trim()
        assertTrue("초장문이 50,000자를 넘어야 한다 (${longBody.length})", longBody.length > 50_000)
        val long = RichBlockParser.parse("{boxstart:대하소설}\n$longBody\n{boxend}").single() as RichBlock.BoxDoc
        assertEquals("대하소설", long.title)
        assertEquals(longBody, long.body)

        // 접기 미리보기는 줄바꿈 경계에서 자르고, 원문의 접두부이며, 펼치면 전체가 보인다
        val preview = RichBlockParser.previewText(longBody, 2500)
        assertTrue(preview.length in 1000..2500)
        assertTrue(longBody.startsWith(preview))
        assertTrue(RichBlockParser.previewText("짧은 글", 2500) == "짧은 글")
    }

    // ─────────── 2. {quiz_mc} / {quiz_sa} 인터랙티브 퀴즈 ───────────

    @Test fun quizMcParsesPipeAndNewlineFormats() {
        // 파이프 형식
        val mc = RichBlockParser.parse("{quiz_mc}대한민국의 수도는 어디일까? | 서울 | 부산 | 대구 | 인천 | 1 | 서울은 대한민국의 수도이다.{/quiz_mc}").single() as RichBlock.QuizMc
        assertEquals("대한민국의 수도는 어디일까?", mc.question)
        assertEquals(listOf("서울", "부산", "대구", "인천"), mc.options)
        assertEquals(0, mc.answerIndex)
        assertEquals("서울은 대한민국의 수도이다.", mc.explanation)

        // 줄바꿈 형식 + 보기가 숫자인 경우 + 보기 번호 접두사 정리
        val nl = RichBlockParser.parse(
            "{quiz_mc}\n1 + 1 은?\n1\n2\n3\n2\n두 수를 더하면 2이다.\n{/quiz_mc}"
        ).single() as RichBlock.QuizMc
        assertEquals("1 + 1 은?", nl.question)
        assertEquals(listOf("1", "2", "3"), nl.options)
        assertEquals(1, nl.answerIndex)
        assertEquals("두 수를 더하면 2이다.", nl.explanation)

        val marked = RichBlockParser.parse("{quiz_mc}문제? | ① 하나 | ② 둘 | B) 셋 | 3 | 해설{/quiz_mc}").single() as RichBlock.QuizMc
        assertEquals(listOf("하나", "둘", "셋"), marked.options)
        assertEquals(2, marked.answerIndex)

        // 정답 번호가 없거나 너무 적은 토큰은 안전하게 처리
        val noAns = RichBlockParser.parse("{quiz_mc}질문만 | 보기1 | 보기2{/quiz_mc}").single() as RichBlock.QuizMc
        assertEquals(-1, noAns.answerIndex)
        assertNull(RichBlockParser.parseQuizMc("토큰이 하나뿐"))
    }

    @Test fun quizSaParsesQuestionModelAnswerAndHint() {
        val sa = RichBlockParser.parse("{quiz_sa}광합성의 반응식을 쓰시오. | 6CO2 + 6H2O → C6H12O6 + 6O2 | 식물이 빛 에너지로 양분을 만드는 과정{/quiz_sa}").single() as RichBlock.QuizSa
        assertEquals("광합성의 반응식을 쓰시오.", sa.question)
        assertEquals("6CO2 + 6H2O → C6H12O6 + 6O2", sa.modelAnswer)
        assertEquals("식물이 빛 에너지로 양분을 만드는 과정", sa.hint)

        assertTrue(RichBlockParser.subjectiveMatches("6CO2 + 6H2O → C6H12O6 + 6O2", sa.modelAnswer))
        assertTrue(RichBlockParser.subjectiveMatches("  서울 ", "서울"))
        assertFalse(RichBlockParser.subjectiveMatches("부산", "서울"))
        assertFalse(RichBlockParser.subjectiveMatches("", "서울"))
    }

    // ─────────── 3. {chart} 도표 ───────────

    @Test fun chartParsesBarLinePieWithUnits() {
        val bar = RichBlockParser.parse("{chart:bar:과목별 점수}국어:85점 | 수학:92점 | 영어:78점{/chart}").single() as RichBlock.Chart
        assertEquals("bar", bar.type)
        assertEquals("과목별 점수", bar.title)
        assertEquals(3, bar.points.size)
        assertEquals(ChartPoint("국어", 85f, "85점", "점"), bar.points[0])
        assertEquals(92f, bar.points[1].value, 0.001f)
        assertEquals(78f, bar.points[2].value, 0.001f)

        val line = RichBlockParser.parse("{chart:line:월별 매출}\n1월:1,200만 | 2월:1,500만\n{/chart}").single() as RichBlock.Chart
        assertEquals("line", line.type)
        assertEquals("월별 매출", line.title)
        assertEquals(1200f, line.points[0].value, 0.001f)
        assertEquals("만", line.points[0].unit)

        val pie = RichBlockParser.parse("{chart:pie:비율}A:45% | B:30% | C:25%{/chart}").single() as RichBlock.Chart
        assertEquals("pie", pie.type)
        assertEquals(3, pie.points.size)
        assertEquals(45f, pie.points[0].value, 0.001f)
        assertEquals("%", pie.points[0].unit)

        // type 생략·알 수 없는 type 은 bar + 제목으로
        val fallback = RichBlockParser.parse("{chart:인구 변화}서울:940만 | 부산:330만{/chart}").single() as RichBlock.Chart
        assertEquals("bar", fallback.type)
        assertEquals("인구 변화", fallback.title)

        // 값이 숫자가 아닌 항목은 건너뛰고, 전부 잘못되면 일반 텍스트로 폴백
        val partial = RichBlockParser.parse("{chart:bar:테스트}좋음:5 | 잘못된항목 | 나쁨:2{/chart}").single() as RichBlock.Chart
        assertEquals(2, partial.points.size)
        val bad = RichBlockParser.parse("{chart:bar:제목}값없음 | 이것도없음{/chart}").single()
        assertTrue(bad is RichBlock.Text)
    }

    // ─────────── 4. callout · steps · spoiler · 깨진 태그 폴백 ───────────

    @Test fun calloutStepsSpoilerParseAndBrokenTagsFallBack() {
        val callout = RichBlockParser.parse("{callout:핵심 요약}중력은 질량이 있는 물체 사이의 끌어당김이다.{/callout}").single() as RichBlock.Callout
        assertEquals("핵심 요약", callout.title)
        assertEquals("중력은 질량이 있는 물체 사이의 끌어당김이다.", callout.body)
        assertEquals("핵심", (RichBlockParser.parse("{callout}내용{/callout}").single() as RichBlock.Callout).title)

        val steps = RichBlockParser.parse("{steps:풀이 순서}1. 문제 읽기 | 2. 조건 정리 | 3. 식 세우기{/steps}").single() as RichBlock.Steps
        assertEquals("풀이 순서", steps.title)
        assertEquals(listOf("문제 읽기", "조건 정리", "식 세우기"), steps.items)

        val spoiler = RichBlockParser.parse("{spoiler:정답 보기}정답은 5이다.{/spoiler}").single() as RichBlock.Spoiler
        assertEquals("정답 보기", spoiler.label)
        assertEquals("정답은 5이다.", spoiler.body)

        // 닫는 태그가 없거나 깨진 경우: 예외 없이 일반 텍스트로 안전 폴백
        // 1.0.101 — 닫히지 않은 {boxstart:…} 마커는 말풍선에 원문 그대로 새지 않게 마커만 지우고 본문 글은 남긴다
        val unclosed = "앞 {boxstart:제목}본문만 있고 닫는 태그가 아직 안 옴"
        val fb = RichBlockParser.parse(unclosed)
        assertEquals(1, fb.size)
        assertTrue(fb[0] is RichBlock.Text)
        assertEquals("앞 본문만 있고 닫는 태그가 아직 안 옴", (fb[0] as RichBlock.Text).text)
        assertFalse((fb[0] as RichBlock.Text).text.contains("boxstart"))
        assertTrue(RichBlockParser.parse("{quiz_mc}질문 | 보기 | 1 | 해설").single() is RichBlock.Text)
        assertTrue(RichBlockParser.parse("{chart:bar:제목}A:1").single() is RichBlock.Text)
        // 짝 없는 닫는 태그도 그냥 텍스트
        assertTrue(RichBlockParser.parse("그냥 {/boxend} 글").single() is RichBlock.Text)

        // 리치 블록이 섞여 있는지 감지
        assertTrue(RichBlockParser.hasRichContent("앞{boxstart}본문{boxend}"))
        assertTrue(RichBlockParser.hasRichContent("{quiz_mc}...{/quiz_mc}"))
        assertFalse(RichBlockParser.hasRichContent("일반 마크다운 **굵게**"))
    }

    // ─────────── 5. 인라인 인터랙티브 위젯 {widget} / {sim} ───────────

    @Test fun widgetAndSimParseWithDefaultTitleAndCodeFence() {
        val w = RichBlockParser.parse("{widget:포물선 운동}<canvas id=\"c\"></canvas><input type=\"range\" id=\"speed\" min=\"0\" max=\"50\"><script>function draw(){}</script>{/widget}").single() as RichBlock.Widget
        assertEquals("포물선 운동", w.title)
        assertTrue(w.source.contains("<canvas id=\"c\">"))
        assertTrue(w.source.contains("input type=\"range\""))
        assertTrue(w.source.contains("<script>function draw(){}</script>"))

        val sim = RichBlockParser.parse("{sim}<svg id=\"s\"></svg><script>let a=1;</script>{/sim}").single() as RichBlock.Widget
        assertEquals("인터랙티브 시뮬레이션", sim.title)
        assertTrue(sim.source.contains("<svg id=\"s\">"))

        // 코드 펜스가 섞여도 벗겨 낸다
        val fenced = RichBlockParser.parse("{widget:함수 그래프}\n```html\n<canvas id=\"g\"></canvas>\n<script>draw()</script>\n```\n{/widget}").single() as RichBlock.Widget
        assertEquals("함수 그래프", fenced.title)
        assertEquals("<canvas id=\"g\"></canvas>\n<script>draw()</script>", fenced.source)

        // 빈 위젯·닫히지 않은 위젯은 안전 폴백
        assertTrue(RichBlockParser.parse("{widget:빈 위젯}{/widget}").single() is RichBlock.Text)
        assertTrue(RichBlockParser.parse("{widget:안 닫힘}<div>x</div>").single() is RichBlock.Text)
    }

    @Test fun widgetHtmlWrapsFragmentAndInjectsThemeCssVars() {
        val dark = widgetHtml("<div>hi</div>", dark = true)
        assertTrue(dark.contains("<!doctype html>"))
        assertTrue(dark.contains("--nox-bg:#15161A"))
        assertTrue(dark.contains("--nox-fg:#F5F5F7"))
        assertTrue(dark.contains("--nox-accent:#8C9EFF"))
        assertTrue(dark.contains("<div>hi</div>"))
        assertTrue(dark.contains("color-scheme:dark"))
        assertTrue("위젯 배경도 테마 변수를 따라야 한다(크게 보기에서도 읽힘)", dark.contains("background:var(--nox-bg)"))

        val light = widgetHtml("<canvas></canvas><script>1</script>", dark = false)
        assertTrue(light.contains("--nox-bg:#FFFFFF"))
        assertTrue(light.contains("--nox-fg:#18181B"))
        assertTrue(light.contains("--nox-accent:#2563EB"))
        assertTrue(light.contains("color-scheme:light"))

        // 완전한 HTML 문서에는 <head> 안에 스타일만 주입하고 문서를 두 번 감싸지 않는다
        val full = widgetHtml("<!doctype html><html><head><title>t</title></head><body><p>x</p></body></html>", dark = false)
        assertTrue(full.contains("--nox-bg:#FFFFFF"))
        assertEquals(1, Regex("(?i)<!doctype").findAll(full).count())
        assertEquals(1, Regex("(?i)<body").findAll(full).count())
        assertTrue(full.contains("</style></head>"))
    }

    // ─────────── 6. 음성(TTS) 리치 태그·HTML 스트립 ───────────

    @Test fun voiceStripsRichTagsAndWidgetHtml() {
        val text = "설명을 시작합니다. " +
            "{boxstart:나의 글}긴 글 본문 내용입니다.{/boxend} " +
            "{quiz_mc}수도는? | 서울 | 부산 | 1 | 해설입니다{/quiz_mc} " +
            "{quiz_sa}광합성이란? | 빛으로 양분을 만든다 | 힌트입니다{/quiz_sa} " +
            "{chart:bar:과목 점수}국어:85점 | 수학:92점{/chart} " +
            "{callout:주의}이것을 조심하세요{/callout} " +
            "{steps}첫째 | 둘째{/steps} " +
            "{spoiler:정답}숨겨진 답{/spoiler} " +
            "{widget:포물선 운동}<canvas id=\"c\"></canvas><script>function draw(){alert('x')}</script>{/widget} 끝."

        val s = VoiceTuning.stripRichTags(text)
        assertFalse("리치 태그 중괄호가 남으면 안 된다", s.contains("{") || s.contains("}"))
        assertFalse("위젯 HTML/JS 코드가 음성에 남으면 안 된다", s.contains("<canvas") || s.contains("function") || s.contains("alert") || s.contains("</script>"))
        assertFalse("퀴즈 보기·해설은 읽지 않는다", s.contains("보기") || s.contains("서울") || s.contains("해설입니다"))
        assertTrue("문서 박스 본문은 살린다", s.contains("긴 글 본문 내용입니다."))
        assertTrue("퀴즈 질문은 읽는다", s.contains("수도는?"))
        assertTrue("도표는 제목·라벨·값을 요약해 읽는다", s.contains("과목 점수") && s.contains("국어 85점"))
        assertTrue("콜아웃·체크리스트·스포일러 내용은 살린다", s.contains("이것을 조심하세요") && s.contains("첫째, 둘째") && s.contains("숨겨진 답"))
        assertTrue("위젯은 안내 문장만 남긴다", s.contains("포물선 운동: 화면에서 직접 조작해 볼 수 있어요."))
        assertTrue(s.endsWith("끝."))

        // 기기 TTS 폴백 스트립도 태그·HTML 이 남지 않는다
        val chunks = VoiceTuning.stripForSystemTts(listOf(text))
        assertEquals(1, chunks.size)
        assertFalse(chunks[0].contains("{") || chunks[0].contains("<script"))
        assertTrue(chunks[0].contains("수도는?"))

        // Prompt.stripForVoice 별칭
        val pv = Prompt.stripForVoice(text)
        assertFalse(pv.contains("<canvas") || pv.contains("{widget"))
        assertTrue(pv.contains("긴 글 본문 내용입니다."))

        // cleanText(음성 읽기용)도 리치 태그를 지운다
        val cleaned = VoiceTuning.cleanText(text)
        assertFalse(cleaned.contains("{widget") || cleaned.contains("<canvas") || cleaned.contains("quiz_mc"))
    }

    // ─────────── 7. Prompt.RICH_FORMAT_GUIDE · 성실 작성 지침 ───────────

    @Test fun richFormatGuideCoversAllCommandsAndIsInjected() {
        val g = Prompt.RICH_FORMAT_GUIDE
        listOf(
            "{boxstart", "{boxend}", "{quiz_mc}", "{quiz_sa}", "{chart", "{callout", "{steps", "{spoiler",
            "{widget", "{sim", "bar|line|pie", "<input type=\"range\">", "<canvas>", "<svg>",
        ).forEach { assertTrue("RICH_FORMAT_GUIDE 에 '$it' 안내가 있어야 한다", g.contains(it)) }
        assertTrue("생략 금지·성실 작성 지침", g.contains("생략") && g.contains("성실"))
        assertTrue("분량 제한 없음 명시", g.contains("분량 제한"))
        assertTrue("물리 법칙 시뮬레이션 예시", g.contains("포물선") && g.contains("진자") && g.contains("옴의 법칙"))
        assertTrue("다크/라이트 CSS 변수 안내", g.contains("--nox-bg") && g.contains("--nox-accent"))

        // 시스템 프롬프트 + 대화/학습/글쓰기 시스템에 모두 삽입
        assertTrue(Prompt.SYSTEM.contains("리치 출력 명령어"))
        assertTrue(Prompt.SYSTEM.contains("{boxstart"))
        assertTrue(Prompt.learningSystem("NOX").contains("{quiz_mc"))
        assertTrue(Prompt.learningSystem("NOX").contains("{widget"))
        assertTrue(Prompt.writingSystem("NOX").contains("{boxstart"))
        assertTrue(Prompt.writingSystem("NOX").contains("생략하지 말고"))
        val e = engineSrc()
        val chatSys = e.substring(e.indexOf("private fun chatSystem("), e.indexOf("private fun buildChatUser("))
        assertTrue("chatSystem 에 RICH_FORMAT_GUIDE 삽입", chatSys.contains("Prompt.RICH_FORMAT_GUIDE"))
        val learning = e.substring(e.indexOf("private suspend fun runLearning("), e.indexOf("private suspend fun runWriting("))
        assertTrue("runLearning 에 RICH_FORMAT_GUIDE 삽입", learning.contains("Prompt.RICH_FORMAT_GUIDE"))
        val writing = e.substring(e.indexOf("private suspend fun runWriting("), e.indexOf("private suspend fun runWriting(") + 3500)
        assertTrue("runWriting 에 RICH_FORMAT_GUIDE 삽입", writing.contains("Prompt.RICH_FORMAT_GUIDE"))
        // 글쓰기·일반 모드 토큰 충분 확보
        assertTrue(Prompt.ModeTuning.forMode("general").maxTokens >= 8192)
        assertTrue(Prompt.ModeTuning.forMode("writing").maxTokens >= 8192)
    }

    // ─────────── 8. 라이트 / 다크 / 시스템 테마 & 동적 팔레트 ───────────

    @Test fun palettesThemeModeAndBlendWork() {
        // 다크 (1.0.103 Apple Liquid Glass: #07070B 캔버스 · #101018 · glass tint #1A1826 · Apple Blue #0A84FF)
        assertTrue(DarkNexusPalette.dark)
        assertEquals(Color(0xFF121215), DarkNexusPalette.Bg)
        assertEquals(Color(0xFF1C1C1F), DarkNexusPalette.Panel)
        assertEquals(Color(0xFF232328), DarkNexusPalette.Panel2)
        assertEquals(Color(0xFFE2E2E7), DarkNexusPalette.Text)
        assertEquals(Color(0xFFE5E5E7), DarkNexusPalette.Accent)

        // 라이트 (clean studio: #F5F5F9 배경 · 화이트 글래스 · #1C1C1E 텍스트)
        assertFalse(LightNexusPalette.dark)
        assertEquals(Color(0xFFF2F2F7), LightNexusPalette.Bg)
        assertEquals(Color(0xFFFFFFFF), LightNexusPalette.Panel)
        assertEquals(Color(0xFFE9E9ED), LightNexusPalette.Panel2)
        assertEquals(Color(0xFF1C1C1E), LightNexusPalette.Text)
        assertEquals(Color.Black.copy(alpha = 0.08f), LightNexusPalette.Hairline)
        assertNotEquals(DarkNexusPalette.Bg, LightNexusPalette.Bg)
        assertNotEquals(DarkNexusPalette.UserBubble, LightNexusPalette.UserBubble)
        // 라이트 배경은 밝고 글자는 어둡다
        assertTrue(LightNexusPalette.Bg.luminance() > 0.85f)
        assertTrue(LightNexusPalette.Text.luminance() < 0.05f)
        assertTrue(DarkNexusPalette.Bg.luminance() < 0.05f)
        assertTrue(DarkNexusPalette.Text.luminance() > 0.70f)

        // NexusColors 전역 창구: setDark 로 전체 프로퍼티가 즉시 전환된다
        try {
            NexusColors.setDark(false)
            assertFalse(NexusColors.isDark)
            assertEquals(LightNexusPalette.Bg, NexusColors.Bg)
            assertEquals(LightNexusPalette.Panel, NexusColors.Panel)
            assertEquals(LightNexusPalette.Text, NexusColors.Text)
            assertEquals(LightNexusPalette.OnMist, NexusColors.OnMist)
            NexusColors.setDark(true)
            assertTrue(NexusColors.isDark)
            assertEquals(DarkNexusPalette.Bg, NexusColors.Bg)
            assertEquals(DarkNexusPalette.Text, NexusColors.Text)
        } finally {
            NexusColors.setDark(true)
        }

        // 블렌딩: 양 끝은 원본 그대로, 중간은 두 팔레트 사이
        assertEquals(DarkNexusPalette, blendPalettes(DarkNexusPalette, LightNexusPalette, 0f))
        assertEquals(LightNexusPalette, blendPalettes(DarkNexusPalette, LightNexusPalette, 1f))
        val mid = blendPalettes(DarkNexusPalette, LightNexusPalette, 0.5f)
        assertNotEquals(DarkNexusPalette.Bg, mid.Bg)
        assertNotEquals(LightNexusPalette.Bg, mid.Bg)
        assertFalse(mid.dark)
        // 클램핑
        assertEquals(DarkNexusPalette, blendPalettes(DarkNexusPalette, LightNexusPalette, -1f))
        assertEquals(LightNexusPalette, blendPalettes(DarkNexusPalette, LightNexusPalette, 2f))

        // Settings.themeMode 값 검증·해석
        assertEquals(Settings.THEME_DARK, Settings.cleanThemeMode(null))
        assertEquals(Settings.THEME_DARK, Settings.cleanThemeMode("이상한값"))
        assertEquals(Settings.THEME_LIGHT, Settings.cleanThemeMode(" LIGHT "))
        assertEquals(Settings.THEME_SYSTEM, Settings.cleanThemeMode("System"))
        assertEquals(listOf("dark", "light", "system"), Settings.THEME_MODES)
        assertEquals("다크", Settings.themeLabelOf("dark"))
        assertEquals("라이트", Settings.themeLabelOf("light"))
        assertEquals("시스템", Settings.themeLabelOf("system"))
        assertTrue(Settings.resolveDark("dark", systemDark = false))
        assertFalse(Settings.resolveDark("light", systemDark = true))
        assertTrue(Settings.resolveDark("system", systemDark = true))
        assertFalse(Settings.resolveDark("system", systemDark = false))

        // 설정 스냅샷 동기화 왕복
        val json = SettingsSnapshot(themeMode = Settings.THEME_LIGHT).settingsJson()
        assertTrue(json.contains("\"themeMode\":\"light\""))
        assertEquals("light", SettingsSnapshot.fromSettingsJson(json)!!.themeMode)
        assertEquals("dark", SettingsSnapshot(themeMode = "purple").sanitized().themeMode)
        assertTrue(json.contains("\"themeMode\""))
    }

    @Test fun themeSourceInvariants() {
        val theme = themeSrc()
        assertTrue(theme.contains("data class NexusPalette("))
        assertTrue(theme.contains("val DarkNexusPalette"))
        assertTrue(theme.contains("val LightNexusPalette"))
        assertTrue(theme.contains("var activePalette by mutableStateOf(DarkNexusPalette)"))
        assertTrue(theme.contains("fun blendPalettes("))
        assertTrue(theme.contains("isSystemInDarkTheme()"))
        assertTrue(theme.contains("Settings.resolveDark(themeMode, systemDark)"))
        assertTrue(theme.contains("animateFloatAsState("))
        assertTrue(theme.contains("lightColorScheme("))
        assertTrue(theme.contains("val UserBubble: Color get()"))
        assertTrue(theme.contains("val OnMist: Color get()"))

        val s = settingsSrc()
        assertTrue(s.contains("var themeMode: String"))
        assertTrue(s.contains("putString(\"theme_mode\""))
        assertTrue(s.contains("themeMode = themeMode"))
        assertTrue(s.contains("fun resolveDark("))

        val hub = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")
        assertTrue(hub.contains("ThemeModeCard"))
        assertTrue(hub.contains("Settings.THEME_LIGHT") && hub.contains("Settings.THEME_SYSTEM"))
        assertTrue(hub.contains("animateColorAsState"))

        val home = homeSrc()
        assertTrue(home.contains("SidebarThemeToggle()"))
        assertTrue(home.contains("Settings.themeLabelOf(mode)"))
        assertTrue(home.contains("background(NexusColors.UserBubble)"))
        assertTrue(home.contains("NexusColors.UserBubbleText"))
        assertTrue(home.contains("background(NexusColors.SidebarBg)"))

        val main = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
        assertTrue(main.contains("val darkTheme = NexusColors.isDark"))
        assertTrue(main.contains("SystemBarStyle.light("))
    }

    // ─────────── 9. 인터랙티브 렌더러 소스 불변식 ───────────

    @Test fun richRenderersAndInlineWidgetInvariants() {
        val r = richSrc()
        // 파서·자료형
        assertTrue(r.contains("sealed interface RichBlock"))
        assertTrue(r.contains("object RichBlockParser"))
        assertTrue(r.contains("data class Widget("))
        assertTrue(r.contains("fun widgetHtml(source: String, dark: Boolean): String"))

        // 문서 박스: 분량 무제한 · 글자수 · 복사 · TXT 저장 · 펼치기
        val box = r.substring(r.indexOf("private fun BoxDocView("), r.indexOf("const val BOX_COLLAPSE_CHARS"))
        assertTrue(box.contains("\${b.body.length}자"))
        assertTrue(box.contains("ClaudeButton(\"복사\""))
        assertTrue(box.contains("ClaudeButton(\"TXT 저장\""))
        assertTrue(box.contains("ArtifactShare.saveToDownloads(context, fileName, b.body)"))
        assertTrue(box.contains("전체 펼치기"))
        assertTrue(box.contains("MarkdownPlain("))
        assertFalse("문서 박스 본문에 높이 제한을 두면 안 된다", box.contains("heightIn("))
        assertFalse("문서 박스 본문에 maxLines 제한을 두면 안 된다", box.contains("maxLines = 20") || box.contains("maxLines = 10"))

        // 객관식·주관식 퀴즈
        val mc = r.substring(r.indexOf("private fun QuizMcView("), r.indexOf("private fun QuizSaView("))
        assertTrue(mc.contains("selected < 0"))
        assertTrue(mc.contains("NexusColors.Green") && mc.contains("NexusColors.Red"))
        assertTrue(mc.contains("animateColorAsState("))
        assertTrue(mc.contains("다시 풀기"))
        assertTrue(mc.contains("정답이에요!"))
        assertTrue(mc.contains("AnimatedVisibility("))
        val sa = r.substring(r.indexOf("private fun QuizSaView("), r.indexOf("// ── {chart"))
        assertTrue(sa.contains("OutlinedTextField("))
        assertTrue(sa.contains("힌트 보기"))
        assertTrue(sa.contains("정답 확인"))
        assertTrue(sa.contains("모범답안"))
        assertTrue(sa.contains("내 답"))

        // 도표: Canvas + Animatable + bar/line/pie
        val chart = r.substring(r.indexOf("private fun ChartView("), r.indexOf("// ── {callout"))
        assertTrue(chart.contains("Canvas("))
        assertTrue(chart.contains("Animatable(0f)"))
        assertTrue(chart.contains("drawRoundRect("))
        assertTrue(chart.contains("cubicTo("))
        assertTrue(chart.contains("drawArc("))
        assertTrue(chart.contains("measureText") || chart.contains("measurer.measure("))

        // 콜아웃·체크리스트·스포일러
        assertTrue(r.contains("private fun CalloutView("))
        val steps = r.substring(r.indexOf("private fun StepsView("), r.indexOf("private fun SpoilerView("))
        assertTrue(steps.contains("mutableStateListOf<Boolean>()"))
        assertTrue(steps.contains("checked[i] = !on"))
        assertTrue(steps.contains("TextDecoration.LineThrough"))
        val spoiler = r.substring(r.indexOf("private fun SpoilerView("), r.indexOf("// ── {widget"))
        assertTrue(spoiler.contains("AnimatedVisibility("))
        assertTrue(spoiler.contains("animateFloatAsState("))

        // 인라인 위젯: 채팅 안 WebView · 터치 충돌 방지 · 테마 배경 · 크게 보기 · 새로고침
        val widget = r.substring(r.indexOf("private fun InlineWidgetBlock("), r.indexOf("const val WIDGET_HEIGHT_DP"))
        assertTrue(widget.contains("AndroidView("))
        assertTrue(widget.contains("WebView(ctx)"))
        assertTrue(widget.contains("ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT"))
        assertTrue(widget.contains("height(WIDGET_HEIGHT_DP.dp)"))
        assertTrue(widget.contains("settings.javaScriptEnabled = true"))
        assertTrue(widget.contains("requestDisallowInterceptTouchEvent(true)"))
        assertTrue(widget.contains("loadDataWithBaseURL("))
        assertTrue(widget.contains("setBackgroundColor(bgColor)"))
        assertTrue(widget.contains("ClaudeButton(\"새로고침\""))
        assertTrue(widget.contains("ClaudeButton(\"크게 보기\""))
        assertTrue(widget.contains("ArtifactSheet.open("))
        assertEquals(360, WIDGET_HEIGHT_DP)

        // 마크다운과 연결 + 타이핑 건너뛰기
        val md = markdownSrc()
        assertTrue(md.contains("RichBlockParser.parse(text)"))
        assertTrue(md.contains("RichBlockView(block, color, fontSize, lineHeight)"))
        assertTrue(md.contains("internal fun MarkdownPlain("))
        assertTrue(homeSrc().contains("!RichBlockParser.hasRichContent(item.text)"))
        assertTrue(speakerSrc().contains("fun stripRichTags(text: String)"))
        assertTrue(speakerSrc().contains("stripRichTags(stripAudioTags(it))"))
    }

    // ─────────── 10. 버전 39 ───────────

    @Test fun versionBumpedTo139() {
        // 1.0.40 — 현재 버전은 40 이라 README 이력과 "39 이상"만 확인한다 (계획에 따라 완화)
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 39 이상이어야 합니다", code >= 39)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.39"))
        assertTrue(readme.contains("## NOX 1.0.38"))
    }
}
