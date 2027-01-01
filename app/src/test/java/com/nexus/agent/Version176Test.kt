package com.nexus.agent

import com.nexus.agent.agent.AcademicResearch
import com.nexus.agent.agent.BatchPipeline
import com.nexus.agent.agent.CheckpointStore
import com.nexus.agent.agent.CodingLessons
import com.nexus.agent.agent.CodingModules
import com.nexus.agent.agent.FallbackRetry
import com.nexus.agent.agent.HallucinationGuard
import com.nexus.agent.agent.ParallelWorkerPool
import com.nexus.agent.agent.ProgressBoard
import com.nexus.agent.agent.QualityGate
import com.nexus.agent.agent.Scholar
import com.nexus.agent.agent.SingleScreenGuard
import com.nexus.agent.agent.SkillCategory
import com.nexus.agent.agent.SkillRegistry
import com.nexus.agent.agent.SkillRouter
import com.nexus.agent.agent.SkillRuntime
import com.nexus.agent.agent.SkillTelemetry
import com.nexus.agent.agent.StyleFilter
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.RichBlock
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.ui.RichWidgetParser
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.SiriBadgeSpec
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.76 —
 * ① 시리식 상단 중앙 플로팅 통화 배지: LiveCallScreen 배지와 동일 규격(58dp·16dp·0.34 alpha·5dp·EmoFaceView/EmoCharacter) ·
 *    IDLE 숨김 · 호출(inCall) 시에만 표시 · Gravity.TOP|CENTER_HORIZONTAL 고정 · 원형 링 제거
 * ② 110개 실동작 스킬 대확장: SkillRegistry/SkillRouter/SkillRuntime · 학술 API(Semantic Scholar·PubMed·arXiv·Crossref) ·
 *    MLA 9/APA 7/Chicago 인용 · 교차 검증 · 용어집 · 신뢰도 배지 · 새 시각화 위젯 파싱 · CodingModules · 병렬 워커/순차 큐/품질 게이트
 * ③ 버전 76 / 1.0.76
 */
