package com.nexus.agent.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * 음성 인식 튜닝값.
 *  - 1.0.22: 말 끝나자마자 확정하도록 침묵 대기를 1500ms → 650ms / 550ms 로 줄였다.
 *  - 1.0.28: 650/550ms 는 말을 시작하기 전이나 숨 고르는 중에도 인식을 끝내 버려
 *    `ERROR_NO_MATCH` / `ERROR_SPEECH_TIMEOUT` 이 잦았다. 1000ms / 800ms 로 살짝 완화해
 *    성급한 침묵 종료를 줄이되 저지연 기조는 유지한다.
 */
object SpeechTuning {
    /**
     * 1.0.80 — 음성인식 인식률 개선: 말 중간에 숨 쉴 때 문장이 뚝 끊기지 않도록
     * 말끝 침묵 대기 1.0초 → 1.25초 · 중간 쉬는 침묵 0.8초 → 0.9초 · 최소 발화 길이 1.2초.
     */
    const val COMPLETE_SILENCE_MS = 1250L
    const val POSSIBLY_COMPLETE_SILENCE_MS = 900L
    const val EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS = 1200L
    /** 1.0.80 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 뒤 destroy 후 1회 자동 재시도 지연 */
    const val RETRY_DELAY_MS = 140L
    /** 1.0.82 — 배경 음악·소음 속에서도 1순위가 흔들리지 않게 후보 여러 개를 받아 호출어/문장을 살린다 */
    const val MAX_RESULTS = 3
    /** 1.0.82 — SpeechRecognizer 결과에 문장부호·형식 보정을 켠다 (RecognizerIntent.EXTRA_ENABLE_FORMATTING) */
    const val ENABLE_FORMATTING = true

    /** 앱 내부에서만 쓰는 가상 오류 코드 (Android SpeechRecognizer 오류 코드는 모두 양수) */
    const val ERROR_UNAVAILABLE = -1
    const val ERROR_START_FAILED = -2

    /** 1.0.80 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 는 destroy 후 140ms 뒤 1회 자동 재시도 대상 */
    fun isRetryableError(code: Int): Boolean =
        code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || code == SpeechRecognizer.ERROR_CLIENT || code == SpeechRecognizer.ERROR_AUDIO

    /**
     * 1.0.28 — 단순 침묵(못 알아들음 / 말이 없었음).
     * 통화 중에는 오류 알림을 띄우지 않고 조용히 다시 듣게 한다.
     */
    fun isSilenceError(code: Int): Boolean =
        code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

    /**
     * 1.0.28 — 인식기 바인딩이 깨진 치명적 오류.
     * 이 경우에만 인식기를 destroy() 하고 새로 만든다. 나머지 오류는 같은 인스턴스를 재사용한다.
     */
    fun isFatalBindingError(code: Int): Boolean =
        code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || code == SpeechRecognizer.ERROR_CLIENT

    /** 사용자에게 보여 줄 오류 문구 (코드로 구분) */
    fun errorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리를 알아듣지 못했습니다"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요합니다"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식 네트워크 오류"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 인식기가 사용 중입니다"
        SpeechRecognizer.ERROR_CLIENT -> "음성 인식 연결이 잠시 끊겼습니다"
        SpeechRecognizer.ERROR_AUDIO -> "마이크 입력 오류"
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "음성 인식 서버 오류"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "음성 인식 요청이 너무 많습니다"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "한국어 음성 인식을 지원하지 않습니다"
        ERROR_UNAVAILABLE -> "이 기기에서 음성 인식을 쓸 수 없습니다 (Google 음성 인식 또는 Samsung 음성 입력 확인)"
        ERROR_START_FAILED -> "음성 인식을 시작하지 못했습니다"
        else -> "음성 인식 오류($code)"
    }
}

/**
 * 한국어 음성 인식 (기기 내장 음성 인식 엔진 사용, 무료). 메인 스레드에서만 호출한다.
 *
 * 1.0.28 — 잦은 `ERROR_RECOGNIZER_BUSY` / `ERROR_CLIENT` 수정:
 *  - `start()` 마다 `destroy()` 후 새로 만들던 것을, 기존 인스턴스를 `cancel()` 후 재사용하도록 바꿨다.
 *    `ERROR_RECOGNIZER_BUSY` · `ERROR_CLIENT` 같은 치명적 바인딩 오류일 때만 destroy 후 다음 시작에 새로 만든다.
 *  - 시작 중(`starting`) / 듣는 중(`active`) 상태 가드로 중복 `start()` 호출을 무시한다.
 *  - `onError(msg, code)` 로 오류 코드를 넘겨 단순 침묵과 실제 오류를 구분하게 했다.
 */
