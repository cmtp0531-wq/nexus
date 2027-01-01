package com.nexus.agent

import com.nexus.agent.agent.Prompt
import com.nexus.agent.ui.MdAlign
import com.nexus.agent.ui.MdBlock
import com.nexus.agent.ui.MdInlineStyle
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.parseInlineMarkdown
import com.nexus.agent.ui.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.30 — ① 깨진 에이전트 JSON 관대한 복구(Prompt.parseLooseStep · stripJsonEnvelope)
 * ② [HAPPY]·[TSUNDERE]·[SAD] 단독 표정 태그 제거 ③ 채팅 말풍선 마크다운 렌더링 파서
 * (제목·구분선·인용 박스·표·목록·인라인 굵게/기울임/코드/출처) 검증.
 */
class Version130Test {

    // ─────────── 1. 깨진 에이전트 JSON 복구 ───────────

    @Test fun looseParserRecoversBrokenDoneJsonWithUnescapedQuotesAndNewlines() {
        // answer 안에 이스케이프 안 된 큰따옴표("너 이 책 진짜 읽었어?")와 \n 이스케이프가 섞여 JSONObject 가 실패하는 응답
        val broken = """{"summary":"독서 토론 질문","thought":"질문에 답한다","progress":"✓ 확인 / → 답변","mood":"TSUNDERE","action":"done","answer":"그는 "너 이 책 진짜 읽었어?"라고 물었어.\n\n### 📚 정리\n- 첫째: "위대한" 개츠비\n- 둘째 [1]"}"""
        // 실제로 표준 JSON 파서로는 깨져 있어야 한다 (테스트 전제 확인)
        assertNull(runCatching { org.json.JSONObject(broken.substring(broken.indexOf('{'), broken.lastIndexOf('}') + 1)) }.getOrNull())

        val parsed = Prompt.parse(broken)
        assertNotNull("관대한 파서가 done 행동을 복구해야 한다", parsed)
        assertEquals("done", parsed!!.name)
        assertEquals("독서 토론 질문", parsed.summary)
        assertEquals("질문에 답한다", parsed.thought)
        assertEquals("✓ 확인 / → 답변", parsed.progress)
        assertEquals("TSUNDERE", parsed.mood)

        val expectedAnswer = "그는 \"너 이 책 진짜 읽었어?\"라고 물었어.\n\n### 📚 정리\n- 첫째: \"위대한\" 개츠비\n- 둘째 [1]"
        assertEquals(expectedAnswer, parsed.args.optString("answer"))
        assertEquals(expectedAnswer, Prompt.stripJsonEnvelope(broken))
    }

    @Test fun looseParserHandlesRealLineBreaksAndEscapedQuotesInAnswer() {
        val broken = """
{"summary":"요약","thought":"생각","progress":"진행","mood":"HAPPY","action":"done","answer":"첫 줄
"인용" 들어간 둘째 줄\n셋째 줄은 \"이스케이프된 따옴표\" 끝"}
""".trim()
        val parsed = Prompt.parse(broken)
        assertNotNull(parsed)
        assertEquals("done", parsed!!.name)
        assertEquals("HAPPY", parsed.mood)
        val ans = parsed.args.optString("answer")
        assertEquals("첫 줄\n\"인용\" 들어간 둘째 줄\n셋째 줄은 \"이스케이프된 따옴표\" 끝", ans)
    }

    @Test fun looseParserHandlesFailReasonAndTruncatedJson() {
        val fail = """{"summary":"실패","thought":"오류","mood":"APOLOGETIC","action":"fail","reason":"페이지가 "열리지 않아요" 라고 나옵니다"}"""
        val f = Prompt.parse(fail)
        assertNotNull(f)
        assertEquals("fail", f!!.name)
        assertEquals("페이지가 \"열리지 않아요\" 라고 나옵니다", f.args.optString("reason"))
        assertEquals("페이지가 \"열리지 않아요\" 라고 나옵니다", Prompt.stripJsonEnvelope(fail))

        // 토큰 한도로 닫는 괄호가 잘린 경우에도 answer 를 복구한다
        val cut = """{"summary":"s","thought":"t","mood":"SAD","action":"done","answer":"잘렸지만 "이 문장은" 살아 있다"""
        val c = Prompt.parse(cut)
        assertNotNull(c)
        assertEquals("done", c!!.name)
        assertEquals("잘렸지만 \"이 문장은\" 살아 있다", c.args.optString("answer"))
    }

