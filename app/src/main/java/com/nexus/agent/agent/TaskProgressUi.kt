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
}
