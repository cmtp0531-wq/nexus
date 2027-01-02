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
 *
 * 1.0.127 — 캐시 무한 폭주 박멸:
 *   · 캐시 실행이 실패(!ok)하면 그 즉시 해당 엔트리를 폐기(invalidate)하고 다음 스텝은 반드시 실제 모델을 호출한다.
 *   · 연속 캐시 실패 상한 [MAX_CONSECUTIVE_CACHE_FAIL]=1 · 같은 실패 시그니처는 두 번 다시 재시도하지 않는다.
 *   · 금고 자리표시자({{VAULT:...}})가 든 type/paste_text/set_text 는 절대 캐시에 저장하지 않는다.
 *   · 캐시된 click/long_click/type 이 현재 화면에 없는 비숫자 id(예: "key1")를 참조하면 캐시를 즉시 폐기한다.
 */
object CapturePolicy {
    /** 이 개수 미만의 클릭/입력 요소만 있으면 빈 트리·게임·웹뷰로 보고 스크린샷을 첨부한다 */
    const val MIN_CLICKABLE_ELEMENTS = 3

    /**
     * 1.0.96 — 라벨 없는 클릭 요소가 이 비율(%) 이상일 때만 게임·커스텀 뷰 전용 화면으로 보고 스크린샷을 첨부한다.
     *  1.0.85 의 "절반 이상(50%)" 기준은 일반 앱에서 라벨 없는 아이콘이 몇 개 섞여도 비전을 자주 켜
     *  비전 추론·스크린샷 캡처 때문에 몇 배 느려졌다 — 일반 앱에서는 비-비전 초고속 경로를 우선한다.
     */
    const val UNLABELED_VISION_PERCENT = 85
    /** 1.0.96 — 라벨 없음 규칙을 적용할 최소 클릭 요소 수 (이보다 적으면 위의 빈 트리 규칙이 이미 캡처) */
    const val UNLABELED_MIN_CLICKABLES = 3

    /**
     * 이번 스텝에 스크린샷을 첨부할지 결정한다.
     *  - 직전 스텝이 실패([lastFailed])했거나 화면 변화가 없었으면 [lastNoChange], 직전 탭 무변화, 강제 비전 → 캡처
     *  - 클릭/입력 가능한 요소가 3개 미만이거나 전체 요소가 3개 미만 → 캡처
     *  - 웹뷰/게임(Canvas · SurfaceView) 전용 화면 → 캡처
     *  - 클릭 요소가 3개 이상이고 그 85% 이상이 라벨 없는 커스텀 뷰(게임 버튼 등)일 때만 캡처
     *  - 그 외의 일반 앱 화면(라벨 없는 아이콘이 조금 섞여 있어도)은 접근성 텍스트 트리만 보낸다 (스크린샷 없음)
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
        // 1.0.96 — 라벨 없는 클릭 요소가 거의 전부(85% 이상 · 3개 이상)인 게임·커스텀 전용 화면만 비전을 켜고,
        //           라벨 없는 아이콘이 조금 섞인 일반 앱은 비전 없이 텍스트 트리만으로 초고속 처리한다.
        if (clickableElements >= UNLABELED_MIN_CLICKABLES &&
            unlabeledClickable * 100 >= clickableElements * UNLABELED_VISION_PERCENT
        ) return true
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

        /** 1.0.127 — 연속 캐시 실행 실패 상한 (1회 실패 즉시 폐기 · 같은 실패 시그니처 재시도 금지) */
        const val MAX_CONSECUTIVE_CACHE_FAIL = 1

        /** 1.0.127 — 캐시 실행이 실패했을 때 다음 스텝 프롬프트에 남기는 경고 */
        const val CACHE_FAIL_WARNING =
            "저장된 캐시 동작이 실패했다. 같은 캐시를 다시 쓰지 말고 현재 화면을 새로 보고 판단하라."

        /** 1.0.127 — 캐시에 id 로 저장되는 화면 조작 액션 */
        val ID_ACTIONS: Set<String> = setOf("click", "long_click", "type", "paste_text", "set_text")

        /** 1.0.127 — 금고 자리표시자({{VAULT:...}})가 들어 있는지 (대소문자 무시) */
        fun hasVaultPlaceholder(text: String): Boolean = text.contains("{{VAULT:", ignoreCase = true)

        /** 1.0.127 — 금고 자리표시자가 든 입력 행동은 절대 캐시하지 않는다 */
        fun isVaultAction(name: String, argsText: String): Boolean =
            (name == "type" || name == "paste_text" || name == "set_text") && hasVaultPlaceholder(argsText)

        /** 1.0.127 — 이 액션을 캐시에 저장해도 되는지 (금고 자리표시자 금지) */
        fun isActionCacheable(name: String, argsText: String): Boolean = !isVaultAction(name, argsText)

        /** 1.0.127 — 배치 전체가 캐시 가능한지 */
        fun isRouteCacheable(actions: List<Pair<String, String>>): Boolean =
            actions.all { (name, argsText) -> isActionCacheable(name, argsText) }

        /** 1.0.127 — 액션 args JSON 에서 id/index 원문 문자열 추출 */
        fun rawIdOf(argsText: String): String {
            val o = runCatching { JSONObject(argsText) }.getOrNull() ?: return ""
            val id = o.opt("id")?.toString()?.trim().orEmpty()
            if (id.isNotBlank() && id != "null") return id
            return o.opt("index")?.toString()?.trim().orEmpty().takeIf { it != "null" }.orEmpty()
        }

        /**
         * 1.0.127 — 캐시된 액션이 현재 화면(viewIds)에서 실행 불가한지 판정.
         *  - click/long_click/type/paste_text/set_text 의 id 가 숫자가 아닌 문자열(예: "key1" · "id:key1")인데
         *    현재 화면 viewId 어디에도 (정확·포함 대소문자 무시) 없으면 true → 캐시 즉시 폐기
         *  - 금고 자리표시자가 든 입력 액션도 true
         */
        fun staleOnScreen(actions: List<Pair<String, String>>, viewIds: List<String>): Boolean {
            val ids = viewIds.map { it.trim() }.filter { it.isNotEmpty() }
            for ((name, argsText) in actions) {
                if (name !in ID_ACTIONS) continue
                if (isVaultAction(name, argsText)) return true
                val raw = rawIdOf(argsText)
                if (raw.isBlank() || raw == "null") continue
                val q = ViewIdMatcher.normalizeQuery(raw) ?: continue
                val exists = ids.any { it.equals(q, ignoreCase = true) } || ids.any { it.contains(q, ignoreCase = true) }
                if (!exists) return true
            }
            return false
        }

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