    @Test fun looseParserDoesNotTouchPlainTextOrUnknownActions() {
        assertNull(Prompt.parseLooseStep("그냥 대화 문장입니다"))
        assertNull(Prompt.parse("그냥 대화 문장입니다"))
        assertNull(Prompt.parseLooseStep("""{"action":"format_disk","args":{}}"""))
        assertNull(Prompt.parseLooseStep("""{"summary":"x","thought":"y"}"""))
        // JSON 껍데기가 아닌 일반 글은 stripJsonEnvelope 가 그대로 돌려준다
        assertEquals("안녕! 오늘 날씨 어때?", Prompt.stripJsonEnvelope("안녕! 오늘 날씨 어때?"))
        assertEquals("평문 {중괄호} 는 그대로", Prompt.stripJsonEnvelope("평문 {중괄호} 는 그대로"))
    }

    @Test fun normalValidJsonStillParsesThroughJsonObjectPath() {
        val raw = """{"summary":"s","thought":"t","progress":"p","mood":"HAPPY","action":"done","answer":"정상 \"JSON\" 응답입니다.\n둘째 줄"}"""
        val a = Prompt.parse(raw)
        assertNotNull(a)
        assertEquals("done", a!!.name)
        assertEquals("정상 \"JSON\" 응답입니다.\n둘째 줄", a.args.optString("answer"))
        // JSONObject 경로 결과도 stripJsonEnvelope 가 같은 본문을 돌려준다
        assertEquals("정상 \"JSON\" 응답입니다.\n둘째 줄", Prompt.stripJsonEnvelope(raw))
    }

    @Test fun agentEngineStripsLeftoverJsonEnvelopeBeforeFinalOutput() {
        val engine = File("src/main/java/com/nexus/agent/agent/AgentEngine.kt").readText()
        assertTrue(engine.contains("Prompt.extractMoodTag(Prompt.stripJsonEnvelope(text)).first"))
        assertTrue(engine.contains("Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))"))
        assertTrue(engine.contains("Prompt.extractMoodTag(Prompt.stripJsonEnvelope(result.answer.orEmpty()))"))
        val count = Regex("Prompt\\.stripJsonEnvelope\\(").findAll(engine).count()
        assertTrue("finish·finishChat·finishCoding·finishDeepThink·runWebAnswer 등에서 방어해야 한다: $count", count >= 10)
    }

    // ─────────── 2. 단독 표정 태그 제거 ───────────

    @Test fun standaloneMoodTagsAreRemovedAndMapped() {
        val (c1, m1) = Prompt.extractMoodTag("오늘 기분 진짜 좋아! [HAPPY]")
        assertEquals("오늘 기분 진짜 좋아!", c1)
        assertEquals(Mood.HAPPY, m1)

        val (c2, m2) = Prompt.extractMoodTag("흥, 별거 아니야.\n[TSUNDERE]")
        assertEquals("흥, 별거 아니야.", c2)
        assertEquals(Mood.COMPOSED, m2)
        assertEquals(Mood.COMPOSED, Prompt.moodOf("TSUNDERE"))
        assertEquals(Mood.COMPOSED, Prompt.moodOf("tsun"))

        val (c3, m3) = Prompt.extractMoodTag("조금 [SAD] 슬퍼.")
        assertFalse(c3.contains("[SAD]"))
        assertEquals("조금 슬퍼.", c3)
        assertEquals(Mood.SAD, m3)

        // 기존 [mood:...] 명시 태그가 우선한다
        val (c4, m4) = Prompt.extractMoodTag("좋아! [HAPPY] [mood:SAD]")
        assertEquals(Mood.SAD, m4)
        assertFalse(c4.contains("HAPPY"))
        assertFalse(c4.contains("mood"))
        assertEquals("좋아!", c4)
    }

