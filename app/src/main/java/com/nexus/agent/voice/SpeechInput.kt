package com.nexus.agent.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * 1.0.22 — 음성 인식 딜레이 단축 설정값.
 * 말이 끝난 뒤 인식을 확정하기까지 기다리는 침묵 시간을 1500ms → 650ms 로 줄이고,
 * '곧 끝날 것 같다'고 판단하는 시간도 550ms 로 짧게 잡아 말 끝나자마자 결과를 확정한다.
 */
object SpeechTuning {
    const val COMPLETE_SILENCE_MS = 650L
    const val POSSIBLY_COMPLETE_SILENCE_MS = 550L
}

/** 한국어 음성 인식 (기기 내장 음성 인식 엔진 사용, 무료). 메인 스레드에서만 호출한다. */
class SpeechInput(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onListening: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    /** 말소리 크기 0~1 (캐릭터 귀·물결 애니메이션용) */
    private val onLevel: (Float) -> Unit = {},
) {
    private var sr: SpeechRecognizer? = null

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onError("이 기기에서 음성 인식을 쓸 수 없습니다 (Google 음성 인식 또는 Samsung 음성 입력 확인)")
            return
        }
        sr?.destroy()
        sr = SpeechRecognizer.createSpeechRecognizer(ctx).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { onListening(true) }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) { onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { onLevel(0f); onListening(false) }
                override fun onError(error: Int) {
                    onListening(false)
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리를 알아듣지 못했습니다"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요합니다"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식 네트워크 오류"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 인식기가 사용 중입니다"
                        else -> "음성 인식 오류($error)"
                    }
                    onError(msg)
                }
                override fun onResults(results: Bundle?) {
                    onListening(false)
                    val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (t.isNotBlank()) onResult(t) else onError("말소리를 알아듣지 못했습니다")
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // 1.0.22 — 말 끝나자마자 바로 확정 (1500ms → 650ms / 550ms)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SpeechTuning.COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS)
        }
        sr?.startListening(intent)
    }

    fun stop() {
        sr?.stopListening()
        onListening(false)
    }

    fun destroy() {
        sr?.destroy()
        sr = null
    }
}
