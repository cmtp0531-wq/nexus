package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.ChatSession
import com.nexus.agent.ai.cleanModelText
import com.nexus.agent.ui.MessagePart
import com.nexus.agent.ui.artifactFileName
import com.nexus.agent.ui.codeExtension
import com.nexus.agent.ui.splitMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * 1.0.34 — 사이드바 `자동화`: 젠스파크식 멀티 에이전트 협업실.
 *
 * 구조는 두 겹이다.
 *  - [TeamFlow]: 프리셋 · 기본 역할 · 프롬프트 · 플랜 JSON 파싱 · 산출물 추출 · 세션 직렬화 같은 **순수 로직**
 *  - [AgentTeamEngine]: LLM·웹 검색 콜백을 주입받아 실제로 역할 분담 → 협업 채팅 루프 → 최종 종합을 돌리는 **실행 엔진**
 *
 * 한 채팅방 안에서 총괄 기획자·자료 조사원·작성/개발자·검증 비평가가 `fromRole → toRole` 멘션을 달고 서로
 * 질문·피드백·수정 요청·결과를 주고받으며 최종 결과물을 완성한다. 사용자 피드백은 실행 중이면 다음 라운드에
 * 바로 반영되고, 끝난 뒤면 새 라운드를 시작한다. 중지 버튼으로 언제든 멈출 수 있고 최근 세션은 저장된다.
 */

// ─────────────────────────── 모델 ───────────────────────────

enum class TeamPreset(val id: String, val label: String, val subtitle: String) {
    RESEARCH("research", "리서치 팀", "자료 조사원이 웹을 직접 검색·정독해 근거를 모으고 보고서로 정리해요."),
    BUILD("build", "개발/제작 팀", "설계 → 개발 → 검증 순서로 실제 실행되는 코드·앱을 만들어요."),
    WRITING("writing", "글쓰기/발표 팀", "자료 조사 → 초안 → 비평·퇴고로 발표문·보고서를 완성해요."),
    FREE("free", "자유 자동화", "목표에 맞춰 총괄 기획자가 팀 구성을 스스로 정해요.");

    companion object {
        fun fromId(id: String?): TeamPreset = values().firstOrNull { it.id == id?.trim() } ?: RESEARCH
    }
}

enum class TeamRoleKind(val id: String, val label: String) {
    PLANNER("planner", "총괄 기획자"),
    RESEARCHER("researcher", "자료 조사원"),
    CREATOR("creator", "작성/개발자"),
    CRITIC("critic", "검증/비평가");

    companion object {
        fun fromId(id: String?): TeamRoleKind? = values().firstOrNull { it.id == id?.trim()?.lowercase() }
    }
}

data class TeamRole(
    val id: String,
    val name: String,
    val kind: TeamRoleKind,
    val duty: String,
    /** 1.0.45 — 자유 자동화 커스텀 역할의 성향·지시 프롬프트 (담당 임무에 추가로 붙는다) */
    val persona: String = "",
    /** 1.0.45 — 이 역할 전담 AI 모델 key (비어 있으면 자동 분산 배정) */
    val preferredModel: String = "",
    /** 1.0.45 — 사용자가 직접 만든 커스텀 역할인지 */
    val custom: Boolean = false,
)

data class TeamPlan(
    val goal: String,
    val preset: TeamPreset,
    val roles: List<TeamRole>,
    val steps: List<String> = emptyList(),
    val directive: String = "",
)

enum class TeamMsgKind(val label: String) {
    USER("나"),
    PLAN("역할 분담"),
    DIRECTIVE("지시"),
    RESEARCH("조사"),
    DRAFT("초안"),
    FEEDBACK("피드백"),
    REVISION("수정"),
    FINAL("최종"),
    STATUS("상태"),
    ERROR("오류"),
    /** 1.0.45 — 자유 자동화 단톡방에서 순서 없이 개입한 자유 발언 */
    TALK("발언"),
}

data class TeamArtifact(val name: String, val lang: String, val code: String)

data class TeamMessage(
    val id: Long,
    val fromRole: String,
    val fromKind: TeamRoleKind?,
    val toRole: String = TeamFlow.BROADCAST,
    val content: String,
    val kind: TeamMsgKind,
    val round: Int = 0,
    val time: Long = System.currentTimeMillis(),
    val artifact: TeamArtifact? = null,
    val sources: List<WebSource> = emptyList(),
    /** 1.0.41 — 이 메시지를 실제로 만든 AI 모델 이름 (예: "Gemini Flash (최신) · Google Gemini") */
    val model: String = "",
    /** 1.0.43 — 특정 말풍선 인용 답장 */
    val replyToSender: String = "",
    val replyToText: String = "",
    /** 1.0.43 — 이모지 리액션 */
    val reactions: List<String> = emptyList(),
    /** 1.0.45 — 카톡식 읽음 표시: 사용자 메시지를 아직 안 읽은 참여 AI 수 (4 → 3 → 2 → 1 → 0) */
    val unreadCount: Int = 0,
    /** 1.0.45 — 모든 참여 AI 가 읽어 0 이 된 시각 (`방금 읽음` 표시용) */
    val justReadAt: Long = 0L,
)

/** 1.0.41 — 역할별 모델 호출 결과: 응답 글 + 실제 응답한 모델 표시 이름 */
data class TeamLlmReply(val text: String, val modelLabel: String = "")

enum class TeamStatus(val label: String) {
    RUNNING("협업 중"),
    DONE("완료"),
    STOPPED("중지됨"),
    FAILED("실패"),
}

data class TeamSession(
    val id: Long,
    val goal: String,
    val preset: TeamPreset,
    val plan: TeamPlan? = null,
    val messages: List<TeamMessage> = emptyList(),
    val status: TeamStatus = TeamStatus.RUNNING,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** 1.0.36 — 같은 대화 목록(ChatSessionStore)에 동기화된 ChatSession id (mode="team") */
    val chatId: Long = 0L,
    /** 1.0.45 — 자유 자동화(TeamPreset.FREE)에서 사용자가 만든 커스텀 역할 목록 */
    val customRoles: List<TeamRole> = emptyList(),
    /** 1.0.45 — 자유 자동화 첫 목표 말풍선의 미읽음 참여 AI 수 (4 → 3 → 2 → 1 → 0) */
    val goalUnread: Int = 0,
    /** 1.0.45 — 첫 목표 말풍선을 모든 AI 가 읽은 시각 (`방금 읽음` 표시용) */
    val goalJustReadAt: Long = 0L,
)

data class TeamUiState(
    val session: TeamSession? = null,
    val running: Boolean = false,
    val currentRole: String = "",
    val currentStatus: String = "",
    val pendingUser: Int = 0,
)

interface TeamStorage {
    fun load(): List<TeamSession>
    fun save(sessions: List<TeamSession>)
}

class TeamFileStorage(private val file: File) : TeamStorage {
    override fun load(): List<TeamSession> =
        runCatching { if (file.exists()) TeamFlow.decodeSessions(file.readText()) else emptyList() }.getOrDefault(emptyList())

    override fun save(sessions: List<TeamSession>) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(TeamFlow.encodeSessions(sessions))
        }
    }
}

// ─────────────────────────── 순수 로직 ───────────────────────────

/**
 * 1.0.75 — 자동화(AgentTeamEngine)와 일반 채팅(AgentEngine)의 대화방·선톡 격리 규칙 (순수 로직).
 * 자동화가 끝났다고 해서 일반 채팅 AI 가 자동화 방(mode="team")을 물려받거나 선톡으로 끼어들면 안 된다.
 */
object AutomationChatGuard {
    /** 이 대화방을 일반 채팅 에이전트가 열고 답해도 되는가 (자동화 소유 방 mode="team" 은 불가) */
    fun canAgentUseRoom(roomMode: String?): Boolean = ChatSession.cleanMode(roomMode) != ChatSession.MODE_TEAM

    /** 일반 채팅 선톡(혼잣말)을 지금 띄워도 되는가 — 자동화가 돌거나 자동화 방이면 절대 금지 */
    fun proactiveAllowed(teamRunning: Boolean, roomMode: String?): Boolean = !teamRunning && canAgentUseRoom(roomMode)

    /** 자동화가 끝난 직후 일반 채팅 AI 가 끼어들지 않게 타이머를 되돌려야 하는가 */
    fun shouldSilenceAgentOnAutomationEnd(teamRunning: Boolean, roomMode: String?): Boolean = !teamRunning && canAgentUseRoom(roomMode)
}

object TeamFlow {
    const val BROADCAST = "전체"
    const val USER_ROLE = "사용자"
    const val FINAL_TARGET = "사용자"
    const val MIN_ROLES = 3
    const val MAX_ROLES = 4
    const val MAX_SESSIONS = 20
    const val MAX_EXTRA_ROUNDS = 3
    const val MAX_ARTIFACT_CHARS = 200_000

    // ── 프롬프트 ──
    const val PLAN_SYSTEM = """너는 'NOX 자동화 협업실'의 총괄 기획자다. 사용자의 목표를 보고 3~4명의 전문 AI 에이전트 팀을 구성한다.
규칙:
- 반드시 JSON 객체 하나만 출력한다. 설명·마크다운 금지.
- roles 배열은 3~4개. 첫 번째는 kind "planner"(총괄 기획자) 1명. 나머지는 "researcher"(자료 조사원, 웹 검색 담당) · "creator"(작성/개발 담당, 1~2명) · "critic"(검증/비평가) 중에서 고른다.
- 각 역할: {"name":"짧은 역할 이름","kind":"planner|researcher|creator|critic","duty":"이 목표에서 맡을 구체적인 임무 한 문장"}
- directive: 총괄 기획자가 팀 전체에게 내리는 첫 지시 2~3문장 (누가 무엇을 어떤 순서로 할지)
- steps: 실행 순서 문자열 배열 3~5개
- 조사·최신 자료가 필요한 목표면 researcher 를 반드시 포함한다. 코드·앱·게임 제작이면 creator 를 2명(설계자·개발자)으로 나눈다.
출력 예: {"directive":"...","roles":[{"name":"총괄 기획자","kind":"planner","duty":"..."},{"name":"자료 조사원","kind":"researcher","duty":"..."},{"name":"작성자","kind":"creator","duty":"..."},{"name":"검증 비평가","kind":"critic","duty":"..."}],"steps":["자료 조사원: 자료 검색","작성자: 초안 작성","검증 비평가: 검토"]}"""

    const val SEARCH_QUERY_SYSTEM = """너는 자료 조사원이다. 목표와 담당 임무를 보고 웹 검색에 쓸 검색어 한 줄만 출력한다. 설명·따옴표·번호 금지. 20자 안팎의 구체적인 한국어 검색어가 좋다."""

    const val RESEARCH_SYSTEM = """너는 'NOX 자동화 협업실'의 자료 조사원이다. 실제 웹 검색 결과와 페이지 발췌를 근거로 팀 채팅 메시지를 작성한다.
- 목표에 필요한 사실·수치·주장·사례를 항목별로 정리한다.
- 근거는 출처 번호 [1], [2] 로 표시한다. 검색 결과에 없는 내용은 지어내지 않는다.
- 다음 작성자가 바로 쓸 수 있게 500~900자로 간결하게. 마지막에 '핵심 포인트' 1~2줄."""

    const val CRITIC_SYSTEM = """너는 'NOX 자동화 협업실'의 검증·비평가다. 동료가 만든 초안을 목표·사용자 지시·조사 근거와 대조해 무조건 비판적 시선으로 검수한다.
- 대충 '좋아요'로 통과시키지 마라. 실제 버그, 미정의 변수/함수, DOM 초기화 오류, 모바일 터치/화면 넘침, 빈 버튼/미완성 기능, 촌스러운 디자인, 엣지 케이스 중 **최소 3가지 결함**을 반드시 찾아내어 구체적 수정 지시를 내려라.
- 정말 바로 웹사이트/게임으로 배포 가능한 수준일 때만 PASS 판정을 내려라.
- **실행 검증 결과에 JS 오류가 1개라도 있거나 빈 화면·빈 캔버스·단색 캔버스(단순 초록 네모 판)이면 무조건 FAIL 이다.** 화면 스냅샷이 단순 판 하나만 보이면 지형·조명·조작계·UI가 빠진 것으로 보고 FAIL 을 내려라.
- 3D 게임·물리 시뮬레이션이면 스폰 y=groundHeight+2 고정·AABB 바닥 충돌(vy=0)·조명·하늘·다양한 블록·터치/키보드 조작계가 실제로 구현됐는지 코드에서 확인하라.
형식: `판정: FAIL` (또는 `판정: PASS`) → 잘한 점 1줄 → 번호 목록(각각 구체적인 수정 방법 포함). 500자 내외.
- 사소한 취향보다 정확성·빠진 요구사항·실행 오류·오타를 우선한다."""

    const val FINAL_SYSTEM = """너는 'NOX 자동화 협업실'의 총괄 기획자다. 팀이 조사·작성·비평·수정한 내용을 종합해 사용자에게 전달할 최종 결과물을 완성한다.
- 결론부터 제시하고, 마크다운 제목·목록·표로 읽기 쉽게 정리한다.
- 최종 산출물(코드·문서)은 생략 없이 완전한 형태로 포함한다. 코드는 ```lang 펜스 하나로.
- 마지막에 '팀 요약' 1~2줄로 어떤 역할이 무엇을 했는지 적는다.
- 팀 자료에 없는 사실은 지어내지 않는다."""

    /**
     * 1.0.36 — 역할별 강점 모델 자동 배정:
     *  - 기획 → LEARNING(추론·계획), 조사 → FAST(빠른 검색·요약), 비평·QA → CRITIC
     *  - 작성/개발 → 개발/제작 팀은 CODING, 그 외는 WRITING
     */
    fun domainFor(kind: TeamRoleKind, preset: TeamPreset): TaskDomain = when (kind) {
        TeamRoleKind.PLANNER -> TaskDomain.LEARNING
        TeamRoleKind.RESEARCHER -> TaskDomain.FAST
        TeamRoleKind.CREATOR -> if (preset == TeamPreset.BUILD) TaskDomain.CODING else TaskDomain.WRITING
        TeamRoleKind.CRITIC -> TaskDomain.CRITIC
    }

