package com.nexus.agent

import com.nexus.agent.agent.AgnesApi
import com.nexus.agent.agent.AgnesFeedback
import com.nexus.agent.agent.AgnesVideoRequest
import com.nexus.agent.agent.GitHubApi
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.VideoEditMath
import com.nexus.agent.agent.VideoMode
import com.nexus.agent.agent.WeatherApi
import com.nexus.agent.data.ChatSearch
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.LibraryCodec
import com.nexus.agent.data.LibraryKind
import com.nexus.agent.data.PluginGroup
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.PluginRouter
import com.nexus.agent.data.Project
import com.nexus.agent.data.ProjectCodec
import com.nexus.agent.data.ProjectContext
import com.nexus.agent.data.RepeatMode
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleCodec
import com.nexus.agent.data.ScheduleMath
import com.nexus.agent.ui.SettingsFocus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** NOX 1.0.23 — Agnes 미디어 · 라이브러리/아티팩트 분리 · 프로젝트 · 채팅검색 · 예약 · 플러그인 · 영상 편집 로직 테스트 */
class Version123Test {

    // ─────────── Agnes API 요청/응답 ───────────

    @Test fun agnesVideoTextRequestMatchesDocs() {
        val json = JSONObject(AgnesApi.videoRequestJson(AgnesVideoRequest("비 오는 미래 도시", 5, "16:9", VideoMode.TEXT)))
        assertEquals("agnes-video-2.5-flash", json.getString("model"))
        assertEquals("비 오는 미래 도시", json.getString("prompt"))
        assertEquals("5", json.getString("seconds"))
        assertEquals("720P", json.getString("size"))
        assertEquals("16:9", json.getString("aspect_ratio"))
        assertEquals("text", json.getString("mode"))
        assertEquals(1, json.getInt("n"))
        assertFalse(json.has("first_frame"))
        assertFalse(json.has("images"))
        // 4~12초 범위를 벗어나면 다듬는다
        val short = JSONObject(AgnesApi.videoRequestJson(AgnesVideoRequest("x", 1)))
        assertEquals("4", short.getString("seconds"))
        val long = JSONObject(AgnesApi.videoRequestJson(AgnesVideoRequest("x", 50)))
        assertEquals("12", long.getString("seconds"))
        assertEquals(4, AgnesApi.clampSeconds(0))
        assertEquals(12, AgnesApi.clampSeconds(99))
    }

    @Test fun agnesVideoModeSpecificFields() {
        val key = JSONObject(AgnesApi.videoRequestJson(
            AgnesVideoRequest("이어서 걷는다", 8, "9:16", VideoMode.KEYFRAME, firstFrame = "https://x/first.png", lastFrame = "https://x/last.png")
        ))
        assertEquals("keyframe", key.getString("mode"))
        assertEquals("https://x/first.png", key.getString("first_frame"))
        assertEquals("https://x/last.png", key.getString("last_frame"))
        assertFalse(key.has("images"))
        assertEquals("9:16", key.getString("aspect_ratio"))

        val ref = JSONObject(AgnesApi.videoRequestJson(
            AgnesVideoRequest("캐릭터가 달린다", 4, "1:1", VideoMode.REFERENCE, images = listOf("a", "b", "c", "d", "e", "f"))
        ))
        assertEquals("reference", ref.getString("mode"))
        assertEquals(5, ref.getJSONArray("images").length()) // Flash 는 최대 5장
        assertFalse(ref.has("first_frame"))
        assertFalse(ref.has("videos"))
    }

    @Test fun agnesVideoRetrieveUrlUsesVideoIdAndModelName() {
        val url = AgnesApi.videoRetrieveUrl("task_abc")
        assertTrue(url.startsWith("https://apihub.agnes-ai.com/agnesapi?"))
        assertTrue(url.contains("video_id=task_abc"))
        assertTrue(url.contains("model_name=agnes-video-2.5-flash"))
        assertEquals("https://apihub.agnes-ai.com/v1/videos", AgnesApi.VIDEOS_URL)
        assertEquals("https://apihub.agnes-ai.com/v1/images/generations", AgnesApi.IMAGES_URL)
    }

