package com.nexus.agent.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 1.0.56 — 플러그인 API 토큰 연결 확인 (순수 형식 검사 + GitHub 실제 /user 검증).
 *
 *  - [formatCheck] 은 토큰이 비었거나 서비스별 접두어가 명백히 틀린 경우를 0ms 로 잡아낸다.
 *  - [verify] 는 GitHub 토큰이면 https://api.github.com/user 로 실제 계정을 확인하고,
 *    그 외 서비스는 형식 확인 결과를 돌려준다.
 */
object PluginVerifier {

    data class Result(val ok: Boolean, val message: String)

    /** 토큰 형식이 명백히 틀렸으면 이유 문자열, 괜찮으면 null */
    fun formatCheck(keyName: String?, token: String): String? {
        val t = token.trim()
        if (t.isEmpty()) return "토큰이 비어 있어요"
        val kn = keyName.orEmpty()
        return when {
            kn == PluginRegistry.KEY_GITHUB -> when {
                t.startsWith("ghp_") || t.startsWith("gho_") || t.startsWith("ghu_") || t.startsWith("ghs_") ||
                    t.startsWith("github_pat_") -> null
                else -> "GitHub 토큰 형식이 아니에요 (ghp_… 또는 github_pat_…)"
            }
            kn == PluginRegistry.KEY_SLACK -> if (t.startsWith("xoxb-") || t.startsWith("xoxp-") || t.startsWith("xoxa-") || t.startsWith("xoxr-")) null
                else "Slack 토큰 형식이 아니에요 (xoxb-…)"
            kn == PluginRegistry.KEY_NOTION -> if (t.startsWith("ntn_") || t.startsWith("secret_")) null
                else "Notion 토큰 형식이 아니에요 (ntn_… 또는 secret_…)"
            kn == PluginRegistry.KEY_WEBHOOK -> if (t.startsWith("https://") || t.startsWith("http://")) null
                else "웹훅 주소는 https:// 로 시작해야 해요"
            kn == PluginRegistry.KEY_GOOGLE -> if (t.startsWith("ya29.") || t.length >= 20) null
                else "Google OAuth 토큰 형식이 아니에요 (ya29.…)"
            else -> if (t.length >= 8) null else "토큰이 너무 짧아요"
        }
    }

    /** 저장된 토큰의 연결 상태 확인. GitHub 만 실제 API(/user)로 계정을 확인한다. */
    suspend fun verify(client: OkHttpClient, pluginId: String, keyName: String?, token: String): Result = withContext(Dispatchers.IO) {
        formatCheck(keyName, token)?.let { return@withContext Result(false, it) }
        if (pluginId != "github") {
            return@withContext Result(true, if (pluginId == "gmail") "Google 토큰 형식 확인됨" else "토큰 형식 확인됨")
        }
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/user")
                .header("Authorization", "Bearer ${token.trim()}")
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use Result(false, "GitHub 연결 실패 (HTTP ${resp.code}) · 토큰 권한·만료 확인")
                }
                val login = runCatching { JSONObject(resp.body?.string().orEmpty()).optString("login") }.getOrDefault("")
                Result(true, if (login.isNotBlank()) "연결 확인됨 · @$login" else "연결 확인됨")
            }
        }.getOrElse { Result(false, "연결 확인 실패: ${it.message?.take(80) ?: "네트워크 오류"}") }
    }
}