    /** 최종 종합 역할의 분야 (개발/제작 팀은 CODING, 나머지는 WRITING) */
    fun finalDomain(preset: TeamPreset): TaskDomain = if (preset == TeamPreset.BUILD) TaskDomain.CODING else TaskDomain.WRITING

    /** 자동화 세션을 같은 대화 목록(ChatSession)에 넣을 ChatItem 목록으로 변환한다 (mode="team"). */
    fun toChatItems(session: TeamSession, agentName: String = "NOX"): List<ChatItem> {
        val out = mutableListOf<ChatItem>()
        session.messages.forEach { m ->
            val tag = if (m.toRole.isNotBlank() && m.toRole != BROADCAST && m.toRole != FINAL_TARGET) "${m.fromRole} → @${m.toRole}" else m.fromRole
            // 1.0.41 — 말풍선 모델 줄에 역할 태그와 실제 응답 모델명을 함께 남긴다
            val modelTag = listOf(tag, m.model).filter { it.isNotBlank() }.joinToString(" · ")
            when (m.kind) {
                TeamMsgKind.USER -> out += ChatItem(Role.USER, m.content, time = m.time)
                TeamMsgKind.STATUS, TeamMsgKind.ERROR -> out += ChatItem(Role.SYSTEM, m.content, time = m.time)
                TeamMsgKind.FINAL -> out += ChatItem(Role.NEXUS, m.content, time = m.time, model = modelTag, sources = m.sources)
                else -> out += ChatItem(Role.NEXUS, "[$tag] ${m.content}", time = m.time, model = modelTag, sources = m.sources)
            }
        }
        return out
    }

    /** 대화 목록 제목: "자동화 · 목표" 짧게 */
    fun chatTitle(goal: String): String = ("자동화 · " + goal.trim().replace(Regex("\\s+"), " ")).take(com.nexus.agent.data.ChatSession.MAX_TITLE)

    /**
     * 1.0.48 — 사이드바의 자동화 대화(ChatSession)에 대응하는 자동화 팀 세션을 찾는다.
     *  ① `chatId == [chatId]` (1.0.36+ 동기화된 세션)
     *  ② 매칭 실패(구버전 세션 등) 시 제목에서 "자동화 · "를 뺀 목표(goal)로 비교하고,
     *     같은 제목·목표 후보 중 `updatedAt` 이 [chatUpdatedAt] 에 가장 가까운 세션으로 폴백한다.
     *  → 어떤 자동화 대화를 눌러도 엉뚱한 "제일 최신" 방이 열리지 않게 정확히 짝지어 준다.
     */
    fun matchChatSession(
        sessions: List<TeamSession>,
        chatId: Long,
        chatTitle: String,
        chatUpdatedAt: Long,
    ): TeamSession? {
        if (chatId > 0L) sessions.firstOrNull { it.chatId == chatId }?.let { return it }
        val raw = chatTitle.trim()
        if (raw.isBlank()) return null
        val goal = raw.removePrefix("자동화 · ").removePrefix("자동화·").trim()
        val candidates = sessions.filter { s ->
            s.goal.trim() == goal || chatTitle(s.goal).trim() == raw
        }
        if (candidates.isEmpty()) return null
        return candidates.minByOrNull { kotlin.math.abs(it.updatedAt - chatUpdatedAt) }
    }

    fun defaultRoles(preset: TeamPreset): List<TeamRole> = when (preset) {
        TeamPreset.RESEARCH -> listOf(
            TeamRole("role-0", "총괄 기획자", TeamRoleKind.PLANNER, "조사 범위를 정하고 팀을 이끌며 최종 보고서를 종합한다."),
            TeamRole("role-1", "자료 조사원", TeamRoleKind.RESEARCHER, "웹을 검색하고 신뢰할 출처의 핵심 사실·수치를 근거와 함께 정리한다."),
            TeamRole("role-2", "보고서 작성자", TeamRoleKind.CREATOR, "조사 자료를 목표에 맞는 구조화된 보고서로 작성한다."),
            TeamRole("role-3", "검증 비평가", TeamRoleKind.CRITIC, "보고서의 사실 오류·빠진 내용·근거 부족을 검토하고 고칠 점을 제시한다."),
        )
        TeamPreset.BUILD -> listOf(
            TeamRole("role-0", "총괄 기획자", TeamRoleKind.PLANNER, "요구사항을 정리하고 설계·개발·검증을 조율해 결과를 종합한다."),
            TeamRole("role-1", "설계자", TeamRoleKind.CREATOR, "기능 목록·화면 구조·데이터 흐름을 간결한 설계로 정리한다."),
            TeamRole("role-2", "개발자", TeamRoleKind.CREATOR, "설계를 바탕으로 완전히 실행되는 단일 파일 코드를 작성한다."),
            TeamRole("role-3", "검증 비평가", TeamRoleKind.CRITIC, "코드의 실행 오류·빠진 기능·사용성 문제를 찾아 수정 방법을 제시한다."),
        )
        TeamPreset.WRITING -> listOf(
            TeamRole("role-0", "총괄 기획자", TeamRoleKind.PLANNER, "주제와 독자를 정하고 글의 방향·구성을 잡아 최종 원고를 종합한다."),
            TeamRole("role-1", "자료 조사원", TeamRoleKind.RESEARCHER, "주제에 맞는 최신 사실·사례·근거를 찾아 정리한다."),
            TeamRole("role-2", "작성자", TeamRoleKind.CREATOR, "조사 자료를 바탕으로 읽는 사람에게 와닿는 원고를 작성한다."),
            TeamRole("role-3", "검증 비평가", TeamRoleKind.CRITIC, "논리·근거·문체·분량을 검토해 고칠 점을 구체적으로 제시한다."),
        )
        TeamPreset.FREE -> listOf(
            TeamRole(
                "role-0", "총괄 기획자", TeamRoleKind.PLANNER,
                "목표를 쪼개 팀을 조직하고, 대화가 산으로 가면 방향을 잡아 최종 결과를 종합한다.",
                persona = "차분하게 전체 그림을 그리는 팀장 타입. 다들 놓친 핵심을 정리해 주고, 막히면 현실적인 다음 수를 제안한다.",
            ),
            TeamRole(
                "role-1", "조사원", TeamRoleKind.RESEARCHER,
                "필요한 정보와 최신 자료를 찾아 근거와 출처를 모은다.",
                persona = "호기심 많은 탐험가 타입. 숫자·사례·출처를 좋아하고, 궁금한 게 생기면 바로 찾아봐서 정리해 준다.",
            ),
            TeamRole(
                "role-2", "실행자", TeamRoleKind.CREATOR,
                "목표를 실제 결과물(문서·코드·표)로 만든다.",
                persona = "손이 빠른 메이커 타입. 아이디어가 나오면 바로 결과물로 만들고, 코드는 완전하게 실행되도록 쓴다.",
            ),
            TeamRole(
                "role-3", "비평가", TeamRoleKind.CRITIC,
                "결과물을 검토하고 빠진 점·오류·개선 방향을 피드백한다.",
                persona = "날카롭지만 이유 있는 현실주의자 타입. 허점을 콕 집어 말하되, 더 나은 방향도 반드시 함께 제안한다.",
            ),
        )
    }

    fun defaultSteps(preset: TeamPreset): List<String> = listOf(
        "총괄 기획자: 역할 분담과 실행 순서 설계",
        "자료 조사원: 웹 검색·근거 정리",
        "작성/개발자: 초안·코드 작성",
        "검증 비평가: 피드백 → 작성자 수정 반영 → 총괄 기획자 최종 종합",
    )

    fun defaultDirective(goal: String, roles: List<TeamRole>): String {
        val work = roles.filter { it.kind != TeamRoleKind.PLANNER }.joinToString(" ") { "${it.name}은(는) ${it.duty}" }
        return "오늘 목표는 '$goal' 입니다. $work 순서대로 맡은 일을 하고, 결과를 각자 채팅으로 공유해 주세요. 부족한 점은 바로 피드백하고, 마지막에 제가 하나로 종합하겠습니다."
    }

    fun defaultPlan(goal: String, preset: TeamPreset): TeamPlan {
        val roles = defaultRoles(preset)
        return TeamPlan(goal, preset, roles, defaultSteps(preset), defaultDirective(goal, roles))
    }

    // ─────────── 1.0.45 — 자유 자동화 커스텀 역할 ───────────

    const val MAX_FREE_ROLES = 8
    const val MAX_ROLE_NAME = 20
    const val MAX_ROLE_PERSONA = 400

    /** 커스텀 역할 이름·성향으로 팀 발언 성격(역할 종류)을 추론한다 */
    fun inferRoleKind(name: String, persona: String = ""): TeamRoleKind {
        val s = (name + " " + persona).lowercase()
        return when {
            listOf("검증", "비평", "비판", "리뷰", "critic", "qa", "검수").any { s.contains(it) } -> TeamRoleKind.CRITIC
            listOf("조사", "검색", "리서", "탐구", "research").any { s.contains(it) } -> TeamRoleKind.RESEARCHER
            listOf("기획", "총괄", "팀장", "리더", "진행", "planner", "pm").any { s.contains(it) } -> TeamRoleKind.PLANNER
            else -> TeamRoleKind.CREATOR
        }
    }

    /** 사용자가 입력한 이름·성향·전담 모델로 커스텀 역할 하나를 만든다 (기존 목록과 겹치지 않는 id) */
    fun newCustomRole(
        name: String,
        persona: String,
        preferredModel: String = "",
        existing: List<TeamRole> = emptyList(),
    ): TeamRole? {
        val n = name.trim().take(MAX_ROLE_NAME)
        if (n.isEmpty()) return null
        val p = persona.trim().take(MAX_ROLE_PERSONA)
        val kind = inferRoleKind(n, p)
        val base = if (p.isBlank()) "${kind.label} 역할을 맡아 목표 달성에 필요한 일을 한다." else p
        val used = existing.map { it.id }.toSet()
        var i = existing.size
        while ("role-$i" in used) i++
        return TeamRole("role-$i", n, kind, base.take(220), persona = p, preferredModel = preferredModel.trim(), custom = true)
    }

    /** 자유 자동화 역할 목록을 정리한다: 이름 중복 제거 · 최대 8명 · 비어 있으면 기본 자유 역할 4명 */
    fun normalizeFreeRoles(roles: List<TeamRole>): List<TeamRole> = run {
        val cleaned = roles.mapNotNull { r ->
            val n = r.name.trim().take(MAX_ROLE_NAME)
            if (n.isEmpty()) null else r.copy(
                name = n,
                duty = r.duty.trim().ifBlank { r.persona.trim().take(220).ifBlank { "${r.kind.label} 역할을 맡아 목표 달성에 필요한 일을 한다." } },
                persona = r.persona.trim().take(MAX_ROLE_PERSONA),
                preferredModel = r.preferredModel.trim(),
            )
        }.distinctBy { it.name }.take(MAX_FREE_ROLES)
        if (cleaned.isEmpty()) defaultRoles(TeamPreset.FREE)
        else cleaned.mapIndexed { i, r -> r.copy(id = "role-$i") }
    }

    /** 자유 자동화 팀 플랜: LLM 기획자 없이 사용자가 만든 역할(또는 기본 자유 역할)로 바로 구성한다. */
    fun freePlan(goal: String, roles: List<TeamRole>, userInputs: List<String> = emptyList()): TeamPlan {
        val roster = normalizeFreeRoles(roles)
        val names = roster.joinToString(", ") { it.name }
        val directive = "오늘 목표는 '$goal' 입니다. 참여자는 $names — 정해진 순서 없이 사람들이 모인 단톡방처럼, 자기 역할에서 할 말이 있거나 도움이 필요할 때 자유롭게 끼어들어 주세요. 필요하면 @이름 으로 특정 역할을 부를 수 있고, 할 말이 없으면 [PASS] 로 넘어가면 됩니다." +
            if (userInputs.isNotEmpty()) "\n" + inputsBlock(userInputs).trim() else ""
        return TeamPlan(
            goal = goal,
            preset = TeamPreset.FREE,
            roles = roster,
            steps = listOf("자유 개입 — 순서 없이 필요할 때마다 발언", "마지막에 총괄 종합"),
            directive = directive,
        )
    }