    @Test fun standaloneTagRemovalKeepsCitationsAndAudioTags() {
        val src = "근거는 [1], [2] 야. [laughs] [excited] 정말 웃기지?\n[tts_script][curious] 어때? [warmly] 좋아.[/tts_script]"
        val (clean, mood) = Prompt.extractMoodTag(src)
        assertNull(mood)
        assertTrue(clean.contains("[1]"))
        assertTrue(clean.contains("[2]"))
        assertTrue(clean.contains("[laughs]"))
        assertTrue(clean.contains("[excited]"))
        assertTrue(clean.contains("[tts_script]"))
        assertTrue(clean.contains("[curious]"))
        assertTrue(clean.contains("[warmly]"))
        assertTrue(clean.contains("[/tts_script]"))
        assertEquals(src, clean)
    }

    @Test fun unknownBracketsAndKoreanMoodLabelWork() {
        val (c1, m1) = Prompt.extractMoodTag("참고 [Note] 라고 적혀 있어.")
        assertEquals("참고 [Note] 라고 적혀 있어.", c1)
        assertNull(m1)
        val (c2, m2) = Prompt.extractMoodTag("정말 기뻐! [기쁨]")
        assertEquals("정말 기뻐!", c2)
        assertEquals(Mood.HAPPY, m2)
    }

    // ─────────── 3. 마크다운 블록 파서 ───────────

    @Test fun markdownParsesHeadingsParagraphDividerQuoteAndLists() {
        val md = """
# 제목 1
## 제목 2
### 제목 3
#### 제목 4

문단 첫 줄
문단 둘째 줄

---
> 인용 첫 줄
> 인용 둘째 줄

- 항목 하나
* 항목 둘
1. 번호 하나
2. 번호 둘
""".trimIndent()
        val blocks = parseMarkdownBlocks(md)
        assertEquals(
            listOf(
                MdBlock.Heading(1, "제목 1"),
                MdBlock.Heading(2, "제목 2"),
                MdBlock.Heading(3, "제목 3"),
                MdBlock.Heading(4, "제목 4"),
                MdBlock.Paragraph("문단 첫 줄\n문단 둘째 줄"),
                MdBlock.Divider,
                MdBlock.Quote(listOf("인용 첫 줄", "인용 둘째 줄")),
                MdBlock.ListItem(false, 0, "항목 하나", 0),
                MdBlock.ListItem(false, 0, "항목 둘", 0),
                MdBlock.ListItem(true, 1, "번호 하나", 0),
                MdBlock.ListItem(true, 2, "번호 둘", 0),
            ),
            blocks,
        )
    }

    @Test fun markdownParsesDividerVariantsAndIndentedLists() {
        val md = "위 문단\n\n***\n\n___\n\n  - 들여쓴 항목\n    이어지는 줄\n3) 세 번째"
        val blocks = parseMarkdownBlocks(md)
        assertEquals(MdBlock.Paragraph("위 문단"), blocks[0])
        assertEquals(MdBlock.Divider, blocks[1])
        assertEquals(MdBlock.Divider, blocks[2])
        assertEquals(MdBlock.ListItem(false, 0, "들여쓴 항목\n이어지는 줄", 1), blocks[3])
        assertEquals(MdBlock.ListItem(true, 3, "세 번째", 0), blocks[4])
    }

    @Test fun markdownParsesTableWithHeaderRowsAlignment() {
        val md = """
| 항목 | 설명 | 점수 |
|:-----|:----:|-----:|
| 속도 | 빠름 | 10 |
| 안정성 | 좋음 | 9 |
""".trimIndent()
        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val t = blocks[0] as MdBlock.Table
        assertEquals(listOf("항목", "설명", "점수"), t.header)
        assertEquals(listOf(MdAlign.LEFT, MdAlign.CENTER, MdAlign.RIGHT), t.aligns)
        assertEquals(listOf(listOf("속도", "빠름", "10"), listOf("안정성", "좋음", "9")), t.rows)

        // 파이프 양끝이 없는 표도 행으로 읽는다
        val bare = parseMarkdownBlocks("이름 | 값\n---|---\n가 | 1")
        val bt = bare.single() as MdBlock.Table
        assertEquals(listOf("이름", "값"), bt.header)
        assertEquals(listOf(listOf("가", "1")), bt.rows)
        assertEquals(listOf(MdAlign.LEFT, MdAlign.LEFT), bt.aligns)
    }

    @Test fun markdownQuoteBoxKeepsBlankLineAndStopsAtNextBlock() {
        val md = "> 첫 줄\n>\n> **강조** 줄\n\n그 다음 문단"
        val blocks = parseMarkdownBlocks(md)
        assertEquals(MdBlock.Quote(listOf("첫 줄", "", "**강조** 줄")), blocks[0])
        assertEquals(MdBlock.Paragraph("그 다음 문단"), blocks[1])
    }

