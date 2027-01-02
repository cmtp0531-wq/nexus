package com.nexus.agent.agent

import org.json.JSONObject

/**
 * 1.0.96 — 피클 스타일 실시간 작업 진행 카드의 순수 로직 (단위 테스트 대상).
 *
 *  사용자 제보: "이럴때 빠른 ai로 알았어. 3d씬 만들고 영상녹화해줄게 말하고 피클처럼 무슨 작업 진행중 10:01초 지남 이런거.
 *              이거 클릭하는중 이거 하는중 이렇게 뜨게 하고 피클처럼"
 *
 *  - [taskTitle] : 진행 카드 제목을 내부 설계 장문(예: "상태는 Terrain(heightmap), Player(position,velocity)…") 대신
 *                  깔끔한 사용자 친화 작업명(35자 이내)으로 보여 준다.
 *  - [elapsedLabel] : startedAt 기준 실시간 경과 시간 — "0:12 지남" · "10:01 지남".
 *  - [actionStatus] / [currentAction] : 지금 실행 중인 구체적 행동 한 줄 — "'편집' 클릭 중…", "아키텍처 설계 중…",
 *                  "코드 작성 중…", "웹페이지 확인 중…".
 */
object TaskProgressUi {

    /** 진행 카드 제목 최대 글자 수 (초과하면 말줄임) */
    const val TITLE_MAX_CHARS = 35
    const val DEFAULT_TITLE = "작업 진행"

    /** 목표·요약에서 진행 카드에 보여 줄 깔끔한 사용자 친화 작업명을 만든다 (≤35자). */
    fun taskTitle(goal: String, summary: String = "", fallback: String = DEFAULT_TITLE): String {
        val raw = summary.trim().ifBlank { goal.trim() }
        val one = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            .replace(Regex("\\s+"), " ").trim()
        if (one.isEmpty()) return fallback
        val low = (goal + " " + one).lowercase()
        val friendly = when {
            (low.contains("깃허브") || low.contains("github")) && low.contains("apk") -> "GitHub 최신 APK 확인"
            low.contains("깃허브") || low.contains("github") -> "GitHub 작업"
            else -> one
        }
        return if (friendly.length <= TITLE_MAX_CHARS) friendly
        else friendly.take(TITLE_MAX_CHARS - 1).trimEnd() + "…"
    }

    /** 실시간 경과 시간 라벨 — 0:12 지남 · 10:01 지남 (startedAt 기준 · 1초마다 갱신해 표시) */
    fun elapsedLabel(startedAtMs: Long, nowMs: Long): String {
        if (startedAtMs <= 0L) return ""
        val sec = (nowMs - startedAtMs).coerceAtLeast(0L) / 1000L
        val m = sec / 60L
        val s = sec % 60L
        return "$m:${s.toString().padStart(2, '0')} 지남"
    }

