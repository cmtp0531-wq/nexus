package com.nexus.agent

import com.nexus.agent.agent.ArtifactProbe
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.CodePatch
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.FastPath
import com.nexus.agent.agent.ImageChat
import com.nexus.agent.agent.ResearchFlow
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.Scholar
import com.nexus.agent.agent.VideoChat
import com.nexus.agent.agent.WebSource
import com.nexus.agent.agent.WorkStopPolicy
import com.nexus.agent.ai.ErrType
import com.nexus.agent.ai.ImagePromptHelper
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.LlmException
import com.nexus.agent.ai.LocalLlmClient
import com.nexus.agent.ai.LocalPrompt
import com.nexus.agent.ai.LongAnswer
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.StreamRace
import com.nexus.agent.ai.StreamRaceTiming
import com.nexus.agent.ai.ThinkFilter
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NOX 1.0.52 — 소스 글자가 아니라 실제 동작을 확인한다 */
class Version152Test {

    private fun timing(hedge: Long = 60, first: Long = 2_000, stall: Long = 2_000) =
        StreamRaceTiming(hedgeMs = hedge, nextHedgeMs = 60, maxParallel = 3, firstTokenTimeoutMs = first, totalMs = 5_000, stallMs = stall)

    // ── 스트리밍 경주 ──

    @Test fun failedModelFallsThroughToNextWithoutLeakingText() = runBlocking {
        val shown = StringBuilder(); val fails = mutableListOf<String>()
        val r = StreamRace.run(listOf("dead", "ok"), timing(hedge = 3_000), onFail = { i, _ -> fails += i }, onDelta = { shown.append(it) }) { item, emit ->
            if (item == "dead") throw LlmException(ErrType.NOT_FOUND, "404", 404)
            emit("안녕"); emit("하세요"); "안녕하세요"
        }
        assertEquals("ok", r!!.item); assertEquals("안녕하세요", r.text); assertEquals("안녕하세요", shown.toString())
        assertEquals(listOf("dead"), fails)
    }

