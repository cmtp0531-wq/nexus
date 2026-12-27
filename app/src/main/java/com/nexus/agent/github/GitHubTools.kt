package com.nexus.agent.github

import com.nexus.agent.ai.await
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64

/**
 * 1.0.86 — GitHub 전권 에이전트 정책 (순수 Kotlin · 0ms).
 *
 *  - 깃허브 저장소의 코드를 "읽고 → 고치고 → 커밋·푸시 → Actions 빌드 → 릴리스 링크 확인" 까지
 *    태블릿 뒤에서 끝내는 작업인지 판별한다.
 *  - 단순 조회(인기 저장소 찾기 · 저장소 설명)는 LOOKUP, 코드 수정·커밋·빌드·이슈·PR 은 EDIT.
 */
enum class GitHubTask(val label: String) {
    EDIT("GitHub 코드 수정·커밋·빌드"),
    LOOKUP("GitHub 조회"),
    NONE(""),
}

object GitHubPolicy {

    /** 깃허브를 가리키는 말 */
    val REPO_WORDS = listOf(
        "깃허브", "깃헙", "깃허브에", "github", "레포", "레포지토리", "repository", "repo ", "repo에", "저장소",
    )

    /** 코드를 실제로 바꾸거나 빌드하는 동작 */
    val EDIT_VERBS = listOf(
        "커밋", "commit", "푸시", "push", "빌드", "build", "수정", "고쳐", "고치", "fix", "리팩터", "refactor",
        "추가해", "삭제해", "지워", "만들어", "구현", "작성해", "올려", "편집", "패치", "patch", "릴리스", "release",
        "워크플로", "workflow", "액션", "actions", "실행해", "돌려",
    )

    /** 코드·파일을 가리키는 말 (동작과 함께일 때만 편집으로 본다) */
    val CODE_WORDS = listOf(
        "코드", "code", "파일", "file", "버전", "version", "readme", "테스트", "test", "apk", "앱",
        "버그", "오류", "에러", "error", "기능", "화면", "ui",
    )

    /** 수정 없이 보기만 하는 동작 */
    val LOOKUP_VERBS = listOf("찾아", "검색", "보여", "알려", "뭐야", "뭐 있", "목록", "인기", "순위", "조회", "읽어")

    fun mentionsGitHub(goal: String): Boolean {
        val t = goal.lowercase()
        return REPO_WORDS.any { t.contains(it.lowercase()) } || Regex("(?i)\\bgh_[a-z_]+").containsMatchIn(goal)
    }

    /** 이 요청이 GitHub 코드 수정·커밋·빌드 작업인가 (조회·질문은 NONE/LOOKUP) */
    fun classify(goal: String): GitHubTask {
        val g = goal.trim()
        if (g.isEmpty()) return GitHubTask.NONE
        val t = g.lowercase()
        // 도구 이름을 직접 부른 경우
        if (Regex("(?i)\\bgh_(commit_file|dispatch_workflow|run_status|read_file|tree|list_runs|create_pr|create_issue|list_repos)\\b").containsMatchIn(g)) return GitHubTask.EDIT
        if (!mentionsGitHub(g)) return GitHubTask.NONE
        val edit = EDIT_VERBS.any { t.contains(it.lowercase()) }
        val code = CODE_WORDS.any { t.contains(it.lowercase()) }
        if (edit && (code || t.contains("깃허브") || t.contains("github") || t.contains("레포") || t.contains("저장소") || t.contains("repo"))) return GitHubTask.EDIT
        if (LOOKUP_VERBS.any { t.contains(it) }) return GitHubTask.LOOKUP
        return GitHubTask.NONE
    }

    fun isGitHubWork(goal: String): Boolean = classify(goal) == GitHubTask.EDIT