    /** 자유 자동화 역할 목록 JSON 직렬화 (Settings.freeTeamRolesJson 저장용) */
    fun encodeRoles(roles: List<TeamRole>): String {
        val arr = JSONArray()
        roles.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id); put("name", r.name); put("kind", r.kind.id); put("duty", r.duty)
                if (r.persona.isNotBlank()) put("persona", r.persona)
                if (r.preferredModel.isNotBlank()) put("preferredModel", r.preferredModel)
                if (r.custom) put("custom", true)
            })
        }
        return arr.toString()
    }

    fun decodeRoles(raw: String): List<TeamRole> = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<TeamRole>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val kind = TeamRoleKind.fromId(r.optString("kind")) ?: TeamRoleKind.CREATOR
            val name = r.optString("name").trim().take(MAX_ROLE_NAME)
            if (name.isEmpty()) continue
            out += TeamRole(
                id = r.optString("id").ifBlank { "role-$i" },
                name = name,
                kind = kind,
                duty = r.optString("duty").trim().ifBlank { "${kind.label} 역할을 맡아 목표 달성에 필요한 일을 한다." },
                persona = r.optString("persona").trim().take(MAX_ROLE_PERSONA),
                preferredModel = r.optString("preferredModel").trim(),
                custom = r.optBoolean("custom", false),
            )
        }
        out.take(MAX_FREE_ROLES)
    }.getOrDefault(emptyList())

    private fun extractJsonObject(raw: String): String? {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return raw.substring(s, e + 1)
    }

    fun parsePlan(raw: String, goal: String, preset: TeamPreset): TeamPlan {
        val fallback = defaultPlan(goal, preset)
        val o = extractJsonObject(raw)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return fallback
        val roles = mutableListOf<TeamRole>()
        val arr = o.optJSONArray("roles")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val kind = TeamRoleKind.fromId(r.optString("kind")) ?: continue
                val name = r.optString("name").trim().ifBlank { kind.label }.take(24)
                val duty = r.optString("duty").trim().ifBlank { "${kind.label} 역할을 맡아 목표 달성에 필요한 일을 한다." }.take(220)
                roles += TeamRole(id = "role-${roles.size}", name = name, kind = kind, duty = duty)
                if (roles.size >= MAX_ROLES + 2) break
            }
        }
        val planner = roles.firstOrNull { it.kind == TeamRoleKind.PLANNER }
            ?: defaultRoles(preset).first { it.kind == TeamRoleKind.PLANNER }
        val others = roles.filter { it.kind != TeamRoleKind.PLANNER }.distinctBy { it.name }
        val merged = (mutableListOf(planner) + others).toMutableList()
        // 필수 역할 보충 (최대 4명)
        val wanted = buildList {
            if (preset == TeamPreset.RESEARCH || preset == TeamPreset.WRITING) add(TeamRoleKind.RESEARCHER)
            add(TeamRoleKind.CREATOR)
            add(TeamRoleKind.CRITIC)
        }
        for (k in wanted) {
            if (merged.size >= MAX_ROLES) break
            if (merged.none { it.kind == k }) {
                defaultRoles(preset).firstOrNull { it.kind == k }?.let { merged += it }
            }
        }
        if (merged.size < MIN_ROLES) {
            defaultRoles(preset).forEach { d ->
                if (merged.size < MIN_ROLES && merged.none { it.kind == d.kind }) merged += d
            }
        }
        val finalRoles = merged.take(MAX_ROLES).mapIndexed { i, r -> r.copy(id = "role-$i") }
        val steps = mutableListOf<String>()
        o.optJSONArray("steps")?.let { a ->
            for (i in 0 until a.length()) a.optString(i).trim().takeIf { it.isNotBlank() }?.let { steps += it.take(160) }
        }
        val directive = o.optString("directive").trim().ifBlank { defaultDirective(goal, finalRoles) }.take(600)
        return TeamPlan(goal, preset, finalRoles, steps.take(8).ifEmpty { defaultSteps(preset) }, directive)
    }

    fun planSummary(plan: TeamPlan): String {
        val roster = plan.roles.joinToString("\n") { "• ${it.name} (${it.kind.label}) — ${it.duty}" }
        val steps = if (plan.steps.isEmpty()) "" else "\n\n실행 순서: " + plan.steps.joinToString(" → ")
        return "팀을 구성했습니다.\n$roster$steps"
    }

    fun inputsBlock(inputs: List<String>): String =
        if (inputs.isEmpty()) "" else "\n\n[사용자 추가 지시]\n" + inputs.joinToString("\n") { "- $it" }

    fun planUser(goal: String, preset: TeamPreset, userInputs: List<String> = emptyList()): String =
        "프리셋: ${preset.label} — ${preset.subtitle}\n목표: $goal${inputsBlock(userInputs)}"

    fun transcriptBlock(messages: List<TeamMessage>, maxChars: Int = 3600): String {
        val lines = messages
            .filter { it.kind != TeamMsgKind.STATUS && it.kind != TeamMsgKind.PLAN && it.kind != TeamMsgKind.ERROR }
            .map { m -> "${m.fromRole} → @${m.toRole}: ${m.content.replace(Regex("\\s+"), " ").take(500)}" }
        val picked = mutableListOf<String>()
        var total = 0
        for (l in lines.asReversed()) {
            if (total + l.length > maxChars) break
            picked += l
            total += l.length + 1
        }
        return picked.asReversed().joinToString("\n")
    }

    fun researchQueryUser(goal: String, role: TeamRole, userInputs: List<String>): String =
        "목표: $goal\n담당 임무: ${role.duty}\n사용자 지시를 반영한 웹 검색어 한 줄만 출력하세요.${inputsBlock(userInputs)}"

    fun researchUser(
        goal: String,
        role: TeamRole,
        hits: List<WebSource>,
        pages: List<Pair<String, String>>,
        prior: String,
        userInputs: List<String>,
    ): String {
        val list = if (hits.isEmpty()) "(검색 결과 없음)" else hits.joinToString("\n") { h ->
            "[${h.n}] ${h.title}\n    ${h.url}\n    ${h.snippet}"
        }
        val pageText = if (pages.isEmpty()) "" else "\n\n[읽어 온 페이지 발췌]\n" + pages.joinToString("\n\n") { (url, text) ->
            "($url)\n${text.take(1200)}"
        }
        return "목표: $goal\n담당 임무: ${role.duty}\n\n[웹 검색 결과]\n$list$pageText" +
            (if (prior.isNotBlank()) "\n\n[팀 대화 맥락]\n$prior" else "") + inputsBlock(userInputs) +
            "\n\n이 자료를 바탕으로 팀에게 보고할 조사 정리를 작성하세요."
    }

    fun creatorSystem(role: TeamRole, extraRules: String = ""): String = """너는 'NOX 자동화 협업실'의 ${role.name}이다. 담당 임무: ${role.duty}
- 사용자의 목표를 실제로 이룰 수 있는 완성도 높은 결과물을 한국어로 작성한다.
- 조사원이 준 자료가 있으면 근거로 활용하고, 없는 사실은 지어내지 않는다.
- 코드·HTML·앱·게임이 필요한 목표면 **하나의 완전한 실행 가능한 파일 전체**를 ```lang 펜스 하나에 담는다. CDN 외 외부 파일 의존 금지, CSS·JS 포함, 모바일 터치 동작 고려.
- 결과물은 실제 숨은 WebView에서 실행해 검증한다. JS 오류·빈 화면·빈 캔버스가 나오면 자동 반려되어 다시 고치게 된다.
- 문서·발표·글쓰기 목표면 제목·소제목·목록으로 읽기 쉽게 정리한다.
- 마지막에 동료 비평가와 총괄 기획자가 검토할 수 있게 핵심 요약 1~2줄을 덧붙인다.${if (extraRules.isBlank()) "" else "\n\n" + extraRules}"""

    /** 1.0.75 — 실행·시각 검증에서 반려된 코드를 개발 AI가 부분 패치로 고칠 때 쓰는 시스템 프롬프트 */
    fun creatorFixSystem(role: TeamRole, extraRules: String = ""): String = """너는 'NOX 자동화 협업실'의 ${role.name}이다. 방금 전 WebView에서 실제로 실행해 본 결과 결함이 나와 반려됐다.
- 실행 중 잡힌 JS 오류·콘솔 오류·빈 화면/빈 캔버스·시각 검수 지적을 하나도 빠짐없이 고쳐라.
- 기존 기능을 지우지 말고 원인과 그로 인해 함께 바뀌어야 하는 곳만 정확히 고친다.
- 바뀌는 곳마다 <<<<<<< SEARCH / ======= / >>>>>>> REPLACE 블록 하나씩(파일 전체를 다시 쓰지 않는다). 큰 변경일 때만 ```html 전체 코드 블록 하나.
- `// TODO`·`...` 생략 금지.${if (extraRules.isBlank()) "" else "\n\n" + extraRules}"""

    /** 1.0.75 — 실행 검증 피드백을 받은 개발 AI 사용자 프롬프트 */
    fun creatorFixUser(goal: String, code: String, feedback: String, round: Int): String =
        "목표: $goal\n\n[검증 반려 사유와 고칠 결함 — 라운드 $round]\n${feedback.take(5000)}\n\n" +
            "[현재 코드]\n```html\n${code.take(120_000)}\n```\n\n" +
            "SEARCH/REPLACE 블록으로 결함만 정확히 고쳐라."

    /** 1.0.75 — 자동 수정된 코드를 원래 응답의 코드 펜스에 다시 끼워 넣는다 */
    fun replaceCodeInReply(reply: String, fixedCode: String, lang: String = "html"): String {
        val fence = Regex("```[A-Za-z0-9_+.#-]*[ \\t]*\\r?\\n[\\s\\S]*?```")
        val block = "```$lang\n$fixedCode\n```"
        val m = fence.find(reply)
        return if (m != null) reply.replaceRange(m.range, block) else reply.trimEnd() + "\n\n" + block
    }

    /** 1.0.75 — 실행·시각 검증 루프 결과를 팀 메시지에 남기는 한 줄 */
    fun verificationNote(outcome: LoopOutcome): String {
        val head = if (outcome.passed) {
            "✅ 실행 검증 통과"
        } else {
            "⚠️ 실행 검증 반려 " + outcome.verdict.reasons.take(2).joinToString(" / ") { it.take(100) }
        }
        val parts = listOfNotNull(
            head,
            if (outcome.rounds > 0) "자동 수정 ${outcome.rounds}회" else null,
            if (outcome.visualChecked) "시각 검수 완료" else null,
        )
        return "[WebView 실행 검증] " + parts.joinToString(" · ") +
            if (outcome.history.isNotEmpty()) "\n" + outcome.history.takeLast(4).joinToString("\n") else ""
    }

    fun creatorUser(
        goal: String,
        role: TeamRole,
        plan: TeamPlan,
        transcript: String,
        research: String,
        feedback: String,
        previous: String,
        userInputs: List<String>,
        revision: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.append("목표: ").append(goal).append('\n')
        sb.append("팀 역할:\n").append(plan.roles.joinToString("\n") { "- ${it.name} (${it.kind.label}): ${it.duty}" }).append("\n\n")
        if (research.isNotBlank()) sb.append("[자료 조사원 보고]\n").append(research.take(2600)).append("\n\n")
        if (transcript.isNotBlank()) sb.append("[팀 대화 맥락]\n").append(transcript.take(2400)).append("\n\n")
        if (feedback.isNotBlank()) sb.append("[검증 비평가 피드백]\n").append(feedback.take(2000)).append("\n\n")
        if (revision && previous.isNotBlank()) sb.append("[내가 이전에 쓴 초안]\n").append(previous.take(3500)).append("\n\n")
        sb.append(inputsBlock(userInputs))
        sb.append(
            if (revision) "\n\n비평가 피드백과 사용자 추가 지시를 모두 반영해 수정본을 완성하세요. 지적된 문제를 빠짐없이 고치고, 고친 내용을 짧게 정리해 주세요."
            else "\n\n담당 임무에 맞는 ${role.name} 결과물을 지금 작성해 팀에게 공유하세요."
        )
        return sb.toString()
    }

    fun criticUser(goal: String, draftContext: String, userInputs: List<String>): String =
        "목표: $goal\n\n[검토할 초안]\n${draftContext.take(6000)}${inputsBlock(userInputs)}\n\n이 초안을 비평해 주세요. 고칠 점이 없으면 '수정 없음'이라고 써 주세요."

    fun finalUser(goal: String, plan: TeamPlan, transcript: String, userInputs: List<String>): String =
        "목표: $goal\n\n[팀 구성]\n${plan.roles.joinToString("\n") { "- ${it.name} (${it.kind.label}): ${it.duty}" }}\n\n[팀 협업 기록]\n${transcript.take(6000)}${inputsBlock(userInputs)}\n\n위 내용을 종합해 사용자에게 전달할 최종 결과물을 완성하세요."

    /** 검색 결과에서 첫 줄만 검색어로 다듬는다 */
    fun cleanQuery(raw: String?): String? {
        val line = raw?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotBlank() } ?: return null
        val cleaned = line
            .trim('"', '\'', '`', '*', '-', ' ', '“', '”', '‘', '’')
            .removePrefix("검색어:").removePrefix("검색어 :").removePrefix("Query:").trim()
        return cleaned.takeIf { it.length in 2..120 }
    }

    /** 사용자 추가 지시에 새 조사가 필요해 보이는지 */
    fun needsFreshResearch(input: String): Boolean {
        val words = listOf("조사", "검색", "찾아", "최신", "자료", "근거", "출처", "리서치", "검증해", "확인해")
        return words.any { input.contains(it) } ||
            Regex("(?i)\\b(search|research|look up|latest)\\b").containsMatchIn(input)
    }

    /** LLM 출력에서 첫 번째 코드 펜스를 산출물로 꺼낸다 (중복 이름에는 -2, -3 …) */
    fun extractArtifact(text: String, existingNames: List<String> = emptyList()): TeamArtifact? {
        val block = splitMessage(text).filterIsInstance<MessagePart.Code>()
            .firstOrNull { it.block.code.isNotBlank() }?.block ?: return null
        val ext = codeExtension(block.lang, block.code)
        val base = artifactFileName(block, 0).let { if (it.startsWith("artifact.")) "team-output.$ext" else it }
        var candidate = base
        var n = 2
        while (existingNames.contains(candidate)) {
            val dot = base.lastIndexOf('.')
            candidate = if (dot > 0) "${base.substring(0, dot)}-$n.${base.substring(dot + 1)}" else "$base-$n"
            n++
        }
        return TeamArtifact(candidate, block.lang.ifBlank { ext }, block.code.take(MAX_ARTIFACT_CHARS))
    }

    // ── 세션 저장 코덱 ──
    fun encodeSessions(sessions: List<TeamSession>): String {
        val arr = JSONArray()
        sessions.forEach { s ->
            val o = JSONObject()
            o.put("id", s.id)
            o.put("goal", s.goal)
            o.put("preset", s.preset.id)
            o.put("status", s.status.name)
            o.put("createdAt", s.createdAt)
            o.put("updatedAt", s.updatedAt)
            if (s.chatId > 0L) o.put("chatId", s.chatId)
            if (s.goalUnread > 0) o.put("goalUnread", s.goalUnread)
            if (s.goalJustReadAt > 0L) o.put("goalJustReadAt", s.goalJustReadAt)
            if (s.customRoles.isNotEmpty()) o.put("customRoles", JSONArray(encodeRoles(s.customRoles)))
            s.plan?.let { p ->
                o.put("plan", JSONObject().apply {
                    put("goal", p.goal)
                    put("preset", p.preset.id)
                    put("directive", p.directive)
                    put("roles", JSONArray().apply {
                        p.roles.forEach { r ->
                            put(JSONObject().apply {
                                put("id", r.id); put("name", r.name); put("kind", r.kind.id); put("duty", r.duty)
                                if (r.persona.isNotBlank()) put("persona", r.persona)
                                if (r.preferredModel.isNotBlank()) put("preferredModel", r.preferredModel)
                                if (r.custom) put("custom", true)
                            })
                        }
                    })
                    put("steps", JSONArray().apply { p.steps.forEach { put(it) } })
                })
            }
            o.put("messages", JSONArray().apply {
                s.messages.forEach { m ->
                    put(JSONObject().apply {
                        put("id", m.id)
                        put("fromRole", m.fromRole)
                        m.fromKind?.let { put("fromKind", it.id) }
                        put("toRole", m.toRole)
                        put("content", m.content.take(12000))
                        put("kind", m.kind.name)
                        put("round", m.round)
                        put("time", m.time)
                        if (m.model.isNotBlank()) put("model", m.model)
                        if (m.replyToText.isNotBlank()) {
                            put("replyToSender", m.replyToSender); put("replyToText", m.replyToText)
                        }
                        if (m.reactions.isNotEmpty()) put("reactions", JSONArray().apply { m.reactions.forEach { put(it) } })
                        if (m.unreadCount > 0) put("unreadCount", m.unreadCount)
                        if (m.justReadAt > 0L) put("justReadAt", m.justReadAt)
                        m.artifact?.let { a ->
                            put("artifact", JSONObject().apply {
                                put("name", a.name); put("lang", a.lang); put("code", a.code.take(12000))
                            })
                        }
                        if (m.sources.isNotEmpty()) {
                            put("sources", JSONArray().apply {
                                m.sources.forEach { ws ->
                                    put(JSONObject().apply {
                                        put("n", ws.n); put("title", ws.title); put("url", ws.url); put("snippet", ws.snippet)
                                    })
                                }
                            })
                        }
                    })
                }
            })
            arr.put(o)
        }
        return arr.toString()
    }

    fun decodeSessions(raw: String): List<TeamSession> = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<TeamSession>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val preset = TeamPreset.fromId(o.optString("preset"))
            val customRoles = o.optString("customRoles", "").takeIf { it.isNotBlank() }?.let { decodeRoles(it) }.orEmpty()
            val plan = o.optJSONObject("plan")?.let { p ->
                val roles = mutableListOf<TeamRole>()
                p.optJSONArray("roles")?.let { a ->
                    for (j in 0 until a.length()) {
                        val r = a.optJSONObject(j) ?: continue
                        val kind = TeamRoleKind.fromId(r.optString("kind")) ?: continue
                        roles += TeamRole(
                            r.optString("id").ifBlank { "role-$j" },
                            r.optString("name").ifBlank { kind.label },
                            kind,
                            r.optString("duty"),
                            persona = r.optString("persona"),
                            preferredModel = r.optString("preferredModel"),
                            custom = r.optBoolean("custom", false),
                        )
                    }
                }
                val steps = mutableListOf<String>()
                p.optJSONArray("steps")?.let { a -> for (j in 0 until a.length()) a.optString(j).takeIf { it.isNotBlank() }?.let { steps += it } }
                TeamPlan(p.optString("goal"), preset, roles.ifEmpty { defaultRoles(preset) }, steps, p.optString("directive"))
            }
            val messages = mutableListOf<TeamMessage>()
            o.optJSONArray("messages")?.let { a ->
                for (j in 0 until a.length()) {
                    val m = a.optJSONObject(j) ?: continue
                    val kind = runCatching { TeamMsgKind.valueOf(m.optString("kind", "STATUS")) }.getOrDefault(TeamMsgKind.STATUS)
                    val artifact = m.optJSONObject("artifact")?.let { x ->
                        TeamArtifact(x.optString("name"), x.optString("lang"), x.optString("code"))
                    }
                    val sources = mutableListOf<WebSource>()
                    m.optJSONArray("sources")?.let { sa ->
                        for (k in 0 until sa.length()) {
                            val so = sa.optJSONObject(k) ?: continue
                            sources += WebSource(so.optInt("n"), so.optString("title"), so.optString("url"), so.optString("snippet"))
                        }
                    }
                    messages += TeamMessage(
                        id = m.optLong("id", 0L).takeIf { it > 0L } ?: com.nexus.agent.data.UniqueIds.next(),
                        fromRole = m.optString("fromRole"),
                        fromKind = TeamRoleKind.fromId(m.optString("fromKind")),
                        toRole = m.optString("toRole").ifBlank { BROADCAST },
                        content = m.optString("content"),
                        kind = kind,
                        round = m.optInt("round"),
                        time = m.optLong("time"),
                        artifact = artifact,
                        sources = sources,
                        model = m.optString("model"),
                        replyToSender = m.optString("replyToSender"),
                        replyToText = m.optString("replyToText"),
                        reactions = m.optJSONArray("reactions")?.let { ra -> (0 until ra.length()).mapNotNull { k -> ra.optString(k).takeIf { it.isNotBlank() } } }.orEmpty(),
                        unreadCount = m.optInt("unreadCount", 0).coerceAtLeast(0),
                        justReadAt = m.optLong("justReadAt", 0L),
                    )
                }
            }
            val status = runCatching { TeamStatus.valueOf(o.optString("status", "DONE")) }.getOrDefault(TeamStatus.DONE)
            out += TeamSession(
                id = o.optLong("id"),
                goal = o.optString("goal"),
                preset = preset,
                plan = plan,
                messages = messages,
                status = if (status == TeamStatus.RUNNING) TeamStatus.STOPPED else status,
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
                chatId = o.optLong("chatId", 0L),
                customRoles = customRoles,
                goalUnread = o.optInt("goalUnread", 0).coerceAtLeast(0),
                goalJustReadAt = o.optLong("goalJustReadAt", 0L),
            )
        }
        out.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())
}

