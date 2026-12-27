package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.36 — 화면 조작 고속화 순수 로직.
 *
 * ① [CapturePolicy.shouldCaptureScreenshot]: 접근성 텍스트 트리 우선. 매 스텝 스크린샷을 찍지 않고
 *    요소가 부족하거나(3개 미만) 웹뷰/캔버스 전용 화면이거나 직전 스텝이 실패·화면 변화 없음일 때만 캡처한다.
 * ② [ActionRouteCache]: (목표 핵심어 + 패키지명 + 화면 signature) 조합으로 성공한 단일/배치 액션을
 *    메모리 LRU(최대 40건)에 저장해, 같은 화면이 다시 나타나면 모델 호출 0회로 즉시 재실행한다.
 *    삭제·결제·전송 같은 위험 키워드가 있으면 캐시하지 않는다.
 */
object CapturePolicy {
    /** 이 개수 미만의 클릭/입력 요소만 있으면 빈 트리·게임·웹뷰로 보고 스크린샷을 첨부한다 */
    const val MIN_CLICKABLE_ELEMENTS = 3

    /**
     * 이번 스텝에 스크린샷을 첨부할지 결정한다.
     *  - 직전 스텝이 실패([lastFailed])했거나 화면 변화가 없었으면 [lastNoChange] → 캡처
     *  - 클릭/입력 가능한 요소가 3개 미만이거나 전체 요소가 3개 미만 → 캡처
     *  - 웹뷰/게임(Canvas · SurfaceView) 전용 화면 → 캡처
     *  - 그 외에는 접근성 텍스트 트리만 보낸다 (스크린샷 없음)
     */
    fun shouldCaptureScreenshot(
        totalElements: Int,
        clickableElements: Int,
        hasWebViewOrCanvas: Boolean,
        lastFailed: Boolean,
        lastNoChange: Boolean,
        /** 1.0.85 — 글자·뷰ID 힌트가 없는 클릭 가능 요소 수 (라벨 없는 커스텀 뷰·아이콘·VITA·카메라·게임) */
        unlabeledClickable: Int = 0,
        /** 1.0.85 — 직전 탭이 화면 변화를 만들지 못했을 때 다음 스텝은 스크린샷(Vision)을 함께 보낸다 */
        lastTapUnchanged: Boolean = false,
        /** 1.0.85 — 없는 번호(1000 등)를 찍거나 재클릭 금지로 막혔을 때 강제로 Vision 스크린샷 첨부 */
        forceVision: Boolean = false,
    ): Boolean {
        if (lastFailed || lastNoChange || lastTapUnchanged || forceVision) return true
        if (totalElements < MIN_CLICKABLE_ELEMENTS || clickableElements < MIN_CLICKABLE_ELEMENTS) return true
        if (hasWebViewOrCanvas) return true
        // 1.0.85 — 클릭 가능한 요소의 절반 이상에 글자·뷰ID 힌트가 없으면(라벨 없는 아이콘 버튼·커스텀 뷰) 스크린샷을 함께 보낸다
        if (clickableElements > 0 && unlabeledClickable * 2 >= clickableElements) return true
        return false
    }
}

/** 1.0.36 — 반복 화면 로컬 액션 캐시 (메모리 LRU, 최대 40건) */
class ActionRouteCache(private val maxEntries: Int = MAX_ENTRIES) {

    /** 성공한 액션 목록 (action 이름, args JSON 문자열) */
    data class CachedRoute(
        val actions: List<Pair<String, String>>,
        val thought: String = "",
        val summary: String = "",
    ) {
        /** 모델 응답 대신 그대로 [Prompt.parseBatch] 에 넣을 수 있는 가짜 JSON */
        fun toModelJson(): String {
            val arr = JSONArray()
            actions.forEach { (name, args) ->
                val o = JSONObject().put("action", name)
                runCatching { JSONObject(args) }.getOrNull()?.let { o.put("args", it) }
                arr.put(o)
            }
            return JSONObject().put("thought", thought.ifBlank { "반복 화면 · 저장된 동작 실행" })
                .put("summary", summary).put("actions", arr).toString()
        }
    }

    // accessOrder = true → 최근 사용한 항목을 뒤로 보내는 LRU
    private val map = LinkedHashMap<String, CachedRoute>(16, 0.75f, true)
    private val lock = Any()

    fun get(key: String): CachedRoute? = synchronized(lock) { map[key] }

    fun put(key: String, route: CachedRoute) = synchronized(lock) {
        map[key] = route
        while (map.size > maxEntries) {
            val it = map.entries.iterator()
            if (it.hasNext()) { it.next(); it.remove() } else break
        }
    }

    fun invalidate(key: String) = synchronized(lock) { map.remove(key) }
    fun clear() = synchronized(lock) { map.clear() }
    fun size(): Int = synchronized(lock) { map.size }
    fun keys(): List<String> = synchronized(lock) { map.keys.toList() }

    companion object {
        const val MAX_ENTRIES = 40

        /** 캐시 제외 위험 키워드 — 한 번의 실수도 돌이키기 어려운 동작 */
        val DANGEROUS_WORDS: List<String> = listOf(
            "삭제", "지워", "결제", "구매", "주문", "송금", "이체", "전송", "보내", "문자", "전화",
            "신고", "탈퇴", "로그아웃", "초기화", "공유", "게시", "댓글", "업로드", "예약", "취소",
            "설치", "제거", "변경", "인증", "비밀번호", "delete", "remove", "pay", "send", "order", "purchase",
        )

        /** 목표 핵심어 (앞 40자, 공백 정리) */
        fun goalCore(goal: String): String =
            goal.trim().lowercase().replace(Regex("\\s+"), " ").take(40)

        /** (목표 핵심어 + 패키지명 + 화면 signature) 조합 키 */
        fun key(goal: String, packageName: String, signature: String): String =
            "${goalCore(goal)}|${packageName.trim()}|${signature.trim()}"

        /** 위험 키워드가 목표나 액션 args 에 있으면 캐시하지 않는다 */
        fun isRisky(goal: String, argsText: String): Boolean {
            val t = (goal + " " + argsText).lowercase()
            return DANGEROUS_WORDS.any { t.contains(it) }
        }
    }
}
