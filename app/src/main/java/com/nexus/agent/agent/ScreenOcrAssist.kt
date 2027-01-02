package com.nexus.agent.agent

import android.os.SystemClock

/**
 * NOX 1.0.119 — 온디바이스 OCR 보조 연결점 (throttled 300~500ms · 미설치 시 graceful skip).
 *
 *  프로젝트에 ML Kit `text-recognition` 의존성이 없고, 오프라인 CI 에서 새 Maven 아티팩트를 내려받을 수 없으므로
 *  새 의존성은 추가하지 않는다. 대신 [ScreenOcrEngine] 인터페이스만 두고, 나중에 OCR 엔진이 붙으면
 *  [attach] 로 연결하면 화면 스냅샷의 `[3] OCR "확인" @(540,910)` 처럼 합쳐진다.
 *  엔진이 없으면 [lines] 는 빈 목록을 돌려주고 화면 읽기는 접근성 트리만으로 정상 동작한다.
 */
interface ScreenOcrEngine {
    /** 지금 화면(또는 마지막 캡처)에서 읽은 글자 줄과 화면 픽셀 영역을 돌려준다. 실패하면 빈 목록 */
    fun recognize(): List<OcrLine>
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

    val available: Boolean get() = engine != null

    fun attach(e: ScreenOcrEngine?) {
        engine = e
        cached = emptyList()
        lastRunMs = 0L
    }

    /** 스로틀된 OCR 결과. 엔진이 없으면 항상 빈 목록(생략). */
    fun lines(nowMs: Long = SystemClock.uptimeMillis()): List<OcrLine> {
        val e = engine ?: return emptyList()
        if (nowMs - lastRunMs < THROTTLE_MS) return cached
        lastRunMs = nowMs
        cached = runCatching { e.recognize() }.getOrDefault(emptyList())
        return cached
    }

    /** 테스트·서비스 정리용 */
    fun reset() {
        cached = emptyList()
        lastRunMs = 0L
    }
}