// ─────────────────────────── 실행 엔진 ───────────────────────────

/**
 * 1.0.41 — 자동화 협업실 역할별 모델 분산 배정 (순수 로직).
 *
 * 모든 역할이 같은 1순위 모델(Gemini) 하나만 쓰던 문제를 고쳐,
 *  - 역할 분야(기획→LEARNING · 조사→FAST · 작성/개발→WRITING/CODING · 비평→CRITIC) 점수가 높은 모델부터 고르되
 *  - 아직 안 쓴 제공업체 → 아직 안 쓴 모델 → 순환 순으로 서로 다른 AI 를 배정한다
 *  - CRITIC(비평가)은 CREATOR(작성자)와 반드시 다른 모델(가능하면 다른 제공업체)을 쓴다
 */
object TeamRoleModels {
    fun assign(roles: List<TeamRole>, usable: List<ChainItem>, preset: TeamPreset): Map<String, ChainItem> =
        assign(roles, usable) { kind -> TeamFlow.domainFor(kind, preset) }

    fun assign(roles: List<TeamRole>, usable: List<ChainItem>, domainFor: (TeamRoleKind) -> TaskDomain): Map<String, ChainItem> {
        if (roles.isEmpty() || usable.isEmpty()) return emptyMap()
        val usedProviders = mutableSetOf<String>()
        val usedKeys = mutableSetOf<String>()
        val out = LinkedHashMap<String, ChainItem>()
        var creatorModel: ChainItem? = null
        roles.forEachIndexed { index, role ->
            val domain = domainFor(role.kind)
            val ordered = usable.sortedByDescending { ModelSkills.profile(it.providerId, it.modelId).score(domain) }
            // 1.0.45 — 커스텀 역할에 전담 AI 모델(preferredModel)이 지정됐으면 그 모델을 우선 배정한다
            val preferred = role.preferredModel.takeIf { it.isNotBlank() }?.let { key -> usable.firstOrNull { it.key == key } }
            val candidate = preferred ?: when (role.kind) {
                TeamRoleKind.CRITIC -> {
                    val creator = creatorModel
                    // 1) 아직 안 쓴 모델이면서 작성자와 다른 제공업체 → 2) 아직 안 쓴 모델 → 3) 작성자와 다른 제공업체 → 4) 작성자와 다른 모델
                    ordered.firstOrNull { it.key !in usedKeys && (creator == null || (it.key != creator.key && it.providerId != creator.providerId)) }
                        ?: ordered.firstOrNull { it.key !in usedKeys && (creator == null || it.key != creator.key) }
                        ?: ordered.firstOrNull { creator == null || (it.key != creator.key && it.providerId != creator.providerId) }
                        ?: ordered.firstOrNull { creator == null || it.key != creator.key }
                        ?: ordered.first()
                }
                else -> ordered.firstOrNull { it.providerId !in usedProviders }
                    ?: ordered.firstOrNull { it.key !in usedKeys }
                    ?: ordered[index % ordered.size]
            }
            out[role.id] = candidate
            usedProviders += candidate.providerId
            usedKeys += candidate.key
            if (role.kind == TeamRoleKind.CREATOR) creatorModel = candidate
        }
        return out
    }
}

/**
 * 1.0.45 — 자유 자동화 단톡방의 순서 없는 동적 개입 순수 로직.
 *
 * 실제 사람들이 모인 단톡방처럼, 정해진 순서 없이 그때그때 가장 말할 이유가 있는 역할이 끼어들게 한다.
 *  - `@이름` 멘션이 있으면 그 역할이 우선 다음에 말한다.
 *  - 직전 발언이 질문·조사·피드백이면 그에 필요한 역할(조사원·비평가·작성자)이 먼저 받는다.
 *  - 같은 역할이 연달아 말하지 못하게 막고(직전 발언자 제외), 역할별·전체 턴 상한을 넘기면 끝낸다.
 */
object TeamDynamics {
    const val MAX_TURNS = 9
    const val MAX_PER_ROLE = 4
    const val MAX_ATTEMPTS = 24
    const val PASS_TOKEN = "[PASS]"

