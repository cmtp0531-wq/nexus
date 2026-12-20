package com.nexus.agent

import com.nexus.agent.agent.AgnesApi
import com.nexus.agent.agent.AgnesHttpException
import com.nexus.agent.agent.AgnesRetry
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.VideoRouting
import com.nexus.agent.agent.ZhipuVideoApi
import com.nexus.agent.ai.ImagePromptHelper
import com.nexus.agent.data.GemPermissions
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * NOX 1.0.33 —
 * ① Agnes AI 503(video_queue_full)·429 자동 재시도 (3초 → 6초 → 12초, 최대 3회) · 진행 문구
 * ② Zhipu CogVideoX-Flash 무료 동영상 폴백 (요청 URL·헤더·본문 size/fps 미포함 · async-result 파싱)
 * ③ videoEngine(auto/agnes/zhipu) 라우팅·폴백 로직 · 설정 스냅샷 왕복 · 설정/동영상 UI 카드
 * ④ 이미지·동영상 프롬프트 시각적 외형 묘사 확장 (고유명사 → 30~80단어 영어 외형 묘사)
 * ⑤ 버전 33 검증.
 */
class Version133Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }

    private fun src(rel: String): String = rootFile(rel).readText()

    // ─────────── 1. Agnes 503 자동 재시도 ───────────

    @Test fun agnesRetryConstantsAndClassificationMatchBrief() {
        assertEquals(3, AgnesApi.RETRY_MAX_ATTEMPTS)
        assertEquals(listOf(3_000L, 6_000L, 12_000L), AgnesApi.RETRY_DELAYS_MS)
        assertEquals(3_000L, AgnesApi.retryDelayMs(1))
        assertEquals(6_000L, AgnesApi.retryDelayMs(2))
        assertEquals(12_000L, AgnesApi.retryDelayMs(3))
        assertEquals(12_000L, AgnesApi.retryDelayMs(9))

        // 503 · 429 · video_queue_full 이면 재시도 대상
        assertTrue(AgnesApi.isRetryable(503, ""))
        assertTrue(AgnesApi.isRetryable(503, """{"error":{"code":"video_queue_full"}}"""))
        assertTrue(AgnesApi.isRetryable(429, "rate limited"))
        assertTrue(AgnesApi.isRetryable(400, """{"error":{"message":"VIDEO_QUEUE_FULL"}}"""))
        // 그 외 4xx는 재시도하지 않는다
        assertFalse(AgnesApi.isRetryable(400, "bad request"))
        assertFalse(AgnesApi.isRetryable(401, "invalid key"))
        assertFalse(AgnesApi.isRetryable(500, "internal"))

        assertEquals("Agnes 대기열 혼잡 · 3초 후 재시도 (1/3)…", AgnesApi.retryProgressMessage(3, 1))
        assertEquals("Agnes 대기열 혼잡 · 6초 후 재시도 (2/3)…", AgnesApi.retryProgressMessage(6, 2))
        assertEquals("Agnes 대기열 혼잡 · 12초 후 재시도 (3/3)…", AgnesApi.retryProgressMessage(12, 3))

        // AgnesHttpException 판별
        assertTrue(AgnesApi.isCongestion(AgnesHttpException(503, "video_queue_full", "Agnes 서버 오류(503)")))
        assertTrue(AgnesApi.isCongestion(AgnesHttpException(429, "", "한도")))
        assertFalse(AgnesApi.isCongestion(AgnesHttpException(400, "", "형식 오류")))
        assertFalse(AgnesApi.isCongestion(IOException("network")))
    }

    @Test fun agnesRetryBacksOffThreeTimesThenSucceedsWithProgressMessages() = runBlocking {
        val delays = mutableListOf<Long>()
        val messages = mutableListOf<String>()
        var calls = 0
        val result = AgnesRetry.run(
            delayMs = { delays += it },
            onProgress = { messages += it },
        ) {
            calls++
            if (calls <= 3) throw AgnesHttpException(503, """{"error":"video_queue_full"}""", "Agnes 서버 오류(503)")
            "task-ok"
        }
        assertEquals("task-ok", result)
        assertEquals(4, calls) // 첫 시도 + 재시도 3회
        assertEquals(listOf(3_000L, 6_000L, 12_000L), delays)
        assertEquals(
            listOf(
                "Agnes 대기열 혼잡 · 3초 후 재시도 (1/3)…",
                "Agnes 대기열 혼잡 · 6초 후 재시도 (2/3)…",
                "Agnes 대기열 혼잡 · 12초 후 재시도 (3/3)…",
            ),
            messages,
        )
    }

    @Test fun agnesRetryStopsAfterThreeRetriesAndRethrows() = runBlocking {
        val delays = mutableListOf<Long>()
        val messages = mutableListOf<String>()
        var calls = 0
        var thrown: AgnesHttpException? = null
        try {
            AgnesRetry.run(delayMs = { delays += it }, onProgress = { messages += it }) {
                calls++
                throw AgnesHttpException(503, """{"error":{"message":"video_queue_full"}}""", "Agnes 서버 오류(503)")
            }
        } catch (e: AgnesHttpException) {
            thrown = e
        }
        assertTrue("3회 재시도 후 AgnesHttpException 이 전파돼야 한다", thrown != null)
        assertEquals(503, thrown!!.code)
        assertEquals(4, calls)
        assertEquals(3, delays.size)
        assertEquals(listOf(3_000L, 6_000L, 12_000L), delays)
        assertEquals(3, messages.size)
    }

    @Test fun agnesRetryDoesNotRetryNonCongestionErrors() = runBlocking {
        val delays = mutableListOf<Long>()
        val messages = mutableListOf<String>()
        var calls = 0
        var thrown: AgnesHttpException? = null
        try {
            AgnesRetry.run(delayMs = { delays += it }, onProgress = { messages += it }) {
                calls++
                throw AgnesHttpException(400, """{"error":"invalid request"}""", "요청 형식 오류")
            }
        } catch (e: AgnesHttpException) {
            thrown = e
        }
        assertTrue(thrown != null)
        assertEquals(400, thrown!!.code)
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
        assertTrue(messages.isEmpty())
    }

    @Test fun agnesRetryAlsoRetries429ThenSucceeds() = runBlocking {
        val delays = mutableListOf<Long>()
        var calls = 0
        val out = AgnesRetry.run(delayMs = { delays += it }) {
            calls++
            if (calls == 1) throw AgnesHttpException(429, "too many requests", "요청 한도")
            "ok"
        }
        assertEquals("ok", out)
        assertEquals(2, calls)
        assertEquals(listOf(3_000L), delays)
    }

    @Test fun agnesClientWiresRetryAndPreservesExistingRequestFormat() {
        val api = src("src/main/java/com/nexus/agent/agent/AgnesApi.kt")
        assertTrue(api.contains("class AgnesHttpException"))
        assertTrue(api.contains("video_queue_full"))
        assertTrue(api.contains("object AgnesRetry"))
        assertTrue(api.contains("AgnesApi.RETRY_DELAYS_MS"))

        val client = src("src/main/java/com/nexus/agent/agent/AgnesClient.kt")
        assertTrue(client.contains("suspend fun createVideo(req: AgnesVideoRequest, onProgress: (String) -> Unit = {}): AgnesTask"))
        assertTrue(client.contains("AgnesRetry.run(onProgress = onProgress)"))
        assertTrue(client.contains("throw AgnesHttpException(r.code, t, AgnesApi.errorMessage(r.code, t))"))
        // 기존 요청 포맷 유지
        assertTrue(api.contains("const val VIDEOS_URL = \"\$BASE/v1/videos\""))
        assertTrue(api.contains("const val VIDEO_MODEL = \"agnes-video-2.5-flash\""))
        assertTrue(api.contains("\"\$BASE/agnesapi?video_id=\$enc&model_name=\$VIDEO_MODEL\""))
        assertTrue(client.contains("AgnesApi.VIDEOS_URL"))
        assertTrue(client.contains("AgnesApi.videoRetrieveUrl(videoId)"))
    }

    // ─────────── 2. Zhipu CogVideoX-Flash ───────────

    @Test fun zhipuConstantsAndUrlsMatchOfficialSpec() {
        assertEquals("key_zhipu", ZhipuVideoApi.KEY_NAME)
        assertEquals("cogvideox-flash", ZhipuVideoApi.MODEL)
        assertEquals("https://open.bigmodel.cn/api/paas/v4/videos/generations", ZhipuVideoApi.GENERATIONS_URL)
        assertEquals("https://open.bigmodel.cn/api/paas/v4/async-result/abc123", ZhipuVideoApi.resultUrl(" abc123 "))
        assertEquals("https://open.bigmodel.cn/api/paas/v4/async-result/abc123", ZhipuVideoApi.resultUrl("abc123"))
        assertEquals("https://open.bigmodel.cn/usercenter/apikeys", ZhipuVideoApi.KEY_URL)
        // 3~4초 간격 폴링 · 최대 약 180초
        assertTrue(ZhipuVideoApi.POLL_INTERVAL_MS in 3_000L..4_000L)
        assertEquals(3_500L, ZhipuVideoApi.POLL_INTERVAL_MS)
        assertEquals(180_000L, ZhipuVideoApi.POLL_TIMEOUT_MS)

        val headers = ZhipuVideoApi.headers("  zk_test_123  ")
        assertEquals("Bearer zk_test_123", headers["Authorization"])
        assertEquals("application/json", headers["Content-Type"])
    }

    @Test fun zhipuRequestJsonNeverIncludesSizeOrFps() {
        val body = JSONObject(ZhipuVideoApi.requestJson("  a cat running on a beach  "))
        assertEquals("cogvideox-flash", body.getString("model"))
        assertEquals("a cat running on a beach", body.getString("prompt"))
        assertFalse("size 를 보내면 400 이 난다", body.has("size"))
        assertFalse("fps 를 보내면 400 이 난다", body.has("fps"))
        assertFalse("이미지가 없으면 image_url 생략", body.has("image_url"))
        assertEquals(2, body.length())

        val withImage = JSONObject(ZhipuVideoApi.requestJson("달리는 고양이", "https://example.com/frame.jpg"))
        assertEquals("cogvideox-flash", withImage.getString("model"))
        assertEquals("달리는 고양이", withImage.getString("prompt"))
        assertEquals("https://example.com/frame.jpg", withImage.getString("image_url"))
        assertFalse(withImage.has("size"))
        assertFalse(withImage.has("fps"))

        val blankImage = JSONObject(ZhipuVideoApi.requestJson("prompt", "   "))
        assertFalse(blankImage.has("image_url"))
    }

    @Test fun zhipuParseCreateIdAndAsyncResult() {
        assertEquals("task_123", ZhipuVideoApi.parseCreateId("""{"id":"task_123","request_id":"r1"}"""))
        assertEquals("task_456", ZhipuVideoApi.parseCreateId("""{"task_id":" task_456 "}"""))
        assertEquals("", ZhipuVideoApi.parseCreateId("garbage"))
        assertEquals("", ZhipuVideoApi.parseCreateId("""{"message":"no id"}"""))

        // SUCCESS → video_result[0].url
        val ok = ZhipuVideoApi.parseResult(
            """{"model":"cogvideox-flash","id":"task_123","request_id":"r1","task_status":"SUCCESS",
               "video_result":[{"url":"https://cdn.bigmodel.cn/out.mp4","cover_image_url":"https://cdn.bigmodel.cn/cover.jpg"}]}"""
        )
        assertEquals("task_123", ok.id)
        assertEquals("SUCCESS", ok.status)
        assertEquals("https://cdn.bigmodel.cn/out.mp4", ok.url)
        assertEquals("https://cdn.bigmodel.cn/cover.jpg", ok.coverUrl)
        assertEquals("", ok.error)
        assertTrue(ZhipuVideoApi.isDone(ok.status))
        assertFalse(ZhipuVideoApi.isFailed(ok.status))

        // PROCESSING / QUEUED → 아직 진행 중
        val processing = ZhipuVideoApi.parseResult("""{"id":"task_123","task_status":"PROCESSING"}""")
        assertEquals("PROCESSING", processing.status)
        assertFalse(ZhipuVideoApi.isDone(processing.status))
        assertFalse(ZhipuVideoApi.isFailed(processing.status))
        val queued = ZhipuVideoApi.parseResult("""{"id":"task_123","task_status":"QUEUED"}""")
        assertEquals("QUEUED", queued.status)
        assertFalse(ZhipuVideoApi.isDone(queued.status))
        assertFalse(ZhipuVideoApi.isFailed(queued.status))

        // FAIL → 오류 메시지
        val fail = ZhipuVideoApi.parseResult(
            """{"id":"task_123","task_status":"FAIL","error":{"code":"1301","message":"content policy violation"}}"""
        )
        assertEquals("FAIL", fail.status)
        assertTrue(ZhipuVideoApi.isFailed(fail.status))
        assertEquals("content policy violation", fail.error)
        assertFalse(ZhipuVideoApi.isDone(fail.status))

        val failString = ZhipuVideoApi.parseResult("""{"task_status":"FAIL","error":"quota exceeded"}""")
        assertEquals("quota exceeded", failString.error)

        val broken = ZhipuVideoApi.parseResult("not json")
        assertTrue(ZhipuVideoApi.isFailed(broken.status))
        assertTrue(broken.error.contains("응답을 해석할 수 없음"))

        // HTTP 오류 안내문
        assertTrue(ZhipuVideoApi.errorMessage(400, """{"error":{"message":"size not supported"}}""").contains("size not supported"))
        assertTrue(ZhipuVideoApi.errorMessage(401, "").contains("Zhipu API 키"))
        assertTrue(ZhipuVideoApi.errorMessage(429, "").contains("한도"))
        assertTrue(ZhipuVideoApi.errorMessage(500, "oops").contains("서버 오류"))
    }

    @Test fun zhipuClientSourceWiresOfficialEndpointsAndNoSizeFps() {
        val s = src("src/main/java/com/nexus/agent/agent/ZhipuVideoClient.kt")
        assertTrue(s.contains("class ZhipuVideoClient"))
        assertTrue(s.contains("ZhipuVideoApi.GENERATIONS_URL"))
        assertTrue(s.contains("ZhipuVideoApi.resultUrl(id)"))
        assertTrue(s.contains(".header(\"Authorization\", headers.getValue(\"Authorization\"))"))
        assertTrue(s.contains("ZhipuVideoApi.requestJson(prompt, imageUrl)"))
        assertTrue(s.contains("suspend fun waitForVideo("))
        assertTrue(s.contains("ZhipuVideoApi.POLL_INTERVAL_MS"))
        assertTrue(s.contains("ZhipuVideoApi.POLL_TIMEOUT_MS"))
        assertTrue(s.contains("ZhipuVideoApi.isDone(last.status) || ZhipuVideoApi.isFailed(last.status)"))
        assertTrue(s.contains("suspend fun download(url: String, dest: File)"))
        // 공식 스펙 상수
        assertTrue(s.contains("https://open.bigmodel.cn/api/paas/v4"))
        assertTrue(s.contains("\"cogvideox-flash\""))
        assertTrue(s.contains("\"key_zhipu\""))
        assertTrue(s.contains("https://open.bigmodel.cn/usercenter/apikeys"))
    }

    // ─────────── 3. 동영상 라우팅 · 설정 스냅샷 ───────────

    @Test fun videoRoutingValidEngineAndLabels() {
        assertEquals("auto", VideoRouting.AUTO)
        assertEquals("agnes", VideoRouting.AGNES)
        assertEquals("zhipu", VideoRouting.ZHIPU)
        assertEquals("auto", VideoRouting.validEngine(null))
        assertEquals("auto", VideoRouting.validEngine(""))
        assertEquals("auto", VideoRouting.validEngine("garbage"))
        assertEquals("auto", VideoRouting.validEngine(" AUTO "))
        assertEquals("agnes", VideoRouting.validEngine("Agnes"))
        assertEquals("zhipu", VideoRouting.validEngine(" ZHIPU "))

        val labels = VideoRouting.OPTIONS.map { it.label }
        assertEquals(listOf("자동 폴백", "Agnes만", "Zhipu만"), labels)
        assertEquals(listOf("auto", "agnes", "zhipu"), VideoRouting.OPTIONS.map { it.id })
        assertEquals("자동 폴백", VideoRouting.engineLabel("auto"))
        assertEquals("Agnes AI", VideoRouting.engineLabel("agnes"))
        assertEquals("Zhipu CogVideoX-Flash", VideoRouting.engineLabel("zhipu"))
        assertEquals("Agnes만", VideoRouting.optionLabel("agnes"))
        assertEquals("Zhipu만", VideoRouting.optionLabel("zhipu"))
    }

    @Test fun videoRoutingPlanAndFallbackRules() {
        // auto: Agnes 우선 → Zhipu 폴백
        assertEquals(listOf("agnes", "zhipu"), VideoRouting.plan("auto", hasAgnes = true, hasZhipu = true))
        assertEquals(listOf("agnes"), VideoRouting.plan("auto", hasAgnes = true, hasZhipu = false))
        // Agnes 키 없음 → Zhipu 폴백
        assertEquals(listOf("zhipu"), VideoRouting.plan("auto", hasAgnes = false, hasZhipu = true))
        assertTrue(VideoRouting.plan("auto", hasAgnes = false, hasZhipu = false).isEmpty())

        // Agnes만 / Zhipu만
        assertEquals(listOf("agnes"), VideoRouting.plan("agnes", hasAgnes = true, hasZhipu = true))
        assertTrue("Agnes만 선택 시 Zhipu 로 폴백하지 않는다", VideoRouting.plan("agnes", hasAgnes = false, hasZhipu = true).isEmpty())
        assertEquals(listOf("zhipu"), VideoRouting.plan("zhipu", hasAgnes = true, hasZhipu = true))
        assertTrue("Zhipu만 선택 시 Agnes 키가 있어도 Agnes 를 쓰지 않는다", VideoRouting.plan("zhipu", hasAgnes = true, hasZhipu = false).isEmpty())

        // 폴백 조건: auto 이고 Zhipu 키가 있을 때만
        assertTrue(VideoRouting.shouldFallbackToZhipu("auto", hasZhipu = true))
        assertFalse(VideoRouting.shouldFallbackToZhipu("auto", hasZhipu = false))
        assertFalse(VideoRouting.shouldFallbackToZhipu("agnes", hasZhipu = true))
        assertFalse(VideoRouting.shouldFallbackToZhipu("zhipu", hasZhipu = true))
        assertFalse(VideoRouting.shouldFallbackToZhipu(null, hasZhipu = false))

        // 요구된 안내 문구 그대로
        assertEquals(
            "Agnes 대기열 혼잡(503)으로 무료 Zhipu CogVideoX-Flash로 전환 생성합니다.",
            VideoRouting.AGNES_CONGESTED_FALLBACK_MESSAGE,
        )
        assertEquals(
            "현재 Agnes 무료 대기열이 꽉 찼습니다(503). 잠시 후 다시 시도하거나 설정에서 무료 Zhipu 키를 넣으면 자동 폴백됩니다.",
            VideoRouting.AGNES_CONGESTED_NO_KEY_MESSAGE,
        )
        assertEquals(VideoRouting.AGNES_CONGESTED_FALLBACK_MESSAGE, VideoRouting.congestionMessage(hasZhipu = true))
        assertEquals(VideoRouting.AGNES_CONGESTED_NO_KEY_MESSAGE, VideoRouting.congestionMessage(hasZhipu = false))
        assertEquals(VideoRouting.AGNES_CONGESTED_FALLBACK_MESSAGE, VideoRouting.fallbackMessage(congested = true, hasAgnesKey = true))
        assertEquals(VideoRouting.AGNES_FAILED_FALLBACK_MESSAGE, VideoRouting.fallbackMessage(congested = false, hasAgnesKey = true))
        assertEquals(VideoRouting.NO_AGNES_KEY_FALLBACK_MESSAGE, VideoRouting.fallbackMessage(congested = false, hasAgnesKey = false))
    }

    @Test fun videoEngineSettingsSnapshotRoundTrip() {
        assertEquals("auto", SettingsSnapshot().videoEngine)

        val snap = SettingsSnapshot(videoEngine = "zhipu")
        assertTrue(snap.settingsJson().contains("\"videoEngine\":\"zhipu\""))
        val back = SettingsSnapshot.fromSettingsJson(snap.settingsJson(), emptyMap())!!
        assertEquals("zhipu", back.videoEngine)

        assertEquals("agnes", SettingsSnapshot.fromSettingsJson("""{"videoEngine":" AGNES "}""", emptyMap())!!.videoEngine)
        assertEquals("auto", SettingsSnapshot.fromSettingsJson("""{}""", emptyMap())!!.videoEngine)
        assertEquals("auto", SettingsSnapshot(videoEngine = "unknown").sanitized().videoEngine)
        // 구버전 스냅샷·병합
        val merged = SettingsSync.merge(SettingsSnapshot(), 10L, SettingsSnapshot(videoEngine = "zhipu"), 20L)
        assertEquals("zhipu", merged.videoEngine)
        val keptLocal = SettingsSync.merge(SettingsSnapshot(videoEngine = "agnes"), 30L, SettingsSnapshot(videoEngine = "zhipu"), 20L)
        assertEquals("agnes", keptLocal.videoEngine)

        val cloud = src("src/main/java/com/nexus/agent/data/CloudLogic.kt")
        assertTrue(cloud.contains("val videoEngine: String = com.nexus.agent.agent.VideoRouting.AUTO"))
        assertTrue(cloud.contains(".put(\"videoEngine\", videoEngine)"))
        assertTrue(cloud.contains("videoEngine = com.nexus.agent.agent.VideoRouting.validEngine(videoEngine)"))
        assertTrue(cloud.contains("o.optString(\"videoEngine\""))

        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("var videoEngine: String"))
        assertTrue(settings.contains("\"video_engine\""))
        assertTrue(settings.contains("videoEngine = videoEngine"))
        assertTrue(settings.contains("e.putString(\"video_engine\", c.videoEngine)"))
        assertTrue(SettingsSourceCheck.containsVideoEngine(settings))
    }

    @Test fun videoRouterSourceWiresFallbackRetryAndPromptExpansion() {
        val router = src("src/main/java/com/nexus/agent/agent/VideoRouter.kt")
        assertTrue(router.contains("class VideoRouter"))
        assertTrue(router.contains("app.agnes.createVideo(req) { msg -> onStatus(msg) }"))
        assertTrue(router.contains("app.agnes.waitForVideo(vid)"))
        assertTrue(router.contains("zhipu.createVideo(req.prompt, image)"))
        assertTrue(router.contains("zhipu.waitForVideo(id)"))
        assertTrue(router.contains("zhipu.download(url, dest)"))
        assertTrue(router.contains("VideoRouting.shouldFallbackToZhipu(chosen, hasZhipu)"))
        assertTrue(router.contains("if (step == VideoRouting.AGNES && congested && !hasZhipu)"))
        assertTrue(router.contains("VideoRouting.AGNES_CONGESTED_NO_KEY_MESSAGE"))
        assertTrue(router.contains("VideoRouting.fallbackMessage(congested, hasAgnes)"))
        assertTrue(router.contains("imageRouter.translateForVideo(req.prompt)"))
        assertTrue(router.contains("val workReq = req.copy(prompt = expanded)"))

        val agent = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(agent.contains("app.videoRouter.generate(AgnesVideoRequest(prompt, sec, aspect, VideoMode.TEXT), tmp)"))
        assertTrue(agent.contains("app.videoRouter.hasAgnes() && !app.videoRouter.hasZhipu()"))
        assertTrue(agent.contains("app.imageRouter.generate(prompt, ratio, model, engine = engine)"))

        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var zhipu: ZhipuVideoClient"))
        assertTrue(app.contains("lateinit var videoRouter: VideoRouter"))
        assertTrue(app.contains("videoRouter = VideoRouter(this, zhipu)"))

        val media = src("src/main/java/com/nexus/agent/ui/MediaScreens.kt")
        // 1.0.36 — 동영상 생성은 대화형 VideoChatRunner 로 옮겨졌다
        val videoChatSrc = src("src/main/java/com/nexus/agent/agent/VideoChat.kt")
        assertTrue(videoChatSrc.contains("app.videoRouter.generate(req, dest"))
        assertTrue(media.contains("VideoRouting.OPTIONS.forEach"))
        assertTrue(media.contains("app.settings.videoEngine = o.id"))
        assertTrue(media.contains("app.zhipu.hasKey()"))

        val hub = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")
        assertTrue(hub.contains("Zhipu CogVideoX-Flash (무료 폴백)"))
        assertTrue(hub.contains("ZhipuVideoApi.KEY_NAME"))
        assertTrue(hub.contains("withContext(Dispatchers.IO) { app.secure.put(ZhipuVideoApi.KEY_NAME, v) }"))
        assertTrue(hub.contains("Zhipu 키 발급"))
        assertTrue(hub.contains("ZhipuVideoApi.KEY_URL"))
        assertTrue(hub.contains("VideoRouting.OPTIONS.forEach"))
        assertTrue(hub.contains("SlimChip(o.label, on) { app.settings.videoEngine = o.id }"))
    }

    // ─────────── 4. 시각적 외형 묘사 프롬프트 확장 ───────────

    @Test fun translateSystemInstructsVisualAppearanceExpansion() {
        val sys = ImagePromptHelper.TRANSLATE_SYSTEM
        assertTrue(sys.contains("30 to 80 words"))
        assertTrue(sys.contains("VISUAL APPEARANCE"))
        assertTrue(sys.contains("proper noun"))
        // 일반 이미지/동영상 AI 가 고유명사를 모른다는 점과 외형 요소를 명시
        assertTrue(sys.contains("Cloudflare FLUX"))
        assertTrue(sys.contains("Pollinations"))
        assertTrue(sys.contains("Agnes"))
        assertTrue(sys.contains("Zhipu"))
        assertTrue(sys.contains("body shape"))
        assertTrue(sys.contains("colors"))
        assertTrue(sys.contains("patterns"))
        assertTrue(sys.contains("accessories"))
        assertTrue(sys.contains("expression"))
        assertTrue(sys.contains("pose"))
        assertTrue(sys.contains("mood"))
        // 블래키 예시 외형 묘사
        assertTrue(sys.contains("Umbreon-like"))
        assertTrue(sys.contains("yellow circular rings"))
        assertTrue(sys.contains("crimson eyes"))

        val videoSys = ImagePromptHelper.VIDEO_TRANSLATE_SYSTEM
        assertTrue(videoSys.contains(ImagePromptHelper.TRANSLATE_SYSTEM))
        assertTrue(videoSys.contains("VIDEO"))
        assertTrue(videoSys.contains("motion"))
        assertTrue(videoSys.contains("camera movement"))
    }

    @Test fun visualExpansionsFallbackUnpacksProperNounsIntoAppearance() {
        // 블래키 → 고유명사 이름만 쓰지 않고 외형 묘사로 풀어 쓴다
        val desc = ImagePromptHelper.VISUAL_EXPANSIONS.first { it.first == "블래키" }.second
        assertTrue(desc.contains("Umbreon-like"))
        assertTrue(desc.contains("black"))
        assertTrue(desc.contains("yellow circular rings"))
        assertTrue(desc.contains("crimson eyes"))
        assertTrue(desc.contains("long ears"))

        val out = ImagePromptHelper.fallbackTranslate("블래키 그려줘")
        assertTrue(out.contains("Umbreon-like"))
        assertTrue(out.contains("yellow circular rings"))
        assertTrue(out.contains("crimson eyes"))
        assertTrue(out.contains(ImagePromptHelper.QUALITY_SUFFIX))
        assertFalse("한글이 남으면 안 된다", ImagePromptHelper.needsTranslation(out))
        assertFalse(out.contains("그려"))

        // 영문 고유명사도 외형 묘사로 확장 (대소문자 무시)
        val en = ImagePromptHelper.expandProperNouns("umbreon running in a moonlit forest")
        assertTrue(en.contains("Umbreon-like"))
        assertTrue(en.contains("yellow circular rings"))
        assertFalse(en.contains("umbreon running"))

        val other = ImagePromptHelper.fallbackTranslate("피카츄가 노란 전기 내뿜는 모습")
        assertTrue(other.contains("Pikachu-like"))
        assertTrue(other.contains("red circular cheeks"))

        // 동영상용은 움직임·카메라 무브 문구가 붙는다
        val vid = ImagePromptHelper.fallbackTranslate("블래키 달리는 영상", forVideo = true)
        assertTrue(vid.contains("Umbreon-like"))
        assertTrue(vid.contains(ImagePromptHelper.VIDEO_MOTION_SUFFIX))
        assertFalse(ImagePromptHelper.needsTranslation(vid))

        // 모르는 일반 단어·평문은 그대로 (기존 동작 유지)
        assertEquals("a cute cat, detailed fur", ImagePromptHelper.expandProperNouns("a cute cat, detailed fur"))
        assertEquals("cat, ${ImagePromptHelper.QUALITY_SUFFIX}", ImagePromptHelper.fallbackTranslate("고양이 그려줘"))
        assertEquals(ImagePromptHelper.DEFAULT_PROMPT, ImagePromptHelper.fallbackTranslate(""))
        assertEquals("a cute cat", ImagePromptHelper.usableTranslation("Image prompt: \"a cute cat\""))
        assertFalse(ImagePromptHelper.needsTranslation(out))
    }

    @Test fun imageAndVideoPipelinesApplyVisualExpansionBeforeEveryEngine() {
        val img = src("src/main/java/com/nexus/agent/ai/FreeImageClient.kt")
        assertTrue(img.contains("const val VIDEO_TRANSLATE_SYSTEM"))
        assertTrue(img.contains("const val VIDEO_MOTION_SUFFIX"))
        assertTrue(img.contains("val VISUAL_EXPANSIONS: List<Pair<String, String>>"))
        assertTrue(img.contains("fun expandProperNouns(text: String): String"))
        assertTrue(img.contains("s = expandProperNouns(s)"))
        assertTrue(img.contains("suspend fun translateForVideo(prompt: String): String"))
        assertTrue(img.contains("translateWithChatAi(p, forVideo = true)"))
        assertTrue(img.contains("if (forVideo) ImagePromptHelper.VIDEO_TRANSLATE_SYSTEM else ImagePromptHelper.TRANSLATE_SYSTEM"))
        // 이미지 라우터: 번역된 effectivePrompt 가 나노바나나·Cloudflare·Pollinations 모두에 들어간다
        assertTrue(img.contains("val effectivePrompt = translatePromptIfNeeded(prompt)"))
        assertTrue(img.contains("nano.generateImage(effectivePrompt, aspectRatio, model, refImages)"))
        assertTrue(img.contains("free.generateCloudflare(effectivePrompt, aspectRatio)"))
        assertTrue(img.contains("free.generatePollinations(effectivePrompt, aspectRatio)"))
        assertTrue(img.contains("return ImagePromptHelper.expandProperNouns(p)"))

        // 동영상 라우터: Agnes·Zhipu 모두 확장된 workReq.prompt 를 쓴다
        val router = src("src/main/java/com/nexus/agent/agent/VideoRouter.kt")
        assertTrue(router.contains("val expanded = imageRouter.translateForVideo(req.prompt)"))
        assertTrue(router.contains("val workReq = req.copy(prompt = expanded)"))
        assertTrue(router.contains("generateAgnes(workReq, dest, onStatus"))
        assertTrue(router.contains("generateZhipu(workReq, dest, onStatus"))

        // Prompt.kt 도구 설명 (SYSTEM · restrictSystem 재구성 경로 모두)
        val promptSrc = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
        assertTrue(promptSrc.contains("prompt는 반드시 구체적인 영어로 작성할 것"))
        assertTrue(promptSrc.contains("시각적 외형 묘사"))
        assertTrue(promptSrc.contains("30~80단어"))
        assertTrue(promptSrc.contains("make_video"))
        assertTrue(promptSrc.contains("Zhipu CogVideoX-Flash 자동 폴백"))
        val system = Prompt.SYSTEM
        assertTrue(system.contains("prompt는 반드시 구체적인 영어로 작성할 것"))
        assertTrue(system.contains("시각적 외형 묘사"))
        assertTrue(system.contains("30~80단어"))
        assertTrue(system.contains("generate_image{\"prompt\",\"ratio\",\"model\"}"))
        val restricted = Prompt.restrictSystem(
            Prompt.SYSTEM,
            GemPermissions(webSearch = true, deviceControl = false, fileCreate = false, schedule = false, remoteControl = false, mediaGen = true),
        )
        assertTrue(restricted.contains("시각적 외형 묘사"))
        assertTrue(restricted.contains("30~80단어"))
        assertTrue(restricted.contains("Zhipu CogVideoX-Flash"))
    }

    // ─────────── 5. 버전 ───────────

    @Test fun versionBumpedTo133() {
        // 1.0.34 에서 현재 버전은 34 로 올라갔다 — 이 테스트는 1.0.33 이력이 README 에 남아 있는지만 확인한다
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 33 이상이어야 한다", code >= 33)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.33"))
    }
}

/** Settings.kt 소스에 videoEngine getter/setter · 스냅샷 적용이 모두 있는지 보조 검사 */
private object SettingsSourceCheck {
    fun containsVideoEngine(settingsSrc: String): Boolean =
        settingsSrc.contains("get() = com.nexus.agent.agent.VideoRouting.validEngine") &&
            settingsSrc.contains("putString(\"video_engine\"") &&
            settingsSrc.contains("videoEngine = videoEngine") &&
            settingsSrc.contains("e.putString(\"video_engine\", c.videoEngine)")
}
