package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.DiscordApi
import com.nexus.agent.agent.GitHubEditApi
import com.nexus.agent.agent.GmailApi
import com.nexus.agent.agent.GeneratedFileAttachment
import com.nexus.agent.agent.NotionApi
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.SlackApi
import com.nexus.agent.agent.WebViewFetcher
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.agent.WebSource
import com.nexus.agent.agent.WebTools
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.NanoBananaApi
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.GemCodec
import com.nexus.agent.data.GemContext
import com.nexus.agent.data.GemKnowledge
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.GemPolicy
import com.nexus.agent.data.GemPresets
import com.nexus.agent.data.PluginCategory
import com.nexus.agent.data.PluginConnection
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.PluginRouter
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.ui.AttachmentReader
import com.nexus.agent.voice.TypecastTuning
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.25 — 나노바나나(Google Gemini) 이미지 생성 · 제미나이 Gem 스타일 에이전트(역할·성격·참고자료·개별 권한) ·
 * 심층 리서치 프롬프트 · 채팅 파일 다운로드 카드 메타데이터 테스트.
 */
class Version125Test {

    // ─────────── 1. 나노바나나 (Google Gemini 이미지) ───────────

    @Test fun nanoBananaEndpointUsesGeminiGenerateContentWithKeyQuery() {
        val url = NanoBananaApi.endpoint("gemini-2.5-flash-image", "AIzaTESTkey")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent?key=AIzaTESTkey",
            url,
        )
        // 모르는/빈 모델은 기본 나노바나나 모델로
        assertTrue(NanoBananaApi.endpoint("unknown-model", "k").contains("/models/${NanoBananaApi.DEFAULT_MODEL}:generateContent?key=k"))
        assertTrue(NanoBananaApi.endpoint("", "k").contains("/models/gemini-2.5-flash-image:generateContent"))
        assertEquals("key_gemini", NanoBananaApi.KEY_NAME)
        assertTrue(NanoBananaApi.MISSING_KEY_MESSAGE.contains("Gemini API 키가 필요해요"))
    }

    @Test fun nanoBananaRequestJsonMatchesGeminiImageApi() {
        val body = JSONObject(NanoBananaApi.requestJson("고양이 우주복", "16:9"))
        val contents = body.getJSONArray("contents")
        assertEquals(1, contents.length())
        val c0 = contents.getJSONObject(0)
        assertEquals("user", c0.getString("role"))
        val parts = c0.getJSONArray("parts")
        assertEquals("고양이 우주복", parts.getJSONObject(0).getString("text"))
        val gen = body.getJSONObject("generationConfig")
        val mods = gen.getJSONArray("responseModalities")
        assertEquals(2, mods.length())
        assertEquals("TEXT", mods.getString(0))
        assertEquals("IMAGE", mods.getString(1))
        assertEquals("16:9", gen.getJSONObject("imageConfig").getString("aspectRatio"))

        // 참고 이미지(data URI)는 inlineData 로 들어가고, 지원하지 않는 비율은 1:1 로 다듬는다
        val withRef = JSONObject(
            NanoBananaApi.requestJson("네온으로 바꿔", "21:9", refImages = listOf("data:image/jpeg;base64,QUJD"))
        )
        val p2 = withRef.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(2, p2.length())
        val inline = p2.getJSONObject(1).getJSONObject("inlineData")
        assertEquals("image/jpeg", inline.getString("mimeType"))
        assertEquals("QUJD", inline.getString("data"))
        assertEquals("1:1", withRef.getJSONObject("generationConfig").getJSONObject("imageConfig").getString("aspectRatio"))
    }

    @Test fun nanoBananaModelsAndAspectRatios() {
        val ids = NanoBananaApi.MODELS.map { it.id }
        assertEquals("gemini-2.5-flash-image", NanoBananaApi.DEFAULT_MODEL)
        assertTrue(ids.containsAll(listOf(
            "gemini-2.5-flash-image", "gemini-3.1-flash-image", "gemini-3-pro-image", "gemini-3.1-flash-lite-image",
        )))
        assertEquals(listOf("1:1", "3:4", "4:3", "9:16", "16:9"), NanoBananaApi.ASPECT_RATIOS)
        assertEquals("1:1", NanoBananaApi.validRatio("21:9"))
        assertEquals("9:16", NanoBananaApi.validRatio("9:16"))
        assertEquals("gemini-2.5-flash-image", NanoBananaApi.validModel(null))
        assertEquals("gemini-3-pro-image", NanoBananaApi.validModel("gemini-3-pro-image"))
    }

    @Test fun nanoBananaParsesInlineDataImageAndText() {
        val raw = """
            {"candidates":[{"content":{"role":"model","parts":[
              {"text":"여기 이미지예요"},
              {"inlineData":{"mimeType":"image/png","data":"iVBORw0KGgo="}}
            ]},"finishReason":"STOP"}]}
        """.trimIndent()
        val res = NanoBananaApi.parseResponse(raw)
        assertEquals("iVBORw0KGgo=", res.imageB64)
        assertEquals("image/png", res.mime)
        assertEquals("여기 이미지예요", res.text)

        // inline_data(snake_case) · jpeg 도 읽는다
        val snake = NanoBananaApi.parseResponse("""{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/jpeg","data":"QUJD"}}]}}]}""")
        assertEquals("QUJD", snake.imageB64)
        assertEquals("image/jpeg", snake.mime)
        assertTrue(NanoBananaApi.parseResponse("{}").imageB64.isEmpty())
        assertTrue(NanoBananaApi.parseResponse("not json").imageB64.isEmpty())
    }

    @Test fun nanoBananaFallsBackToDefaultModelOnlyWhenUnsupported() {
        // 구형/미지원 모델 오류 → 기본 gemini-2.5-flash-image 로 자동 폴백
        assertEquals(NanoBananaApi.DEFAULT_MODEL, NanoBananaApi.fallbackModelFor("gemini-3-pro-image", 404, """{"error":{"message":"models/gemini-3-pro-image is not found"}}"""))
        assertEquals(NanoBananaApi.DEFAULT_MODEL, NanoBananaApi.fallbackModelFor("gemini-3.1-flash-lite-image", 400, """{"error":{"message":"model is not supported for generateContent"}}"""))
        // 이미 기본 모델이면 더 내려갈 곳이 없다
        assertNull(NanoBananaApi.fallbackModelFor(NanoBananaApi.DEFAULT_MODEL, 404, "not found"))
        // 인증·한도·무관한 400 은 폴백하지 않는다
        assertNull(NanoBananaApi.fallbackModelFor("gemini-3-pro-image", 401, """{"error":{"message":"API key not valid"}}"""))
        assertNull(NanoBananaApi.fallbackModelFor("gemini-3-pro-image", 429, "rate limit"))
        assertNull(NanoBananaApi.fallbackModelFor("gemini-3-pro-image", 400, """{"error":{"message":"invalid aspect ratio"}}"""))

        assertTrue(NanoBananaApi.errorMessage(401, """{"error":{"message":"API key not valid"}}""").contains("Gemini API 키"))
        assertTrue(NanoBananaApi.errorMessage(429, "quota").contains("한도"))
        assertTrue(NanoBananaApi.errorMessage(404, "").contains("찾을 수 없"))
        assertTrue(NanoBananaApi.errorMessage(503, "down").contains("서버 오류"))
    }

    // ─────────── 2. 제미나이 Gem 스타일 에이전트 ───────────

    @Test fun gemPresetsProvideBuiltInAgentsWithIndividualPermissions() {
        val presets = GemPresets.defaults(1000L)
        // 1.0.75 — 기본 4종 + 특화 프리셋 4종(코딩 아키텍트·심층 리서처·수학 튜터·프로 작가)
        assertEquals(8, presets.size)
        val names = presets.map { it.name }
        assertTrue(names.containsAll(listOf("글쓰기 도우미", "코딩 파트너", "학습 코치", "비서", "코딩 아키텍트", "심층 리서처", "수학 튜터", "프로 작가")))
        assertEquals(8, presets.map { it.id }.distinct().size)
        val researcher = presets.first { it.id == GemPresets.RESEARCHER }
        assertTrue(researcher.permissions.webSearch)
        assertFalse(researcher.permissions.deviceControl)
        assertFalse(researcher.permissions.schedule)
        assertFalse(researcher.permissions.remoteControl)
        assertFalse(researcher.permissions.mediaGen)
        assertTrue(researcher.permissions.fileCreate)
        assertTrue(researcher.description.isNotBlank())
        assertTrue(researcher.instructions.isNotBlank())
        // 권한 조합이 에이전트마다 다르다
        assertTrue(presets.map { it.permissions }.distinct().size >= 3)
    }

    @Test fun gemCodecRoundTripsKnowledgeAndPermissions() {
        val gem = AgentGem(
            id = "gem_1", name = "과학 조사 도우미", description = "과학 자료를 조사해 정리해요",
            instructions = "중학생 눈높이로 설명하고 출처를 붙인다",
            knowledgeItems = listOf(
                GemKnowledge("k1", "시험 범위", "운동 제1법칙 · 관성", "직접 입력", 10L),
                GemKnowledge("k2", "단원 정리.txt", "힘이 작용하지 않으면 속도가 변하지 않는다", "단원 정리.txt", 20L),
            ),
            permissions = GemPermissions(webSearch = true, deviceControl = false, fileCreate = false, schedule = false, remoteControl = false, mediaGen = true),
            updatedAt = 1234L,
        )
        val encoded = GemCodec.encode(listOf(gem))
        val decoded = GemCodec.decode(encoded)
        assertEquals(1, decoded.size)
        val d = decoded[0]
        assertEquals("gem_1", d.id)
        assertEquals("과학 조사 도우미", d.name)
        assertEquals("과학 자료를 조사해 정리해요", d.description)
        assertEquals(gem.instructions, d.instructions)
        assertEquals(2, d.knowledgeItems.size)
        assertEquals("단원 정리.txt", d.knowledgeItems[1].source)
        assertTrue(d.permissions.webSearch)
        assertFalse(d.permissions.deviceControl)
        assertFalse(d.permissions.schedule)
        assertTrue(d.permissions.mediaGen)
        assertEquals(1234L, d.updatedAt)
        assertTrue(GemCodec.decode("garbage").isEmpty())

        // 켜진 권한 배지 라벨
        val labels = d.permissions.enabledLabels()
        assertTrue(labels.contains("웹 검색"))
        assertTrue(labels.contains("이미지·동영상"))
        assertFalse(labels.contains("화면 조작"))
        assertTrue(d.permissions.with("deviceControl", true).deviceControl)
    }

    @Test fun gemContextInjectsDescriptionInstructionsAndKnowledge() {
        val gem = AgentGem(
            id = "g", name = "시험 튜터", description = "기말고사 대비를 도와요",
            instructions = "힌트부터 주고 정답은 나중에 말한다",
            knowledgeItems = listOf(GemKnowledge("k", "2단원 요약", "DNA 와 유전 법칙", "직접 입력", 1L)),
            permissions = GemPermissions(webSearch = true, deviceControl = false, fileCreate = true, schedule = false, remoteControl = false, mediaGen = false),
        )
        val block = GemContext.promptBlock(gem)
        assertTrue(block.contains("시험 튜터"))
        assertTrue(block.contains("기말고사 대비를 도와요"))
        assertTrue(block.contains("힌트부터 주고 정답은 나중에 말한다"))
        assertTrue(block.contains("2단원 요약"))
        assertTrue(block.contains("DNA 와 유전 법칙"))
        assertTrue(block.contains("꺼진 권한"))
        assertTrue(block.contains("화면 조작"))
    }

    @Test fun gemPolicyBlocksActionsForDisabledPermissions() {
        val researcher = GemPresets.defaults().first { it.id == GemPresets.RESEARCHER }
        // 권한 꺼진 기능은 실행 단계에서 차단
        val clickBlocked = GemPolicy.blockedReason(researcher, "click")
        assertNotNull(clickBlocked)
        assertTrue(clickBlocked!!.contains("화면 조작"))
        assertNotNull(GemPolicy.blockedReason(researcher, "open_app"))
        assertNotNull(GemPolicy.blockedReason(researcher, "create_schedule"))
        assertNotNull(GemPolicy.blockedReason(researcher, "set_alarm"))
        assertNotNull(GemPolicy.blockedReason(researcher, "generate_image"))
        assertNotNull(GemPolicy.blockedReason(researcher, "make_video"))
        // 켜진 권한은 통과
        assertNull(GemPolicy.blockedReason(researcher, "search_web"))
        assertNull(GemPolicy.blockedReason(researcher, "fetch_page"))
        assertNull(GemPolicy.blockedReason(researcher, "save_docx"))
        assertNull(GemPolicy.blockedReason(researcher, "done"))
        // 에이전트가 없으면(기본 NOX) 제한 없음
        assertNull(GemPolicy.blockedReason(null, "click"))
        assertTrue(GemPolicy.allowsWebSearch(researcher))
        assertFalse(GemPolicy.allowsDeviceControl(researcher))
        assertFalse(GemPolicy.allowsRemote(researcher))
        assertFalse(GemPolicy.allowsMedia(researcher))

        // 켜진 권한에 맞는 플러그인만 안내
        val defs = PluginRegistry.all
        val shown = GemPolicy.filterPlugins(researcher, defs).map { it.id }
        assertTrue(shown.contains("web_search"))
        assertTrue(shown.contains("docx"))
        assertFalse(shown.contains("agnes_media"))
        assertFalse(shown.contains("calendar"))
        assertFalse(shown.contains("alarm"))
        assertEquals(defs.size, GemPolicy.filterPlugins(null, defs).size)
    }

    @Test fun promptRestrictSystemRemovesDisabledToolsAndRules() {
        val researcher = GemPresets.defaults().first { it.id == GemPresets.RESEARCHER }
        val restricted = Prompt.restrictSystem(Prompt.SYSTEM, researcher.permissions)
        // 웹 검색·파일 생성은 남고, 화면 조작·예약·미디어 생성 도구는 빠진다
        assertTrue(restricted.contains("search_web{"))
        assertTrue(restricted.contains("fetch_page{"))
        assertTrue(restricted.contains("save_docx{"))
        assertFalse("화면 조작 click 도구는 빠진다(web_click 은 웹 도구라 허용)", Regex("(?<!web_)click\\{").containsMatchIn(restricted))
        assertFalse(restricted.contains("tap{"))
        assertFalse(restricted.contains("open_app{"))
        assertFalse(restricted.contains("create_schedule"))
        assertFalse(restricted.contains("list_schedules"))
        assertFalse(restricted.contains("generate_image{"))
        assertFalse(restricted.contains("make_video{"))
        // 화면을 직접 조작할 수 있다는 소개 문구도 빠진다
        assertFalse(restricted.contains("절대 'AI라서 화면을 조작할 수 없다'"))
        assertTrue(restricted.contains("화면 조작 권한이 꺼져 있어"))
        // 권한이 모두 켜져 있으면 원본 그대로
        assertEquals(Prompt.SYSTEM, Prompt.restrictSystem(Prompt.SYSTEM, GemPermissions.ALL_ON))

        // systemWith(gem) 은 역할·지침·참고 자료를 주입하고 꺼진 권한 도구를 뺀다
        val gem = researcher.copy(
            description = "심층 조사 전문 에이전트",
            instructions = "항상 출처 번호를 붙여 길게 보고한다",
            knowledgeItems = listOf(GemKnowledge("k", "조사 원칙", "1차 자료를 우선한다", "직접 입력", 1L)),
        )
        val sys = Prompt.systemWith("말수 적은 츤데레", "NOX", gem)
        assertTrue(sys.contains("심층 조사 전문 에이전트"))
        assertTrue(sys.contains("항상 출처 번호를 붙여 길게 보고한다"))
        assertTrue(sys.contains("1차 자료를 우선한다"))
        assertTrue(sys.contains("글쓰기 도우미"))
        assertTrue(sys.contains("# 말투·성격"))
        assertTrue(sys.contains("JSON 출력 형식"))
        assertFalse(Regex("(?<!web_)click\\{").containsMatchIn(sys))
        // 에이전트가 없으면 기존과 같이 전체 도구가 남는다
        assertTrue(Prompt.systemWith("", "NOX", null).contains("click{"))
    }

    // ─────────── 3. 심층 자료 조사 ───────────

    @Test fun webAnswerSearchSystemIsDeepResearchReportNotShortAnswer() {
        val sys = WebAnswer.searchSystem("NOX")
        // 단답 지시가 완전히 사라졌다
        assertFalse(sys.contains("4~8문장"))
        assertFalse(sys.contains("짧은 불릿"))
        // 구조화된 심층 리서치 지침
        assertTrue(sys.contains("리서치 보고서"))
        assertTrue(sys.contains("단답으로 끝내지 말고"))
        assertTrue(sys.contains("핵심 요약"))
        assertTrue(sys.contains("소제목별 상세 분석"))
        assertTrue(sys.contains("수치·일정·사례·비교"))
        assertTrue(sys.contains("한계·주의점·시사점"))
        assertTrue(sys.contains("[1], [2]"))
        assertTrue(sys.contains("[mood:COMPLETE]"))
    }

    @Test fun webAnswerSearchUserKeepsLongPageExcerpts() {
        assertEquals(5500, WebAnswer.PAGE_EXCERPT_CHARS)
        val sources = listOf(WebSource(1, "긴 문서", "https://example.com/long", "요약"))
        val body = "가".repeat(5400) + "MARKER_INSIDE" + "나".repeat(1000)
        val user = WebAnswer.searchUser("최신 AI 동향 조사", sources, listOf(sources[0] to body))
        assertTrue(user.contains("MARKER_INSIDE"))
        assertFalse(user.contains("나".repeat(900)))
        assertTrue(user.contains("심층 리서치 보고서"))
        assertTrue(user.contains("[1] 긴 문서"))
    }

    @Test fun promptSystemAndChatCarryDeepResearchRule() {
        assertTrue(Prompt.SYSTEM.contains("단답으로 끝내지 말고"))
        assertTrue(Prompt.SYSTEM.contains("한계·주의점·시사점"))
        assertTrue(Prompt.SYSTEM.contains("리서치 보고서"))
        val depth = Prompt.deepResearchInstruction()
        assertTrue(depth.contains("리서치 보고서"))
        assertTrue(depth.contains("단답으로 끝내지 말고"))
        assertTrue(depth.contains("[1], [2]"))
        // 조사·설명 응답이 잘리지 않게 출력 토큰 기본값이 8192 이상
        assertTrue(LlmRequest(system = "s", user = "u").maxTokens >= 8192)
    }

    @Test fun webToolsSecondaryQueryAndDefaults() {
        assertEquals("AI 뉴스", WebTools.secondaryQuery("AI 최신 뉴스 조사해서 정리해 줘"))
        assertEquals("아이폰 가격", WebTools.secondaryQuery("최신 아이폰 가격 비교해줘"))
        assertNull(WebTools.secondaryQuery("안녕"))
        assertNull(WebTools.secondaryQuery(""))
        assertNull(WebTools.secondaryQuery("날씨"))
    }

    // ─────────── 4. 채팅 파일 다운로드 카드 ───────────

    @Test fun generatedFileAttachmentMetadata() {
        val docx = GeneratedFileAttachment.create(
            "보고서.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            12_345L,
            "/tmp/nexus_outbox/보고서.docx",
        )
        assertEquals("보고서.docx", docx.name)
        assertEquals("docx", docx.ext)
        assertEquals("document", docx.kind)
        assertEquals("문서", docx.typeLabel())
        assertEquals("DOCX", docx.extLabel())
        assertEquals("12.1 KB", docx.sizeLabel())
        assertEquals("문서 · DOCX · 12.1 KB", docx.metaLine())

        val img = GeneratedFileAttachment.create("나노바나나_1.png", "image/png", 2048L, "/p/a.png")
        assertEquals("image", img.kind)
        assertEquals("이미지", img.typeLabel())
        assertEquals("2.0 KB", img.sizeLabel())

        val mp4 = GeneratedFileAttachment.create("clip.mp4", "video/mp4", 512L, "/p/clip.mp4")
        assertEquals("video", mp4.kind)
        assertEquals("동영상", mp4.typeLabel())
        assertEquals("512 B", mp4.sizeLabel())

        val txt = GeneratedFileAttachment.create("메모.txt", "", 100L, "/p/메모.txt")
        assertEquals("txt", txt.ext)
        assertEquals("document", txt.kind)
        assertTrue(txt.typeLabel().isNotBlank())
    }

    @Test fun chatSessionPersistsGemIdAndGeneratedFileCards() {
        val att = GeneratedFileAttachment.create("숙제.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 4321L, "/files/nexus_outbox/숙제.docx")
        val msg = ChatItem(Role.NEXUS, "문서를 만들었어요. 아래 다운로드 카드에서 받아요.", generatedFiles = listOf(att))
        val session = ChatSession(7L, "심층 리서처 대화", listOf(msg), 100L, 200L, gemId = "preset_researcher")
        val json = SessionCodec.encode(listOf(session))
        val decoded = SessionCodec.decode(json)
        assertEquals(1, decoded.size)
        assertEquals("preset_researcher", decoded[0].gemId)
        assertEquals(1, decoded[0].messages[0].generatedFiles.size)
        val f = decoded[0].messages[0].generatedFiles[0]
        assertEquals("숙제.docx", f.name)
        assertEquals("/files/nexus_outbox/숙제.docx", f.path)
        assertEquals("document", f.kind)
        assertEquals(4321L, f.sizeBytes)

        // 예전 대화(gemId·generatedFiles 없음)도 그대로 읽힌다
        val legacy = SessionCodec.decode("""[{"id":9,"title":"옛 대화","messages":[{"role":"USER","text":"안녕"}],"createdAt":1,"updatedAt":2}]""")
        assertEquals(1, legacy.size)
        assertNull(legacy[0].gemId)
        assertTrue(legacy[0].messages[0].generatedFiles.isEmpty())
    }

    // ─────────── 5. Typecast TTS ───────────

    @Test fun typecastRequestJsonMatchesApi() {
        val body = JSONObject(TypecastTuning.requestJson("tc_60e5426de8b95f1d3000d7b5", "안녕하세요 반가워요", "ssfm-v30", "happy", 1.2))
        assertEquals("tc_60e5426de8b95f1d3000d7b5", body.getString("voice_id"))
        assertEquals("안녕하세요 반가워요", body.getString("text"))
        assertEquals("ssfm-v30", body.getString("model"))
        val output = body.getJSONObject("output")
        assertEquals("mp3", output.getString("audio_format"))
        assertEquals(1.2, output.getDouble("audio_tempo"), 0.001)
        val prompt = body.getJSONObject("prompt")
        assertEquals("preset", prompt.getString("emotion_type"))
        assertEquals("happy", prompt.getString("emotion_preset"))

        // 알 수 없는 모델·감정·범위 밖 속도는 기본값으로 다듬는다
        val safe = JSONObject(TypecastTuning.requestJson("tc_x", "가".repeat(2500), "bad-model", "weird", 5.0))
        assertEquals(TypecastTuning.DEFAULT_MODEL, safe.getString("model"))
        assertEquals(TypecastTuning.DEFAULT_EMOTION, safe.getJSONObject("prompt").getString("emotion_preset"))
        assertEquals(2.0, safe.getJSONObject("output").getDouble("audio_tempo"), 0.001)
        assertEquals(2000, safe.getString("text").length)
        assertEquals("https://api.typecast.ai/v3/voices?model=ssfm-v30", TypecastTuning.voicesUrl("ssfm-v30"))
        assertEquals("https://api.typecast.ai/v1/text-to-speech", TypecastTuning.TTS_URL)
        assertEquals("typecast_api_key", TypecastTuning.KEY_NAME)
        assertEquals("ssfm-v31", TypecastTuning.effectiveModel("ssfm-v31"))
        assertEquals("ssfm-v30", TypecastTuning.effectiveModel(""))
        assertEquals("whisper", TypecastTuning.effectiveEmotion("whisper"))
        assertEquals("normal", TypecastTuning.effectiveEmotion("nope"))
    }

    @Test fun typecastVoicesParseKoreanEnglishAndMetadata() {
        val json = """[
          {"age":"young_adult","gender":"female","models":[{"version":"ssfm-v30","emotions":["normal","happy","sad","angry"]}],
           "voice_id":"tc_6045d56d5f9ae03ac175cf73","use_cases":["Game","Anime"],
           "voice_name":{"eng":"Valkyrie","kor":"발키리"},"voice_type":"original","preview_url":"https://static2.typecast.ai/data/actor/valkyrie.mp3"},
          {"age":"middle_age","gender":"male","models":[{"version":"ssfm-v30","emotions":["normal","whisper"]}],
           "voice_id":"tc_abc","voice_name":{"eng":"Daejin","kor":"대진"},"preview_url":null}
        ]""".trimIndent()
        val voices = TypecastTuning.parseVoices(json)
        assertEquals(2, voices.size)
        assertEquals("tc_6045d56d5f9ae03ac175cf73", voices[0].id)
        assertEquals("발키리", voices[0].korName)
        assertEquals("Valkyrie", voices[0].engName)
        assertEquals("발키리", voices[0].displayName)
        assertEquals("female", voices[0].gender)
        assertEquals("young_adult", voices[0].age)
        assertTrue(voices[0].emotions.contains("happy"))
        assertTrue(voices[0].metaLine().contains("발키리"))
        assertTrue(voices[0].metaLine().contains("여성"))
        assertTrue(voices[0].metaLine().contains("청년"))
        assertEquals("tc_abc", voices[1].id)
        assertEquals("대진", voices[1].displayName)
        // 객체로 감싼 응답과 잘못된 응답
        assertTrue(TypecastTuning.parseVoices("""{"voices":[{"voice_id":"tc_1","voice_name":"한국어"}]}""").single().korName.isNotEmpty())
        assertTrue(TypecastTuning.parseVoices("not json").isEmpty())
        assertTrue(TypecastTuning.parseVoices("[]").isEmpty())
    }

    // ─────────── 6. 외부 서비스 커넥터 100종 ───────────

    @Test fun pluginRegistryHasAtLeast100UniqueConnectorsInSixCategories() {
        val all = PluginRegistry.all
        assertTrue("all=${all.size}", all.size >= 100)
        assertTrue("connectors=${PluginRegistry.connectors.size}", PluginRegistry.connectors.size >= 100)
        assertEquals("중복 ID", all.size, all.map { it.id }.distinct().size)
        // 6개 카테고리가 모두 있고 골고루 100개 이상
        PluginCategory.values().forEach { cat ->
            val n = PluginRegistry.connectors.count { it.category == cat }
            assertTrue("${cat.label} 커넥터가 너무 적음: $n", n >= 10)
        }
        // 모든 커넥터에 공식 웹 주소가 있고, 연결 방식이 api_token 또는 app_web 이다
        assertTrue(PluginRegistry.connectors.all { it.url.startsWith("https://") })
        assertTrue(PluginRegistry.connectors.all { it.connection == PluginConnection.API_TOKEN || it.connection == PluginConnection.APP_WEB })
        assertTrue(PluginRegistry.connectors.any { it.connection == PluginConnection.API_TOKEN && it.keyName != null })
        assertTrue(PluginRegistry.connectors.any { it.connection == PluginConnection.APP_WEB && it.appPackage.isNotBlank() })
        // 내장 기능은 외부 커넥터 메인에서 빠져 있다
        assertTrue(PluginRegistry.builtins.none { PluginRegistry.connectors.any { c -> c.id == it.id } })
        assertTrue(PluginRegistry.byId("agnes_media")!!.group == com.nexus.agent.data.PluginGroup.BUILTIN)
        // 대표 커넥터 확인
        listOf("github", "gitlab", "vercel", "firebase", "canva", "figma", "notion", "google_docs", "google_sheets", "ms_word", "dropbox", "gmail", "outlook", "naver_mail", "kakao_talk", "slack", "discord", "zoom", "google_calendar", "instagram", "x", "trello", "asana", "todoist", "notion", "youtube", "spotify", "netflix", "tiktok", "quizlet", "duolingo", "naver_map", "kakao_map", "tmap", "coupang", "naver", "baemin", "yogiyo", "danggeun", "musinsa", "oliveyoung", "toss", "kakao_pay", "korail", "yanolja")
            .forEach { id -> assertNotNull("$id 커넥터 없음", PluginRegistry.byId(id)) }
        // 연결 방식 필드
        assertEquals(PluginConnection.API_TOKEN, PluginRegistry.byId("notion")!!.connection)
        assertEquals("key_notion", PluginRegistry.byId("notion")!!.keyName)
        assertEquals(PluginConnection.APP_WEB, PluginRegistry.byId("canva")!!.connection)
        assertEquals("com.canva.editor", PluginRegistry.byId("canva")!!.appPackage)
        assertEquals(PluginConnection.APP_WEB, PluginRegistry.byId("baemin")!!.connection)
        assertEquals("https://www.coupang.com", PluginRegistry.byId("coupang")!!.url)
        // 이름으로 서비스 찾기 (open_service)
        assertEquals("coupang", PluginRegistry.findConnector("쿠팡")!!.id)
        assertEquals("baemin", PluginRegistry.findConnector("배달의민족")!!.id)
        assertEquals("notion", PluginRegistry.findConnector("노션")!!.id)
        assertNull(PluginRegistry.findConnector("없는서비스"))
    }

    @Test fun connectorRoutingAndPromptKnowTools() {
        assertTrue(PluginRouter.route("노션에 회의록 추가해줘").contains("notion"))
        assertTrue(PluginRouter.route("캔바 열어서 포스터 편집해줘").contains("canva"))
        assertTrue(PluginRouter.route("슬랙에 메시지 보내줘").contains("slack"))
        assertTrue(PluginRouter.route("디스코드로 알려줘").contains("discord"))
        assertTrue(PluginRouter.route("구글 독스 문서 편집해줘").contains("google_docs"))
        assertTrue(PluginRouter.route("받은 메일 요약해줘").contains("gmail"))
        assertEquals("notion", PluginRouter.toolOf("노션 페이지 찾아줘"))
        assertEquals("slack", PluginRouter.toolOf("슬랙 채널 보여줘"))
        assertEquals("canva", PluginRouter.toolOf("캔바 열어줘"))
        // GitHub 편집·이슈, Notion, Slack, Discord, Gmail, 앱·웹 열기 도구가 프롬프트와 파서에 있다
        listOf("github_edit", "github_issue", "notion_search", "notion_read", "notion_append", "slack_channels", "slack_send", "discord_send", "gmail_search", "gmail_send", "canva_open_edit", "docs_open_edit", "open_service").forEach { tool ->
            assertTrue("SYSTEM 에 $tool 없음", Prompt.SYSTEM.contains(tool))
        }
        assertNotNull(Prompt.parse("""{"action":"github_edit","args":{"repo":"o/r","path":"a.md","content":"x"}}"""))
        assertNotNull(Prompt.parse("""{"action":"github_issue","args":{"repo":"o/r","title":"버그"}}"""))
        assertNotNull(Prompt.parse("""{"action":"notion_append","args":{"page_id":"abc","text":"내용"}}"""))
        assertNotNull(Prompt.parse("""{"action":"canva_open_edit","args":{"instruction":"텍스트 바꿔"}}"""))
        assertNotNull(Prompt.parse("""{"action":"open_service","args":{"service":"쿠팡"}}"""))
        val defs = PluginRegistry.connectors.filter { it.id == "notion" || it.id == "github" }
        val section = PluginRouter.promptSection(defs)
        assertTrue(section.contains("Notion"))
        assertTrue(section.contains("open_service"))
    }

    @Test fun gitHubEditAndIssueRequestBuilders() {
        assertEquals("https://api.github.com/repos/owner/repo/contents/docs/%EC%83%88%20%ED%8C%8C%EC%9D%BC.md", GitHubEditApi.putContentsUrl("owner/repo", "docs/새 파일.md"))
        val put = JSONObject(GitHubEditApi.putContentsJson("문서 수정", "QUJD", sha = "abc123", branch = "main"))
        assertEquals("문서 수정", put.getString("message"))
        assertEquals("QUJD", put.getString("content"))
        assertEquals("abc123", put.getString("sha"))
        assertEquals("main", put.getString("branch"))
        val create = JSONObject(GitHubEditApi.putContentsJson("", "QUJD"))
        assertFalse(create.has("sha"))
        assertFalse(create.has("branch"))
        assertTrue(create.getString("message").isNotBlank())

        assertEquals("https://api.github.com/repos/owner/repo/issues", GitHubEditApi.issueUrl("owner/repo"))
        val issue = JSONObject(GitHubEditApi.issueJson("버그 제목", "재현 방법", labels = listOf("bug", "high")))
        assertEquals("버그 제목", issue.getString("title"))
        assertEquals("재현 방법", issue.getString("body"))
        assertEquals(2, issue.getJSONArray("labels").length())
        assertFalse(issue.has("assignees"))
        assertEquals("owner/repo", GitHubEditApi.repoOf("owner/repo 이슈 좀 써줘"))
    }

    @Test fun notionApiRequestBuildersAndParsers() {
        assertEquals("https://api.notion.com/v1/search", NotionApi.searchUrl())
        val search = JSONObject(NotionApi.searchJson("회의록", "page"))
        assertEquals("회의록", search.getString("query"))
        assertEquals("page", search.getJSONObject("filter").getString("value"))
        assertFalse(JSONObject(NotionApi.searchJson("x")).has("filter"))

        val id = "1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d"
        assertEquals(id, NotionApi.id("https://www.notion.so/Page-Title-$id?pvs=4"))
        assertEquals(id, NotionApi.id("1a2b3c4d-5e6f-7a8b-9c0d-1e2f3a4b5c6d"))
        assertEquals("https://api.notion.com/v1/pages/$id", NotionApi.pageUrl(id))
        assertEquals("https://api.notion.com/v1/blocks/$id/children", NotionApi.appendUrl(id))
        assertTrue(NotionApi.blocksUrl(id).startsWith("https://api.notion.com/v1/blocks/$id/children?page_size="))

        val blocks = JSONObject(NotionApi.appendBlocksJson("# 제목\n- 항목 하나\n본문 문단"))
        val children = blocks.getJSONArray("children")
        assertEquals(3, children.length())
        assertEquals("heading_1", children.getJSONObject(0).getString("type"))
        assertEquals("제목", children.getJSONObject(0).getJSONObject("heading_1").getJSONArray("rich_text").getJSONObject(0).getJSONObject("text").getString("content"))
        assertEquals("bulleted_list_item", children.getJSONObject(1).getString("type"))
        assertEquals("paragraph", children.getJSONObject(2).getString("type"))
        assertEquals("본문 문단", children.getJSONObject(2).getJSONObject("paragraph").getJSONArray("rich_text").getJSONObject(0).getJSONObject("text").getString("content"))

        val results = """{"results":[{"object":"page","id":"$id","url":"https://www.notion.so/x","properties":{"Name":{"title":[{"plain_text":"회의록"}]}}},{"object":"database","id":"db1","title":[{"plain_text":"일정 DB"}]}]}"""
        val text = NotionApi.parseSearchResults(results)
        assertTrue(text.contains("회의록"))
        assertTrue(text.contains("[DB] 일정 DB"))
        assertTrue(text.contains("$id"))
        assertTrue(NotionApi.parseSearchResults("{\"results\":[]}").contains("없어요"))

        val blocksJson = """{"results":[{"type":"heading_2","heading_2":{"rich_text":[{"plain_text":"소제목"}]}},{"type":"paragraph","paragraph":{"rich_text":[{"plain_text":"본문 내용"}]}}]}"""
        val body = NotionApi.parseBlocksText(blocksJson)
        assertTrue(body.contains("## 소제목"))
        assertTrue(body.contains("본문 내용"))
        assertEquals("회의록", NotionApi.parsePageTitle("""{"properties":{"Name":{"title":[{"plain_text":"회의록"}]}}}"""))
        assertEquals("일정 DB", NotionApi.parsePageTitle("""{"title":[{"plain_text":"일정 DB"}]}"""))
    }

    @Test fun slackDiscordGmailBuilders() {
        assertEquals("https://slack.com/api/chat.postMessage", SlackApi.postMessageUrl())
        val msg = JSONObject(SlackApi.postMessageJson("C123", "안녕 슬랙"))
        assertEquals("C123", msg.getString("channel"))
        assertEquals("안녕 슬랙", msg.getString("text"))
        assertEquals(2, SlackApi.parseChannels("""{"ok":true,"channels":[{"id":"C1","name":"general"},{"id":"C2","name":"랜덤"}]}""").size)
        assertTrue(SlackApi.parsePostResult("""{"ok":true,"channel":"C1","ts":"1.2"}""", "C1").contains("전송 완료"))
        assertTrue(SlackApi.parsePostResult("""{"ok":false,"error":"channel_not_found"}""", "C1").contains("channel_not_found"))

        assertEquals("https://discord.com/api/v10/channels/123/messages", DiscordApi.channelMessagesUrl("123"))
        assertEquals("안녕", JSONObject(DiscordApi.messageJson("안녕")).getString("content"))
        assertTrue(DiscordApi.parseSent("""{"id":"999"}""").contains("999"))

        val sendJson = JSONObject(GmailApi.sendJson("a@b.com", "제목", "본문입니다"))
        val raw = sendJson.getString("raw")
        assertFalse(raw.contains("\r"))
        val decoded = String(java.util.Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        assertTrue(decoded.contains("To: a@b.com"))
        assertTrue(decoded.contains("Subject: 제목"))
        assertTrue(decoded.contains("본문입니다"))
        assertEquals(listOf("m1", "m2"), GmailApi.parseListIds("""{"messages":[{"id":"m1"},{"id":"m2"}]}"""))
        assertTrue(GmailApi.parseMessageSummary("""{"snippet":"미리보기 텍스트","payload":{"headers":[{"name":"Subject","value":"안내"},{"name":"From","value":"선생님"}]}}""").contains("안내"))
        assertTrue(GmailApi.listUrl("from:me", 3).contains("maxResults=3"))
        assertTrue(GmailApi.sendUrl().endsWith("/messages/send"))
    }

    // ─────────── 7. 다단계 리서치 · Tavily/Brave · WebView 폴백 · 첨부 제한 해제 ───────────

    @Test fun researchSearchApisAndFollowUpQueries() {
        assertEquals("https://api.tavily.com/search", WebTools.TAVILY_URL)
        assertEquals("https://api.search.brave.com/res/v1/web/search", WebTools.BRAVE_URL)
        assertEquals("key_tavily", WebTools.KEY_TAVILY)
        assertEquals("key_brave", WebTools.KEY_BRAVE)
        val tj = JSONObject(WebTools.tavilyRequestJson("최신 AI 뉴스", 10, "tvly-test"))
        assertEquals("최신 AI 뉴스", tj.getString("query"))
        assertEquals(10, tj.getInt("max_results"))
        assertTrue(tj.getBoolean("include_raw_content"))
        assertEquals("tvly-test", tj.getString("api_key"))
        assertFalse(JSONObject(WebTools.tavilyRequestJson("q", 5)).has("api_key"))

        val bundle = WebTools.parseTavily("""{"results":[{"title":"AI 뉴스","url":"https://a.com/1","content":"요약","raw_content":"긴 본문입니다"},{"title":"둘","url":"https://b.com/2","content":"요약2"}]}""")
        assertEquals(2, bundle.sources.size)
        assertEquals("tavily", bundle.engine)
        assertEquals("긴 본문입니다", bundle.rawByUrl["https://a.com/1"])
        assertEquals("요약", bundle.sources[0].snippet)
        assertTrue(WebTools.parseTavily("garbage").sources.isEmpty())

        assertEquals("https://api.search.brave.com/res/v1/web/search?q=AI+%EB%89%B4%EC%8A%A4&count=5", WebTools.braveUrl("AI 뉴스", 5))
        val brave = WebTools.parseBrave("""{"web":{"results":[{"title":"브레이브","url":"https://c.com","description":"<b>설명</b>입니다"}]}}""")
        assertEquals(1, brave.size)
        assertEquals("브레이브", brave[0].title)
        assertFalse(brave[0].snippet.contains("<b>"))
        assertTrue(WebTools.parseBrave("{\"web\":{}}").isEmpty())

        // Serper · SerpApi (사용자가 받은 키)
        assertEquals("https://google.serper.dev/search", WebTools.SERPER_URL)
        assertEquals("https://serpapi.com/search.json", WebTools.SERPAPI_URL)
        assertEquals("key_serper", WebTools.KEY_SERPER)
        assertEquals("key_serpapi", WebTools.KEY_SERPAPI)
        val sj = JSONObject(WebTools.serperRequestJson("서울 날씨", 10))
        assertEquals("서울 날씨", sj.getString("q"))
        assertEquals("kr", sj.getString("gl"))
        assertEquals("ko", sj.getString("hl"))
        assertEquals(10, sj.getInt("num"))
        val serperHits = WebTools.parseSerper("""{"organic":[{"title":"날씨","link":"https://w.com","snippet":"맑음"},{"title":"둘","link":"https://x.com","snippet":"흐림"}]}""")
        assertEquals(2, serperHits.size)
        assertEquals("날씨", serperHits[0].title)
        assertEquals("https://w.com", serperHits[0].url)
        assertEquals("맑음", serperHits[0].snippet)
        assertTrue(WebTools.parseSerper("{}").isEmpty())
        val spUrl = WebTools.serpApiUrl("서울 날씨", "serp-key", 10)
        assertTrue(spUrl.startsWith("https://serpapi.com/search.json?q="))
        assertTrue(spUrl.contains("hl=ko"))
        assertTrue(spUrl.contains("gl=kr"))
        assertTrue(spUrl.contains("api_key=serp-key"))
        val serpApiHits = WebTools.parseSerpApi("""{"organic_results":[{"title":"결과","link":"https://y.com","snippet":"요약"}]}""")
        assertEquals(1, serpApiHits.size)
        assertEquals("https://y.com", serpApiHits[0].url)
        assertTrue(WebTools.parseSerpApi("{\"organic_results\":[]}").isEmpty())

        // 네이버 검색 API (1.0.27 — NAVER API HUB 기본, 구 개발자센터 openapi.naver.com 폴백)
        assertEquals("key_naver_client_id", WebTools.KEY_NAVER_ID)
        assertEquals("key_naver_client_secret", WebTools.KEY_NAVER_SECRET)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/webkr", WebTools.NAVER_WEB_URL)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/news", WebTools.NAVER_NEWS_URL)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/blog", WebTools.NAVER_BLOG_URL)
        assertEquals("https://openapi.naver.com/v1/search/webkr.json", WebTools.NAVER_LEGACY_WEB_URL)
        assertEquals("https://openapi.naver.com/v1/search/news.json", WebTools.NAVER_LEGACY_NEWS_URL)
        assertEquals("https://openapi.naver.com/v1/search/blog.json", WebTools.NAVER_LEGACY_BLOG_URL)
        assertTrue(WebTools.isKorean("오늘 서울 날씨 알려줘"))
        assertFalse(WebTools.isKorean("latest AI news"))
        val nvUrl = WebTools.naverUrl("오늘 날씨", 10)
        assertTrue(nvUrl.startsWith("https://naverapihub.apigw.ntruss.com/search/v1/webkr?"))
        assertTrue(nvUrl.contains("display=10"))
        assertTrue(nvUrl.contains("start=1"))
        assertTrue(nvUrl.contains("format=json"))
        assertTrue(nvUrl.contains("query=%EC%98%A4%EB%8A%98+%EB%82%A0%EC%94%A8"))
        assertTrue(WebTools.naverUrl("오늘 날씨", 4, "news").contains("/search/v1/news?"))
        assertTrue(WebTools.naverUrl("오늘 날씨", 4, "news").contains("sort=sim"))
        assertTrue(WebTools.naverUrl("오늘 날씨", 10, "webkr", legacy = true).startsWith("https://openapi.naver.com/v1/search/webkr.json?"))
        val naverHits = WebTools.parseNaver("""{"items":[{"title":"<b>날씨</b> 오늘","link":"https://n.com/1","description":"<b>맑음</b> &amp; 따뜻함"},{"title":"둘","originallink":"https://n.com/2","link":"https://n.com/2","description":"내용"}]}""")
        assertEquals(2, naverHits.size)
        assertEquals("날씨 오늘", naverHits[0].title)
        assertEquals("https://n.com/1", naverHits[0].url)
        assertEquals("맑음 & 따뜻함", naverHits[0].snippet)
        assertTrue(WebTools.parseNaver("{}").isEmpty())
        assertTrue(WebTools.parseNaver("garbage").isEmpty())

        // 다단계 재검색: 보조 프롬프트와 후속 검색어 파서
        assertTrue(WebAnswer.MAX_FOLLOW_UP_ROUNDS in 2..3)
        assertTrue(WebAnswer.followUpSystem().contains("JSON"))
        val src = WebSource(1, "제목", "https://a.com", "요약")
        val prompt = WebAnswer.followUpPrompt("최신 AI 반도체 동향 조사", listOf(src), listOf(src to "본문 발췌 내용"))
        assertTrue(prompt.contains("후속 검색어"))
        assertTrue(prompt.contains("[1] 제목"))
        assertTrue(prompt.contains("본문 발췌 내용"))
        assertTrue(prompt.contains("JSON"))
        assertEquals(listOf("HBM 시장 점유율", "엔비디아 실적 2026"), WebAnswer.parseFollowUpQueries("여기요: [\"HBM 시장 점유율\", \"엔비디아 실적 2026\", \"HBM 시장 점유율\"]"))
        assertEquals(3, WebAnswer.parseFollowUpQueries("[\"a1\",\"b2\",\"c3\",\"d4\"]").size)
        assertTrue(WebAnswer.parseFollowUpQueries("1. TSMC 실적\n2. 삼성 파운드리").contains("TSMC 실적"))
        assertTrue(WebAnswer.parseFollowUpQueries("").isEmpty())

        // WebView evaluateJavascript 결과 파서
        assertEquals("본문\n다음 줄", WebTools.decodeWebViewResult("\"본문\\n다음 줄\""))
        assertEquals("", WebTools.decodeWebViewResult("null"))
        assertEquals("", WebTools.decodeWebViewResult(""))
        assertEquals("plain", WebTools.decodeWebViewResult("\"plain\""))
        assertEquals("ok", WebViewFetcher.decodeResult("\"ok\""))
    }

    @Test fun attachmentsSupportMillionCharsAndBinaryArchives() {
        assertEquals(1_000_000, AttachmentReader.MAX_TEXT_CHARS)
        assertEquals(2, AttachmentReader.docxXmlToText("<w:document><w:body><w:p><w:r><w:t>안녕</w:t></w:r></w:p><w:p><w:r><w:t>둘째 문장</w:t></w:r></w:p></w:body></w:document>").trim().lines().count { it.isNotBlank() })
        val docx = AttachmentReader.docxXmlToText("<w:p><w:r><w:t>안녕 &amp; 반가워</w:t></w:r></w:p>")
        assertTrue(docx.contains("안녕 & 반가워"))
        // APK 바이너리 매니페스트(UTF-16LE) 문자열 추출
        val manifest = "\u0003\u0000\u0008\u0000".toByteArray(Charsets.UTF_16LE) + "android.permission.CAMERA".toByteArray(Charsets.UTF_16LE) + "\u0000\u0000".toByteArray(Charsets.UTF_16LE) + "com.example.game".toByteArray(Charsets.UTF_16LE)
        val strings = AttachmentReader.axmlStrings(manifest)
        assertTrue(strings.any { it.contains("android.permission.CAMERA") })
        assertTrue(strings.any { it.contains("com.example.game") })
    }

    @Test fun promptDescribesNanoBananaAndDownloadCardInsteadOfAutoLibrary() {
        assertTrue(Prompt.SYSTEM.contains("generate_image"))
        assertTrue(Prompt.SYSTEM.contains("나노바나나"))
        assertFalse(Prompt.SYSTEM.contains("Agnes 이미지 생성"))
        assertTrue(Prompt.SYSTEM.contains("다운로드 카드"))
        assertTrue(Prompt.SYSTEM.contains("보관함 탭에 자동 저장하지 않고"))
        assertTrue(Prompt.SYSTEM.contains("create_schedule"))
        // 요청 JSON 예시: contents·generationConfig 가 JSONObject 로 직렬화된다
        val gen = JSONObject(NanoBananaApi.requestJson("테스트")).getJSONObject("generationConfig")
        assertEquals(JSONArray(listOf("TEXT", "IMAGE")).toString(), gen.getJSONArray("responseModalities").toString())
    }
}