    @Test fun agnesTaskParsesCompletedAndNestedResponses() {
        val completed = """
            {"completed_at":1790062857,"created_at":1790062812,"error":null,"id":"task_YOUR_TASK_ID",
             "internal_progress":0,"internal_status":"pending","object":"video","progress":100,"quality":"standard",
             "seconds":"4","size":"720P","status":"completed","url":"https://example.com/generated/video.mp4"}
        """.trimIndent()
        val task = AgnesApi.parseTask(completed)
        assertEquals("task_YOUR_TASK_ID", task.videoId)
        assertEquals("completed", task.status)
        assertEquals(100, task.progress)
        assertEquals("https://example.com/generated/video.mp4", task.url)
        assertEquals("4", task.seconds)
        assertTrue(AgnesApi.isDone(task.status))
        assertFalse(AgnesApi.isFailed(task.status))

        // 생성 직후 응답(video_id 가 따로 오는 경우)
        val created = AgnesApi.parseTask("""{"id":"task_1","task_id":"t1","video_id":"vid_9","status":"queued","progress":0}""")
        assertEquals("vid_9", created.videoId)
        assertEquals("task_1", created.id)
        assertEquals("queued", created.status)
        assertFalse(AgnesApi.isDone(created.status))

        // data 로 감싼 응답 + 실패
        val failed = AgnesApi.parseTask("""{"data":{"video_id":"v2","status":"failed","error":{"message":"content policy"}}}""")
        assertEquals("v2", failed.videoId)
        assertTrue(AgnesApi.isFailed(failed.status))
        assertEquals("content policy", failed.error)
    }

    @Test fun agnesImageRequestAndResponse() {
        val text2img = JSONObject(AgnesApi.imageRequestJson("고양이 우주복", "16:9", "2K"))
        assertEquals("agnes-image-2.5-flash", text2img.getString("model"))
        assertEquals("2K", text2img.getString("size"))
        assertEquals("16:9", text2img.getString("ratio"))
        assertFalse(text2img.has("extra_body"))
        assertFalse(text2img.getBoolean("return_base64"))

        val img2img = JSONObject(AgnesApi.imageRequestJson("네온으로 바꿔", "1:1", "1K", refImages = listOf("data:image/jpeg;base64,AAA"), b64 = true))
        val extra = img2img.getJSONObject("extra_body")
        assertEquals("data:image/jpeg;base64,AAA", extra.getJSONArray("image").getString(0))
        assertEquals("b64_json", extra.getString("response_format"))
        assertFalse(img2img.has("response_format"))

        val res = AgnesApi.parseImageResponse("""{"created":1,"data":[{"url":"https://cdn.x/a.png","b64_json":null,"revised_prompt":"a cat"}]}""")
        assertEquals("https://cdn.x/a.png", res.url)
        assertEquals("a cat", res.revisedPrompt)
        val b64 = AgnesApi.parseImageResponse("""{"data":[{"b64_json":"QUJD"}]}""")
        assertEquals("QUJD", b64.b64)
        assertEquals("", b64.url)
    }

    @Test fun agnesErrorMessagesAreHelpful() {
        assertTrue(AgnesApi.errorMessage(400, """{"detail":"size must be 720P"}""").contains("size must be 720P"))
        assertTrue(AgnesApi.errorMessage(401, """{"error":{"message":"invalid key"}}""").contains("Agnes API 키"))
        assertTrue(AgnesApi.errorMessage(429, "rate").contains("한도"))
        assertTrue(AgnesApi.errorMessage(503, "down").contains("서버 오류"))
        assertTrue(AgnesApi.FREE_NOTE.contains("4~12초"))
        assertTrue(AgnesApi.FREE_NOTE.contains("720P"))
    }