    // ─────────── 4. 인라인 마크다운 파서 ───────────

    @Test fun parseInlineStripsMarkersAndKeepsText() {
        val r = parseInlineMarkdown("**굵게** 그리고 *기울임* 그리고 `코드` 그리고 출처 [1]와 [12].")
        assertEquals("굵게 그리고 기울임 그리고 코드 그리고 출처 [1]와 [12].", r.text)

        fun covered(style: MdInlineStyle, word: String): Boolean {
            val idx = r.text.indexOf(word)
            return idx >= 0 && r.spans.any { it.style == style && it.start == idx && it.end == idx + word.length }
        }
        assertTrue(covered(MdInlineStyle.BOLD, "굵게"))
        assertTrue(covered(MdInlineStyle.ITALIC, "기울임"))
        assertTrue(covered(MdInlineStyle.CODE, "코드"))
        assertTrue(covered(MdInlineStyle.CITATION, "[1]"))
        assertTrue(covered(MdInlineStyle.CITATION, "[12]"))
        assertFalse(r.text.contains("**"))
        assertFalse(r.text.contains("`"))
    }

    @Test fun parseInlineHandlesNestedBoldWithCodeAndPlainText() {
        val r = parseInlineMarkdown("**굵게 `코드` 포함** 끝")
        assertEquals("굵게 코드 포함 끝", r.text)
        assertTrue(r.spans.any { it.style == MdInlineStyle.BOLD && it.start == 0 && it.end == "굵게 코드 포함".length })
        val codeIdx = r.text.indexOf("코드")
        assertTrue(r.spans.any { it.style == MdInlineStyle.CODE && it.start == codeIdx && it.end == codeIdx + 2 })
        // 강조 기호가 없는 평문은 그대로
        val plain = parseInlineMarkdown("그냥 평문 2 * 3 = 6")
        assertEquals("그냥 평문 2 * 3 = 6", plain.text)
        assertTrue(plain.spans.isEmpty())
    }

    // ─────────── 5. 화면 연결 소스 불변식 ───────────

    @Test fun chatBubbleUsesMarkdownMessageInsteadOfRawText() {
        val home = File("src/main/java/com/nexus/agent/ui/HomeScreen.kt").readText()
        assertTrue(home.contains("MarkdownMessage(t, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = ChatTypography.BODY_SP.sp, lineHeight = ChatTypography.LINE_HEIGHT_SP.sp)"))
        assertFalse(home.contains("Text(t, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = 14.sp, lineHeight = 21.5.sp"))
        // SelectionContainer 안에서 그려 텍스트 복사를 유지한다
        assertTrue(home.contains("MarkdownMessage("))
        val mdIndex = home.indexOf("MarkdownMessage(t, color")
        val selIndex = home.lastIndexOf("SelectionContainer {", mdIndex)
        assertTrue("MarkdownMessage 는 SelectionContainer 안에 있어야 한다", selIndex >= 0 && mdIndex > selIndex)

        val md = File("src/main/java/com/nexus/agent/ui/MarkdownText.kt").readText()
        assertTrue(md.contains("fun MarkdownMessage("))
        assertTrue(md.contains("val blocks = remember(text) { parseMarkdownBlocks(text) }"))
        assertTrue(md.contains("HorizontalDivider("))
        assertTrue(md.contains("RoundedCornerShape(10.dp)"))
        assertTrue(md.contains("FontFamily.Monospace"))
        assertTrue(md.contains("FontStyle.Italic"))
        assertTrue(md.contains("MdInlineStyle.CITATION"))
        assertTrue(md.contains("MdAlign.RIGHT"))
    }

    @Test fun versionBumpedTo130() {
        // 1.0.31 에서 현재 버전은 31 로 올라갔다 — 이 테스트는 1.0.30 이력이 README 에 남아 있는지만 확인한다
        val readme = File("../README.md").let { if (it.exists()) it else File("README.md") }.readText()
        assertTrue(readme.contains("## NOX 1.0.30"))
        val props = File("../version.properties").let { if (it.exists()) it else File("version.properties") }.readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 30 이상이어야 한다", code >= 30)
    }
}
