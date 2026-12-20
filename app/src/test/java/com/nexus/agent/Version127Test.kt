package com.nexus.agent

import com.nexus.agent.agent.WebTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.27 — 네이버 검색 API 를 2026-07-31 이후 신규 규격 NAVER API HUB
 * (`naverapihub.apigw.ntruss.com/search/v1/{webkr|news|blog}`, X-NCP-APIGW-API-KEY-ID / X-NCP-APIGW-API-KEY)
 * 기준으로 전환 + 401/403 시 구 개발자센터(openapi.naver.com, X-Naver-Client-Id / X-Naver-Client-Secret)
 * 자동 폴백 + 설정 화면 발급 안내/링크(console.ncloud.com) 업데이트 검증.
 */
class Version127Test {

    // ─────────── 1. 상수·발급 안내 ───────────

    @Test fun apiHubEndpointsAndKeyNamesMatchBrief() {
        // 기존 저장 키 이름은 그대로 유지 (저장 호환)
        assertEquals("key_naver_client_id", WebTools.KEY_NAVER_ID)
        assertEquals("key_naver_client_secret", WebTools.KEY_NAVER_SECRET)

        // NAVER API HUB 기본 엔드포인트
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1", WebTools.NAVER_HUB_BASE)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/webkr", WebTools.NAVER_WEB_URL)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/news", WebTools.NAVER_NEWS_URL)
        assertEquals("https://naverapihub.apigw.ntruss.com/search/v1/blog", WebTools.NAVER_BLOG_URL)

        // 구 개발자센터 폴백 엔드포인트
        assertEquals("https://openapi.naver.com/v1/search", WebTools.NAVER_LEGACY_BASE)
        assertEquals("https://openapi.naver.com/v1/search/webkr.json", WebTools.NAVER_LEGACY_WEB_URL)
        assertEquals("https://openapi.naver.com/v1/search/news.json", WebTools.NAVER_LEGACY_NEWS_URL)
        assertEquals("https://openapi.naver.com/v1/search/blog.json", WebTools.NAVER_LEGACY_BLOG_URL)