    @Test fun slowModelIsHedgedAndFasterOneWins() = runBlocking {
        val shown = StringBuilder(); val fails = mutableListOf<String>()
        val t0 = System.nanoTime()
        val r = StreamRace.run(listOf("slow", "fast"), timing(), onFail = { i, _ -> fails += i }, onDelta = { shown.append(it) }) { item, emit ->
            if (item == "slow") { delay(1_800); emit("늦음"); "늦음" } else { emit("빠름"); "빠름" }
        }
        assertEquals("fast", r!!.item); assertEquals("빠름", shown.toString())
        assertTrue("경주에서 진 모델은 실패가 아니다", fails.isEmpty())
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_200)
    }

    @Test fun midwayBreakKeepsLongPartialAndRestartsShortOne() = runBlocking {
        val long = "가".repeat(200)
        val kept = StreamRace.run(listOf("a", "b"), timing(hedge = 3_000), onDelta = {}) { _, emit -> emit(long); throw LlmException(ErrType.NETWORK, "끊김") }
        assertTrue(kept!!.partial); assertEquals(long, kept.text)
        var restarts = 0
        val r = StreamRace.run(listOf("a", "b"), timing(hedge = 3_000), onRestart = { restarts++ }, onDelta = {}) { item, emit ->
            if (item == "a") { emit("짧"); throw LlmException(ErrType.NETWORK, "끊김") }
            emit("완성"); "완성"
        }
        assertEquals("b", r!!.item); assertEquals(1, restarts)
    }

    @Test fun allFailedReturnsNullAndSilentModelTimesOut() = runBlocking {
        assertNull(StreamRace.run(listOf("a", "b"), timing(), onDelta = {}) { _, _ -> throw LlmException(ErrType.SERVER, "500") })
        assertNull(StreamRace.run(listOf("a"), timing(first = 150), onDelta = {}) { _, _ -> delay(5_000); "x" })
    }

    @Test fun longAnswerJoinsWithoutDuplicateOrExtraFence() {
        val kept = LongAnswer.keep("```html\n<div>\n  <p>하나</p>\n  <p>둘")
        assertEquals("```html\n<div>\n  <p>하나</p>\n", kept)
        assertEquals("```html\n<div>\n  <p>하나</p>\n  <p>둘</p>\n</div>\n```", LongAnswer.join(kept, "```html\n  <p>둘</p>\n</div>\n```"))
        assertEquals("1번 문장입니다. 2번 문장입니다. 끝", LongAnswer.join("1번 문장입니다. 2번 문장입니다.", "2번 문장입니다. 끝".let { "1번 문장입니다. $it" }))
    }

    @Test fun thinkBlockIsHiddenEvenWhenSplit() {
        val f = ThinkFilter()
        assertEquals("답", listOf("<thi", "nk>속생각", "</thi", "nk>", "답").joinToString("") { f.feed(it) }.trim())
        assertEquals("a < b", ThinkFilter().feed("a < b"))
    }

    // ── 모델 목록 ──

    @Test fun deadModelIdsAreGoneAndSavedChainIsRepaired() {
        val ids = Providers.presets.flatMap { p -> p.defaultModels.map { p.id to it.id } }
        assertTrue(ids.none { (p, m) -> Providers.isRetired(p, m) })
        assertTrue(ids.none { it.second.startsWith("~") || it.second == "gemini-4-hydrogen" || it.second == "gemini-3.8-flash" })
        val fixed = Providers.sanitizeChain(listOf(ChainItem("openrouter", "~z-ai/glm-latest:free", false), ChainItem("gemini", "gemini-4-hydrogen", true)))
        assertTrue(fixed.isNotEmpty()); assertTrue(fixed.none { Providers.isRetired(it.providerId, it.modelId) })
    }

    // ── 의도 분류와 빠른 화면 명령 ──

    @Test fun gateSeparatesTalkFromTabletControl() {
        for (t in listOf("오늘 기분이 별로야", "광합성이 뭐야?", "영어로 번역해줘", "저녁 메뉴 추천해줘", "이 문장 요약해줘")) assertEquals(t, IntentGate.Gate.CHAT, IntentGate.decide(t))
        for (t in listOf("유튜브 열어줘", "볼륨 좀 올려", "로그인 버튼 눌러줘", "카톡 열어서 엄마한테 메시지 보내줘", "아래로 스크롤 해줘")) assertEquals(t, IntentGate.Gate.DEVICE, IntentGate.decide(t))
        assertEquals('D', IntentGate.parseLetter(" d.")); assertNull(IntentGate.parseLetter("Sure, the letter is D"))
        assertTrue(IntentGate.wantsResearch("수면과 학습의 관계 논문 조사해줘")); assertFalse(IntentGate.wantsResearch("사과와 배 비교해줘"))
    }

    @Test fun screenCommandsSkipAi() {
        assertTrue(FastPath.match("확인 버튼 눌러줘") is FastPath.Cmd.Tap)
        assertTrue(FastPath.match("아래로 스크롤해줘") is FastPath.Cmd.Scroll)
        assertTrue(FastPath.match("뒤로 가줘") is FastPath.Cmd.Key)
        assertNull(FastPath.match("엄마한테 문자 보내줘"))
        assertEquals(1, FastPath.pickLabel(listOf("확인하지 않기", "확인", "취소"), "확인"))
        assertEquals(-1, FastPath.pickLabel(listOf("취소"), "확인"))
    }

    // ── 코딩 ──

    @Test fun patchChangesOnlyTargetAndRefusesUnknownText() {
        val code = "let a = 1;\nlet b = 2;\n"
        val good = CodePatch.apply(code, CodePatch.parse("<<<<<<< SEARCH\nlet b = 2;\n=======\nlet b = 3;\n>>>>>>> REPLACE"))
        assertTrue(good.ok); assertEquals("let a = 1;\nlet b = 3;\n", good.code)
        assertFalse(CodePatch.apply(code, CodePatch.parse("<<<<<<< SEARCH\nlet z = 9;\n=======\nx\n>>>>>>> REPLACE")).ok)
    }

    @Test fun codingPicksWholeDocumentAndKnowsEditFromNew() {
        val html = "<!DOCTYPE html><html><body>${"<p>x</p>".repeat(20)}</body></html>"
        assertTrue(CodingFlow.extractCode("설치:\n```bash\nnpm i\n```\n```html\n$html\n```").code.contains("<!DOCTYPE html>"))
        assertTrue(CodingFlow.wantsEdit("버튼 색을 파란색으로 바꿔줘", html)); assertFalse(CodingFlow.wantsEdit("테트리스 게임 새로 만들어줘", html))
        assertTrue(ArtifactProbe.isCodeError("Uncaught TypeError: x is not a function")); assertFalse(ArtifactProbe.isCodeError("Failed to load resource: net::ERR_INTERNET_DISCONNECTED"))
    }

    // ── 자료조사 ──

    @Test fun scholarParsesThreeDatabases() {
        val cr = Scholar.parseCrossref("""{"message":{"items":[{"title":["Sleep and Memory"],"author":[{"given":"A","family":"Kim"}],"issued":{"date-parts":[[2020]]},"container-title":["Nature"],"DOI":"10.1/AB","abstract":"<jats:p>Sleep helps memory.</jats:p>","is-referenced-by-count":5},{"title":["no doi"]}]}}""")
        assertEquals(1, cr.size); assertEquals("https://doi.org/10.1/ab", cr[0].url); assertEquals("Sleep helps memory.", cr[0].abstract)
        assertEquals("A Kim (2020). Sleep and Memory. Nature. https://doi.org/10.1/ab", cr[0].reference())
        val oa = Scholar.parseOpenAlex("""{"results":[{"display_name":"Sleep and memory","publication_year":2020,"doi":"https://doi.org/10.1/AB","authorships":[{"author":{"display_name":"A Kim"}}],"primary_location":null,"abstract_inverted_index":{"memory":[2],"Sleep":[0],"helps":[1]},"cited_by_count":7},{"display_name":"bad","is_retracted":true}]}""")
        assertEquals(1, oa.size); assertEquals("Sleep helps memory", oa[0].abstract)
        val ax = Scholar.parseArxiv("<feed><title>q</title><entry><id>http://arxiv.org/abs/1</id><published>2021-01-01</published><title>Deep\n Sleep</title><summary>s</summary><author><name>B Lee</name></author></entry></feed>")
        assertEquals("Deep Sleep", ax[0].title); assertEquals(2021, ax[0].year)
        val merged = Scholar.merge(cr + oa + ax, listOf("sleep memory consolidation"), 5)
        assertEquals("같은 논문은 하나로, 무관한 논문은 제외", 1, merged.size)
    }

    @Test fun citationsAndReferencesComeOnlyFromRealSources() {
        val src = listOf(WebSource(1, "통계청", "https://kostat.go.kr/a", ""), WebSource(2, "논문", "https://doi.org/10.1/ab", ""), WebSource(3, "안 쓴 글", "https://x.tistory.com", ""))
        val fixed = ResearchFlow.fixCitations("가 [1]. 나 [9]. 다 [2, 7]. [링크](https://a.b) 배열 [1](u)", 3)
        assertEquals("가 [1]. 나 . 다 [2]. [링크](https://a.b) 배열 [1](u)", fixed)
        val out = ResearchFlow.withReferences("본문 [1] [2]\n\n## 참고문헌\n- 지어낸 논문 [3]\n\n[mood:happy]", src, mapOf("https://doi.org/10.1/ab" to "A (2020). T"), "2026-01-01")
        assertFalse(out.contains("지어낸")); assertTrue(out.contains("- [2] A (2020). T")); assertFalse(out.contains("안 쓴 글"))
        assertTrue(out.indexOf("## 참고문헌") < out.indexOf("[mood:happy]"))
        assertFalse(ResearchFlow.readable("읽기 실패: HTTP 403 (https://a)")); assertTrue(ResearchFlow.readable("제목: t\n주소: u\n\n" + "본문입니다. ".repeat(30)))
        assertEquals(3, ResearchFlow.trust("https://www.kostat.go.kr/x")); assertEquals(3, ResearchFlow.trust("https://snu.ac.kr")); assertEquals(0, ResearchFlow.trust("https://a.tistory.com/1"))
        assertEquals(1, ResearchFlow.trust("https://notnature.com"))
        assertTrue(ResearchFlow.parseCheck("PASS").isEmpty()); assertEquals(1, ResearchFlow.parseCheck("문제:\n1. 30%라고 했으나 → 13%로").size)
        assertEquals(listOf("수면 효과"), ResearchFlow.parsePlan("{\"web\":[\"수면 효과\"],\"papers\":[]}", "x").web)
        assertTrue(ResearchFlow.parsePlan("고장", "수면과 기억 조사해줘").web.first().contains("수면"))
    }

    // ── 이미지·영상 ──

    @Test fun imageFollowUpKeepsOriginalSubjectAndNewSubjectStartsFresh() {
        assertFalse(ImageChat.isEditFollowUp("수채화 스타일로 고양이 그려줘")); assertTrue(ImageChat.isEditFollowUp("수채화 스타일로 바꿔줘"))
        assertTrue(ImageChat.isEditFollowUp("수채화 느낌으로 다시 그려줘"))
        assertTrue(VideoChat.isEditFollowUp("더 길게 만들어줘")); assertFalse(VideoChat.isEditFollowUp("빠르게 달리는 치타 영상 만들어줘"))
        val asks = listOf("다른 얘기", "블래키 그려줘", "모자 씌워줘", "배경을 밤으로 바꿔줘").map { ChatItem(Role.USER, it) }
        assertEquals("블래키 그려줘 → 모자 씌워줘 → 배경을 밤으로 바꿔줘", ImageChat.requestChain(asks, ImageChat::isEditFollowUp))
        val edit = ImagePromptHelper.editInstruction("[이전 이미지] 고양이\n[수정 지시] 모자 씌워줘")
        assertTrue(edit.contains("모자 씌워줘")); assertFalse(edit.contains("고양이"))
        assertNotNull("그림 속 한글 글자는 허용", ImagePromptHelper.usableTranslation("a sign that says \"환영합니다\" on a door"))
    }

    // ── 음성 ──

    @Test fun speechKeepsSentencesAndDropsOnlyCodeAndMarks() {
        val s = VoiceTuning.stripForSpeech("**중요한** 내용입니다 [1][2, 3].\n* 첫째 항목입니다\n매출 = 3억 원으로 늘었습니다\nconst a = 1;\n값은 3~5개입니다\nwww.naver.com 참고")
        listOf("중요한", "첫째 항목입니다", "매출", "3에서 5개", "참고").forEach { assertTrue("$it: $s", s.contains(it)) }
        listOf("[1]", "const", "naver", "[2").forEach { assertFalse("$it: $s", s.contains(it)) }
        assertFalse(VoiceTuning.stripForSpeech("만들었어요.\n```html\n<div>코드").contains("코드"))
        assertFalse(VoiceTuning.stripForSpeech("본문\n\n## 참고문헌\n- [1] 어떤 논문").contains("논문"))
        assertEquals(1, VoiceTuning.splitForTts("가".repeat(1500)).size)
    }

    // ── 로컬 AI · 재전송 ──

    @Test fun localPromptAlwaysFitsModelLimit() {
        val qwen = "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        assertEquals(1280, LocalPrompt.limits(qwen).total); assertEquals(640, LocalPrompt.limits(qwen, safe = true).total)
        assertEquals(1024, LocalPrompt.limits("my.task").total)
        for (name in listOf(qwen, "my.task", "gemma-4-E2B-it.litertlm")) for (safe in listOf(false, true)) {
            val l = LocalPrompt.limits(name, safe)
            val (sys, user) = LocalPrompt.fit("지침".repeat(4000), "옛날 대화 ".repeat(3000) + "마지막 질문", l.input)
            assertTrue(LocalPrompt.estimateTokens(sys) + LocalPrompt.estimateTokens(user) + l.output <= l.total)
            assertTrue(sys.startsWith("지침")); assertTrue(user.endsWith("마지막 질문"))
        }
        assertEquals("짧은 지침" to "안녕", LocalPrompt.fit("짧은 지침", "안녕", 800))
    }

    @Test fun localEngineIsPickedByFormatAndBadFilesAreRefused() {
        assertTrue(LocalPrompt.usesLiteRt("gemma-4-E2B-it.litertlm")); assertFalse(LocalPrompt.usesLiteRt("a.task"))
        assertNull(LocalPrompt.headProblem("LITERTLM12345678".toByteArray(), "a.litertlm"))
        assertNotNull(LocalPrompt.headProblem("PK345678".toByteArray(), "a.litertlm"))
        assertNotNull(LocalPrompt.headProblem("<!doctype html>".toByteArray(), "a.task"))
        assertTrue(LocalLlmClient.notEnoughMemory(4_000, 1_000)); assertFalse(LocalLlmClient.notEnoughMemory(4_000, 3_000))
    }

    @Test fun localEngineRunsOutsideTheAppProcess() {
        val root = listOf(File("."), File("app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val manifest = File(root, "src/main/AndroidManifest.xml").readText()
        assertTrue(Regex("LocalAiService\"[^/]*android:process=\":localai\"").containsMatchIn(manifest))
        val client = File(root, "src/main/java/com/nexus/agent/ai/LocalLlmClient.kt").readText()
        assertFalse("앱 프로세스에서 엔진을 직접 열면 엔진과 함께 앱이 꺼진다", client.contains("import com.google.mediapipe") || client.contains("import com.google.ai.edge"))
    }

    @Test fun workCountNeverGoesNegativeAndVersionIs153() {
        assertEquals(0, WorkStopPolicy.release(0)); assertEquals(1, WorkStopPolicy.release(2))
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        assertTrue(File(root, "version.properties").readText().contains("versionCode=104"))
        assertTrue(File(root, "README.md").readText().contains("## NOX 1.0.53"))
    }
}
