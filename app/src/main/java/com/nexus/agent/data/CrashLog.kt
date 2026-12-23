package com.nexus.agent.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.46 — 앱 강제 종료(크래시) 원인 추적용 마지막 크래시 기록.
 *
 * 전역 `UncaughtExceptionHandler` 와 `appScope` 의 `CoroutineExceptionHandler` 가
 * 여기에 시각·종류·스레드·전체 스택트레이스를 남긴다. 저장 위치는 `filesDir/last_crash.txt`.
 *
 * 1.0.50 — 자바 크래시 로그가 비어 있어도 OS 가 프로세스를 강제로 죽인 이유를 볼 수 있게
 * Android 11(API 30)+ `ActivityManager.getHistoricalProcessExitReasons()` 의 최근 기록(최대 5건)을
 * 함께 정리한다 (REASON_CRASH · REASON_CRASH_NATIVE · REASON_ANR · REASON_LOW_MEMORY ·
 * REASON_EXCESSIVE_RESOURCE_USAGE · REASON_OTHER 등 + description).
 */
object CrashLog {
    const val FILE_NAME = "last_crash.txt"
    const val MAX_CHARS = 20_000
    const val EXIT_HISTORY_MAX = 5

    /**
     * 1.0.56 — 보안: 크래시 로그·리포트에 API 키·토큰·인증 헤더가 평문으로 남지 않게 가린다.
     *  - sk-… (OpenAI 계열) · AIza… (Google) · ghp_/gho_/ghu_/ghs_/github_pat_… (GitHub) · xoxb-/xoxp-… (Slack)
     *  - ya29.… (Google OAuth) · ntn_/secret_… (Notion) · Bearer … 헤더
     */
    fun maskSecrets(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        SECRET_PATTERNS.forEach { (regex, keep) ->
            out = regex.replace(out) { m ->
                val v = m.value
                if (keep > 0 && v.length > keep + 2) v.take(keep) + "••••[MASKED]" else "••••[MASKED]"
            }
        }
        return out
    }

    private val SECRET_PATTERNS: List<Pair<Regex, Int>> = listOf(
        Regex("Bearer\\s+[A-Za-z0-9._~+/=-]{8,}") to 0,
        Regex("sk-[A-Za-z0-9_-]{12,}") to 3,
        Regex("AIza[0-9A-Za-z_-]{20,}") to 4,
        Regex("(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{16,}") to 4,
        Regex("github_pat_[A-Za-z0-9_]{16,}") to 0,
        Regex("xox[baprs]-[A-Za-z0-9-]{10,}") to 0,
        Regex("ya29\\.[A-Za-z0-9._-]{12,}") to 5,
        Regex("ntn_[A-Za-z0-9_]{12,}") to 4,
        Regex("secret_[A-Za-z0-9]{16,}") to 0,
    )

