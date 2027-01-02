package com.nexus.agent.agent

import kotlin.math.roundToLong

/**
 * 1.0.123 — 화면 조작 `속도 ↔ 정확도` 균형 정책 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  사용자 요청: "설정에서 화면 조작할때 빠른게 중요한지 정확도가 중요한지 슬라이드로 할 수 있게 하고
 *              뭔가 클릭속도는 빠른데 정확도가 낮아 일을 반복하게 됨. 잘 검색했다가 뒤로가기나 엉뚱한 곳 눌러서 다시 하기를 반복함"
 *
 *  - 값 범위 0.0(속도 최우선) ~ 1.0(정확도 최우선), 기본값 [DEFAULT_BALANCE] = 0.7 ('정확함').
 *  - 슬라이더 값은 껍데기가 아니라 실제 동작에 그대로 반영된다:
 *      · [settleWaitMs]      : 클릭 후 화면 안정화 대기 — 속도 20ms ↔ 균형 110ms ↔ 정확도 260ms (구간 선형 보간)
 *      · [allowBlindBatch]   : 0.35 미만(속도 우선)일 때만 연속 클릭 배치 허용 — 그 이상은 클릭 1회마다 새 화면 확인
 *      · [verifyClick]       : 0.55 이상이면 실행 직전 클릭 대상(번호·글자·좌표)을 다시 확인, 어긋나면 재탐색
 *      · [preferSmartModel]  : 0.6 이상이면 상위 정확 모델 비중 확대 (한도 시 자동 폴백)
 *      · [preferFastModel]   : 0.3 이하이면 빠른 모델 비중 확대 + 단순 스텝은 상위 모델 승격을 막는다
 *      · [ocrWaitEnabled]    : 0.35 미만이면 OCR 병합/대기를 건너뛴다
 */
object UiControlPolicy {

    /** 기본값 — 정확도 쪽(0.7 '정확함'): 검색 후 뒤로가기·엉뚱한 클릭 반복을 막는다 */
    const val DEFAULT_BALANCE = 0.7f
    const val MIN_BALANCE = 0.0f
    const val MAX_BALANCE = 1.0f

    /** 클릭 후 화면 안정화 대기 (ms) — 슬라이더 양 끝과 균형점 */
    const val SPEED_SETTLE_MS = 20L
    const val BALANCED_SETTLE_MS = 110L
    const val ACCURACY_SETTLE_MS = 260L

    /** 이 값 미만일 때만 연속 클릭 배치(블라인드 배치) 허용 */
    const val BLIND_BATCH_BELOW = 0.35f
    /** 이 값 이상일 때 실행 직전 클릭 대상 재확인 */
    const val VERIFY_CLICK_FROM = 0.55f
    /** 이 값 이상일 때 상위 정확 모델 비중 확대 */
    const val SMART_MODEL_FROM = 0.6f
    /** 이 값 이하일 때 빠른 모델 비중 확대 */
    const val FAST_MODEL_UP_TO = 0.3f

    /** 슬라이더 5단계 라벨 (왼쪽 속도 → 오른쪽 정확도) */
    val LABELS: List<String> = listOf("속도 최우선", "빠름", "균형", "정확함", "정확도 최우선")

    /** 실행 직전 대상 재확인을 적용하는 동작들 */
    val VERIFY_ACTIONS: Set<String> = setOf("click", "long_click", "tap", "type", "paste_text", "set_text")

    /**
     * 1.0.125 — 실행 직전 대상 재확인은 캐시 스냅샷 우선(0ms): 캐시가 이 나이(ms) 이하이고 그 뒤 화면 이벤트가 없으면
     * 새 스냅샷 풀트리를 다시 뜨지 않고 이미 읽어 둔 스냅샷으로 그대로 확인한다.
     */
    const val VERIFY_CACHE_MAX_AGE_MS = 3_000L

    /**
     * 1.0.125 — 캐시 스냅샷으로 실행 직전 재확인을 해도 되는지 (순수 함수 · 단위 테스트 대상).
     *  - 캐시가 있고([hasSnapshot]), 나이가 [maxAgeMs] 이하이고(0 포함), 캡처 뒤 화면 이벤트(변화)가 없어야 한다.
     *  - 오래됐거나 화면이 바뀌었으면 false → 그때만 새 스냅샷을 뜨다.
     */
    fun canVerifyFromCache(
        hasSnapshot: Boolean,
        ageMs: Long,
        screenEventsSince: Boolean,
        maxAgeMs: Long = VERIFY_CACHE_MAX_AGE_MS,
    ): Boolean = hasSnapshot && ageMs in 0..maxAgeMs && !screenEventsSince

    fun clamp(balance: Float): Float =
        if (balance.isNaN()) DEFAULT_BALANCE else balance.coerceIn(MIN_BALANCE, MAX_BALANCE)

