package com.nexus.agent

import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.FileExportText
import com.nexus.agent.agent.GeneratedFileAttachment
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.PdfLayout
import com.nexus.agent.agent.PixelChange
import com.nexus.agent.agent.PlanFirst
import com.nexus.agent.agent.TapIndicatorOverlay
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.ExportFormat
import com.nexus.agent.ai.FileExportIntent
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.SettingsGroups
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.VoiceContextCorrector
import com.nexus.agent.voice.VoiceProfile
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.WakeGate
import com.nexus.agent.voice.WakeTemplate
import com.nexus.agent.voice.WakeWordMatcher
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.81
 * ① 실제 PDF 파일 생성(`PdfLayout` 순수 레이아웃 · A4 595×842 · 줄바꿈 · 다중 페이지 · `1 / N` · 목표 장수 분량 · `save_pdf`)
 * ② "아니 11장 pdf만들라고요" → 웹 검색이 아닌 실제 PDF 파일 생성(11장) 의도 · 직전 맥락 기반 확장 · 맥락 검증
 * ③ 파일 생성 즉시 Download/NOX 자동 저장(+ 카드 "저장됨"·경로 표시)
 * ④ 호출어 "헤이 녹스" 변형 매칭·임계치 0.76·자동 보정(성공/오작동/클램핑)·템플릿 85%+15% 점진 보정·평소 목소리 문턱(34/6.5/28)
 * ⑤ 음성인식 맥락 교정 토글·`VoiceContextCorrector` ON/OFF · 설정 뮬리기/펼치기 6그룹 + 검색
 * ⑥ 화면·문서 맥락 라우팅(페이지 이동·파일 열림 → DEVICE, 웹 검색 금지) · Barge-in 현실화(50~66dB·+9dB·2프레임)
 * ⑦ 화면 변화 감지(탭 후 200ms 안정화·국소 영역·포커스) · 중복 터치/카메라 촬영 등 단발 액션 재탭 방지
 * ⑧ 진회색 둥근 클릭 커서 · "녹스 완료" 배지 제거 · 버전 81 / 1.0.81
 */