    /** 사람이 읽기 좋은 한 덩어리 텍스트로 포맷한다 (순수 함수 · 단위 테스트 대상) */
    fun format(kind: String, t: Throwable, now: Long = System.currentTimeMillis(), threadName: String = Thread.currentThread().name): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(Date(now))
        val body = buildString {
            append("=== NOX crash ===\n")
            append("time: ").append(time).append('\n')
            append("kind: ").append(kind).append('\n')
            append("thread: ").append(threadName).append('\n')
            append("error: ").append(t.javaClass.name).append(": ").append(t.message.orEmpty()).append('\n')
            append(t.stackTraceToString())
        }
        val masked = maskSecrets(body)
        return if (masked.length > MAX_CHARS) masked.take(MAX_CHARS) else masked
    }

    /** filesDir/last_crash.txt 에 덮어쓴다 (실패해도 절대 앱을 죽이지 않는다) */
    fun write(dir: File, text: String): Boolean = runCatching {
        if (!dir.exists()) dir.mkdirs()
        File(dir, FILE_NAME).writeText(text)
        true
    }.getOrDefault(false)

    fun read(dir: File): String = runCatching {
        val f = File(dir, FILE_NAME)
        if (f.isFile) f.readText() else ""
    }.getOrDefault("")

    // ─────────── 1.0.50 — OS 강제 종료 사유 (ApplicationExitInfo) ───────────

    /** OS 가 프로세스를 강제 종료한 이유 한 건 — Android ApplicationExitInfo 의 순수 사본 (단위 테스트 대상) */
    data class ExitInfo(
        val timestamp: Long,
        val reason: Int,
        val description: String = "",
        val status: Int = 0,
        val importance: Int = 0,
        val processName: String = "",
    )

    /** ApplicationExitInfo.reason 상수 → 사람이 읽는 이름 */
    fun reasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_UNKNOWN -> "REASON_UNKNOWN (알 수 없음)"
        ApplicationExitInfo.REASON_EXIT_SELF -> "REASON_EXIT_SELF (스스로 정상 종료)"
        ApplicationExitInfo.REASON_SIGNALED -> "REASON_SIGNALED (시그널)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "REASON_LOW_MEMORY (메모리 부족)"
        ApplicationExitInfo.REASON_CRASH -> "REASON_CRASH (앱 크래시)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "REASON_CRASH_NATIVE (네이티브 크래시)"
        ApplicationExitInfo.REASON_ANR -> "REASON_ANR (응답 없음)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "REASON_INITIALIZATION_FAILURE (초기화 실패)"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "REASON_PERMISSION_CHANGE (권한 변경)"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "REASON_EXCESSIVE_RESOURCE_USAGE (자원 과다 사용)"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "REASON_USER_REQUESTED (사용자 요청)"
        ApplicationExitInfo.REASON_USER_STOPPED -> "REASON_USER_STOPPED (사용자 강제 중지)"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "REASON_DEPENDENCY_DIED (의존 서비스 종료)"
        ApplicationExitInfo.REASON_FREEZER -> "REASON_FREEZER (프리저)"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "REASON_PACKAGE_STATE_CHANGE (패키지 상태 변경)"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "REASON_PACKAGE_UPDATED (앱 업데이트)"
        ApplicationExitInfo.REASON_OTHER -> "REASON_OTHER (기타 OS 강제 종료)"
        else -> "REASON_$reason"
    }

    /** 최근 OS 강제 종료 기록을 사람이 읽는 텍스트로 정리한다 (최신순 · 순수 함수) */
    fun formatExitReasons(list: List<ExitInfo>): String {
        if (list.isEmpty()) return ""
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA)
        val body = buildString {
            append("=== OS 강제 종료 기록 (최근 ${list.size}건) ===\n")
            list.sortedByDescending { it.timestamp }.forEach { e ->
                append("- ").append(fmt.format(Date(e.timestamp))).append(" · ").append(reasonLabel(e.reason))
                if (e.status != 0) append(" · status=").append(e.status)
                if (e.importance != 0) append(" · importance=").append(e.importance)
                if (e.processName.isNotBlank()) append(" · ").append(e.processName)
                append('\n')
                if (e.description.isNotBlank()) {
                    append("  ").append(e.description.trim().replace("\n", " ").take(400)).append('\n')
                }
            }
        }.trimEnd()
        return if (body.length > MAX_CHARS) body.take(MAX_CHARS) else body
    }

    /** Android 11(API 30)+ ActivityManager 에서 최근 프로세스 강제 종료 기록(최대 [max]건)을 읽어 텍스트로 돌려준다 */
    fun readSystemExitReasons(context: Context, max: Int = EXIT_HISTORY_MAX): String = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        val am = context.getSystemService(ActivityManager::class.java) ?: return ""
        val list = am.getHistoricalProcessExitReasons(context.packageName, 0, max) ?: return ""
        val infos = list.map { e ->
            ExitInfo(
                timestamp = e.timestamp,
                reason = e.reason,
                description = runCatching { e.description }.getOrDefault("").orEmpty(),
                status = runCatching { e.status }.getOrDefault(0),
                importance = runCatching { e.importance }.getOrDefault(0),
                processName = runCatching { e.processName }.getOrDefault("").orEmpty(),
            )
        }
        formatExitReasons(infos)
    }.getOrDefault("")

    /** last_crash.txt + OS 강제 종료 기록을 하나로 합친 리포트 (설정 크래시 로그 뷰어용) */
    fun combinedReport(dir: File, context: Context? = null): String {
        val parts = ArrayList<String>()
        val fileText = read(dir)
        if (fileText.isNotBlank()) parts += fileText
        if (context != null) {
            val osText = readSystemExitReasons(context)
            if (osText.isNotBlank()) parts += osText
        }
        return parts.joinToString("\n\n")
    }
}