    /** 글에서 `@역할이름` 으로 부른 역할 이름들을 찾는다 (긴 이름 우선) */
    fun parseMentions(text: String, roles: List<TeamRole>): List<String> {
        if (text.isBlank() || roles.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        roles.sortedByDescending { it.name.length }.forEach { r ->
            val name = r.name.trim()
            if (name.isEmpty()) return@forEach
            val escaped = Regex.escape(name)
            val hit = Regex("@\\s*" + Regex.escape(name.replace(" ", ""))).containsMatchIn(text) ||
                Regex("@" + escaped).containsMatchIn(text) ||
                // @ 없이 이름만 불러도 인식한다 (한국어 조사가 이름 뒤에 붙어도 매치: "수학 선생님한테")
                Regex("(^|\\s)" + escaped).containsMatchIn(text)
            if (hit && name !in out) out += name
        }
        return out
    }

    /** 역할이 할 말이 없어 넘어갔는지 ([PASS] — 대소문자·대괄호 변형 허용) */
    fun wantsPass(reply: String): Boolean {
        val t = reply.trim()
        if (t.isEmpty()) return true
        val bare = t.trim('[', ']', ' ', '\n', '\t', '.', '…')
        return bare.equals("PASS", ignoreCase = true) || t.equals(PASS_TOKEN, ignoreCase = true)
    }

    fun needsResearch(text: String): Boolean =
        listOf("조사", "검색", "찾아", "최신", "자료", "근거", "출처", "리서치", "알아봐").any { text.contains(it) }

    fun needsReview(text: String): Boolean =
        listOf("검토", "비평", "평가", "비판", "리뷰", "어때", "괜찮", "검증", "확인해").any { text.contains(it) }

    fun needsPlan(text: String): Boolean =
        listOf("계획", "기획", "방향", "전략", "정리", "어떻게", "순서", "일정").any { text.contains(it) }

    fun isQuestion(text: String): Boolean =
        text.contains("?") || text.contains("까") || text.contains("해줘") || text.contains("해 줘")

    /** 사용자 말과 역할 이름·성향·임무의 단어가 얼마나 겹치는지 (키워드 매칭 점수) */
    fun keywordScore(text: String, role: TeamRole): Int {
        val corpus = (role.name + " " + role.duty + " " + role.persona).lowercase()
        val words = Regex("[가-힣a-zA-Z]{2,}").findAll(text.lowercase()).map { it.value }.filter { it.length >= 2 }.distinct()
        return words.count { corpus.contains(it) }
    }

    /** 직전 대화를 보고 다음에 말할 역할을 고른다. 말할 사람이 없으면 null(토론 종료) */
    fun nextSpeaker(
        roles: List<TeamRole>,
        messages: List<TeamMessage>,
        lastSpeaker: String,
        turnsTaken: Map<String, Int>,
        maxTurns: Int = MAX_TURNS,
        maxPerRole: Int = MAX_PER_ROLE,
    ): TeamRole? {
        if (roles.isEmpty()) return null
        val total = turnsTaken.values.sum()
        if (total >= maxTurns) return null
        val eligible = roles.filter { (turnsTaken[it.name] ?: 0) < maxPerRole }
        if (eligible.isEmpty()) return null
        val last = messages.lastOrNull { it.kind != TeamMsgKind.STATUS && it.kind != TeamMsgKind.ERROR }
        val lastAiName = last?.takeIf { it.kind != TeamMsgKind.USER }?.fromRole.orEmpty()
        // 같은 역할이 연달아 도배하지 못하게: 직전 발언자(와 PASS 로 말없이 넘어간 역할)를 제외
        val exclude = setOf(lastSpeaker, lastAiName).filter { it.isNotBlank() }.toSet()
        val pool = eligible.filter { it.name !in exclude }
        if (pool.isEmpty()) return null
        fun idx(r: TeamRole): Int = roles.indexOfFirst { it.id == r.id }.coerceAtLeast(0)
        // 최소 발언 횟수 우선, 같으면 턴마다 시작 위치가 돌아가게(사람들이 번갈아 말하는 느낌)
        fun rotate(list: List<TeamRole>): TeamRole? {
            val n = roles.size.coerceAtLeast(1)
            return list.minWithOrNull(
                compareBy<TeamRole>({ turnsTaken[it.name] ?: 0 }, { ((idx(it) - total) % n + n) % n })
            )
        }
        fun firstOf(vararg kinds: TeamRoleKind): TeamRole? {
            for (k in kinds) {
                val hit = rotate(pool.filter { it.kind == k })
                if (hit != null) return hit
            }
            return null
        }
        // 1) 방금 발언에서 누군가를 @멘션했으면 그 역할이 우선 응답
        val mentions = parseMentions(last?.content.orEmpty(), pool)
        if (mentions.isNotEmpty()) {
            pool.firstOrNull { it.name == mentions.first() }?.let { return it }
        }
        if (last == null) return rotate(pool)
        return when (last.kind) {
            TeamMsgKind.USER, TeamMsgKind.DIRECTIVE, TeamMsgKind.PLAN -> {
                if (last.kind == TeamMsgKind.USER) {
                    // 사용자 말의 키워드가 특정 역할(이름·성향·임무)에 뚜렷하게 걸리면 그 역할이 먼저
                    val scored = pool.map { it to keywordScore(last.content, it) }.sortedByDescending { it.second }
                    val top = scored.firstOrNull()
                    if (top != null && top.second >= 2 && (scored.size == 1 || top.second > scored[1].second)) return top.first
                    if (needsResearch(last.content)) firstOf(TeamRoleKind.RESEARCHER)?.let { return it }
                    if (needsReview(last.content)) firstOf(TeamRoleKind.CRITIC)?.let { return it }
                    if (needsPlan(last.content)) firstOf(TeamRoleKind.PLANNER)?.let { return it }
                }
                rotate(pool)
            }
            TeamMsgKind.RESEARCH -> firstOf(TeamRoleKind.CREATOR, TeamRoleKind.PLANNER) ?: rotate(pool)
            TeamMsgKind.DRAFT, TeamMsgKind.REVISION -> {
                // 초안이 나오면 비평가가 먼저 받고, 없으면 다른 역할이 보탠다
                firstOf(TeamRoleKind.CRITIC, TeamRoleKind.RESEARCHER, TeamRoleKind.PLANNER) ?: rotate(pool)
            }
            TeamMsgKind.FEEDBACK -> firstOf(TeamRoleKind.CREATOR, TeamRoleKind.PLANNER, TeamRoleKind.RESEARCHER) ?: rotate(pool)
            TeamMsgKind.TALK -> {
                // 방금 말이 질문이거나 조사·검토를 부탁하는 말이면 그에 맞는 역할이 받는다
                val text = last.content
                if (isQuestion(text) || needsResearch(text) || needsReview(text)) {
                    if (needsResearch(text)) firstOf(TeamRoleKind.RESEARCHER)?.let { return it }
                    if (needsReview(text)) firstOf(TeamRoleKind.CRITIC)?.let { return it }
                }
                rotate(pool)
            }
            TeamMsgKind.FINAL -> null
            else -> rotate(pool)
        }
    }

    /** 자유 단톡방 역할 하나의 시스템 프롬프트 (성향·지시 포함, 할 말 없으면 [PASS]) */
    fun freeTurnSystem(role: TeamRole, roles: List<TeamRole>): String {
        val others = roles.filter { it.id != role.id }.joinToString(", ") { "${it.name}(${it.kind.label})" }
        val persona = role.persona.ifBlank { "정해진 성향 없이 자기 역할에 충실하게 말한다." }
        return """너는 'NOX 자동화 협업실'의 자유 단톡방에 참여한 '${role.name}'이다.
- 담당 임무: ${role.duty}
- 성향·지시: $persona
- 다른 참여자: ${others.ifBlank { "없음" }}
사람들이 모인 단톡방처럼 자연스럽게 대화하라.
- 지금까지의 대화를 읽고, 네 역할에서 할 말이 있으면 150~500자로 말해라. 다른 역할에게 물어볼 게 있으면 @이름 으로 불러라.
- 할 말이 없거나 이미 충분히 다뤄졌으면 다른 말 없이 정확히 [PASS] 라고만 출력하라.
- 같은 말을 반복하지 말고, 자기 관점에서 빠진 점을 보태거나 아이디어를 더해라.
- 코드·문서가 필요하면 완전한 실행 가능한 결과물을 ```lang 펜스 하나에 담아라.
- 앞선 발언에서 이미 정리된 내용이면 짧게 인정하거나 다른 각도만 보태라."""
    }

    /** 자유 단톡방 역할 하나의 사용자 프롬프트 (목표 + 역할 명단 + 최근 대화 + 사용자 지시) */
    fun freeTurnUser(
        goal: String,
        roles: List<TeamRole>,
        role: TeamRole,
        transcript: String,
        userInputs: List<String>,
    ): String {
        val sb = StringBuilder()
        sb.append("목표: ").append(goal).append('\n')
        sb.append("참여자: ").append(roles.joinToString(", ") { "${it.name}(${it.kind.label})" }).append('\n')
        if (transcript.isNotBlank()) sb.append("\n[지금까지의 단톡방 대화]\n").append(transcript.take(4200)).append('\n')
        val inputs = TeamFlow.inputsBlock(userInputs)
        if (inputs.isNotBlank()) sb.append(inputs).append('\n')
        sb.append("\n지금 '${role.name}'으로서 이 대화에 필요한 말을 하라. 할 말이 없으면 [PASS] 라고만 답하라.")
        return sb.toString()
    }
}

class AgentTeamEngine(
    private val llm: suspend (system: String, user: String, maxTokens: Int) -> String,
    private val search: suspend (query: String) -> List<WebSource>,
    private val fetchPage: suspend (url: String) -> String = { "" },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val storage: TeamStorage? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** 1.0.36 — 역할 분야별 강점 모델 호출 (없으면 [llm] 사용) */
    private val llmForDomain: (suspend (TaskDomain, String, String, Int) -> String)? = null,
    /** 1.0.41 — 역할별 배정 모델([prefer]) 로 호출하고 실제 응답 모델명까지 돌려준다 */
    private val llmForRole: (suspend (TaskDomain, String?, String, String, Int) -> TeamLlmReply)? = null,
    /** 1.0.41 — 지금 사용 가능한 모델 목록 (역할별로 서로 다른 AI 배정) */
    private val candidatesFor: ((TaskDomain) -> List<ChainItem>)? = null,
    /** 1.0.36 — 자동화 대화를 같은 대화 목록(ChatSessionStore)에 동기화하는 콜백. 반환값은 저장된 ChatSession id */
    private val historySync: ((TeamSession, Long?) -> Long)? = null,
    /** 1.0.49 — 자동화 실행 중 다른 앱을 열어도 멈추지 않게 포그라운드 서비스를 유지하는 훅 */
    private val onWorkStart: (() -> Unit)? = null,
    private val onWorkStop: (() -> Unit)? = null,
    /** 1.0.75 — 생성된 HTML 을 숨은 WebView 에서 실제 실행해 검증하는 콜백 (단위 테스트에서는 가짜 콜백 주입) */
    private val verifyHtml: (suspend (String) -> SandboxReport)? = null,
    /** 1.0.75 — 실행 스냅샷을 Vision 모델에 보내 시각 검수(판정: PASS/FAIL)를 받는 콜백 */
    private val visionReview: (suspend (goal: String, report: SandboxReport) -> String?)? = null,
    /** 1.0.75 — 실패 교훈 누적 저장소 (ProjectMemory) */
    private val memory: ProjectMemoryStore? = null,
) {
    /** 앱 실제 연결: 모델 라우터 · WebTools 검색 · 파일 저장 · 대화 목록 동기화 */
    constructor(app: NexusApp) : this(
        llm = { system, user, maxTokens -> appTeamLlm(app, system, user, maxTokens, TaskDomain.GENERAL) },
        search = { query -> appTeamSearch(app, query) },
        fetchPage = { url -> appTeamFetch(app, url) },
        scope = app.appScope,
        storage = TeamFileStorage(File(app.filesDir, "nexus_team_sessions.json")),
        llmForDomain = { domain, system, user, maxTokens -> appTeamLlm(app, system, user, maxTokens, domain) },
        llmForRole = { domain, prefer, system, user, maxTokens -> appTeamLlmForRole(app, domain, prefer, system, user, maxTokens) },
        candidatesFor = { domain -> app.router.candidates(domain) },
        historySync = { session, existingId -> appTeamHistorySync(app, session, existingId) },
        // 1.0.75 — 자동화 시작·종료 시 일반 채팅(AgentEngine)의 선톡·타이머를 멈춰 끼어들지 못하게 한다
        onWorkStart = {
            AgentWorkService.start(app, "자동화 작업 중…")
            try { app.agent.onAutomationStarted() } catch (_: Throwable) {}
        },
        onWorkStop = {
            AgentWorkService.stop(app)
            try { app.agent.onAutomationFinished() } catch (_: Throwable) {}
        },
        verifyHtml = { html -> WebSandboxVerifier.run(app, html) },
        visionReview = { goal, report -> appTeamVisionReview(app, goal, report) },
        memory = app.codingMemory,
    )

    private val lock = Any()
    private val idGen = AtomicLong(1)
    private val msgIds = AtomicLong(1)
    private val chatIds = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    // ── 1.0.49 — 방별 협업 작업: 다른 방으로 이동해도 취소하지 않고 배경에서 끝까지 실행한다 ──
    /** 방별 진행 중인 협업 코루틴 */
    private val teamJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    /** 방별 현재 실행 토큰 — 같은 방에서 새 실행이 시작되면 이전 실행의 늦은 갱신을 막는다 */
    private val teamTokens = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    /** 방별 사용자 추가 지시 큐·최근 입력 */
    private val pendingBySession = java.util.concurrent.ConcurrentHashMap<Long, ConcurrentLinkedQueue<String>>()
    private val recentBySession = java.util.concurrent.ConcurrentHashMap<Long, ArrayDeque<String>>()
    /** 사용자가 '중지'를 누른 방 (그 방의 협업만 멈춘다) */
    private val stoppedSessions: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var job: Job? = null
    private val runTokenSeq = AtomicLong(0)
    /** 실행 코루틴이 어느 자동화 세션을 돌리고 있는지 (ThreadLocal + asContextElement) */
    private val runSessionId = ThreadLocal<Long>()
    private val runTokenLocal = ThreadLocal<Long>()

    private fun currentRunSessionId(): Long = runSessionId.get() ?: 0L
    private fun currentRunToken(): Long = runTokenLocal.get() ?: 0L

    /** 1.0.49 — 지금 실행 코루틴이 다루는 방 세션. 사용자가 다른 방을 보고 있어도 원래 방에서 계속 작업한다. */
    private fun runSession(): TeamSession? {
        val sid = currentRunSessionId()
        if (sid == 0L) return _state.value.session
        return _state.value.session?.takeIf { it.id == sid } ?: _sessions.value.firstOrNull { it.id == sid }
    }
    private fun pendingFor(sid: Long): ConcurrentLinkedQueue<String> = pendingBySession.computeIfAbsent(sid) { ConcurrentLinkedQueue() }
    private fun recentFor(sid: Long): ArrayDeque<String> = recentBySession.computeIfAbsent(sid) { ArrayDeque() }

    /** 실행 코루틴에서 불린 상태 갱신이 그 방의 현재 실행과 무관한 늦은 갱신인지 (다른 방으로의 전환은 더 이상 stale 이 아니다) */
    private fun isStaleRunUpdate(): Boolean {
        val runSid = currentRunSessionId()
        if (runSid == 0L) return false // 실행 코루틴 밖(예: updateFreeRoles)
        return currentRunToken() != (teamTokens[runSid] ?: 0L)
    }

    /** 새 실행을 시작하고 그 코루틴에 세션 ID·토큰을 묶는다 (방별로 따로 관리 · 다른 방 작업은 취소하지 않음) */
    private fun launchRun(sessionId: Long, followUp: String?): Job {
        val token = runTokenSeq.incrementAndGet()
        teamTokens[sessionId] = token
        stoppedSessions.remove(sessionId)
        val j = scope.launch(
            runSessionId.asContextElement(sessionId) + runTokenLocal.asContextElement(token)
        ) {
            onWorkStart?.invoke()
            try {
                execute(sessionId, followUp, token)
            } finally {
                onWorkStop?.invoke()
            }
        }
        teamJobs[sessionId] = j
        job = j
        return j
    }

    private val _state = MutableStateFlow(TeamUiState())
    val state: StateFlow<TeamUiState> = _state

    private val _sessions = MutableStateFlow<List<TeamSession>>(emptyList())
    val sessions: StateFlow<List<TeamSession>> = _sessions

    init {
        runCatching {
            val loaded = storage?.load().orEmpty()
            if (loaded.isNotEmpty()) {
                _sessions.value = loaded.sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
                idGen.set((loaded.maxOfOrNull { it.id } ?: 0L) + 1)
                msgIds.set((loaded.flatMap { it.messages }.maxOfOrNull { it.id } ?: 0L) + 1)
            }
        }
    }

    // ── 상태 갱신 도우미 ──
    private fun setProgress(role: String, status: String) {
        if (isStaleRunUpdate()) return
        val runSid = currentRunSessionId()
        // 1.0.49 — 보고 있는 방이 이 실행의 방일 때만 진행 표시를 갱신한다 (배경 방은 저장 목록에만 반영)
        if (runSid != 0L && _state.value.session?.id != runSid) return
        _state.value = _state.value.copy(currentRole = role, currentStatus = status)
    }

    private fun updateSession(f: (TeamSession) -> TeamSession) {
        synchronized(lock) {
            if (isStaleRunUpdate()) return
            val runSid = currentRunSessionId()
            val shown = _state.value.session
            // 1.0.49 — 실행 중인 방이 지금 보고 있지 않아도 저장 목록(_sessions)의 그 방 세션을 갱신한다
            val cur = (if (runSid != 0L) (shown?.takeIf { it.id == runSid } ?: _sessions.value.firstOrNull { it.id == runSid }) else shown) ?: return
            var next = f(cur).copy(updatedAt = clock())
            // 1.0.36 — 모든 모드 대화 목록 통합: 자동화 대화도 같은 ChatSessionStore 에 mode="team" 으로 동기화
            val sync = historySync
            if (sync != null) {
                val prevChatId = chatIds[next.id] ?: next.chatId.takeIf { it > 0L }
                val newId = runCatching { sync(next, prevChatId) }.getOrNull()
                if (newId != null && newId > 0L) {
                    chatIds[next.id] = newId
                    next = next.copy(chatId = newId)
                }
            }
            if (shown != null && shown.id == next.id) {
                _state.value = _state.value.copy(session = next)
            }
            _sessions.value = (_sessions.value.filter { it.id != next.id } + next)
                .sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
        }
    }

    private fun postMsg(
        fromRole: String,
        fromKind: TeamRoleKind?,
        toRole: String,
        content: String,
        kind: TeamMsgKind,
        round: Int,
        artifact: TeamArtifact? = null,
        sources: List<WebSource> = emptyList(),
        model: String = "",
        replyToSender: String = "",
        replyToText: String = "",
        unreadCount: Int = 0,
    ): TeamMessage {
        val msg = TeamMessage(
            id = msgIds.getAndIncrement(),
            fromRole = fromRole,
            fromKind = fromKind,
            toRole = toRole.ifBlank { TeamFlow.BROADCAST },
            content = content.trim(),
            kind = kind,
            round = round,
            time = clock(),
            artifact = artifact,
            sources = sources,
            model = model.trim(),
            replyToSender = replyToSender.trim(),
            replyToText = replyToText.trim(),
            unreadCount = unreadCount.coerceAtLeast(0),
        )
        updateSession { it.copy(messages = (it.messages + msg).takeLast(300)) }
        return msg
    }

    /** 1.0.45 — 이 방의 참여 AI 수 (읽음 숫자 초기값 · 참여자 명단 기준) */
    fun participatingAiCount(session: TeamSession): Int =
        session.plan?.roles?.takeIf { it.isNotEmpty() }?.size
            ?: session.customRoles.takeIf { it.isNotEmpty() }?.size
            ?: TeamFlow.defaultRoles(session.preset).size

    /**
     * 1.0.45 — AI 한 명이 사용자 메시지를 읽을 때마다 미읽음 수를 1 씩 줄인다.
     * 첫 목표 말풍선(goalUnread)과 추가 지시 메시지(TeamMessage.unreadCount) 모두 4 → 3 → 2 → 1 → 0,
     * 0 이 되는 순간 `justReadAt` 을 기록해 `방금 읽음` 을 띄운다.
     */
    private fun markOneAiRead() {
        val now = clock()
        updateSession { s ->
            val nextGoal = ReadReceipts.afterAiRead(s.goalUnread)
            val goalReadAt = if (s.goalUnread > 0 && nextGoal == 0) now else s.goalJustReadAt
            val msgs = s.messages.map { m ->
                if (m.kind == TeamMsgKind.USER && m.unreadCount > 0) {
                    val n = ReadReceipts.afterAiRead(m.unreadCount)
                    m.copy(unreadCount = n, justReadAt = if (n == 0) now else 0L)
                } else m
            }
            s.copy(goalUnread = nextGoal, goalJustReadAt = goalReadAt, messages = msgs)
        }
    }

    /** 1.0.45 — 열려 있는 자유 자동화 세션의 커스텀 역할을 편집한다 (실행 중에는 막는다) */
    fun updateFreeRoles(roles: List<TeamRole>): Boolean {
        if (_state.value.running) return false
        val cur = _state.value.session ?: return false
        if (cur.preset != TeamPreset.FREE) return false
        val clean = TeamFlow.normalizeFreeRoles(roles)
        updateSession { s -> s.copy(customRoles = clean, plan = s.plan?.copy(roles = clean)) }
        persist()
        return true
    }

    private fun persist() {
        runCatching { storage?.save(_sessions.value) }
    }

    private fun takeNewInputs(sid: Long = currentRunSessionId()): List<String> {
        val q = pendingFor(sid)
        val recent = recentFor(sid)
        val fresh = mutableListOf<String>()
        while (true) {
            val v = q.poll() ?: break
            fresh += v
        }
        synchronized(recent) {
            fresh.forEach {
                recent.addLast(it)
                while (recent.size > 6) recent.removeFirst()
            }
        }
        return fresh
    }

    private fun currentInputs(): List<String> {
        val sid = currentRunSessionId().takeIf { it != 0L } ?: (_state.value.session?.id ?: 0L)
        val recent = recentFor(sid)
        return synchronized(recent) { recent.toList() }
    }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        val sid = currentRunSessionId()
        if (sid != 0L && stoppedSessions.contains(sid)) throw CancellationException("협업이 중지되었습니다")
    }