class Version181Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① PdfLayout ───────────

    @Test
    fun pdfLayoutWrapsKoreanAndEnglishMixedText() {
        val m = PdfLayout::measureApprox
        // 한글 긴 문장 → 여러 줄, 각 줄 폭은 maxWidth 이하
        val ko = "안녕하세요 ".repeat(30).trim()
        val lines = PdfLayout.wrap(ko, 200f, 11f, false, m)
        assertTrue(lines.size >= 3)
        for (ln in lines) assertTrue("줄 폭이 넘침: ${m(ln, 11f, false)}", m(ln, 11f, false) <= 200.5f)
        assertEquals(ko.replace(Regex("\\s+"), ""), lines.joinToString("").replace(Regex("\\s+"), ""))

        // 영문은 낱말 통째로 유지 (줄이 넘치면 다음 줄)
        val en = "the quick brown fox jumps over the lazy dog"
        val enLines = PdfLayout.wrap(en, 90f, 11f, false, m)
        assertTrue(enLines.size >= 2)
        assertTrue(enLines.none { it.length > 6 && !it.contains(" ") && it.endsWith("k") && it.startsWith("qk") })

        // 한 줄을 넘는 긴 영문 낱말은 글자 단위로 쪼갠다
        val longWord = "a".repeat(120)
        val split = PdfLayout.wrap(longWord, 120f, 11f, false, m)
        assertTrue(split.size >= 2)
        assertEquals(longWord, split.joinToString(""))
        assertNotNull(PdfLayout.wrap("짧은 글", 200f, 11f, false, m).firstOrNull())
    }

    @Test
    fun pdfLayoutPaginatesA4AndNumbersPages() {
        val para = "이 문서는 NOX 가 실제 PDF 파일을 만들 때 사용하는 A4 레이아웃 엔진의 페이지 분할을 확인하는 문단입니다. " +
            "한글과 English mixed 문장을 자연스럽게 줄바꿈하고, 내용이 길어지면 자동으로 다음 페이지로 넘깁니다."
        val content = (1..60).joinToString("\n\n") { "## 섹션 $it\n\n${para} ${para}" }
        val layout = PdfLayout.layout("테스트 문서", content)
        assertTrue("여러 페이지로 넘겨야 함: ${layout.pageCount}", layout.pageCount >= 3)
        assertEquals(595f, PdfLayout.PAGE_W)
        assertEquals(842f, PdfLayout.PAGE_H)
        for ((i, page) in layout.pages.withIndex()) {
            assertEquals(i + 1, page.number)
            assertEquals("${i + 1} / ${layout.pageCount}", page.footer.text)
            assertTrue(page.ops.isNotEmpty())
            // 모든 글자는 페이지 안쪽에만 배치
            for (op in page.ops.filterIsInstance<PdfLayout.DrawOp.Text>()) {
                assertTrue(op.x >= 0f && op.x < PdfLayout.PAGE_W)
                assertTrue(op.baseline > 0f && op.baseline < PdfLayout.PAGE_H)
            }
        }
        // 마지막 페이지 번호 텍스트가 "N / N"
        assertTrue(layout.allText.isNotBlank())
    }

    @Test
    fun pdfLayoutSupportsHeadingsListsQuotesTablesAndDivider() {
        val md = """
            # 서론

            본문 첫 문단입니다.

            ## 세부 절

            - 첫 번째 항목
            - 두 번째 항목

            1. 번호 항목 하나
            2. 번호 항목 둘

            > 인용문입니다.

            ---

            | 항목 | 내용 |
            |------|------|
            | 이름 | NOX |
            | 버전 | 1.0.81 |

            ```
            code line
            ```
        """.trimIndent()
        val blocks = PdfLayout.parseBlocks(md)
        assertTrue(blocks.any { it is PdfLayout.Block.Heading && it.level == 1 })
        assertTrue(blocks.any { it is PdfLayout.Block.Heading && it.level == 2 })
        assertEquals(2, blocks.count { it is PdfLayout.Block.Bullet })
        assertEquals(2, blocks.count { it is PdfLayout.Block.Numbered })
        assertTrue(blocks.any { it is PdfLayout.Block.Quote })
        assertTrue(blocks.any { it is PdfLayout.Block.Divider })
        val table = blocks.filterIsInstance<PdfLayout.Block.Table>().first()
        assertEquals(3, table.rows.size) // 헤더 + 2행 (구분선 제외)
        assertEquals(listOf("이름", "NOX"), table.rows[1])
        assertTrue(blocks.any { it is PdfLayout.Block.Code })

        val layout = PdfLayout.layout("문서 제목", md)
        val text = layout.allText
        assertTrue(text.contains("문서 제목"))
        assertTrue(text.contains("• 첫 번째 항목"))
        assertTrue(text.contains("1. 번호 항목 하나"))
        assertTrue(text.contains("인용문입니다."))
        assertTrue(text.contains("NOX"))
        assertTrue(layout.pages[0].ops.any { it is PdfLayout.DrawOp.VLine }) // 인용 왼쪽 바
        assertTrue(layout.pages[0].ops.any { it is PdfLayout.DrawOp.StrokeRect }) // 표 테두리
        assertTrue(layout.pages[0].ops.any { it is PdfLayout.DrawOp.HLine }) // 구분선/제목 밑줄
    }

    @Test
    fun pdfLayoutComputesTargetPageVolumeAndFitsExactPages() {
        // 한 장 분량 글자 수·장수 계산
        assertEquals(1_450, PdfLayout.targetCharsPerPage())
        assertEquals(15_950, PdfLayout.targetChars(11))
        assertEquals(1, PdfLayout.estimatedPageCountForChars(1_000))
        assertEquals(11, PdfLayout.estimatedPageCountForChars(15_950))

        // 짧은 내용은 11장에 부족하다
        val short = "## 서론\n\n짧은 내용입니다."
        assertTrue(PdfLayout.isShortOf("문서", short, 11))
        assertTrue(PdfLayout.charsForRemaining("문서", short, 11) > 0)

        // 아주 긴 내용(20장 이상)을 11장에 정확히 맞춘다
        val para = "PDF 생성기는 요청한 장수만큼 문서를 풍성하게 채우고, 넘치는 부분은 문장 경계에서 정확히 잘라 목표 장수에 맞춥니다. " +
            "이 문장은 페이지 분할 계산을 위한 반복 본문입니다."
        val long = (1..160).joinToString("\n\n") { "## 제${it}장\n\n${para} ${para} ${para}" }
        val before = PdfLayout.pagesFor("11장 문서", long)
        assertTrue("테스트 본문이 충분히 길어야 함: $before", before >= 15)
        val fitted = PdfLayout.fitToPages("11장 문서", long, 11)
        assertEquals(11, PdfLayout.pagesFor("11장 문서", fitted))
        assertTrue(fitted.length < long.length)
        // 이미 목표 이하인 내용은 그대로 둔다
        assertEquals(short, PdfLayout.fitToPages("문서", short, 11))
    }

    // ─────────── ② "아니 11장 pdf만들라고요" 분류 ───────────

    @Test
    fun elevenPagePdfRequestIsFileExportNotWebSearch() {
        val goal = "아니 11장 pdf만들라고요"
        val plan = FileExportIntent.detect(goal)
        assertNotNull(plan)
        assertEquals(ExportFormat.PDF, plan!!.format)
        assertEquals(11, plan.targetPages)
        assertNull(plan.minPages)
        assertTrue(plan.exactPages)
        assertTrue("직전 맥락을 원본으로 써야 함", plan.sourceFromPrior)
        assertTrue(plan.wantPages == 11)

        // 웹 검색 의도가 아니다
        assertFalse(com.nexus.agent.agent.WebAnswer.needsSearch(goal))
        assertFalse(com.nexus.agent.ai.FastIntentRouter.classifyPurpose(goal, setOf("research", "심층리서치"), null) == com.nexus.agent.ai.PromptPurpose.RESEARCH)
        assertEquals(com.nexus.agent.ai.PromptPurpose.WRITING, com.nexus.agent.ai.FastIntentRouter.classifyPurpose(goal, setOf("research"), null))
        assertNotEquals(AiRoute.SEARCH, IntentRouter.fallbackRoute(goal))
        assertEquals(AiRoute.FILE, IntentRouter.fallbackRoute(goal))

        // 라우터 응답 해석에서도 FILE/PDF/파일 → 파일 생성
        assertEquals(AiRoute.FILE, IntentRouter.parseRoute("FILE"))
        assertEquals(AiRoute.FILE, IntentRouter.parseRoute("PDF"))
        assertTrue(IntentRouter.systemPrompt().contains("FILE"))
        assertTrue(IntentRouter.systemPrompt().contains("11장 pdf 만들어"))
    }

    @Test
    fun fileExportIntentHandlesConversionsAndRejectsGuideQuestions() {
        val pdf = FileExportIntent.detect("이거 pdf로 만들어")!!
        assertEquals(ExportFormat.PDF, pdf.format)
        assertTrue(pdf.sourceFromPrior)
        assertNull(pdf.targetPages)

        val docx = FileExportIntent.detect("워드 파일로 뽑아줘")!!
        assertEquals(ExportFormat.DOCX, docx.format)

        val txt = FileExportIntent.detect("이 내용 txt 파일로 저장해줘")!!
        assertEquals(ExportFormat.TXT, txt.format)

        val html = FileExportIntent.detect("보고서 html 파일로 변환해")!!
        assertEquals(ExportFormat.HTML, html.format)

        val pages = FileExportIntent.detect("11페이지짜리 PDF 생성해줘")!!
        assertEquals(11, pages.targetPages)

        val min = FileExportIntent.detect("최소 10장 이상 pdf로 만들어줘")!!
        assertNull(min.targetPages)
        assertEquals(10, min.minPages)

        // 변환 목적지("~로")를 우선한다
        assertEquals(ExportFormat.DOCX, FileExportIntent.detect("pdf를 워드로 바꿔줘")!!.format)

        // 가이드·방법 질문은 파일 생성이 아니다 (웹 검색·일반 글로 가도 됨)
        for (q in listOf(
            "pdf 만드는 법 알려줘", "PDF 만드는 방법", "PDF로 변환하는 방법 알려줘", "11장 pdf 만드는 법",
            "pdf 프로그램 추천", "PDF 합치는 방법이 뭐야", "how to make a pdf", "PDF 앱 뭐가 좋아",
            "이 pdf 요약해줘", "웹페이지 pdf로 인쇄하는 법", "pdf 생성 및 병합 가이드",
        )) {
            assertNull("파일 생성이 아니어야 함: $q", FileExportIntent.detect(q))
        }
        // 반대로 분명한 명령은 가이드 낱말이 섞여도 파일 생성이다
        assertNotNull(FileExportIntent.detect("pdf 만드는 법 말고 그냥 11장 pdf 만들어줘"))
    }

    @Test
    fun fileExportPipelineIsWiredBeforeWritingAndSearch() {
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("val fileExportPlan: FileExportPlan? = if (attachments.isEmpty()) FileExportIntent.detect(goal) else null"))
        // 파일 생성 분기가 글쓰기·검색 분기보다 먼저다
        val exportAt = engine.indexOf("if (fileExportPlan != null) {")
        val scheduleAt = engine.indexOf("val scheduleIntent = attachments.isEmpty() && ScheduleTools.isScheduleRequest(goal)")
        assertTrue(exportAt in 1 until scheduleAt)
        assertTrue(engine.contains("job = launchProcessing { runFileExport(goal, fileExportPlan, conversation) }"))
        assertTrue(engine.contains("private suspend fun runFileExport(goal: String, plan: FileExportPlan, conversationContext: String)"))
        // 라우터·게이트·웹검색 모두 파일 생성을 검색으로 보내지 않는다
        // 1.0.98 — 파일 정리 직결(fileOrg)이 앞에 붙어도 화면 맥락 요청은 DEVICE 로 보낸다
        assertTrue(engine.contains("if (fileOrg || IntentGate.isScreenContextRequest(goal)) AiRoute.DEVICE"))
        assertTrue(engine.contains("AiRoute.FILE -> {"))
        assertTrue(mainSrc("ai/IntentRouter.kt").contains("FILE(\"파일 생성\")"))
        assertTrue(mainSrc("ai/IntentRouter.kt").contains("if (FileExportIntent.isFileExportRequest(goal)) return AiRoute.FILE"))
        assertTrue(mainSrc("agent/WebAnswer.kt").contains("if (com.nexus.agent.ai.FileExportIntent.isFileExportRequest(goal)) return false"))
        assertTrue(mainSrc("ai/FastIntentRouter.kt").contains("if (FileExportIntent.isFileExportRequest(g)) return PromptPurpose.WRITING"))
        assertTrue(mainSrc("ai/IntentGate.kt").contains("if (FileExportIntent.isFileExportRequest(text)) return Gate.CHAT"))
        // Prompt: save_pdf 도구 + PDF 요청 시 가이드 대신 실제 파일 생성 지침
        val prompt = mainSrc("agent/Prompt.kt")
        assertTrue(prompt.contains("save_pdf{"))
        assertTrue(prompt.contains("fun fileExportSystem(agentName: String)"))
        assertTrue(prompt.contains("fun fileExportContinueUser("))
        assertTrue(prompt.contains("PDF 만드는 법"))
        assertTrue(prompt.contains("절대 'PDF 만드는 법' 같은 가이드를 웹 검색해 쓰지 말고"))
        assertTrue(mainSrc("data/GemStore.kt").contains("\"save_pdf\""))
        // save_pdf 실행기 + 중복 방지 + 장수 확장
        assertTrue(engine.contains("\"save_pdf\" -> {"))
        assertTrue(engine.contains("DeviceTools.savePdfToOutbox(app, name, title, body, open = args.optBoolean(\"open\"))"))
        assertTrue(engine.contains("private suspend fun expandPdfContent("))
        assertTrue(engine.contains("Prompt.fileExportContinueUser(\n                            goal = goal, title = title"))
        // 직전 내용 원본·맥락 검증
        assertTrue(engine.contains("val prior = FileExportText.findPrior(goal, plan, turns)"))
        assertTrue(engine.contains("FileExportText.looksLikePdfGuide(added)"))
        assertTrue(engine.contains("FileExportText.isOffTopic(added, goal, priorSource)"))
        assertTrue(engine.contains("PdfBuilder.fitToPages(title, body, wantPages)"))
        assertTrue(mainSrc("agent/PdfBuilder.kt").contains("PdfDocument()"))
        assertTrue(mainSrc("agent/PdfBuilder.kt").contains("const val MIME = \"application/pdf\""))
        assertTrue(mainSrc("agent/DeviceTools.kt").contains("fun savePdfToOutbox("))
    }

    // ─────────── ③ FileExportText ───────────

    @Test
    fun fileExportTextCleansExtractsTitleAndValidatesContext() {
        val raw = "알겠어요. 아래에 정리했어요.\n# 경제 보고서\n\n[tts_script]안녕[/tts_script]\n{boxstart:경제}\n## 서론\n\n**굵은 글씨** 본문입니다.\n```markdown\n## 다음 절\n내용\n```\n[mood:HAPPY]"
        val cleaned = FileExportText.clean(raw)
        assertFalse(cleaned.contains("tts_script"))
        assertFalse(cleaned.contains("{boxstart"))
        assertFalse(cleaned.contains("[mood:"))
        assertFalse(cleaned.contains("```"))
        assertTrue(cleaned.contains("경제 보고서"))
        val (title, body) = FileExportText.extractTitleAndBody(cleaned)
        assertEquals("경제 보고서", title)
        assertTrue(body.startsWith("## 서론"))

        assertEquals("경제 보고서", FileExportText.titleFromGoal("경제 보고서 11장 pdf로 만들어줘"))
        assertEquals("NOX 문서", FileExportText.titleFromGoal("아니 11장 pdf만들라고요"))

        // 직전 대화의 리서치 결과를 원본으로 찾는다
        val priorText = "## 대한민국 경제 현황 조사\n\n출처 [1] 한국은행에 따르면 2026년 성장률은 2.4%로 전망된다. " + "경제 성장과 물가 흐름을 분석한 상세 내용입니다. ".repeat(8)
        val plan = FileExportIntent.detect("아니 11장 pdf만들라고요")!!
        val prior = FileExportText.findPrior("아니 11장 pdf만들라고요", plan, listOf(FileExportText.Turn(false, priorText)))
        assertNotNull(prior)
        assertTrue(prior!!.body.contains("경제 성장"))
        assertTrue(FileExportText.contextBlock(listOf(FileExportText.Turn(false, priorText), FileExportText.Turn(true, "11장 pdf로 만들어"))).contains("대한민국 경제"))

        // 맥락 검증: 같은 주제 글은 통과, PDF 가이드 글·무관한 글은 걸린다
        val onTopic = "## 경제 성장률 전망\n\n한국은행에 따르면 2026년 성장률은 2.4%로 전망된다. 물가 흐름과 수출 경기 분석. ".repeat(6)
        val guide = "## 11장 PDF 생성 및 병합 가이드\n\niLovePDF와 Smallpdf 를 이용하면 PDF 병합 방법이 간단합니다. 무료 사이트 추천과 압축 방법을 안내합니다. ".repeat(6)
        assertTrue(FileExportText.relevance(onTopic, "11장 pdf로 만들어", priorText) > FileExportText.relevance(guide, "11장 pdf로 만들어", priorText))
        assertTrue(FileExportText.looksLikePdfGuide(guide))
        assertFalse(FileExportText.looksLikePdfGuide(onTopic))
        assertTrue(FileExportText.isOffTopic(guide, "경제 보고서 11장 pdf로", priorText))
        assertFalse(FileExportText.isOffTopic(onTopic, "경제 보고서 11장 pdf로", priorText))

        // HTML 변환 (제목·표)
        val html = FileExportText.toHtml("문서", "# 제목\n\n## 절\n\n- 항목\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n> 인용")
        assertTrue(html.contains("<h1>") && html.contains("<ul>") && html.contains("<table>") && html.contains("<blockquote>"))
        assertTrue(html.contains("<meta charset=\"utf-8\">"))
        // 안전한 파일 이름
        assertEquals("경제 보고서_11장", FileExportText.safeFileStem("경제 보고서", plan))
    }

    // ─────────── ③ 파일 즉시 다운로드 ───────────

    @Test
    fun generatedFileAutoDownloadsToPublicFolderAndCardShowsSaved() {
        val att = GeneratedFileAttachment.create("보고서.pdf", "application/pdf", 1200L, "/files/nexus_outbox/보고서.pdf")
        assertEquals("document", att.kind)
        assertFalse(att.savedToDownloads)
        assertEquals("", att.savedLocation())
        val saved = att.copy(savedToDownloads = true)
        assertEquals("Download/NOX/보고서.pdf", saved.savedLocation())
        val json = saved.toJson()
        assertTrue(json.getBoolean("savedToDownloads"))
        val back = GeneratedFileAttachment.fromJson(JSONObject(json.toString()))!!
        assertTrue(back.savedToDownloads)

        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("private fun autoDownloadToPublic("))
        assertTrue(dt.contains("Download/NOX 에 바로 저장됨"))
        assertTrue(dt.contains("val a = autoDownloadToPublic(ctx, savedRaw)"))
        // 세 저장 함수 모두 자동 다운로드를 거친다
        val autoCalls = Regex("val a = autoDownloadToPublic\\(ctx, savedRaw\\)").findAll(dt).count()
        assertTrue("text/docx/pdf 세 곳에서 자동 다운로드: $autoCalls", autoCalls >= 3)
        assertTrue(dt.contains("fun savePdfToOutbox("))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("mutableStateOf(att.savedToDownloads)"))
        assertTrue(home.contains("att.savedLocation()"))
        assertTrue(home.contains("저장 위치 · "))
        assertTrue(home.contains("다시 다운로드"))
    }

    // ─────────── ④ 호출어 "헤이 녹스" ───────────

    @Test
    fun wakeWordMatcherAcceptsHeyNoxVariants() {
        val positives = listOf(
            "헤이 녹스", "헤이녹스", "해이녹스", "해이 녹스", "헤이 록스", "헤이록스", "헤이 눅스", "헤이 넉스",
            "에이 녹스", "hey nox", "Hey Nox!", "hey knox", "hey knocks", "a nox", "A Nox", "헤이 녹스 오늘 날씨 어때",
        )
        for (t in positives) assertTrue("호출어로 매칭돼야 함: $t", WakeWordMatcher.matches(t))
        for (t in listOf("오늘 날씨 어때", "노스페이스 어때", "그거 녹스야?", "저기 녹스가 있어", "유튜브 틀어줘")) {
            assertFalse("호출어가 아니어야 함: $t", WakeWordMatcher.matches(t))
        }
        assertEquals("", WakeWordMatcher.stripWakeWord("헤이 록스"))
        assertEquals("오늘 날씨 어때", WakeWordMatcher.stripWakeWord("해이 녹스 오늘 날씨 어때"))
    }

    @Test
    fun wakeGateAutoCalibrationLowersOnSuccessRaisesOnMisfireAndClamps() {
        // 1.0.98 — 템플릿 0.83 · 평소 목소리 문턱 40dB · 자동 마진 11 · 하한 42
        assertEquals(0.83f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(11.0f, WakeGate.AUTO_MARGIN_DB, 0.0001f)
        assertEquals(42.0, WakeGate.MIN_WAKE_DB, 0.0001)
        assertEquals(40, Settings.WAKE_DB_DEFAULT)

        // 호출어 인식 성공 → 문턱 근처면 −1.0, 여유 있으면 −0.5
        assertEquals(-1.0f, WakeGate.autoCalibrateThreshold(0f, WakeGate.WakeCalibration.CONFIRMED, 0, db = 42.0, thresholdDb = 40), 0.001f)
        assertEquals(-0.5f, WakeGate.autoCalibrateThreshold(0f, WakeGate.WakeCalibration.CONFIRMED, 0, db = 60.0, thresholdDb = 40), 0.001f)
        // 문턱을 넘어 인식기를 열었는데 NO_MATCH 가 연속 3회 이상이면 +1.5
        assertEquals(0f, WakeGate.autoCalibrateThreshold(0f, WakeGate.WakeCalibration.MISS, 2, db = 45.0, thresholdDb = 40), 0.001f)
        assertEquals(1.5f, WakeGate.autoCalibrateThreshold(0f, WakeGate.WakeCalibration.MISS, 3, db = 45.0, thresholdDb = 40), 0.001f)
        assertEquals(3.0f, WakeGate.autoCalibrateThreshold(1.5f, WakeGate.WakeCalibration.MISS, 5, db = 45.0, thresholdDb = 40), 0.001f)
        // 상하한 클램핑 (−6 .. +8)
        assertEquals(-6f, WakeGate.autoCalibrateThreshold(-5.5f, WakeGate.WakeCalibration.CONFIRMED, 0, db = 40.0, thresholdDb = 40), 0.001f)
        assertEquals(8f, WakeGate.autoCalibrateThreshold(7.5f, WakeGate.WakeCalibration.MISS, 3, db = 45.0, thresholdDb = 40), 0.001f)
        // 최종 문턱 안전 범위 42~58dB (1.0.98 — 하한 36 → 42: 자동 보정이 MIN_WAKE_DB 밑으로 깎지 못한다)
        assertEquals(42, WakeGate.CALIBRATED_DB_MIN)
        assertEquals(42, WakeGate.applyCalibration(34, -6f))
        assertEquals(58, WakeGate.applyCalibration(60, 8f))
        assertEquals(42, WakeGate.applyCalibration(34, 0f))
        assertEquals(42, WakeGate.effectiveThresholdDb(null, 34, auto = true, mediaActive = false, hasProfile = true, calibrationOffsetDb = -2f))
        // 보정 토글 기본값
        assertTrue(Settings.VOICE_AUTO_CALIBRATE_DEFAULT)
        assertTrue(Settings.VOICE_CONTEXT_CORRECTION_DEFAULT)

        // 서비스가 성공/오작동 피드백으로 보정·템플릿 점진 갱신을 호출한다
        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("WakeGate.autoCalibrateThreshold(prev, WakeGate.WakeCalibration.CONFIRMED, 0, db, thresholdDb)"))
        assertTrue(svc.contains("WakeGate.WakeCalibration.MISS, misfireStreak, db, thresholdDb"))
        assertTrue(svc.contains("misfireStreak >= WakeGate.CALIBRATION_MISFIRE_STREAK"))
        assertTrue(svc.contains("app.voiceProfile.calibrateWakeTemplate(window, WakeGate.SAMPLE_RATE, 0.15f)"))
        assertTrue(svc.contains("if (settings.voiceAutoCalibrate) settings.wakeCalibrationOffsetDb else 0f"))
        // 1.0.84 — 인식기가 놓쳤을 때의 온디바이스 폴백은 인식기 사용 불가 오류일 때만 엄격 기준(strictFallbackOk)으로 허용 + 링버퍼 전체 재평가
        assertTrue(svc.contains("else if (check?.unavailable == true && strictFallbackOk) {"))
        assertTrue(svc.contains("호출어 인식기 사용 불가 오류"))
        assertTrue(svc.contains("val fullWindow = ring.snapshotLast"))
        assertTrue(svc.contains("if (MainActivity.listeningActive || app.voiceCallActive) {"))
        // 설정·클라우드 동기화
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("var voiceContextCorrection: Boolean"))
        assertTrue(st.contains("var voiceAutoCalibrate: Boolean"))
        assertTrue(st.contains("var wakeCalibrationOffsetDb: Float"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("voiceContextCorrection"))
        assertTrue(cloud.contains("voiceAutoCalibrate"))
        assertTrue(cloud.contains("wakeCalibrationOffsetDb"))
    }

    @Test
    fun wakeTemplateBlendsIncrementallyAt85Plus15() {
        val n = 96
        val oldSeq = List(n) { if (it % 2 == 0) 0.7f else 0.3f }
        val newSeq = List(n) { if (it % 2 == 0) 0.1f else 0.9f }
        val old = WakeTemplate(8, 12, oldSeq, 800)
        val fresh = WakeTemplate(8, 12, newSeq, 900)
        val blended = VoiceProfileCalc.blendWakeTemplate(old, fresh, 0.15f)
        assertEquals(n, blended.seq.size)
        assertEquals(0.85f * 0.7f + 0.15f * 0.1f, blended.seq[0], 0.001f)
        assertEquals(0.85f * 0.3f + 0.15f * 0.9f, blended.seq[1], 0.001f)
        assertTrue(blended.durationMs in 800..900)

        // 프로필의 호출어 템플릿이 비어 있으면 보정하지 않는다
        val noTpl = VoiceProfile(120f, 0.1f, List(12) { 1f / 12f }, 1000f, 50)
        assertNull(VoiceProfileCalc.autoCalibrateWakeTemplate(noTpl, ShortArray(16000) { 100 }))
        // 템플릿이 있고 같은 시그니처 샘플이 들어오면 보정된 프로필을 돌려준다
        val samples = ShortArray(16000) { i -> (Math.sin(2.0 * Math.PI * 220.0 * i / 16000.0) * 6000).toInt().toShort() }
        val freshTpl = VoiceProfileCalc.extractWakeTemplate(samples)
        assertNotNull(freshTpl)
        val profile = VoiceProfile(120f, 0.1f, List(12) { 1f / 12f }, 1000f, 50, wakeTemplates = listOf(freshTpl!!))
        val calibrated = VoiceProfileCalc.autoCalibrateWakeTemplate(profile, samples)
        assertNotNull(calibrated)
        assertTrue(calibrated!!.wakeTemplates.isNotEmpty())
    }

    // ─────────── ⑤ 음성인식 맥락 교정 ───────────

    @Test
    fun voiceContextCorrectorRespectsToggleAndUsesContext() {
        // 토글 OFF → 원문 그대로
        assertEquals("유투브 틀어줘", VoiceContextCorrector.correct("유투브 틀어줘", emptyList(), enabled = false))
        // 토글 ON → 흔한 오인식 교정
        assertEquals("유튜브 틀어줘", VoiceContextCorrector.correct("유투브 틀어줘", emptyList(), enabled = true))
        assertEquals("헤이 녹스", VoiceContextCorrector.correct("헤이 록스", emptyList()))
        assertEquals("헤이 녹스", VoiceContextCorrector.correct("해이 록스", emptyList()))
        // 자모 유사도: 유투브 ↔ 유튜브
        assertTrue(VoiceContextCorrector.jamoSimilarity("유투브", "유튜브") >= 0.8f)
        // 맥락(직전 대화에 "노션")이 있으면 "노선" → "노션"
        val turns = listOf("사용자" to "노션에 회의록 정리해줘", "NOX" to "노션 페이지에 정리했어요")
        assertTrue(VoiceContextCorrector.correct("노선에 회의록 정리해줘", turns).contains("노션에"))
        // 맥락에 노션이 없으면 일상어 "노선"을 함부로 바꾸지 않는다
        assertEquals("노선 버스 시간 알려줘", VoiceContextCorrector.correct("노선 버스 시간 알려줘", emptyList()))
        // 프롬프트 지침
        val instruction = VoiceContextCorrector.promptInstruction()
        assertTrue(instruction.contains("음성인식(STT)"))
        assertTrue(instruction.contains("직전 대화 맥락"))
        assertTrue(instruction.contains("복원"))
        // AgentEngine: 음성 통화·STT 입력에 교정 적용 + 프롬프트 지침 주입 (토글 ON일 때만)
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("if (app.settings.voiceContextCorrection) {"))
        assertTrue(engine.contains("VoiceContextCorrector.correct(raw, priorConversationTurns().takeLast(6), enabled = true)"))
        assertTrue(engine.contains("start(t, atts, voiceInput = true)"))
        assertTrue(engine.contains("if (voiceInputTurn && app.settings.voiceContextCorrection) \"\\n\\n\" + VoiceContextCorrector.promptInstruction() else \"\""))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("app.agent.submitVoice(text)"))
        // 설정 화면 토글 2개
        val other = mainSrc("ui/OtherScreens.kt")
        assertTrue(other.contains("음성인식 맥락 자동 교정"))
        assertTrue(other.contains("호출어 감도 자동 보정"))
        assertTrue(other.contains("s.voiceContextCorrection = voiceContextDraft"))
        assertTrue(other.contains("s.voiceAutoCalibrate = voiceAutoCalibrateDraft"))
    }

    // ─────────── ⑥ 화면 맥락 라우팅 · Barge-in ───────────

    @Test
    fun screenAndDocumentContextRequestsNeverGoToWebSearch() {
        val goals = listOf("67페이지로 이동", "30쪽으로 가", "지금 파일 열려있는데", "이 화면 봐봐", "현재 문서 읽어봐")
        for (g in goals) {
            assertTrue("화면 맥락 요청: $g", IntentGate.isScreenContextRequest(g))
            assertFalse("웹 검색으로 가면 안 됨: $g", com.nexus.agent.agent.WebAnswer.needsSearch(g))
            assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide(g))
            assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute(g))
        }
        // 일반 웹 검색 질문은 그대로 검색
        assertFalse(IntentGate.isScreenContextRequest("웹페이지 검색해줘"))
        assertTrue(com.nexus.agent.agent.WebAnswer.needsSearch("오늘 날씨 알려줘"))
        // 검색 능력이 켜져 있어도 DEVICE 게이트는 검색 모드로 안 간다
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("gate != IntentGate.Gate.DEVICE &&\n            (searchPre == Settings.SEARCH_QUICK || searchPre == Settings.SEARCH_DEEP)"))
        assertTrue(engine.contains("gate != IntentGate.Gate.DEVICE &&\n            (selectedSearch == Settings.SEARCH_QUICK || selectedSearch == Settings.SEARCH_DEEP)"))
        // 포커스 변화도 화면 변화 시그니처에 반영
        assertTrue(mainSrc("agent/ScreenModel.kt").contains("focused = n.isFocused"))
    }

    @Test
    fun bargeInThresholdsAreRealisticAndListenImmediately() {
        assertEquals(50.0, BargeInGate.MIN_DB, 0.001)
        assertEquals(9.0, BargeInGate.NOISE_OFFSET, 0.001)
        assertEquals(66.0, BargeInGate.MAX_DB, 0.001)
        // 1.0.90 — 2프레임 자가 끊김 방지: 4프레임 · 450ms 유예 · 스피커 중 +10dB 또는 62dB
        assertEquals(4, BargeInGate.REQUIRED_FRAMES_NO_PROFILE)
        assertEquals(4, BargeInGate.REQUIRED_FRAMES_PROFILE)
        assertEquals(10.0, BargeInGate.SPEAKER_NOISE_OFFSET, 0.001)
        assertEquals(62.0, BargeInGate.SPEAKER_PEAK_MIN_DB, 0.001)
        assertEquals(75.0, BargeInGate.IMMEDIATE_DB, 0.001)
        assertEquals(50.0, BargeInGate.thresholdDb(null), 0.001)
        assertEquals(59.0, BargeInGate.thresholdDb(50.0), 0.001)
        assertEquals(66.0, BargeInGate.thresholdDb(90.0), 0.001)
        assertTrue("평소 목소리(55dB) 4프레임이면 끊는다", BargeInGate.shouldInterrupt(4, 55.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(3, 55.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(1, 55.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(3, 45.0, 50.0, hasProfile = false, speakerSimilarity = null))
        // 기준 소음이 55dB 이면 60dB 는 +10dB(65)도 62dB도 못 넘어 끊지 않는다 · 62dB 이상이면 끊는다
        assertFalse(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null, noiseFloorDb = 55.0))
        assertTrue(BargeInGate.shouldInterrupt(4, 62.0, 50.0, hasProfile = false, speakerSimilarity = null, noiseFloorDb = 55.0))
        // 끊은 뒤 지연 없이 바로 듣기
        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("const val BARGE_IN_RELEASE_DELAY_MS = 60L"))
        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("지연·재시도 없이 바로 사용자 말을 듣는다"))
        assertTrue(main.contains("mainHandler.post {\n                if (callActive.value && !callMuted.value && !speech.isListeningOrStarting) startListening()"))
        assertFalse(main.contains("}, 160L)\n        }\n    }\n\n    private fun stopBargeInMonitor()"))
    }

    // ─────────── ⑦ 설정창 정리 ───────────

    @Test
    fun settingsScreenIsGroupedCollapsibleAndSearchable() {
        assertEquals(7, SettingsGroups.ALL.size) // 1.0.86 — AI · 연동 그룹 추가
        assertEquals(setOf("basic"), SettingsGroups.defaultOpen())
        assertEquals(setOf("wake"), SettingsGroups.visibleIds("all", "호출어"))
        assertEquals(setOf("voice"), SettingsGroups.visibleIds("voice", ""))
        assertTrue("검색어에 맞는 그룹만 보인다", SettingsGroups.visibleIds("all", "얼굴") == setOf("security"))
        assertTrue(SettingsGroups.visibleIds("all", "없는검색어xyz").isEmpty())
        assertTrue(SettingsGroups.autoOpenOnSearch(emptySet(), "호출어", "all").contains("wake"))
        val other = mainSrc("ui/OtherScreens.kt")
        assertEquals(7, Regex("SettingsGroupCard\\(SettingsGroups\\.").findAll(other).count()) // 1.0.86 — AI · 연동 그룹 추가
        assertTrue(other.contains("설정 검색 — 예: 호출어, 얼굴, 음성, API 키, 글씨"))
        assertTrue(other.contains("AnimatedVisibility(visible = open, enter = expandVertically(tween(200)), exit = shrinkVertically(tween(160)))"))
        assertTrue(other.contains("openGroups = if (id in openGroups) openGroups - id else openGroups + id"))
        // 기존 기능·토글 유지 확인 (대표 항목)
        for (keep in listOf("호출어로 깨우기", "자동 dB 감도 (주변 소음 적응)", "상시 마이크 대기 사용", "앱 잠금 사용", "자체 얼굴인식", "ElevenLabs 음성 (선택)", "Typecast 음성 (선택)", "Fish Audio 음성 (선택)", "문제해결 · 크래시 로그", "에이전트 이름", "글씨 크기", "성격 · 말투")) {
            assertTrue("설정 항목 누락: $keep", other.contains(keep))
        }
    }

    // ─────────── ⑧ 화면 변화 감지 · 중복 터치/단발 가드 · 커서 · 완료 배지 ───────────

    @Test
    fun screenChangeDetectionUsesLocalAreaAndTapSettleWait() {
        // 16×16 그리드: 대부분 같고 2×2 영역만 크게 변함 → 전체 비율은 낮아도 국소 변화로 잡는다
        val g = PixelChange.GRID
        val before = IntArray(g * g * 3) { 120 }
        val after = before.copyOf()
        for (cy in 6..7) for (cx in 6..7) {
            val i = (cy * g + cx) * 3
            after[i] = 250; after[i + 1] = 250; after[i + 2] = 250
        }
        assertFalse("전체 평균/비율로는 놓친다", PixelChange.changed(before, after))
        assertTrue("국소 영역 변화로 잡는다", PixelChange.localChanged(before, after))
        assertEquals(130, PixelChange.peakCellDelta(before, after))
        val delta = PixelChange.assess(signatureChanged = false, packageChanged = false, focusChanged = false, beforeGrid = before, afterGrid = after)
        assertTrue(delta.localChanged)
        assertTrue(delta.changed)
        // 트리/포커스/패키지 변경도 변화로 인정
        assertTrue(PixelChange.assess(signatureChanged = true).changed)
        assertTrue(PixelChange.assess(focusChanged = true).changed)
        assertTrue(PixelChange.assess(packageChanged = true).changed)
        assertFalse(PixelChange.assess().changed)
        // 같은 화면은 변화 없음
        assertFalse(PixelChange.assess(beforeGrid = before.copyOf(), afterGrid = before.copyOf()).changed)

        // 탭 후 최소 안정화 대기 180~240ms
        assertTrue(NexusAccessibilityService.TAP_SETTLE_MIN_MS in 180L..240L)
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("suspend fun awaitTapSettle("))
        assertTrue(svc.contains("if (lastEventAt > eventMark)"))
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("svc.awaitTapSettle(minWait)"))
        assertTrue(engine.contains("PixelChange.assess(false, false, false, beforePixelGrid, afterGrid)"))
        assertTrue(engine.contains("국소 영역 변화 감지"))
    }

    @Test
    fun duplicateTapAndOneShotActionGuardsBlockRepeatedTaps() {
        fun action(name: String, vararg args: Pair<String, Any>): AgentAction {
            val o = JSONObject()
            for ((k, v) in args) o.put(k, v)
            return AgentAction("", name, o, "")
        }
        // 카메라 셔터·촬영·전송·확인은 1회성 단발 액션
        assertTrue(PlanFirst.isOneShotAction(action("click", "text" to "촬영")))
        assertTrue(PlanFirst.isOneShotAction(action("tap", "x" to 500, "y" to 500, "label" to "shutter")))
        assertTrue(PlanFirst.isOneShotAction(action("click", "text" to "전송")))
        assertTrue(PlanFirst.isOneShotAction(action("click", "text" to "확인")))
        assertFalse(PlanFirst.isOneShotAction(action("click", "text" to "검색")))
        assertFalse(PlanFirst.isOneShotAction(action("type", "text" to "사진")))

        val shutter = action("click", "text" to "촬영")
        // 촬영 성공 뒤 화면 변화가 작아도(심지어 바뀐 것처럼 보여도) 같은 버튼을 다시 누르지 않는다
        assertTrue(PlanFirst.blockDuplicateTap(shutter, action("click", "text" to "촬영"), screenChangedSincePrev = false))
        assertTrue(PlanFirst.blockDuplicateTap(shutter, action("click", "text" to "촬영"), screenChangedSincePrev = true))
        // 1회성 액션 뒤 다른 단계(완료·다음 버튼)는 막지 않는다
        assertFalse(PlanFirst.blockDuplicateTap(shutter, action("click", "text" to "완료"), screenChangedSincePrev = false))

        // 일반 탭: 같은 요소인데 화면이 그대로면 반복 터치 금지, 화면이 바뀌었으면 허용
        val search = action("click", "text" to "검색")
        assertTrue(PlanFirst.blockDuplicateTap(search, action("click", "text" to "검색"), screenChangedSincePrev = false))
        assertFalse(PlanFirst.blockDuplicateTap(search, action("click", "text" to "검색"), screenChangedSincePrev = true))
        // 좌표 탭: 24px 이내면 같은 터치, 멀면 다른 터치 (1080×1920 기준)
        val tapA = action("tap", "x" to 500, "y" to 500)
        val tapNear = action("tap", "x" to 504, "y" to 501) // dx≈4.3px, dy≈1.9px
        val tapFar = action("tap", "x" to 560, "y" to 500)
        assertTrue(PlanFirst.sameTapTarget(tapA, tapNear, 1080, 1920))
        assertFalse(PlanFirst.sameTapTarget(tapA, tapFar, 1080, 1920))
        assertTrue(PlanFirst.blockDuplicateTap(tapA, tapNear, screenChangedSincePrev = false, screenW = 1080, screenH = 1920))
        assertFalse(PlanFirst.blockDuplicateTap(tapA, tapFar, screenChangedSincePrev = false, screenW = 1080, screenH = 1920))

        // 1회성 단발 액션은 무변화가 이어져도 재계획(같은 버튼 재클릭) 대신 다음 단계/완료로 간다
        val oneShotVerdict = PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, noChange = true, uiAction = true), 5, hasNext = false, current = shutter, next = null)
        assertEquals(PlanFirst.Verdict.CONFIRM, oneShotVerdict)
        val oneShotNext = PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, noChange = true, uiAction = true), 5, hasNext = true, current = shutter, next = action("click", "text" to "완료"))
        assertEquals(PlanFirst.Verdict.CONTINUE, oneShotNext)
        // 일반 탭 반복 무변화는 기존처럼 재계획
        val normalReplan = PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, noChange = true, uiAction = true), 2, hasNext = true, current = search, next = action("click", "text" to "검색"))
        assertEquals(PlanFirst.Verdict.REPLAN, normalReplan)

        // AgentEngine 이 가드를 실제 루프에 연결한다
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("PlanFirst.blockDuplicateTap(lastTapAction, action, lastTapChanged, curSnap?.screenW ?: 1080, curSnap?.screenH ?: 1920)"))
        assertTrue(engine.contains("var lastTapAction: AgentAction? = null"))
        assertTrue(engine.contains("PlanFirst.isOneShotAction(lastTapAction)"))
        assertTrue(engine.contains("직전 1회성 동작(촬영·전송·확인 등)을 성공적으로 실행했다"))
        assertTrue(mainSrc("agent/PlanFirst.kt").contains("const val DUPLICATE_TAP_RADIUS_PX = 24f"))
    }

    @Test
    fun tapCursorIsDarkGrayRoundAndDoneBadgeRemoved() {
        // 진회색 팔레트 (#3F3F46 채우기 · #27272A 알약 · #A1A1AA 테두리 · #D4D4D8 리플)
        assertEquals(0xFF3F3F46.toInt(), TapIndicatorOverlay.FILL_COLOR)
        assertEquals(0xFF27272A.toInt(), TapIndicatorOverlay.DEEP_COLOR)
        assertEquals(0xFFA1A1AA.toInt(), TapIndicatorOverlay.RING_COLOR)
        assertEquals(0xFFD4D4D8.toInt(), TapIndicatorOverlay.RIPPLE_COLOR)
        val tap = mainSrc("agent/TapIndicatorOverlay.kt")
        assertFalse("푸른빛 제거", tap.contains("Color.rgb(86, 224, 255)"))
        // 1.0.121 — 원형 렌즈 → 둥근 화살표 유리 커서
        assertTrue("1.0.128 — Glide 렌더러로 커서 그리기", tap.contains("renderer.draw(canvas, renderX, renderY, spec)"))
        assertTrue(tap.contains("canvas.drawRoundRect(rf, rad, rad, ringPaint)"))
        assertTrue(tap.contains("canvas.drawRoundRect(rf, rad, rad, boxFillPaint)"))
        assertTrue(tap.contains("canvas.drawRoundRect(pill, rad, rad, pillPaint)"))

        // "녹스 완료" / "NOX 완료" 오버레이 배지·패널 제거
        val overlay = mainSrc("agent/Overlay.kt")
        assertFalse(overlay.contains("\${agentNameNow()} 완료"))
        assertFalse(overlay.contains("완료\" else"))
        assertTrue(overlay.contains("val showResult = false"))
        assertTrue(mainSrc("agent/AgentEngine.kt").contains("overlayResult = null,"))
    }

    // ─────────── ⑨ 버전 ───────────

    @Test
    fun versionBumpedTo181() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.81"))
        assertTrue(readme.indexOf("## NOX 1.0.81") < readme.indexOf("## NOX 1.0.80"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version181Test.kt").isFile)
    }

    private fun assertNotEquals(a: Any?, b: Any?) {
        assertFalse("같으면 안 됨: $a", a == b)
    }
}