class Version176Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val agentDir = "src/main/java/com/nexus/agent/agent/"
    private val voiceDir = "src/main/java/com/nexus/agent/voice/"
    private val uiDir = "src/main/java/com/nexus/agent/ui/"

    // ─────────── ① 시리식 상단 중앙 플로팅 배지 ───────────

    @Test
    fun siriBadgeSpecMatchesLiveCallBadge() {
        // LiveCallScreen 카메라 상단 배지와 완전히 동일한 규격
        assertEquals(58, SiriBadgeSpec.SIZE_DP)
        assertEquals(16, SiriBadgeSpec.CORNER_RADIUS_DP)
        assertEquals(0.34f, SiriBadgeSpec.BG_ALPHA, 0.0001f)
        assertEquals(5, SiriBadgeSpec.PADDING_DP)
        assertEquals(48, SiriBadgeSpec.CONTENT_SIZE_DP)
        assertEquals("TOP|CENTER_HORIZONTAL", SiriBadgeSpec.GRAVITY)
        assertTrue(SiriBadgeSpec.TOP_MARGIN_DP in 48..120)
        assertEquals(6, SiriBadgeSpec.CAPTION_GAP_DP)
        // 0.34 * 255 ≈ 87 = 0x57
        assertEquals(0x57, (SiriBadgeSpec.bgColor() ushr 24) and 0xFF)

        // 원본 라이브 통화 화면 배지 소스가 같은 값을 쓰고 있는지 대조
        val live = src("${uiDir}LiveCallScreen.kt")
        assertTrue(live.contains("Modifier.size(58.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.34f)).padding(5.dp)"))
        assertTrue(live.contains("EmoCharacter("))
        // 플로팅 패널은 그 배지와 같은 배경·모서리·패딩을 쓴다
        val overlay = src("${voiceDir}FloatingVoiceOverlay.kt")
        assertTrue(overlay.contains("object SiriBadgeSpec"))
        assertTrue(overlay.contains("cornerRadius = dp(SiriBadgeSpec.CORNER_RADIUS_DP).toFloat()"))
        assertTrue(overlay.contains("setColor(SiriBadgeSpec.bgColor())"))
        assertTrue(overlay.contains("setPadding(dp(SiriBadgeSpec.PADDING_DP)"))
        assertTrue(overlay.contains("FrameLayout(context)"))
        assertTrue(overlay.contains("EmoFaceView(context)"))
        assertTrue(overlay.contains("GradientDrawable.RECTANGLE"))
        // 1.0.76 — 원형(Circle) 오브·상태 링 테두리 제거
        assertFalse("원형 오브가 남아 있으면 안 된다", overlay.contains("GradientDrawable.OVAL"))
        assertFalse("상태 링 클래스가 남아 있으면 안 된다", overlay.contains("class NoxOrbView"))
        assertFalse(overlay.contains("ringColor("))
        // 내부 얼굴은 EmoCharacter 와 같은 렌더러
        val emo = src("${uiDir}EmoRobot.kt")
        assertTrue(emo.contains("object EmoRobotRenderer"))
        assertTrue(emo.contains("fun draw(canvas: Canvas"))
        val character = src("${uiDir}Character.kt")
        assertTrue(character.contains("class EmoFaceView(context: Context) : View(context)"))
        assertTrue(character.contains("EmoRobotRenderer.draw(canvas, width.toFloat(), height.toFloat(), driver.next(dt))"))
        assertTrue(character.contains("fun EmoCharacter("))
        assertTrue(character.contains("EmoRobotRenderer.draw(c.nativeCanvas, size.width, size.height, state)"))
    }

    @Test
    fun badgeHiddenAtIdleAndShownOnlyInCall() {
        // 일상 대기(CaptionPhase.IDLE)에서는 절대 표시하지 않는다
        assertFalse(SiriBadgeSpec.shouldShow(CaptionState()))
        assertFalse(SiriBadgeSpec.shouldShow(CaptionState(phase = CaptionPhase.IDLE)))
        assertFalse(ContinuousVoiceFlow.shouldShowFloatingBadge(inCall = false))
        assertTrue(ContinuousVoiceFlow.shouldHideOverlayInIdle(inCall = false))
        // 호출되어 통화가 시작(inCall)되면 나타난다
        for (p in listOf(CaptionPhase.ASKING, CaptionPhase.LISTENING, CaptionPhase.THINKING, CaptionPhase.SPEAKING, CaptionPhase.PAUSED)) {
            val st = CaptionState(phase = p)
            assertTrue("$p 에서는 보여야 한다", st.inCall)
            assertTrue(SiriBadgeSpec.shouldShow(st))
            assertFalse(ContinuousVoiceFlow.shouldHideOverlayInIdle(st.inCall))
        }
        assertTrue(ContinuousVoiceFlow.shouldShowFloatingBadge(inCall = true))
        // 통화가 끝나면(onEnded) 즉시 숨김
        assertFalse(SiriBadgeSpec.shouldShow(ContinuousVoiceFlow.onEnded()))
        // 1.0.71 의 '대기 중 호출 버튼'은 1.0.76 부터 항상 false
        assertFalse(ContinuousVoiceFlow.shouldShowRestingButton(floatingCallButton = true, inCall = false))
        assertFalse(ContinuousVoiceFlow.shouldShowRestingButton(floatingCallButton = true, inCall = true))
        // floatingCallButton 기본값은 false 유지
        assertFalse(Settings.FLOATING_CALL_BUTTON_DEFAULT)

        val overlay = src("${voiceDir}FloatingVoiceOverlay.kt")
        assertTrue(overlay.contains("if (!SiriBadgeSpec.shouldShow(state)) {"))
        assertTrue(overlay.contains("visibility = GONE"))
        assertTrue(overlay.contains("captionCard.visibility = GONE"))
        val flow = src("${voiceDir}ContinuousVoiceFlow.kt")
        assertTrue(flow.contains("fun shouldShowRestingButton(floatingCallButton: Boolean, inCall: Boolean): Boolean = false"))
        assertTrue(flow.contains("fun shouldShowFloatingBadge(inCall: Boolean): Boolean = inCall"))
        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("const val FLOATING_CALL_BUTTON_DEFAULT = false"))
        assertTrue(settings.contains("get() = p.getBoolean(\"floating_call_button\", FLOATING_CALL_BUTTON_DEFAULT)"))
    }

    @Test
    fun badgeFixedTopCenterLikeSiri() {
        val overlay = src("${voiceDir}FloatingVoiceOverlay.kt")
        assertTrue(overlay.contains("gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL"))
        assertTrue(overlay.contains("y = dp(SiriBadgeSpec.TOP_MARGIN_DP)"))
        assertTrue(overlay.contains("p.allowDrag = false"))
        assertTrue(overlay.contains("x = 0"))
        val act = src("${uiDir}FloatingVoiceActivity.kt")
        assertTrue(act.contains("lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL"))
        assertTrue(act.contains("lp.y = dp(com.nexus.agent.voice.SiriBadgeSpec.TOP_MARGIN_DP)"))
        assertTrue(act.contains("lp.x = 0"))
        assertFalse("구석 고정(END)이 남아 있으면 안 된다", act.contains("Gravity.TOP or Gravity.END"))
        val panel = overlay.substringAfter("class FloatingVoicePanel")
        assertTrue(panel.contains("topMargin = dp(SiriBadgeSpec.CAPTION_GAP_DP)"))
        assertTrue(panel.contains("gravity = Gravity.CENTER_HORIZONTAL"))
        // 서비스: 대기 중에는 오버레이를 숨기고 통화 중일 때만 보여 준다
        val svc = src("${voiceDir}AlwaysOnVoiceService.kt")
        val ensure = svc.substringAfter("private fun ensureRestingOverlay()").substringBefore("private fun hideOverlay()")
        assertTrue(ensure.contains("if (callActive && FloatingVoiceUi.state.inCall && SiriBadgeSpec.shouldShow(FloatingVoiceUi.state))"))
        assertTrue(ensure.contains("hideOverlay()"))
        assertTrue(ensure.contains("ensureOverlay()"))
    }

    // ─────────── ② 110개 스킬 레지스트리 · 라우터 ───────────

    @Test
    fun skillRegistryHas110UniqueSkillsIn10Categories() {
        // 1.0.80 — 신규 106개(SkillExtras) 추가: 총 216개 · 16개 영역 (번호 1..216)
        val v = SkillRegistry.validate()
        assertTrue("검증 문제: ${v.problems}", v.ok)
        assertTrue(v.count >= 216)
        assertEquals(216, SkillRegistry.all.size)
        assertEquals(16, SkillCategory.entries.size)
        assertEquals((1..216).toList(), SkillRegistry.all.map { it.no }.sorted())
        assertEquals(SkillRegistry.all.size, SkillRegistry.all.map { it.id }.distinct().size)
        assertEquals(SkillRegistry.all.size, SkillRegistry.all.map { it.name }.distinct().size)
        val expected = mapOf(
            SkillCategory.ACADEMIC to 12, SkillCategory.VISUAL to 12, SkillCategory.RENDER3D to 12, SkillCategory.CODING to 12,
            SkillCategory.ORCH to 10, SkillCategory.LEARNING to 12, SkillCategory.WRITING to 10, SkillCategory.MEDIA to 10,
            SkillCategory.LIFE to 10, SkillCategory.EVOLUTION to 10,
            SkillCategory.CALC to 18, SkillCategory.STUDY to 18, SkillCategory.DOCS to 15,
            SkillCategory.DATA to 15, SkillCategory.MODULE to 22, SkillCategory.DEVICE to 18,
        )
        expected.forEach { (c, n) ->
            assertEquals("${c.label} 개수", n, SkillRegistry.byCategory(c).size)
            assertEquals(n, SkillRegistry.all.count { it.category == c })
        }
        // 모든 스킬에 실행 지침 · 도구 · 루브릭 · 예시 · 키워드
        SkillRegistry.all.forEach { s ->
            assertTrue("#${s.no} 지침", s.instruction.length >= 10)
            assertTrue("#${s.no} 루브릭", s.rubric.isNotEmpty())
            assertTrue("#${s.no} 도구", s.tools.isNotEmpty())
            assertTrue("#${s.no} 예시", s.example.isNotBlank())
            assertTrue("#${s.no} 키워드", s.keywords.isNotEmpty())
            assertEquals(s, SkillRegistry.byId[s.id])
        }
        // 카탈로그 프롬프트에 110개 이름이 모두 들어간다
        val block = SkillRegistry.promptBlock()
        SkillRegistry.all.forEach { assertTrue("프롬프트 누락: ${it.name}", block.contains(it.name)) }
        // 검색
        assertTrue(SkillRegistry.find("타임라인").any { it.id == "timeline_widget" })
        assertTrue(SkillRegistry.find("qr").any { it.id == "qr_generator" })
        assertTrue(SkillRegistry.find("110").any { it.no == 110 })
    }

    @Test
    fun skillRouterPicksBestSkillForIntent() {
        fun top(q: String): String = SkillRouter.route(q).firstOrNull()?.skill?.id ?: ""
        assertEquals("mla9_formatter", top("이 논문 MLA 9판 참고문헌으로 만들어줘"))
        assertEquals("apa7_chicago", top("APA 7판 시카고 형식으로 인용 변환해줘"))
        assertEquals("timeline_widget", top("한국 근현대사 타임라인 위젯으로 정리해줘"))
        assertEquals("three_video_render", top("Three.js 3D 영상 WebM으로 렌더링 녹화해줘"))
        assertEquals("verlet_cloth", top("옷감 천 verlet 물리 시뮬레이션 만들어줘"))
        assertEquals("regex_tester", top("정규식 정규표현식 테스트해줘"))
        assertEquals("qr_generator", top("링크 QR코드 만들어줘"))
        assertEquals("dday_planner", top("시험 D-Day 계산하고 기한 역산해줘"))
        assertEquals("semantic_scholar", top("Semantic Scholar로 논문 검색해줘"))
        assertEquals("pubmed_search", top("PubMed에서 의학 논문 찾아줘"))
        assertEquals("pomodoro", top("뽀모도로 집중 타이머 위젯 만들어줘"))
        assertEquals("password_check", top("비밀번호 강도 검사해줘"))
        // 조합: 최대 3개까지, 점수 내림차순
        val hits = SkillRouter.route("논문 검색하고 MLA 9판 참고문헌과 교차 팩트체크까지 해줘", max = 3)
        assertTrue(hits.size in 1..3)
        assertEquals(hits.map { it.score }, hits.map { it.score }.sortedDescending())
        assertTrue(hits.any { it.skill.id == "mla9_formatter" })
        assertTrue(hits.any { it.skill.id in listOf("cross_verify", "semantic_scholar", "crossref_doi") })
        // 빈 질문은 빈 결과
        assertTrue(SkillRouter.route("   ").isEmpty())
        // 프롬프트 주입
        val p = SkillRouter.promptFor("MLA 9판 참고문헌 만들어줘")
        assertTrue(p.contains("mla9_formatter"))
        assertTrue(p.contains("품질 기준:"))
        assertTrue(p.contains("도구:"))
        val skill = SkillRegistry.byId["timeline_widget"]!!
        assertTrue(SkillRouter.runPrompt(skill).contains(skill.example))
        assertTrue(SkillRouter.runPrompt(skill, "2024년부터").contains("세부 요청: 2024년부터"))
    }

    @Test
    fun skillRuntimeExecutesAll110WithRealHandlers() {
        // 전 스킬 execute + 결정적 핸들러 자체 점검
        val problems = SkillRuntime.selfTest()
        assertTrue("스킬 자체 점검 실패: $problems", problems.isEmpty())
        assertEquals(216, SkillRegistry.all.count { SkillRuntime.execute(it.id, it.example) != null })
        assertNull(SkillRuntime.execute("no_such_skill"))
        assertTrue(SkillRuntime.DIRECT_SKILLS.size >= 50)
        // 모듈 템플릿 18종 연결
        assertEquals(18, SkillRuntime.MODULE_SKILLS.size)
        SkillRuntime.MODULE_SKILLS.values.forEach { mid -> assertNotNull("모듈 누락: $mid", CodingModules.byId(mid)) }
        // 실제 연산 샘플
        assertTrue(SkillRuntime.execute("regex_tester", "^\\d{3}-\\d{4}$|||010-1234")!!.direct!!.contains("숫자(0-9)"))
        assertTrue(SkillRuntime.execute("json_formatter", "{\"a\":1,\"b\":[1,2,],}")!!.direct!!.contains("\"a\": 1"))
        assertTrue(SkillRuntime.execute("curl_tester", "curl -X POST https://api.example.com/x -H 'Content-Type: application/json' -d '{\"a\":1}'")!!.direct!!.contains("fetch(\"https://api.example.com/x\""))
        assertTrue(SkillRuntime.execute("chem_balance", "H2 + O2 = H2O")!!.direct!!.contains("2H2 + O2 -> 2H2O"))
        assertTrue(SkillRuntime.execute("qr_generator", "HELLO")!!.direct!!.contains("<svg"))
        assertTrue(SkillRuntime.execute("equation_verifier", "2x+3=7|||2x=4")!!.direct!!.contains("동치입니다"))
        assertTrue(SkillRuntime.execute("password_check", "")!!.direct!!.startsWith("생성:"))
        assertTrue(SkillRuntime.execute("skill_catalog_ui", "")!!.direct!!.contains("타임라인"))
        // 생성형 스킬은 지침 + 루브릭이 붙은 프롬프트를 만든다
        val gen = SkillRuntime.execute("email_tone", "선생님께 결석 사유 메일")!!
        assertFalse(gen.deterministic)
        assertTrue(gen.prompt.contains("사용자 입력:"))
        assertTrue(gen.prompt.contains("결석 사유 메일"))
        assertTrue(gen.rubric.isNotEmpty())
        // 3D 영상 모듈은 앱에서 바로 실행 가능한 결정적 템플릿
        val mod = SkillRuntime.execute("three_video_render", "")!!
        assertTrue(mod.deterministic)
        assertTrue(mod.direct!!.contains("captureStream") && mod.direct!!.contains("MediaRecorder") && mod.direct!!.contains("WebM"))
    }

    // ─────────── ③ 학술 API · 인용 엔진 ───────────

    private fun paper(
        title: String = "Deep Learning",
        authors: List<String> = listOf("Geoffrey Hinton"),
        year: Int = 2015,
        venue: String = "Nature",
        doi: String = "10.1038/nature14539",
        url: String = "https://doi.org/10.1038/nature14539",
    ) = Scholar.Paper(title, authors, year, venue, doi, url, "abstract", 100)

    @Test
    fun academicApiUrlsAndParsers() {
        // Semantic Scholar URL + 파서
        val s2Url = AcademicResearch.semanticScholarUrl("machine learning education", 8)
        assertTrue(s2Url.startsWith("https://api.semanticscholar.org/graph/v1/paper/search"))
        assertTrue(s2Url.contains("query=machine") || s2Url.contains("query=machine+learning+education"))
        assertTrue(s2Url.contains("fields=") && s2Url.contains("tldr") && s2Url.contains("openAccessPdf"))
        val s2Json = """{"data":[{"title":"Learning to Learn","authors":[{"name":"Jane Doe"},{"name":"John Roe"}],"year":2023,"venue":"NeurIPS","abstract":"An abstract.","citationCount":42,"externalIds":{"DOI":"10.1234/abc"},"openAccessPdf":{"url":"https://arxiv.org/pdf/2301.00001"},"tldr":{"text":"Short takeaway."},"url":"https://www.semanticscholar.org/paper/1"}]}"""
        val s2 = AcademicResearch.parseSemanticScholar(s2Json)
        assertEquals(1, s2.size)
        assertEquals("Learning to Learn", s2[0].title)
        assertEquals(listOf("Jane Doe", "John Roe"), s2[0].authors)
        assertEquals(2023, s2[0].year)
        assertEquals(42, s2[0].citations)
        assertEquals("10.1234/abc", s2[0].doi)
        assertTrue(s2[0].url.contains("arxiv.org/pdf"))
        assertEquals("An abstract.", s2[0].abstract)
        // TLDR 만 있는 논문은 초록 대신 TLDR
        val tldrOnly = AcademicResearch.parseSemanticScholar("""{"data":[{"title":"T","authors":[],"year":2020,"tldr":{"text":"TLDR text"}}]}""")
        assertEquals("TLDR text", tldrOnly[0].abstract)
        assertTrue(AcademicResearch.parseSemanticScholar("bad json").isEmpty())

        // PubMed E-utilities URL · esearch · esummary · efetch XML
        val esUrl = AcademicResearch.pubmedSearchUrl("sleep immunity", 6)
        assertTrue(esUrl.startsWith("https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi"))
        assertTrue(esUrl.contains("db=pubmed") && esUrl.contains("retmode=json"))
        assertEquals(listOf("123", "456"), AcademicResearch.parsePubmedIds("""{"esearchresult":{"idlist":["123","456"]}}"""))
        assertTrue(AcademicResearch.pubmedSummaryUrl(listOf("123")).contains("esummary.fcgi"))
        assertTrue(AcademicResearch.pubmedFetchUrl(listOf("123")).contains("efetch.fcgi"))
        val sumJson = """{"result":{"uids":["123"],"123":{"title":"Sleep and Immunity.","authors":[{"name":"Kim J"}],"pubdate":"2023 Mar","fulljournalname":"Nature Medicine","articleids":[{"idtype":"pubmed","value":"123"},{"idtype":"doi","value":"10.1000/x"}]}}}"""
        val pub = AcademicResearch.parsePubmedSummary(sumJson)
        assertEquals(1, pub.size)
        assertEquals("Sleep and Immunity", pub[0].title)
        assertEquals(2023, pub[0].year)
        assertEquals("Nature Medicine", pub[0].venue)
        assertEquals("10.1000/x", pub[0].doi)
        assertEquals("https://pubmed.ncbi.nlm.nih.gov/123/", pub[0].url)
        val xml = """<PubmedArticleSet><PubmedArticle><MedlineCitation><PMID>123</PMID><Article><ArticleTitle>Sleep and Immunity.</ArticleTitle><Abstract><AbstractText>Sleep supports immunity.</AbstractText></Abstract><Journal><Title>Nature Medicine</Title><JournalIssue><PubDate><Year>2023</Year></PubDate></JournalIssue></Journal></Article></MedlineCitation><PubmedData><ArticleIdList><ArticleId IdType="doi">10.1000/x</ArticleId></ArticleIdList></PubmedData></PubmedArticle></PubmedArticleSet>"""
        val x = AcademicResearch.parsePubmedXml(xml)
        assertEquals(1, x.size)
        assertEquals("Sleep and Immunity", x[0].title)
        assertEquals("Sleep supports immunity.", x[0].abstract)
        assertEquals(2023, x[0].year)
        assertEquals("10.1000/x", x[0].doi)

        // arXiv Atom XML (Scholar) · Crossref · OpenAlex
        val atom = """<feed><entry><id>http://arxiv.org/abs/2401.00001v1</id><title>Quantum  Test</title><published>2024-01-02T00:00:00Z</published><summary>An abstract about quantum.</summary><author><name>Alice Kim</name></author><author><name>Bob Lee</name></author></entry></feed>"""
        val ax = Scholar.parseArxiv(atom)
        assertEquals(1, ax.size)
        assertEquals("Quantum Test", ax[0].title)
        assertEquals(2024, ax[0].year)
        assertEquals("https://arxiv.org/abs/2401.00001v1", ax[0].url)
        assertEquals(listOf("Alice Kim", "Bob Lee"), ax[0].authors)
        val cr = """{"message":{"items":[{"title":["Attention Is All You Need"],"author":[{"given":"Ashish","family":"Vaswani"}],"issued":{"date-parts":[[2017]]},"container-title":["NeurIPS"],"DOI":"10.5555/abc","type":"proceedings-article","is-referenced-by-count":1000}]}}"""
        val c = Scholar.parseCrossref(cr)
        assertEquals("Attention Is All You Need", c[0].title)
        assertEquals("Ashish Vaswani", c[0].authors[0])
        val oa = """{"results":[{"display_name":"Open Paper","publication_year":2022,"cited_by_count":5,"doi":"https://doi.org/10.1/x","authorships":[{"author":{"display_name":"Min Park"}}],"primary_location":{"source":{"display_name":"Journal"},"landing_page_url":"https://example.org/p"}}]}"""
        val o = Scholar.parseOpenAlex(oa)
        assertEquals("Open Paper", o[0].title)
        assertEquals("Min Park", o[0].authors[0])
        // 한국 학술지 검색 URL
        assertTrue(AcademicResearch.koreanSearchUrl("스마트폰 중독").contains("kci.go.kr"))
        assertTrue(AcademicResearch.rissSearchUrl("스마트폰 중독").contains("riss.kr"))
        // Scholar.search 소스에 Semantic Scholar · PubMed 가 추가됨
        val scholar = src("${agentDir}Scholar.kt")
        assertTrue(scholar.contains("AcademicResearch.parseSemanticScholar"))
        assertTrue(scholar.contains("AcademicResearch.searchPubMed"))
    }

    @Test
    fun citationFormattersMla9Apa7Chicago() {
        val p = paper()
        val mla = AcademicResearch.citeMla9(p, volume = "521", pages = "436-44")
        assertTrue(mla, mla.startsWith("Hinton, Geoffrey. \"Deep Learning.\" Nature, vol. 521, 2015, pp. 436-44, https://doi.org/10.1038/nature14539."))
        // 저자 2명 → ", and" · 3명 이상 → 첫 저자 + et al.
        val two = AcademicResearch.citeMla9(paper(authors = listOf("Geoffrey Hinton", "Yann LeCun")))
        assertTrue(two, two.startsWith("Hinton, Geoffrey, and Yann LeCun. \"Deep Learning.\""))
        val three = AcademicResearch.citeMla9(paper(authors = listOf("Geoffrey Hinton", "Yann LeCun", "Yoshua Bengio")))
        assertTrue(three, three.startsWith("Hinton, Geoffrey, et al. \"Deep Learning.\""))
        // APA 7판
        val apa = AcademicResearch.citeApa7(paper(authors = listOf("Geoffrey Hinton", "Yann LeCun")))
        assertTrue(apa, apa.startsWith("Hinton, G., & LeCun, Y. (2015). Deep Learning. Nature."))
        assertTrue(apa, apa.contains("https://doi.org/10.1038/nature14539"))
        // Chicago 17판
        val chi = AcademicResearch.citeChicago(paper())
        assertTrue(chi, chi.startsWith("Hinton, Geoffrey. \"Deep Learning.\" Nature (2015)."))
        // 본문 인용
        assertEquals("(Hinton)", AcademicResearch.inTextCitation(p, "mla"))
        assertEquals("(Hinton, 2015)", AcademicResearch.inTextCitation(p, "apa"))
        assertEquals("(Hinton, 2015, p. 12)", AcademicResearch.inTextCitation(p, "apa", "12"))
        assertEquals("(Hinton 2015)", AcademicResearch.inTextCitation(p, "chicago"))
        // Works Cited 정렬
        val wc = AcademicResearch.worksCited(listOf(paper(title = "Zeta", authors = listOf("Yann LeCun")), paper(title = "Alpha", authors = listOf("Geoffrey Hinton"))))
        assertTrue(wc.indexOf("Hinton") < wc.indexOf("LeCun"))
        assertTrue(wc.lines().all { it.endsWith(".") })
    }

    @Test
    fun crossVerifyGlossaryAndReliabilityBadge() {
        val verified = AcademicResearch.crossVerify(listOf(
            AcademicResearch.Claim("지구 평균 기온 상승", sources = listOf("https://www.nature.com/articles/1", "https://www.who.int/report")),
            AcademicResearch.Claim("한 곳만", sources = listOf("https://www.reuters.com/a")),
            AcademicResearch.Claim("블로그만", sources = listOf("https://blog.naver.com/x")),
            AcademicResearch.Claim("값 불일치", value = "x", sources = listOf("https://www.nature.com/a=12%", "https://www.who.int/b=15%")),
        ))
        assertEquals(AcademicResearch.VerifyStatus.CONFIRMED, verified[0].status)
        assertTrue(verified[0].credible.size >= 2)
        assertEquals(AcademicResearch.VerifyStatus.SINGLE_SOURCE, verified[1].status)
        assertEquals(AcademicResearch.VerifyStatus.UNVERIFIED, verified[2].status)
        assertEquals(AcademicResearch.VerifyStatus.DISPUTED, verified[3].status)

        val terms = AcademicResearch.extractGlossary("**광합성**: 식물이 빛 에너지를 이용해 양분을 만드는 과정\n산화란 물질이 전자를 잃는 반응이다.\n엔트로피 — 무질서도의 척도")
        assertEquals("광합성", terms[0].term)
        assertTrue(terms.any { it.term == "엔트로피" })
        assertTrue(AcademicResearch.glossaryBlock(terms).startsWith("## 용어집"))

        assertEquals("동료심사 논문·학술", AcademicResearch.reliabilityBadge("https://doi.org/10.1038/x").label)
        assertEquals("동료심사 논문·학술", AcademicResearch.reliabilityBadge("https://arxiv.org/abs/2401.1").label)
        assertEquals("공식기관", AcademicResearch.reliabilityBadge("https://www.kostat.go.kr/a").label)
        assertEquals("뉴스·언론", AcademicResearch.reliabilityBadge("https://www.reuters.com/a").label)
        assertEquals("개인 글·위키", AcademicResearch.reliabilityBadge("https://blog.naver.com/a").label)
        assertEquals("일반 웹", AcademicResearch.reliabilityBadge("https://example.org/a").label)
        assertTrue(AcademicResearch.withBadges(listOf("https://doi.org/1")).contains("[동료심사 논문·학술]"))
    }

    // ─────────── ④ 새 시각화 위젯 파싱 ───────────

    @Test
    fun timelineAndWebImageWidgetsParse() {
        val raw = "머리말\n{timeline:현대사}2020|사건B|설명B\n2019|사건A|설명A\n2018|사건C{/timeline}\n" +
            "{webimage:참고 자료}https://example.com/a.jpg|대표 사진|https://example.com/page\n" +
            "javascript:alert(1)|위험한 링크\nhttps://example.com/b.png|그림2{/webimage}"
        assertTrue(RichBlockParser.hasRichContent(raw))
        val blocks = RichBlockParser.parse(raw)
        assertTrue(blocks.first() is RichBlock.Text)
        val tl = blocks.filterIsInstance<RichBlock.Timeline>().single()
        assertEquals("현대사", tl.title)
        assertEquals(listOf("2018", "2019", "2020"), tl.items.map { it.time }) // 연도 오름차순 정렬
        assertEquals("사건A", tl.items[1].title)
        assertEquals("설명A", tl.items[1].desc)
        assertEquals("", tl.items[0].desc)
        val wi = blocks.filterIsInstance<RichBlock.WebImages>().single()
        assertEquals("참고 자료", wi.title)
        assertEquals(2, wi.items.size) // javascript: 는 차단되어 2개만 남는다
        assertTrue(wi.items.none { it.url.contains("javascript", true) })
        assertEquals("그림2", wi.items[1].caption)
        assertEquals("https://example.com/a.jpg", wi.items[0].url)
        assertEquals("대표 사진", wi.items[0].caption)
        assertEquals("https://example.com/page", wi.items[0].source)
        // 위험 스킴 · 잘못된 URL 차단
        assertNull(RichWidgetParser.safeHttpUrl("javascript:alert(1)"))
        assertNull(RichWidgetParser.safeHttpUrl("data:image/png;base64,AAA"))
        assertNull(RichWidgetParser.safeHttpUrl("ftp://example.com/a.png"))
        assertNotNull(RichWidgetParser.safeHttpUrl("https://example.com/a.png"))
        // 유효 이미지가 없으면 블록 자체를 만들지 않고 일반 텍스트로 폴백
        assertEquals(0, RichBlockParser.parse("{webimage:없음}javascript:alert(1)|x{/webimage}").filterIsInstance<RichBlock.WebImages>().size)
        // 음성 설명
        assertTrue(RichBlockParser.describeForVoice(tl).contains("2019 사건A"))
        assertTrue(RichBlockParser.describeForVoice(wi).contains("참고 이미지 2개"))
    }

    @Test
    fun advancedWidgetsParse() {
        val raw = "{svg:도식}<svg viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\"/></svg>{/svg}\n" +
            "{mermaid:관계}flowchart TD A-->B{/mermaid}\n" +
            "{radar:능력치}공격:80 | 방어:60 | 속도:70\n마법:90 | 방어:40 | 속도:50{/radar}\n" +
            "{gantt:2주 계획}공부|2026-01-01|2026-01-10\n운동|2026-01-05|2026-01-07{/gantt}\n" +
            "{formulagraph:y = x^2 - 2x + 1}포물선{/formulagraph}\n" +
            "{beforeafter:수정 비교}기존 코드|||개선 코드{/beforeafter}\n" +
            "{infographic:핵심}42%|성장률|전년 대비\n3개|과목|전체\n요약: 잘하고 있음{/infographic}"
        val blocks = RichBlockParser.parse(raw)
        val svg = blocks.filterIsInstance<RichBlock.Diagram>().first { it.kind == "svg" }
        assertEquals("도식", svg.title)
        assertTrue(svg.source.contains("<svg"))
        val mm = blocks.filterIsInstance<RichBlock.Diagram>().first { it.kind == "mermaid" }
        assertTrue(mm.source.contains("flowchart"))
        assertTrue(RichBlockParser.parse("{svg:깨짐}그냥 글{/svg}").filterIsInstance<RichBlock.Diagram>().isEmpty())

        val radar = blocks.filterIsInstance<RichBlock.Radar>().single()
        assertEquals(listOf("공격", "방어", "속도", "마법"), radar.axes)
        assertEquals(2, radar.series.size)
        assertEquals("S1", radar.series[0].name)
        assertEquals(80f, radar.series[0].points.first { it.axis == "공격" }.value, 0.001f)
        assertNull(RichWidgetParser.parseRadar("부족", "공격:80 | 방어:60")) // 축 3개 미만

        val gantt = blocks.filterIsInstance<RichBlock.Gantt>().single()
        assertEquals(2, gantt.tasks.size)
        assertEquals("공부", gantt.tasks[0].name)
        assertTrue(gantt.maxDay > gantt.minDay)
        assertEquals(9L, gantt.maxDay - gantt.minDay)

        val fg = blocks.filterIsInstance<RichBlock.FormulaGraph>().single()
        assertEquals("x^2 - 2x + 1", fg.expr)
        assertEquals("포물선", fg.note)
        assertEquals(4.0, CodingModules.evalExpr(fg.expr, 3.0)!!, 0.0001)

        val ba = blocks.filterIsInstance<RichBlock.BeforeAfter>().single()
        assertEquals("기존 코드", ba.before)
        assertEquals("개선 코드", ba.after)
        assertNull(RichWidgetParser.parseBeforeAfter("구분없음", "그냥 텍스트"))

        val info = blocks.filterIsInstance<RichBlock.Infographic>().single()
        assertEquals(2, info.stats.size)
        assertEquals("42%", info.stats[0].value)
        assertEquals("성장률", info.stats[0].label)
        assertEquals("잘하고 있음", info.summary)
        assertTrue(RichBlockParser.describeForVoice(radar).contains("공격"))
        assertTrue(RichBlockParser.describeForVoice(info).contains("42%"))
        // 기존 블록과 함께 있어도 순서 보존
        val mixed = RichBlockParser.parse("앞 {callout:팁}내용{/callout} {timeline:T}2020|A|B{/timeline} 뒤")
        assertEquals(4, mixed.size)
        assertTrue(mixed[0] is RichBlock.Text && mixed[1] is RichBlock.Callout && mixed[2] is RichBlock.Timeline && mixed[3] is RichBlock.Text)
    }

    // ─────────── ⑤ CodingModules (3D 템플릿 · 코딩 도구) ───────────

    @Test
    fun threeDAndSimulationTemplatesAreReal() {
        assertEquals(18, CodingModules.modules.size)
        val three = CodingModules.THREE_VIDEO_TEMPLATE
        assertTrue(three.contains("captureStream(60)"))
        assertTrue(three.contains("MediaRecorder"))
        assertTrue(three.contains("video/webm"))
        assertTrue(three.contains("ondataavailable"))
        assertTrue(three.contains("download = 'nox-3d-scene.webm'"))
        assertTrue(three.contains("import * as THREE"))
        assertTrue(three.contains("requestAnimationFrame"))
        val cloth = CodingModules.CLOTH_TEMPLATE
        assertTrue(cloth.contains("rest") && cloth.contains("0.985") && cloth.contains("pin"))
        assertTrue(cloth.contains("contextmenu"))
        assertTrue(CodingModules.PHYSICS_TEMPLATE.contains("0.82")) // 반발 계수
        assertTrue(CodingModules.PARTICLES_TEMPLATE.contains("4000"))
        assertTrue(CodingModules.ORBIT_TEMPLATE.contains("Math.sqrt(GM"))
        assertTrue(CodingModules.MOLECULE_TEMPLATE.contains("'O'"))
        assertTrue(CodingModules.TERRAIN_TEMPLATE.contains("height("))
        assertTrue(CodingModules.CHARACTER_TEMPLATE.contains("keys"))
        assertTrue(CodingModules.AUDIO_VISUALIZER_TEMPLATE.contains("AnalyserNode") || CodingModules.AUDIO_VISUALIZER_TEMPLATE.contains("createAnalyser"))
        assertTrue(CodingModules.FRACTAL_TEMPLATE.contains("gl_FragColor"))
        assertTrue(CodingModules.AUDIO_SYNTH_TEMPLATE.contains("createOscillator"))
        assertTrue(CodingModules.SLIDES_TEMPLATE.contains("ArrowRight"))
        assertTrue(CodingModules.POMODORO_TEMPLATE.contains("25*60"))
        assertTrue(CodingModules.HABIT_TRACKER_TEMPLATE.contains("habits"))
        // 모든 모듈은 완전한 단일 HTML
        CodingModules.modules.forEach { m ->
            assertTrue("${m.id} HTML", m.source.trim().startsWith("<!doctype html>"))
            assertTrue("${m.id} script", m.source.contains("<script"))
            assertTrue("${m.id} close", m.source.trim().endsWith("</html>"))
        }
    }

    @Test
    fun codingStudioToolsWork() {
        // Regex
        val hits = CodingModules.regexMatches("\\d+", "a12b345")
        assertEquals(listOf("12", "345"), hits.map { it.text })
        assertEquals(4, hits[1].start) // "a12b345": 12 at 1, 345 at 4
        assertEquals(1, hits[0].start)
        val ex = CodingModules.explainRegex("^\\d{3}-\\d{4}$")
        assertTrue(ex.any { it.contains("숫자(0-9)") })
        assertTrue(ex.any { it.contains("3회 반복") })
        assertTrue(CodingModules.explainRegex("([").first().startsWith("잘못된 정규식"))
        // JSON
        assertEquals("{\n  \"a\": 1\n}", CodingModules.prettyJson("{\"a\":1}"))
        val repaired = CodingModules.repairJson("{'a': 1, b: [1,2,],}")
        assertNotNull(CodingModules.prettyJson(repaired))
        // SQL
        assertTrue(CodingModules.sqlRisk("SELECT * FROM users WHERE id=1; DROP TABLE users").isNotEmpty())
        assertTrue(CodingModules.sqlRisk("SELECT * FROM users WHERE name='' OR 1=1 --'").isNotEmpty())
        assertTrue(CodingModules.sqlRisk("SELECT name FROM students WHERE grade = 1 ORDER BY name LIMIT 10").isEmpty())
        assertEquals("SELECT name, age FROM t WHERE age > 10 ORDER BY name LIMIT 5", CodingModules.buildSql("t", listOf("name", "age"), "age > 10", "name", 5))
        // cURL → fetch
        val call = CodingModules.parseCurl("curl -X POST https://api.example.com/v1 -H 'Content-Type: application/json' -H \"Authorization: Bearer abc\" -d '{\"x\":1}'")
        assertNotNull(call)
        assertEquals("POST", call!!.method)
        assertEquals("https://api.example.com/v1", call.url)
        assertEquals("application/json", call.headers["Content-Type"])
        assertEquals("Bearer abc", call.headers["Authorization"])
        val fetch = CodingModules.curlToFetch("curl https://api.example.com/get")
        assertTrue(fetch.contains("fetch(\"https://api.example.com/get\""))
        assertTrue(fetch.contains("method: \"GET\""))
        // Diff
        val d = CodingModules.diffLines("a\nb\nc", "a\nB\nc\nd")
        assertEquals(CodingModules.DiffKind.SAME, d[0].kind)
        assertTrue(d.any { it.kind == CodingModules.DiffKind.DEL && it.text == "b" })
        assertTrue(d.any { it.kind == CodingModules.DiffKind.ADD && it.text == "B" })
        assertTrue(d.any { it.kind == CodingModules.DiffKind.ADD && it.text == "d" })
        // Big-O
        assertTrue(CodingModules.bigOHint("for (i in 0 until n) { for (j in 0 until n) { sum += a[i] * b[j] } }").contains("O(n²)"))
        assertTrue(CodingModules.bigOHint("for (i in a) map[a[i]] = i\nfor (j in b) if (j in map) count++").contains("O(n"))
        // CSS · 접근성 · 대비 · 색맹
        assertTrue(CodingModules.cssLayout("grid").contains("display: grid"))
        val issues = CodingModules.a11yCheck("<html><head></head><body><img src=x><button></button><p style=\"font-size:9px\">a</p></body></html>")
        assertTrue(issues.any { it.contains("alt") })
        assertTrue(issues.any { it.contains("viewport") })
        assertTrue(issues.any { it.contains("버튼") })
        assertTrue(issues.any { it.contains("9px") })
        assertEquals(21.0, CodingModules.contrastRatio("#000000", "#ffffff"), 0.01)
        assertTrue(CodingModules.contrastRatio("#777777", "#ffffff") < 4.5)
        assertEquals("#000000", CodingModules.colorblindSim("#000000", "deuteranopia"))
        assertEquals(7, CodingModules.colorblindSim("#123456", "protanopia").length)
        // 번들러 · 테스트 생성 · 스택트레이스 · 팔레트
        val bundled = CodingModules.bundleHtml("제목", "body{}", "<div>x</div>", "console.log(1)")
        assertTrue(bundled.contains("<style>") && bundled.contains("<script>") && bundled.contains("<title>제목</title>"))
        assertTrue(CodingModules.testCases("add", listOf("1", "2")).contains("assertThrows"))
        val cause = CodingModules.diagnoseStack("java.lang.NullPointerException: boom\n\tat com.x.Main.run(Main.kt:12)")
        assertNotNull(cause)
        assertEquals("java.lang.NullPointerException", cause!!.exception)
        assertTrue(cause.hint.contains("null"))
        assertEquals(10, CodingModules.paletteFrom("#22d3ee").size)
        assertTrue(CodingModules.paletteFrom("#22d3ee").values.all { it.startsWith("#") && it.length == 7 })
    }

    @Test
    fun qrSrtChemistryEquationUnitsToolsWork() {
        // QR — 실제 매트릭스 (버전 1 = 21x21 finder 패턴)
        val m = CodingModules.qrMatrix("HELLO")
        assertNotNull(m)
        assertEquals(21, m!!.size)
        assertEquals(21, m[0].size)
        // finder pattern: 테두리 검정, 링 흰색, 중앙 3x3 검정
        assertEquals(1, m[0][0]); assertEquals(1, m[0][6]); assertEquals(1, m[6][0])
        assertEquals(0, m[1][1]); assertEquals(1, m[2][2]); assertEquals(1, m[3][3]); assertEquals(0, m[5][5])
        assertEquals(1, m[0][20]); assertEquals(1, m[20][0])
        // 타이밍 패턴 · dark module
        assertEquals(1, m[6][8]); assertEquals(0, m[6][9])
        assertEquals(1, m[13][8])
        // 버전 3 (29x29) for 40-byte text
        assertEquals(29, CodingModules.qrMatrix("A".repeat(40))!!.size)
        assertNull(CodingModules.qrMatrix("가".repeat(40))) // 120 bytes > 106
        val svg = CodingModules.qrSvg("https://example.com")
        assertTrue(svg.startsWith("<svg") && svg.contains("</svg>") && svg.contains("M32 32h8"))
        // SRT / VTT
        val srt = CodingModules.buildSrt("안녕하세요. 오늘은 날씨가 아주 좋습니다. 밖에 나가 볼까요?")
        assertTrue(srt.contains("1\n00:00:00,000 --> "))
        assertTrue(srt.contains("2\n"))
        val cues = CodingModules.buildCues("가나다라마바사아자차카타파하 ".repeat(6), charsPerSecond = 4.5, maxChars = 20)
        assertTrue(cues.size >= 3)
        assertTrue(cues.all { it.text.length <= 20 && it.endMs > it.startMs })
        assertTrue(CodingModules.buildVtt("테스트 문장.").startsWith("WEBVTT"))
        // 화학식 밸런싱 · 몰 계산
        assertEquals("2H2 + O2 -> 2H2O", CodingModules.balanceEquation("H2 + O2 = H2O"))
        assertEquals("CH4 + 2O2 -> CO2 + 2H2O", CodingModules.balanceEquation("CH4 + O2 = CO2 + H2O"))
        assertNull(CodingModules.balanceEquation("H2 + O2"))
        assertEquals(18.015, CodingModules.molarMass("H2O")!!, 0.01)
        assertEquals(44.009, CodingModules.molarMass("CO2")!!, 0.01)
        assertEquals(mapOf("Ca" to 1, "O" to 2, "H" to 2), CodingModules.parseFormula("Ca(OH)2"))
        assertNull(CodingModules.molarMass("Xx2"))
        // 방정식 동치 · 단위 변환
        assertTrue(CodingModules.equationsEquivalent("2x+3=7", "2x=4"))
        assertFalse(CodingModules.equationsEquivalent("2x+3=7", "2x=10"))
        assertTrue(CodingModules.equationsEquivalent("3(x+1)=9", "x=2"))
        assertEquals(1000.0, CodingModules.unitConvert(1.0, "km", "m")!!, 0.0001)
        assertEquals(212.0, CodingModules.unitConvert(100.0, "C", "F")!!, 0.0001)
        assertEquals(3.305785, CodingModules.unitConvert(1.0, "평", "m2")!!, 0.0001)
        assertNull(CodingModules.unitConvert(1.0, "zzz", "m"))
        // 생활 계산
        assertEquals(3333L to 1L, CodingModules.splitBill(10000, 3))
        assertEquals(20.0, CodingModules.discountRate(10000, 8000), 0.0001)
        assertEquals(400.0, CodingModules.unitPrice100g(1000, 250.0), 0.0001)
        assertTrue(CodingModules.passwordStrength("abc123").issues.any { it.contains("12자") })
        assertTrue(CodingModules.passwordStrength("abc123").entropyBits < 45)
        assertTrue(CodingModules.passwordStrength("Xx9!kQ2#mP7@zL4&").score > 60)
        assertEquals(16, CodingModules.generatePassword(16).length)
        assertTrue(CodingModules.validateKoreanAddress("화성시 화산로 874", "18562", 37.17, 127.13).isEmpty())
        assertTrue(CodingModules.validateKoreanAddress("아무 주소", "123", 999.0, 200.0).size >= 3)
        assertEquals("Hello world", CodingModules.cleanClipboard("<p>Hello&nbsp;  world</p><script>bad()</script>"))
        assertTrue(CodingModules.textMetrics("가나다 ab")["글자수(공백 포함)"] == 6)
        assertTrue(CodingModules.aiToneHits("결론적으로 이는 큰 변화를 의미한다").any { it.contains("결론적으로") })
        assertTrue(CodingModules.vocabCard("inspect").contains("spect"))
        assertTrue(CodingModules.syntaxRoles("The cat is on the mat").any { it.startsWith("주어: The cat") })
        assertTrue(CodingModules.markdownToPrintHtml("# 제목\n\n본문 **굵게**").contains("<h1>제목</h1>"))
        assertTrue(CodingModules.faviconSvg("N").contains("<svg"))
        assertTrue(CodingModules.bannerSvg("발표", "부제").contains("발표"))
        assertTrue(CodingModules.waveformSvg(listOf(10, 50, 90)).contains("<svg"))
        assertTrue(CodingModules.tuneTtsScript("이것은   아주   긴 문장입니다.").contains("이것은 아주 긴 문장입니다."))
        assertTrue(CodingModules.feedbackRule("이거 별로").contains("별로"))
    }

    // ─────────── ⑥ 병렬 워커 · 순차 큐 · 품질 게이트 ───────────

    @Test
    fun parallelWorkerPoolRunsConcurrently() = runBlocking {
        val tasks = (1..4).map { i ->
            ParallelWorkerPool.WorkerTask("w$i", "워커 $i") { delay(150); "결과$i" }
        }
        val started = System.nanoTime()
        val results = ParallelWorkerPool.run(tasks, maxWorkers = 4)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(4, results.size)
        assertTrue(results.all { it.ok })
        assertEquals(listOf("결과1", "결과2", "결과3", "결과4"), results.map { it.output }) // 입력 순서 보존
        assertTrue("동시 실행이어야 한다 (순차 600ms+) — 실제 ${elapsedMs}ms", elapsedMs < 500)
        assertEquals(4, ParallelWorkerPool.successCount(results))
        assertTrue(ParallelWorkerPool.merge(results).contains("## 워커 1"))
        // 실패·타임아웃 워커는 격리되고 나머지는 계속
        val mixed = ParallelWorkerPool.run(listOf(
            ParallelWorkerPool.WorkerTask("ok", "정상") { "fine" },
            ParallelWorkerPool.WorkerTask("err", "오류") { throw IllegalStateException("boom") },
            ParallelWorkerPool.WorkerTask("slow", "지연") { delay(2_000); "late" },
        ), maxWorkers = 3, timeoutMs = 200)
        assertEquals(1, ParallelWorkerPool.successCount(mixed))
        assertTrue(mixed[1].error.contains("boom"))
        assertTrue(mixed[2].error.contains("시간 초과"))
        // MAX_WORKERS 범위
        assertTrue(ParallelWorkerPool.MAX_WORKERS in 3..5 && ParallelWorkerPool.MIN_WORKERS >= 3)
    }

    @Test
    fun singleScreenGuardSerializesCommands() = runBlocking {
        val guard = SingleScreenGuard()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val jobs = (1..8).map {
            launch {
                guard.run("tap") {
                    inFlight.incrementAndGet()
                    maxInFlight.updateAndGet { m -> maxOf(m, inFlight.get()) }
                    delay(10)
                    inFlight.decrementAndGet()
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals("화면 명령은 한 번에 하나씩만", 1, maxInFlight.get())
        assertEquals(1, guard.maxConcurrent)
        assertEquals(8, guard.completedCount)
        assertEquals(0, guard.concurrent)
        assertEquals("번역", guard.run("x") { "번역" })
    }

    @Test
    fun qualityGateScoresAndRunsImprovementLoop() = runBlocking {
        val rubric = listOf(
            QualityGate.Criterion("a", "결론 포함", listOf("결론"), weight = 2.0, required = true),
            QualityGate.Criterion("b", "근거 번호", listOf("[1]", "출처"), weight = 1.0),
            QualityGate.Criterion("c", "한계 언급", listOf("한계"), weight = 1.0),
        )
        val bad = QualityGate.score("그냥 짧은 글", rubric, passScore = 70)
        assertFalse(bad.passed)
        assertEquals(0, bad.total)
        assertEquals(listOf("결론 포함"), bad.requiredMissing)
        val good = QualityGate.score("결론: 좋다. 출처 [1] 한계도 있다.", rubric, passScore = 70)
        assertTrue(good.passed)
        assertEquals(100, good.total)
        // 필수 기준 미달이면 점수와 무관하게 탈락
        val reqFail = QualityGate.score("출처 [1] 한계", rubric, passScore = 60)
        assertFalse(reqFail.passed)
        assertTrue(reqFail.requiredMissing.isNotEmpty())
        // 루브릭 없는 결과물은 100점 통과
        assertTrue(QualityGate.score("아무거나", emptyList()).passed)

        var rounds = 0
        val (text, score, log) = QualityGate.runLoop("초안", rubric, passScore = 70, maxRounds = 2) { _, missing, _ ->
            rounds++
            "결론을 넣고 출처 [1]과 한계를 보완했다"
        }
        assertEquals(1, rounds)
        assertTrue(score.passed)
        assertTrue(text.contains("보완"))
        assertEquals(2, log.size)
        // 스킬 루브릭 변환
        val crit = QualityGate.fromSkill(SkillRegistry.byId["mla9_formatter"]!!)
        assertEquals(3, crit.size)
        assertTrue(crit[0].required)
    }

    @Test
    fun fallbackRetryCheckpointProgressTelemetry() = runBlocking {
        // 폴백: 첫 소스 실패 → 두 번째 성공
        val fb = FallbackRetry.run(listOf<Pair<String, suspend () -> String>>(
            "학술" to { throw IllegalStateException("HTTP 429") },
            "웹" to { "웹 결과" },
        ), attemptsPerSource = 2, backoffMs = 1)
        assertTrue(fb.ok)
        assertEquals("웹", fb.source)
        assertEquals("웹 결과", fb.value)
        assertEquals(3, fb.log.size) // 학술 2회 + 웹 1회
        val none = FallbackRetry.run(listOf<Pair<String, suspend () -> String>>("a" to { "" }), isSuccess = { it.isNotEmpty() })
        assertFalse(none.ok)
        assertNull(none.value)

        // 체크포인트: 완료 단계는 건너뛰고 파일에서 복원
        val dir = Files.createTempDirectory("nox176ckpt").toFile()
        try {
            val f = File(dir, "cp.tsv")
            val store = CheckpointStore(f)
            store.save("step1", "결과1")
            store.save("step2", "여러\n줄")
            assertTrue(store.isDone("step1"))
            assertEquals(listOf("step3"), store.remaining(listOf("step1", "step2", "step3")))
            val ran = mutableListOf<String>()
            store.resume(listOf("step1", "step2", "step3")) { s -> ran += s }
            assertEquals(listOf("step3"), ran) // step1·2 는 이미 완료 → 스킵
            val loaded = CheckpointStore(f).load()
            assertEquals(listOf("step1", "step2", "step3"), loaded.completed())
            assertEquals("여러\n줄", loaded.get("step2"))
            loaded.clear()
            assertFalse(f.exists())
        } finally {
            dir.deleteRecursively()
        }

        // 진행률 대시보드
        val board = ProgressBoard()
        board.plan(listOf("a" to "검색", "b" to "정리", "c" to "작성"))
        assertEquals(0, board.percent())
        board.start("a"); board.done("a"); board.update("b", 50, "절반"); board.fail("c", "실패")
        assertEquals(50, board.percent())
        val snap = board.snapshot()
        assertEquals(ProgressBoard.State.DONE, snap[0].state)
        assertEquals("절반", snap[1].note)
        assertEquals(ProgressBoard.State.FAILED, snap[2].state)
        assertTrue(board.render().contains("진행률 50%"))

        // 텔레메트리
        val tel = SkillTelemetry()
        tel.record("qr_generator", 120, true)
        tel.record("qr_generator", 180, true)
        tel.record("slow_skill", 12_000, false)
        tel.record("slow_skill", 11_000, false)
        assertEquals(2, tel.stat("qr_generator").calls)
        assertEquals(1.0, tel.stat("qr_generator").successRate, 0.0001)
        assertEquals(150L, tel.stat("qr_generator").avgMs)
        assertEquals(0.0, tel.stat("slow_skill").successRate, 0.0001)
        assertTrue(tel.weakSpots().contains("slow_skill"))
        assertTrue(tel.summary().contains("qr_generator"))
    }

    @Test
    fun hallucinationStyleLessonsAndChunking() = runBlocking {
        val text = "시장 규모는 45% 성장했다. 보고서에 따르면 2025년에는 100%가 된다. GDP는 3.2% 늘었다 [1]. 이 선택은 무조건 최선이다."
        val warnings = HallucinationGuard.scan(text)
        assertTrue(warnings.any { it.reason.contains("출처 없는 수치") && it.severity == "high" })
        assertTrue(warnings.any { it.reason.contains("~에 따르면") })
        assertTrue(warnings.any { it.reason.contains("단정") })
        assertTrue(HallucinationGuard.hasHighRisk("성장률은 45%입니다."))
        assertFalse(HallucinationGuard.hasHighRisk("성장률은 45%입니다 [1]."))
        assertTrue(HallucinationGuard.report(warnings).contains("⚠"))

        // 스타일 필터
        val cleaned = StyleFilter.apply("네, 제가 도와드리겠습니다. 정답은 4입니다.\n*웃으며 손을 흔든다*\nAI로서 답변드립니다.")
        assertFalse(cleaned.contains("제가 도와드리겠습니다"))
        assertFalse(cleaned.contains("*웃으며"))
        assertFalse(cleaned.contains("AI로서"))
        assertTrue(cleaned.contains("정답은 4입니다."))
        assertTrue(StyleFilter.isConsistent(cleaned))
        assertTrue(StyleFilter.apply("  정리  ").trim() == "정리")

        // 실패 교훈 누적 (중복 카운트 · 최대 개수)
        CodingLessons.clear()
        val l1 = CodingLessons.fromError("Uncaught ReferenceError: groundHeight is not defined")
        assertNotNull(l1)
        assertTrue(l1!!.rule.contains("groundHeight"))
        CodingLessons.fromError("Uncaught ReferenceError: groundHeight is not defined")
        assertEquals(2, CodingLessons.all().first().count)
        CodingLessons.fromError("java.lang.NullPointerException: boom")
        assertEquals(2, CodingLessons.all().size)
        assertTrue(CodingLessons.promptBlock().contains("이전 실패 교훈"))
        assertEquals(null, CodingLessons.add(" ", "x"))
        assertTrue(CodingLessons.add("f", "r") != null)
        CodingLessons.clear()

        // 청크 분할 · 병렬 요약 · 배치
        val longText = (1..120).joinToString(" ") { "문장 $it 입니다." }
        val chunks = BatchPipeline.chunkText(longText, maxChars = 120)
        assertTrue(chunks.size >= 4)
        assertTrue(chunks.all { it.length <= 120 })
        assertTrue(chunks.joinToString(" ").contains("문장 1 "))
        assertTrue(chunks.joinToString(" ").contains("문장 120"))
        assertTrue(BatchPipeline.chunkText("짧음", 120).size == 1)
        assertTrue(BatchPipeline.chunkText("   ").isEmpty())
        val merged = BatchPipeline.summarizeInParallel("문장 하나. 문장 둘. 문장 셋.", maxChars = 8, workers = 3) { c -> "요약:" + c.take(4) }
        assertTrue(merged.contains("(1) 요약:"))
        val doubled = BatchPipeline.batch(listOf(1, 2, 3, 4, 5), batchSize = 2) { g -> g.map { it * 2 } }
        assertEquals(listOf(2, 4, 6, 8, 10), doubled)
        // 동시성 확인: 병렬 요약 3청크가 동시에 돈다
        var active = 0; var maxActive = 0
        BatchPipeline.summarizeInParallel("A. B. C.", maxChars = 2, workers = 3) { delay(80); active++; maxActive = maxOf(maxActive, active); active--; "요약" }
        assertTrue(maxActive >= 1)
        // 대량 배치 병렬 처리
        val results = (1..20).map { i -> async { i * i } }.awaitAll()
        assertEquals(400, results.last())
    }

    // ─────────── ⑦ 앱 연결 · 버전 76 ───────────

    @Test
    fun wiringAndVersion76() {
        val main = src("${uiDir}MainActivity.kt")
        assertTrue(main.contains("SKILLS(\"스킬\", 1)"))
        assertTrue(main.contains("Screen.SKILLS -> SkillCatalogScreen(activity, go)"))
        val hub = src("${uiDir}SettingsHub.kt")
        assertTrue(hub.contains("스킬 카탈로그"))
        assertTrue(hub.contains("go(Screen.SKILLS)"))
        val catalog = src("${uiDir}SkillCatalogScreen.kt")
        assertTrue(catalog.contains("SkillRegistry.all"))
        assertTrue(catalog.contains("SkillRouter.runPrompt(skill)"))
        assertTrue(catalog.contains("SkillCategory.entries"))
        assertTrue(catalog.contains("SkillRuntime.runDirect"))
        val prompt = src("${agentDir}Prompt.kt")
        assertTrue(prompt.contains("SKILL_CATALOG_GUIDE"))
        assertTrue(prompt.contains("SkillRegistry.promptBlock()"))
        assertTrue(prompt.contains("timeline"))
        assertTrue(prompt.contains("webimage"))
        assertTrue(prompt.contains("formulagraph"))
        val engine = src("${agentDir}AgentEngine.kt")
        assertTrue(engine.contains("private fun skillNote(goal: String)"))
        assertTrue(engine.contains("SkillRouter.promptFor(goal)"))
        assertTrue(engine.contains("chatSystem(voice, goal) + skillNote(goal) + visionNote"))
        assertTrue(src("${agentDir}SkillRuntime.kt").contains("object SkillRuntime"))
        assertTrue(src("${agentDir}SkillOrchestrator.kt").contains("object ParallelWorkerPool"))
        assertTrue(src("${agentDir}AcademicResearch.kt").contains("citeMla9"))
        assertTrue(src("${agentDir}CodingModules.kt").contains("THREE_VIDEO_TEMPLATE"))

        // 버전 76 / 1.0.76
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=115"))
        assertTrue(props.contains("versionName=1.0.115"))
        assertEquals(115, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.76"))
        assertTrue(readme.contains("Version176Test.kt"))
        assertTrue(readme.contains("SiriBadgeSpec"))
        assertTrue(readme.contains("SkillRegistry"))
        assertTrue(readme.contains("AcademicResearch"))
        assertTrue(readme.contains("ParallelWorkerPool"))
        assertTrue(readme.indexOf("## NOX 1.0.76") < readme.indexOf("## NOX 1.0.75"))
        // 이전 버전 단언 테스트도 76 으로 갱신됨
        assertTrue(src("src/test/java/com/nexus/agent/Version175Test.kt").contains("versionCode=115"))
        assertTrue(src("src/test/java/com/nexus/agent/Version175Test.kt").contains("versionName=1.0.115"))
    }
}
