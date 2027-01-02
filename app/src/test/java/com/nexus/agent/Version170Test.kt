package com.nexus.agent

import com.nexus.agent.ai.ApiKind
import com.nexus.agent.ai.CloudflareModelsApi
import com.nexus.agent.ai.ModelInfo
import com.nexus.agent.ai.Provider
import com.nexus.agent.ai.Providers
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.70 —
 * Cloudflare Workers AI 모델 목록 405 수리:
 *  - OpenAI 호환 `/ai/v1/models` GET 은 Cloudflare 가 405(code 7001 "GET not supported for requested URI.")를 돌려준다
 *  - 공식 모델 검색 API `/ai/models/search?task=Text%20Generation&per_page=100` 로 주소를 바꾸고
 *    `{ success, result: [{ name: "@cf/...", description, task, properties }] }` 응답을 파싱한다
 *  - `@cf/...` id, 비전 판별(properties.vision · 이름/설명 키워드), context_window, 무료, 라벨(기본 목록 우선 + 자동 정리),
 *    빈 목록 · 오류 응답 처리, 버전 70 / 1.0.70
 */
class Version170Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()

    private val accountId = "023e105f4ecef8ad9ca31a8372d0c353"
    private val compatBase = "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/v1"

    // ─────────── ① 검색 API 주소 ───────────

    @Test
    fun searchUrlConvertsOpenAiCompatBaseToModelsSearchApi() {
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/models/search?task=Text%20Generation&per_page=100",
            CloudflareModelsApi.searchUrl(compatBase),
        )
        // 끝 슬래시·공백이 있어도 같은 주소
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/models/search?task=Text%20Generation&per_page=100",
            CloudflareModelsApi.searchUrl("  $compatBase/  "),
        )
        // 다음 페이지는 &page=N
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/models/search?task=Text%20Generation&per_page=100&page=2",
            CloudflareModelsApi.searchUrl(compatBase, page = 2),
        )
        // 1페이지는 page 파라미터 없이 (기본값 1)
        assertEquals(CloudflareModelsApi.searchUrl(compatBase), CloudflareModelsApi.searchUrl(compatBase, page = 1))
        // 예전 OpenAI 호환 경로(/models)로는 절대 가지 않는다
        assertFalse(CloudflareModelsApi.searchUrl(compatBase).endsWith("/models"))
        assertFalse(CloudflareModelsApi.searchUrl(compatBase).contains("/ai/v1/"))
        // 계정 주소 루트만 뽑는다
        assertEquals("https://api.cloudflare.com/client/v4/accounts/$accountId", CloudflareModelsApi.accountRoot(compatBase))
        // /ai/v1 이 아닌 다른 Cloudflare 경로에서도 계정 루트를 찾는다
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/$accountId/ai/models/search?task=Text%20Generation&per_page=100",
            CloudflareModelsApi.searchUrl("https://api.cloudflare.com/client/v4/accounts/$accountId/ai/v1/chat/completions"),
        )
        // per_page 조절
        assertTrue(CloudflareModelsApi.searchUrl(compatBase, perPage = 50).endsWith("&per_page=50"))
    }

    @Test
    fun detectsCloudflareProviderByIdOrUrl() {
        val cf = Providers.presets.first { it.id == "cloudflare" }
        assertTrue(CloudflareModelsApi.isCloudflare(cf))
        assertTrue(CloudflareModelsApi.isCloudflare(cf.copy(id = "custom_1", baseUrl = compatBase)))
        assertTrue(CloudflareModelsApi.isCloudflareUrl(compatBase))
        // 사용자가 직접 추가한 Cloudflare 계정 주소(끝 슬래시)도 잡는다
        val custom = Provider(
            id = "custom_2", name = "내 Cloudflare", kind = ApiKind.OPENAI,
            baseUrl = "https://api.cloudflare.com/client/v4/accounts/abc123/ai/v1/",
            keyUrl = "", freeNote = "", defaultModels = emptyList(), custom = true,
        )
        assertTrue(CloudflareModelsApi.isCloudflare(custom))
        // 다른 제공업체는 건드리지 않는다
        val groq = Providers.presets.first { it.id == "groq" }
        assertFalse(CloudflareModelsApi.isCloudflare(groq))
        assertFalse(CloudflareModelsApi.isCloudflareUrl("https://api.openai.com/v1"))
        assertFalse(CloudflareModelsApi.isCloudflareUrl("http://192.168.0.10:11434/v1"))
    }

    // ─────────── ② 모델 검색 응답 파싱 ───────────

    private fun prop(id: String, value: String) = """{"property_id":"$id","value":"$value"}"""

    private val sampleJson = """
    {
      "success": true,
      "errors": [],
      "messages": [],
      "result_info": { "page": 1, "per_page": 100, "total_count": 8 },
      "result": [
        {
          "name": "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
          "description": "Llama 3.3 70B instruct model with fast fp8 inference",
          "task": { "name": "Text Generation" },
          "properties": [ ${prop("context_window", "131072")}, ${prop("vision", "false")}, ${prop("beta", "false")} ]
        },
        {
          "name": "@cf/meta/llama-4-scout-17b-16e-instruct",
          "description": "Llama 4 Scout model with image understanding",
          "task": { "name": "Text Generation" },
          "properties": [ ${prop("context_window", "131072")}, ${prop("vision", "true")} ]
        },
        {
          "name": "@cf/meta/llama-3.2-11b-vision-instruct",
          "description": "Vision-language model for image reasoning",
          "task": { "name": "Text Generation" },
          "properties": [ ${prop("context_window", "131072")}, ${prop("beta", "true")} ]
        },
        {
          "name": "@cf/qwen/qwen2.5-vl-32b-instruct",
          "description": "Multimodal model",
          "task": { "name": "Text Generation" },
          "properties": [ ${prop("context_window", "65536")} ]
        },
        {
          "name": "@cf/openai/gpt-oss-120b",
          "description": "OpenAI open-weight text model",
          "task": { "name": "Text Generation" },
          "properties": [ ${prop("context_window", "131072")}, ${prop("vision", "false")} ]
        },
        {
          "name": "",
          "description": "이름 없는 항목은 건너뛴다",
          "task": { "name": "Text Generation" },
          "properties": []
        },
        {
          "name": "@cf/baai/bge-large-en-v1.5",
          "description": "Text embeddings model",
          "task": { "name": "Text Embeddings" },
          "properties": [ ${prop("context_window", "512")} ]
        },
        {
          "name": "@cf/meta/llama-guard-3-8b",
          "description": "Text Generation classifier guard",
          "task": { "name": "Text Generation" },
          "properties": []
        }
      ]
    }
    """.trimIndent()

    @Test
    fun parsesSearchResponseIntoModelInfo() {
        val cf = Providers.presets.first { it.id == "cloudflare" }
        val models = CloudflareModelsApi.parseSearchResponse(sampleJson, cf.defaultModels)
        val byId = models.associateBy { it.id }

        // 빈 이름 · Text Generation 이 아닌 task(임베딩)는 빠진다
        assertEquals(5, models.size)
        assertFalse(byId.containsKey(""))
        assertFalse(byId.containsKey("@cf/baai/bge-large-en-v1.5"))

        // 모델 ID 는 name 그대로 `@cf/...`
        assertTrue(models.all { it.id.startsWith("@cf/") })

        // 기본 목록에 있는 모델은 그 라벨을 우선 쓴다
        val llama33 = byId.getValue("@cf/meta/llama-3.3-70b-instruct-fp8-fast")
        assertEquals("Llama 3.3 70B Instruct (fast)", llama33.label)
        assertEquals(131072, llama33.context)
        assertFalse("vision=false 라 문자열 'fast'만으로 비전이 되면 안 된다", llama33.vision)
        assertEquals(true, llama33.free)
        assertTrue(llama33.note.contains("Llama 3.3"))

        // 기본 목록에 없는 모델은 라벨을 자동 정리한다
        val vl = byId.getValue("@cf/qwen/qwen2.5-vl-32b-instruct")
        assertEquals("Qwen Qwen2.5 VL 32b Instruct", vl.label)
        assertEquals(65536, vl.context)
        assertEquals(true, vl.free)
        assertNull(byId["@cf/meta/nonexistent"])

        // 비전 판별: properties.vision=true · 설명의 image/vision/multimodal · 이름의 -vl
        assertTrue(byId.getValue("@cf/meta/llama-4-scout-17b-16e-instruct").vision)
        assertTrue(byId.getValue("@cf/meta/llama-3.2-11b-vision-instruct").vision)
        assertTrue(vl.vision)
        // vision=false 이고 이름·설명에 비전 키워드가 없으면 false
        assertFalse(byId.getValue("@cf/openai/gpt-oss-120b").vision)

        // 베타 모델은 note 에 베타 표시
        assertTrue(byId.getValue("@cf/meta/llama-3.2-11b-vision-instruct").note.contains("베타"))

        // 자동 라벨 정리 규칙
        assertEquals("Meta Llama 4 Scout 17b 16e Instruct", CloudflareModelsApi.prettyLabel("@cf/meta/llama-4-scout-17b-16e-instruct"))
        assertEquals("OpenAI GPT OSS 120b", CloudflareModelsApi.prettyLabel("@cf/openai/gpt-oss-120b"))
        assertEquals("Mistral 7b Instruct v0.3", CloudflareModelsApi.prettyLabel("@cf/mistral/mistral-7b-instruct-v0.3"))
        assertEquals("DeepSeek R1 Distill Qwen 32b", CloudflareModelsApi.prettyLabel("@cf/deepseek-ai/deepseek-r1-distill-qwen-32b"))
    }

    @Test
    fun handlesEmptyErrorAndMalformedResponses() {
        // 빈 목록
        assertTrue(CloudflareModelsApi.parseSearchResponse("""{"success":true,"errors":[],"messages":[],"result":[]}""").isEmpty())
        assertEquals(0, CloudflareModelsApi.resultCount("""{"success":true,"result":[]}"""))
        assertFalse(CloudflareModelsApi.isErrorResponse("""{"success":true,"result":[]}"""))

        // success:false 오류 응답 (HTTP 200 이어도 오류)
        val errJson = """{"result":null,"success":false,"errors":[{"code":7001,"message":"GET not supported for requested URI."}],"messages":[]}"""
        assertTrue(CloudflareModelsApi.isErrorResponse(errJson))
        assertTrue(CloudflareModelsApi.parseSearchResponse(errJson).isEmpty())
        assertEquals(0, CloudflareModelsApi.resultCount(errJson))
        val msg = CloudflareModelsApi.errorMessage(errJson)
        assertNotNull(msg)
        assertTrue(msg!!.contains("GET not supported for requested URI."))
        assertTrue(msg.contains("7001"))

        // 깨진 JSON · null · 엉뚱한 형식은 예외 없이 빈 목록
        assertTrue(CloudflareModelsApi.parseSearchResponse("not json").isEmpty())
        assertTrue(CloudflareModelsApi.parseSearchResponse("").isEmpty())
        assertTrue(CloudflareModelsApi.parseSearchResponse("""{"success":true,"result":"oops"}""").isEmpty())
        assertTrue(CloudflareModelsApi.parseSearchResponse("""{"result":[null,42,{"description":"no name"}]}""").isEmpty())
        assertFalse(CloudflareModelsApi.isErrorResponse("not json"))
        assertNull(CloudflareModelsApi.errorMessage("""{"success":true,"errors":[]}"""))
        assertNull(CloudflareModelsApi.errorMessage("not json"))

        // 페이지 종료 판단에 쓰는 원본 개수는 걸러 내기 전 결과 배열 길이
        assertEquals(8, CloudflareModelsApi.resultCount(sampleJson))

        // 중복 name 은 한 번만
        val dup = """{"success":true,"result":[
            {"name":"@cf/meta/llama-3.1-8b-instruct","description":"a","task":{"name":"Text Generation"},"properties":[]},
            {"name":"@cf/meta/llama-3.1-8b-instruct","description":"b","task":{"name":"Text Generation"},"properties":[]}
        ]}"""
        assertEquals(1, CloudflareModelsApi.parseSearchResponse(dup).size)

        // 다른 task 가 섞여 와도 Text Generation 만 남긴다
        val mixed = """{"success":true,"result":[
            {"name":"@cf/meta/m2m100-1.2b","description":"translation","task":{"name":"Translation"},"properties":[]},
            {"name":"@cf/meta/llama-3.1-8b-instruct","description":"chat","task":{"name":"Text Generation"},"properties":[]}
        ]}"""
        val only = CloudflareModelsApi.parseSearchResponse(mixed)
        assertEquals(listOf("@cf/meta/llama-3.1-8b-instruct"), only.map { it.id })

        // properties 가 없어도, task 가 없어도 이름만 있으면 파싱한다
        val bare = """{"success":true,"result":[{"name":"@cf/meta/llama-3.1-8b-instruct"}]}"""
        val bareList = CloudflareModelsApi.parseSearchResponse(bare)
        assertEquals(1, bareList.size)
        assertEquals("@cf/meta/llama-3.1-8b-instruct", bareList[0].id)
        assertEquals(0, bareList[0].context)
        assertEquals(true, bareList[0].free)

        // properties 값이 문자열이 아니어도(숫자·불리언) 안전하게 읽는다
        val typed = """{"success":true,"result":[{"name":"@cf/test/vision-x","task":{"name":"Text Generation"},
            "properties":[{"property_id":"context_window","value":32768},{"property_id":"vision","value":true}]}]}"""
        val typedList = CloudflareModelsApi.parseSearchResponse(typed)
        assertEquals(32768, typedList[0].context)
        assertTrue(typedList[0].vision)
    }

    // ─────────── ③ OpenAiClient 연결 · 회귀 방지 ───────────

    @Test
    fun openAiClientRoutesCloudflareToSearchApiBeforeModelsEndpoint() {
        val clients = src("src/main/java/com/nexus/agent/ai/LlmClients.kt")
        val listIdx = clients.indexOf("override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> {\n        // 1.0.70")
        assertTrue("OpenAiClient.listModels 에 1.0.70 Cloudflare 분기가 있어야 한다", listIdx >= 0)
        val block = clients.substring(listIdx, minOf(clients.length, listIdx + 700))
        val branch = block.indexOf("if (CloudflareModelsApi.isCloudflare(p)) return listCloudflareModels(p, key)")
        val generic = block.indexOf("Request.Builder().url(\"\${p.baseUrl.trimEnd('/')}/models\")")
        assertTrue("Cloudflare 분기가 있어야 한다", branch >= 0)
        assertTrue("일반 /models 요청보다 먼저 Cloudflare 분기를 타야 한다", generic > branch)

        // Cloudflare 전용 조회는 검색 API 주소와 Bearer 토큰을 쓰고, 페이지를 넘기며, 성공/오류 응답을 구분한다
        assertTrue(clients.contains("private suspend fun listCloudflareModels(p: Provider, key: String?): List<ModelInfo>"))
        val cfBlock = clients.substring(clients.indexOf("private suspend fun listCloudflareModels"))
        assertTrue(cfBlock.contains("CloudflareModelsApi.searchUrl(p.baseUrl, page)"))
        assertTrue(cfBlock.contains("header(\"Authorization\", \"Bearer \${key.trim()}\")"))
        assertTrue(cfBlock.contains("CloudflareModelsApi.parseSearchResponse(text, p.defaultModels)"))
        assertTrue(cfBlock.contains("CloudflareModelsApi.isErrorResponse(text)"))
        assertTrue(cfBlock.contains("rawCount < CloudflareModelsApi.PER_PAGE"))
        assertFalse("Cloudflare 전용 경로가 /ai/v1/models 를 부르면 안 된다", cfBlock.contains("/ai/v1/models"))
        assertTrue(cfBlock.contains("CloudflareModelsApi.MAX_PAGES"))

        // 순수 함수는 네트워크·안드로이드 의존 없이 분리돼 있다
        val api = src("src/main/java/com/nexus/agent/ai/CloudflareModelsApi.kt")
        assertTrue(api.contains("object CloudflareModelsApi"))
        assertTrue(api.contains("fun searchUrl("))
        assertTrue(api.contains("fun parseSearchResponse("))
        for (banned in listOf("OkHttp", "import android", "Request.Builder")) {
            assertFalse("CloudflareModelsApi 는 순수 파서여야 한다 ($banned)", api.contains(banned))
        }
    }

    // ─────────── ④ 버전 70 / 1.0.70 ───────────

    @Test
    fun version70AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=119"))
        assertTrue(props.contains("versionName=1.0.119"))
        assertEquals(119, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.70"))
        assertTrue(readme.contains("Version170Test.kt"))
        assertTrue(readme.contains("ai/models/search"))
        assertTrue(readme.contains("## NOX 1.0.69"))
        assertTrue(readme.indexOf("## NOX 1.0.70") < readme.indexOf("## NOX 1.0.69"))
    }
}
