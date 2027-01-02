package com.nexus.agent

import com.nexus.agent.agent.ProactiveChat
import com.nexus.agent.agent.TeamFlow
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamRoleKind
import com.nexus.agent.agent.TeamRoleModels
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.ModelRoutePlanner
import com.nexus.agent.ai.OfflineChat
import com.nexus.agent.ai.Providers
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.GemCodec
import com.nexus.agent.data.LocalModelStore
import com.nexus.agent.ui.LockPolicy
import com.nexus.agent.voice.SystemVoiceTuning
import com.nexus.agent.voice.VoiceProfile
import com.nexus.agent.voice.VoiceProfileCalc
import com.nexus.agent.voice.WakeGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * NOX 1.0.41 —
 * ① 채팅 전환 겹침·혼잣말(ProactiveChat) 폭주 수리
 * ② 오프라인 라우팅(local-ondevice·LAN 로컬 서버 최우선) + 오프라인 채팅 직행 + 스마트 모델 분산 배정
 * ③ 자동화 협업실 역할별 다른 AI 모델 배정 (CREATOR vs CRITIC 분리 · 메시지에 모델명)
 * ④ Gem 전용 AI 모델(preferredModelKey) 직렬화·라우팅 우선순위
 * ⑤ 기기 기본 TTS 목소리(남/여 톤) · 얼굴인식 앱 잠금 · 상시 마이크 대기(내 목소리 등록)
 * ⑥ 온디바이스 기본 추천 모델 = Gemma 4 E2B
 * ⑦ 버전 41
 */