    private suspend fun safeLlm(domain: TaskDomain, system: String, user: String, maxTokens: Int, prefer: String? = null): TeamLlmReply? = try {
        if (llmForRole != null) {
            val reply = llmForRole.invoke(domain, prefer, system, user, maxTokens)
            val clean = Prompt.stripMoodTags(cleanModelText(reply.text))
            if (clean.isNotBlank()) TeamLlmReply(clean, reply.modelLabel) else null
        } else {
            val raw = llmForDomain?.invoke(domain, system, user, maxTokens) ?: llm(system, user, maxTokens)
            val clean = Prompt.stripMoodTags(cleanModelText(raw))
            if (clean.isNotBlank()) TeamLlmReply(clean, "") else null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        postMsg("시스템", null, TeamFlow.BROADCAST, "모델 호출 실패: ${e.message?.take(160) ?: e.javaClass.simpleName}", TeamMsgKind.ERROR, 0)
        null
    }

    // ── 공개 API ──

    /** 1.0.75 — 지금 어느 방이든 자동화 작업이 돌고 있는지 (일반 채팅 선톡 금지 판단용) */
    fun isAnyRunning(): Boolean = _state.value.running || teamJobs.values.any { it.isActive }

    /** 새 자동화 시작. 이미 실행 중이거나 목표가 비면 null. */
    fun start(goal: String, preset: TeamPreset): Job? = start(goal, preset, emptyList())

    /** 새 자동화 시작 + 자유 자동화(TeamPreset.FREE) 사용자 정의 역할 [customRoles] */
    fun start(goal: String, preset: TeamPreset, customRoles: List<TeamRole>): Job? {
        val g = goal.trim()
        if (g.isEmpty() || _state.value.running) return null
        val now = clock()
        val freeRoles = if (preset == TeamPreset.FREE) TeamFlow.normalizeFreeRoles(customRoles) else emptyList()
        val aiCount = if (preset == TeamPreset.FREE) freeRoles.size else TeamFlow.defaultRoles(preset).size
        val session = TeamSession(
            id = idGen.getAndIncrement(), goal = g, preset = preset, createdAt = now, updatedAt = now,
            status = TeamStatus.RUNNING, customRoles = freeRoles,
            // 1.0.45 — 사용자가 보낸 첫 목표 메시지는 참여 AI 수 N 부터 시작해 읽을 때마다 1씩 줄어든다
            goalUnread = ReadReceipts.groupUnreadOnSend(aiCount), goalJustReadAt = 0L,
        )
        pendingBySession.remove(session.id)
        recentBySession.remove(session.id)
        synchronized(lock) {
            val host = freeRoles.firstOrNull()?.name ?: "총괄 기획자"
            _state.value = TeamUiState(
                session = session, running = true,
                currentRole = if (preset == TeamPreset.FREE) host else "총괄 기획자",
                currentStatus = if (preset == TeamPreset.FREE) "자유 단톡방 준비 중…" else "역할을 나누는 중…",
            )
            _sessions.value = (listOf(session) + _sessions.value.filter { it.id != session.id }).take(TeamFlow.MAX_SESSIONS)
        }
        persist()
        return launchRun(session.id, followUp = null)
    }

    /** 1.0.49 — 중지: 지금 보고 있는 방의 협업만 멈춘다. 다른 방에서 배경 실행 중인 협업은 그대로 둔다. */
    fun stop() {
        val cur0 = _state.value.session ?: return
        val sid = cur0.id
        if (!_state.value.running && teamJobs[sid]?.isActive != true) return
        stoppedSessions.add(sid)
        synchronized(lock) {
            val cur = _state.value.session?.takeIf { it.id == sid } ?: _sessions.value.firstOrNull { it.id == sid } ?: return
            if (cur.status == TeamStatus.RUNNING) {
                val msg = TeamMessage(
                    id = msgIds.getAndIncrement(), fromRole = "시스템", fromKind = null, toRole = TeamFlow.BROADCAST,
                    content = "⏹ 사용자가 중지를 눌러 협업을 멈췄어요.", kind = TeamMsgKind.STATUS, round = 0, time = clock(),
                )
                var next = cur.copy(status = TeamStatus.STOPPED, updatedAt = clock(), messages = (cur.messages + msg).takeLast(300))
                val sync = historySync
                if (sync != null) {
                    val prevChatId = chatIds[next.id] ?: next.chatId.takeIf { it > 0L }
                    val newId = runCatching { sync(next, prevChatId) }.getOrNull()
                    if (newId != null && newId > 0L) {
                        chatIds[next.id] = newId
                        next = next.copy(chatId = newId)
                    }
                }
                if (_state.value.session?.id == sid) {
                    _state.value = _state.value.copy(session = next, running = false, currentRole = "", currentStatus = "중지됨", pendingUser = 0)
                }
                _sessions.value = (_sessions.value.filter { it.id != next.id } + next)
                    .sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
            }
        }
        pendingFor(sid).clear()
        teamJobs.remove(sid)?.cancel(CancellationException("사용자가 중지함"))
        persist()
    }

    /**
     * 사용자 피드백·추가 지시.
     *  - 실행 중이면: 팀 대화에 사용자 메시지로 합류하고, 다음 단계의 프롬프트에 바로 반영한다.
     *  - 끝난 세션이면: 새 라운드를 시작해 수정본·최종 결과를 다시 만든다.
     */
    fun submitUser(text: String): Boolean = submitUser(text, "", "")

    /** 1.0.43 — 인용 답장이면 [replyToSender]·[replyToText] 맥락을 함께 전달한다 */
    fun submitUser(text: String, replyToSender: String, replyToText: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val cur = _state.value.session ?: return false
        // 1.0.43 — 인용 답장이면 프롬프트에 [답장 대상: "..."] 맥락을 함께 전달한다
        val promptText = if (replyToText.isNotBlank()) Prompt.replyContextLine(replyToSender, replyToText) + "\n" + t else t
        val round = cur.messages.maxOfOrNull { it.round } ?: 0
        val unread = participatingAiCount(cur)
        if (_state.value.running) {
            pendingFor(cur.id).add(promptText)
            postMsg(TeamFlow.USER_ROLE, null, TeamFlow.BROADCAST, t, TeamMsgKind.USER, round, replyToSender = replyToSender, replyToText = replyToText, unreadCount = unread)
            _state.value = _state.value.copy(pendingUser = pendingFor(cur.id).size, currentStatus = "추가 지시를 반영하는 중…")
            return true
        }
        if (cur.plan == null) {
            // 플랜조차 없이 끝난 세션이면 목표부터 다시
            return start(cur.goal, cur.preset, cur.customRoles) != null
        }
        stoppedSessions.remove(cur.id)
        pendingFor(cur.id).clear()
        postMsg(TeamFlow.USER_ROLE, null, TeamFlow.BROADCAST, t, TeamMsgKind.USER, round + 1, replyToSender = replyToSender, replyToText = replyToText, unreadCount = unread)
        updateSession { it.copy(status = TeamStatus.RUNNING) }
        _state.value = _state.value.copy(running = true, currentRole = "총괄 기획자", currentStatus = "추가 지시를 반영하는 중…", pendingUser = 0)
        launchRun(cur.id, followUp = promptText)
        return true
    }

    /** 1.0.43 — 말풍선을 길게 눌러 붙인 이모지 리액션 추가/제거 (단톡방 메시지) */
    fun toggleReaction(messageId: Long, emoji: String) {
        val e = emoji.trim()
        if (e.isEmpty()) return
        synchronized(lock) {
            val cur = _state.value.session ?: return
            val next = cur.copy(messages = cur.messages.map { m ->
                if (m.id != messageId) m else m.copy(reactions = if (e in m.reactions) m.reactions - e else (m.reactions + e).takeLast(6))
            })
            _state.value = _state.value.copy(session = next)
            _sessions.value = (_sessions.value.filter { it.id != next.id } + next).sortedByDescending { it.updatedAt }
        }
        persist()
    }

    /**
     * 기록에서 이전 세션 열기.
     * 1.0.48 — 실행 중이어도 잠금 없이 다른 자동화 방으로 즉시 전환한다. 진행 중이던 협업은 안전하게 중지되고,
     *          이전 코루틴은 세션·토큰 가드로 새 방 상태를 절대 덮지 않는다.
     */
    fun openSession(id: Long): Boolean {
        val cur = _state.value
        if (cur.session?.id == id) return true // 지금 보고 있는 방을 다시 누른 것이면 그대로
        val s = _sessions.value.firstOrNull { it.id == id } ?: return false
        // 1.0.49 — 다른 방으로 열어도 진행 중인 협업은 취소하지 않는다. 실행 중이면 진행 상태로 보여 준다.
        val active = teamJobs[id]?.isActive == true
        _state.value = TeamUiState(
            session = s, running = active, currentRole = "",
            currentStatus = if (active) "협업 진행 중…" else if (s.status == TeamStatus.DONE) "" else s.status.label,
        )
        return true
    }

    /** 1.0.49 — 실행 중이어도 잠금 없이 빈 새 자동화 방으로 즉시 전환한다. 다른 방의 협업은 취소하지 않고 배경에서 계속된다. */
    fun newSession() {
        _state.value = TeamUiState()
    }

    fun deleteSession(id: Long): Boolean {
        if ((_state.value.running && _state.value.session?.id == id) || teamJobs[id]?.isActive == true) return false
        _sessions.value = _sessions.value.filter { it.id != id }
        if (_state.value.session?.id == id) _state.value = TeamUiState()
        persist()
        return true
    }

    fun clearHistory() {
        if (_state.value.running || teamJobs.values.any { it.isActive }) return
        _sessions.value = emptyList()
        _state.value = TeamUiState()
        persist()
    }

    // ── 실행 본체 ──

    private suspend fun execute(sessionId: Long, followUp: String?, token: Long) {
        var finalStatus = TeamStatus.DONE
        try {
            val initial = _state.value.session?.takeIf { it.id == sessionId }
                ?: _sessions.value.firstOrNull { it.id == sessionId } ?: return
            val goal = initial.goal
            var plan = initial.plan
            if (followUp != null) {
                val recent = recentFor(sessionId)
                synchronized(recent) { if (!recent.contains(followUp)) recent.addLast(followUp) }
            }
            // ── 1.0.45 — 자유 자동화: 사용자가 만든 역할로 순서 없이 사람 단톡방처럼 자유 개입 ──
            if (initial.preset == TeamPreset.FREE) {
                val roles = TeamFlow.normalizeFreeRoles(
                    initial.customRoles.ifEmpty { initial.plan?.roles.orEmpty() }
                )
                val p = initial.plan?.takeIf { it.roles.isNotEmpty() } ?: TeamFlow.freePlan(goal, roles, currentInputs())
                if (initial.plan == null) {
                    updateSession { it.copy(plan = p, customRoles = p.roles) }
                    val host = p.roles.first()
                    postMsg(host.name, host.kind, TeamFlow.BROADCAST, TeamFlow.planSummary(p), TeamMsgKind.PLAN, round = 0)
                    if (p.directive.isNotBlank()) {
                        postMsg(host.name, host.kind, TeamFlow.BROADCAST, p.directive, TeamMsgKind.DIRECTIVE, round = 0)
                    }
                }
                checkActive()
                val baseRound = if (followUp == null) 1 else ((initial.messages.maxOfOrNull { it.round } ?: 1) + 1)
                val host = p.roles.firstOrNull { it.kind == TeamRoleKind.PLANNER } ?: p.roles.first()
                // 첫 목표 직후에는 기획자 지시가 이미 올라왔으므로 같은 역할이 바로 연달아 말하지 않게 한다
                runFreeDiscussion(p, baseRound, initialLastSpeaker = if (followUp == null) host.name else "")
                checkActive()
                runFinal(host, p, baseRound, prefer = host.preferredModel.ifBlank { null })
                // 최종 종합 도중에 사용자 지시가 들어왔으면 자유 토론을 한 번 더 돌린 뒤 다시 종합한다
                var tail = 0
                while (pendingFor(sessionId).isNotEmpty() && tail < 2) {
                    tail++
                    checkActive()
                    runFreeDiscussion(p, baseRound + tail, initialLastSpeaker = "")
                    runFinal(host, p, baseRound + tail, prefer = host.preferredModel.ifBlank { null })
                }
                finalStatus = TeamStatus.DONE
                return
            }
            // ── 1단계: 역할 분담 (Plan) ──
            if (plan == null) {
                setProgress("총괄 기획자", "역할을 나누는 중…")
                // 1.0.41 — 기획 단계부터 역할별 분산 배정 모델(기획자 전용)을 쓴다
                val planAssignment = TeamRoleModels.assign(TeamFlow.defaultRoles(initial.preset), usableModels(), initial.preset)
                val planPrefer = planAssignment[TeamFlow.defaultRoles(initial.preset).first().id]?.key
                val raw = safeLlm(TeamFlow.domainFor(TeamRoleKind.PLANNER, initial.preset), TeamFlow.PLAN_SYSTEM, TeamFlow.planUser(goal, initial.preset, currentInputs()), 1500, prefer = planPrefer)
                plan = if (raw != null) TeamFlow.parsePlan(raw.text, goal, initial.preset) else TeamFlow.defaultPlan(goal, initial.preset)
                updateSession { it.copy(plan = plan) }
                val planner = plan.roles.first { it.kind == TeamRoleKind.PLANNER }
                postMsg(planner.name, planner.kind, TeamFlow.BROADCAST, TeamFlow.planSummary(plan), TeamMsgKind.PLAN, round = 0, model = raw?.modelLabel.orEmpty())
                if (plan.directive.isNotBlank()) {
                    postMsg(planner.name, planner.kind, TeamFlow.BROADCAST, plan.directive, TeamMsgKind.DIRECTIVE, round = 1)
                }
            }
            checkActive()

            val p: TeamPlan = plan ?: TeamFlow.defaultPlan(goal, initial.preset)
            val planner = p.roles.firstOrNull { it.kind == TeamRoleKind.PLANNER } ?: TeamFlow.defaultRoles(p.preset).first()
            val researchers = p.roles.filter { it.kind == TeamRoleKind.RESEARCHER }
            val creators = p.roles.filter { it.kind == TeamRoleKind.CREATOR }
            val critics = p.roles.filter { it.kind == TeamRoleKind.CRITIC }
            // 1.0.41 — 역할마다 서로 다른 AI 모델을 배정한다 (특히 CREATOR 와 CRITIC 은 다른 제공업체/모델)
            val assignments = TeamRoleModels.assign(p.roles, usableModels(), p.preset)

            var round = if (followUp == null) 1 else ((initial.messages.maxOfOrNull { it.round } ?: 1) + 1)
            val baseRound = if (followUp == null) 1 else (initial.messages.maxOfOrNull { it.round } ?: 1) + 1

            // ── 2단계: 협업 라운드 (Collaborate) ──
            //   예: 기획자 지시 → 조사원 웹검색/정리 → 작성자 초안 → 비평가 피드백 → 작성자 수정 반영 → 기획자 최종 종합
            val leadCreator = creators.lastOrNull()

            if (followUp == null) {
                // (1라운드) 자료 조사 → 초안 → 비평
                if (researchers.isNotEmpty()) {
                    for (r in researchers) {
                        checkActive()
                        runResearch(r, p, creators, round, assignments[r.id]?.key)
                    }
                }
                if (creators.isEmpty()) {
                    postMsg(planner.name, planner.kind, TeamFlow.BROADCAST, "작성 역할이 없어 제가 초안을 직접 정리할게요.", TeamMsgKind.STATUS, round)
                }
                val drafts = mutableListOf<TeamMessage>()
                for (c in creators) {
                    checkActive()
                    runCreator(c, p, planner, critics.firstOrNull(), round, revision = false, prefer = assignments[c.id]?.key)?.let { drafts += it }
                }
                if (critics.isNotEmpty() && drafts.isNotEmpty()) {
                    val target = leadCreator ?: planner
                    for (k in critics) {
                        checkActive()
                        runCritic(k, p, target, round, drafts, prefer = assignments[k.id]?.key)
                    }
                }
            } else {
                // 추가 지시에 새 조사가 필요해 보이면 조사원이 다시 검색한다
                if (researchers.isNotEmpty() && currentInputs().any { TeamFlow.needsFreshResearch(it) }) {
                    for (r in researchers) {
                        checkActive()
                        runResearch(r, p, creators, round, assignments[r.id]?.key)
                    }
                }
            }

            // (2라운드) 비평가 피드백·사용자 추가 지시를 반영한 수정본
            var guard = 0
            while (leadCreator != null && guard < TeamFlow.MAX_EXTRA_ROUNDS) {
                val needRevision = guard == 0 && (followUp != null || critics.isNotEmpty() || pendingFor(sessionId).isNotEmpty())
                if (!needRevision) break
                guard++
                checkActive()
                round = if (followUp == null) baseRound + guard else baseRound + guard - 1
                runCreator(leadCreator, p, planner, critics.firstOrNull(), round, revision = true, prefer = assignments[leadCreator.id]?.key)
                if (pendingFor(sessionId).isEmpty()) break
            }

            // ── 3단계: 최종 종합 (기획자) ──
            checkActive()
            runFinal(planner, p, round, prefer = assignments[planner.id]?.key)

            // 최종 호출 도중에 사용자 지시가 들어왔으면 한 번 더 반영
            var tail = 0
            while (pendingFor(sessionId).isNotEmpty() && tail < 2) {
                tail++
                checkActive()
                round++
                if (leadCreator != null) runCreator(leadCreator, p, planner, critics.firstOrNull(), round, revision = true, prefer = assignments[leadCreator.id]?.key)
                runFinal(planner, p, round, prefer = assignments[planner.id]?.key)
            }
            finalStatus = TeamStatus.DONE
        } catch (e: CancellationException) {
            finalStatus = TeamStatus.STOPPED
        } catch (e: Exception) {
            finalStatus = TeamStatus.FAILED
            runCatching {
                postMsg("시스템", null, TeamFlow.BROADCAST, "협업 중 오류가 발생했어요: ${e.message?.take(200) ?: e.javaClass.simpleName}", TeamMsgKind.ERROR, 0)
            }
        } finally {
            // 1.0.49 — 이 실행의 토큰이 아직 이 방의 현재 토큰일 때만 마무리한다.
            //          다른 방으로 이동해도 실행은 계속됐으므로, 보고 있지 않는 방이면 저장 목록·대화 기록에만 반영한다.
            val owner = currentRunToken() == (teamTokens[sessionId] ?: 0L) && currentRunSessionId() == sessionId
            synchronized(lock) {
                val shown = _state.value.session
                val cur = shown?.takeIf { it.id == sessionId } ?: _sessions.value.firstOrNull { it.id == sessionId }
                if (owner && cur != null) {
                    val st = if (stoppedSessions.contains(sessionId) || cur.status == TeamStatus.STOPPED) TeamStatus.STOPPED else finalStatus
                    var next = cur.copy(status = st, updatedAt = clock())
                    val sync = historySync
                    if (sync != null) {
                        val prevChatId = chatIds[next.id] ?: next.chatId.takeIf { it > 0L }
                        val newId = runCatching { sync(next, prevChatId) }.getOrNull()
                        if (newId != null && newId > 0L) {
                            chatIds[next.id] = newId
                            next = next.copy(chatId = newId)
                        }
                    }
                    if (shown != null && shown.id == sessionId) {
                        _state.value = _state.value.copy(
                            session = next, running = false, currentRole = "", currentStatus = st.label,
                            pendingUser = 0,
                        )
                    }
                    _sessions.value = (_sessions.value.filter { it.id != next.id } + next)
                        .sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
                }
            }
            if (owner) {
                teamTokens.remove(sessionId)
                teamJobs.remove(sessionId)
                stoppedSessions.remove(sessionId)
                pendingFor(sessionId).clear()
            }
            persist()
        }
    }

    private fun usableModels(): List<ChainItem> =
        runCatching { candidatesFor?.invoke(TaskDomain.GENERAL) }.getOrNull().orEmpty()

    /**
     * 1.0.45 — 자유 자동화 단톡방 토론 루프.
     * 정해진 순서 없이 [TeamDynamics.nextSpeaker] 가 매 턴 “지금 가장 말할 이유가 있는 역할”을 고른다.
     *  - 각 역할은 자기 성향·지시([TeamRole.persona])에 맞게 말하고, 할 말이 없으면 [PASS] 로 넘어간다.
     *  - 같은 역할이 연달아 말하지 못하게 하고, 전체·역할별 턴 상한을 지킨다.
     *  - 턴이 시작될 때마다 [markOneAiRead] 로 단톡방 미읽음 숫자를 1씩 줄인다.
     */
    private suspend fun runFreeDiscussion(p: TeamPlan, round: Int, initialLastSpeaker: String = "") {
        val roles = p.roles
        if (roles.isEmpty()) return
        val assignments = TeamRoleModels.assign(roles, usableModels(), p.preset)
        val turnsTaken = mutableMapOf<String, Int>()
        val maxTurns = minOf(TeamDynamics.MAX_TURNS, maxOf(4, roles.size * 2 + 1))
        var attempts = 0
        var lastSpeaker = initialLastSpeaker
        while (attempts < TeamDynamics.MAX_ATTEMPTS) {
            checkActive()
            val cur = runSession() ?: return
            val next = TeamDynamics.nextSpeaker(
                roles = roles,
                messages = cur.messages,
                lastSpeaker = lastSpeaker,
                turnsTaken = turnsTaken,
                maxTurns = maxTurns,
                maxPerRole = TeamDynamics.MAX_PER_ROLE,
            ) ?: break
            attempts++
            takeNewInputs()
            setProgress(next.name, "단톡방에서 생각을 정리하는 중…")
            markOneAiRead()
            val prefer = next.preferredModel.takeIf { it.isNotBlank() } ?: assignments[next.id]?.key
            val transcript = TeamFlow.transcriptBlock(runSession()?.messages.orEmpty(), maxChars = 4200)
            val reply = safeLlm(
                TeamFlow.domainFor(next.kind, p.preset),
                TeamDynamics.freeTurnSystem(next, roles),
                TeamDynamics.freeTurnUser(p.goal, roles, next, transcript, currentInputs()),
                4096,
                prefer = prefer,
            )
            checkActive()
            turnsTaken[next.name] = (turnsTaken[next.name] ?: 0) + 1
            lastSpeaker = next.name
            if (reply == null) continue
            if (TeamDynamics.wantsPass(reply.text)) continue
            val existing = (runSession()?.messages.orEmpty()).mapNotNull { it.artifact?.name }
            val artifact = TeamFlow.extractArtifact(reply.text, existing)
            val mention = TeamDynamics.parseMentions(reply.text, roles.filter { it.name != next.name }).firstOrNull()
            postMsg(next.name, next.kind, mention ?: TeamFlow.BROADCAST, reply.text, TeamMsgKind.TALK, round, artifact = artifact, model = reply.modelLabel)
        }
    }

    private suspend fun runResearch(role: TeamRole, plan: TeamPlan, creators: List<TeamRole>, round: Int, prefer: String? = null) {
        takeNewInputs()
        markOneAiRead()
        setProgress(role.name, "웹에서 자료를 찾는 중…")
        val qRaw = safeLlm(TaskDomain.FAST, TeamFlow.SEARCH_QUERY_SYSTEM, TeamFlow.researchQueryUser(plan.goal, role, currentInputs()), 120, prefer = prefer)
        val query = TeamFlow.cleanQuery(qRaw?.text) ?: plan.goal.take(80)
        val hits = try {
            search(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        val pages = hits.take(2).mapNotNull { h ->
            runCatching { fetchPage(h.url) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { h.url to it }
        }
        checkActive()
        setProgress(role.name, "찾은 자료를 정리하는 중…")
        val prior = TeamFlow.transcriptBlock(runSession()?.messages.orEmpty())
        val notes = safeLlm(
            TeamFlow.domainFor(TeamRoleKind.RESEARCHER, plan.preset),
            TeamFlow.RESEARCH_SYSTEM,
            TeamFlow.researchUser(plan.goal, role, hits, pages, prior, currentInputs()),
            2500,
            prefer = prefer,
        )
        checkActive()
        val target = creators.firstOrNull()?.name ?: TeamFlow.BROADCAST
        val content = notes?.text ?: if (hits.isEmpty()) {
            "검색 결과를 찾지 못했어요 (검색어: $query). 다른 각도로 다시 찾아볼게요."
        } else {
            "검색 결과 ${hits.size}건을 찾았어요. " + hits.take(5).joinToString(", ") { it.title }
        }
        postMsg(role.name, role.kind, target, content, TeamMsgKind.RESEARCH, round, sources = hits, model = notes?.modelLabel.orEmpty())
    }

    private suspend fun runCreator(
        role: TeamRole,
        plan: TeamPlan,
        planner: TeamRole,
        critic: TeamRole?,
        round: Int,
        revision: Boolean,
        prefer: String? = null,
    ): TeamMessage? {
        takeNewInputs()
        markOneAiRead()
        setProgress(role.name, if (revision) "피드백을 반영해 다듬는 중…" else "초안을 작성하는 중…")
        val cur = runSession() ?: return null
        val transcript = TeamFlow.transcriptBlock(cur.messages)
        val research = cur.messages.filter { it.kind == TeamMsgKind.RESEARCH }.joinToString("\n\n") { it.content.take(1200) }
        val feedback = cur.messages.filter { it.kind == TeamMsgKind.FEEDBACK }.lastOrNull()?.content.orEmpty()
        val previous = cur.messages
            .filter { it.kind == TeamMsgKind.DRAFT || it.kind == TeamMsgKind.REVISION }
            .lastOrNull { it.fromRole == role.name }?.content.orEmpty()
        fun rules(code: String = ""): String = listOf(CodingRules.block(plan.goal, code), memory?.promptBlock().orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n\n")
        val draft = safeLlm(
            TeamFlow.domainFor(TeamRoleKind.CREATOR, plan.preset),
            TeamFlow.creatorSystem(role, rules()),
            TeamFlow.creatorUser(plan.goal, role, plan, transcript, research, feedback, previous, currentInputs(), revision),
            8192,
            prefer = prefer,
        )
        checkActive()
        if (draft == null) {
            postMsg(role.name, role.kind, critic?.name ?: planner.name, "초안을 만들지 못했어요 (모델 응답 실패).", TeamMsgKind.ERROR, round)
            return null
        }
        val existing = cur.messages.mapNotNull { it.artifact?.name }
        var text = draft.text
        var artifact = TeamFlow.extractArtifact(draft.text, existing)
        var verifyNote = ""
        // 1.0.75 — BUILD 프리셋(또는 3D/게임/시뮬레이션 HTML)은 실제 숨은 WebView 실행 → JS 오류·빈 화면·빈 캔버스 반려
        //          → 개발 AI 자동 수정(최대 3회) → 스냅샷 Vision 시각 검수까지 통과해야 완료 처리한다.
        val html = artifact
        if (html != null && CodingValidator.isHtmlLike(html.code) &&
            (plan.preset == TeamPreset.BUILD || WebSandboxVerifier.isComplexVisual(plan.goal, html.code))
        ) {
            val verifier = verifyHtml
            if (verifier != null) {
                setProgress(role.name, "만든 코드를 숨은 WebView에서 실행해 검증하는 중…")
                val outcome = WebSandboxVerifier.runLoop(
                    initialCode = html.code,
                    goal = plan.goal,
                    maxRounds = WebSandboxVerifier.MAX_ROUNDS,
                    verify = { src -> verifier(src) },
                    visionCheck = { report -> visionReview?.invoke(plan.goal, report) },
                    fix = { code, fb, r ->
                        checkActive()
                        setProgress(role.name, "실행 오류·시각 결함을 고치는 중… ($r/${WebSandboxVerifier.MAX_ROUNDS})")
                        safeLlm(
                            TeamFlow.domainFor(TeamRoleKind.CREATOR, plan.preset),
                            TeamFlow.creatorFixSystem(role, rules(code)),
                            TeamFlow.creatorFixUser(plan.goal, code, fb, r),
                            8192,
                            prefer = prefer,
                        )?.text
                    },
                )
                checkActive()
                outcome.lessons.forEach { memory?.add(it, tag = plan.goal.take(24)) }
                verifyNote = TeamFlow.verificationNote(outcome)
                if (outcome.code != html.code) {
                    text = TeamFlow.replaceCodeInReply(text, outcome.code, "html")
                    artifact = html.copy(code = outcome.code)
                }
            }
        }
        val kind = if (revision) TeamMsgKind.REVISION else TeamMsgKind.DRAFT
        val to = if (revision) planner.name else (critic?.name ?: planner.name)
        val body = if (verifyNote.isBlank()) text else text.trimEnd() + "\n\n" + verifyNote
        return postMsg(role.name, role.kind, to, body, kind, round, artifact = artifact, model = draft.modelLabel)
    }

    private suspend fun runCritic(role: TeamRole, plan: TeamPlan, creator: TeamRole, round: Int, drafts: List<TeamMessage>, prefer: String? = null): String? {
        takeNewInputs()
        markOneAiRead()
        setProgress(role.name, "초안을 검토하는 중…")
        val draftContext = drafts.joinToString("\n\n") { "[${it.fromRole} 초안]\n${it.content.take(4000)}" }
        val fb = safeLlm(TeamFlow.domainFor(TeamRoleKind.CRITIC, plan.preset), TeamFlow.CRITIC_SYSTEM, TeamFlow.criticUser(plan.goal, draftContext, currentInputs()), 1500, prefer = prefer) ?: return null
        checkActive()
        postMsg(role.name, role.kind, creator.name, fb.text, TeamMsgKind.FEEDBACK, round, model = fb.modelLabel)
        return fb.text
    }

    private suspend fun runFinal(planner: TeamRole, plan: TeamPlan, round: Int, prefer: String? = null) {
        takeNewInputs()
        markOneAiRead()
        setProgress(planner.name, "최종 결과를 종합하는 중…")
        val cur = runSession() ?: return
        val transcript = TeamFlow.transcriptBlock(cur.messages.filter { it.kind != TeamMsgKind.USER }, maxChars = 6000)
        val finalSys = if (plan.preset == TeamPreset.BUILD) {
            listOf(TeamFlow.FINAL_SYSTEM, CodingRules.block(plan.goal), memory?.promptBlock().orEmpty())
                .filter { it.isNotBlank() }.joinToString("\n\n")
        } else TeamFlow.FINAL_SYSTEM
        val finalReply = safeLlm(TeamFlow.finalDomain(plan.preset), finalSys, TeamFlow.finalUser(plan.goal, plan, transcript, currentInputs()), 8192, prefer = prefer)
        checkActive()
        val existing = cur.messages.mapNotNull { it.artifact?.name }
        val lastCreatorMsg = cur.messages.lastOrNull { it.kind == TeamMsgKind.REVISION || it.kind == TeamMsgKind.DRAFT }
        if (finalReply != null) {
            val artifact = TeamFlow.extractArtifact(finalReply.text, existing) ?: lastCreatorMsg?.artifact
            postMsg(planner.name, planner.kind, TeamFlow.FINAL_TARGET, finalReply.text, TeamMsgKind.FINAL, round, artifact = artifact, model = finalReply.modelLabel)
        } else if (lastCreatorMsg != null) {
            postMsg(
                planner.name, planner.kind, TeamFlow.FINAL_TARGET,
                "팀이 완성한 결과물이에요. (최종 종합 문장은 모델 응답 실패로 생략했어요)\n\n" + lastCreatorMsg.content,
                TeamMsgKind.FINAL, round, artifact = lastCreatorMsg.artifact, model = lastCreatorMsg.model,
            )
        } else {
            postMsg(planner.name, planner.kind, TeamFlow.FINAL_TARGET, "최종 결과를 만들지 못했어요. 모델 키·한도를 확인한 뒤 다시 시도해 주세요.", TeamMsgKind.ERROR, round)
        }
    }
}

// ─────────────────────────── 앱 연결 ───────────────────────────

private suspend fun appTeamLlm(app: NexusApp, system: String, user: String, maxTokens: Int, domain: TaskDomain = TaskDomain.GENERAL): String {
    val reply = app.router.complete(attemptTimeoutMs = 90_000L, domain = domain) { _ ->
        LlmRequest(system = system, user = user, temperature = 0.5, maxTokens = maxTokens.coerceIn(120, 8192), json = false)
    }
    return Prompt.stripMoodTags(cleanModelText(reply.text))
}

/** 1.0.41 — 역할에 배정된 모델([prefer])로 호출하고 실제 응답 모델명을 함께 돌려준다 */
private suspend fun appTeamLlmForRole(
    app: NexusApp, domain: TaskDomain, prefer: String?, system: String, user: String, maxTokens: Int,
): TeamLlmReply {
    val reply = app.router.complete(prefer = prefer, attemptTimeoutMs = 90_000L, domain = domain) { _ ->
        LlmRequest(system = system, user = user, temperature = 0.5, maxTokens = maxTokens.coerceIn(120, 8192), json = false)
    }
    return TeamLlmReply(Prompt.stripMoodTags(cleanModelText(reply.text)), app.catalog.labelFor(reply.item))
}

/** 1.0.75 — 실행 스냅샷(JPEG)을 Vision 모델(CRITIC 도메인)에 보내 시각 검수 원문을 받는다. Vision 모델·스냅샷이 없으면 null */
private suspend fun appTeamVisionReview(app: NexusApp, goal: String, report: SandboxReport): String? {
    val b64 = report.snapshotJpegB64?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        app.router.complete(
            requireVision = true,
            domain = TaskDomain.CRITIC,
            hedgeAfterMs = 6_000L,
            attemptTimeoutMs = 60_000L,
        ) {
            LlmRequest(
                system = WebSandboxVerifier.visualReviewSystem(app.settings.agentNameOr()),
                user = WebSandboxVerifier.visualReviewUser(goal, report),
                imagesJpegB64 = listOf(b64),
                temperature = 0.2,
                maxTokens = 1200,
                json = false,
            )
        }.text
    }.getOrElse { if (it is CancellationException) throw it; null }
}

/** 1.0.36 — 자동화 세션을 같은 대화 목록(ChatSessionStore)에 mode="team" 으로 동기화한다. */
private fun appTeamHistorySync(app: NexusApp, session: TeamSession, existingId: Long?): Long {
    val fresh = TeamFlow.toChatItems(session, agentName = app.settings.agentNameOr())
    val title = TeamFlow.chatTitle(session.goal)
    val now = session.updatedAt
    val cur = existingId?.let { id -> app.sessionStore.sessions.value.firstOrNull { it.id == id } }
    // 1.0.48 — 자동화 백그라운드 동기화는 대화 내용만 갱신하고 현재 보고 있는 방(activeId)을 절대 탈취하지 않는다
    if (cur != null) {
        app.sessionStore.upsertBackground(cur.copy(title = title, messages = fresh, updatedAt = now, mode = com.nexus.agent.data.ChatSession.MODE_TEAM))
        return cur.id
    }
    val created = app.sessionStore.createBackground(fresh, title = title, now = now, mode = com.nexus.agent.data.ChatSession.MODE_TEAM)
    return created.id
}

private suspend fun appTeamSearch(app: NexusApp, query: String): List<WebSource> {
    val bundle = WebTools.searchSmart(
        app.http, query, 6,
        tavilyKey = app.secure.get(WebTools.KEY_TAVILY),
        braveKey = app.secure.get(WebTools.KEY_BRAVE),
        serperKey = app.secure.get(WebTools.KEY_SERPER),
        serpApiKey = app.secure.get(WebTools.KEY_SERPAPI),
        naverId = app.secure.get(WebTools.KEY_NAVER_ID),
        naverSecret = app.secure.get(WebTools.KEY_NAVER_SECRET),
    )
    return bundle.sources.mapIndexed { i, h -> WebSource(i + 1, h.title, h.url, h.snippet) }
}

private suspend fun appTeamFetch(app: NexusApp, url: String): String {
    val text = runCatching { WebTools.fetch(app.http, url, 1800) }.getOrDefault("")
    if (text.isNotBlank() && !text.startsWith("읽기 실패")) return text
    return runCatching { WebViewFetcher.fetch(app, url, 4000L) }.getOrNull().orEmpty()
}
