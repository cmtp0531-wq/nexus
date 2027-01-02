package com.nexus.agent

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.ChatSessionMerge
import com.nexus.agent.data.ChatSessionStore
import com.nexus.agent.data.ExtrasSync
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.SessionJsonMerge
import com.nexus.agent.ui.ChatTypography
import com.nexus.agent.ui.LIQUID_GLASS_AGSL
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.112 — ✨ ChatGPT·Claude·Gemini식 채팅 배치 개편 · 멀티기기 인터넷 채팅 동기화(합집합 병합)
 *   · 말 중간 끼어들기(Barge-in) 수리 · TTS 목소리 끊김 수리(문장 병합 + 세션 AudioTrack)
 *   · 풀폭 ScrollEdgeFade/backdropSource(각진 절단면 제거) · 가짜 무지개 프리즘 제거 → 진짜 R/G/B 색분산
 */
class Version1112Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    private fun normalized(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    // ─────────── ① ChatGPT · Claude · Gemini식 채팅 배치 개편 ───────────

    @Test
    fun threeSlotHeaderModelPillAndLatestOnlyActionsFor1112() {
        // 타이포/배치 토큰
        assertEquals(52, ChatTypography.HEADER_HEIGHT_DP)
        assertEquals(760, ChatTypography.READING_MAX_WIDTH_DP)
        assertEquals(22, ChatTypography.TURN_GAP_DP)
        assertEquals(15.5f, ChatTypography.BODY_SP, 0.0001f)
        assertEquals(24.5f, ChatTypography.LINE_HEIGHT_SP, 0.0001f)
        assertEquals(24.5f / 15.5f, ChatTypography.LINE_HEIGHT_MULT, 0.01f)
        assertTrue(ChatTypography.actionsVisibleByDefault(true))
        assertFalse("옛 메시지 액션 줄은 기본 숨김", ChatTypography.actionsVisibleByDefault(false))

        val h = mainSrc("ui/HomeScreen.kt")
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        // 52dp 3슬롯: 왼쪽 메뉴 · 가운데 모델 필 · 오른쪽 새 대화
        assertTrue(top.contains("height(ChatTypography.HEADER_HEIGHT_DP.dp)"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp"))
        assertTrue(top.contains("Box(Modifier.align(Alignment.Center))"))
        assertTrue(top.contains("if (loggedIn) ModelChip(activity) else GuestLoginChip(onLogin)"))
        assertTrue(top.contains("GlassIconButton(Glyph.PLUS, onNew, size = 44.dp"))
        assertFalse("음성 읽기 토글은 헤더에서 제거", top.contains("Glyph.SOUND") || top.contains("Glyph.SOUND_OFF"))
        // 음성 읽기 토글은 입력창 `+` 메뉴 안으로 수납 (기능 100% 유지)
        assertTrue(h.contains("if (voiceOn) Glyph.SOUND else Glyph.SOUND_OFF"))
        assertTrue(h.contains("\"음성 읽기\""))
        assertTrue(h.contains("VoiceFeedbackToggle.next(app.settings.voiceFeedback)"))
        assertTrue(h.contains("if (nowOn) app.speaker.stop()"))
        // ✨ 말 다듬기도 입력창 오른쪽 버튼에서 `+` 메뉴 안으로
        assertTrue(h.contains("rewriteInput()"))
        assertTrue(h.contains("app.agent.rewritePromptNow(source)"))

        // 중앙 모델 필: 현재 모델/자동을 글자로 보여 주고 탭하면 드롭다운
        val model = h.substring(h.indexOf("fun ModelChip(activity: MainActivity)"))
        assertTrue(model.contains("var open by remember { mutableStateOf(false) }"))
        assertTrue(model.contains("val current = if (routingMode == \"single\")"))
        assertTrue(model.contains("Text(current, color = NexusColors.Text"))
        assertTrue(model.contains("DropdownMenu(expanded = open,"))
        assertTrue(model.contains("contentDescription = if (routingMode == \"single\") \"모델 선택 · \$current\" else \"모델 선택 · 자동\""))
        assertTrue(model.contains(".noxGlassSurface(RoundedCornerShape(50), cornerRadius = 20.dp)"))

        // 말풍선 액션 줄 대청소: 최신 AI 답변에만 기본 표시, 이전 메시지는 탭/길게 누르면 펼쳐짐
        assertTrue(h.contains("isLatestAnswer: Boolean = false,"))
        assertTrue(h.contains("isLatestAnswer = item.role == Role.NEXUS && idx == chat.lastIndex,"))
        assertTrue(h.contains("var actionsExpanded by remember(item.id) { mutableStateOf(false) }"))
        assertTrue(h.contains("visible = ChatTypography.actionsVisibleByDefault(isLatestAnswer) || actionsExpanded,"))
        assertTrue(h.contains("onClick = { actionsExpanded = !actionsExpanded },"))
        assertTrue(h.contains("AnimatedVisibility("))
        assertTrue(h.contains("NexusMotion.AppleEase"))
        // 옛 메시지 액션(Row)이 항상 보이던 구조가 아니다 — AnimatedVisibility 안에 있다
        val nexusActions = h.substring(h.indexOf("visible = ChatTypography.actionsVisibleByDefault(isLatestAnswer) || actionsExpanded,"), h.indexOf("MiniAction(Glyph.REFRESH"))
        assertTrue(nexusActions.contains("AnimatedVisibility(") || nexusActions.contains("Row("))
        assertTrue(h.contains("MiniAction(Glyph.COPY, \"복사\")"))
        assertTrue(h.contains("if (canRegenerate) MiniAction(Glyph.REFRESH, \"다시 생성\")"))

        // 읽기 컬럼: AI 답변은 박스 없는 전체 폭 · 본문 15.5sp/24.5sp · 턴 사이 22dp
        assertTrue(h.contains("MarkdownMessage(t, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = ChatTypography.BODY_SP.sp, lineHeight = ChatTypography.LINE_HEIGHT_SP.sp)"))
        assertTrue(h.contains("verticalArrangement = Arrangement.spacedBy(ChatTypography.TURN_GAP_DP.dp),"))
        assertTrue(h.contains("contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad)"))
        assertTrue(h.contains("fontSize = ChatTypography.BODY_SP.sp,"))
    }

    @Test
    fun minimalInputBarHasPlusAndSinglePrimaryActionFor1112() {
        val h = mainSrc("ui/HomeScreen.kt")
        val inputBar = h.substring(h.indexOf("fun InputBar("), h.indexOf("fun ChatCodeCard("))
        // 왼쪽 `+` 하나 · 가운데 멀티라인 입력 · 오른쪽 주 액션 버튼 1개
        assertTrue(inputBar.contains("CircleButton(Glyph.PLUS, onTools, size = 34.dp"))
        assertTrue(inputBar.contains("maxLines = 5,"))
        assertTrue(inputBar.contains("AnimatedContent("))
        assertTrue(inputBar.contains("CircleButton(Glyph.SEND, onSend"))
        assertTrue(inputBar.contains("CircleButton(Glyph.STOP, onStop"))
        assertTrue(inputBar.contains("CircleButton(Glyph.PHONE, onCall"))
        // 비어 있으면 통화/음성 · 글 입력 시 전송 · 응답 생성 중엔 정지
        assertTrue(inputBar.contains("running -> Glyph.STOP"))
        assertTrue(inputBar.contains("input.isNotBlank() -> Glyph.SEND"))
        assertTrue(inputBar.contains("showCallButton -> Glyph.PHONE"))
        // 보조 옵션(리라이트 ✨ 등)은 입력창에서 제거되어 `+` 메뉴로 접혔다
        assertFalse("입력창에 별도 리라이트 버튼 없음", inputBar.contains("onRewrite") || inputBar.contains("Glyph.PENCIL"))
        // 기존 기능/시각 계약 유지
        assertTrue(inputBar.contains("ComposerHelper.shouldSendOnDoubleEnter(input, next)"))
        assertTrue(inputBar.contains("KeyboardOptions(imeAction = ImeAction.Send)"))
        assertTrue(inputBar.contains("keyboardActions = KeyboardActions(onSend = { onSend() })"))
        assertTrue(inputBar.contains("val shape = RoundedCornerShape(28.dp)"))
        assertTrue(inputBar.contains(".composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)"))
        assertTrue(inputBar.contains(".noxGlassSurface("))
        assertTrue(inputBar.contains("cornerRadius = 28.dp"))
        assertFalse(inputBar.contains("surfaceAlpha ="))
        assertTrue(h.contains("listening -> \"듣고 있어\""))
        assertTrue(h.contains("else -> \"말 걸기\""))
    }

    @Test
    fun scrollEdgeFadeAndBackdropAreFullWidthOutside760BoxFor1112() {
        val h = mainSrc("ui/HomeScreen.kt")
        // 760dp 상자가 ChatColumn 전체(페이드·백드롭 소스 포함)를 감싸던 구조 제거
        assertFalse("760dp 상자로 ChatColumn 을 통째로 감싸지 않는다", h.contains("Box(Modifier.widthIn(max = 760.dp).fillMaxSize().align(Alignment.TopCenter))"))
        assertTrue("채팅 컬럼은 화면 전체 폭 Box 안에서 돌아간다", h.contains("Box(Modifier.fillMaxSize().safeDrawingPadding()) {\n                Box(Modifier.fillMaxSize()) {\n                    ChatColumn("))

        val chat = h.substring(h.indexOf("private fun ChatColumn("), h.indexOf("private fun GemHeaderRow("))
        // 장면 레이어(AmbientBackdrop + backdropSource + LazyColumn)는 풀폭 Box
        assertTrue(chat.contains("Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {"))
        assertTrue(chat.contains("AmbientBackdrop(busy = state.running || state.chatting, modifier = Modifier.fillMaxSize())"))

        // widthIn(max = 760dp) 은 LazyColumn 콘텐츠와 오버레이 UI 중앙 정렬에만 쓴다
        val lazyAt = chat.indexOf("modifier = Modifier.fillMaxHeight().widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).align(Alignment.TopCenter),")
        assertTrue("LazyColumn 만 최대 760dp 중앙 정렬", lazyAt > 0)
        assertTrue("배경 장면은 LazyColumn 보다 먼저 깔린 풀폭 Box", chat.indexOf("backdropSource(backdrop)") < lazyAt)

        // ScrollEdgeFade 는 760dp 상자 바깥, 풀폭(fillMaxWidth) — 각진 수직 절단면 불가능
        val fadeTop = chat.indexOf("ScrollEdgeFade(\n                ScrollEdge.TOP,")
        val fadeBottom = chat.indexOf("ScrollEdgeFade(\n                ScrollEdge.BOTTOM,")
        assertTrue(fadeTop > 0 && fadeBottom > fadeTop)
        val topBlock = chat.substring(fadeTop, chat.indexOf("ScrollEdgeFade(\n                ScrollEdge.BOTTOM,", fadeTop))
        val bottomBlock = chat.substring(fadeBottom, chat.indexOf("// ② 상단 배지 오버레이", fadeBottom))
        assertTrue("상단 페이드는 풀폭", topBlock.contains("Modifier.fillMaxWidth().align(Alignment.TopCenter).height(LiquidGlassTokens.SCROLL_EDGE_FADE_TOP)"))
        assertTrue("하단 페이드는 풀폭", bottomBlock.contains("Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM)"))
        assertFalse("상단 페이드에 widthIn(760) 가둠 없음", topBlock.contains("widthIn("))
        assertFalse("하단 페이드에 widthIn(760) 가둠 없음", bottomBlock.contains("widthIn("))
        // 페이드는 장면 Box 바깥(형제)에서 그려진다 — 장면 폭을 따라 잘리지 않는다
        val sceneEnd = chat.indexOf("// 1.0.111 — 피클식 상·하단 Scroll Edge Blur Fade")
        assertTrue(sceneEnd in 1 until fadeTop)

        // 상·하단 오버레이 UI(배지·카드·컴포저)는 읽기 컬럼과 같은 760dp 중앙 정렬
        assertTrue(chat.contains("Modifier.widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).fillMaxWidth().align(Alignment.TopCenter).padding(top = topInset + 6.dp)"))
        assertTrue(chat.contains("Modifier.widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).fillMaxWidth().align(Alignment.BottomCenter)"))
        // WelcomeView 도 풀폭
        assertTrue(chat.contains("WelcomeView(\n                    Modifier.fillMaxSize().padding(top = topInset),"))
    }

    // ─────────── ⑤ 가짜 무지개 프리즘 제거 → 진짜 물리 색분산 ───────────

    @Test
    fun fakeRainbowPrismRemovedAndRealChromaticDispersionKeptFor1112() {
        val s = LIQUID_GLASS_AGSL
        // 인위적 무지개 가산 색칠 완전 삭제
        assertFalse("cos 무지개 색칠 제거", s.contains("cos(prismAngle + float3(0.0, 2.094, 4.189))"))
        assertFalse(s.contains("prismRainbow"))
        assertFalse(s.contains("prismAngle"))
        assertFalse(s.contains("float prismIntensity") || s.contains("uniform float prismIntensity;"))
        assertFalse(s.contains("float prism = prismIntensity"))
        assertFalse(s.contains("+ prismR") || s.contains("+ prismG") || s.contains("+ prismB"))
        // 진짜 R/G/B 채널 픽셀 오프셋 색분산만 남는다
        assertTrue(s.contains("half4 sR = content.eval(uvR);"))
        assertTrue(s.contains("half4 sG = content.eval(uvG);"))
        assertTrue(s.contains("half4 sB = content.eval(uvB);"))
        assertTrue(s.contains("float r = float(sR.r);"))
        assertTrue(s.contains("float g = float(sG.g);"))
        assertTrue(s.contains("float b = float(sB.b);"))
        // 외곽 베벨(edgeCurve > 0.12)에서만 색분산 — 중앙은 0
        assertTrue(s.contains("float edgeChroma = smoothstep(0.12, 0.75, edgeCurve);"))
        assertTrue(s.contains("float chroma = chromaticStrength * edgeChroma;"))
        assertFalse("중앙에까지 색수차가 번지면 안 된다", s.contains("chromaticStrength * max(edgeChroma, ripple"))
        // 사용자 최종 톤: "인 듯 만 듯 그 정도만, 과장 금지" — 픽셀 색분산도 0.85px 로 아주 살짝만
        assertTrue(LiquidGlassTokens.CHROMATIC_STRENGTH_PX in 0.7f..1.0f)
        assertEquals(0.85f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.0001f)
        // 출력 합성에도 인위적 프리즘 가산이 없다
        assertTrue(s.contains("clamp(r * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(g * glassShade + lightOut, 0.0, outA)"))
        assertTrue(s.contains("clamp(b * glassShade + lightOut, 0.0, outA)"))
        // AGSL 안전성 · uniform 선행 호출 유지
        val code = s.lineSequence().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertEquals(0, Regex("pow\\((?!max\\()").findAll(code).count())
        assertEquals(code.count { it == '{' }, code.count { it == '}' })
        assertEquals(code.count { it == '(' }, code.count { it == ')' })
        val g = mainSrc("ui/LiquidGlass.kt")
        assertFalse("셰이더 캐시에 프리즘 uniform 설정 제거", g.contains("setFloatUniform(\"prismIntensity\""))
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        val chromIdx = cache.indexOf("setFloatUniform(\"chromaticStrength\"")
        assertTrue(chromIdx in 1 until createIdx)
        assertTrue(cache.contains("setFloatUniform(\"lightMode\", key.lightMode)"))
    }

    // ─────────── ② 멀티기기 인터넷 채팅 동기화 (합집합 병합) ───────────

    private val t0 = 1_700_000_000_000L
    private fun m(id: Long, role: Role, text: String, at: Long) = ChatItem(role, text, time = at, id = id)

    @Test
    fun chatSessionMergeUnionsMessagesBothWaysFor1112() {
        val m1 = m(101L, Role.USER, "A 질문", t0 + 1)
        val m2 = m(102L, Role.NEXUS, "A 답", t0 + 2)
        val m3 = m(201L, Role.USER, "B 질문", t0 + 3)
        val m4 = m(103L, Role.NEXUS, "A 추가 답", t0 + 4)
        // 기기 A 가 더 최신(updatedAt 100) — A 에는 B 가 없는 m4 가 있고, B 에는 A 가 없는 m3 가 있다
        val a = ChatSession(1L, "같은 방", listOf(m1, m2, m4), t0, t0 + 100, rollingSummary = "요약A", summarizedCount = 3)
        val b = ChatSession(1L, "같은 방", listOf(m1, m2, m3), t0, t0 + 50)

        val ab = ChatSessionMerge.merge(a, b)
        val ba = ChatSessionMerge.merge(b, a)
        // 어느 방향으로 병합해도 4개 메시지 전부 보존 (유실 0)
        assertEquals(listOf(101L, 102L, 201L, 103L), ab.messages.map { it.id })
        assertEquals(listOf(101L, 102L, 201L, 103L), ba.messages.map { it.id })
        assertEquals(t0 + 100, ab.updatedAt)
        assertEquals(t0 + 100, ba.updatedAt)
        assertEquals(t0, ab.createdAt)
        assertEquals("요약A", ab.rollingSummary)
        assertEquals(3, ab.summarizedCount)

        // B 가 더 최신인 경우: B 의 새 메시지(m3)가 A 의 오래된 메시지(m4)를 덮어쓰지 않는다 (기존 updatedAt 승자 선택 버그)
        val bNewer = b.copy(updatedAt = t0 + 500, title = "B 제목")
        val merged = ChatSessionMerge.merge(a, bNewer)
        assertEquals(setOf(101L, 102L, 103L, 201L), merged.messages.map { it.id }.toSet())
        assertEquals("B 제목", merged.title)
        assertEquals(t0 + 500, merged.updatedAt)
        // 같은 메시지 id 충돌은 더 최신 세션 쪽 내용을 남긴다
        val edited = bNewer.copy(messages = listOf(m1.copy(unreadCount = 0, justReadAt = t0 + 9), m3))
        assertEquals(t0 + 9, ChatSessionMerge.merge(a, edited).messages.first { it.id == 101L }.justReadAt)
        // 사용자가 직접 바꾼 제목(autoTitle=false)은 자동 제목이 더 최신이어도 존중
        val renamed = a.copy(autoTitle = false, title = "내가 지은 제목", updatedAt = t0 + 10)
        val autoNewer = b.copy(autoTitle = true, title = "자동", updatedAt = t0 + 900)
        assertEquals("내가 지은 제목", ChatSessionMerge.merge(renamed, autoNewer).title)
        assertFalse(ChatSessionMerge.merge(renamed, autoNewer).autoTitle)
    }

    @Test
    fun jsonHistoryMergeUnionsAndDetectsLocalOnlyContentFor1112() {
        val m1 = m(101L, Role.USER, "공통 질문", t0 + 1)
        val m2 = m(201L, Role.USER, "기기A 추가", t0 + 3)
        val m3 = m(301L, Role.USER, "기기B 추가", t0 + 2)
        val local = ChatSession(7L, "대화", listOf(m1, m2), t0, t0 + 100)
        val cloud = ChatSession(7L, "대화", listOf(m1, m3), t0, t0 + 100)
        val localJson = SessionCodec.encode(listOf(local))
        val cloudJson = SessionCodec.encode(listOf(cloud))

        // ExtrasSync.mergeHistory 가 같은 방을 메시지 합집합으로 병합한다
        val mergedJson = ExtrasSync.mergeHistory(localJson, cloudJson)
        val merged = SessionCodec.decode(mergedJson)
        assertEquals(1, merged.size)
        assertEquals(listOf(101L, 301L, 201L), merged[0].messages.map { it.id })
        // 양방향 대칭 (어느 쪽을 local/cloud 로 넣어도 합집합 동일)
        val reverse = SessionCodec.decode(ExtrasSync.mergeHistory(cloudJson, localJson))
        assertEquals(merged[0].messages.map { it.id }, reverse[0].messages.map { it.id })

        // JSONObject 수준 SessionJsonMerge 도 직접 검증
        val aObj = org.json.JSONArray(localJson).getJSONObject(0)
        val bObj = org.json.JSONArray(cloudJson).getJSONObject(0)
        val mergedObj = SessionJsonMerge.merge(aObj, bObj)
        assertEquals(3, mergedObj.getJSONArray("messages").length())
        assertEquals(101L, mergedObj.getJSONArray("messages").getJSONObject(0).getLong("id"))
        assertEquals(t0 + 100, mergedObj.getLong("updatedAt"))

        // 로컬에만 있는 메시지 감지 → 되돌려 올리기 필요
        assertTrue(ExtrasSync.hasLocalOnlyHistory(localJson, cloudJson))
        assertTrue(ExtrasSync.hasLocalOnlyHistory(SessionCodec.encode(merged), cloudJson))
        // 클라우드에 이미 다 있는 상태면 되돌려 올리지 않는다 (push 루프 방지)
        assertFalse(ExtrasSync.hasLocalOnlyHistory(SessionCodec.encode(merged), SessionCodec.encode(merged)))
        assertFalse(ExtrasSync.hasLocalOnlyHistory(cloudJson, cloudJson))
        // 클라우드가 전체 합집합을 가지면 로컬엔 없지만 로컬에만 있는 건 없음
        assertFalse(ExtrasSync.hasLocalOnlyHistory(cloudJson, SessionCodec.encode(merged)))
        // 같은 방 다른 방 union (기존 계약 유지)
        val other = SessionCodec.encode(listOf(ChatSession(9L, "다른 방", listOf(m3), t0, t0 + 5)))
        assertEquals(2, SessionCodec.decode(ExtrasSync.mergeHistory(localJson, other)).size)
    }

    @Test
    fun multiDeviceSyncWiringImmediatePushResumePullAndSizeGuardFor1112() {
        val sync = mainSrc("sync/FirebaseSync.kt")
        // 완료 직후 즉시 push (디바운스 타이머에 마지막 턴이 유실되지 않음)
        assertTrue(sync.contains("fun onTurnFinished()"))
        assertTrue(sync.contains("flushPendingUpload()"))
        assertTrue(sync.contains("prefs.edit().putLong(\"history_at\", System.currentTimeMillis()).apply()"))
        // 복귀·세션 전환 증분 pull
        assertTrue(sync.contains("fun onChatVisible()"))
        assertTrue(sync.contains("if (!pullInFlight.compareAndSet(false, true)) return"))
        assertTrue(sync.contains("if (pendingUpload) flushPendingUpload()"))
        // 실시간 리스너: 다른 기기의 새 문서면 내 localUpdatedAt/시계와 무관하게 대화 기록 합집합 병합
        assertTrue(sync.contains("private var lastCloudDocAt: Long = 0L"))
        assertTrue(sync.contains("if (cloudAt <= lastCloudDocAt) return@addSnapshotListener"))
        assertTrue(sync.contains("lastCloudDocAt = cloudAt"))
        val listener = sync.substring(sync.indexOf("private fun startSettingsListener(uid: String)"), sync.indexOf("private suspend fun registerDevice()"))
        val extrasIdx = listener.indexOf("applyExtrasFromCloud(cloudExtras)")
        val gateIdx = listener.indexOf("cloudAt > app.settings.localUpdatedAt")
        assertTrue("extras(대화 기록)는 설정 시각 게이트보다 먼저 항상 병합", extrasIdx in 1 until gateIdx)
        // 로컬에만 있는 메시지는 클라우드로 되돌려 올린다
        assertTrue(sync.contains("if (ExtrasSync.hasLocalOnlyHistory(app.sessionStore.exportJsonForCloud(), cloud.historyJson)) pushBack = true"))
        assertTrue(sync.contains("if (pushBack && !applyingRemote) {"))
        assertTrue(sync.contains("if (merged.historyJson != local.historyJson) app.sessionStore.mergeFromCloud(merged.historyJson)"))
        // 1MiB 문서 용량 보호
        assertTrue(sync.contains("historyJson = app.sessionStore.exportJsonForCloud(),"))
        assertEquals(700_000, ChatSessionStore.CLOUD_HISTORY_MAX_BYTES)
        val hist = mainSrc("data/HistoryStore.kt")
        assertTrue(hist.contains("fun exportJsonForCloud(maxBytes: Int = CLOUD_HISTORY_MAX_BYTES): String"))
        assertTrue(hist.contains("toByteArray(Charsets.UTF_8).size"))
        // mergeFromCloud 는 updatedAt 승자가 아니라 메시지 합집합 병합 (ChatSessionStore 구현)
        val storeSrc = hist.substring(hist.indexOf("class ChatSessionStore("))
        val mergeFn = storeSrc.substring(storeSrc.indexOf("fun mergeFromCloud(cloudJson: String): Boolean"), storeSrc.indexOf("fun exportJson(): String"))
        assertTrue(mergeFn.contains("ChatSessionMerge.merge(cur, c)"))
        assertFalse("updatedAt 승자 통째 교체 제거", mergeFn.contains("if (cur == null || c.updatedAt > cur.updatedAt) {"))
        // 세션 전환·채팅 화면 복귀 시 증분 pull 배선
        val eng = mainSrc("agent/AgentEngine.kt")
        assertTrue(eng.contains("runCatching { app.sync.onChatVisible() }"))
        assertTrue(eng.contains("runCatching { app.sync.onTurnFinished() }"))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("LaunchedEffect(activeSessionId) { runCatching { app.sync.onChatVisible() } }"))
        // MainActivity.onResume → onForeground (복귀 pull) 기존 배선 유지
        assertTrue(mainSrc("ui/MainActivity.kt").contains("app.sync.onForeground()"))
    }

    // ─────────── ③ 말하는 중 끼어들기 (Barge-in) ───────────

    @Test
    fun bargeInShortGraceMicFallbackAndTapInterruptFor1112() {
        // 시작 유예 300ms (450 → 300) — 첫 문장 안에서도 끼어들 수 있다
        assertEquals(300L, BargeInGate.START_GRACE_MS)
        assertFalse(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null, elapsedMs = 299L))
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null, elapsedMs = 300L))
        // 스피커 출력보다 높은 연속 발화 프레임 확인 (에코 자기 끊김 방지)
        assertFalse(BargeInGate.shouldInterrupt(3, 65.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertTrue(BargeInGate.shouldInterrupt(4, 65.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertTrue(BargeInGate.shouldInterrupt(1, 76.0, 50.0, hasProfile = false, speakerSimilarity = null))

        // 마이크 소스 폴백 + 재시도
        val barge = mainSrc("voice/BargeIn.kt")
        assertTrue(barge.contains("openRec(MediaRecorder.AudioSource.VOICE_COMMUNICATION)"))
        assertTrue(barge.contains("?: openRec(MediaRecorder.AudioSource.VOICE_RECOGNITION)"))
        assertTrue(barge.contains("?: openRec(MediaRecorder.AudioSource.MIC)"))
        assertTrue(barge.contains("delay(90L)"))

        // 말 시작 시 인식기가 마이크를 쥐고 있으면 놓게 해 감지기가 마이크를 잡는다
        val main = mainSrc("ui/MainActivity.kt")
        val startMonitor = main.substring(main.indexOf("private fun startBargeInMonitor()"), main.indexOf("fun interruptSpeakingAndListen()"))
        assertFalse("듣는 중이면 감시기를 건너뛰던 가드 제거", startMonitor.contains("if (speech.isListeningOrStarting || listening.value) return"))
        assertTrue(startMonitor.contains("runCatching { speech.cancel() }"))
        assertTrue(startMonitor.contains("BargeInMonitor(this, app.voiceProfile)"))
        assertTrue(main.contains("fun interruptSpeakingAndListen()"))
        assertTrue(main.contains("runCatching { app.speaker.stop() }"))

        // 음성 화면 한 번 탭 → 즉시 발화 중단 → 듣기 전환 (지연 0ms)
        val live = mainSrc("ui/LiveCallScreen.kt")
        assertTrue(live.contains("if (speaking) Modifier.bouncyClick { activity.interruptSpeakingAndListen() }"))
        assertTrue(live.contains("activity.interruptSpeakingAndListen()"))
        // 채팅 말풍선도 말하는 중 탭하면 즉시 발화 중단
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("if (speakingNow) bubbleSpeaker?.stop()"))
    }

    // ─────────── ④ TTS 목소리 끊김 수리 ───────────

    @Test
    fun naturalSpeechChunksMergesShortPiecesAtSentenceBoundariesFor1112() {
        assertEquals(40, VoiceTuning.NATURAL_MIN_CHARS)
        assertEquals(350, VoiceTuning.NATURAL_MAX_CHARS)
        assertTrue(VoiceTuning.endsSentence("안녕."))
        assertTrue(VoiceTuning.endsSentence("정말?"))
        assertTrue(VoiceTuning.endsSentence("좋아!\n"))
        assertFalse(VoiceTuning.endsSentence("문장 중간"))
        assertTrue(VoiceTuning.naturalSpeechChunks(emptyList()).isEmpty())
        assertEquals(listOf("짧아."), VoiceTuning.naturalSpeechChunks(listOf("짧아.")))

        // 문장 중간에서 잘린 20자 첫 조각은 다음 조각과 합쳐진다 (말 중간 프로소디 끊김 제거)
        val cut20 = VoiceTuning.naturalSpeechChunks(listOf("안녕! 오늘 날씨가", "진짜 좋아서 산책하고 싶어.", "그리고 어제는 친구랑 게임을 했어.", "재밌었어!"))
        assertEquals("20자 조각과 뒤 문장이 합쳐져야 한다", 2, cut20.size)
        assertTrue("첫 조각은 40자 이상 문장", cut20.first().length >= VoiceTuning.NATURAL_MIN_CHARS)
        assertTrue("첫 조각은 문장 끝", VoiceTuning.endsSentence(cut20.first()))
        assertEquals(
            normalized("안녕! 오늘 날씨가 진짜 좋아서 산책하고 싶어. 그리고 어제는 친구랑 게임을 했어. 재밌었어!"),
            normalized(cut20.joinToString(" ")),
        )

        // splitCloudFast 의 20자 첫 조각 + 나머지는 하나의 긴 조각으로 합쳐진다 (내용 보존)
        val noSpace = "가".repeat(100)
        val cloud = VoiceTuning.splitCloudFast(noSpace)
        assertEquals(20, cloud.first().length)
        val merged = VoiceTuning.naturalSpeechChunks(cloud)
        assertEquals(1, merged.size)
        assertEquals(noSpace, merged.first().replace(" ", ""))

        // 이미 충분히 긴 문장들은 문장 경계 그대로 유지
        val s1 = "이것은 첫 번째 문장이고 아주 길게 이어지는 설명이야. 정말로 충분히 긴 문장이다."
        val s2 = "그리고 이것은 두 번째 문장이고 역시 아주 길게 이어지는 설명이야. 더 길게 이어 간다."
        assertTrue(s1.length >= VoiceTuning.NATURAL_MIN_CHARS && s2.length >= VoiceTuning.NATURAL_MIN_CHARS)
        assertEquals(listOf(s1, s2), VoiceTuning.naturalSpeechChunks(listOf(s1, s2)))

        // 최대 길이(350자) 안에서 합치고 넘치면 나눈다
        val big1 = "가".repeat(200) + "."
        val big2 = "나".repeat(200) + "."
        val bounded = VoiceTuning.naturalSpeechChunks(listOf(big1, big2))
        assertEquals(2, bounded.size)
        assertTrue(bounded.all { it.length <= VoiceTuning.NATURAL_MAX_CHARS })
        // 짧은 조각 여러 개는 최소 40자에 닿을 때까지 이어 붙인다
        val tiny = VoiceTuning.naturalSpeechChunks(listOf("응.", "그래.", "알았어.", "지금 바로 해 줄게.", "조금만 기다려."))
        assertTrue(tiny.all { it.length >= VoiceTuning.NATURAL_MIN_CHARS } || tiny.size == 1)
        assertEquals(normalized("응. 그래. 알았어. 지금 바로 해 줄게. 조금만 기다려."), normalized(tiny.joinToString(" ")))
    }

    @Test
    fun speakerUsesSingleSessionAudioTrackAndSingleAudioFocusFor1112() {
        val sp = mainSrc("voice/Speaker.kt")
        // 짧은 조각 병합 배선 — 클라우드 PCM · 라이브 · 신경망 · Fish · Typecast
        assertTrue(sp.contains("val pieces = VoiceTuning.naturalSpeechChunks(chunks).ifEmpty { chunks }"))
        assertTrue(sp.contains("VoiceTuning.naturalSpeechChunks(VoiceTuning.splitFirstFast(chunks).filter { it.isNotBlank() })"))
        assertTrue(sp.contains("val sub = VoiceTuning.naturalSpeechChunks(rawParts)"))
        val neural = sp.substring(sp.indexOf("private fun speakNeuralChunks("), sp.indexOf("private fun speakDeviceChunks("))
        assertTrue(neural.contains("VoiceTuning.splitCloudFast(c)"))
        assertTrue(neural.contains("session = true"))
        assertTrue(neural.contains("finishPcmSession()"))

        // 한 발화 세션 = 하나의 AudioTrack (조각마다 stop/release/drain 금지)
        assertTrue(sp.contains("private fun ensurePcmSessionTrack(sampleRate: Int, speed: Float): AudioTrack?"))
        assertTrue(sp.contains("private suspend fun finishPcmSession()"))
        assertTrue(sp.contains("private suspend fun drainAndReleasePcmSession()"))
        val playPcm = sp.substring(sp.indexOf("private suspend fun playElevenPcm("), sp.indexOf("private suspend fun finishPcmSession()"))
        assertTrue(playPcm.contains("val track = ensurePcmSessionTrack(VoiceTuning.PCM_SAMPLE_RATE, speed)"))
        assertTrue(playPcm.contains("pcmSessionFrames += frames"))
        assertFalse("조각마다 AudioTrack stop/release 하지 않는다", playPcm.contains("runCatching { track.stop() }") || playPcm.contains("track.release()"))
        assertFalse("조각마다 drain 하지 않는다", playPcm.contains("drainPcmTrack("))
        val finish = sp.substring(sp.indexOf("private suspend fun finishPcmSession()"), sp.indexOf("private fun speakElevenPcm("))
        assertTrue(finish.contains("drainPcmTrack(track, frames, VoiceTuning.PCM_SAMPLE_RATE, speed, chunkChars, baseChars)"))
        assertTrue(finish.contains("runCatching { track.stop() }"))
        assertTrue(finish.contains("runCatching { track.release() }"))
        assertTrue(finish.contains("abandonAudioFocus()"))
        assertTrue(finish.contains("delay(VoiceTuning.TAIL_DELAY_MS)"))
        assertTrue(sp.contains("private suspend fun playPcmShorts(shorts: ShortArray, sampleRate: Int, isLast: Boolean, chunkChars: Int = 0, baseChars: Int = 0, session: Boolean = false)"))
        assertTrue(sp.contains("private suspend fun playPcmBytes(bytes: ByteArray, sampleRate: Int, speed: Float, chunkChars: Int, baseChars: Int, session: Boolean = false)"))

        // 첫 조각 스트림 + 다음 2개 병렬 프리페치 · 큐 끝에서 1회만 정리
        val speak = sp.substring(sp.indexOf("private fun speakElevenPcm("), sp.indexOf("// ─────────── 1.0.112 — 발화 세션용 연속 AudioTrack"))
        assertTrue(speak.contains("startPrefetch(i + 1)"))
        assertTrue(speak.contains("startPrefetch(i + 2)"))
        assertTrue(speak.contains("playPcmBytes(bytes, VoiceTuning.PCM_SAMPLE_RATE, speed, text.length, completedChars, session = true)"))
        assertTrue(speak.contains("finishPcmSession()"))

        // 오디오 포커스 세션 유지: 시작 시 1회 획득(이미 잡고 있으면 반복 요청 금지) · 종료 시 1회 해제
        assertTrue(sp.contains("if (audioFocusHeld) return@Runnable"))
        assertTrue(sp.contains("audioFocusHeld = true"))
        assertTrue(sp.contains("audioFocusHeld = false"))
        assertTrue(sp.contains("if (!audioFocusHeld) abandonAudioFocus()"))
        val req = sp.substring(sp.indexOf("private fun requestAudioFocus()"), sp.indexOf("private fun abandonAudioFocus()"))
        assertTrue(req.contains("am.requestAudioFocus(req)"))
        assertTrue(req.contains("AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK"))
        // 기기 TTS 는 기존 QUEUE_FLUSH → QUEUE_ADD 연속 큐 유지
        assertTrue(sp.contains("tts?.speak(piece, if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, uid)"))
        // 라이브 스트리밍 종료도 세션 트랙 버퍼가 빠진 뒤 정리
        assertTrue(sp.contains("drainAndReleasePcmSession()"))
        assertTrue(sp.contains("if (pcmSessionTrack != null) releasePcmSession()"))
    }

    // ─────────── ⑥ 이전 버전 불변식 보존 + 버전·README ───────────

    @Test
    fun oldInvariantsPreservedFor1112() {
        // 1.0.111 — 피클식 ScrollEdgeFade 토큰 · Apple 저대비 팔레트
        assertEquals(116.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_TOP)
        assertEquals(172.dp, LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM)
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFFECECF0), LiquidGlassTokens.TEXT_PRIMARY)
        // 1.0.110 — 두꺼운 베벨 굴절 · 대각선 이원 림 · 라이트 컨택트 음영
        // 1.0.116 — 중앙 확대 제거 · 베벨 pow(max(t,0.0001),3.0) 굽힘 · 라이트 컨택트 유지
        assertTrue(LIQUID_GLASS_AGSL.contains("float bend = pow(max(t, 0.0001), 3.0);"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float edgeCurve = bend;"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float zoom = 1.0;"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float lensCurve = bend * refractionStrength;"))
        assertFalse(LIQUID_GLASS_AGSL.contains("centerZoom = mix("))
        assertTrue(LIQUID_GLASS_AGSL.contains("float lightContact = lightMode * (rimShadow * 0.42 + edgeCurve * 0.16);"))
        // 1.0.109 — uniform 선행 호출 · 깔끔한 WelcomeView
        val g = mainSrc("ui/LiquidGlass.kt")
        val cache = g.substring(g.indexOf("class LiquidGlassShaderCache"), g.indexOf("fun refractionBandPx("))
        val createIdx = cache.indexOf("createRuntimeShaderEffect(s, \"content\")")
        for (name in listOf("\"resolution\"", "\"touchPos\"", "\"rippleProgress\"", "\"cornerRadius\"", "\"refractionBand\"", "\"refractionStrength\"", "\"chromaticStrength\"", "\"specularStrength\"", "\"causticStrength\"")) {
            assertTrue("$name 선행 호출", cache.indexOf("setFloatUniform($name") in 1 until createIdx)
        }
        val welcome = mainSrc("ui/HomeScreen.kt").substring(
            mainSrc("ui/HomeScreen.kt").indexOf("private fun WelcomeView("),
            mainSrc("ui/HomeScreen.kt").indexOf("private fun DewActionButton("),
        )
        assertEquals(1, Regex("Text\\(").findAll(welcome).count())
        // 1.0.107 — 3대 구조적 불변식
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("안녕", false))
        assertTrue(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = false))
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        // 빈 새 대화 숨김 · 삭제 확인 팝업 유지
        val empty = ChatSession(id = 1L, title = "새 대화", messages = emptyList(), createdAt = t0, updatedAt = t0)
        val withMsg = ChatSession(id = 2L, title = "수학", messages = listOf(m(1L, Role.USER, "안녕", t0)), createdAt = t0, updatedAt = t0)
        assertEquals(listOf(2L), com.nexus.agent.data.visibleSidebarSessions(listOf(empty, withMsg)).map { it.id })
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("DeleteGuard.ask(\"대화를 삭제할까요?\""))
    }

    @Test
    fun scrollEdgeFadeIsRealBlurredFrostedMaskNotDarkWallFor1112() {
        // 사용자 지시: 위아래 블러가 검은색으로 가리는 게 아니라 "뿌옇게" 보여야 한다
        assertTrue(LiquidGlassTokens.SCROLL_EDGE_BLUR_RADIUS_DP in 18f..24f)
        assertEquals(20f, LiquidGlassTokens.SCROLL_EDGE_BLUR_RADIUS_DP, 0.0001f)
        assertTrue(LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA in 0.15f..0.25f)
        assertEquals(0.20f, LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA, 0.0001f)

        // 수직 알파 마스크 스톱: 끝단 1.0 → 0.0 (TOP) · 0.0 → 1.0 (BOTTOM), 단조 증가/감소
        val top = com.nexus.agent.ui.scrollEdgeMaskStops(com.nexus.agent.ui.ScrollEdge.TOP)
        val bottom = com.nexus.agent.ui.scrollEdgeMaskStops(com.nexus.agent.ui.ScrollEdge.BOTTOM)
        assertEquals(1f, top.first().second, 0.0001f)
        assertEquals(0f, top.last().second, 0.0001f)
        assertEquals(0f, bottom.first().second, 0.0001f)
        assertEquals(1f, bottom.last().second, 0.0001f)
        for (i in 1 until top.size) assertTrue(top[i].second <= top[i - 1].second)
        for (i in 1 until bottom.size) assertTrue(bottom[i].second >= bottom[i - 1].second)

        val g = mainSrc("ui/LiquidGlass.kt")
        val fade = g.substring(g.indexOf("fun ScrollEdgeFade("), g.indexOf("// 1.0.106 — 체감형 액체·물방울 모션 순수 함수"))
        // 진짜 backdrop GraphicsLayer 를 BlurEffect 로 흐리고
        assertTrue(fade.contains("val blurLayer = rememberGraphicsLayer()"))
        assertTrue(fade.contains("translate(left = dx, top = dy) { drawLayer(backdrop.layer) }"))
        assertTrue(fade.contains("blurLayer.renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)"))
        assertTrue(fade.contains("drawLayer(blurLayer)"))
        // Offscreen + DstIn 수직 알파 마스크
        assertTrue(fade.contains(".graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }"))
        assertTrue(fade.contains("blendMode = BlendMode.DstIn"))
        assertTrue(fade.contains("val maskStops = scrollEdgeMaskStops(edge)"))
        // 가독성 보조 틴트는 0.20 만 · 검은 벽(0.78~0.88 단색 덮기)은 블러 경로에 없다
        assertTrue(fade.contains("LiquidGlassTokens.SCROLL_EDGE_TINT_ALPHA"))
        val blurBranch = fade.substring(fade.indexOf("val density = LocalDensity.current"))
        assertFalse("블러 경로에 불투명 배경색 덮기 금지", blurBranch.contains("SCROLL_EDGE_BOTTOM_ALPHA") || blurBranch.contains("SCROLL_EDGE_TOP_ALPHA_DARK") || blurBranch.contains("SCROLL_EDGE_TOP_ALPHA_LIGHT"))
        // API 30 이하 블러 미지원에서만 기존 반투명 그라데이션 폴백
        assertTrue(fade.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && backdrop != null"))
        assertTrue(fade.contains("// API 30 이하(블러 미지원) 폴백 — 기존 반투명 그라데이션"))
        assertTrue(fade.contains("colorStops = stops.map { (pos, alpha) -> pos to bg.copy(alpha = alpha) }.toTypedArray()"))
        // 장식 레이어 — 터치 통과 유지
        assertFalse(fade.contains("pointerInput"))
        assertFalse(fade.contains("clickable"))
    }

    @Test
    fun subtleNotOverdoneGlassToneFor1112() {
        // 사용자 최종 디자인 톤: "걍 유리 효과 인듯 만듯 그정도만 넣어줘 깔끔하게 너무 과장스럽다"
        assertTrue(LiquidGlassTokens.REFRACTION_STRENGTH in 0.65f..0.85f)
        assertEquals(0.75f, LiquidGlassTokens.REFRACTION_STRENGTH, 0.0001f)
        assertTrue(LiquidGlassTokens.CHROMATIC_STRENGTH_PX in 0.7f..1.0f)
        assertEquals(0.85f, LiquidGlassTokens.CHROMATIC_STRENGTH_PX, 0.0001f)
        // 스펙큘러 림 · 대각선 림 · 코스틱 · 안쪽 광택 모두 절반 이하로 은은하게
        assertTrue(LiquidGlassTokens.SPECULAR_RIM_STRENGTH <= 0.30f)
        assertEquals(0.28f, LiquidGlassTokens.SPECULAR_RIM_STRENGTH, 0.0001f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA <= 0.32f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA <= 0.20f)
        assertTrue(LiquidGlassTokens.SPECULAR_DIAGONAL_TOP_ALPHA > LiquidGlassTokens.SPECULAR_DIAGONAL_BOTTOM_ALPHA)
        assertTrue(LiquidGlassTokens.SPECULAR_TOP_ALPHA <= 0.28f)
        assertTrue(LiquidGlassTokens.BOTTOM_RIM_ALPHA <= 0.18f)
        assertTrue(LiquidGlassTokens.INNER_GLOSS_ALPHA <= 0.10f)
        assertTrue(LiquidGlassTokens.CAUSTIC_RING_STRENGTH <= 0.45f)
        assertTrue(LiquidGlassTokens.LIGHT_RIM_SPECULAR_ALPHA <= 0.50f)
        assertTrue(LiquidGlassTokens.LIGHT_RIM_INNER_SHADOW_ALPHA <= 0.12f)
        // 셰이더 sheen(미세 벨벳 광)도 절반(0.05 → 0.025)
        assertTrue(LIQUID_GLASS_AGSL.contains("float sheen = edgeT * edgeT * 0.025;"))
        // 과한 가짜 무지개·강한 굴절 없이 실제 색분산만 아주 살짝
        assertFalse(LIQUID_GLASS_AGSL.contains("prismRainbow"))
        assertTrue(LIQUID_GLASS_AGSL.contains("float chroma = chromaticStrength * edgeChroma;"))
    }

    @Test
    fun versionBumpedTo1112AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(129, code)
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, BuildConfig.VERSION_CODE)
        assertEquals("1.0.129", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.112"))
        assertTrue(readme.indexOf("## NOX 1.0.112") < readme.indexOf("## NOX 1.0.111"))
        assertTrue(readme.contains("Version1112Test.kt"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1112Test.kt").isFile)
        // 이전 버전 섹션 유지
        for (v in listOf("## NOX 1.0.111", "## NOX 1.0.110", "## NOX 1.0.109", "## NOX 1.0.107")) {
            assertTrue("README 에 $v 섹션 유지", readme.contains(v))
        }
    }
}