class Version141Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun plannerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRoutePlanner.kt")
    private fun teamSrc() = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
    private fun autoSrc() = src("src/main/java/com/nexus/agent/ui/AutomationScreen.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun gemSrc() = src("src/main/java/com/nexus/agent/data/GemStore.kt")
    private fun agentScreenSrc() = src("src/main/java/com/nexus/agent/ui/AgentScreen.kt")
    private fun manifestSrc() = src("src/main/AndroidManifest.xml")
    private fun gradleSrc() = src("build.gradle.kts")

    // ─────────── 1. 혼잣말(ProactiveChat) 폭주 차단 ───────────

    @Test fun proactiveChatBlocksEmptyChatAndCapsConsecutiveToOne() {
        // 빈 채팅(사용자 메시지 0개)에서는 절대 혼잣말 금지 (1.0.59: 최소 3분 이상 지나야 응답)
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 400_000L, thresholdMs = 60_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 0, consecutiveProactive = 0,
            )
        )
        // 정상 조건이면 1회 허용
        assertTrue(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 400_000L, thresholdMs = 60_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 2, consecutiveProactive = 0,
            )
        )
        // 이미 1번 혼잣말했으면 연속 2번째는 금지
        assertEquals(1, ProactiveChat.MAX_CONSECUTIVE)
        assertFalse(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 400_000L, thresholdMs = 60_000L,
                lastWasUser = false, cooldownActive = false, userMessageCount = 2, consecutiveProactive = 1,
            )
        )
        // 기존 6인자 호출(테스트 호환)은 사용자 메시지 1개로 본다
        assertTrue(
            ProactiveChat.shouldNudge(
                enabled = true, running = false, idleMs = 400_000L, thresholdMs = 60_000L,
                lastWasUser = false, cooldownActive = false,
            )
        )

        // 응답이 돌아온 사이 대화방이 바뀌거나 작업이 시작됐으면 폐기
        assertTrue(ProactiveChat.isStale(targetSessionId = 3L, currentSessionId = 4L, running = false))
        assertTrue(ProactiveChat.isStale(targetSessionId = 3L, currentSessionId = 3L, running = true))
        assertFalse(ProactiveChat.isStale(targetSessionId = 3L, currentSessionId = 3L, running = false))

        // 마지막 사용자 메시지 뒤 연속 혼잣말 횟수
        // [user, nexus(proactive), nexus(proactive)] → 2
        assertEquals(
            2,
            ProactiveChat.consecutiveAfterLastUser(
                roles = listOf(true, false, false),
                proactiveFlags = listOf(false, true, true),
            ),
        )
        // 사용자가 없으면 차단 상한(=MAX_CONSECUTIVE)으로 본다
        assertEquals(
            ProactiveChat.MAX_CONSECUTIVE,
            ProactiveChat.consecutiveAfterLastUser(listOf(false, false), listOf(false, false)),
        )
        // 사용자 메시지 직후면 0
        assertEquals(
            0,
            ProactiveChat.consecutiveAfterLastUser(listOf(false, false, true), listOf(true, false, false)),
        )

        // 소스 불변식: AgentEngine 이 proactiveJob 취소 · 세션 캡처 · 빈 채팅 차단 · 연속 1회 제한을 갖는다
        val e = engineSrc()
        assertTrue(e.contains("private var proactiveJob: Job?"))
        assertTrue(e.contains("private fun cancelProactive()"))
        assertTrue(e.contains("ProactiveChat.isStale(targetSid, _activeSessionId.value, _state.value.running)"))
        assertTrue(e.contains("consecutiveProactiveCount"))
        assertTrue(e.contains("userMessageCount = userCount"))
        assertTrue(e.contains("consecutiveProactiveCount >= ProactiveChat.MAX_CONSECUTIVE"))
        // switchSession · newSession · submit · stop 에서 취소한다
        val sw = e.indexOf("fun switchSession(id: Long)")
        val ns = e.indexOf("fun newSession(")
        val sub = e.indexOf("fun submit(text: String, attachments: List<ChatAttachment>)")
        val stop = e.indexOf("fun stop()")
        assertTrue(sw > 0 && e.substring(sw, sw + 400).contains("cancelProactive()"))
        assertTrue(ns > 0 && e.substring(ns, ns + 400).contains("cancelProactive()"))
        assertTrue(sub > 0 && e.substring(sub, sub + 500).contains("cancelProactive()"))
        assertTrue(stop > 0 && e.substring(stop, stop + 200).contains("cancelProactive()"))
    }

    @Test fun homeScreenIsolatesLazyColumnPerSession() {
        val h = homeSrc()
        // LazyColumn 전체를 세션 ID 로 key 처리
        assertTrue(h.contains("androidx.compose.runtime.key(\"chat-\$sessionId\")"))
        // 아이템 키도 세션별 분리 (1.0.46 — 중복 방어용 인덱스 + 고유 message id 포함)
        // 1.0.61 — key 는 세션ID_메시지ID 로 고정 (인덱스·time 제거)
        assertTrue(h.contains("key = { _, it -> \"\${sessionId}_\${it.id}\" }"))
        // 스크롤 상태도 세션별로 새로 만든다
        assertTrue(h.contains("androidx.compose.runtime.key(sessionId)"))
        // 타이핑 말풍선 키도 세션별
        assertTrue(h.contains("item(key = \"typing-bubble-\$sessionId\")"))
    }

    // ─────────── 2. 오프라인 라우팅 · 분산 배정 · 오프라인 채팅 직행 ───────────

    private val gemini = ChainItem("gemini", "gemini-flash-latest", vision = true)
    private val openrouter = ChainItem("openrouter", "openrouter/free", vision = true)
    private val mistral = ChainItem("mistral", "mistral-medium-latest", vision = true)
    private val groq = ChainItem("groq", "openai/gpt-oss-120b", vision = false)
    private val ollama = ChainItem("custom_local_ollama", "qwen3:4b", vision = false)
    private val localItem = ChainItem(Providers.LOCAL_ONDEVICE_ID, "gemma-4-E2B-it.litertlm", vision = false)

    private fun baseUrlOf(id: String): String? = when (id) {
        "gemini" -> "https://generativelanguage.googleapis.com/v1beta"
        "openrouter" -> "https://openrouter.ai/api/v1"
        "mistral" -> "https://api.mistral.ai/v1"
        "groq" -> "https://api.groq.com/openai/v1"
        "custom_local_ollama" -> "http://192.168.0.10:11434/v1"
        Providers.LOCAL_ONDEVICE_ID -> "local://ondevice"
        else -> null
    }

    @Test fun offlineRoutingPrefersLocalOnDeviceAndLanServers() {
        // 로컬 주소 판별
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("local://ondevice"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://192.168.0.10:11434/v1"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://10.0.0.5:1234/v1"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://172.16.0.2:11434/v1"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://172.31.255.1:11434/v1"))
        assertFalse(ModelRoutePlanner.isLocalBaseUrl("http://172.32.0.1:11434/v1"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://localhost:11434/v1"))
        assertTrue(ModelRoutePlanner.isLocalBaseUrl("http://127.0.0.1:1234/v1"))
        assertFalse(ModelRoutePlanner.isLocalBaseUrl("https://generativelanguage.googleapis.com/v1beta"))
        assertFalse(ModelRoutePlanner.isLocalBaseUrl("https://api.groq.com/openai/v1"))
        assertFalse(ModelRoutePlanner.isLocalBaseUrl(""))
        assertFalse(ModelRoutePlanner.isLocalBaseUrl(null))

        // 오프라인: 온라인 API(Gemini·OpenRouter)는 제외, 온디바이스 + LAN Ollama 만 남는다
        val chain = listOf(gemini, openrouter, ollama, localItem)
        val offline = ModelRoutePlanner.forNetwork(chain, online = false, localItem = localItem, baseUrlOf = ::baseUrlOf)
        assertTrue("오프라인에선 온디바이스가 최우선", offline.isNotEmpty() && offline.first().providerId == Providers.LOCAL_ONDEVICE_ID)
        assertTrue("LAN Ollama 도 오프라인에서 쓸 수 있어야 한다", offline.any { it.key == ollama.key })
        assertFalse("Gemini 는 오프라인 후보에서 빠진다", offline.any { it.providerId == "gemini" })
        assertFalse("OpenRouter 도 빠진다", offline.any { it.providerId == "openrouter" })

        // 체인에 온디바이스 항목이 없어도 준비돼 있으면 자동으로 맨 앞에 넣는다
        val noLocalChain = listOf(gemini, ollama)
        val injected = ModelRoutePlanner.forNetwork(noLocalChain, online = false, localItem = localItem, baseUrlOf = ::baseUrlOf)
        assertEquals(2, injected.size)
        assertEquals(Providers.LOCAL_ONDEVICE_ID, injected.first().providerId)
        assertEquals("gemma-4-E2B-it.litertlm", injected.first().modelId)

        // 오프라인 + 로컬 모델도 LAN 서버도 없으면 빈 목록 (AgentEngine 이 한국어 안내를 낸다)
        val none = ModelRoutePlanner.forNetwork(listOf(gemini, openrouter), online = false, localItem = null, baseUrlOf = ::baseUrlOf)
        assertTrue(none.isEmpty())

        // 온라인일 때는 원래 순서 그대로
        val online = ModelRoutePlanner.forNetwork(chain, online = true, localItem = localItem, baseUrlOf = ::baseUrlOf)
        assertEquals("1.0.119 온라인에선 온디바이스 로컬 모델 제외", chain.filter { it.providerId != Providers.LOCAL_ONDEVICE_ID }, online)

        // 오프라인 채팅 안내 문구 (요청한 한국어 문장 그대로)
        assertEquals(
            "지금 인터넷이 꺼져 있어. 인터넷 될 때 설정 → AI 모델 → 온디바이스 로컬 AI에서 모델 하나 받아 두면 비행기 모드에서도 바로 채팅할 수 있어.",
            OfflineChat.NO_MODEL_MESSAGE,
        )
        assertTrue(OfflineChat.NO_MODEL_MESSAGE.contains("인터넷이 꺼져 있어"))
        assertTrue(OfflineChat.NO_MODEL_MESSAGE.contains("온디바이스 로컬 AI"))
        assertTrue(OfflineChat.NO_MODEL_MESSAGE.contains("비행기 모드"))
        assertTrue(OfflineChat.forceLocalChat(offline = true, hasOfflineModel = true))
        assertFalse(OfflineChat.forceLocalChat(offline = true, hasOfflineModel = false))
        assertFalse(OfflineChat.forceLocalChat(offline = false, hasOfflineModel = true))

        // 소스 불변식: ModelRouter 실시간 오프라인 감지 + 주입 가능한 isOnline · 로컬 모델 자동 주입
        val r = routerSrc()
        assertTrue(r.contains("import android.net.ConnectivityManager"))
        assertTrue(r.contains("import android.net.NetworkCapabilities"))
        assertTrue(r.contains("@Volatile var isOnline: () -> Boolean"))
        assertTrue(r.contains("fun isOffline(): Boolean"))
        assertTrue(r.contains("NET_CAPABILITY_INTERNET"))
        assertTrue(r.contains("fun localOnDeviceItem(): ChainItem?"))
        assertTrue(r.contains("fun hasOfflineModel(): Boolean"))
        assertTrue(r.contains("ModelRoutePlanner.forNetwork(quickFirst, online, localItem, baseUrlOf, explicitLocalOnly = localOnly)"))
        assertTrue(plannerSrc().contains("object ModelRoutePlanner"))
        assertTrue(plannerSrc().contains("object OfflineChat"))

        // 소스 불변식: AgentEngine.submit → start 오프라인 직행 경로
        val e = engineSrc()
        assertTrue(e.contains("val offline = !app.router.refreshOnline()"))
        assertTrue(e.contains("app.router.hasOfflineModel()"))
        assertTrue(e.contains("addChat(ChatItem(Role.NEXUS, OfflineChat.NO_MODEL_MESSAGE, model = OfflineChat.LOCAL_LABEL))"))
        assertTrue(e.contains("runChat(goal, conversation, attachments, offline = true)"))
        assertTrue(e.contains("private suspend fun runChat("))
        // 1.0.42 — 타임아웃 확대: 온라인 180초 · 오프라인 360초 (attempt 60초 / 300초)
        assertTrue(e.contains("withTimeout(if (offline) 360_000L else 180_000L)"))
        assertTrue(e.contains("attemptTimeoutMs = if (offline) 300_000L else 60_000L"))
        // 오프라인일 땐 외부 플러그인(외부 API)을 부르지 않는다
        assertTrue(e.contains("val pluginData = if (offline) \"\" else runCatching { pluginContext(goal) }.getOrDefault(\"\")"))
        // 클라우드 동기화도 오프라인에선 실패를 내지 않게 건너뛴다
        val sync = src("src/main/java/com/nexus/agent/sync/FirebaseSync.kt")
        assertTrue(sync.contains("app.router.isOnline()"))
    }

    @Test fun smartRoutingSpreadsAcrossProvidersAndDoesNotMonopolizeGemini() {
        val pool = listOf(gemini, openrouter, mistral, groq)
        // GENERAL(일반 대화)에서도 한 제공업체가 1순위를 독점하지 않고 사용량에 따라 돌아가며 선택된다
        val usage = mutableMapOf<String, Int>()
        val picks = mutableListOf<String>()
        repeat(4) {
            val ordered = ModelRoutePlanner.spread(pool, TaskDomain.GENERAL) { item -> usage[item.key] ?: 0 }
            assertEquals(4, ordered.size)
            // 인접 후보가 같은 제공업체가 아니다 (제공업체마다 모델 1개씩인 풀)
            ordered.zipWithNext().forEach { (a, b) -> assertFalse(a.providerId == b.providerId) }
            val pick = ordered.first()
            picks += pick.providerId
            usage[pick.key] = (usage[pick.key] ?: 0) + 1
        }
        assertEquals("4번 대화에서 4개 제공업체가 골고루 쓰여야 한다: $picks", 4, picks.toSet().size)
        // 같은 대화가 이어져도 같은 제공업체만 반복되지 않는다
        assertTrue(picks.take(3).toSet().size >= 3)

        // CODING: 최고점 특화 모델(claude · codestral 86)이 상위 밴드를 이루고 사용량에 따라 번갈아 1순위
        val hydrogen = ChainItem("gemini", "gemini-4-hydrogen", vision = true)
        val codestral = ChainItem("mistral", "codestral-latest", vision = false)
        val codingPool = listOf(gemini, codestral, hydrogen, openrouter, groq)
        val first = ModelRoutePlanner.spread(codingPool, TaskDomain.CODING) { 0 }.first()
        assertEquals("gemini-4-hydrogen", first.modelId)
        val second = ModelRoutePlanner.spread(codingPool, TaskDomain.CODING) { if (it.key == hydrogen.key) 1 else 0 }.first()
        assertEquals("codestral-latest", second.modelId)
        // 점수 낮은 일반 모델은 코딩 1순위로 올라오지 않는다
        assertFalse(ModelRoutePlanner.spread(codingPool, TaskDomain.CODING) { 0 }.take(2).any { it.providerId == "groq" })
    }

    // ─────────── 3. 자동화 협업실 역할별 다른 AI 모델 ───────────

    @Test fun teamRoleModelsAssignDifferentAiPerRoleAndSeparateCreatorFromCritic() {
        val usable = listOf(gemini, openrouter, mistral, groq, localItem)
        val roles = TeamFlow.defaultRoles(TeamPreset.RESEARCH) // 기획자·조사원·작성자·비평가 4역할
        assertEquals(4, roles.size)
        val assigned = TeamRoleModels.assign(roles, usable, TeamPreset.RESEARCH)
        assertEquals(4, assigned.size)
        assertEquals("역할마다 서로 다른 모델", 4, assigned.values.map { it.key }.toSet().size)
        assertEquals("4개 제공업체에 고루 분산", 4, assigned.values.map { it.providerId }.toSet().size)
        assigned.values.forEach { assertTrue("usable 에 있는 모델이어야 한다", usable.contains(it)) }

        // CREATOR 와 CRITIC 은 반드시 다른 제공업체/모델
        val creator = assigned[roles.first { it.kind == TeamRoleKind.CREATOR }.id]!!
        val critic = assigned[roles.first { it.kind == TeamRoleKind.CRITIC }.id]!!
        assertNotNull(creator)
        assertNotNull(critic)
        assertTrue("비평가는 작성자와 다른 모델", creator.key != critic.key)
        assertTrue("비평가는 작성자와 다른 제공업체", creator.providerId != critic.providerId)

        // 개발/제작 팀: 작성/개발자가 2명이면 둘도 서로 다른 모델
        val buildRoles = TeamFlow.defaultRoles(TeamPreset.BUILD)
        val buildAssigned = TeamRoleModels.assign(buildRoles, usable, TeamPreset.BUILD)
        val creators = buildRoles.filter { it.kind == TeamRoleKind.CREATOR }.map { buildAssigned[it.id]!! }
        assertEquals(2, creators.size)
        assertTrue("작성/개발자 2명도 서로 다른 모델", creators[0].key != creators[1].key)
        val buildCritic = buildAssigned[buildRoles.first { it.kind == TeamRoleKind.CRITIC }.id]!!
        assertTrue("비평가는 마지막 작성자(lead creator)와 다른 제공업체", buildCritic.providerId != creators.last().providerId)

        // 모델이 2개뿐이어도 CREATOR 와 CRITIC 은 서로 다른 모델을 쓴다
        val two = listOf(gemini, mistral)
        val twoAssigned = TeamRoleModels.assign(roles, two, TeamPreset.RESEARCH)
        val c2 = twoAssigned[roles.first { it.kind == TeamRoleKind.CREATOR }.id]!!
        val k2 = twoAssigned[roles.first { it.kind == TeamRoleKind.CRITIC }.id]!!
        assertTrue(c2.key != k2.key)

        // 사용 가능한 모델이 없으면 빈 배정 (엔진이 기본 라우팅으로 폴백)
        assertTrue(TeamRoleModels.assign(roles, emptyList(), TeamPreset.RESEARCH).isEmpty())

        // 소스 불변식: TeamMessage.model · TeamLlmReply · postMsg(model) · 화면 말풍선 표시 · 대화목록 동기화
        val t = teamSrc()
        assertTrue(t.contains("val model: String = \"\""))
        assertTrue(t.contains("data class TeamLlmReply"))
        assertTrue(t.contains("object TeamRoleModels"))
        assertTrue(t.contains("private val llmForRole:"))
        assertTrue(t.contains("private val candidatesFor:"))
        assertTrue(t.contains("TeamRoleModels.assign(p.roles, usableModels(), p.preset)"))
        assertTrue(t.contains("model = raw?.modelLabel.orEmpty()"))
        assertTrue(t.contains("model = draft.modelLabel"))
        assertTrue(t.contains("model = fb.modelLabel"))
        assertTrue(t.contains("model = finalReply.modelLabel"))
        assertTrue(t.contains("put(\"model\", m.model)"))
        assertTrue(t.contains("val modelTag = listOf(tag, m.model)"))
        assertTrue(t.contains("appTeamLlmForRole"))
        assertTrue(t.contains("prefer = prefer, attemptTimeoutMs = 90_000L"))
        val a = autoSrc()
        assertTrue(a.contains("if (m.model.isNotBlank())"))
        assertTrue(a.contains("· \${m.model}"))
    }

    // ─────────── 4. Gem 전용 AI 모델 ───────────

    @Test fun gemPreferredModelKeyRoundTripsAndRoutesFirst() {
        val gem = AgentGem(
            id = "g_custom", name = "코딩 코치", description = "코드 리뷰",
            instructions = "짧게", preferredModelKey = "mistral/codestral-latest",
        )
        val json = gem.toJson()
        assertEquals("mistral/codestral-latest", json.optString("preferredModel"))
        val back = AgentGem.fromJson(json)
        assertNotNull(back)
        assertEquals("mistral/codestral-latest", back!!.preferredModelKey)

        // 예전 JSON(preferredModel 키 없음)도 호환 — 빈 문자열(자동)
        val old = AgentGem.fromJson(org.json.JSONObject().put("id", "g_old").put("name", "옛 에이전트"))
        assertNotNull(old)
        assertEquals("", old!!.preferredModelKey)
        assertEquals("", AgentGem.cleanPreferredModelKey(null))
        assertEquals("gemini/gemini-flash-latest", AgentGem.cleanPreferredModelKey("  gemini/gemini-flash-latest  "))

        // GemCodec 전체 왕복
        val codec = GemCodec.decode(GemCodec.encode(listOf(gem)))
        assertEquals(1, codec.size)
        assertEquals("mistral/codestral-latest", codec.first().preferredModelKey)

        // 소스 불변식: Gem 모델 필드·직렬화·편집 화면 드롭다운·Engine 1순위 prefer
        assertTrue(gemSrc().contains("val preferredModelKey: String = \"\""))
        assertTrue(gemSrc().contains(".put(\"preferredModel\", preferredModelKey)"))
        assertTrue(gemSrc().contains("preferredModelKey = cleanPreferredModelKey(o.optString(\"preferredModel\"))"))
        val s = agentScreenSrc()
        assertTrue(s.contains("전용 AI 모델"))
        assertTrue(s.contains("preferredModelKey = AgentGem.cleanPreferredModelKey(preferredModelKey)"))
        assertTrue(s.contains("자동 (기본)"))
        val e = engineSrc()
        assertTrue(e.contains("private fun gemPrefer(): String? = activeGem()?.preferredModelKey?.takeIf { it.isNotBlank() }"))
        assertTrue(e.contains("prefer = gemPrefer()"))
        assertTrue(e.contains("prefer = gemPrefer() ?: sticky"))
        assertTrue(e.contains("prefer = gemPrefer() ?: top?.key"))
    }

    // ─────────── 5. 기기 기본 TTS 목소리 (남/여 톤) ───────────

    @Test fun systemTtsVoiceTuningPicksToneOrInstalledVoice() {
        // 자동: pitch 1.0 그대로
        val auto = SystemVoiceTuning.resolve("", listOf("ko-kr-x-abc"))
        assertEquals("", auto.voiceName)
        assertEquals(1.0f, auto.pitch, 0.001f)

        // 남성 톤 · 실제 남성 음성이 없으면 pitch 0.78
        val maleFallback = SystemVoiceTuning.resolve(SystemVoiceTuning.MALE, listOf("ko-kr-x-female-1", "ko-kr-x-abc"))
        assertEquals("", maleFallback.voiceName)
        assertEquals(0.78f, maleFallback.pitch, 0.001f)

        // 남성 톤 · 실제 남성 음성이 있으면 그 음성 + pitch 1.0
        val maleReal = SystemVoiceTuning.resolve(SystemVoiceTuning.MALE, listOf("ko-kr-x-female-1", "ko-kr-x-male-2"))
        assertEquals("ko-kr-x-male-2", maleReal.voiceName)
        assertEquals(1.0f, maleReal.pitch, 0.001f)
        assertEquals(SystemVoiceTuning.MALE, SystemVoiceTuning.genderOf("ko-kr-x-male-2"))
        // "female" 안의 "male" 에 속지 않는다
        assertEquals(SystemVoiceTuning.FEMALE, SystemVoiceTuning.genderOf("ko-kr-x-female-1"))

        // 여성 톤 · 실제 여성 음성이 없으면 pitch 1.05
        val femaleFallback = SystemVoiceTuning.resolve(SystemVoiceTuning.FEMALE, listOf("ko-kr-x-abc"))
        assertEquals("", femaleFallback.voiceName)
        assertEquals(1.05f, femaleFallback.pitch, 0.001f)
        val femaleReal = SystemVoiceTuning.resolve(SystemVoiceTuning.FEMALE, listOf("ko-kr-x-female-1"))
        assertEquals("ko-kr-x-female-1", femaleReal.voiceName)
        assertEquals(1.0f, femaleReal.pitch, 0.001f)

        // 실제 voice 이름을 고르면 그 음성 사용
        val real = SystemVoiceTuning.resolve("ko-kr-x-abc", listOf("ko-kr-x-abc", "ko-kr-x-def"))
        assertEquals("ko-kr-x-abc", real.voiceName)
        assertEquals(1.0f, real.pitch, 0.001f)
        // 설치 안 된 이름이면 자동으로 폴백
        assertEquals("", SystemVoiceTuning.resolve("ko-kr-missing", listOf("ko-kr-x-abc")).voiceName)

        assertEquals("자동 (기기 기본)", SystemVoiceTuning.label(""))
        assertEquals("남성 톤", SystemVoiceTuning.label(SystemVoiceTuning.MALE))
        assertEquals("여성 톤", SystemVoiceTuning.label(SystemVoiceTuning.FEMALE))

        // 설정 저장 키 · Speaker 적용 · 설정 화면 피커
        val st = settingsSrc()
        assertTrue(st.contains("var systemTtsVoice: String"))
        assertTrue(st.contains("putString(\"system_tts_voice\""))
        assertTrue(st.contains("SYSTEM_TTS_VOICE_MALE"))
        assertTrue(st.contains("SYSTEM_TTS_VOICE_FEMALE"))
        val sp = speakerSrc()
        assertTrue(sp.contains("object SystemVoiceTuning"))
        assertTrue(sp.contains("MALE_PITCH = 0.78f"))
        assertTrue(sp.contains("FEMALE_PITCH = 1.05f"))
        assertTrue(sp.contains("fun scanSystemVoices()"))
        // 1.0.42 — 오프라인 지원 한국어 음성만 고르도록 SystemVoiceFilter 로 분리 (인터넷 필요 음성은 제외)
        assertTrue(sp.contains("SystemVoiceFilter.offlineKorean(infos)"))
        assertTrue(sp.contains("object SystemVoiceFilter"))
        assertTrue(sp.contains("t.setPitch(pick.pitch)"))
        assertTrue(sp.contains("val systemVoices: StateFlow<List<String>>"))
        assertTrue(sp.contains("fun primeSystemTts()"))
        val o = otherSrc()
        assertTrue(o.contains("기기 기본 목소리 (인터넷 없을 때)"))
        assertTrue(o.contains("남성 톤"))
        assertTrue(o.contains("여성 톤"))
        assertTrue(o.contains("SystemVoiceTuning.AUTO"))
    }

    // ─────────── 6. 얼굴인식 앱 잠금 ───────────

    @Test fun biometricLockPolicyAndSources() {
        // 콜드 스타트(backgroundedMs = MAX) → 잠금
        assertTrue(LockPolicy.shouldLockOnResume(enabled = true, locked = false, backgroundedMs = Long.MAX_VALUE))
        // 10초 미만 짧은 전환(파일 선택기 등)은 다시 잠그지 않는다
        assertFalse(LockPolicy.shouldLockOnResume(enabled = true, locked = false, backgroundedMs = 5_000L))
        // 10초 이상 백그라운드 → 다시 잠금
        assertTrue(LockPolicy.shouldLockOnResume(enabled = true, locked = false, backgroundedMs = LockPolicy.RELOCK_AFTER_MS))
        // 설정 꺼짐 → 항상 false / 이미 잠겨 있으면 유지
        assertFalse(LockPolicy.shouldLockOnResume(enabled = false, locked = true, backgroundedMs = 99_999L))
        assertTrue(LockPolicy.shouldLockOnResume(enabled = true, locked = true, backgroundedMs = 0L))
        assertTrue(LockPolicy.shouldUnlock(success = true))
        assertFalse(LockPolicy.shouldUnlock(success = true, error = true))
        assertFalse(LockPolicy.shouldUnlock(success = false))

        // 의존성 · 설정 · 화면
        assertTrue(gradleSrc().contains("androidx.biometric:biometric:1.1.0"))
        val st = settingsSrc()
        assertTrue(st.contains("var biometricLock: Boolean"))
        assertTrue(st.contains("putBoolean(\"biometric_lock\""))
        val lockSrc = src("src/main/java/com/nexus/agent/ui/BiometricLock.kt")
        assertTrue(lockSrc.contains("object LockPolicy"))
        assertTrue(lockSrc.contains("object BiometricLock"))
        assertTrue(lockSrc.contains("BiometricPrompt.PromptInfo.Builder()"))
        assertTrue(lockSrc.contains("BiometricManager.Authenticators.BIOMETRIC_STRONG"))
        assertTrue(lockSrc.contains("BiometricManager.Authenticators.BIOMETRIC_WEAK"))
        assertTrue(lockSrc.contains("BiometricManager.Authenticators.DEVICE_CREDENTIAL"))
        assertTrue(lockSrc.contains("PROMPT_TITLE"))
        assertTrue(lockSrc.contains("fun AppLockOverlay("))

        val m = mainSrc()
        assertTrue("MainActivity 가 FragmentActivity 를 상속한다", m.contains("class MainActivity : FragmentActivity()"))
        assertTrue(m.contains("import androidx.fragment.app.FragmentActivity"))
        assertTrue(m.contains("lockApp()"))
        assertTrue(m.contains("LockPolicy.shouldLockOnResume(app.settings.biometricLock, locked.value, bgMs)"))
        assertTrue(m.contains("BiometricLock.prompt("))
        assertTrue(m.contains("override fun onResume()"))
        assertTrue(m.contains("AppLockOverlay("))
        assertTrue(m.contains("BackHandler(enabled = activity.locked.value)"))

        val o = otherSrc()
        assertTrue(o.contains("앱 잠금 (얼굴인식 · 생체인증)"))
        assertTrue(o.contains("앱 잠금 사용"))
        assertTrue(o.contains("s.biometricLock = bioDraft"))
        assertTrue(o.contains("BiometricLock.canAuthenticate(activity)"))
    }

    // ─────────── 7. 내 목소리 등록 · 상시 마이크 대기 ───────────

    private fun tone(freq: Double, seconds: Double = 1.0, amp: Double = 9000.0, sr: Int = 16000, harmonic: Double = 0.4): ShortArray {
        val n = (sr * seconds).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / sr
            val v = sin(2.0 * PI * freq * t) + harmonic * sin(2.0 * PI * freq * 2 * t) + 0.25 * sin(2.0 * PI * freq * 3 * t)
            (v / 1.65 * amp).roundToInt().coerceIn(-32767, 32767).toShort()
        }
    }

    @Test fun voiceProfileExtractsPitchBandsAndSimilarity() {
        val low = VoiceProfileCalc.extract(tone(120.0), 16000)
        val high = VoiceProfileCalc.extract(tone(260.0), 16000)
        val lowAgain = VoiceProfileCalc.extract(tone(122.0), 16000)

        assertTrue("유효 프레임이 있어야 한다: ${low.frames}", low.frames > 5)
        assertTrue("120Hz 신호 피치 추정: ${low.avgPitchHz}", low.avgPitchHz in 105f..140f)
        assertTrue("260Hz 신호 피치 추정: ${high.avgPitchHz}", high.avgPitchHz in 235f..290f)
        assertEquals("밴드 6종 비율 합은 1", 1f, low.bands.sum(), 0.02f)
        assertTrue(low.zcr > 0f && low.rms > 0f)
        assertTrue("낮은 소리(120Hz)는 낮은 밴드 에너지가 더 커야 한다", low.bands.first() > low.bands.last())

        // 같은 목소리는 유사도가 높고, 다른 피치(남 vs 여)는 낮다
        val same = VoiceProfileCalc.similarity(low, lowAgain)
        val diff = VoiceProfileCalc.similarity(low, high)
        assertTrue("비슷한 피치 유사도($same) ≥ 0.85", same >= 0.85f)
        assertTrue("다른 피치 유사도($diff) < 0.7", diff < 0.70f)
        assertTrue("자기 자신 유사도는 1에 가깝다", VoiceProfileCalc.similarity(low, low) >= 0.99f)

        // 무음은 프레임 0 → 유사도 0
        val silent = VoiceProfileCalc.extract(ShortArray(8000), 16000)
        assertEquals(0, silent.frames)
        assertEquals(0f, VoiceProfileCalc.similarity(silent, low), 0.0001f)

        // JSON 왕복
        val back = VoiceProfile.fromJson(low.toJson())
        assertNotNull(back)
        assertEquals(low.avgPitchHz, back!!.avgPitchHz, 0.01f)
        assertEquals(low.bands.size, back.bands.size)
        assertEquals(low.frames, back.frames)
        assertEquals(null, VoiceProfile.fromJson(org.json.JSONObject()))

        // 소스 불변식: 16kHz AudioRecord 녹음 · 저장 · 유사도 비교 · 서비스 · 매니페스트 · 설정 UI
        val store = src("src/main/java/com/nexus/agent/voice/VoiceProfileStore.kt")
        assertTrue(store.contains("class VoiceProfileStore"))
        assertTrue(store.contains("suspend fun enroll(seconds: Int = 3)"))
        assertTrue(store.contains("AudioRecord("))
        assertTrue(store.contains("ENCODING_PCM_16BIT"))
        assertTrue(store.contains("VoiceProfileCalc.extract("))
        assertTrue(store.contains("voice_profile.json"))
        val svc = src("src/main/java/com/nexus/agent/voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("class AlwaysOnVoiceService : Service()"))
        assertTrue(svc.contains("const val POLL_MS = 200L"))
        assertTrue(svc.contains("const val CAPTURE_MS = 1200L"))
        assertTrue(svc.contains("startForeground("))
        assertTrue(svc.contains("WakeGate.isWake(db, thresholdDb)"))
        assertTrue(svc.contains("noiseFloorDb, settings.wakeDbThreshold, settings.autoWakeDb,"))
        assertTrue(svc.contains("calibrationOffsetDb = calibrationOffsetDb,"))
        assertTrue(svc.contains("VoiceProfileCalc.similarity(sample, profile)"))
        assertTrue(svc.contains("WakeGate.speakerMatches(similarity, hasProfile = profile != null)"))
        assertTrue(svc.contains("ACTION_WAKE"))
        assertTrue(svc.contains("foregroundServiceType=\"microphone\"") || manifestSrc().contains("foregroundServiceType=\"microphone\""))
        val man = manifestSrc()
        assertTrue(man.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(man.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))
        assertTrue(man.contains("android.permission.RECORD_AUDIO"))
        assertTrue(man.contains(".voice.AlwaysOnVoiceService"))
        val st = settingsSrc()
        assertTrue(st.contains("var alwaysOnVoice: Boolean"))
        assertTrue(st.contains("putBoolean(\"always_on_voice\""))
        assertTrue(st.contains("var wakeDbThreshold: Int"))
        assertTrue(st.contains("putInt(\"wake_db_threshold\""))
        assertTrue(st.contains("WAKE_DB_DEFAULT = 40"))
        val appSrc = src("src/main/java/com/nexus/agent/NexusApp.kt")
        assertTrue(appSrc.contains("lateinit var voiceProfile: VoiceProfileStore"))
        assertTrue(appSrc.contains("voiceProfile = VoiceProfileStore(this)"))
        val o = otherSrc()
        assertTrue(o.contains("내 목소리 등록 (3초 녹음)"))
        assertTrue(o.contains("상시 마이크 대기 (무음 절전모드)"))
        assertTrue(o.contains("app.voiceProfile.enroll(3)"))
        assertTrue(o.contains("app.voiceProfile.clear()"))
        assertTrue(o.contains("AlwaysOnVoiceService.sync(activity)"))
        assertTrue(o.contains("s.alwaysOnVoice = alwaysOnDraft"))
        assertTrue(o.contains("s.wakeDbThreshold = wakeDbDraft.toInt()"))
    }

    @Test fun wakeGateDecidesByDbAndSpeakerMatch() {
        val loud = ShortArray(3200) { i -> (sin(2.0 * PI * 220.0 * i / 16000.0) * 9000).roundToInt().toShort() }
        val quiet = ShortArray(3200) { i -> (sin(2.0 * PI * 220.0 * i / 16000.0) * 40).roundToInt().toShort() }
        val dbLoud = WakeGate.dbOf(loud)
        val dbQuiet = WakeGate.dbOf(quiet)
        assertTrue("큰 소리 dB($dbLoud) 가 기준(52) 이상", WakeGate.isWake(dbLoud, 52))
        assertFalse("조용한 소리 dB($dbQuiet) 는 기준 미만", WakeGate.isWake(dbQuiet, 52))
        assertTrue(dbLoud > dbQuiet + 20)
        assertEquals(0.0, WakeGate.dbOf(ShortArray(100)), 0.0001)
        assertEquals(40, com.nexus.agent.data.Settings.WAKE_DB_DEFAULT)
        assertEquals(3200, WakeGate.pollSamples())
        assertEquals(19200, WakeGate.captureSamples())
        assertEquals(16, WakeGate.SAMPLE_RATE / 1000)

        // 프로필 미등록이면 누구 목소리든 통과, 등록돼 있으면 유사도 기준 이상만
        assertTrue(WakeGate.speakerMatches(similarity = null, hasProfile = false))
        assertFalse(WakeGate.speakerMatches(similarity = null, hasProfile = true))
        assertTrue(WakeGate.speakerMatches(similarity = 0.8f, hasProfile = true))
        assertFalse(WakeGate.speakerMatches(similarity = 0.4f, hasProfile = true))
        assertEquals(WakeGate.MIN_SIMILARITY, 0.50f, 0.0001f)
    }

    // ─────────── 8. 온디바이스 기본 추천 모델 = Gemma 4 E2B ───────────

    @Test fun localModelCatalogFirstIsGemma4E2BRecommended() {
        val first = LocalModelStore.PRESETS.first()
        assertEquals("gemma-4-e2b", first.id)
        assertEquals("Gemma 4 E2B IT (litertlm)", first.label)
        assertEquals("gemma-4-E2B-it.litertlm", first.fileName)
        assertTrue("첫 모델은 추천이어야 한다", first.recommended)
        assertFalse("Gemma 4 E2B 는 공개 직접 다운로드", first.gated)
        assertTrue(LocalModelStore.isSupportedFile(first.fileName))
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
            first.url,
        )
        assertEquals(2367, first.sizeMb)
        assertTrue(first.note.contains("Gemma"))
        assertEquals("presetById 로도 찾힌다", first, LocalModelStore.presetById("gemma-4-e2b"))
        assertEquals(1, LocalModelStore.PRESETS.count { it.recommended })

        // 기존 Qwen · SmolLM · gated Gemma 3 1B 는 대안으로 남아 있고 추천=false
        val others = LocalModelStore.PRESETS.drop(1)
        assertTrue(others.none { it.recommended })
        val qwen = LocalModelStore.presetById("qwen25_05b")
        assertNotNull(qwen)
        assertFalse(qwen!!.recommended)
        assertEquals(547, qwen.sizeMb)
        assertNotNull(LocalModelStore.presetById("qwen25_15b"))
        assertNotNull(LocalModelStore.presetById("smollm_135m"))
        val gated = LocalModelStore.presetById("gemma3_1b")
        assertNotNull(gated)
        assertTrue(gated!!.gated)
        assertTrue(gated.url.isEmpty())
        assertTrue(gated.pageUrl.startsWith("https://huggingface.co/"))

        // 소스 불변식
        val store = src("src/main/java/com/nexus/agent/data/LocalModelStore.kt")
        assertTrue(store.contains("val CATALOG: List<LocalModelPreset> = listOf("))
        assertTrue(store.contains("gemma-4-E2B-it.litertlm"))
        assertTrue(store.contains("val PRESETS: List<LocalModelPreset> get() = CATALOG"))
    }

    // ─────────── 9. 버전 41 ───────────

    @Test fun versionBumpedTo141() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        // 1.0.42 — 버전 관례(>= 41)대로 완화: 최신 version.properties 는 1.0.42 이상이다
        assertTrue("versionCode 는 41 이상이어야 한다 (실제 $code)", code >= 41)
        assertTrue(props.contains("versionName=1.0.$code"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.41"))
        assertTrue(readme.contains("## NOX 1.0.40"))
        assertTrue(readme.contains("Gemma 4 E2B") || readme.contains("Gemma"))
        assertTrue(readme.contains("얼굴인식") || readme.contains("생체인증"))
        assertTrue(readme.contains("상시 마이크 대기"))
        assertTrue(readme.contains("오프라인"))
    }
}