    /**
     * 클릭 후 화면 안정화 대기 시간(ms) — 0.0 → 20ms, 0.5 → 110ms, 1.0 → 260ms 구간 선형 보간.
     * 예: 0.7 → 170ms · 0.25 → 65ms · 0.85 → 215ms
     */
    fun settleWaitMs(balance: Float): Long {
        val b = clamp(balance)
        return if (b <= 0.5f) {
            (SPEED_SETTLE_MS + (BALANCED_SETTLE_MS - SPEED_SETTLE_MS) * (b / 0.5f)).roundToLong()
        } else {
            (BALANCED_SETTLE_MS + (ACCURACY_SETTLE_MS - BALANCED_SETTLE_MS) * ((b - 0.5f) / 0.5f)).roundToLong()
        }
    }

    /** 0.35 미만(속도 우선)일 때만 다중 연속 클릭 배치 허용 */
    fun allowBlindBatch(balance: Float): Boolean = clamp(balance) < BLIND_BATCH_BELOW

    /** 0.55 이상이면 실행 직전 클릭 대상 좌표·텍스트 재확인 */
    fun verifyClick(balance: Float): Boolean = clamp(balance) >= VERIFY_CLICK_FROM

    /** 0.6 이상이면 상위 정확 모델 비중 확대 */
    fun preferSmartModel(balance: Float): Boolean = clamp(balance) >= SMART_MODEL_FROM

    /** 0.3 이하이면 빠른 모델 비중 확대 */
    fun preferFastModel(balance: Float): Boolean = clamp(balance) <= FAST_MODEL_UP_TO

    /** 속도 우선 구간(0.35 미만) — 단순 스텝은 빠른 모델 + 최소 대기, OCR 대기 스킵 */
    fun speedFirst(balance: Float): Boolean = clamp(balance) < BLIND_BATCH_BELOW

    /** 정확도 모드에서 OCR 병합을 할지 (속도 우선이면 건너뛴다) */
    fun ocrWaitEnabled(balance: Float): Boolean = clamp(balance) >= BLIND_BATCH_BELOW

    /** 슬라이더 라벨 — 속도 최우선 / 빠름 / 균형 / 정확함 / 정확도 최우선 */
    fun labelFor(balance: Float): String {
        val b = clamp(balance)
        return when {
            b <= 0.15f -> LABELS[0]
            b <= 0.40f -> LABELS[1]
            b <= 0.60f -> LABELS[2]
            b <= 0.85f -> LABELS[3]
            else -> LABELS[4]
        }
    }

    // ─────────── 실행 직전 대상 재확인 (verifyClick) ───────────

    /** 현재 화면 요소 요약 (재확인용 · Android 의존성 없음) */
    data class TargetInfo(val index: Int, val text: String, val clickable: Boolean, val editable: Boolean)

    /**
     * 번호(id) 또는 글자(label)로 누르려는 대상이 지금 화면에도 그대로 있는지 확인한다.
     *  - 번호가 있으면 그 번호 요소가 있고, 글자가 바뀌지 않았는지 본다 (다른 요소로 번호가 밀렸으면 false).
     *  - 번호가 없으면 글자가 화면에 남아 있는지 본다.
     */
    fun clickTargetStillValid(id: Int?, label: String, current: List<TargetInfo>): Boolean {
        val lab = label.trim()
        if (id != null) {
            val hit = current.firstOrNull { it.index == id } ?: return false
            val t = hit.text.trim()
            if (lab.isNotBlank() && t.isNotEmpty() && !t.contains(lab) && !lab.contains(t)) return false
            return true
        }
        if (lab.isNotBlank()) return current.any { it.text.contains(lab) }
        return false
    }

    /**
     * 비전 좌표 탭(tap)이 지금 화면의 누를 수 있는 요소 위에 있는지 확인한다.
     *  - 접근성 트리에 누를 요소가 하나도 없으면(웹뷰·캔버스·게임) 판단을 보류하고 true.
     *  - 자석 스냅되면 통과, 아니면 좌표가 clickable/editable 요소 영역 안에 있어야 한다.
     */
    fun tapTargetStillValid(
        rawX: Int, rawY: Int, screenW: Int, screenH: Int,
        boxes: List<TapCoordinateResolver.Box>,
    ): Boolean {
        val clickable = boxes.filter { it.clickable || it.editable }
        if (clickable.isEmpty()) return true
        val res = TapCoordinateResolver.resolve(rawX, rawY, screenW, screenH, boxes)
        if (res.snappedIndex != null) return true
        return clickable.any { b ->
            b.width > 1 && b.height > 1 &&
                res.px >= b.left && res.px <= b.right && res.py >= b.top && res.py <= b.bottom
        }
    }
}
