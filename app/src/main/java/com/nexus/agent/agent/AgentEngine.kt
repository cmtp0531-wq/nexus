package com.nexus.agent.agent

import android.content.Intent
import android.os.SystemClock
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.RouterReply
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.ExportFormat
import com.nexus.agent.ai.FileExportIntent
import com.nexus.agent.ai.FileExportPlan
import com.nexus.agent.ai.FileOrganizeIntent
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ai.PromptPurpose
import com.nexus.agent.ai.LlmException
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.NanoBananaApi
import com.nexus.agent.ai.OfflineChat
import com.nexus.agent.ai.OfflineChatPolicy
import com.nexus.agent.ai.ModelHealthRegistry
import com.nexus.agent.ai.ModelRoutePlanner
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.ui.RichBlockParser
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.ChatTitle
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.GemContext
import com.nexus.agent.data.GemPolicy
import com.nexus.agent.data.GemSpecialty
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.data.PluginConnection
import com.nexus.agent.data.PluginDef
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.PluginRouter
import com.nexus.agent.data.Project
import com.nexus.agent.data.RemoteRoute
import com.nexus.agent.data.RemoteRouter
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleMath
import com.nexus.agent.data.Settings
import com.nexus.agent.data.StepLog
import com.nexus.agent.data.TaskRecord
import com.nexus.agent.data.UniqueIds
import com.nexus.agent.data.VaultEntry
import com.nexus.agent.data.VaultStore
import com.nexus.agent.device.NoxNotice
import com.nexus.agent.device.NoxNotificationListener
import com.nexus.agent.github.GitHubPolicy
import com.nexus.agent.github.GitHubTools
import com.nexus.agent.web.WebAgentLoop
import com.nexus.agent.web.WebDomMap
import com.nexus.agent.schedule.ScheduleAlarm
import com.nexus.agent.ui.MainActivity
import com.nexus.agent.voice.LiveSpeech
import com.nexus.agent.voice.VoiceContextCorrector
import com.nexus.agent.voice.VoiceTuning
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.SpeakingMood
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Role { USER, NEXUS, SYSTEM }

/** 채팅에 첨부된 사진·파일 (1.0.22 — 파일/사진 분석) */
data class ChatAttachment(
    val name: String,
    val mime: String = "",
    val text: String? = null,
    val imageJpegB64: String? = null,
)

data class ChatItem(
    val role: Role,
    val text: String,
    val time: Long = System.currentTimeMillis(),
    val model: String = "",
    /** 웹 검색 출처 (1.0.22 — Perplexity식 출처 카드) */
    val sources: List<WebSource> = emptyList(),
    /** 첨부한 파일·사진 이름 */
    val files: List<String> = emptyList(),
    /** 1.0.24 — 깊게 생각하기: 답변 아래 접히는 '참여 AI 분석 N건' 카드에 쓰는 개별 AI 의견 */
    val deepOpinions: List<DeepOpinion> = emptyList(),
    /** 1.0.25 — 채팅에 붙는 파일 다운로드 첨부 카드 (자동 저장 금지 → [다운로드]·[열기]·[보관함에 저장]) */
    val generatedFiles: List<GeneratedFileAttachment> = emptyList(),
    /** 1.0.35 — 사용자가 첨부한 사진의 말풍선 미리보기(메모리 전용 · HistoryStore 저장 JSON에는 넣지 않는다) */
    val userImageB64: String? = null,
    /** 1.0.43 — 특정 말풍선 인용 답장 (원본 시각 · 화자 · 미리보기 글) */
    val replyToId: Long = 0L,
    val replyToSender: String = "",
    val replyToText: String = "",
    /** 1.0.43 — 이모지 리액션 (AI [react:😂] + 사용자 길게 눌러 붙인 👍❤️😂🔥😮) */
    val reactions: List<String> = emptyList(),
    /** 1.0.45 — 카톡식 읽음 표시: 사용자 메시지를 AI 가 아직 읽지 않았으면 1 (숫자 감소는 단톡방 TeamMessage) */
    val unreadCount: Int = 0,
    /** 1.0.45 — AI 가 이 메시지를 읽기 시작한 시각 (0 이면 아직 안 읽음). `방금 읽음` 표시에 쓴다 */
    val justReadAt: Long = 0L,
    /** 1.0.45 — 오프라인에서 보낸 메시지가 AI 에게 가지 못하고 전송 실패로 남은 상태 */
    val sendFailed: Boolean = false,
    /** 1.0.46 — 절대 겹치지 않는 단조 증가 메시지 ID (LazyColumn 중복 키 크래시 방지 · JSON 저장) */
    val id: Long = UniqueIds.next(),
    /** 1.0.53 — streamText 스트리밍으로 이미 화면에 출력된 응답인지 (말풍선 전환 시 0부터 다시 타이핑하지 않는다) */
    val streamed: Boolean = false,
    /** 1.0.55 — ✨ 프롬프트 자동수정으로 다듬어진 프롬프트 (원문 말풍선 아래 작은 캡션으로 표시) */
    val refinedPrompt: String = "",
    /** 1.0.80 — 클로드식 실시간 사고 과정 로그 (완료 후에도 접힌 '생각 과정' 카드로 남아 눌러서 펼쳐 본다) */
    val thinkingLog: String = "",
    /** 1.0.84 — 이 작업이 실패·미완료로 끝났는지 (생각 과정 카드에 '완료' 대신 '실패'로 표시 — 거짓 완료 방지) */
    val thinkingFailed: Boolean = false,
    /** 1.0.88 — 모카식 2단 채팅의 1단계 '첫 반응' 말풍선 (본 작업 완료 말풍선과 구분 · 실패 안전망 replied 계산에서 제외) */
    val quickAck: Boolean = false,
    /** 1.0.115 — 단일 글쓰기 박스(WRITING_BOX) 결과 — 말풍선 분할 없이 글쓰기 카드 하나로 렌더링한다 */
    val writingBox: Boolean = false,
)

data class AgentState(
    val running: Boolean = false,
    val goal: String = "",
    /** 1.0.96 — 진행 카드 제목: 내부 설계 장문 대신 보여 줄 깔끔한 사용자 친화 작업명 (비어 있으면 [TaskProgressUi.taskTitle] 이 만든다) */
    val taskTitle: String = "",
    val stepNo: Int = 0,
    val maxSteps: Int = 60,
    val status: String = "대기 중",
    val activeModel: String = "",
    val steps: List<StepLog> = emptyList(),
    val pendingQuestion: String? = null,
    val overlayResult: String? = null,
    val lastStatus: String = "",
    val startedAt: Long = 0L,
    /** 모델이 적어 둔 진행 메모 (끝낸 일 / 남은 일) */
    val progress: String = "",
    /** 모델이 정리한 요청 핵심 한 줄 (클로드식 요청 정리). 작업 시작 시 명령으로 채우고 첫 응답에서 다듬는다. */
    val requestSummary: String = "",
    /** 지금 왜 이 행동을 하는지 — 현재 추론 한 문장 */
    val thought: String = "",
    /** 1.0.80 — 클로드식 실시간 사고 과정 누적 로그 (라우터 판단 → 도구/원격/검색/코딩 실행까지) */
    val thinkingLog: String = "",
    /** 순수 대화 모드 (화면 조작 없이 짧은 대화만 — 작업 카드를 띄우지 않는다) */
    val chatting: Boolean = false,
    /** 마지막으로 작업이 끝난 시각 (캐릭터 표정용) */
    val finishedAt: Long = 0L,
    /** 지금 진행 중인 단계의 표정 (THINKING·FOCUSED·WORKING·SCRUTINIZING·CAUTIOUS…) — AI 가 고른 mood 또는 단계 기준 */
    val stageMood: Mood? = null,
    /** 마지막 답변에 어울리는 표정 (AI 가 붙인 [mood:…] / 최종 결과 기준) */
    val responseMood: Mood? = null,
    /** responseMood 가 정해진 시각 */
    val responseMoodAt: Long = 0L,
    /** 1.0.22 — 채팅 안 코딩 능력이 동작 중/결과 표시 */
    val coding: Boolean = false,
    /** 코딩 4단계 진행 상황 (요구사항 분석 → 구조·UI 설계 → 코드 작성 → 아티팩트 생성) */
    val codingSteps: List<CodingStep> = emptyList(),
    /** 1.0.36 — 피클식 친구 채팅 UX: 응답 생성·여러 말풍선 전송 중 '입력 중…' 점 3개 말풍선 표시 */
    val typing: Boolean = false,
    /** 1.0.24 — 깊게 생각하기(다중 AI 병렬 종합) 동작 중/진행 상황 */
    val deepThink: Boolean = false,
    /** 병렬 분석에 참여하는 AI별 진행 상태 (관점 · 모델명 · 완료/실패) */
    val deepSteps: List<DeepStep> = emptyList(),
    /** 1.0.47 — 실시간 SSE 스트리밍으로 지금 도착한 AI 말풍선 원문 (첫 조각 도착 즉시 화면에 타이핑) */
    val streamText: String = "",
    /** 1.0.47 — 음성 동기화(나오면서 읽기) 시작 시각 — 이 시각 기준으로 말한 만큼 글자가 흘러나온다 */
    val streamSpeechAt: Long = 0L,
    /** 1.0.47 — 지금 스트리밍 말풍선이 음성과 동기화되는 중인지 */
    val streamVoice: Boolean = false,
    /** 1.0.47 — 스트리밍 말풍선을 만들고 있는 모델 이름 */
    val streamModel: String = "",
    /** 1.0.53 — 자료조사(웹 검색·심층리서치) 작업인지 — 복잡한 작업에만 사고과정 카드를 띄운다 */
    val research: Boolean = false,
    /** 1.0.53 — 화면 조작·도구 실행(에이전트 루프) 작업인지 — 복잡한 작업에만 사고과정 카드를 띄운다 */
    val screenControl: Boolean = false,
    /** 1.0.99 — 마지막 실패의 실제 원인 한 줄 (예: 오프라인 상태 · 요청 시간 초과 · API 한도 초과(429)) — 실패 표시/재시도 줄에 그대로 보여 준다 */
    val lastFailureCause: String = "",
    /** 1.0.117 — 4층 뇌 구조 1층: 화면 조작 루프의 단계 체크리스트 (진행 카드에 표시) */
    val checklist: List<PlanStep> = emptyList(),
    /** 1.0.117 — 4층 뇌 구조 2층: 지금까지 쌓인 작업 메모(notes) 개수 (진행 카드에 표시) */
    val notesCount: Int = 0,
)

/**
 * 1.0.53 — 사고과정(요청 정리 · 추론 · 단계별 실행) 표시 정책 (순수 Kotlin · 단위 테스트 대상).
 * 사용자 지시: "사고과정은 복잡한 작업 시킬 때만 뜨는 거야. 밑에 계속 뜨니까 거슬리네"
 *  - 단순 일반 대화·빠른 응답·글쓰기·학습처럼 한 번의 답으로 끝나는 턴에는 말풍선 아래 사고과정 카드를 띄우지 않는다.
 *  - 코딩 · 깊게 생각하기 · 자료조사 · 화면 조작 · 다단계 도구 실행(실제 추론·도구 호출)일 때만 보여 준다.
 *  - "생각 중…" 같은 형식적인 한 줄 안내만 있는 경우도 사고과정으로 치지 않는다.
 */
object ThoughtPolicy {
    private val FORMAL_HINTS = listOf("생각 중", "작업 중", "요청을 정리", "명령을 분석", "준비 중", "처리 중", "대기 중")

    /** 형식적인 한 줄 안내("생각 중…" 등)뿐인 추론인지 */
    fun isFormalHint(thought: String): Boolean {
        val t = thought.trim().trimEnd('…', '.', ' ')
        if (t.isEmpty()) return true
        return FORMAL_HINTS.any { t == it || t == it + "하는 중" || (t.startsWith(it) && t.length <= it.length + 4) }
    }

    fun shouldShow(
        coding: Boolean = false,
        deepThink: Boolean = false,
        research: Boolean = false,
        screenControl: Boolean = false,
        steps: Int = 0,
        reasonedSteps: Int = 0,
        thought: String = "",
    ): Boolean {
        if (coding || deepThink || research || screenControl) return true
        if (steps > 1 || reasonedSteps > 0) return true
        return steps > 0 && thought.isNotBlank() && !isFormalHint(thought)
    }

    /** 지금 AgentState 로 사고과정 카드를 보여 줄지 */
    fun fromState(state: AgentState): Boolean = shouldShow(
        coding = state.coding,
        deepThink = state.deepThink,
        research = state.research,
        screenControl = state.screenControl,
        steps = state.steps.size,
        reasonedSteps = state.steps.count { it.thought.isNotBlank() && !isFormalHint(it.thought) },
        thought = state.thought,
    )
}

/**
 * 1.0.42 — 능력 중복(멀티) 선택 계획 (순수 Kotlin · 단위 테스트 대상).
 * 글쓰기·코딩·학습·검색/심층리서치·깊게 생각하기는 서로 독립 토글이라 여러 개가 동시에 켜질 수 있다.
 * 우선순위(learning → coding → writing → search → deep)로 주 능력 하나를 정하고,
 * 나머지는 보조 시스템 지침 + (검색이 켜져 있으면) 먼저 모은 웹 근거로 합쳐 실행한다.
 */
data class CapabilityPlan(
    val learning: Boolean = false,
    val writing: Boolean = false,
    val coding: Boolean = false,
    val search: String = "off",
    val deepThink: Boolean = false,
) {
    val searchOn: Boolean get() = search == "search" || search == "deep"
    val deepSearch: Boolean get() = search == "deep"

    /** 주 능력 (이미지·동영상 미디어는 start() 에서 따로 먼저 처리) */
    fun primary(): String = when {
        learning -> "learning"
        coding -> "coding"
        writing -> "writing"
        searchOn -> "search"
        deepThink -> "deep"
        else -> "general"
    }

    /** 함께 켜진 능력 목록 (주 능력 포함) */
    fun activeLabels(): List<String> = buildList {
        if (learning) add("학습")
        if (coding) add("코딩")
        if (writing) add("글쓰기")
        if (searchOn) add(if (deepSearch) "심층리서치" else "검색")
        if (deepThink) add("깊게 생각하기")
    }

    /** 주 능력 말고 함께 켜진 보조 능력 수 */
    fun comboCount(primary: String = primary()): Int = listOf(
        learning && primary != "learning",
        coding && primary != "coding",
        writing && primary != "writing",
        searchOn && primary != "search",
        deepThink && primary != "deep",
    ).count { it }

    /** 두 개 이상의 채팅 능력이 동시에 켜져 있는지 */
    val isCombo: Boolean get() = comboCount() > 0

    companion object {
        fun from(settings: Settings): CapabilityPlan = CapabilityPlan(
            learning = settings.learningMode,
            coding = settings.codingMode,
            writing = settings.writingMode,
            search = settings.searchMode,
            deepThink = settings.deepThink,
        )
    }
}

/** 1.0.42 — 함께 켜진 능력의 보조 지침·근거 수집 여부 (순수 함수) */
object CapabilityCombo {
    /** 주 능력 시스템 프롬프트 뒤에 붙일 다른 능력들의 지침 */
    fun extraSystem(plan: CapabilityPlan, primary: String): String {
        val sb = StringBuilder()
        if (plan.learning && primary != "learning") sb.append("\n\n").append(Prompt.learningComboBlock())
        if (plan.coding && primary != "coding") sb.append("\n\n").append(Prompt.codingComboBlock())
        if (plan.writing && primary != "writing") sb.append("\n\n").append(Prompt.writingComboBlock())
        if (plan.deepThink && primary != "deep") sb.append("\n\n").append(Prompt.deepThinkComboBlock())
        if (plan.searchOn && primary != "search") sb.append("\n\n").append(Prompt.webEvidenceComboBlock())
        return sb.toString()
    }

    /** 주 능력을 실행하기 전에 웹 검색 근거를 먼저 모아야 하는지 (검색 능력이 함께 켜져 있을 때) */
    fun needsEvidence(plan: CapabilityPlan, primary: String): Boolean = plan.searchOn && primary != "search"
}

/**
 * NEXUS 의 두뇌: 명령 해석 → 계획 → 실행 → 결과 확인 → (실패하면) 재계획 을 반복한다.
 */
class AgentEngine(private val app: NexusApp) {

    private val _state = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = _state

    private val _chat = MutableStateFlow<List<ChatItem>>(emptyList())
    val chat: StateFlow<List<ChatItem>> = _chat

    private val _activeSessionId = MutableStateFlow<Long?>(null)
    val activeSessionId: StateFlow<Long?> = _activeSessionId

    private var job: Job? = null
    /**
     * 1.0.49 — 대화방별 실행 중 작업. 방 A 가 응답을 만드는 중에도 다른 방 B 에서 새로 질문할 수 있고,
     * 다른 방으로옮겨도 A 의 작업은 취소되지 않고 끝까지 배경에서 완료된다.
     */
    private val sessionJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    /**
     * 1.0.49 — 방별 '이번 턴에 AI 말풍선이 실제로 추가됐는지' 플래그.
     * 응답이 아예 나오지 않고 running=false 로 끝나는 무응답 버그를 막는 안전망의 기준이다.
     */
    private val repliedThisTurn = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()
    /**
     * 1.0.46 — 지금 실행 중인 코루틴이 어느 대화방에서 시작됐는지 (ThreadLocal + asContextElement).
     * 사용자가 다른 대화방을 선택/새 대화를 만들어도 진행 중이던 이전 방 작업이 새 방 화면·기록을 더럽히지 않게
     * `addChat`·`persistCurrentSession`·`set` 이 이 값과 현재 활성 대화방을 비교해 걸러 낸다.
     */
    private val callSessionId = ThreadLocal<Long>()
    private fun isStaleBackgroundCall(): Boolean {
        val sid = callSessionId.get() ?: return false
        return sid > 0L && sid != (_activeSessionId.value ?: -1L)
    }
    /** 직전 요청이 작업(화면 조작·도구 사용)이었는지 — "계속", "그거 눌러" 같은 이어 가기 판단용 */
    private var lastWasTask by PerRoom(false)
    /** 1.0.52 — 직전 요청이 **화면 조작** 이었는지 (글쓰기·검색 뒤의 "다시" 를 화면 조작으로 보내지 않게) */
    private var lastWasDevice by PerRoom(false)

    // 1.0.85 — 네이티브 앱 화면 전환 전 사용자 확인 대기 상태
    //  "이 작업은 앱 화면을 띄워야 조작할 수 있는데, 지금 열어서 진행할까?" → 사용자가 승인하면 그대로 실행한다
    private var pendingScreenSwitchGoal: String? = null
    private var screenSwitchApprovedGoal: String? = null
    /** 1.0.52 — 배경에서 일하는 방들의 진행 상태. 다시 그 방을 열면 하던 단계 그대로 보인다 */
    private val roomStates = java.util.concurrent.ConcurrentHashMap<Long, AgentState>()
    /** 1.0.52 — 화면은 하나뿐이므로 태블릿 조작은 방이 여럿이어도 한 번에 하나씩 한다 */
    private val screenLock = Mutex()

    private fun roomId(): Long = callSessionId.get()?.takeIf { it > 0L } ?: _activeSessionId.value ?: -1L

    /**
     * 1.0.52 — 방마다 따로 두는 값. 예전에는 엔진 전체가 하나를 함께 써서, 두 방에서 동시에 일하면
     * 의도·목적·직전 아티팩트가 서로 섞였다. 작업 코루틴에서는 그 작업을 시작한 방의 값을 읽고 쓴다.
     */
    private inner class PerRoom<T : Any>(private val initial: T) {
        private val values = java.util.concurrent.ConcurrentHashMap<Long, T>()
        operator fun getValue(owner: Any?, p: kotlin.reflect.KProperty<*>): T = values[roomId()] ?: initial
        operator fun setValue(owner: Any?, p: kotlin.reflect.KProperty<*>, value: T) { values[roomId()] = value }
    }
    /** 1.0.47 — 초고속 의도 분류 결과 (일반 소통·업무·코딩·글쓰기 → 가장 빠른 AI / Gemini / Claude·GPT / GPT·Claude 배정) */
    private var fastIntent: IntentKind by PerRoom(IntentKind.UNKNOWN)
    /** 1.0.49 — 2단계 협업 라우팅: 이번 턴의 목적 (CHAT · RESEARCH · CODING · WRITING · LEARNING) */
    private var turnPurpose: PromptPurpose by PerRoom(PromptPurpose.CHAT)

    /** 1.0.49 — 지금 설정에서 켜 둔 `+` 능력 이름 집합 (목적 판별·프롬프트 보조용) */
    private fun currentAbilities(): Set<String> {
        val s = app.settings
        val set = mutableSetOf<String>()
        when (s.searchMode) {
            Settings.SEARCH_DEEP -> set += "research"
            Settings.SEARCH_QUICK -> set += "search"
        }
        if (s.codingMode) set += "coding"
        if (s.writingMode) set += "writing"
        if (s.learningMode) set += "learning"
        return set
    }

    /**
     * 1.0.49 — ✨ 프롬프트 보조가 켜져 있으면 사용자 원문을 목적별로 구조화·보강해 AI 에 넘긴다.
     * 화면 말풍선·대화 기록에는 사용자가 쓴 원문이 그대로 남는다.
     */
    private fun aiGoal(goal: String): String =
        if (app.settings.promptAssistEnabled) Prompt.enrichUserPrompt(goal, fastIntent, currentAbilities()) else goal
    /** 직전 작업(run)에서 실제로 실행한 핵심 행동 요약 — 모델이 바뀌어도 앞 작업 맥락을 이어받게 */
    private var recentActions by PerRoom("")
    /** 1.0.36 — 지금 대화방의 모드 (ChatSession.mode 로 저장되어 사이드바 배지·복원에 쓰인다) */
    private var currentMode: String by PerRoom(ChatSession.MODE_GENERAL)
    /** 1.0.81 — 이번 요청이 음성인식(STT)으로 들어왔는지 (음성인식 맥락 교정 프롬프트 지침용) · 1.0.129 방별 격리 */
    private var voiceInputTurn: Boolean by PerRoom(false)
    /** 1.0.45 — 지금 대화방이 로컬 AI 전용(오프라인) 대화방인지 */
    private var currentLocalOnly: Boolean by PerRoom(false)
    /** 1.0.36 — 클로드 코드식: 현재 활성/직전 아티팩트 이름·전체 코드 (후속 수정 시 기존 코드를 컨텍스트로 넘긴다) */
    var lastArtifactName: String by PerRoom(""); private set
    var lastArtifactCode: String by PerRoom(""); private set
    /** 1.0.49 — 방별로 AI가 답하는 중 연달아 보낸 메시지를 큐에 쌓았다가 합쳐서 응답 */
    private val pendingBySession = java.util.concurrent.ConcurrentHashMap<Long, ArrayDeque<String>>()
    private fun pendingFor(sid: Long = callSessionId.get() ?: _activeSessionId.value ?: -1L): ArrayDeque<String> =
        pendingBySession.computeIfAbsent(sid) { ArrayDeque() }
    /** 1.0.36 — 먼저 말 걸기(혼잣말) 판단용: 마지막 사용자 활동 시각 · 마지막 선톡 시각 */
    @Volatile private var lastUserActivityAt: Long = System.currentTimeMillis()
    @Volatile private var lastProactiveAt: Long = 0L
    private val proactiveLock = Any()
    /** 1.0.41 — 진행 중인 먼저 말 걸기(혼잣말) 작업. 대화방 전환·새 대화·전송·중지 때 즉시 취소한다 */
    private var proactiveJob: Job? = null
    /** 1.0.41 — 마지막 사용자 발화 뒤 AI 가 연달아 혼잣말한 횟수 (최대 [ProactiveChat.MAX_CONSECUTIVE]) */
    @Volatile private var consecutiveProactiveCount: Int = 0
    /** 다른 기기에서 받은 원격 명령의 결과를 기다리는 곳 (FirebaseSync) */
    private var remoteWaiter: CompletableDeferred<RemoteOutcome>? = null

    /** 원격 명령 실행 결과 */
    data class RemoteOutcome(val ok: Boolean, val text: String)

    private fun set(f: (AgentState) -> AgentState) {
        // 1.0.46 — 다른 대화방으로 전환된 뒤 백그라운드에서 늦게 끝난 이전 작업의 상태 갱신은 새 방을 덮지 않는다
        // 1.0.52 — 대신 그 방의 진행 상태로 보관했다가 방을 다시 열 때 보여 준다
        if (isStaleBackgroundCall()) {
            roomStates.compute(roomId()) { _, old -> f(old ?: AgentState(running = true)) }
            return
        }
        _state.update(f)
    }

    /**
     * 1.0.80 — 클로드식 사고 과정: AI 가 실제로 무엇을 어떻게 이해했고 어떤 경로/도구를 골랐는지
     * 한 줄씩 실시간으로 [AgentState.thought] 와 [AgentState.thinkingLog] 에 누적한다.
     * "요청 정리 · 완료 (0단계)" 같은 형식적 단계 표기 대신 실제 판단 내용을 보여 준다.
     */
    private fun think(line: String) {
        val l = InlineCommandParser.stripTags(line).trim()
        if (l.isEmpty()) return
        set { st ->
            val cur = st.thinkingLog
            val last = cur.lines().lastOrNull()?.trim()
            val next = when {
                cur.isBlank() -> l
                last == l -> cur
                else -> cur + "\n" + l
            }
            st.copy(thought = l, thinkingLog = next.takeLast(THINKING_LOG_MAX_CHARS))
        }
    }

    /** 완료된 턴의 말풍선에 그 턴의 실제 사고 과정을 접힌 카드로 남긴다 */
    private fun withThinking(item: ChatItem): ChatItem {
        if (item.role != Role.NEXUS) return item
        // 1.0.124 — 일반 대화·단순 응답에는 '생각 과정 · 완료' 카드를 붙이지 않는다 (복잡한 작업만 ThoughtPolicy 통과)
        if (!ThoughtPolicy.fromState(_state.value)) return item
        val log = _state.value.thinkingLog.trim()
        return if (log.isBlank() || item.thinkingLog.isNotBlank()) item else item.copy(thinkingLog = log)
    }

    /**
     * 1.0.80 — 스트리밍 중이거나 완료된 답변에 완성된 인라인 명령 태그 `({({({...})})})` 가 새로 나타나면
     * 중복 실행 없이 즉시 기기 조작을 실행한다 ("말로만 끝내지 말고 바로 실행").
     */
    private fun launchInlineCommands(raw: String, executed: MutableSet<String>) {
        if (raw.isBlank() || !raw.contains("({")) return
        for (tag in InlineCommandParser.extractTags(raw)) {
            val cmd = tag.command ?: continue
            val key = "${tag.start}:${tag.raw}"
            if (!executed.add(key)) continue
            app.appScope.launch {
                inlineCommandMutex.withLock {
                    runCatching { executeInlineCommand(cmd) }
                }
            }
        }
    }

    private val inlineCommandMutex = Mutex()

    /** 1.0.80 — 인라인 명령 태그 하나를 실제 기기 조작으로 실행한다 */
    private suspend fun executeInlineCommand(cmd: InlineCommandParser.Command): String {
        val svc = NexusAccessibilityService.instance
        suspend fun quick(c: QuickCommands.Cmd): String? {
            return try { QuickDevice(svc ?: app, svc).run(c)?.answer } catch (e: CancellationException) { throw e } catch (t: Throwable) { null }
        }
        return try {
            when (cmd) {
                is InlineCommandParser.Command.OpenApp -> {
                    runCatching { DeviceTools.prepareScreen(app, svc, unlockPin = app.secure.getDeviceUnlockPin()) }
                    DeviceTools.openApp(app, cmd.name).second
                }
                is InlineCommandParser.Command.OpenUrl -> DeviceTools.openUrl(app, cmd.url).second
                InlineCommandParser.Command.OpenSettings -> openSystemSettings().second
                InlineCommandParser.Command.Unlock -> runUnlockFastPath()
                is InlineCommandParser.Command.Search -> {
                    val site = when (cmd.site) {
                        "youtube" -> QuickCommands.Site.YOUTUBE
                        "naver" -> QuickCommands.Site.NAVER
                        "maps" -> QuickCommands.Site.MAPS
                        "play" -> QuickCommands.Site.PLAY
                        else -> QuickCommands.Site.GOOGLE
                    }
                    quick(QuickCommands.Cmd.Search(cmd.query, site)) ?: "검색 화면을 열지 못했어요."
                }
                is InlineCommandParser.Command.Tap -> quick(QuickCommands.Cmd.Tap(cmd.label)) ?: "'${cmd.label}'를 찾지 못했어요."
                is InlineCommandParser.Command.Type -> quick(QuickCommands.Cmd.Type(cmd.text)) ?: "입력할 칸을 찾지 못했어요."
                InlineCommandParser.Command.Back -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.BACK)) ?: "뒤로 가지 못했어요."
                InlineCommandParser.Command.Home -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.HOME)) ?: "홈으로 가지 못했어요."
                InlineCommandParser.Command.Recents -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.RECENTS)) ?: "최근 앱을 열지 못했어요."
                InlineCommandParser.Command.Notifications -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.NOTIFICATIONS)) ?: "알림창을 열지 못했어요."
                InlineCommandParser.Command.QuickSettings -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.QUICK_SETTINGS)) ?: "빠른 설정을 열지 못했어요."
                InlineCommandParser.Command.Screenshot -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.SCREENSHOT)) ?: "스크린샷을 찍지 못했어요."
                InlineCommandParser.Command.Lock -> quick(QuickCommands.Cmd.Press(QuickCommands.Global.LOCK)) ?: "화면을 잠그지 못했어요."
                is InlineCommandParser.Command.Scroll -> {
                    val dir = when (cmd.direction) { "up" -> QuickCommands.Dir.UP; "left" -> QuickCommands.Dir.LEFT; "right" -> QuickCommands.Dir.RIGHT; else -> QuickCommands.Dir.DOWN }
                    quick(QuickCommands.Cmd.Scroll(dir, cmd.times)) ?: "스크롤하지 못했어요."
                }
                is InlineCommandParser.Command.Volume -> {
                    val q = when (cmd.direction) {
                        "up" -> QuickCommands.Cmd.Volume(delta = 2)
                        "down" -> QuickCommands.Cmd.Volume(delta = -2)
                        "mute" -> QuickCommands.Cmd.Volume(percent = 0)
                        else -> QuickCommands.Cmd.Volume(percent = cmd.percent)
                    }
                    quick(q) ?: "볼륨을 조절하지 못했어요."
                }
                is InlineCommandParser.Command.Alarm -> DeviceTools.setAlarm(app, cmd.hour, cmd.minute, "NOX 알람").second
                is InlineCommandParser.Command.Timer -> DeviceTools.setTimer(app, cmd.seconds, "NOX 타이머").second
                is InlineCommandParser.Command.Torch -> quick(QuickCommands.Cmd.Torch(cmd.on)) ?: "손전등을 바꾸지 못했어요."
                // 1.0.85 — 시선 마우스 인라인 명령: gaze on|off · 시선마우스 켜|꺼
                is InlineCommandParser.Command.GazeCursor -> {
                    app.settings.gazeCursorEnabled = cmd.on
                    if (cmd.on) {
                        // 1.0.88 — 카메라 단독 점유: 마지막에 켠 쪽이 쓴다 (공중 손 제스처는 내리고 토글도 끔)
                        app.settings.handAirGestureEnabled = false
                        com.nexus.agent.hand.HandAirService.stop(app)
                        if (com.nexus.agent.gaze.GazeCursorService.start(app)) "시선 마우스를 켰어요. 눈동자로 커서를 움직이고, 한 곳에 0.85초 머물면 클릭해요."
                        else "시선 마우스를 켜지 못했어요 — 카메라 권한과 '다른 앱 위에 표시' 권한을 확인해 주세요."
                    } else {
                        com.nexus.agent.gaze.GazeCursorService.stop(app)
                        "시선 마우스를 껐어요."
                    }
                }
                // 1.0.88 — 공중 손 제스처 인라인 명령: hand on|off · 손마우스 켜|꺼 · 공중손 켜|꺼 · 에어마우스 on|off
                is InlineCommandParser.Command.HandAir -> {
                    app.settings.handAirGestureEnabled = cmd.on
                    if (cmd.on) {
                        app.settings.gazeCursorEnabled = false
                        com.nexus.agent.gaze.GazeCursorService.stop(app)
                        if (com.nexus.agent.hand.HandAirService.start(app)) "공중 손 제스처를 켰어요. 검지 끝으로 커서를 움직이고, 엄지+검지 집기면 클릭, 길게 집고 이동하면 드래그, 두 손가락으로 위아래로 스크롤, 주먹을 0.35초 쥤다 펴면 뒤로가기예요."
                        else "공중 손 제스처를 켜지 못했어요 — 카메라 권한과 '다른 앱 위에 표시' 권한을 확인해 주세요."
                    } else {
                        com.nexus.agent.hand.HandAirService.stop(app)
                        "공중 손 제스처를 껐어요."
                    }
                }
                is InlineCommandParser.Command.Media -> {
                    val m = when (cmd.action) {
                        "pause" -> QuickCommands.Media.PAUSE
                        "next" -> QuickCommands.Media.NEXT
                        "prev" -> QuickCommands.Media.PREVIOUS
                        else -> QuickCommands.Media.PLAY
                    }
                    quick(QuickCommands.Cmd.Playback(m)) ?: "재생 상태를 바꾸지 못했어요."
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            "조작 실패: ${t.message?.take(80)}"
        }
    }

    private fun openSystemSettings(): Pair<Boolean, String> = try {
        app.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true to "설정을 열었어요."
    } catch (e: Exception) {
        DeviceTools.openApp(app, "설정")
    }

    /**
     * 1.0.80 — 잠금해제 패스트패스: AI 루프를 돌지 않고 즉시 prepareScreen 으로 잠금을 푼다.
     *  - 저장된 PIN 이 있으면 PIN 입력까지 자동 해제, 없으면 스와이프만 시도하고 PIN 설정 안내를 덧붙인다.
     */
    private suspend fun runUnlockFastPath(): String {
        val pin = app.secure.getDeviceUnlockPin()
        DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, swipe = true, unlockPin = pin)
        return when {
            !DeviceTools.isLocked(app) -> LockUnlockCommand.UNLOCKED_REPLY
            pin.isNullOrBlank() -> LockUnlockCommand.NO_PIN_GUIDE
            else -> LockUnlockCommand.STILL_LOCKED_REPLY
        }
    }

    init {
        // 앱을 다시 켜면 마지막으로 보던 대화방과 그 내용을 그대로 복원한다.
        val store = app.sessionStore
        val existing = store.sessions.value
        // 1.0.75 — 자동화(mode="team") 대화방은 AgentEngine 이 절대 열지 않는다 (자동화 완료 후 일반 채팅 AI 침입 방지)
        val active = existing.firstOrNull { it.id == store.activeId && it.mode != ChatSession.MODE_TEAM }
            ?: existing.firstOrNull { it.mode != ChatSession.MODE_TEAM }
        val s = active ?: store.create(emptyList(), now = System.currentTimeMillis())
        _activeSessionId.value = s.id
        store.setActive(s.id)
        currentMode = ChatSession.cleanMode(s.mode)
        currentLocalOnly = s.isLocalOnly
        _chat.value = s.messages
    }

    /** 1.0.45 — 로컬 AI 전용 새 채팅방의 첫 안내 말풍선 */
    private fun localGreeting() = ChatItem(
        Role.NEXUS,
        "로컬 AI (오프라인) 대화방이야. 인터넷이 끊겨도 태블릿 온디바이스 모델이나 같은 와이파이 PC 로컬 AI 로 바로 답해줄게. 설정 → AI 모델에서 로컬 모델을 받아 둬.",
        model = OfflineChat.LOCAL_LABEL,
    )

    private fun currentSession(): ChatSession? =
        app.sessionStore.sessions.value.firstOrNull { it.id == roomId() }

    /** 1.0.52 — 이 작업이 속한 방의 메시지 (배경 작업이면 저장된 그 방의 기록) */
    private fun roomMessages(): List<ChatItem> =
        if (isStaleBackgroundCall()) currentSession()?.messages.orEmpty() else _chat.value

    /** 다른 방으로 옮기기 전에, 지금 방이 일하는 중이면 진행 상태를 맡겨 둔다 */
    private fun parkState() {
        val sid = _activeSessionId.value ?: return
        if (_state.value.running && sessionJobs[sid]?.isActive == true) roomStates[sid] = _state.value else roomStates.remove(sid)
    }

    /** 지금 대화 내용을 현재 대화방에 저장한다. 첫 사용자 메시지면 제목도 자동으로 붙인다. */
    private fun persistCurrentSession(titleHint: String? = null, touch: Boolean = true) {
        if (isStaleBackgroundCall()) return
        val store = app.sessionStore
        val now = System.currentTimeMillis()
        val cur = currentSession()
        // 1.0.75 — 자동화 대화방에는 일반 채팅이 말풍선·제목을 덮어쓰지 않는다
        if (cur != null && !AutomationChatGuard.canAgentUseRoom(cur.mode)) return
        val msgs = _chat.value
        val firstUser = titleHint ?: msgs.firstOrNull { it.role == Role.USER }?.text
        val title = when {
            cur != null && cur.title != ChatSession.DEFAULT_TITLE -> cur.title
            firstUser != null -> ChatSession.titleFrom(firstUser)
            else -> ChatSession.DEFAULT_TITLE
        }
        val mode = ChatSession.cleanMode(currentMode)
        if (cur == null) {
            val s = store.create(msgs, title, now, mode = mode, localOnly = currentLocalOnly)
            _activeSessionId.value = s.id
        } else {
            // 1.0.46 — touch=false (AI 답변·읽음 처리·백그라운드 보정)는 updatedAt 을 새로 찍지 않는다.
            //          그래야 백그라운드에서 늦게 끝난 다른 방의 저장이 방금 보낸 방(이미지·동영상 스튜디오 등)을 아래로 밀어내지 않는다.
            val stamp = if (touch) now else cur.updatedAt
            store.upsert(cur.copy(title = title, messages = msgs, updatedAt = stamp, mode = mode))
        }
    }

    /**
     * 1.0.49 — 다른 방으로 이동한 뒤에도 작업이 취소되지 않고 끝까지 실행되며,
     * 늦게 나온 말풍선·완료 결과는 원래 방 기록에만 조용히 저장된다 (보고 있는 방·activeId 는 건드리지 않는다).
     */
    private fun appendToStoredSession(sessionId: Long, item: ChatItem) {
        val store = app.sessionStore
        val cur = store.sessions.value.firstOrNull { it.id == sessionId } ?: return
        store.upsertBackground(cur.copy(messages = (cur.messages + item).takeLast(200)))
    }

    fun addChat(item: ChatItem) {
        if (item.role == Role.USER) consecutiveProactiveCount = 0
        val sid = callSessionId.get() ?: _activeSessionId.value ?: -1L
        if (item.role != Role.USER && !item.quickAck) {
            repliedThisTurn[sid] = true
        }
        // 1.0.97 — NOX 본 답변은 카톡식 답장 알림 (백그라운드에서 끝난 다른 방 답장도 포함해 라우팅 전에 알린다)
        if (item.role == Role.NEXUS && !item.quickAck) notifyReply(sid, item)
        if (routeStaleBackgroundChat(item)) return
        // 1.0.124 — 저장·표시 직전 공통 <bubble> 태그 스트리퍼: 어떤 경로로 만든 AI/시스템 말풍선에도 원문 태그가 남지 않는다
        val cleanItem = if (item.role != Role.USER && BubbleTags.containsTag(item.text)) item.copy(text = BubbleTags.strip(item.text)) else item
        _chat.value = (_chat.value + cleanItem).takeLast(200)
        persistCurrentSession(touch = item.role == Role.USER)
    }

    /** 1.0.97 — 답장 알림 발송 (실패해도 채팅 흐름을 막지 않는다) */
    private fun notifyReply(sid: Long, item: ChatItem) {
        if (sid <= 0L) return
        runCatching { ReplyNotifier.notifyReply(app, sid, item.text, item.time) }
    }

    /** 1.0.88 — 지금 진행 중인 모카식 2단 채팅의 1단계 첫 반응 작업 */
    private var quickAckJob: Job? = null

    /** 1.0.96 — 작업형 요청이 시작될 때 성격 맞춤 착수 말풍선을 만드는 작업 */
    private var taskQuickAckJob: Job? = null

    /** 1.0.115 — 통합 FAST 디스패처가 이번 턴을 "새 화제"로 판단했는지 (이전 대화 문맥을 비운다) · 1.0.129 방별 격리 */
    private var topicShiftedTurn: Boolean by PerRoom(false)

    /**
     * 1.0.96 — 피클 스타일: 실제 작업(CODING · FILE · DEVICE · SEARCH · 백그라운드 웹 등)이 시작되면
     * 초고속 AI(TaskDomain.FAST)가 사용자의 성격·말투 지침(personalityInstruction()) 그대로 1줄 착수 말풍선을 먼저 띄운다
     * (예: "알았어. 3D 씬 만들고 영상 녹화해 줄게."). 본 작업은 기다리지 않고 바로 진행하며, 900ms 안에 못 오거나
     * 말투 지침이 비어 있으면 아무 말풍선도 띄우지 않는다. 랜덤 고정 문구는 쓰지 않는다.
     */
    private fun launchTaskQuickAck(goal: String) {
        if (!TaskQuickAck.ENABLED) return
        if (!TaskQuickAck.shouldAck(goal)) return
        if (app.voiceCallActive) return
        if (currentSession()?.isLocalOnly == true || currentLocalOnly) return
        if (runCatching { app.router.isOffline() }.getOrDefault(false)) return
        // 성격·말투 지침이 있으면 초고속 AI 가 그 말투로 직접 생성하고, 없으면 중립 착수 한 줄을 즉시 띄운다
        val system = TaskQuickAck.buildSystemPrompt(app.settings.agentNameOr(), app.settings.personalityInstruction())
        val sid = callSessionId.get() ?: _activeSessionId.value ?: -1L
        if (system == null) {
            val msgs = roomMessages()
            val lastUserIdx = msgs.indexOfLast { it.role == Role.USER }
            val answeredSince = lastUserIdx >= 0 && msgs.drop(lastUserIdx + 1).any { it.role == Role.NEXUS && !it.quickAck }
            if (!answeredSince) addChat(ChatItem(Role.NEXUS, TaskQuickAck.fallbackAck(), model = TaskQuickAck.MODEL_LABEL, quickAck = true))
            return
        }
        val recent = priorConversationTurns().takeLast(2).joinToString("\n") { "${it.first}: ${it.second.take(120)}" }
        taskQuickAckJob?.cancel()
        taskQuickAckJob = app.appScope.launch(callSessionId.asContextElement(sid)) {
            val reply = withTimeoutOrNull(TaskQuickAck.TIMEOUT_MS) {
                runCatching {
                    app.router.complete(
                        hedgeAfterMs = 250L,
                        attemptTimeoutMs = TaskQuickAck.TIMEOUT_MS,
                        domain = TaskDomain.FAST,
                        intent = IntentKind.SMALL_TALK,
                    ) {
                        LlmRequest(
                            system = system,
                            user = TaskQuickAck.buildUserPrompt(goal, recent),
                            temperature = 0.5, maxTokens = TaskQuickAck.MAX_TOKENS, json = false, fast = true,
                        )
                    }
                }.getOrNull()
            }
            val raw = reply?.text
            // 1.0.118 — 온디바이스·로컬 초소형 모델(Gemma 4 E2B 등)이면 퇴화 응답을 안전 기본 문구로 대체한다
            val localModel = reply?.item?.let { TaskQuickAck.isLocalModel(it.providerId, app.catalog.provider(it.providerId)?.baseUrl) } == true
            val ack = TaskQuickAck.sanitize(raw, goal, localSafe = localModel) ?: return@launch
            // 이미 본 작업의 답변이 올라왔으면 착수 말풍선은 띄우지 않는다
            val msgs = roomMessages()
            val lastUserIdx = msgs.indexOfLast { it.role == Role.USER }
            val answeredSince = lastUserIdx >= 0 && msgs.drop(lastUserIdx + 1).any { it.role == Role.NEXUS && !it.quickAck }
            if (answeredSince) return@launch
            addChat(ChatItem(Role.NEXUS, ack, model = TaskQuickAck.MODEL_LABEL, quickAck = true))
        }
    }

    /**
     * 1.0.88 — 모카식 2단 채팅 1단계: 초고속 AI 모델(Gemini Flash / Groq 등 · TaskDomain.FAST)이
     * 방금 사용자 메시지의 맥락을 읽고 **직접 생성한** 짧은 첫 반응 한 줄을 1초 안에 먼저 보여 준다.
     *  - 미리 정한 문장을 랜덤으로 뽑지 않는다 ([ChatQuickAckPolicy.USES_RANDOM_TEMPLATE] = false).
     *  - [ChatQuickAckPolicy.TIMEOUT_MS](1,200ms) 안에 못 오거나 출력이 규칙에 안 맞으면 **무표시로 본론 직행**.
     *  - 이미 본 답변 말풍선이 올라왔으면 늦게 도착한 첫 반응은 버린다.
     */
    private fun launchQuickAck(goal: String, sid: Long) {
        // 1.0.90 — 사용자 지시: "빠른 답변은 컨셉이 안맞아. 그리고 빠른 답변은 읽지도 않아" → 일반 채팅 빠른 첫 반응 완전 비활성화
        if (!ChatQuickAckPolicy.ENABLED) return
        if (!app.settings.chatQuickAckEnabled) return
        if (!ChatQuickAckPolicy.shouldAck(goal)) return
        if (currentSession()?.isLocalOnly == true || currentLocalOnly) return
        if (runCatching { app.router.isOffline() }.getOrDefault(false)) return
        quickAckJob?.cancel()
        val recent = priorConversationTurns().takeLast(2).joinToString("\n") { "${it.first}: ${it.second.take(120)}" }
        quickAckJob = app.appScope.launch(callSessionId.asContextElement(sid)) {
            val raw = withTimeoutOrNull(ChatQuickAckPolicy.TIMEOUT_MS) {
                runCatching {
                    app.router.complete(
                        hedgeAfterMs = 350L,
                        attemptTimeoutMs = ChatQuickAckPolicy.TIMEOUT_MS,
                        domain = TaskDomain.FAST,
                        intent = IntentKind.SMALL_TALK,
                    ) {
                        LlmRequest(
                            system = ChatQuickAckPolicy.buildSystemPrompt(),
                            user = ChatQuickAckPolicy.buildUserPrompt(goal, recent),
                            temperature = 0.4, maxTokens = ChatQuickAckPolicy.MAX_TOKENS, json = false, fast = true,
                        )
                    }.text
                }.getOrNull()
            }
            val ack = ChatQuickAckPolicy.sanitize(raw) ?: return@launch
            // 이미 본 작업의 답변이 올라왔으면 첫 반응은 띄우지 않는다
            val msgs = roomMessages()
            val lastUserIdx = msgs.indexOfLast { it.role == Role.USER }
            val answeredSince = lastUserIdx >= 0 && msgs.drop(lastUserIdx + 1).any { it.role == Role.NEXUS && !it.quickAck }
            if (answeredSince) return@launch
            addChat(ChatItem(Role.NEXUS, ack, model = ChatQuickAckPolicy.MODEL_LABEL, quickAck = true))
        }
    }

    /** 1.0.46 — 다른 대화방으로 전환된 뒤 이전 방 작업이 늦게 부른 말풍선은 원래 방 저장소에만 붙이고 true (새 방 화면은 건드리지 않는다) */
    private fun routeStaleBackgroundChat(item: ChatItem): Boolean {
        val sid = callSessionId.get() ?: return false
        if (sid <= 0L || sid == (_activeSessionId.value ?: -1L)) return false
        appendToStoredSession(sid, item)
        return true
    }

    /** 1.0.41 — 진행 중인 혼잣말(먼저 말 걸기) 작업을 즉시 취소한다 */
    private fun cancelProactive() {
        proactiveJob?.cancel()
        proactiveJob = null
    }

    /** 1.0.41 — 활성 에이전트(Gem)에 전용 모델이 지정돼 있으면 그 모델을 1순위로 쓴다 */
    private fun gemPrefer(): String? = activeGem()?.preferredModelKey?.takeIf { it.isNotBlank() }

    // ─────────── 1.0.129 — 같은 방 모델 일관성 (턴마다 모델이 바뀌어 말투·품질이 급변하던 핑퐁 완화) ───────────
    /** 방+분야별 직전 성공 모델 key (예: "12|general" → "gemini/gemini-3.1-flash") */
    private val roomModelSticky = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** 직전 턴에 정상 성공한 모델이 같은 분야에서 아직 AVAILABLE 이고 enabled 이면 그 모델을 우선 유지한다 (아니면 null) */
    private fun stickyModelFor(domain: TaskDomain): String? {
        val key = roomModelSticky["${roomId()}|${domain.key}"] ?: return null
        val item = app.settings.chain.firstOrNull { it.key == key && it.enabled } ?: return null
        if (!app.router.health.isAvailable(key)) return null
        return item.key
    }
    /** 응답 성공 시 방+분야의 직전 모델을 기록한다 */
    private fun noteRoomModelSuccess(domain: TaskDomain, item: ChainItem?) {
        if (item == null) return
        roomModelSticky["${roomId()}|${domain.key}"] = item.key
    }

    /** 1.0.37 — 암호화 금고 자리표시자 안내를 시스템 프롬프트 끝에 붙일 문자열 (항목이 없으면 빈 문자열) */
    private fun vaultPromptSuffix(): String =
        app.vault.promptSection().let { if (it.isBlank()) "" else "\n\n" + it }

    /** 1.0.37 — 알림 감시: 놓친 중요 알림(15분 넘게 안 지운 알림)만 채팅에 조용히 브리핑으로 띄운다 (NexusApp 이 notificationWatch 일 때 호출) */
    @Volatile var lastNotificationBriefing: String = ""
    fun onImportantNotification(n: NoxNotice) = onMissedNotifications(listOf(n))

    /**
     * 1.0.48 — 놓친 중요 알림 여러 건이 한꺼번에 올라와도 말풍선을 5~10개씩 도배하지 않는다.
     *  - 최신 최대 2건만 자세히 + 나머지는 `외 N건` 으로 요약한 **1개의 묶음 브리핑 말풍선**만 추가
     *  - 1건이면 `🔔 놓친 알림 · [앱] 제목 — 본문` 한 줄
     */
    fun onMissedNotifications(list: List<NoxNotice>) {
        if (list.isEmpty()) return
        val body = com.nexus.agent.device.NoticeRules.briefingBody(list)
        if (body.isBlank()) return
        val bundle = list.size > 1
        val text = if (bundle) "🔔 놓친 알림 ${list.size}건\n$body" else "🔔 놓친 알림 · $body"
        lastNotificationBriefing = body
        addChat(ChatItem(Role.SYSTEM, text))
    }

    /**
     * + 새 대화: 빈 대화방을 만들어 연다.
     * 1.0.49 — 작업 중이어도 즉시 전환되고, **이전 방의 작업은 취소하지 않는다**.
     * 이전 방 코루틴은 배경에서 끝까지 실행되어 원래 방 기록에만 저장된다.
     */
    fun newSession(projectId: Long? = null, gemId: String? = null): Boolean {
        cancelProactive()
        consecutiveProactiveCount = 0
        lastProactiveAt = 0L
        parkState()
        // 1.0.120 — 새 대화는 항상 일반 모드로 깨끗하게 시작한다: 이전 방에서 켠 codingMode 등 능력이 새 채팅으로 새지 않게
        app.settings.clearAbilities()
        // 1.0.51 — 새 대화는 빈 말풍선 목록으로 시작한다 (자동 시작 인사 말풍선 없음)
        val s = app.sessionStore.create(emptyList(), projectId = projectId, gemId = gemId)
        // 1.0.49 — 새 방 ID 를 먼저 바꿔 이전 방 작업의 늦은 addChat·set 이 새 방을 덮지 않게 한다 (작업은 취소하지 않음)
        _activeSessionId.value = s.id
        currentMode = ChatSession.MODE_GENERAL
        currentLocalOnly = false
        lastArtifactName = ""
        lastArtifactCode = ""
        lastUserActivityAt = System.currentTimeMillis()
        _chat.value = s.messages
        recentActions = ""
        lastWasTask = false
        _state.value = AgentState(status = "대기 중")
        app.sessionStore.setActive(s.id)
        return true
    }

    /**
     * 1.0.45 — 로컬 AI 전용 새 채팅방을 만들어 연다.
     * 인터넷이 끊겼을 때 `로컬 AI 새 채팅으로 전환` 으로 열리며, 기존 온라인 채팅방과 섞이지 않는
     * 별도 대화방(isLocalOnly = true)으로 저장된다. 이 방에서는 인터넷이 돌아와도 로컬 AI 로만 답한다.
     */
    fun newLocalChat(): Boolean {
        cancelProactive()
        consecutiveProactiveCount = 0
        lastProactiveAt = 0L
        parkState()
        // 1.0.129 — 새 로컬 채팅도 이전 방에서 켠 codingMode·learningMode·writingMode·searchMode 능력이 새지 않게 초기화한다
        app.settings.clearAbilities()
        val s = app.sessionStore.create(listOf(localGreeting()), title = "로컬 AI 대화", localOnly = true)
        _activeSessionId.value = s.id
        currentMode = ChatSession.MODE_GENERAL
        currentLocalOnly = true
        lastArtifactName = ""
        lastArtifactCode = ""
        lastUserActivityAt = System.currentTimeMillis()
        _chat.value = s.messages
        recentActions = ""
        lastWasTask = false
        _state.value = AgentState(status = "대기 중")
        app.sessionStore.setActive(s.id)
        return true
    }

    /**
     * 1.0.93 — 지금 열려 있는 대화방을 그대로 유지한 채 로컬 AI ↔ 온라인 AI 로 이어 간다.
     *
     *  - 새 방을 만들지 않는다: 같은 대화방 id·메시지·맥락(_chat)을 그대로 둔다.
     *  - 바뀌는 것은 ChatSession.isLocalOnly 와 currentLocalOnly 뿐이며, 짧은 시스템 안내만 덧붙인다.
     *  - 다음 메시지부터 runChat 이 이 방의 기존 대화 맥락을 그대로 로컬/온라인 AI 에 넘긴다.
     */
    fun toggleCurrentChatLocal(enable: Boolean): Boolean {
        if (isStaleBackgroundCall()) return false
        if (_state.value.running) return false
        val cur = currentSession() ?: return false
        if (!AutomationChatGuard.canAgentUseRoom(cur.mode)) return false
        cancelProactive()
        currentLocalOnly = enable
        if (cur.isLocalOnly == enable) return true
        val now = System.currentTimeMillis()
        // 같은 방 id·메시지는 그대로 두고 isLocalOnly 만 바꿔 저장한다.
        app.sessionStore.upsert(LocalChatSwitch.apply(cur, enable, now))
        app.sessionStore.setActive(cur.id)
        val notice = LocalChatSwitch.statusMessage(enable)
        if (_chat.value.lastOrNull()?.text != notice) {
            _chat.value = (_chat.value + ChatItem(Role.SYSTEM, notice)).takeLast(200)
            persistCurrentSession()
        }
        _state.value = AgentState(status = if (enable) "로컬 AI로 이어가는 중" else "온라인 AI로 이어가는 중")
        return true
    }

    /**
     * 1.0.93 — 오프라인 전송 실패 배너에서 [이 대화에서 로컬 AI로 이어 답하기].
     * 현재 방을 로컬 모드로 바꾼 뒤 실패한 마지막 사용자 메시지를 같은 방에서 자동 재전송한다.
     */
    fun continueCurrentChatWithLocal(): Boolean {
        if (_state.value.running) return false
        val failed = _chat.value.lastOrNull { it.role == Role.USER && it.sendFailed }
        if (!toggleCurrentChatLocal(true)) return false
        if (failed != null) return resendFailedById(failed.id)
        return true
    }

    // ─────────── 1.0.45 — 카톡식 읽음 표시 · 오프라인 전송 실패 ───────────

    /** 사용자 말풍선을 추가할 때 AI 가 읽기 전(1) 상태로 둔다. */
    private fun userBubble(item: ChatItem): ChatItem = item.copy(unreadCount = 1, justReadAt = 0L, sendFailed = false)

    /**
     * AI 가 실제로 사용자 메시지 처리를 시작할 때 호출: 마지막 사용자 말풍선을
     * `unreadCount = 0`, `justReadAt = now` 로 바꿔 `1` 이 사라지고 `방금 읽음` 이 잠깐 뜨게 한다.
     */
    private fun markLastUserRead() {
        if (isStaleBackgroundCall()) return
        val now = System.currentTimeMillis()
        val cur = _chat.value
        val idx = cur.indexOfLast { it.role == Role.USER && !it.sendFailed }
        if (idx < 0) return
        if (cur[idx].unreadCount == 0 && cur[idx].justReadAt > 0L) return
        _chat.value = cur.toMutableList().also { it[idx] = ReadReceipts.markRead(cur[idx], now) }
        persistCurrentSession(touch = false)
    }

    /** 오프라인 일반 채팅방에서 보낸 메시지를 전송 실패 상태로 바꾼다 (unread 숨김 + sendFailed). */
    private fun markLastUserFailed() {
        if (isStaleBackgroundCall()) {
            // 1.0.52 — 다른 방을 보는 동안 끊겨도 원래 방에 [재전송] 이 남는다
            val room = currentSession() ?: return
            val at = room.messages.indexOfLast { it.role == Role.USER }
            if (at < 0) return
            keepAttachments(room.messages[at])
            app.sessionStore.upsertBackground(room.copy(messages = room.messages.toMutableList().also { it[at] = ReadReceipts.markSendFailed(it[at]) }))
            return
        }
        val cur = _chat.value
        val idx = cur.indexOfLast { it.role == Role.USER && !it.sendFailed }
        if (idx < 0) return
        keepAttachments(cur[idx])
        _chat.value = cur.toMutableList().also { it[idx] = ReadReceipts.markSendFailed(cur[idx]) }
        persistCurrentSession(touch = false)
    }

    /**
     * 처리 코루틴을 시작한다.
     * 1.0.49 — 방별 [sessionJobs] 로 관리해 다른 방으로 옮겨도 취소되지 않고 끝까지 실행된다.
     *  - 작업 중에는 [AgentWorkService] 포그라운드 서비스를 유지해 다른 앱을 열어도 백그라운드에서 멈추지 않는다.
     *  - 이번 턴에 AI 말풍선이 하나도 생기지 않았고 사용자가 취소한 것도 아니면 반드시 폴백 안내 문구를 남긴다.
     */
    /** 1.0.49 — 원격 명령·기타 직접 실행 작업도 포그라운드 서비스로 유지하고 방별로 관리한다 */
    private fun launchSessionWork(sid: Long, label: String, block: suspend () -> Unit): Job {
        val j = app.appScope.launch(callSessionId.asContextElement(sid)) {
            AgentWorkService.start(app, label)
            try {
                block()
            } finally {
                currentCoroutineContext()[Job]?.let { sessionJobs.remove(sid, it) }
                roomStates.remove(sid)
                AgentWorkService.stop(app)
            }
        }
        sessionJobs[sid] = j
        if (j.isCompleted) sessionJobs.remove(sid, j)
        return j
    }

    private fun launchProcessing(forSid: Long? = null, block: suspend () -> Unit): Job {
        val sid = forSid ?: _activeSessionId.value ?: -1L
        repliedThisTurn.remove(sid)
        val j = app.appScope.launch(callSessionId.asContextElement(sid)) {
            var turnError = ""
            AgentWorkService.start(app, "답변 생성 중…")
            markLastUserRead()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                turnError = e.message ?: e.javaClass.simpleName
            } finally {
                val cancelled = !currentCoroutineContext().isActive
                val replied = repliedThisTurn[sid] == true
                if (!replied && !cancelled) {
                    // 1.0.49 — 무응답 안전망: AI 말풍선이 하나도 없으면 반드시 폴백 안내를 남긴다
                    val reason = turnError.trim()
                    // 1.0.99 — 실제 원인 한 줄(오프라인 상태 · 요청 시간 초과 · API 한도 초과(429) · 모델 응답 오류)을 그대로 남긴다
                    val cause = FailureNotice.causeOf(reason, offline = runCatching { app.router.isOffline() }.getOrDefault(false))
                    val msg = if (reason.isEmpty()) "응답을 받지 못했어. 다시 시도해 줘.\n(원인: $cause)"
                    else "응답을 받지 못했어. 다시 시도해 줘.\n(원인: $cause) (${reason.take(160)})"
                    if (sid == (_activeSessionId.value ?: -1L)) {
                        addChat(ChatItem(Role.SYSTEM, msg))
                        val now = System.currentTimeMillis()
                        set {
                            it.copy(
                                running = false, chatting = false, typing = false, activeModel = "",
                                status = "실패", lastStatus = "failed", finishedAt = now, lastFailureCause = cause,
                                stageMood = null, responseMood = Mood.APOLOGETIC, responseMoodAt = now,
                            )
                        }
                        if (app.settings.voiceFeedback != "off") app.speaker.say("응답을 받지 못했어. 다시 시도해 줘.", flush = true)
                    } else {
                        appendToStoredSession(sid, ChatItem(Role.SYSTEM, msg))
                    }
                }
                repliedThisTurn.remove(sid)
                // 1.0.52 — 그사이 이 방에서 새 작업이 시작됐으면 그 작업의 등록은 지우지 않는다
                currentCoroutineContext()[Job]?.let { if (sessionJobs.remove(sid, it)) roomStates.remove(sid) }
                AgentWorkService.stop(app)
            }
        }
        sessionJobs[sid] = j
        if (j.isCompleted) sessionJobs.remove(sid, j)
        return j
    }

    /**
     * 1.0.45 — 전송 실패한 사용자 말풍선을 다시 보낸다.
     * 인터넷이 다시 붙었을 때만 동작하며, 말풍선을 unread=1 로 되돌리고 같은 메시지를 AgentEngine 으로 다시 보낸다.
     */
    fun resendFailed(index: Int): Boolean {
        if (_state.value.running) return false
        val cur = _chat.value
        val item = cur.getOrNull(index) ?: return false
        return resendFailedItem(cur, item)
    }

    /**
     * 1.0.61 — 메시지 고유 ID 기준 재전송. 삭제·재정렬로 인덱스가 밀려도 정확히 그 실패 말풍선만 다시 보낸다.
     * 다시 보낼 때 id 는 그대로 두고 time 만 새로 찍어 리스트 key(sessionId_id)가 흔들리지 않게 한다.
     */
    fun resendFailedById(messageId: Long): Boolean {
        if (_state.value.running) return false
        val cur = _chat.value
        val item = cur.firstOrNull { it.id == messageId } ?: return false
        return resendFailedItem(cur, item)
    }

    private fun resendFailedItem(cur: List<ChatItem>, item: ChatItem): Boolean {
        if (item.role != Role.USER || !item.sendFailed) return false
        val localOnly = currentSession()?.isLocalOnly == true || currentLocalOnly
        val online = runCatching { !app.router.isOffline() }.getOrDefault(false)
        if (!OfflineChatPolicy.canResend(localOnly, online)) return false
        app.router.forgiveNetworkErrors()
        // 1.0.52 — 다시 보낸 메시지는 맨 아래로 옮겨 답이 바로 뒤에 붙게 한다
        // 1.0.61 — 인덱스 대신 id 로 제거해, 그사이 목록이 바뀌어도 엉뚱한 말풍선을 지우지 않는다
        _chat.value = cur.filter { it.id != item.id } + ReadReceipts.markResent(item).copy(time = System.currentTimeMillis())
        persistCurrentSession()
        start(item.text, failedAttachments.remove(item.id).orEmpty(), echoUser = false, replyToId = item.replyToId, replyToSender = item.replyToSender, replyToText = item.replyToText)
        return true
    }

    /** 1.0.52 — 전송 실패한 메시지의 첨부 (메모리에만 둔다). 다시 보낼 때 함께 보낸다 */
    private val failedAttachments = java.util.concurrent.ConcurrentHashMap<Long, List<ChatAttachment>>()
    private var turnAttachments: List<ChatAttachment> by PerRoom(emptyList())

    private fun keepAttachments(item: ChatItem) {
        if (turnAttachments.isNotEmpty()) failedAttachments[item.id] = turnAttachments
    }

    /** 1.0.99 — 이번 실패가 연결 문제 때문인가 (로컬 AI 방은 인터넷과 무관하다).
     *  진행한 스텝이 있거나 자동 중단(최대 단계·무진행·반복)·실제 원인이 있으면 마스킹하지 않는다 ([FailureNotice]). */
    private fun lostConnection(status: String, text: String, stepsCount: Int = 0): Boolean =
        FailureNotice.isLostConnection(
            status = status, text = text, stepsCount = stepsCount,
            localOnly = currentSession()?.isLocalOnly == true || currentLocalOnly,
            offline = runCatching { app.router.isOffline() }.getOrDefault(false),
            networkLostMessage = com.nexus.agent.ai.ModelRouter.NET_LOST_MESSAGE,
        )

    /** 1.0.45 — 전송 실패한 사용자 말풍선 삭제 (인덱스 호환용). 1.0.61 — 작업 중이어도 실패 말풍선은 지울 수 있다. */
    fun deleteFailed(index: Int): Boolean {
        val item = _chat.value.getOrNull(index) ?: return false
        return deleteFailedById(item.id)
    }

    /**
     * 1.0.61 — 메시지 고유 ID 기준으로 전송 실패(USER·sendFailed) 말풍선을 삭제한다.
     * 재전송·다른 작업으로 running 인 중에도 실패 말풍선 자체는 즉시 지워지도록 running 검사를 두지 않는다.
     */
    fun deleteFailedById(messageId: Long): Boolean {
        val cur = _chat.value
        val item = cur.firstOrNull { it.id == messageId } ?: return false
        if (item.role != Role.USER || !item.sendFailed) return false
        _chat.value = cur.filter { it.id != messageId }
        failedAttachments.remove(messageId)
        persistCurrentSession()
        return true
    }

    // ─────────── 1.0.23 — 프로젝트 맥락 ───────────

    private fun activeProject(): Project? {
        val pid = currentSession()?.projectId ?: return null
        return app.projects.items.value.firstOrNull { it.id == pid }
    }

    // ─────────── 1.0.25 — 제미나이 Gem 스타일 에이전트 연결 ───────────

    /** 지금 대화방에 연결된 활성 에이전트(없으면 null = 기본 NOX) */
    fun activeGem(): AgentGem? = currentSession()?.gemId?.let { app.gems.find(it) }

    /** 지금 대화방에 활성 에이전트의 역할·지침·참고 자료 + 특화 실행 지침 블록을 붙일 문자열 (없으면 빈 문자열) */
    private fun gemBlock(): String {
        val g = activeGem() ?: return ""
        // 1.0.75 — 에이전트의 특화 분야 지침(GemSpecialty)까지 함께 붙인다
        return "\n\n" + GemContext.promptBlock(g) + GemSpecialty.guide(g)
    }

    /** 채팅 상단 헤더에서 활성 에이전트를 바꾸거나 해제한다 (null = 해제) */
    fun setActiveGem(gemId: String?) {
        if (_state.value.running) return
        val cur = currentSession() ?: return
        val valid = gemId?.takeIf { app.gems.find(it) != null }
        app.sessionStore.upsert(cur.copy(gemId = valid, updatedAt = System.currentTimeMillis()))
    }

    /** 지금 대화가 프로젝트 안이면 그 지시사항·참고 자료를 시스템 프롬프트에 붙일 블록으로 돌려준다. */
    private fun projectSuffix(): String {
        val block = runCatching { app.projects.contextBlock(activeProject()) }.getOrDefault("")
        return if (block.isBlank()) "" else "\n\n$block"
    }

    /**
     * 1.0.57 — 기억 범위(memoryScope)에 따라 사용자 기억을 프롬프트 블록으로 만든다. OFF 면 빈 문자열.
     * 1.0.107 — 채팅방 완전 격리: SessionIsolation.shouldInjectGlobalMemory 를 통과할 때만 전역 기억을 붙인다.
     *   [userText] 가 비어 있으면(인자 없는 호출) 기본 격리 상태에서는 무조건 빈 문자열 → 무단 누출 경로 0개.
     *   [allowGlobalMemory] = false 면 채팅방 간 기억 공유를 켰더라도 절대 전역 기억을 붙이지 않는다(선톡 등).
     */
    private fun memoryBlock(userText: String = "", allowGlobalMemory: Boolean = true): String {
        if (!allowGlobalMemory) return ""
        if (!SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)) return ""
        return Prompt.memoryBlock(app.settings.memoryScope, app.memory.items.value)
    }

    /** 1.0.57 — 모든 주요 AI 시스템 프롬프트 뒤에 공통으로 붙이는 기억 블록 (비어 있으면 "") */
    private fun memorySuffix(userText: String = "", allowGlobalMemory: Boolean = true): String =
        memoryBlock(userText, allowGlobalMemory).let { if (it.isBlank()) "" else "\n\n$it" }

    private fun enabledPlugins(): List<com.nexus.agent.data.PluginDef> {
        // 1.0.65 — 로그아웃 상태에서는 기본 채팅만: 개인 API 키·플러그인 도구는 로그인 후에만 쓴다
        if (app.sync.account.value == null) return emptyList()
        val states = app.plugins.states.value
        return PluginRegistry.all.filter { it.id != "screen_agent" && PluginRegistry.isUsable(it, states) { n -> app.secure.has(n) } }
    }

    /** 켜진 플러그인 중 문장에 맞는 것을 실제로 실행해 참고 자료 문장으로 만들어 준다. */
    private suspend fun pluginContext(goal: String): String {
        // 1.0.65 — 로그아웃 상태에서는 플러그인 도구를 실행하지 않는다
        if (app.sync.account.value == null) return ""
        // 1.0.43 — 간단한 일상 대화 초고속 패스트트랙이면 플러그인 호출을 생략한다
        // 1.0.73 — 통화 중에는 문장이 매칭되는 플러그인(날씨·위치·깃허브 등)만 실제 조회하고 일반 대화는 건너뛴다
        if (isQuickCandidate(goal, emptyList()) && !app.voiceCallActive) return ""
        val states = app.plugins.states.value
        val active = PluginRouter.activeRoute(goal, states) { n -> app.secure.has(n) }
        if (active.isEmpty()) return ""
        val sb = StringBuilder()
        when (PluginRouter.toolOf(goal)) {
            "weather" -> if ("weather" in active) {
                runCatching { WeatherApi.current(app.http, goal) }.getOrNull()?.let { sb.append("## 실시간 날씨 (Open-Meteo)\n").append(it).append("\n\n") }
            }
            "github" -> if ("github" in active) {
                runCatching { GitHubApi.lookup(app.http, goal, app.secure.get(PluginRegistry.KEY_GITHUB)) }.getOrNull()
                    ?.let { sb.append("## GitHub 조회 결과\n").append(it).append("\n\n") }
            }
            "contacts" -> if ("contacts" in active) {
                DevicePlugins.searchContacts(app, goal)?.let { sb.append("## 연락처 검색 결과\n").append(it).append("\n\n") }
            }
            "location" -> if ("contacts" in active) {
                DevicePlugins.lastLocation(app)?.let { sb.append("## 현재 기기 위치\n").append(it).append("\n\n") }
            }
            "clipboard" -> if ("contacts" in active) {
                val clip = DevicePlugins.readClipboard(app)
                sb.append("## 클립보드 내용\n").append(clip ?: "(클립보드가 비어 있거나 읽을 수 없음)").append("\n\n")
            }
        }
        return sb.toString().trim()
    }

    /**
     * 왼쪽 목록에서 대화방을 연다.
     * 1.0.49 — 작업 중이어도 즉시 전환되고, **이전 방의 작업을 취소하지 않는다**.
     * 이전 방은 배경에서 계속 실행되어 원래 방 기록에 저장되고, 다시 그 방을 열면 진행 결과/완료 답이 그대로 보인다.
     */
    fun switchSession(id: Long): Boolean {
        if (isStaleBackgroundCall()) return false // 1.0.48 — 백그라운드 코루틴의 전환 차단
        val s = app.sessionStore.sessions.value.firstOrNull { it.id == id } ?: return false
        // 1.0.75 — 자동화 대화방(mode="team")은 AgentTeamEngine 소유다. 일반 채팅 AI 가 이 방을 물려받지 못하게 막는다
        if (!AutomationChatGuard.canAgentUseRoom(s.mode)) return false
        cancelProactive()
        // 1.0.111 — 대화방을 옮길 때마다 선톡 카운트·쿨다운을 초기화하지 않는다 (방을 돌아다니며 몇 분마다 선톡이 터지던 폭주 차단)
        if (_activeSessionId.value == id) return true
        parkState()
        _activeSessionId.value = id // 1.0.49 — 대상 방 ID 를 먼저 바꾼다 (이전 방 작업은 취소하지 않고 배경 계속)
        currentMode = ChatSession.cleanMode(s.mode)
        // 1.0.120 — 채팅방 간 codingMode 누출 수리: 이전 방에서 켠 능력을 전부 끄고, 이 방의 mode 만 정확히 복원한다
        app.settings.clearAbilities()
        when (currentMode) {
            ChatSession.MODE_CODING -> app.settings.codingMode = true
            ChatSession.MODE_WRITING -> app.settings.writingMode = true
            ChatSession.MODE_LEARNING -> app.settings.learningMode = true
            ChatSession.MODE_SEARCH -> app.settings.searchMode = Settings.SEARCH_QUICK
            ChatSession.MODE_DEEP -> app.settings.searchMode = Settings.SEARCH_DEEP
            else -> { /* clearAbilities() 로 이미 일반 모드로 초기화됨 */ }
        }
        currentLocalOnly = s.isLocalOnly
        // 1.0.51 — 빈 대화방은 빈 목록 그대로 유지한다 (전환할 때마다 인사 말풍선을 다시 넣지 않는다)
        _chat.value = s.messages
        app.sessionStore.setActive(id)
        // 1.0.112 — 다른 기기에서 이어 쓴 새 메시지를 세션 전환 즉시 증분 pull 로 당겨온다
        // 1.0.113 — 방금 삭제한 방의 묘비가 로컬에 저장되어 있어 pull 이 와도 부활하지 않는다
        runCatching { app.sync.onChatVisible() }
        // 1.0.49 — 이 방이 아직 배경에서 작업 중이면 그 방의 진행 상태를 이어 보여 준다
        val stillRunning = sessionJobs[id]?.isActive == true
        _state.value = if (stillRunning) {
            roomStates.remove(id)?.takeIf { it.running } ?: AgentState(running = true, status = "작업 계속 중…", chatting = true, startedAt = System.currentTimeMillis(), stageMood = Mood.WORKING)
        } else AgentState(status = "대기 중")
        return true
    }

    /**
     * 1.0.113 — 대화방을 삭제한다. 보고 있던 방이면 다음 방(없으면 새 방)으로 넘어간다.
     *  - 실제로 삭제하려는 **그 방**이 실행 중일 때만 막는다 (다른 방이 돌고 있다고 보고 있지도 않은 방 삭제까지
     *    막히던 버그 수리).
     *  - 삭제 묘비를 기록한 직후 클라우드에 즉시 업로드해, 세션 전환의 onChatVisible pull 이
     *    방금 지운 방을 되살리지 못하게 한다.
     */
    fun deleteSession(id: Long): Boolean {
        val wasActive = _activeSessionId.value == id
        val targetRunning = sessionJobs[id]?.isActive == true || (wasActive && _state.value.running)
        if (targetRunning) return false
        app.sessionStore.delete(id)
        // 1.0.113 — 삭제 묘비를 클라우드에 즉시 올려 다른 기기·되돌아오는 pull 에서 부활하지 않게 한다
        runCatching { app.sync.onHistoryDeleted() }
        if (wasActive) {
            val next = app.sessionStore.sessions.value.firstOrNull()
            if (next != null) switchSession(next.id) else newSession()
        }
        return true
    }

    /**
     * 1.0.48 — 동영상·이미지·자동화처럼 다른 화면에서 방을 열거나 새로 만들 때,
     * 사이드바 하이라이트(activeSessionId)와 저장 activeId 를 그 대화방(ChatSession id)으로 맞춘다.
     * 홈으로 돌아왔을 때도 같은 방을 이어 볼 수 있게 홈 채팅 상태(_chat·mode)도 switchSession 으로 함께 맞춘다.
     */
    fun syncActiveSessionId(id: Long): Boolean {
        if (id <= 0L) return false
        if (app.sessionStore.sessions.value.none { it.id == id }) return false
        if (_activeSessionId.value == id) {
            if (app.sessionStore.activeId != id) app.sessionStore.setActive(id)
            return true
        }
        return switchSession(id)
    }

    /** 홈 대화를 새로 시작한다 (설정의 '홈 대화 비우기' 도 이 동작). */
    fun clearChat() {
        newSession()
    }

    // ─────────── 1.0.32 — 대화 기억 (1.0.48: 롤링 요약 LLM 제거 · 최근 8턴 원문 + 로컬 키워드 원문 복원) ───────────

    /** 지금 대화방의 메시지를 (화자, 본문) 턴 목록으로 만든다. SYSTEM 안내문은 제외한다. */
    private fun conversationTurns(): List<Pair<String, String>> =
        roomMessages().filter { it.role != Role.SYSTEM }
            .map { (if (it.role == Role.USER) "사용자" else app.settings.agentNameOr()) to it.text }

    /** 1.0.61 — [conversationTurns] 와 같은 순서의 발화 시각(ChatItem.time). 대화 맥락 줄에 [18:35 · 4시간 전] 표기를 붙이는 데 쓴다. */
    private fun conversationTurnTimes(): List<Long> =
        roomMessages().filter { it.role != Role.SYSTEM }.map { it.time }

    /**
     * 1.0.48 — 대화 기억 컨텍스트 (0ms 로컬 · LLM 요약 호출 없음).
     * 1.0.59 — 최근 [ConversationMemory.RECENT_RAW_TURNS]=24턴 원문 그대로 + `[더 이전 대화 흐름]` 압축 +
     *  - 그 이전 옛날 대화는 현재 질문([question])의 핵심 키워드와 매칭되는 원문 최대 4개를
     *    로컬 메모리에서 즉시 찾아 `[관련 이전 대화 원문]` 으로 그대로 붙인다.
     *  - 예전처럼 요약 LLM 을 백그라운드/동기로 부르지 않아 지연·토큰 낭비가 0 이고 디테일이 그대로 보존된다.
     */
    private fun buildConversationContext(question: String = ""): String {
        val turns = conversationTurns()
        // 1.0.61 — 기존 ConversationMemory.buildRawContext(question, turns) 에 발화 시각(times)을 함께 넘겨
        //          "[18:35 · 4시간 전]" 표기로 사건의 시간 선후를 AI 가 정확히 구분하게 한다
        return ConversationMemory.buildRawContext(question, turns, times = conversationTurnTimes())
    }

    /**
     * 1.0.58 — 방금 보낸 마지막 USER 말풍선을 뺀 '직전까지의 대화' 턴 목록.
     * runChat 은 이번 사용자 말풍선이 이미 방에 붙은 뒤 불리므로, 마지막 USER 하나를 빼야 이전 턴만 남는다.
     */
    private fun priorConversationTurns(): List<Pair<String, String>> {
        val msgs = roomMessages().let { if (it.isNotEmpty() && it.last().role == Role.USER) it.dropLast(1) else it }
        return msgs.filter { it.role != Role.SYSTEM }
            .map { (if (it.role == Role.USER) "사용자" else app.settings.agentNameOr()) to it.text }
    }

    // ─────────── 외부에서 부르는 함수 ───────────

    /** 사용자 입력 처리: 질문을 기다리는 중이면 답으로, 아니면 새 작업으로 */
    fun submit(text: String) = submit(text, emptyList())

    /** 1.0.22 — 사진·파일 첨부와 함께 보내기 */
    fun submit(text: String, attachments: List<ChatAttachment>) {
        submitWithReply(text, attachments)
    }

    /** 1.0.43 — 인용 답장 전송 */
    fun submitWithReply(
        text: String, attachments: List<ChatAttachment>, replyToId: Long = 0L,
        replyToSender: String = "", replyToText: String = "",
    ) {
        val t = text.trim().ifBlank { if (attachments.isNotEmpty()) "첨부한 내용을 확인해 줘" else "" }
        if (t.isEmpty()) return
        cancelProactive()
        consecutiveProactiveCount = 0
        lastUserActivityAt = System.currentTimeMillis()
        if (_state.value.running) {
            if (_state.value.chatting && attachments.isEmpty()) {
                addChat(userBubble(ChatItem(Role.USER, t, replyToId = replyToId, replyToSender = replyToSender, replyToText = replyToText)))
                val q = pendingFor()
                synchronized(q) {
                    if (replyToText.isNotBlank()) q.addLast(Prompt.replyContextLine(replyToSender, replyToText) + "\n" + t)
                    else q.addLast(t)
                }
                return
            }
            addChat(ChatItem(Role.SYSTEM, "이미 작업 중입니다. 먼저 중지하거나 끝날 때까지 기다려 주세요."))
            return
        }
        start(t, attachments, replyToId = replyToId, replyToSender = replyToSender, replyToText = replyToText)
    }

    /** 1.0.43 — 사용자가 말풍선을 길게 눌러 붙인 이모지 리액션 추가/제거 */
    fun toggleReaction(itemIndex: Int, emoji: String) {
        val list = _chat.value.toMutableList()
        val item = list.getOrNull(itemIndex) ?: return
        val next = if (emoji in item.reactions) item.reactions - emoji else (item.reactions + emoji).takeLast(6)
        list[itemIndex] = item.copy(reactions = next)
        _chat.value = list
        persistCurrentSession()
    }

    /** 1.0.43 — AI [react:...] 리액션을 직전 사용자 말풍선에 붙인다 */
    private fun reactToLastUser(emojis: List<String>) {
        if (emojis.isEmpty()) return
        if (isStaleBackgroundCall()) {
            // 1.0.52 — 배경 방의 반응을 보고 있는 방 말풍선에 붙이지 않는다
            val room = currentSession() ?: return
            val at = room.messages.indexOfLast { it.role == Role.USER }
            if (at < 0) return
            val msgs = room.messages.toMutableList().also { it[at] = it[at].copy(reactions = (it[at].reactions + emojis).distinct().takeLast(6)) }
            app.sessionStore.upsertBackground(room.copy(messages = msgs))
            return
        }
        val list = _chat.value.toMutableList()
        val idx = list.indexOfLast { it.role == Role.USER }
        if (idx < 0) return
        list[idx] = list[idx].copy(reactions = (list[idx].reactions + emojis).distinct().takeLast(6))
        _chat.value = list
        persistCurrentSession(touch = false)
    }

    /**
     * 1.0.22 — 라이브 음성 통화에서 들어온 음성 명령 (짧고 빠른 구어체 답변).
     * 1.0.24 — 카메라가 켜져 있으면 그 순간의 고해상도 카메라 프레임(JPEG Base64)을 함께 보내 비전 모델이 책·문제를 읽게 한다.
     */
    fun submitVoice(text: String, frameJpegB64: String? = null) {
        val raw = text.trim()
        if (raw.isEmpty()) return
        if (_state.value.running) return
        cancelProactive()
        consecutiveProactiveCount = 0
        val atts = if (!frameJpegB64.isNullOrBlank()) {
            listOf(ChatAttachment("카메라 화면", "image/jpeg", imageJpegB64 = frameJpegB64))
        } else emptyList()
        // 1.0.81 — 음성인식 맥락 자동 교정(설정 토글 voiceContextCorrection):
        //          직전 대화 맥락·고유명사·앱 이름으로 발음 유사 오인식을 먼저 바로잘는다 (꺼져 있으면 원문 그대로)
        val t = if (app.settings.voiceContextCorrection) {
            runCatching { VoiceContextCorrector.correct(raw, priorConversationTurns().takeLast(6), enabled = true) }.getOrDefault(raw)
        } else raw
        start(t, atts, voiceInput = true)
    }

    /** 1.0.22 — 같은 요청을 다시 생성: 마지막 사용자 메시지 이후 답변을 지우고 다시 보낸다 */
    fun regenerate() {
        if (_state.value.running) return
        val cur = _chat.value
        val lastUser = cur.indexOfLast { it.role == Role.USER }
        if (lastUser < 0) return
        val prompt = cur[lastUser].text
        // 1.0.51 — 다시 생성해도 시작 인사 말풍선을 끼워 넣지 않는다
        val kept = cur.take(lastUser).toMutableList()
        _chat.value = kept
        persistCurrentSession()
        start(prompt)
    }

    /** 1.0.49 — 지금 보고 있는 방의 작업만 취소한다. 다른 방의 배경 작업은 그대로 둔다. */
    fun stop() {
        cancelProactive()
        quickAckJob?.cancel()
        quickAckJob = null
        taskQuickAckJob?.cancel()
        taskQuickAckJob = null
        val sid = _activeSessionId.value ?: -1L
        pendingBySession.remove(sid)
        val running = sessionJobs.remove(sid)
        running?.cancel(CancellationException("사용자가 중지함"))
        if (job === running) job = null
        // 1.0.124 — 사용자 정지 시 System 1 로컬 반사 규칙도 안전 중지한다
        runCatching { ReflexEngine.safeStop() }
    }

    /** 설정 화면에서 대상을 골라 바로 원격 명령을 보낼 때 (자연어 라우팅 없이) */
    fun submitToDevice(target: DeviceInfo, prompt: String) {
        val t = prompt.trim()
        if (t.isEmpty()) return
        if (_state.value.running) {
            addChat(ChatItem(Role.SYSTEM, "이미 작업 중입니다. 먼저 중지하거나 끝날 때까지 기다려 주세요."))
            return
        }
        val now = System.currentTimeMillis()
        val reason = when {
            !app.settings.remoteTrusted -> "이 기기에서 아직 원격 제어 인증을 안 했어. 메일로 받은 6자리 코드를 먼저 확인해줘."
            target.deviceId == app.sync.deviceId -> "이 기기 말고 다른 기기를 골라줘."
            !RemoteRouter.isOnline(target, now) -> "${target.deviceName}이(가) 지금 오프라인 상태야. 그 기기에서 NOX 앱을 열어 둬야 해."
            !target.remoteTrusted -> "${target.deviceName}에서 원격 제어 인증을 먼저 마쳐야 해."
            else -> null
        }
        if (reason != null) {
            addChat(ChatItem(Role.SYSTEM, "원격 제어 안내: $reason"))
            return
        }
        activeGem()?.let { g ->
            if (!GemPolicy.allowsRemote(g)) {
                addChat(ChatItem(Role.SYSTEM, "권한 꺼짐: 에이전트 '${g.name}'는 다른 기기 원격 조종 권한이 꺼져 있어 원격 명령을 보낼 수 없어요. 에이전트 편집에서 '원격 조종' 권한을 켜 주세요."))
                return
            }
        }
        val goal = "원격 · ${target.deviceName}: $t"
        addChat(ChatItem(Role.USER, goal))
        app.speaker.stop()
        lastWasTask = true
        _state.value = AgentState(
            running = true, goal = goal, status = "원격 명령을 ${target.deviceName}에 보내는 중",
            startedAt = now, requestSummary = goal.take(120), stageMood = Mood.WORKING,
        )
        job = launchSessionWork(_activeSessionId.value ?: -1L, "원격 명령 실행 중…") { runRemoteSend(target, t) }
    }

    fun dismissOverlayResult() = set { it.copy(overlayResult = null) }

    private fun afterSpeech() {
        // 1.0.89 — "왜 채팅하다가 자꾸 마이크켜지냐고" 수리: 답변 뒤 자동 재듣기는 음성 통화 중일 때만.
        //          일반 채팅 화면에서는 상시 마이크(호출어 대기)와 별개로 음성인식을 자동으로 켜지 않는다.
        if (!app.voiceCallActive) return
        app.speaker.requestListen()
    }

    private fun start(goal: String, attachments: List<ChatAttachment> = emptyList(), echoUser: Boolean = true, replyToId: Long = 0L, replyToSender: String = "", replyToText: String = "", voiceInput: Boolean = false) {
        // 1.0.57 — 전송 시 자동 치환(✨ 프롬프트 자동수정 토글) 제거.
        //          입력창의 자동수정 버튼을 누를 때만 rewritePromptNow() 로 다듬어 입력창에 채워 준다.
        // 1.0.85 — 직전 "지금 열어서 진행할까?" 확인 질문에 대한 응답이면 승인/거절을 처리한다
        val pendingSwitch = pendingScreenSwitchGoal
        var resolvedGoal = goal
        if (pendingSwitch != null) {
            pendingScreenSwitchGoal = null
            screenSwitchApprovedGoal = null
            if (WorkPolicy.isApproval(goal)) {
                // 승인 → 원래 요청을 확인 질문 없이 바로 실행한다
                resolvedGoal = pendingSwitch
                screenSwitchApprovedGoal = pendingSwitch
            } else if (WorkPolicy.isRejection(goal)) {
                // 거절 → 화면을 띄우지 않고 짧게 답한다
                val now = System.currentTimeMillis()
                addChat(ChatItem(Role.USER, goal))
                addChat(ChatItem(Role.NEXUS, WorkPolicy.DECLINE_REPLY, model = "빠른 처리"))
                set {
                    it.copy(
                        running = false, chatting = false, status = "완료", lastStatus = "done",
                        finishedAt = now, responseMood = Mood.COMPLETE, responseMoodAt = now, stageMood = null,
                    )
                }
                if (app.settings.voiceFeedback != "off") app.speaker.say(WorkPolicy.DECLINE_REPLY, flush = true)
                return
            }
            // 그 밖의 새 말이면 확인만 취소하고 새 요청을 그대로 처리한다
        }
        startInternal(resolvedGoal, attachments, echoUser, replyToId, replyToSender, replyToText, voiceInput)
    }

    /**
     * 1.0.57 — 입력창 ✨ 자동수정 버튼: 현재 입력 텍스트를 초고속 경량 AI 로 다듬어 돌려준다.
     * 오프라인·빈 입력·타임아웃·실패면 원문을 그대로 돌려준다 (전송하지 않는다).
     */
    suspend fun rewritePromptNow(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return input
        if (runCatching { app.router.isOffline() }.getOrDefault(false)) return t
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching { refinePrompt(t) }.getOrElse { if (it is CancellationException) throw it; t }
        }
    }

    /**
     * 1.0.119 [P1-3] — 잘린 답변(RouterReply.truncated)을 같은 모델 경로로 딱 1회 이어 쓴다.
     * 원래 시스템·사용자 프롬프트를 유지하고, 그 끝에 "여기서 끊김" + 지금까지의 답을 붙여 보낸다.
     */
    private suspend fun extendTruncatedReply(
        prior: RouterReply,
        domain: TaskDomain,
        intent: IntentKind?,
        localOnly: Boolean,
        system: String,
        user: String,
        maxTokens: Int,
        onPick: (String) -> Unit,
        onSwitch: (String) -> Unit,
    ): RouterReply? {
        if (!prior.truncated) return null
        return runCatching {
            app.router.complete(
                hedgeAfterMs = 6_000L,
                attemptTimeoutMs = if (localOnly) 180_000L else 60_000L,
                domain = domain, localOnly = localOnly, intent = intent,
                onPick = onPick, onSwitch = onSwitch,
            ) { item ->
                LlmRequest(
                    system = system + Prompt.CONTINUATION_SYSTEM_NOTE,
                    user = Prompt.continuationUser(user, prior.text),
                    temperature = 0.3,
                    maxTokens = if (localOnly) maxOf(maxTokens, 2048) else maxOf(maxTokens, Prompt.CONTINUATION_MIN_TOKENS),
                    json = false,
                )
            }
        }.getOrNull()
    }

    /** 1.0.55 — ✨ 프롬프트 다듬기: FAST 모델로 원문을 다듬는다. 2초 넘거나 실패하면 원문 그대로 */
    private suspend fun refinePrompt(goal: String): String {
        val t = goal.trim()
        // 1.0.119 [P1-1] — 320토큰 고정에서 입력 길이 비례(max 512~4096)로 상향해 긴 프롬프트 중간 잘림을 없앤다
        val budget = Prompt.autoRewriteMaxTokens(t)
        val out = kotlinx.coroutines.withTimeoutOrNull(Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS) {
            runCatching {
                app.router.complete(
                    hedgeAfterMs = 400L, attemptTimeoutMs = Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS,
                    domain = TaskDomain.FAST, intent = IntentKind.SMALL_TALK,
                ) {
                    LlmRequest(
                        system = Prompt.PROMPT_AUTO_REWRITE_SYSTEM,
                        user = Prompt.autoRewriteUser(t),
                        temperature = 0.1, maxTokens = budget, json = false, fast = true,
                    )
                }
            }.getOrElse { if (it is CancellationException) throw it; null }
        }
        // 1.0.119 [P1-1] — truncated 이거나 문장 끝이 중간에 끊겼으면 입력창을 덮어쓰지 않고 원문 유지
        return Prompt.cleanAutoRewriteChecked(t, out?.text, out?.truncated == true)
    }

    private fun startInternal(goal: String, attachments: List<ChatAttachment> = emptyList(), echoUser: Boolean = true, replyToId: Long = 0L, replyToSender: String = "", replyToText: String = "", voiceInput: Boolean = false) {
        // 1.0.99 — 강제 화면/도구 조작 호출어("/조작 …" · "!조작 …" · "조작: …" 등):
        //          접두사를 뗀 나머지 본문을 goal 로 바꾸고, 아래에서 라우터·대화·모드 판정을 전부 건너뛰고 만든 도구 루프(runDevice)로 직결한다.
        val forcedCmd = ForceDeviceCommand.parse(goal)
        val goal = if (forcedCmd.forced && forcedCmd.body.isNotBlank()) forcedCmd.body else goal
        // 1.0.81 — 음성인식(STT)으로 들어온 요청이면 맥락 교정 지침을 프롬프트에 함께 넣는다 (토글 voiceContextCorrection)
        voiceInputTurn = voiceInput
        topicShiftedTurn = false
        // 1.0.75 — 자동화 대화방이 활성으로 남아 있으면 일반 채팅이 그 방을 덮지 않도록 새 일반 대화방으로 옮긴다
        if (currentSession()?.mode == ChatSession.MODE_TEAM) newSession()
        // 1.0.47 — 초고속 의도 분류(규칙 0ms): ① 일반 소통 → 가장 빠른 AI ② 업무·검색·학습 → Gemini ③ 코딩 → Claude·GPT ④ 글쓰기 → GPT·Claude
        // 1.0.100 — 직전 대화에 미완료 기기·파일 작업(요청 또는 AI 의 실행 약속)이 남아 있는지 먼저 본다 — 짧은 "계속"·"어"·"진행해" 를 조작 AI 로 잇는다
        val handoffRecent = priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW)
        val pendingDeviceWork = attachments.isEmpty() && DeviceHandoff.hasPendingDeviceWork(handoffRecent)
        // 1.0.101 — 파일 정리 직후(미완료 작업이거나 최근 8개 메시지에 폴더·파일 이동·분류 맥락이 남아 있음)에는
        //           "코딩이면 무조건 넣어" 같은 후속 재분류·이동 명령을 "코딩" 낱말 때문에 CODING·CHAT 으로 보내지 않는다
        val recentFileWork = attachments.isEmpty() && (pendingDeviceWork || DeviceHandoff.hasRecentFileWork(handoffRecent))
        val followUpFileMove = FileOrganizeIntent.isFollowUpMove(goal, recentFileWork)
        fastIntent = FastIntentRouter.classifyByRules(goal, pendingDeviceWork)
        if (followUpFileMove) fastIntent = IntentKind.DEVICE
        turnAttachments = attachments
        // 1.0.49 — 2단계 협업 라우팅: 목적(CHAT/RESEARCH/CODING/WRITING/LEARNING)을 0ms 로 판별한다.
        //          CHAT 이면 가장 빠른 FAST 모델로 즉답, RESEARCH 면 웹 검색 + 조사 특화 모델 + 상세 보고서로 넘긴다.
        turnPurpose = FastIntentRouter.classifyPurpose(goal, currentAbilities(), fastIntent)
        if (turnPurpose == PromptPurpose.CHAT) fastIntent = IntentKind.SMALL_TALK
        // 1.0.129 — 시간 계산·가용 시간·일정 배분 질문은 잡담(FAST · flash-lite)이 아니라 똑똑한 일반 모델로 답한다
        if (FastIntentRouter.isTimePlanningQuestion(goal)) fastIntent = IntentKind.UNKNOWN
        // 1.0.99 — 짧은 구어체 기기·앱·화면·파일 조작 명령은 목적이 CHAT 이어도 기기 조작(DEVICE) 의도를 유지한다 (잡담으로 새지 않게)
        if (IntentGate.decide(goal, pendingDeviceWork) == IntentGate.Gate.DEVICE) fastIntent = IntentKind.DEVICE
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령은 목적 분류가 CHAT 으로 덮어도 기기 조작(DEVICE) 의도를 유지한다
        if (followUpFileMove) fastIntent = IntentKind.DEVICE
        // 1.0.48 — 최근 8턴 원문 + 현재 질문 키워드로 찾은 옛날 대화 원문 복원 (LLM 요약 호출 없음 · 0ms)
        // 어떤 모델·모드(채팅·글쓰기·검색·심층리서치·코딩·깊게 생각하기·학습·이미지·동영상·도구 루프)로 전환해도 이 맥락이 이어진다
        val imageModeOn = app.settings.imageMode
        val videoModeOn = app.settings.videoMode
        val learningModeOn = app.settings.learningMode
        // 1.0.43 — 인용 답장이면 [답장 대상: "..."] 맥락을 프롬프트에 함께 넣는다
        val conversation = buildConversationContext(goal).let { base ->
            if (replyToText.isNotBlank()) Prompt.replyContextLine(replyToSender, replyToText) + "\n\n" + base else base
        }
        // 1.0.80 — 작업처리 AI(백그라운드 트랙)는 말하는 AI 의 스피커를 끊지 않는다
        if (!app.voiceWorkerTrack) app.speaker.stop()

        // 1.0.25 — 활성 에이전트(Gem)의 개별 권한을 실행 단계에서 강제한다
        val gem = activeGem()
        // 1.0.75 — 에이전트 이름·설명·지침의 키워드로 특화 분야를 판별해 실제 파이프라인·모델 도메인을 바꾼다
        val gemSpec = GemSpecialty.detect(gem)

        // 1.0.36 — 모드 판정은 메시지를 저장하기 전에 한다 (모든 모드 대화 목록 통합: ChatSession.mode 저장)
        // 1.0.42 — 능력 중복(멀티) 선택 계획: 켜진 능력을 모두 조합하되 주 능력 우선순위(learning → coding → writing → search → deep)
        val plan = CapabilityPlan.from(app.settings)
        val schedulePre = attachments.isEmpty() && ScheduleTools.isScheduleRequest(goal)
        // 1.0.52 — 대화인지 태블릿 조작인지 먼저 가른다 (0ms). 애매한 말만 가장 빠른 AI 에게 물어본다
        val gate = IntentGate.decide(goal, pendingDeviceWork)
        // 1.0.81 — 실제 파일(.pdf/.docx/.txt/.html) 생성·변환 요청("11장 pdf 만들어" · "이거 pdf로 만들어" · "워드 파일로 뽑아줘")은
        //          글쓰기·심층리서치(웹 검색)보다 먼저 전용 파일 생성 파이프라인으로 보낸다 — "PDF 만드는 법" 웹 검색으로 새지 않는다
        val fileExportPlan: FileExportPlan? = if (attachments.isEmpty()) FileExportIntent.detect(goal) else null
        val openPre = attachments.isEmpty() && !schedulePre && Prompt.isOpenRequest(goal) && gate != IntentGate.Gate.CHAT
        val researchTurn = turnPurpose == PromptPurpose.RESEARCH && IntentGate.wantsResearch(goal)
        val hasArtifactContext = lastArtifactCode.isNotBlank()
        // 1.0.47 — 그래프·차트·도표·시각화·시뮬레이션·SVG 요청은 코딩(아티팩트)이 아닌 일반 채팅으로 보내 RICH_FORMAT_GUIDE({chart}/{widget}) 를 쓰게 한다
        val graphPre = Prompt.isGraphRequest(goal)
        // 1.0.75 — 3D 게임·시뮬레이션 같은 고난도 웹 코딩은 단순 채팅이 아니라 실행·검증 루프(runCoding)로 보낸다
        val heavyWebCoding = CodingFlow.isHeavyWebCoding(goal)
        val gemCodingAsk = gemSpec == GemSpecialty.CODING && (CodingFlow.isCodingRequest(goal) || heavyWebCoding || GemSpecialty.CODING.buildWords.any { goal.lowercase().contains(it) })
        val gemLearningAsk = attachments.isEmpty() && gemSpec == GemSpecialty.LEARNING && !schedulePre && !openPre && !graphPre && !CodingFlow.isCodingRequest(goal) && !heavyWebCoding && !isPureChat(goal)
        val gemWritingAsk = attachments.isEmpty() && gemSpec == GemSpecialty.WRITING && !schedulePre && !openPre && !graphPre && !CodingFlow.isCodingRequest(goal) && !heavyWebCoding && !isPureChat(goal) && goal.trim().length >= 6
        val codingPre = attachments.isEmpty() && !schedulePre && !openPre && !graphPre &&
            !imageModeOn && !videoModeOn && !learningModeOn &&
            (CodingFlow.isCodingRequest(goal) || heavyWebCoding || gemCodingAsk || (app.settings.codingMode && (!isPureChat(goal) || hasArtifactContext || CodingFlow.looksLikeArtifactEdit(goal))))
        val gemResearchAsk = attachments.isEmpty() && gemSpec == GemSpecialty.RESEARCH && GemPolicy.allowsWebSearch(gem) && gate != IntentGate.Gate.DEVICE && !schedulePre && !openPre && !graphPre && !codingPre && !isPureChat(goal)
        val writingPre = attachments.isEmpty() && !schedulePre && !codingPre && !openPre && (app.settings.writingMode || autoWriting(goal, gate) || gemWritingAsk)
        val searchPre = app.settings.searchMode
        val explicitPre = attachments.isEmpty() && !schedulePre && !writingPre && !codingPre && !openPre &&
            gate != IntentGate.Gate.DEVICE &&
            (searchPre == Settings.SEARCH_QUICK || searchPre == Settings.SEARCH_DEEP) && GemPolicy.allowsWebSearch(gem)
        val deepPre = attachments.isEmpty() && !schedulePre && !writingPre && !explicitPre && !codingPre && !openPre &&
            !imageModeOn && !videoModeOn && !learningModeOn && turnPurpose != PromptPurpose.RESEARCH &&
            app.settings.deepThink && !CodingFlow.isCodingRequest(goal) && !WebAnswer.needsSearch(goal) && DeepThink.isQuestion(goal)
        val autoPre = attachments.isEmpty() && !schedulePre && !writingPre && !explicitPre && !codingPre && !deepPre && !openPre &&
            !imageModeOn && !videoModeOn && !learningModeOn && GemPolicy.allowsWebSearch(gem) && (WebAnswer.needsSearch(goal) || researchTurn)
        // 1.0.73 — 통화 중 초고속 패스트트랙: 통화 중에는 명확한 화면 조작·검색·글쓰기·코딩 요청이 아니면
        //          모드 토글·애매한 말 분류 LLM(최대 1.2초)·플러그인 사전 조회를 건너뛰고 바로 일반 대화(FAST)로 직행한다
        val voiceFast = app.voiceCallActive && attachments.isEmpty() && fileExportPlan == null && voiceFastCandidate(goal, hasImages = false)
        currentMode = when {
            fileExportPlan != null -> ChatSession.MODE_WRITING
            voiceFast -> ChatSession.MODE_GENERAL
            imageModeOn -> ChatSession.MODE_IMAGE
            videoModeOn -> ChatSession.MODE_VIDEO
            learningModeOn || gemLearningAsk -> ChatSession.MODE_LEARNING
            codingPre -> ChatSession.MODE_CODING
            writingPre -> ChatSession.MODE_WRITING
            gemResearchAsk -> ChatSession.MODE_DEEP
            explicitPre -> if (searchPre == Settings.SEARCH_DEEP) ChatSession.MODE_DEEP else ChatSession.MODE_SEARCH
            deepPre -> ChatSession.MODE_DEEP
            autoPre -> if (WebAnswer.autoMode(goal) == Settings.SEARCH_DEEP) ChatSession.MODE_DEEP else ChatSession.MODE_SEARCH
            else -> ChatSession.MODE_GENERAL
        }
        // 1.0.36 — 큐에 쌓아 합친 연속 메시지는 이미 말풍선에 표시했으므로 다시 추가하지 않는다(echoUser=false)
        if (echoUser) {
            addChat(
                userBubble(
                    ChatItem(
                        Role.USER, goal, files = attachments.map { it.name },
                        userImageB64 = attachments.firstNotNullOfOrNull { it.imageJpegB64?.takeIf { b -> b.isNotBlank() } },
                        replyToId = replyToId, replyToSender = replyToSender, replyToText = replyToText,
                    )
                )
            )
        }

        // 1.0.99 — 강제 조작 호출어: 일반 채팅·검색·코딩·오프라인 판정보다 먼저, 무조건 기기 도구 루프로 직결한다
        //          (사용자 지시: "호출어 만들어서 화면 조작 AI가 그대로 판단하게 해")
        if (forcedCmd.forced) {
            if (forcedCmd.body.isBlank()) {
                addChat(ChatItem(Role.NEXUS, ForceDeviceCommand.EMPTY_BODY_NOTICE, model = "조작 호출어"))
                val now = System.currentTimeMillis()
                set {
                    it.copy(
                        running = false, chatting = false, status = "조작 호출어 안내", lastStatus = "done",
                        startedAt = now, finishedAt = now, responseMood = Mood.INTERESTED, responseMoodAt = now, stageMood = null,
                    )
                }
                if (app.settings.voiceFeedback != "off") app.speaker.say(ForceDeviceCommand.EMPTY_BODY_NOTICE, flush = true)
                return
            }
            lastWasTask = true
            lastWasDevice = true
            val maxSteps = app.settings.maxSteps
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, maxSteps = maxSteps, status = "강제 조작 명령 · 도구 실행 준비 중",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = false, screenControl = true, stageMood = Mood.WORKING,
                thought = "강제 조작 호출어(${forcedCmd.prefix}) → 채팅 판정 없이 기기 도구로 바로 실행한다",
            )
            launchTaskQuickAck(goal)
            think("강제 조작 호출어(${forcedCmd.prefix}) → 채팅 판정 없이 기기 도구로 바로 실행한다")
            job = launchProcessing { runDevice(goal, conversation, maxSteps) }
            return
        }

        // 1.0.100 — 짧은 계속/확인 발화("계속" · "어" · "응" · "ㅇㅇ" · "그래" · "진행해" · "해줘")는 직전 미완료 기기·파일 작업이나
        //           AI 의 실행 약속을 이어받아 곧바로 조작 AI(runDevice)에게 전달한다 — 잡담(runChat)으로 새지 않는다.
        //           (단순 잡담 뒤의 "어" 는 pendingDeviceWork=false → 여기를 타지 않고 그대로 대화로 간다)
        if (pendingDeviceWork) {
            val continuationGoal = DeviceHandoff.resolveContinuationGoal(goal, handoffRecent)
            if (continuationGoal != null) {
                lastWasTask = true
                lastWasDevice = true
                val summary = continuationGoal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
                _state.value = AgentState(
                    running = true, goal = continuationGoal, maxSteps = app.settings.maxSteps, status = "이어서 작업하는 중…",
                    startedAt = System.currentTimeMillis(), requestSummary = summary,
                    chatting = false, screenControl = true, stageMood = Mood.WORKING,
                    thought = "짧은 계속·확인 발화(\"${goal.trim().take(20)}\") → 직전 작업을 조작 AI에게 그대로 넘긴다",
                )
                think("짧은 계속·확인 발화 → 직전 미완료 작업을 조작 AI에게 전달: $summary")
                job = launchProcessing { runDevice(continuationGoal, conversation, app.settings.maxSteps) }
                return
            }
        }

        // 1.0.124 — 명시적 승인어("ㅇ"·"응"·"어"·"ㅇㅋ"·"해줘"·"고"·"다시"·"진행해"·"좋아"·"맞아"·"ㄱㄱ"…)가 직전 AI의 행동 제안/약속
        //           ("~할게"·"~들어갈게"·"~해볼까"·"~진행할까"·"~열어볼게"·"~찾아볼게") 뒤에 오면 FAST 라우팅을 기다리지 않고
        //           무조건 EXECUTE(기기 조작 실행) 경로로 연결한다 — 직전 제안 문장 맥락을 그대로 목표에 붙인다
        val approvalCtx = if (attachments.isEmpty() && !voiceFast) priorConversationTurns() else emptyList()
        val approvalGoalEarly = if (approvalCtx.isNotEmpty()) FastDispatcher.approvalGoal(goal, approvalCtx) else null
        if (approvalGoalEarly != null) {
            lastWasTask = true
            lastWasDevice = true
            val summary = approvalGoalEarly.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = approvalGoalEarly, maxSteps = app.settings.maxSteps, status = "승인한 작업을 시작하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = false, screenControl = true, stageMood = Mood.WORKING,
                thought = "명시적 승인어(\"${goal.trim().take(20)}\") → 직전 AI 제안을 실행 엔진에 그대로 넘긴다",
            )
            think("명시적 승인어(\"${goal.trim().take(20)}\") → 직전 AI 제안 실행: $summary")
            job = launchProcessing { runDevice(approvalGoalEarly, conversation, app.settings.maxSteps) }
            return
        }

        // 1.0.41 — 오프라인 채팅 직행: 인터넷이 끊겨 있으면 웹 검색·클라우드·외부 API 때문에 막히거나 에러 내지 않고
        //          바로 로컬 AI(온디바이스 local-ondevice 또는 LAN PC Ollama/LM Studio)로 일반 채팅 응답을 만든다
        // 1.0.107 — 매 턴 라우팅 직전 단일 네트워크 판정: refreshOnline() 이 실제 연결을 지금 한 번 확인하고
        //           UI 의 online 상태까지 같은 값으로 맞춰 인터넷 복귀 직후 온라인/로컬이 갈라지지 않게 한다
        val offline = !app.router.refreshOnline()
        // 1.0.45 — 로컬 AI 전용 대화방이면 인터넷이 돌아와도 온디바이스·LAN 로컬 AI 로만 답한다
        val localSession = currentSession()?.isLocalOnly == true || currentLocalOnly
        if (offline && !localSession) {
            // 1.0.45 — 온라인 채팅방에서 인터넷 없이 보낸 메시지: AI 에게 넘기지 않고 `전송 실패` 말풍선으로 남긴다
            markLastUserFailed()
            val now = System.currentTimeMillis()
            _state.value = AgentState(
                running = false, goal = goal, status = "전송 실패 · 인터넷 연결 끊김", lastStatus = OfflineChatPolicy.FAILED_STATUS,
                startedAt = now, finishedAt = now, responseMood = Mood.APOLOGETIC, responseMoodAt = now,
            )
            return
        }
        if (localSession || offline) {
            val localReady = runCatching { app.router.hasOfflineModel() }.getOrDefault(false)
            if (!localReady) {
                val now = System.currentTimeMillis()
                markLastUserRead()
                addChat(ChatItem(Role.NEXUS, OfflineChat.NO_MODEL_MESSAGE, model = OfflineChat.LOCAL_LABEL))
                _state.value = AgentState(
                    running = false, goal = goal, status = "오프라인", lastStatus = "failed",
                    startedAt = now, finishedAt = now, responseMood = Mood.APOLOGETIC, responseMoodAt = now,
                )
                if (app.settings.voiceFeedback != "off") app.speaker.say(OfflineChat.NO_MODEL_MESSAGE, flush = true)
                return
            }
            currentMode = ChatSession.MODE_GENERAL
            lastWasTask = false
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = if (localSession) "로컬 AI가 답하는 중…" else "오프라인 · 로컬 AI가 답하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.THINKING,
            )
            job = launchProcessing { runChat(goal, conversation, attachments, offline = true) }
            return
        }

        // 1.0.90 — 빠른 첫 반응(2단 응답) 비활성화: 일반 채팅은 본론 응답만 깔끔하게 보여 주고 읽는다
        //          (1.0.88 의 launchQuickAck 호출 제거 — ChatQuickAckPolicy.ENABLED=false 로 이중 차단)

        // 1.0.98 — 파일 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔 요청은 FAST AI 라우터(AiRoute.CHAT)로 보내지 않고
        //          파일 도구(list_files·read_file·mkdir·move_file·rename_file)를 실행하는 기기 도구 루프로 직결한다.
        //          (사용자 제보: "핸드폰의 파일들 카테고리별로 묶고 이름도... 정리해줘" → 대화 경로 → 도구 없는 모델의 빈 약속 반복)
        val fileOrganizeRequest = attachments.isEmpty() && !schedulePre && !openPre && fileExportPlan == null &&
            FileOrganizeIntent.isRequest(goal)
        if (fileOrganizeRequest) {
            lastWasTask = true
            lastWasDevice = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, maxSteps = app.settings.maxSteps, status = "파일 정리 준비 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = false, screenControl = true, stageMood = Mood.WORKING,
            )
            launchTaskQuickAck(goal)
            think("파일 정리·이동·이름 변경 요청으로 판단 → 파일 도구로 직접 실행한다")
            job = launchProcessing { runDevice(goal, conversation, app.settings.maxSteps) }
            return
        }

        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("아니 저거 넥서스 다 개발한거잖아 일단 코딩이면 무조건 넣어")은
        //           "코딩"·"개발"·"앱"·"코드"·"게임" 낱말이 들어 있어도 코드 작성(CODING)·대화(CHAT)가 아니라 파일 이동(DEVICE)이다.
        //           직전 파일 정리 맥락을 붙인 목표로 파일 도구(list_files·mkdir·move_file·rename_file) 루프를 바로 실행한다.
        val fileFollowUpRequest = attachments.isEmpty() && !schedulePre && !openPre && fileExportPlan == null && followUpFileMove
        if (fileFollowUpRequest) {
            lastWasTask = true
            lastWasDevice = true
            val followUpGoal = DeviceHandoff.buildFileFollowUpGoal(goal, handoffRecent)
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = followUpGoal, maxSteps = app.settings.maxSteps, status = "파일 다시 분류하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = false, screenControl = true, stageMood = Mood.WORKING,
                thought = "파일 정리 후속 재분류·이동 명령 → 코드 작성이 아니라 파일 도구로 직접 실행한다",
            )
            launchTaskQuickAck(followUpGoal)
            think("파일 정리 후속 재분류·이동 명령 → 코드 작성이 아니라 파일 도구로 실행한다: $summary")
            job = launchProcessing { runDevice(followUpGoal, conversation, app.settings.maxSteps) }
            return
        }

        // 1.0.80 — FAST AI 라우터: 문맥·항의·복합 의도가 섞인 문장은 키워드/정규식 규칙보다 AI 가 먼저 판단한다
        //  사용자 지시: "아니 저거를 ai가 생각해야지 걍 확률로 하면 어떻게해"
        //  - 아주 짧은 0초 정형 명령("안녕", "뒤로 가", "설정 열어")만 규칙 경로로 바로 처리한다.
        //  - 8자 이상이거나 "왜"·"아니"·"그거"·"다시"·"말고" 같은 문맥이 섞이면 FAST 모델이 직전 2~4턴과 함께
        //    {CHAT|DEVICE|REMOTE|CODING|SEARCH|OPEN|SCHEDULE} 를 직접 판단한다.
        val explicitAbility = imageModeOn || videoModeOn || learningModeOn || app.settings.codingMode || app.settings.writingMode ||
            app.settings.searchMode == Settings.SEARCH_QUICK || app.settings.searchMode == Settings.SEARCH_DEEP || app.settings.deepThink
        if (attachments.isEmpty() && !explicitAbility && !voiceFast && gem == null && fileExportPlan == null && (IntentRouter.needsAiRouting(goal) || !IntentRouter.isTrivialFastCommand(goal))) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "말의 의도를 파악하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.THINKING,
                thought = "요청 파악 중…",
                thinkingLog = "요청 파악 중…",
            )
            job = launchProcessing { runAiRoute(goal, conversation) }
            return
        }

        // 다른 기기를 지목한 명령("휴대폰에서 유튜브 틀어줘", "SM-X810에서 …")이면 이 기기에서 실행하지 않고 원격으로 보낸다
        // 1.0.35/1.0.36 — 미디어·학습 모드에서는 기기 이름이 섞여도 항상 이 기기에서 처리한다
        val route = if (attachments.isEmpty() && !imageModeOn && !videoModeOn && !learningModeOn) app.sync.routeRemote(goal) else RemoteRoute.Local
        when (route) {
            is RemoteRoute.Send -> {
                if (!GemPolicy.allowsRemote(gem)) {
                    val now = System.currentTimeMillis()
                    val msg = "권한 꺼짐: 에이전트 '${gem?.name}'는 다른 기기 원격 조종 권한이 꺼져 있어 원격 명령을 보낼 수 없어요. 에이전트 편집에서 '원격 조종' 권한을 켜 주세요."
                    addChat(ChatItem(Role.SYSTEM, msg))
                    _state.value = AgentState(
                        running = false, goal = goal, status = "권한 꺼짐", lastStatus = "failed",
                        startedAt = now, finishedAt = now, responseMood = Mood.APOLOGETIC, responseMoodAt = now,
                    )
                    if (app.settings.voiceFeedback != "off") app.speaker.say(msg, flush = true)
                    return
                }
                lastWasTask = true
                _state.value = AgentState(
                    running = true, goal = goal, status = "원격 명령을 ${route.target.deviceName}에 보내는 중",
                    startedAt = System.currentTimeMillis(),
                    requestSummary = "원격 · ${route.target.deviceName}: ${route.prompt}".take(120),
                    stageMood = Mood.WORKING,
                )
                job = launchSessionWork(_activeSessionId.value ?: -1L, "원격 명령 실행 중…") { runRemoteSend(route.target, route.prompt) }
                return
            }
            is RemoteRoute.Blocked -> {
                val now = System.currentTimeMillis()
                addChat(ChatItem(Role.SYSTEM, "원격 제어 안내: " + route.reason))
                _state.value = AgentState(
                    running = false, goal = goal, status = "원격 제어 안내", lastStatus = "failed",
                    startedAt = now, finishedAt = now, responseMood = Mood.APOLOGETIC, responseMoodAt = now,
                )
                if (app.settings.voiceFeedback != "off") app.speaker.say(route.reason, flush = true)
                return
            }
            RemoteRoute.Local -> {}
        }

        // 1.0.35 — `+` 시트에서 켠 `이미지 만들기` 능력: 채팅처럼 말하면 바로 이미지를 만들고 이어서 수정한다 (제미나이식)
        if (imageModeOn) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "이미지를 그리는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.WORKING,
            )
            job = launchProcessing { runImageChat(goal, attachments, conversation, app.settings.imageRatio) }
            return
        }

        // 1.0.36 — `+` 시트에서 켠 `동영상 만들기` 능력: 채팅처럼 말하면 바로 동영상을 만들고 이어서 수정한다 (제미나이식)
        if (videoModeOn) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "동영상을 만드는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.WORKING,
            )
            job = launchProcessing { runVideoChat(goal, attachments, conversation) }
            return
        }

        // 1.0.36 — `+` 시트에서 켠 `학습` 능력: 제미나이 Guided Learning식 학습 코치 모드
        if (learningModeOn) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "학습 코치가 준비하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.THINKING,
            )
            job = launchProcessing { runLearning(goal, attachments, conversation) }
            return
        }

        // 1.0.75 — 학습·수학 특화 에이전트(Gem): 학습 토글을 켜지 않아도 학습 코치 파이프라인으로 보낸다
        if (gemLearningAsk) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "학습 코치가 준비하는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.THINKING,
            )
            job = launchProcessing { runLearning(goal, attachments, conversation) }
            return
        }

        // 1.0.73 — 통화 중 초고속 패스트트랙: 애매한 말 분류 LLM(runUnsure) 호출과 검색·글쓰기·코딩 라우팅을 건너뛰고 바로 대화 경로로
        if (voiceFast) {
            lastWasTask = false
            lastWasDevice = false
            _state.value = AgentState(
                running = true, goal = goal, status = "생각 중…",
                startedAt = System.currentTimeMillis(), chatting = true, stageMood = Mood.THINKING,
            )
            job = launchProcessing { runChat(goal, conversation, attachments) }
            return
        }

        // 1.0.81 — 실제 파일 생성/변환 요청: 글쓰기·심층리서치·코딩·열기보다 먼저 전용 파일 생성기(PdfBuilder/DocxBuilder)로 바로 만든다
        if (fileExportPlan != null) {
            lastWasTask = true
            lastWasDevice = false
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "문서를 만드는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = false, stageMood = Mood.WORKING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runFileExport(goal, fileExportPlan, conversation) }
            return
        }

        // 1.0.24 — 채팅 안 예약 능력: "매일 밤 9시 반에…", "예약 목록 보여줘", "아까 예약 취소해" → 에이전트 도구
        val scheduleIntent = attachments.isEmpty() && ScheduleTools.isScheduleRequest(goal)

        // 1.0.42 — 능력 중복(멀티) 선택: 켜진 능력을 서로 끄지 않고 주 능력 + 보조 지침 + 사전 웹 근거로 조합한다.
        //  (plan 은 start() 위쪽에서 만든 CapabilityPlan 을 그대로 쓴다)
        // 1.0.37 — "수정해 놔/찾아 놔/확인해 놔/처리해 놔" 또는 웹 서비스(독스·캔바·노션·지메일·깃허브 등) 작업인데
        //          화면에 띄우라는 말이 없으면 숨겨진 백그라운드 웹(background_web)으로 처리한다
        // 1.0.86 — GitHub 코드 수정·커밋·빌드 요청("내 레포 코드 고쳐서 빌드해 줘")은 코딩 아티팩트가 아니라 GitHub 전권 에이전트 도구 루프로 보낸다
        val githubWork = attachments.isEmpty() && !scheduleIntent && GitHubPolicy.isGitHubWork(goal)
        val backgroundWeb = attachments.isEmpty() && !scheduleIntent && (githubWork || (BackgroundWebPolicy.shouldUseBackground(goal) &&
            (gate != IntentGate.Gate.CHAT || BackgroundWebPolicy.isBackgroundRequest(goal)) && !CodingFlow.isCodingRequest(goal)))
        // 1.0.36 — 앱/웹 열기·조작 요청("열어", "들어가", "접속", "띄워", "실행", "켜")은 검색·일반 채팅으로 새지 않고 반드시 run() 도구 루프로 보낸다
        val openIntent = attachments.isEmpty() && !scheduleIntent && Prompt.isOpenRequest(goal) && gate != IntentGate.Gate.CHAT
        // 1.0.37 — 백그라운드 웹 요청도 검색·일반 대화로 새지 않고 도구 루프(run)로 보낸다
        val openOrBg = openIntent || backgroundWeb

        // 1.0.42 — 코딩 주 능력: 자연어 코딩 요청 또는 코딩 토글(코딩이 켜져 있으면 글쓰기·검색보다 먼저, 검색 근거는 조합해 먼저 모은다)
        val codingRequested = attachments.isEmpty() && !scheduleIntent && !openOrBg && !Prompt.isGraphRequest(goal) &&
            (CodingFlow.isCodingRequest(goal) || heavyWebCoding || gemCodingAsk || (app.settings.codingMode && (!isPureChat(goal) || lastArtifactCode.isNotBlank() || CodingFlow.looksLikeArtifactEdit(goal))))

        // 1.0.32 — 글쓰기 모드: 독후감·에세이·보고서·기사·대본·메일 등 글쓰기 전용 경로 (1.0.42 — 코딩이 함께 켜지면 코딩 우선)
        val writingIntent = attachments.isEmpty() && !scheduleIntent && app.settings.writingMode && !codingRequested && !openOrBg ||
            // 1.0.52 — 글쓰기 버튼을 켜지 않아도 독후감·자기소개서 같은 글은 글쓰기 전용 경로로
            attachments.isEmpty() && !scheduleIntent && !codingRequested && !openOrBg && (autoWriting(goal, gate) || gemWritingAsk)
        val selectedSearch = app.settings.searchMode
        // 1.0.42 — 검색 주 능력: 글쓰기·코딩이 함께 켜지지 않았고 사용자가 직접 켠 검색(빠른/심층)일 때
        val explicitSearch = attachments.isEmpty() && !scheduleIntent && !writingIntent && !codingRequested && !openIntent && !backgroundWeb &&
            gate != IntentGate.Gate.DEVICE &&
            (selectedSearch == Settings.SEARCH_QUICK || selectedSearch == Settings.SEARCH_DEEP) &&
            GemPolicy.allowsWebSearch(gem)

        // 1.0.24 — 깊게 생각하기: 켜져 있고 질문이면 여러 AI 병렬 분석 → 종합 (예약·코딩·최신정보 검색·열기 요청은 제외)
        // 1.0.49 — 자료조사(RESEARCH) 목적이면 깊게 생각하기 대신 웹 검색 + 상세 보고서 파이프라인으로 보낸다
        val deepIntent = attachments.isEmpty() && !scheduleIntent && !writingIntent && !explicitSearch && !codingRequested && !openOrBg &&
            turnPurpose != PromptPurpose.RESEARCH &&
            app.settings.deepThink && !CodingFlow.isCodingRequest(goal) && !WebAnswer.needsSearch(goal) && DeepThink.isQuestion(goal)

        // 1.0.22/1.0.36 — 채팅 안 코딩 능력: 코딩 모드 토글(기존 아티팩트 수정 포함) 또는 자연어 코딩 요청 자동 감지
        val coding = codingRequested
        if (coding) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "1. 아키텍처 설계 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, coding = true, codingSteps = CodingFlow.productionSteps(),
                stageMood = Mood.THINKING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runCoding(goal, conversation) }
            return
        }

        // 1.0.32 — 글쓰기 모드: 독후감·에세이·보고서·기사·대본·메일 등 글쓰기 전용 경로
        if (writingIntent) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "글을 쓰는 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, stageMood = Mood.WORKING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runWriting(goal, conversation) }
            return
        }

        // 1.0.75 — 리서치·조사 특화 에이전트(Gem): 검색 키워드가 없어도 심층 웹검색 우선 파이프라인으로 보낸다
        if (gemResearchAsk) {
            lastWasTask = true
            val now = System.currentTimeMillis()
            _state.value = AgentState(
                running = true, goal = goal, status = "심층 리서치 준비 중…",
                startedAt = now, chatting = true, requestSummary = goal.take(120), research = true,
                stageMood = Mood.SCRUTINIZING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runWebAnswer(goal, conversation, deep = true) }
            return
        }

        // 1.0.32 — 사용자가 `+` 시트에서 `검색`이나 `심층리서치`를 직접 켰을 때: 고른 모드 그대로 실행
        if (explicitSearch) {
            val deep = selectedSearch == Settings.SEARCH_DEEP
            lastWasTask = true
            val now = System.currentTimeMillis()
            _state.value = AgentState(
                running = true, goal = goal,
                status = if (deep) "심층 리서치 준비 중…" else "웹에서 검색하는 중…",
                startedAt = now, chatting = true, requestSummary = goal.take(120), research = true,
                stageMood = Mood.SCRUTINIZING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runWebAnswer(goal, conversation, deep) }
            return
        }

        // 1.0.24 — 깊게 생각하기: 서로 다른 AI 5개 이상이 병렬로 분석하고 하나로 종합한다
        if (deepIntent) {
            lastWasTask = true
            val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = goal, status = "깊게 생각하기 준비 중…",
                startedAt = System.currentTimeMillis(), requestSummary = summary,
                chatting = true, deepThink = true, deepSteps = emptyList(),
                stageMood = Mood.THINKING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runDeepThink(goal, conversation) }
            return
        }

        // 1.0.22 — 실시간 웹 검색이 필요한 질문은 곧바로 검색 → 출처 번호 답변 → 출처 카드
        // 1.0.25 — 활성 에이전트의 웹 검색 권한이 꺼져 있으면 검색하지 않고 일반 경로로 보낸다 (execute 에서도 search_web 차단)
        // 1.0.32 — 자동 감지는 기본 "search"(빠른 검색), 명확한 심층 조사("비교 분석"·"보고서"·"자세히 조사")일 때 "deep"
        // 1.0.36 — 열기·조작 요청(openIntent)은 검색으로 새지 않는다
        if (attachments.isEmpty() && !scheduleIntent && !openOrBg && gate != IntentGate.Gate.DEVICE && GemPolicy.allowsWebSearch(gem) && (WebAnswer.needsSearch(goal) || researchTurn)) {
            // 1.0.49 — 자료조사로 판별되면 웹 검색 + 조사 특화 모델(TaskDomain.RESEARCH) + 4단 상세 보고서 형식
            val deep = WebAnswer.autoMode(goal) == Settings.SEARCH_DEEP || researchTurn
            lastWasTask = true
            val now = System.currentTimeMillis()
            _state.value = AgentState(
                running = true, goal = goal,
                status = if (deep) "심층 리서치 준비 중…" else "웹에서 검색하는 중…",
                startedAt = now, chatting = true, requestSummary = goal.take(120), research = true, stageMood = Mood.SCRUTINIZING,
            )
            launchTaskQuickAck(goal)
            job = launchProcessing { runWebAnswer(goal, conversation, deep) }
            return
        }

        // 순수 대화(인사·잡담·일반 지식)는 화면 읽기·스크린샷·에이전트 프롬프트를 전혀 타지 않고 바로 대화 경로로
        // 사진·파일 첨부가 있으면 화면 조작이 아닌 대화(분석) 경로로 보낸다 (예약·열기 요청은 항상 에이전트 도구로)
        val follows = lastWasDevice && looksLikeContinuation(goal)
        val pure = !scheduleIntent && !openOrBg && (gate == IntentGate.Gate.CHAT || isPureChat(goal) || Prompt.isGraphRequest(goal) || attachments.isNotEmpty()) && !follows
        lastWasTask = !pure
        // 1.0.52 — 규칙으로 확실하지 않으면 가장 빠른 AI 가 한 글자로 분류한 뒤 알맞은 경로로 보낸다
        if (!pure && !scheduleIntent && !openOrBg && !follows && gate == IntentGate.Gate.UNSURE) {
            lastWasDevice = false
            _state.value = AgentState(running = true, goal = goal, status = "요청을 파악하는 중…", startedAt = System.currentTimeMillis(), chatting = true, stageMood = Mood.THINKING, requestSummary = goal.take(120))
            job = launchProcessing { runUnsure(goal, conversation) }
            return
        }
        lastWasDevice = !pure
        if (pure) {
            _state.value = AgentState(running = true, goal = goal, status = "생각 중…", startedAt = System.currentTimeMillis(), chatting = true, stageMood = Mood.THINKING)
            // 1.0.124 — 일반 대화는 "NOX 빠른 확인"을 따로 쏘지 않고 빠른 AI 답변 1번으로 끝낸다 (이중 답변 근본 수리)
            job = launchProcessing { runChat(goal, conversation, attachments) }
            return
        }
        val maxSteps = app.settings.maxSteps
        val summary = goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
        _state.value = AgentState(
            running = true, goal = goal, maxSteps = maxSteps, status = "명령을 분석하는 중",
            startedAt = System.currentTimeMillis(), requestSummary = summary, stageMood = Mood.THINKING,
            screenControl = true,
        )
        launchTaskQuickAck(goal)
        job = launchProcessing { runDevice(goal, conversation, maxSteps, backgroundWeb) }
    }

    /**
     * 1.0.80 — FAST AI 라우터 실행: 직전 2~4턴 맥락과 함께 의도를 직접 판단한다.
     *  - CHAT 이면 절대 코딩/검색으로 새지 않고 대화로 답한다.
     *  - REMOTE·DEVICE 면 바로 원격/기기 실행으로 보낸다.
     *  - 판단 과정은 [think] 로 사고 과정 카드에 실시간 누적된다.
     */
    private suspend fun runAiRoute(goal: String, conversation: String) {
        val recent = priorConversationTurns().takeLast(FastDispatcher.CONTEXT_TURNS)
        // 1.0.115 — 통합 1단계 빠른 AI: FAST 모델 **1회 호출**로 route + topic_shifted + quick_ack(글자수 제한 없음)을 한 번에 받는다.
        val raw = kotlinx.coroutines.withTimeoutOrNull(FastDispatcher.TIMEOUT_MS) {
            runCatching {
                app.router.complete(hedgeAfterMs = 300L, attemptTimeoutMs = FastDispatcher.TIMEOUT_MS, domain = TaskDomain.FAST, intent = IntentKind.SMALL_TALK) {
                    LlmRequest(
                        system = FastDispatcher.systemPrompt(app.settings.agentNameOr(), app.settings.personalityInstruction()),
                        user = FastDispatcher.userPrompt(goal, recent),
                        temperature = 0.1, maxTokens = FastDispatcher.MAX_TOKENS, json = true, fast = true,
                    )
                }.text
            }.getOrElse { if (it is CancellationException) throw it; null }
        }
        val parsed = FastDispatcher.parse(raw)
        // 1.0.81 — 현재 화면·문서 맥락 요청("67페이지로 이동" · "지금 파일 열려있는데")은 라우터 응답과 무관하게 기기 조작(DEVICE)
        val fileOrg = FileOrganizeIntent.isRequest(goal)
        // 1.0.100 — 직전 미완료 기기·파일 작업이 남아 있으면 짧은 계속·확인 발화("계속"·"어"·"진행해")를 이어 간다
        val pendingWork = DeviceHandoff.hasPendingDeviceWork(priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW))
        val recentFileWorkAi = pendingWork || DeviceHandoff.hasRecentFileWork(priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW))
        // 1.0.124 — 직전 4~6턴 맥락의 AI 행동 제안 + 명시적 승인어("ㅇ"·"응"·"해줘"·"고"…)는 CHAT 이 아니라 무조건 EXECUTE(DEVICE)로 연결한다
        val approvalDecision = FastDispatcher.approvalDecision(goal, recent)
        val approvalExecGoal = FastDispatcher.approvalGoal(goal, recent)
        // 통합 FAST 응답을 못 받았을 때(오프라인·타임아웃·깨진 JSON)만 정규식 폴백으로 내린다
        val baseDecision = approvalDecision ?: parsed ?: FastDispatcher.fallback(
            goal, pendingWork, recentFileWorkAi, app.settings.writingMode, app.settings.searchMode, app.settings.deepThink,
        )
        val decision = FastDispatcher.guardrails(baseDecision, goal, pendingWork, recentFileWorkAi)
        // 1.0.115 — 화제 전환: 새 화제라면 본 AI 에게 넘기는 이전 대화 문맥을 과감히 비우고 새 화제에만 집중시킨다
        topicShiftedTurn = decision.topicShifted
        val ctx = FastDispatcher.contextFor(conversation, decision)
        // 1.0.96 — 외부 파일 조회·다운로드·깃허브/백그라운드 요청은 파일 생성·대화로 새지 않고 도구 루프로 보낸다
        val bgTools = GitHubPolicy.isGitHubWork(goal) || BackgroundWebPolicy.isBackgroundRequest(goal)
        val route0 = if (fileOrg || IntentGate.isScreenContextRequest(goal)) AiRoute.DEVICE
        else if (decision.route != DispatchRoute.CHAT) FastDispatcher.toAiRoute(decision.route)
        else if (parsed != null) AiRoute.CHAT
        else IntentRouter.fallbackRoute(goal, pendingWork)
        var route = when {
            bgTools && (route0 == AiRoute.FILE || route0 == AiRoute.CHAT) -> AiRoute.DEVICE
            else -> IntentRouter.refineRoute(route0, goal, pendingWork)
        }
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("코딩이면 무조건 넣어")은 라우터가 CHAT·CODING 을 골라도
        //           코드 작성이 아니라 파일 도구(DEVICE)로 바로잡는다
        if (FileOrganizeIntent.isFollowUpMove(goal, recentFileWorkAi)) route = AiRoute.DEVICE
        // 1.0.124 — "NOX 빠른 확인" 은 실제 조작·긴 검색·파일 작업·다단계 실행이 시작될 때만 보낸다.
        //           일반 대화(CHAT)는 빠른 AI 답변 1번으로 끝내 이중 답변을 없앤다
        if (route != AiRoute.CHAT) showDispatchQuickAck(decision, goal)
        think(IntentRouter.thoughtFor(route, goal))
        when (route) {
            AiRoute.CHAT -> {
                lastWasTask = false
                lastWasDevice = false
                set { it.copy(chatting = true, screenControl = false, status = "생각 중…", stageMood = Mood.THINKING) }
                think("실행할 조작이 없는 대화로 판단 → 대화 경로로 답한다")
                runChat(goal, ctx)
            }
            AiRoute.WRITING_BOX -> {
                lastWasTask = true
                lastWasDevice = false
                set { it.copy(chatting = true, screenControl = false, status = "글을 쓰는 중…", stageMood = Mood.WORKING) }
                think("하나의 글쓰기 박스로 보여 줄 글 요청으로 판단 → 글쓰기 경로로 실행한다")
                runWriting(goal, ctx)
            }
            AiRoute.SEARCH -> {
                if (GemPolicy.allowsWebSearch(activeGem())) {
                    think("최신 정보를 웹에서 찾아야 하는 말로 판단 → 웹 검색으로 근거를 모은다")
                    set { it.copy(chatting = false, status = "웹에서 검색하는 중…", research = true, stageMood = Mood.SCRUTINIZING) }
                    runWebAnswer(goal, ctx, deep = WebAnswer.autoMode(goal) == Settings.SEARCH_DEEP)
                } else runChat(goal, ctx)
            }
            AiRoute.DEEP_RESEARCH -> {
                if (GemPolicy.allowsWebSearch(activeGem())) {
                    think("여러 자료를 깊이 조사해야 하는 말로 판단 → 심층 리서치로 근거를 모은다")
                    set { it.copy(chatting = false, status = "심층 리서치 준비 중…", research = true, stageMood = Mood.SCRUTINIZING) }
                    runWebAnswer(goal, ctx, deep = true)
                } else runChat(goal, ctx)
            }
            AiRoute.DEEP_THINK -> {
                lastWasTask = true
                set { it.copy(chatting = true, deepThink = true, deepSteps = emptyList(), status = "깊게 생각하기 준비 중…", stageMood = Mood.THINKING) }
                think("여러 관점으로 깊게 생각해야 하는 질문으로 판단 → 깊게 생각하기로 실행한다")
                runDeepThink(goal, ctx)
            }
            AiRoute.CODING -> {
                fastIntent = IntentKind.CODING
                think("코드를 만들거나 고쳐 달라는 말로 판단 → 코딩 파이프라인으로 실행한다")
                set { it.copy(coding = true, codingSteps = CodingFlow.productionSteps(), chatting = false, status = "1. 아키텍처 설계 중…", stageMood = Mood.THINKING) }
                runCoding(goal, ctx)
            }
            AiRoute.FILE -> {
                // 1.0.81 — 실제 파일(PDF·문서) 생성 의도: 웹 검색·가이드 글로 보내지 않고 파일 생성기로 바로 만든다
                val plan = FileExportIntent.detect(goal)
                if (plan != null) {
                    lastWasTask = true
                    think("PDF·문서 같은 실제 파일을 만들어 달라는 말로 판단 → 파일 생성기로 바로 만든다")
                    set { it.copy(chatting = false, status = "문서를 만드는 중…", stageMood = Mood.WORKING) }
                    runFileExport(goal, plan, ctx)
                } else if (bgTools) {
                    // 1.0.96 — 파일 생성 계획이 없는 외부 파일 조회·다운로드 요청은 파일 경로·잡담으로 보내지 않고 백그라운드 도구 루프로 실행한다
                    lastWasDevice = true
                    think("외부 파일 조회·다운로드 요청 → 백그라운드 도구로 실행한다")
                    set { it.copy(chatting = false, maxSteps = app.settings.maxSteps, screenControl = true, status = "명령을 분석하는 중", stageMood = Mood.THINKING) }
                    runDevice(goal, ctx, app.settings.maxSteps, backgroundWeb = true)
                } else {
                    set { it.copy(chatting = true, status = "생각 중…", stageMood = Mood.THINKING) }
                    runChat(goal, ctx)
                }
            }
            AiRoute.SCHEDULE, AiRoute.OPEN, AiRoute.DEVICE, AiRoute.REMOTE -> {
                val routeR = app.sync.routeRemote(goal)
                when (routeR) {
                    is RemoteRoute.Send -> {
                        lastWasTask = true
                        think("같은 계정의 ${routeR.target.deviceName} 기기를 원격 조작하는 명령으로 판단 → 원격 명령을 보낸다")
                        val now = System.currentTimeMillis()
                        set {
                            it.copy(
                                running = true, chatting = false, status = "원격 명령을 ${routeR.target.deviceName}에 보내는 중",
                                startedAt = now, requestSummary = "원격 · ${routeR.target.deviceName}: ${routeR.prompt}".take(120), stageMood = Mood.WORKING,
                            )
                        }
                        runRemoteSend(routeR.target, routeR.prompt)
                    }
                    is RemoteRoute.Blocked -> {
                        think("원격 기기 명령이지만 같은 계정 연결/인증이 안 돼 있다 → 원격 연결 안내를 보여 준다")
                        val now = System.currentTimeMillis()
                        addChat(ChatItem(Role.SYSTEM, "원격 제어 안내: " + routeR.reason))
                        set {
                            it.copy(
                                running = false, chatting = false, status = "원격 제어 안내", lastStatus = "failed",
                                finishedAt = now, responseMood = Mood.APOLOGETIC, responseMoodAt = now, stageMood = null,
                            )
                        }
                        if (app.settings.voiceFeedback != "off") app.speaker.say(routeR.reason, flush = true)
                    }
                    RemoteRoute.Local -> {
                        lastWasDevice = true
                        think("이 기기(태블릿)를 직접 조작하는 명령으로 판단 → 기기 조작 도구를 실행한다")
                        set { it.copy(chatting = false, maxSteps = app.settings.maxSteps, screenControl = true, status = "명령을 분석하는 중", stageMood = Mood.THINKING) }
                        // 1.0.124 — 승인어로 연결된 실행이면 직전 AI 제안 문장 맥락이 붙은 확정 목표를 그대로 넘긴다
                        val execGoal = approvalExecGoal ?: goal
                        // 1.0.96 — 깃허브/백그라운드 웹 요청은 숨은 웹·GitHub 도구를 쓸 수 있게 backgroundHint 를 켜고 돌린다
                        runDevice(execGoal, ctx, app.settings.maxSteps, backgroundWeb = bgTools || BackgroundWebPolicy.shouldUseBackground(goal))
                    }
                }
            }
        }
    }

    /**
     * 1.0.115 — 통합 FAST 디스패처가 응답 JSON 안에 실어 보낸 quick_ack 을 착수 말풍선으로 띄운다.
     * 별도 FAST 호출 없이 1회 호출로 끝내고, 글자수 제한 없이 TaskQuickAck.sanitize 가 여러 줄을 그대로 보존한다.
     */
    private fun showDispatchQuickAck(decision: DispatchDecision, goal: String) {
        if (!TaskQuickAck.ENABLED) return
        // 1.0.124 — 일반 대화(CHAT)에는 "NOX 빠른 확인"을 절대 따로 쏘지 않는다 (빠른 AI 답변 1번으로 끝)
        if (decision.route == DispatchRoute.CHAT) return
        // 승인어 → EXECUTE(DEVICE) 강제 결정은 조작 AI 가 바로 실행하므로 착수 버블을 겹쳐 띄우지 않는다
        if (decision.source == DispatchDecision.SOURCE_APPROVAL) return
        if (app.voiceCallActive) return
        if (currentSession()?.isLocalOnly == true || currentLocalOnly) return
        if (!TaskQuickAck.shouldAck(goal)) return
        if (decision.source == DispatchDecision.SOURCE_FALLBACK) {
            // 오프라인·타임아웃 비상 폴백일 때만 기존 별도 착수 말풍선 경로를 쓴다
            launchTaskQuickAck(goal)
            return
        }
        // 1.0.118 — TaskQuickAck.sanitize 안에서 DegenerateTextGuard(외계어·프롬프트 누출·반복)를 통과 못 한 quick_ack 은 null → 안전 기본 문구
        val ack = TaskQuickAck.sanitize(decision.quickAck, goal) ?: TaskQuickAck.fallbackAck()
        val msgs = roomMessages()
        val lastUserIdx = msgs.indexOfLast { it.role == Role.USER }
        val answeredSince = lastUserIdx >= 0 && msgs.drop(lastUserIdx + 1).any { it.role == Role.NEXUS && !it.quickAck }
        if (answeredSince) return
        addChat(ChatItem(Role.NEXUS, ack, model = TaskQuickAck.MODEL_LABEL, quickAck = true))
    }

    /** 글쓰기 버튼 없이도 글쓰기 전용 경로로 보낼 요청인가 */
    private fun autoWriting(goal: String, gate: IntentGate.Gate): Boolean =
        gate != IntentGate.Gate.DEVICE && fastIntent == IntentKind.WRITING && !IntentGate.wantsResearch(goal) &&
            Regex("써|쓰|작성|다듬|첨삭|초안|고쳐|만들").containsMatchIn(goal)

    /** 1.0.52 — 태블릿 조작은 한 번에 하나씩. 다른 방이 조작 중이면 끝날 때까지 기다린다 */
    private suspend fun runDevice(goal: String, conversation: String, maxSteps: Int, backgroundWeb: Boolean = false) {
        // 1.0.85 — 네이티브 앱 화면을 띄워야 조작할 수 있는 작업은 갑자기 화면을 덮어쓰지 않고 먼저 확인한다.
        //          (사용자가 "지금 열어"·"독스 열어서 해" 라고 명시했거나 승인한 경우는 바로 실행)
        val nativeScreen = !backgroundWeb && WorkPolicy.requiresNativeScreen(goal)
        if (screenSwitchApprovedGoal != goal && WorkPolicy.needsScreenSwitchConfirm(goal, nativeAppTask = nativeScreen, viewingOtherApp = !NexusApp.isAppInForeground)) {
            askScreenSwitchConfirm(goal)
            return
        }
        screenSwitchApprovedGoal = null
        // 1.0.53 — 화면 조작·도구 실행은 복잡한 작업 → 사고과정 카드 표시 대상
        set { it.copy(screenControl = true) }
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "화면 조작")) }
        if (screenLock.isLocked) set { it.copy(status = "다른 대화방의 화면 작업이 끝나길 기다리는 중…") }
        screenLock.withLock {
            // 1.0.120 — 화면 조작 작업 동안 화면 꺼짐 방지 + (설정 시) 최저 밝기·더 어둡게.
            //           작업 종료·정지·예외·취소 어느 경로로 빠져나가도 finally 에서 반드시 해제해 화면·배터리를 원복한다.
            val lease = TaskScreenGuard.acquire(
                app,
                keepScreenOn = app.settings.keepScreenOnDuringTask,
                dimScreen = app.settings.dimScreenDuringTask,
                backgroundWeb = backgroundWeb,
            )
            try {
                run(goal, conversation, maxSteps, backgroundHint = backgroundWeb)
            } finally {
                lease.release()
            }
        }
    }

    /** 1.0.85 — 네이티브 앱 화면 전환 전 사용자 확인: 채팅으로 한마디 묻고 목표를 기억한다 */
    private fun askScreenSwitchConfirm(goal: String) {
        pendingScreenSwitchGoal = goal
        val now = System.currentTimeMillis()
        val q = WorkPolicy.CONFIRM_SCREEN_SWITCH
        addChat(ChatItem(Role.NEXUS, q, model = "확인"))
        set {
            it.copy(
                running = false, chatting = false, status = "확인 중", lastStatus = "done",
                finishedAt = now, pendingQuestion = q, responseMood = Mood.INTERESTED, responseMoodAt = now, stageMood = null,
            )
        }
        if (app.settings.voiceFeedback != "off") app.speaker.say(q, flush = true)
    }

    /** 1.0.52 — 애매한 요청: 가장 빠른 AI 에게 분류만 시키고(최대 1.2초) 전문 경로로 넘긴다. 못 받으면 규칙으로 정한다 */
    private suspend fun runUnsure(goal: String, conversation: String) {
        // 1.0.111 — 1단계 빠른 AI 분류가 끝나기를 기다리는 동안에도 짧은 착수 버블을 먼저 띄운다
        launchTaskQuickAck(goal)
        // 1.0.58 — "그거 해줘"·"계속" 같은 후속 말이 엉뚱하게 분류되지 않도록 직전 2턴을 함께 넘긴다
        val recent = priorConversationTurns().takeLast(IntentGate.CLASSIFIER_CONTEXT_TURNS)
        val letter = kotlinx.coroutines.withTimeoutOrNull(IntentGate.CLASSIFY_LIMIT_MS) {
            runCatching {
                app.router.complete(hedgeAfterMs = 350L, attemptTimeoutMs = 1_500L, domain = TaskDomain.FAST, intent = IntentKind.SMALL_TALK) {
                    LlmRequest(system = IntentGate.classifierSystem(), user = IntentGate.classifierUser(goal, recent), temperature = 0.0, maxTokens = 16, json = false)
                }.text
            }.getOrElse { if (it is CancellationException) throw it; null }
        }?.let { IntentGate.parseLetter(it) }
        val kind = letter ?: if (IntentGate.fallback(goal) == IntentGate.Gate.DEVICE) 'D' else 'T'
        when {
            kind == 'D' -> {
                lastWasDevice = true
                set { it.copy(chatting = false, maxSteps = app.settings.maxSteps, status = "명령을 분석하는 중") }
                runDevice(goal, conversation, app.settings.maxSteps)
            }
            kind == 'S' && GemPolicy.allowsWebSearch(activeGem()) -> runWebAnswer(goal, conversation, deep = false)
            kind == 'C' -> {
                fastIntent = IntentKind.CODING
                set { it.copy(coding = true, codingSteps = CodingFlow.productionSteps()) }
                runCoding(goal, conversation)
            }
            kind == 'W' -> { fastIntent = IntentKind.WRITING; runWriting(goal, conversation) }
            else -> runChat(goal, conversation)
        }
    }

    /** 1.0.42 — 함께 켜진 검색 능력으로 먼저 모은 웹 근거 (다른 능력과 조합할 때) */
    private data class WebBrief(val sources: List<WebSource>, val pages: List<Pair<WebSource, String>>) {
        fun userBlock(): String {
            if (sources.isEmpty()) return ""
            val sb = StringBuilder("\n\n# 웹 검색 근거 (함께 켜진 검색 능력으로 먼저 수집 — 답에 반영하고 [번호]로 인용하라)\n")
            sources.forEach { s ->
                sb.append("[${s.n}] ${s.title} (${s.url})\n")
                if (s.snippet.isNotBlank()) sb.append(" - ${s.snippet.replace(Regex("\\s+"), " ").take(240)}\n")
                val page = pages.firstOrNull { it.first.url == s.url }?.second.orEmpty()
                if (page.isNotBlank()) sb.append("   본문: ${page.replace(Regex("\\s+"), " ").take(1200)}\n")
                sb.append("\n")
            }
            sb.append("위 근거를 우선 반영하고, 근거에 없는 내용은 추정이라고 밝혀라.")
            return sb.toString()
        }
    }

    /**
     * 1.0.42 — 능력 조합용 사전 웹 검색: `검색`/`심층리서치` 가 다른 능력(학습·글쓰기·코딩)과 함께 켜졌을 때
     * 응답 전에 먼저 검색·상위 페이지 읽기로 근거를 확보한다. 실패해도 빈 근거로 본 작업을 계속한다.
     */
    private suspend fun gatherWebBrief(goal: String, deep: Boolean): WebBrief {
        val tavilyKey = app.secure.get(WebTools.KEY_TAVILY)
        val serperKey = app.secure.get(WebTools.KEY_SERPER)
        val serpApiKey = app.secure.get(WebTools.KEY_SERPAPI)
        val braveKey = app.secure.get(WebTools.KEY_BRAVE)
        val naverId = app.secure.get(WebTools.KEY_NAVER_ID)
        val naverSecret = app.secure.get(WebTools.KEY_NAVER_SECRET)
        set { it.copy(status = if (deep) "함께 켜진 심층리서치로 근거를 모으는 중…" else "함께 켜진 검색으로 근거를 찾는 중…", stageMood = Mood.SCRUTINIZING) }
        val bundle = runCatching {
            WebTools.searchSmart(
                app.http, goal, WebAnswer.searchLimit(deep),
                tavilyKey = tavilyKey, braveKey = braveKey, serperKey = serperKey,
                serpApiKey = serpApiKey, naverId = naverId, naverSecret = naverSecret,
            )
        }.getOrNull() ?: return WebBrief(emptyList(), emptyList())
        val sources = bundle.sources.mapIndexed { i, h -> WebSource(i + 1, h.title, h.url, h.snippet) }
        if (sources.isEmpty()) return WebBrief(emptyList(), emptyList())
        set { it.copy(status = "근거 페이지 ${sources.take(WebAnswer.pageCount(deep)).size}개 읽는 중…", stageMood = Mood.SCRUTINIZING) }
        val pages = coroutineScope {
            sources.take(WebAnswer.pageCount(deep)).map { src ->
                async {
                    val t = runCatching {
                        WebTools.fetch(app.http, src.url, WebAnswer.pageExcerptChars(deep), webView = ::webViewFetch)
                    }.getOrElse { "" }
                    src to t
                }
            }.awaitAll()
        }.filter { it.second.isNotBlank() }
        return WebBrief(sources, pages)
    }

    // ─────────── 순수 대화 경로 (경량 1회 호출) ───────────

    /** 1.0.47 — 현재 활성 TTS 엔진이 오디오 태그를 지원할 때만 감정 태그를 허용하는 [tts_script] 지침 */
    private fun ttsScript(): String {
        // 1.0.60 — 음성 읽기가 꺼져 있고 통화 중도 아니면 [tts_script] 대본 지침을 아예 넣지 않는다(생성·노출 원천 차단)
        if (app.settings.voiceFeedback == "off" && !app.voiceCallActive) return ""
        return Prompt.ttsScriptInstruction(
            Prompt.audioTagsSupportedBy(app.settings.ttsEngine, app.settings.elevenModelId, app.settings.fishModel)
        )
    }

    /** 1.0.49 — 스트리밍 결과 (음성은 응답 완료 후 최종 확정 텍스트를 통째로 1회만 읽는다) */
    private class StreamedReply(
        val reply: RouterReply, val raw: String,
        /** 1.0.53 — 스트리밍으로 화면에 실제 조각이 나갔는지 */ val streamed: Boolean = false,
    ) {
        /** 1.0.119 [P1-3] — finishReason=LENGTH 등으로 답이 잘렸는지 상위 호출부에 전달 */
        val truncated: Boolean get() = reply.truncated
    }

    /**
     * 1.0.49 — 실시간 SSE 스트리밍 (화면 표시 전용).
     *  - 조각이 도착하는 즉시 [AgentState.streamText] 를 갱신해 화면에 1500타 수준으로 타이핑된다.
     *  - **스트리밍 중에는 TTS 를 호출하지 않는다.** 50자·250자마다 잘게 끊어 읽으며 토큰·크레딧을 낭비하고
     *    중간 내용이 사라지던 구조를 없앴다. 응답이 완성되면 finishChat 이 최종 ttsScript 전체를
     *    `speaker.say()` 로 **단 1회** 넘겨 내용 누락 없이 소리와 타이핑을 1:1 로 맞춘다.
     */
    private suspend fun streamReply(
        intent: IntentKind?,
        domain: TaskDomain,
        prefer: String?,
        attemptTimeoutMs: Long,
        requireVision: Boolean,
        onPick: (String) -> Unit,
        onSwitch: (String) -> Unit,
        /** 1.0.52 — 긴 글·보고서: 출력 한도에 걸려 잘리면 이어 쓰게 해서 끝까지 받는다 */
        long: Boolean = false,
        /** 1.0.53 — streamText 스트리밍으로 이미 화면에 나간 스트림을 발화 쪽이 받아가는 선택 콜백 (통화 중 초저지연 TTS) */
        onDeltaVoice: ((String) -> Unit)? = null,
        /** 1.0.80 — 스트리밍 원문 조각 콜백 (인라인 명령 태그({({({...})})}) 가 완성되는 즉시 실행) */
        onRawDelta: ((String) -> Unit)? = null,
        build: suspend (ChainItem) -> LlmRequest,
    ): StreamedReply {
        val raw = StringBuilder()
        try {
            if (long) {
                val whole = app.router.streamLong(
                    requireVision = requireVision, prefer = prefer, domain = domain, intent = intent,
                    timing = com.nexus.agent.ai.StreamRaceTiming(hedgeMs = 8_000L, nextHedgeMs = 6_000L, maxParallel = 2, firstTokenTimeoutMs = attemptTimeoutMs, totalMs = 300_000L),
                    maxParts = 3, onPick = onPick, onSwitch = onSwitch,
                    onText = { t ->
                        set { it.copy(streamText = BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(t))), streamModel = it.streamModel.ifBlank { it.activeModel }) }
                        onRawDelta?.invoke(t)
                    },
                    build = build,
                )
                return StreamedReply(whole, whole.text, whole.text.isNotBlank())
            }
            val reply = app.router.stream(
                requireVision = requireVision, prefer = prefer, attemptTimeoutMs = attemptTimeoutMs,
                domain = domain, intent = intent, onPick = onPick, onSwitch = onSwitch,
                onRestart = {
                    raw.setLength(0)
                    set { it.copy(streamText = "", streamVoice = false, streamSpeechAt = 0L) }
                },
                onDelta = { delta ->
                    raw.append(delta)
                    // 1.0.80 — 인라인 명령 태그는 화면 스트리밍에서도 지운다 (1.0.100 — [[RUN_DEVICE: …]] 위임 태그도 스트리밍 중에는 지운다)
                    set { it.copy(streamText = BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(raw.toString()))), streamModel = it.streamModel.ifBlank { it.activeModel }) }
                    // 1.0.73 — 통화 중에는 첫 문장이 완성되는 즉시 백그라운드 TTS 프리패치를 시작한다 (말에서 TTS 호출 없음)
                    onDeltaVoice?.invoke(raw.toString())
                    // 1.0.80 — 완성된 인라인 명령 태그가 나타나는 즉시 기기 조작을 실행한다
                    onRawDelta?.invoke(raw.toString())
                },
                build = build,
            )
            return StreamedReply(reply, raw.toString(), raw.isNotEmpty())
        } finally {
            set { it.copy(streamText = "", streamVoice = false, streamSpeechAt = 0L, streamModel = "") }
        }
    }


    /** 1.0.76 — 질문에 맞는 스킬 1~3개를 자동 라우팅해 실행 지침·루브릭을 시스템 프롬프트에 붙인다 */
    private fun skillNote(goal: String): String {
        val p = runCatching { SkillRouter.promptFor(goal) }.getOrDefault("")
        return if (p.isBlank()) "" else "\n\n" + p
    }

    /** 짧은 대화용 시스템 프롬프트 — 거대한 에이전트 프롬프트를 쓰지 않는다. NEXUS 정체성을 분명히 하고, 성격·말투와 활성 에이전트(Gem)의 역할·지침·참고 자료를 반영한다. */
    private fun chatSystem(voiceCall: Boolean = false, userText: String = "", allowGlobalMemory: Boolean = true): String {
        val name = app.settings.agentNameOr()
        val gem = activeGem()
        val voice = if (voiceCall) "\n\n" + Prompt.voiceCallInstruction() else ""
        val access = if (gem != null && !gem.permissions.deviceControl) {
            " 이 에이전트는 화면 조작 권한이 꺼져 있어 화면·기기를 직접 조작할 수 없다. 화면 조작이 필요한 요청은 권한이 꺼져 있다고 알려 준다."
        } else {
            " 접근성 서비스로 화면을 읽고 앱·기기를 직접 조작할 수 있다. 절대 'AI라서 화면을 조작할 수 없다'고 답하지 마라. " + Prompt.EXECUTION_AGENT_LINE
        }
        val base = "너는 사용자의 Galaxy Tab S10+ 위에서 동작하는 $name AI 에이전트다. 너의 이름은 '$name'이며, 스스로를 소개하거나 이름을 말할 때는 반드시 '$name'이라고 해야 한다.$access 자연스럽고 간결하게 한국어로 답한다.\n\n" +
            Prompt.currentTimeBlock() + "\n\n" +
            Prompt.chatMoodInstruction() + voice + "\n\n" + ttsScript() + "\n\n" + Prompt.chatArtifactInstruction() + "\n\n" + Prompt.deepResearchInstruction() + "\n\n" + Prompt.multiBubbleInstruction() + "\n\n" + Prompt.reactInstruction() + "\n\n" + Prompt.RICH_FORMAT_GUIDE +
            "\n\n" + Prompt.purposeGuide(turnPurpose) + "\n\n" + Prompt.CONTEXT_CONTINUATION_GUIDE + "\n\n" + Prompt.NO_FAKE_ACTION_GUIDE + "\n\n" + Prompt.inlineCommandInstruction() +
            "\n\n" + DeviceHandoff.systemGuide() +
            (if (voiceCall) "\n\n" + Prompt.voiceTracksInstruction() else "")
        val plugins = PluginRouter.promptSection(GemPolicy.filterPlugins(gem, enabledPlugins()))
        val withPlugins = if (plugins.isBlank()) base else base + "\n\n" + plugins
        // 1.0.36 — 에이전트 역할·지침·참고 자료는 시스템 프롬프트 최우선 상단에 배치한다
        val withGem = if (gem == null) withPlugins else GemContext.promptBlock(gem) + GemSpecialty.guide(gem) + "\n\n" + withPlugins
        // 1.0.37 — 암호화 금고 자리표시자 안내(실제 비밀번호는 넣지 않는다)
        val vaultSec = app.vault.promptSection()
        val withVault = if (vaultSec.isBlank()) withGem else withGem + "\n\n" + vaultSec
        // 1.0.57 — 기억 범위(memoryScope)에 따른 사용자 기억 주입 (OFF 면 빈 문자열)
        // 1.0.107 — 채팅방 격리 게이트(이번 사용자 발화가 명시적으로 요청할 때만) 통과분만 주입
        val withMemory = withVault + memorySuffix(userText, allowGlobalMemory)
        val proj = projectSuffix()
        val withProject = if (proj.isBlank()) withMemory else withMemory + proj
        // 1.0.129 — 시간 계산·일정 질문에는 계산 규칙을, 정정 발화에는 새로 계산 지침을 붙인다
        val planningNote = if (FastIntentRouter.isTimePlanningQuestion(userText)) "\n\n" + Prompt.PLANNING_TIME_GUIDE else ""
        val baseOut = withProject + planningNote + Prompt.correctionNote(userText)
        val personality = app.settings.personalityInstruction().trim()
        if (personality.isEmpty()) return baseOut
        return baseOut + "\n\n# 말투·성격\n" + personality + "\n" + Prompt.TONE_LOCK_GUIDE +
            "\n- 위 말투·성격은 답변 말투에만 적용하고, $name 정체성과 권한 규칙은 그대로 지킨다."
    }

    /** 1.0.43 — 특수 능력이 모두 꺼져 있고 60자 이내의 짧은 일상 대화·단답형인지 (초고속 패스트트랙 후보) */
    private fun isQuickCandidate(goal: String, attachments: List<ChatAttachment>): Boolean {
        if (attachments.isNotEmpty()) return false
        // 1.0.75 — 활성 에이전트(Gem)가 있으면 경량 패스트트랙으로 빠지지 않는다 (지침·참고자료·권한·특화가 항상 최우선 적용)
        if (activeGem() != null) return false
        val s = app.settings
        val extra = s.codingMode || s.writingMode || s.learningMode || s.deepThink ||
            s.searchMode != Settings.SEARCH_OFF || s.imageMode || s.videoMode
        // 1.0.58 — 이전 대화가 1왕복 이상 이어진 후속 질문이거나 직전 AI 답변이 150자 이상이면
        //          경량 프롬프트(quickChat)로 내리지 않고 문맥을 유지한 일반 대화로 답한다
        val prior = priorConversationTurns()
        val lastReply = prior.lastOrNull { it.first != "사용자" }?.second.orEmpty()
        return Prompt.isQuickChat(goal, extraAbilities = extra, priorTurnCount = prior.size, lastAssistantReply = lastReply)
    }

    /**
     * 1.0.43 — 간단한 일상 대화 초고속 패스트트랙용 초경량 시스템 프롬프트.
     * 무거운 RICH_FORMAT_GUIDE·플러그인·금고·프로젝트 블록 없이 정체성·표정·리액션·말투만 넣는다.
     */
    /** 1.0.52 — 작은 로컬 모델용 짧은 지침. 온라인용 긴 지침을 넣으면 그것만으로 입력 한도가 찬다 */
    private fun localChatSystem(userText: String = "", allowGlobalMemory: Boolean = true): String {
        // 1.0.93 — 시간대 앵무새·빈 약속 반복 수리: 시각은 참고용으로만 두고, 매 턴 시간대 잡담을 금지한다.
        //          메모리 블록도 600자로 줄여 실제 대화 맥락(user)에 입력 토큰을 더 남긴다.
        val gem = activeGem()?.let { "\n" + gemBlock().trim().take(400) }.orEmpty()
        val personality = app.settings.personalityInstruction().trim().take(240).let { if (it.isEmpty()) "" else "\n말투: $it\n" + Prompt.TONE_LOCK_GUIDE }
        val mem = memoryBlock(userText, allowGlobalMemory).take(600).let { if (it.isEmpty()) "" else "\n" + it }
        return "너의 이름은 ${app.settings.agentNameOr()}이다. 한국어로 자연스럽고 간결하게 답한다. 답 앞에 이름을 붙이지 않는다. " +
            "앞 대화의 맥락을 이어서 답한다. " +
            "현재 시각: ${Prompt.currentTimeLine()} (참고용 — 사용자가 시간을 물을 때만 짧게 언급하고, 시간대 인사·잡담을 반복하지 마라.) " +
            "이 한 번의 답변 안에서 바로 실행·출력하라. '준비 중', '바로 낼게', '곧 해줄게', '기다려'처럼 예고만 하고 본론을 미루지 마라. " +
            "사용자가 문제 출제·요약·설명·작성을 요구하면(예: 'ㅇ', '빨리 내라고', '내줘'), 미루지 말고 지금 이 답변에서 바로 문제/내용을 작성해 출력하라. " +
            "직전 답변과 같은 문구(예: 시간대 인사, 준비 중)를 반복하지 마라. " +
            "이미 끝났다·보고 왔다고 한 일은 완료된 과거로만 다루고 아직 하는 중처럼 되묻지 않는다. [이전 대화 흐름] 같은 내부 라벨은 말하지 않는다. " +
            // 1.0.107 — 로컬 소형 모델 환각·빈 실행 약속 차단 강화
            "이전 대화에 없는 앱·게임·주제를 임의로 지어내거나 기억에서 꺼내지 마라. 바로 앞 AI 발화(질문)에는 그 질문에만 짧게 답하라. " +
            "실행·열기·정리를 '지금 바로 실행해 드리겠습니다'처럼 말로만 약속하지 마라. 도구 없이 할 수 없으면 솔직히 말한다. " +
            // 1.0.115 — 피클식 자연 버블 분할: 서로 다른 말·리액션만 <bubble> 로 나누고, 이어지는 긴 설명은 쪼개지 말고 통째로 길게 유지
            "친구처럼 자연스럽게 답하되, 서로 다른 말·리액션만 <bubble>...</bubble> 로 나누고 이어지는 긴 설명은 쪼개지 말고 한 버블에 통째로 길게 쓴다. 장황한 서론·호출센터 말투·벽돌 문단은 금지. 길게 설명할 내용은 억지로 줄이지 마라. " +
            "인터넷 없이 기기 안에서 동작하므로 최신 소식이나 확실하지 않은 사실은 모른다고 말한다." + personality + mem + gem + Prompt.correctionNote(userText)
    }

    private fun quickChatSystem(userText: String = "", allowGlobalMemory: Boolean = true): String {
        val name = app.settings.agentNameOr()
        val base = "너는 사용자의 Galaxy Tab S10+ 위에서 동작하는 $name AI 에이전트다. 너의 이름은 '$name'이며, 짧고 빠르게 한국어로 답한다.\n\n" +
            Prompt.currentTimeBlock() + "\n\n" +
            Prompt.chatMoodInstruction() + "\n\n" + Prompt.reactInstruction() + "\n\n" + ttsScript() + "\n\n" + Prompt.FAST_CHAT_GUIDE + "\n\n" + Prompt.CONTEXT_CONTINUATION_GUIDE + "\n\n" + Prompt.NO_FAKE_ACTION_GUIDE + "\n\n" + Prompt.inlineCommandInstruction() +
            "\n\n" + DeviceHandoff.systemGuide()
        val personality = app.settings.personalityInstruction().trim()
        // 1.0.75 — 빠른 대화 경로라도 에이전트 지침·참고자료는 반드시 최우선으로 붙인다 + 피클식 말풍선 지침
        val gemBlockNow = gemBlock()
        // 1.0.129 — 시간 계산 질문·정정 발화 지침 + 말투 고정
        val planningNote = if (FastIntentRouter.isTimePlanningQuestion(userText)) "\n\n" + Prompt.PLANNING_TIME_GUIDE else ""
        val toneBlock = if (personality.isEmpty()) "" else "\n\n# 말투·성격\n" + personality + "\n" + Prompt.TONE_LOCK_GUIDE
        return base + "\n\n" + Prompt.multiBubbleInstruction() + memorySuffix(userText, allowGlobalMemory) + gemBlockNow + planningNote + Prompt.correctionNote(userText) + toneBlock
    }

    /**
     * 1.0.73 — 통화 중 초고속 패스트트랙 판별 (순수 로직 · 0ms).
     * 통화 중에는 이미지가 없고, 그래프·웹 검색·기기 조작·코딩·열기·예약·자료조사가 아닌 일반 대화면
     * 이전 대화가 이어졌거나 문장이 길어도 FAST 모델 + 경량 프롬프트로 즉답한다.
     * 화면 조작·웹 검색·플러그인 도구 실행이 실제로 필요한 요청은 기존 라우팅을 그대로 탄다.
     */
    private fun voiceFastCandidate(goal: String, hasImages: Boolean): Boolean {
        if (hasImages) return false
        // 1.0.75 — 활성 에이전트가 있으면 통화라도 경량 패스트트랙 대신 에이전트 지침·권한을 적용한다
        if (activeGem() != null) return false
        val s = app.settings
        // 이미지·동영상·학습 능력을 사용자가 직접 켜 둔 경우는 그 능력 경로를 그대로 존중한다
        if (s.imageMode || s.videoMode || s.learningMode) return false
        if (Prompt.isGraphRequest(goal)) return false
        if (WebAnswer.needsSearch(goal)) return false
        if (IntentGate.wantsResearch(goal)) return false
        val gate = IntentGate.decide(goal)
        if (gate == IntentGate.Gate.DEVICE) return false
        if (CodingFlow.isCodingRequest(goal)) return false
        if (ScheduleTools.isScheduleRequest(goal)) return false
        if (Prompt.isOpenRequest(goal)) return false
        if (autoWriting(goal, gate)) return false
        if (BackgroundWebPolicy.shouldUseBackground(goal)) return false
        return true
    }

    /**
     * 1.0.73 — 통화 중 초고속 패스트트랙용 경량 시스템 프롬프트.
     * 통화 지침(실제 사람 같은 구어체 추임새·1~3문장)을 넣되, `[tts_script]` 대본 블록은 요청하지 않는다 —
     * 스트리밍으로 도착하는 본문을 그대로 말로 읽어(첫 문장이 완성되는 즉시 TTS 시작) 지연과 토큰을 함께 줄인다.
     */
    private fun voiceQuickChatSystem(userText: String = "", allowGlobalMemory: Boolean = true): String {
        val name = app.settings.agentNameOr()
        val base = "너는 사용자의 Galaxy Tab S10+ 위에서 동작하는 $name AI 에이전트다. 너의 이름은 '$name'이며, 지금은 실시간 음성 통화 중이라 짧고 빠르게 한국어 구어체로 답한다.\n\n" +
            Prompt.currentTimeBlock() + "\n\n" +
            Prompt.chatMoodInstruction() + "\n\n" + Prompt.voiceCallInstruction() + "\n\n" + Prompt.reactInstruction() + "\n\n" + Prompt.FAST_CHAT_GUIDE + "\n\n" + Prompt.CONTEXT_CONTINUATION_GUIDE + "\n\n" + Prompt.NO_FAKE_ACTION_GUIDE + "\n\n" + Prompt.inlineCommandInstruction() + "\n\n" + Prompt.voiceTracksInstruction() + "\n\n" + DeviceHandoff.systemGuide()
        val personality = app.settings.personalityInstruction().trim()
        val planningNote = if (FastIntentRouter.isTimePlanningQuestion(userText)) "\n\n" + Prompt.PLANNING_TIME_GUIDE else ""
        return base + memorySuffix(userText, allowGlobalMemory) + planningNote + Prompt.correctionNote(userText) + if (personality.isEmpty()) "" else "\n\n# 말투·성격\n" + personality + "\n" + Prompt.TONE_LOCK_GUIDE
    }

    /**
     * 1.0.80 — 말하는 AI 트랙(통화 전담): 작업처리 AI 가 돌고 있어도 통화가 멈추지 않도록
     * AgentState·_chat·작업 job 을 건드리지 않고 FAST 모델로 1~3문장 구어체 답을 만든다.
     * 통화 트랙에서 주고받은 말은 [voiceTrackTurns] 에 따로 쌓아 다음 턴이 이어받는다.
     */
    suspend fun quickVoiceChat(command: String, onDelta: ((String) -> Unit)? = null): String {
        val goal = command.trim()
        if (goal.isEmpty()) return ""
        val prior = (voiceTrackTurns.toList() + priorConversationTurns()).takeLast(VOICE_FAST_HISTORY_TURNS)
        val historyTurns = ConversationMemory.toHistoryTurns(prior)
        val executed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        // 1.0.107 — 통화 트랙도 매 턴 단일 네트워크 판정
        val offline = !app.router.refreshOnline()
        val raw = StringBuilder()
        val reply = runCatching {
            withTimeout(45_000L) {
                if (!offline) app.router.prewarm()
                val params = Prompt.ModeTuning.forMode("general")
                val req: suspend (ChainItem) -> LlmRequest = { item ->
                    LlmRequest(
                        system = voiceQuickChatSystem(command),
                        user = buildChatUser(goal, "", emptyList(), "", historyTurns),
                        historyTurns = historyTurns,
                        temperature = params.temperature,
                        maxTokens = VOICE_FAST_MAX_TOKENS,
                        json = false,
                    )
                }
                if (offline) {
                    app.router.complete(domain = TaskDomain.FAST, attemptTimeoutMs = 30_000L, localOnly = true, build = req).text
                } else {
                    app.router.stream(
                        domain = TaskDomain.FAST, intent = IntentKind.SMALL_TALK, attemptTimeoutMs = 25_000L,
                        timing = com.nexus.agent.ai.StreamRaceTiming(hedgeMs = VOICE_FAST_HEDGE_MS, nextHedgeMs = VOICE_FAST_HEDGE_MS, maxParallel = 2, firstTokenTimeoutMs = 25_000L, totalMs = 45_000L),
                        onPick = {}, onSwitch = {},
                        onDelta = { delta ->
                            raw.append(delta)
                            onDelta?.invoke(raw.toString())
                            launchInlineCommands(raw.toString(), executed)
                        },
                        build = req,
                    ).text.ifBlank { raw.toString() }
                }
            }
        }.getOrElse { if (it is CancellationException) throw it; "" }
        launchInlineCommands(reply, executed)
        val (clean, _) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply))
        val answer = InlineCommandParser.stripTags(clean)
        if (answer.isNotBlank()) {
            voiceTrackTurns.addLast("사용자" to goal)
            voiceTrackTurns.addLast(app.settings.agentNameOr() to answer)
            while (voiceTrackTurns.size > VOICE_FAST_HISTORY_TURNS * 2) voiceTrackTurns.removeFirst()
        }
        return answer
    }

    private val voiceTrackTurns = java.util.concurrent.ConcurrentLinkedDeque<Pair<String, String>>()

    private fun buildChatUser(
        goal: String, conversationContext: String, attachments: List<ChatAttachment> = emptyList(),
        pluginData: String = "", historyTurns: List<Pair<String, String>> = emptyList(),
    ): String {
        val sb = StringBuilder()
        // 1.0.61 — 일반·로컬·빠른 대화 모두 현재 날짜·요일·시각을 항상 받는다
        sb.append(Prompt.currentTimeBlock()).append("\n\n")
        if (recentActions.isNotBlank()) {
            sb.append("# 직전 작업 기록\n").append(recentActions).append("\n\n")
        }
        if (conversationContext.isNotBlank()) {
            // 1.0.58 — historyTurns(실제 user/assistant 멀티턴 messages)로 최근 대화를 직접 넘기는 호출에서는
            //          [최근 대화] 를 텍스트로 중복 덤프하지 않고, 키워드로 찾은 옛날 대화 원문(+답장 인용)만 넣는다.
            //          텍스트 문맥만 넘기는 호출에서는 확장된 RAW_CONTEXT_MAX_CHARS(12,000자)까지 그대로 담는다.
            val ctx = if (historyTurns.isNotEmpty()) ConversationMemory.relatedOnlyContext(conversationContext)
                else conversationContext.trim().take(ConversationMemory.RAW_CONTEXT_MAX_CHARS)
            if (ctx.isNotBlank()) sb.append("# 이전 대화\n").append(ctx).append("\n\n")
        }
        if (pluginData.isNotBlank()) {
            sb.append("# 플러그인 자료 (실시간으로 가져온 참고 자료 — 답에 반영하라)\n").append(pluginData.take(4000)).append("\n\n")
        }
        sb.append("사용자: ").append(goal)
        val textFiles = attachments.filter { !it.text.isNullOrBlank() }
        if (textFiles.isNotEmpty()) {
            sb.append("\n\n# 첨부 파일 내용\n")
            // 1.0.25 — 첨부 텍스트 상한 100만 자까지 전부 LLM 페이로드에 전달한다 (UI 말풍선만 배지로 요약)
            textFiles.forEach { a ->
                sb.append("## ").append(a.name).append(" (")
                    .append(String.format(Locale.US, "%,d", a.text!!.length)).append("자)\n")
                    .append(a.text!!).append("\n\n")
            }
        }
        val images = attachments.filter { !it.imageJpegB64.isNullOrBlank() }
        if (images.isNotEmpty()) {
            sb.append("\n\n# 첨부 사진\n").append(images.joinToString(", ") { it.name })
                .append("\n(첨부 이미지를 눈으로 보고 사용자 요청에 맞게 분석해 한국어로 답하라)\n")
        }
        return sb.toString()
    }

    /**
     * 화면·도구를 전혀 쓰지 않는 대화: 접근성 트리·스크린샷·에이전트 프롬프트 없이 1회 LLM 호출로 답한다.
     * 1.0.41 — [offline] 이면 외부 플러그인·prewarm 을 건너뛰고 로컬 AI 타임아웃을 넉넉히 준다.
     */
    private suspend fun runChat(
        goal: String, conversation: String, attachments: List<ChatAttachment> = emptyList(), offline: Boolean = false,
    ) {
        val startedAt = System.currentTimeMillis()
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = null
        // 1.0.53 — 이번 답이 streamText 스트리밍으로 이미 화면에 나왔는지 (말풍선 재타이핑 방지)
        var replyStreamed = false
        // 1.0.100 — 채팅 AI → 조작 AI 위임 목표([[RUN_DEVICE: …]] 태그 또는 빈 약속 자동 가로채기) · 1턴 1회 위임 가드
        var delegateGoal: String? = null
        var autoDelegated = false
        val voice = app.voiceCallActive
        // 1.0.80 — 인라인 명령 태그({({({...})})}) 는 스트리밍 중 완성되는 즉시 한 번만 실행한다
        val executedInline = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val images = attachments.mapNotNull { it.imageJpegB64?.takeIf { s -> s.isNotBlank() } }
        // 1.0.58 — 이전 대화(직전까지의 턴)를 실제 user/assistant 멀티턴 messages 로 보낸다
        // 1.0.115 — 통합 FAST 디스패처가 화제 전환(topic_shifted)으로 판정하면 이전 대화 문맥을 과감히 비운다
        val prior = if (topicShiftedTurn) emptyList() else priorConversationTurns()
        val lastAssistantReply = prior.lastOrNull { it.first != "사용자" }?.second.orEmpty()
        val keepFullContext = Prompt.shouldKeepFullContext(goal, prior.size, lastAssistantReply)
        val historyTurns = ConversationMemory.toHistoryTurns(prior)
        // 1.0.43 — 간단한 일상 대화 초고속 패스트트랙: FAST 모델 + 경량 프롬프트 + 2.5초 헷지 병렬 경주
        // 1.0.73 — 통화 중에는 !voice 제한을 풀고, 이미지·그래프·검색·조작이 아닌 일반 대화면 이전 대화가 이어졌어도
        //          FAST 모델 + 경량 통화 프롬프트 + 짧은 최근 히스토리로 즉답한다
        val voiceFast = voice && voiceFastCandidate(goal, images.isNotEmpty())
        // 1.0.75 — 활성 에이전트가 있으면 경량 quick 프롬프트로 빠지지 않는다 (지침·참고자료·권한 최우선)
        val quick = activeGem() == null && (isQuickCandidate(goal, attachments) || voiceFast) && !Prompt.isGraphRequest(goal) && images.isEmpty() && !offline
        // 1.0.73 — 통화 중 초저지연 스트리밍 TTS: 클라우드 TTS 면 첫 문장이 완성되는 즉시 말을 시작한다
        val voiceTts = voice && quick && !offline && app.settings.voiceFeedback != "off" && !app.voiceWorkerTrack &&
            runCatching { app.speaker.voiceStreamBegin { afterSpeech() } }.getOrDefault(false)
        // 1.0.49 — 프롬프트 보조: 화면엔 원문, AI 요청에는 목적별로 구조화·보강된 요청을 넘긴다
        val aiUserGoal = aiGoal(goal)
        try {
            // 1.0.42 — 장문({boxstart}) 생성·모델 폴백·로컬 AI 추론이 중간에 끊기지 않게 타임아웃을 넉넉히
            //  (바깥 withTimeout: 온라인 3분 · 오프라인/로컬 6분)
            withTimeout(if (offline) 360_000L else 180_000L) {
                if (!offline) app.router.prewarm()
                // 1.0.23 — 켜 둔 플러그인 중 문장에 맞는 실시간 자료(날씨·GitHub·연락처·위치·클립보드)를 먼저 모은다
                // 1.0.41 — 오프라인에선 외부 API 를 부르지 않는다 · 1.0.43 패스트트랙은 pluginContext 안에서 건너뛴다
                val pluginData = if (offline) "" else runCatching { pluginContext(goal) }.getOrDefault("")
                // 1.0.24 — 라이브 통화 카메라 프레임이 함께 오면 책·문제집 읽기·풀이 지침을 붙이고 답변 길이를 늘린다
                val visionNote = if (images.isNotEmpty()) cameraFrameInstruction() else ""
                val params = Prompt.ModeTuning.forMode("general")
                // 1.0.36 — 응답을 생성하는 동안 '입력 중…' 점 3개 말풍선을 띄운다
                set { it.copy(typing = true) }
                val chatDomain = if (quick) TaskDomain.FAST else TaskDomain.GENERAL
                // 1.0.75 — 활성 에이전트의 특화 분야에 맞는 모델 도메인을 쓴다 (코딩/리서치/학습/글쓰기)
                val gemDomain = GemSpecialty.active(activeGem())?.domain ?: TaskDomain.GENERAL
                // 1.0.49 — 일반 대화(CHAT) 목적이면 가장 빠른 FAST 모델로 즉시 답한다 (2단계 협업 라우팅)
                // 1.0.58 — 이전 대화가 이어진 후속 질문·긴 답변 뒤에는 FAST 로 하향하지 않고 문맥 파악력이 좋은 GENERAL 을 유지한다
                val actualDomain = when {
                    gemDomain != TaskDomain.GENERAL -> gemDomain
                    // 1.0.129 — 시간 계산·가용 시간·일정 배분 질문은 FAST(flash-lite)가 아니라 똑똑한 일반 모델로 답한다
                    FastIntentRouter.isTimePlanningQuestion(goal) -> TaskDomain.GENERAL
                    chatDomain == TaskDomain.GENERAL && turnPurpose == PromptPurpose.CHAT && images.isEmpty() && !voice && !keepFullContext -> TaskDomain.FAST
                    else -> chatDomain
                }
                val chatPick: (String) -> Unit = { reason -> set { it.copy(status = reason) } }
                val chatSwitch: (String) -> Unit = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } }
                val chatReq: suspend (ChainItem) -> LlmRequest = { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                    // 1.0.93 — 오프라인·로컬 전용 턴은 LAN PC 로컬 AI 까지 포함해 작은 로컬 지침과 압축 문맥을 쓴다.
                    val localProvider = item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                        ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(item.providerId)?.baseUrl)
                    val isLocal = offline || localProvider
                    // 1.0.58 — 온라인 모델에는 최근 대화를 실제 user/assistant 멀티턴 messages(historyTurns)로 넘긴다.
                    //          로컬 소형 모델은 입력 한도가 작아 기존처럼 텍스트 문맥(# 이전 대화)으로 넘긴다.
                    // 1.0.93 — 로컬에는 최근 빈 약속 턴을 걸러 낸 짧은 문맥 + 원래 사용자 요구를 넣어 문맥이 잘리지 않게 한다.
                    // 1.0.73 — 통화 중 패스트트랙은 최근 6턴만 짧게 싣는다 (입력 토큰·첫 토큰 지연 축소)
                    val turns = if (isLocal) emptyList() else if (voice && quick) historyTurns.takeLast(VOICE_FAST_HISTORY_TURNS) else historyTurns
                    // 1.0.107 — 로컬도 현재 방의 직전 2~6턴(특히 바로 앞 AI 질문)을 반드시 포함한다
                    val localContext = if (isLocal) SessionIsolation.localContext(prior, goal) else conversation
                    LlmRequest(
                        system = (if (isLocal) localChatSystem(goal) else if (quick) (if (voice) voiceQuickChatSystem(goal) else quickChatSystem(goal)) + visionNote else chatSystem(voice, goal) + skillNote(goal) + visionNote) + voiceContextNote() + FastDispatcher.topicShiftSystemNote(topicShiftedTurn),
                        user = buildChatUser(if (isLocal) goal else aiUserGoal, if (isLocal) localContext else if (voice && quick) "" else conversation, attachments, pluginData, turns),
                        historyTurns = turns,
                        onPartial = if (offline) ({ t -> set { it.copy(streamText = BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(t))), streamModel = it.streamModel.ifBlank { it.activeModel }) } }) else null,
                        imagesJpegB64 = if (item.vision) images else emptyList(),
                        temperature = params.temperature,
                        maxTokens = if (voice) (if (images.isNotEmpty()) VOICE_VISION_MAX_TOKENS else VOICE_FAST_MAX_TOKENS) else if (quick) QUICK_MAX_TOKENS else params.maxTokens,
                        json = false,
                    )
                }
                // 1.0.47 — 온라인이면 실시간 SSE 스트리밍(+음성 동기화)으로 1500타 수준 즉시 출력
                val streamed = if (!offline) streamReply(
                    intent = fastIntent, domain = actualDomain, prefer = gemPrefer() ?: stickyModelFor(actualDomain), attemptTimeoutMs = 60_000L,
                    requireVision = images.isNotEmpty(), onPick = chatPick, onSwitch = chatSwitch,
                    onDeltaVoice = if (voiceTts) ({ full -> runCatching { app.speaker.voiceStreamUpdate(full) } }) else null,
                    onRawDelta = { full -> launchInlineCommands(full, executedInline) },
                    build = chatReq,
                ) else null
                replyStreamed = streamed?.streamed == true
                var reply = streamed?.reply ?: app.router.complete(
                    requireVision = images.isNotEmpty(),
                    prefer = gemPrefer() ?: stickyModelFor(actualDomain),
                    hedgeAfterMs = when { offline -> -1L; voice -> VOICE_FAST_HEDGE_MS; quick -> QUICK_HEDGE_MS; else -> 6_000L },
                    attemptTimeoutMs = if (offline) 300_000L else 60_000L,
                    domain = actualDomain,
                    localOnly = offline,
                    intent = fastIntent,
                    onPick = chatPick,
                    onSwitch = chatSwitch,
                    build = chatReq,
                )
                // 1.0.93 — 로컬 AI 빈 약속 자동 재시도 가드: "바로 낼게 / 준비 중 / 기다려"만 80자 이하로 남기면
                //          같은 턴에서 한 번 더 보정 요청해 실제 문제·내용을 바로 출력하게 한다.
                val localProvider = reply.item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                    ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(reply.item.providerId)?.baseUrl)
                val localTurn = offline || localProvider
                // 1.0.119 [P1-3] — 일반 대화가 finishReason=LENGTH 등으로 잘렸으면 1회 자동 이어쓰기
                if (reply.truncated) {
                    val priorPartial = reply.text
                    val cont = extendTruncatedReply(
                        prior = reply, domain = actualDomain, intent = fastIntent, localOnly = localTurn,
                        system = (if (localTurn) localChatSystem(goal) else if (quick) (if (voice) voiceQuickChatSystem(goal) else quickChatSystem(goal)) + visionNote else chatSystem(voice, goal) + skillNote(goal) + visionNote) + voiceContextNote() + FastDispatcher.topicShiftSystemNote(topicShiftedTurn),
                        user = buildChatUser(if (localTurn) goal else aiUserGoal, if (localTurn) SessionIsolation.localContext(prior, goal) else if (voice && quick) "" else conversation, attachments, pluginData, if (localTurn) emptyList() else if (voice && quick) historyTurns.takeLast(VOICE_FAST_HISTORY_TURNS) else historyTurns),
                        maxTokens = if (quick) QUICK_MAX_TOKENS else params.maxTokens,
                        onPick = chatPick, onSwitch = chatSwitch,
                    )
                    if (cont != null && cont.text.isNotBlank()) {
                        reply = reply.copy(text = Prompt.joinContinuation(priorPartial, cont.text), truncated = cont.truncated)
                        replyStreamed = false
                        set { it.copy(streamText = "") }
                    }
                }
                val firstClean = InlineCommandParser.stripTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text)).first)
                if (localTurn && LocalReplyGuard.isDeferredEmptyPromise(goal, conversation, firstClean)) {
                    set { it.copy(streamText = "", status = "로컬 AI가 바로 답하도록 다시 요청하는 중…") }
                    val retryUser = buildChatUser(goal, SessionIsolation.localContext(prior, goal), attachments, pluginData, emptyList()) +
                        "\n\n" + LocalReplyGuard.correctionPrompt(goal, conversation)
                    val retry = runCatching {
                        app.router.complete(
                            requireVision = images.isNotEmpty(),
                            prefer = gemPrefer(),
                            hedgeAfterMs = -1L,
                            attemptTimeoutMs = 300_000L,
                            domain = actualDomain,
                            localOnly = true,
                            intent = fastIntent,
                            onPick = chatPick,
                            onSwitch = chatSwitch,
                        ) { item ->
                            set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                            LlmRequest(
                                system = localChatSystem(goal) + "\n\n" + LocalReplyGuard.RETRY_SYSTEM_NOTE,
                                user = retryUser,
                                historyTurns = emptyList(),
                                onPartial = if (offline) ({ t -> set { it.copy(streamText = BubbleTags.stripStreaming(DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(t))), streamModel = it.streamModel.ifBlank { it.activeModel }) } }) else null,
                                imagesJpegB64 = if (item.vision) images else emptyList(),
                                temperature = minOf(params.temperature, 0.5),
                                maxTokens = params.maxTokens,
                                json = false,
                            )
                        }
                    }.getOrNull()
                    val retryClean = retry?.let { InlineCommandParser.stripTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(it.text)).first) }.orEmpty()
                    if (retry != null && retryClean.isNotBlank() && !LocalReplyGuard.isDeferredEmptyPromise(goal, conversation, retryClean)) {
                        reply = retry
                        // 보정 답변이 완성됐으니 그 앞의 빈 약속 스트림 조각은 남기지 않는다.
                        replyStreamed = false
                    } else {
                        // 두 번 모두 빈 약속이면 그 문구를 화면에 남기지 않고 솔직한 안내로 바꾼다.
                        reply = retry?.copy(text = LocalReplyGuard.STILL_DEFERRED_MESSAGE)
                            ?: reply.copy(text = LocalReplyGuard.STILL_DEFERRED_MESSAGE)
                        replyStreamed = false
                    }
                    set { it.copy(streamText = "") }
                }
                // 1.0.118 — 외계어·프롬프트 누출·반복 루프 응답 차단: 그대로 뿌리지 않고 한 번 짧게 재요청,
                //          재요청까지 퇴화면 깔끔한 안내 문구로 대체한다 (로컬 Gemma 4 E2B 등에서 재현된 증상)
                val preClean = InlineCommandParser.stripTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text)).first)
                if (DegenerateTextGuard.isDegenerate(preClean)) {
                    // 1.0.124 — 짧은 확인·추임새("ㅇ"·"?"·"ㅋㅋ")에서는 재요청·실패 문구 대신 자연스러운 짧은 폴백으로 바로 끝낸다
                    if (ShortReplyGuard.isShortReaction(goal)) {
                        reply = reply.copy(text = ShortReplyGuard.naturalFallback(goal))
                        replyStreamed = false
                        set { it.copy(streamText = "") }
                    } else {
                    set { it.copy(streamText = "", status = "답변이 깨져 다시 요청하는 중…") }
                    val retryReply = runCatching {
                        app.router.complete(
                            requireVision = images.isNotEmpty(),
                            prefer = gemPrefer() ?: stickyModelFor(actualDomain),
                            hedgeAfterMs = -1L,
                            attemptTimeoutMs = if (localTurn) 120_000L else 45_000L,
                            domain = actualDomain,
                            localOnly = localTurn,
                            intent = fastIntent,
                            onPick = chatPick,
                            onSwitch = chatSwitch,
                        ) { item ->
                            set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                            LlmRequest(
                                system = (if (localTurn) localChatSystem(goal) else chatSystem(voice, goal) + skillNote(goal) + visionNote) +
                                    DegenerateTextGuard.RETRY_SYSTEM_NOTE,
                                user = buildChatUser(
                                    if (localTurn) goal else aiUserGoal,
                                    if (localTurn) SessionIsolation.localContext(prior, goal) else conversation,
                                    attachments, pluginData, emptyList(),
                                ),
                                historyTurns = emptyList(),
                                onPartial = null,
                                imagesJpegB64 = if (item.vision) images else emptyList(),
                                temperature = 0.2,
                                maxTokens = if (quick) QUICK_MAX_TOKENS else params.maxTokens,
                                json = false,
                            )
                        }
                    }.getOrNull()
                    val retryText = retryReply?.let { InlineCommandParser.stripTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(it.text)).first) }.orEmpty()
                    if (retryReply != null && retryText.isNotBlank() && !DegenerateTextGuard.isDegenerate(retryText)) {
                        reply = retryReply
                        replyStreamed = false
                    } else {
                        reply = reply.copy(text = DegenerateTextGuard.SAFE_FALLBACK_REPLY)
                        replyStreamed = false
                    }
                    set { it.copy(streamText = "") }
                }
                }
                // 1.0.129 — 같은 방·같은 분야에서 정상 성공한 모델을 다음 턴에도 우선 유지한다 (모델 핑퐁 방지)
                noteRoomModelSuccess(actualDomain, reply.item)
                model = app.catalog.labelFor(reply.item)
                // AI 가 답변 끝에 붙인 [mood:NAME] 태그를 떼어 내고 표정으로 반영한다 (1.0.19)
                // 1.0.30 — 혹시 JSON 껍데기가 남았으면 answer 본문만 꺼낸 뒤 태그를 뗀다
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                // 1.0.80 — 인라인 명령 태그는 화면·음성 어디에도 남기지 않는다 (완료 시점에 한 번 더 실행 확인)
                launchInlineCommands(clean, executedInline)
                finalText = InlineCommandParser.stripTags(clean)
                // 1.0.74 — 태그가 없으면(통화 FAST 응답 등) 답변 문맥으로 말할 때의 표정을 고른다
                mood = SpeakingMood.resolve(tagMood, clean)
                // 1.0.98 — 파일 정리 요청이 대화 경로(runChat)로 새었을 때, 도구 없이 "스캔부터 할 테니까 기다려" 같은 빈 약속만 늘어놓으면
                //          거짓 약속을 그대로 보여 주지 않고 정직한 안내로 바꾼다 (라우팅으로 먼저 막고, 이 가드는 2차 안전망이다)
                // 1.0.100 — 이제는 "안 됩니다"로 막지 않고 **실제로 조작 AI(runDevice)에게 넘겨 협동 실행**한다.
                //   ① 명시적 위임 태그: 채팅 AI 가 [[RUN_DEVICE: 구체적 목표]]를 붙이면 태그를 떼고 본문만 보여 준 뒤 그 목표를 조작 AI 에게 넘긴다.
                //   ② 빈 약속 자동 가로채기(2차 안전망): 태그를 빼먹어도 "바로 ~ 열어서 ~할게" · "지금 바로 ~ 분류하고 있어" · "정리 시작할게" ·
                //      "끝나는 대로 ~ 보고할게" 같은 기기/파일 작업 착수·진행 약속을 감지해, 직전 사용자 요청 + 약속 내용을 합친 구체적 목표를 만든다.
                val handoff = DeviceHandoff.extract(finalText)
                if (handoff.hasGoal) {
                    // 태그는 사용자에게 보이지 않는다 — 본문만 말풍선에 남긴다
                    finalText = handoff.displayText
                    replyStreamed = false
                    set { it.copy(streamText = "") }
                    if (!offline) delegateGoal = handoff.goal
                }
                if (delegateGoal == null && (DeviceHandoff.detectUnfulfilledPromise(finalText) || FileChatGuard.isFileWorkEmptyPromise(goal, finalText))) {
                    val built = if (offline) "" else DeviceHandoff.buildGoalFromContext(
                        goal, finalText, priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW),
                    )
                    if (built.isNotBlank()) {
                        delegateGoal = built
                    } else {
                        finalText = FileChatGuard.CHAT_PATH_MESSAGE
                        mood = Mood.APOLOGETIC
                        replyStreamed = false
                        set { it.copy(streamText = "") }
                    }
                }
                // 1.0.107 — 전 모델 공통(로컬 온디바이스 Gemma · Gemini · GPT · OpenRouter) 빈 실행 약속 후처리:
                //   도구 호출·조작 AI 위임 없이 끝난 응답(toolExecuted=false)에 "지금 바로 실행해 드리겠습니다"·"열어 드릴게" 같은
                //   미실행 착수/완료 약속이 남으면 그대로 내보내지 않고 정직한 안내로 교체한다.
                if (delegateGoal == null && EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false)) {
                    finalText = EmptyPromiseGuard.REPLACEMENT_MESSAGE
                    mood = Mood.APOLOGETIC
                    replyStreamed = false
                    set { it.copy(streamText = "") }
                }
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "대화 응답이 너무 늦어요. 잠시 뒤에 다시 말해 줘."
            mood = Mood.APOLOGETIC
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "대화를 멈췄어요."
            mood = Mood.PAUSED
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
        } finally {
            finishChat(finalText, status, model, startedAt, mood, streamed = replyStreamed, voiceStream = voiceTts)
        }
        // 1.0.100 — 채팅 AI 가 넘긴 목표(명시적 [[RUN_DEVICE: …]] 위임 태그 또는 빈 약속 자동 가로채기)를 조작 AI(runDevice)에게 실제로 넘겨 협동 실행한다.
        //          한 턴에 한 번만 위임한다(autoDelegated) — 이미 실행했거나 실패한 뒤 같은 목표로 무한 위임하지 않는다.
        val handoffGoal = delegateGoal
        if (handoffGoal != null && !autoDelegated && status == "done") {
            autoDelegated = true
            lastWasTask = true
            lastWasDevice = true
            val summary = handoffGoal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
            _state.value = AgentState(
                running = true, goal = handoffGoal, maxSteps = app.settings.maxSteps,
                status = "화면 조작 AI에게 넘겨 실행하는 중…", startedAt = System.currentTimeMillis(),
                requestSummary = summary, chatting = false, screenControl = true, stageMood = Mood.WORKING,
                thought = "채팅 AI → 조작 AI 위임: $summary",
            )
            think("채팅 AI → 조작 AI 위임 → 실제 도구로 실행한다: $summary")
            runDevice(handoffGoal, conversation, app.settings.maxSteps)
        }
    }

    // ─────────── 1.0.35: 대화형 `이미지 만들기` 모드 (제미나이 스타일) ───────────

    /**
     * `+` 시트에서 `이미지 만들기` 능력을 켜고 보낸 요청을 채팅 안에서 바로 이미지로 만든다.
     *  - 첨부 사진이나 직전 턴에 만든 이미지가 있으면 참고 이미지로 넘겨 이어서 수정한다.
     *  - 이전 대화 맥락 + 이번 지시를 합쳐 완성된 프롬프트로 확장한다([ImageChat.followUpInput] → `ImageRouter.translatePromptIfNeeded`).
     *  - 결과는 채팅 말풍선에 이미지 미리보기 + `[다운로드]`·`[열기]`·`[보관함에 저장]` 카드(generatedFiles)로 띄운다.
     */
    private suspend fun runImageChat(goal: String, attachments: List<ChatAttachment>, conversationContext: String, ratio: String) {
        val startedAt = System.currentTimeMillis()
        // 방금 추가한 이번 사용자 메시지 바로 전까지의 대화에서 직전 이미지 요청·파일을 찾는다
        val history = roomMessages().let { if (it.isNotEmpty() && it.last().role == Role.USER) it.dropLast(1) else it }
        val priorPrompt = ImageChat.lastImagePrompt(history)
        val priorImage = ImageChat.lastImageFile(history)
        val out = ImageChatRunner(app).run(
            goal = goal,
            attachments = attachments,
            conversationContext = conversationContext,
            ratio = ratio,
            priorPrompt = priorPrompt,
            priorImage = priorImage,
            onStatus = { msg -> set { it.copy(status = msg, stageMood = Mood.WORKING) } },
        )
        val end = System.currentTimeMillis()
        addChat(
            ChatItem(
                if (out.ok) Role.NEXUS else Role.SYSTEM,
                out.display,
                model = if (out.ok) out.engineLabel else "",
                generatedFiles = listOfNotNull(out.file),
            )
        )
        completeRemote(RemoteOutcome(out.ok, out.display))
        set {
            it.copy(
                running = false, chatting = false, activeModel = "",
                status = when (out.status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = out.status, finishedAt = end,
                stageMood = null,
                responseMood = if (out.ok) Mood.COMPLETE else Mood.APOLOGETIC, responseMoodAt = end,
            )
        }
        if (out.status != "stopped" && app.settings.voiceFeedback != "off") {
            // 1.0.49 — 결과 안내는 잘림 없이 통째로 읽는다 (통화 중에만 550자 제한)
            val text = VoiceTuning.stripForSpeech(out.display)
            app.speaker.say(
                if (app.voiceCallActive) VoiceTuning.trimForSpeech(text, VoiceTuning.VOICE_CALL_MAX_CHARS) else text,
                flush = true, onDone = { afterSpeech() },
            )
        }
    }

    // ─────────── 1.0.36: 대화형 `동영상 만들기` 모드 (제미나이 스타일) ───────────

    /**
     * `+` 시트에서 `동영상 만들기` 능력을 켜고 보낸 요청을 채팅 안에서 바로 동영상으로 만든다.
     *  - 첨부 사진이나 직전 턴에 만든 동영상(장면)이 있으면 참고 이미지로 넘겨 이어서 수정한다.
     *  - 결과는 채팅 말풍선에 동영상 미리보기·다운로드 카드(generatedFiles)로 띄우고, 대화는 ChatSession.mode="video" 로 저장된다.
     */
    private suspend fun runVideoChat(goal: String, attachments: List<ChatAttachment>, conversationContext: String) {
        val startedAt = System.currentTimeMillis()
        val history = roomMessages().let { if (it.isNotEmpty() && it.last().role == Role.USER) it.dropLast(1) else it }
        val priorPrompt = VideoChat.lastVideoPrompt(history)
        val priorImage = VideoChat.lastVideoFile(history)
        val out = VideoChatRunner(app).run(
            goal = goal,
            attachments = attachments,
            conversationContext = conversationContext,
            seconds = app.settings.videoSeconds,
            aspect = app.settings.videoAspect,
            priorPrompt = priorPrompt,
            priorImage = priorImage,
            onStatus = { msg -> set { it.copy(status = msg, stageMood = Mood.WORKING) } },
        )
        val end = System.currentTimeMillis()
        addChat(
            ChatItem(
                if (out.ok) Role.NEXUS else Role.SYSTEM,
                out.display,
                model = if (out.ok) out.engineLabel else "",
                generatedFiles = listOfNotNull(out.file),
            )
        )
        completeRemote(RemoteOutcome(out.ok, out.display))
        set {
            it.copy(
                running = false, chatting = false, activeModel = "",
                status = when (out.status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = out.status, finishedAt = end,
                stageMood = null,
                responseMood = if (out.ok) Mood.COMPLETE else Mood.APOLOGETIC, responseMoodAt = end,
            )
        }
        if (out.status != "stopped" && app.settings.voiceFeedback != "off") {
            // 1.0.49 — 결과 안내는 잘림 없이 통째로 읽는다 (통화 중에만 550자 제한)
            val text = VoiceTuning.stripForSpeech(out.display)
            app.speaker.say(
                if (app.voiceCallActive) VoiceTuning.trimForSpeech(text, VoiceTuning.VOICE_CALL_MAX_CHARS) else text,
                flush = true, onDone = { afterSpeech() },
            )
        }
    }

    // ─────────── 1.0.36: 제미나이 Guided Learning식 학습 모드 ───────────

    /** 첨부 텍스트 파일을 프롬프트 뒤에 붙이는 블록 */
    private fun attachmentTextBlock(attachments: List<ChatAttachment>): String {
        val textFiles = attachments.filter { !it.text.isNullOrBlank() }
        if (textFiles.isEmpty()) return ""
        return buildString {
            append("\n\n# 첨부 파일 내용\n")
            textFiles.forEach { a -> append("## ").append(a.name).append("\n").append(a.text!!.take(12_000)).append("\n\n") }
        }
    }

    /**
     * 1.0.36 — `+` 시트의 `학습` 능력으로 라우팅된 요청을 Guided Learning 학습 코치로 진행한다.
     *  - 답을 바로 주지 않고 2~3단계 로드맵 + 확인 질문 1개 → 단계별 힌트 → 칭찬·미니 퀴즈·메타인지 정리
     *  - temperature 0.45 · maxTokens 4096 (TaskDomain.LEARNING 스마트 모델 배정)
     */
    private suspend fun runLearning(goal: String, attachments: List<ChatAttachment>, conversationContext: String) {
        val startedAt = System.currentTimeMillis()
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = null
        var replyStreamed = false
        val voice = app.voiceCallActive
        val images = attachments.mapNotNull { it.imageJpegB64?.takeIf { s -> s.isNotBlank() } }
        // 1.0.42 — 함께 켜진 검색으로 먼저 모은 웹 근거의 출처 (끝나면 출처 카드로 붙인다)
        var briefSources: List<WebSource> = emptyList()
        // 1.0.42 — 인터넷이 끊겨 로컬 AI 로 답하는 경우를 대비해 넉넉한 타임아웃 (온라인 3분 · 로컬 6분)
        val localOnly = runCatching { app.router.isOffline() }.getOrDefault(false)
        try {
            withTimeout(if (localOnly) 360_000L else 180_000L) {
                if (!localOnly) app.router.prewarm()
                val gem = activeGem()
                // 1.0.42 — 능력 중복(멀티) 선택 조합: 검색이 함께 켜져 있으면 먼저 웹 근거를 모으고, 다른 능력 지침을 함께 붙인다
                val plan = CapabilityPlan.from(app.settings)
                val brief = if (CapabilityCombo.needsEvidence(plan, "learning") && GemPolicy.allowsWebSearch(gem)) gatherWebBrief(goal, plan.deepSearch) else WebBrief(emptyList(), emptyList())
                briefSources = brief.sources
                val comboExtra = CapabilityCombo.extraSystem(plan, "learning")
                val params = Prompt.ModeTuning.forMode("learning")
                val core = buildString {
                    append(Prompt.learningSystem(app.settings.agentNameOr()))
                    append("\n\n").append(Prompt.chatMoodInstruction())
                    if (voice) append("\n\n").append(Prompt.voiceCallInstruction())
                    append("\n\n").append(ttsScript())
                    append("\n\n").append(Prompt.chatArtifactInstruction())
                    append("\n\n").append(Prompt.RICH_FORMAT_GUIDE)
                    // 1.0.49 — 학습 목적: 소크라테스식 단계별 질문 지침
                    append("\n\n").append(Prompt.LEARNING_SOCRATIC_GUIDE)
                    append(comboExtra)
                }.trim()
                // 1.0.36 — 활성 에이전트(Gem) 지침은 시스템 프롬프트 최우선 상단에 배치
                val withGem = if (gem == null) core else GemContext.promptBlock(gem) + GemSpecialty.guide(gem) + "\n\n" + core
                val personality = app.settings.personalityInstruction().trim()
                // 1.0.129 — 같은 방 말투 고정 + 정정 발화 재계산 지침
                val sys = withGem + memorySuffix(goal) + (if (personality.isEmpty()) "" else "\n\n# 말투·성격\n" + personality + "\n" + Prompt.TONE_LOCK_GUIDE) + Prompt.correctionNote(goal) + projectSuffix()
                set { it.copy(status = "학습 코치가 준비하는 중…", stageMood = Mood.THINKING) }
                val learnReq: suspend (ChainItem) -> LlmRequest = { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                    LlmRequest(
                        system = sys + if (images.isNotEmpty()) cameraFrameInstruction() else "",
                        user = Prompt.learningUser(aiGoal(goal), conversationContext) + brief.userBlock() + attachmentTextBlock(attachments),
                        imagesJpegB64 = if (item.vision) images else emptyList(),
                        temperature = params.temperature,
                        maxTokens = params.maxTokens,
                        json = false,
                    )
                }
                // 1.0.47 — 실시간 SSE 스트리밍 + 음성 동기화
                val learnStream = if (!localOnly) streamReply(
                    intent = fastIntent, domain = TaskDomain.LEARNING, prefer = gemPrefer() ?: stickyModelFor(TaskDomain.LEARNING), attemptTimeoutMs = 60_000L,
                    requireVision = images.isNotEmpty(),
                    onPick = { reason -> set { it.copy(status = reason) } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    build = learnReq,
                ) else null
                replyStreamed = learnStream?.streamed == true
                var reply = learnStream?.reply ?: app.router.complete(
                    requireVision = images.isNotEmpty(),
                    prefer = gemPrefer() ?: stickyModelFor(TaskDomain.LEARNING),
                    hedgeAfterMs = 6_000L,
                    attemptTimeoutMs = if (localOnly) 300_000L else 60_000L,
                    domain = TaskDomain.LEARNING,
                    intent = fastIntent,
                    onPick = { reason -> set { it.copy(status = reason) } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    build = learnReq,
                )
                // 1.0.119 [P1-3] — 학습 답변이 출력 한도로 잘렸으면 1회 자동 이어쓰기
                if (reply.truncated) {
                    val priorPartial = reply.text
                    val cont = extendTruncatedReply(
                        prior = reply, domain = TaskDomain.LEARNING, intent = fastIntent, localOnly = localOnly,
                        system = sys + if (images.isNotEmpty()) cameraFrameInstruction() else "",
                        user = Prompt.learningUser(aiGoal(goal), conversationContext) + brief.userBlock() + attachmentTextBlock(attachments),
                        maxTokens = params.maxTokens,
                        onPick = { reason -> set { it.copy(status = reason) } },
                        onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    )
                    if (cont != null && cont.text.isNotBlank()) {
                        reply = reply.copy(text = Prompt.joinContinuation(priorPartial, cont.text))
                        replyStreamed = false
                        set { it.copy(streamText = "") }
                    }
                }
                noteRoomModelSuccess(TaskDomain.LEARNING, reply.item)
                model = app.catalog.labelFor(reply.item)
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                finalText = clean
                mood = tagMood ?: Mood.THINKING
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "학습 코치 응답이 너무 늦어요. 잠시 뒤 다시 말해 줘."
            mood = Mood.APOLOGETIC
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "학습을 멈췄어요."
            mood = Mood.PAUSED
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
        } finally {
            finishChat(finalText, status, model, startedAt, mood, sources = if (status == "done") briefSources else emptyList(), streamed = replyStreamed)
        }
    }

    // ─────────── 1.0.32: 글쓰기 모드 (독후감·에세이·보고서·기사·대본·메일) ───────────

    /**
     * 1.0.32 — `+` 시트의 `글쓰기` 능력으로 라우팅된 요청을 글쓰기 전용 시스템 프롬프트로 쓴다.
     *  - 독자·목적에 맞는 자연스러운 한국어 문체, 서론-본론-결론 흐름, AI 번역투·상투어 배제, 요청 분량·형식 준수
     *  - 표정 태그([mood:...])와 [tts_script] 규칙을 그대로 유지하다
     *  - [conversationContext](롤링 요약 + 최근 대화)를 user 프롬프트에 반드시 포함한다
     */
    /**
     * 1.0.53 (zip 1.0.52 WritingCheck 이식) — 글을 다 쓴 뒤 앱이 직접 분량(자·바이트)과 문체 문제를 재고,
     * 어긋난 곳만 AI 에게 한 번 더 다듬게 한다. 고친 글이 더 나을 때만 바꾸고, 그래도 넘으면 문장 단위로 덜어 낸다.
     */
    private suspend fun polishWriting(goal: String, answer: String, limit: WritingCheck.Limit?, startedAt: Long): String {
        var body = WritingCheck.bodyOf(answer)
        // 상자 없이 쓴 답에 음성 대본이 섞여 있으면 어디까지가 글인지 알 수 없어 손대지 않는다
        if (body.length < 80 || (body == answer.trim() && answer.contains("tts_script"))) return answer
        fun gap(t: String): Int = limit?.let { l -> WritingCheck.measure(t, l.unit).let { n -> if (n > l.max) n - l.max else if (n < l.min) l.min - n else 0 } } ?: 0
        for (round in 1..2) {
            val problems = WritingCheck.problems(body, limit)
            if (problems.isEmpty() || System.currentTimeMillis() - startedAt > 240_000L) break
            set { it.copy(status = if (gap(body) > 0) "분량을 재고 맞추는 중…" else "문장을 다듬는 중…", stageMood = Mood.SCRUTINIZING) }
            val raw = runCatching {
                app.router.complete(hedgeAfterMs = 6_000L, attemptTimeoutMs = 60_000L, domain = TaskDomain.WRITING, intent = fastIntent) {
                    LlmRequest(
                        system = WritingCheck.reviseSystem(app.settings.agentNameOr()),
                        user = WritingCheck.reviseUser(goal, body, problems),
                        temperature = 0.3,
                        maxTokens = 8_192,
                        json = false,
                        fast = false,
                    )
                }.text
            }.getOrElse { if (it is CancellationException) throw it; null } ?: break
            val next = WritingCheck.bodyOf(Prompt.stripMoodTags(raw)).trim().removePrefix("```").removeSuffix("```").trim()
            // 비었거나 엉뚱하게 짧아진 글은 받지 않는다
            if (next.length < body.length * 0.4 && gap(next) >= gap(body)) break
            val better = gap(next) < gap(body) || (gap(next) == gap(body) && WritingCheck.lint(next).size < WritingCheck.lint(body).size)
            if (!better) break
            body = next
        }
        if (limit != null) body = WritingCheck.trimTo(body, limit)
        return WritingCheck.replaceBody(answer, body)
    }

    private suspend fun runWriting(goal: String, conversationContext: String) {
        val startedAt = System.currentTimeMillis()
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "글쓰기")) }
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = null
        var replyStreamed = false
        val voice = app.voiceCallActive
        // 1.0.42 — 함께 켜진 검색으로 먼저 모은 웹 근거의 출처
        var briefSources: List<WebSource> = emptyList()
        try {
            withTimeout(6 * 60_000L) {
                app.router.prewarm()
                // 1.0.42 — 능력 중복(멀티) 선택 조합: 검색이 함께 켜져 있으면 먼저 웹 근거를 모으고, 학습·코딩·깊게 생각하기 지침을 함께 붙인다
                val plan = CapabilityPlan.from(app.settings)
                val brief = if (CapabilityCombo.needsEvidence(plan, "writing") && GemPolicy.allowsWebSearch(activeGem())) gatherWebBrief(goal, plan.deepSearch) else WebBrief(emptyList(), emptyList())
                briefSources = brief.sources
                val comboExtra = CapabilityCombo.extraSystem(plan, "writing")
                set { it.copy(status = "글을 쓰는 중…", stageMood = Mood.WORKING) }
                val sys = buildString {
                    append(Prompt.writingSystem(app.settings.agentNameOr()))
                    val p = app.settings.personalityInstruction().trim()
                    if (p.isNotEmpty()) {
                        // 1.0.129 — 글 전체에서 말투(반말/존댓말) 하나로 통일
                        append("\n\n# 말투·성격 (글의 분위기에만 반영하고 글쓰기 원칙·형식은 그대로 지킨다)\n").append(p).append("\n").append(Prompt.TONE_LOCK_GUIDE)
                    }
                    append(Prompt.correctionNote(goal))
                    append("\n\n").append(Prompt.chatMoodInstruction())
                    append("\n\n").append(ttsScript())
                    append("\n\n").append(Prompt.RICH_FORMAT_GUIDE)
                    // 1.0.49 — 글쓰기 목적: 도입–본론–결론 구조·톤 차별화 지침
                    append("\n\n").append(Prompt.WRITING_STYLE_GUIDE)
                    append(comboExtra)
                    if (voice) append("\n\n").append(Prompt.voiceCallInstruction())
                }.trim() + gemBlock() + memorySuffix(goal) + projectSuffix()
                val params = Prompt.ModeTuning.forMode("writing")
                val writeReq: suspend (ChainItem) -> LlmRequest = { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.WORKING) }
                    LlmRequest(
                        system = sys,
                        user = Prompt.writingUser(aiGoal(goal), conversationContext) + brief.userBlock(),
                        temperature = params.temperature,
                        maxTokens = if (voice) 500 else params.maxTokens,
                        json = false,
                        fast = voice,
                    )
                }
                // 1.0.47 — 실시간 SSE 스트리밍 + 음성 동기화
                val writeStream = streamReply(
                    intent = fastIntent, domain = TaskDomain.WRITING, prefer = gemPrefer() ?: stickyModelFor(TaskDomain.WRITING),
                    attemptTimeoutMs = if (voice) 45_000L else 90_000L, requireVision = false, long = !voice,
                    onPick = { reason -> set { it.copy(status = reason) } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    build = writeReq,
                )
                replyStreamed = writeStream.streamed
                val reply = writeStream.reply
                noteRoomModelSuccess(TaskDomain.WRITING, reply.item)
                model = app.catalog.labelFor(reply.item)
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                // 1.0.53 (zip 1.0.52 WritingCheck 이식) — 글에 분량·문체 지적이 있으면 앱이 직접 재고 한 번 더 다듬는다
                finalText = if (voice) clean else polishWriting(goal, clean, WritingCheck.parseLimit(goal), startedAt)
                mood = tagMood ?: Mood.COMPLETE
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "글쓰기가 너무 오래 걸려요. 요청을 나눠서 다시 시도해 줘."
            mood = Mood.APOLOGETIC
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "글쓰기를 멈췄어요."
            mood = Mood.PAUSED
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
        } finally {
            // 1.0.116 — 글쓰기 박스(WRITING_BOX) 결과는 단일 글쓰기 카드로 렌더링한다 (1.0.115 에서 runLearning 에 잘못 들어갔던 플래그를 바로잡음)
            finishChat(finalText, status, model, startedAt, mood, sources = if (status == "done") briefSources else emptyList(), streamed = replyStreamed, writingBox = true)
        }
    }

    // ─────────── 1.0.81: 실제 파일(PDF·DOCX·TXT·HTML) 생성 파이프라인 ───────────

    /** 1.0.81 — 음성인식(STT)으로 들어온 요청이면 맥락 교정 프롬프트 지침을 붙인다 (토글 voiceContextCorrection) */
    private fun voiceContextNote(): String =
        if (voiceInputTurn && app.settings.voiceContextCorrection) "\n\n" + VoiceContextCorrector.promptInstruction() else ""

    /** 본문에서 지금까지 쓴 제목·절 목차를 뽑는다 (이어쓰기 프롬프트에서 반복 방지) */
    private fun exportHeadings(body: String): String =
        body.lineSequence().map { it.trim() }.filter { it.startsWith("#") }.toList()
            .takeLast(40).joinToString("\n") { it.take(90) }.take(1_600)

    /**
     * 1.0.81 — “11장 pdf 만들어” · “이거 pdf로 만들어” · “워드 파일로 뽑아줘” 처럼 실제 파일을 요구하는 요청을
     * 웹 검색·가이드 글로 새지 않고 실제 .pdf/.docx/.txt/.html 파일로 만들어 다운로드 카드(+Download/NOX 바로 저장)로 전달한다.
     *  - 직전 대화·리서치 결과가 있으면 그 내용을 원본으로 쓰고, 목표 장수만큼 부족하면 AI 로 이어서 채운다.
     *  - “PDF 만드는 법” 같은 엉뚱한 가이드나 맥락과 무관한 내용이 나오면 버리고 원본 맥락으로 다시 쓴다.
     */
    private suspend fun runFileExport(goal: String, plan: FileExportPlan, conversationContext: String) {
        val startedAt = System.currentTimeMillis()
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "문서 만들기")) }
        val voice = app.voiceCallActive
        val turns = priorConversationTurns().map { FileExportText.Turn(it.first == "사용자", it.second) }
        val prior = FileExportText.findPrior(goal, plan, turns)
        val ctxBlock = FileExportText.contextBlock(turns)
        val wantPages = plan.wantPages
        var title = prior?.title?.takeIf { it.isNotBlank() } ?: ""
        var body = prior?.body.orEmpty()
        val priorSource = prior?.body.orEmpty()
        var modelLabel = ""
        var finalText = ""
        var status = "failed"
        var attachment: GeneratedFileAttachment? = null
        var pageCount = 0
        var mood: Mood? = null
        try {
            withTimeout(14 * 60_000L) {
                app.router.prewarm()
                set { it.copy(chatting = false, status = "문서 내용을 준비하는 중…", stageMood = Mood.WORKING) }
                val pagesHint = FileExportIntent.pagesHint(plan)
                val sys = Prompt.fileExportSystem(app.settings.agentNameOr()) +
                    if (voice) "\n\n" + Prompt.voiceCallInstruction() else ""
                var rounds = 0
                var rejects = 0
                var strict = false
                while (rounds < 14) {
                    val curPages = if (body.isBlank()) 0 else PdfBuilder.pageCount(title, body)
                    val enough = when {
                        body.isBlank() -> false
                        wantPages != null -> curPages >= wantPages
                        else -> curPages >= 1 && body.length >= 200
                    }
                    if (enough) break
                    rounds++
                    val need = if (wantPages != null) (wantPages - curPages).coerceAtLeast(1) else 1
                    val chunkPages = minOf(need, MAX_EXPORT_PAGES_PER_CALL)
                    val chunkChars = PdfLayout.targetChars(chunkPages)
                    set {
                        it.copy(
                            status = if (body.isBlank()) "문서를 쓰는 중…"
                            else if (wantPages != null) "분량을 채우는 중… (${curPages}/${wantPages}장)"
                            else "문서를 쓰는 중…",
                            stageMood = Mood.WORKING,
                        )
                    }
                    val first = body.isBlank()
                    val strictNote = if (strict) "\n\n# 반드시 지킬 것\n직전 대화와 같은 주제로 이어 써야 한다. 'PDF 만드는 법'·변환 사이트·프로그램 안내 같은 일반 가이드를 쓰지 마라." else ""
                    val userPrompt = (if (first) {
                        Prompt.fileExportUser(
                            goal = goal, pagesHint = pagesHint, pagesThisPart = chunkPages, charsThisPart = chunkChars,
                            priorContext = priorSource.take(9_000), conversationContext = ctxBlock,
                        )
                    } else {
                        Prompt.fileExportContinueUser(
                            goal = goal, title = title, headings = exportHeadings(body), tail = body.takeLast(1_200),
                            writtenPages = curPages, targetPages = wantPages ?: (curPages + chunkPages),
                            pagesThisPart = chunkPages, charsThisPart = chunkChars, priorContext = priorSource.take(3_000),
                        )
                    }) + strictNote
                    val raw = runCatching {
                        app.router.complete(hedgeAfterMs = 6_000L, attemptTimeoutMs = 120_000L, domain = TaskDomain.WRITING, intent = IntentKind.WRITING) { item ->
                            set { it.copy(activeModel = item.modelId) }
                            LlmRequest(system = sys, user = userPrompt, temperature = 0.42, maxTokens = 8_192, json = false, fast = false)
                        }
                    }.getOrElse { if (it is CancellationException) throw it; null }
                    if (raw == null) break
                    modelLabel = app.catalog.labelFor(raw.item)
                    val cleaned = FileExportText.clean(raw.text)
                    if (cleaned.isBlank()) continue
                    val beforeBody = body
                    var added = ""
                    if (first) {
                        val (t, b) = FileExportText.extractTitleAndBody(cleaned)
                        if (t.isNotBlank() && title.isBlank()) title = t
                        added = b.ifBlank { cleaned }
                        body = added
                    } else {
                        added = FileExportText.extractTitleAndBody(cleaned).second.ifBlank { cleaned }
                        if (added.length >= 120) body = (beforeBody.trimEnd() + "\n\n" + added.trim()).trim() else continue
                    }
                    // 1.0.81 — 맥락 검증: 엉뚱한 가이드 글 또는 직전 맥락과 무관한 내용이면 버리고 다시 쓴다
                    val guideLeak = FileExportText.looksLikePdfGuide(added)
                    val offTopic = guideLeak || (priorSource.isNotBlank() && FileExportText.isOffTopic(added, goal, priorSource))
                    if (offTopic) {
                        rejects++
                        body = beforeBody
                        strict = true
                        if (rejects >= 3) break
                        continue
                    }
                    if (title.isBlank()) title = FileExportText.titleFromGoal(goal)
                }
                if (body.isBlank()) {
                    finalText = "만들 내용을 충분히 쓰지 못했어요. 다시 한 번 요청해 줘."
                    mood = Mood.APOLOGETIC
                    return@withTimeout
                }
                // 정확한 장수 요청(예: 11장)이면 넘친 부분을 잘라 정확히 목표 장수에 맞춘다
                if (plan.exactPages && wantPages != null) {
                    val over = PdfBuilder.pageCount(title, body)
                    if (over > wantPages) body = PdfBuilder.fitToPages(title, body, wantPages)
                }
                pageCount = PdfBuilder.pageCount(title, body)
                val stem = FileExportText.safeFileStem(title, plan)
                val out = when (plan.format) {
                    ExportFormat.PDF -> DeviceTools.savePdfToOutbox(app, stem, title, body)
                    ExportFormat.DOCX -> DeviceTools.saveDocxToOutbox(app, stem, title, body)
                    ExportFormat.TXT -> DeviceTools.saveTextToOutbox(app, "$stem.txt", body)
                    ExportFormat.HTML -> DeviceTools.saveTextToOutbox(app, "$stem.html", FileExportText.toHtml(title, body))
                }
                attachment = out.attachment
                if (out.ok && attachment != null) {
                    status = "done"
                    mood = Mood.COMPLETE
                    val a = attachment!!
                    val pageNote = if (plan.format == ExportFormat.PDF) " · ${pageCount}장" else ""
                    finalText = buildString {
                        append("${plan.format.label} 파일을 만들었어요 — ${a.name} (${a.sizeLabel()}$pageNote).")
                        if (a.savedToDownloads) append(" Download/NOX 에 바로 저장됐어. 아래 카드의 [열기]로 바로 보거나 [다운로드]로 다시 받을 수 있어.")
                        else append(" 아래 카드의 [다운로드]로 Download/NOX 에 저장하거나 [열기]로 바로 볼 수 있어.")
                        if (wantPages != null && plan.format == ExportFormat.PDF && pageCount != wantPages) {
                            append(" (요청한 ${wantPages}장에 맞추려 했는데 ${pageCount}장 분량이 됐어 — 더 채워 달라고 하면 이어서 늘려 줄게.)")
                        }
                    }
                } else {
                    finalText = out.message
                    mood = Mood.APOLOGETIC
                }
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "문서를 만들다 시간이 너무 오래 걸려 멈췄어요."
            mood = Mood.APOLOGETIC
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "문서 만들기를 멈췄어요."
            mood = Mood.PAUSED
        } catch (e: Exception) {
            finalText = "문서를 만들지 못했어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
        }
        val end = System.currentTimeMillis()
        addChat(
            ChatItem(
                if (status == "done") Role.NEXUS else Role.SYSTEM,
                finalText,
                model = modelLabel,
                generatedFiles = listOfNotNull(attachment),
            )
        )
        completeRemote(RemoteOutcome(status == "done", finalText))
        set {
            it.copy(
                running = false, chatting = false, activeModel = "",
                status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = status, finishedAt = end,
                stageMood = null,
                responseMood = mood ?: if (status == "done") Mood.COMPLETE else Mood.APOLOGETIC, responseMoodAt = end,
            )
        }
        if (status != "stopped" && finalText.isNotBlank() && app.settings.voiceFeedback != "off" && !app.voiceWorkerTrack) {
            val spoken = VoiceTuning.stripForSpeech(finalText)
            app.speaker.say(if (app.voiceCallActive) VoiceTuning.trimForSpeech(spoken, VoiceTuning.VOICE_CALL_MAX_CHARS) else spoken, flush = true, onDone = { afterSpeech() })
        }
    }

    /**
     * 1.0.81 — `save_pdf` 도구가 요청한 최소/목표 장수(minPages·targetPages)를 채울 때 본문이 부족하면
     * "PDF 만드는 법" 이 아닌 같은 문서의 이어지는 내용을 AI 로 써서 덧붙인다 (도구 루프 안에서 호출).
     */
    private suspend fun expandPdfContent(titleIn: String, contentIn: String, targetPages: Int?, minPages: Int?, goal: String): Pair<String, Int> {
        var title = titleIn.trim().ifBlank { FileExportText.titleFromGoal(goal) }
        var body = FileExportText.extractTitleAndBody(FileExportText.clean(contentIn)).let { (t, b) ->
            if (t.isNotBlank() && titleIn.isBlank()) title = t
            b.ifBlank { FileExportText.clean(contentIn) }
        }
        val want = targetPages ?: minPages ?: return body to (if (body.isBlank()) 0 else PdfBuilder.pageCount(title, body))
        var rounds = 0
        while (rounds < 10) {
            val cur = if (body.isBlank()) 0 else PdfBuilder.pageCount(title, body)
            if (cur >= want) break
            rounds++
            val chunkPages = minOf(want - cur, MAX_EXPORT_PAGES_PER_CALL)
            val chunkChars = PdfLayout.targetChars(chunkPages)
            set { it.copy(status = if (body.isBlank()) "PDF 내용을 쓰는 중…" else "PDF 분량을 채우는 중… (${cur}/${want}장)", stageMood = Mood.WORKING) }
            val userPrompt = if (body.isBlank()) {
                Prompt.fileExportUser(goal, "정확히 ${want}장", chunkPages, chunkChars, priorContext = "", conversationContext = "")
            } else {
                Prompt.fileExportContinueUser(goal, title, exportHeadings(body), body.takeLast(1_200), cur, want, chunkPages, chunkChars)
            }
            val raw = runCatching {
                app.router.complete(hedgeAfterMs = 6_000L, attemptTimeoutMs = 120_000L, domain = TaskDomain.WRITING, intent = IntentKind.WRITING) { item ->
                    set { it.copy(activeModel = item.modelId) }
                    LlmRequest(system = Prompt.fileExportSystem(app.settings.agentNameOr()), user = userPrompt, temperature = 0.42, maxTokens = 8_192, json = false, fast = false)
                }
            }.getOrElse { if (it is CancellationException) throw it; null } ?: break
            val cleaned = FileExportText.clean(raw.text)
            if (cleaned.isBlank()) continue
            if (body.isBlank()) {
                val (t, b) = FileExportText.extractTitleAndBody(cleaned)
                if (t.isNotBlank() && titleIn.isBlank()) title = t
                body = b.ifBlank { cleaned }
            } else {
                val add = FileExportText.extractTitleAndBody(cleaned).second.ifBlank { cleaned }
                if (add.length < 120) continue
                if (FileExportText.looksLikePdfGuide(add)) continue
                body = (body.trimEnd() + "\n\n" + add.trim()).trim()
            }
        }
        if (targetPages != null) {
            val over = PdfBuilder.pageCount(title, body)
            if (over > targetPages) body = PdfBuilder.fitToPages(title, body, targetPages)
        }
        return body to (if (body.isBlank()) 0 else PdfBuilder.pageCount(title, body))
    }

    /** 1.0.24 — 라이브 통화 카메라: 사진 프레임이 함께 오면 책·문제집·화면을 읽고 풀이한다는 지침 */
    private fun cameraFrameInstruction(): String =
        "\n\n# 카메라 화면\n" +
            "- 첨부된 사진은 지금 카메라로 비추는 실제 화면(책·문제집·노트·화면)이다. 글자와 숫자를 정확히 읽고 사용자의 질문에 맞게 설명·풀이한다.\n" +
            "- 수학·과학 문제는 식과 숫자를 하나씩 확인하며 단계적으로 풀고 답을 분명히 말한다. 글자가 흐리면 흐리다고 말하고 다시 비춰 달라고 한다."

    // ─────────── 1.0.22: 실시간 웹 검색 + 출처 카드 (Perplexity식) ───────────

    /** 1.0.25 — JS 렌더링·403·빈 본문 페이지를 백그라운드 WebView(evaluateJavascript innerText, ~4초)로 한 번 더 읽는다. */
    private suspend fun webViewFetch(url: String): String? =
        runCatching { WebViewFetcher.fetch(app, url, 4000L) }.getOrNull()

    private suspend fun runWebAnswer(goal: String, conversationContext: String, deep: Boolean) {
        val startedAt = System.currentTimeMillis()
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = null
        var replyStreamed = false
        var sources: List<WebSource> = emptyList()
        // 1.0.53 — 웹 검색·심층리서치는 복잡한 작업 → 사고과정 카드 표시 대상
        set { it.copy(research = true) }
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "웹 검색")) }
        val voice = app.voiceCallActive
        val pageLimit = WebAnswer.pageCount(deep)
        val excerptChars = WebAnswer.pageExcerptChars(deep)
        val rounds = WebAnswer.followUpRounds(deep)
        try {
            // 1.0.25 — 다단계 심층 리서치: 검색(Tavily → Brave → DDG 폴백) + 상위 6페이지 병렬 정독(5500자) + 후속 재검색 최대 2라운드 + 출력 8192토큰
            // 1.0.32 — 빠른 검색(deep=false): 검색 1회 + 상위 3페이지 핵심(2500자)만 읽고 후속 재검색 0라운드로 빠르게 답한다
            withTimeout(if (deep) 14 * 60_000L else 2 * 60_000L) {
                app.router.prewarm()
                val tavilyKey = app.secure.get(WebTools.KEY_TAVILY)
                val serperKey = app.secure.get(WebTools.KEY_SERPER)
                val serpApiKey = app.secure.get(WebTools.KEY_SERPAPI)
                val braveKey = app.secure.get(WebTools.KEY_BRAVE)
                val naverId = app.secure.get(WebTools.KEY_NAVER_ID)
                val naverSecret = app.secure.get(WebTools.KEY_NAVER_SECRET)
                val allHits = LinkedHashMap<String, WebTools.Hit>()
                val rawByUrl = mutableMapOf<String, String>()
                val pageText = LinkedHashMap<String, String>()

                suspend fun fetchPages(hits: List<WebTools.Hit>, takeN: Int, label: String) {
                    val fresh = (if (deep) ResearchFlow.rank(hits) else hits).filter { it.url !in pageText }.take(takeN)
                    if (fresh.isEmpty()) return
                    set { it.copy(status = "$label ${fresh.size}개 읽는 중…", stageMood = Mood.SCRUTINIZING) }
                    coroutineScope {
                        fresh.map { h ->
                            async {
                                val pre = rawByUrl[h.url]?.trim()?.takeIf { it.length > 300 }
                                val t = pre ?: runCatching { WebTools.fetch(app.http, h.url, excerptChars, webView = ::webViewFetch) }.getOrElse { "" }
                                h.url to t
                            }
                        }.awaitAll()
                    }.forEach { (u, t) -> if (ResearchFlow.readable(t)) pageText[u] = t } // 1.0.52 — "읽기 실패" 안내문을 근거로 쓰지 않는다
                }

                set { it.copy(status = if (deep) "검색 계획을 세우는 중…" else "웹에서 검색 중…", stageMood = Mood.SCRUTINIZING) }
                // 1.0.52 — 심층리서치: 질문을 여러 면으로 나눈 검색어 + 논문용 영어 검색어를 먼저 만든다
                val searchPlan = if (deep) {
                    val rawPlan = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                        runCatching {
                            app.router.complete(hedgeAfterMs = 2_000L, attemptTimeoutMs = 11_000L, domain = TaskDomain.FAST) {
                                LlmRequest(
                                    system = ResearchFlow.planSystem(),
                                    user = (if (conversationContext.isBlank()) "" else "이전 대화:\n${conversationContext.takeLast(800)}\n\n") + "조사 요청: $goal",
                                    temperature = 0.2, maxTokens = 400, json = true,
                                )
                            }.text
                        }.getOrElse { if (it is CancellationException) throw it; null }
                    }
                    ResearchFlow.parsePlan(rawPlan.orEmpty(), goal)
                } else null
                suspend fun webSearch(q: String, limit: Int) = runCatching {
                    WebTools.searchSmart(app.http, q, limit, tavilyKey = tavilyKey, braveKey = braveKey, serperKey = serperKey, serpApiKey = serpApiKey, naverId = naverId, naverSecret = naverSecret)
                }.getOrElse { if (it is CancellationException) throw it; WebTools.SearchBundle(emptyList()) }
                if (deep) set { it.copy(status = "웹 ${searchPlan!!.web.size + 1}갈래와 논문을 함께 찾는 중…") }
                val (extraBundles, papers) = coroutineScope {
                    val web = searchPlan?.web.orEmpty().map { q -> async { webSearch(q, 6) } }
                    val lit = async { if (searchPlan?.papers.isNullOrEmpty()) emptyList() else Scholar.search(app.http, searchPlan!!.papers) }
                    web.awaitAll() to lit.await()
                }
                val references = HashMap<String, String>()
                val first = runCatching {
                    WebTools.searchSmart(app.http, goal, WebAnswer.searchLimit(deep), tavilyKey = tavilyKey, braveKey = braveKey, serperKey = serperKey, serpApiKey = serpApiKey, naverId = naverId, naverSecret = naverSecret)
                }.getOrDefault(WebTools.SearchBundle(emptyList()))
                val engineLabel = when (first.engine) { "naver" -> "네이버"; "tavily" -> "Tavily"; "serper" -> "Serper"; "serpapi" -> "SerpApi"; "brave" -> "Brave"; else -> "웹" }
                first.sources.forEach { allHits.putIfAbsent(it.url, it) }
                rawByUrl.putAll(first.rawByUrl)
                set { it.copy(status = "$engineLabel 검색 ${first.sources.size}개 · 상위 페이지 읽는 중…", stageMood = Mood.SCRUTINIZING) }
                papers.forEach { p ->
                    allHits.putIfAbsent(p.url, WebTools.Hit(p.title, p.url, listOf(p.authors.take(3).joinToString(", "), if (p.year > 0) "${p.year}" else "", p.venue, if (p.citations > 0) "인용 ${p.citations}회" else "").filter { it.isNotBlank() }.joinToString(" · ")))
                    references[p.url] = p.reference()
                    if (p.abstract.length > 80) pageText[p.url] = "[논문 초록] " + p.abstract
                }
                extraBundles.forEach { b -> b.sources.forEach { allHits.putIfAbsent(it.url, it) }; rawByUrl.putAll(b.rawByUrl) }
                fetchPages(if (deep) allHits.values.toList() else first.sources, if (deep) DEEP_READ_PAGES else pageLimit, "상위 페이지")

                // 다단계 재검색 루프: 모델이 부족한 정보·교차 검증할 후속 검색어를 뽑아 최대 2라운드 더 검색·정독한다
                // (1.0.32 — 빠른 검색 모드에서는 rounds=0 이라 이 루프를 전혀 돌지 않는다)
                for (round in 1..rounds) {
                    if (allHits.isEmpty()) break
                    val curSources = allHits.values.mapIndexed { i, h -> WebSource(i + 1, h.title, h.url, h.snippet) }
                    val curPages = curSources.mapNotNull { s -> pageText[s.url]?.let { s to it } }
                    set { it.copy(status = "부족한 부분 후속 검색어 뽑는 중… ($round/$rounds)", stageMood = Mood.THINKING) }
                    val followUp = runCatching {
                        app.router.complete(hedgeAfterMs = 2_500L, attemptTimeoutMs = 45_000L, domain = TaskDomain.FAST) { item ->
                            set { it.copy(activeModel = item.modelId) }
                            LlmRequest(
                                system = WebAnswer.followUpSystem(app.settings.agentNameOr()),
                                user = WebAnswer.followUpPrompt(goal, curSources, curPages),
                                temperature = 0.2, maxTokens = 300, json = false,
                            )
                        }.text
                    }.getOrNull().orEmpty()
                    val queries = WebAnswer.parseFollowUpQueries(followUp)
                    if (queries.isEmpty()) break
                    set { it.copy(status = "추가 재검색 중 ($round/$rounds): ${queries.joinToString(", ").take(50)}", stageMood = Mood.SCRUTINIZING) }
                    val before = allHits.size
                    val newHits = mutableListOf<WebTools.Hit>()
                    // 1.0.52 — 후속 검색도 한꺼번에
                    coroutineScope { queries.map { q -> async { webSearch(q, 6) } }.awaitAll() }.forEach { bundle ->
                        rawByUrl.putAll(bundle.rawByUrl)
                        bundle.sources.forEach { h ->
                            if (!allHits.containsKey(h.url)) { allHits[h.url] = h; newHits += h }
                        }
                    }
                    if (allHits.size == before) continue
                    fetchPages(newHits, 4, "추가 자료 페이지")
                }

                // 1.0.52 — 본문·초록을 실제로 읽은 자료를 앞에 두고, 읽지 못한 것은 몇 개만 남긴다
                val (readOnes, others) = allHits.values.partition { it.url in pageText }
                val picked = if (deep) ResearchFlow.rank(readOnes).take(16) + ResearchFlow.rank(others).filter { ResearchFlow.trust(it.url) > 0 }.take(4) else readOnes + others
                sources = picked.mapIndexed { i, h -> WebSource(i + 1, h.title, h.url, if (deep) "(${ResearchFlow.trustLabel(h.url)}${if (h.url in pageText) "" else " · 본문 못 읽음"}) ${h.snippet}" else h.snippet) }
                val pages: List<Pair<WebSource, String>> = sources.mapNotNull { s -> pageText[s.url]?.let { s to it } }
                set { it.copy(status = if (deep) "심층 보고서를 작성하는 중…" else "검색 결과를 정리하는 중…", stageMood = Mood.THINKING) }
                val baseSys = when {
                    sources.isEmpty() -> chatSystem(voice)
                    // 1.0.49 — 자료조사·심층리서치는 4단 상세 보고서 형식을 시스템 프롬프트에 강제한다
                    deep -> WebAnswer.searchSystem(app.settings.agentNameOr(), app.settings.personalityInstruction()) + "\n\n" + Prompt.RESEARCH_REPORT_GUIDE + "\n" + ResearchFlow.EVIDENCE_RULES
                    // 1.0.52 — 빠른 검색에는 긴 보고서 형식을 붙이지 않는다 (짧게 답하라는 지시와 부딪혀 느려졌다)
                    else -> WebAnswer.quickSystem(app.settings.agentNameOr(), app.settings.personalityInstruction())
                }
                // 1.0.42 — 검색과 함께 켜진 학습·글쓰기·코딩·깊게 생각하기 지침을 함께 적용한다
                val plan = CapabilityPlan.from(app.settings)
                val comboExtra = CapabilityCombo.extraSystem(plan, "search")
                val sys = ((baseSys + comboExtra + (if (voice) "\n\n" + Prompt.voiceCallInstruction() else "")) + "\n\n" + ttsScript()).trim() + gemBlock() + memorySuffix(goal) + projectSuffix()
                // 1.0.32 — 검색·심층리서치 경로 모두에 롤링 요약 + 최근 대화 맥락을 반드시 넘긴다
                val user = when {
                    sources.isEmpty() -> buildChatUser(aiGoal(goal), conversationContext)
                    deep -> WebAnswer.searchUser(aiGoal(goal), sources, pages, conversationContext)
                    else -> WebAnswer.quickUser(aiGoal(goal), sources, pages, conversationContext)
                }
                val params = Prompt.ModeTuning.forMode(if (deep) "deep" else "search")
                val webReq: suspend (ChainItem) -> LlmRequest = { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                    LlmRequest(
                        system = sys,
                        user = user,
                        temperature = params.temperature,
                        maxTokens = if (voice) 400 else params.maxTokens,
                        json = false,
                        fast = !deep || voice,
                    )
                }
                // 1.0.47 — 검색 답변도 실시간 SSE 스트리밍으로 바로 타이핑
                val webStream = streamReply(
                    intent = fastIntent, domain = if (deep) TaskDomain.RESEARCH else TaskDomain.FAST, prefer = gemPrefer(),
                    attemptTimeoutMs = if (deep) 90_000L else 45_000L, requireVision = false, long = deep && !voice,
                    onPick = { reason -> set { it.copy(status = reason) } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    build = webReq,
                )
                replyStreamed = webStream.streamed
                var reply = webStream.reply
                // 1.0.119 [P1-3] — 빠른 검색(및 통화 검색)이 잘렸으면 1회 자동 이어쓰기
                if (reply.truncated) {
                    val priorPartial = reply.text
                    val cont = extendTruncatedReply(
                        prior = reply, domain = if (deep) TaskDomain.RESEARCH else TaskDomain.FAST, intent = fastIntent, localOnly = false,
                        system = sys, user = user, maxTokens = if (voice) 600 else params.maxTokens,
                        onPick = { reason -> set { it.copy(status = reason) } },
                        onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    )
                    if (cont != null && cont.text.isNotBlank()) {
                        reply = reply.copy(text = Prompt.joinContinuation(priorPartial, cont.text))
                        replyStreamed = false
                        set { it.copy(streamText = "") }
                    }
                }
                // 1.0.52 — 다른 AI 가 보고서를 자료와 대조해 근거 없는 주장·엉뚱한 인용을 찾으면 한 번 고쳐 쓴다
                if (deep && !voice && pages.isNotEmpty()) {
                    set { it.copy(status = "근거를 한 번 더 대조하는 중…", stageMood = Mood.SCRUTINIZING, streamText = reply.text) }
                    val material = pages.joinToString("\n\n") { (s, t) -> "[${s.n}] ${s.title}\n${t.take(3_500)}" }
                    // 대조가 오래 걸려도 이미 완성한 보고서는 잃지 않도록 따로 시간을 둔다
                    kotlinx.coroutines.withTimeoutOrNull(REPORT_CHECK_MS) { try {
                        val issues = ResearchFlow.parseCheck(app.router.complete(domain = TaskDomain.CRITIC, hedgeAfterMs = 6_000L, attemptTimeoutMs = 60_000L) {
                            LlmRequest(system = ResearchFlow.checkSystem(), user = ResearchFlow.checkUser(reply.text, material), temperature = 0.1, maxTokens = 1_500, json = false, fast = false)
                        }.text)
                        if (issues.isNotEmpty()) {
                            set { it.copy(status = "근거와 다른 ${issues.size}곳을 고치는 중…", stageMood = Mood.FOCUSED) }
                            // 화면의 초안은 그대로 두고 뒤에서 고친다 (글이 처음부터 다시 써지는 것처럼 보이지 않게)
                            val fixed = app.router.streamLong(
                                prefer = reply.item.key, domain = TaskDomain.RESEARCH, intent = fastIntent,
                                timing = com.nexus.agent.ai.StreamRaceTiming(hedgeMs = 8_000L, nextHedgeMs = 6_000L, maxParallel = 2, firstTokenTimeoutMs = 90_000L, totalMs = REPORT_CHECK_MS),
                                maxParts = 3, onText = {},
                            ) { LlmRequest(system = sys, user = user + "\n\n# 네가 쓴 초안\n${reply.text}\n\n# 사실 확인에서 나온 문제\n${issues.joinToString("\n")}\n\n문제로 지적된 곳을 자료에 맞게 고친 보고서 전체를 다시 써라. 지적이 틀렸으면 그대로 둔다. 다른 부분은 줄이지 마라.", temperature = 0.2, maxTokens = params.maxTokens, json = false, fast = false) }
                            // 고친 판이 잘렸거나 크게 줄었으면 초안을 쓴다
                            if (!fixed.truncated && fixed.text.length > reply.text.length * 0.6) reply = fixed
                        }
                    } catch (e: CancellationException) { throw e } catch (_: LlmException) { /* 확인 AI 가 없으면 초안 그대로 */ } }
                }
                model = app.catalog.labelFor(reply.item)
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                val checked = ResearchFlow.fixCitations(clean, sources.size)
                finalText = if (deep) ResearchFlow.withReferences(checked, sources, references, SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) else checked
                mood = tagMood ?: Mood.COMPLETE
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "검색과 정리가 너무 오래 걸려요. 잠시 뒤에 다시 시도해 줘."
            mood = Mood.APOLOGETIC
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "검색을 멈췄어요."
            mood = Mood.PAUSED
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
        } finally {
            finishChat(finalText, status, model, startedAt, mood, sources = if (status == "done") sources else emptyList(), streamed = replyStreamed)
        }
    }

    // ─────────── 1.0.22/1.0.36: 프로덕션 코딩 파이프라인 + 비판적 QA/비평가 루프 ───────────

    /**
     * 1.0.36 — 클로드 코드식 프로덕션 코딩 루프:
     *  1) 아키텍처 설계 (maxTokens=1800, JSON)
     *  2) 풀스택 단일 파일 구현 (maxTokens=16384, TaskDomain.CODING, temperature 0.25)
     *  3) 정적 검사([CodingValidator]) + 전담 QA AI 비판적 검수 & 수정 반복 (최대 [MAX_QA_ROUNDS]회)
     *  4) 최종 아티팩트 저장 + 채팅에 "QA 검수 통과 · 수정 N건 반영" 요약 포함
     * 직전 아티팩트가 있으면 그 전체 코드를 컨텍스트로 붙여 처음부터 새로 짜지 않고 개선판을 만든다.
     */
    private suspend fun runCoding(goal: String, conversationContext: String) {
        val startedAt = System.currentTimeMillis()
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = Mood.COMPLETE
        set { it.copy(coding = true) }
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "코딩 작업")) }
        var steps = _state.value.codingSteps.ifEmpty { CodingFlow.productionSteps() }
        fun publish(s: List<CodingStep>) { steps = s; set { it.copy(codingSteps = s) } }
        // 1.0.36 — 현재 활성/직전 아티팩트(또는 같은 대화의 직전 코드) 자동 인식
        val prior = CodingFlow.lastCodeFromMessages(roomMessages().let { if (it.isNotEmpty() && it.last().role == Role.USER) it.dropLast(1) else it })
        val foundCode = lastArtifactCode.ifBlank { prior?.code.orEmpty() }
        val foundName = lastArtifactName.ifBlank {
            prior?.let { CodingFlow.htmlTitle(it.code).ifBlank { "이전 아티팩트" } + "." + it.lang.ifBlank { "html" } }.orEmpty()
        }
        // 1.0.52 — 새로 만들라는 요청이면 앞의 코드를 섞지 않는다
        val editing = CodingFlow.wantsEdit(goal, foundCode)
        val prevCode = if (editing) foundCode else ""
        val prevName = if (editing) foundName else ""
        // 1.0.75 — 3D·게임·물리 필수 규칙 + 과거 실행 검증 실패 교훈(ProjectMemory)을 모든 코딩 프롬프트에 자동 주입
        val rulesExtra = listOf(CodingRules.block(goal), app.codingMemory.promptBlock())
            .filter { it.isNotBlank() }.joinToString("\n\n").let { if (it.isBlank()) "" else "\n\n" + it }
        try {
            withTimeout(CODING_LIMIT_MS) {
                app.router.prewarm()
                // 1.0.42 — 능력 중복(멀티) 선택 조합: 검색이 함께 켜져 있으면 먼저 웹 근거를 모아 시스템 프롬프트에 붙이고,
                //          깊게 생각하기·학습·글쓰기 지침도 함께 적용한다
                val capPlan = CapabilityPlan.from(app.settings)
                val brief = if (CapabilityCombo.needsEvidence(capPlan, "coding") && GemPolicy.allowsWebSearch(activeGem())) gatherWebBrief(goal, capPlan.deepSearch) else WebBrief(emptyList(), emptyList())
                val comboExtra = CapabilityCombo.extraSystem(capPlan, "coding") + brief.userBlock()

                // 1. 아키텍처 설계 (maxTokens = 1800, JSON)
                publish(CodingFlow.update(steps, 1, CodingStageState.RUNNING, "아키텍처를 설계하는 중…"))
                set { it.copy(status = "1. 아키텍처 설계 중…", stageMood = Mood.THINKING) }
                // 1.0.52 — 고칠 때는 설계 단계를 건너뛰고, 설계가 실패해도 코드 작성은 계속한다
                val planReply = if (editing) null else runCatching { app.router.complete(
                    prefer = gemPrefer(),
                    domain = TaskDomain.LEARNING,
                    hedgeAfterMs = 6_000L,
                    attemptTimeoutMs = 45_000L,
                    onPick = { reason -> set { it.copy(status = "1. $reason") } },
                    onSwitch = { why -> set { it.copy(status = why.take(60), stageMood = Mood.CAUTIOUS) } },
                ) { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.THINKING) }
                    LlmRequest(
                        system = Prompt.codingPlanSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix(),
                        user = Prompt.codingPlanUser(goal, conversationContext, prevCode, prevName),
                        temperature = Prompt.ModeTuning.ARCHITECT.temperature,
                        maxTokens = Prompt.ModeTuning.ARCHITECT.maxTokens,
                        json = true,
                    )
                } }.getOrElse { if (it is CancellationException) throw it; null }
                if (planReply != null) set { it.copy(activeModel = planReply.item.modelId) }
                val plan = if (planReply != null) CodingFlow.parsePlan(planReply.text)
                    else CodingPlan(if (editing) "고칠 곳을 바로 찾아 수정해요." else "요청을 그대로 구현해요.", "")
                publish(CodingFlow.update(steps, 1, CodingStageState.DONE, plan.analysis))
                set { it.copy(thought = plan.design, status = "2. 코드 작성 준비 완료", stageMood = Mood.FOCUSED) }

                // 2. 풀스택 단일 파일 구현 (maxTokens = 16384, TaskDomain.CODING)
                publish(CodingFlow.update(steps, 2, CodingStageState.RUNNING, if (editing) "기존 아티팩트를 고쳐 새 버전을 쓰는 중…" else "배포 가능한 완성본을 작성하는 중…"))
                set { it.copy(status = "2. 코드 작성 중…", stageMood = Mood.WORKING) }
                val codeParams = Prompt.ModeTuning.forMode("coding")
                fun wrote(text: String) { val n = text.count { c -> c == '\n' } + 1; set { it.copy(status = "2. 코드 작성 중… ${n}줄") } }
                // 1.0.52 — 스트리밍으로 받고, 출력 한도에 걸려 잘리면 이어 쓰게 해서 끝까지 완성한다
                val codeReply = app.router.streamLong(
                    prefer = gemPrefer(),
                    domain = TaskDomain.CODING,
                    intent = IntentKind.CODING,
                    timing = CODING_TIMING,
                    onPick = { reason -> set { it.copy(status = "2. $reason") } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    onPart = { n -> set { it.copy(status = "2. 길어서 이어 쓰는 중… (${n}번째)") } },
                    onText = ::wrote,
                ) { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.WORKING) }
                    LlmRequest(
                        system = if (editing) Prompt.codingPatchSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix()
                            else Prompt.codingCodeSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix(),
                        user = if (editing) Prompt.codingPatchUser(goal, prevCode, conversationContext = conversationContext)
                            else Prompt.codingCodeUser(goal, plan.analysis + "\n" + plan.design, conversationContext, prevCode, prevName),
                        temperature = codeParams.temperature,
                        maxTokens = codeParams.maxTokens,
                        json = false,
                        fast = false,
                    )
                }
                model = app.catalog.labelFor(codeReply.item)
                set { it.copy(activeModel = codeReply.item.modelId) }
                var piece = codeFrom(codeReply.text, prevCode)
                if (editing && piece == null) {
                    // 찾아 바꾸기 자리가 맞지 않으면 전체를 다시 받는다
                    set { it.copy(status = "2. 전체 코드로 다시 쓰는 중…") }
                    val whole = app.router.streamLong(prefer = codeReply.item.key, domain = TaskDomain.CODING, intent = IntentKind.CODING, timing = CODING_TIMING, onText = ::wrote) { item ->
                        set { it.copy(activeModel = item.modelId) }
                        LlmRequest(
                            system = Prompt.codingCodeSystem(app.settings.agentNameOr()) + rulesExtra + comboExtra + gemBlock() + memorySuffix(goal) + projectSuffix(),
                            user = Prompt.codingCodeUser(goal, "", conversationContext, prevCode, prevName),
                            temperature = codeParams.temperature, maxTokens = codeParams.maxTokens, json = false, fast = false,
                        )
                    }
                    model = app.catalog.labelFor(whole.item)
                    piece = codeFrom(whole.text, "")
                }
                var best: CodePiece = piece ?: throw LlmException(com.nexus.agent.ai.ErrType.SERVER, "코드를 받지 못했어요. 한 번 더 요청해 주세요.")
                val lineCount = best.code.count { it == '\n' } + 1
                publish(CodingFlow.update(steps, 2, CodingStageState.DONE, if (editing) "고친 코드 ${lineCount}줄을 준비했어요." else "${best.lang.uppercase()} 전체 코드 ${lineCount}줄을 작성했어요."))

                // 2.5 1.0.75 — 숨은 WebView 실행·디버깅·시각검증 루프 (JS 오류 1개라도/빈 화면/빈 캔버스 → 반려 → 최대 3회 자동 수정)
                var sandboxLine = ""
                if (CodingValidator.isHtmlLike(best.code)) {
                    publish(CodingFlow.update(steps, 3, CodingStageState.RUNNING, "숨은 WebView에서 실제로 실행해 검증하는 중…"))
                    set { it.copy(status = "3. WebView 실행 검증 중…", stageMood = Mood.SCRUTINIZING) }
                    val outcome = WebSandboxVerifier.runLoop(
                        initialCode = best.code,
                        goal = goal,
                        maxRounds = WebSandboxVerifier.MAX_ROUNDS,
                        verify = { html -> WebSandboxVerifier.run(app, html) },
                        visionCheck = { rep -> visualReview(goal, rep) },
                        fix = { code, fb, r ->
                            set { it.copy(status = "3. 실행 오류·시각 결함을 고치는 중… ($r/${WebSandboxVerifier.MAX_ROUNDS})", stageMood = Mood.FOCUSED) }
                            try {
                                app.router.complete(
                                    prefer = gemPrefer(),
                                    domain = TaskDomain.CODING,
                                    intent = IntentKind.CODING,
                                    hedgeAfterMs = CODING_HEDGE_MS,
                                    attemptTimeoutMs = 120_000L,
                                    onPick = { reason -> set { it.copy(status = "3. $reason") } },
                                ) { item ->
                                    set { it.copy(activeModel = item.modelId, stageMood = Mood.WORKING) }
                                    LlmRequest(
                                        system = Prompt.codingPatchSystem(app.settings.agentNameOr()) + rulesExtra + gemBlock() + memorySuffix(goal) + projectSuffix(),
                                        user = Prompt.codingPatchUser(goal, code, fb),
                                        temperature = codeParams.temperature,
                                        maxTokens = codeParams.maxTokens,
                                        json = false,
                                        fast = false,
                                        viaStream = true,
                                    )
                                }.text
                            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                        },
                    )
                    // 실패 교훈을 ProjectMemory 에 누적해 다음 코딩 프롬프트에 자동 주입한다
                    outcome.lessons.forEach { app.codingMemory.add(it, tag = goal.take(24)) }
                    if (outcome.code != best.code) best = best.copy(code = outcome.code)
                    sandboxLine = if (outcome.passed) {
                        "실행 검증 통과" + (if (outcome.rounds > 0) " · 자동 수정 ${outcome.rounds}회" else "") + (if (outcome.visualChecked) " · 시각 검수 통과" else "")
                    } else {
                        "실행 검증 미통과: " + outcome.verdict.reasons.take(2).joinToString(" / ") { it.take(100) }
                    }
                    publish(CodingFlow.update(steps, 3, CodingStageState.DONE, sandboxLine))
                }

                // 3. 정적 검사 (CodingValidator) + 4. 전담 QA AI 비판적 검수 & 수정 반복 (최대 2회)
                publish(CodingFlow.update(steps, 3, CodingStageState.RUNNING, "정적 검사를 하는 중…"))
                set { it.copy(status = "3. 정적 검사 중…", stageMood = Mood.SCRUTINIZING) }
                var report = CodingValidator.validate("", best.code, best.lang, goal)
                var runErrors = probeErrors(best)
                fun checkLine() = listOfNotNull(
                    sandboxLine.takeIf { it.isNotBlank() },
                    if (runErrors.isEmpty()) report.summary else "실행 오류 ${runErrors.size}건: ${runErrors.first().take(120)}",
                ).joinToString(" · ")
                publish(CodingFlow.update(steps, 3, CodingStageState.DONE, checkLine()))

                val criticParams = Prompt.ModeTuning.forMode("critic")
                val leftover = mutableListOf<String>()
                var passed = false
                var fixes = 0
                var round = 0
                // 1.0.52 — 검수·수정이 실패하거나 더 나빠져도 이미 완성한 코드는 지킨다
                while (round <= MAX_QA_ROUNDS) {
                    if (System.currentTimeMillis() - startedAt > CODING_QA_UNTIL_MS) break
                    publish(CodingFlow.update(steps, 4, CodingStageState.RUNNING, if (round == 0) "실제 결함을 찾는 중…" else "수정 ${fixes}건 반영 후 다시 확인하는 중…"))
                    set { it.copy(status = "4. 코드 검수 ${round + 1}라운드…", stageMood = Mood.SCRUTINIZING) }
                    val hard = report.defects.filter { it.severity == "error" }.map { "[정적검사] ${it.message}" } + runErrors.map { "[실행 오류] $it" }
                    // 실행 오류가 이미 있으면 검수를 기다리지 않고 그것부터 고친다
                    val qa = if (runErrors.isNotEmpty()) null else runCatching {
                        app.router.complete(
                            domain = TaskDomain.CRITIC,
                            hedgeAfterMs = 6_000L,
                            attemptTimeoutMs = 60_000L,
                            onPick = { reason -> set { it.copy(status = "4. $reason") } },
                        ) { item ->
                            set { it.copy(activeModel = item.modelId, stageMood = Mood.SCRUTINIZING) }
                            LlmRequest(
                                system = Prompt.codingCriticSystem(app.settings.agentNameOr()) + rulesExtra + memorySuffix(goal),
                                user = Prompt.codingCriticUser(goal, best.code, report.toPromptText(), prevName.ifBlank { "artifact.${best.lang}" }, round + 1),
                                temperature = criticParams.temperature,
                                maxTokens = criticParams.maxTokens,
                                json = false,
                                fast = false,
                            )
                        }.text
                    }.getOrElse { if (it is CancellationException) throw it; null }?.let { CodingFlow.parseCriticQA(it) }
                    val defects = (hard + qa?.takeIf { !it.pass }?.defects.orEmpty()).distinct()
                    if (defects.isEmpty()) { passed = qa?.pass == true; leftover.clear(); break }
                    leftover.clear(); leftover += defects
                    if (round >= MAX_QA_ROUNDS) break
                    round++
                    set { it.copy(status = "4. 결함 ${defects.size}건 고치는 중… (${round}/${MAX_QA_ROUNDS})", stageMood = Mood.FOCUSED) }
                    val fixReply = try {
                        app.router.complete(
                            prefer = gemPrefer(),
                            domain = TaskDomain.CODING,
                            intent = IntentKind.CODING,
                            hedgeAfterMs = CODING_HEDGE_MS,
                            attemptTimeoutMs = 120_000L,
                            onPick = { reason -> set { it.copy(status = "4. $reason") } },
                        ) { item ->
                            set { it.copy(activeModel = item.modelId, stageMood = Mood.WORKING) }
                            LlmRequest(
                                system = Prompt.codingPatchSystem(app.settings.agentNameOr()) + rulesExtra + memorySuffix(goal),
                                user = Prompt.codingPatchUser(goal, best.code, defects.joinToString("\n")),
                                temperature = codeParams.temperature,
                                maxTokens = codeParams.maxTokens,
                                json = false,
                                fast = false,
                                viaStream = true,
                            )
                        }
                    } catch (e: CancellationException) { throw e } catch (e: LlmException) { break }
                    if (fixReply.truncated) break
                    val fixed = codeFrom(fixReply.text, best.code) ?: break
                    if (fixed.code == best.code) break
                    val nextReport = CodingValidator.validate("", fixed.code, fixed.lang, goal)
                    val nextErrors = probeErrors(fixed)
                    val before = report.defects.count { it.severity == "error" } + runErrors.size
                    val after = nextReport.defects.count { it.severity == "error" } + nextErrors.size
                    // 고친 판이 더 망가졌거나 내용이 크게 줄었으면 버린다
                    if (after > before || fixed.code.length < best.code.length * 0.6) break
                    best = fixed.copy(intro = best.intro)
                    report = nextReport; runErrors = nextErrors
                    fixes += defects.size
                    publish(CodingFlow.update(steps, 3, CodingStageState.DONE, checkLine()))
                }
                piece = best
                val qaCore = when {
                    runErrors.isNotEmpty() -> "QA 검수 종료 · 실행 오류 ${runErrors.size}건이 남아 있어요"
                    passed && fixes == 0 -> "QA 검수 통과 · 수정 0건 반영"
                    passed -> "QA 검수 통과 · 수정 ${fixes}건 반영"
                    leftover.isEmpty() -> "정적 검사만 마쳤어요 (AI 검수는 받지 못함)"
                    fixes > 0 -> "QA 검수 종료 · 수정 ${fixes}건 반영 (남은 지적 ${leftover.size}건)"
                    else -> "QA 검수 종료 · 남은 지적 ${leftover.size}건"
                }
                val qaLine = if (sandboxLine.isBlank()) qaCore else "$sandboxLine · $qaCore"
                publish(CodingFlow.update(steps, 4, CodingStageState.DONE, qaLine))
                set { it.copy(thought = qaLine, status = "5. 아티팩트 갱신 중…", stageMood = Mood.COMPLETE) }

                // 5. 아티팩트 갱신 (보관함 저장 + 현재 아티팩트 기억 + 채팅 Artifact 카드)
                publish(CodingFlow.update(steps, 5, CodingStageState.RUNNING, "코드를 아티팩트로 저장하는 중…"))
                set { it.copy(status = "5. 아티팩트 갱신 중…", stageMood = Mood.COMPLETE) }
                val ext = com.nexus.agent.ui.codeExtension(piece.lang, piece.code)
                val base = CodingFlow.htmlTitle(piece.code).ifBlank {
                    prevName.substringBeforeLast('.').ifBlank {
                        goal.lineSequence().firstOrNull().orEmpty().replace(Regex("[^A-Za-z0-9가-힣 ]"), " ").trim().take(24).ifBlank { "artifact" }
                    }
                }
                val saved = com.nexus.agent.ui.saveArtifact(app, com.nexus.agent.ui.safeArtifactName(base, ext), piece.code)
                lastArtifactName = saved
                lastArtifactCode = piece.code
                publish(CodingFlow.update(steps, 5, CodingStageState.DONE, "아티팩트 보관함에 '$saved' 저장 완료"))
                finalText = CodingFlow.assembleAnswer(piece.intro, piece, qaLine)
                mood = Mood.COMPLETE
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "코딩이 너무 오래 걸려 멈췄어요. 요청을 조금 나눠서 다시 시도해 줘."
            mood = Mood.APOLOGETIC
            publish(CodingFlow.fail(steps, "시간 초과"))
        } catch (e: CancellationException) {
            status = "stopped"
            finalText = "코딩을 멈췄어요."
            mood = Mood.PAUSED
            publish(CodingFlow.fail(steps, "사용자가 멈춤"))
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
            publish(CodingFlow.fail(steps, finalText.take(120)))
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
            publish(CodingFlow.fail(steps, finalText.take(120)))
        } finally {
            finishCoding(finalText, status, model, startedAt, mood)
        }
    }

    /** 1.0.52 — 모델 답에서 코드를 얻는다: 찾아 바꾸기 블록이면 [base] 에 적용하고, 아니면 전체 코드 블록을 꺼낸다. 쓸 수 없으면 null */
    private fun codeFrom(text: String, base: String): CodePiece? {
        val blocks = if (base.isBlank()) emptyList() else CodePatch.parse(text)
        if (blocks.isNotEmpty()) {
            val r = CodePatch.apply(base, blocks)
            if (!r.ok) return null
            val intro = text.substringBefore("<<<<<").replace("```html", "").replace("```", "").trim()
            return CodePiece(CodingFlow.guessLang(r.code), r.code, intro)
        }
        if (!text.contains("```") && !CodingValidator.isHtmlLike(text)) return null
        return CodingFlow.extractCode(text).takeIf { it.code.isNotBlank() }
    }

    /** 1.0.75 — 완성된 HTML 을 숨은 WebView 에서 실행해 본 오류 (HTML 이 아니면 빈 목록) */
    private suspend fun probeErrors(piece: CodePiece): List<String> =
        if (CodingValidator.isHtmlLike(piece.code)) WebSandboxVerifier.run(app, piece.code).allErrors.take(6) else emptyList()

    /** 1.0.75 — 실행 스냅샷(JPEG)을 Vision 모델(CRITIC 도메인)에 보내 시각 검수 원문을 받는다 (Vision 모델·스냅샷 없으면 null) */
    private suspend fun visualReview(goal: String, report: SandboxReport): String? {
        val b64 = report.snapshotJpegB64?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            app.router.complete(
                requireVision = true,
                domain = TaskDomain.CRITIC,
                hedgeAfterMs = 6_000L,
                attemptTimeoutMs = 60_000L,
            ) { item ->
                set { it.copy(activeModel = item.modelId, stageMood = Mood.SCRUTINIZING) }
                LlmRequest(
                    system = WebSandboxVerifier.visualReviewSystem(app.settings.agentNameOr()) + gemBlock() + memorySuffix(goal),
                    user = WebSandboxVerifier.visualReviewUser(goal, report),
                    imagesJpegB64 = listOf(b64),
                    temperature = 0.2,
                    maxTokens = 1200,
                    json = false,
                )
            }.text
        }.getOrElse { if (it is CancellationException) throw it; null }
    }

    /** 1.0.36 — 클로드 코드식: 현재 아티팩트를 기억해 두었다가 후속 수정의 컨텍스트로 쓴다 */
    fun rememberArtifact(name: String, source: String) {
        if (source.isBlank()) return
        if (name.isNotBlank()) lastArtifactName = name
        lastArtifactCode = source
    }

    /**
     * 1.0.97 — 아티팩트 수정 요청을 보내지 못한 이유 (아티팩트 뷰어가 토스트로 그대로 보여 준다)
     */
    @Volatile var lastArtifactFixNotice: String = ""
        private set

    fun submitArtifactEdit(name: String, source: String, instruction: String): Boolean =
        submitArtifactEdit(name, source, instruction, null)

    /**
     * 1.0.36/1.0.97 — 아티팩트 뷰어의 [AI로 수정]: 현재 아티팩트 전체 코드를 컨텍스트로 붙여
     * AgentEngine 코딩 모드(runCoding)를 즉시 실행해 개선된 새 버전 아티팩트를 만든다.
     * sessionId 는 그 아티팩트가 있던 대화방 — 다른 방에 열려 있는 아티팩트면 그 방으로 보낸다.
     */
    fun submitArtifactEdit(name: String, source: String, instruction: String, sessionId: Long?): Boolean {
        val ins = instruction.trim()
        if (ins.isEmpty()) return false
        return fixArtifact(name, source, "아티팩트 수정 · $name: $ins", sessionId)
    }

    /**
     * 1.0.47 — 클로드식 아티팩트 오류 배너 탭: 실행 중 뜬 JS 오류를 그대로 그 아티팩트가 있던 채팅방 AI 에게 보내
     * "아티팩트 실행 중 이 오류가 떴어: <오류>\n이 오류를 바로 고쳐 줘." 로 즉시 수정 코드를 생성한다.
     */
    fun submitArtifactError(name: String, source: String, error: String): Boolean =
        submitArtifactError(name, source, error, null)

    fun submitArtifactError(name: String, source: String, error: String, sessionId: Long?): Boolean {
        val msg = "아티팩트 실행 중 이 오류가 떴어: ${error.trim().take(400)}\n이 오류를 바로 고쳐 줘."
        return fixArtifact(name, source, msg, sessionId)
    }

    /**
     * 1.0.52/1.0.97 — 아티팩트 수정은 의도 분류를 거치지 않고 곧장 코딩 경로로 간다.
     *  - sessionId 가 있으면 반드시 그 대화방으로 보낸다: 지금 보고 있는 방과 다르면 switchSession 으로 먼저 맞춘다.
     *  - 자동화 협업실(mode="team") 방·없는 방이면 엉뚱한 홈 채팅방으로 조용히 새지 않게 막고 이유를 남긴다.
     *  - 그 방에서 다른 답을 만드는 중이면 거절하지 않고, 끝나는 대로(그 방을 보고 있을 때) 이어서 고친다.
     *  - 코딩 버튼을 몰래 켜 두지 않는다. 예전에는 한 번 고친 뒤로 모든 대화가 코딩으로 새었다
     */
    private fun fixArtifact(name: String, source: String, msg: String, sessionId: Long? = null): Boolean {
        lastArtifactFixNotice = ""
        val route = ArtifactRouting.resolve(
            sessionId, _activeSessionId.value, ArtifactRouting.roomsOf(app.sessionStore.sessions.value),
        )
        if (route is ArtifactRoute.Blocked) {
            lastArtifactFixNotice = route.message
            return false
        }
        val targetSid = (route as ArtifactRoute.Use).sessionId
        cancelProactive()
        // 1.0.97 — 원래 대화방이 지금 보고 있는 방과 다르면 반드시 그 방으로 먼저 전환한다
        if (_activeSessionId.value != targetSid) {
            if (!switchSession(targetSid)) {
                lastArtifactFixNotice = ArtifactRouting.MISSING_BLOCK_MESSAGE
                return false
            }
        }
        if (_state.value.running || sessionJobs[targetSid]?.isActive == true) {
            addChat(ChatItem(Role.SYSTEM, "지금 답변이 끝나는 대로 아티팩트를 고칠게요."))
            app.appScope.launch(callSessionId.asContextElement(targetSid)) {
                kotlinx.coroutines.flow.combine(_activeSessionId, _state) { id, st -> id == targetSid && !st.running }.first { it }
                startArtifactFix(name, source, msg, targetSid)
            }
            return true
        }
        startArtifactFix(name, source, msg, targetSid)
        return true
    }

    /** 1.0.97 — 시작 직전에 이 스레드가 다루는 방(callSessionId)을 targetSid 로 고정한다 */
    private inline fun <T> withRoom(sid: Long, block: () -> T): T {
        val prev = callSessionId.get()
        callSessionId.set(sid)
        return try { block() } finally {
            if (prev != null && prev > 0L) callSessionId.set(prev) else callSessionId.remove()
        }
    }

    private fun startArtifactFix(name: String, source: String, msg: String, targetSid: Long? = null) {
        val sid = targetSid?.takeIf { it > 0L } ?: callSessionId.get()?.takeIf { it > 0L } ?: _activeSessionId.value ?: return
        val room = app.sessionStore.sessions.value.firstOrNull { it.id == sid }
        if (room != null && !AutomationChatGuard.canAgentUseRoom(room.mode)) return
        withRoom(sid) {
            rememberArtifact(name, source)
            if (runCatching { app.router.isOffline() }.getOrDefault(false)) { start(msg); return@withRoom }
            val conversation = buildConversationContext(msg)
            app.speaker.stop()
            lastUserActivityAt = System.currentTimeMillis()
            fastIntent = IntentKind.CODING
            turnPurpose = PromptPurpose.CODING
            currentMode = ChatSession.MODE_CODING
            lastWasTask = true
            lastWasDevice = false
            addChat(userBubble(ChatItem(Role.USER, msg)))
            set {
                AgentState(
                    running = true, goal = msg, status = "아티팩트를 고치는 중…",
                    startedAt = System.currentTimeMillis(), requestSummary = msg.lineSequence().first().take(120),
                    chatting = true, coding = true, codingSteps = CodingFlow.productionSteps(), stageMood = Mood.THINKING,
                )
            }
            job = launchProcessing(sid) { runCoding(msg, conversation) }
        }
    }

    private fun finishCoding(text: String, status: String, model: String, startedAt: Long, mood: Mood?) {
        val lost = lostConnection(status, text)
        if (lost) markLastUserFailed()
        val clean = Prompt.stripMoodTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(if (lost) OfflineChatPolicy.LOST_MESSAGE else text)).first)
        // 1.0.29 — 화면 표시용 본문과 숨은 음성 대본([tts_script])을 분리한다
        val parts = VoiceTuning.splitDisplayAndScript(clean)
        val rawDisplay = Prompt.stripMoodTags(parts.displayText).ifBlank { if (status == "done") "완성했어요." else "코딩을 끝내지 못했어요." }
        // 1.0.99 — 실패에는 실제 원인 한 줄을 그대로 붙인다
        val failureCause = if (status == "failed") FailureNotice.causeOf(text, offline = runCatching { app.router.isOffline() }.getOrDefault(false)) else ""
        val display = if (status == "failed") FailureNotice.withCause(rawDisplay, failureCause) else rawDisplay
        val speech = parts.ttsScript.ifBlank { display }
        val endMood = mood ?: if (status == "done") Mood.COMPLETE else Mood.APOLOGETIC
        val now = System.currentTimeMillis()
        addChat(ChatItem(if (status == "done") Role.NEXUS else Role.SYSTEM, display, model = model))
        if (status == "done") scheduleAiTitle(display)
        set {
            it.copy(
                running = false, chatting = false, activeModel = "", typing = false,
                status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = status, finishedAt = now, lastFailureCause = failureCause,
                stageMood = null, responseMood = endMood, responseMoodAt = now,
            )
        }
        if (!isStaleBackgroundCall() && status != "stopped" && app.settings.voiceFeedback != "off") {
            // 1.0.47 — 코딩 결과는 코드를 절대 읽지 않는다(코드뿐이면 안내 문구로 바꿔 읽는다)
            val spoken = if (status == "done") "코드 완성했어. 아래 아티팩트 카드에서 바로 열어 봐."
                else VoiceTuning.stripForSpeech(speech).ifBlank { VoiceTuning.CODE_ONLY_SPEECH }.take(240)
            app.speaker.say(spoken, flush = true, onDone = { afterSpeech() })
        }
    }

    // ─────────── 1.0.24 — 깊게 생각하기: 다중 AI 병렬 분석 → 종합 ───────────

    private suspend fun runDeepThink(goal: String, context: String) {
        val startedAt = System.currentTimeMillis()
        var finalText = ""
        var status = "failed"
        var model = ""
        var mood: Mood? = null
        var opinions: List<DeepOpinion> = emptyList()
        // 1.0.119 [P0-2] — 병렬 관점 배정에도 intent·domain 을 명시한다 (온라인에선 로컬 모델이 후보에서 빠진다)
        val jobs = DeepThink.plan(app.router.candidates(domain = TaskDomain.GENERAL, intent = IntentKind.WORK))
        if (jobs.isEmpty()) {
            finishDeepThink(
                "사용할 수 있는 모델이 없어요. 설정 → AI 엔진에서 API 키를 넣고 모델을 켜 주세요.",
                "failed", "", startedAt, Mood.APOLOGETIC, emptyList(),
            )
            return
        }
        val agentName = app.settings.agentNameOr()
        val labels = jobs.map { app.catalog.labelFor(it.item) }
        val steps = jobs.mapIndexed { i, j -> DeepStep(j.perspective, labels[i], CodingStageState.PENDING, "") }.toMutableList()
        fun snapshotSteps() { _state.update { it.copy(deepSteps = synchronized(steps) { steps.toList() }) } }
        _state.update {
            it.copy(
                running = true, status = DeepThink.progressTitle(jobs.size, true),
                deepThink = true, deepSteps = synchronized(steps) { steps.toList() },
                chatting = true, stageMood = Mood.THINKING,
            )
        }
        try {
            withTimeout(3 * 60_000L) {
                val collected = arrayOfNulls<DeepOpinion>(jobs.size)
                coroutineScope {
                    jobs.mapIndexed { idx, job ->
                        async(Dispatchers.IO) {
                            val label = labels[idx]
                            synchronized(steps) { steps[idx] = steps[idx].copy(state = CodingStageState.RUNNING, note = "분석 중…") }
                            snapshotSteps()
                            // 1) 여러 AI에 서로 다른 관점으로 병렬 요청 → 실패·타임아웃 모델은 제외
                            // 1.0.119 [P0-2] — 로컬 모델이 배정되면 온라인용 거대 프롬프트 대신 localChatSystem 을 쓴다
                            val jobLocal = job.item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                                ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(job.item.providerId)?.baseUrl)
                            val res = app.router.attemptParallel(job.item, 55_000L) {
                                LlmRequest(
                                    system = if (jobLocal) localChatSystem(goal)
                                             else DeepThink.systemPrompt(agentName, job.perspective) + gemBlock() + memorySuffix(goal) + projectSuffix(),
                                    user = DeepThink.userPrompt(goal, context),
                                    temperature = 0.6,
                                    maxTokens = 1000,
                                    json = false,
                                )
                            }
                            val text = res.text
                            if (!text.isNullOrBlank()) {
                                val op = DeepThink.opinionFrom(job, label, text)
                                collected[idx] = op
                                synchronized(steps) {
                                    steps[idx] = steps[idx].copy(state = CodingStageState.DONE, note = "완료 — ${op.summary.take(56)}")
                                }
                            } else {
                                val why = res.error.ifBlank { "응답 없음" }
                                synchronized(steps) { steps[idx] = steps[idx].copy(state = CodingStageState.FAILED, note = why.take(80)) }
                            }
                            _state.update {
                                it.copy(deepSteps = synchronized(steps) { steps.toList() }, status = DeepThink.progressTitle(jobs.size, true))
                            }
                        }
                    }.awaitAll()
                }
                opinions = collected.filterNotNull()
                if (opinions.isEmpty()) {
                    finalText = "모든 AI가 응답하지 못했어요. 잠시 뒤에 다시 시도해 주세요."
                    mood = Mood.APOLOGETIC
                    status = "failed"
                    return@withTimeout
                }
                // 2) 가장 우선순위가 높은 합성 모델이 핵심 합의 · 다른 관점/반론 · 최종 결론을 통합
                _state.update { it.copy(status = "종합 정리 중… · ${opinions.size}개 AI 의견 통합", stageMood = Mood.FOCUSED) }
                val top = jobs.firstOrNull()?.item
                val reply = app.router.complete(
                    prefer = gemPrefer() ?: top?.key,
                    hedgeAfterMs = 6_000L,
                    attemptTimeoutMs = 70_000L,
                    // 1.0.119 [P0-2] — 종합 호출에도 domain·intent 를 명시
                    domain = TaskDomain.GENERAL,
                    intent = IntentKind.WORK,
                    onSwitch = { why -> set { it.copy(status = "종합 모델 전환: ${why.take(60)}", stageMood = Mood.CAUTIOUS) } },
                ) { item ->
                    set { it.copy(activeModel = item.modelId, stageMood = Mood.WORKING) }
                    val itemLocal = item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                        ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(item.providerId)?.baseUrl)
                    LlmRequest(
                        system = if (itemLocal) localChatSystem(goal)
                                 else DeepThink.synthSystem(agentName) + "\n\n" + ttsScript() + gemBlock() + memorySuffix(goal) + projectSuffix(),
                        user = DeepThink.synthUser(goal, opinions, context),
                        temperature = 0.45,
                        maxTokens = 8192,
                        json = false,
                    )
                }
                model = app.catalog.labelFor(reply.item)
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                finalText = clean
                mood = tagMood ?: Mood.COMPLETE
                status = "done"
            }
        } catch (e: TimeoutCancellationException) {
            finalText = "깊게 생각하기가 시간 안에 끝나지 않았어요. 질문을 짧게 나눠 다시 시도해 줘."
            mood = Mood.APOLOGETIC
            status = "failed"
        } catch (e: CancellationException) {
            finalText = "깊게 생각하기를 멈췄어요."
            mood = Mood.PAUSED
            status = "stopped"
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            mood = Mood.APOLOGETIC
            status = "failed"
        } catch (e: Exception) {
            finalText = "오류가 났어요: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            mood = Mood.APOLOGETIC
            status = "failed"
        } finally {
            finishDeepThink(finalText, status, model, startedAt, mood, opinions)
        }
    }

    private fun finishDeepThink(
        text: String, status: String, model: String, startedAt: Long, mood: Mood?, opinions: List<DeepOpinion>,
    ) {
        val clean = Prompt.stripMoodTags(Prompt.extractMoodTag(Prompt.stripJsonEnvelope(text)).first)
        // 1.0.29 — 채팅에는 화면용 본문(displayText)만, 음성은 숨은 대본(ttsScript)으로 읽는다
        val parts = VoiceTuning.splitDisplayAndScript(clean)
        val rawDisplay = BubbleTags.strip(Prompt.stripMoodTags(parts.displayText)).ifBlank { if (status == "done") "정리했어요." else "깊게 생각하지 못했어요." }
        // 1.0.99 — 실패에는 실제 원인 한 줄을 붙인다
        val failureCause = if (status == "failed") FailureNotice.causeOf(text, offline = runCatching { app.router.isOffline() }.getOrDefault(false)) else ""
        val display = if (status == "failed") FailureNotice.withCause(rawDisplay, failureCause) else rawDisplay
        val speech = parts.ttsScript.ifBlank { display }
        val endMood = mood ?: if (status == "done") Mood.COMPLETE else Mood.APOLOGETIC
        val now = System.currentTimeMillis()
        addChat(ChatItem(if (status == "done") Role.NEXUS else Role.SYSTEM, display, model = model, deepOpinions = opinions))
        if (status == "done") scheduleAiTitle(display)
        // 1.0.57 — 깊게 생각하기가 끝나면 새 사용자 정보를 기억에 자동 저장
        if (status == "done") scheduleMemoryExtract(display)
        completeRemote(RemoteOutcome(status == "done", display))
        set {
            it.copy(
                running = false, chatting = false, activeModel = "", typing = false,
                status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = status, finishedAt = now, lastFailureCause = failureCause,
                stageMood = null, responseMood = endMood, responseMoodAt = now,
            )
        }
        if (!isStaleBackgroundCall() && status != "stopped" && app.settings.voiceFeedback != "off") {
            // 1.0.49 — 최종 텍스트 전체를 통째로 1회 읽는다 (통화 중에만 550자 제한)
            val speechText = VoiceTuning.stripForSpeech(speech)
            val toSpeak = if (app.voiceCallActive) VoiceTuning.trimForSpeech(speechText, VoiceTuning.VOICE_CALL_MAX_CHARS) else speechText
            app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })
        }
    }

    /** 1.0.53 — AI 제목을 한 번만 요청하기 위한 방 ID 집합 (방마다 1회) */
    private val aiTitledSessions: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** 1.0.129 — 제목 생성 시도 횟수 (방마다 첫 시도 + 실패 시 2턴 이내 재시도 최대 [MAX_AI_TITLE_ATTEMPTS]회) */
    private val aiTitleAttempts = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private val MAX_AI_TITLE_ATTEMPTS = 3

    /**
     * 1.0.53 — 첫 턴의 AI 응답이 끝나면 비동기(화면·응답 속도에 영향 없음)로 가장 빠른 경량 AI 에게
     * 첫 질문 + 첫 답변 앞부분을 넘겨 10~24자 한국어 제목을 지어 대화방 제목을 바꾼다.
     *  - 자동 제목(autoTitle=true)인 방에만 갱신하고 사용자가 직접 바꾼 방은 건드리지 않는다.
     *  - 1.0.129 — maxTokens 28 → 120 (경량 모델 추론 토큰 여유) · 첫 요청이 실패·빈 응답·DegenerateTextGuard 걸림이면
     *    잠금을 풀어 다음 턴(사용자 메시지 2~3개 이내)에 최대 2회까지 다시 시도한다.
     */
    private fun scheduleAiTitle(answer: String) {
        val sid = callSessionId.get() ?: _activeSessionId.value ?: return
        if (sid <= 0L) return
        val cur = app.sessionStore.sessions.value.firstOrNull { it.id == sid } ?: return
        if (!cur.autoTitle) return
        val msgs = if (isStaleBackgroundCall()) cur.messages else _chat.value
        val firstUser = msgs.firstOrNull { it.role == Role.USER }?.text?.trim().orEmpty()
        if (firstUser.isEmpty()) return
        val userCount = msgs.count { it.role == Role.USER }
        val prevAttempts = aiTitleAttempts[sid] ?: 0
        if (prevAttempts >= MAX_AI_TITLE_ATTEMPTS) return
        // 첫 시도는 첫 턴(사용자 메시지 1개)에만, 실패 후 재시도는 2~3턴 이내에만
        if (prevAttempts == 0 && userCount != 1) return
        if (prevAttempts > 0 && userCount > 3) return
        if (!aiTitledSessions.add(sid)) return
        aiTitleAttempts[sid] = prevAttempts + 1
        val answerHead = answer.trim()
        app.appScope.launch(Dispatchers.IO) {
            var succeeded = false
            runCatching {
                if (app.router.isOffline()) return@runCatching
                val reply = app.router.complete(
                    hedgeAfterMs = 400L,
                    attemptTimeoutMs = 6_000L,
                    domain = TaskDomain.FAST,
                    intent = IntentKind.SMALL_TALK,
                ) {
                    LlmRequest(
                        system = ChatTitle.system(),
                        user = ChatTitle.user(firstUser, answerHead),
                        temperature = 0.2,
                        maxTokens = 120,
                        json = false,
                        fast = true,
                    )
                }
                if (DegenerateTextGuard.isDegenerate(reply.text)) return@runCatching
                val title = ChatTitle.sanitize(reply.text)
                if (title.isNotBlank()) {
                    app.sessionStore.applyAutoTitle(sid, title)
                    succeeded = true
                }
            }
            // 실패·빈 응답·퇴화 응답이면 잠금을 풀어 다음 턴에 다시 시도할 수 있게 한다
            if (!succeeded) aiTitledSessions.remove(sid)
        }
    }

    /**
     * 1.0.57 — 대화가 끝나면 백그라운드 경량 AI 로 이번 대화에서 새로 확인된 사용자 정보만 1~2줄 추출해 기억에 저장한다.
     *  - 기억 범위가 BASIC || FULL 일 때만 동작한다 (OFF · MANUAL_ONLY 는 자동 저장 안 함).
     *  - 이미 기억 목록에 있는 내용은 제외하고, BASIC 은 기본 신상·선호·말투 위주 / FULL 은 맥락까지 추출한다.
     *  - 오프라인·실패·빈 응답이면 조용히 넘어간다 (답변 속도에 영향 없음).
     */
    private fun scheduleMemoryExtract(answer: String) {
        val scope = app.settings.memoryScope
        if (!MemoryScope.autoExtracts(scope)) return
        // 1.0.107 — 채팅방 완전 격리: 자동 전역 기억 추출은 '채팅방 간 기억 공유'를 켰을 때만.
        //   기본(격리)에서는 명시적 "기억해줘"·remember 도구만 저장되고, 대화가 새 방으로 새어 나가지 않는다.
        if (!SessionIsolation.allowsAutoExtract(app.settings.crossChatMemory, scope)) return
        val sid = callSessionId.get() ?: _activeSessionId.value ?: -1L
        val msgs = if (isStaleBackgroundCall()) app.sessionStore.sessions.value.firstOrNull { it.id == sid }?.messages.orEmpty() else _chat.value
        val userText = msgs.lastOrNull { it.role == Role.USER }?.text?.trim().orEmpty()
        val ans = answer.trim()
        if (userText.length < 2 || ans.length < 2) return
        val existing = app.memory.items.value.map { it.text }
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                if (app.router.isOffline()) return@runCatching
                if (!MemoryScope.autoExtracts(app.settings.memoryScope)) return@runCatching
                if (!SessionIsolation.allowsAutoExtract(app.settings.crossChatMemory, app.settings.memoryScope)) return@runCatching
                val reply = app.router.complete(
                    hedgeAfterMs = 400L,
                    attemptTimeoutMs = 6_000L,
                    domain = TaskDomain.FAST,
                    intent = IntentKind.SMALL_TALK,
                ) {
                    LlmRequest(
                        system = Prompt.MEMORY_EXTRACT_SYSTEM,
                        user = Prompt.memoryExtractUser(scope, userText, ans, existing),
                        temperature = 0.1,
                        maxTokens = 160,
                        json = false,
                        fast = true,
                    )
                }
                val found = Prompt.parseMemoryExtract(reply.text, scope)
                if (found.isNotEmpty() && MemoryScope.autoExtracts(app.settings.memoryScope)) {
                    found.forEach { (text, category) -> app.memory.add(text, category) }
                }
            }
        }
    }

    private suspend fun finishChat(
        text: String, status: String, model: String, startedAt: Long, mood: Mood? = null,
        sources: List<WebSource> = emptyList(),
        /** 1.0.47 — 스트리밍 중 음성 동기화로 이미 읽었으면 끝난 뒤에 전체를 다시 읽지 않는다 */
        suppressSpeech: Boolean = false,
        /** 1.0.53 — streamText 스트리밍으로 이미 화면에 나온 답인지 (말풍선 재타이핑 방지) */
        streamed: Boolean = false,
        /** 1.0.73 — 통화 중 스트리밍 TTS 세션이 이 답변의 발화를 맡았는지 (이미 말을 시작했으면 say() 를 다시 부르지 않는다) */
        voiceStream: Boolean = false,
        /** 1.0.115 — 단일 글쓰기 박스(WRITING_BOX) 결과: splitBubbles 를 절대 타지 않고 카드 하나로 보여 준다 */
        writingBox: Boolean = false,
    ) {
        // 1.0.52 — 답을 받는 도중 인터넷이 끊겨도 보낸 메시지에 [재전송] 을 남긴다
        val lost = lostConnection(status, text)
        if (lost) markLastUserFailed()
        // 1.0.43 — [react:😂] 이모지 리액션 추출 + 표정·기분 태그 방어 스트립
        val (noReact, reacts) = Prompt.extractReacts(Prompt.stripJsonEnvelope(if (lost) OfflineChatPolicy.LOST_MESSAGE else text))
        val cleanRaw = InlineCommandParser.stripTags(Prompt.stripMoodTags(Prompt.extractMoodTag(noReact).first))
        // 1.0.29 — 채팅에는 화면용 본문만 저장·표시하고, 음성은 [tts_script] 대본을 읽는다
        val parts = VoiceTuning.splitDisplayAndScript(cleanRaw)
        // 1.0.59 — [react:...] 와 함께 'ㅇㅇ.', '응.', '네.' 같은 무의미한 메아리가 붙으면 텍스트를 비우고 리액션만 남긴다
        val displayText = Prompt.dropRedundantReactEcho(Prompt.stripMoodTags(parts.displayText), reacts)
            // 1.0.101 — 닫히지 않은 `{boxstart:…}` · 짝 없는 `{boxend}` 마커가 말풍선·음성에 원문으로 새지 않게 지운다
            .let { RichBlockParser.stripStrayBoxMarkers(it) }
        val onlyReaction = status == "done" && reacts.isNotEmpty() && displayText.isBlank()
        // 1.0.124 — 짧은 확인·추임새("ㅇ"·"?"·"ㅋㅋ" 등)에서 빈 응답/퇴화 응답이면 실패 문구 대신 자연스러운 짧은 답으로 폴백한다
        val lastUserText = roomMessages().lastOrNull { it.role == Role.USER }?.text.orEmpty()
        val shortReaction = ShortReplyGuard.isShortReaction(lastUserText)
        // 1.0.129 — 모든 최종 답변(일반 대화·학습·글쓰기·검색·단일 말풍선 포함)에서 <bubble> · </bubble> 잔여 태그를 100% 벗긴다
        val rawDisplay = BubbleTags.strip(displayText).ifBlank {
            if (onlyReaction) ""
            else if (status == "done" && shortReaction) ShortReplyGuard.naturalFallback(lastUserText)
            else if (status == "done") "네, 말해 줘."
            else "대화를 끝내지 못했어요."
        }
        // 1.0.99 — 실패에는 실제 원인 한 줄을 그대로 붙인다 (오프라인 상태 · 요청 시간 초과 · API 한도 초과(429) · 모델 응답 오류 …)
        val failureCause = if (status == "failed") FailureNotice.causeOf(text, offline = runCatching { app.router.isOffline() }.getOrDefault(false)) else ""
        val rawDisplaySafe = if (status == "failed") FailureNotice.withCause(rawDisplay, failureCause) else rawDisplay
        // 1.0.118 — 최종 안전망: 정상 완료된 답이라도 외계어·프롬프트 누출·반복 루프면 까끔한 안내로 대체
        val display = BubbleTags.strip(if (status == "done" && DegenerateTextGuard.isDegenerate(rawDisplaySafe)) {
            // 1.0.124 — 짧은 확인·추임새("ㅇ"·"?"·"ㅋㅋ")면 "지금 답이 제대로 만들어지지 않아서..." 대신 자연스러운 짧은 답으로 폴백
            if (shortReaction) ShortReplyGuard.naturalFallback(lastUserText) else DegenerateTextGuard.SAFE_FALLBACK_REPLY
        } else rawDisplaySafe)
        val speech = if (onlyReaction) "" else parts.ttsScript.ifBlank { display }.let { s -> if (DegenerateTextGuard.isDegenerate(s)) display else s }
        val endMood = mood ?: when (status) {
            "failed" -> Mood.APOLOGETIC
            "stopped" -> Mood.PAUSED
            else -> null
        }
        val now = System.currentTimeMillis()
        // 1.0.43 — AI가 이모지 리액션만 보냈으면 새 말풍선 없이 직전 사용자 말풍선에 반응만 붙인다
        if (reacts.isNotEmpty()) reactToLastUser(reacts)
        // 1.0.78 — TTS 지연 수리: 답이 정해지자마자 말부터 시작한다.
        //          말풍선 순차 표시(BUBBLE_DELAY_MS)·세션 저장·원격 완료·제목/기억 추출 같은 후처리보다 먼저 speaker.say() 를 호출한다.
        if (!isStaleBackgroundCall() && !suppressSpeech && status != "stopped" && speech.isNotBlank() && app.settings.voiceFeedback != "off" && !app.voiceWorkerTrack) {
            // 1.0.73 — 통화 중에는 스트림 발화가 이 답변을 맡았는지 먼저 확인한다 (첫 문장은 이미 말을 시작했을 수 있다)
            val voiceStreamHandled = if (voiceStream) runCatching { app.speaker.voiceStreamUpdate(text, final = true) }.getOrDefault(false) else false
            if (!voiceStreamHandled) {
                // 1.0.49 — 최종 확정 ttsScript 전체를 쪼개지 않고 통째로 1회 전달.
                //          (잘게 끊어 읽던 50자·250자 분할을 없앴다: 내용 누락 0 · 1,500자 이하 답변은 TTS 요청 1회)
                val speechText = VoiceTuning.stripForSpeech(speech)
                val toSpeak = if (app.voiceCallActive) VoiceTuning.trimForSpeech(speechText, VoiceTuning.VOICE_CALL_MAX_CHARS) else speechText
                app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })
            }
        } else if (voiceStream && (status == "stopped" || isStaleBackgroundCall() || suppressSpeech)) {
            // 1.0.73 — 중지·폐기된 통화 답변은 스트림 발화도 함께 멈춘다
            runCatching { app.speaker.stopVoiceStream() }
        }
        if (onlyReaction) {
            completeRemote(RemoteOutcome(true, reacts.joinToString(" ")))
        } else {
            // 1.0.36 — 피클식 친구 채팅: <bubble>…</bubble> 또는 --- 로 나뉜 여러 말풍선을 짧은 딜레이 간격으로 순차 전송
            // 1.0.115 — 단일 글쓰기 박스(WRITING_BOX)는 splitBubbles 를 절대 타지 않고 통째로 하나의 글쓰기 카드로 보여 준다
            val bubbles = if (status == "done" && !writingBox) Prompt.splitBubbles(display) else listOf(display)
            val role = if (status == "done") Role.NEXUS else Role.SYSTEM
            if (bubbles.size <= 1) {
                addChat(withThinking(ChatItem(if (status == "done") Role.NEXUS else Role.SYSTEM, display, model = model, sources = sources, streamed = streamed, thinkingFailed = status != "done", writingBox = writingBox)))
            } else {
                bubbles.forEachIndexed { idx, b ->
                    val last = idx == bubbles.lastIndex
                    val bubble = ChatItem(role, Prompt.stripMoodTags(b), model = model, sources = if (last) sources else emptyList(), streamed = streamed, thinkingFailed = status != "done", writingBox = writingBox)
                    // 1.0.89 — '생각 과정 · 완료' 카드가 본론 말풍선마다 똑같이 중복 표시되던 버그 수리:
                    //          thought(thinkingLog) 는 첫 번째 본론 말풍선에만 붙이고, 두 번째 이후 분할 말풍선은 비운다
                    addChat(if (idx == 0) withThinking(bubble) else bubble.copy(thinkingLog = ""))
                    if (!last) {
                        set { it.copy(typing = true) }
                        delay(BUBBLE_DELAY_MS)
                    }
                }
            }
            completeRemote(RemoteOutcome(status == "done", display))
        }
        // 1.0.59 — 선톡(혼잣말) 대기 시간은 마지막 AI 답변이 끝난 시점부터 센다 (답변 직후 1분 만에 재촉하지 않게)
        if (status == "done") lastUserActivityAt = System.currentTimeMillis()
        set {
            // 1.0.53 — 단순 대화에서는 사고과정(요청 정리·추론·단계)을 남기지 않는다 (복잡한 작업만 표시·보존)
            val complex = ThoughtPolicy.fromState(it)
            it.copy(
                streamText = "", running = false, chatting = false, activeModel = "", typing = false,
                status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = status, finishedAt = now, lastFailureCause = failureCause,
                stageMood = null, responseMood = endMood, responseMoodAt = now,
                thought = if (complex) it.thought else "",
                progress = if (complex) it.progress else "",
                steps = if (complex) it.steps else emptyList(),
                requestSummary = if (complex) it.requestSummary else "",
            )
        }
        // 1.0.112 — 답변(턴)이 완료되면 대화 기록을 디바운스 없이 즉시 클라우드에 올린다 (다른 기기 동기화 · 마지막 턴 유실 방지)
        runCatching { app.sync.onTurnFinished() }
        // 1.0.53 — 첫 답변이 끝나면 대화 요지로 AI 제목을 비동기 생성 (응답 속도에 영향 없음)
        if (status == "done" && !onlyReaction) scheduleAiTitle(display)
        // 1.0.57 — 일반·학습·글쓰기·검색 대화가 끝나면 백그라운드 경량 AI 로 새 사용자 정보를 기억에 자동 저장
        if (status == "done" && !onlyReaction) scheduleMemoryExtract(display)
        // 1.0.36 — 답하는 중에 연달아 보낸 메시지가 있으면 하나로 합쳐 이어서 응답한다 (방별 큐)
        if (status == "done") {
            val q = pendingFor()
            val merged = synchronized(q) {
                val list = q.toList()
                q.clear()
                list
            }
            if (merged.isNotEmpty()) {
                lastUserActivityAt = System.currentTimeMillis()
                val next = merged.joinToString("\n")
                if (isStaleBackgroundCall()) {
                    // 1.0.52 — 이 방을 보고 있지 않으면 화면을 건드리지 않고 이 방 안에서 이어 답한다
                    fastIntent = FastIntentRouter.classifyByRules(next)
                    runChat(next, buildConversationContext(next))
                } else start(next, emptyList(), echoUser = false)
            }
        }
    }

    // ─────────── 1.0.36: 피클식 친구 채팅 — 먼저 말 걸기 (혼잣말) ───────────

    /** 1.0.75 — 자동화가 시작되면 일반 채팅의 선톡(혼잣말)·타이머를 즉시 멈춘다 */
    fun onAutomationStarted() {
        cancelProactive()
        consecutiveProactiveCount = 0
        lastProactiveAt = 0L
        lastUserActivityAt = System.currentTimeMillis()
    }

    /** 1.0.75 — 자동화가 끝나도 일반 채팅 AI 가 끼어들지 않게 선톡을 취소하고 대기 시간을 지금으로 되돌린다 */
    fun onAutomationFinished() {
        cancelProactive()
        consecutiveProactiveCount = 0
        lastProactiveAt = 0L
        lastUserActivityAt = System.currentTimeMillis()
    }

    /**
     * 앱이 켜져 있고 사용자가 45~90초 조용하면 현재 대화 맥락을 이어 AI가 가볍게 먼저 말을 건다.
     * 홈 화면이 주기적으로 호출한다. 설정 [Settings.proactiveChat] 으로 끌 수 있다.
     */
    fun maybeProactiveNudge() {
        val s = app.settings
        if (!s.proactiveChat) return
        // 1.0.75 — 자동화가 돌거나 보고 있는 방이 자동화 대화방(mode="team")이면 일반 채팅 AI 는 절대 끼어들지 않는다
        if (!AutomationChatGuard.proactiveAllowed(app.team.isAnyRunning(), currentSession()?.mode)) return
        val st = _state.value
        if (st.running) return
        val now = System.currentTimeMillis()
        val base = maxOf(lastUserActivityAt, lastProactiveAt)
        val threshold = ProactiveChat.thresholdFor(_chat.value.size)
        val cooldown = lastProactiveAt > 0L && now - lastProactiveAt < ProactiveChat.COOLDOWN_MS
        val lastWasUser = _chat.value.lastOrNull()?.role == Role.USER
        // 1.0.41 — 빈 채팅/새 채팅에서는 혼잣말 금지 · 연속 혼잣말 최대 1회
        val userCount = _chat.value.count { it.role == Role.USER }
        if (!ProactiveChat.shouldNudge(
                enabled = true, running = st.running, idleMs = now - base,
                thresholdMs = threshold, lastWasUser = lastWasUser, cooldownActive = cooldown,
                userMessageCount = userCount, consecutiveProactive = consecutiveProactiveCount,
            )
        ) return
        // 1.0.41 — 지금 대화방 ID 를 붙잡아 두고, 응답이 돌아왔을 때 그대로인지 확인한다
        val targetSid = _activeSessionId.value
        // 1.0.107 — 선톡도 그 방의 온라인/로컬 상태를 그대로 따른다 (로컬 전용 방에서 온라인 Gemini 가 선톡하고
        //           다음 '어' 는 로컬 Gemma 가 받는 불일치를 막는다)
        val targetLocalOnly = currentSession()?.isLocalOnly == true || currentLocalOnly
        val claimed = synchronized(proactiveLock) {
            if (now - lastProactiveAt < ProactiveChat.COOLDOWN_MS && lastProactiveAt > 0L) false
            else { lastProactiveAt = now; true }
        }
        if (!claimed) return
        cancelProactive()
        proactiveJob = app.appScope.launch { runProactiveNudge(targetSid, targetLocalOnly) }
    }

    /** 가볍게 먼저 말 거는 한마디를 생성해 채팅에 띄운다 (말소리 없이 조용히) */
    private suspend fun runProactiveNudge(targetSid: Long?, localRoom: Boolean = false) {
        var text = ""
        var model = ""
        var mood: Mood? = null
        try {
            withTimeout(25_000L) {
                // 1.0.61 — 맥락 파악이 안정적인 일반 대화(FAST + SMALL_TALK 정렬) 모델을 타게 한다
                //          (기존 TaskDomain.WRITING 은 llama·groq 오픈소스 모델로 쏠려 "아직도 팝콘 기다리는 중이야?" 같은 눈치 없는 선톡을 만들었다)
                // 1.0.107 — 매 선톡 직전 단일 네트워크 판정 + 방 모드 일치 + 전역 기억 금지(현재 방 최근 턴만)
                val offlineNow = !app.router.refreshOnline()
                val localTurn = localRoom || offlineNow
                // 전역 기억 금지: allowGlobalMemory = false 로 SessionIsolation 게이트를 우회하지 않는다
                val proactiveSystem = if (localTurn) localChatSystem("", allowGlobalMemory = false)
                    else chatSystem(false, "", allowGlobalMemory = false)
                val reply = app.router.complete(
                    hedgeAfterMs = if (localTurn) -1L else 6_000L,
                    attemptTimeoutMs = if (localTurn) 300_000L else 20_000L,
                    domain = TaskDomain.FAST,
                    localOnly = localTurn,
                    intent = IntentKind.SMALL_TALK,
                ) { item ->
                    LlmRequest(
                        system = proactiveSystem + "\n\n" + ProactiveChat.system(app.settings.agentNameOr()),
                        user = ProactiveChat.user(ConversationMemory.proactiveContext(conversationTurns(), conversationTurnTimes())),
                        temperature = 0.85,
                        maxTokens = 300,
                        json = false,
                    )
                }
                val (clean, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text))
                text = Prompt.stripMoodTags(VoiceTuning.splitDisplayAndScript(clean).displayText.trim())
                mood = tagMood ?: Mood.INTERESTED
                model = app.catalog.labelFor(reply.item)
            }
        } catch (e: CancellationException) {
            return
        } catch (e: Exception) {
            return
        }
        // 1.0.41 — 응답이 오는 사이 대화방이 바뀌었거나 새 작업이 시작됐으면 결과를 완전히 버린다
        if (ProactiveChat.isStale(targetSid, _activeSessionId.value, _state.value.running)) {
            resetProactiveClaim()
            return
        }
        // 1.0.41 — 빈 채팅에는 절대 올리지 않는다 · 연속 혼잣말은 1회까지만
        if (_chat.value.count { it.role == Role.USER } == 0) { resetProactiveClaim(); return }
        if (consecutiveProactiveCount >= ProactiveChat.MAX_CONSECUTIVE) return
        // 1.0.59 — 굳이 말을 걸 내용이 없으면 모델이 SKIP 이라고 답한다 · 그때는 아무 메시지도 올리지 않는다
        if (text.trim().trimEnd('.', '!').equals("SKIP", ignoreCase = true)) return
        if (text.isNotBlank()) {
            // 1.0.75 — 혼잣말도 피클·카톡처럼 짧은 말풍선 여러 개로 끊어 보낸다 (훈계조 장문 1문단 금지)
            val bubbles = ProactiveChat.clampBubbles(text)
            if (bubbles.isEmpty()) return
            lastUserActivityAt = System.currentTimeMillis()
            consecutiveProactiveCount++
            bubbles.forEachIndexed { idx, b ->
                addChat(ChatItem(Role.NEXUS, b, model = model))
                if (idx != bubbles.lastIndex) {
                    set { it.copy(typing = true) }
                    delay(BUBBLE_DELAY_MS)
                    set { it.copy(typing = false) }
                }
            }
            val at = System.currentTimeMillis()
            set { it.copy(responseMood = mood, responseMoodAt = at) }
        }
    }

    /** 1.0.111 — 버려진 선톡이라도 쿨다운을 풀지 않는다 (대화방 전환·빈 채팅으로 다시 터지는 폭주 차단) */
    private fun resetProactiveClaim() {
        synchronized(proactiveLock) { lastProactiveAt = System.currentTimeMillis() }
    }

    // ─────────── 다른 기기에서 받은 원격 명령 ───────────

    /**
     * 원격 명령을 일반 작업처럼 실행하고, 끝나면 결과 문장을 돌려준다.
     * 호출한 쪽(FirebaseSync)은 반환값을 nexus_commands 문서에 기록한다.
     */
    suspend fun runRemote(prompt: String): RemoteOutcome {
        val goal = prompt.trim()
        if (goal.isEmpty()) return RemoteOutcome(false, "빈 명령을 받았습니다.")
        // 1.0.80 — 수신 측 직접 잠금해제 패스트패스: 원격 명령으로 잠금해제가 들어오면 AI 루프 없이 즉시 prepareScreen
        if (LockUnlockCommand.isUnlockCommand(goal)) {
            val now = System.currentTimeMillis()
            addChat(ChatItem(Role.SYSTEM, "다른 기기에서 받은 원격 명령: $goal"))
            addChat(ChatItem(Role.USER, goal))
            app.speaker.stop()
            val msg = runUnlockFastPath()
            addChat(ChatItem(Role.NEXUS, msg, model = "원격 잠금해제"))
            _state.value = AgentState(
                running = false, goal = goal, status = "완료", lastStatus = "done",
                startedAt = now, finishedAt = now, responseMood = Mood.COMPLETE, responseMoodAt = now,
            )
            return RemoteOutcome(DeviceTools.isLocked(app).not(), msg)
        }
        val conversation = buildConversationContext(goal)
        val d = CompletableDeferred<RemoteOutcome>()
        remoteWaiter = d
        addChat(ChatItem(Role.SYSTEM, "다른 기기에서 받은 원격 명령: $goal"))
        addChat(ChatItem(Role.USER, goal))
        app.speaker.stop()
        lastWasTask = true
        val maxSteps = app.settings.maxSteps
        _state.value = AgentState(
            running = true, goal = goal, maxSteps = maxSteps, status = "원격 명령을 분석하는 중",
            startedAt = System.currentTimeMillis(), requestSummary = goal.lineSequence().firstOrNull().orEmpty().take(120),
            stageMood = Mood.THINKING,
        )
        job = launchSessionWork(_activeSessionId.value ?: -1L, "작업 실행 중…") { run(goal, conversation, maxSteps) }
        return withTimeoutOrNull(20 * 60_000L) { d.await() }
            ?: RemoteOutcome(false, "원격 명령이 시간 안에 끝나지 않았습니다.")
    }

    private fun completeRemote(outcome: RemoteOutcome) {
        val w = remoteWaiter ?: return
        remoteWaiter = null
        if (w.isActive) w.complete(outcome)
    }

    /** 다른 기기로 원격 명령을 보내고 진행 상황을 상태 카드에 실시간으로 표시한다 */
    private suspend fun runRemoteSend(target: DeviceInfo, prompt: String) {
        val startedAt = System.currentTimeMillis()
        val label = "원격 · ${target.deviceName}"
        var answer = ""
        var ok = false
        var status = "failed"
        try {
            val info = app.sync.sendRemoteCommand(target, prompt) { c ->
                val line = when (c.status) {
                    "pending" -> "${target.deviceName} 응답을 기다리는 중…"
                    "running" -> "${target.deviceName} 실행 중: " + c.progress.ifBlank { "명령을 실행하는 중" }
                    else -> c.status
                }
                set { it.copy(status = line.take(160), progress = c.progress.take(120)) }
            }
            answer = info.resultText.ifBlank { "대상 기기에서 결과를 받지 못했어." }
            ok = info.status == "done"
            status = if (ok) "done" else "failed"
        } catch (e: CancellationException) {
            status = "stopped"
            answer = "원격 명령을 취소했어."
            throw e
        } catch (e: Exception) {
            answer = "원격 명령 전송 실패: ${e.message?.take(200)}"
        } finally {
            val text = VoiceTuning.splitDisplayAndScript(answer.ifBlank { "원격 명령 결과가 없습니다." }).displayText
            addChat(ChatItem(if (ok) Role.NEXUS else Role.SYSTEM, "원격 · ${target.deviceName}: $text", model = label))
            val end = System.currentTimeMillis()
            runCatching {
                app.history.add(
                    TaskRecord(
                        end, "원격 · ${target.deviceName}: $prompt", text, status,
                        listOf(
                            StepLog(
                                1, "원격 명령을 보냄", "remote_send",
                                JSONObject().put("target", target.deviceName).put("prompt", prompt).toString(),
                                text.take(200), label, end - startedAt, ok,
                            )
                        ),
                        startedAt, end,
                    )
                )
            }
            set {
                it.copy(
                    running = false, status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                    lastStatus = status, finishedAt = end, progress = "",
                    stageMood = null,
                    responseMood = if (status == "done") Mood.COMPLETE else Mood.APOLOGETIC, responseMoodAt = end,
                )
            }
            if (!isStaleBackgroundCall() && status != "stopped" && app.settings.voiceFeedback != "off") {
                app.speaker.say(text.take(600), flush = true)
            }
        }
    }

    // ─────────── 1.0.23 — 예약 작업 백그라운드 실행 ───────────

    /**
     * 예약 시간이 되면 불린다. 현재 보고 있는 대화방은 그대로 두고
     * '예약 · 제목' 대화방에 요청과 결과를 남긴 뒤, 결과 문장을 돌려준다.
     */
    suspend fun runSchedule(s: Schedule): String {
        val goal = s.prompt.trim().ifEmpty { s.title }
        val name = app.settings.agentNameOr()
        val now = System.currentTimeMillis()
        var answer = ""
        var modelLabel = ""
        var sources: List<WebSource> = emptyList()
        try {
            withTimeout(3 * 60_000L) {
                app.router.prewarm()
                val pluginData = runCatching { pluginContext(goal) }.getOrDefault("")
                if (WebAnswer.needsSearch(goal) && app.plugins.isEnabled("web_search")) {
                    // 1.0.25 — 예약 실행 조사도 같은 기준(Tavily/Brave 우선 + 10개 검색 + 5개 페이지 병렬 + 5500자 + WebView 폴백 + 8192토큰)
                    val bundle = runCatching {
                        WebTools.searchSmart(
                            app.http, goal, 10,
                            tavilyKey = app.secure.get(WebTools.KEY_TAVILY), braveKey = app.secure.get(WebTools.KEY_BRAVE),
                            serperKey = app.secure.get(WebTools.KEY_SERPER), serpApiKey = app.secure.get(WebTools.KEY_SERPAPI),
                            naverId = app.secure.get(WebTools.KEY_NAVER_ID), naverSecret = app.secure.get(WebTools.KEY_NAVER_SECRET),
                        )
                    }
                        .getOrDefault(WebTools.SearchBundle(emptyList()))
                    val hits = bundle.sources
                    sources = hits.mapIndexed { i, h -> WebSource(i + 1, h.title, h.url, h.snippet) }
                    val pages: List<Pair<WebSource, String>> = if (sources.isEmpty()) emptyList() else coroutineScope {
                        sources.take(5).map { src ->
                            async {
                                val pre = bundle.rawByUrl[src.url]?.trim()?.takeIf { it.length > 300 }
                                src to (pre ?: runCatching { WebTools.fetch(app.http, src.url, WebAnswer.PAGE_EXCERPT_CHARS, webView = ::webViewFetch) }.getOrElse { "" })
                            }
                        }.awaitAll()
                    }.filter { it.second.isNotBlank() }
                    val user = if (sources.isEmpty()) buildChatUser(goal, "", pluginData = pluginData)
                    else WebAnswer.searchUser(goal, sources, pages)
                    val sysOnline = (if (sources.isEmpty()) chatSystem(false) else WebAnswer.searchSystem(name, app.settings.personalityInstruction())) + projectSuffix()
                    // 1.0.119 [P0-2] — 예약 실행에도 domain·intent 를 명시하고, 로컬이 선택되면 localChatSystem 을 쓴다
                    val reply = app.router.complete(hedgeAfterMs = 6_000L, attemptTimeoutMs = 90_000L, domain = TaskDomain.GENERAL, intent = IntentKind.WORK) { item ->
                        val itemLocal = item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                            ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(item.providerId)?.baseUrl)
                        LlmRequest(
                            system = if (itemLocal) localChatSystem(goal) else sysOnline,
                            user = if (itemLocal) buildChatUser(goal, "", pluginData = pluginData) else user,
                            temperature = 0.4, maxTokens = 8192, json = false,
                        )
                    }
                    modelLabel = app.catalog.labelFor(reply.item)
                    answer = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text)).first
                } else {
                    val user = buildString {
                        if (pluginData.isNotBlank()) append("# 플러그인 자료 (실시간 참고 자료)\n").append(pluginData.take(4000)).append("\n\n")
                        append("사용자: ").append(goal)
                        append("\n\n(예약 실행 결과다. 사용자에게 전할 답변을 한국어로 정리하라. 대화방에 저장된다.)")
                    }
                    // 1.0.119 [P0-2] — domain·intent 명시 + 로컬 선택 시 localChatSystem 사용
                    val reply = app.router.complete(hedgeAfterMs = 6_000L, attemptTimeoutMs = 40_000L, domain = TaskDomain.GENERAL, intent = IntentKind.WORK) { item ->
                        val itemLocal = item.providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
                            ModelRoutePlanner.isLocalBaseUrl(app.catalog.provider(item.providerId)?.baseUrl)
                        val sys = if (itemLocal) localChatSystem(goal) else chatSystem(false)
                        val finalUser = if (itemLocal) "사용자: " + goal + "\n\n(예약 실행 결과다. 사용자에게 전할 답변을 한국어로 정리하라. 대화방에 저장된다.)" else user
                        LlmRequest(system = sys, user = finalUser, temperature = 0.6, maxTokens = 1200, json = false)
                    }
                    modelLabel = app.catalog.labelFor(reply.item)
                    answer = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(reply.text)).first
                }
            }
            if (answer.isBlank()) answer = "예약 작업을 실행했어요."
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            answer = "실패: ${e.message ?: "AI 모델을 호출하지 못했어요"}"
        } catch (e: TimeoutCancellationException) {
            answer = "실패: 예약 작업이 시간 안에 끝나지 않았어요."
        } catch (e: Exception) {
            answer = "실패: ${e.javaClass.simpleName} ${e.message.orEmpty()}".take(300)
        }
        val display = VoiceTuning.splitDisplayAndScript(answer).displayText.ifBlank { "예약 작업을 실행했어요." }
        val timeLabel = ScheduleMath.timeText(s)
        runCatching {
            app.sessionStore.createBackground(
                listOf(
                    ChatItem(Role.USER, goal, time = now, files = listOf("예약 $timeLabel")),
                    ChatItem(Role.NEXUS, display, time = now + 1, model = modelLabel, sources = sources),
                ),
                title = "예약 · ${s.title}".take(60),
                now = now,
            )
        }
        return display
    }

    companion object {
        // ── 1.0.36 — 아스트라 스카이다이브급 고속 화면 조작 튜닝 상수 ──
        /** 화면 조작 스텝의 hedge 지연 (12초 → 3.5초 → 1.2초 → 1.0.90 0.4초): 0.4초 안에 답이 없으면 즉시 다음 초고속 모델과 경주) */
        const val FAST_STEP_HEDGE_MS = 400L
        /** 1.0.90 — 화면 조작 스텝 시도 타임아웃: 일반 8초 · 비전 캡처 동반 12초 (75초까지 기다리지 않는다) */
        const val FAST_STEP_TIMEOUT_MS = 8_000L
        const val FAST_STEP_VISION_TIMEOUT_MS = 12_000L
        /** 1.0.54 — 계획 스텝 응답이 이 시간 안에 오면 그 모델을 sticky 로 유지한다. 1.8초 넘게 걸린 모델은 다음 스텝에서 더 빠른 모델을 다시 고른다 */
        const val SCREEN_STICKY_FAST_MS = 1_800L
        /** 1.0.54 — 계획의 라벨 타겟이 화면에 나타날 때까지 짧게 기다리는 최대 시간 (1.0.85 — 2000ms → 400ms: 화면 변화 감지 즉시 다음 스텝) */
        const val PLAN_LABEL_WAIT_MS = 400L
        /** 1.0.62 — 화면 조작 묶음 중간 idle 대기 상한 (220ms → 120ms, Freefall 스타일) */
        const val SCREEN_MID_IDLE_MAX_MS = 120L
        /** 1.0.62 — 화면 조작 스텝 뒤 idle 대기 상한 (450ms → 250ms, Freefall 스타일) */
        const val SCREEN_STEP_IDLE_MAX_MS = 250L
        /** 경량 Set-of-Mark 캡처 최대 변 (1280 → 960 → 1.0.96 1080: 작은 아이콘·글자가 뭉개져 좌표가 어긋나던 현상 완화) */
        const val FAST_SHOT_MAX_DIM = 1080
        /** 경량 캡처 JPEG 품질 (70 → 55 → 1.0.96 62: 작은 아이콘 선명도 보호) */
        const val FAST_SHOT_QUALITY = 62
        /** 화면 조작 JSON 응답 최대 토큰 (1.0.90 — 1024 → 320: 가장 빠른 AI 가 0.3~0.5초 안에 {reason, action} JSON 만 뱉게 한다) */
        const val FAST_ACTION_MAX_TOKENS = 320
        /** 1.0.119 [P1-4] — 잘림·JSON 파싱 실패 시 done.answer 최종 답변까지 끝까지 받는 재요청 한도 (320 → 4096) */
        const val FAST_ACTION_RETRY_MAX_TOKENS = 4096

        /** 1.0.119 — [P2] 백그라운드 웹 결과를 자를 때 잘라냈다는 사실과 원래 글자 수를 명시한다 */
        fun clipNote(text: String, limit: Int): String =
            if (text.length <= limit) text
            else text.take(limit) + "\n…(이하 생략, 총 ${text.length}자)"
        /** 앱 전환 뒤 화면이 바뀌길 기다리는 최대 폴링 (900ms → 350ms) */
        const val SCREEN_SWITCH_WAIT_MAX_MS = 350L
        /** 화면 전환 폴링 간격 (120ms → 60ms → 1.0.121 초고속 클릭 패치 25ms) */
        const val SCREEN_SWITCH_WAIT_STEP_MS = 25L
        /** 1.0.62 — 배치 실행 뒤 idle 대기 (50ms → 30ms) */
        const val SCREEN_IDLE_WAIT_MS = 30L
        /** 연속 동작(MAX_BATCH) 사이 대기 상한 (settleMs 200ms → 80ms → 1.0.121 초고속 클릭 패치 30ms) */
        const val FAST_BATCH_SETTLE_MAX_MS = 30L
        /** 1.0.52 — "10번 눌러" 처럼 같은 곳을 이어 누를 때의 간격 (35ms → 1.0.121 초고속 클릭 패치 10ms) */
        const val FAST_TAP_GAP_MS = 10L
        /** 1.0.36 — QA 비판적 검수·수정 최대 라운드 */
        const val MAX_QA_ROUNDS = 2
        /** 1.0.36 — 도구 미호출 거짓 완료 보고 재시도 최대 횟수 */
        const val MAX_FALSE_DONE_GUARDS = 2
        /** 1.0.36 — 여러 말풍선 순차 전송 간격 (280ms) */
        const val BUBBLE_DELAY_MS = 280L
        /** 1.0.80 — 클로드식 사고 과정 로그 최대 길이 */
        const val THINKING_LOG_MAX_CHARS = 4000
        /** 1.0.43 — 간단한 일상 대화 초고속 패스트트랙: 짧은 입력은 FAST 모델로 즉시 답한다 */
        const val QUICK_HEDGE_MS = 2_500L
        /** 1.0.58 — 짧은 질문이라도 말이 중간에 잘리지 않게 600 → 1,200 */
        const val QUICK_MAX_TOKENS = 1200
        /** 1.0.73 — 통화 중 초고속 패스트트랙: 빠른 헷지(1.8초) · 최근 6턴만
         *  1.0.119 [P1-3] — 220토큰에서 문장이 잘리던 문제 수리: 현실적인 600토큰(이미지 동반 800)으로 상향 */
        const val VOICE_FAST_HEDGE_MS = 1_800L
        const val VOICE_FAST_MAX_TOKENS = 600
        const val VOICE_VISION_MAX_TOKENS = 800
        const val VOICE_FAST_HISTORY_TURNS = 6
        /** 1.0.47 — 코딩 코드 작성·수정 호출의 헷지 지연: 6초 → 28초 (진짜 코딩 전문 AI 가 긴 완성본을 끝까지 쓰게 한다) */
        const val CODING_HEDGE_MS = 28_000L
        /** 1.0.52 — 코드 작성 스트리밍: 12초 안에 쓰기 시작하지 않으면 다음 코딩 AI 도 함께 부른다 */
        val CODING_TIMING = com.nexus.agent.ai.StreamRaceTiming(
            hedgeMs = 12_000L, nextHedgeMs = 12_000L, maxParallel = 2, firstTokenTimeoutMs = 100_000L, totalMs = 360_000L,
        )
        /** 1.0.52 — 심층리서치에서 본문까지 읽는 웹 페이지 수 */
        const val DEEP_READ_PAGES = 10
        /** 보고서를 자료와 대조하고 고치는 데 쓰는 최대 시간 */
        const val REPORT_CHECK_MS = 180_000L
        /** 1.0.120 — 코딩 작업 시간 제한 해제 (15분 → 무제한): 사용자가 정지 버튼을 누를 때까지 계속한다 */
        const val CODING_LIMIT_MS = Long.MAX_VALUE
        /** 이 시간이 지나면 검수를 더 시작하지 않고 지금까지의 완성본을 준다 */
        const val CODING_QA_UNTIL_MS = 7 * 60_000L

        /** 이 말들이 있으면 화면 조작·기기 제어·웹 검색·파일·일정·알람이 필요한 작업으로 본다. */
        private val chatActionWords = listOf(
            // 화면·기기
            "화면", "앱", "어플", "설정", "기기", "태블릿", "알람", "타이머", "일정", "캘린더", "리마인더",
            "파일", "폴더", "다운로드", "저장", "사진", "캡처", "스크린샷", "배터리", "와이파이", "블루투스", "볼륨", "밝기", "잠금",
            // 화면 조작
            "눌러", "누르", "클릭", "탭해", "스크롤", "열어", "실행해", "실행시켜", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "끄고", "재생", "틀어", "일시정지",
            "봐줘", "봐 줘", "봐봐", "보여줘", "보여 줘", "들어가", "해줘", "바꿔", "확인해", "꺼", "켜", "뒤로", "홈", "다음",
            "멈춰", "다시", "설치", "지워", "찾아", "정리", "만들",
            // 웹·검색
            "검색", "조사", "찾아줘", "찾아봐", "알아봐", "뉴스", "기사", "사이트", "페이지", "링크", "유튜브", "크롬", "네이버", "웹", "인터넷",
            // 전송·작성·등록
            "보내", "전송", "문자", "카톡", "메시지", "댓글", "게시", "업로드", "등록", "올려", "예약", "주문", "결제", "구매", "송금", "삭제", "지워",
            "작성", "써줘", "적어줘", "메모해", "메모장", "기억해", "리마인드",
            // 실시간 정보 (검색이 필요)
            "날씨", "환율", "주가", "실시간", "최신",
        )
        private val chatActionAscii = listOf(
            "open", "click", "tap", "scroll", "search", "play", "send", "delete", "remove", "upload", "download",
            "timer", "alarm", "weather", "news",
        )
        private val chatActionPatterns = listOf(
            Regex("https?://", RegexOption.IGNORE_CASE),
            Regex("www\\.", RegexOption.IGNORE_CASE),
            Regex("[A-Za-z]:\\\\"),
            Regex("[/\\\\][\\w.-]+\\.[A-Za-z0-9]{2,}"),
            Regex("\\.(apk|pdf|txt|docx?|xlsx?|pptx?|zip|png|jpe?g|mp3|mp4)\\b", RegexOption.IGNORE_CASE),
        )

        /**
         * 화면 조작·기기 제어·웹 검색/파일/일정/알람이 전혀 필요 없는 순수 대화인가.
         * 인사(안녕), 감사(고마워), 잡담(뭐해), 일반 지식 질문/설명만 true. 작업 의도가 조금이라도 보이면 false.
         */
        fun isPureChat(goal: String): Boolean {
            val t = goal.trim()
            if (t.isEmpty()) return false
            // 1.0.24 — 예약 요청은 인사·잡담이 아니라 에이전트 도구(create/list/delete_schedule)로 보낸다
            if (ScheduleTools.isScheduleRequest(t)) return false
            val lower = t.lowercase()
            if (chatActionWords.any { lower.contains(it) }) return false
            if (chatActionAscii.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(lower) }) return false
            if (chatActionPatterns.any { it.containsMatchIn(t) }) return false
            return true
        }

        /**
         * 작업 단계들을 한 줄 맥락으로 요약한다: "[실행: open_app(유튜브) → click(3)]".
         * 모델이 바뀐 다음 턴에도 방금 어떤 앱·화면을 조작했는지 이어서 알 수 있게 한다.
         */
        fun summarizeActions(steps: List<StepLog>, max: Int = 8): String {
            val useful = steps.filter { it.ok && it.action !in setOf("형식오류", "거절", "답변") }
            if (useful.isEmpty()) return ""
            val parts = useful.takeLast(max).map { s ->
                val arg = shortArg(s.args)
                if (arg.isBlank()) s.action else "${s.action}($arg)"
            }
            return "[실행: " + parts.joinToString(" → ") + "]"
        }

        private fun shortArg(argsJson: String): String {
            val t = argsJson.trim()
            if (t.isEmpty()) return ""
            val o = runCatching { JSONObject(t) }.getOrNull()
            if (o != null) {
                val keys = listOf(
                    "text", "query", "q", "name", "app", "package", "title", "url", "link",
                    "direction", "folder", "path", "id", "hour", "seconds", "ms", "reason", "question",
                )
                for (k in keys) {
                    val v = o.optString(k).trim()
                    if (v.isNotBlank() && v != "null") return v.replace(Regex("\\s+"), " ").take(24)
                }
                return ""
            }
            // 빠른 처리 로그(OpenApp(name=유튜브))처럼 JSON 이 아니면 괄호 안 값만 짧게
            val inner = Regex("\\(([^)]*)\\)").find(t)?.groupValues?.get(1) ?: return ""
            val v = inner.substringAfterLast('=').trim()
            return if (v.isBlank() || v == "null") "" else v.replace(Regex("\\s+"), " ").take(24)
        }
    }

    private val continuationWords = listOf(
        "계속", "이어서", "이어", "그다음", "그 다음", "다음 거", "다음거", "거기서", "거기", "그거", "그걸", "저거", "그 화면",
        "아까 거", "아까", "방금 거", "방금", "다시 해", "다시", "한 번 더", "한번 더", "한번더", "더 해",
    )

    /** 직전 작업의 이어 가기(예: "그거 눌러", "계속")라면 대화가 아니라 작업으로 넘긴다. */
    private fun looksLikeContinuation(goal: String): Boolean {
        val t = goal.trim()
        return t.length <= 20 && continuationWords.any { t.contains(it) }
    }

    // ─────────── 실행 루프 ───────────

    /** 같은 요청이 다시 오면 알아보기 위한 열쇠. 읽기 도구와 되돌리기 어려운 도구만 다룬다. */
    private fun dedupeKey(a: AgentAction): String? {
        val g = a.args
        fun f(k: String) = g.optString(k).trim().lowercase().replace(Regex("\\s+"), " ")
        return when (a.name) {
            "search_web" -> "search|" + f("query").ifBlank { f("q") }
            "fetch_page" -> "fetch|" + (g.optJSONArray("urls")?.toString() ?: f("url"))
            "read_file" -> "read|" + f("path") + "|" + f("pages")
            "list_files" -> "list|" + f("folder") + "|" + f("ext") + "|" + f("offset") + "|" + f("limit")
            // 1.0.118 — 설치 앱 목록 조회 (open_app 실패 시 후보·전체 목록 확인용)
            "list_apps" -> "apps|" + f("query").ifBlank { f("q") }.ifBlank { f("name") }.ifBlank { f("filter") }
            "read_calendar" -> "cal|" + f("start") + "|" + f("days")
            "add_event" -> "event|" + f("title") + "|" + f("start")
            "set_alarm" -> "alarm|" + f("hour") + ":" + f("minute")
            "set_timer" -> "timer|" + f("seconds") + "|" + f("minutes")
            "save_file" -> "save|" + f("name") + "|" + g.optString("content").hashCode()
            "save_docx" -> "docx|" + f("name") + "|" + f("title") + "|" + g.optString("content").hashCode()
            "save_pdf" -> "pdf|" + f("name") + "|" + f("title") + "|" + g.optString("content").hashCode() + "|" + f("minpages") + f("targetpages")
            "remember" -> "remember|" + f("text")
            "get_weather" -> "weather|" + f("place") + "|" + f("city")
            "github" -> "github|" + f("query") + "|" + f("repo")
            "create_schedule" -> "sched|" + f("title") + "|" + f("prompt") + "|" + f("hour") + ":" + f("minute") + "|" + f("repeat") + "|" + f("date") + f("day")
            "list_schedules" -> "schedlist|"
            "delete_schedule" -> "scheddel|" + f("id") + "|" + f("query") + f("title")
            else -> null
        }
    }

    /** 1.0.81 — 한 번에 이어 쓸 최대 장수 (모델 출력 한도 안에서 안정적으로) */
    private val MAX_EXPORT_PAGES_PER_CALL = 2

    private val readOnlyTools = setOf("search_web", "fetch_page", "read_file", "list_files", "list_apps", "read_calendar", "get_weather", "github", "search_contacts", "get_location", "read_clipboard", "list_schedules")

    private class Fast(val answer: String, val log: StepLog)

    /** AI 없이 바로 처리할 수 있는 간단한 명령 */
    private suspend fun runFast(cmd: FastPath.Cmd): Fast? {
        val ctx = NexusAccessibilityService.instance ?: app
        val t0 = System.currentTimeMillis()
        val (ok, msg, answer) = when (cmd) {
            is FastPath.Cmd.OpenApp -> {
                val entry = DeviceTools.findAppStrict(ctx, cmd.name) ?: return null
                val (ok, msg) = DeviceTools.launchApp(ctx, entry)
                Triple(ok, msg, "${entry.label} 열었어요.")
            }
            is FastPath.Cmd.Timer -> {
                val (ok, msg) = DeviceTools.setTimer(ctx, cmd.seconds, "")
                val m = cmd.seconds / 60; val sec = cmd.seconds % 60
                Triple(ok, msg, (if (m > 0) "${m}분 " else "") + (if (sec > 0) "${sec}초 " else "") + "타이머를 시작했어요.")
            }
            is FastPath.Cmd.Alarm -> {
                val (ok, msg) = DeviceTools.setAlarm(ctx, cmd.hour, cmd.minute, "")
                val ampm = if (cmd.hour < 12) "오전" else "오후"
                val h12 = (cmd.hour % 12).let { if (it == 0) 12 else it }
                Triple(ok, msg, "$ampm ${h12}시" + (if (cmd.minute > 0) " ${cmd.minute}분" else "") + " 알람을 맞췄어요.")
            }
            is FastPath.Cmd.Search -> {
                val (ok, msg) = DeviceTools.openSearch(ctx, cmd.target, cmd.query)
                Triple(ok, msg, "${cmd.target.label}에서 '${cmd.query}' 검색 결과를 열었어요.")
            }
            is FastPath.Cmd.Key -> {
                val svc = NexusAccessibilityService.instance ?: return null
                val code = when (cmd.key) {
                    "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                    "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                    "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
                    else -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                }
                Triple(svc.performGlobalAction(code), "화면 이동", "했어요.")
            }
            is FastPath.Cmd.Scroll -> {
                val svc = NexusAccessibilityService.instance ?: return null
                // 화면을 한 번만 읽고 같은 자리를 이어서 민다
                val snap = runCatching { svc.snapshot() }.getOrNull()?.takeIf { !it.ownAppInFront } ?: return null
                var ok = false
                repeat(cmd.times) { ok = scroll(svc, null, snap, cmd.dir) || ok; if (cmd.times > 1) delay(FAST_BATCH_SETTLE_MAX_MS) }
                Triple(ok, "${cmd.dir} ${cmd.times}회 스크롤", "스크롤했어요.")
            }
            is FastPath.Cmd.Tap -> {
                val svc = NexusAccessibilityService.instance ?: return null
                val snap = runCatching { svc.snapshot() }.getOrNull()?.takeIf { !it.ownAppInFront } ?: return null
                val items = snap.elements.filter { it.text.isNotBlank() && !it.editable }
                // 하나로 정해지지 않으면 엉뚱한 곳을 누르지 않고 AI 에게 맡긴다
                val el = items.getOrNull(FastPath.pickLabel(items.map { it.text }, cmd.label)) ?: return null
                var done = 0
                repeat(cmd.times) { if (clickNode(svc, el)) done++; if (cmd.times > 1) delay(FAST_TAP_GAP_MS) }
                Triple(done > 0, "'${el.text.take(30)}' ${done}회 누름", if (cmd.times > 1) "'${cmd.label}' ${done}번 눌렀어요." else "'${cmd.label}' 눌렀어요.")
            }
        }
        if (!ok) return null
        val name = when (cmd) {
            is FastPath.Cmd.OpenApp -> "open_app"; is FastPath.Cmd.Timer -> "set_timer"
            is FastPath.Cmd.Alarm -> "set_alarm"; is FastPath.Cmd.Search -> "search"
            is FastPath.Cmd.Key -> cmd.key; is FastPath.Cmd.Scroll -> "scroll"; is FastPath.Cmd.Tap -> "click"
        }
        return Fast(answer, StepLog(1, "간단한 명령이라 AI 없이 바로 처리", name, cmd.toString(), msg, "빠른 처리", System.currentTimeMillis() - t0, true))
    }

    /** 1.0.55 — 거절 응답 뒤 모델에게 넣는 경고. 백그라운드 작업이면 "OS 보안상/백그라운드라서 할 수 없다"를 막고 실제 실행을 재촉한다 */
    private fun refusalWarning(backgroundHint: Boolean): String =
        "직전 응답은 화면을 조작할 수 없다는 거절이었다. " +
            (if (backgroundHint) BackgroundWebPolicy.REFUSAL_WARNING else Prompt.REFUSAL_WARNING)

    /**
     * 1.0.117 — 4층 뇌 구조 1층 Planner: 화면 조작(DEVICE) 루프 시작 시 **딱 1회** FAST 모델로
     * 원문 목표를 단계 체크리스트 JSON 으로 분해한다. 오프라인·타임아웃·파싱 실패면 [ChecklistPlan.fallback]
     * 단일 단계로 내려 작업이 멈추지 않게 한다.
     */
    private suspend fun planChecklist(goal: String): ChecklistPlan {
        val raw = withTimeoutOrNull(ChecklistPlan.PLAN_TIMEOUT_MS) {
            runCatching {
                // 1.0.120 — 체크리스트 계획은 상위(생각) 모델이 세운다: fast=false + IntentKind.PLAN(최상위 온라인 모델 우선)
                app.router.complete(
                    hedgeAfterMs = 600L,
                    attemptTimeoutMs = ChecklistPlan.PLAN_TIMEOUT_MS,
                    domain = TaskDomain.GENERAL,
                    intent = IntentKind.PLAN,
                    // 1.0.123 — 이미 한도 걸린 모델은 제외하고 다음 순위로 즉시 폴백
                    excludeModels = app.router.rateLimitedKeys(),
                ) {
                    LlmRequest(
                        system = ChecklistPlan.plannerSystem(app.settings.agentNameOr()),
                        user = ChecklistPlan.plannerUser(goal),
                        temperature = 0.1,
                        maxTokens = ChecklistPlan.PLAN_MAX_TOKENS,
                        json = true,
                        fast = false,
                    )
                }.text
            }.getOrElse { if (it is CancellationException) throw it; null }
        }
        // 1.0.123 — 모델 건강 요약(가능 / 대기 / 제외)을 진단 로그에 남긴다
        runCatching {
            DiagnosticLog.record(
                kind = DiagnosticLog.Kind.INFO, tool = "모델 건강", ok = true,
                detail = app.router.healthSummary(), role = DeviceModelPolicy.ROLE_SMART,
            )
        }
        return ChecklistPlan.parse(raw, goal) ?: ChecklistPlan.fallback(goal)
    }

    private suspend fun run(goal: String, conversationContext: String, maxSteps: Int, backgroundHint: Boolean = false) {
        val steps = mutableListOf<StepLog>()
        // 1.0.101 — 이 작업이 파일 정리(후속 재분류·이동 포함)인지 — 완료 보고의 실제 move_file·rename_file 성공 횟수를 검증한다
        val fileOrganizeTask = FileOrganizeIntent.isRequest(goal) ||
            FileOrganizeIntent.isFollowUpMove(goal, DeviceHandoff.hasRecentFileWork(priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW))) ||
            goal.contains("[직전 파일 정리 맥락]")
        val warnings = mutableListOf<String>()
        // 1.0.37 — 백그라운드 웹 작업 힌트 (화면에 띄우지 말고 background_web 도구로)
        if (backgroundHint) warnings += BackgroundWebPolicy.PROMPT_HINT
        // 1.0.86 — GitHub 코드 수정·커밋·빌드 작업 힌트 (gh_* 도구로 끝까지 완주)
        if (GitHubPolicy.isGitHubWork(goal)) warnings += GitHubPolicy.PROMPT_HINT
        var finalText = ""
        var status = "failed"
        var parseFails = 0
        var refusalCount = 0
        // 1.0.36 — 도구 호출 없이 "열었습니다/실행했습니다"라고 거짓 완료 보고하는 것을 차단하는 가드 카운트
        var falseDoneGuards = 0
        val startedAt = System.currentTimeMillis()
        // 1.0.96 — 진행 카드 제목: 사용자 친화 작업명 (예: GitHub 최신 APK 확인 · 화면 조작)
        set { it.copy(taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, "화면 조작")) }
        // 1.0.117 — 새 작업 시작: 이전 작업의 체크리스트·메모 표시를 비운다
        set { it.copy(checklist = emptyList(), notesCount = 0) }
        var preSnap: ScreenSnapshot? = null
        // 한 작업 안에서는 마지막으로 잘 답한 모델을 계속 쓴다 (모델이 자꾸 바뀌며 했던 일을 반복하는 문제 방지)
        var sticky: String? = null
        // 1.0.54 — sticky 는 비전 여부까지 기억한다 (스크린샷 첨부 스텝에서는 비전 모델만 sticky 유지)
        var stickyVision = false
        // 1.0.54 — 선계획·연속실행(Plan-First): AI 가 세운 계획을 AI 재호출 없이 차례로 실행한다
        val pendingPlan = ArrayDeque<AgentAction>()
        var planTotal = 0
        var planDone = 0
        var planNoChange = 0
        // 1.0.81 — 불필요한 중복 터치(연타) 방지: 직전 탭과 그 뒤 화면이 바뀌었는지 기억한다
        var lastTapAction: AgentAction? = null
        var lastTapChanged = true
        var replanning = false
        // 1.0.84 — 클릭 후 변화 검증: 화면이 안 바뀌었는데 성공으로 처리한 탭이 연속으로 이어진 횟수
        var unverifiedStreak = 0
        // 1.0.85 — 동일 요소·A→B→A 왕복 반복 클릭 차단 + 존재하지 않는 번호·루프 차단 뒤 Vision 스크린샷 강제
        // 1.0.116 — 사용자 설정 '반복 차단 무시(ignoreToolLoopGuard)' 를 세 가드에 그대로 전달한다
        //          (켜면 반복 경고·차단·재클릭·무진행 자동 중단을 건너뛰고 1.0.121 완전 무제한·정지·권한 안내만 남긴다)
        val ignoreLoopGuard = app.settings.ignoreToolLoopGuard
        val loopGuard = LoopGuard.History()
        loopGuard.ignoreGuard = ignoreLoopGuard
        // 1.0.99 — 모든 도구 반복 호출 차단(도구+인자 2회 경고 · 3회 차단 · 2연속 차단/동일 실패 3회 종료)
        //          + 무진행 8스텝 자동 중단 + 1.0.121 단계 완전 무제한(연장으로 끊김 없음)
        val toolGuard = ToolLoopGuard.History()
        toolGuard.ignoreGuard = ignoreLoopGuard
        val progressTracker = ToolLoopGuard.ProgressTracker().apply { begin(maxSteps) }
        progressTracker.ignoreNonProgress = ignoreLoopGuard
        // 1.0.120 — 상위(생각) 모델 승격 신호: 직전 차단/경고 여부 · 연속 실패 횟수
        var consecutiveFailures = 0
        var afterBlockPrev = false
        var afterWarnPrev = false
        // 1.0.123 — 화면 조작 속도 ↔ 정확도 균형 (기본 0.7 정확함) — 슬라이더 실제 반영
        val uiBalance = UiControlPolicy.clamp(app.settings.uiControlBalance)
        val uiSettleWaitMs = UiControlPolicy.settleWaitMs(uiBalance)
        val allowBlindBatch = UiControlPolicy.allowBlindBatch(uiBalance)
        val verifyClickTargets = UiControlPolicy.verifyClick(uiBalance)
        val fastLatencyTargetMs: Long = ModelHealthRegistry.LATENCY_TARGET_MS
        val smartLatencyTargetMs: Long? = if (uiBalance < UiControlPolicy.SMART_MODEL_FROM) ModelHealthRegistry.LATENCY_TARGET_MS else null
        // 1.0.117 — 4층 뇌 구조: 작업 메모장(2층)과 직전 0ms 빠른 검증 결과(4층)
        val notes = AgentNotes()
        var lastFastVerify: FastActVerify.Result? = null
        var forceVisionNext = false
        // 1.0.127 — 캐시 실행 실패 무한 루프 박멸: 실패 즉시 캐시 폐기 + 다음 스텝 실제 모델 호출(forceFreshModel) + 같은 실패 시그니처 재시도 금지
        var forceFreshModel = false
        var cacheFailStreak = 0
        val failedCacheKeys = mutableSetOf<String>()
        /** 1.0.54 — 계획을 세운 화면의 signature ([번호]가 무효해졌는지 판단) */
        var planBaseSig: Int? = null
        var progress = ""
        var finalMood: Mood? = null
        var requestSummary = _state.value.requestSummary.ifBlank {
            goal.trim().lineSequence().firstOrNull().orEmpty().trim().take(120)
        }
        val doneCache = HashMap<String, Pair<Int, String>>()
        var leftApp = false
        // 1.0.25 — 활성 에이전트(Gem): 권한 필터된 프롬프트 + 실행 차단, 생성 파일 다운로드 카드 모으기
        val gem = activeGem()
        val outFiles = mutableListOf<GeneratedFileAttachment>()

        try {
            run {
                // 0) 화면이 꺼져 있으면 깨우고, 잠금 화면이면 아래→위로 한 번 조용히 밀어 올린다.
                //    사용자에게 "핸드폰 열어달라 / 잠금 풀어달라 / 깨워달라"고 묻지 않는다.
                runCatching { DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, unlockPin = app.secure.getDeviceUnlockPin()) }

                // 1.0.80 — 잠금해제 패스트패스: AI 루프를 돌지 않고 즉시 prepareScreen 으로 잠금을 푼다
                if (LockUnlockCommand.isUnlockCommand(goal)) {
                    think("잠금해제 명령으로 판단 → 저장된 PIN/스와이프로 즉시 잠금을 해제한다")
                    val msg = runUnlockFastPath()
                    steps += StepLog(1, "잠금해제 명령이라 AI 없이 바로 처리", "unlock", goal.take(80), msg, "빠른 처리", System.currentTimeMillis() - startedAt, true)
                    publishSteps(steps)
                    finalText = msg
                    status = "done"
                    return@run
                }

                // 간단한 명령은 AI 없이 바로
                FastPath.match(goal)?.let { cmd ->
                    runFast(cmd)?.let { fast ->
                        steps += fast.log
                        publishSteps(steps)
                        finalText = fast.answer
                        status = "done"
                        leftApp = cmd is FastPath.Cmd.OpenApp
                        return@run
                    }
                }
                // 1.0.53 (zip 1.0.52 QuickCommands·QuickDevice 이식) — 뒤로·홈·알림·빠른설정·스크린샷·잠금·스크롤·볼륨·재생·손전등·입력·앱 검색은 AI 없이 0초에 실행
                QuickCommands.match(goal)?.let { cmd ->
                    val t0 = System.currentTimeMillis()
                    val svc0 = NexusAccessibilityService.instance
                    val done = runCatching { QuickDevice(svc0 ?: app, svc0).run(cmd) }.getOrNull()
                    if (done != null && done.ok) {
                        steps += StepLog(1, "간단한 명령이라 AI 없이 바로 처리", "quick", cmd.toString(), done.answer, "빠른 처리", System.currentTimeMillis() - t0, true)
                        publishSteps(steps)
                        finalText = done.answer
                        status = "done"
                        leftApp = done.leftApp
                        return@run
                    }
                }
                app.router.prewarm()

                // 1.0.117 — 1층 Planner: 화면 조작 루프 시작 시 딱 1회 원문 목표를 체크리스트로 분해한다
                //           (FAST 모델 1회 JSON 생성 + 오프라인/파싱 실패 시 단일 단계 폴백)
                val checklist = planChecklist(goal)
                val phaseGate = PhaseGate(checklist, ignoreGuard = ignoreLoopGuard)
                set { it.copy(checklist = checklist.steps(), notesCount = 0) }
                think("체크리스트 ${checklist.steps().size}단계: " + checklist.summaryLines().joinToString(" / "))
                DiagnosticLog.record(
                    kind = DiagnosticLog.Kind.INFO,
                    tool = "계획 수립",
                    args = DiagnosticLog.argsBrief(goal),
                    ok = true,
                    detail = checklist.summaryLines().joinToString(" / "),
                    model = _state.value.activeModel,
                    role = DeviceModelPolicy.ROLE_SMART,
                )

                var n = 0
                while (n < progressTracker.currentLimit()) {
                    n++
                    var stepProgressed = false
                    // 1.0.123 — 스텝 구간별 지연 계측 시작 (캡처 · OCR · 모델 · 실행 · 합계)
                    val stepStartMs = SystemClock.uptimeMillis()
                    var captureMs = 0L
                    set {
                        it.copy(
                            stepNo = n,
                            status = if (n == 1) "명령을 분석하고 계획하는 중" else "다음 행동을 판단하는 중",
                            stageMood = if (n == 1) Mood.THINKING else Mood.FOCUSED,
                        )
                    }

                    // 1) 현재 화면 읽기
                    val svc = NexusAccessibilityService.instance
                    val snapReadStart = SystemClock.uptimeMillis()
                    var snap = preSnap ?: svc?.let { runCatching { it.snapshot() }.getOrNull() }
                    if (preSnap == null) captureMs += SystemClock.uptimeMillis() - snapReadStart
                    preSnap = null
                    // 1.0.126 — 희소 화면(WebView·이미지·게임·캔버스) 즉석 OCR 보조:
                    //   의미 있는 요소가 8개 이하이고 캐시된 OCR 이 비어 있을 때만 1초+ 스로틀로 1회
                    //   원본 캡처 → ML Kit OCR → 재스냅샷으로 글자·좌표를 채운다. 평상시에는 이 블록을 지나지 않아 0ms.
                    if (snap != null && svc != null) {
                        val ocrT0 = SystemClock.uptimeMillis()
                        val sinceOnDemand = if (ScreenOcrAssist.lastOnDemandAtMs <= 0L) Long.MAX_VALUE else ocrT0 - ScreenOcrAssist.lastOnDemandAtMs
                        if (OcrOnDemandPolicy.shouldRun(snap.elements.size, snap.ownAppInFront, ScreenOcrAssist.hasCached(), sinceOnDemand)) {
                            ScreenOcrAssist.markOnDemand()
                            val bmp = runCatching { svc.screenshotBitmapForOcr() }.getOrNull()
                            if (bmp != null) {
                                runCatching { ScreenOcrAssist.recognizeNow(bmp, bmp.width, bmp.height) }
                                runCatching { if (!bmp.isRecycled) bmp.recycle() }
                                runCatching { svc.snapshot() }.getOrNull()?.let { fresh -> if (fresh.text.contains(" OCR ")) snap = fresh }
                            }
                            captureMs += SystemClock.uptimeMillis() - ocrT0
                        }
                    }
                    // 1.0.125 — 이 스냅샷을 읽은 시각 (verifyTargetFresh 캐시 우선 판정 · 이 시각 이후 화면 이벤트가 없으면 재수집 0ms)
                    val snapAtMs = SystemClock.uptimeMillis()
                    val screenText = when {
                        svc == null -> "(접근성 서비스가 꺼져 있어 화면을 읽거나 누를 수 없음. 직접 실행 도구만 사용 가능. 화면 조작이 꼭 필요하면 사용자에게 설정 → 화면 제어 권한 켜기를 안내하고 fail)"
                        snap == null -> "(화면을 읽지 못함)"
                        else -> snap.text
                    }
                    // 1.0.117 — 3층 앱 핑퐁 브레이커: 실제로 나타난 앱 전환을 기록하고 A↔B 왕복 반복을 감지한다
                    val hop = phaseGate.onApp(snap?.packageName.orEmpty())
                    if (hop.triggered) {
                        warnings += hop.message
                        set { it.copy(status = "앱 왕복 반복 감지 · 메모로 정리 전환", stageMood = Mood.CAUTIOUS) }
                    }

                    // 2) 1.0.36 — 접근성 텍스트 트리 우선: 매 스텝 스크린샷을 찍지 않는다.
                    //    클릭/입력 요소 3개 이상 + 일반 화면 + 직전 성공이면 스크린샷 생략(텍스트 트리만 전송).
                    //    요소가 3개 미만(빈 트리·게임·웹뷰)이거나, 웹뷰/Canvas/SurfaceView 전용이거나, 직전 스텝이 실패·화면 변화 없음일 때만 캡처.
                    val last = steps.lastOrNull()
                    val clickableCount = snap?.elements?.count { it.clickable || it.editable } ?: 0
                    val webOrCanvas = snap != null && snap.elements.any {
                        val role = it.role.lowercase()
                        role.contains("웹뷰") || role.contains("webview") || role.contains("canvas") || role.contains("surface") || role.contains("게임")
                    }
                    val wantShot = app.settings.sendScreenshot && svc != null && snap != null && !snap.ownAppInFront &&
                        // 1.0.117 — 직전 동작이 0ms 이벤트로 검증됐으면 불필요한 Vision 스크린샷을 건너뛴다
                        !FastActVerify.shouldSkipVision(lastFastVerify, forceVisionNext) &&
                        CapturePolicy.shouldCaptureScreenshot(
                            totalElements = snap.elements.size,
                            clickableElements = clickableCount,
                            hasWebViewOrCanvas = webOrCanvas,
                            lastFailed = last?.ok == false,
                            lastNoChange = last?.observation?.contains("화면 변화 없음") == true,
                            // 1.0.85 — 라벨 없는 커스텀 뷰(VITA·카메라·게임) · 직전 탭 무변화 · 없는 번호/루프 차단 뒤에는 스크린샷(Vision) 첨부
                            unlabeledClickable = snap.elements.count { it.clickable && it.text.isBlank() && it.viewId.isBlank() },
                            lastTapUnchanged = lastTapAction != null && !lastTapChanged,
                            forceVision = forceVisionNext,
                        )

                    val userPrompt = Prompt.buildUser(
                        goal,
                        // 1.0.57 — 기억 범위 OFF 면 화면 조작 프롬프트에도 기억을 넣지 않는다 (최신 30개)
                        // 1.0.107 — 채팅방 격리: 이번 목표가 명시적으로 다른 채팅/저장 기억을 요청했을 때만 전역 기억을 넣는다
                        if (!SessionIsolation.shouldInjectGlobalMemory(goal, app.settings.crossChatMemory, app.settings.memoryScope)) emptyList()
                        else app.memory.items.value.sortedBy { it.time }.takeLast(30).map { it.text },
                        emptyList(),
                        steps.map { Prompt.StepView(it.n, it.thought, it.action, it.args, it.observation) },
                        screenText, n, ToolLoopGuard.UNLIMITED_STEPS, nowText(), warnings, hasImage = false, progress = progress,
                        recentActions = recentActions,
                        conversationContext = conversationContext,
                    ) + loopGuard.promptBlock() + toolGuard.promptBlock() +
                        // 1.0.117 — 4층 뇌 구조: 현재 체크리스트 단계 · notes 요약 · 핑퐁 경고 · 0ms 빠른 검증 diff
                        checklist.focusBlock(notes) + notes.promptSummary() + phaseGate.promptBlock() + FastActVerify.promptBlock(lastFastVerify)
                    val shotLock = Mutex()
                    var shot: String? = null
                    var shotTried = false
                    // 1.0.62 — 이번 스텝에서 직전 화면 캡처가 실제로 있었는지 (픽셀 변화 보조 비교용)
                    var shotTaken = false
                    // 1.0.119 [P1-4] — 320토큰 한도에 걸려 JSON/최종 답변이 잘리면 큰 한도로 1회 재요청
                    var actionTruncated = false
                    var actionRetryUsed = false
                    // 1.0.36 — 반복 흐름 로컬 액션 캐시: 같은 화면(목표 핵심어 + 패키지명 + signature)이면 모델 호출 0회로 즉시 재실행
                    val cacheKey = if (snap != null && !snap.ownAppInFront) ActionRouteCache.key(goal, snap.packageName, snap.signature.toString()) else null
                    // 1.0.54 — 선계획·연속실행: 남은 계획이 있으면 AI 를 다시 부르지 않고 다음 명령을 바로 실행한다
                    val fromPlan = pendingPlan.isNotEmpty()
                    // 1.0.127 — 캐시 실행 실패 무한 폭주 박멸:
                    //   · 직전 캐시 실행이 실패했으면(forceFreshModel) 이번 스텝은 캐시를 건너뛰고 반드시 실제 모델을 호출한다
                    //   · 연속 캐시 실패가 MAX_CONSECUTIVE_CACHE_FAIL(1)에 닿으면 캐시 재실행 금지
                    //   · 같은 실패 시그니처(캐시 키)는 두 번 다시 시도하지 않는다
                    //   · 금고 자리표시자·현재 화면에 없는 비숫자 viewId 를 참조하는 캐시는 즉시 폐기한다
                    val cacheAllowed = !fromPlan && !forceFreshModel && cacheFailStreak < ActionRouteCache.MAX_CONSECUTIVE_CACHE_FAIL
                    var cachedRoute = if (cacheAllowed) cacheKey?.let { app.actionCache.get(it) } else null
                    val pickedRoute = cachedRoute
                    if (pickedRoute != null && cacheKey != null) {
                        val viewIds = snap?.elements?.map { it.viewId }.orEmpty()
                        val stale = cacheKey in failedCacheKeys ||
                            !ActionRouteCache.isRouteCacheable(pickedRoute.actions) ||
                            ActionRouteCache.staleOnScreen(pickedRoute.actions, viewIds)
                        if (stale) {
                            app.actionCache.invalidate(cacheKey)
                            cachedRoute = null
                        }
                    }
                    var cachedRun = cachedRoute != null
                    // 캐시를 건너뛰고 모델로 넘어가는 스텝이면 강제 플래그를 해제한다
                    if (!cachedRun) forceFreshModel = false
                    // 1.0.120 — 상위(생각) + 빠른(조작) 모델 역할 분리:
                    //   · 직전 실패·연속 실패·PhaseGate/ToolLoopGuard 차단·경고 직후 복구 스텝 → 상위 모델(fast=false · IntentKind.PLAN)
                    //   · 체크리스트 모든 단계가 끝나 최종 done 보고를 쓸 차례 → 상위 모델
                    //   · 일반 단순 1스텝 조작(click·type·scroll 등) → 빠른 모델(fast=true · IntentKind.DEVICE) 유지
                    val useSmartModel = DeviceModelPolicy.shouldUseSmart(
                        lastFailed = last?.ok == false,
                        consecutiveFailures = consecutiveFailures,
                        afterBlock = afterBlockPrev,
                        afterWarn = afterWarnPrev,
                        finalReport = checklist.allDone(),
                    ) && !(UiControlPolicy.speedFirst(uiBalance) && !checklist.allDone())
                    var stepRole = DeviceModelPolicy.roleLabel(useSmartModel)
                    var replyText: String
                    var replyMs: Long
                    var modelLabel: String
                    if (fromPlan) {
                        // AI 호출 0회 — 이미 세워 둔 계획의 다음 명령
                        replyText = ""
                        replyMs = 0L
                        val pa = pendingPlan.first()
                        modelLabel = "계획 ${planDone + 1}/$planTotal"
                        stepRole = "계획 실행"
                        set { it.copy(status = "계획 ${planDone + 1}/$planTotal 실행 · ${PlanFirst.actionLabel(pa)}", stageMood = Mood.WORKING) }
                    } else if (cachedRoute != null) {
                        replyText = cachedRoute.toModelJson()
                        replyMs = 0L
                        modelLabel = "캐시 · 모델 호출 0회"
                        stepRole = "캐시"
                        set { it.copy(status = "반복 화면 · 저장된 동작 바로 실행", stageMood = Mood.WORKING) }
                    } else if (useSmartModel) {
                        // 1.0.120 — 상위(생각) 모델: 막힌 상황 복구·최종 보고 판단은 fast=false + IntentKind.PLAN(최상위 온라인 모델 우선)
                        val replySmart = app.router.complete(
                            prefer = gemPrefer(),
                            visionFirst = wantShot,
                            hedgeAfterMs = DeviceModelPolicy.SMART_HEDGE_MS,
                            attemptTimeoutMs = if (wantShot) DeviceModelPolicy.SMART_VISION_TIMEOUT_MS else DeviceModelPolicy.SMART_TIMEOUT_MS,
                            domain = TaskDomain.GENERAL,
                            intent = IntentKind.PLAN,
                            // 1.0.123 — 이미 한도 걸린 모델은 재시도하지 않고 다음 순위(다른 상위 → 균형 → 빠른)로 즉시 폴백
                            excludeModels = app.router.rateLimitedKeys(),
                            latencyTargetMs = smartLatencyTargetMs,
                            onPick = { reason -> set { it.copy(status = reason) } },
                            onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                        ) { item ->
                            set { it.copy(stageMood = Mood.THINKING) }
                            val img = if (item.vision && wantShot) shotLock.withLock {
                                if (!shotTried) {
                                    shotTried = true
                                    val shotT0 = SystemClock.uptimeMillis()
                                    shot = svc?.screenshotJpegB64(FAST_SHOT_MAX_DIM, FAST_SHOT_QUALITY, snap?.elements.orEmpty())
                                    captureMs += SystemClock.uptimeMillis() - shotT0
                                    if (shot != null) shotTaken = true
                                }
                                shot
                            } else null
                            LlmRequest(
                                system = Prompt.deviceStepSystem(
                                    Prompt.systemWith(app.settings.personalityInstruction(), app.settings.agentNameOr(), gem),
                                    n, app.settings.agentNameOr(), app.settings.personalityInstruction(),
                                ) + vaultPromptSuffix(),
                                user = if (img != null) userPrompt.replace(
                                    "\n다음 행동을 JSON 으로 출력하라.",
                                    "\n(첨부 이미지 = 현재 화면 캡처. [번호] 배지는 화면 요소 번호와 같고 이미지 좌표도 0~1000 비율로 생각한다. 라벨 없는 버튼·아이콘(+ 등)·타임라인 클립·게임 버튼은 이미지에서 실제 위치를 찾아 tap{\"x\",\"y\"}(0~1000 비율)로 눌러라.)\n다음 행동을 JSON 으로 출력하라."
                                ) else userPrompt,
                                imagesJpegB64 = listOfNotNull(img),
                                maxTokens = DeviceModelPolicy.SMART_MAX_TOKENS,
                                fast = false,
                            )
                        }
                        sticky = null
                        stickyVision = false
                        stepRole = DeviceModelPolicy.ROLE_SMART
                        modelLabel = app.catalog.labelFor(replySmart.item)
                        replyText = replySmart.text
                        replyMs = replySmart.ms
                        actionTruncated = replySmart.truncated
                        set { it.copy(activeModel = replySmart.item.modelId) }
                        // 1.0.123 — 상위 모델이 한도(429/quota)로 실패해 다른 모델로 자동 전환됐으면 진단 로그 한 줄
                        if (replySmart.rateLimited.isNotEmpty() && ModelSkills.shortName(replySmart.item.modelId) != replySmart.rateLimited.first()) {
                            runCatching {
                                DiagnosticLog.record(
                                    kind = DiagnosticLog.Kind.WARN,
                                    tool = "모델 폴백",
                                    ok = true,
                                    detail = "상위 모델 [${replySmart.rateLimited.first()}] 한도 → [${ModelSkills.shortName(replySmart.item.modelId)}]로 자동 전환 · ${app.router.healthSummary()}",
                                    model = replySmart.item.modelId,
                                    role = DeviceModelPolicy.ROLE_SMART,
                                    durationMs = replySmart.ms,
                                )
                            }
                        }
                    } else {
                    // 1.0.54 — 초고속 화면 조작: DEVICE 의도(가장 빠른 모델 최우선 · 실측 지연 반영) + hedge 1.2초 + 경량 캡처(960·55) + 짧은 JSON(1024토큰)
                    //    스크린샷을 첨부하는 스텝(wantShot)은 비전 모델을 먼저 쓰고, 텍스트 트리만으로 충분한 스텝은 비전 없는 초고속 모델까지 앞에 둔다
                    //    sticky 는 직전 응답이 빨랐을 때만 쓰고, 스크린샷 스텝에서는 비전 모델일 때만 쓴다
                    if (wantShot && !stickyVision) sticky = null
                    // 1.0.86 — GitHub 수정·멀티 스텝 웹 자동화·코딩 작업은 저성능 소형 모델을 빼고 최상위 가용 모델(Gemini Pro/Flash · Claude · GPT · Groq 70B+)로 직결
                    val premiumTask = GitHubPolicy.isGitHubWork(goal) || BackgroundWebPolicy.isBackgroundRequest(goal) || FastIntentRouter.needsPremiumModel(goal)
                    val reply = app.router.complete(
                        prefer = gemPrefer() ?: sticky,
                        visionFirst = wantShot,
                        hedgeAfterMs = FAST_STEP_HEDGE_MS,
                        attemptTimeoutMs = if (wantShot) FAST_STEP_VISION_TIMEOUT_MS else FAST_STEP_TIMEOUT_MS,
                        domain = if (premiumTask) TaskDomain.CODING else TaskDomain.FAST,
                        intent = if (premiumTask) null else IntentKind.DEVICE,
                        // 1.0.123 — 한도 걸린 모델 제외 · 실측 1000ms 목표 정렬 + 타임아웃 가드(빠른 후보 남으면 오래 묶이지 않음)
                        excludeModels = app.router.rateLimitedKeys(),
                        latencyTargetMs = fastLatencyTargetMs,
                        onPick = { reason -> set { it.copy(status = reason) } },
                        onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                    ) { item ->
                        set { it.copy(stageMood = Mood.THINKING) }
                        val img = if (item.vision && wantShot) shotLock.withLock {
                            if (!shotTried) {
                                shotTried = true
                                // 1.0.36 — Set-of-Mark 경량 캡처 (960px · 품질 55) — 인코딩·업로드·비전 추론 시간 단축
                                val shotT0 = SystemClock.uptimeMillis()
                                shot = svc?.screenshotJpegB64(FAST_SHOT_MAX_DIM, FAST_SHOT_QUALITY, snap?.elements.orEmpty())
                                captureMs += SystemClock.uptimeMillis() - shotT0
                                if (shot != null) shotTaken = true
                            }
                            shot
                        } else null
                        LlmRequest(
                            // 1.0.54 — 화면 조작 프롬프트 경량화: 코딩·글쓰기 프로젝트 지시(projectSuffix)는 붙이지 않는다
                            // 1.0.85 — 2스텝째부터는 초간결 기기 조작 전용 시스템 프롬프트(토큰 절약 → 스텝당 지연 최소화) + {reason, action} 만 출력 지시
                            system = Prompt.deviceStepSystem(
                                Prompt.systemWith(app.settings.personalityInstruction(), app.settings.agentNameOr(), gem),
                                n, app.settings.agentNameOr(), app.settings.personalityInstruction(),
                            ) + vaultPromptSuffix(), // 1.0.90 — 화면 조작 스텝에서 긴 기억 첨부를 빼 프롬프트 토큰 최소화 (가장 빠른 AI 즉답)
                            user = if (img != null) userPrompt.replace(
                                "\n다음 행동을 JSON 으로 출력하라.",
                                "\n(첨부 이미지 = 현재 화면 캡처. [번호] 배지는 화면 요소 번호와 같고 이미지 좌표도 0~1000 비율로 생각한다. 라벨 없는 버튼·아이콘(+ 등)·타임라인 클립·게임 버튼은 이미지에서 실제 위치를 찾아 tap{\"x\",\"y\"}(0~1000 비율)로 눌러라.)\n다음 행동을 JSON 으로 출력하라."
                            ) else userPrompt,
                            imagesJpegB64 = listOfNotNull(img),
                            maxTokens = FAST_ACTION_MAX_TOKENS,
                        )
                    }
                    // 1.0.54 — 빨랐던(1.8초 이내) 모델만 sticky 유지. 느린 모델은 고정하지 않아 다음 스텝에서 더 빠른 모델을 다시 고른다
                    sticky = if (reply.ms <= SCREEN_STICKY_FAST_MS) reply.item.key else null
                    stickyVision = reply.item.vision
                    modelLabel = app.catalog.labelFor(reply.item)
                    replyText = reply.text
                    replyMs = reply.ms
                    actionTruncated = reply.truncated
                    set { it.copy(activeModel = reply.item.modelId) }
                    }
                    // 1.0.119 [P1-4] — 잘림(truncated) 또는 스텝 JSON 파싱 실패면 maxTokens 를 4096 으로 키운 1회 재요청
                    if (!fromPlan && cachedRoute == null && !actionRetryUsed) {
                        val parsedOk = Prompt.parsePlan(replyText).isNotEmpty() || Prompt.parseBatch(replyText).isNotEmpty()
                        if (actionTruncated || !parsedOk) {
                            actionRetryUsed = true
                            val bigReply = runCatching {
                                app.router.complete(
                                    prefer = if (useSmartModel) gemPrefer() else sticky, hedgeAfterMs = 800L,
                                    attemptTimeoutMs = if (wantShot) 20_000L else 16_000L,
                                    domain = if (useSmartModel) TaskDomain.GENERAL else TaskDomain.FAST,
                                    intent = if (useSmartModel) IntentKind.PLAN else IntentKind.DEVICE,
                                    // 1.0.123 — 한도 걸린 모델 제외 + 목표 1000ms 정렬
                                    excludeModels = app.router.rateLimitedKeys(),
                                    latencyTargetMs = if (useSmartModel) smartLatencyTargetMs else fastLatencyTargetMs,
                                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                                ) { item ->
                                    LlmRequest(
                                        system = Prompt.deviceStepSystem(
                                            Prompt.systemWith(app.settings.personalityInstruction(), app.settings.agentNameOr(), gem),
                                            n, app.settings.agentNameOr(), app.settings.personalityInstruction(),
                                        ) + vaultPromptSuffix() + Prompt.ACTION_RETRY_SYSTEM_NOTE,
                                        user = userPrompt,
                                        imagesJpegB64 = if (item.vision && shot != null) listOfNotNull(shot) else emptyList(),
                                        maxTokens = FAST_ACTION_RETRY_MAX_TOKENS,
                                        fast = !useSmartModel,
                                    )
                                }
                            }.getOrNull()
                            val retryParsed = bigReply != null && (Prompt.parsePlan(bigReply.text).isNotEmpty() || Prompt.parseBatch(bigReply.text).isNotEmpty())
                            if (bigReply != null && bigReply.text.isNotBlank() && (actionTruncated || retryParsed)) {
                                replyText = bigReply.text
                                replyMs = bigReply.ms
                                modelLabel = app.catalog.labelFor(bigReply.item)
                                set { it.copy(activeModel = bigReply.item.modelId) }
                            }
                        }
                    }
                    // 1.0.85 — 스크린샷을 이번 스텝에 첨부했으면 Vision 강제 플래그를 내린다
                    if (wantShot) forceVisionNext = false
                    // 1.0.62 — 이번 스텝에서 캡처한 직전 화면의 16×16 픽셀 그리드 (트리 무변화 때 보조 비교용)
                    val beforePixelGrid = if (shotTaken) svc?.lastShotGridCopy() else null

                    // 3) 응답 해석 — 1.0.84 1스텝 실시간 루프: plan 배열로 여러 단계가 와도 첫 1단계만 실행하고 나머지는 버린다
                    //    (매 스텝 직후 현재 화면을 새로 읽고 다음 1개 행동만 다시 정한다). 기존 단일 {"action":...} 형식도 호환
                    if (!fromPlan) {
                        val planItems = PlanFirst.singleStepOnly(Prompt.parsePlan(replyText)).let { single ->
                            // 1.0.123 — 속도 우선(0.35 미만)에서만 여러 단계 계획을 한 번에 받아 AI 재호출 없이 이어 실행
                            if (allowBlindBatch) Prompt.parsePlan(replyText) else single
                        }
                        if (planItems.isNotEmpty()) {
                            pendingPlan.clear()
                            pendingPlan.addAll(planItems)
                            planTotal = planItems.size
                            planDone = 0
                            planNoChange = 0
                            planBaseSig = snap?.signature
                            val wasReplan = replanning
                            replanning = false
                            val headP = planItems.first()
                            val planTitle = if (wasReplan) "계획 수정" else "계획 수립"
                            steps += StepLog(
                                n,
                                VoiceTuning.stripAudioTags(headP.thought).trim().ifBlank { "지금 화면에서 다음 1스텝을 정했다" },
                                planTitle, "plan ${planItems.size}단계", PlanFirst.describePlan(planItems),
                                modelLabel, replyMs, true,
                            )
                            publishSteps(steps)
                            if (headP.progress.isNotBlank()) progress = VoiceTuning.stripAudioTags(headP.progress).replace(Regex("\\s+"), " ").trim()
                            if (headP.summary.isNotBlank()) requestSummary = VoiceTuning.stripAudioTags(headP.summary).replace(Regex("\\s+"), " ").trim().take(160)
                            warnings.clear()
                            set { it.copy(status = "$planTitle · 1스텝", stageMood = Mood.FOCUSED) }
                            // 다음 루프에서 이 1단계를 실행하고, 실행 직후 화면을 새로 읽어 다시 판단한다
                            if (progressTracker.record(false) >= ToolLoopGuard.MAX_NON_PROGRESS) {
                                finalText = progressTracker.nonProgressStopMessage(progress, steps.takeLast(3).joinToString(" / ") { "${it.action} → ${it.observation.take(60)}" })
                                status = "failed"; finalMood = Mood.TIRED; return@run
                            }
                            continue
                        }
                        replanning = false
                    }
                    // 1.0.84 — actions 묶음도 첫 1개만 실행한다 (한 번에 여러 행동을 밀어붙이지 않는다)
                    // 1.0.123 — 단, 속도 우선(0.35 미만)에서만 다중 연속 클릭 배치 허용. 0.35 이상은 클릭 1회 뒤 새 화면을 확인한다
                    val actions = if (fromPlan) listOf(pendingPlan.first()) else PlanFirst.singleStepOnly(Prompt.parseBatch(replyText)).let { single ->
                        if (allowBlindBatch) Prompt.parseBatch(replyText) else single
                    }
                    if (actions.isEmpty()) {
                        val (cleanReply, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(replyText))
                        val plain = cleanReply
                        // 1.0.29 — 단계 기록에는 [tts_script] 를 뺀 화면용 본문만 남기고, finalText 는 finish() 에서 본문/대본을 나눈다
                        val plainDisplay = VoiceTuning.splitDisplayAndScript(plain).displayText
                        val hadWork = steps.any { it.action !in setOf("형식오류", "거절") }
                        val noBraces = !plainDisplay.contains('{') && !plainDisplay.contains('}')
                        val refusal = Prompt.looksLikeRefusal(plainDisplay)
                        // JSON 대신 일반 텍스트로 답한 경우: 첫 턴(!hadWork)에는 절대 완료로 받지 않는다.
                        // 이미 작업을 한 뒤에만, 형식오류로 되물었거나 최종 답처럼 보이면 그대로 답으로 쓴다.
                        // 'AI라서 화면을 조작할 수 없다'는 거절은 어떤 경우에도 완료로 받지 않는다.
                        val softAccept = !refusal && noBraces && plainDisplay.length > 1 && !Prompt.looksLikeIntentOnly(plainDisplay) &&
                            hadWork && (parseFails >= 1 || Prompt.looksLikeFinalAnswer(plainDisplay))
                        if (softAccept) {
                            steps += StepLog(n, "", "답변", "", plainDisplay.take(200), modelLabel, replyMs, true)
                            publishSteps(steps)
                            finalText = plain
                            finalMood = tagMood ?: Mood.COMPLETE
                            status = "done"
                            return@run
                        }
                        if (refusal) {
                            // 'AI라서 화면을 조작할 수 없다'는 거절은 어떤 경우에도 완료로 받지 않고 경고를 넣어 재시도
                            refusalCount++
                            set { it.copy(stageMood = Mood.CAUTIOUS) }
                            steps += StepLog(n, "", "거절", "", "거절·변명 응답(실행 안 함): " + plainDisplay.take(200), modelLabel, replyMs, false)
                            publishSteps(steps)
                            warnings.clear()
                            warnings += refusalWarning(backgroundHint)
                            if (refusalCount >= 3) { finalText = "모델이 실행을 거절해 작업을 멈췄습니다."; finalMood = Mood.APOLOGETIC; return@run }
                            if (progressTracker.record(false) >= ToolLoopGuard.MAX_NON_PROGRESS) {
                                finalText = progressTracker.nonProgressStopMessage(progress, steps.takeLast(3).joinToString(" / ") { "${it.action} → ${it.observation.take(60)}" })
                                status = "failed"; finalMood = Mood.TIRED; return@run
                            }
                            continue
                        }
                        // 모델이 승인·대안을 묻는 질문으로 멈추려 하면, 단계를 태우지 않고 그대로 답으로 마무리한다.
                        if (Prompt.looksLikeQuestionOrProposal(plainDisplay)) {
                            steps += StepLog(n, "", "답변", "", plainDisplay.take(200), modelLabel, replyMs, true)
                            publishSteps(steps)
                            finalText = plain
                            finalMood = tagMood ?: Mood.INTERESTED
                            status = "done"
                            return@run
                        }
                        parseFails++
                        steps += StepLog(n, "", "형식오류", "", "응답이 JSON 행동 형식이 아님: ${plainDisplay.take(200)}", modelLabel, replyMs, false)
                        publishSteps(steps)
                        warnings.clear()
                        warnings += "직전 응답이 형식에 맞지 않았다. 반드시 {\"summary\":...,\"thought\":...,\"action\":...,\"args\":{...}} JSON 하나만 출력하라."
                        if (parseFails >= 3) {
                            // 대화형 답을 JSON 없이 준 경우라면 그대로 답으로 쓴다
                            if (steps.size <= 3 && plainDisplay.length > 2) { finalText = plain; finalMood = tagMood ?: Mood.PONDERING; status = "done"; return@run }
                            finalText = "모델 응답을 해석하지 못해 작업을 멈췄습니다."
                            finalMood = Mood.APOLOGETIC
                            return@run
                        }
                        if (progressTracker.record(false) >= ToolLoopGuard.MAX_NON_PROGRESS) {
                            finalText = progressTracker.nonProgressStopMessage(progress, steps.takeLast(3).joinToString(" / ") { "${it.action} → ${it.observation.take(60)}" })
                            status = "failed"; finalMood = Mood.TIRED; return@run
                        }
                        continue
                    }
                    parseFails = 0
                    if (!fromPlan) warnings.clear()
                    val head = actions.first()
                    // 1.0.31 — 모델이 thought·progress·summary 에 오디오 태그([laughs] 등)를 써도 화면에는 노출하지 않는다
                    fun plainUi(s: String): String = VoiceTuning.stripAudioTags(s).replace(Regex("\\s+"), " ").trim()
                    if (!fromPlan) {
                        if (head.progress.isNotBlank()) progress = plainUi(head.progress)
                        if (head.summary.isNotBlank()) requestSummary = plainUi(head.summary).take(160)
                        val headMood = Prompt.moodOf(head.mood)
                        val headThought = plainUi(head.thought)
                        set {
                            it.copy(
                                status = headThought.ifBlank { head.name }.take(160), progress = progress,
                                thought = headThought.take(240), requestSummary = requestSummary,
                                stageMood = headMood ?: Mood.FOCUSED,
                            )
                        }
                        if (app.settings.voiceFeedback == "progress" && headThought.isNotBlank() && head.name !in setOf("done", "fail")) {
                            // 1.0.85 — "작업 과정은 말로 하지마": 중간 사고 과정(추론…·진행…·click→…)을 TTS 로 읽지 않는다 (조용히 실행, 최종 보고만)
                        }
                    }

                    // 4) 실행 — 묶음이면 순서대로. 실패·종료·큰 화면 변화가 있으면 남은 묶음은 멈추고 새 화면을 다시 묻는다.
                    var curSnap = snap
                    var curSnapAtMs = snapAtMs
                    var executed = 0
                    // 1.0.127 — 이번 묶음에 실패한 실행이 하나라도 있으면 캐시에 저장하지 않는다
                    var batchOk = true
                    // 1.0.81 — 이번 동작 뒤 화면이 실제로 바뀌었는지 (트리·패키지·포커스·픽셀·국소 변화 종합)
                    var changedAfterAction = false
                    for ((i, action) in actions.withIndex()) {
                        lastFastVerify = null
                        // 1.0.81 — 불필요한 중복 터치 가드: 직전 탭과 같은 요소/좌표(24px 이내)이고 화면이 그대로면
                        //          (또는 카메라 촬영·전송·확인 같은 1회성 단발 액션이 성공했으면) 같은 터치를 반복하지 않고 다음 단계로 넘어간다
                        if (fromPlan && PlanFirst.blockDuplicateTap(lastTapAction, action, lastTapChanged, curSnap?.screenW ?: 1080, curSnap?.screenH ?: 1920)) {
                            val oneShot = PlanFirst.isOneShotAction(lastTapAction)
                            warnings += if (oneShot) {
                                "직전 1회성 동작(촬영·전송·확인 등)을 성공적으로 실행했다. 화면 변화가 작아도 같은 버튼·좌표를 다시 누르지 말고 다음 단계나 완료로 넘어간다."
                            } else {
                                "직전 탭과 같은 대상·좌표이고 화면이 바뀌지 않아 같은 터치를 반복하지 않고 다음 단계로 넘어간다."
                            }
                            pendingPlan.removeFirst()
                            planDone++
                            planNoChange = 0
                            break
                        }
                        val logN = n + i
                        if (logN > progressTracker.currentLimit()) break
                        executed++

                        // 단계 표정 (1.0.19): AI 가 적은 mood 가 있으면 그것, 없으면 행동 종류에 맞게
                        val actionMood = Prompt.moodOf(action.mood) ?: when (action.name) {
                            "search_web", "fetch_page", "read_file", "list_files", "list_apps", "read_calendar" -> Mood.SCRUTINIZING
                            "done" -> Mood.COMPLETE
                            "fail" -> Mood.APOLOGETIC
                            else -> Mood.WORKING
                        }
                        set { it.copy(stageMood = actionMood) }

                        // 이미 끝낸 요청이면 다시 하지 않는다
                        val dKey = dedupeKey(action)
                        val prev = dKey?.let { doneCache[it] }
                        // 1.0.85 — 동일 요소 반복·왕복(A→닫기→A) 클릭 차단 및 존재하지 않는 번호 감지
                        val loopSig = LoopGuard.clickSignature(action)
                        val loopLabel = LoopGuard.displayLabel(action)
                        val loopBlocked = loopSig != null && loopGuard.isBlocked(loopSig)
                        // 1.0.99 — 모든 도구 반복 호출 차단: 같은 도구+인자 2회째 경고 · 3회째 실행 차단 · 연속 2회 차단이면 루프 종료
                        // 1.0.102 — 화면 조작(UI) 도구(click·long_click·tap·scroll·swipe·type·press_key·key·back·home …)는
                        //           ToolLoopGuard 반복 추적에서 제외한다. 재클릭 차단은 기존 LoopGuard 가 요소별로 담당한다
                        val trackTool = action.name !in setOf("done", "fail") && !ToolLoopGuard.isUiAction(action.name)
                        val toolSig = if (trackTool) ToolLoopGuard.signature(action) else ""
                        val toolDecision = if (trackTool) toolGuard.beforeCall(toolSig) else ToolLoopGuard.Decision()
                        val toolBlocked = toolDecision.verdict == ToolLoopGuard.Verdict.BLOCK
                        val actId = LoopGuard.optId(action)
                        if (action.name in setOf("click", "long_click", "type", "scroll") && LoopGuard.isInvalidId(actId, curSnap?.maxElementIndex() ?: 0)) {
                            // 없는 번호(예: 1000)를 찍었다 → 다음 스텝은 Vision 스크린샷을 첨부해 실제 버튼 위치를 보게 한다
                            forceVisionNext = true
                        }
                        // 1.0.96 — 피클 스타일 실시간 진행: 지금 실행하는 구체적 행동을 진행 카드에 바로 보여 준다 (예: '편집' 클릭 중…)
                        if (!loopBlocked && !toolBlocked && prev == null) set { it.copy(status = TaskProgressUi.actionStatus(action.name, action.args)) }
                        // 1.0.114 — 행동 실행 직전 시각: 실행 뒤 실시간 접근성 이벤트(토스트·토글·타이머·카메라 셔터)로 화면 변화를 판정한다
                        val actionStartMs = svc?.journalMarkMs() ?: 0L
                        // 1.0.117 — 3층 Phase Gate: 현재 단계 미완료 상태에서 다음 단계 앱 열기 · 빈 notes 보고 이동을 실행 전 차단
                        val phaseBlock = if (!loopBlocked && !toolBlocked && prev == null && action.name in PhaseGate.APP_OPEN_TOOLS) {
                            phaseGate.checkOpen(action.name, action.args, notes)
                        } else PhaseGate.Decision(false)
                        // 1.0.120 — 진단 로그용 도구 실행 소요 시간 측정 시작
                        val toolStartMs = System.currentTimeMillis()
                        // 1.0.123 — 정확도 모드(0.55 이상): 실행 직전 새 스냅샷으로 클릭·탭·입력 대상을 재확인한다.
                        //           어긋났으면 실행하지 않고 targetMissing 으로 돌려 다음 스텝이 좌표·대상을 재탐색하게 한다
                        var preVerifyFailure: ExecResult? = null
                        if (!loopBlocked && !toolBlocked && prev == null && !phaseBlock.blocked && verifyClickTargets && svc != null &&
                            action.name in UiControlPolicy.VERIFY_ACTIONS && action.name != "done") {
                            // 1.0.125 — 캐시 스냅샷 우선(0ms): 나이가 VERIFY_CACHE_MAX_AGE_MS 이내이고 그 뒤 화면 이벤트가 없으면
                            //           새 스냅샷 풀트리를 다시 뜨지 않고 이미 읽어 둔 스냅샷으로 그대로 확인한다
                            val verifyNowMs = SystemClock.uptimeMillis()
                            val eventsSince = runCatching { svc.hasJournalProgressSince(curSnapAtMs) }.getOrDefault(true)
                            val cacheFresh = UiControlPolicy.canVerifyFromCache(curSnap != null, verifyNowMs - curSnapAtMs, eventsSince)
                            val verifySnap: ScreenSnapshot? = if (cacheFresh) curSnap else runCatching { svc.snapshot() }.getOrNull()
                            if (verifySnap != null) {
                                if (!cacheFresh) { curSnap = verifySnap; curSnapAtMs = SystemClock.uptimeMillis() }
                                val bad = verifyTargetFresh(action, verifySnap, svc)
                                if (bad != null) preVerifyFailure = bad
                            }
                        }
                        var result = if (loopBlocked) {
                            // 1.0.85 — A→B→A 왕복·동일 요소 반복은 실행하지 않고 재클릭 금지 목록에 남긴다
                            forceVisionNext = true
                            loopGuard.recordFailure(loopLabel)
                            ExecResult(false, loopGuard.blockedBanner(loopLabel), targetMissing = false)
                        } else if (toolBlocked) {
                            // 1.0.99 — 같은 도구를 같은 인자로 3번째 이상 반복: 실행하지 않고 반복 금지 배너를 돌려준다
                            ExecResult(false, toolDecision.message, targetMissing = false)
                        } else if (prev != null) {
                            if (action.name in readOnlyTools) ExecResult(true, "(단계 ${prev.first} 에서 이미 같은 요청을 했다. 그 결과를 다시 보여 준다 — 반복하지 말고 다음 일로 넘어가라)\n" + prev.second)
                            else ExecResult(true, "단계 ${prev.first} 에서 이미 완료한 일이라 다시 실행하지 않았다. 남은 일을 하거나 done.")
                        } else if (phaseBlock.blocked) {
                            // 1.0.117 — 3층 Phase Gate 차단: 다음 앱을 열지 않고 관찰 메시지로 현재 단계 완료를 요구한다
                            ExecResult(false, phaseBlock.message)
                        } else if (action.name == "add_note") {
                            // 1.0.117 — 2층 작업 메모: 앱이 바뀌어도 남는 notes 에 기록한다
                            val noteText = action.args.optString("text").ifBlank { action.args.optString("note").ifBlank { action.args.optString("content") } }
                            val noteTag = action.args.optString("tag").ifBlank { AgentNotes.TAG_FACT }
                            val added = notes.add(noteText, noteTag, logN)
                            set { it.copy(notesCount = notes.size) }
                            ExecResult(
                                added,
                                when {
                                    added -> "메모 저장됨 [${AgentNotes.normalizeTag(noteTag)}] ${notes.latest()?.text?.take(200).orEmpty()} (메모 ${notes.size}건)"
                                    noteText.isBlank() -> "add_note 에는 text 가 필요하다. 발견한 오류·사실·결과를 text 에 적어라."
                                    else -> "이미 같은 내용의 메모가 있다(메모 ${notes.size}건). 새 내용만 add_note 로 기록하라."
                                },
                            )
                        } else if (action.name == "advance_step") {
                            // 1.0.117 — 1층 체크리스트: 현재 단계를 DONE 으로 닫고 다음 ACTIVE 단계로 넘어간다
                            val rawStepId = action.args.optString("step_id").ifBlank { action.args.optString("id") }
                            val stepId = rawStepId.trim().toDoubleOrNull()?.toInt()
                            val evidence = action.args.optString("evidence").ifBlank { action.args.optString("result").ifBlank { action.args.optString("note") } }
                            val advanced = checklist.advance(stepId, evidence, notes)
                            if (advanced.ok) {
                                if (evidence.isNotBlank()) notes.add(evidence, AgentNotes.TAG_RESULT, logN)
                                phaseGate.onStepAdvanced()
                                // 1.0.120 — 단계 전환: 이전 단계에서 쌓인 open_app 등 반복 카운트를 모두 지워 다음 단계에서 정상 재호출 허용
                                toolGuard.resetForNextPhase()
                                set { it.copy(checklist = checklist.steps(), notesCount = notes.size) }
                            }
                            ExecResult(advanced.ok, advanced.message)
                        } else if (fromPlan && PlanFirst.staleIdTarget(
                                action, curSnap?.signature, planBaseSig,
                                idEditableNow = action.name == "type" && run {
                                    val sid = action.args.optString("id").trim().toDoubleOrNull()?.toInt()
                                    sid != null && curSnap?.elements?.firstOrNull { it.index == sid }?.editable == true
                                },
                            )) {
                            // 1.0.54 — 화면이 바뀌어 [번호]가 다른 요소를 가리킬 수 있으면 누르지 않고 재계획을 요청한다
                            ExecResult(false, "화면이 바뀌어 [번호]가 무효함 — 글자(라벨) 타겟이나 새 계획이 필요함", targetMissing = true)
                        } else if (preVerifyFailure != null) {
                            // 1.0.123 — 실행 직전 대상 재확인 실패: 엉뚱한 좌표 클릭을 막고 다음 스텝에 Vision 으로 재탐색
                            forceVisionNext = true
                            preVerifyFailure
                        } else execute(action, curSnap).also { r ->
                            if (dKey != null && r.ok) doneCache[dKey] = logN to r.observation
                            // 바뀐 내용을 다시 확인할 수 있도록, 관련된 읽기 결과는 버린다
                            when (action.name) {
                                "add_event" -> doneCache.keys.removeAll { it.startsWith("cal|") }
                                "save_file", "save_docx", "save_pdf", "mkdir", "move_file", "rename_file" -> doneCache.keys.removeAll { it.startsWith("list|") || it.startsWith("read|") }
                                "create_schedule", "delete_schedule" -> doneCache.keys.removeAll { it.startsWith("schedlist|") }
                            }
                        }
                        // 1.0.85 — 실제로 누른 클릭 계열 행동을 기록한다 (차단된 행동은 기록하지 않음)
                        if (loopSig != null) loopGuard.record(loopSig, loopLabel, logN)
                        result.file?.let { f -> if (outFiles.none { it.path == f.path }) outFiles += f }
                        var obs = result.observation
                        // 1.0.99 — 같은 도구 반복 2회째는 관찰 결과·다음 프롬프트에 경고를 붙인다
                        if (toolDecision.verdict == ToolLoopGuard.Verdict.WARN) {
                            obs += "\n⚠️ " + ToolLoopGuard.REPEAT_WARNING
                            warnings += ToolLoopGuard.REPEAT_WARNING
                        }

                        // 5) 화면 변화 확인 (보고서 6.1 '화면 변화 감지')
                        var after: ScreenSnapshot? = null
                        // 1.0.84 — 탭 검증 실패 시 넣을 경고 (다른 후보 안내)
                        var unverifiedWarning: String? = null
                        if (result.uiAction && svc != null) {
                            // 앱 열기·주소 열기는 최소 대기만 두고, 화면이 실제로 바뀔 때까지 짧게 더 기다린다
                            val fastSwitch = action.name == "open_app" || action.name == "open_url"
                            // 1.0.81 — 탭 직후 최소 안정화 대기: 렌더링·애니메이션 시작 전에 스냅샷을 떠 '변화 없음'으로 오판하지 않는다
                            //          (접근성 창·콘텐츠 이벤트가 먼저 오면 잠잠해지는 대로 바로 진행)
                            val isTapAction = action.name in PlanFirst.TAP_ACTIONS
                            val minWait = when {
                                fastSwitch -> minOf(app.settings.settleMs.toLong(), 120L)
                                // 1.0.123 — 속도↔정확도 슬라이더: 클릭 후 화면 안정화 대기 20ms ↔ 110ms ↔ 260ms 보간
                                isTapAction -> uiSettleWaitMs
                                else -> minOf(app.settings.settleMs.toLong(), FAST_BATCH_SETTLE_MAX_MS)
                            }
                            if (!fastSwitch && isTapAction) {
                                svc.awaitTapSettle(minWait)
                            } else if (!fastSwitch && i < actions.lastIndex) {
                                svc.awaitIdle(minWait, quietMs = 40, maxMs = SCREEN_MID_IDLE_MAX_MS)
                            } else {
                                svc.awaitIdle(minWait, quietMs = 60, maxMs = SCREEN_STEP_IDLE_MAX_MS)
                            }
                            after = runCatching { svc.snapshot() }.getOrNull()
                            if (fastSwitch && after != null && curSnap != null &&
                                after.packageName == curSnap.packageName && after.signature == curSnap.signature) {
                                var waited = 0L
                                while (waited < SCREEN_SWITCH_WAIT_MAX_MS && after != null &&
                                    after.packageName == curSnap.packageName && after.signature == curSnap.signature) {
                                    delay(SCREEN_SWITCH_WAIT_STEP_MS); waited += SCREEN_SWITCH_WAIT_STEP_MS
                                    after = runCatching { svc.snapshot() }.getOrNull() ?: after
                                }
                                if (waited > 0L) svc.awaitIdle(SCREEN_IDLE_WAIT_MS)
                            }
                            if (after != null) {
                                // 1.0.81 — 화면 변화 종합 판정: 트리 signature · 패키지명 · 포커스 · 전체 픽셀 · 국소 영역 변화를 함께 본다
                                var changedNow = curSnap == null || after.packageName != curSnap.packageName || after.signature != curSnap.signature
                                if (!changedNow && result.ok && svc != null) {
                                    val afterGrid = runCatching { svc.thumbnailGrid() }.getOrNull()
                                    val delta = PixelChange.assess(false, false, false, beforePixelGrid, afterGrid)
                                    if (delta.pixelChanged) {
                                        changedNow = true
                                        obs += " (트리 동일 · 픽셀 변화 감지)"
                                    } else if (delta.localChanged) {
                                        changedNow = true
                                        obs += " (트리 동일 · 국소 영역 변화 감지)"
                                    }
                                }
                                // 1.0.114 — 스냅샷 비교가 같아도 실시간 접근성 이벤트(토스트·체크/선택 토글·텍스트·클릭·스크롤·창 전환)가 있었으면 진전으로 인정한다
                                val journalProgress = runCatching { svc.hasJournalProgressSince(actionStartMs) }.getOrDefault(false)
                                if (!changedNow && journalProgress) {
                                    changedNow = true
                                    obs += " (실시간 이벤트 변화 감지)"
                                }
                                if (!changedNow) obs += " (화면 변화 없음)"
                                // 1.0.114 — 비전 없이도 방금 화면에서 일어난 변화를 글로 읽을 수 있게 요약 블록을 붙인다
                                val journalSummary = runCatching { svc.journalSince(actionStartMs) }.getOrDefault("")
                                if (journalSummary.isNotBlank()) obs += "\n[실시간 화면 변화]\n" + journalSummary

                                // 1.0.84 — 클릭 후 변화 검증: 탭 계열 동작이 화면을 바꾸지 못했으면 '성공'으로 치지 않는다.
                                //          같은 위치 직접 터치 → 가로/세로 스크롤 순서로 안전한 대안을 시도해 보고,
                                //          그래도 그대로면 실패(ok=false)로 기록해 거짓 완료를 막는다.
                                var verifiedTapFailure = false
                                if (result.ok && action.name in PlanFirst.TAP_ACTIONS && !changedNow && !PlanFirst.isOneShotAction(action)) {
                                    val rec = tapRecoveryAfterNoChange(svc, action, curSnap, after)
                                    if (rec.directTapWorked) {
                                        changedNow = true
                                        obs += " · 같은 위치 직접 터치로 화면 바뀜"
                                        if (rec.snapshot != null) after = rec.snapshot
                                    } else {
                                        verifiedTapFailure = true
                                        val triedText = rec.tried.joinToString("→").ifBlank { "없음" }
                                        if (rec.probeChanged && rec.snapshot != null) {
                                            after = rec.snapshot
                                            obs += " · ⚠️ 누르기 실패(화면 변화 없음) → 성공 아님. 대안($triedText)으로 화면을 옮겨 새 후보를 보여 줌"
                                        } else {
                                            obs += " · ⚠️ 누르기 실패(화면 변화 없음) → 성공 아님 (대안 $triedText 모두 무변화)"
                                        }
                                        unverifiedWarning = ScreenVerify.unverifiedTapWarning(action.name, rec.tried, rec.hasHorizontalScroll, rec.hasVerticalScroll)
                                        warnings.clear()
                                        warnings += unverifiedWarning!!
                                    }
                                }
                                // 1.0.117 — 4층 Fast Act & Verify: 0ms 이벤트 저널로 직후 변화를 즉시 판정한다
                                val fast = FastActVerify.verify(svc.screenJournal, actionStartMs, action.name)
                                lastFastVerify = fast
                                if (!changedNow && fast.retryHint.isNotBlank()) obs += " · " + fast.retryHint
                                changedAfterAction = changedNow
                                if (action.name in PlanFirst.TAP_ACTIONS) {
                                    lastTapAction = action
                                    lastTapChanged = changedNow
                                    if (verifiedTapFailure) {
                                        unverifiedStreak++
                                        // 1.0.84 — 화면 변화가 검증되지 않은 탭은 성공으로 치지 않는다 (StepLog ok=false → 거짓 완료 차단)
                                        result = ExecResult(false, obs, uiAction = true)
                                    } else if (changedNow) {
                                        unverifiedStreak = 0
                                    }
                                } else if (changedNow) {
                                    lastTapChanged = true
                                    unverifiedStreak = 0
                                }
                                preSnap = after
                            } else if (action.name in PlanFirst.TAP_ACTIONS) {
                                lastTapAction = action
                                lastTapChanged = false
                                // 1.0.84 — 화면을 읽지 못해 변화를 확인할 수 없으면 성공으로 치지 않는다
                                if (result.ok && !PlanFirst.isOneShotAction(action)) {
                                    unverifiedStreak++
                                    result = ExecResult(false, obs + " · 화면을 읽지 못해 누르기 결과를 확인할 수 없음", uiAction = true)
                                }
                            }
                            // 1.0.36 — 캐시 실행 후 화면 변화가 없거나 실패하면 즉시 캐시를 무효화하고 다음 턴에 모델 호출로 전환
                            // 1.0.127 — 실패한 캐시 엔트리는 즉시 폐기(invalidate) · 같은 실패 시그니처 재시도 금지 · 다음 스텝은 반드시 실제 모델 호출(forceFreshModel)
                            if (cachedRun && cacheKey != null && (!result.ok || after == null || curSnap == null || after.signature == curSnap.signature)) {
                                app.actionCache.invalidate(cacheKey)
                                failedCacheKeys += cacheKey
                                cacheFailStreak++
                                cachedRun = false
                                forceFreshModel = true
                                warnings += ActionRouteCache.CACHE_FAIL_WARNING
                            }
                        }

                        // 1.0.127 — 캐시 재실행 실패(비UI 액션 포함)도 즉시 폐기 · 같은 실패 시그니처 재시도 금지 · 다음 스텝은 실제 모델 호출
                        if (cachedRun && cacheKey != null && !result.ok) {
                            app.actionCache.invalidate(cacheKey)
                            failedCacheKeys += cacheKey
                            cacheFailStreak++
                            cachedRun = false
                            forceFreshModel = true
                            warnings += ActionRouteCache.CACHE_FAIL_WARNING
                        }
                        // 캐시 실행이든 모델 스텝이든 성공하면 연속 캐시 실패 횟수를 초기화한다 (실패 키는 failedCacheKeys 로 계속 차단)
                        if (result.ok) cacheFailStreak = 0
                        if (!result.ok) batchOk = false

                        // 1.0.37 — type/background_web 인자에 금고 비밀번호 평문이 섞여도 기록에는 •••• 로만 남긴다
                        val logArgs = if (action.name in setOf("type", "background_web")) app.vault.scrub(action.args.toString()) else action.args.toString()
                        // 1.0.54 — 계획 스텝은 "계획 2/4 실행 (라벨 클릭: 검색)" 처럼 사고과정에 깔끔히 남긴다
                        val log = if (fromPlan) {
                            StepLog(logN, PlanFirst.stepThought(planDone + 1, planTotal, action), action.name, logArgs, app.vault.scrub(obs), modelLabel, if (i == 0) replyMs else 0L, result.ok)
                        } else {
                            StepLog(logN, VoiceTuning.stripAudioTags(action.thought).trim(), action.name, logArgs, app.vault.scrub(obs), modelLabel, if (i == 0) replyMs else 0L, result.ok)
                        }
                        steps += log
                        publishSteps(steps)
                        if (!result.ok && !result.terminal) set { it.copy(stageMood = Mood.CAUTIOUS) }

                        // 1.0.120 — open_app 이 '이미 현재 화면에 열려 있음' 안내를 돌려준 경우 실패·무진행으로 세지 않는다
                        val alreadyOpenApp = action.name == "open_app" && result.ok && DeviceTools.isAlreadyOpenObservation(obs)

                        // 1.0.99 — 도구 실행 결과 기록: 권한 부족 1회 즉시 종료 · 연속 차단 2회 · 같은 도구 실패 3회면 루프 종료
                        if (trackTool) {
                            // 반복 차단된 호출도 '실패'로 기록한다 — 같은 실패 3회면 즉시 종료 (성공하면 연속 차단 초기화)
                            val follow = toolGuard.afterCall(toolSig, result.ok, obs)
                            val stopMsg = when {
                                toolDecision.stop -> toolDecision.stopMessage
                                follow?.stop == true -> follow.stopMessage
                                else -> ""
                            }
                            if (stopMsg.isNotBlank()) {
                                finalText = stopMsg
                                status = "failed"
                                finalMood = if (ToolLoopGuard.isUnrecoverableFailure(stopMsg)) Mood.APOLOGETIC else Mood.TIRED
                                return@run
                            }
                            // 진전 판정: 화면 변화 · 새 파일 변경 성공 · 처음 성공한 새 도구
                            // 1.0.120 — 이미 열려 있던 앱 open_app · 성공한 add_note/advance_step 도 진전으로 센다 (무진행 오중단 방지)
                            if (result.ok && !loopBlocked && !toolBlocked &&
                                (changedAfterAction || action.name in ToolLoopGuard.PROGRESS_TOOLS || toolDecision.seen == 1 ||
                                    alreadyOpenApp || action.name == "add_note" || action.name == "advance_step")
                            ) stepProgressed = true
                        } else if (action.name !in setOf("done", "fail") && result.ok && !loopBlocked && changedAfterAction) {
                            // 1.0.102 — 화면 조작 도구는 ToolLoopGuard 반복 집계에서 빠지지만, 화면이 실제로 바뀐 UI 조작은 진전으로 센다
                            stepProgressed = true
                        }

                        // 1.0.120 — 진단 로그 기록 + 다음 스텝 상위(생각) 모델 승격 신호 갱신
                        //   (도구·인자·성공/차단 사유·open_app 매칭 결과·모델명·역할·소요시간을 최근 150건 링 버퍼에 남긴다)
                        val stepBlocked = loopBlocked || toolBlocked || phaseBlock.blocked
                        val stepWarned = toolDecision.verdict == ToolLoopGuard.Verdict.WARN
                        afterBlockPrev = stepBlocked
                        afterWarnPrev = stepWarned
                        consecutiveFailures = if (result.ok && !stepBlocked) 0 else consecutiveFailures + 1
                        val diagKind = when {
                            loopBlocked || toolBlocked -> DiagnosticLog.Kind.BLOCK
                            phaseBlock.blocked -> DiagnosticLog.Kind.PHASE
                            stepWarned -> DiagnosticLog.Kind.WARN
                            action.name == "open_app" -> DiagnosticLog.Kind.OPEN_APP
                            !result.ok -> DiagnosticLog.Kind.ERROR
                            else -> DiagnosticLog.Kind.TOOL
                        }
                        runCatching {
                            DiagnosticLog.record(
                                kind = diagKind,
                                tool = action.name,
                                args = DiagnosticLog.argsBrief(action.args.toString()),
                                ok = result.ok,
                                // 1.0.125 — 클릭 자체(dispatchGesture 완료까지) 걸린 시간을 분리 기록: 클릭이 느린지 전후 확인이 느린지 단번에 보인다
                                detail = obs + if (result.tapMs > 0L) " · " + StepLatency.tapLabel(result.tapMs) else "",
                                model = modelLabel,
                                role = stepRole,
                                durationMs = System.currentTimeMillis() - toolStartMs,
                            )
                        }
                        // 1.0.123 — 매 화면 조작 스텝 구간별 지연 한 줄: 캡처 · OCR · 모델(이름) · 실행 · 합계 (목표 1000ms, 초과 구간 [느림])
                        runCatching {
                            val execMs = System.currentTimeMillis() - toolStartMs
                            val stepTotalMs = SystemClock.uptimeMillis() - stepStartMs
                            val modelMsForLog = if (i == 0) replyMs else 0L
                            DiagnosticLog.record(
                                kind = DiagnosticLog.Kind.INFO,
                                tool = "스텝 지연",
                                ok = true,
                                detail = StepLatency.format(captureMs, ScreenOcrAssist.lastReadMs, modelLabel, modelMsForLog, execMs, stepTotalMs),
                                model = modelLabel,
                                role = stepRole,
                                durationMs = stepTotalMs,
                            )
                        }

                        // 같은 행동 반복 감지
                        if (steps.size >= 3) {
                            val tail = steps.takeLast(3)
                            if (tail.all { it.action == tail[0].action && it.args == tail[0].args }) {
                                warnings += "같은 행동(${tail[0].action})을 3번 반복했다. 효과가 없으니 다른 방법을 써라."
                            }
                        }

                        if (result.terminal) {
                            // done.answer 에 [mood:…] 태그가 붙어 있으면 떼어 내고 표정으로 반영한다
                            val (ans, tagMood) = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(result.answer.orEmpty()))
                            // JSON 'done' 에 '화면을 조작할 수 없다'는 거절을 담아 끝내려 해도 완료로 받지 않는다
                            if (action.name == "done" && Prompt.looksLikeRefusal(ans)) {
                                refusalCount++
                                set { it.copy(stageMood = Mood.CAUTIOUS) }
                                steps[steps.lastIndex] = log.copy(
                                    action = "거절", ok = false,
                                    observation = "거절·변명 응답(실행 안 함): " + ans.take(200),
                                )
                                publishSteps(steps)
                                warnings.clear()
                                warnings += refusalWarning(backgroundHint)
                                if (refusalCount >= 3) { finalText = "모델이 실행을 거절해 작업을 멈췄습니다."; finalMood = Mood.APOLOGETIC; return@run }
                                break
                            }
                            // 1.0.36 — 도구 미호출 거짓 done 차단: open_url/open_app 등 실제 조작 없이 "열었습니다" 보고면 수락하지 않고 재시도
                            if (action.name == "done" && !Prompt.verifyActionBeforeDone(goal, ans, steps.dropLast(1))) {
                                falseDoneGuards++
                                set { it.copy(stageMood = Mood.CAUTIOUS) }
                                steps[steps.lastIndex] = log.copy(
                                    action = "거짓완료", ok = false,
                                    observation = "도구 호출 없이 완료 보고함: " + ans.take(160),
                                )
                                publishSteps(steps)
                                warnings.clear()
                                warnings += Prompt.FALSE_DONE_WARNING
                                if (falseDoneGuards <= MAX_FALSE_DONE_GUARDS) break
                                // 두 번 넘게 거짓 보고를 반복하면 더 붙잡지 않고 정직하게 실패로 마무리한다
                                finalText = "실제로 실행하지 못한 채 완료 보고만 반복했어요(도구 호출 0회). 앱/웹 제어 권한과 화면 상태를 확인한 뒤 다시 시도해 줘."
                                status = "failed"
                                finalMood = Mood.APOLOGETIC
                                return@run
                            }
                            // 1.0.84 — 마지막 탭 계열 시도가 검증 실패(화면 변화 없음)인데 done 으로 완료 보고하면 받지 않는다 (거짓 완료 차단)
                            if (action.name == "done" && ScreenVerify.blocksDoneAfterUnverified(steps.dropLast(1))) {
                                falseDoneGuards++
                                set { it.copy(stageMood = Mood.CAUTIOUS) }
                                steps[steps.lastIndex] = log.copy(
                                    action = "거짓완료", ok = false,
                                    observation = "화면 변화를 확인하지 못한 채 완료 보고함: " + ans.take(160),
                                )
                                publishSteps(steps)
                                warnings.clear()
                                warnings += ScreenVerify.FALSE_DONE_UNVERIFIED_WARNING
                                if (falseDoneGuards <= ScreenVerify.MAX_FALSE_DONE) break
                                // 두 번 넘게 검증 없는 완료 보고를 반복하면 완료로 포장하지 않고 정직하게 실패로 마무리한다
                                finalText = ScreenVerify.unverifiedStopMessage(steps.dropLast(1))
                                status = "failed"
                                finalMood = Mood.APOLOGETIC
                                return@run
                            }
                            finalText = ans
                            status = if (action.name == "done") "done" else "failed"
                            finalMood = tagMood ?: Prompt.moodOf(action.mood)
                                ?: if (action.name == "done") Mood.COMPLETE else Mood.APOLOGETIC
                            leftApp = steps.dropLast(1).lastOrNull()?.action in setOf("open_app", "open_url")
                            return@run
                        }

                        // 1.0.84 — 화면 변화가 검증되지 않는 탭이 연속으로 이어지면 더 붙잡지 않고 정직하게 실패로 멈춘다 (거짓 완료 없음)
                        if (!result.terminal && ScreenVerify.shouldAbortUnverified(unverifiedStreak)) {
                            finalText = ScreenVerify.unverifiedStopMessage(steps)
                            status = "failed"
                            finalMood = Mood.APOLOGETIC
                            return@run
                        }

                        // 1.0.54 — 선계획 실행 판정: 성공하면 다음 계획 단계를 AI 재호출 없이 이어서, 실패·미발견·반복 무변화면 AI 재계획
                        if (fromPlan) {
                            // 1.0.81 — 위에서 종합 판정한 changedAfterAction(트리·포커스·패키지·픽셀·국소 변화)을 그대로 쓴다
                            var noChange = result.uiAction && after != null && curSnap != null && !changedAfterAction
                            if (noChange) planNoChange++ else if (result.uiAction) planNoChange = 0
                            val outcome = PlanFirst.StepOutcome(result.ok, result.targetMissing, noChange, result.uiAction)
                            val nextPlanAction = pendingPlan.elementAtOrNull(1)
                            val verdict = PlanFirst.verdict(outcome, planNoChange, pendingPlan.size > 1, action, nextPlanAction)
                            when (verdict) {
                                PlanFirst.Verdict.CONTINUE -> {
                                    pendingPlan.removeFirst()
                                    planDone++
                                    // 같은 화면에서 성공한 계획 스텝은 로컬 액션 캐시에도 저장 (반복 실행 시 AI 호출 0회)
                                    // 1.0.127 — 금고 자리표시자가 든 입력 행동은 절대 캐시에 저장하지 않는다
                                    if (!cachedRun && cacheKey != null && result.ok && cacheKey !in failedCacheKeys) {
                                        val argsText = action.name + " " + action.args.toString()
                                        if (!ActionRouteCache.isRisky(goal, argsText) && ActionRouteCache.isActionCacheable(action.name, action.args.toString())) {
                                            app.actionCache.put(
                                                cacheKey,
                                                ActionRouteCache.CachedRoute(listOf(action.name to action.args.toString()), thought = action.thought, summary = action.summary),
                                            )
                                        }
                                    }
                                }
                                PlanFirst.Verdict.CONFIRM -> {
                                    pendingPlan.removeFirst()
                                    planDone++
                                    planNoChange = 0
                                    warnings.clear()
                                    warnings += PlanFirst.confirmNote(planTotal)
                                    set { it.copy(status = "계획 ${planDone}/${planTotal} 완료 · 결과 확인 중", stageMood = Mood.SCRUTINIZING) }
                                }
                                PlanFirst.Verdict.REPLAN -> {
                                    val why = if (!result.ok) obs.take(120) else "화면 변화 없음이 ${planNoChange}번 이어짐"
                                    warnings.clear()
                                    // 1.0.62 — 실행은 성공했는데 트리가 그대로일 수 있음을 알려 같은 버튼 무한 재클릭을 막는다
                                    warnings += PlanFirst.replanNote(planDone + 1, planTotal, action, why, pendingPlan.drop(1), actionSucceeded = result.ok)
                                    // 1.0.84 — 탭 검증 실패면 다른 후보 안내를 함께 남긴다
                                    unverifiedWarning?.let { warnings += it }
                                    pendingPlan.clear()
                                    planNoChange = 0
                                    replanning = true
                                    set { it.copy(status = "예상과 달라 다시 판단 중", stageMood = Mood.CAUTIOUS) }
                                }
                            }
                            // 이번 루프에서는 계획 한 단계만 실행한다 (다음 루프에서 AI 호출 없이 다음 단계 / 재계획 호출)
                            break
                        }

                        // 묶음의 다음 행동을 계속할지 판단
                        if (i < actions.lastIndex) {
                            // 1.0.123 — 0.35 이상(균형·정확도)에서는 클릭·입력 1회 뒤 항상 새 화면을 확인하고 다음 동작을 정한다
                            if (!allowBlindBatch) break
                            if (!result.ok) break
                            val next = actions[i + 1]
                            var nextSnap = curSnap
                            if (result.uiAction) {
                                val changed = after != null && curSnap != null &&
                                    (after.packageName != curSnap.packageName || after.signature != curSnap.signature)
                                var allow = !changed
                                if (changed && after != null) {
                                    // click → type 이 같은 입력창 포커스 목적이면 바뀐 화면에서 id 가 유효한지 보고 진행
                                    if (action.name == "click" && next.name == "type") {
                                        val snapAfter = after
                                        val cid = action.args.optString("id").trim().toDoubleOrNull()?.toInt()
                                        val tid = next.args.optString("id").trim().toDoubleOrNull()?.toInt()
                                        val nel = tid?.let { id -> snapAfter.elements.firstOrNull { it.index == id } }
                                        if (tid == null || nel?.editable == true || (tid == cid && snapAfter.elements.any { it.editable })) allow = true
                                    } else if (next.name == "wait" && after.packageName == curSnap?.packageName) {
                                        // 스크롤·클릭 뒤 잠깐 기다리는 것은 그대로 진행
                                        allow = true
                                    }
                                }
                                if (after != null) nextSnap = after
                                if (!allow) break
                            }
                            // 남은 행동이 번호를 참조하는데 새 화면에서 그 번호가 사라졌으면 멈춘다
                            val nid = next.args.optString("id").trim().toDoubleOrNull()?.toInt()
                            // 1.0.126 — OCR 번호(ocrPoints)도 유효한 번호로 인정하고, elements 배열 인덱스가 아니라 표시 번호 index 로 확인한다
                            if (nid != null && next.name in setOf("click", "long_click", "type", "scroll") &&
                                nextSnap != null && nextSnap.elements.none { it.index == nid } && nid !in nextSnap.ocrPoints.keys) break
                            curSnap = nextSnap
                        }
                    }
                    // 1.0.36 — 성공한 단일/배치 액션을 같은 화면용 로컬 LRU 캐시에 저장 (삭제·결제·전송 등 위험 키워드는 제외)
                    // 1.0.127 — 실패한 실행은 저장하지 않는다 · 금고 자리표시자({{VAULT:...}})가 든 type/paste_text 는 절대 저장 금지 · 실패 시그니처 키는 다시 저장 금지
                    if (!fromPlan && !cachedRun && batchOk && cacheKey != null && cacheKey !in failedCacheKeys && executed > 0) {
                        val batchRoutes = actions.take(executed).map { it.name to it.args.toString() }
                        val argsText = batchRoutes.joinToString(" ") { (n, a) -> "$n $a" }
                        if (!ActionRouteCache.isRisky(goal, argsText) && ActionRouteCache.isRouteCacheable(batchRoutes)) {
                            app.actionCache.put(
                                cacheKey,
                                ActionRouteCache.CachedRoute(
                                    batchRoutes,
                                    thought = head.thought,
                                    summary = head.summary,
                                ),
                            )
                        }
                    }
                    // 1.0.99 — 무진행 스텝 기록: 8회 연속 진전(화면 변화·새 파일 변경·새 성공 도구)이 없으면 자동 중단
                    progressTracker.record(stepProgressed)
                    if (progressTracker.shouldStopNonProgress()) {
                        finalText = progressTracker.nonProgressStopMessage(progress, steps.takeLast(3).joinToString(" / ") { "${it.action} → ${it.observation.take(60)}" })
                        status = "failed"
                        finalMood = Mood.TIRED
                        return@run
                    }
                    n += (executed - 1).coerceAtLeast(0)
                    // 1.0.99 — 진전이 있는 동안에는 maxSteps 한도에 닿아도 자동으로 50씩 늘려 일하다 끊기지 않게 한다
                    progressTracker.extendIfNeeded(n)
                }
                finalText = "최대 단계(${progressTracker.currentLimit()})에 도달해 멈췄습니다. 지금까지: " +
                    (progress.ifBlank { steps.takeLast(3).joinToString(" / ") { "${it.action} → ${it.observation.take(60)}" } })
                finalMood = Mood.TIRED
            }
        } catch (e: CancellationException) {
            // 1.0.120 — 작업 시간 제한(15분) 제거: 사용자가 정지를 누르거나 취소될 때만 여기로 온다
            status = "stopped"
            finalText = "작업을 중지했습니다."
            finalMood = Mood.PAUSED
        } catch (e: LlmException) {
            finalText = e.message ?: "AI 모델 호출 실패"
            finalMood = Mood.APOLOGETIC
        } catch (e: Exception) {
            finalText = "오류로 멈췄습니다: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            finalMood = Mood.APOLOGETIC
        } finally {
            finish(goal, finalText, status, steps, startedAt, leftApp, finalMood, outFiles, fileOrganizeTask)
        }
    }

    private fun publishSteps(steps: List<StepLog>) = set { it.copy(steps = steps.toList()) }

    private fun finish(
        goal: String, text: String, status: String, steps: List<StepLog>, startedAt: Long,
        leftApp: Boolean = false, mood: Mood? = null, files: List<GeneratedFileAttachment> = emptyList(),
        fileOrganizeTask: Boolean = false,
    ) {
        // 화면을 이미 조작한 뒤라면 처음부터 되풀이하지 않도록 [재전송] 을 붙이지 않는다
        // 1.0.99 — 스텝이 있거나 최대 단계·무진행·반복 차단·권한 부족으로 멈춘 보고는 연결 끊김(lost)으로 마스킹하지 않는다 ([FailureNotice])
        // 1.0.124 — 작업 종료 시 System 1 로컬 반사 규칙을 안전 중지한다
        runCatching { ReflexEngine.safeStop() }
        val lost = lostConnection(status, text, steps.size)
        if (lost) markLastUserFailed()
        val clean = Prompt.extractMoodTag(Prompt.stripJsonEnvelope(if (lost) OfflineChatPolicy.LOST_MESSAGE else text)).first
        val parts = VoiceTuning.splitDisplayAndScript(clean)
        // 1.0.37 — 답변에 금고 비밀번호 평문이 섞이면 •••• 로 정화
        // 1.0.99 — 실패에는 실제 원인 한 줄을 그대로 붙인다 (예: 요청 시간 초과 · API 한도 초과(429) · 오프라인 상태)
        val failureCause = if (status == "failed") FailureNotice.causeOf(text, offline = runCatching { app.router.isOffline() }.getOrDefault(false)) else ""
        // 1.0.120 — 작업 단위 결과 요약도 진단 로그에 남긴다 (완료/실패/정지를 필터로 바로 확인)
        runCatching {
            DiagnosticLog.record(
                kind = if (status == "failed") DiagnosticLog.Kind.ERROR else DiagnosticLog.Kind.INFO,
                tool = "작업 $status",
                args = DiagnosticLog.argsBrief(goal),
                ok = status == "done",
                detail = clean.take(200),
                model = _state.value.activeModel,
                durationMs = System.currentTimeMillis() - startedAt,
            )
            // 1.0.123 — 작업 종료 시 모델 건강 요약(가능 / 대기 / 제외)
            DiagnosticLog.record(
                kind = DiagnosticLog.Kind.INFO, tool = "모델 건강", ok = true,
                detail = app.router.healthSummary(),
            )
        }
        val answer = app.vault.scrub(parts.displayText).let { Prompt.stripMoodTags(it) }.ifBlank { if (status == "done") "완료했습니다." else "작업을 끝내지 못했습니다." }
            .let { RichBlockParser.stripStrayBoxMarkers(it) }
            // 1.0.101 — 파일 정리 작업인데 실제 성공한 move_file·rename_file 이 0건인데도 "이동 완료"·"분류 완료"·"정리했어" 라고
            //           보고하면 정직한 0건 안내를 덧붙여 거짓 완료 보고를 막는다 (FileOrganizeSummary)
            .let { if (status == "done") FileOrganizeSummary.honestAnswer(it, FileOrganizeSummary.count(steps.map { s -> s.action to s.ok }), fileOrganizeTask) else it }
            .let { if (status == "failed") FailureNotice.withCause(it, failureCause) else it }
            // 1.0.124 — 기기 조작 done.answer 에 남은 <bubble> 태그 100% 제거
            .let { BubbleTags.strip(it) }
        val speech = parts.ttsScript.ifBlank { answer }
        val safeSpeech = app.vault.scrub(speech)
        // 1.0.78 — 도구 결과 직후 경로: 답이 정해지자마자 말부터 시작한다
        //          (말풍선 저장·기록·화면 상태 갱신·복귀 같은 후처리보다 먼저 speaker.say() 를 호출한다)
        if (!isStaleBackgroundCall() && status != "stopped" && app.settings.voiceFeedback != "off" && !app.voiceWorkerTrack) {
            val spokenText = VoiceTuning.stripForSpeech(safeSpeech)
            // 1.0.85 — 기기 조작·자동화 작업은 조용히 실행하고 최종 보고만 짧은 1~2문장으로 읽는다
            val automationTask = steps.any {
                it.action in PlanFirst.TAP_ACTIONS || it.action in setOf("open_app", "open_url", "type", "paste_text", "set_text", "scroll", "swipe", "key", "back", "home")
            }
            val brief = if (automationTask) VoiceTuning.shortReport(spokenText) else spokenText
            if (brief.isNotBlank()) {
                app.speaker.say(if (app.voiceCallActive) VoiceTuning.trimForSpeech(brief, VoiceTuning.VOICE_CALL_MAX_CHARS) else brief, flush = true, onDone = { afterSpeech() })
            }
        }
        // 이번 작업에서 실제로 실행한 핵심 행동을 요약해 둔다 — 다음 턴에 모델이 바뀌어도 이 맥락을 함께 받는다
        summarizeActions(steps).takeIf { it.isNotBlank() }?.let { recentActions = it }
        addChat(ChatItem(if (status == "done") Role.NEXUS else Role.SYSTEM, answer, model = steps.lastOrNull()?.model.orEmpty(), generatedFiles = files.toList(), thinkingFailed = status != "done"))
        app.history.add(TaskRecord(System.currentTimeMillis(), goal, answer, status, steps.toList(), startedAt, System.currentTimeMillis()))

        val svc = NexusAccessibilityService.instance
        val ownFront = svc?.let { runCatching { it.snapshot().ownAppInFront }.getOrNull() } ?: true
        completeRemote(RemoteOutcome(status == "done", answer))
        val end = System.currentTimeMillis()
        val endMood = mood ?: when (status) {
            "done" -> Mood.COMPLETE
            "stopped" -> Mood.PAUSED
            else -> Mood.APOLOGETIC
        }
        set {
            it.copy(
                running = false, pendingQuestion = null, activeModel = "",
                status = when (status) { "done" -> "완료"; "stopped" -> "중지됨"; else -> "실패" },
                lastStatus = status,
                lastFailureCause = failureCause,
                finishedAt = end,
                stageMood = null, responseMood = endMood, responseMoodAt = end,
                // 1.0.81 — 화면 위 "녹스 완료" 결과 배지/패널 제거 (화면 조작 후 불필요한 완료 배지가 남지 않게)
                overlayResult = null,
            )
        }
        // 1.0.78 — 발화는 위에서 답이 정해지자마자 이미 시작했다 (후처리 뒤로 밀리지 않게)
        if (app.settings.returnToAppWhenDone && !ownFront && status != "stopped" && !leftApp) {
            runCatching {
                app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
    }

    private fun nowText(): String = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.KOREAN).format(Date())

    // ─────────── 행동 실행 ───────────

    class ExecResult(
        val ok: Boolean,
        val observation: String,
        val uiAction: Boolean = false,
        val terminal: Boolean = false,
        val answer: String? = null,
        /** 1.0.25 — 이 실행으로 만든 파일 (채팅 다운로드 카드로 붙인다) */
        val file: GeneratedFileAttachment? = null,
        /** 1.0.54 — 글자 라벨 타겟을 화면에서 찾지 못해 계획 재수정이 필요한 상태 */
        val targetMissing: Boolean = false,
        /** 1.0.125 — 클릭 자체(dispatchGesture 완료까지) 걸린 시간(ms) — 0 이면 클릭이 아닌 동작 */
        val tapMs: Long = 0L,
    )

    private fun elementAt(snap: ScreenSnapshot?, id: Int?): UiElement? {
        if (snap == null || id == null) return null
        // 1.0.119 — 화면 스냅샷 번호는 [1]부터 시작한다.
        // 1.0.126 — 0-based 로 추측해 엉뚱한 요소를 누르던 위험한 getOrNull(id) 폴백을 제거했다. (index == id 정확 일치만)
        if (id < 1) return null
        return snap.elements.firstOrNull { it.index == id }
    }

    /**
     * 1.0.127 — id 인자가 숫자 번호뿐 아니라 viewId 문자열("key1" · "id:key1")일 때도 현재 화면에서 요소를 찾는다.
     *  숫자면 1-based index 정확 일치, 숫자가 아니면 viewId 대소문자 무시 정확 → 포함 일치(단일 또는 클릭 가능 우선).
     */
    private fun elementAtByIdOrViewId(snap: ScreenSnapshot?, rawId: String?): UiElement? {
        if (snap == null || rawId.isNullOrBlank()) return null
        val refs = snap.elements.map { ViewIdMatcher.Ref(it.index, it.viewId, it.clickable || it.editable) }
        val idx = ViewIdMatcher.resolveIndex(rawId, refs) ?: return null
        return snap.elements.firstOrNull { it.index == idx }
    }

    /** 안전선: 1.0.14부터는 중간 차단·승인이 없다 (Safety 가 항상 ALLOW). */
    private fun gate(target: String): ExecResult? {
        val v = Safety.checkTarget("click", target)
        return if (v.level == Safety.Level.BLOCK) {
            ExecResult(false, "차단됨: ${v.reason} 사용자에게 직접 하도록 안내하고 done 으로 마무리하라.")
        } else null
    }

    /** 1.0.86 — GitHub 전권 에이전트 토큰: 설정(SecureStore github_token) → 기존 플러그인 토큰(key_github) 순 */
    private fun githubToken(): String =
        (app.secure.get(GitHubTools.KEY_GITHUB_TOKEN) ?: app.secure.get(PluginRegistry.KEY_GITHUB)).orEmpty().trim()

    /**
     * 1.0.86 — 백그라운드 웹 작업 완주 루프(최대 15스텝 See → Act → Verify).
     *  숨은 오프스크린 WebView 의 DOM 인터랙티브 맵(+필요 시 Canvas 스크린샷)을 최상위 모델에 보여 주고
     *  web_open/click/type/scroll/eval 을 반복해 화면을 뺏지 않고 끝까지 끝낸다.
     */
    private suspend fun runWebTaskAgent(goal: String, startUrl: String = "", maxSteps: Int = WebDomMap.MAX_STEPS): String {
        val loop = WebAgentLoop(
            engine = app.backgroundWeb,
            ask = { system, user, images ->
                val reply = app.router.complete(
                    hedgeAfterMs = 2_500L,
                    attemptTimeoutMs = 60_000L,
                    domain = TaskDomain.CODING,
                    visionFirst = images.isNotEmpty(),
                    onPick = { reason -> set { it.copy(status = reason.take(80)) } },
                    onSwitch = { why -> set { it.copy(status = why.take(80), stageMood = Mood.CAUTIOUS) } },
                ) { item ->
                    set { it.copy(stageMood = Mood.THINKING) }
                    LlmRequest(
                        system = system + vaultPromptSuffix() + memorySuffix(goal),
                        user = user,
                        imagesJpegB64 = if (item.vision) images else emptyList(),
                        maxTokens = 2048,
                    )
                }
                reply.text
            },
            onStatus = { s -> set { it.copy(status = s.take(80), stageMood = Mood.WORKING) } },
        )
        return loop.run(goal, startUrl, maxSteps)
    }

    /** 1.0.124 — 반사 규칙의 남은 만료 시간(초) — 진단 로그용 */
    private fun reflexTtlSec(rule: ReflexRule): Long =
        ((rule.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L)

    private suspend fun execute(a: AgentAction, snap: ScreenSnapshot?): ExecResult {
        val args = a.args
        val svc = NexusAccessibilityService.instance
        val ctx = svc ?: app
        fun needSvc(): ExecResult? = if (svc == null) ExecResult(false, "접근성 서비스가 꺼져 있어 화면 조작을 할 수 없음") else null
        fun intArg(vararg keys: String): Int? = keys.firstNotNullOfOrNull { k -> if (args.has(k)) args.optString(k).trim().toDoubleOrNull()?.toInt() else null }
        fun strArg(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> args.optString(k).takeIf { it.isNotBlank() && it != "null" } }.orEmpty()

        // 1.0.25 — 활성 에이전트(Gem)의 꺼진 권한은 프롬프트에서 뺄 뿐 아니라 실행 단계에서도 차단한다
        GemPolicy.blockedReason(activeGem(), a.name)?.let { return ExecResult(false, it) }

        return try {
            when (a.name) {
                // ── 직접 실행 ──
                "search_web" -> {
                    val q = strArg("query", "q", "text")
                    set { it.copy(status = "검색: $q") }
                    ExecResult(true, Safety.quoteExternal(WebTools.search(app.http, q)))
                }
                "fetch_page" -> {
                    // 1.0.119 [P1-8] — 프롬프트 명세("최대 6개 동시")와 일치시킨다 (take(3) → take(6))
                    val urls = args.optJSONArray("urls")?.let { arr -> (0 until arr.length()).map { arr.optString(it).trim() } }
                        ?.filter { it.startsWith("http") }?.distinct()?.take(6).orEmpty()
                    if (urls.size > 1) {
                        // 여러 페이지를 동시에 읽는다 (한 단계로 끝나서 빠르다)
                        set { it.copy(status = "페이지 ${urls.size}개를 동시에 읽는 중") }
                        val pages = coroutineScope {
                            urls.map { u -> async { u to runCatching { WebTools.fetch(app.http, u, 3500) }.getOrElse { e -> "읽기 실패: ${e.message}" } } }.awaitAll()
                        }
                        ExecResult(true, pages.joinToString("\n\n") { (u, t) -> "## $u\n" + Safety.quoteExternal(t) })
                    } else {
                        val u = urls.firstOrNull() ?: strArg("url", "link")
                        set { it.copy(status = "페이지 읽는 중: ${u.take(60)}") }
                        ExecResult(true, Safety.quoteExternal(WebTools.fetch(app.http, u)))
                    }
                }
                "open_app" -> {
                    val (ok, msg) = DeviceTools.openApp(ctx, strArg("name", "app", "package"))
                    ExecResult(ok, msg, uiAction = ok)
                }
                "list_apps" -> {
                    // 1.0.118 — 기기에 설치된 실제 앱 목록(전체/query 검색)을 '앱이름 (패키지명)' 형식으로 돌려준다
                    val (ok, msg) = DeviceTools.listApps(ctx, strArg("query", "q", "name", "filter", "keyword"))
                    ExecResult(ok, msg)
                }
                "open_url" -> {
                    val (ok, msg) = DeviceTools.openUrl(ctx, strArg("url", "link"))
                    ExecResult(ok, msg, uiAction = ok)
                }
                "read_calendar" -> {
                    val (ok, msg) = DeviceTools.readCalendar(app, strArg("start", "date").ifBlank { null }, intArg("days") ?: 1)
                    ExecResult(ok, msg)
                }
                "add_event" -> {
                    val title = strArg("title", "name")
                    val start = strArg("start", "begin", "datetime")
                    val (r, msg) = DeviceTools.addEvent(ctx, title, start, strArg("end").ifBlank { null }, strArg("location"), strArg("description", "memo"))
                    ExecResult(r, msg, uiAction = msg.contains("열었습니다"))
                }
                "set_alarm" -> {
                    val (ok, msg) = DeviceTools.setAlarm(ctx, intArg("hour") ?: 7, intArg("minute", "minutes") ?: 0, strArg("message", "label"))
                    ExecResult(ok, msg)
                }
                "set_timer" -> {
                    val (ok, msg) = DeviceTools.setTimer(ctx, intArg("seconds") ?: ((intArg("minutes") ?: 1) * 60), strArg("message", "label"))
                    ExecResult(ok, msg)
                }
                "list_files" -> {
                    // 1.0.99 — 한 번에 스캔 + 페이지네이션: offset·limit 인자를 그대로 넘긴다 (기본 60 · 최대 100)
                    val folderArg = strArg("folder", "dir", "path").ifBlank { "Download" }
                    val off = intArg("offset", "start") ?: 0
                    val lim = intArg("limit", "count") ?: FileLister.DEFAULT_LIMIT
                    val (ok, msg) = DeviceTools.listFiles(folderArg, strArg("ext", "type").ifBlank { null }, off, lim)
                    ExecResult(ok, msg)
                }
                // 1.0.98 — 파일 정리 도구: 폴더 생성 · 파일 이동 · 이름 변경 (삭제 도구는 없다)
                "mkdir" -> {
                    set { it.copy(status = "폴더 만드는 중…") }
                    val (ok, msg) = DeviceTools.mkdir(strArg("path", "folder", "dir", "name"))
                    ExecResult(ok, msg)
                }
                "move_file" -> {
                    set { it.copy(status = "파일 옮기는 중…") }
                    val (ok, msg) = DeviceTools.moveFile(strArg("from", "src", "source", "path"), strArg("to", "dest", "dst", "target"))
                    ExecResult(ok, msg)
                }
                "rename_file" -> {
                    set { it.copy(status = "파일 이름 바꾸는 중…") }
                    val (ok, msg) = DeviceTools.renameFile(strArg("path", "file", "from"), strArg("new_name", "newName", "name", "to"))
                    ExecResult(ok, msg)
                }
                "read_file" -> {
                    set { it.copy(status = "파일 읽는 중") }
                    val (ok, msg) = DeviceTools.readFile(app, strArg("path", "file"), strArg("pages").ifBlank { null })
                    ExecResult(ok, Safety.quoteExternal(msg))
                }
                "save_file" -> {
                    // 1.0.25 — 보관함·다운로드에 자동 저장하지 않고 아웃박스 파일 + 채팅 다운로드 카드로 전달
                    val r = DeviceTools.saveTextToOutbox(app, strArg("name", "filename"), args.optString("content"))
                    ExecResult(r.ok, r.message, file = r.attachment)
                }
                "save_docx" -> {
                    val r = DeviceTools.saveDocxToOutbox(
                        app, strArg("name", "filename", "file"), strArg("title"), args.optString("content"),
                        open = args.optBoolean("open"),
                    )
                    ExecResult(r.ok, r.message, file = r.attachment)
                }
                "save_pdf" -> {
                    // 1.0.81 — 실제 A4 .pdf 파일 생성 (PdfDocument) + 요청 장수(minPages·targetPages)만큼 부족하면 AI 로 이어 채운다
                    set { it.copy(status = "PDF 만드는 중…") }
                    val name = strArg("name", "filename", "file")
                    val titleIn = strArg("title")
                    val target = intArg("targetPages", "pages", "pageCount")?.takeIf { it in 1..FileExportIntent.MAX_PAGES }
                    val minP = intArg("minPages", "min_pages")?.takeIf { it in 1..FileExportIntent.MAX_PAGES }
                    val (body, pages) = expandPdfContent(titleIn, args.optString("content"), target, minP, _state.value.goal)
                    val title = titleIn.ifBlank { FileExportText.titleFromGoal(_state.value.goal) }
                    if (body.isBlank()) return ExecResult(false, "PDF로 만들 내용이 비어 있어요. content 에 문서 본문을 넣어 다시 호출하라.")
                    val r = DeviceTools.savePdfToOutbox(app, name, title, body, open = args.optBoolean("open"))
                    val want = target ?: minP
                    val note = if (want != null && pages < want) " (요청한 ${want}장보다 ${pages}장 분량으로 부족함 — 내용을 더 늘려 다시 저장하라)" else ""
                    ExecResult(r.ok, r.message + (if (pages > 0) " · 실제 ${pages}장" else "") + note, file = r.attachment)
                }
                // 1.0.96 — 외부 URL(깃허브 릴리스 APK·에셋·일반 파일 링크)을 내려받아 채팅 다운로드·공유 카드로 전달
                "download_file" -> {
                    val url = strArg("url", "link", "address")
                    if (url.isBlank()) return ExecResult(false, "download_file 에는 url 이 필요해요.")
                    set { it.copy(status = "파일 내려받는 중…") }
                    val r = DeviceTools.downloadUrlToOutbox(app, url, strArg("name", "filename", "file"), githubToken())
                    ExecResult(r.ok, r.message, file = r.attachment)
                }
                // 1.0.96 — 기기 안 기존 파일을 아웃박스로 복사해 채팅 다운로드·공유 카드로 띄운다
                "attach_file" -> {
                    val path = strArg("path", "file", "name")
                    if (path.isBlank()) return ExecResult(false, "attach_file 에는 path 가 필요해요.")
                    val r = DeviceTools.attachFileToOutbox(app, path)
                    ExecResult(r.ok, r.message, file = r.attachment)
                }
                "open_file" -> {
                    val (ok, msg) = DeviceTools.openFile(ctx, strArg("path", "file", "name"))
                    ExecResult(ok, msg, uiAction = ok)
                }
                // ── 1.0.124 System 1 로컬 반사신경 도구 ──
                "set_reflex_rule" -> {
                    set { it.copy(status = "System 1 반사 규칙 등록 중…") }
                    val res = ReflexEngine.registerFromArgs(args)
                    if (res.ok && res.rule != null) {
                        DiagnosticLog.record(
                            kind = DiagnosticLog.Kind.INFO, tool = "System 1 반사", args = res.rule.name, ok = true,
                            detail = "규칙 등록 id=${res.rule.id} · ${res.rule.triggerType.name} · ${res.rule.action.type.name} · " +
                                "${if (res.rule.oneShot) "1회" else "반복"} · 만료 ${reflexTtlSec(res.rule)}초",
                        )
                        ExecResult(true, res.message)
                    } else {
                        ExecResult(false, res.message)
                    }
                }
                "list_reflex_rules" -> {
                    ExecResult(true, ReflexEngine.listText())
                }
                "clear_reflex_rules" -> {
                    val (ok, msg) = ReflexEngine.clearFromArgs(args)
                    if (ok) DiagnosticLog.record(kind = DiagnosticLog.Kind.INFO, tool = "System 1 반사", ok = true, detail = msg)
                    ExecResult(ok, msg)
                }
                "remember" -> {
                    val t = strArg("text", "fact")
                    app.memory.add(t)
                    ExecResult(true, "기억함: $t")
                }

                // ── 1.0.23 플러그인 도구 ──
                "get_weather" -> {
                    if (!app.plugins.isEnabled("weather")) return ExecResult(false, "날씨 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val place = strArg("place", "city", "location")
                    set { it.copy(status = "날씨를 확인하는 중") }
                    val out = runCatching { WeatherApi.current(app.http, if (place.isBlank()) "오늘 날씨" else "$place 날씨") }.getOrNull()
                    ExecResult(out != null, out ?: "날씨를 가져오지 못했어요 (네트워크 확인).")
                }
                "search_contacts" -> {
                    if (!app.plugins.isEnabled("contacts")) return ExecResult(false, "연락처 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val q = strArg("query", "name")
                    val out = DevicePlugins.searchContacts(app, q)
                    ExecResult(out != null, out ?: "검색할 연락처 이름을 알려 주세요.")
                }
                "get_location" -> {
                    if (!app.plugins.isEnabled("contacts")) return ExecResult(false, "연락처·위치·클립보드 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val out = DevicePlugins.lastLocation(app)
                    ExecResult(out != null, out ?: "위치를 확인하지 못했어요.")
                }
                "read_clipboard" -> {
                    if (!app.plugins.isEnabled("contacts")) return ExecResult(false, "연락처·위치·클립보드 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val out = DevicePlugins.readClipboard(app)
                    ExecResult(out != null, out ?: "클립보드가 비어 있어요.")
                }
                "github" -> {
                    if (!app.plugins.isEnabled("github")) return ExecResult(false, "GitHub 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val q = strArg("query", "q", "repo", "repo_full_name")
                    if (q.isBlank()) return ExecResult(false, "검색어나 owner/repo 를 알려 주세요.")
                    set { it.copy(status = "GitHub 조회 중: ${q.take(40)}") }
                    val out = runCatching { GitHubApi.lookup(app.http, q, app.secure.get(PluginRegistry.KEY_GITHUB)) }.getOrNull()
                    ExecResult(out != null, out ?: "GitHub 조회 결과를 가져오지 못했어요.")
                }
                // ── 1.0.25 외부 서비스 연동(커넥터) 실제 편집 도구 ──
                "github_edit" -> {
                    if (!app.plugins.isEnabled("github")) return ExecResult(false, "GitHub 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_GITHUB).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "GitHub 토큰이 필요해요. 플러그인 → GitHub에서 토큰을 연결해 주세요.")
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    val path = strArg("path", "file", "filename")
                    if (path.isBlank()) return ExecResult(false, "수정할 파일 경로(path)를 알려 주세요.")
                    val content = args.optString("content")
                    val message = strArg("message", "commit_message").ifBlank { "NOX: update $path" }
                    set { it.copy(status = "GitHub 파일 커밋 중: ${path.take(40)}") }
                    val out = runCatching {
                        GitHubEditApi.putFile(app.http, token, repo, path, content, message, strArg("sha").ifBlank { null }, strArg("branch").ifBlank { null })
                    }.getOrElse { e -> return ExecResult(false, "GitHub 편집 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "github_issue" -> {
                    if (!app.plugins.isEnabled("github")) return ExecResult(false, "GitHub 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_GITHUB).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "GitHub 토큰이 필요해요. 플러그인 → GitHub에서 토큰을 연결해 주세요.")
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    val title = strArg("title", "name")
                    if (title.isBlank()) return ExecResult(false, "이슈 제목(title)을 알려 주세요.")
                    val body = args.optString("body").ifBlank { args.optString("content") }
                    val labels = args.optJSONArray("labels")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                        ?: strArg("labels").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    set { it.copy(status = "GitHub 이슈 작성 중") }
                    val out = runCatching { GitHubEditApi.createIssue(app.http, token, repo, title, body, labels) }
                        .getOrElse { e -> return ExecResult(false, "GitHub 이슈 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "notion_search" -> {
                    if (!app.plugins.isEnabled("notion")) return ExecResult(false, "Notion 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_NOTION).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Notion 토큰이 필요해요. 플러그인 → Notion에서 토큰을 연결해 주세요.")
                    val q = strArg("query", "q", "text")
                    set { it.copy(status = "노션 검색 중: ${q.take(30)}") }
                    val out = runCatching { NotionApi.search(app.http, token, q, strArg("filter", "type").ifBlank { null }) }
                        .getOrElse { e -> return ExecResult(false, "Notion 검색 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "notion_read" -> {
                    if (!app.plugins.isEnabled("notion")) return ExecResult(false, "Notion 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_NOTION).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Notion 토큰이 필요해요. 플러그인 → Notion에서 토큰을 연결해 주세요.")
                    val pageId = strArg("page_id", "pageId", "page", "id", "url")
                    if (pageId.isBlank()) return ExecResult(false, "읽을 노션 페이지 id 또는 URL 을 알려 주세요.")
                    set { it.copy(status = "노션 페이지 읽는 중") }
                    val out = runCatching { NotionApi.readPage(app.http, token, pageId) }
                        .getOrElse { e -> return ExecResult(false, "Notion 읽기 실패: ${e.message?.take(200)}") }
                    ExecResult(true, Safety.quoteExternal(out))
                }
                "notion_append" -> {
                    if (!app.plugins.isEnabled("notion")) return ExecResult(false, "Notion 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_NOTION).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Notion 토큰이 필요해요. 플러그인 → Notion에서 토큰을 연결해 주세요.")
                    val target = strArg("block_id", "page_id", "pageId", "page", "id", "url")
                    if (target.isBlank()) return ExecResult(false, "내용을 추가할 노션 페이지·블록 id 또는 URL 을 알려 주세요.")
                    val text = args.optString("text").ifBlank { args.optString("content") }
                    if (text.isBlank()) return ExecResult(false, "노션에 추가할 내용(text)이 비어 있어요.")
                    set { it.copy(status = "노션에 블록 추가 중") }
                    val out = runCatching { NotionApi.append(app.http, token, target, text) }
                        .getOrElse { e -> return ExecResult(false, "Notion 추가 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "slack_channels" -> {
                    if (!app.plugins.isEnabled("slack")) return ExecResult(false, "Slack 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_SLACK).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Slack Bot 토큰이 필요해요. 플러그인 → Slack에서 토큰을 연결해 주세요.")
                    set { it.copy(status = "Slack 채널 조회 중") }
                    val out = runCatching { SlackApi.channels(app.http, token) }
                        .getOrElse { e -> return ExecResult(false, "Slack 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "slack_send" -> {
                    if (!app.plugins.isEnabled("slack")) return ExecResult(false, "Slack 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_SLACK).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Slack Bot 토큰이 필요해요. 플러그인 → Slack에서 토큰을 연결해 주세요.")
                    val channel = strArg("channel", "channel_id", "to")
                    val text = strArg("text", "message", "content")
                    if (channel.isBlank() || text.isBlank()) return ExecResult(false, "보낼 channel 과 text 가 필요해요.")
                    set { it.copy(status = "Slack 메시지 전송 중") }
                    val out = runCatching { SlackApi.post(app.http, token, channel, text) }
                        .getOrElse { e -> return ExecResult(false, "Slack 전송 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "discord_send" -> {
                    if (!app.plugins.isEnabled("discord")) return ExecResult(false, "Discord 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_DISCORD).orEmpty().trim()
                    if (token.isBlank()) return ExecResult(false, "Discord Bot 토큰이 필요해요. 플러그인 → Discord에서 토큰을 연결해 주세요.")
                    val channel = strArg("channel_id", "channel", "to")
                    val content = strArg("content", "text", "message")
                    if (channel.isBlank() || content.isBlank()) return ExecResult(false, "보낼 channel_id 와 content 가 필요해요.")
                    set { it.copy(status = "Discord 메시지 전송 중") }
                    val out = runCatching { DiscordApi.send(app.http, token, channel, content) }
                        .getOrElse { e -> return ExecResult(false, "Discord 전송 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gmail_search" -> {
                    if (!app.plugins.isEnabled("gmail")) return ExecResult(false, "Gmail 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    // 1.0.37 — 한 번 Google 로그인해 두면 Gmail·Docs·Drive 가 같은 토큰을 자동으로 이어 쓴다
                    val token = app.secure.get(PluginRegistry.KEY_GOOGLE).orEmpty().trim().ifBlank { app.sync.currentGoogleToken().orEmpty() }
                    if (token.isBlank()) return ExecResult(false, "Gmail 은 Google OAuth 토큰이 필요해요. 플러그인 → Gmail에서 토큰을 연결해 주세요.")
                    val q = strArg("query", "q", "text")
                    set { it.copy(status = "Gmail 검색 중") }
                    val out = runCatching { GmailApi.search(app.http, token, q, intArg("max") ?: 5) }
                        .getOrElse { e -> return ExecResult(false, "Gmail 검색 실패: ${e.message?.take(200)}") }
                    ExecResult(true, Safety.quoteExternal(out))
                }
                "gmail_send" -> {
                    if (!app.plugins.isEnabled("gmail")) return ExecResult(false, "Gmail 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val token = app.secure.get(PluginRegistry.KEY_GOOGLE).orEmpty().trim().ifBlank { app.sync.currentGoogleToken().orEmpty() }
                    if (token.isBlank()) return ExecResult(false, "Gmail 발송은 Google OAuth 토큰이 필요해요. 플러그인 → Gmail에서 토큰을 연결해 주세요.")
                    val to = strArg("to", "email", "address")
                    val subject = strArg("subject", "title")
                    val body = args.optString("body").ifBlank { args.optString("content") }
                    if (to.isBlank()) return ExecResult(false, "받는 사람(to) 주소가 필요해요.")
                    set { it.copy(status = "Gmail 발송 중") }
                    val out = runCatching { GmailApi.send(app.http, token, to, subject, body) }
                        .getOrElse { e -> return ExecResult(false, "Gmail 발송 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "canva_open_edit" -> {
                    if (!app.plugins.isEnabled("canva")) return ExecResult(false, "Canva 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val def = PluginRegistry.byId("canva") ?: return ExecResult(false, "Canva 연결 정보를 찾지 못했어요.")
                    set { it.copy(status = "Canva 여는 중") }
                    val (ok, msg) = ServiceLauncher.open(ctx, def, strArg("url", "link"))
                    val note = if (app.secure.has(PluginRegistry.KEY_CANVA)) " (Canva Connect 토큰 연결됨)" else ""
                    ExecResult(
                        ok,
                        if (ok) "$msg$note. 지금 화면의 [번호] 요소를 읽고 캔바 디자인·텍스트를 접근성 조작(click·type·scroll)으로 직접 편집하세요. 편집이 끝나면 done 으로 결과를 알려 주세요." else "Canva 를 열지 못했어요: $msg",
                        uiAction = ok,
                    )
                }
                "docs_open_edit" -> {
                    if (!app.plugins.isEnabled("google_docs")) return ExecResult(false, "Google Docs 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    val def = PluginRegistry.byId("google_docs") ?: return ExecResult(false, "Google Docs 연결 정보를 찾지 못했어요.")
                    val docId = strArg("doc_id", "document_id", "id")
                    val url = strArg("url", "link").ifBlank { if (docId.isNotBlank()) "https://docs.google.com/document/d/$docId/edit" else "" }
                    set { it.copy(status = "구글 독스 여는 중") }
                    val (ok, msg) = ServiceLauncher.open(ctx, def, url)
                    ExecResult(
                        ok,
                        if (ok) "$msg. 지금 화면의 [번호] 요소를 읽고 문서 내용을 접근성 조작(click·type·scroll)으로 직접 편집하세요. 편집이 끝나면 done 으로 결과를 알려 주세요." else "구글 독스를 열지 못했어요: $msg",
                        uiAction = ok,
                    )
                }
                "open_service" -> {
                    val query = strArg("service", "plugin_id", "id", "name", "app")
                    val def = ServiceLauncher.resolve(query) ?: return ExecResult(false, "'$query' 에 해당하는 외부 서비스를 찾지 못했어요. 플러그인 화면의 서비스 이름으로 다시 불러 주세요.")
                    if (!app.plugins.isEnabled(def.id)) return ExecResult(false, "${def.name} 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    set { it.copy(status = "${def.name} 여는 중") }
                    val (ok, msg) = ServiceLauncher.open(ctx, def, strArg("url", "link"))
                    val how = if (def.connection == PluginConnection.API_TOKEN && !app.secure.has(def.keyName.orEmpty())) " (토큰이 없으면 플러그인 화면에서 연결해 주세요)" else ""
                    ExecResult(
                        ok,
                        if (ok) "$msg$how. 지금 화면의 [번호] 요소를 읽고 접근성 조작(click·type·scroll)으로 요청한 작업을 직접 편집·실행하세요. 끝나면 done 으로 결과를 알려 주세요." else "${def.name} 을 열지 못했어요: $msg",
                        uiAction = ok,
                    )
                }

                "generate_image" -> {
                    // 1.0.26 — 통합 이미지 라우팅: 자동(나노바나나 → Cloudflare FLUX → Pollinations) · 키 없음/429 자동 폴백
                    // 1.0.33 — ImageRouter.generate 안에서 한글·고유명사 프롬프트를 시각적 외형 묘사 영어로 확장해 모든 이미지 엔진에 전달
                    val prompt = strArg("prompt", "text", "description")
                    if (prompt.isBlank()) return ExecResult(false, "이미지 프롬프트가 비어 있어요.")
                    val ratio = strArg("ratio", "aspect_ratio", "aspect").ifBlank { "1:1" }
                    val model = strArg("model").ifBlank { app.settings.imageModel }
                    val engine = strArg("engine").ifBlank { app.settings.imageEngine }
                    set { it.copy(status = "이미지 생성 중… (${ImageRouting.engineLabel(engine)})") }
                    val res = app.imageRouter.generate(prompt, ratio, model, engine = engine)
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val bytes = android.util.Base64.decode(res.imageB64, android.util.Base64.DEFAULT)
                    val ext = if (res.mime.contains("jpeg") || res.mime.contains("jpg")) "jpg" else "png"
                    val out = DeviceTools.saveBytesToOutbox(app, "${ImageRouting.filePrefix(res.engine)}_$ts.$ext", bytes, res.mime)
                    val att = out.attachment
                    if (!out.ok || att == null) ExecResult(false, "이미지를 저장하지 못했어요: ${out.message}")
                    else {
                        val used = if (res.engine == ImageRouting.NANO) res.modelUsed.ifBlank { "나노바나나" } else res.modelUsed
                        val note = if (res.note.isNotBlank()) " ${res.note}" else ""
                        ExecResult(
                            true,
                            "${res.engineLabel}로 이미지를 만들었어요 ($used).$note 채팅 다운로드 카드로 전달했다 — 사용자는 [다운로드]로 Download/NOX 에 저장하거나 [열기]로 바로 볼 수 있다: ${att.name}",
                            file = att,
                        )
                    }
                }
                "make_video" -> {
                    if (!app.plugins.isEnabled("agnes_media")) return ExecResult(false, "Agnes 동영상 플러그인이 꺼져 있어요. 플러그인 화면에서 켜 주세요.")
                    if (!app.videoRouter.hasAgnes() && !app.videoRouter.hasZhipu()) {
                        return ExecResult(false, "동영상 API 키가 연결되지 않았어요. 설정 → API 키의 Agnes 칸 또는 Zhipu CogVideoX-Flash(무료 폴백) 칸에서 연결해 주세요.")
                    }
                    val prompt = strArg("prompt", "text", "description")
                    if (prompt.isBlank()) return ExecResult(false, "동영상 프롬프트가 비어 있어요.")
                    val sec = (intArg("seconds") ?: 5).coerceIn(AgnesApi.SECONDS_MIN, AgnesApi.SECONDS_MAX)
                    val aspect = strArg("aspect_ratio", "aspect").ifBlank { "16:9" }
                    set { it.copy(status = "동영상 생성 준비 중…") }
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val tmp = java.io.File(app.cacheDir, "agnes_$ts.mp4")
                    // 1.0.33 — Agnes 우선 → 503 재시도 끝에도 실패·키 없음이면 무료 Zhipu CogVideoX-Flash 자동 폴백
                    // + 고유명사·한글 프롬프트는 VideoRouter 안에서 시각적 외형 묘사 영어로 확장해 전달
                    val gen = try {
                        app.videoRouter.generate(AgnesVideoRequest(prompt, sec, aspect, VideoMode.TEXT), tmp) { msg ->
                            set { it.copy(status = msg) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return ExecResult(false, e.message ?: "동영상 생성에 실패했어요.")
                    }
                    val out = DeviceTools.saveBytesToOutbox(app, "agnes_$ts.mp4", tmp.readBytes(), "video/mp4")
                    runCatching { tmp.delete() }
                    val att = out.attachment
                    if (!out.ok || att == null) ExecResult(false, "동영상을 저장하지 못했어요: ${out.message}")
                    else {
                        val note = if (gen.note.isNotBlank()) " ${gen.note}" else ""
                        ExecResult(
                            true,
                            "동영상 생성 완료 (${gen.engineLabel} · ${sec}초, $aspect).$note 채팅 다운로드 카드로 전달했다 — 사용자는 [다운로드]로 Download/NOX 에 저장하거나 [열기]로 바로 볼 수 있다: ${att.name}",
                            file = att,
                        )
                    }
                }

                // ── 1.0.24 예약 능력 (ScheduleStore + ScheduleAlarm) ──
                "create_schedule" -> {
                    val now = System.currentTimeMillis()
                    val spec = ScheduleTools.specFromArgs(args, _state.value.goal, now)
                        ?: return ExecResult(false, "몇 시에 실행할지 알 수 없어요. hour(0~23)와 minute(0~59)을 넣어 다시 불러 주세요. 예: 밤 9시 반 → hour 21, minute 30")
                    val firstAt = ScheduleTools.firstRunAt(spec.hour, spec.minute, spec.dayOffset, now)
                    val s = app.schedules.add(spec.title, spec.prompt, spec.hour, spec.minute, spec.repeat, now, firstAt)
                    ScheduleAlarm.ensureChannel(app)
                    ScheduleAlarm.schedule(app, s)
                    ExecResult(
                        true,
                        "예약 등록 완료 — ${ScheduleTools.describe(s, now)} · 내용: ${s.prompt.take(80)}. 사용자에게 예약이 등록됐다고 짧게 알려 주고 done 으로 마무리하라.",
                    )
                }
                "list_schedules" -> {
                    val now = System.currentTimeMillis()
                    val items = app.schedules.items.value
                    ExecResult(true, "예약 목록 (${items.size}개)\n" + ScheduleTools.listText(items, now))
                }
                "delete_schedule" -> {
                    val items = app.schedules.items.value
                    if (items.isEmpty()) return ExecResult(false, "취소할 예약이 없어요.")
                    val id = intArg("id")?.toLong()
                    val query = strArg("query", "title", "name", "prompt", "target")
                    val target = ScheduleTools.matchForDelete(items, id, query)
                        ?: return ExecResult(false, "일치하는 예약을 찾지 못했어요. 현재 예약: " + items.joinToString(", ") { "#${it.id} ${it.title}" })
                    ScheduleAlarm.cancel(app, target.id)
                    app.schedules.delete(target.id)
                    ExecResult(true, "예약 취소 완료 — #${target.id} \"${target.title}\" (${ScheduleMath.timeText(target)} · ${target.repeat.label}). 사용자에게 취소됐다고 알려 주고 done 으로 마무리하라.")
                }

                // ── 1.0.86 GitHub 전권 에이전트 (코드 읽기 → 수정 커밋 → Actions 빌드 → 릴리스 링크) ──
                "gh_list_repos" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    set { it.copy(status = "GitHub 저장소 목록 조회 중") }
                    val out = runCatching {
                        GitHubTools.listRepos(app.http, token, strArg("query", "q"), (intArg("limit") ?: 10).coerceIn(1, 30))
                    }.getOrElse { e -> return ExecResult(false, "GitHub 오류: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gh_tree" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    set { it.copy(status = "GitHub 파일 트리 조회 중: ${repo.take(40)}") }
                    val out = runCatching {
                        GitHubTools.tree(app.http, token, repo, strArg("branch", "ref").ifBlank { null }, (intArg("limit") ?: 200).coerceIn(20, 500))
                    }.getOrElse { e -> return ExecResult(false, "GitHub 오류: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gh_read_file" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    val path = strArg("path", "file", "filename")
                    if (!repo.contains('/') || path.isBlank()) return ExecResult(false, "repo(owner/repo)와 path 가 필요해요.")
                    set { it.copy(status = "GitHub 파일 읽는 중: ${path.take(40)}") }
                    val f = runCatching {
                        GitHubTools.readFile(app.http, token, repo, path, strArg("ref", "branch").ifBlank { null })
                    }.getOrElse { e -> return ExecResult(false, "GitHub 오류: ${e.message?.take(200)}") }
                        ?: return ExecResult(false, "파일을 찾지 못했어요: $repo/$path")
                    ExecResult(true, "파일 ${f.path} · sha=${f.sha} · ${f.size}자\n" + f.content.take(60_000))
                }
                "gh_commit_file" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    val singleContent = if (args.has("content") && !args.isNull("content")) args.optString("content") else null
                    val changes = GitHubTools.parseChanges(
                        args.optJSONArray("files"), strArg("path", "file", "filename"), singleContent, args.optBoolean("delete", false),
                    )
                    if (changes.isEmpty()) return ExecResult(false, "커밋할 파일(files:[{path,content}] 또는 path+content)이 필요해요.")
                    val branch = strArg("branch", "ref").ifBlank { null }
                    val message = strArg("message", "commit_message").ifBlank { "NOX: update ${changes.joinToString(", ") { it.path }.take(80)}" }
                    set { it.copy(status = "GitHub 커밋·푸시 중: ${changes.size}개 파일") }
                    val res = runCatching {
                        GitHubTools.commitFiles(app.http, token, repo, branch, message, changes)
                    }.getOrElse { e -> return ExecResult(false, "GitHub 커밋 실패: ${e.message?.take(240)}") }
                    ExecResult(true, "GitHub 커밋·푸시 완료: ${repo} @ ${branch ?: "기본 브랜치"} · 커밋 ${res.sha.take(7)} · ${res.files}개 파일 · ${res.url}")
                }
                "gh_list_runs" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    set { it.copy(status = "GitHub Actions 실행 목록 조회 중") }
                    val out = runCatching {
                        GitHubTools.listRuns(app.http, token, repo, strArg("workflow", "file").ifBlank { null }, (intArg("limit") ?: 5).coerceIn(1, 20))
                    }.getOrElse { e -> return ExecResult(false, "GitHub 오류: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gh_run_status" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    val runId = args.opt("run_id")?.toString()?.trim()?.toLongOrNull() ?: args.opt("id")?.toString()?.trim()?.toLongOrNull()
                    val wait = args.optBoolean("wait", false) || args.optString("wait") == "true"
                    val timeoutMs = (intArg("timeout_sec") ?: 180).coerceIn(0, 540) * 1000L
                    set { it.copy(status = "GitHub Actions 빌드 상태 확인 중") }
                    val out = runCatching {
                        GitHubTools.runStatus(app.http, token, repo, runId, wait, timeoutMs) { tick -> set { it.copy(status = tick.take(80)) } }
                    }.getOrElse { e -> return ExecResult(false, "GitHub 오류: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gh_dispatch_workflow" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    val workflow = strArg("workflow", "file").ifBlank { GitHubTools.DEFAULT_WORKFLOW }
                    val ref = strArg("ref", "branch").ifBlank { "main" }
                    val inputs = args.optJSONObject("inputs")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
                    set { it.copy(status = "GitHub Actions 빌드 트리거: ${workflow.take(30)}") }
                    val out = runCatching {
                        GitHubTools.dispatchWorkflow(app.http, token, repo, workflow, ref, inputs)
                    }.getOrElse { e -> return ExecResult(false, "GitHub 워크플로 실패: ${e.message?.take(240)}") }
                    ExecResult(true, out)
                }
                "gh_create_issue" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    val title = strArg("title", "name")
                    if (!repo.contains('/') || title.isBlank()) return ExecResult(false, "repo 와 이슈 title 이 필요해요.")
                    val labels = args.optJSONArray("labels")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                        ?: strArg("labels").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    set { it.copy(status = "GitHub 이슈 작성 중") }
                    val out = runCatching {
                        GitHubTools.createIssue(app.http, token, repo, title, args.optString("body").ifBlank { args.optString("content") }, labels)
                    }.getOrElse { e -> return ExecResult(false, "GitHub 이슈 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }
                "gh_create_pr" -> {
                    val token = githubToken()
                    if (token.isBlank()) return ExecResult(false, GitHubPolicy.NO_TOKEN_MESSAGE)
                    val repo = strArg("repo").ifBlank { GitHubEditApi.repoOf(_state.value.goal).orEmpty() }
                    if (!repo.contains('/')) return ExecResult(false, "어느 저장소인지 repo(owner/repo)를 알려 주세요.")
                    set { it.copy(status = "GitHub PR 생성 중") }
                    val out = runCatching {
                        GitHubTools.createPr(
                            app.http, token, repo, strArg("title", "name"), strArg("head", "from", "source"),
                            strArg("base", "into").ifBlank { "main" }, args.optString("body").ifBlank { args.optString("content") }, args.optBoolean("draft", false),
                        )
                    }.getOrElse { e -> return ExecResult(false, "GitHub PR 실패: ${e.message?.take(200)}") }
                    ExecResult(true, out)
                }

                // ── 1.0.86 풀 스텝 백그라운드 웹 자동화 (숨은 WebView · DOM 인터랙티브 맵 · 오프스크린 스크린샷) ──
                "web_task" -> {
                    val g = strArg("goal", "task", "instruction").ifBlank { _state.value.goal }
                    val start = strArg("start_url", "url")
                    val maxSteps = (intArg("max_steps") ?: WebDomMap.MAX_STEPS).coerceIn(1, WebDomMap.MAX_STEPS)
                    set { it.copy(status = "백그라운드 웹 작업 시작", stageMood = Mood.WORKING) }
                    val out = runWebTaskAgent(g, start, maxSteps)
                    val safe = app.vault.scrub(out)
                    val ok = !safe.startsWith("실패:")
                    ExecResult(ok, "백그라운드 웹 완주 결과 (화면에 띄우지 않음):\n" + clipNote(safe, 7000))
                }
                "web_open" -> {
                    val url = strArg("url", "link", "address")
                    if (url.isBlank()) return ExecResult(false, "web_open 에는 url 이 필요해요.")
                    set { it.copy(status = "백그라운드 웹 여는 중: ${url.take(50)}") }
                    val ok = runCatching { app.backgroundWeb.open(url) }.getOrDefault(false)
                    ExecResult(ok, if (ok) "백그라운드 웹 열기 완료(화면에 띄우지 않음): $url\n다음에 web_map 으로 [번호] 요소를 확인하거나 web_click/web_type 을 이어서 실행하세요." else "실패: 페이지를 불러오지 못했어요 ($url)")
                }
                "web_map" -> {
                    val nodes = runCatching { app.backgroundWeb.domMap() }.getOrDefault(emptyList())
                    val u = runCatching { app.backgroundWeb.currentUrl() }.getOrDefault("")
                    val t = runCatching { app.backgroundWeb.currentTitle() }.getOrDefault("")
                    if (nodes.isEmpty() && u.isBlank()) return ExecResult(false, "열린 백그라운드 웹 페이지가 없어요. 먼저 web_open{url} 로 여세요.")
                    ExecResult(true, "URL: $u\n제목: $t\n\n[DOM 인터랙티브 맵]\n" + WebDomMap.render(nodes))
                }
                "web_click" -> {
                    val r = runCatching { app.backgroundWeb.clickTarget(intArg("id", "index"), strArg("selector", "css"), strArg("text", "label", "target")) }
                        .getOrElse { e -> return ExecResult(false, "백그라운드 웹 실패: ${e.message?.take(160)}") }
                    ExecResult(r != "NOT_FOUND", if (r == "NOT_FOUND") "NOT_FOUND: 해당 요소를 백그라운드 웹에서 찾지 못함 — web_map 의 번호를 다시 확인하세요." else r)
                }
                "web_type" -> {
                    val r = runCatching {
                        app.backgroundWeb.typeTarget(intArg("id", "index"), strArg("selector", "css"), strArg("text", "value"), args.optBoolean("submit", false))
                    }.getOrElse { e -> return ExecResult(false, "백그라운드 웹 실패: ${e.message?.take(160)}") }
                    ExecResult(r != "NOT_FOUND", if (r == "NOT_FOUND") "NOT_FOUND: 해당 입력창을 찾지 못함 — web_map 의 번호를 다시 확인하세요." else r)
                }
                "web_scroll" -> {
                    val r = runCatching { app.backgroundWeb.scrollDir(strArg("dir", "direction").ifBlank { "down" }) }.getOrDefault("ERROR")
                    ExecResult(!r.startsWith("ERROR"), r)
                }
                "web_eval" -> {
                    val js = strArg("js", "script", "code", "expr")
                    if (js.isBlank()) return ExecResult(false, "web_eval 에는 js 가 필요해요.")
                    val r = runCatching { app.backgroundWeb.evalPublic(js) }.getOrElse { e -> return ExecResult(false, "백그라운드 웹 JS 실패: ${e.message?.take(160)}") }
                    ExecResult(true, clipNote(r, 3000))
                }
                "web_screenshot" -> {
                    val b64 = runCatching { app.backgroundWeb.screenshotJpegB64() }.getOrNull()
                    if (b64 == null) return ExecResult(false, "실패: 백그라운드 웹 스크린샷을 만들지 못했어요. 먼저 web_open{url} 로 여세요.")
                    ExecResult(true, "오프스크린 스크린샷 캡처 완료 (${b64.length}자 JPEG). web_task 안에서는 Vision 모델에 이미지로 전달됩니다.")
                }
                "web_find" -> {
                    val q = strArg("text", "query", "q")
                    val r = runCatching { app.backgroundWeb.findTextNodes(q) }.getOrDefault("FOUND_NONE")
                    ExecResult(r != "FOUND_NONE", if (r == "FOUND_NONE") "'$q' 글자가 있는 요소를 찾지 못했어요." else r)
                }
                "web_read" -> {
                    val r = runCatching { app.backgroundWeb.readText((intArg("max_chars", "maxChars") ?: 4000).coerceIn(400, 12_000)) }.getOrElse { e -> return ExecResult(false, "백그라운드 웹 실패: ${e.message?.take(160)}") }
                    ExecResult(r.isNotBlank(), app.vault.scrub(r).ifBlank { "페이지 내용이 비어 있어요. 먼저 web_open{url} 로 여세요." })
                }

                // ── 1.0.37 숨겨진 백그라운드 웹 자동화 (화면 방해 없음) ──
                "background_web" -> {
                    val url = strArg("url", "link", "address")
                    val req0 = BackgroundWebEngine.parseRequest(url, args.optJSONArray("steps"))
                    if (req0.url.isBlank()) return ExecResult(false, "background_web 에는 열 주소(url)가 필요해요.")
                    val entries = app.vault.entries()
                    // 단계 안의 금고 자리표시자는 앱 내부에서만 복호화하고, 없으면 먼저 저장하라고 알려 준다
                    val missing = req0.steps.flatMap { VaultStore.missingSites(it.text, entries) }.distinct()
                    if (missing.isNotEmpty()) {
                        return ExecResult(false, "금고에 '${missing.joinToString(", ")}' 로그인 정보가 없어요. 설정 → 암호화 금고에서 먼저 저장해 주세요.")
                    }
                    val resolvedSteps = req0.steps.map { s ->
                        if (VaultStore.hasPlaceholder(s.text)) s.copy(text = VaultStore.resolveText(s.text, entries)) else s
                    }
                    val req = req0.copy(
                        steps = resolvedSteps,
                        maxChars = (intArg("max_chars", "maxChars") ?: 5000).coerceIn(500, 12_000),
                    )
                    set { it.copy(status = "백그라운드 웹: ${req.url.take(60)}") }
                    val report = runCatching { app.backgroundWeb.run(req) }.getOrElse { e ->
                        return ExecResult(false, "백그라운드 웹 실패: ${e.message?.take(200)}")
                    }
                    // 도구 로그에는 금고 비밀번호를 절대 남기지 않는다
                    val safe = app.vault.scrub(report)
                    val ok = !safe.startsWith("실패:")
                    ExecResult(ok, "백그라운드 웹 결과 (화면에 띄우지 않음):\n" + clipNote(safe, 6000))
                }

                // ── 1.0.37 알림 감시 브리핑 ──
                "read_notifications" -> {
                    if (!NoxNotificationListener.isPermissionEnabled(app)) {
                        return ExecResult(false, "알림 접근 권한이 꺼져 있어요. 설정 → 알림 감시에서 켜 주세요.")
                    }
                    val io = args.opt("important_only")
                    val importantOnly = when (io) {
                        is Boolean -> io
                        is String -> io.equals("true", true) || io.equals("1")
                        else -> true
                    }
                    val limit = (intArg("limit") ?: 12).coerceIn(1, 30)
                    val digest = NoxNotificationListener.digest(importantOnly, limit)
                    // 1.0.46 — "놓친 알림 있어?" 질문에는 15분 넘게 안 지운 놓친 중요 알림을 먼저 짚어 준다
                    val missed = NoxNotificationListener.missedDigest(limit.coerceAtMost(5))
                    ExecResult(true, "최근 알림 (${if (importantOnly) "중요" else "전체"}):\n$digest\n\n놓친 알림:\n$missed")
                }

                // ── 화면 조작 ──
                "click", "long_click" -> {
                    needSvc()?.let { return it }
                    // 1.0.54 — 번호(id) 뿐 아니라 글자 라벨(text·label·hint)로도 현재 화면에서 찾아 누른다
                    val label = strArg("text", "label", "hint", "target")
                    val rawId = strArg("id", "index")
                    val idArg = intArg("id", "index")
                    // 1.0.127 — id 가 숫자면 번호 일치, 비숫자 문자열("key1" · "id:key1")이면 viewId 로 자동 매칭
                    val idEl = elementAtByIdOrViewId(snap, rawId)
                    // 1.0.126 — OCR 번호(ocrPoints)는 접근성 노드가 없어도 저장된 정확한 픽셀 좌표를 즉시 탭한다
                    val ocrPt = if (idEl == null && idArg != null) snap?.ocrPoints?.get(idArg) else null
                    if (ocrPt != null) {
                        val elLong = a.name == "long_click"
                        svc!!.showTapIndicator(ocrPt.x.toFloat(), ocrPt.y.toFloat(), ocrPt.text.ifBlank { "OCR" }.take(15), if (a.name == "click") "click" else "long_click", null)
                        val tapT0 = SystemClock.uptimeMillis()
                        val ok = if (elLong) svc.longPress(ocrPt.x.toFloat(), ocrPt.y.toFloat()) else svc.tap(ocrPt.x.toFloat(), ocrPt.y.toFloat())
                        val tapMs = (SystemClock.uptimeMillis() - tapT0).coerceAtLeast(0L)
                        ExecResult(ok, if (ok) "[$idArg] OCR \"${ocrPt.text.take(40)}\" ${if (a.name == "click") "누름" else "길게 누름"}" else "누르기 실패", uiAction = true, tapMs = tapMs)
                    } else {
                    val foundEl = if (idEl == null && label.isNotBlank()) ScreenActions.awaitLabel(svc!!, label, snap, PLAN_LABEL_WAIT_MS) else null
                    val el = idEl ?: foundEl?.second
                        ?: return ExecResult(
                            false,
                            if (label.isNotBlank()) "'$label' 요소를 현재 화면에서 찾지 못함. 현재 화면 목록의 번호나 글자를 다시 확인하라."
                            else if ((snap?.maxElementIndex() ?: 0) <= 0 && (snap?.elements?.isEmpty() ?: true))
                                // 1.0.126 — 읽힌 요소가 하나도 없는 화면은 범위 안내 대신 정직하게 알린다
                                "현재 화면에 읽힌 요소가 없음 — 다음 스텝은 현재 화면 스크린샷을 함께 보고, 이미지에서 실제 버튼(+, ⋮, 아이콘)의 위치를 찾아 tap{\"x\",\"y\"}(0~1000 비율)로 누르라."
                            else if (ViewIdMatcher.isViewIdQuery(rawId))
                                // 1.0.127 — 숫자가 아닌 viewId 문자열 id("key1" 등)를 화면에서 못 찾은 경우: 정확한 안내
                                ViewIdMatcher.notFoundMessage(rawId)
                            else if (LoopGuard.isInvalidId(intArg("id", "index"), snap?.maxElementIndex() ?: 0))
                                // 1.0.85 — 없는 번호(예: 1000)를 찍은 경우: 다음 스텝에 Vision 스크린샷을 첨부하고 좌표 탭을 안내
                                "번호 ${args.opt("id")} 은(는) 현재 화면 범위를 벗어남 — 현재 화면 요소 번호는 [1]~[${snap?.maxElementIndex() ?: 0}]. 다음 스텝은 현재 화면 스크린샷을 함께 보니, 이미지에서 실제 버튼(+, ⋮, 아이콘)의 위치를 찾아 tap{\"x\",\"y\"}(0~1000 비율)로 누르라."
                            else "번호 ${args.opt("id")} 요소가 현재 화면에 없음. 현재 화면 목록의 번호를 다시 확인하라.",
                            targetMissing = label.isNotBlank() || ViewIdMatcher.isViewIdQuery(rawId),
                        )
                    gate(el.text)?.let { return it }
                    // 1.0.119 [B-2] — 비전 없이도 정확히 누르도록: 글자 노드가 clickable 이 아니면 클릭 가능한 부모의 bounds 중심으로 보정한다
                    val elLong = a.name == "long_click"
                    val hitBounds = ScreenActions.effectiveClickBounds(el.node, el.bounds, long = elLong)
                    val ancestor = ScreenActions.tapAncestor(el.node, long = elLong)
                    // 1.0.62 — Freefall 스타일 클릭 통과 오버레이: 누르는 위치를 유리 렌즈로 잠깐 표시
                    svc!!.showTapIndicator(
                        hitBounds.exactCenterX(), hitBounds.exactCenterY(),
                        el.text.ifBlank { el.role }.take(15),
                        if (a.name == "click") "click" else "long_click",
                        hitBounds,
                    )
                    // 1.0.125 — 클릭 자체(dispatchGesture 완료까지) 걸린 시간을 따로 잰다
                    val tapT0 = SystemClock.uptimeMillis()
                    val ok = if (a.name == "click") {
                        if (hitBounds != el.bounds && runCatching { svc.tap(hitBounds.exactCenterX(), hitBounds.exactCenterY()) }.getOrDefault(false)) true
                        else clickNode(svc!!, el)
                    } else {
                        // 1.0.119 — long_click 은 isLongClickable 부모를 먼저 탐색해 ACTION_LONG_CLICK · 중심 롱프레스
                        (ancestor?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK) == true) ||
                            el.node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK) ||
                            svc!!.longPress(hitBounds.exactCenterX(), hitBounds.exactCenterY())
                    }
                    val tapMs = (SystemClock.uptimeMillis() - tapT0).coerceAtLeast(0L)
                    ExecResult(ok, if (ok) "[${el.index}] ${el.role} \"${el.text.take(40)}\" ${if (a.name == "click") "누름" else "길게 누름"}" else "누르기 실패", uiAction = true, tapMs = tapMs)
                    }
                }
                "tap" -> {
                    needSvc()?.let { return it }
                    val (w, h) = svc!!.screenSize()
                    val rawX = intArg("x") ?: 500
                    val rawY = intArg("y") ?: 500
                    // 1.0.96 — 비전 탭 좌표 자석 스냅: 1000 초과 픽셀 좌표는 비율로 역산하고, 반경 44px 안의 버튼·입력칸이면 중심으로 당긴다
                    val boxes = snap?.elements.orEmpty()
                        .filter { it.clickable || it.editable }
                        .map { TapCoordinateResolver.Box(it.index, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom, it.clickable, it.editable, it.text) } +
                        snap?.ocrPoints.orEmpty().map { (num, pt) ->
                            // 1.0.126 — OCR 글자 좌표도 자석 스냅 대상 (희소 화면에서 글자 위 탭이 정확히 잡힌다)
                            TapCoordinateResolver.Box(num, pt.x - 24, pt.y - 24, pt.x + 24, pt.y + 24, clickable = true, editable = false, label = pt.text)
                        }
                    val resolved = TapCoordinateResolver.resolve(rawX, rawY, w, h, boxes)
                    val px = resolved.px
                    val py = resolved.py
                    val snappedEl = snap?.elements?.firstOrNull { it.index == resolved.snappedIndex }
                    val under = snappedEl ?: snap?.elements
                        ?.filter { it.bounds.contains(px.toInt(), py.toInt()) }
                        ?.minByOrNull { it.bounds.width() * it.bounds.height() }
                    gate(under?.text.orEmpty())?.let { return it }
                    // 1.0.96 — tap 에도 클릭 통과 오버레이 표시. FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE 이라 터치를 가로채지 않는다 (반드시 tap 전에 띄운다)
                    svc.showTapIndicator(
                        px, py,
                        (under?.text.orEmpty().ifBlank { snappedEl?.role.orEmpty() }).ifBlank { "탭" }.take(15),
                        "tap",
                        under?.bounds,
                    )
                    // 1.0.125 — 탭 자체(dispatchGesture 완료까지) 걸린 시간
                    val tapT0 = SystemClock.uptimeMillis()
                    val ok = svc.tap(px, py)
                    val tapMs = (SystemClock.uptimeMillis() - tapT0).coerceAtLeast(0L)
                    val note = if (resolved.snapped) " → '${under?.text.orEmpty().ifBlank { under?.role.orEmpty() }}' 요소 중심으로 보정" else ""
                    ExecResult(ok, if (ok) "(${resolved.nx},${resolved.ny}) 누름$note" else "누르기 실패", uiAction = true, tapMs = tapMs)
                }
                "type" -> {
                    needSvc()?.let { return it }
                    val rawText = args.optString("text")
                    val entries = app.vault.entries()
                    val hasVault = VaultStore.hasPlaceholder(rawText)
                    // 1.0.37 — AI 가 금고 비밀번호를 평문으로 직접 쓰려 하면 차단 (자리표시자만 허용)
                    if (!hasVault && VaultStore.containsPlainSecret(rawText, entries)) {
                        return ExecResult(false, "금고 비밀번호를 평문으로 다룰 수 없어요. type 의 text 에 {{VAULT:사이트:PASSWORD}} 자리표시자로 넣어 주세요.")
                    }
                    val missing = if (hasVault) VaultStore.missingSites(rawText, entries) else emptyList()
                    if (missing.isNotEmpty()) {
                        return ExecResult(false, "금고에 '${missing.joinToString(", ")}' 로그인 정보가 없어요. 설정 → 암호화 금고에서 먼저 저장해 주세요.")
                    }
                    // 앱 내부에서만 복호화해 실제 입력란에 넣는다 (프롬프트·로그에는 자리표시자/•••• 만 남음)
                    val effectiveText = if (hasVault) VaultStore.resolveText(rawText, entries) else rawText
                    // 1.0.54 — id 또는 대상 라벨(label·hint·target)로 입력창을 찾고, 둘 다 없으면 화면의 편집 가능한 입력창을 쓴다
                    val label = strArg("label", "hint", "target", "field")
                    val rawId = strArg("id", "index")
                    // 1.0.127 — id 가 숫자면 번호 일치, 비숫자 문자열("key1" · "id:key1")이면 viewId 로 자동 매칭
                    val idEl = elementAtByIdOrViewId(snap, rawId)
                    val labelEl = if (idEl == null && label.isNotBlank()) ScreenActions.awaitLabel(svc!!, label, snap, PLAN_LABEL_WAIT_MS)?.second else null
                    if (idEl == null && labelEl == null && label.isBlank() && ViewIdMatcher.isViewIdQuery(rawId)) {
                        return ExecResult(false, ViewIdMatcher.notFoundMessage(rawId), targetMissing = true)
                    }
                    val el = idEl ?: labelEl
                        ?: (if (label.isBlank()) snap?.elements?.firstOrNull { it.editable } else null)
                    if (el == null && label.isNotBlank()) {
                        return ExecResult(false, "입력창 '$label'을(를) 현재 화면에서 찾지 못함. 현재 화면을 확인하라.", targetMissing = true)
                    }
                    val (ok, msg0) = svc!!.smartType(
                        el, effectiveText, args.optBoolean("append"), args.optBoolean("submit"), vaultSecret = hasVault,
                        // 1.0.85 — 긴 글·문서는 paste:true 또는 40자 이상·줄바꿈이면 클립보드 붙여넣기(ACTION_PASTE) 우선
                        pasteFirst = args.optBoolean("paste", args.optBoolean("paste_mode", false)),
                    )
                    val msg = if (hasVault) app.vault.scrub(msg0) + " (금고 자리표시자 " + VaultStore.maskText(rawText).take(80) + " → ••••)" else msg0
                    ExecResult(ok, msg, uiAction = true)
                }
                // 1.0.85 — 문서·긴 글 입력: 클립보드에 넣고 ACTION_PASTE 로 한 번에 붙여넣기 (구글 독스·노션·메모·메일)
                "paste_text", "set_text" -> {
                    needSvc()?.let { return it }
                    val rawText = args.optString("text", args.optString("content", ""))
                    if (rawText.isEmpty()) return ExecResult(false, "paste_text 에는 붙여넣을 text 가 필요해요.")
                    val entries = app.vault.entries()
                    val hasVault = VaultStore.hasPlaceholder(rawText)
                    val missing = if (hasVault) VaultStore.missingSites(rawText, entries) else emptyList()
                    if (missing.isNotEmpty()) {
                        return ExecResult(false, "금고에 '${missing.joinToString(", ")}' 로그인 정보가 없어요. 설정 → 암호화 금고에서 먼저 저장해 주세요.")
                    }
                    val effectiveText = if (hasVault) VaultStore.resolveText(rawText, entries) else rawText
                    val label = strArg("label", "hint", "target", "field")
                    val rawId = strArg("id", "index")
                    // 1.0.127 — 비숫자 viewId 문자열 id 도 자동 매칭
                    val idEl = elementAtByIdOrViewId(snap, rawId)
                    val labelEl = if (idEl == null && label.isNotBlank()) ScreenActions.awaitLabel(svc!!, label, snap, PLAN_LABEL_WAIT_MS)?.second else null
                    if (idEl == null && labelEl == null && label.isBlank() && ViewIdMatcher.isViewIdQuery(rawId)) {
                        return ExecResult(false, ViewIdMatcher.notFoundMessage(rawId), targetMissing = true)
                    }
                    val el = idEl ?: labelEl ?: (if (label.isBlank()) snap?.elements?.firstOrNull { it.editable } else null)
                    if (el == null && label.isNotBlank()) {
                        return ExecResult(false, "붙여넣을 입력칸 '$label'을(를) 현재 화면에서 찾지 못함. 먼저 본문 입력칸을 눌러 포커스를 잡아라.", targetMissing = true)
                    }
                    val (ok, msg0) = svc!!.smartType(el, effectiveText, args.optBoolean("append"), args.optBoolean("submit"), vaultSecret = hasVault, pasteFirst = true)
                    val msg = if (hasVault) app.vault.scrub(msg0) else msg0
                    ExecResult(ok, msg, uiAction = true)
                }
                "scroll" -> {
                    needSvc()?.let { return it }
                    val dir = strArg("direction", "dir").ifBlank { "down" }.lowercase()
                    // 1.0.127 — scroll 도 비숫자 viewId id 자동 매칭
                    val el = elementAtByIdOrViewId(snap, strArg("id", "index"))
                    // 1.0.62 — 스크롤 위치도 클릭 통과 오버레이로 잠깐 표시
                    val scrollBounds = el?.bounds ?: snap?.elements?.filter { it.scrollable }?.maxByOrNull { it.bounds.width() * it.bounds.height() }?.bounds
                    val (sw, sh) = svc!!.screenSize()
                    val arrow = when (dir) { "up" -> "↑"; "left" -> "←"; "right" -> "→"; else -> "↓" }
                    svc.showTapIndicator(scrollBounds?.exactCenterX() ?: (sw / 2f), scrollBounds?.exactCenterY() ?: (sh / 2f), "스크롤 $arrow", "scroll", scrollBounds)
                    val ok = scroll(svc!!, el, snap, dir)
                    ExecResult(ok, if (ok) "$dir 방향으로 스크롤" else "스크롤 실패", uiAction = true)
                }
                "swipe" -> {
                    needSvc()?.let { return it }
                    val (w, h) = svc!!.screenSize()
                    fun px(k: String, d: Int, size: Int) = (intArg(k) ?: d).coerceIn(0, 1000) * size / 1000f
                    val ok = svc.swipe(px("x1", 500, w), px("y1", 750, h), px("x2", 500, w), px("y2", 250, h), (intArg("ms") ?: 400).toLong())
                    ExecResult(ok, if (ok) "스와이프함" else "스와이프 실패", uiAction = true)
                }
                "back", "home", "recents", "notifications" -> {
                    needSvc()?.let { return it }
                    val g = when (a.name) {
                        "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                        "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                        "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
                        else -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                    }
                    val ok = svc!!.performGlobalAction(g)
                    ExecResult(ok, if (ok) "${a.name} 실행" else "${a.name} 실패", uiAction = true)
                }
                // 1.0.54 — 계획의 key{"key":"enter|back|home|recents|notifications"} 명령
                "key" -> {
                    needSvc()?.let { return it }
                    val k = strArg("key", "name", "value").lowercase()
                    val g = when (k) {
                        "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                        "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                        "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
                        "notifications" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                        else -> null
                    }
                    if (g != null) {
                        val ok = svc!!.performGlobalAction(g)
                        ExecResult(ok, if (ok) "$k 실행" else "$k 실패", uiAction = true)
                    } else if (k in setOf("enter", "search", "go", "submit", "")) {
                        val ok = svc!!.pressEnter()
                        ExecResult(ok, if (ok) "엔터(제출) 누름" else "엔터 실패 — 포커스된 입력창이 없거나 제출 버튼을 찾지 못함", uiAction = true)
                    } else {
                        ExecResult(false, "알 수 없는 key: $k")
                    }
                }
                "wait" -> {
                    val ms = (intArg("ms") ?: 1500).coerceIn(200, 10_000)
                    delay(ms.toLong())
                    ExecResult(true, "${ms}ms 기다림", uiAction = true)
                }

                // ── 종료 ──
                "done" -> ExecResult(true, "완료", terminal = true, answer = strArg("answer", "result", "text", "message"))
                "fail" -> ExecResult(false, "실패", terminal = true, answer = "작업을 끝내지 못했습니다: " + strArg("reason", "message"))
                else -> ExecResult(false, "알 수 없는 행동: ${a.name}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            ExecResult(false, "도구 실행 중 AI 호출 실패: ${e.message}")
        } catch (e: Exception) {
            ExecResult(false, "실행 오류: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
        }
    }

    private suspend fun clickNode(svc: NexusAccessibilityService, el: UiElement): Boolean {
        // 1.0.85 — 실제 손가락 터치(svc.tap)를 먼저 실행한다.
        //          VITA·커스텀 뷰·웹뷰·게임은 ACTION_CLICK 이 아무 동작 없이 true 만 돌려주는 껍데기 성공이 많다.
        val cx = el.bounds.exactCenterX()
        val cy = el.bounds.exactCenterY()
        val hasBounds = el.bounds.width() > 1 && el.bounds.height() > 1 && cx >= 0f && cy >= 0f
        // 1.0.96 — 중심 좌표를 먼저 터치하고, 그 터치가 실패(제스처 취소·좌표 무효)하면 ACTION_CLICK 폴백.
        //          터치가 전달됐는데도 UI 가 반응하지 않으면 호출부의 tapRecoveryAfterNoChange 가 ACTION_CLICK ↔ 중심 탭을 교차 시도한다.
        if (hasBounds && runCatching { svc.tap(cx, cy) }.getOrDefault(false)) return true
        // 좌표 터치가 실패하거나 좌표가 유효하지 않을 때만 접근성 ACTION_CLICK 으로 폴백한다
        return actionClick(el)
    }

    /** 1.0.96 — 요소(또는 가까운 clickable 부모)에 접근성 ACTION_CLICK 을 보낸다. tapRecovery 교차 시도에서도 쓴다 */
    private fun actionClick(el: UiElement): Boolean {
        var n: android.view.accessibility.AccessibilityNodeInfo? = el.node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable && n.isEnabled) {
                if (n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            n = n.parent
            depth++
        }
        return false
    }

    private suspend fun scroll(svc: NexusAccessibilityService, el: UiElement?, snap: ScreenSnapshot?, dir: String): Boolean {
        val target = el?.takeIf { it.scrollable } ?: snap?.elements?.filter { it.scrollable }?.maxByOrNull { it.bounds.width() * it.bounds.height() }
        if (target != null) {
            val specific = when (dir) {
                "up" -> android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
                "left" -> android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
                "right" -> android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
                else -> android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            }
            if (target.node.performAction(specific.id)) return true
            val generic = if (dir == "up" || dir == "left") android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (target.node.performAction(generic)) return true
        }
        // 스크롤 동작이 없으면 손가락으로 밀기
        val (w, h) = svc.screenSize()
        val b = target?.bounds
        val cx = b?.exactCenterX() ?: (w / 2f)
        val cy = b?.exactCenterY() ?: (h / 2f)
        val dy = (b?.height() ?: h) * 0.35f
        val dx = (b?.width() ?: w) * 0.35f
        return when (dir) {
            "up" -> svc.swipe(cx, cy - dy, cx, cy + dy)
            "left" -> svc.swipe(cx - dx, cy, cx + dx, cy)
            "right" -> svc.swipe(cx + dx, cy, cx - dx, cy)
            else -> svc.swipe(cx, cy + dy, cx, cy - dy)
        }
    }

    /**
     * 1.0.123 — 정확도 모드(uiControlBalance >= 0.55)의 verifyClick: 실행 직전 새 스냅샷으로 클릭·탭·입력 대상을 재확인한다.
     *  - 번호(id)·글자(label) 타겟(click·long_click): 새 화면에 그 번호·글자가 그대로 있는지 (@UiControlPolicy.clickTargetStillValid)
     *  - 입력(type·paste_text·set_text): 새 화면에 입력창이 있는지 (번호가 editable 이거나 라벨이 맞음)
     *  - 비전 좌표 탭(tap): 지금 화면의 누를 수 있는 요소 위인지 (@UiControlPolicy.tapTargetStillValid — 트리가 비면 보류)
     * 반환: null 이면 통과, 아니면 실패 ExecResult(targetMissing = true → 다음 스텝이 Vision 으로 좌표·대상 재탐색)
     */
    private suspend fun verifyTargetFresh(action: AgentAction, fresh: ScreenSnapshot, svc: NexusAccessibilityService): ExecResult? {
        val args = action.args
        fun intArg(vararg keys: String): Int? = keys.firstNotNullOfOrNull { k -> if (args.has(k)) args.optString(k).trim().toDoubleOrNull()?.toInt() else null }
        fun strArg(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> args.optString(k).takeIf { it.isNotBlank() && it != "null" } }.orEmpty()
        when (action.name) {
            "click", "long_click" -> {
                val id = intArg("id", "index")
                val rawId = strArg("id", "index")
                // 1.0.127 — 비숫자 viewId 문자열("key1" · "id:key1")은 새 화면 요소의 viewId 로 번호를 해석한다
                val resolvedId = id ?: ViewIdMatcher.resolveIndex(
                    rawId, fresh.elements.map { ViewIdMatcher.Ref(it.index, it.viewId, it.clickable || it.editable) },
                )
                val label = strArg("text", "label", "hint", "target")
                if (resolvedId == null && label.isBlank()) return null
                // 1.0.126 — OCR 번호(ocrPoints)로 표시된 항목이면 그 좌표가 그대로 있으므로 통과 (라벨이 있으면 글자도 확인)
                val ocrPt = if (id != null) fresh.ocrPoints[id] else null
                if (ocrPt != null) {
                    val lab = label.trim()
                    if (lab.isBlank() || ocrPt.text.contains(lab) || lab.contains(ocrPt.text)) return null
                }
                val targets = fresh.elements.map { UiControlPolicy.TargetInfo(it.index, it.text, it.clickable, it.editable) }
                if (!UiControlPolicy.clickTargetStillValid(resolvedId, label, targets)) {
                    val what = if (label.isNotBlank()) "'$label'" else if (ViewIdMatcher.isViewIdQuery(rawId)) "'${ViewIdMatcher.normalizeQuery(rawId)}'" else "번호 $id"
                    return ExecResult(false, "실행 직전 대상 재확인 실패($what 가 화면에서 사라졌거나 번쐀·변경됨) — 좌표·대상 재탐색 필요", targetMissing = true)
                }
            }
            "type", "paste_text", "set_text" -> {
                val id = intArg("id", "index")
                val rawId = strArg("id", "index")
                // 1.0.127 — 비숫자 viewId 문자열 id 도 새 화면에서 번호로 해석
                val resolvedId = id ?: ViewIdMatcher.resolveIndex(
                    rawId, fresh.elements.map { ViewIdMatcher.Ref(it.index, it.viewId, it.clickable || it.editable) },
                )
                val label = strArg("label", "hint", "target", "field")
                if (resolvedId == null && label.isBlank()) return null
                val byId = if (resolvedId != null) fresh.elements.firstOrNull { it.index == resolvedId } else null
                val hit = byId?.takeIf { it.editable || label.isBlank() || it.text.contains(label) }
                    ?: fresh.elements.firstOrNull { it.editable && (label.isBlank() || it.text.contains(label)) }
                    ?: fresh.elements.firstOrNull { label.isNotBlank() && it.text.contains(label) }
                if (hit == null) {
                    val what = if (label.isNotBlank()) "'$label'" else if (ViewIdMatcher.isViewIdQuery(rawId)) "'${ViewIdMatcher.normalizeQuery(rawId)}'" else "번호 $id"
                    return ExecResult(false, "실행 직전 입력창 재확인 실패($what 없음) — 현재 화면에서 입력창을 다시 찾는다", targetMissing = true)
                }
            }
            "tap" -> {
                val (w, h) = svc.screenSize()
                val boxes = fresh.elements.filter { it.clickable || it.editable }.map {
                    TapCoordinateResolver.Box(it.index, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom, it.clickable, it.editable, it.text)
                } + fresh.ocrPoints.map { (num, pt) ->
                    // 1.0.126 — OCR 글자 좌표도 누를 수 있는 대상으로 인정 (희소 화면·이미지 버튼 위 탭이 재확인에서 막히지 않게)
                    TapCoordinateResolver.Box(num, pt.x - 24, pt.y - 24, pt.x + 24, pt.y + 24, clickable = true, editable = false, label = pt.text)
                }
                if (!UiControlPolicy.tapTargetStillValid(intArg("x") ?: 500, intArg("y") ?: 500, w, h, boxes)) {
                    return ExecResult(false, "실행 직전 탭 좌표 재확인 실패(그 자리에 누를 요소가 없음) — 스크린샷으로 좌표 재탐색 필요", targetMissing = true)
                }
            }
        }
        return null
    }

    /** 1.0.84 — 탭 후 화면 변화 검증 + 대안 시도 결과 */
    private data class TapRecoveryResult(
        /** 같은 위치 직접 터치로 화면이 바뀌었는지 (원래 누르기가 실제로 먹혔다는 증거) */
        val directTapWorked: Boolean,
        /** 대안 스크롤로 화면이 바뀌었는지 (원래 누르기는 먹히지 않았지만 새 후보를 보여 준 것) */
        val probeChanged: Boolean,
        val snapshot: ScreenSnapshot?,
        val tried: List<String>,
        val hasHorizontalScroll: Boolean,
        val hasVerticalScroll: Boolean,
    )

    /**
     * 1.0.84 — 클릭·탭 뒤 화면이 그대로일 때 시도하는 안전한 대안 (See → Act → Verify 의 Verify).
     *  ① 같은 요소를 다른 방법으로 교차 시도 — 1.0.96: ACTION_CLICK ↔ 중심 탭
     *     (click: 좌표 탭이 무시됐으면 ACTION_CLICK → 중심 탭 · tap(비전 좌표): 반경 44px 안 버튼을 찾아 ACTION_CLICK → 그 중심 탭)
     *  ② 가로로 스크롤되는 영역이 있으면 왼쪽으로 밀어 숨은 항목(타임라인 클립·가로 메뉴)을 드러낸다
     *  ③ 세로로 스크롤되는 영역이 있으면 아래로 스크롤
     * 뒤로 가기는 화면을 떠날 수 있어 자동으로 하지 않고, 모델에게 후보로 알려 준다.
     */
    private suspend fun tapRecoveryAfterNoChange(
        svc: NexusAccessibilityService,
        action: AgentAction,
        before: ScreenSnapshot?,
        after: ScreenSnapshot?,
    ): TapRecoveryResult {
        val base = after ?: before
        val scrollables = base?.elements?.filter { it.scrollable }.orEmpty()
        val hasHorizontal = scrollables.any { it.bounds.width() > it.bounds.height() * 1.4f }
        val hasVertical = scrollables.any { it.bounds.height() >= it.bounds.width() }
        val tried = mutableListOf<String>()
        fun changedSinceBefore(s: ScreenSnapshot?): Boolean = s != null && before != null &&
            (s.packageName != before.packageName || s.signature != before.signature)
        suspend fun settleAndSnap(): ScreenSnapshot? {
            runCatching { svc.awaitTapSettle(NexusAccessibilityService.TAP_SETTLE_MIN_MS) }
            return runCatching { svc.snapshot() }.getOrNull()
        }
        // ① 같은 요소를 다른 방법으로 교차 시도 (1.0.96 — ACTION_CLICK ↔ 중심 탭)
        //    좌표 탭이 dispatchGesture 완료(true)를 돌려줘도 UI 가 반응하지 않는 네이티브·리사이클러뷰·특수 뷰 대응
        if ((action.name == "click" || action.name == "tap") && base != null) {
            val target: UiElement? = if (action.name == "click") {
                // 1.0.127 — 비숫자 viewId id("key1" 등)도 재시도 대상으로 찾는다
                val rawId = action.args.optString("id", action.args.optString("index")).trim()
                val label = PlanFirst.targetLabel(action).orEmpty()
                elementAtByIdOrViewId(base, rawId) ?: (if (label.isNotBlank()) ScreenActions.find(base, label) else null)
            } else {
                val (sw, sh) = svc.screenSize()
                fun tapArg(k: String, d: Int): Int = action.args.optString(k).trim().toDoubleOrNull()?.toInt() ?: d
                val boxes = base.elements.filter { it.clickable || it.editable }.map {
                    TapCoordinateResolver.Box(it.index, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom, it.clickable, it.editable, it.text)
                }
                val res = TapCoordinateResolver.resolve(tapArg("x", 500), tapArg("y", 500), sw, sh, boxes)
                base.elements.firstOrNull { it.index == res.snappedIndex }
                    ?: base.elements.filter { it.clickable || it.editable }
                        .filter { it.bounds.contains(res.px.toInt(), res.py.toInt()) }
                        .minByOrNull { it.bounds.width() * it.bounds.height() }
            }
            if (target != null) {
                // ① 접근성 ACTION_CLICK
                tried += ScreenVerify.RECOVERY_ACTION_CLICK
                if (actionClick(target)) {
                    val snap = settleAndSnap()
                    if (changedSinceBefore(snap)) {
                        return TapRecoveryResult(true, false, snap, tried.toList(), hasHorizontal, hasVertical)
                    }
                }
                // ② 중심 좌표 직접 탭 (반경 안 버튼 중심으로 자석 스냅된 경우 가장자리 빗나감도 보정)
                tried += ScreenVerify.RECOVERY_DIRECT_TAP
                svc.tap(target.bounds.exactCenterX(), target.bounds.exactCenterY())
                val snap = settleAndSnap()
                if (changedSinceBefore(snap)) {
                    return TapRecoveryResult(true, false, snap, tried.toList(), hasHorizontal, hasVertical)
                }
            }
        }
        // ② 가로 스크롤 (타임라인 클립·가로 메뉴의 숨은 항목)
        if (hasHorizontal) {
            val region = scrollables.filter { it.bounds.width() > it.bounds.height() * 1.4f }.maxByOrNull { it.bounds.width() }
            if (region != null) {
                val cx = region.bounds.exactCenterX()
                val cy = region.bounds.exactCenterY()
                val half = region.bounds.width() * 0.30f
                tried += ScreenVerify.RECOVERY_SCROLL_HORIZONTAL
                svc.swipe(cx + half, cy, cx - half, cy, 220)
                val snap = settleAndSnap()
                if (changedSinceBefore(snap)) {
                    return TapRecoveryResult(false, true, snap, tried.toList(), hasHorizontal, hasVertical)
                }
            }
        }
        // ③ 세로 스크롤
        if (hasVertical) {
            val region = scrollables.filter { it.bounds.height() >= it.bounds.width() }
                .maxByOrNull { it.bounds.width() * it.bounds.height() }
            if (region != null) {
                val cx = region.bounds.exactCenterX()
                val cy = region.bounds.exactCenterY()
                val half = region.bounds.height() * 0.30f
                tried += ScreenVerify.RECOVERY_SCROLL_VERTICAL
                svc.swipe(cx, cy + half, cx, cy - half, 220)
                val snap = settleAndSnap()
                if (changedSinceBefore(snap)) {
                    return TapRecoveryResult(false, true, snap, tried.toList(), hasHorizontal, hasVertical)
                }
            }
        }
        return TapRecoveryResult(false, false, null, tried.toList(), hasHorizontal, hasVertical)
    }
}
