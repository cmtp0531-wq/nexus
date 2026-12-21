package com.nexus.agent

import com.nexus.agent.ai.CloudflareImageApi
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.PollinationsApi
import com.nexus.agent.ui.CameraCapture
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.26 — 무료 이미지 생성 엔진 2종(Cloudflare Workers AI FLUX.1 schnell · Pollinations Classic) +
 * 나노바나나 429/키 없음 자동 폴백 라우팅 + `사진 찍어 올리기` 카메라 임시 파일 이름 테스트.
 */
class Version126Test {

    // ─────────── 1. Cloudflare Workers AI (FLUX.1 schnell) ───────────

    @Test fun cloudflareEndpointAndKeysMatchBrief() {
        assertEquals("key_cf_account_id", CloudflareImageApi.KEY_ACCOUNT)
        assertEquals("key_cf_api_token", CloudflareImageApi.KEY_TOKEN)
        assertEquals("@cf/black-forest-labs/flux-1-schnell", CloudflareImageApi.MODEL)
        assertEquals("https://dash.cloudflare.com/", CloudflareImageApi.KEY_URL)
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc123def456/ai/run/@cf/black-forest-labs/flux-1-schnell",
            CloudflareImageApi.endpoint("abc123def456"),
        )
        // 계정 ID 앞뒤 공백은 다듬는다
        assertEquals(CloudflareImageApi.endpoint("abc123"), CloudflareImageApi.endpoint("  abc123  "))
    }

    @Test fun cloudflareRequestJsonHasPromptNumStepsAndSizedWidthHeight() {
        val one = JSONObject(CloudflareImageApi.requestJson("우주복 입은 고양이", "1:1"))
        assertEquals("우주복 입은 고양이", one.getString("prompt"))
        assertEquals(CloudflareImageApi.NUM_STEPS, one.getInt("num_steps"))
        assertEquals(1024, one.getInt("width"))
        assertEquals(1024, one.getInt("height"))

        val wide = JSONObject(CloudflareImageApi.requestJson("네온 도시", "16:9"))
        assertEquals(1024, wide.getInt("width"))
        assertEquals(576, wide.getInt("height"))
        assertEquals(CloudflareImageApi.NUM_STEPS, wide.getInt("num_steps"))

        val tall = JSONObject(CloudflareImageApi.requestJson("등대", "9:16"))
        assertEquals(576, tall.getInt("width"))
        assertEquals(1024, tall.getInt("height"))

        // 지원하지 않는 비율은 1:1 로 다듬는다
        val bad = JSONObject(CloudflareImageApi.requestJson("x", "21:9"))
        assertEquals(1024, bad.getInt("width"))
        assertEquals(1024, bad.getInt("height"))
    }

    @Test fun cloudflareSizesStayInRangeAndAreMultiplesOfEight() {
        val expected = mapOf("1:1" to (1024 to 1024), "3:4" to (768 to 1024), "4:3" to (1024 to 768), "9:16" to (576 to 1024), "16:9" to (1024 to 576))
        expected.forEach { (ratio, wh) ->
            val (w, h) = CloudflareImageApi.size(ratio)
            assertEquals(wh.first, w)
            assertEquals(wh.second, h)
        }
        CloudflareImageApi.ASPECT_RATIOS.forEach { r ->
            val (w, h) = CloudflareImageApi.size(r)
            assertTrue("width $w in 512..1024", w in CloudflareImageApi.MIN_DIM..CloudflareImageApi.MAX_DIM)
            assertTrue("height $h in 512..1024", h in CloudflareImageApi.MIN_DIM..CloudflareImageApi.MAX_DIM)
            assertEquals(0, w % 8)
            assertEquals(0, h % 8)
        }
        // 모르는 비율은 기본 1024x1024
        assertEquals(1024 to 1024, CloudflareImageApi.size("21:9"))
        assertEquals(1024 to 1024, CloudflareImageApi.size(null))
    }

    @Test fun cloudflareParsesBase64ImageAndDetectsMime() {
        val pngB64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJ"
        val pngBody = JSONObject()
            .put("success", true)
            .put("result", JSONObject().put("image", pngB64))
            .toString()
        val png = CloudflareImageApi.parseResponse(pngBody)
        assertEquals(pngB64, png.imageB64)
        assertEquals("image/png", png.mime)
        assertEquals(CloudflareImageApi.MODEL, png.modelUsed)

        val jpgB64 = "/9j/4AAQSkZJRgABAQAAAQABAAD"
        val jpgBody = JSONObject()
            .put("success", true)
            .put("result", JSONObject().put("image", jpgB64))
            .toString()
        val jpg = CloudflareImageApi.parseResponse(jpgBody)
        assertEquals(jpgB64, jpg.imageB64)
        assertEquals("image/jpeg", jpg.mime)

        // data: 접두사가 붙어 와도 벗겨 낸다
        val dataUri = CloudflareImageApi.parseResponse(
            JSONObject().put("success", true).put("result", JSONObject().put("image", "data:image/jpeg;base64,$jpgB64")).toString()
        )
        assertEquals(jpgB64, dataUri.imageB64)
        assertEquals("image/jpeg", dataUri.mime)
    }

    @Test fun cloudflareParsesErrorsAndBuildsHumanMessage() {
        val body = JSONObject()
            .put("success", false)
            .put("result", JSONObject.NULL)
            .put("errors", org.json.JSONArray().put(JSONObject().put("code", 10000).put("message", "Authentication error")))
            .toString()
        val parsed = CloudflareImageApi.parseResponse(body)
        assertTrue(parsed.imageB64.isEmpty())
        assertEquals("Authentication error", parsed.text)
        assertEquals("Authentication error", CloudflareImageApi.errorDetail(body))
        assertTrue(CloudflareImageApi.errorMessage(401, body).contains("Cloudflare 인증 실패"))
        assertTrue(CloudflareImageApi.errorMessage(429, body).contains("무료 한도"))
        assertTrue(CloudflareImageApi.errorMessage(503, body).contains("서버 오류(503)"))

        // JSON 이 아닌 본문도 사람이 읽을 수 있는 문장으로
        assertTrue(CloudflareImageApi.parseResponse("<html>bad gateway</html>").imageB64.isEmpty())
        assertTrue(CloudflareImageApi.errorMessage(500, "plain failure").contains("plain failure"))
    }

    // ─────────── 2. Pollinations Classic ───────────

    @Test fun pollinationsEndpointEncodesPromptAndUsesRatioSizeAndSeed() {
        val url = PollinationsApi.endpoint("우주복 입은 고양이", "9:16", 42L)
        // 1.0.29 — model=flux&nologo=true 로 안정적인 Flux 모델 고정 + 워터마크 제거
        assertEquals(
            "https://image.pollinations.ai/prompt/%EC%9A%B0%EC%A3%BC%EB%B3%B5%20%EC%9E%85%EC%9D%80%20%EA%B3%A0%EC%96%91%EC%9D%B4?width=432&height=768&seed=42&model=flux&nologo=true",
            url,
        )
        assertFalse(url.contains(" "))
        assertFalse(url.contains("+"))
        assertTrue(PollinationsApi.endpoint("a/b?c", "1:1", 7L).contains("a%2Fb%3Fc?width=768&height=768&seed=7&model=flux&nologo=true"))
    }

    @Test fun pollinationsRatioSizesMatchBrief() {
        val expected = mapOf("1:1" to (768 to 768), "3:4" to (576 to 768), "4:3" to (768 to 576), "9:16" to (432 to 768), "16:9" to (768 to 432))
        expected.forEach { (ratio, wh) ->
            val (w, h) = PollinationsApi.size(ratio)
            assertEquals(wh.first, w)
            assertEquals(wh.second, h)
            val url = PollinationsApi.endpoint("test", ratio, 1L)
            assertTrue(url.endsWith("?width=${wh.first}&height=${wh.second}&seed=1&model=flux&nologo=true"))
        }
        // 모르는 비율은 1:1
        assertEquals(768 to 768, PollinationsApi.size("21:9"))
        assertEquals(768 to 768, PollinationsApi.size(""))
    }

    @Test fun pollinationsFreeLimit402ReadsRetryAfter() {
        assertEquals(45L, PollinationsApi.retryAfterSeconds("45"))
        assertEquals(null, PollinationsApi.retryAfterSeconds(null))
        assertEquals(0L, PollinationsApi.retryAfterSeconds("-10"))
        assertEquals("45초 뒤", PollinationsApi.retryText("45"))
        assertEquals("2분 뒤", PollinationsApi.retryText("90"))
        assertEquals("1분 뒤", PollinationsApi.retryText("60"))
        assertEquals("1시간 뒤", PollinationsApi.retryText("3600"))
        assertEquals("곧", PollinationsApi.retryText("0"))
        assertEquals("잠시 뒤", PollinationsApi.retryText(null))

        assertTrue(PollinationsApi.isFreeLimit(402, ""))
        assertTrue(PollinationsApi.isFreeLimit(500, "{\"error\":\"FREE_LIMIT\"}"))
        assertFalse(PollinationsApi.isFreeLimit(200, "ok"))

        val msg = PollinationsApi.errorMessage(402, "FREE_LIMIT", "120")
        assertTrue(msg.contains("Pollinations 무료 한도(FREE_LIMIT)"))
        assertTrue(msg.contains("2분 뒤 다시 시도"))
        assertEquals(PollinationsApi.limitMessage("120"), PollinationsApi.errorMessage(402, "", "120"))
        assertTrue(PollinationsApi.errorMessage(429, "", "30").contains("30초 뒤"))
        assertTrue(PollinationsApi.errorMessage(502, "bad gateway").contains("서버 오류(502)"))
    }

    @Test fun pollinationsMimeComesFromContentTypeOrMagicBytes() {
        assertEquals("image/png", PollinationsApi.mimeOf("image/png; charset=utf-8", ByteArray(0)))
        assertEquals("image/webp", PollinationsApi.mimeOf("IMAGE/WEBP", ByteArray(0)))
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val png = byteArrayOf(0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte())
        val webp = "RIFFxxxxWEBP".toByteArray(Charsets.ISO_8859_1)
        assertEquals("image/jpeg", PollinationsApi.mimeOf(null, jpeg))
        assertEquals("image/png", PollinationsApi.mimeOf(null, png))
        assertEquals("image/webp", PollinationsApi.mimeOf(null, webp))
        // text/plain 처럼 이미지가 아니면 매직 바이트로
        assertEquals("image/jpeg", PollinationsApi.mimeOf("text/plain", jpeg))
        assertEquals("image/jpeg", PollinationsApi.mimeOf(null, ByteArray(0)))
    }

    // ─────────── 3. 통합 라우팅 (자동 폴백) ───────────

    @Test fun engineOptionsMatchBriefLabels() {
        assertEquals(4, ImageRouting.OPTIONS.size)
        assertEquals(listOf("auto", "nano", "cloudflare", "pollinations"), ImageRouting.OPTIONS.map { it.id })
        assertEquals(
            listOf(
                "자동 (나노바나나 → Cloudflare → Pollinations)",
                "나노바나나 (Gemini)",
                "Cloudflare FLUX (무료 ~170장/일)",
                "Pollinations (키 없이 무료)",
            ),
            ImageRouting.OPTIONS.map { it.label },
        )
        assertEquals("auto", ImageRouting.validEngine(null))
        assertEquals("auto", ImageRouting.validEngine("unknown"))
        assertEquals("cloudflare", ImageRouting.validEngine(" cloudflare "))
        assertEquals("자동", ImageRouting.engineLabel("auto"))
        assertEquals("나노바나나", ImageRouting.engineLabel("nano"))
        assertEquals("Cloudflare FLUX", ImageRouting.engineLabel("cloudflare"))
        assertEquals("Pollinations", ImageRouting.engineLabel("pollinations"))
        assertEquals("나노바나나", ImageRouting.filePrefix("nano"))
        assertEquals("Cloudflare", ImageRouting.filePrefix("cloudflare"))
        assertEquals("Pollinations", ImageRouting.filePrefix("pollinations"))
    }

    @Test fun planFallsBackFromNanoToCloudflareToPollinations() {
        // 자동: Gemini 키 있으면 나노바나나 → Cloudflare 키 있으면 → Pollinations
        assertEquals(listOf("nano", "cloudflare", "pollinations"), ImageRouting.plan("auto", hasGemini = true, hasCloudflare = true))
        assertEquals(listOf("nano", "pollinations"), ImageRouting.plan("auto", hasGemini = true, hasCloudflare = false))
        assertEquals(listOf("cloudflare", "pollinations"), ImageRouting.plan("auto", hasGemini = false, hasCloudflare = true))
        assertEquals(listOf("pollinations"), ImageRouting.plan("auto", hasGemini = false, hasCloudflare = false))

        // 나노바나나를 골라도 키 없음·429 실패 시 Cloudflare → Pollinations 로 자동 폴백
        assertEquals(listOf("nano", "cloudflare", "pollinations"), ImageRouting.plan("nano", hasGemini = true, hasCloudflare = true))
        assertEquals(listOf("cloudflare", "pollinations"), ImageRouting.plan("nano", hasGemini = false, hasCloudflare = true))
        assertEquals(listOf("pollinations"), ImageRouting.plan("nano", hasGemini = false, hasCloudflare = false))

        // Cloudflare 선택: 키 없거나 실패하면 Pollinations
        assertEquals(listOf("cloudflare", "pollinations"), ImageRouting.plan("cloudflare", hasGemini = true, hasCloudflare = true))
        assertEquals(listOf("pollinations"), ImageRouting.plan("cloudflare", hasGemini = true, hasCloudflare = false))

        // Pollinations 선택: 언제나 키 없이 Pollinations 하나
        assertEquals(listOf("pollinations"), ImageRouting.plan("pollinations", hasGemini = true, hasCloudflare = true))
        // 모르는 값은 자동으로
        assertEquals(ImageRouting.plan("auto", true, true), ImageRouting.plan("???", true, true))
    }

    @Test fun nanoFailuresThatTriggerFreeFallback() {
        // 키 없음·네트워크 오류 (code null)
        assertTrue(ImageRouting.shouldFallbackFromNano(null, ""))
        // 429 무료 티어 한도 0
        val limitZero = """{"error":{"code":429,"message":"You exceeded your current quota","status":"RESOURCE_EXHAUSTED","details":[{"violations":[{"quotaId":"GenerateContentInputTokensPerModelPerDay-FreeTier","quotaValue":"0"}]}],"limit": 0}}"""
        assertTrue(ImageRouting.shouldFallbackFromNano(429, limitZero))
        assertTrue(ImageRouting.isFreeTierLimitZero(429, limitZero))
        assertFalse(ImageRouting.isFreeTierLimitZero(429, """{"error":{"code":429,"message":"rate limit"}}"""))
        assertFalse(ImageRouting.isFreeTierLimitZero(400, limitZero))
        // 인증·모델 없음·서버·시간초과
        assertTrue(ImageRouting.shouldFallbackFromNano(401, ""))
        assertTrue(ImageRouting.shouldFallbackFromNano(403, ""))
        assertTrue(ImageRouting.shouldFallbackFromNano(404, ""))
        assertTrue(ImageRouting.shouldFallbackFromNano(408, ""))
        assertTrue(ImageRouting.shouldFallbackFromNano(500, ""))
        assertTrue(ImageRouting.shouldFallbackFromNano(503, "Service Unavailable"))
        // 잘못된 Gemini 키도 400 API_KEY_INVALID 로 오므로 폴백
        assertTrue(ImageRouting.shouldFallbackFromNano(400, """{"error":{"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""))
        // 그 밖의 일반 400 요청 오류는 폴백하지 않고 그대로 알려 준다
        assertFalse(ImageRouting.shouldFallbackFromNano(400, """{"error":{"message":"Invalid JSON payload received"}}"""))
        // Cloudflare 는 어떤 실패든 Pollinations 로 폴백
        assertTrue(ImageRouting.shouldFallbackFromCloudflare(null))
        assertTrue(ImageRouting.shouldFallbackFromCloudflare(401))
        assertTrue(ImageRouting.shouldFallbackFromCloudflare(429))
        assertTrue(ImageRouting.shouldFallbackFromCloudflare(400))
    }

    // ─────────── 4. `사진 찍어 올리기` (카메라 촬영 즉시 첨부) ───────────

    @Test fun cameraCaptureTempFileNameFollowsCachePattern() {
        assertEquals("camera_capture_20261220_121500.jpg", CameraCapture.tempFileName("20261220_121500"))
        assertTrue(CameraCapture.tempFileName("x").startsWith("camera_capture_"))
        assertTrue(CameraCapture.tempFileName("x").endsWith(".jpg"))
    }
}
