package com.nexus.agent

import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.GeneratedFileAttachment
import com.nexus.agent.agent.ImageChat
import com.nexus.agent.agent.Role
import com.nexus.agent.ai.ImagePromptHelper
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.PollinationsApi
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import com.nexus.agent.data.SettingsSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.35 —
 * ① 제미나이식 대화형 `이미지 만들기` 개편: `Settings.imageMode`(상호 배타)·`imageRatio`(스냅샷 동기화),
 *    `ImageChat` 후속 수정 프롬프트 조합(직전 이미지 요청 + 수정 지시 + 고유명사·연결 동사 시각 묘사),
 *    `ImageChatRunner`·`ImageChatStore`, 홈 `+` 시트 토글·활성 모드 배지·비율 칩, `runImageChat`,
 *    사이드바 `이미지` 화면의 일반 채팅형 UI(Bubble 재사용·LazyColumn·캡슐 입력 바).
 * ② 이미지 오류·폴백 보강: `ImageRouter.generate` 일반 예외도 다음 엔진으로 무조건 폴백(`nextOnFailure`),
 *    Pollinations 429/402 1회 자동 재시도(`autoRetryDelayMs`·`retryDelayFor`)·URL 경로 360자 컷(`clipPrompt`).
 * ③ 버전 35.
 */
