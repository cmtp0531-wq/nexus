package com.nexus.agent.ai

/**
 * 1.0.41 — 모델 라우팅 순수 로직 (Android 의존성 없음 · 단위 테스트용).
 *
 * ① 오프라인 우선 라우팅
 *  - 인터넷이 끊겼을 때 온라인 API(Gemini 등)를 불러 타임아웃 나지 않도록,
 *    태블릿 온디바이스 로컬 AI(`local-ondevice`)와 같은 Wi‑Fi/LAN 안의 PC 로컬 서버
 *    (Ollama · LM Studio: http://192.168.x.x · http://10.x.x.x · http://172.16~31.x.x · http://localhost)만 남긴다.
 *  - 온디바이스 모델 파일이 준비돼 있으면 체인에 없어도 맨 앞에 자동으로 넣는다.
 *
 * ② 스마트 모델 배정 분산
 *  - 분야 점수 순으로 정렬하되 한 제공업체(예: Gemini)가 앞자리를 독점하지 않도록
 *    제공업체를 번갈아 배치하고, 상위 점수 밴드 안에서 오늘 사용량이 가장 적은 모델이 1순위가 되게 회전한다.
 */
object ModelRoutePlanner {

    /** 상위 후보 밴드 폭 (최고 점수 - 이 값 이상이면 1순위 후보) */
    const val TOP_BAND = 12

    /** 인터넷 없이도 닿는 주소인지: local:// · localhost · 127.0.0.1 · 사설 LAN(192.168/10./172.16~31) */
    fun isLocalBaseUrl(baseUrl: String?): Boolean {
        val u = baseUrl?.trim()?.lowercase().orEmpty()
        if (u.isEmpty()) return false
        if (u.startsWith("local://")) return true
        val host = u.substringAfter("://").substringBefore('/').substringBefore('@').substringBefore(':')
        return isLocalHost(host)
    }