    @Test fun videoFeedbackParsesJsonAndPlainText() {
        val raw = """
            ```json
            {"summary":"구도는 좋지만 피사체가 흔들려요","tips":["카메라를 고정하세요","조명을 밝게"],"improved_prompt":"A steady shot of a silver car in rain"}
            ```
        """.trimIndent()
        val fb = AgnesFeedback.parse(raw)
        assertEquals("구도는 좋지만 피사체가 흔들려요", fb.summary)
        assertEquals(listOf("카메라를 고정하세요", "조명을 밝게"), fb.tips)
        assertEquals("A steady shot of a silver car in rain", fb.improvedPrompt)
        val plain = AgnesFeedback.parse("그냥 총평입니다")
        assertEquals("그냥 총평입니다", plain.summary)
        assertTrue(plain.tips.isEmpty())
        assertTrue(AgnesFeedback.system("NOX").contains("improved_prompt"))
        assertTrue(AgnesFeedback.user("원래 프롬프트", "0:05", 4).contains("원래 프롬프트"))
    }

    // ─────────── 라이브러리 vs 아티팩트 보관함 분리 ───────────

    @Test fun codeResultsGoToArtifactsAndOtherResultsGoToLibrary() {
        listOf("index.html", "style.css", "app.js", "logo.svg", "Main.kt", "script.py", "data.json").forEach {
            assertTrue("$it 는 코딩 결과물", LibraryCodec.isCodeArtifact(it))
            assertEquals("artifact", LibraryCodec.destinationOf(it))
        }
        listOf("photo.jpg", "clip.mp4", "report.docx", "notes.md", "slides.pdf").forEach {
            assertFalse("$it 는 코딩 결과물이 아님", LibraryCodec.isCodeArtifact(it))
            assertEquals("library", LibraryCodec.destinationOf(it))
        }
        assertEquals(LibraryKind.VIDEO, LibraryCodec.kindOf("clip.mp4"))
        assertEquals(LibraryKind.VIDEO, LibraryCodec.kindOf("file.bin", "video/mp4"))
        assertEquals(LibraryKind.IMAGE, LibraryCodec.kindOf("photo.jpg"))
        assertEquals(LibraryKind.IMAGE, LibraryCodec.kindOf("x.bin", "image/png"))
        assertEquals(LibraryKind.DOCUMENT, LibraryCodec.kindOf("report.docx"))
        assertEquals(LibraryKind.DOCUMENT, LibraryCodec.kindOf("notes.md"))
        assertEquals(LibraryKind.DOCUMENT, LibraryCodec.kindOf("a.txt"))
        assertEquals(LibraryKind.FILE, LibraryCodec.kindOf("archive.zip"))
    }

    @Test fun libraryNamesAreSanitizedAndMadeUnique() {
        assertEquals("my_photo.jpg", LibraryCodec.safeName("../my photo?.jpg"))
        assertEquals("file", LibraryCodec.safeName("   "))
        val existing = setOf("clip.mp4", "clip-2.mp4")
        assertEquals("clip-3.mp4", LibraryCodec.uniqueName(existing, "clip.mp4"))
        assertEquals("new.png", LibraryCodec.uniqueName(existing, "new.png"))
        assertEquals("video/mp4", LibraryCodec.mimeFromExt("mp4"))
        assertEquals("image/png", LibraryCodec.mimeFromExt("png"))
    }

    @Test fun libraryCodecRoundTripsItems() {
        val item = com.nexus.agent.data.LibraryItem(1L, LibraryKind.VIDEO, "영상_1.mp4", "영상_1.mp4", "Agnes AI", "프롬프트", 1000L, 2048L, "video/mp4")
        val back = LibraryCodec.decode(LibraryCodec.encode(listOf(item)))
        assertEquals(1, back.size)
        assertEquals("영상_1.mp4", back[0].path)
        assertEquals(LibraryKind.VIDEO, back[0].kind)
        assertEquals("Agnes AI", back[0].source)
        assertEquals("프롬프트", back[0].prompt)
        assertTrue(LibraryCodec.decode("broken json").isEmpty())
    }

    // ─────────── 프로젝트 ───────────