class Version135Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }

    private fun src(rel: String): String = rootFile(rel).readText()

    // ─────────── 1. Settings: imageMode 상호 배타 · imageRatio · SettingsSnapshot ───────────

    @Test fun imageRatioConstantsAndSanitize() {
        assertEquals("1:1", Settings.IMAGE_RATIO_DEFAULT)
        assertEquals(listOf("1:1", "16:9", "9:16", "4:3"), Settings.IMAGE_QUICK_RATIOS)
        assertEquals(listOf("1:1", "16:9", "9:16", "4:3"), ImageChat.QUICK_RATIOS)
        assertEquals("1:1", Settings.cleanImageRatio(null))
        assertEquals("1:1", Settings.cleanImageRatio(""))
        assertEquals("1:1", Settings.cleanImageRatio("21:9"))
        assertEquals("1:1", Settings.cleanImageRatio("  1:1  "))
        assertEquals("16:9", Settings.cleanImageRatio(" 16:9 "))
        assertEquals("9:16", Settings.cleanImageRatio("9:16"))
        assertEquals("4:3", Settings.cleanImageRatio("4:3"))
        assertEquals("3:4", Settings.cleanImageRatio("3:4"))
    }

    @Test fun imageModeAndRatioSettingsSourceAreMutuallyExclusive() {
        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("var imageMode: Boolean"))
        assertTrue(settings.contains("var imageRatio: String"))
        // 1.0.42 — 미디어(이미지·동영상)끼리만 상호 배타: 채팅 능력(글쓰기·코딩·학습·검색)은 함께 켤 수 있다
        assertTrue(settings.contains("if (v) exclusiveMedia(\"image_mode\")"))
        assertTrue(settings.contains(".putBoolean(\"image_mode\", key == \"image_mode\")"))
        assertTrue(settings.contains(".putBoolean(\"video_mode\", key == \"video_mode\")"))
        assertFalse("채팅 능력은 이미지 모드와 상호 배타가 아니다", settings.contains("private fun exclusiveFlag(key: String)"))
        assertFalse(settings.contains(".putString(\"search_mode\", SEARCH_OFF)"))
        val exclusiveMedia = settings.substringAfter("private fun exclusiveMedia(key: String)").substringBefore("}")
        assertTrue(exclusiveMedia.contains(".putBoolean(\"image_mode\", key == \"image_mode\")"))
        assertTrue(exclusiveMedia.contains(".putBoolean(\"video_mode\", key == \"video_mode\")"))
        assertFalse("exclusiveMedia 는 글쓰기·검색을 끄지 않는다", exclusiveMedia.contains("writing_mode") || exclusiveMedia.contains("search_mode"))
        // 스냅샷 동기화
        assertTrue(settings.contains("imageRatio = imageRatio,"))
        assertTrue(settings.contains("e.putString(\"image_ratio\", c.imageRatio)"))
        assertTrue(settings.contains("fun cleanImageRatio(v: String?): String"))

        val cloud = src("src/main/java/com/nexus/agent/data/CloudLogic.kt")
        assertTrue(cloud.contains("val imageRatio: String = Settings.IMAGE_RATIO_DEFAULT"))
        assertTrue(cloud.contains(".put(\"imageRatio\", imageRatio)"))
        assertTrue(cloud.contains("imageRatio = Settings.cleanImageRatio(imageRatio)"))
        assertTrue(cloud.contains("imageRatio = Settings.cleanImageRatio(o.optString(\"imageRatio\""))
    }

    @Test fun settingsSnapshotImageRatioRoundTripAndMerge() {
        val snap = SettingsSnapshot(agentName = "NOX", imageRatio = "16:9")
        val json = snap.settingsJson()
        assertTrue(json.contains("\"imageRatio\":\"16:9\""))
        val back = SettingsSnapshot.fromSettingsJson(json)
        assertNotNull(back)
        assertEquals("16:9", back!!.imageRatio)

        // 범위 밖 값은 1:1 로 다듬는다
        assertEquals("1:1", SettingsSnapshot(imageRatio = "garbage").sanitized().imageRatio)
        assertEquals("9:16", SettingsSnapshot(imageRatio = " 9:16 ").sanitized().imageRatio)

        // 예전 클라우드 문서(imageRatio 필드 없음)는 기본 1:1 로 읽는다
        val legacy = SettingsSnapshot.fromSettingsJson("""{"agentName":"NOX","routingMode":"auto"}""")
        assertNotNull(legacy)
        assertEquals("1:1", legacy!!.imageRatio)

        // 최신 쪽 설정이 이긴다
        val localNewer = SettingsSync.merge(SettingsSnapshot(imageRatio = "9:16"), 2_000L, SettingsSnapshot(imageRatio = "16:9"), 1_000L)
        assertEquals("9:16", localNewer.imageRatio)
        val cloudNewer = SettingsSync.merge(SettingsSnapshot(imageRatio = "9:16"), 1_000L, SettingsSnapshot(imageRatio = "16:9"), 2_000L)
        assertEquals("16:9", cloudNewer.imageRatio)
        // 클라우드 값이 이상해도 병합 결과가 안전하게 다듬어진다
        val dirty = SettingsSync.merge(SettingsSnapshot(), 1_000L, SettingsSnapshot(imageRatio = "never"), 2_000L)
        assertEquals("1:1", dirty.imageRatio)
    }

    // ─────────── 2. 후속 이미지 수정 프롬프트 조합 ───────────

    @Test fun followUpEditDetection() {
        // 후속 수정 표현
        assertTrue(ImageChat.isEditFollowUp("이제 밤하늘 배경으로 바꿔줘"))
        assertTrue(ImageChat.isEditFollowUp("모자 씌워줘"))
        assertTrue(ImageChat.isEditFollowUp("방금 그린 거에 모자 씌워줘"))
        assertTrue(ImageChat.isEditFollowUp("배경 지워줘"))
        assertTrue(ImageChat.isEditFollowUp("색을 파란색으로 바꾸고 싶어"))
        // 새 그림 요청
        assertFalse(ImageChat.isEditFollowUp("블래키 그려줘"))
        assertFalse(ImageChat.isEditFollowUp("고양이 그려줘"))
        assertFalse(ImageChat.isEditFollowUp("우주복 입은 고양이"))
        assertFalse(ImageChat.isEditFollowUp("새로 다른 그림 그려줘"))
        assertFalse(ImageChat.isEditFollowUp("   "))

        // shouldFollowUp: 첨부 사진이 있으면 항상 후속(편집), 직전 이미지가 있으면 수정 표현일 때만
        assertTrue(ImageChat.shouldFollowUp("모자 씌워줘", hasPriorImage = true, hasRefAttachment = false))
        assertFalse(ImageChat.shouldFollowUp("고양이 그려줘", hasPriorImage = true, hasRefAttachment = false))
        assertTrue(ImageChat.shouldFollowUp("고양이 그려줘", hasPriorImage = false, hasRefAttachment = true))
        assertFalse(ImageChat.shouldFollowUp("고양이 그려줘", hasPriorImage = false, hasRefAttachment = false))
    }

    @Test fun followUpInputCombinesPriorPromptContextAndInstruction() {
        val ctx = "[최근 대화]\n사용자: 블래키 그려줘\nNOX: 그렸어요\n사용자: 밤 숲으로\nNOX: 바꿨어요"
        val follow = ImageChat.followUpInput("모자 씌워줘", priorPrompt = "블래키 그려줘", conversationContext = ctx, hasRefImage = true)
        assertTrue(follow.contains("[이전 이미지] 블래키 그려줘"))
        assertTrue(follow.contains("[참고 이미지]"))
        assertTrue(follow.contains("[수정 지시] 모자 씌워줘"))
        assertFalse("직전 요청이 있으면 [앞 대화] 대신 [이전 이미지] 를 쓴다", follow.contains("[앞 대화]"))

        // 직전 요청이 없으면 conversationContext 에서 최근 대화를 뽑아 [앞 대화] 로 붙인다
        val fromCtx = ImageChat.followUpInput("배경을 밤으로 바꿔줘", priorPrompt = null, conversationContext = ctx, hasRefImage = false)
        assertTrue(fromCtx.contains("[앞 대화]"))
        assertTrue(fromCtx.contains("블래키 그려줘"))
        assertTrue(fromCtx.contains("[수정 지시] 배경을 밤으로 바꿔줘"))
        assertFalse(fromCtx.contains("[참고 이미지]"))
        assertFalse("헤더 줄은 맥락으로 붙이지 않는다", fromCtx.contains("[최근 대화]"))

        // 직전 요청은 PRIOR_MAX_CHARS 로 자른다
        val longPrior = "고".repeat(ImageChat.PRIOR_MAX_CHARS + 80)
        val trunc = ImageChat.followUpInput("바꿔줘", longPrior, "", false)
        assertTrue(trunc.contains("고".repeat(ImageChat.PRIOR_MAX_CHARS)))
        assertFalse(trunc.contains("고".repeat(ImageChat.PRIOR_MAX_CHARS + 1)))

        // promptFor: 후속이 아니면 원래 요청을 그대로 넘긴다
        assertEquals("고양이 그려줘", ImageChat.promptFor("  고양이 그려줘 ", "블래키 그려줘", ctx, hasRefImage = false, followUp = false))
        assertEquals(follow, ImageChat.promptFor("모자 씌워줘", "블래키 그려줘", ctx, hasRefImage = true, followUp = true))
    }

    @Test fun contextSnippetKeepsRecentLinesOnly() {
        val ctx = "[이전 대화 요약]\n아주 오래된 요약문\n\n[최근 대화]\n사용자: 첫 줄\nNOX: 둘째 줄\n사용자: 셋째 줄\nNOX: 넷째 줄\n사용자: 모자 씌워줘"
        val snip = ImageChat.contextSnippet(ctx)
        assertTrue(snip.contains("모자 씌워줘"))
        assertTrue(snip.contains("둘째 줄"))
        assertFalse(snip.contains("아주 오래된 요약문"))
        assertFalse(snip.contains("[최근 대화]"))
        assertFalse(snip.contains("[이전 대화 요약]"))
        assertEquals("", ImageChat.contextSnippet(""))
        assertEquals("", ImageChat.contextSnippet("[최근 대화]\n"))
        // 최대 길이 제한
        val clipped = ImageChat.contextSnippet("사용자: " + "가".repeat(1000), maxChars = 50)
        assertTrue(clipped.length <= 51)
    }

    @Test fun followUpPromptExpandsProperNounsAndConnectionVerbsWhenFallbackUsed() {
        // LLM 번역이 실패해 규칙 기반 폴백으로 떨어져도 고유명사가 외형 묘사로 풀리고 의미 관계가 살아난다
        val input = ImageChat.followUpInput("모자 씌워줘", priorPrompt = "블래키 그려줘", conversationContext = "", hasRefImage = true)
        val en = ImagePromptHelper.fallbackTranslate(input)
        assertTrue(en.contains("Umbreon-like"))
        assertTrue(en.contains("yellow circular rings"))
        assertTrue(en.contains("crimson eyes"))
        assertTrue(en.contains("wearing"))
        assertTrue(en.contains("hat"))
        assertTrue(en.contains(ImagePromptHelper.QUALITY_SUFFIX))
        assertFalse("영어 프롬프트에 한글이 남으면 안 된다", ImagePromptHelper.needsTranslation(en))
        assertFalse("후속 블록의 대괄호가 남으면 안 된다", en.contains("[") || en.contains("]"))

        // 연결 동사·수식어 사전: "우주복 입은 고양이" → wearing 이 살아 있는다
        val cat = ImagePromptHelper.fallbackTranslate("우주복 입은 고양이")
        assertTrue(cat.contains("spacesuit"))
        assertTrue(cat.contains("wearing"))
        assertTrue(cat.contains("cat"))
        val hat = ImagePromptHelper.fallbackTranslate("모자 쓴 블래키")
        assertTrue(hat.contains("wearing"))
        assertTrue(hat.contains("hat"))
        assertTrue(hat.contains("Umbreon-like"))
        val holding = ImagePromptHelper.fallbackTranslate("검 들고 있는 기사")
        assertTrue(holding.contains("holding"))
        assertTrue(holding.contains("sword"))
        assertTrue(holding.contains("knight"))
        val riding = ImagePromptHelper.fallbackTranslate("자전거 타고 있는 로봇")
        assertTrue(riding.contains("riding"))
        assertTrue(riding.contains("bicycle"))
        assertTrue(riding.contains("robot"))

        // 기존 단순 번역 동작은 그대로 유지된다
        assertEquals("cat, ${ImagePromptHelper.QUALITY_SUFFIX}", ImagePromptHelper.fallbackTranslate("고양이 그려줘"))
    }

    @Test fun chatHistoryHelpersFindLastImagePromptAndFile() {
        val tmp = File.createTempFile("nox_img_chat_", ".png")
        tmp.writeBytes(byteArrayOf(1, 2, 3))
        try {
            val msgs = listOf(
                ChatItem(Role.USER, "블래키 그려줘", time = 1),
                ChatItem(
                    Role.NEXUS, "그렸어요", time = 2,
                    generatedFiles = listOf(GeneratedFileAttachment("블래키_1.png", "png", "image/png", 3, tmp.absolutePath, "image")),
                ),
                ChatItem(Role.USER, "모자 씌워줘", time = 3),
            )
            assertEquals("블래키 그려줘", ImageChat.lastImagePrompt(msgs))
            assertEquals(tmp.absolutePath, ImageChat.lastImageFile(msgs)?.absolutePath)

            // 이미지가 아닌 파일(문서)만 있으면 null
            val docOnly = listOf(
                ChatItem(Role.USER, "보고서 써줘", time = 1),
                ChatItem(
                    Role.NEXUS, "썼어요", time = 2,
                    generatedFiles = listOf(GeneratedFileAttachment("보고서.docx", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 3, tmp.absolutePath, "document")),
                ),
            )
            assertEquals(null, ImageChat.lastImagePrompt(docOnly))
            assertEquals(null, ImageChat.lastImageFile(docOnly))

            // 파일이 사라졌으면 null
            val missing = listOf(
                ChatItem(Role.USER, "블래키", time = 1),
                ChatItem(
                    Role.NEXUS, "그렸어요", time = 2,
                    generatedFiles = listOf(GeneratedFileAttachment("gone.png", "png", "image/png", 3, "/nonexistent/nope.png", "image")),
                ),
            )
            assertEquals(null, ImageChat.lastImageFile(missing))
            assertEquals(null, ImageChat.lastImagePrompt(emptyList()))
            assertEquals(null, ImageChat.lastImageFile(emptyList()))

            // 대화 맥락 블록: 사용자·에이전트 이름이 역할과 함께 들어간다
            val ctx = ImageChat.contextFromMessages(listOf(ChatItem(Role.USER, "블래키 그려줘", time = 1), ChatItem(Role.NEXUS, "그렸어요", time = 2)), "NOX")
            assertTrue(ctx.contains("[최근 대화]"))
            assertTrue(ctx.contains("사용자: 블래키 그려줘"))
            assertTrue(ctx.contains("NOX: 그렸어요"))
        } finally {
            tmp.delete()
        }
    }

    // ─────────── 3. 이미지 라우터 일반 예외 무조건 폴백 ───────────

    @Test fun imageRouterAlwaysFallsBackToNextEngineOnAnyFailure() {
        assertEquals("cloudflare", ImageRouting.nextOnFailure(listOf("nano", "cloudflare", "pollinations"), 0))
        assertEquals("pollinations", ImageRouting.nextOnFailure(listOf("nano", "cloudflare", "pollinations"), 1))
        assertEquals(null, ImageRouting.nextOnFailure(listOf("nano", "cloudflare", "pollinations"), 2))
        assertEquals("pollinations", ImageRouting.nextOnFailure(listOf("nano", "pollinations"), 0))
        assertEquals(null, ImageRouting.nextOnFailure(listOf("pollinations"), 0))
        assertEquals(null, ImageRouting.nextOnFailure(emptyList(), 0))
        assertEquals(null, ImageRouting.nextOnFailure(listOf("nano"), 5))

        val img = src("src/main/java/com/nexus/agent/ai/FreeImageClient.kt")
        // generate 루프가 nextOnFailure 로 다음 엔진을 구하고, 마지막 단계가 아니면 어떤 예외든 폴백한다
        assertTrue(img.contains("fun nextOnFailure(plan: List<String>, index: Int): String? = plan.getOrNull(index + 1)"))
        assertTrue(img.contains("val next = ImageRouting.nextOnFailure(plan, idx)"))
        assertTrue(img.contains("if (next == null) {"))
        assertTrue(img.contains("} catch (e: CancellationException) {\n                throw e\n            } catch (e: Exception) {"))
        // 예전에 일반 IOException 을 바로 실패로 만들던 NanoBananaException 한정 폴백은 사라졌다
        assertFalse("일반 예외도 다음 엔진으로 폴백해야 한다", img.contains("e is NanoBananaException &&"))
        // 순수 헬퍼는 기존 테스트 호환을 위해 유지
        assertTrue(img.contains("fun shouldFallbackFromNano("))
        assertTrue(img.contains("fun shouldFallbackFromCloudflare("))
    }

    // ─────────── 4. Pollinations 429/402 1회 자동 재시도 · 경로 길이 컷 ───────────

    @Test fun pollinationsAutoRetryDelayRules() {
        // Retry-After 없으면 기본 4초
        assertEquals(4_000L, PollinationsApi.autoRetryDelayMs(null))
        assertEquals(4_000L, PollinationsApi.autoRetryDelayMs(""))
        // 1..15초는 그 값
        assertEquals(1_000L, PollinationsApi.autoRetryDelayMs("1"))
        assertEquals(10_000L, PollinationsApi.autoRetryDelayMs("10"))
        assertEquals(15_000L, PollinationsApi.autoRetryDelayMs("15"))
        // 0 은 1초로 보정, 15초 초과는 재시도하지 않는다
        assertEquals(1_000L, PollinationsApi.autoRetryDelayMs("0"))
        assertEquals(null, PollinationsApi.autoRetryDelayMs("30"))
        assertEquals(null, PollinationsApi.autoRetryDelayMs("45"))
        // 날짜 형식 Retry-After 도 초 해석을 거쳐 같은 규칙을 탄다
        assertEquals(null, PollinationsApi.autoRetryDelayMs("Wed, 21 Oct 2099 07:28:00 GMT"))

        // 429 · 402(FREE_LIMIT) 만 재시도 대상
        assertEquals(5_000L, PollinationsApi.retryDelayFor(429, "", "5"))
        assertEquals(4_000L, PollinationsApi.retryDelayFor(429, "busy", null))
        assertEquals(4_000L, PollinationsApi.retryDelayFor(402, "{\"error\":\"FREE_LIMIT\"}", null))
        assertEquals(3_000L, PollinationsApi.retryDelayFor(500, "FREE_LIMIT", "3"))
        assertEquals(null, PollinationsApi.retryDelayFor(402, "", "30"))
        assertEquals(null, PollinationsApi.retryDelayFor(500, "bad gateway", null))
        assertEquals(null, PollinationsApi.retryDelayFor(400, "", "5"))
    }

    @Test fun pollinationsPromptPathIsClippedTo360Chars() {
        assertEquals(360, PollinationsApi.MAX_PROMPT_PATH_CHARS)
        assertEquals(360, PollinationsApi.clipPrompt("a".repeat(500)).length)
        assertEquals("a".repeat(360), PollinationsApi.clipPrompt("  " + "a".repeat(500) + "  "))
        assertEquals("짧은 프롬프트", PollinationsApi.clipPrompt("  짧은 프롬프트  "))

        val url = PollinationsApi.endpoint("a".repeat(600), "1:1", 7L)
        val path = url.substringAfter("/prompt/").substringBefore("?")
        assertEquals(360, path.length)
        assertTrue(url.endsWith("?width=768&height=768&seed=7&model=flux&nologo=true"))
        assertFalse(url.contains("a".repeat(361)))

        // 한글 포함 프롬프트도 인코딩 후 360자 이하
        val ko = PollinationsApi.endpoint("블래키 ".repeat(300), "16:9", 1L)
        val koPath = ko.substringAfter("/prompt/").substringBefore("?")
        assertTrue(koPath.length <= 360 * 9)
        assertTrue(ko.endsWith("?width=768&height=432&seed=1&model=flux&nologo=true"))

        // 짧은 프롬프트 기존 규격 유지
        assertEquals(
            "https://image.pollinations.ai/prompt/%EC%9A%B0%EC%A3%BC%EB%B3%B5%20%EC%9E%85%EC%9D%80%20%EA%B3%A0%EC%96%91%EC%9D%B4?width=432&height=768&seed=42&model=flux&nologo=true",
            PollinationsApi.endpoint("우주복 입은 고양이", "9:16", 42L),
        )
    }

    @Test fun pollinationsClientRetriesOnceAndClipsPromptInSource() {
        val img = src("src/main/java/com/nexus/agent/ai/FreeImageClient.kt")
        assertTrue(img.contains("const val MAX_PROMPT_PATH_CHARS = 360"))
        assertTrue(img.contains("const val RETRY_DEFAULT_SECONDS = 4L"))
        assertTrue(img.contains("const val RETRY_AUTO_MAX_SECONDS = 15L"))
        assertTrue(img.contains("val safePrompt = PollinationsApi.clipPrompt(prompt)"))
        assertTrue(img.contains(".url(PollinationsApi.endpoint(safePrompt, aspectRatio, seed))"))
        assertTrue(img.contains("if (attempt == 0) {"))
        assertTrue(img.contains("val waitMs = PollinationsApi.retryDelayFor(code, body, retryAfter)"))
        assertTrue(img.contains("delay(waitMs)"))
        assertTrue(img.contains("continue"))
        assertTrue(img.contains("throw IOException(PollinationsApi.errorMessage(code, body, retryAfter))"))
        // 재시도 루프는 while(true) 안에서 시도 횟수를 세어 1회만 재시도한다
        assertTrue(img.contains("var attempt = 0"))
        assertTrue(img.contains("attempt++"))
    }

    // ─────────── 5. `+` 시트 토글 · runImageChat · ImageScreen 대화형 UI 소스 불변식 ───────────

    @Test fun homePlusSheetTogglesImageModeWithBadgeAndRatioChips() {
        val home = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
        // 기존 화면 이동 ToolRow 가 능력 토글 AbilityToggleRow 로 바뀌었다
        assertTrue(home.contains("AbilityToggleRow(Glyph.PHOTO, \"이미지 만들기\", \"채팅처럼 말하면 바로 이미지를 만들고 이어서 수정해요\", imageMode) { app.settings.imageMode = !imageMode }"))
        assertFalse("이미지 만들기는 더 이상 화면 이동 ToolRow 가 아니다", home.contains("ToolRow(Glyph.PHOTO, \"이미지 만들기\""))
        // 활성 모드 배지 + 컴팩트 비율 칩 1:1·16:9·9:16·4:3
        assertTrue(home.contains("\"이미지 만들기 켜짐\""))
        assertTrue(home.contains("Settings.IMAGE_QUICK_RATIOS.forEach"))
        assertTrue(home.contains("CompactRatioChip(r, imageRatio == r)"))
        assertTrue(home.contains("onImageModeOff = { app.settings.imageMode = false }"))
        assertTrue(home.contains("onImageRatioChange = { app.settings.imageRatio = it }"))
        // 1.0.106 — 플레이스홀더 글 최소화(“말 걸기”) — 모드별 긴 안내 문구 제거
        assertTrue(home.contains("else -> \"말 걸기\""))
        // 말풍선: 첨부 사진 미리보기 + 생성 이미지 카드 미리보기 (Bubble 은 이미지 화면과 공유)
        assertTrue(home.contains("fun Bubble("))
        assertFalse("Bubble 은 ImageScreen 에서도 쓸 수 있게 private 을 뗐다", home.contains("private fun Bubble("))
        assertTrue(home.contains("item.userImageB64"))
        assertTrue(home.contains("ImagePreviewB64(previewB64"))
        assertTrue(home.contains("att.kind == \"image\""))
        assertTrue(home.contains("ImagePreview(imgFile"))
    }

    @Test fun agentEngineRoutesImageModeToRunImageChat() {
        val agent = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(agent.contains("val imageModeOn = app.settings.imageMode"))
        assertTrue(agent.contains("if (imageModeOn) {"))
        assertTrue(agent.contains("runImageChat(goal, attachments, conversation, app.settings.imageRatio)"))
        assertTrue(agent.contains("private suspend fun runImageChat(goal: String, attachments: List<ChatAttachment>, conversationContext: String, ratio: String)"))
        assertTrue(agent.contains("ImageChatRunner(app).run("))
        assertTrue(agent.contains("ImageChat.lastImagePrompt(history)"))
        assertTrue(agent.contains("ImageChat.lastImageFile(history)"))
        assertTrue(agent.contains("generatedFiles = listOfNotNull(out.file)"))
        assertTrue(agent.contains("chatting = true, stageMood = Mood.WORKING"))
        assertTrue(agent.contains("attachments.isEmpty() && !imageModeOn"))
        assertTrue(agent.contains("userImageB64 = attachments.firstNotNullOfOrNull"))
        assertTrue(agent.contains("VoiceTuning.stripForSpeech(out.display)"))
        // 이미지 분기는 예약·글쓰기·검색·깊게 생각하기·코딩보다 먼저다
        val imgBranch = agent.indexOf("if (imageModeOn) {")
        assertTrue(imgBranch > 0)
        assertTrue(imgBranch < agent.indexOf("val writingIntent ="))
        assertTrue(imgBranch < agent.indexOf("val scheduleIntent ="))
        // ChatItem 은 말풍선 사진 미리보기 필드를 가진다 (저장 JSON 에는 넣지 않는다)
        assertTrue(agent.contains("val userImageB64: String? = null"))

        val history = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
        assertFalse("userImageB64 는 메모리 전용이라 대화방 저장 JSON 에 쓰지 않는다", history.contains("userImageB64"))
    }

    @Test fun imageScreenIsChatStyleUiReusingBubbleAndComposer() {
        val media = src("src/main/java/com/nexus/agent/ui/MediaScreens.kt")
        val start = media.indexOf("fun ImageScreen(activity: MainActivity, go: (Screen) -> Unit)")
        val end = media.indexOf("// ─────────────────────────── 공통 미리보기 도우미")
        assertTrue(start > 0 && end > start)
        val screen = media.substring(start, end)

        // 일반 채팅과 같은 말풍선 · 리스트 · 입력 바
        assertTrue(screen.contains("val store = app.imageChat"))
        assertTrue(screen.contains("store.messages.collectAsState()"))
        assertTrue(screen.contains("store.running.collectAsState()"))
        assertTrue(screen.contains("Bubble("))
        assertTrue(screen.contains("LazyColumn("))
        assertTrue(screen.contains("itemsIndexed(messages"))
        assertTrue(screen.contains("ImageComposer("))
        assertTrue(screen.contains("BasicTextField("))
        assertTrue(screen.contains("store.send(t, attachments, ratio)"))
        assertTrue(screen.contains("store.stop()"))
        assertTrue(screen.contains("store.clear()"))
        // 미니멀 헤더 + 접이식 고급 설정 + 그림 제안 빈 화면
        assertTrue(screen.contains("\"고급 설정\""))
        assertTrue(screen.contains("ImageAdvancedPanel("))
        assertTrue(screen.contains("ImageEmptyState("))
        assertTrue(screen.contains("무엇을 그려볼까요?"))
        assertTrue(screen.contains("AnimatedVisibility("))
        assertTrue(screen.contains("rememberLauncherForActivityResult"))
        assertTrue(screen.contains("AttachmentReader.read(context, uri)"))
        // 예전 딱딱한 폼 카드는 사라졌다
        assertFalse(screen.contains("새 이미지 만들기"))
        assertFalse(screen.contains("OutlinedTextField"))
        // 사진 미리보기 도우미는 Bubble 과 공유한다
        assertTrue(media.contains("@Composable\nfun ImagePreviewB64("))
        assertFalse(media.contains("private fun ImagePreviewB64("))

        // 동영상 화면은 기존 폼 그대로 유지
        assertTrue(media.contains("fun VideoScreen(activity: MainActivity, go: (Screen) -> Unit)"))
        assertTrue(media.contains("새 영상 만들기"))
    }

    @Test fun imageChatStoreAndRunnerSourceInvariants() {
        val ic = src("src/main/java/com/nexus/agent/agent/ImageChat.kt")
        assertTrue(ic.contains("object ImageChat"))
        assertTrue(ic.contains("fun isEditFollowUp(goal: String): Boolean"))
        assertTrue(ic.contains("fun shouldFollowUp(goal: String, hasPriorImage: Boolean, hasRefAttachment: Boolean): Boolean"))
        assertTrue(ic.contains("fun followUpInput(goal: String, priorPrompt: String?, conversationContext: String, hasRefImage: Boolean): String"))
        assertTrue(ic.contains("fun promptFor("))
        assertTrue(ic.contains("fun lastImagePrompt(messages: List<ChatItem>): String?"))
        assertTrue(ic.contains("fun lastImageFile(messages: List<ChatItem>): File?"))
        assertTrue(ic.contains("fun contextFromMessages("))
        assertTrue(ic.contains("class ImageChatRunner(private val app: NexusApp)"))
        assertTrue(ic.contains("class ImageChatStore(private val app: NexusApp)"))
        assertTrue(ic.contains("app.imageRouter.generate(prompt, ratio, app.settings.imageModel, refs, app.settings.imageEngine)"))
        assertTrue(ic.contains("withTimeout(TIMEOUT_MS)"))
        assertTrue(ic.contains("catch (e: CancellationException)"))
        assertTrue(ic.contains("DeviceTools.saveBytesToOutbox"))
        assertTrue(ic.contains("userImageB64 = preview"))
        assertTrue(ic.contains("generatedFiles = listOfNotNull(out.file)"))

        val app = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(app.contains("lateinit var imageChat"))
        assertTrue(app.contains("imageChat = com.nexus.agent.agent.ImageChatStore(this)"))
    }

    // ─────────── 6. 버전 ───────────

    @Test fun versionBumpedTo135() {
        // 1.0.36 — 현재 버전은 36 이라 README 이력과 "35 이상"만 확인한다 (계획에 따라 완화)
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 35 이상이어야 합니다", code >= 35)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.35"))
    }
}
