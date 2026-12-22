package com.nexus.agent

import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.LocalAiPresets
import com.nexus.agent.ai.LocalLlmClient
import com.nexus.agent.ai.ModelInfo
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.LocalModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.40 —
 * ① 태블릿 온디바이스 로컬 AI (MediaPipe tasks-genai · LocalLlmClient · LocalModelStore · 100% 오프라인)
 * ② 로컬 모델 카탈로그(무로그인 공개 .task URL · gated 안내) · 파일/경로 검증 · 다운로드/가져오기 UI
 * ③ local-ondevice 제공업체 라우팅 통합 (ModelCatalog · ModelRouter · NexusApp · Settings · 체인)
 * ④ PC 로컬 AI (Ollama 11434 · LM Studio 1234) 프리셋 · 주소 보정 · /v1/models 파싱 · [저장] UI
 * ⑤ 버전 40
 */
class Version140Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun storeSrc() = src("src/main/java/com/nexus/agent/data/LocalModelStore.kt")
    private fun clientSrc() = src("src/main/java/com/nexus/agent/ai/LocalLlmClient.kt")
    private fun localAiSrc() = src("src/main/java/com/nexus/agent/ai/LocalAi.kt")
    private fun providersSrc() = src("src/main/java/com/nexus/agent/ai/Providers.kt")
    private fun catalogSrc() = src("src/main/java/com/nexus/agent/ai/ModelCatalog.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")
    private fun modelsSrc() = src("src/main/java/com/nexus/agent/ui/ModelsScreen.kt")
    private fun hubSrc() = src("src/main/java/com/nexus/agent/ui/SettingsHub.kt")

    // ─────────── 1. 온디바이스 모델 카탈로그 ───────────

    @Test fun localModelCatalogHasVerifiedPublicModelsAndGatedGuide() {
        val catalog = LocalModelStore.CATALOG
        assertTrue("추천 로컬 모델 카탈로그가 비어 있으면 안 된다", catalog.size >= 3)
        assertEquals("id 는 중복 없어야 한다", catalog.size, catalog.map { it.id }.toSet().size)
        assertEquals("파일 이름도 중복 없어야 한다", catalog.size, catalog.map { it.fileName }.toSet().size)

        val publicDirect = catalog.filter { it.url.isNotBlank() }
        assertTrue("무로그인 공개 다운로드 모델이 2개 이상 있어야 한다", publicDirect.size >= 2)
        publicDirect.forEach { p ->
            assertTrue("공개 URL 은 https 여야 한다: ${p.url}", p.url.startsWith("https://"))
            assertTrue("공개 URL 은 Hugging Face 여야 한다: ${p.url}", p.url.contains("huggingface.co/"))
            assertTrue("공개 URL 끝은 모델 파일 이름과 같아야 한다: ${p.url}", p.url.endsWith(p.fileName))
            assertTrue("모델은 지원 확장자여야 한다: ${p.fileName}", LocalModelStore.isSupportedFile(p.fileName))
            assertTrue("크기 표시가 있어야 한다: ${p.label}", p.sizeMb >= 50)
            assertFalse("공개 모델은 gated 가 아니다: ${p.label}", p.gated)
            assertTrue("설명이 있어야 한다", p.note.isNotBlank())
        }
        // 추천 모델은 정확히 1개 — 1.0.41 부터는 Gemma 4 E2B(2.3GB)가 1순위 추천이고,
        // 가벼운 대안(Qwen2.5 0.5B)이 함께 남아 있다
        val rec = catalog.filter { it.recommended }
        assertEquals(1, rec.size)
        assertEquals("gemma-4-e2b", rec.first().id)
        assertTrue("용량 적은 대안 모델이 함께 있어야 한다", catalog.any { it.id == "qwen25_05b" && !it.recommended && it.sizeMb < 600 })

        // 라이선스 동의가 필요한 Gemma 는 직접 URL 없이 공식 페이지 링크만 제공
        val gated = catalog.filter { it.gated }
        assertTrue("gated 모델 안내가 있어야 한다", gated.isNotEmpty())
        gated.forEach { p ->
            assertTrue("gated 모델은 직접 URL 을 두지 않는다", p.url.isBlank())
            assertTrue("gated 모델은 공식 페이지 링크가 있어야 한다", p.pageUrl.startsWith("https://"))
            assertTrue(p.pageUrl.contains("huggingface.co/"))
        }
        // Qwen2.5 0.5B 추천 모델의 실제 검증된 URL
        val qwen = LocalModelStore.presetById("qwen25_05b")
        assertNotNull(qwen)
        assertEquals(
            "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            qwen!!.url,
        )
        assertEquals("qwen25_15b", LocalModelStore.presetById("qwen25_15b")?.id)
        assertEquals("smollm_135m", LocalModelStore.presetById("smollm_135m")?.id)
        assertNull(LocalModelStore.presetById("없는모델"))
    }

    // ─────────── 2. 파일 이름 · 확장자 · 경로/용량 검증 ───────────

    @Test fun localModelStoreHelpersValidateNamesAndFiles() {
        assertTrue(LocalModelStore.isSupportedFile("gemma.task"))
        assertTrue(LocalModelStore.isSupportedFile("MODEL.TASK"))
        assertTrue(LocalModelStore.isSupportedFile("gemma-4.litertlm"))
        assertTrue(LocalModelStore.isSupportedFile("phi.bin"))
        assertFalse(LocalModelStore.isSupportedFile("model.gguf"))
        assertFalse(LocalModelStore.isSupportedFile("notes.txt"))
        assertFalse(LocalModelStore.isSupportedFile(""))

        // 경로 문자·공백·특수문자를 걷어내고 이름만 남긴다
        val safe = LocalModelStore.safeName("../../evil name?.task")
        assertFalse(safe.contains("/"))
        assertFalse(safe.contains("?"))
        assertFalse(safe.contains(".."))
        assertEquals("evil_name_.task", safe)
        assertEquals("model.task", LocalModelStore.safeName("   "))
        assertEquals("file.task", LocalModelStore.safeName("sub_dir\\file.task"))

        assertEquals("547MB", LocalModelStore.formatMb(547L * 1024 * 1024))
        assertEquals("1.6GB", LocalModelStore.formatMb((1.6 * 1024 * 1024 * 1024).toLong()))
        assertEquals("167MB", LocalModelStore.formatMb(167L * 1024 * 1024))

        // validateModel: 통과하면 null, 문제가 있으면 한국어 이유
        assertNull(LocalModelStore.validateModel("/data/local_models/qwen.task", 547L * 1024 * 1024))
        val empty = LocalModelStore.validateModel("", 0)
        assertNotNull(empty)
        assertTrue(empty!!.contains("선택"))
        val missing = LocalModelStore.validateModel("/data/x.task", -1)
        assertNotNull(missing)
        assertTrue(missing!!.contains("찾을 수 없"))
        val badExt = LocalModelStore.validateModel("/data/x.gguf", 500L * 1024 * 1024)
        assertNotNull(badExt)
        assertTrue(badExt!!.contains("지원하지 않는"))
        val tooSmall = LocalModelStore.validateModel("/data/x.task", 10)
        assertNotNull(tooSmall)
        assertTrue(tooSmall!!.contains("너무 작"))

        // 상수 확인 (다운로드 임시 파일 · 최소 크기)
        assertEquals(".part", LocalModelStore.PART_SUFFIX)
        assertEquals(1024L * 1024L, LocalModelStore.MIN_MODEL_BYTES)
        assertEquals(listOf(".task", ".litertlm", ".bin"), LocalModelStore.ALLOWED_EXTENSIONS)
    }

    // ─────────── 3. LocalLlmClient 프롬프트 · 타임아웃 · 미설치 방어 ───────────

    @Test fun localLlmClientBuildsPromptClipsAndValidatesMissingModel() {
        assertEquals("시스템\n\n질문", LocalLlmClient.buildPrompt("시스템", "질문", json = false))
        val withJson = LocalLlmClient.buildPrompt("시스템", "질문", json = true)
        assertTrue(withJson.startsWith("시스템\n\n질문"))
        assertTrue(withJson.contains("[출력 형식]"))
        assertTrue(withJson.contains("JSON 객체 하나만"))

        // 긴 프롬프트는 앞(시스템)·뒤(최신 질문)를 남기고 가운데를 줄인다
        val long = "HEAD" + "가".repeat(5000) + "TAIL"
        val clipped = LocalLlmClient.clipPrompt(long, 300)
        assertTrue(clipped.length <= 300)
        assertTrue(clipped.startsWith("HEAD"))
        assertTrue(clipped.endsWith("TAIL"))
        assertTrue(clipped.contains("\n…\n"))
        assertEquals("짧은 글", LocalLlmClient.clipPrompt("짧은 글", 300))

        // 빌드 결과 프롬프트는 항상 상한 이하
        val hugeUser = "질문".repeat(3000)
        assertTrue(LocalLlmClient.buildPrompt("시스템", hugeUser, json = true).length <= LocalLlmClient.MAX_PROMPT_CHARS)

        // 미설치/오류 메시지는 친절한 한국어 안내여야 한다
        assertTrue(LocalLlmClient.MISSING_MODEL_MESSAGE.contains("온디바이스"))
        assertTrue(LocalLlmClient.MISSING_MODEL_MESSAGE.contains(".task"))
        assertTrue(LocalLlmClient.MISSING_MODEL_MESSAGE.contains("파일 선택"))

        // 온디바이스는 첫 로드·생성이 느려 타임아웃을 최소 4분으로 늘린다
        assertEquals(240_000L, LocalLlmClient.localTimeout(60_000L))
        assertEquals(300_000L, LocalLlmClient.localTimeout(300_000L))
        assertEquals(1024, LocalLlmClient.MAX_TOKENS)

        // MediaPipe tasks-genai 를 실제로 쓰고 close() 로 정리한다 (소스 불변식)
        val c = clientSrc()
        val svc = src("src/main/java/com/nexus/agent/ai/LocalAiService.kt")
        assertTrue(svc.contains("import com.google.mediapipe.tasks.genai.llminference.LlmInference"))
        assertTrue(svc.contains("LlmInference.createFromOptions("))
        assertTrue(svc.contains("LlmInferenceOptions.builder()"))
        assertTrue(svc.contains(".setModelPath(path)"))
        assertTrue(svc.contains("generateResponseAsync"))
        assertTrue(svc.contains("fun closeEngines()"))
        assertTrue(c.contains("mutex.withLock"))
        assertTrue(c.contains("withContext(Dispatchers.IO)"))
        assertTrue(c.contains("LocalModelStore.validateModel("))
        assertTrue(c.contains("MISSING_MODEL_MESSAGE"))
        assertTrue(c.contains("class LocalLlmClient(private val app: NexusApp) : LlmClient"))
        // 예전 엔진이 있으면 같은 경로일 때 재사용한다
        assertTrue(svc.contains("if (loadedKey != key || mediaPipe == null)"))
        // 의존성 버전이 build.gradle.kts 에 들어 있다
        val gradle = src("build.gradle.kts")
        assertTrue(gradle.contains("com.google.mediapipe:tasks-genai:0.10.35"))
    }

    // ─────────── 4. local-ondevice 라우팅 통합 ───────────

    @Test fun localOnDeviceProviderIntegratesWithCatalogAndRouter() {
        val p = Providers.localOnDeviceProvider(listOf(ModelInfo("qwen.task", "Qwen", free = true)))
        assertEquals(Providers.LOCAL_ONDEVICE_ID, p.id)
        assertEquals("local-ondevice", p.id)
        assertFalse("로컬 AI 는 API 키가 필요 없다", p.needsKey)
        assertEquals(1, p.defaultModels.size)
        assertEquals("qwen.task", p.defaultModels.first().id)
        assertTrue(p.name.contains("온디바이스"))
        assertTrue(p.freeNote.contains("API 키 없이"))
        // 비전 추정은 로컬에서 항상 false (파일 이름의 qwen4/vl 등에 속지 않는다)
        assertFalse(Providers.guessVision(Providers.LOCAL_ONDEVICE_ID, "qwen4-vl-9b.task"))
        assertFalse(p.defaultModels.first().vision)

        // 설정 저장 키
        val st = settingsSrc()
        assertTrue(st.contains("var localModelPath: String"))
        assertTrue(st.contains("putString(\"local_model_path\""))
        assertTrue(st.contains("var localModelName: String"))
        assertTrue(st.contains("putString(\"local_model_name\""))
        assertTrue(st.contains(".apply(); bump()"))

        // 카탈로그: 로컬 제공업체를 항상 포함하고 전용 클라이언트·모델 존재 여부로 라우팅한다
        val cat = catalogSrc()
        assertTrue(cat.contains("Providers.localOnDeviceProvider(app.localModels.modelInfos())"))
        assertTrue(cat.contains("p.id == Providers.LOCAL_ONDEVICE_ID -> app.localLlm"))
        assertTrue(cat.contains("app.localModels.resolveReadyFile(app.settings.localModelPath, app.settings.localModelName) != null"))
        assertTrue(cat.contains("if (providerId == Providers.LOCAL_ONDEVICE_ID) return app.localModels.modelInfos()"))
        assertTrue(cat.contains("providersLocalVersion"))

        // 라우터: 온디바이스 타임아웃 확장 + local:// prewarm 제외
        val r = routerSrc()
        assertTrue(r.contains("LocalLlmClient.localTimeout(timeoutMs)"))
        assertTrue(r.contains("item.providerId == Providers.LOCAL_ONDEVICE_ID"))
        assertTrue(r.contains("startsWith(\"http\")"))

        // 앱 초기화 순서: localModels/localLlm 이 catalog 보다 먼저 만들어진다
        val a = appSrc()
        assertTrue(a.contains("lateinit var localModels: LocalModelStore"))
        assertTrue(a.contains("lateinit var localLlm: LocalLlmClient"))
        assertTrue(a.indexOf("localModels = LocalModelStore(this)") in 0 until a.indexOf("catalog = ModelCatalog(this)"))
        assertTrue(a.indexOf("localLlm = LocalLlmClient(this)") in 0 until a.indexOf("catalog = ModelCatalog(this)"))

        // 체인에 자동 추가/제거 (순수 함수)
        val cur = listOf(ChainItem("gemini", "gemini-flash-latest", vision = true))
        val added = LocalModelStore.mergedChain(cur, "qwen.task")
        assertEquals(2, added.size)
        assertEquals(ChainItem(Providers.LOCAL_ONDEVICE_ID, "qwen.task", vision = false), added.last())
        assertTrue(added.last().enabled)
        // 이미 있는데 꺼져 있으면 켜기만 하고 중복 추가하지 않는다
        val off = cur + ChainItem(Providers.LOCAL_ONDEVICE_ID, "qwen.task", vision = false, enabled = false)
        val reEnabled = LocalModelStore.mergedChain(off, "qwen.task")
        assertEquals(2, reEnabled.size)
        assertTrue(reEnabled.last().enabled)
        assertEquals(cur, LocalModelStore.removedChain(added, "qwen.task"))
        assertEquals(cur, LocalModelStore.mergedChain(cur, ""))

        // 스마트 모델 배정 정렬에도 문제없이 통과한다
        val ordered = ModelSkills.order(added, TaskDomain.CODING)
        assertEquals(2, ordered.size)
        assertTrue(ordered.any { it.providerId == Providers.LOCAL_ONDEVICE_ID })

        // 설정 화면 체인·단일 모델에서도 로컬 항목을 수정할 수 있다 (소스 불변식)
        val m = modelsSrc()
        assertTrue(m.contains("LocalModelStore.registerChainModel(app.settings, f.name)"))
        assertTrue("ModelsScreen 은 일반 제공업체 카드에서 로컬 AI 를 뺀다", m.contains("filter { it.id != Providers.LOCAL_ONDEVICE_ID }"))
    }

    // ─────────── 5. PC 로컬 AI (Ollama · LM Studio) ───────────

    @Test fun pcLocalAiPresetsResolveAddressesAndParseModels() {
        val presets = LocalAiPresets.presets
        assertEquals(2, presets.size)
        assertEquals("Ollama (11434)", presets.first { it.id == LocalAiPresets.OLLAMA }.label)
        assertEquals("LM Studio (1234)", presets.first { it.id == LocalAiPresets.LMSTUDIO }.label)
        assertEquals(11434, LocalAiPresets.portFor(LocalAiPresets.OLLAMA))
        assertEquals(1234, LocalAiPresets.portFor(LocalAiPresets.LMSTUDIO))
        assertEquals(11434, LocalAiPresets.OLLAMA_PORT)
        assertEquals(1234, LocalAiPresets.LMSTUDIO_PORT)

        // 주소 보정: 스킴·프리셋 포트·/v1 자동
        assertEquals("http://192.168.0.10:11434/v1", LocalAiPresets.resolveBaseUrl("192.168.0.10", LocalAiPresets.OLLAMA))
        assertEquals("http://192.168.0.10:11434/v1", LocalAiPresets.resolveBaseUrl("192.168.0.10:11434", LocalAiPresets.LMSTUDIO))
        assertEquals("http://192.168.0.10:1234/v1", LocalAiPresets.resolveBaseUrl("http://192.168.0.10:1234", LocalAiPresets.LMSTUDIO))
        assertEquals("http://192.168.0.10:11434/v1", LocalAiPresets.resolveBaseUrl("http://192.168.0.10:11434/v1/", LocalAiPresets.OLLAMA))
        assertEquals("http://192.168.0.10:8080/v1", LocalAiPresets.resolveBaseUrl("192.168.0.10:8080", LocalAiPresets.CUSTOM))
        assertEquals("https://my-pc.example.com/v1", LocalAiPresets.resolveBaseUrl("https://my-pc.example.com", LocalAiPresets.CUSTOM))
        assertEquals("", LocalAiPresets.resolveBaseUrl("   ", LocalAiPresets.OLLAMA))

        // /v1/models 응답 파싱 (OpenAI 호환 data[].id · Ollama models[].name)
        val openAi = """{"object":"list","data":[{"id":"qwen3:4b"},{"id":"nomic-embed-text"},{"id":"llama3.2:3b"},{"id":"qwen3:4b"}]}"""
        assertEquals(listOf("qwen3:4b", "llama3.2:3b"), LocalAiPresets.parseModelIds(openAi))
        val ollama = """{"models":[{"name":"gemma3:4b"},{"name":"mxbai-embed-large:latest"}]}"""
        assertEquals(listOf("gemma3:4b"), LocalAiPresets.parseModelIds(ollama))
        assertEquals(emptyList<String>(), LocalAiPresets.parseModelIds("not json"))
        assertEquals(emptyList<String>(), LocalAiPresets.parseModelIds("""{"data":[]}"""))

        // 같은 주소면 항상 같은 제공업체 ID (중복 저장 방지), 다른 주소면 다른 ID
        val id1 = LocalAiPresets.providerIdFor("http://192.168.0.10:11434/v1")
        val id2 = LocalAiPresets.providerIdFor("http://192.168.0.10:11434/v1")
        val id3 = LocalAiPresets.providerIdFor("http://192.168.0.11:11434/v1")
        assertEquals(id1, id2)
        assertFalse(id1 == id3)
        assertTrue(id1.startsWith("custom_local_"))

        // 표시 이름·안내 문구
        assertEquals("PC Ollama", LocalAiPresets.displayName(LocalAiPresets.OLLAMA, "http://x:11434/v1"))
        assertEquals("PC LM Studio", LocalAiPresets.displayName(LocalAiPresets.LMSTUDIO, "http://x:1234/v1"))
        assertTrue(LocalAiPresets.displayName(LocalAiPresets.CUSTOM, "http://192.168.0.10:8000/v1").contains("192.168.0.10"))
        assertTrue(LocalAiPresets.failureHint(LocalAiPresets.OLLAMA).contains("OLLAMA_HOST=0.0.0.0"))
        assertTrue(LocalAiPresets.hintFor(LocalAiPresets.LMSTUDIO).contains("1234"))

        // 소스 불변식: fetchModels 는 /models 조회 + 20초 callTimeout
        val la = localAiSrc()
        assertTrue(la.contains("\${baseUrl.trimEnd('/')}/models"))
        assertTrue(la.contains("callTimeout(20, TimeUnit.SECONDS)"))
        assertTrue(la.contains("suspend fun fetchModels("))
    }

    // ─────────── 6. 모델 화면 UI · 저장 버튼 · 완료 배지 ───────────

    @Test fun modelsScreenHasLocalCardsWithExplicitSaveAndBadges() {
        val m = modelsSrc()
        // 상단 카드 2개가 일반 무료 요약/작동 방식보다 위에 온다
        assertTrue(m.indexOf("item(key = \"local-ondevice\")") in 0 until m.indexOf("item(key = \"info\")"))
        assertTrue(m.indexOf("item(key = \"pc-local-ai\")") in 0 until m.indexOf("item(key = \"info\")"))
        assertTrue(m.contains("private fun LocalOnDeviceCard(activity: MainActivity)"))
        assertTrue(m.contains("private fun PcLocalAiCard(activity: MainActivity)"))

        // 온디바이스 카드: 파일 선택 · 추천 다운로드 % 바 · 취소 · 삭제
        assertTrue(m.contains("rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument())"))
        assertTrue(m.contains("picker.launch(arrayOf(\"*/*\"))"))
        assertTrue(m.contains("ClaudeButton(\"파일 선택\""))
        assertTrue(m.contains("app.localModels.importFromUri(uri)"))
        assertTrue(m.contains("app.localModels.download(p)"))
        assertTrue(m.contains("app.localModels.cancelDownload()"))
        assertTrue(m.contains("LinearProgressIndicator(progress = { frac }"))
        assertTrue(m.contains("ClaudeButton(\"취소\""))
        assertTrue(m.contains("ClaudeButton(\"삭제\""))
        assertTrue(m.contains("LocalModelStore.CATALOG.forEach"))
        assertTrue(m.contains("LocalModelStore.STATUS_ERROR"))
        assertTrue(m.contains("LocalModelStore.STATUS_CANCELLED"))
        assertTrue(m.contains("app.settings.localModelPath = f.absolutePath"))
        assertTrue(m.contains("app.settings.localModelName = name"))
        assertTrue(m.contains("ClaudeButton(\"저장\""))
        assertTrue(m.contains("Badge(\"저장됐어요\", NexusColors.Green)"))
        assertTrue(m.contains("activity.toast(\"저장됐어요\")"))
        assertTrue(m.contains("공식 페이지 열기"))
        assertTrue(m.contains("Intent.ACTION_VIEW"))

        // PC 로컬 AI 카드
        assertTrue(m.contains("PC 로컬 AI (Ollama · LM Studio)"))
        assertTrue(m.contains("LocalAiPresets.presets.forEach"))
        assertTrue(m.contains("LocalAiPresets.CUSTOM"))
        assertTrue(m.contains("연결 테스트 & 모델 불러오기"))
        assertTrue(m.contains("LocalAiPresets.fetchModels(app.http, base)"))
        assertTrue(m.contains("모델 \${ids.size}개 자동 등록됨"))
        assertTrue(m.contains("CustomProvider(id, name, base)"))
        assertTrue(m.contains("app.settings.customProviders = if (cur.any { it.id == id })"))
        assertTrue(m.contains("app.settings.chain = chain"))
        assertTrue(m.contains("연결됨 ·"))
        assertTrue(m.contains("Badge(\"저장됐어요\", NexusColors.Green)"))
        assertTrue(m.contains("activity.toast(\"저장됐어요\")"))

        // 설정 허브 요약 줄
        val hub = hubSrc()
        assertTrue(hub.contains("로컬 AI (온디바이스 · PC)"))
        assertTrue(hub.contains("app.localModels.version.collectAsState()"))
    }

    // ─────────── 7. 버전 40 ───────────

    @Test fun versionBumpedTo140() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 40 이상이어야 합니다 (실제 $code)", code >= 40)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.40"))
        assertTrue(readme.contains("## NOX 1.0.39"))
        assertTrue(readme.contains("tasks-genai"))
        assertTrue(readme.contains("Ollama"))
    }
}