    /**
     * 지금 실행하는 행동(도구 이름 + 인자)을 진행 카드의 현재 상태 한 줄로 바꾼다.
     * 예: click{"text":"편집"} → "'편집' 클릭 중…" · fetch_page → "웹페이지 확인 중…"
     */
    fun actionStatus(actionName: String, args: JSONObject = JSONObject()): String {
        fun arg(vararg keys: String): String = keys.firstNotNullOfOrNull { k ->
            if (args.has(k)) args.optString(k).trim().takeIf { it.isNotEmpty() && it != "null" } else null
        }.orEmpty()
        fun short(s: String): String = s.replace(Regex("\\s+"), " ").trim().take(14)
        return when (actionName) {
            "click" -> short(arg("text", "label", "hint", "target")).let { if (it.isNotBlank()) "'$it' 클릭 중…" else "화면 항목 클릭 중…" }
            "long_click" -> short(arg("text", "label", "hint", "target")).let { if (it.isNotBlank()) "'$it' 길게 누르는 중…" else "길게 누르는 중…" }
            "tap" -> {
                val x = arg("x"); val y = arg("y")
                if (x.isNotBlank() && y.isNotBlank()) "화면 ($x, $y) 탭 중…" else "화면 탭 중…"
            }
            "type", "paste_text", "set_text" -> "텍스트 입력 중…"
            "scroll" -> "스크롤 중…"
            "swipe" -> "스와이프 중…"
            "open_app" -> short(arg("name", "app", "package")).let { if (it.isNotBlank()) "'$it' 여는 중…" else "앱 여는 중…" }
            "list_apps" -> short(arg("query", "q", "name", "filter")).let { if (it.isNotBlank()) "'$it' 설치 앱 목록 확인 중…" else "설치 앱 목록 확인 중…" }
            "open_url", "web_open" -> "페이지 여는 중…"
            "search_web" -> "웹 검색 중…"
            "fetch_page", "web_task", "web_map", "web_click", "web_type", "web_scroll", "web_eval", "web_read", "web_find", "web_screenshot", "background_web" -> "웹페이지 확인 중…"
            "download_file" -> short(arg("name", "filename", "file")).let { if (it.isNotBlank()) "'$it' 내려받는 중…" else "파일 내려받는 중…" }
            "attach_file" -> "파일 준비하는 중…"
            "save_pdf", "save_docx", "save_file" -> "문서 만드는 중…"
            "read_file", "list_files", "read_calendar", "read_notifications" -> "내용 확인 중…"
            "mkdir" -> short(arg("path", "folder", "dir", "name")).let { if (it.isNotBlank()) "'$it' 폴더 만드는 중…" else "폴더 만드는 중…" }
            "move_file" -> arg("from", "src", "source", "path").substringAfterLast('/').replace(Regex("\\s+"), " ").trim().take(14).let { if (it.isNotBlank()) "'$it' 옮기는 중…" else "파일 옮기는 중…" }
            "rename_file" -> arg("path", "file", "from").substringAfterLast('/').replace(Regex("\\s+"), " ").trim().take(14).let { if (it.isNotBlank()) "'$it' 이름 바꾸는 중…" else "파일 이름 바꾸는 중…" }
            "remember" -> "기억 저장 중…"
            "wait" -> "잠시 기다리는 중…"
            "back" -> "뒤로 가는 중…"
            "home" -> "홈으로 가는 중…"
            "recents" -> "최근 앱 여는 중…"
            "notifications" -> "알림 여는 중…"
            "key" -> "키 입력 중…"
            else -> when {
                actionName.startsWith("gh_") -> if (actionName == "gh_commit_file") "GitHub 커밋 중…" else "GitHub 확인 중…"
                actionName.startsWith("web_") -> "웹페이지 확인 중…"
                else -> "작업 실행 중…"
            }
        }
    }

    /**
     * 1.0.120 — 상단 진행 배너 한 줄: `[단계 2/3] 제목 · 메모 4건` (이모티콘 0개 · 1.0.117 체크리스트의 ACTIVE 단계 기준).
     */
    fun bannerText(stepId: Int, total: Int, title: String, notesCount: Int): String {
        val t = title.replace(Regex("\\s+"), " ").trim().ifBlank { DEFAULT_TITLE }.let {
            if (it.length > 40) it.take(39).trimEnd() + "…" else it
        }
        return "[단계 $stepId/$total] $t · 메모 ${notesCount}건"
    }

    /**
     * 진행 카드의 현재 상태 줄 — "1. 아키텍처 설계 중…" 처럼 코딩 단계 번호가 붙은 문구는 번호를 떼고
     * 이미 "…중" 으로 끝나면 그대로, 아니면 "… 중…" 을 붙여 한 줄로 정리한다.
     */
    fun currentAction(status: String, running: Boolean): String {
        val s = status.trim()
        if (!running) return s
        if (s.isBlank()) return "다음 동작 준비 중…"
        val cleaned = s.replace(Regex("^\\d+\\.\\s*"), "").trim()
        if (cleaned.isEmpty()) return "다음 동작 준비 중…"
        return when {
            cleaned.endsWith("…") || cleaned.endsWith("...") -> cleaned
            cleaned.endsWith("중") || cleaned.endsWith("하는중") -> "$cleaned…"
            else -> "$cleaned 중…"
        }
    }

