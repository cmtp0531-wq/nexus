package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/** 영상 AI 피드백 결과: 총평 · 개선점 · 다시 쓸 개선 프롬프트 */
data class VideoFeedback(
    val summary: String,
    val tips: List<String>,
    val improvedPrompt: String,
)

/**
 * 1.0.23 — 생성된/불러온 영상의 주요 프레임을 비전 모델에 보내 구도·움직임·프롬프트 개선 피드백을 받는다.
 * 프롬프트/응답 해석은 순수 로직이라 단위 테스트로 검증한다.
 */
object AgnesFeedback {

    fun system(agentName: String = "NOX"): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return """
너는 $name 의 영상 연출·프롬프트 전문가다. 첨부된 이미지는 한 동영상에서 시간 순서대로 뽑은 주요 프레임이다.
프레임을 보고 구도, 피사체 일관성, 움직임/카메라 연출, 조명·색감, 프롬프트 모호함을 짧게 평가하고
같은 영상을 더 좋게 다시 만들 수 있는 '개선 프롬프트'를 써 준다.
반드시 JSON 객체 하나만 출력하라 (다른 글·코드블록 금지):
{"summary":"총평 2~3문장 (한국어)","tips":["개선점 1","개선점 2","개선점 3"],"improved_prompt":"영상 AI에 다시 넣을 구체적인 영어 프롬프트 1~3문장 (피사체·배경·움직임·카메라·조명·스타일 포함)"}
        """.trimIndent()
    }

    fun user(originalPrompt: String, metaText: String, frameCount: Int): String {
        val sb = StringBuilder()
        sb.append("# 원래 프롬프트\n").append(originalPrompt.trim().ifBlank { "(없음)" }).append("\n\n")
        if (metaText.isNotBlank()) sb.append("# 영상 정보\n").append(metaText.trim()).append("\n\n")
        sb.append("# 첨부 이미지\n시간 순서대로 뽑은 주요 프레임 ${frameCount}장이다. 이 프레임들을 보고 피드백 JSON 을 출력하라.")
        return sb.toString()
    }

    private fun balancedObject(s: String): String? {
        val start = s.indexOf('{'); if (start < 0) return null
        var depth = 0; var inStr = false; var esc = false
        for (i in start until s.length) {
            val ch = s[i]
            if (inStr) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
            } else when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
        }
        return null
    }

    private fun stripFence(raw: String): String {
        val t = raw.trim()
        val m = Regex("```(?:json|JSON)?\\s*\\n([\\s\\S]*?)```").find(t)
        return (m?.groupValues?.get(1) ?: t).trim()
    }

    /** 모델 응답을 [VideoFeedback] 로 해석한다. JSON 이 아니면 총평으로 받고 개선 프롬프트는 비워 둔다. */
    fun parse(raw: String): VideoFeedback {
        val cleaned = stripFence(raw)
        val o = runCatching { JSONObject(balancedObject(cleaned) ?: cleaned) }.getOrNull()
        if (o != null) {
            fun first(vararg keys: String): String = keys.firstNotNullOfOrNull { k ->
                val v = o.opt(k)
                when (v) {
                    is String -> v.trim().takeIf { it.isNotEmpty() && it != "null" }
                    else -> null
                }
            }.orEmpty()
            val summary = first("summary", "comment", "feedback", "총평", "평가").ifBlank { "피드백을 정리했어요." }
            val tips = mutableListOf<String>()
            val arr = o.optJSONArray("tips") ?: o.optJSONArray("advice") ?: o.optJSONArray("suggestions") ?: o.optJSONArray("개선점")
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 5)) arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { tips += it }
            } else {
                arr?.let {}
                first("tips", "advice", "suggestions").takeIf { it.isNotBlank() }?.let { tips += it }
            }
            if (tips.isEmpty()) {
                o.optString("advice").takeIf { it.isNotBlank() && it != "null" }?.let { tips += it }
            }
            val improved = first("improved_prompt", "improvedPrompt", "prompt", "new_prompt", "개선_프롬프트")
            return VideoFeedback(summary, tips, improved)
        }
        val plain = cleaned.trim()
        return VideoFeedback(plain.ifBlank { "피드백을 받지 못했어요." }, emptyList(), "")
    }
}