        // 발급 링크·안내는 네이버 클라우드 콘솔(NAVER API HUB)
        assertEquals("https://console.ncloud.com/", WebTools.NAVER_KEY_URL)
        assertTrue(WebTools.NAVER_KEY_GUIDE.contains("NAVER API HUB"))
        assertTrue(WebTools.NAVER_KEY_GUIDE.contains("Application Services"))
        assertTrue(WebTools.NAVER_KEY_GUIDE.contains("Application 등록"))
        assertTrue(WebTools.NAVER_KEY_GUIDE.contains("Client ID / Client Secret"))
        assertFalse(WebTools.NAVER_KEY_URL.contains("developers.naver.com"))
    }

    @Test fun settingsCardUsesApiHubGuideNotOldDeveloperCenterLink() {
        val src = File("src/main/java/com/nexus/agent/ui/ModelsScreen.kt").takeIf { it.isFile }?.readText().orEmpty()
        assertTrue(src.isNotEmpty())
        assertTrue(src.contains("Naver API HUB Client ID"))
        assertTrue(src.contains("Naver API HUB Client Secret"))
        assertTrue(src.contains("WebTools.NAVER_KEY_GUIDE"))
        assertTrue(src.contains("WebTools.NAVER_KEY_URL"))
        assertFalse(src.contains("developers.naver.com/apps/#/register"))
        assertFalse(src.contains("키 발급: 네이버(developers.naver.com)"))
    }

    // ─────────── 2. URL 규격 ───────────

    @Test fun apiHubUrlHasQueryDisplayStartFormatAndKinds() {
        val web = WebTools.naverUrl("커피", 2, "webkr")
        assertEquals(
            "https://naverapihub.apigw.ntruss.com/search/v1/webkr?query=%EC%BB%A4%ED%94%BC&display=2&start=1&format=json",
            web,
        )
        // 웹문서에는 sort 가 붙지 않는다
        assertFalse(web.contains("sort="))

        val news = WebTools.naverUrl("오늘 날씨", 4, "news")
        assertTrue(news.startsWith("https://naverapihub.apigw.ntruss.com/search/v1/news?"))
        assertTrue(news.contains("display=4"))
        assertTrue(news.contains("start=1"))
        assertTrue(news.contains("sort=sim"))
        assertTrue(news.endsWith("&format=json"))
        assertTrue(news.contains("query=%EC%98%A4%EB%8A%98+%EB%82%A0%EC%94%A8"))

        val blog = WebTools.naverUrl("  자전거 추천  ", 5, " BLOG ")
        assertTrue(blog.startsWith("https://naverapihub.apigw.ntruss.com/search/v1/blog?"))
        assertTrue(blog.contains("display=5"))
        assertTrue(blog.contains("sort=sim"))
        assertTrue(blog.contains("format=json"))
        assertFalse(blog.contains(" "))

        // display 는 1..100 으로 제한
        assertTrue(WebTools.naverUrl("x", 0).contains("display=1"))
        assertTrue(WebTools.naverUrl("x", 500).contains("display=100"))
        // 빈 kind 는 webkr 기본
        assertTrue(WebTools.naverUrl("x", 10, "  ").startsWith("https://naverapihub.apigw.ntruss.com/search/v1/webkr?"))
    }

    @Test fun legacyUrlUsesOldOpenApiJsonPath() {
        val legacyWeb = WebTools.naverUrl("오늘 날씨", 10, "webkr", legacy = true)
        assertTrue(legacyWeb.startsWith("https://openapi.naver.com/v1/search/webkr.json?"))
        assertTrue(legacyWeb.contains("query=%EC%98%A4%EB%8A%98+%EB%82%A0%EC%94%A8"))
        assertTrue(legacyWeb.contains("display=10"))
        assertFalse(legacyWeb.contains("format=json"))

        assertTrue(WebTools.naverUrl("뉴스", 4, "news", legacy = true).startsWith("https://openapi.naver.com/v1/search/news.json?"))
        assertTrue(WebTools.naverUrl("블로그", 3, "blog", legacy = true).startsWith("https://openapi.naver.com/v1/search/blog.json?"))
    }

    // ─────────── 3. 헤더 ───────────

    @Test fun apiHubHeadersUseNcpGatewayKeys() {
        val hubHeaders = WebTools.naverHeaders("  client-id-123 ", " client-secret-456  ")
        assertEquals("client-id-123", hubHeaders[WebTools.NAVER_HUB_HEADER_KEY_ID])
        assertEquals("client-secret-456", hubHeaders[WebTools.NAVER_HUB_HEADER_KEY])
        assertEquals("X-NCP-APIGW-API-KEY-ID", WebTools.NAVER_HUB_HEADER_KEY_ID)
        assertEquals("X-NCP-APIGW-API-KEY", WebTools.NAVER_HUB_HEADER_KEY)
        assertEquals("application/json", hubHeaders["Accept"])
        assertNull(hubHeaders[WebTools.NAVER_LEGACY_HEADER_ID])
        assertNull(hubHeaders[WebTools.NAVER_LEGACY_HEADER_SECRET])
    }

    @Test fun legacyHeadersUseNaverDeveloperCenterKeys() {
        val legacyHeaders = WebTools.naverHeaders("client-id-123", "client-secret-456", legacy = true)
        assertEquals("client-id-123", legacyHeaders[WebTools.NAVER_LEGACY_HEADER_ID])
        assertEquals("client-secret-456", legacyHeaders[WebTools.NAVER_LEGACY_HEADER_SECRET])
        assertEquals("X-Naver-Client-Id", WebTools.NAVER_LEGACY_HEADER_ID)
        assertEquals("X-Naver-Client-Secret", WebTools.NAVER_LEGACY_HEADER_SECRET)
        assertEquals("application/json", legacyHeaders["Accept"])
        assertNull(legacyHeaders[WebTools.NAVER_HUB_HEADER_KEY_ID])
        assertNull(legacyHeaders[WebTools.NAVER_HUB_HEADER_KEY])
    }

    // ─────────── 4. 응답 파싱 (API HUB JSON 바디는 기존과 동일) ───────────

    @Test fun parsesApiHubItemsAndStripsTagsAndEntities() {
        val body = """
            {"lastBuildDate":"Thu, 11 Jun 2026 18:43:28 +0900","total":3,"start":1,"display":3,
             "items":[
               {"title":"<b>커피</b> 맛집 &amp; 카페","link":"https://blog.naver.com/a/1","description":"<b>커피</b> 설명 &lt;추천&gt;","pubDate":"Sat, 20 Dec 2026 10:00:00 +0900"},
               {"title":"뉴스 제목","originallink":"https://news.example.com/2","link":"https://n.news.naver.com/2","description":"요약"},
               {"title":"중복","link":"https://blog.naver.com/a/1","description":"dup"},
               {"title":"잘못된 링크","link":"javascript:alert(1)","description":"x"}
             ]}
        """.trimIndent()
        val hits = WebTools.parseNaver(body)
        assertEquals(2, hits.size)
        assertEquals("커피 맛집 & 카페", hits[0].title)
        assertEquals("https://blog.naver.com/a/1", hits[0].url)
        assertEquals("커피 설명 <추천>", hits[0].snippet)
        assertEquals("뉴스 제목", hits[1].title)
        assertEquals("https://n.news.naver.com/2", hits[1].url)
        assertEquals(1, WebTools.parseNaver(body, limit = 1).size)
        // originallink 만 있는 경우 폴백
        val origOnly = WebTools.parseNaver("""{"items":[{"title":"t","originallink":"https://ori.example.com/x","description":"d"}]}""")
        assertEquals("https://ori.example.com/x", origOnly[0].url)
        assertTrue(WebTools.parseNaver("오류").isEmpty())
        assertTrue(WebTools.parseNaver("{\"items\":[]}").isEmpty())
    }

    // ─────────── 5. 401/403 폴백 로직 (가짜 fetcher 주입) ───────────

    @Test fun fallbackDecisionOnlyFor401And403() {
        assertTrue(WebTools.naverShouldFallback(401))
        assertTrue(WebTools.naverShouldFallback(403))
        assertFalse(WebTools.naverShouldFallback(400))
        assertFalse(WebTools.naverShouldFallback(404))
        assertFalse(WebTools.naverShouldFallback(429))
        assertFalse(WebTools.naverShouldFallback(500))
        assertFalse(WebTools.naverShouldFallback(200))
    }

    @Test fun hubSuccessCallsOnceWithHubUrlAndHeaders() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val hubBody = """{"items":[{"title":"<b>날씨</b>","link":"https://hub.example.com/1","description":"맑음"}]}"""
        val res = WebTools.naverCallWith("오늘 날씨", 10, "webkr", "id-hub", "secret-hub") { url, headers ->
            calls += url to headers
            WebTools.NaverHttpResponse(200, hubBody)
        }
        assertEquals(1, calls.size)
        assertTrue(calls[0].first.startsWith("https://naverapihub.apigw.ntruss.com/search/v1/webkr?"))
        assertEquals("id-hub", calls[0].second["X-NCP-APIGW-API-KEY-ID"])
        assertEquals("secret-hub", calls[0].second["X-NCP-APIGW-API-KEY"])
        assertNull(calls[0].second["X-Naver-Client-Id"])
        assertFalse(res.legacy)
        assertEquals(1, res.hits.size)
        assertEquals("날씨", res.hits[0].title)
        assertEquals("https://hub.example.com/1", res.hits[0].url)
    }

    @Test fun hub401FallsBackToLegacyOnce() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val res = WebTools.naverCallWith("오늘 날씨", 10, "webkr", "old-id", "old-secret") { url, headers ->
            calls += url to headers
            if (url.contains("naverapihub.apigw.ntruss.com")) {
                WebTools.NaverHttpResponse(401, """{"error":{"errorCode":"401","message":"Authentication failed"}}""")
            } else {
                WebTools.NaverHttpResponse(200, """{"items":[{"title":"폴백 <b>결과</b>","link":"https://legacy.example.com/1","description":"구 개발자센터"}]}""")
            }
        }
        assertEquals(2, calls.size)
        assertTrue(calls[0].first.startsWith("https://naverapihub.apigw.ntruss.com/search/v1/webkr?"))
        assertEquals("old-id", calls[0].second["X-NCP-APIGW-API-KEY-ID"])
        assertTrue(calls[1].first.startsWith("https://openapi.naver.com/v1/search/webkr.json?"))
        assertEquals("old-id", calls[1].second["X-Naver-Client-Id"])
        assertEquals("old-secret", calls[1].second["X-Naver-Client-Secret"])
        assertNull(calls[1].second["X-NCP-APIGW-API-KEY-ID"])
        assertTrue(res.legacy)
        assertEquals(1, res.hits.size)
        assertEquals("폴백 결과", res.hits[0].title)
        assertEquals("https://legacy.example.com/1", res.hits[0].url)
    }

    @Test fun hub403AlsoFallsBackToLegacy() = runBlocking {
        val calls = mutableListOf<String>()
        val res = WebTools.naverCallWith("커피", 4, "news", "id", "secret") { url, _ ->
            calls += url
            if (url.contains("naverapihub")) WebTools.NaverHttpResponse(403, "forbidden")
            else WebTools.NaverHttpResponse(200, """{"items":[{"title":"뉴스","link":"https://news.example.com/1","description":"d"}]}""")
        }
        assertEquals(2, calls.size)
        assertTrue(calls[1].startsWith("https://openapi.naver.com/v1/search/news.json?"))
        assertTrue(res.legacy)
        assertEquals("https://news.example.com/1", res.hits[0].url)
    }

    @Test fun hubServerErrorOrRateLimitDoesNotFallback() = runBlocking {
        listOf(400, 429, 500, 503).forEach { code ->
            val calls = mutableListOf<String>()
            try {
                WebTools.naverCallWith("q", 10, "webkr", "id", "secret") { url, _ ->
                    calls += url
                    WebTools.NaverHttpResponse(code, "fail")
                }
                fail("HTTP $code 는 폴백하지 않고 실패해야 한다")
            } catch (e: WebTools.NaverHttpException) {
                assertEquals(code, e.code)
                assertEquals(1, calls.size)
                assertTrue(calls[0].contains("naverapihub.apigw.ntruss.com"))
            }
        }
    }

    @Test fun legacyOnlySkipsHubEntirely() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val res = WebTools.naverCallWith("q", 3, "blog", "id", "secret", legacyOnly = true) { url, headers ->
            calls += url to headers
            WebTools.NaverHttpResponse(200, """{"items":[{"title":"블로그","link":"https://blog.example.com/1","description":"d"}]}""")
        }
        assertEquals(1, calls.size)
        assertTrue(calls[0].first.startsWith("https://openapi.naver.com/v1/search/blog.json?"))
        assertEquals("id", calls[0].second["X-Naver-Client-Id"])
        assertNull(calls[0].second["X-NCP-APIGW-API-KEY-ID"])
        assertTrue(res.legacy)
        assertEquals("https://blog.example.com/1", res.hits[0].url)
    }

    @Test fun hubErrorIfFallbackAlsoFailsSurfacesFallbackError() = runBlocking {
        val calls = mutableListOf<String>()
        try {
            WebTools.naverCallWith("q", 10, "webkr", "id", "secret") { url, _ ->
                calls += url
                if (url.contains("naverapihub")) WebTools.NaverHttpResponse(401, "auth failed")
                else WebTools.NaverHttpResponse(401, "legacy auth failed")
            }
            fail("두 번 모두 실패하면 예외가 나야 한다")
        } catch (e: WebTools.NaverHttpException) {
            assertEquals(401, e.code)
            assertEquals(2, calls.size)
            assertTrue(calls[1].contains("openapi.naver.com"))
        }
    }
}