    @Test fun projectCodecRoundTripsAndContextBlockIsBuilt() {
        val p = Project(7L, "과학 수행평가", "항상 중학생 눈높이로 설명해 줘", listOf("자료.txt"), 10L, 20L)
        val back = ProjectCodec.decode(ProjectCodec.encode(listOf(p))).single()
        assertEquals("과학 수행평가", back.name)
        assertEquals("항상 중학생 눈높이로 설명해 줘", back.instructions)
        assertEquals(listOf("자료.txt"), back.files)
        assertEquals(7L, back.id)

        val block = ProjectContext.promptBlock("과학 수행평가", "항상 중학생 눈높이로", "### 자료.txt\n빛의 굴절")
        assertTrue(block.contains("프로젝트 · 과학 수행평가"))
        assertTrue(block.contains("항상 중학생 눈높이로"))
        assertTrue(block.contains("빛의 굴절"))
        assertEquals("", ProjectContext.promptBlock("", "", ""))

        val clipped = ProjectContext.clipFiles(listOf("a.txt" to "가".repeat(100), "b.bin" to ""), perFile = 30, total = 40)
        assertTrue(clipped.contains("### a.txt"))
        assertTrue(clipped.contains("이하 생략"))
        assertTrue(clipped.contains("내용 없음"))
        assertFalse(clipped.contains("가".repeat(31)))
        assertTrue(ProjectContext.isTextFile("notes.md"))
        assertFalse(ProjectContext.isTextFile("photo.png"))
    }

    @Test fun chatSessionKeepsProjectId() {
        val s = ChatSession(5L, "프로젝트 대화", emptyList(), 1L, 2L, projectId = 42L)
        val json = com.nexus.agent.data.SessionCodec.encode(listOf(s))
        assertEquals(42L, com.nexus.agent.data.SessionCodec.decode(json).single().projectId)
        // 예전 저장 파일(projectId 없음)은 null 로 읽는다
        val legacy = ChatSession(6L, "예전 대화", emptyList(), 1L, 2L)
        val back = com.nexus.agent.data.SessionCodec.decode(com.nexus.agent.data.SessionCodec.encode(listOf(legacy))).single()
        assertNull(back.projectId)
    }

    // ─────────── 채팅 검색 ───────────