class SpeechInput(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onListening: (Boolean) -> Unit,
    /** 1.0.28 — (사용자 문구, 오류 코드). SpeechTuning.isSilenceError / isFatalBindingError 로 구분 */
    private val onError: (String, Int) -> Unit,
    /** 말소리 크기 0~1 (캐릭터 귀·물결 애니메이션용) */
    private val onLevel: (Float) -> Unit = {},
) {
    private var sr: SpeechRecognizer? = null
    /** start() 호출 후 아직 onReadyForSpeech / onError / onResults 전 */
    private var starting = false
    /** 인식 세션이 진행 중 (onReadyForSpeech ~ onResults/onError) */
    private var active = false
    /** 1.0.74 — 이 인식기로 한 번이라도 startListening 을 했는지 (첫 시작의 불필요한 cancel() 왕복 생략) */
    private var sessionUsed = false
    /** 1.0.80 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 자동 재시도 (세션당 1회) */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var autoRetried = false
    private var retryScheduled = false

    /** 1.0.28 — 중복 start() 를 막는 상태 가드. 시작 중이거나 듣는 중이면 true */
    val isListeningOrStarting: Boolean get() = starting || active

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { starting = false; active = true; onListening(true) }
        override fun onBeginningOfSpeech() { starting = false }
        override fun onRmsChanged(rmsdB: Float) { onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { onLevel(0f); onListening(false) }
        override fun onError(error: Int) {
            starting = false
            active = false
            onListening(false)
            // 1.0.80 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO: 즉시 포기하지 않고
            //          기존 인식기를 destroy() 한 뒤 140ms 후 1회 자동 재시도한다
            if (SpeechTuning.isRetryableError(error) && !autoRetried) {
                autoRetried = true
                retryScheduled = true
                destroyRecognizer()
                main.postDelayed({
                    if (retryScheduled) {
                        retryScheduled = false
                        start()
                    }
                }, SpeechTuning.RETRY_DELAY_MS)
                return
            }
            // 1.0.28 — 치명적 바인딩 오류(ERROR_RECOGNIZER_BUSY / ERROR_CLIENT)만 인식기를 버린다.
            // 침묵·네트워크 등은 같은 인스턴스를 cancel 후 재사용해 바인딩 충돌을 줄인다.
            if (SpeechTuning.isFatalBindingError(error)) destroyRecognizer()
            onError(SpeechTuning.errorMessage(error), error)
        }
        override fun onResults(results: Bundle?) {
            starting = false
            active = false
            onListening(false)
            val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val t = candidates.firstOrNull { it.isNotBlank() }.orEmpty()
            if (t.isNotBlank()) onResult(t) else onError(
                SpeechTuning.errorMessage(SpeechRecognizer.ERROR_NO_MATCH), SpeechRecognizer.ERROR_NO_MATCH,
            )
        }
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun buildIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        // 1.0.82 — 배경 음악·소음 속 음성인식: 후보 3개를 받아 첫 번째 말이 아니어도 문장을 살리고 형식 보정을 켠다
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, SpeechTuning.MAX_RESULTS)
        putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, SpeechTuning.ENABLE_FORMATTING)
        // 1.0.80 — 말끝 1.25초 · 중간 0.9초 · 최소 발화 1.2초 (말 중간에 숨 쉬어도 문장이 끊기지 않게)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SpeechTuning.COMPLETE_SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SpeechTuning.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
    }

    private fun newRecognizer(): SpeechRecognizer? =
        runCatching { SpeechRecognizer.createSpeechRecognizer(ctx) }.getOrNull()?.apply {
            setRecognitionListener(listener)
        }

    /**
     * 1.0.74 — SpeechRecognizer 를 미리 만들어 둔다 (binder 연결·엔진 초기화 비용을 앱 시작 시로 옮김).
     * startListening 직후의 지연을 줄인다. 실패해도 다음 start() 가 다시 만든다.
     */
    fun prime() {
        if (sr != null) return
        if (!runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)) return
        sr = newRecognizer()
    }

    fun start() {
        // 1.0.28 — 시작 중이거나 이미 듣고 있으면 중복 start() 를 무시한다 (ERROR_RECOGNIZER_BUSY 방지)
        if (starting || active) return
        // 1.0.88 — 음성 인식 시작 시 클라우드 TTS 호스트 DNS/TCP/TLS 워밍업 (첫 소리 지연 제거)
        runCatching { (ctx.applicationContext as? com.nexus.agent.NexusApp)?.speaker?.warmupCloudTts() }
        if (!retryScheduled) autoRetried = false
        retryScheduled = false
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onError(SpeechTuning.errorMessage(SpeechTuning.ERROR_UNAVAILABLE), SpeechTuning.ERROR_UNAVAILABLE)
            return
        }
        val recognizer = sr ?: newRecognizer()?.also { sr = it }
        if (recognizer == null) {
            onError(SpeechTuning.errorMessage(SpeechTuning.ERROR_START_FAILED), SpeechTuning.ERROR_START_FAILED)
            return
        }
        // 1.0.28 — destroy() 대신 cancel() 로 이전 세션만 정리하고 같은 인스턴스를 재사용한다
        // 1.0.74 — 아직 한 번도 시작하지 않은 첫 세션에서는 cancel() 왕복을 건너뛰고 바로 startListening 한다
        if (sessionUsed) runCatching { recognizer.cancel() }
        sessionUsed = true
        starting = true
        val ok = runCatching { recognizer.startListening(buildIntent()) }.isSuccess
        if (!ok) {
            starting = false
            active = false
            destroyRecognizer()
            onError(SpeechTuning.errorMessage(SpeechTuning.ERROR_START_FAILED), SpeechTuning.ERROR_START_FAILED)
        }
    }

    /** 듣기 정지 — 지금까지 들은 말로 결과를 확정한다 (인스턴스는 유지) */
    fun stop() {
        starting = false
        retryScheduled = false
        runCatching { sr?.stopListening() }
        onListening(false)
    }

    /** 듣던 내용을 버리고 즉시 취소 (음소거 · 통화 종료). 인스턴스는 남겨 다음에 재사용한다 */
    fun cancel() {
        starting = false
        active = false
        retryScheduled = false
        runCatching { sr?.cancel() }
        onListening(false)
    }

    /** 1.0.28 — 인식기를 버린다 (destroy 후 null). 치명적 바인딩 오류 뒤 새로 만들 때 쓴다 */
    fun reset() {
        starting = false
        active = false
        retryScheduled = false
        destroyRecognizer()
    }

    fun destroy() = reset()

    private fun destroyRecognizer() {
        runCatching { sr?.destroy() }
        sr = null
        sessionUsed = false
    }
}
