package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.TaskDomain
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
            TeamRole("role-0", "총괄 기획자", TeamRoleKind.PLANNER, "목표를 쪼개 팀을 조직하고 실행 순서를 정해 최종 결과를 종합한다."),
            TeamRole("role-1", "조사원", TeamRoleKind.RESEARCHER, "필요한 정보와 최신 자료를 찾아 근거를 모은다."),
            TeamRole("role-2", "실행자", TeamRoleKind.CREATOR, "목표를 실제 결과물(문서·코드·표)로 만든다."),
            TeamRole("role-3", "비평가", TeamRoleKind.CRITIC, "결과물을 검토하고 빠진 점·오류·개선 방향을 피드백한다."),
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

    fun creatorSystem(role: TeamRole): String = """너는 'NOX 자동화 협업실'의 ${role.name}이다. 담당 임무: ${role.duty}
- 사용자의 목표를 실제로 이룰 수 있는 완성도 높은 결과물을 한국어로 작성한다.
- 조사원이 준 자료가 있으면 근거로 활용하고, 없는 사실은 지어내지 않는다.
- 코드·HTML·앱·게임이 필요한 목표면 **하나의 완전한 실행 가능한 파일 전체**를 ```lang 펜스 하나에 담는다. CDN 외 외부 파일 의존 금지, CSS·JS 포함, 모바일 터치 동작 고려.
- 문서·발표·글쓰기 목표면 제목·소제목·목록으로 읽기 쉽게 정리한다.
- 마지막에 동료 비평가와 총괄 기획자가 검토할 수 있게 핵심 요약 1~2줄을 덧붙인다."""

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
            s.plan?.let { p ->
                o.put("plan", JSONObject().apply {
                    put("goal", p.goal)
                    put("preset", p.preset.id)
                    put("directive", p.directive)
                    put("roles", JSONArray().apply {
                        p.roles.forEach { r ->
                            put(JSONObject().apply {
                                put("id", r.id); put("name", r.name); put("kind", r.kind.id); put("duty", r.duty)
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
            val plan = o.optJSONObject("plan")?.let { p ->
                val roles = mutableListOf<TeamRole>()
                p.optJSONArray("roles")?.let { a ->
                    for (j in 0 until a.length()) {
                        val r = a.optJSONObject(j) ?: continue
                        val kind = TeamRoleKind.fromId(r.optString("kind")) ?: continue
                        roles += TeamRole(r.optString("id").ifBlank { "role-$j" }, r.optString("name").ifBlank { kind.label }, kind, r.optString("duty"))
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
                        id = m.optLong("id", j.toLong()),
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
            val candidate = when (role.kind) {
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
    )

    private val lock = Any()
    private val idGen = AtomicLong(1)
    private val msgIds = AtomicLong(1)
    private val pendingInputs = ConcurrentLinkedQueue<String>()
    private val recentInputs = ArrayDeque<String>()
    private val chatIds = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    @Volatile private var stopRequested = false
    @Volatile private var job: Job? = null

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
        _state.value = _state.value.copy(currentRole = role, currentStatus = status)
    }

    private fun updateSession(f: (TeamSession) -> TeamSession) {
        synchronized(lock) {
            val cur = _state.value.session ?: return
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
            _state.value = _state.value.copy(session = next)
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
        )
        updateSession { it.copy(messages = (it.messages + msg).takeLast(300)) }
        return msg
    }

    private fun persist() {
        runCatching { storage?.save(_sessions.value) }
    }

    private fun takeNewInputs(): List<String> = synchronized(recentInputs) {
        val fresh = mutableListOf<String>()
        while (true) {
            val v = pendingInputs.poll() ?: break
            fresh += v
        }
        fresh.forEach {
            recentInputs.addLast(it)
            while (recentInputs.size > 6) recentInputs.removeFirst()
        }
        fresh
    }

    private fun currentInputs(): List<String> = synchronized(recentInputs) { recentInputs.toList() }

    private suspend fun checkActive() {
        if (stopRequested) throw CancellationException("협업이 중지되었습니다")
        currentCoroutineContext().ensureActive()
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

    /** 새 자동화 시작. 이미 실행 중이거나 목표가 비면 null. */
    fun start(goal: String, preset: TeamPreset): Job? {
        val g = goal.trim()
        if (g.isEmpty() || _state.value.running) return null
        stopRequested = false
        pendingInputs.clear()
        synchronized(recentInputs) { recentInputs.clear() }
        val now = clock()
        val session = TeamSession(id = idGen.getAndIncrement(), goal = g, preset = preset, createdAt = now, updatedAt = now, status = TeamStatus.RUNNING)
        synchronized(lock) {
            _state.value = TeamUiState(session = session, running = true, currentRole = "총괄 기획자", currentStatus = "역할을 나누는 중…")
            _sessions.value = (listOf(session) + _sessions.value.filter { it.id != session.id }).take(TeamFlow.MAX_SESSIONS)
        }
        persist()
        val j = scope.launch { execute(session.id, followUp = null) }
        job = j
        return j
    }

    /** 중지 — 실행 중 어느 순간이든 멈추고 세션 상태를 STOPPED 로 남긴다. */
    fun stop() {
        if (!_state.value.running) return
        stopRequested = true
        synchronized(lock) {
            val cur = _state.value.session ?: return
            if (cur.status == TeamStatus.RUNNING) {
                val msg = TeamMessage(
                    id = msgIds.getAndIncrement(), fromRole = "시스템", fromKind = null, toRole = TeamFlow.BROADCAST,
                    content = "⏹ 사용자가 중지를 눌러 협업을 멈췄어요.", kind = TeamMsgKind.STATUS, round = 0, time = clock(),
                )
                val next = cur.copy(status = TeamStatus.STOPPED, updatedAt = clock(), messages = (cur.messages + msg).takeLast(300))
                _state.value = _state.value.copy(session = next, running = false, currentRole = "", currentStatus = "중지됨", pendingUser = 0)
                _sessions.value = (_sessions.value.filter { it.id != next.id } + next)
                    .sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
            }
        }
        pendingInputs.clear()
        job?.cancel()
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
        if (_state.value.running) {
            pendingInputs.add(promptText)
            postMsg(TeamFlow.USER_ROLE, null, TeamFlow.BROADCAST, t, TeamMsgKind.USER, round, replyToSender = replyToSender, replyToText = replyToText)
            _state.value = _state.value.copy(pendingUser = pendingInputs.size, currentStatus = "추가 지시를 반영하는 중…")
            return true
        }
        if (cur.plan == null) {
            // 플랜조차 없이 끝난 세션이면 목표부터 다시
            return start(cur.goal, cur.preset) != null
        }
        stopRequested = false
        pendingInputs.clear()
        postMsg(TeamFlow.USER_ROLE, null, TeamFlow.BROADCAST, t, TeamMsgKind.USER, round + 1, replyToSender = replyToSender, replyToText = replyToText)
        updateSession { it.copy(status = TeamStatus.RUNNING) }
        _state.value = _state.value.copy(running = true, currentRole = "총괄 기획자", currentStatus = "추가 지시를 반영하는 중…", pendingUser = 0)
        val j = scope.launch { execute(cur.id, followUp = promptText) }
        job = j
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

    /** 기록에서 이전 세션 열기 (실행 중에는 막는다) */
    fun openSession(id: Long): Boolean {
        if (_state.value.running) return false
        val s = _sessions.value.firstOrNull { it.id == id } ?: return false
        _state.value = TeamUiState(session = s, running = false, currentRole = "", currentStatus = if (s.status == TeamStatus.DONE) "" else s.status.label)
        return true
    }

    fun newSession() {
        if (_state.value.running) return
        pendingInputs.clear()
        synchronized(recentInputs) { recentInputs.clear() }
        _state.value = TeamUiState()
    }

    fun deleteSession(id: Long): Boolean {
        if (_state.value.running && _state.value.session?.id == id) return false
        _sessions.value = _sessions.value.filter { it.id != id }
        if (_state.value.session?.id == id) _state.value = TeamUiState()
        persist()
        return true
    }

    fun clearHistory() {
        if (_state.value.running) return
        _sessions.value = emptyList()
        _state.value = TeamUiState()
        persist()
    }

    // ── 실행 본체 ──

    private suspend fun execute(sessionId: Long, followUp: String?) {
        var finalStatus = TeamStatus.DONE
        try {
            val initial = _state.value.session?.takeIf { it.id == sessionId }
                ?: _sessions.value.firstOrNull { it.id == sessionId } ?: return
            val goal = initial.goal
            var plan = initial.plan
            if (followUp != null) {
                synchronized(recentInputs) { if (!recentInputs.contains(followUp)) recentInputs.addLast(followUp) }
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
                val needRevision = guard == 0 && (followUp != null || critics.isNotEmpty() || pendingInputs.isNotEmpty())
                if (!needRevision) break
                guard++
                checkActive()
                round = if (followUp == null) baseRound + guard else baseRound + guard - 1
                runCreator(leadCreator, p, planner, critics.firstOrNull(), round, revision = true, prefer = assignments[leadCreator.id]?.key)
                if (pendingInputs.isEmpty()) break
            }

            // ── 3단계: 최종 종합 (기획자) ──
            checkActive()
            runFinal(planner, p, round, prefer = assignments[planner.id]?.key)

            // 최종 호출 도중에 사용자 지시가 들어왔으면 한 번 더 반영
            var tail = 0
            while (pendingInputs.isNotEmpty() && tail < 2) {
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
            synchronized(lock) {
                val cur = _state.value.session
                if (cur != null && cur.id == sessionId) {
                    val st = if (stopRequested || cur.status == TeamStatus.STOPPED) TeamStatus.STOPPED else finalStatus
                    val next = cur.copy(status = st, updatedAt = clock())
                    _state.value = _state.value.copy(
                        session = next, running = false, currentRole = "", currentStatus = st.label,
                        pendingUser = 0,
                    )
                    _sessions.value = (_sessions.value.filter { it.id != next.id } + next)
                        .sortedByDescending { it.updatedAt }.take(TeamFlow.MAX_SESSIONS)
                }
            }
            stopRequested = false
            job = null
            pendingInputs.clear()
            persist()
        }
    }

    private fun usableModels(): List<ChainItem> =
        runCatching { candidatesFor?.invoke(TaskDomain.GENERAL) }.getOrNull().orEmpty()

    private suspend fun runResearch(role: TeamRole, plan: TeamPlan, creators: List<TeamRole>, round: Int, prefer: String? = null) {
        takeNewInputs()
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
        val prior = TeamFlow.transcriptBlock(_state.value.session?.messages.orEmpty())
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
        setProgress(role.name, if (revision) "피드백을 반영해 다듬는 중…" else "초안을 작성하는 중…")
        val cur = _state.value.session ?: return null
        val transcript = TeamFlow.transcriptBlock(cur.messages)
        val research = cur.messages.filter { it.kind == TeamMsgKind.RESEARCH }.joinToString("\n\n") { it.content.take(1200) }
        val feedback = cur.messages.filter { it.kind == TeamMsgKind.FEEDBACK }.lastOrNull()?.content.orEmpty()
        val previous = cur.messages
            .filter { it.kind == TeamMsgKind.DRAFT || it.kind == TeamMsgKind.REVISION }
            .lastOrNull { it.fromRole == role.name }?.content.orEmpty()
        val draft = safeLlm(
            TeamFlow.domainFor(TeamRoleKind.CREATOR, plan.preset),
            TeamFlow.creatorSystem(role),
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
        val artifact = TeamFlow.extractArtifact(draft.text, existing)
        val kind = if (revision) TeamMsgKind.REVISION else TeamMsgKind.DRAFT
        val to = if (revision) planner.name else (critic?.name ?: planner.name)
        return postMsg(role.name, role.kind, to, draft.text, kind, round, artifact = artifact, model = draft.modelLabel)
    }

    private suspend fun runCritic(role: TeamRole, plan: TeamPlan, creator: TeamRole, round: Int, drafts: List<TeamMessage>, prefer: String? = null): String? {
        takeNewInputs()
        setProgress(role.name, "초안을 검토하는 중…")
        val draftContext = drafts.joinToString("\n\n") { "[${it.fromRole} 초안]\n${it.content.take(4000)}" }
        val fb = safeLlm(TeamFlow.domainFor(TeamRoleKind.CRITIC, plan.preset), TeamFlow.CRITIC_SYSTEM, TeamFlow.criticUser(plan.goal, draftContext, currentInputs()), 1500, prefer = prefer) ?: return null
        checkActive()
        postMsg(role.name, role.kind, creator.name, fb.text, TeamMsgKind.FEEDBACK, round, model = fb.modelLabel)
        return fb.text
    }

    private suspend fun runFinal(planner: TeamRole, plan: TeamPlan, round: Int, prefer: String? = null) {
        takeNewInputs()
        setProgress(planner.name, "최종 결과를 종합하는 중…")
        val cur = _state.value.session ?: return
        val transcript = TeamFlow.transcriptBlock(cur.messages.filter { it.kind != TeamMsgKind.USER }, maxChars = 6000)
        val finalReply = safeLlm(TeamFlow.finalDomain(plan.preset), TeamFlow.FINAL_SYSTEM, TeamFlow.finalUser(plan.goal, plan, transcript, currentInputs()), 8192, prefer = prefer)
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

/** 1.0.36 — 자동화 세션을 같은 대화 목록(ChatSessionStore)에 mode="team" 으로 동기화한다. */
private fun appTeamHistorySync(app: NexusApp, session: TeamSession, existingId: Long?): Long {
    val fresh = TeamFlow.toChatItems(session, agentName = app.settings.agentNameOr())
    val title = TeamFlow.chatTitle(session.goal)
    val now = session.updatedAt
    val cur = existingId?.let { id -> app.sessionStore.sessions.value.firstOrNull { it.id == id } }
    if (cur != null) {
        app.sessionStore.upsert(cur.copy(title = title, messages = fresh, updatedAt = now, mode = com.nexus.agent.data.ChatSession.MODE_TEAM))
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