    /** 에이전트 프롬프트에 넣는 GitHub 작업 지시 */
    const val PROMPT_HINT =
        "이 요청은 GitHub 코드 수정·커밋·빌드 작업이다. 화면에 띄우지 않고 도구만으로 뒤에서 끝까지 완주하라: " +
            "① gh_list_repos 또는 gh_tree{repo,branch} 로 저장소·파일 구조를 확인 → ② gh_read_file{repo,path} 로 수정할 파일과 sha 를 읽고 " +
            "→ ③ 고친 전체 파일 내용으로 gh_commit_file{repo,message,branch,files:[{path,content}]} 로 여러 파일도 한 커밋으로 원자적 커밋·푸시 " +
            "(삭제는 delete:true) → ④ gh_list_runs{repo} 로 최신 Actions 실행을 확인하고 gh_dispatch_workflow{repo,workflow:\"build-apk.yml\",ref:\"main\"} 로 빌드를 걸거나 " +
            "gh_run_status{repo,run_id,wait:true} 로 완료까지 기다려 성공·실패와 릴리스 다운로드 링크를 확인하라. " +
            "실패하면 로그 요약을 보고 원인을 고쳐 다시 커밋하라. 마지막에는 커밋 해시·빌드 결과·다운로드 링크만 짧게 보고하라. " +
            "절대 '할 수 없다'고 거절하지 말고, 토큰이 없을 때만 설정 → AI · 연동 → GitHub 연동에 토큰을 넣어 달라고 알려라."

    /** 토큰이 없을 때 안내 문구 */
    const val NO_TOKEN_MESSAGE =
        "GitHub 토큰이 연결돼 있지 않아요. 설정 → AI · 연동 → 'GitHub 연동 (코드 수정 · 커밋 · 빌드)' 에서 GitHub 토큰(PAT)을 넣어 주세요."
}

/** GitHub 파일 하나의 변경 내용 */
data class FileChange(
    val path: String,
    /** 새 내용. null 이면 [delete] 가 true 일 때 삭제, 아니면 [sha] 로 기존 blob 참조 */
    val content: String? = null,
    val delete: Boolean = false,
    val sha: String? = null,
)

data class GitHubFile(val path: String, val sha: String, val content: String, val size: Int)

data class GitHubRun(
    val id: Long, val name: String, val status: String, val conclusion: String,
    val headSha: String, val htmlUrl: String, val createdAt: String,
) {
    val done: Boolean get() = status.lowercase() == "completed"
    val success: Boolean get() = conclusion.lowercase() == "success"
    val icon: String get() = when {
        !done -> "⏳"
        success -> "✅"
        else -> "❌"
    }
}

data class GitHubCommitResult(val sha: String, val treeSha: String, val url: String, val files: Int)

/**
 * 1.0.86 — GitHub REST API v3 전권 에이전트 도구 모음.
 *
 *  - gh_list_repos / gh_tree / gh_read_file : 저장소·파일 트리·파일(내용+sha) 읽기
 *  - gh_commit_file : Git Trees / Commits API 로 **여러 파일을 한 커밋으로 원자적 커밋·푸시**
 *    (ref → base commit → base tree → 새 tree(파일 내용·삭제 포함) → 새 commit → ref PATCH)
 *  - gh_list_runs / gh_run_status / gh_dispatch_workflow : GitHub Actions 빌드 트리거·완료 추적·릴리스 다운로드 링크
 *  - gh_create_issue / gh_create_pr : 이슈·풀 리퀘스트 생성
 *
 *  요청 본문(JSON)을 만드는 순수 함수(blob/tree/commit/ref/dispatch payload, 파서)는 단위 테스트로 검증한다.
 */
object GitHubTools {
    const val API = "https://api.github.com"
    /** 1.0.86 — SecureStore 에 AES-GCM 암호화 저장되는 GitHub 토큰 키 이름 (CloudLogic 계정 동기화 포함) */
    const val KEY_GITHUB_TOKEN = "github_token"
    const val JSON_TYPE = "application/json; charset=utf-8"
    const val UA = "NOX-Android"
    const val DEFAULT_WORKFLOW = "build-apk.yml"
    const val MAX_COMMIT_FILES = 40
    /** 1.0.86 — gh_run_status(wait=true) 폴링 간격 */
    const val POLL_MS = 6_000L

    fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
    fun unb64(s: String): String = String(Base64.getMimeDecoder().decode(s.replace("\n", "").replace("\r", "")), Charsets.UTF_8)

    fun cleanRepo(repo: String): String = repo.trim().trim('/').removeSuffix(".git")

