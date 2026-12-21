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

    /** 오프라인에서도 동작하는 모델인지 (온디바이스 로컬 추론 또는 LAN 로컬 서버) */
    fun isOfflineCapable(item: ChainItem, providerBaseUrl: String?): Boolean =
        item.providerId == Providers.LOCAL_ONDEVICE_ID || isLocalBaseUrl(providerBaseUrl)

    /**
     * 네트워크 상태에 맞는 후보 목록을 돌려준다.
     *  - 온라인: [items] 그대로
     *  - 오프라인: 오프라인 가능 모델만 남기고, [localItem] 이 준비돼 있으면 맨 앞에 추가
     */
    fun forNetwork(
        items: List<ChainItem>,
        online: Boolean,
        localItem: ChainItem?,
        baseUrlOf: (String) -> String?,
    ): List<ChainItem> {
        if (online) return items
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
