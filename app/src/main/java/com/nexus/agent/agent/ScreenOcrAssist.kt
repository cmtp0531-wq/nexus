package com.nexus.agent.agent

import android.os.SystemClock

/**
 * NOX 1.0.119 — 온디바이스 OCR 보조 연결점 (throttled 300~500ms · 미설치 시 graceful skip).
 *
 *  프로젝트에 ML Kit `text-recognition` 의존성이 없고, 오프라인 CI 에서 새 Maven 아티팩트를 내려받을 수 없으므로
 *  새 의존성은 추가하지 않는다. 대신 [ScreenOcrEngine] 인터페이스만 두고, 나중에 OCR 엔진이 붙으면
 *  [attach] 로 연결하면 화면 스냅샷의 `[3] OCR "확인" @(540,910)` 처럼 합쳐진다.
 *  엔진이 없으면 [lines] 는 빈 목록을 돌려주고 화면 읽기는 접근성 트리만으로 정상 동작한다.
 *
 *  1.0.123 — 액션 루프 블로킹 제거:
 *    · 엔진이 [ScreenOcrEngine.cachedNow] 를 주면(스트림이 백그라운드에서 갱신한 마지막 OCR 결과) **기다림 0ms 로 즉시 반환**한다.
 *    · [blockOnMiss] 가 false(속도 우선 모드)면 캐시가 없어도 엔진 호출(=최대 900ms 대기)을 건너뛰고 캐시만 돌려준다.
 *    · [lastReadMs] 로 이번 호출이 실제로 기다린 시간을, [lastOcrWorkMs] 로 백그라운드 OCR 계산 시간을 노출한다(진단 로그용).
 */
interface ScreenOcrEngine {
    /** 지금 화면(또는 마지막 캡처)에서 읽은 글자 줄과 화면 픽셀 영역을 돌려준다. 실패하면 빈 목록 */
    fun recognize(): List<OcrLine>

    /** 1.0.123 — 이미 계산해 둔 OCR 결과를 기다림 없이 즉시 돌려준다 (없으면 null). 호출 스레드를 절대 블로킹하지 않는다 */
    fun cachedNow(): List<OcrLine>? = null
}

object ScreenOcrAssist {
    /** OCR 호출 최소 간격 (ms) — 0.01초마다 계속 부르지 않고 300~500ms 로 제한한다 */
    const val THROTTLE_MS = 400L

    @Volatile
    var engine: ScreenOcrEngine? = null
        private set

    @Volatile
    private var lastRunMs: Long = 0L

    @Volatile
    private var cached: List<OcrLine> = emptyList()

    /** 1.0.123 — 마지막 [lines] 호출이 액션 루프에서 실제로 기다린 시간(ms) */
    @Volatile
    var lastReadMs: Long = 0L
        private set

    /** 1.0.123 — 백그라운드 OCR 엔진이 마지막으로 계산에 쓴 시간(ms) */
    @Volatile
    var lastOcrWorkMs: Long = 0L
        private set

    val available: Boolean get() = engine != null

    fun attach(e: ScreenOcrEngine?) {
        engine = e
        cached = emptyList()
        lastRunMs = 0L
        lastReadMs = 0L
        lastOcrWorkMs = 0L
    }

    /** 1.0.123 — OCR 엔진이 백그라운드에서 계산을 마치면 소요 시간을 알려 준다 */
    fun reportWork(ms: Long) {
        lastOcrWorkMs = ms.coerceAtLeast(0L)
    }

    /**
     * 스로틀된 OCR 결과. 엔진이 없으면 항상 빈 목록(생략).
     *  - [ScreenOcrEngine.cachedNow] 가 있으면 그 값을 **0ms 로 즉시** 돌려준다 (900ms OCR 대기로 액션 루프를 붙잡지 않는다).
     *  - [blockOnMiss] = false 이면 캐시가 없을 때 엔진 호출을 건너뛴다 (속도 우선 모드).
     */
    fun lines(nowMs: Long = SystemClock.uptimeMillis(), blockOnMiss: Boolean = true): List<OcrLine> {
        val t0 = SystemClock.uptimeMillis()
        val e = engine ?: return emptyList()
        val fast = e.cachedNow()
        if (fast != null) {
            cached = fast
            lastReadMs = (SystemClock.uptimeMillis() - t0).coerceAtLeast(0L)
            return fast
        }
        if (!blockOnMiss) {
            lastReadMs = (SystemClock.uptimeMillis() - t0).coerceAtLeast(0L)
            return cached
        }
        if (nowMs - lastRunMs < THROTTLE_MS) {
            lastReadMs = (SystemClock.uptimeMillis() - t0).coerceAtLeast(0L)
            return cached
        }
        lastRunMs = nowMs
        cached = runCatching { e.recognize() }.getOrDefault(emptyList())
        lastReadMs = (SystemClock.uptimeMillis() - t0).coerceAtLeast(0L)
        return cached
    }

    /** 테스트·서비스 정리용 */
    fun reset() {
        cached = emptyList()
        lastRunMs = 0L
        lastReadMs = 0L
        lastOcrWorkMs = 0L
    }
}