    fun isLocalHost(hostRaw: String): Boolean {
        val h = hostRaw.trim().lowercase().trim('[', ']')
        if (h == "localhost" || h == "127.0.0.1" || h == "::1") return true
        if (h.startsWith("192.168.")) return true
        if (h.startsWith("10.")) return true
        if (h.startsWith("172.")) {
            val second = h.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    /** 1.0.119 — [P0-2] 온라인 스마트 회전에서 온디바이스 로컬 모델을 빼야 하는지 (명시적 로컬 전용이 아니면 true) */
    fun shouldExcludeLocalOnDevice(online: Boolean, explicitLocalOnly: Boolean): Boolean = online && !explicitLocalOnly

    /**
     * 1.0.123 — 상위 모델이 한도(429/quota)에 걸렸을 때 자동 캐스케이드 폴백용 목록.
     * 이미 한도 걸린 모델([excludeKeys])을 빼고 나머지 순서(다른 상위 → 균형 → 빠른 모델)를 그대로 유지한다.
     */
    fun cascadeWithout(candidates: List<ChainItem>, excludeKeys: Set<String>): List<ChainItem> =
        if (excludeKeys.isEmpty()) candidates else candidates.filter { it.key !in excludeKeys }

    /** 지금 바로 시도할 다음 순위 모델 한 개 — 없으면 null */
    fun nextAvailable(candidates: List<ChainItem>, excludeKeys: Set<String> = emptySet()): ChainItem? =
        candidates.firstOrNull { it.key !in excludeKeys }

    /** 1.0.41 — 오프라인에서도 동작하는 모델인지 (온디바이스 로컬 추론 또는 LAN 로컬 서버) */
    fun isOfflineCapable(item: ChainItem, providerBaseUrl: String?): Boolean =
        item.providerId == Providers.LOCAL_ONDEVICE_ID || isLocalBaseUrl(providerBaseUrl)

    /**
     * 네트워크 상태에 맞는 후보 목록을 돌려준다.
     *  - 온라인: [explicitLocalOnly] 가 아닌 이상 온디바이스 초소형 로컬 모델(`local-ondevice`)을
     *    1순위·백업·헤지 회전에서 모두 제외한다 (1.0.119 [P0-2] — 온라인인데 로컬 Gemma 가 뽑히던 버그).
     *    오프라인 또는 사용자가 명시적으로 로컬 전용을 고른 경우에만 허용.
     *  - 오프라인: 오프라인 가능 모델만 남기고, [localItem] 이 준비돼 있으면 맨 앞에 추가
     */
    fun forNetwork(
        items: List<ChainItem>,
        online: Boolean,
        localItem: ChainItem?,
        baseUrlOf: (String) -> String?,
        explicitLocalOnly: Boolean = false,
    ): List<ChainItem> {
        if (online) {
            return if (explicitLocalOnly) items else items.filter { it.providerId != Providers.LOCAL_ONDEVICE_ID }
        }
        val offlineCapable = items.filter { isOfflineCapable(it, baseUrlOf(it.providerId)) }
        val merged = if (localItem != null && offlineCapable.none { it.providerId == Providers.LOCAL_ONDEVICE_ID }) {
            listOf(localItem) + offlineCapable
        } else offlineCapable
        // 온디바이스 로컬 모델을 LAN·기타 로컬 서버보다 앞에 둔다
        return merged.sortedBy { if (it.providerId == Providers.LOCAL_ONDEVICE_ID) 0 else 1 }
    }

    /**
     * 스마트 모델 배정: 분야 점수 순으로 정렬하되 제공업체를 번갈아 배치해 한 제공업체가 독점하지 않게 하고,
     * 상위 점수 밴드([TOP_BAND] 이내) 중 오늘 사용량이 가장 적은 모델이 1순위가 되도록 회전한다.
     */
    fun spread(
        items: List<ChainItem>,
        domain: TaskDomain,
        usageOf: (ChainItem) -> Int = { 0 },
    ): List<ChainItem> {
        if (items.size <= 1) return items
        val scored = items.mapIndexed { idx, it ->
            Triple(it, ModelSkills.profile(it.providerId, it.modelId).score(domain), idx)
        }
        // 제공업체별 큐 (점수 높은 순, 같으면 원래 순서)
        val byProvider = LinkedHashMap<String, ArrayDeque<Triple<ChainItem, Int, Int>>>()
        scored.sortedWith(
            compareByDescending<Triple<ChainItem, Int, Int>> { it.second }.thenBy { it.third }
        ).forEach { t -> byProvider.getOrPut(t.first.providerId) { ArrayDeque() }.addLast(t) }
        // 제공업체의 최고점 순으로 한 명씩 번갈아 뽑아 인접 후보가 같은 제공업체가 되지 않게 한다
        val providerOrder = byProvider.keys.sortedWith(compareByDescending<String> { byProvider[it]!!.first().second })
        val interleaved = mutableListOf<ChainItem>()
        var remaining = scored.size
        while (remaining > 0) {
            for (p in providerOrder) {
                val next = byProvider[p]!!.removeFirstOrNull() ?: continue
                interleaved += next.first
                remaining--
            }
        }
        if (interleaved.size <= 1) return interleaved
        val rank = interleaved.withIndex().associate { (i, it) -> it.key to i }
        val scoreOf = scored.associate { it.first.key to it.second }
        val bestScore = interleaved.maxOf { scoreOf[it.key] ?: 0 }
        val topBand = interleaved.filter { (scoreOf[it.key] ?: 0) >= bestScore - TOP_BAND }
        val pick = topBand.minWithOrNull(compareBy<ChainItem> { usageOf(it) }.thenBy { rank[it.key] ?: 0 })
            ?: interleaved.first()
        val start = interleaved.indexOf(pick).coerceAtLeast(0)
        return interleaved.drop(start) + interleaved.take(start)
    }
}

/** 1.0.41 — 인터넷이 꺼졌을 때도 채팅할 수 있게 하는 안내 문구 */
object OfflineChat {
    /** 온디바이스 모델도 LAN 로컬 서버도 없을 때 보여 줄 한국어 안내 (영어 네트워크 스택 대신) */
    const val NO_MODEL_MESSAGE =
        "지금 인터넷이 꺼져 있어. 인터넷 될 때 설정 → AI 모델 → 온디바이스 로컬 AI에서 모델 하나 받아 두면 비행기 모드에서도 바로 채팅할 수 있어."

    /** 오프라인 채팅에 붙이는 모델 이름표 */
    const val LOCAL_LABEL = "오프라인 · 로컬 AI"

    /** 오프라인일 때 일반 채팅으로 직행할지 (온라인 전용 기능인 웹 검색·이미지·동영상·심층리서치 대신) */
    fun forceLocalChat(offline: Boolean, hasOfflineModel: Boolean): Boolean = offline && hasOfflineModel
}

/**
 * 1.0.45 — 인터넷이 끊겼을 때의 전송 정책 (순수 로직).
 *
 *  - 일반(온라인) 채팅방에서 오프라인으로 보내면: AI 에게 넘기지 않고 말풍선을 `전송 실패`
 *    (`sendFailed = true`) 로 남긴다. 사용자는 [↻ 재전송] 또는 [✕ 삭제] 를 고를 수 있고,
 *    `인터넷 연결이 끊어졌어요… 로컬 AI로 전환할까요?` 안내와 [로컬 AI 새 채팅으로 전환] 버튼을 띄운다.
 *  - 로컬 AI 전용 채팅방(`isLocalOnly = true`)에서는 언제나 온디바이스·LAN 로컬 AI 로만 답한다.
 */
object OfflineChatPolicy {
    const val OFFLINE_TITLE = "인터넷 연결이 끊어졌어요"
    const val ONLINE_AGAIN = "인터넷이 다시 연결됐어요"
    const val SEND_AGAIN = "다시 보내기"
    const val STILL_OFFLINE = "아직 인터넷이 연결되지 않았어요"
    const val LOST_MESSAGE = "인터넷이 끊겨 답을 받지 못했어요. 다시 연결되면 보낸 메시지의 [재전송]을 눌러 주세요."
    const val OFFLINE_QUESTION = "온라인 AI는 기본적인 작업이 어려워 로컬 AI로 전환할까요?"
    /** 1.0.93 — 현재 대화를 그대로 이어 로컬 AI로 전환 (기본 동작) */
    const val CONTINUE_LOCAL_LABEL = "이 대화에서 로컬 AI로 이어 답하기"
    /** 1.0.93 — 현재 대화를 그대로 이어 온라인 AI로 되돌리기 */
    const val CONTINUE_ONLINE_LABEL = "현재 대화를 온라인 AI로 이어하기"
    /** 1.0.93 — 새 로컬 채팅으로 분리하는 보조 동작 */
    const val NEW_LOCAL_CHAT_LABEL = "새 로컬 대화"
    const val SWITCH_LOCAL_LABEL = "로컬 AI 새 채팅으로 전환"
    const val LOCAL_CHAT_BADGE = "로컬 AI (오프라인)"
    const val RESEND_LABEL = "↻ 재전송"
    const val DELETE_LABEL = "✕ 삭제"
    const val FAILED_STATUS = "send_failed"

    /** 채팅방 종류와 현재 네트워크 상태로 이 메시지를 어디로 보낼지 결정한다. */
    enum class Route { ONLINE_AI, LOCAL_AI, FAILED_OFFLINE }

    fun route(isLocalOnly: Boolean, online: Boolean): Route = when {
        isLocalOnly -> Route.LOCAL_AI
        !online -> Route.FAILED_OFFLINE
        else -> Route.ONLINE_AI
    }

    /** [↻ 재전송] 을 지금 누를 수 있는지: 로컬 전용 방이면 언제든, 온라인 방이면 인터넷이 붙었을 때만 */
    fun canResend(isLocalOnly: Boolean, online: Boolean): Boolean = isLocalOnly || online
}
