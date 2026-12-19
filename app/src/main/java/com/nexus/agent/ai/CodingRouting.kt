package com.nexus.agent.ai

/** 코딩 요청 라우팅에 쓰는 후보 한 칸 (모델 + 무료 여부) */
data class RouteCandidate(val item: ChainItem, val free: Boolean = false)

/**
 * 1.0.22 — 코딩 요청 전용 모델 순서.
 *
 *  1) Anthropic Claude (직접 Anthropic 키 또는 OpenRouter 경유 Claude 모델)
 *  2) 무료 코딩 특화 모델 (OpenRouter `:free` 코더, Qwen Coder·Devstral·StarCoder·Codestral 등)
 *  3) 나머지 일반 체인 (원래 순서 그대로)
 *
 * Claude 가 없거나 한도에 걸리면 무료 코딩 모델 → 일반 체인 순으로 자동 폴백한다.
 */
object CodingRouting {

    private val codingHints = listOf(
        "coder", "code", "codestral", "devstral", "starcoder", "sqlcoder", "codex", "codegemma", "codellama",
    )

    /** Claude 모델인가 (Anthropic 직접 또는 OpenRouter `anthropic/claude-…`) */
    fun isClaude(item: ChainItem): Boolean {
        val p = item.providerId.lowercase()
        val m = item.modelId.lowercase()
        return p == "anthropic" || m.contains("claude") || m.startsWith("anthropic/")
    }

    /** 모델 이름이 코딩 특화 모델을 가리키는가 */
    fun isCodingModel(modelId: String): Boolean {
        val m = modelId.lowercase()
        return codingHints.any { m.contains(it) }
    }

    /** 무료면서 코딩 특화 모델인가 */
    fun isFreeCoding(c: RouteCandidate): Boolean = c.free && isCodingModel(c.item.modelId)

    /**
     * 후보를 코딩 우선 순서로 정렬한다.
     * - Claude 그룹 안에서는 직접 Anthropic 키를 OpenRouter 경유보다 앞에 둔다.
     * - 같은 그룹 안의 상대 순서는 원래 체인 순서를 지킨다.
     */
    fun order(cands: List<RouteCandidate>): List<RouteCandidate> {
        val claude = cands.filter { isClaude(it.item) }.sortedBy { if (it.item.providerId == "anthropic") 0 else 1 }
        val freeCoding = cands.filter { isFreeCoding(it) }
        val seen = HashSet<String>()
        val out = mutableListOf<RouteCandidate>()
        for (group in listOf(claude, freeCoding, cands)) {
            for (c in group) {
                if (seen.add(c.item.key)) out += c
            }
        }
        return out
    }
}