    fun cleanPath(path: String): String = path.trim().replace('\\', '/').trimStart('/')

    fun encodePath(path: String): String =
        cleanPath(path).split('/').filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    fun authHeaders(token: String): Map<String, String> = mapOf(
        "Accept" to "application/vnd.github+json",
        "X-GitHub-Api-Version" to "2022-11-28",
        "User-Agent" to UA,
        "Authorization" to "Bearer ${token.trim()}",
    )

    // ─────────── URL ───────────

    fun userUrl(): String = "$API/user"
    fun reposUrl(limit: Int = 10): String = "$API/user/repos?sort=updated&per_page=${limit.coerceIn(1, 30)}&affiliation=owner,collaborator,organization_member"
    fun searchReposUrl(query: String): String = "$API/search/repositories?q=${URLEncoder.encode(query, "UTF-8")}&sort=updated&per_page=8"
    fun repoUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}"
    fun treeUrl(repo: String, ref: String): String = "$API/repos/${cleanRepo(repo)}/git/trees/${URLEncoder.encode(ref, "UTF-8")}?recursive=1"
    fun contentsUrl(repo: String, path: String, ref: String? = null): String =
        "$API/repos/${cleanRepo(repo)}/contents/${encodePath(path)}" + (ref?.trim()?.takeIf { it.isNotEmpty() }?.let { "?ref=" + URLEncoder.encode(it, "UTF-8") } ?: "")
    fun refUrl(repo: String, branch: String): String = "$API/repos/${cleanRepo(repo)}/git/ref/heads/${encodePath(branch)}"
    fun gitCommitUrl(repo: String, sha: String): String = "$API/repos/${cleanRepo(repo)}/git/commits/$sha"
    fun gitCommitsUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}/git/commits"
    fun gitTreesUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}/git/trees"
    fun refsHeadsUrl(repo: String, branch: String): String = "$API/repos/${cleanRepo(repo)}/git/refs/heads/${encodePath(branch)}"
    fun runsUrl(repo: String, workflow: String? = null, perPage: Int = 5): String =
        if (workflow.isNullOrBlank()) "$API/repos/${cleanRepo(repo)}/actions/runs?per_page=${perPage.coerceIn(1, 20)}"
        else "$API/repos/${cleanRepo(repo)}/actions/workflows/${URLEncoder.encode(workflow.trim(), "UTF-8")}/runs?per_page=${perPage.coerceIn(1, 20)}"
    fun runUrl(repo: String, id: Long): String = "$API/repos/${cleanRepo(repo)}/actions/runs/$id"
    fun runJobsUrl(repo: String, id: Long): String = "$API/repos/${cleanRepo(repo)}/actions/runs/$id/jobs?per_page=20"
    fun dispatchUrl(repo: String, workflow: String): String = "$API/repos/${cleanRepo(repo)}/actions/workflows/${URLEncoder.encode(workflow.trim(), "UTF-8")}/dispatches"
    fun issuesUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}/issues"
    fun pullsUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}/pulls"
    fun latestReleaseUrl(repo: String): String = "$API/repos/${cleanRepo(repo)}/releases/latest"

    // ─────────── 순수 요청 본문 빌더 (단위 테스트 대상) ───────────

    /**
     * 1.0.86 — Git Trees API 본문: base_tree + 변경 파일들.
     *  - content 가 있으면 tree 항목에 inline content(text) 를 그대로 넣어 blob API 호출 없이 한 번에 만든다
     *  - delete 는 sha:null 로 해당 경로를 트리에서 제거한다
     *  - 기존 blob 재사용은 sha 로 참조한다
     */
    fun treePayload(baseTreeSha: String?, changes: List<FileChange>): String {
        val entries = JSONArray()
        changes.forEach { c ->
            val path = cleanPath(c.path)
            if (path.isEmpty()) return@forEach
            val o = JSONObject().put("path", path).put("mode", "100644").put("type", "blob")
            when {
                c.delete -> o.put("sha", JSONObject.NULL)
                c.content != null -> o.put("content", c.content)
                c.sha != null -> o.put("sha", c.sha)
                else -> o.put("content", "")
            }
            entries.put(o)
        }
        val o = JSONObject().put("tree", entries)
        baseTreeSha?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("base_tree", it) }
        return o.toString()
    }

    /** git commit 생성 본문 */
    fun commitPayload(message: String, treeSha: String, parents: List<String>): String {
        val arr = JSONArray()
        parents.map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
        return JSONObject()
            .put("message", message.trim().ifBlank { "NOX: update files" })
            .put("tree", treeSha.trim())
            .put("parents", arr)
            .toString()
    }

    /** 브랜치 ref 를 새 커밋으로 옮기는 PATCH 본문 */
    fun refUpdatePayload(sha: String, force: Boolean = false): String =
        JSONObject().put("sha", sha.trim()).put("force", force).toString()

    /** workflow_dispatch 본문 — ref 는 workflow 가 있는 브랜치(기본 main) */
    fun dispatchPayload(ref: String = "main", inputs: Map<String, String> = emptyMap()): String {
        val o = JSONObject().put("ref", ref.trim().ifBlank { "main" })
        if (inputs.isNotEmpty()) {
            val i = JSONObject()
            inputs.forEach { (k, v) -> if (k.isNotBlank()) i.put(k.trim(), v) }
            o.put("inputs", i)
        }
        return o.toString()
    }

    /** 풀 리퀘스트 생성 본문 */
    fun pullPayload(title: String, head: String, base: String, body: String = "", draft: Boolean = false): String =
        JSONObject()
            .put("title", title.trim().take(256))
            .put("head", head.trim())
            .put("base", base.trim().ifBlank { "main" })
            .put("body", body.trim())
            .put("draft", draft)
            .toString()

    /** 이슈 생성 본문 */
    fun issuePayload(title: String, body: String, labels: List<String> = emptyList()): String {
        val o = JSONObject().put("title", title.trim().take(256)).put("body", body.trim())
        if (labels.isNotEmpty()) {
            val a = JSONArray()
            labels.map { it.trim() }.filter { it.isNotEmpty() }.forEach { a.put(it) }
            o.put("labels", a)
        }
        return o.toString()
    }

    // ─────────── 순수 파서 (단위 테스트 대상) ───────────

    fun parseUser(json: String): String? = runCatching {
        val o = JSONObject(json)
        val login = o.optString("login").trim()
        if (login.isEmpty()) null else "@$login" + (o.optString("name").takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" } ?: "")
    }.getOrNull()

    fun parseRepos(json: String, limit: Int = 10): String = runCatching {
        val trimmed = json.trim()
        val arr: JSONArray = if (trimmed.startsWith("[")) JSONArray(trimmed)
        else JSONObject(trimmed).optJSONArray("items") ?: JSONArray()
        if (arr.length() == 0) return "저장소가 없어요."
        val sb = StringBuilder()
        for (i in 0 until minOf(arr.length(), limit)) {
            val o = arr.optJSONObject(i) ?: continue
            sb.append("- ").append(o.optString("full_name"))
            if (o.optBoolean("private")) sb.append(" (비공개)")
            sb.append(" · 기본 브랜치 ").append(o.optString("default_branch").ifBlank { "main" })
            o.optString("pushed_at").take(10).takeIf { it.isNotBlank() }?.let { sb.append(" · 최근 푸시 ").append(it) }
            sb.append('\n')
        }
        sb.toString().trim()
    }.getOrElse { "저장소 목록을 해석하지 못했어요." }

    /** 트리 JSON → 텍스트 파일 경로 목록 문자열 (최대 [limit]개) */
    fun parseTree(json: String, limit: Int = 200): String = runCatching {
        val o = JSONObject(json)
        val arr = o.optJSONArray("tree") ?: return "파일 트리가 비어 있어요."
        val files = mutableListOf<String>()
        var dirs = 0
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            if (e.optString("type") == "tree") { dirs++; continue }
            val path = e.optString("path")
            if (path.isBlank()) continue
            files += path
        }
        val head = "파일 ${files.size}개 · 폴더 ${dirs}개" + (if (o.optBoolean("truncated")) " (일부 생략)" else "")
        head + "\n" + files.take(limit).joinToString("\n") + (if (files.size > limit) "\n… 외 ${files.size - limit}개" else "")
    }.getOrElse { "트리를 해석하지 못했어요." }

    fun parseContents(json: String): GitHubFile? = runCatching {
        val o = JSONObject(json)
        if (o.optString("type") == "dir") return null
        val enc = o.optString("encoding")
        val raw = o.optString("content")
        val content = if (enc == "base64") unb64(raw) else raw
        GitHubFile(
            path = o.optString("path"),
            sha = o.optString("sha"),
            content = content,
            size = o.optInt("size", content.toByteArray().size),
        )
    }.getOrNull()

    fun parseRefSha(json: String): String? = runCatching {
        JSONObject(json).optJSONObject("object")?.optString("sha")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun parseCommitSha(json: String): String? = runCatching {
        JSONObject(json).optString("sha").takeIf { it.isNotBlank() }
    }.getOrNull()

    /** 커밋 응답(또는 ref 응답)에서 새 커밋 해시 */
    fun parseRefUpdateSha(json: String): String? = runCatching {
        val o = JSONObject(json)
        o.optJSONObject("object")?.optString("sha")?.takeIf { it.isNotBlank() } ?: o.optString("sha").takeIf { it.isNotBlank() }
    }.getOrNull()

    fun parseRuns(json: String): List<GitHubRun> = runCatching {
        val arr = JSONObject(json).optJSONArray("workflow_runs") ?: return emptyList()
        (0 until minOf(arr.length(), 10)).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GitHubRun(
                id = o.optLong("id"),
                name = o.optString("name").ifBlank { o.optString("display_title") },
                status = o.optString("status"),
                conclusion = o.optString("conclusion").takeIf { it != "null" }.orEmpty(),
                headSha = o.optString("head_sha").take(7),
                htmlUrl = o.optString("html_url"),
                createdAt = o.optString("created_at"),
            )
        }
    }.getOrElse { emptyList() }

    fun parseRun(json: String): GitHubRun? = runCatching {
        val o = JSONObject(json)
        val id = o.optLong("id")
        if (id == 0L) return null
        GitHubRun(
            id = id,
            name = o.optString("name").ifBlank { o.optString("display_title") },
            status = o.optString("status"),
            conclusion = o.optString("conclusion").takeIf { it != "null" }.orEmpty(),
            headSha = o.optString("head_sha").take(7),
            htmlUrl = o.optString("html_url"),
            createdAt = o.optString("created_at"),
        )
    }.getOrNull()

    /** 실행 요약 문장 (상태 아이콘 · 결론 · 링크) */
    fun describeRun(run: GitHubRun): String {
        val concl = when (run.conclusion.lowercase()) {
            "success" -> "성공"
            "failure" -> "실패"
            "cancelled" -> "취소됨"
            "in_progress" -> "실행 중"
            "" -> "대기 중"
            else -> run.conclusion
        }
        return "${run.icon} #${run.id} ${run.name} · ${run.status}/${concl} · 커밋 ${run.headSha} · ${run.htmlUrl}"
    }

    /** 워크플로 실행 완료 뒤 릴리스에서 받을 수 있는 APK 다운로드 주소 (저장소의 nexus-latest 릴리스) */
    fun releaseDownloadUrl(repo: String, asset: String = "NEXUS.apk", tag: String = "nexus-latest"): String =
        "https://github.com/${cleanRepo(repo)}/releases/download/$tag/$asset"

    /** 저장소의 최신 릴리스(nexus-latest) 에서 NEXUS.apk 자산 주소. 없으면 기본 고정 주소 */
    fun parseReleaseAsset(json: String, repo: String, asset: String = "NEXUS.apk"): String {
        val url = runCatching {
            val arr = JSONObject(json).optJSONArray("assets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                if (a.optString("name") == asset) return a.optString("browser_download_url", releaseDownloadUrl(repo, asset))
            }
            null
        }.getOrNull()
        return url?.takeIf { it.isNotBlank() } ?: releaseDownloadUrl(repo, asset)
    }

    /** ├ㅡ 실행(잡) 요약: 실패한 스텝 이름까지 보여 준다 */
    fun parseJobsSummary(json: String): String = runCatching {
        val arr = JSONObject(json).optJSONArray("jobs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until minOf(arr.length(), 8)) {
            val j = arr.optJSONObject(i) ?: continue
            sb.append("- ").append(j.optString("name")).append(": ").append(j.optString("status"))
            j.optString("conclusion").takeIf { it.isNotBlank() && it != "null" }?.let { sb.append("/").append(it) }
            sb.append('\n')
            val steps = j.optJSONArray("steps") ?: continue
            for (k in 0 until steps.length()) {
                val s = steps.optJSONObject(k) ?: continue
                val c = s.optString("conclusion")
                if (c == "failure" || c == "cancelled") sb.append("   ❌ ").append(s.optString("name")).append(" (").append(c).append(")\n")
            }
        }
        sb.toString().trim()
    }.getOrElse { "" }

    /** 도구 인자 files 배열 → FileChange 목록 (path + content | delete) */
    fun parseChanges(files: JSONArray?, singlePath: String = "", singleContent: String? = null, singleDelete: Boolean = false): List<FileChange> {
        val out = mutableListOf<FileChange>()
        if (files != null) {
            for (i in 0 until minOf(files.length(), MAX_COMMIT_FILES)) {
                val o = files.optJSONObject(i) ?: continue
                val p = o.optString("path", o.optString("file", ""))
                if (p.isBlank()) continue
                val del = o.optBoolean("delete", false) || o.optBoolean("remove", false)
                val hasContent = o.has("content") && !o.isNull("content")
                out += FileChange(p, content = if (del) null else if (hasContent) o.optString("content") else null, delete = del, sha = o.optString("sha").takeIf { it.isNotBlank() })
            }
        }
        if (singlePath.isNotBlank()) {
            out += FileChange(singlePath, content = if (singleDelete) null else singleContent.orEmpty(), delete = singleDelete)
        }
        return out
    }

    // ─────────── 실제 HTTP 호출 ───────────

    private suspend fun call(http: OkHttpClient, token: String, method: String, url: String, body: String? = null): Pair<Int, String> {
        val rb = Request.Builder().url(url)
        authHeaders(token).forEach { (k, v) -> rb.header(k, v) }
        when (method.uppercase()) {
            "POST" -> rb.post((body ?: "{}").toRequestBody(JSON_TYPE.toMediaType()))
            "PUT" -> rb.put((body ?: "{}").toRequestBody(JSON_TYPE.toMediaType()))
            "PATCH" -> rb.patch((body ?: "{}").toRequestBody(JSON_TYPE.toMediaType()))
            "DELETE" -> rb.delete()
            else -> rb.get()
        }
        return http.newCall(rb.build()).await().use { r -> r.code to r.body?.string().orEmpty() }
    }

    private fun fail(code: Int, text: String, what: String): Nothing =
        throw IllegalStateException("GitHub $what HTTP $code: ${text.take(220)}")

    /** 연결 상태 테스트 — GET /user */
    suspend fun testConnection(http: OkHttpClient, token: String): String {
        if (token.isBlank()) return "토큰 없음"
        val (code, text) = call(http, token, "GET", userUrl())
        if (code !in 200..299) throw IllegalStateException("GitHub 연결 실패 HTTP $code: ${text.take(160)}")
        val who = parseUser(text) ?: "(알 수 없는 계정)"
        return "연결됨: $who"
    }

    suspend fun listRepos(http: OkHttpClient, token: String, query: String = "", limit: Int = 10): String {
        val (code, text) = if (query.isBlank()) call(http, token, "GET", reposUrl(limit))
        else call(http, token, "GET", searchReposUrl(query))
        if (code !in 200..299) fail(code, text, "저장소 목록")
        return parseRepos(text, limit)
    }

    suspend fun defaultBranch(http: OkHttpClient, token: String, repo: String): String {
        val (code, text) = call(http, token, "GET", repoUrl(repo))
        if (code !in 200..299) fail(code, text, "저장소 정보")
        return runCatching { JSONObject(text).optString("default_branch") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "main"
    }

    suspend fun tree(http: OkHttpClient, token: String, repo: String, branch: String? = null, limit: Int = 200): String {
        val ref = branch?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBranch(http, token, repo)
        val (code, text) = call(http, token, "GET", treeUrl(repo, ref))
        if (code !in 200..299) fail(code, text, "파일 트리")
        return "저장소 ${cleanRepo(repo)} @ $ref\n" + parseTree(text, limit)
    }

    /** 파일 읽기 (내용 + sha). 없으면 null */
    suspend fun readFile(http: OkHttpClient, token: String, repo: String, path: String, ref: String? = null): GitHubFile? {
        val (code, text) = call(http, token, "GET", contentsUrl(repo, path, ref))
        if (code == 404) return null
        if (code !in 200..299) fail(code, text, "파일 읽기")
        return parseContents(text)
    }

    /** 브랜치 head 커밋 SHA 조회 (없으면 null) */
    suspend fun headSha(http: OkHttpClient, token: String, repo: String, branch: String): String? {
        val (code, text) = call(http, token, "GET", refUrl(repo, branch))
        if (code == 404) return null
        if (code !in 200..299) fail(code, text, "브랜치 조회")
        return parseRefSha(text)
    }

    /**
     * 1.0.86 — 여러 파일을 **한 커밋으로 원자적 커밋·푸시**.
     *  1) GET ref → head commit sha
     *  2) GET git commit → base tree sha
     *  3) POST git trees (base_tree + 변경 파일 inline content / 삭제는 sha:null) → new tree sha
     *  4) POST git commits (message, tree, parents=[head]) → new commit sha
     *  5) PATCH ref (sha=new commit, force=false) → 브랜치 이동 = 푸시 완료
     */
    suspend fun commitFiles(
        http: OkHttpClient, token: String, repo: String, branchIn: String?, message: String, changes: List<FileChange>,
    ): GitHubCommitResult {
        val clean = cleanRepo(repo)
        if (!clean.contains('/')) throw IllegalStateException("repo 는 owner/repo 형식이어야 합니다.")
        if (changes.isEmpty()) throw IllegalStateException("커밋할 파일 변경이 없습니다.")
        if (changes.size > MAX_COMMIT_FILES) throw IllegalStateException("한 커밋에 ${MAX_COMMIT_FILES}개 파일까지 가능합니다.")
        val branch = branchIn?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBranch(http, token, clean)
        val head = headSha(http, token, clean, branch) ?: throw IllegalStateException("브랜치 '$branch' 를 찾지 못했습니다.")
        val (c1, t1) = call(http, token, "GET", gitCommitUrl(clean, head))
        if (c1 !in 200..299) fail(c1, t1, "기준 커밋")
        val baseTree = runCatching { JSONObject(t1).optJSONObject("tree")?.optString("sha").orEmpty() }.getOrDefault("")
        val (c2, t2) = call(http, token, "POST", gitTreesUrl(clean), treePayload(baseTree, changes))
        if (c2 !in 200..299) fail(c2, t2, "트리 생성")
        val newTree = parseCommitSha(t2) ?: throw IllegalStateException("GitHub 트리 응답에 sha 가 없습니다: ${t2.take(120)}")
        val (c3, t3) = call(http, token, "POST", gitCommitsUrl(clean), commitPayload(message, newTree, listOf(head)))
        if (c3 !in 200..299) fail(c3, t3, "커밋 생성")
        val newCommit = parseCommitSha(t3) ?: throw IllegalStateException("GitHub 커밋 응답에 sha 가 없습니다: ${t3.take(120)}")
        val (c4, t4) = call(http, token, "PATCH", refsHeadsUrl(clean, branch), refUpdatePayload(newCommit))
        if (c4 !in 200..299) fail(c4, t4, "브랜치 푸시")
        val url = "https://github.com/$clean/commit/$newCommit"
        return GitHubCommitResult(newCommit, newTree, url, changes.size)
    }

    suspend fun listRuns(http: OkHttpClient, token: String, repo: String, workflow: String? = null, limit: Int = 5): String {
        val (code, text) = call(http, token, "GET", runsUrl(repo, workflow, limit))
        if (code !in 200..299) fail(code, text, "Actions 목록")
        val runs = parseRuns(text)
        if (runs.isEmpty()) return "GitHub Actions 실행 기록이 없어요."
        return runs.joinToString("\n") { describeRun(it) }
    }

    /** 실행 상태 조회. runId 가 null 이면 최신 실행. wait=true 면 완료까지 폴링(최대 timeoutMs) */
    suspend fun runStatus(
        http: OkHttpClient, token: String, repo: String, runId: Long? = null,
        wait: Boolean = false, timeoutMs: Long = 180_000L, onTick: (String) -> Unit = {},
    ): String {
        var id = runId
        if (id == null) {
            val (code, text) = call(http, token, "GET", runsUrl(repo, null, 1))
            if (code !in 200..299) fail(code, text, "Actions 목록")
            id = parseRuns(text).firstOrNull()?.id ?: return "GitHub Actions 실행 기록이 없어요."
        }
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(0L, 600_000L)
        var last: GitHubRun? = null
        while (true) {
            val (code, text) = call(http, token, "GET", runUrl(repo, id))
            if (code !in 200..299) fail(code, text, "실행 상태")
            val run = parseRun(text) ?: return "실행 #$id 상태를 해석하지 못했어요."
            last = run
            onTick("${describeRun(run)}")
            if (run.done || !wait || System.currentTimeMillis() >= deadline) break
            delay(POLL_MS)
        }
        val sb = StringBuilder(describeRun(last!!))
        runCatching {
            val (jc, jt) = call(http, token, "GET", runJobsUrl(repo, id))
            if (jc in 200..299) parseJobsSummary(jt).takeIf { it.isNotBlank() }?.let { sb.append("\n").append(it) }
        }
        if (last.done && last.success) {
            runCatching {
                val (rc, rt) = call(http, token, "GET", latestReleaseUrl(repo))
                if (rc in 200..299) sb.append("\n릴리스 APK: ").append(parseReleaseAsset(rt, repo))
            }
            if (!sb.contains("릴리스 APK:")) sb.append("\n릴리스 APK: ").append(releaseDownloadUrl(repo))
            sb.append("\n미리보기: https://github.com/${cleanRepo(repo)}/releases/latest")
        } else if (last.done && !last.success) {
            sb.append("\n빌드 실패 — 위 ❌ 스텝을 확인하고 원인을 고쳐 다시 커밋하라.")
        }
        return sb.toString()
    }

    /** GitHub Actions 워크플로 실행 트리거 (workflow_dispatch) */
    suspend fun dispatchWorkflow(
        http: OkHttpClient, token: String, repo: String, workflow: String = DEFAULT_WORKFLOW, ref: String = "main",
        inputs: Map<String, String> = emptyMap(),
    ): String {
        val (code, text) = call(http, token, "POST", dispatchUrl(repo, workflow), dispatchPayload(ref, inputs))
        if (code !in 200..299) fail(code, text, "워크플로 실행")
        return "워크플로 실행 요청 완료: ${cleanRepo(repo)} · $workflow @ $ref (HTTP $code). gh_run_status{repo:\"${cleanRepo(repo)}\",wait:true} 로 완료를 확인하라."
    }

    suspend fun createIssue(http: OkHttpClient, token: String, repo: String, title: String, body: String, labels: List<String> = emptyList()): String {
        val (code, text) = call(http, token, "POST", issuesUrl(repo), issuePayload(title, body, labels))
        if (code !in 200..299) fail(code, text, "이슈 생성")
        val o = runCatching { JSONObject(text) }.getOrNull()
        return "GitHub 이슈 생성 완료 #${o?.optInt("number") ?: 0}: ${title.trim()} · ${o?.optString("html_url").orEmpty()}"
    }

    suspend fun createPr(
        http: OkHttpClient, token: String, repo: String, title: String, head: String, base: String = "main", body: String = "", draft: Boolean = false,
    ): String {
        if (title.isBlank() || head.isBlank()) throw IllegalStateException("PR 제목과 head 브랜치가 필요합니다.")
        val (code, text) = call(http, token, "POST", pullsUrl(repo), pullPayload(title, head, base, body, draft))
        if (code !in 200..299) fail(code, text, "PR 생성")
        val o = runCatching { JSONObject(text) }.getOrNull()
        return "GitHub PR 생성 완료 #${o?.optInt("number") ?: 0}: ${title.trim()} · ${o?.optString("html_url").orEmpty()}"
    }
}