    // ─────────── 1.0.126 — 하단 유리구슬 두 줄 역할 엄격 분리 (순수 함수 · 단위 테스트 대상) ───────────

    /** 오버레이 줄 최대 글자 수 (윗줄 동작 · 아랫줄 모델) */
    const val OVERLAY_ACTION_MAX_CHARS = 24
    const val OVERLAY_MODEL_MAX_CHARS = 24

    /** 모델 전환·한도·폴백·재시도 관련 상태 문구를 판별하는 키워드 (아랫줄 전용) */
    val MODEL_STATUS_WORDS = listOf(
        "모델", "전환", "429", "한도", "폴백", "재시도", "할당량", "쿼터", "quota", "rate limit", "fallback", "rotat", "switch",
    )

    /** 진짜 행동 문구 꼬리 — 이런 문구가 있으면 모델 상태가 아니라 동작이다 (예: "'모델' 클릭 중") */
    private val ACTION_TEXT_MARKERS = listOf(
        "클릭 중", "누르는 중", "탭 중", "입력 중", "스크롤 중", "여는 중", "기다리는 중", "스와이프 중", "저장 중", "내려받는 중", "확인 중", "분석 중",
    )

    /** 오버레이 두 줄(윗줄 동작 · 아랫줄 모델/모델 상태) */
    data class OverlayLines(val action: String, val model: String)

    private fun ovTruncate(s: String, max: Int): String =
        if (s.length <= max) s else s.take((max - 1).coerceAtLeast(1)).trimEnd() + "…"

    /** 모델 전환·한도·폴백·재시도 같은 **모델 상태 문구**인가 (아랫줄 modelLabel 에만 반영해야 할 문구) */
    fun isModelStatusText(status: String): Boolean {
        val s = status.replace(Regex("\\s+"), " ").trim()
        if (s.isEmpty()) return false
        val low = s.lowercase()
        if (MODEL_STATUS_WORDS.none { low.contains(it) }) return false
        return ACTION_TEXT_MARKERS.none { s.contains(it) }
    }

    /**
     * 1.0.126 — 오버레이 상태를 두 줄로 엄격 분리한다 (순수 필터).
     *  - 윗줄 `action`: 실제 행동만 (`'검색' 클릭 중`, `입력 중`, `화면 분석 중`, `대기 중` …).
     *  - 아랫줄 `model`: 현재 모델명 및 `모델 전환 → …` · `한도 폴백 중` 같은 모델 상태 문구.
     *  - [status] 가 모델 전환·한도·폴백·429·재시도 문구면 윗줄을 덮어쓰지 않고 [lastAction] 을 유지하며,
     *    그 문구는 아랫줄에만 넣는다.
     */
    fun splitOverlayStatus(status: String, model: String, lastAction: String): OverlayLines {
        val s = status.replace(Regex("\\s+"), " ").trim().trimEnd('…', '.', ' ').trim()
        val modelId = model.trim()
        if (isModelStatusText(s)) {
            val kept = lastAction.replace(Regex("\\s+"), " ").trim().trimEnd('…', '.', ' ').trim()
                .ifBlank { "화면 분석 중" }
            val note = when {
                s.contains("전환") && !s.contains("→") && !s.startsWith("모델") -> "모델 전환 → $s"
                s.contains("한도") && !s.contains("폴백") && !s.contains("전환") -> "한도 폴백 중 · $s"
                else -> s
            }
            return OverlayLines(
                action = ovTruncate(kept, OVERLAY_ACTION_MAX_CHARS),
                model = ovTruncate(note, OVERLAY_MODEL_MAX_CHARS),
            )
        }
        return OverlayLines(
            action = ovTruncate(s.ifBlank { "화면 분석 중" }, OVERLAY_ACTION_MAX_CHARS),
            model = ovTruncate(modelId.ifBlank { "모델 준비 중" }, OVERLAY_MODEL_MAX_CHARS),
        )
    }
}