    @Test fun chatSearchFindsTitlesAndMessageBodies() {
        val s1 = ChatSession(1L, "개츠비 토론 준비", listOf(
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "개츠비 토론 자료 만들어줘"),
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.NEXUS, "개츠비의 초록 불빛은 꿈의 상징이야"),
        ), 10L, 30L)
        val s2 = ChatSession(2L, "오늘 날씨", listOf(
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "화성 날씨 어때"),
        ), 10L, 20L)
        val s3 = ChatSession(3L, "수학 숙제", listOf(
            com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "모르겠어"),
        ), 10L, 40L)

        val hits = ChatSearch.search(listOf(s1, s2, s3), "개츠비")
        assertEquals(1, hits.size)
        assertEquals(1L, hits[0].session.id)
        assertTrue(hits[0].titleMatch)
        assertEquals(3, hits[0].matches) // 제목 1 + 본문 2
        assertTrue(hits[0].snippet.contains("개츠비"))

        // 대소문자 무시 · 본문만 맞아도 찾는다
        val eng = ChatSearch.search(listOf(ChatSession(9L, "Code", listOf(com.nexus.agent.agent.ChatItem(com.nexus.agent.agent.Role.USER, "Flutter 앱 만들어줘")), 1L, 1L)), "flutter")
        assertEquals(1, eng.size)
        assertFalse(eng[0].titleMatch)
        assertEquals(1, eng[0].matches)

        assertTrue(ChatSearch.search(listOf(s1, s2, s3), "   ").isEmpty())
        assertTrue(ChatSearch.search(listOf(s1, s2, s3), "없는키워드").isEmpty())
        assertEquals("…이에요 키워드 뒤부분", ChatSearch.makeSnippet("앞부분이에요 키워드 뒤부분", 7, 3, radius = 4))
        assertEquals("…가가가가키워드나나나나…", ChatSearch.makeSnippet("가".repeat(50) + "키워드" + "나".repeat(50), 50, 3, radius = 4))
    }

    // ─────────── 예약 ───────────

    @Test fun scheduleNextRunComputesRepeatModes() {
        val tz = TimeZone.getTimeZone("Asia/Seoul")
        // 2026-12-20 (일) 08:00 KST
        val now = Calendar.getInstance(tz).apply { set(2026, Calendar.DECEMBER, 20, 8, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val daily = Schedule(1, "날씨", "날씨 알려줘", 7, 30, RepeatMode.DAILY, true, now, 0, 0, "", 0)
        val nextDaily = Calendar.getInstance(tz).apply { timeInMillis = ScheduleMath.nextRun(daily, now, tz)!! }
        assertEquals(21, nextDaily.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, nextDaily.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, nextDaily.get(Calendar.MINUTE))

        val later = Schedule(2, "저녁", "정리해줘", 21, 0, RepeatMode.ONCE, true, now, 0, 0, "", 0)
        val nextOnce = Calendar.getInstance(tz).apply { timeInMillis = ScheduleMath.nextRun(later, now, tz)!! }
        assertEquals(20, nextOnce.get(Calendar.DAY_OF_MONTH)) // 오늘 21시
        assertEquals(21, nextOnce.get(Calendar.HOUR_OF_DAY))

        // 일요일 08:00 기준 평일 예약 → 월요일 07:00
        val weekday = Schedule(3, "평일", "숙제", 7, 0, RepeatMode.WEEKDAYS, true, now, 0, 0, "", 0)
        val nextWeekday = Calendar.getInstance(tz).apply { timeInMillis = ScheduleMath.nextRun(weekday, now, tz)!! }
        assertEquals(Calendar.MONDAY, nextWeekday.get(Calendar.DAY_OF_WEEK))
        assertEquals(21, nextWeekday.get(Calendar.DAY_OF_MONTH))

        // 일요일 08:00 기준 주말 예약 (오늘 09:00 이 아직 안 지났으니 오늘)
        val weekend = Schedule(4, "주말", "게임", 9, 0, RepeatMode.WEEKENDS, true, now, 0, 0, "", 0)
        val nextWeekend = Calendar.getInstance(tz).apply { timeInMillis = ScheduleMath.nextRun(weekend, now, tz)!! }
        assertEquals(Calendar.SUNDAY, nextWeekend.get(Calendar.DAY_OF_WEEK))
        assertEquals(20, nextWeekend.get(Calendar.DAY_OF_MONTH))
        // 주말 07:00 은 이미 지났으니 다음 토요일(26일)
        val weekendPast = Schedule(6, "주말 아침", "게임", 7, 0, RepeatMode.WEEKENDS, true, now, 0, 0, "", 0)
        val nextWeekendPast = Calendar.getInstance(tz).apply { timeInMillis = ScheduleMath.nextRun(weekendPast, now, tz)!! }
        assertEquals(Calendar.SATURDAY, nextWeekendPast.get(Calendar.DAY_OF_WEEK))
        assertEquals(26, nextWeekendPast.get(Calendar.DAY_OF_MONTH))

        val off = Schedule(5, "꺼짐", "x", 9, 0, RepeatMode.DAILY, enabled = false)
        assertNull(ScheduleMath.nextRun(off, now, tz))

        val onceAfter = ScheduleMath.afterRun(later, "결과 저장", now + 60_000, tz)
        assertFalse(onceAfter.enabled)
        assertEquals(0L, onceAfter.nextRunAt)
        assertEquals(1, onceAfter.runCount)
        assertEquals("결과 저장", onceAfter.lastResult)
        val dailyAfter = ScheduleMath.afterRun(daily, "맑음", now + 60_000, tz)
        assertTrue(dailyAfter.enabled)
        assertTrue(dailyAfter.nextRunAt > now)
        assertEquals("07:30", ScheduleMath.timeText(daily))
        val label = ScheduleMath.nextRunLabel(now + 86_400_000L, RepeatMode.DAILY, now, tz)
        assertTrue(label.startsWith("내일") || label.startsWith("오늘") || label.contains("12월"))
    }

    @Test fun scheduleCodecRoundTrips() {
        val s = Schedule(11L, "아침 루틴", "오늘 할 일 정리해줘", 7, 10, RepeatMode.WEEKDAYS, true, 100L, 0L, 200L, "", 0)
        val back = ScheduleCodec.decode(ScheduleCodec.encode(listOf(s))).single()
        assertEquals("아침 루틴", back.title)
        assertEquals(7, back.hour)
        assertEquals(10, back.minute)
        assertEquals(RepeatMode.WEEKDAYS, back.repeat)
        assertEquals(200L, back.nextRunAt)
        assertTrue(ScheduleCodec.decode("[[[").isEmpty())
    }

    // ─────────── 플러그인 ───────────

    @Test fun pluginRegistryDefaultsAndKeyGating() {
        val defs = PluginRegistry.defaultStates()
        assertTrue(defs["web_search"] == true)
        assertTrue(defs["weather"] == true)
        assertTrue(defs["screen_agent"] == true)
        assertEquals(false, defs["agnes_media"])
        assertEquals(false, defs["gmail"])
        assertEquals(false, defs["webhook"])

        val decoded = PluginRegistry.decodeStates("""{"weather":false}""")
        assertEquals(false, decoded["weather"])
        assertEquals(true, decoded["calendar"]) // 저장 안 된 건 기본값
        val round = PluginRegistry.decodeStates(PluginRegistry.encodeStates(mapOf("weather" to false, "github" to false)))
        assertEquals(false, round["weather"])
        assertEquals(false, round["github"])
        assertEquals(true, round["docx"])

        val agnes = PluginRegistry.byId("agnes_media")!!
        assertEquals(PluginGroup.EXTENDED, agnes.group)
        // 필수 키가 없으면 꺼진 것처럼 쓸 수 없다
        assertFalse(PluginRegistry.isUsable(agnes, mapOf("agnes_media" to true)) { false })
        assertTrue(PluginRegistry.isUsable(agnes, mapOf("agnes_media" to true)) { true })
        // GitHub 토큰은 선택 — 없어도 공개 조회 가능
        val gh = PluginRegistry.byId("github")!!
        assertFalse(gh.keyRequired)
        assertTrue(PluginRegistry.isUsable(gh, mapOf("github" to true)) { false })
        // 명시적으로 끄면 키가 있어도 안 쓴다
        assertFalse(PluginRegistry.isUsable(agnes, mapOf("agnes_media" to false)) { true })
    }

    @Test fun pluginRouterDetectsIntentsAndFiltersByState() {
        assertTrue(PluginRouter.route("오늘 화성 날씨 어때").contains("weather"))
        assertTrue(PluginRouter.route("엄마 전화번호 알려줘").contains("contacts"))
        assertTrue(PluginRouter.route("내 위치 어디야").contains("contacts"))
        assertTrue(PluginRouter.route("클립보드 내용 요약해줘").contains("contacts"))
        assertTrue(PluginRouter.route("깃허브에서 flutter 저장소 찾아줘").contains("github"))
        assertTrue(PluginRouter.route("고양이 이미지 만들어줘").contains("agnes_media"))
        assertTrue(PluginRouter.route("받은 메일 요약해줘").contains("gmail"))
        assertTrue(PluginRouter.route("오늘 일정 알려줘").contains("calendar"))
        assertTrue(PluginRouter.route("7시 알람 맞춰줘").contains("alarm"))
        assertTrue(PluginRouter.route("보고서 docx 문서로 만들어줘").contains("docx"))
        assertTrue(PluginRouter.route("유튜브 열어줘").contains("screen_agent"))
        assertTrue(PluginRouter.route("웹에서 최신 AI 뉴스 검색해줘").contains("web_search"))
        assertTrue(PluginRouter.route("예약 결과를 웹훅으로 보내줘").contains("webhook"))
        assertTrue(PluginRouter.route("안녕").isEmpty())

        val states = PluginRegistry.defaultStates() + ("agnes_media" to true)
        // 키 없는 확장 플러그인은 activeRoute 에서 빠진다
        assertFalse(PluginRouter.activeRoute("고양이 이미지 만들어줘", states) { false }.contains("agnes_media"))
        assertTrue(PluginRouter.activeRoute("고양이 이미지 만들어줘", states) { it == "key_agnes" }.contains("agnes_media"))
        assertFalse(PluginRouter.activeRoute("오늘 날씨", states + ("weather" to false)) { true }.contains("weather"))

        assertEquals("weather", PluginRouter.toolOf("서울 날씨 알려줘"))
        assertEquals("github", PluginRouter.toolOf("깃허브 저장소 찾아줘"))
        assertEquals("clipboard", PluginRouter.toolOf("클립보드에 뭐 있어"))
    }

    @Test fun pluginPromptSectionMentionsEnabledPlugins() {
        val defs = PluginRegistry.all.filter { it.id == "weather" || it.id == "web_search" }
        val section = PluginRouter.promptSection(defs)
        assertTrue(section.contains("실시간 날씨"))
        assertTrue(section.contains("실시간 웹 검색"))
        assertEquals("", PluginRouter.promptSection(emptyList()))
    }

    // ─────────── 무키 실시간 날씨 / GitHub 조회 ───────────

    @Test fun weatherApiGeocodingAndForecastParsing() {
        assertEquals("화성", WeatherApi.extractPlace("오늘 화성 날씨 어때"))
        assertEquals("서울", WeatherApi.extractPlace("서울 날씨 알려줘"))
        assertEquals("부산", WeatherApi.extractPlace("부산 날씨"))
        assertEquals("화성시", WeatherApi.extractPlace("오늘 날씨 어때"))
        assertTrue(WeatherApi.geocodeUrl("화성").startsWith("https://geocoding-api.open-meteo.com/v1/search?"))
        assertTrue(WeatherApi.geocodeUrl("화성").contains("language=ko"))
        val fUrl = WeatherApi.forecastUrl(37.2, 126.8)
        assertTrue(fUrl.contains("latitude=37.2"))
        assertTrue(fUrl.contains("longitude=126.8"))
        assertTrue(fUrl.contains("timezone=auto"))
        assertTrue(fUrl.contains("current=temperature_2m"))

        val geo = WeatherApi.parseGeo("""{"results":[{"name":"화성시","country":"대한민국","latitude":37.2,"longitude":126.8}]}""")
        assertNotNull(geo)
        assertEquals("화성시", geo!!.name)
        assertEquals(37.2, geo.latitude, 0.001)
        assertNull(WeatherApi.parseGeo("""{"results":[]}"""))

        val forecast = """
            {"current":{"temperature_2m":3.4,"relative_humidity_2m":55,"apparent_temperature":0.8,"weather_code":0,"wind_speed_10m":8.2,"precipitation":0.0},
             "daily":{"time":["2026-12-20","2026-12-21"],"weather_code":[0,3],"temperature_2m_max":[6.1,4.0],"temperature_2m_min":[-2.0,-3.5],"precipitation_probability_max":[10,60]}}
        """.trimIndent()
        val summary = WeatherApi.summarize(geo, forecast)
        assertNotNull(summary)
        assertTrue(summary!!.contains("맑음"))
        assertTrue(summary.contains("3.4°C"))
        assertTrue(summary.contains("오늘"))
        assertTrue(summary.contains("내일"))
        assertTrue(summary.contains("강수확률 60%"))
        assertEquals("맑음", WeatherApi.codeLabel(0))
        assertTrue(WeatherApi.codeLabel(95).contains("뇌우"))
        assertTrue(WeatherApi.codeLabel(1234).contains("날씨"))
    }

    @Test fun githubApiParsesRepoAndSearch() {
        assertEquals("cmtp0531-wq/nexus", GitHubApi.repoOf("깃허브 cmtp0531-wq/nexus 보여줘"))
        assertNull(GitHubApi.repoOf("깃허브에서 flutter 찾아줘"))
        assertEquals("flutter", GitHubApi.searchQuery("깃허브에서 flutter 저장소 찾아줘"))
        assertEquals("https://api.github.com/repos/a/b", GitHubApi.repoUrl("a/b"))
        assertTrue(GitHubApi.searchUrl("flutter").contains("per_page=5"))

        val repo = GitHubApi.parseRepoSummary("""{"full_name":"cmtp0531-wq/nexus","description":"NOX","stargazers_count":12,"forks_count":2,"open_issues_count":1,"language":"Kotlin","pushed_at":"2026-12-19T10:00:00Z","default_branch":"main","html_url":"https://github.com/cmtp0531-wq/nexus"}""")
        assertNotNull(repo)
        assertTrue(repo!!.contains("cmtp0531-wq/nexus"))
        assertTrue(repo.contains("12"))
        assertTrue(repo.contains("Kotlin"))
        assertTrue(repo.contains("https://github.com/cmtp0531-wq/nexus"))

        val search = GitHubApi.parseSearchSummary("""{"items":[{"full_name":"a/b","stargazers_count":100,"language":"Dart","description":"app","html_url":"https://github.com/a/b"}]}""")
        assertTrue(search!!.contains("1. a/b"))
        assertTrue(search.contains("https://github.com/a/b"))
    }

    // ─────────── 영상 편집 순수 로직 ───────────

    @Test fun videoTrimMathAndLabels() {
        assertEquals(2000L to 8000L, VideoEditMath.trimRange(10000L, 0.2f, 0.8f))
        assertEquals(0L to 10000L, VideoEditMath.trimRange(10000L, 0f, 1f))
        val (a, b) = VideoEditMath.trimRange(10000L, 0.5f, 0.5f)
        assertTrue(b - a >= 300L) // 최소 300ms
        assertEquals(0L to 0L, VideoEditMath.trimRange(0L, 0f, 1f))
        assertEquals(0L to 200L, VideoEditMath.trimRange(200L, 0f, 1f))

        val times = VideoEditMath.frameTimesMs(10000L, 4)
        assertEquals(4, times.size)
        assertEquals(times.sorted(), times)
        assertTrue(times.all { it in 0L..10000L })
        assertEquals(1, VideoEditMath.frameTimesMs(10000L, 1).size)

        assertEquals("0:00", VideoEditMath.timeLabel(0L))
        assertEquals("0:05", VideoEditMath.timeLabel(5000L))
        assertEquals("1:05", VideoEditMath.timeLabel(65000L))
        assertEquals("서울_밤_trim.mp4", VideoEditMath.trimmedName("서울_밤.mp4"))
        assertEquals("clip_trim.mov", VideoEditMath.trimmedName("clip.mov"))
        assertEquals("noext_trim.mp4", VideoEditMath.trimmedName("noext"))
    }

    // ─────────── 프롬프트 · 포커스 · UI 토큰 ───────────

    @Test fun promptKnowsNewPluginActions() {
        assertNotNull(Prompt.parse("""{"thought":"날씨","action":"get_weather","args":{"place":"화성"}}"""))
        assertEquals("get_weather", Prompt.parse("""{"action":"get_weather","args":{"place":"서울"}}""")!!.name)
        assertEquals("search_contacts", Prompt.parse("""{"action":"search_contacts","args":{"query":"엄마"}}""")!!.name)
        assertEquals("github", Prompt.parse("""{"action":"github","args":{"query":"nexus"}}""")!!.name)
        assertEquals("generate_image", Prompt.parse("""{"action":"generate_image","args":{"prompt":"고양이"}}""")!!.name)
        assertEquals("make_video", Prompt.parse("""{"action":"make_video","args":{"prompt":"바다"}}""")!!.name)
        assertTrue(Prompt.SYSTEM.contains("get_weather"))
        assertTrue(Prompt.SYSTEM.contains("generate_image"))
        assertTrue(Prompt.SYSTEM.contains("make_video"))
        assertTrue(Prompt.SYSTEM.contains("read_clipboard"))
    }

    @Test fun settingsFocusRequestIsConsumedOnce() {
        SettingsFocus.request("agnes")
        assertTrue(SettingsFocus.consume("agnes"))
        assertFalse(SettingsFocus.consume("agnes"))
        assertFalse(SettingsFocus.consume("other"))
    }

    @Test fun slimTypographyTokensFromFeedback() {
        assertEquals(19f, com.nexus.agent.ui.NexusType.PageTitle.fontSize!!.value, 0.01f)
        assertEquals(14.5f, com.nexus.agent.ui.NexusType.SectionTitle.fontSize!!.value, 0.01f)
        assertEquals(14f, com.nexus.agent.ui.NexusType.Body.fontSize!!.value, 0.01f)
        assertEquals(21f, com.nexus.agent.ui.NexusType.Body.lineHeight!!.value, 0.01f)
        assertEquals(13f, com.nexus.agent.ui.NexusType.Button.fontSize!!.value, 0.01f)
        assertEquals(12f, com.nexus.agent.ui.NexusType.Label.fontSize!!.value, 0.01f)
    }
}
