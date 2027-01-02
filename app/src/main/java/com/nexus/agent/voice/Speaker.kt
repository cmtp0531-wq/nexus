package com.nexus.agent.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.data.OfflineTtsStore
import com.nexus.agent.ai.await
import com.nexus.agent.ui.LatexMath
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * 1.0.22 — 음성 딜레이 단축 튜닝값 (순수 Kotlin, 단위 테스트 대상).
 *  - ElevenLabs 저지연 모델 `eleven_flash_v2_5` 를 기본으로 쓰고, 예전 기본값(`eleven_multilingual_v2`)이나
 *    빈 값이 저장돼 있으면 자동으로 flash 모델로 바꾼다.
 *  - `optimize_streaming_latency=4` 쿼리로 첫 음성 패킷 대기 시간을 줄인다.
 *    (1.0.28 — `eleven_v3` 이상 신형 모델은 이 파라미터를 거부해 HTTP 400 을 내므로 붙이지 않는다)
 *  - 긴 답변은 마침표·줄바꿈 기준 문장 단위로 쪼개 첫 문장부터 바로 발화한다.
 */
object VoiceTuning {
    const val ELEVEN_FLASH = "eleven_flash_v2_5"
    const val ELEVEN_LEGACY = "eleven_multilingual_v2"
    const val STREAMING_LATENCY = 4
    const val MAX_CHUNK_CHARS = 220

    /**
     * 1.0.31 — ElevenLabs v3 이상에서 오디오 태그([laughs]·[sighs]·[excited] …)의 감정 맥락이
     * 문장마다 끊기지 않도록 크게 묶어 요청·재생하는 최대 글자 수.
     */
    const val AUDIO_TAG_CHUNK_CHARS = 1500

    /** 1.0.31 — ElevenLabs v3 이상 요청의 `voice_settings.stability` (0.0 = Creative/Expressive, 오디오 태그 최대 반영) */
    const val ELEVEN_V3_STABILITY = 0.0

    /**
     * 1.0.29 — 마지막 문장 재생이 끝난 뒤 마이크·오디오 포커스가 바로 덮치지 않도록 기다리는 여유 시간.
     * ElevenLabs/Typecast 재생 완료 → onDone → afterSpeech → 재듣기 전환 사이에 이만큼 두어
     * 끝 음절(약 0.2초)이 잘리지 않게 한다.
     */
    const val TAIL_DELAY_MS = 220L

    /** 1.0.29 — API 음성 재생 속도(MediaPlayer playbackParams) 허용 범위 */
    const val SPEECH_RATE_MIN = 0.6f
    const val SPEECH_RATE_MAX = 1.8f

    /**
     * 1.0.29 — 통화 중 답변을 말로 읽을 때 최대 글자 수 (문장 경계에서 자른다)
     * 1.0.119 [P1-3] — 550자 무조건 절단 제거: 문장 경계 기준으로 여유 있게(2400자) 읽는다.
     */
    const val VOICE_CALL_MAX_CHARS = 2400

    /** 1.0.29 — API 음성 재생에 넣을 재생 속도를 안전 범위로 제한 */
    fun clampSpeed(speed: Float): Float = speed.coerceIn(SPEECH_RATE_MIN, SPEECH_RATE_MAX)

    /**
     * 1.0.37 — 첫 소리 지연(TTFA) 단축을 위한 첫 문장 최대 글자 수.
     * 클라우드 TTS(ElevenLabs · Typecast · Fish Audio)에서 맨 첫 조각만 짧게 잘라 즉시 요청해 1~2초 안에 첫 소리가 나오게 한다.
     * 1.0.88 — 45 → **20자**: 첫 문장 앞부분 짧은 구절만 먼저 합성해 첫 소리를 즉시 출력한다 (로컬 신경망 TTS 포함).
     */
    const val FIRST_FAST_MAX_CHARS = 20

    /**
     * 1.0.80 — 클라우드 TTS 첫 조각 최대 대기 시간 (3.5초 → 1.2초).
     * 1.0.88 — 1.2초 → **0.8초**: 첫 조각이 800ms 안에 오지 않으면 10~60초를 기다리지 않고 즉시 오프라인 신경망 TTS/기기 TTS 로 폴백해 바로 말한다.
     */
    const val FIRST_CHUNK_TIMEOUT_MS = 800L

    /** 1.0.88 — ElevenLabs PCM 실시간 스트림 샘플레이트 (pcm_24000 · 16bit mono) */
    const val PCM_SAMPLE_RATE = 24000
    /** 1.0.88 — 짧은 반복 인사/응답(≤25자) 인메모리 PCM 캐시 최대 글자 수 */
    const val SHORT_REPLY_CACHE_MAX_CHARS = 25
    const val SHORT_REPLY_CACHE_MAX_ENTRIES = 24
    /** 1.0.88 — 이 문장이 짧은 반복 인사/응답으로 메모리 캐시에 둘 대상인가 (순수 Kotlin) */
    fun isShortReplyCacheable(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= SHORT_REPLY_CACHE_MAX_CHARS
    }

    /**
     * 1.0.88 — ElevenLabs PCM 실시간 스트림 주소 (`/stream?output_format=pcm_24000`).
     * 전체 MP3 를 다 받아 MediaPlayer.prepare() 하는 대신, PCM 조각이 도착하는 즉시 AudioTrack 으로 재생한다.
     */
    fun elevenStreamUrl(voiceId: String, modelId: String = ELEVEN_FLASH): String {
        val base = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId/stream?output_format=pcm_24000"
        return if (supportsStreamingLatencyParam(modelId)) "$base&optimize_streaming_latency=$STREAMING_LATENCY" else base
    }

    /** 1.0.80 — 클라우드 TTS 가 연속 이만큼 실패/타임아웃하면 3분 쿨다운에 들어간다 */
    const val CLOUD_FAIL_LIMIT = 2
    const val CLOUD_COOLDOWN_MS = 180_000L

    /**
     * 1.0.80 — 클라우드 TTS 연속 실패 → 쿨다운 정책 (순수 Kotlin · 단위 테스트 대상).
     *  - 연속 [CLOUD_FAIL_LIMIT]회 타임아웃/실패하면 [CLOUD_COOLDOWN_MS] (3분) 동안 클라우드 TTS 를 건너뛰고
     *    다음 턴부터 0ms 로 즉시 오프라인 신경망 TTS(Supertonic-3) 또는 기기 TTS 로 발화한다.
     */
    object CloudCooldown {
        data class State(val failStreak: Int = 0, val untilMs: Long = 0L)

        fun onFailure(state: State, nowMs: Long): State {
            val streak = state.failStreak + 1
            return if (streak >= CLOUD_FAIL_LIMIT) State(0, nowMs + CLOUD_COOLDOWN_MS) else State(streak, state.untilMs)
        }

        fun onSuccess(): State = State(0, 0L)

        fun isCoolingDown(state: State, nowMs: Long): Boolean = nowMs < state.untilMs
    }

    /** 1.0.78 — 통화 스트리밍 첫 조각을 문장 부호 없이도 이 글자 수에 도달하면 바로 말하기 시작한다 */
    const val STREAM_FIRST_FAST_CHARS = 15

    /** 1.0.44 — 첫 조각을 자를 수 있는 최소 경계 위치 (10자 이상) */
    const val FAST_MIN_CUT_CHARS = 10

    /** 1.0.44 — 두 번째 조각 이후 묶음 기준 (220~350자) */
    const val FOLLOWUP_MIN_CHARS = 220
    const val FOLLOWUP_MAX_CHARS = 350

    /** 1.0.44 — 클라우드 TTS 전용 타임아웃(초) · 미리 내려받을 다음 조각 수 */
    const val CONNECT_TIMEOUT_SEC = 5L
    const val READ_TIMEOUT_SEC = 60L // 1.0.52 — 1,500자를 한 번에 합성하면 20초를 넘길 수 있다
    const val CALL_TIMEOUT_SEC = 90L
    const val PREFETCH_AHEAD = 2

    /**
     * 1.0.49 — 통째로 1회 읽기 기준 글자 수.
     * 이 길이 이하의 답변은 절대 쪼개지 않고 **단 1회 TTS 요청**으로 통째로 받아 읽는다
     * (잘게 끊어 읽어 토큰·크레딧을 낭비하거나 중간 내용이 사라지는 문제를 없앤다).
     * 이를 넘는 초대형 답변만 문장 경계에서 이 길이 단위로 안전하게 나눈다.
     */
    const val TTS_SINGLE_MAX_CHARS = 1500

    /**
     * 1.0.49 — TTS 전송용 분할 (순수 Kotlin · 단위 테스트 대상).
     *  - [maxChars] 이하이면 분할 없이 원문 그대로 **1청크**로 돌려준다 (내용 누락 0%).
     *  - 초과하면 문장 끝(. ! ? 줄바꿈) 경계에서 최대 [maxChars] 단위로 나누고,
     *    경계가 없으면 공백 → 그래도 없으면 [maxChars]에서 안전하게 자른다.
     */
    fun splitForTts(text: String, maxChars: Int = TTS_SINGLE_MAX_CHARS): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        if (t.length <= maxChars) return listOf(t)
        val out = mutableListOf<String>()
        var rest = t
        val minBoundary = maxChars / 2
        while (rest.length > maxChars) {
            val window = rest.substring(0, maxChars)
            var cut = -1
            for (i in window.indices.reversed()) {
                if (window[i] in ".!?。！？…\n") {
                    if (i + 1 >= minBoundary) cut = i + 1
                    break
                }
            }
            if (cut < 0) {
                val sp = window.lastIndexOf(' ')
                cut = if (sp >= minBoundary) sp else maxChars
            }
            val head = rest.substring(0, cut).trim()
            if (head.isNotEmpty()) out += head
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private val FAST_CUT_PUNCT = ".!?。！？…,、;:"

    /**
     * 1.0.37 — 첫 문장 프리패치 분할 (순수 Kotlin).
     *  - 맨 첫 조각이 [FIRST_FAST_MAX_CHARS] 자보다 길면 마침표·쉼표 같은 경계에서 빠르게 잘라
     *    "짧은 첫 문장 + 나머지"로 나눠 첫 요청을 바로 보낼 수 있게 한다.
     *  - 나머지 조각은 그대로 뒤에 붙여, 첫 소리가 나오는 동안 백그라운드 async 로 미리 내려받는다.
     *  - ElevenLabs v3 오디오 태그(`[laughs]`, `[excited]` …)가 첫 문장 안에서 반토막 나지 않도록
     *    자를 위치가 태그 내부이면 태그 경계로 옮긴다.
     */
    fun splitFirstFast(chunks: List<String>): List<String> {
        val list = chunks.map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty()) return emptyList()
        val first = list[0]
        val max = FIRST_FAST_MAX_CHARS
        val out = mutableListOf<String>()
        val rest = mutableListOf<String>()
        if (first.length > max) {
            val window = first.substring(0, max)
            // 1.0.44 — 첫 조각은 45자 안팎, 경계는 최소 10자 이상인 구두점/어절에서 자른다
            val punct = window.indexOfLast { it in FAST_CUT_PUNCT }
            var cut = if (punct >= FAST_MIN_CUT_CHARS) punct + 1 else {
                val space = window.lastIndexOf(' ')
                if (space >= FAST_MIN_CUT_CHARS) space else max
            }
            cut = adjustCutForAudioTag(first, cut, max)
            if (cut <= 0) cut = max
            val head = first.substring(0, cut).trim()
            val tail = first.substring(cut).trim()
            if (head.isNotEmpty()) out += head
            if (tail.isNotEmpty()) rest += tail
        } else {
            out += first
        }
        for (i in 1 until list.size) rest += list[i]
        // 1.0.44 — 두 번째 조각 이후는 220~350자 단위로 묶어 API 왕복 횟수를 줄인다
        val restTotal = rest.sumOf { it.length }
        out += if (restTotal > FOLLOWUP_MIN_CHARS) mergeFollowup(rest) else rest
        return out
    }

    /** 1.0.44 — 첫 조각 뒤의 나머지들을 350자 안에서 최대한 묶는다 (350자가 넘는 v3 묶음은 그대로 둠) */
    private fun mergeFollowup(chunks: List<String>): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        fun flush() {
            if (cur.isNotBlank()) out += cur.toString().trim()
            cur.clear()
        }
        for (c in chunks) {
            val t = c.trim()
            if (t.isEmpty()) continue
            if (t.length > FOLLOWUP_MAX_CHARS) {
                flush()
                out += t
                continue
            }
            if (cur.isNotEmpty() && cur.length + 1 + t.length > FOLLOWUP_MAX_CHARS) flush()
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(t)
        }
        flush()
        return out
    }

    /**
     * 1.0.72 — 클라우드 TTS 첫 소리 지연(TTFA) 대폭 단축 분할 (순수 Kotlin · 단위 테스트 대상).
     *  - [FIRST_FAST_MAX_CHARS](45자) 이하의 짧은 답변은 기존 [splitForTts] 결과(1청크) 그대로 보낸다.
     *  - 45자 초과 답변은 문장 경계로 나눈 뒤([splitSentences], [followupMax] 안에서 merge) 맨 첫 조각만
     *    [splitFirstFast] 로 25~45자 안팎까지 떼어 내어 첫 요청을 즉시 보낼 수 있게 한다.
     *  - 나머지 조각은 220~350자 단위로 묶여 뒤에서 병렬 프리패치된다. 내용(단어)은 하나도 사라지지 않는다.
     *  - 1,500자 초대형 답변도 첫 조각은 짧게 떼고 나머지만 [maxChars] 이하로 안전하게 나눈다.
     */
    fun splitCloudFast(
        text: String,
        maxChars: Int = TTS_SINGLE_MAX_CHARS,
        followupMax: Int = FOLLOWUP_MAX_CHARS,
    ): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        if (t.length <= FIRST_FAST_MAX_CHARS) return splitForTts(t, maxChars)
        val sentences = splitSentences(t, maxLen = followupMax, merge = true).ifEmpty { listOf(t) }
        val fast = splitFirstFast(sentences)
            .filter { it.isNotBlank() }
            .flatMap { c -> if (c.length > maxChars) splitForTts(c, maxChars) else listOf(c) }
        return fast.ifEmpty { splitForTts(t, maxChars) }
    }

    // ─────────── 1.0.112 — TTS 목소리 끊김 수리: 문장 단위 병합·연속 재생 ───────────

    /** 1.0.112 — 이보다 짧은 조각(문장 중간에서 잘린 첫 20자 조각·짧은 어절)은 다음 조각과 합쳐 문장 단위로 읽는다 */
    const val NATURAL_MIN_CHARS = 40
    /** 1.0.112 — 문장 경계 병합 최대 길이 (글자) */
    const val NATURAL_MAX_CHARS = 350
    /** 1.0.112 — 문장 종결 부호 */
    val SENTENCE_END_CHARS = charArrayOf('.', '!', '?', '。', '！', '？', '…', '\n')

    /** 1.0.112 — 문장이 종결 부호로 끝나는가 */
    fun endsSentence(text: String): Boolean {
        val t = text.trimEnd()
        return t.isNotEmpty() && t.last() in SENTENCE_END_CHARS
    }

    /**
     * 1.0.112 — TTS 목소리 끊김(뚝뚝) 수리 (순수 Kotlin · 단위 테스트 대상).
     *  - 문장 중간에서 잘린 짧은 조각(예: 20자 첫 조각·쉼표 조각)은 다음 조각과 합쳐 [minChars] 이상의 문장 단위로 만든다.
     *  - [maxChars] 를 넘지 않는 선에서 최대한 문장 경계(. ? ! 줄바꿈)에서 끊는다.
     *  - 조각 내용(글자)은 하나도 버리지 않는다 (조각 경계에는 공백 하나를 넣어 이어 붙인다).
     */
    fun naturalSpeechChunks(
        chunks: List<String>,
        minChars: Int = NATURAL_MIN_CHARS,
        maxChars: Int = NATURAL_MAX_CHARS,
    ): List<String> {
        val parts = chunks.map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size <= 1) return parts
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() {
            val t = cur.toString().trim()
            if (t.isNotEmpty()) out += t
            cur.clear()
        }
        for (p in parts) {
            var rest = p
            while (rest.isNotEmpty()) {
                val gap = if (cur.isEmpty()) 0 else 1
                val room = maxChars - cur.length - gap
                if (room <= 0) {
                    flush()
                    continue
                }
                if (rest.length <= room) {
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(rest)
                    rest = ""
                } else {
                    // 이 조각 전체를 넣으면 최대 길이를 넘는다: 지금 버퍼가 충분히 길고 문장이 끝났으면 먼저 끊는다
                    if (cur.length >= minChars && endsSentence(cur.toString())) {
                        flush()
                        continue
                    }
                    val piece = rest.take(room)
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(piece)
                    rest = rest.substring(room).trimStart()
                    flush()
                }
            }
            // 버퍼가 충분히 길고 문장이 끝났을 때만 끊는다 → 짧은 조각은 다음 조각과 합쳐진다
            if (cur.length >= minChars && endsSentence(cur.toString())) flush()
        }
        flush()
        return out
    }

    /** [cut] 이 `[laughs]` 같은 오디오 태그 내부면 태그 경계로 옮긴다 (태그가 반토막 나지 않게) */
    private fun adjustCutForAudioTag(text: String, cut0: Int, max: Int): Int {
        var cut = cut0
        var i = 0
        while (i < text.length) {
            val open = text.indexOf('[', i)
            if (open < 0) break
            val close = text.indexOf(']', open + 1)
            if (close < 0) break
            if (cut > open && cut <= close) {
                if (open > 0) {
                    cut = open
                } else {
                    // 첫 태그 자체가 경계를 넘는 경우: 태그를 통째로 넣고 바로 뒤 경계까지
                    var c = close + 1
                    while (c < text.length && text[c] == ' ') c++
                    val nextPunct = text.indexOfAny(charArrayOf('.', '!', '?', ',', '\n'), c)
                    cut = if (nextPunct in c until max) nextPunct + 1 else c
                }
                break
            }
            i = close + 1
        }
        return cut.coerceIn(1, text.length)
    }

    private const val SENTENCE_TERMINATORS = ".!?。！？…\n"

    /**
     * 1.0.29 — 말로 읽을 글을 최대 글자 수 안에서 자연스럽게 자른다.
     *  - 최대 글자 수 안에 마침표·물음표·느낌표·줄바꿈 같은 문장 끝 경계가 있으면 그 마지막 경계까지만 자른다.
     *  - 첫 문장부터 너무 길어 경계가 없으면 최대 글자 수 근처의 마지막 공백에서 자른다.
     *  - 공백조차 없으면 최대 글자 수에서 그대로 자른다.
     * 원래 [maxChars] 이하이면 앞뒤 공백만 다듬어 그대로 돌려준다.
     */
    fun trimForSpeech(text: String, maxChars: Int = VOICE_CALL_MAX_CHARS): String {
        val t = text.trim()
        val limit = maxChars.coerceAtLeast(1)
        if (t.length <= limit) return t
        val window = t.substring(0, limit)
        // 너무 앞에서 끊어 짧은 토막만 남기지 않도록, 최대 글자 수의 2/3 이후 경계만 인정한다
        val minBoundary = (limit * 2) / 3
        val boundary = window.indexOfLast { it in SENTENCE_TERMINATORS }
        if (boundary >= minBoundary) return window.substring(0, boundary + 1).trim()
        val space = window.lastIndexOf(' ')
        if (space >= minBoundary) return window.substring(0, space).trim()
        return window.trimEnd()
    }

    /**
     * 1.0.85 — "작업 과정은 말로 하지마 … 최종 완료(또는 실패) 시점에만 짧은 1~2문장으로 보고하라":
     * 기기 조작·자동화 작업의 최종 음성 보고를 첫 1~2문장·최대 [maxChars] 안으로 짧게 자른다.
     */
    const val SHORT_REPORT_MAX_CHARS = 140
    fun shortReport(text: String, maxSentences: Int = 2, maxChars: Int = SHORT_REPORT_MAX_CHARS): String {
        val t = text.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return ""
        val out = StringBuilder()
        var sentences = 0
        var i = 0
        while (i < t.length && sentences < maxSentences && out.length < maxChars) {
            val ch = t[i]
            out.append(ch)
            if (ch in SENTENCE_TERMINATORS) {
                // 문장 끝 부호 다음이 끝이거나 공백·줄바꿈이면 문장 완료로 본다
                val next = t.getOrNull(i + 1)
                if (next == null || next == ' ' || next == '\n') sentences++
            }
            i++
        }
        val s = out.toString().trim()
        return if (s.length > maxChars) trimForSpeech(s, maxChars) else trimForSpeech(s, maxChars)
    }

    /** 설정 모델이 비어 있거나 구형 `eleven_multilingual_v2` 면 저지연 flash 모델로 */
    fun effectiveModel(configured: String): String {
        val m = configured.trim()
        return if (m.isEmpty() || m == ELEVEN_LEGACY) ELEVEN_FLASH else m
    }

    /**
     * 1.0.28 — `optimize_streaming_latency` 파라미터 지원 여부.
     * ElevenLabs 는 v3 이상 신형 모델(`eleven_v3`, `eleven_v4`, `eleven_v3_conversational` …)에서
     * deprecated 된 `optimize_streaming_latency` 를 거부하며 HTTP 400 을 반환한다.
     * 주 버전이 3 이상이면 false → 파라미터를 붙이지 않고, `eleven_flash_v2_5` · `eleven_turbo_v2_5` ·
     * `eleven_multilingual_v2` 등 v2 이하 모델에만 true 로 기존 저지연 옵션을 유지한다.
     */
    fun supportsStreamingLatencyParam(modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        if (m.isEmpty()) return true // 모델을 모르면 기존 기본(flash) 규격 유지
        // 모델 이름의 `_v2_5` · `_v3` · `v4` 같은 버전 표기에서 가장 큰 주 버전을 뽑는다
        val major = Regex("(?:_v|v)(\\d+)").findAll(m)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: return true
        return major < 3
    }

    /**
     * ElevenLabs TTS 요청 주소.
     * 1.0.28 — [modelId] 를 받아 v3 이상 모델이면 `optimize_streaming_latency` 를 빼고 `output_format` 만 보낸다.
     * 기존 2인자 호출(`elevenUrl(voiceId, outputFormat)`)도 기본 모델(ELEVEN_FLASH)로 그대로 호환된다.
     */
    fun elevenUrl(
        voiceId: String,
        outputFormat: String = "mp3_44100_128",
        modelId: String = ELEVEN_FLASH,
    ): String {
        val base = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=$outputFormat"
        return if (supportsStreamingLatencyParam(modelId)) "$base&optimize_streaming_latency=$STREAMING_LATENCY" else base
    }

    /**
     * 긴 글을 문장 단위로 쪼갠다. 마침표·물음표·느낌표·줄바꿈에서 끊고,
     * 한 덩어리가 [maxLen] 을 넘으면 공백/경계에서 더 나눈다.
     */
    fun splitSentences(text: String, maxLen: Int = MAX_CHUNK_CHARS, merge: Boolean = false): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val pieces = mutableListOf<String>()
        val cur = StringBuilder()
        val terminators = ".!?。！？…\n"
        for (ch in t) {
            cur.append(ch)
            if (ch in terminators) {
                // 마침표 뒤에 바로 이어지는 닫는 따옴표·괄호도 같은 문장에 넣는다
                val s = cur.toString().trim()
                if (s.isNotEmpty()) pieces += s
                cur.clear()
            }
        }
        if (cur.isNotBlank()) pieces += cur.toString().trim()
        val out = mutableListOf<String>()
        if (merge) {
            // 1.0.31 — v3 오디오 태그 감정 맥락 유지를 위해 문장을 maxLen 안에서 다시 크게 묶는다
            val joined = StringBuilder()
            fun flush() {
                if (joined.isNotBlank()) out += joined.toString().trim()
                joined.clear()
            }
            for (p in pieces) {
                var rest = p
                while (rest.length > maxLen) {
                    flush()
                    val cut = rest.lastIndexOf(' ', maxLen).takeIf { it > maxLen / 3 } ?: maxLen
                    out += rest.substring(0, cut).trim()
                    rest = rest.substring(cut).trim()
                }
                if (rest.isEmpty()) continue
                if (joined.isNotEmpty() && joined.length + 1 + rest.length > maxLen) flush()
                if (joined.isNotEmpty()) joined.append(' ')
                joined.append(rest)
            }
            flush()
            return out.filter { it.isNotBlank() }
        }
        for (p in pieces) {
            var rest = p
            while (rest.length > maxLen) {
                val cut = rest.lastIndexOf(' ', maxLen).takeIf { it > maxLen / 3 } ?: maxLen
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out += rest
        }
        return out.filter { it.isNotBlank() }
    }

    // ─────────── 1.0.29 — 화면용 본문 · 숨은 음성 대본(tts_script) · 오디오 태그 ───────────

    /** [splitDisplayAndScript] 결과: 화면에 보여 줄 본문과 음성으로 읽을 대본 */
    data class DisplayAndSpeech(val displayText: String, val ttsScript: String)

    // ─────────── 1.0.60 — TTS 대본 태그 모든 변형 차단 ───────────
    //  `[tts_script]`·`<tts_script>`·`(tts_script)`·`【tts_script】`·`[tts-script]`·`[tts script]`·`<tts-script>`·
    //  `[tts_script: ...]`·`tts_script:`·`[음성 대본]` 등 괄호·꺾쇠·전각괄호·밑줄/하이픈/공백 변형을 모두 인식한다.
    //  1.0.61 — 여는 괄호와 닫는 괄호를 서로 섞어 쓴 혼종 괄호(`[tts_script>` · `<tts_script]` · `【tts_script>` · `(tts_script]` …)도
    //  TTS_SCRIPT_OPEN / TTS_SCRIPT_CLOSE / TTS_SCRIPT_BLOCK 이 전부 같은 열기·닫기 괄호 묶음을 쓰므로
    //  열기 괄호 종류와 닫기 괄호 종류가 달라도 100% 같은 태그로 인식해 화면에서 제거한다.
    private const val TTS_OPEN_BR = "[\\[<(<（【{［＜〔]"
    private const val TTS_CLOSE_BR = "[\\]>)）】}］＞〕]"
    private const val TTS_TAG_NAME = "(?:tts[ \\t._-]*script|voice[ \\t._-]*script|음성[ \\t]*대본)"
    private const val TTS_OPEN_SUFFIX = "(?:[ \\t]*[:=：]([^\\]>)）】}］＞〕\\n]*))?[ \\t]*" + TTS_CLOSE_BR

    /** `[tts_script: ...]` 처럼 여는 괄호 안에 덧붙은 대본 조각. `language=ko` 같은 속성은 대본이 아니다. */
    private fun ttsSuffixScript(suffix: String): String {
        val s = suffix.trim()
        if (s.isEmpty()) return ""
        if (s.none { it in '가'..'힣' } && Regex("^[A-Za-z_][A-Za-z0-9_-]*[ \\t]*[=:]").containsMatchIn(s)) return ""
        return s
    }

    private val TTS_SCRIPT_BLOCK = Regex(
        TTS_OPEN_BR + "[ \\t]*" + TTS_TAG_NAME + TTS_OPEN_SUFFIX + "(.*?)" +
            TTS_OPEN_BR + "[ \\t]*/[ \\t]*" + TTS_TAG_NAME + "[ \\t]*" + TTS_CLOSE_BR,
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    // 1.0.61 — 혼종 괄호: 여는 쪽은 TTS_OPEN_BR(아무 괄호·꺾쇠), 닫는 쪽은 TTS_CLOSE_BR(아무 닫는 괄호·꺾쇠)
    //  `[tts_script>` · `<tts_script]` · `【tts_script>` · `(tts_script]` · `{tts_script>` 모두 같은 태그로 잡는다.
    private val TTS_SCRIPT_OPEN = Regex(TTS_OPEN_BR + "[ \\t]*" + TTS_TAG_NAME + TTS_OPEN_SUFFIX, RegexOption.IGNORE_CASE)
    private val TTS_SCRIPT_CLOSE = Regex(TTS_OPEN_BR + "[ \\t]*/[ \\t]*" + TTS_TAG_NAME + "[ \\t]*" + TTS_CLOSE_BR, RegexOption.IGNORE_CASE)

    /** 1.0.60 — 여는 태그 없이 본문 끝에 붙는 단독 라벨 줄(`tts_script:`, `음성 대본:`) */
    private val TTS_LABEL_INLINE = Regex(
        "(?m)^[ \\t]*(?:[-*•>][ \\t]*)?" + TTS_TAG_NAME + "[ \\t]*[:：][ \\t]*(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val TTS_LABEL_LINE = Regex(
        "(?m)^[ \\t]*(?:[-*•>][ \\t]*)?" + TTS_TAG_NAME + "[ \\t]*[:：]?[ \\t]*$",
        RegexOption.IGNORE_CASE,
    )
    private val TTS_LABEL_COLON = Regex("(?:" + TTS_TAG_NAME + ")[ \\t]*[:：]", RegexOption.IGNORE_CASE)
    /** 1.0.60 — 닫는 괄호조차 잘린 `[tts_script`·`<tts_script: 대본` 같은 꼬리도 본문에서 자른다 */
    private val TTS_OPEN_PARTIAL = Regex(
        TTS_OPEN_BR + "[ \\t]*" + TTS_TAG_NAME + "(?:[ \\t]*[:=：][ \\t]*([^\\n]*))?[ \\t\\r\\n]*\\z",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 1.0.31 — 오디오 태그는 영문 소문자·밑줄 3~20자(`[laughs]`, `[sighs]`, `[excited]`, `[curious]`, `[whispers]` …)만.
     * `[1]`·`[2]` 숫자 출처나 `[독서감상문]` 한글 대괄호, `[Note]` 같은 대문자 토큰은 절대 건드리지 않는다.
     */
    private val AUDIO_TAG = Regex("\\[[ \\t]*[a-z_]{3,20}[ \\t]*\\]")

    // ─────────── 1.0.49 — 음성으로 절대 넘어가면 안 되는 태그·수식·장식 기호 ───────────
    private val MOOD_BLOCK = Regex("(?is)<\\s*mood[^>]*>.*?</\\s*mood\\s*>")
    private val MOOD_TAG_ANY = Regex("[\\[(（<]\\s*(?:mood|기분)\\s*[:=：][^\\])）>\\n]{0,30}[\\])）>]|<\\s*/?\\s*mood[^>\\n]{0,30}>", RegexOption.IGNORE_CASE)
    private val REACT_TAG_ANY = Regex("[\\[(（<]\\s*(?:react|리액션|반응)\\s*[:=：]\\s*[^\\])）>\\s]{1,8}\\s*[\\])）>]", RegexOption.IGNORE_CASE)
    private val MD_LINK = Regex("!?\\[([^\\]\\n]{1,200})\\]\\(\\s*[^)\\s]+(?:\\s+\"[^\"]*\")?\\s*\\)")
    private val LATEX_BLOCK = Regex("\\$\\$[\\s\\S]*?\\$\\$")
    private val TABLE_SEP_LINE = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(?:\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$")
    private val DECOR_SYMBOLS = Regex("[★☆●○■□◆◇▶▷◀◁※~^]")
    private val BACKSLASH_CHAR = Regex("\\\\")

    /**
     * 1.0.49 — TTS 직전 공통 정리: 표정·리액션 태그, 마크다운 링크 URL, LaTeX 블록, 표 구분선·파이프,
     * 장식 기호와 백슬래시를 제거한다. [urlReplacement] 는 일반 URL 처리(" " = 제거 · "링크" = 대체).
     * `[tts_script]`·`[/tts_script]` 태그 토큰은 닫히지 않은 열림 태그까지 모두 지운다.
     */
    private fun stripSpeechNoise(input: String, urlReplacement: String): String {
        // 1.0.73 — LaTeX 수식($...$ · $$...$$ · \(...\) · \[...\])은 말로 자연스럽게 읽도록 먼저 한국어 구어로 바꾼다
        var s = LatexMath.replaceMath(input, speech = true)
        s = TTS_SCRIPT_OPEN.replace(s, " ")
        s = TTS_SCRIPT_CLOSE.replace(s, " ")
        s = TTS_LABEL_LINE.replace(s, " ")
        s = TTS_LABEL_COLON.replace(s, " ")
        s = stripRichTags(s)
        s = MOOD_BLOCK.replace(s, " ")
        s = MOOD_TAG_ANY.replace(s, " ")
        s = REACT_TAG_ANY.replace(s, " ")
        s = MD_LINK.replace(s) { m -> m.groupValues[1] }
        s = LATEX_BLOCK.replace(s, " ")
        s = s.replace(Regex("(?s)<!--.*?-->"), " ")
        s = URL_RE.replace(s, urlReplacement)
        s = HTML_TAG_RE.replace(s, " ")
        s = s.lines().filterNot { line ->
            val t = line.trim()
            t.isEmpty() || TABLE_SEP_LINE.matches(t) || (t.count { it == '|' } >= 2 && t.all { it in "|-: \t" })
        }.joinToString("\n")
        s = s.replace('|', ' ')
        s = DECOR_SYMBOLS.replace(s, " ")
        s = BACKSLASH_CHAR.replace(s, " ")
        s = s.replace(Regex("[{}]+"), " ")
        return s
    }

    private fun tidyText(s: String): String = s
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" ?\\n ?"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /**
     * 1.0.29 — AI 응답을 화면용 본문([displayText])과 음성 읽기용 대본([ttsScript])으로 분리한다.
     *  - `[tts_script]...[/tts_script]` 블록은 본문에서 완전히 제거한다(채팅에 절대 노출하지 않는다).
     *  - 닫는 태그가 없거나 `[/tts_script]` 가 잘린 미완성 블록도 여는 태그 뒤 전부를 대본으로 본다.
     *  - 블록이 없으면 본문을 그대로 돌려주고, 대본은 본문으로 폴백한다.
     *  - 1.0.31 — 모델이 본문에 직접 쓴 `[laughs]`·`[curious]` 같은 오디오 태그는 화면 표시용
     *    [displayText] 에서 **무조건 제거**한다(단 `[1]`·`[2]` 출처와 `[독서감상문]` 한글 대괄호는 유지).
     *    반대로 [ttsScript] 에서는 `[tts_script]` 안의 태그든 본문에 있던 태그든 그대로 살려
     *    ElevenLabs v3 감정 연기가 먹히게 한다(v2 이하·기기 TTS 는 Speaker.say 의 cleanText 가 지운다).
     */
    fun splitDisplayAndScript(rawText: String): DisplayAndSpeech {
        val raw = rawText ?: ""
        val scripts = mutableListOf<String>()
        fun addScript(part: String) {
            val cleaned = TTS_SCRIPT_CLOSE.replace(TTS_SCRIPT_OPEN.replace(part, " "), " ").trim()
            if (cleaned.isNotEmpty()) scripts += cleaned
        }
        // 1) 닫힌 블록을 모두 걷어 내고 내부 대본을 모은다 (모든 괄호·꺾쇠·전각괄호 변형)
        var body = TTS_SCRIPT_BLOCK.replace(raw) { m ->
            addScript(ttsSuffixScript(m.groupValues[1]))
            addScript(m.groupValues[2])
            " "
        }
        // 2) 닫는 태그가 없는 미완성(스트리밍·잘림) 블록: 여는 태그(또는 `[음성 대본]`) 뒤 전부를 대본으로 본다
        TTS_SCRIPT_OPEN.find(body)?.let { m ->
            addScript(ttsSuffixScript(m.groupValues[1]))
            addScript(body.substring(m.range.last + 1))
            body = body.substring(0, m.range.first)
        }
        // 3) 1.0.60 — 여는 태그 없이 `tts_script:`·`[음성 대본]`·`음성 대본:` 라벨 줄이 붙은 경우도 대본으로 분리
        TTS_OPEN_PARTIAL.find(body)?.let { m ->
            addScript(ttsSuffixScript(m.groupValues[1]))
            body = body.substring(0, m.range.first)
        }
        TTS_LABEL_INLINE.find(body)?.let { m ->
            addScript(m.groupValues[1])
            addScript(body.substring(m.range.last + 1))
            body = body.substring(0, m.range.first)
        }
        TTS_LABEL_LINE.find(body)?.let { m ->
            addScript(body.substring(m.range.last + 1))
            body = body.substring(0, m.range.first)
        }
        // 4) 짝 없는 닫는 태그·남은 태그 표시 제거 + 빈 줄 정리
        body = TTS_SCRIPT_CLOSE.replace(body, " ")
        body = TTS_SCRIPT_OPEN.replace(body, " ")
        body = TTS_LABEL_LINE.replace(body, " ")
        body = tidyText(body)
        var script = scripts.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        // 대본이 비면 본문을 대본으로 폴백하되, 이때도 본문에 있던 오디오 태그는 살려 둔다
        if (script.isEmpty()) script = body
        var display = body
        // 대본 블록만 있고 본문이 비면 대본으로 빈 말풍선을 막는다 (태그 기호는 완전히 벗긴 뒤)
        if (display.isEmpty() && script.isNotEmpty()) display = stripAudioTags(script)
        // 1.0.31 — 화면 표시용 본문에서만 오디오 태그를 모두 지운다([1]·[독서감상문] 등은 유지)
        display = tidyText(stripAudioTags(display))
        return DisplayAndSpeech(display, script)
    }

    /**
     * 1.0.29 — 오디오 태그(`[laughs]`, `[sighs]`, `[excited]` …)를 살려서 보낼 수 있는 엔진·모델인지.
     * ElevenLabs 의 v3 이상 모델(eleven_v3, eleven_v4, eleven_v3_conversational …)에서만 true.
     * 1.0.32 — Fish Audio 의 s3-pro-free · s3-pro · s2.1-pro · drama-3 모델도 true (ElevenLabs v3 와 같은 [tag] 인라인 태그 지원).
     * 기기 TTS · Typecast · ElevenLabs v2 이하(flash 등)에서는 false → 태그를 벗겨 내고 읽는다.
     */
    fun supportsAudioTags(ttsEngine: String, modelId: String): Boolean {
        val eng = ttsEngine.trim().lowercase()
        val m = modelId.trim().lowercase()
        if (m.isEmpty()) return false
        if (eng == "fish") return FishTuning.supportsAudioTags(m)
        if (eng != "elevenlabs") return false
        val major = Regex("(?:_v|v)(\\d+)").findAll(m)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: return false
        return major >= 3
    }

    /**
     * 1.0.31 — `[laughs]`·`[sighs]`·`[excited]`·`[curious]`·`[whispers]`·`[warmly]`·`[chuckles]`·`[gasp]` 같은
     * 영문 소문자 오디오 태그만 지운다. `[1]`·`[2]` 숫자 출처, `[독서감상문]` 한글 대괄호, `[Note]` 대문자 토큰은 그대로 둔다.
     */
    fun stripAudioTags(text: String): String = text.replace(AUDIO_TAG, " ")

    // ─────────── 1.0.39 — 리치 출력 명령어({boxstart}·퀴즈·도표·위젯) 음성 정리 ───────────

    private val RICH_WIDGET_BLOCK = Regex("\\{\\s*(widget|sim)(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*(?:widget|sim)\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_BOX_BLOCK = Regex("\\{\\s*boxstart(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*(?:boxend|/\\s*boxstart)\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_QUIZ_MC_BLOCK = Regex("\\{\\s*quiz_mc(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*quiz_mc\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_QUIZ_SA_BLOCK = Regex("\\{\\s*quiz_sa(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*quiz_sa\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_CHART_BLOCK = Regex("\\{\\s*chart(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*chart\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_CALLOUT_BLOCK = Regex("\\{\\s*callout(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*callout\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_STEPS_BLOCK = Regex("\\{\\s*steps(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*steps\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_SPOILER_BLOCK = Regex("\\{\\s*spoiler(?:\\s*:\\s*([^}]*))?\\}([\\s\\S]*?)\\{\\s*/\\s*spoiler\\s*\\}", RegexOption.IGNORE_CASE)
    private val RICH_ANY_TAG = Regex("\\{\\s*/?\\s*(?:boxstart|boxend|quiz_mc|quiz_sa|chart|callout|steps|spoiler|widget|sim)(?:\\s*:[^}]*)?\\}", RegexOption.IGNORE_CASE)

    private fun richFirstField(body: String): String =
        body.replace("\r\n", "\n").split('|', '\n').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    private fun richChartSpeech(args: String, body: String): String {
        val parts = args.split(':')
        val title = parts.drop(1).joinToString(":").trim().ifBlank { if (parts.firstOrNull()?.trim()?.lowercase() in listOf("bar", "line", "pie")) "" else args.trim() }
        val items = body.replace("\r\n", "\n").split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            .map { it.replace(':', ' ').replace('：', ' ').replace(Regex("\\s+"), " ").trim() }
        val joined = items.joinToString(", ")
        return listOf(title, joined).filter { it.isNotBlank() }.joinToString(". ")
    }

    /**
     * 1.0.39 — 리치 블록 명령어를 음성(TTS)이 기호·태그·HTML 코드를 그대로 읽지 않도록 정리한다 (순수 Kotlin).
     *  - `{widget}...{/widget}` / `{sim}...{/sim}` 는 내부 HTML·JS 코드를 통째로 지우고 안내 문장만 남긴다.
     *  - `{boxstart}...{boxend}`, `{callout}`, `{spoiler}` 는 안쪽 글 내용을 살린다.
     *  - `{quiz_mc}`, `{quiz_sa}` 는 질문만 읽고, `{chart}` 는 제목과 라벨·값을 짧게 요약한다.
     *  - `{steps}` 는 항목을 쉼표로 이어 읽는다.
     */
    fun stripRichTags(text: String): String {
        if (text.isEmpty()) return text
        var s = text
        s = RICH_WIDGET_BLOCK.replace(s) { m ->
            val title = m.groupValues[2].trim()
            if (title.isNotEmpty()) " ${title}: 화면에서 직접 조작해 볼 수 있어요. " else " 화면에서 직접 조작하는 인터랙티브 시뮬레이션이 있어요. "
        }
        s = RICH_BOX_BLOCK.replace(s) { m -> " " + m.groupValues[2].trim() + " " }
        s = RICH_QUIZ_MC_BLOCK.replace(s) { m -> " " + richFirstField(m.groupValues[2]) + " " }
        s = RICH_QUIZ_SA_BLOCK.replace(s) { m -> " " + richFirstField(m.groupValues[2]) + " " }
        s = RICH_CHART_BLOCK.replace(s) { m -> " " + richChartSpeech(m.groupValues[1], m.groupValues[2]) + " " }
        s = RICH_CALLOUT_BLOCK.replace(s) { m -> " " + m.groupValues[1].trim() + ". " + m.groupValues[2].trim() + " " }
        s = RICH_STEPS_BLOCK.replace(s) { m ->
            " " + m.groupValues[2].split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ") + " "
        }
        s = RICH_SPOILER_BLOCK.replace(s) { m -> " " + m.groupValues[2].trim() + " " }
        s = RICH_ANY_TAG.replace(s, " ")
        return s
    }

    /**
     * 1.0.36 — API 음성(Fish·ElevenLabs·Typecast)이 실패해 기기 TTS 로 폴백할 때 [laughs] 같은 오디오 태그를
     * 반드시 지우고 빈 조각을 걸러 낸다 (기계가 "레프스"라고 읽지 않게).
     * 1.0.39 — 리치 블록 태그·HTML 코드도 함께 제거한다.
     */
    fun stripForSystemTts(chunks: List<String>): List<String> =
        chunks.map { stripRichTags(stripAudioTags(it)).replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }

    /**
     * 1.0.31 — ElevenLabs TTS 요청 JSON 본문.
     *  - v3 이상([supportsAudioTags] true)이면 `voice_settings: {"stability": 0.0}`(Creative/Expressive 모드)만 넣어
     *    `[laughs]`·`[sighs]`·`[excited]` 같은 오디오 태그가 강하게 살아나게 한다.
     *    ElevenLabs v3 는 `voice_settings` 에 `stability` 외 필드(style·similarity_boost 등)를 넣으면 400 오류를 낸다.
     *  - v2 이하 모델에는 `voice_settings` 를 넣지 않는다.
     */
    fun elevenRequestBody(text: String, modelId: String): JSONObject {
        val body = JSONObject().put("text", text.take(2500)).put("model_id", modelId)
        if (supportsAudioTags("elevenlabs", modelId)) {
            body.put("voice_settings", JSONObject().put("stability", ELEVEN_V3_STABILITY))
        }
        return body
    }

    /**
     * 1.0.29 — 읽을 글 정리.
     *  - `[tts_script]` 표시는 어떤 엔진에서도 읽지 않는다.
     *  - [keepAudioTags] 가 true(ElevenLabs v3 이상)일 때만 `[laughs]` 같은 오디오 태그를 살리고,
     *    아니면 [stripAudioTags] 로 지워 기계가 "레프스"라고 읽지 않게 한다.
     */
    /**
     * 1.0.47 — 음성 읽기 직전 코드 읽기 원천 차단 (순수 Kotlin · 단위 테스트 대상).
     *  - 코딩 모드이거나 AI 가 [tts_script] 를 빼먹었더라도 코드 펜스(```...```), `{widget}...`, `{boxstart}...`,
     *    HTML 태그(`<!doctype html>`, `<div …>`), URL, 코드 같은 줄을 싹 제거한다.
     *  - 남은 본문이 비거나 코드뿐이면 "코드 작성 끝났어. 아티팩트 열어서 확인해 봐." 로 깔끔히 바꿔 절대 코드를 읽지 않는다.
     */
    const val CODE_ONLY_SPEECH = "코드 작성 끝났어. 아티팩트 열어서 확인해 봐."

    private val CODE_FENCE_BLOCK = Regex("```[\\s\\S]*?(?:```|$)")
    private val HTML_TAG_RE = Regex("(?i)</?[a-zA-Z][a-zA-Z0-9-]*(\\s[^>]*)?>")
    private val URL_RE = Regex("(?:https?://|www\\.)[^\\s가-힣)]+")
    private val CITE_RE = Regex("\\[\\d{1,3}(?:\\s*,\\s*\\d{1,3})*]")
    private val RANGE_RE = Regex("(\\d)\\s*~\\s*(\\d)")
    private val CODE_LINE_START = Regex("^(?:const|let|var|function|import|return|class|public|private|def|if\\s*\\(|for\\s*\\(|while\\s*\\()")
    private val CODE_LINE_HINT = Regex("[{};=<>]|=>|\\b(function|const|let|var|return|import|class|public|private|def|if\\s*\\(|for\\s*\\(|while\\s*\\(|console\\.|document\\.|window\\.|addEventListener)\\b")

    /**
     * 1.0.47 — 음성 읽기 직전 코드 읽기 원천 차단 (순수 Kotlin · 단위 테스트 대상).
     * 1.0.49 — 표정·리액션 태그(`[mood:...]`·`[react:...]`), `[tts_script]` 태그, 리치 블록, 마크다운 링크 URL,
     * 표 구분선·파이프, 장식 기호, LaTeX 블록·백슬래시를 TTS 에서 완전히 제거한다.
     * 200자를 넘는 정상 한국어 문단을 코드로 오인해 통째로 버리던 조건도 제거했다.
     */
    /**
     * 1.0.52 — 예전에는 "* 첫째 항목"·"**중요한** 문장"·"매출 = 3억" 처럼 `*` 나 `=` 가 들어간 줄을 코드로 보고 통째로 건너뛰어
     * 답변 일부가 읽히지 않았다. 한글 문장이면 읽고, 코드 모양일 때만 버린다.
     */
    internal fun isCodeLine(t: String): Boolean {
        if (t.startsWith("/*") || t.startsWith("//") || t.startsWith("*/")) return true
        if (!CODE_LINE_HINT.containsMatchIn(t)) return false
        if (t.endsWith(";") || t.endsWith("{") || t.contains("=>") || CODE_LINE_START.containsMatchIn(t)) return true
        val hangul = t.count { it in '가'..'힣' }
        return if (hangul == 0) t.any { it in "{};=<>" } else hangul * 5 < t.length
    }

    fun stripForSpeech(text: String): String {
        if (text.isBlank()) return ""
        // 1.0.52 — 참고문헌 목록은 읽지 않는다
        var s = TTS_SCRIPT_BLOCK.replace(text, " ").substringBefore("\n## 참고문헌")
        s = RANGE_RE.replace(CITE_RE.replace(s, ""), "$1에서 $2")
        s = CODE_FENCE_BLOCK.replace(s, " ")
        s = stripSpeechNoise(s, " ")
        // 코드 같은 줄(중괄호·세미콜론·함수 선언 등)은 통째로 버린다
        val kept = s.lines().filterNot { line ->
            val t = line.trim()
            t.isNotEmpty() && isCodeLine(t)
        }
        s = kept.joinToString(" ")
        s = s.replace(Regex("[{|}]+"), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 통화 스트림 원문 → 말할 텍스트 (순수 문자열 정리).
     *  - `[tts_script]`·`[음성 대본]` 같은 대본 태그가 보이면 null (스트리밍 발화 중단 · 태그 누출 방지).
     *  - `[mood:...]`·`[react:...]` 태그와 오디오 태그는 말하지 않는다.
     */
    fun streamSpeechForVoice(raw: String): String? {
        if (TTS_SCRIPT_OPEN.containsMatchIn(raw) || TTS_SCRIPT_CLOSE.containsMatchIn(raw) ||
            TTS_OPEN_PARTIAL.containsMatchIn(raw) || TTS_LABEL_INLINE.containsMatchIn(raw) ||
            TTS_LABEL_LINE.containsMatchIn(raw) || TTS_LABEL_COLON.containsMatchIn(raw)
        ) return null
        var s = MOOD_TAG_ANY.replace(raw, "")
        s = REACT_TAG_ANY.replace(s, "")
        s = AUDIO_TAG.replace(s, " ")
        s = s.replace('\n', ' ').replace('\r', ' ')
        s = s.replace(Regex("[ \\t]{2,}"), " ")
        return s.trim()
    }

    /**
     * 아직 말하지 않은 텍스트 [tail] 에서 "완성된 문장" 이 끝나는 위치(다음 인덱스)를 돌려준다 (없으면 0).
     * 마침표 뒤에 숫자가 바로 오면(소수 3.14) 문장 끝으로 보지 않는다.
     */
    fun streamSentenceEnd(tail: String): Int {
        var end = 0
        for (i in tail.indices) {
            val c = tail[i]
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' || c == '…' || c == '\n') {
                if (c == '.' && i + 1 < tail.length && tail[i + 1].isDigit()) continue
                val cut = i + 1
                if (tail.substring(0, cut).trim().length >= 2) end = cut
            }
        }
        return end
    }

    /**
     * 1.0.78 — 통화 스트리밍 첫 조각을 더 빠르게 자른다.
     *  - 첫 문장 부호(. ! ? … 줄바꿈)가 있으면 바로 그 위치까지.
     *  - 부호가 아직 없어도 [STREAM_FIRST_FAST_CHARS](15자) 이상 차면 공백 경계(없으면 15자)에서 잘라
     *    첫 프리패치를 즉시 시작한다. (0 이면 아직 말할 만큼 차지 않았다는 뜻)
     */
    fun streamFirstChunkEnd(tail: String): Int {
        val sentence = streamSentenceEnd(tail)
        if (sentence > 0) return sentence
        val t = tail.trimStart()
        if (t.length < STREAM_FIRST_FAST_CHARS) return 0
        val lead = tail.length - t.length
        val window = t.take(STREAM_FIRST_FAST_CHARS)
        val sp = window.lastIndexOf(' ')
        val cut = if (sp >= STREAM_FIRST_FAST_CHARS / 2) sp + 1 else window.length
        return lead + cut
    }

    fun cleanText(text: String, keepAudioTags: Boolean = false): String {
        // 1.0.49 — 표정·리액션 태그·마크다운 링크·표·수식·장식 기호·리치 태그를 음성에서 완전히 제거
        var s = stripSpeechNoise(text, "링크")
        s = s.replace(Regex("[*#`>_]+"), " ")
        s = s.replace(Regex("https?://\\S+"), "링크")
        if (!keepAudioTags) s = stripAudioTags(s)
        return s.replace(Regex("\\s+"), " ").trim()
    }
}

/**
 * 1.0.41 — 기기 기본 TTS 목소리(인터넷이 없을 때) 선택 로직 (순수 Kotlin · 단위 테스트 대상).
 *  - "" 자동 / "male_tone" 남성 톤 / "female_tone" 여성 톤 / 또는 설치된 한국어 voice 실제 이름
 *  - 실제 남성 음성이 기기에 없으면 pitch 0.78 로 자연스러운 남성 톤을 만든다
 */
object SystemVoiceTuning {
    const val AUTO = ""
    const val MALE = "male_tone"
    const val FEMALE = "female_tone"
    const val MALE_PITCH = 0.78f
    const val FEMALE_PITCH = 1.05f
    const val AUTO_PITCH = 1.0f

    data class Pick(val voiceName: String = "", val pitch: Float = AUTO_PITCH)

    /**
     * 목소리 이름에서 성별 힌트 추정 ("female" 안의 "male" 을 먼저 걸러낸다).
     * 1.0.42 — 삼성/구글 한국어 TTS 코드명 힌트 추가:
     *  - 여성 후보: `smtf`(삼성 SMTf) · `kof` · `kod`
     *  - 남성 후보: `smtm`(삼성 SMTm) · `ism` · `koc`
     */
    fun genderOf(voiceName: String): String {
        val n = voiceName.lowercase()
        if (n.contains("female") || n.contains("woman") || n.contains("여")) return FEMALE
        if (n.contains("smtf") || n.contains("kof") || n.contains("kod")) return FEMALE
        if (n.contains("male") || n.contains("man") || n.contains("남")) return MALE
        if (n.contains("smtm") || n.contains("ism") || n.contains("koc")) return MALE
        return ""
    }

    /** 설정값과 기기에 설치된 한국어 voice 목록으로 실제 voice 이름과 pitch 를 정한다. */
    fun resolve(setting: String?, installedKoreanVoices: List<String>): Pick {
        val voices = installedKoreanVoices.filter { it.isNotBlank() }.distinct()
        val s = setting?.trim().orEmpty()
        return when {
            s.isEmpty() -> Pick("", AUTO_PITCH)
            s == MALE -> {
                val male = voices.firstOrNull { genderOf(it) == MALE }
                if (male != null) Pick(male, AUTO_PITCH) else Pick("", MALE_PITCH)
            }
            s == FEMALE -> {
                val female = voices.firstOrNull { genderOf(it) == FEMALE }
                if (female != null) Pick(female, AUTO_PITCH) else Pick("", FEMALE_PITCH)
            }
            voices.contains(s) -> Pick(s, AUTO_PITCH)
            else -> Pick("", AUTO_PITCH)
        }
    }

    fun label(setting: String?): String = when (val s = setting?.trim().orEmpty()) {
        "" -> "자동 (기기 기본)"
        MALE -> "남성 톤"
        FEMALE -> "여성 톤"
        else -> s
    }
}

/** 1.0.42 — 기기 TTS 음성 한 줄 요약 (순수 Kotlin, 단위 테스트 대상) */
data class SystemVoiceInfo(
    val name: String,
    val language: String,
    val networkRequired: Boolean,
)

/**
 * 1.0.42 — 기기 기본 TTS 음성의 오프라인 필터 (순수 Kotlin · 단위 테스트 대상).
 *  - 한국어(ko) 음성 중 `isNetworkConnectionRequired == false` 인 "진짜 오프라인 음성"만 선택 후보로 남긴다.
 *  - 인터넷이 필요한 음성은 `(인터넷 필요)` 꼬리표를 붙여 안내만 하고 선택 후보에서는 뺀다.
 *    → 인터넷이 없을 때 동작하지 않는 목소리로 대체되는 문제를 막는다.
 */
object SystemVoiceFilter {
    const val ONLINE_SUFFIX = " (인터넷 필요)"

    /** locale language 코드가 한국어(ko / ko-KR 등)인지 */
    fun isKorean(lang: String): Boolean {
        val l = lang.trim().lowercase()
        return l == "ko" || l.startsWith("ko-") || l.startsWith("ko_")
    }

    /** 오프라인에서 실제로 읽을 수 있는 한국어 음성인지 */
    fun isOfflineUsable(v: SystemVoiceInfo): Boolean =
        v.name.isNotBlank() && isKorean(v.language) && !v.networkRequired

    /** 선택 후보: 오프라인 지원 한국어 음성 이름 (중복 제거 · 정렬) */
    fun offlineKorean(voices: List<SystemVoiceInfo>): List<String> =
        voices.filter { isOfflineUsable(it) }.map { it.name.trim() }.distinct().sorted()

    /** 온라인 전용 한국어 음성 안내 라벨 (이름 + " (인터넷 필요)") */
    fun onlineOnlyLabels(voices: List<SystemVoiceInfo>): List<String> =
        voices.filter { it.name.isNotBlank() && isKorean(it.language) && it.networkRequired }
            .map { it.name.trim() + ONLINE_SUFFIX }.distinct().sorted()
}

/**
 * 음성 출력.
 *  - 기본: 기기 내장 TTS (무료, 오프라인 가능)
 *  - 선택: ElevenLabs / Typecast (설정에서 키·Voice ID·모델 입력). 실패하면 자동으로 기기 TTS 로 이어서 읽는다.
 *  - 1.0.22: 문장 단위로 쪼개 첫 문장부터 즉시 발화 (기기 TTS 는 QUEUE_FLUSH → QUEUE_ADD,
 *    ElevenLabs 는 문장별 요청을 미리 받아 두고 이어서 재생).
 *  - 1.0.25: Typecast TTS(POST /v1/text-to-speech, X-API-KEY)를 같은 문장 단위 선재생 파이프라인으로 재생.
 */
/**
 * 1.0.74 — "왜?" 같은 짧은 고정 안내음 전용 로컬 파일 캐시 (순수 Kotlin · 단위 테스트 대상).
 *  - 첫 1회만 클라우드 TTS API 로 받아 `wake_why_{engine}_{voiceId}….mp3` 파일로 저장하고,
 *    다음부터는 캐시 파일이 있으면 네트워크 요청 없이 **0ms 로 바로 재생**한다.
 *  - 캐시 이름에 TTS 엔진·목소리 ID·모델·감정(·Typecast 속도)이 들어가므로 설정에서 목소리를 바꾸면
 *    자동으로 새 목소리로 한 번 더 받아 캐시한다.
 *  - 1.0.90: 재생이 **완전히 끝난 뒤** 완료를 알린다(조기 리턴 제거 — "왜?"가 마이크에 씹히던 버그 수리). 안전 타임아웃은 [PLAY_SAFETY_TIMEOUT_MS].
 */
object ShortPhraseCache {
    const val PREFIX_WAKE_WHY = "wake_why"
    const val PREFIX_END_STOP = "end_stop"
    const val PREFIX_END_SILENT = "end_silent"
    /** 1.0.90 — 캐시 재생 완료(OnCompletionListener)가 오지 않는 이상 상황에서만 반환하는 안전 타임아웃 (조기 리턴 없음) */
    const val PLAY_SAFETY_TIMEOUT_MS = 6000L
    /** 이보다 긴 문장은 고정 안내음 캐시 대상이 아니다 */
    const val MAX_CACHED_CHARS = 16

    /** 고정 안내음 문장 → 캐시 종류. 목록에 없으면 null (일반 TTS 경로) */
    fun prefixFor(text: String): String? = when (val t = text.trim()) {
        ContinuousVoiceFlow.WAKE_REPLY, "왜" -> PREFIX_WAKE_WHY
        ContinuousVoiceFlow.END_REPLY_STOP -> PREFIX_END_STOP
        ContinuousVoiceFlow.END_REPLY_SILENT -> PREFIX_END_SILENT
        else -> if (t.length <= 3 && t.all { it == '왜' || it == '?' || it == '!' || it == ' ' }) PREFIX_WAKE_WHY else null
    }

    private fun safe(raw: String): String =
        raw.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(48).ifEmpty { "x" }

    /**
     * 캐시 파일 이름 — `wake_why_{engine}_{voiceId}[_{model}][_{emotion}][_t{tempo}].mp3`
     * 엔진·목소리·모델·감정·속도가 다르면 이름도 달라져 자동으로 새로 받는다.
     */
    fun fileName(
        prefix: String, engine: String, voiceId: String,
        model: String = "", emotion: String = "", tempo: Double? = null,
    ): String {
        val base = "${safe(prefix)}_${safe(engine)}_${safe(voiceId)}"
        val extras = mutableListOf<String>()
        if (model.isNotBlank()) extras += safe(model)
        if (emotion.isNotBlank()) extras += safe(emotion)
        if (tempo != null) extras += "t" + String.format(Locale.US, "%.2f", tempo)
        return if (extras.isEmpty()) "$base.mp3" else "${base}_${extras.joinToString("_")}.mp3"
    }

    fun file(
        cacheDir: File, prefix: String, engine: String, voiceId: String,
        model: String = "", emotion: String = "", tempo: Double? = null,
    ): File = File(cacheDir, fileName(prefix, engine, voiceId, model, emotion, tempo))

    /** 캐시 히트: 파일이 있고 비어 있지 않다 */
    fun isHit(f: File): Boolean = f.isFile && f.length() > 0L
}

class Speaker(private val app: NexusApp) {

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = mutableListOf<Pair<String, (() -> Unit)?>>()
    private val callbacks = ConcurrentHashMap<String, () -> Unit>()
    private var player: MediaPlayer? = null
    /** ElevenLabs / Typecast 공용 재생 작업 */
    private var cloudJob: Job? = null
    /** 1.0.88 — 지금 재생 중인 PCM AudioTrack (stop() 시 즉시 정지 · 메모리 직접 재생) */
    @Volatile private var pcmTrack: AudioTrack? = null
    /** 1.0.112 — 한 발화 세션(답변 하나) 동안 AudioTrack 하나를 재사용해 조각 사이 무음 갭을 없앤다 */
    @Volatile private var pcmSessionTrack: AudioTrack? = null
    private var pcmSessionRate: Int = 0
    private var pcmSessionSpeed: Float = 1f
    @Volatile private var pcmSessionFrames: Long = 0L
    @Volatile private var pcmSessionChars: Int = 0
    private var pcmTick: Runnable? = null
    /** 1.0.112 — 발화 세션당 오디오 포커스 1회 획득 유지 (조각마다 요청/해제 반복 금지) */
    @Volatile private var audioFocusHeld: Boolean = false
    /** 1.0.88 — 지금 진행 중인 ElevenLabs PCM 스트림 요청 (stop() 시 취소) */
    @Volatile private var pcmCall: okhttp3.Call? = null
    /** 1.0.88 — 짧은 반복 인사/응답(≤25자) 인메모리 PCM 캐시 (네트워크 없이 0ms 재생) */
    private val pcmCache = ConcurrentHashMap<String, ByteArray>()
    private var seq = 0
    /** 기기 TTS 에 넣어 둔 문장 수 — 마지막 문장이 끝나야 speaking=false */
    private var queued = 0
    /** 1.0.36 — 다른 오디오에 묻히지 않도록 말하는 동안 오디오 포커스를 잡는다 */
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    /**
     * 1.0.48 — 현재 발화 세션이 시작된 시각 (첫 TTS 시작 시각).
     * 스트리밍이 끝난 뒤 최종 말풍선이 "지금 말한 위치"에서 타이핑을 이어받게 하는 기준이다.
     * 발화 세션이 완전히 끝나면(재생·프리패치 큐가 모두 비면) 0 으로 돌아간다.
     */
    private val _speechStartedAt = MutableStateFlow(0L)
    val speechStartedAt: StateFlow<Long> = _speechStartedAt

    /**
     * 1.0.49 — 실제 스피커에서 소리가 나온 위치 기준으로 '지금까지 말한 글자 수'.
     *  - 클라우드 TTS(MediaPlayer): currentPosition / duration 비율로 33ms 마다 갱신
     *  - 기기 TTS(TextToSpeech): onRangeStart(start, end) 로 갱신, 미지원 기기는 시간 추정 폴백
     *  - 오프라인 신경망 TTS: MediaPlayer 비율로 갱신
     * 발화 세션 종료·stop() 시 0 으로 돌아간다.
     */
    private val _spokenChars = MutableStateFlow(0)
    val spokenChars: StateFlow<Int> = _spokenChars

    /** 1.0.49 — 이번 발화 세션에서 읽는 전체 정제 글자 수 (화면 본문 비율 매핑 기준) */
    private val _speechTotalChars = MutableStateFlow(0)
    val speechTotalChars: StateFlow<Int> = _speechTotalChars

    /**
     * 1.0.53 — 발화 세션이 끝난 시각. 말풍선이 "스피커가 이미 다 읽고 끝났다"를 구분해
     * 0부터 다시 타이핑하지 않고 바로 전체를 보여 주는 데 쓴다.
     */
    private val _speechEndedAt = MutableStateFlow(0L)
    val speechEndedAt: StateFlow<Long> = _speechEndedAt

    /** 1.0.80 — 클라우드 TTS 연속 실패 카운트·쿨다운 종료 시각 (3분) */
    @Volatile private var cloudFailStreak: Int = 0
    @Volatile private var cloudCooldownUntil: Long = 0L

    /** 지금 클라우드 TTS 가 쿨다운 중인가 (연속 2회 실패 뒤 3분 동안 0ms 로 오프라인/기기 TTS 발화) */
    fun isCloudCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean =
        VoiceTuning.CloudCooldown.isCoolingDown(VoiceTuning.CloudCooldown.State(cloudFailStreak, cloudCooldownUntil), nowMs)

    private fun recordCloudFailure() {
        val st = VoiceTuning.CloudCooldown.onFailure(VoiceTuning.CloudCooldown.State(cloudFailStreak, cloudCooldownUntil), System.currentTimeMillis())
        cloudFailStreak = st.failStreak
        cloudCooldownUntil = st.untilMs
    }

    private fun resetCloudFailure() {
        val st = VoiceTuning.CloudCooldown.onSuccess()
        cloudFailStreak = st.failStreak
        cloudCooldownUntil = st.untilMs
    }

    /** 1.0.80 — 실제 스피커에서 소리가 나오고 있는가 (발화 중 + 실제 재생 시작 시각이 기록됨) */
    val isAudioActuallyPlaying: Boolean get() = _speaking.value && _speechStartedAt.value > 0L

    /** 1.0.80 — 이번 발화의 진행률 0..1 (spokenChars / speechTotalChars) */
    val speechProgress: Float
        get() {
            val t = _speechTotalChars.value
            return if (t <= 0) 0f else (_spokenChars.value.toFloat() / t.toFloat()).coerceIn(0f, 1f)
        }

    /** 1.0.49 — 실제 첫 소리가 재생되는 바로 그 순간에만 발화 시작 시각 기록 (다운로드·합성 대기 제외) */
    private fun markSpeechStarted() {
        if (_speechStartedAt.value <= 0L) _speechStartedAt.value = System.currentTimeMillis()
    }

    /** 1.0.49 — 발화 세션 종료(마지막 조각 완료·stop) 시 진행 상태 초기화 */
    private fun resetSpeechProgress() {
        if (_speechStartedAt.value > 0L) _speechEndedAt.value = System.currentTimeMillis()
        _speechStartedAt.value = 0L
        _spokenChars.value = 0
        _speechTotalChars.value = 0
    }

    /** 1.0.49 — 기기 TTS 조각 하나의 문자 위치 정보 (onRangeStart·onDone 추적용) */
    private class DeviceChunk(val base: Int, val len: Int) {
        @Volatile var rangeSeen: Boolean = false
        @Volatile var startedAt: Long = 0L
    }
    private val deviceChunks = ConcurrentHashMap<String, DeviceChunk>()
    private var deviceTick: Runnable? = null

    private val _listen = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** 대화 모드에서 '다시 들어라' 신호 (화면이 받아서 마이크를 켠다) */
    val listenRequests: SharedFlow<Unit> = _listen

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError

    /** 1.0.41 — 기기에 설치된 한국어 TTS voice 이름 목록 (설정 화면 선택 피커용)
     *  1.0.42 — 인터넷이 필요 없는 **오프라인 지원 음성만** 담는다 (SystemVoiceFilter) */
    private val _systemVoices = MutableStateFlow<List<String>>(emptyList())
    val systemVoices: StateFlow<List<String>> = _systemVoices

    /** 1.0.42 — 인터넷이 있어야만 동작하는 한국어 음성 (`이름 (인터넷 필요)` 라벨 · 선택 불가 안내용) */
    private val _onlineSystemVoices = MutableStateFlow<List<String>>(emptyList())
    val onlineSystemVoices: StateFlow<List<String>> = _onlineSystemVoices

    /** 1.0.42 — 오프라인 한국어 신경망 TTS (Sherpa-ONNX + Supertonic-3 · 남/여 10인) */
    private val neural: OfflineNeuralTts by lazy { OfflineNeuralTts(app) }

    /**
     * 1.0.44 — 클라우드 TTS 전용 OkHttpClient.
     *  - `app.http.newBuilder()` 로 만들어 IPv4 우선 DNS · 연결 풀(12개/5분) · 짧은 연결 타임아웃을 그대로 공유한다
     *    (새 OkHttpClient 를 만들지 않아 TLS 핸드셰이크 재사용 · 연결 풀 격리 제거)
     */
    private val ttsHttp: OkHttpClient by lazy {
        app.http.newBuilder()
            .connectTimeout(VoiceTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(VoiceTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(VoiceTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }
    /** 1.0.44 — Fish Audio 전용 타임아웃(연결 5초 · 읽기 35초 · 전체 50초), 같은 연결 풀 공유 */
    private val fishHttp: OkHttpClient by lazy {
        ttsHttp.newBuilder()
            .connectTimeout(FishTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(FishTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(FishTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    /** 1.0.44 — 앱 시작·모델 설치 직후 ONNX 세션을 백그라운드(IO)에서 미리 로드해 첫 소리 지연을 줄인다 */
    fun warmUpNeuralTts() {
        if (app.settings.offlineNeuralTts && app.offlineTts.isInstalled()) {
            app.appScope.launch(Dispatchers.IO) { runCatching { neural.ensureLoaded() } }
        }
    }

    /** 1.0.88 — 클라우드 TTS 연결 풀 워밍업 전용(짧은 타임아웃 · ttsHttp 의 같은 연결 풀 공유) */
    private val warmupHttp: OkHttpClient by lazy {
        ttsHttp.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 1.0.88 — 클라우드 TTS 호스트(ElevenLabs / Fish Audio / Typecast / OpenAI)에 미리 연결해
     * DNS 조회·TCP 연결·TLS 핸드셰이크를 끝내 둔다. 통화 시작·음성 인식 시작 시 호출해
     * 첫 TTS 요청이 0.3~0.8초의 TLS 핸드셰이크를 기다리지 않게 한다 (음성 3초 지연 제거).
     */
    fun warmupCloudTts() {
        if (runCatching { app.router.isOffline() }.getOrDefault(false)) return
        val engine = runCatching { app.settings.ttsEngine }.getOrDefault("system").trim().lowercase()
        val (url, headers) = when (engine) {
            "elevenlabs" -> {
                val key = app.secure.get("key_elevenlabs")?.takeIf { it.isNotBlank() } ?: return
                "https://api.elevenlabs.io/v1/models" to mapOf("xi-api-key" to key)
            }
            "fish" -> {
                val key = app.secure.get(FishTuning.KEY_NAME)?.takeIf { it.isNotBlank() } ?: return
                FishTuning.voicesUrl(language = FishTuning.DEFAULT_LANGUAGE, selfOnly = false) to mapOf("Authorization" to FishTuning.bearer(key))
            }
            "typecast" -> {
                val key = app.secure.get(TypecastTuning.KEY_NAME)?.takeIf { it.isNotBlank() } ?: return
                TypecastTuning.voicesUrl() to mapOf("X-API-KEY" to key)
            }
            "openai" -> {
                val key = app.secure.get("key_openai")?.takeIf { it.isNotBlank() } ?: return
                "https://api.openai.com/v1/models" to mapOf("Authorization" to "Bearer $key")
            }
            else -> return
        }
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                val b = Request.Builder().url(url).get()
                headers.forEach { (k, v) -> b.header(k, v) }
                warmupHttp.newCall(b.build()).execute().use { it.body?.close() }
            }
        }
    }

    /** 1.0.42 — 모델을 삭제할 때 엔진을 메모리에서 해제한다 */
    fun releaseNeuralTts() { runCatching { neural.release() } }

    fun requestListen() { _listen.tryEmit(Unit) }

    /** 1.0.36 — AudioManager.requestAudioFocus (API 26+ AudioFocusRequest, 하위 호환)
     *  1.0.112 — 발화 세션당 1회만 획득한다 (이미 잡고 있으면 반복 요청하지 않는다) */
    private fun requestAudioFocus() {
        val block = Runnable {
            if (audioFocusHeld) return@Runnable
            runCatching {
                val am = (app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager) ?: return@Runnable
                audioManager = am
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener { }
                        .build()
                    focusRequest = req
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                }
                audioFocusHeld = true
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) block.run() else main.post(block)
    }

    /** 말하기 완료·stop() 시 오디오 포커스 해제 (발화 세션 전체가 끝날 때 1회) */
    private fun abandonAudioFocus() {
        audioFocusHeld = false
        runCatching {
            val am = audioManager ?: (app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
            focusRequest = null
        }
    }

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.KOREAN
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _speaking.value = true
                        // 1.0.49 — 실제 기기 TTS 가 발화를 시작한 바로 그 순간에 기록
                        val meta = utteranceId?.let { deviceChunks[it] }
                        if (meta != null) {
                            meta.rangeSeen = false
                            meta.startedAt = System.currentTimeMillis()
                            if (_spokenChars.value < meta.base) _spokenChars.value = meta.base
                        }
                        markSpeechStarted()
                    }

                    override fun onDone(utteranceId: String?) {
                        // 1.0.49 — 조각 완료 시 completedChars += chunkLen
                        val meta = utteranceId?.let { deviceChunks[utteranceId] }
                        if (meta != null) {
                            val end = meta.base + meta.len
                            if (end > _spokenChars.value) _spokenChars.value = end
                        }
                        finished(utteranceId)
                    }

                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        // 1.0.49 — 현재 발화 중인 청크의 completedChars + end 를 즉시 반영
                        val meta = utteranceId?.let { deviceChunks[it] } ?: return
                        meta.rangeSeen = true
                        val pos = meta.base + end
                        if (pos > _spokenChars.value) _spokenChars.value = pos
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        finished(utteranceId)
                    }
                })
                // 1.0.41 — 초기화되면 한국어 음성 목록을 스캔하고 저장된 기본 목소리(남/여 톤·실제 voice)를 적용한다
                scanSystemVoices()
                applySystemVoice()
                val copy = pending.toList(); pending.clear()
                copy.forEach { (t, cb) -> speakSystem(t, cb) }
            } else {
                // 1.0.52 — 기기에 쓸 수 있는 TTS 가 없으면 기다리는 쪽(다시 듣기 등)이 영원히 멈추지 않게 풀어 준다
                _lastError.value = "이 기기에서 음성 읽기를 시작하지 못했어요"
                val copy = pending.toList(); pending.clear()
                main.post {
                    runCatching { tts?.shutdown() }; tts = null
                    _speaking.value = false
                    abandonAudioFocus()
                    copy.forEach { (_, cb) -> cb?.invoke() }
                }
            }
        }
    }

    /** 1.0.41 — 설정 화면이 열릴 때 기기 TTS 를 미리 초기화해 한국어 voice 목록을 노출한다 */
    fun primeSystemTts() {
        ensureTts()
        if (ttsReady) main.post { scanSystemVoices(); applySystemVoice() }
    }

    /**
     * 1.0.41 — 기기에 설치된 한국어(ko) voice 이름을 스캔해 노출한다.
     * 1.0.42 — `isNetworkConnectionRequired == false` 인 오프라인 지원 음성만 선택 후보(_systemVoices)로 두고,
     *          인터넷이 필요한 한국어 음성은 `(인터넷 필요)` 라벨 목록(_onlineSystemVoices)으로 분리한다.
     */
    private fun scanSystemVoices() {
        val t = tts ?: return
        val infos = runCatching {
            t.voices.orEmpty().map { v ->
                SystemVoiceInfo(
                    name = v.name.orEmpty(),
                    language = v.locale?.language.orEmpty(),
                    networkRequired = v.isNetworkConnectionRequired,
                )
            }
        }.getOrDefault(emptyList())
        _systemVoices.value = SystemVoiceFilter.offlineKorean(infos)
        _onlineSystemVoices.value = SystemVoiceFilter.onlineOnlyLabels(infos)
    }

    /** 1.0.41 — 저장된 기기 기본 목소리 설정을 실제 voice 와 pitch 로 적용한다 */
    private fun applySystemVoice() {
        val t = tts ?: return
        val pick = SystemVoiceTuning.resolve(app.settings.systemTtsVoice, _systemVoices.value)
        runCatching {
            if (pick.voiceName.isNotBlank()) {
                val chosen = t.voices?.firstOrNull { it.name == pick.voiceName }
                if (chosen != null) t.voice = chosen
            }
            t.setPitch(pick.pitch)
        }
    }

    private fun finished(id: String?) {
        id?.let { deviceChunks.remove(it) }
        queued = (queued - 1).coerceAtLeast(0)
        if (queued == 0) {
            stopDeviceTick()
            _speaking.value = false
            resetSpeechProgress()
            abandonAudioFocus()
        }
        id?.let { callbacks.remove(it) }?.let { cb -> main.post { cb() } }
    }

    // ─────────── 1.0.73 — 통화 중 초저지연 스트리밍 TTS ───────────
    /** 통화 스트리밍 발화 세션이 살아 있는지 */
    private var voiceStreamOn = false
    /** 이미 프리패치 파이프라인에 넘긴 말할 글(정리된 텍스트 기준) — 다음 조각은 이 뒤부터만 꺼낸다 */
    private var voiceStreamFed = ""
    /** 스트리밍으로 조각을 하나라도 말하기 시작했는지 (중복 발화 방지) */
    private var voiceStreamSaid = false
    /** 통화 스트리밍 발화가 끝났을 때 부를 콜백 (afterSpeech) — live 파이프라인과 공유 */
    @Volatile private var liveVoiceOnDone: (() -> Unit)? = null
    /** 1.0.73 — 통화 중 지연 시 먼저 말하는 추임새(필러)가 재생 중인지 — 본 답변 스트림 오디오는 이게 끝난 뒤 재생을 시작한다 */
    @Volatile private var fillerPlaying = false

    /**
     * 1.0.73 — 통화 중 지연 필러(추임새)를 즉시 말한다.
     *  - flush=false 로 기존 스트림 세션을 깨지 않고, 필러가 끝날 때까지 본 답변 스트림 재생(runLivePlayer)을 잠깐 기다리게 한다
     *    (필러 위에 본 답변이 겹쳐 씹히지 않고 자연스럽게 이어진다).
     */
    fun sayFiller(text: String) {
        fillerPlaying = true
        say(text, flush = false, onDone = { fillerPlaying = false })
    }

    /** 통화 중 스트리밍 TTS 를 쓸 수 있는지 (클라우드 TTS 일 때만 · 기기 TTS·오프라인은 기존 say 경로) */
    fun canStreamVoiceCall(): Boolean = liveCloudEngine() != null

    /**
     * 1.0.73 — 통화 중 초저지연 스트리밍 TTS 세션 시작.
     * 스트리밍 답변이 도착하는 동안 첫 문장이 완성되는 즉시(응답 완료 전) 백그라운드 TTS 프리패치 파이프라인에 넣는다.
     *  - [onDone] 은 이 세션의 마지막 오디오가 재생을 마쳤을 때 메인 스레드에서 불린다.
     *  - 클라우드 TTS 를 쓸 수 없으면 false → 호출부(AgentEngine)는 기존 finishChat → say() 경로를 그대로 쓴다.
     */
    fun voiceStreamBegin(onDone: (() -> Unit)? = null): Boolean {
        if (liveCloudEngine() == null) return false
        stop()
        voiceStreamOn = true
        voiceStreamFed = ""
        voiceStreamSaid = false
        liveDoneChars = 0
        liveVoiceOnDone = onDone
        _spokenChars.value = 0
        _speechTotalChars.value = 0
        requestAudioFocus()
        return true
    }

    /**
     * 1.0.73 — 지금까지 도착한 스트림 원문 [raw] 에서 아직 말하지 않은 "완성된 문장" 까지만 잘라 프리패치 파이프라인에 넣는다.
     *  - [final] 이면 남은 텍스트 전부를 넣는다 (응답 완료 시점).
     *  - `[tts_script]` 대본 태그가 보이면 태그 누출을 막기 위해 스트리밍 발화를 멈춘다.
     *  - 반환값 true = 이 통화 답변의 발화를 스트림 경로가 맡았다 → finishChat 은 say() 를 다시 부르지 않는다.
     */
    fun voiceStreamUpdate(raw: String, final: Boolean = false): Boolean {
        if (!voiceStreamOn) return false
        // 1.0.80 — 인라인 명령 태그({({({...})})})는 음성으로 절대 읽지 않는다
        val clean = VoiceTuning.streamSpeechForVoice(InlineCommandParser.stripTags(raw))
        if (clean == null || !clean.startsWith(voiceStreamFed)) {
            // 대본 태그 등장 또는 앞서 말한 내용이 달라짐 → 안전하게 중단 (이미 말한 게 있으면 다시 읽지 않는다)
            voiceStreamOn = false
            voiceStreamFed = ""
            val said = voiceStreamSaid
            voiceStreamSaid = false
            if (!said) { liveVoiceOnDone = null; stopLivePipeline() }
            return said
        }
        val base = voiceStreamFed.length
        var tail = clean.substring(base)
        if (tail.isBlank()) {
            if (!final) return true
            voiceStreamOn = false
            val saidBefore = voiceStreamSaid
            voiceStreamSaid = false
            if (!saidBefore) { liveVoiceOnDone = null; return false }
            if (livePending.get() <= 0 && !_speaking.value) {
                val cb = liveVoiceOnDone
                liveVoiceOnDone = null
                if (cb != null) main.post { runCatching { cb() } }
            }
            return true
        }
        if (!final) {
            // 1.0.78 — 첫 조각은 문장 부호가 없어도 15자가 차면 바로 프리패치를 시작한다 (이후 조각은 문장 단위)
            val end = if (voiceStreamSaid) VoiceTuning.streamSentenceEnd(tail) else VoiceTuning.streamFirstChunkEnd(tail)
            if (end <= 0) return true
            tail = tail.substring(0, end)
        }
        val piece = tail.trim()
        voiceStreamFed = clean.substring(0, base + tail.length)
        if (piece.isNotEmpty()) {
            voiceStreamSaid = true
            _speechTotalChars.value = voiceStreamFed.length
            livePending.incrementAndGet()
            ensureLivePipeline().trySend(LivePiece(piece))
        }
        if (final) {
            voiceStreamOn = false
            val said = voiceStreamSaid
            voiceStreamSaid = false
            if (!said) { liveVoiceOnDone = null; return false }
            if (livePending.get() <= 0 && !_speaking.value) {
                val cb = liveVoiceOnDone
                liveVoiceOnDone = null
                if (cb != null) main.post { runCatching { cb() } }
            }
        }
        return true
    }

    /** 통화 스트리밍 발화를 즉시 멈춘다 (통화 종료·중지·일시정지) */
    fun stopVoiceStream() {
        voiceStreamOn = false
        voiceStreamFed = ""
        voiceStreamSaid = false
        liveVoiceOnDone = null
        stop()
    }

    fun say(text: String, flush: Boolean = true, onDone: (() -> Unit)? = null) {
        val s = app.settings
        // 1.0.42 — 오프라인이면 클라우드 TTS 를 시도하지 않고 바로 오프라인 신경망 TTS(없으면 기기 TTS)로 읽는다
        val offline = runCatching { app.router.isOffline() }.getOrDefault(false)
        val key = app.secure.get("key_elevenlabs")
        val model = VoiceTuning.effectiveModel(s.elevenModelId)
        // 1.0.80 — 클라우드 TTS 가 연속 실패로 쿨다운 중이면 다음 턴부터 0ms 로 오프라인 신경망 TTS/기기 TTS 발화
        val cloudBlocked = isCloudCoolingDown()
        val useEleven = !offline && !cloudBlocked && s.ttsEngine == "elevenlabs" && !key.isNullOrBlank() && s.elevenVoiceId.isNotBlank()
        // 1.0.32 — Fish Audio TTS (POST https://api.fish.audio/v1/tts, Authorization: Bearer, model: s3-pro-free 기본)
        val fishKey = app.secure.get(FishTuning.KEY_NAME)
        val fishModel = FishTuning.effectiveModel(s.fishModel)
        val useFish = !offline && !cloudBlocked && s.ttsEngine == "fish" && !fishKey.isNullOrBlank()
        // 1.0.29 — 오디오 태그는 ElevenLabs v3 이상에서만 살리고, 기기 TTS·Typecast·v2 이하는 벗겨 낸다
        // 1.0.32 — Fish Audio 의 s3-pro-free · s3-pro · s2.1-pro · drama-3 도 오디오 태그를 살린다
        val keepAudioTags = useEleven && VoiceTuning.supportsAudioTags("elevenlabs", model) ||
            (useFish && VoiceTuning.supportsAudioTags("fish", fishModel))
        // 1.0.80 — 인라인 명령 태그({({({...})})})는 TTS 로 절대 읽히지 않게 먼저 제거한다
        val safeText = InlineCommandParser.stripTags(text)
        // 1.0.47 — 코드 펜스·HTML 태그·URL·{widget} 은 읽기 직전에 싹 제거한다 (코드를 절대 읽지 않는다)
        val strippedForSpeech = VoiceTuning.stripForSpeech(safeText)
        val t = VoiceTuning.cleanText(strippedForSpeech.ifBlank { VoiceTuning.CODE_ONLY_SPEECH }, keepAudioTags)
        if (t.isEmpty()) { onDone?.let { main.post(it) }; return }
        if (flush) stop()
        // 1.0.49 — 발화 시작 시각은 여기서 찍지 않는다! 실제 첫 소리가 스피커에서 나는 순간
        //          (playFile 의 MediaPlayer.start() / 기기 TTS onStart)에만 markSpeechStarted() 로 기록한다.
        //          다운로드·합성 대기(1~3초) 동안 글자가 먼저 흘러가는 싱크 오차를 없앤다.
        if (flush) {
            _spokenChars.value = 0
            _speechTotalChars.value = t.length
        } else if (_speechTotalChars.value <= 0) {
            _speechTotalChars.value = t.length
        }
        // 1.0.36 — 다른 오디오(음악·영상)에 묻히지 않게 말하는 동안 오디오 포커스를 잡는다
        requestAudioFocus()
        // 1.0.49 — 통째로 1회 읽기: 1,500자 이하 답변은 분할 없이 단 1청크(1회 TTS 요청)로 보낸다.
        //          토큰·크레딧 낭비와 중간 내용 누락을 막고, 1,500자 초과 초대형 답변만 문장 경계로 나눈다.
        val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }
        // 1.0.72 — 첫 소리 지연(TTFA) 대폭 단축: 클라우드 TTS 는 45자 초과 답변의 맨 첫 조각을 25~45자로
        //          먼저 떼어 내어(문장 분할 → splitFirstFast) 첫 조각·두 번째 조각을 병렬 합성해 바로 재생한다.
        //          기기 TTS 폴백은 기존 chunks(1청크) 그대로 쓴다.
        val cloudChunks = VoiceTuning.splitCloudFast(t).ifEmpty { chunks }
        when {
            useEleven -> {
                // 1.0.88 — ElevenLabs PCM 실시간 스트림(pcm_24000 → AudioTrack 직접 재생): 첫 PCM 조각 도착 즉시 소리 출력
                //          + 다음 문장 비동기 프리패치 + 짧은 반복 인사/응답(≤25자) 인메모리 캐시
                speakElevenPcm(cloudChunks, key!!, s.elevenVoiceId, model, onDone)
            }
            s.ttsEngine == "fish" -> {
                if (!offline && !cloudBlocked && !fishKey.isNullOrBlank()) {
                    speakFish(cloudChunks, fishKey, s.fishVoiceId, fishModel, onDone)
                } else {
                    if (offline) _lastError.value = "인터넷이 없어 오프라인 음성으로 읽어요"
                    else if (cloudBlocked) _lastError.value = "클라우드 음성 연결이 느려 잠시 오프라인 음성으로 읽어요"
                    else _lastError.value = "Fish Audio API 키가 설정되지 않아 기기 음성으로 읽어요"
                    main.post { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone) }
                }
            }
            s.ttsEngine == "typecast" -> {
                val tKey = app.secure.get(TypecastTuning.KEY_NAME)
                if (!offline && !cloudBlocked && !tKey.isNullOrBlank() && s.typecastVoiceId.isNotBlank()) {
                    speakTypecast(cloudChunks, tKey, onDone)
                } else {
                    if (offline) _lastError.value = "인터넷이 없어 오프라인 음성으로 읽어요"
                    else if (cloudBlocked) _lastError.value = "클라우드 음성 연결이 느려 잠시 오프라인 음성으로 읽어요"
                    else _lastError.value = "Typecast API 키 또는 목소리가 설정되지 않아 기기 음성으로 읽어요"
                    main.post { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone) }
                }
            }
            else -> main.post { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone) }
        }
    }

    private fun speakSystem(text: String, onDone: (() -> Unit)?) {
        speakSystemChunks(VoiceTuning.splitSentences(text).ifEmpty { listOf(text) }, onDone)
    }

    /**
     * 1.0.42 — 기기 음성/폴백 입구.
     * 설정의 `offlineNeuralTts` 가 켜져 있고 Supertonic-3 모델 7파일이 설치돼 있으면
     * 기기 `TextToSpeech` 보다 **오프라인 신경망 TTS 를 최우선**으로 사용한다 (인터넷 없이도 자연스러운 한국어 남/여 목소리).
     */
    private fun speakSystemChunks(chunks: List<String>, onDone: (() -> Unit)?) {
        val clean = VoiceTuning.stripForSystemTts(chunks)
        if (clean.isEmpty()) { onDone?.invoke(); return }
        if (app.settings.offlineNeuralTts && app.offlineTts.isInstalled()) {
            speakNeuralChunks(clean, onDone)
            return
        }
        speakDeviceChunks(chunks, onDone)
    }

    /**
     * 1.0.42 — 오프라인 한국어 신경망 TTS(Sherpa-ONNX + Supertonic-3) 재생.
     * 1.0.44 — 스트리밍/파이프라인 합성: 첫 문장만 합성되자마자 즉시 재생을 시작하고,
     *  - 재생되는 동안 다음 문장들을 백그라운드 `async(Dispatchers.Default)` 로 미리 합성한다.
     * 1.0.88 — 속도 3배: 첫 문장 앞부분을 [VoiceTuning.FIRST_FAST_MAX_CHARS](20자)만 먼저 합성해 바로 소리를 내고,
     *          WAV 파일 디스크 쓰기 + MediaPlayer 거치지 않고 `GeneratedAudio.samples` 를 16-bit PCM 으로 바꿔
     *          **AudioTrack 메모리 직접 재생**한다 ([playPcmShorts]). (* NUM_STEPS=4 · numThreads 4 는 [OfflineNeuralTts])
     */
    private fun speakNeuralChunks(chunks: List<String>, onDone: (() -> Unit)?) {
        // 1.0.88 — 첫 문장 앞부분 짧은 구절([FIRST_FAST_MAX_CHARS]=20자)만 먼저 합성해 즉시 소리 출력,
        //           나머지는 220~350자 단위로 묶어 뒤에서 백그라운드 합성한다.
        val rawParts = chunks.filter { it.isNotBlank() }.flatMap { c ->
            val parts = if (c.length > VoiceTuning.FIRST_FAST_MAX_CHARS) VoiceTuning.splitCloudFast(c) else listOf(c)
            parts.ifEmpty { listOf(c) }.flatMap { p -> if (p.length > 3500) p.chunked(3500) else listOf(p) }
        }
        // 1.0.112 — 문장 중간의 짧은 조각을 다음 조각과 합쳐 문장 경계 단위로 합성·재생한다 (뚝뚝 끊김 제거)
        val sub = VoiceTuning.naturalSpeechChunks(rawParts)
        if (sub.isEmpty()) { onDone?.invoke(); return }
        val speakerId = app.settings.offlineSpeakerId
        val speed = app.settings.speechRate
        val job = app.appScope.launch {
            try {
                requestAudioFocus()
                _speaking.value = true
                var completedChars = 0
                coroutineScope {
                    _speechTotalChars.value = sub.sumOf { it.length }
                    _spokenChars.value = 0
                    val synth = arrayOfNulls<Deferred<com.k2fsa.sherpa.onnx.GeneratedAudio?>>(sub.size)
                    fun startSynth(i: Int) {
                        if (i !in sub.indices || synth[i] != null) return
                        val piece = sub[i]
                        synth[i] = async(Dispatchers.Default) {
                            neural.synthesize(piece, speakerId, speed)?.takeIf { it.samples.isNotEmpty() }
                        }
                    }
                    startSynth(0)
                    var played = 0
                    var lastPlayed = -1
                    for (i in sub.indices) {
                        val audio = synth[i]?.await()
                        // 현재 조각을 재생하는 동안 다음 문장을 미리 합성해 둔다 (끊김 없는 연결)
                        if (i + 1 < sub.size) startSynth(i + 1)
                        if (audio == null) { completedChars += sub[i].length; continue }
                        played++
                        lastPlayed = i
                        // 1.0.88 — WAV 파일 쓰기·MediaPlayer 없이 PCM short 배열을 AudioTrack 으로 메모리 직접 재생
                        val pcm = OfflineNeuralTts.toPcmShorts(audio.samples)
                        // 합성 단계에서 speed 를 이미 반영했으므로 재생 배속은 1배속으로 둔다 (이중 가속 방지)
                        // 1.0.112 — 조각마다 AudioTrack 을 새로 만들지 않고 발화 세션 트랙 하나에 이어 쓴다
                        playPcmShorts(
                            pcm, audio.sampleRate,
                            isLast = i == sub.lastIndex,
                            chunkChars = sub[i].length, baseChars = completedChars,
                            session = true,
                        )
                        completedChars += sub[i].length
                    }
                    if (played == 0) throw IllegalStateException("오프라인 신경망 TTS 빈 응답")
                    // 1.0.112 — 세션 트랙 버퍼가 다 나간 뒤 한 번만 정리·포커스 해제
                    finishPcmSession()
                }
                _lastError.value = ""
                withContext(Dispatchers.Main) { onDone?.invoke() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releasePcmSession()
                _lastError.value = "오프라인 신경망 TTS 실패 → 기기 음성으로 대신 읽음: ${e.message}"
                withContext(Dispatchers.Main) { speakDeviceChunks(chunks, onDone) }
            }
        }
        cloudJob = job
    }

    /** 1.0.49 — onRangeStart 를 지원하지 않는 기기 TTS 폴백: 청크 시작 시각부터 말한 글자 수를 추정해 갱신 */
    private fun startDeviceTick() {
        stopDeviceTick()
        val r = object : Runnable {
            override fun run() {
                if (queued <= 0 || _speechStartedAt.value <= 0L) return
                val now = System.currentTimeMillis()
                var best: DeviceChunk? = null
                for (m in deviceChunks.values) {
                    if (m.startedAt > 0L && !m.rangeSeen && (best == null || m.base >= best!!.base)) best = m
                }
                val m = best
                if (m != null) {
                    val rate = runCatching { app.settings.speechRate }.getOrDefault(1f).coerceIn(0.5f, 2f)
                    val est = m.base + ((now - m.startedAt) / 1000f * LiveSpeech.CHARS_PER_SECOND * rate).toInt()
                    val capped = est.coerceAtMost(m.base + m.len)
                    if (capped > _spokenChars.value) _spokenChars.value = capped
                }
                main.postDelayed(this, 50L)
            }
        }
        deviceTick = r
        main.postDelayed(r, 50L)
    }

    private fun stopDeviceTick() {
        deviceTick?.let { main.removeCallbacks(it) }
        deviceTick = null
    }

    /** 문장마다 첫 문장은 QUEUE_FLUSH, 다음 문장은 QUEUE_ADD 로 이어 읽어 첫 소리까지의 대기를 줄인다. */
    private fun speakDeviceChunks(chunks: List<String>, onDone: (() -> Unit)?) {
        ensureTts()
        // 1.0.36 — 폴백 조각에 남은 [laughs] 같은 오디오 태그를 반드시 제거하고 빈 조각을 버린다
        val clean = VoiceTuning.stripForSystemTts(chunks)
        if (clean.isEmpty()) { onDone?.invoke(); return }
        // 긴 조각은 TTS 한도(약 4000자)에 맞춰 먼저 나눠, queued 를 실제 speak() 조각 수와 정확히 맞춘다
        val sub = clean.flatMap { c -> if (c.length > 3500) c.chunked(3500) else listOf(c) }
        if (!ttsReady) { pending += sub.joinToString(" ") to onDone; return }
        val id = "nexus_${seq++}"
        val lastId = "${id}_${sub.lastIndex}"
        onDone?.let { callbacks[lastId] = it }
        // 1.0.41 — 기기 기본 목소리(남성/여성 톤·실제 voice) 적용
        if (_systemVoices.value.isEmpty()) scanSystemVoices()
        applySystemVoice()
        tts?.setSpeechRate(app.settings.speechRate)
        queued = sub.size
        deviceChunks.clear()
        _speechTotalChars.value = sub.sumOf { it.length }
        _spokenChars.value = 0
        var base = 0
        sub.forEachIndexed { idx, piece ->
            val isLast = idx == sub.lastIndex
            val uid = if (isLast) lastId else "${id}_$idx"
            deviceChunks[uid] = DeviceChunk(base, piece.length)
            base += piece.length
            val r = tts?.speak(piece, if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, uid)
            // 1.0.52 — 엔진이 받아 주지 않은 조각은 끝났다는 신호가 오지 않으므로 직접 정리한다
            if (r != TextToSpeech.SUCCESS) main.post { finished(uid) }
        }
        startDeviceTick()
        _speaking.value = true
    }

    private suspend fun fetchEleven(text: String, key: String, voiceId: String, modelId: String): ByteArray {
        // 1.0.31 — v3 이상이면 voice_settings.stability=0.0(Creative/Expressive)을 함께 보내 오디오 태그가 강하게 살아나게 한다
        val body = VoiceTuning.elevenRequestBody(text, modelId)
        val req = Request.Builder()
            .url(VoiceTuning.elevenUrl(voiceId, modelId = modelId))
            .header("xi-api-key", key)
            .header("Accept", "audio/mpeg")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return ttsHttp.newCall(req).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("ElevenLabs HTTP ${r.code}: ${r.body?.string()?.take(200)}")
            r.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * 1.0.44 — 모든 클라우드 TTS(ElevenLabs · Typecast · Fish Audio) 공통 고속 파이프라인.
     *  - 첫 조각은 즉시 요청·재생하고, 첫 조각이 도착하면 다음 2·3번째 조각을 `async(Dispatchers.IO)` 로
     *    백그라운드 **병렬 프리패치**해서 첫 문장이 끝나자마자 0ms 간격으로 다음 문장을 재생한다.
     *  - 실패하면 엔진 이름을 붙인 오류를 남기고 기기/오프라인 음성으로 폴백한다.
     */
    private fun <T : Any> speakCloudPipeline(
        engine: String,
        chunks: List<String>,
        onDone: (() -> Unit)?,
        speed: Float,
        isEmpty: (T) -> Boolean,
        saveFile: (T, Int) -> File,
        fetch: suspend (String) -> T,
    ) {
        val job = app.appScope.launch {
            val files = mutableListOf<File>()
            try {
                coroutineScope {
                    _speechTotalChars.value = chunks.sumOf { it.length }
                    _spokenChars.value = 0
                    val pending = arrayOfNulls<Deferred<T>>(chunks.size)
                    fun start(i: Int) {
                        if (i !in chunks.indices || pending[i] != null) return
                        val text = chunks[i]
                        pending[i] = async(Dispatchers.IO) { fetch(text) }
                    }
                    start(0)
                    // 1.0.72 — 0번 await 를 기다리지 않고 두 번째 조각도 즉시 병렬 합성 출발 (첫 조각→두 번째 조각 0ms 연결)
                    if (chunks.size > 1) start(1)
                    var played = 0
                    var lastPlayed = -1
                    var completedChars = 0
                    for (i in chunks.indices) {
                        // 1.0.78 — 첫 조각(i == 0)은 최대 3.5초만 기다린다. 그 안에 첫 소리가 안 오면 즉시 기기 TTS 로 폴백
                        val result: T = if (i == 0) {
                            val first = withTimeoutOrNull(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS) { pending[0]!!.await() }
                            if (first == null) {
                                pending.forEach { it?.cancel() }
                                throw IllegalStateException("$engine 첫 조각 ${VoiceTuning.FIRST_CHUNK_TIMEOUT_MS}ms 시간 초과")
                            }
                            first
                        } else {
                            pending[i]!!.await()
                        }
                        // 1.0.44 — 첫 조각이 오면 다음 조각들을 백그라운드로 병렬 프리패치한다
                        for (k in (i + 1)..minOf(i + VoiceTuning.PREFETCH_AHEAD, chunks.lastIndex)) start(k)
                        if (isEmpty(result)) { completedChars += chunks[i].length; continue }
                        val f = saveFile(result, i)
                        files += f
                        played++
                        lastPlayed = i
                        // 1.0.49 — 이 조각 글자 수와 앞까지 누적 글자 수를 넘겨 재생 위치와 글자를 일치시킨다
                        playChunkChars = chunks[i].length
                        playBaseChars = completedChars
                        playFile(f, isLast = i == chunks.lastIndex, speed = speed)
                        // 1.0.50 — 재생이 끝난 임시 오디오 파일은 즉시 삭제한다 (cacheDir 누적 방지)
                        runCatching { f.delete() }
                        files.remove(f)
                        completedChars += chunks[i].length
                        if (i == chunks.lastIndex) _speaking.value = false
                    }
                    if (played == 0) throw IllegalStateException("$engine 빈 응답")
                    if (lastPlayed != chunks.lastIndex) {
                        delay(VoiceTuning.TAIL_DELAY_MS)
                        _speaking.value = false
                        resetSpeechProgress()
                        abandonAudioFocus()
                    }
                }
                resetCloudFailure()
                _lastError.value = ""
                withContext(Dispatchers.Main) { onDone?.invoke() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 1.0.80 — 첫 조각 1.2초 타임아웃/실패가 연속 2회면 3분 쿨다운 → 다음 턴은 0ms 로 오프라인/기기 TTS
                recordCloudFailure()
                _lastError.value = "$engine 실패 → 기기 음성으로 대신 읽음: ${e.message}"
                withContext(Dispatchers.Main) { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone) }
            } finally {
                files.forEach { runCatching { it.delete() } }
            }
        }
        cloudJob = job
    }

    /** 문장별로 첫 조각을 받자마자 재생하고, 재생 중에 다음 문장들을 미리 내려받는다 (TTFA 최소화). */
    private fun speakEleven(chunks: List<String>, key: String, voiceId: String, modelId: String, onDone: (() -> Unit)?) {
        speakCloudPipeline(
            engine = "ElevenLabs",
            chunks = chunks,
            onDone = onDone,
            speed = app.settings.speechRate,
            isEmpty = { it.isEmpty() },
            saveFile = { bytes, i ->
                File(app.cacheDir, "tts_${System.currentTimeMillis()}_$i.mp3").also { it.writeBytes(bytes) }
            },
            fetch = { text -> fetchEleven(text, key, voiceId, modelId) },
        )
    }

    // ─────────── 1.0.88 — ElevenLabs PCM 실시간 스트리밍 (pcm_24000 → AudioTrack 직접 재생) ───────────

    /** 1.0.88 — 짧은 반복 응답 인메모리 PCM 캐시 키 (목소리·모델·문장이 바뀌면 다른 키) */
    private fun pcmCacheKey(text: String, voiceId: String, modelId: String): String =
        "${voiceId.trim()}|${modelId.trim()}|${text.trim()}"

    private fun rememberPcmCache(key: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        if (pcmCache.size >= VoiceTuning.SHORT_REPLY_CACHE_MAX_ENTRIES) pcmCache.clear()
        pcmCache[key] = bytes
    }

    /** 1.0.88 — 16-bit mono PCM 스트림용 AudioTrack (USAGE_ASSISTANT · CONTENT_TYPE_SPEECH) */
    private fun newPcmTrack(sampleRate: Int, speed: Float): AudioTrack {
        val minBuf = runCatching {
            AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(0)
        val bufBytes = maxOf(minBuf, sampleRate) // 최소 약 0.5초 버퍼
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** PCM 버퍼가 실제로 스피커에서 다 나갈 때까지 기다리며 진행률(spokenChars)을 갱신한다 */
    private suspend fun drainPcmTrack(track: AudioTrack, frames: Long, sampleRate: Int, speed: Float, chunkChars: Int, baseChars: Int) {
        if (frames <= 0L) return
        val estMs = ((frames * 1000L) / sampleRate) / speed.coerceAtLeast(0.5f) + 1500L
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < estMs) {
            val head = runCatching { track.playbackHeadPosition }.getOrDefault(0).toLong()
            if (head >= frames) return
            if (chunkChars > 0) {
                val target = baseChars + (chunkChars * (head.toFloat() / frames.toFloat())).toInt().coerceIn(0, chunkChars)
                if (target > _spokenChars.value) _spokenChars.value = target
            }
            delay(15L)
        }
    }

    /**
     * 1.0.88 — 메모리에 있는 16-bit PCM short 배열을 AudioTrack 으로 바로 재생 (오프라인 신경망 TTS · WAV 파일 없음)
     * 1.0.89 — "바로바로 말이 나오긴 하는데 계속 끊기고 몇글자 말하고 끝남" 수리:
     *          MODE_STREAM 은 play() 전에 버퍼가 비워지지 않아 write 한 번으로는 minBufferSize(0.1초)만 쓰고 나머지 90%가 잘렸다.
     *          → 반드시 track.play() 를 먼저 켜고, 전체 데이터가 100% 써질 때까지 while 루프로 반복 write 한다.
     *            (코루틴 취소·track.playState != PLAYSTATE_PLAYING 이면 즉시 중단)
     */
    private suspend fun playPcmShorts(shorts: ShortArray, sampleRate: Int, isLast: Boolean, chunkChars: Int = 0, baseChars: Int = 0, session: Boolean = false) {
        val sr = sampleRate.coerceAtLeast(8000)
        // 1.0.112 — session=true 면 발화 세션 트랙 하나를 재사용한다 (조각 사이 stop/release/drain 없음)
        val track = (if (session) ensurePcmSessionTrack(sr, 1f) else runCatching { newPcmTrack(sr, 1f) }.getOrNull()) ?: return
        if (!session) pcmTrack = track
        try {
            runCatching { track.play() }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return
            _speaking.value = true
            markSpeechStarted()
            var offset = 0
            var totalWrittenFrames = 0
            while (offset < shorts.size) {
                if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break
                val written = runCatching { track.write(shorts, offset, shorts.size - offset) }.getOrDefault(0)
                if (written <= 0) break
                offset += written
                totalWrittenFrames += written
            }
            if (totalWrittenFrames <= 0) return
            if (session) {
                // 세션 모드: 버퍼에 이어 쓰기만 하고 drain/stop/release 는 발화가 끝날 때 finishPcmSession 이 1회 한다
                pcmSessionFrames += totalWrittenFrames.toLong()
                pcmSessionChars += chunkChars
                return
            }
            drainPcmTrack(track, totalWrittenFrames.toLong(), sr, 1f, chunkChars, baseChars)
            if (chunkChars > 0 && baseChars + chunkChars > _spokenChars.value) _spokenChars.value = baseChars + chunkChars
            if (isLast) {
                delay(VoiceTuning.TAIL_DELAY_MS)
                _speaking.value = false
                resetSpeechProgress()
                abandonAudioFocus()
            }
        } finally {
            if (!session) {
                runCatching { track.stop() }
                runCatching { track.release() }
                if (pcmTrack === track) pcmTrack = null
            }
        }
    }

    /**
     * 1.0.88 — 이미 받아 둔 PCM 바이트(ElevenLabs pcm_24000 · 캐시 히트/프리패치)를 AudioTrack 으로 바로 재생
     * 1.0.89 — playPcmShorts 와 같은 수리: play() 를 먼저 켜고 전체 바이트를 while 루프로 끝까지 쓴다 (단일 write 잘림 방지).
     */
    private suspend fun playPcmBytes(bytes: ByteArray, sampleRate: Int, speed: Float, chunkChars: Int, baseChars: Int, session: Boolean = false) {
        val sr = sampleRate.coerceAtLeast(8000)
        // 1.0.112 — session=true 면 발화 세션 트랙 하나를 재사용한다 (조각 사이 stop/release/drain 없음)
        val track = (if (session) ensurePcmSessionTrack(sr, speed) else runCatching { newPcmTrack(sr, speed) }.getOrNull()) ?: return
        if (!session) pcmTrack = track
        try {
            runCatching { track.play() }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return
            if (abs(speed - 1f) > 0.01f) runCatching { track.playbackParams = track.playbackParams.setSpeed(VoiceTuning.clampSpeed(speed)) }
            _speaking.value = true
            markSpeechStarted()
            var offset = 0
            var totalWrittenBytes = 0
            while (offset < bytes.size) {
                if (!coroutineContext.isActive || track.playState != AudioTrack.PLAYSTATE_PLAYING) break
                val written = runCatching { track.write(bytes, offset, bytes.size - offset) }.getOrDefault(0)
                if (written <= 0) break
                offset += written
                totalWrittenBytes += written
            }
            if (totalWrittenBytes <= 0) return
            if (session) {
                // 세션 모드: 버퍼에 이어 쓰기만 하고 drain/stop/release 는 발화가 끝날 때 finishPcmSession 이 1회 한다
                pcmSessionFrames += (totalWrittenBytes / 2).toLong()
                pcmSessionChars += chunkChars
                return
            }
            // 16-bit mono → 프레임 수 = 쓴 바이트 / 2
            drainPcmTrack(track, (totalWrittenBytes / 2).toLong(), sr, speed, chunkChars, baseChars)
            if (chunkChars > 0 && baseChars + chunkChars > _spokenChars.value) _spokenChars.value = baseChars + chunkChars
        } finally {
            if (!session) {
                runCatching { track.stop() }
                runCatching { track.release() }
                if (pcmTrack === track) pcmTrack = null
            }
        }
    }

    /** 1.0.88 — ElevenLabs PCM 스트림을 통째로 받아 둔다 (다음 문장 비동기 프리패치용) */
    private suspend fun fetchElevenPcm(text: String, key: String, voiceId: String, modelId: String): ByteArray {
        val body = VoiceTuning.elevenRequestBody(text, modelId)
        val req = Request.Builder()
            .url(VoiceTuning.elevenStreamUrl(voiceId, modelId = modelId))
            .header("xi-api-key", key)
            .header("Accept", "audio/pcm")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return ttsHttp.newCall(req).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("ElevenLabs HTTP ${r.code}: ${r.body?.string()?.take(200)}")
            r.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * 1.0.88 — ElevenLabs PCM 실시간 스트리밍 재생 (pcm_24000 · 16bit mono → AudioTrack 직접 재생).
     *  - 전체 MP3 다운로드 + MediaPlayer.prepare() 대기 없이, 첫 PCM 조각이 도착하는 즉시 AudioTrack.write → play 로 소리를 낸다.
     *  - [VoiceTuning.FIRST_CHUNK_TIMEOUT_MS](800ms) 안에 첫 소리가 시작되지 않으면 요청을 취소하고 false → 호출부가 즉시 오프라인/기기 TTS 로 폴백.
     *  - 짧은 반복 인사/응답(≤25자, [VoiceTuning.SHORT_REPLY_CACHE_MAX_CHARS])은 인메모리 pcmCache 에서 네트워크 없이 0ms 재생.
     */
    private suspend fun playElevenPcm(
        text: String, key: String, voiceId: String, modelId: String, speed: Float, chunkChars: Int, baseChars: Int,
    ): Boolean = coroutineScope {
        val cacheKey = pcmCacheKey(text, voiceId, modelId)
        val cacheable = VoiceTuning.isShortReplyCacheable(text)
        val cached = if (cacheable) pcmCache[cacheKey] else null
        if (cached != null && cached.isNotEmpty()) {
            // 1.0.112 — 캐시 조각도 세션 트랙에 이어 쓴다
            playPcmBytes(cached, VoiceTuning.PCM_SAMPLE_RATE, speed, chunkChars, baseChars, session = true)
            return@coroutineScope true
        }
        val firstReady = CompletableDeferred<Unit>()
        val collected = if (cacheable) java.io.ByteArrayOutputStream() else null
        val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
        val stream = async(Dispatchers.IO) {
            val body = VoiceTuning.elevenRequestBody(text, modelId)
            val req = Request.Builder()
                .url(VoiceTuning.elevenStreamUrl(voiceId, modelId = modelId))
                .header("xi-api-key", key)
                .header("Accept", "audio/pcm")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val call = ttsHttp.newCall(req)
            activeCall.set(call)
            pcmCall = call
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("ElevenLabs HTTP ${r.code}: ${r.body?.string()?.take(200)}")
                    val src = r.body?.source() ?: throw IllegalStateException("ElevenLabs 빈 응답")
                    // 1.0.112 — 조각마다 AudioTrack 을 새로 만들지 않고 발화 세션 트랙 하나에 이어 쓴다 (조각 사이 무음 갭 제거)
                    val track = ensurePcmSessionTrack(VoiceTuning.PCM_SAMPLE_RATE, speed)
                        ?: throw IllegalStateException("ElevenLabs AudioTrack 생성 실패")
                    var started = false
                    var frames = 0L
                    var carryByte = -1
                    // 1.0.90 — track.play() 를 첫 데이터 직전에 먼저 켜고, 홀수 잔여 1바이트는 carryByte 로 이어 붙이며,
                    //          while (off < usable) 로 100% 끝까지 track.write 한다 (버퍼가 차도 잔여 바이트를 버리지 않는다)
                    if (abs(speed - 1f) > 0.01f) runCatching { track.playbackParams = track.playbackParams.setSpeed(VoiceTuning.clampSpeed(speed)) }
                    runCatching { track.play() }
                    val buf = ByteArray(4096)
                    val out = ByteArray(4097)
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        var len = 0
                        if (carryByte >= 0) { out[0] = carryByte.toByte(); carryByte = -1; len = 1 }
                        System.arraycopy(buf, 0, out, len, n)
                        len += n
                        val usable = len - (len % 2)
                        if (len % 2 == 1) carryByte = out[usable].toInt() and 0xFF
                        if (usable <= 0) continue
                        if (!started) {
                            started = true
                            _speaking.value = true
                            markSpeechStarted()
                            firstReady.complete(Unit)
                        }
                        var off = 0
                        while (off < usable) {
                            val written = track.write(out, off, usable - off)
                            if (written <= 0) break
                            off += written
                            frames += written / 2
                            collected?.write(out, off - written, written)
                        }
                    }
                    // 1.0.112 — 조각이 끝나도 drain/stop/release 하지 않고 같은 세션 트랙에 다음 조각을 이어 쓴다
                    pcmSessionFrames += frames
                    pcmSessionChars += chunkChars
                }
            } finally {
                if (pcmCall === call) pcmCall = null
            }
        }
        stream.invokeOnCompletion { cause -> if (cause != null) activeCall.get()?.cancel() }
        val first = withTimeoutOrNull(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS) { firstReady.await() }
        if (first == null) {
            activeCall.get()?.cancel()
            stream.cancel()
            return@coroutineScope false
        }
        stream.await()
        if (chunkChars > 0 && baseChars + chunkChars > _spokenChars.value) _spokenChars.value = baseChars + chunkChars
        if (collected != null && collected.size() > 0) rememberPcmCache(cacheKey, collected.toByteArray())
        true
    }

    /**
     * 1.0.112 — 발화 세션이 끝날 때 단 1회: 세션 트랙 버퍼가 스피커에서 다 나갈 때까지 기다린 뒤 정리한다.
     *  (조각마다 drain/stop/release 하던 1.0.88~111 방식은 조각 사이 0.1~0.3초 무음 갭과 "목소리 뚝뚝 끊김"을 만들었다)
     */
    private suspend fun finishPcmSession() {
        val track = pcmSessionTrack
        if (track != null) {
            val frames = pcmSessionFrames
            val speed = pcmSessionSpeed
            val chunkChars = 0
            val baseChars = 0
            if (frames > 0L && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                if (pcmSessionRate == VoiceTuning.PCM_SAMPLE_RATE) {
                    drainPcmTrack(track, frames, VoiceTuning.PCM_SAMPLE_RATE, speed, chunkChars, baseChars)
                } else {
                    drainPcmTrack(track, frames, pcmSessionRate, speed, chunkChars, baseChars)
                }
            }
            runCatching { track.stop() }
            runCatching { track.release() }
            if (pcmTrack === track) pcmTrack = null
        }
        pcmSessionTrack = null
        pcmSessionFrames = 0L
        pcmSessionChars = 0
        stopPcmTick()
        if (_speechTotalChars.value > 0) _spokenChars.value = _speechTotalChars.value
        delay(VoiceTuning.TAIL_DELAY_MS)
        _speaking.value = false
        resetSpeechProgress()
        abandonAudioFocus()
    }

    /**
     * 1.0.88 — ElevenLabs 고속 파이프라인: 첫 문장은 PCM 실시간 스트림(800ms 첫 조각 타임아웃),
     * 다음 문장은 지금 문장을 재생하는 동안 백그라운드로 미리 받아 두고(프리패치) 0ms 로 이어 재생한다.
     * 짧은 반복 인사/응답(≤25자)은 인메모리 캐시로 네트워크 없이 바로 재생. 실패하면 즉시 오프라인/기기 TTS 로 폴백.
     */
    private fun speakElevenPcm(chunks: List<String>, key: String, voiceId: String, modelId: String, onDone: (() -> Unit)?) {
        // 1.0.112 — TTS 목소리 끊김 수리: 20자 첫 조각·짧은 조각을 문장 경계 기준으로 합쳐 한 문장씩 끊김 없이 읽는다
        val pieces = VoiceTuning.naturalSpeechChunks(chunks).ifEmpty { chunks }
        cloudJob = app.appScope.launch {
            try {
                requestAudioFocus()
                _speechTotalChars.value = pieces.sumOf { it.length }
                _spokenChars.value = 0
                pcmSessionFrames = 0L
                pcmSessionChars = 0
                val speed = VoiceTuning.clampSpeed(app.settings.speechRate)
                var completedChars = 0
                var played = 0
                coroutineScope {
                    val prefetch = arrayOfNulls<Deferred<ByteArray?>>(pieces.size)
                    fun startPrefetch(i: Int) {
                        if (i !in pieces.indices || prefetch[i] != null) return
                        val t = pieces[i]
                        if (VoiceTuning.isShortReplyCacheable(t) && pcmCache.containsKey(pcmCacheKey(t, voiceId, modelId))) return
                        prefetch[i] = async(Dispatchers.IO) { runCatching { fetchElevenPcm(t, key, voiceId, modelId) }.getOrNull() }
                    }
                    for (i in pieces.indices) {
                        val text = pieces[i]
                        // 다음 두 문장은 지금 문장을 재생하는 동안 백그라운드로 미리 받아 둔다
                        if (i + 1 <= pieces.lastIndex) startPrefetch(i + 1)
                        if (i + 2 <= pieces.lastIndex) startPrefetch(i + 2)
                        playChunkChars = text.length
                        playBaseChars = completedChars
                        val ok = if (i == 0) {
                            playElevenPcm(text, key, voiceId, modelId, speed, text.length, completedChars)
                        } else {
                            val bytes = prefetch[i]?.await()
                            if (bytes != null && bytes.isNotEmpty()) {
                                if (VoiceTuning.isShortReplyCacheable(text)) rememberPcmCache(pcmCacheKey(text, voiceId, modelId), bytes)
                                // 1.0.112 — 세션 트랙에 이어 쓰기 (playPcmBytes session 모드)
                                playPcmBytes(bytes, VoiceTuning.PCM_SAMPLE_RATE, speed, text.length, completedChars, session = true)
                                true
                            } else {
                                playElevenPcm(text, key, voiceId, modelId, speed, text.length, completedChars)
                            }
                        }
                        if (!ok) throw IllegalStateException("ElevenLabs 첫 조각 ${VoiceTuning.FIRST_CHUNK_TIMEOUT_MS}ms 시간 초과")
                        played++
                        completedChars += text.length
                    }
                }
                if (played == 0) throw IllegalStateException("ElevenLabs 빈 응답")
                // 1.0.112 — 큐 전체가 끝났을 때만 1회 drain·정리·오디오 포커스 해제
                finishPcmSession()
                resetCloudFailure()
                _lastError.value = ""
                withContext(Dispatchers.Main) { onDone?.invoke() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releasePcmSession()
                recordCloudFailure()
                _lastError.value = "ElevenLabs 실패 → 기기 음성으로 대신 읽음: ${e.message}"
                withContext(Dispatchers.Main) { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone) }
            }
        }
    }

    // ─────────── 1.0.112 — 발화 세션용 연속 AudioTrack (조각 사이 무음 갭 제거) ───────────

    /** 1.0.112 — 발화 세션 AudioTrack 을 (없으면) 만들어 재생을 시작한다. 세션 동안 하나를 재사용한다 */
    @Synchronized
    private fun ensurePcmSessionTrack(sampleRate: Int, speed: Float): AudioTrack? {
        val cur = pcmSessionTrack
        if (cur != null && pcmSessionRate == sampleRate && cur.playState == AudioTrack.PLAYSTATE_PLAYING) return cur
        runCatching { cur?.stop() }
        runCatching { cur?.release() }
        pcmSessionTrack = null
        val t = runCatching { newPcmTrack(sampleRate, speed) }.getOrNull() ?: return null
        if (abs(speed - 1f) > 0.01f) runCatching { t.playbackParams = t.playbackParams.setSpeed(VoiceTuning.clampSpeed(speed)) }
        runCatching { t.play() }
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
            runCatching { t.release() }
            return null
        }
        pcmSessionTrack = t
        pcmTrack = t
        pcmSessionRate = sampleRate
        pcmSessionSpeed = speed
        pcmSessionFrames = 0L
        pcmSessionChars = 0
        startPcmTick()
        return t
    }

    /** 1.0.112 — 세션 트랙 재생 위치(playbackHeadPosition)로 말한 글자 수를 갱신한다 */
    private fun startPcmTick() {
        stopPcmTick()
        val r = object : Runnable {
            override fun run() {
                val track = pcmSessionTrack ?: run { pcmTick = null; return }
                val frames = pcmSessionFrames
                val writtenChars = pcmSessionChars
                val totalChars = _speechTotalChars.value
                if (frames > 0L) {
                    val head = runCatching { track.playbackHeadPosition }.getOrDefault(0).toLong().coerceIn(0L, frames)
                    val target = if (writtenChars > 0) {
                        (writtenChars * (head.toFloat() / frames.toFloat())).toInt()
                    } else if (totalChars > 0) {
                        (totalChars * (head.toFloat() / frames.toFloat())).toInt()
                    } else 0
                    if (target > _spokenChars.value) _spokenChars.value = target.coerceAtMost(if (totalChars > 0) totalChars else Int.MAX_VALUE)
                }
                main.postDelayed(this, 50L)
            }
        }
        pcmTick = r
        main.postDelayed(r, 50L)
    }

    private fun stopPcmTick() {
        pcmTick?.let { main.removeCallbacks(it) }
        pcmTick = null
    }

    /** 1.0.112 — 세션 트랙을 기다리지 않고 즉시 정리한다 (실패·폴백·stop 용) */
    private fun releasePcmSession() {
        val track = pcmSessionTrack
        pcmSessionTrack = null
        if (track != null) {
            runCatching { track.stop() }
            runCatching { track.release() }
            if (pcmTrack === track) pcmTrack = null
        }
        pcmSessionFrames = 0L
        pcmSessionChars = 0
        stopPcmTick()
    }

    /** 1.0.112 — 라이브 스트리밍 마지막 조각 뒤: 세션 트랙에 남은 소리가 다 나간 뒤 정리한다 */
    private suspend fun drainAndReleasePcmSession() {
        val track = pcmSessionTrack ?: return
        val frames = pcmSessionFrames
        if (frames > 0L && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
            drainPcmTrack(track, frames, pcmSessionRate, pcmSessionSpeed, 0, 0)
        }
        releasePcmSession()
        if (_speechTotalChars.value > 0) _spokenChars.value = _speechTotalChars.value
    }

    // ─────────── 1.0.25 — Typecast TTS (X-API-KEY, POST /v1/text-to-speech) ───────────

    private suspend fun fetchTypecast(
        text: String, key: String, voiceId: String, model: String, emotion: String, tempo: Double,
    ): Pair<ByteArray, String> {
        val body = TypecastTuning.requestJson(voiceId, text, model, emotion, tempo)
        val req = Request.Builder()
            .url(TypecastTuning.TTS_URL)
            .header("X-API-KEY", key)
            .header("Content-Type", "application/json")
            .header("Accept", "audio/mpeg, audio/wav")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return ttsHttp.newCall(req).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Typecast HTTP ${r.code}: ${r.body?.string()?.take(200)}")
            val ct = r.header("Content-Type").orEmpty().lowercase()
            val ext = if (ct.contains("wav")) "wav" else "mp3"
            (r.body?.bytes() ?: ByteArray(0)) to ext
        }
    }

    /** 문장별로 첫 조각을 받자마자 재생하고, 재생 중에 다음 문장들을 미리 내려받는다. 실패하면 기기 TTS 로 폴백. */
    private fun speakTypecast(chunksIn: List<String>, key: String, onDone: (() -> Unit)?) {
        // 1.0.49 — 잘게 쪼개지 않고 통째로(1,500자 이하 1청크) 보낸다
        // 1.0.112 — 짧은 조각은 문장 단위로 합쳐 조각 사이 끊김을 줄인다
        val chunks = VoiceTuning.naturalSpeechChunks(chunksIn.filter { it.isNotBlank() })
        val s = app.settings
        val voiceId = s.typecastVoiceId
        val model = s.typecastModel
        val emotion = s.typecastEmotion
        val tempo = s.speechRate.toDouble().coerceIn(0.5, 2.0)
        speakCloudPipeline(
            engine = "Typecast",
            chunks = chunks,
            onDone = onDone,
            // Typecast 는 API 요청의 tempo 로 속도를 조절하므로 재생은 1배속 유지(이중 가속 방지)
            speed = 1f,
            isEmpty = { it.first.isEmpty() },
            saveFile = { res, i ->
                File(app.cacheDir, "tts_tc_${System.currentTimeMillis()}_$i.${res.second}").also { it.writeBytes(res.first) }
            },
            fetch = { text -> fetchTypecast(text, key, voiceId, model, emotion, tempo) },
        )
    }

    // ─────────── 1.0.32 — Fish Audio TTS (Bearer 키, POST /v1/tts, model 헤더) ───────────

    private suspend fun fetchFish(text: String, key: String, voiceId: String, model: String): ByteArray {
        val body = FishTuning.requestBody(text, voiceId)
        val builder = Request.Builder().url(FishTuning.TTS_URL)
        // 헤더: Authorization: Bearer {apiKey} · Content-Type: application/json · model: {fishModel}
        FishTuning.ttsHeaders(key, model).forEach { (name, value) -> builder.header(name, value) }
        val req = builder
            .header("Accept", "audio/mpeg")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        // 1.0.44 — Fish 전용 타임아웃은 fishHttp 가 app.http 의 IPv4 우선 DNS · 연결 풀을 공유해 TLS 핸드셰이크를 재사용한다
        return fishHttp.newCall(req).await().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Fish Audio HTTP ${r.code}: ${r.body?.string()?.take(200)}")
            r.body?.bytes() ?: ByteArray(0)
        }
    }

    /** 문장별로 첫 조각을 받자마자 재생하고, 재생 중에 다음 문장들을 미리 내려받는다. 실패하면 기기 TTS 로 폴백. */
    private fun speakFish(chunksIn: List<String>, key: String, voiceId: String, model: String, onDone: (() -> Unit)?) {
        // 1.0.49 — 잘게 쪼개지 않고 통째로(1,500자 이하 1청크) 보낸다
        // 1.0.112 — 짧은 조각은 문장 단위로 합쳐 조각 사이 끊김을 줄인다
        val chunks = VoiceTuning.naturalSpeechChunks(chunksIn.filter { it.isNotBlank() })
        speakCloudPipeline(
            engine = "Fish Audio",
            chunks = chunks,
            onDone = onDone,
            // Fish Audio 는 ElevenLabs 처럼 MediaPlayer.playbackParams 로 재생 속도를 조절한다
            speed = app.settings.speechRate,
            isEmpty = { it.isEmpty() },
            saveFile = { bytes, i ->
                File(app.cacheDir, "tts_fish_${System.currentTimeMillis()}_$i.mp3").also { it.writeBytes(bytes) }
            },
            fetch = { text -> fetchFish(text, key, voiceId, model) },
        )
    }

    // ─────────── 1.0.74 — 짧은 고정 안내음(예: "왜?") 로컬 파일 캐시 ───────────

    /**
     * 1.0.74 — "왜?" 같은 짧은 고정 안내음은 로컬 캐시 파일로 네트워크 없이 바로 재생한다.
     *  - 캐시 히트: API 를 부르지 않고 파일을 0ms 로 재생, **실제 재생이 끝난 뒤** onDone (1.0.90 조기 리턴 제거).
     *  - 캐시 미스: 첫 1회만 지금 TTS 엔진으로 받아 캐시 파일로 저장한 뒤 재생.
     *  - 클라우드 TTS 를 쓸 수 없으면(오프라인·기기 TTS) false 를 돌려주고 기존 say() 경로에 맡긴다.
     */
    fun sayShortCached(text: String, prefix: String = ShortPhraseCache.PREFIX_WAKE_WHY, onDone: (() -> Unit)? = null): Boolean {
        if (text.trim().length > ShortPhraseCache.MAX_CACHED_CHARS) return false
        val engine = liveCloudEngine() ?: return false
        val s = app.settings
        val voice = when (engine) {
            "fish" -> s.fishVoiceId
            "typecast" -> s.typecastVoiceId
            else -> s.elevenVoiceId
        }
        val model = when (engine) {
            "fish" -> FishTuning.effectiveModel(s.fishModel)
            "typecast" -> s.typecastModel
            else -> VoiceTuning.effectiveModel(s.elevenModelId)
        }
        val emotion = if (engine == "typecast") s.typecastEmotion else ""
        val tempo = if (engine == "typecast") s.speechRate.toDouble().coerceIn(0.5, 2.0) else null
        val speed = if (engine == "typecast") 1f else VoiceTuning.clampSpeed(s.speechRate)
        val file = ShortPhraseCache.file(app.cacheDir, prefix, engine, voice, model, emotion, tempo)
        stop()
        requestAudioFocus()
        cloudJob = app.appScope.launch {
            try {
                if (ShortPhraseCache.isHit(file)) {
                    // ── 캐시 히트: 네트워크 요청 없이 저장된 파일을 바로 재생 ──
                    playCachedShort(file, speed)
                } else {
                    // ── 캐시 미스: 첫 1회만 지금 목소리로 받아 캐시 파일로 저장한 뒤 재생 ──
                    val bytes = when (engine) {
                        "fish" -> fetchFish(text, app.secure.get(FishTuning.KEY_NAME).orEmpty(), voice, model)
                        "typecast" -> fetchTypecast(text, app.secure.get(TypecastTuning.KEY_NAME).orEmpty(), voice, model, emotion, tempo ?: 1.0).first
                        else -> fetchEleven(text, app.secure.get("key_elevenlabs").orEmpty(), voice, model)
                    }
                    if (bytes.isEmpty()) throw IllegalStateException("빈 응답")
                    val tmp = File(app.cacheDir, file.name + ".tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(file)) { file.writeBytes(bytes); runCatching { tmp.delete() } }
                    playCachedShort(file, speed)
                }
                withContext(Dispatchers.Main) { runCatching { onDone?.invoke() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _lastError.value = "짧은 안내음 캐시 실패: ${e.message?.take(120)}"
                withContext(Dispatchers.Main) { speakSystemChunks(VoiceTuning.stripForSystemTts(listOf(text)), onDone) }
            }
        }
        return true
    }

    /**
     * 1.0.90 — 캐시된 짧은 안내음("왜?") 재생. **실제 재생이 OnCompletionListener 에서 끝난 뒤에 반환**한다.
     * 1.0.74~89 는 재생 길이보다 50ms 먼저 반환해 호출부가 곧바로 SpeechRecognizer(마이크)를 열었고,
     * 마이크/오디오 포커스가 "왜?" 소리를 씹어 아예 안 들리는 버그가 있었다 → 조기 리턴 타이머를 완전히 제거했다.
     * 재생이 영영 끝나지 않는 경우를 대비해 [ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS] 안전 타임아웃만 둔다.
     */
    private suspend fun playCachedShort(f: File, speed: Float) = suspendCancellableCoroutine<Unit> { cont ->
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        var guard: Runnable? = null
        var mpRef: MediaPlayer? = null
        fun resumeOnce() {
            if (finished.compareAndSet(false, true)) {
                guard?.let { main.removeCallbacks(it) }; guard = null
                if (cont.isActive) cont.resume(Unit)
            }
        }
        main.post {
            if (!cont.isActive) { resumeOnce(); return@post }
            runCatching {
                requestAudioFocus()
                runCatching { player?.release() }
                val mp = MediaPlayer()
                mpRef = mp
                mp.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                mp.setDataSource(f.absolutePath)
                mp.setOnCompletionListener {
                    // 1.0.90 — 끝까지 재생된 뒤에만 반환한다 (onDone → 다음 단계)
                    if (player === mp) {
                        player = null
                        _speaking.value = false
                        resetSpeechProgress()
                        abandonAudioFocus()
                    }
                    runCatching { mp.release() }
                    resumeOnce()
                }
                mp.setOnErrorListener { _, _, _ ->
                    if (player === mp) {
                        player = null
                        _speaking.value = false
                        resetSpeechProgress()
                        abandonAudioFocus()
                    }
                    runCatching { mp.release() }
                    resumeOnce()
                    true
                }
                mp.prepare()
                val safety = Runnable { resumeOnce() }
                guard = safety
                main.postDelayed(safety, ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS)
                _speaking.value = true
                mp.start()
                markSpeechStarted()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && abs(speed - 1f) > 0.01f) {
                    runCatching { mp.playbackParams = mp.playbackParams.setSpeed(VoiceTuning.clampSpeed(speed)) }
                }
                player = mp
            }.onFailure {
                _speaking.value = false
                resetSpeechProgress()
                abandonAudioFocus()
                resumeOnce()
            }
        }
        cont.invokeOnCancellation {
            main.post {
                guard?.let { main.removeCallbacks(it) }; guard = null
                val mp = mpRef
                if (mp != null && player === mp) {
                    runCatching { mp.stop(); mp.release() }
                    player = null
                    _speaking.value = false
                    resetSpeechProgress()
                    abandonAudioFocus()
                } else if (mp != null) {
                    runCatching { mp.release() }
                }
            }
        }
    }

    /**
     * 1.0.29 — API 음성(MP3/WAV) 재생.
     *  - [speed] 가 1 이 아니면 MediaPlayer.playbackParams 로 재생 속도를 바꾼다(API 23+, 범위 0.6~1.8).
     *  - 마지막 조각([isLast])은 재생이 끝나도 곧바로 깨우지 않고 [VoiceTuning.TAIL_DELAY_MS] 만큼
     *    기다렸다가 speaking=false · resume 한다. 재생 완료 직후 재듣기로 넘어가며 오디오 포커스 전환·
     *    마이크 비프음이 끝 음절을 덮어 잘리는 문제를 막는다.
     */
    /** 1.0.49 — 다음 playFile 이 담당할 글자 수·앞까지 누적 글자 수 (파이프라인이 재생 직전에 채운다) */
    @Volatile private var playChunkChars = 0
    @Volatile private var playBaseChars = 0
    /** 1.0.80 — 라이브 스트리밍 재생에서 지금까지 재생을 마친 글자 수 (자막 동기화 기준) */
    @Volatile private var liveDoneChars = 0

    private suspend fun playFile(f: File, isLast: Boolean, speed: Float = 1f) = suspendCancellableCoroutine<Unit> { cont ->
        val chunkChars = playChunkChars
        val baseChars = playBaseChars
        var finishRunnable: Runnable? = null
        var pollRunnable: Runnable? = null
        fun stopPoll() { pollRunnable?.let { main.removeCallbacks(it) }; pollRunnable = null }
        // 재생 완료 → (마지막 조각이면 여유 대기) → speaking=false 및 다음 단계 resume
        fun finish() {
            val done = Runnable {
                finishRunnable = null
                stopPoll()
                if (isLast) _speaking.value = false
                if (isLast) {
                    // 1.0.49 — 발화가 완전히 끝나면 진행 상태를 0 으로 되돌린다 (말풍선은 이 시점에 전체를 표시)
                    resetSpeechProgress()
                    abandonAudioFocus()
                } else if (chunkChars > 0) {
                    val end = baseChars + chunkChars
                    if (end > _spokenChars.value) _spokenChars.value = end
                }
                if (cont.isActive) cont.resume(Unit)
            }
            finishRunnable = done
            if (isLast) main.postDelayed(done, VoiceTuning.TAIL_DELAY_MS) else main.post(done)
        }
        main.post {
            if (!cont.isActive) { cont.resume(Unit); return@post }
            runCatching {
                requestAudioFocus()
                player?.release()
                val mp = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    setDataSource(f.absolutePath)
                    setOnCompletionListener { finish() }
                    setOnErrorListener { _, _, _ ->
                        stopPoll()
                        if (isLast) { _speaking.value = false; resetSpeechProgress() }
                        abandonAudioFocus()
                        if (cont.isActive) cont.resume(Unit)
                        true
                    }
                    prepare()
                    _speaking.value = true
                    start()
                    // 1.0.49 — 실제 소리가 스피커에서 나온 바로 이 순간에 발화 시작 시각 기록
                    markSpeechStarted()
                    if (chunkChars > 0) {
                        if (_spokenChars.value < baseChars) _spokenChars.value = baseChars
                        val mpRef = this
                        // 1.0.49 — 33ms 간격으로 MediaPlayer.currentPosition / duration 비율을 읽어 실제 말한 글자 수 갱신
                        val poll = object : Runnable {
                            override fun run() {
                                if (!cont.isActive || player !== mpRef) return
                                val dur = runCatching { mpRef.duration }.getOrDefault(0)
                                val pos = runCatching { mpRef.currentPosition }.getOrDefault(0)
                                if (dur > 0) {
                                    val ratio = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                                    val target = baseChars + (chunkChars * ratio).toInt()
                                    if (target > _spokenChars.value) _spokenChars.value = target
                                }
                                main.postDelayed(this, 33L)
                            }
                        }
                        pollRunnable = poll
                        main.postDelayed(poll, 33L)
                    }
                    // 1.0.31 — 일부 삼성/안드로이드 기기에서는 prepare() 뒤 start() 전에 playbackParams 를 넣으면
                    // 무시되거나 IllegalStateException 이 나므로 start() 직후에 적용한다 (기기 호환성 보호를 위해 runCatching)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && abs(speed - 1f) > 0.01f) {
                        runCatching { playbackParams = playbackParams.setSpeed(VoiceTuning.clampSpeed(speed)) }
                    }
                }
                player = mp
            }.onFailure {
                finishRunnable?.let { main.removeCallbacks(it) }
                finishRunnable = null
                stopPoll()
                _speaking.value = false
                if (isLast) resetSpeechProgress()
                abandonAudioFocus()
                if (cont.isActive) cont.resume(Unit)
            }
        }
        cont.invokeOnCancellation {
            main.post {
                // 예약해 둔 마지막 조각 여유 대기 콜백도 함께 정리한다
                finishRunnable?.let { main.removeCallbacks(it) }
                finishRunnable = null
                stopPoll()
                runCatching { player?.stop(); player?.release() }
                player = null
                _speaking.value = false
                if (isLast) resetSpeechProgress()
            }
        }
    }

    // ─────────── 1.0.48 — 스트리밍 발화 프리패치 큐 ───────────

    /** 스트리밍으로 들어온 텍스트 조각 하나 — 첫 오디오가 준비되면 [firstReady] 가 완료된다 */
    private class LivePiece(val text: String, val firstReady: CompletableDeferred<Unit> = CompletableDeferred())
    /** 미리 내려받아 캐시 파일로 저장해 둔 재생 조각 ([file] 이 null 이면 한 조각 끝 표시) */
    private class LiveAudio(
        val file: File?,
        val speed: Float,
        val chars: Int = 0,
        /** 1.0.88 — ElevenLabs PCM 실시간 스트림 조각: 파일 없이 이 문장을 바로 스트리밍 재생한다 */
        val pcmText: String? = null,
    )

    private val liveLock = Any()
    private var liveFeed: Channel<LivePiece>? = null
    private var liveJobs: List<Job> = emptyList()
    private val liveFiles = java.util.concurrent.ConcurrentLinkedQueue<File>()
    /** 아직 재생을 마치지 않은 조각 수 — 0 이 되면 발화 세션 종료 */
    private val livePending = java.util.concurrent.atomic.AtomicInteger(0)
    /** 지금 실제로 쓰이는 클라우드 TTS 종류 (기기 TTS·오프라인 신경망 TTS 면 null → 기존 파이프라인 유지) */
    private fun liveCloudEngine(): String? {
        val s = app.settings
        val offline = runCatching { app.router.isOffline() }.getOrDefault(false)
        if (offline) return null
        // 1.0.80 — 클라우드 TTS 연속 실패 쿨다운 중이면 스트리밍도 쓰지 않고 0ms 로 오프라인/기기 TTS 발화
        if (isCloudCoolingDown()) return null
        return when (s.ttsEngine) {
            "elevenlabs" -> if (!app.secure.get("key_elevenlabs").isNullOrBlank() && s.elevenVoiceId.isNotBlank()) "elevenlabs" else null
            "fish" -> if (!app.secure.get(FishTuning.KEY_NAME).isNullOrBlank()) "fish" else null
            "typecast" -> if (!app.secure.get(TypecastTuning.KEY_NAME).isNullOrBlank() && s.typecastVoiceId.isNotBlank()) "typecast" else null
            else -> null
        }
    }

    /** 조각이 들어오는 즉시 미리 내려받아 재생하는 프리패치 파이프라인을 준비한다 */
    private fun ensureLivePipeline(): Channel<LivePiece> {
        synchronized(liveLock) {
            val cur = liveFeed
            if (cur != null && liveJobs.any { it.isActive }) return cur
            val feed = Channel<LivePiece>(Channel.UNLIMITED)
            val play = Channel<LiveAudio>(Channel.UNLIMITED)
            liveFeed = feed
            liveJobs = listOf(
                app.appScope.launch { runLiveFetcher(feed, play) },
                app.appScope.launch { runLivePlayer(play) },
            )
            return feed
        }
    }

    private fun stopLivePipeline() {
        synchronized(liveLock) {
            liveJobs.forEach { it.cancel() }
            liveJobs = emptyList()
            runCatching { liveFeed?.close() }
            liveFeed = null
        }
        livePending.set(0)
        while (true) {
            val f = liveFiles.poll() ?: break
            runCatching { f.delete() }
        }
    }

    /** 1.0.48 — 발화 세션 종료: 재생·프리패치 큐가 모두 비었을 때 말하기 상태와 발화 기준 시각을 정리한다 */
    private fun finishLiveSession() {
        // 1.0.112 — 남아 있는 PCM 세션 트랙이 있으면 정리한다 (보통 drainAndReleasePcmSession 이 먼저 비운다)
        if (pcmSessionTrack != null) releasePcmSession()
        _speaking.value = false
        liveDoneChars = 0
        resetSpeechProgress()
        abandonAudioFocus()
        // 1.0.73 — 통화 스트리밍 발화가 이 세션으로 모두 끝났으면 완료 콜백(afterSpeech)을 부른다
        val cb = liveVoiceOnDone
        liveVoiceOnDone = null
        if (cb != null) main.post { runCatching { cb() } }
    }

    /**
     * 1.0.48 — 프리패치 생산자: 조각이 들어오는 즉시(앞 조각 재생이 끝나기를 기다리지 않고)
     * TTS 오디오를 백그라운드 `async(Dispatchers.IO)` 로 미리 내려받아 캐시 파일로 저장하고
     * 재생 큐([play])로 순서대로 넣는다. → 재생기가 앞 조각을 끝내는 즉시 0ms 간격으로 이어 읽는다.
     */
    private suspend fun runLiveFetcher(feed: Channel<LivePiece>, play: Channel<LiveAudio>) {
        for (piece in feed) {
            var readyDone = false
            fun markReady() { if (!readyDone) { readyDone = true; runCatching { piece.firstReady.complete(Unit) } } }
            try {
                val s = app.settings
                val engine = liveCloudEngine()
                val key = app.secure.get("key_elevenlabs")
                val model = VoiceTuning.effectiveModel(s.elevenModelId)
                val fishKey = app.secure.get(FishTuning.KEY_NAME)
                val fishModel = FishTuning.effectiveModel(s.fishModel)
                val tKey = app.secure.get(TypecastTuning.KEY_NAME)
                val keepAudioTags = (engine == "elevenlabs" && VoiceTuning.supportsAudioTags("elevenlabs", model)) ||
                    (engine == "fish" && VoiceTuning.supportsAudioTags("fish", fishModel))
                val stripped = VoiceTuning.stripForSpeech(piece.text)
                val t = VoiceTuning.cleanText(stripped.ifBlank { VoiceTuning.CODE_ONLY_SPEECH }, keepAudioTags)
                val chunks = if (engine == null || t.isEmpty()) emptyList() else if (engine == "fish") {
                    VoiceTuning.splitSentences(t, maxLen = FishTuning.MAX_CHUNK_CHARS, merge = true).ifEmpty { listOf(t) }
                } else {
                    VoiceTuning.splitSentences(
                        t,
                        maxLen = if (keepAudioTags) VoiceTuning.AUDIO_TAG_CHUNK_CHARS else VoiceTuning.MAX_CHUNK_CHARS,
                        merge = keepAudioTags,
                    ).ifEmpty { listOf(t) }
                }
                // 1.0.112 — 20자 첫 조각·짧은 문장을 문장 경계 기준으로 합쳐 끊김 없는 PCM 조각으로 만든다
                val fast = if (chunks.isEmpty()) emptyList() else VoiceTuning.naturalSpeechChunks(VoiceTuning.splitFirstFast(chunks).filter { it.isNotBlank() })
                if (engine == null || fast.isEmpty()) {
                    markReady()
                } else if (engine == "elevenlabs") {
                    // 1.0.88 — 통화 스트리밍도 ElevenLabs 는 MP3 파일 다운로드 없이 PCM 실시간 스트림으로 바로 넘긴다
                    val speed = s.speechRate
                    for (i in fast.indices) {
                        play.send(LiveAudio(file = null, speed = speed, chars = fast[i].length, pcmText = fast[i]))
                        if (i == 0) markReady()
                    }
                    markReady()
                    if (fast.isNotEmpty()) resetCloudFailure()
                } else {
                    val speed = if (engine == "typecast") 1f else s.speechRate
                    var sent = 0
                    coroutineScope {
                        val deferred = arrayOfNulls<Deferred<File?>>(fast.size)
                        fun start(i: Int) {
                            if (i !in fast.indices || deferred[i] != null) return
                            val text = fast[i]
                            deferred[i] = async(Dispatchers.IO) {
                                val stamp = "tts_live_${System.currentTimeMillis()}_${System.nanoTime()}_$i"
                                try {
                                    val f: File? = when (engine) {
                                        "elevenlabs" -> File(app.cacheDir, "$stamp.mp3").also { it.writeBytes(fetchEleven(text, key!!, app.settings.elevenVoiceId, model)) }
                                        "fish" -> File(app.cacheDir, "$stamp.mp3").also { it.writeBytes(fetchFish(text, fishKey!!, app.settings.fishVoiceId, fishModel)) }
                                        else -> {
                                            val (bytes, ext) = fetchTypecast(
                                                text, tKey!!, app.settings.typecastVoiceId, s.typecastModel,
                                                s.typecastEmotion, s.speechRate.toDouble().coerceIn(0.5, 2.0),
                                            )
                                            File(app.cacheDir, "$stamp.$ext").also { it.writeBytes(bytes) }
                                        }
                                    }
                                    if (f != null && f.length() > 0L) { liveFiles += f; f } else { f?.delete(); null }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    null
                                }
                            }
                        }
                        start(0)
                        var timedOutFirst = false
                        for (i in fast.indices) {
                            // 1.0.78 — 첫 조각은 최대 3.5초만 기다리고, 늦으면 바로 기기 TTS 로 폴백한다
                            val f: File? = if (i == 0) {
                                val d = deferred[0]
                                val res = withTimeoutOrNull(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS) { d?.await() }
                                if (res == null && d?.isActive == true) { d.cancel(); timedOutFirst = true }
                                res
                            } else deferred[i]?.await()
                            if (i == 0) markReady()
                            if (timedOutFirst) {
                                deferred.forEach { it?.cancel() }
                                break
                            }
                            // 1.0.48 — 지금 조각을 받는 동안 다음 1~2개를 백그라운드로 병렬 프리패치한다
                            start(i + 1)
                            start(i + 2)
                            if (f != null) { sent++; play.send(LiveAudio(f, speed, chars = fast[i].length)) }
                        }
                    }
                    markReady()
                    if (sent == 0) {
                        // 클라우드 응답이 전부 실패하거나 첫 조각이 1.2초를 넘으면 기기 음성으로 조용히 대신 읽는다
                        recordCloudFailure()
                        _lastError.value = "스트리밍 TTS 실패 → 기기 음성으로 대신 읽음"
                        main.post { speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), null) }
                    } else {
                        resetCloudFailure()
                    }
                }
                // 1.0.48 — 이 조각의 마지막 표시: 재생기가 순서대로 소화한 뒤 남은 조각이 없으면 발화 세션 종료
                play.trySend(LiveAudio(null, 1f))
            } catch (e: CancellationException) {
                markReady()
                throw e
            } catch (e: Exception) {
                markReady()
                _lastError.value = "스트리밍 TTS 실패: ${e.message?.take(120)}"
                play.trySend(LiveAudio(null, 1f))
            }
        }
    }

    /** 1.0.48 — 미리 받아 둔 오디오를 들어온 순서대로 즉시 재생 (앞 조각이 끝나면 0ms 간격으로 다음 조각) */
    private suspend fun runLivePlayer(play: Channel<LiveAudio>) {
        while (true) {
            val item = withTimeoutOrNull(VoiceTuning.TAIL_DELAY_MS * 4) { play.receive() }
            if (item == null) {
                if (play.isClosedForReceive) break
                // 조각 사이 전송을 기다리는 구간: 남은 조각이 없을 때만 발화 종료로 정리
                if (play.isEmpty && livePending.get() <= 0) {
                    // 1.0.112 — 세션 트랙에 남은 마지막 소리가 스피커에서 다 나간 뒤 발화 종료
                    drainAndReleasePcmSession()
                    finishLiveSession()
                }
                continue
            }
            val f = item.file
            // 1.0.88 — ElevenLabs PCM 실시간 스트림 조각: 파일 없이 바로 스트리밍 재생 (첫 조각 800ms 타임아웃)
            val pcmText = item.pcmText
            if (pcmText != null) {
                while (fillerPlaying) delay(8L)
                _speaking.value = true
                playChunkChars = item.chars
                playBaseChars = liveDoneChars
                val key = app.secure.get("key_elevenlabs").orEmpty()
                val model = VoiceTuning.effectiveModel(app.settings.elevenModelId)
                val ok = runCatching {
                    playElevenPcm(pcmText, key, app.settings.elevenVoiceId, model, item.speed, item.chars, liveDoneChars)
                }.getOrDefault(false)
                if (!ok) {
                    recordCloudFailure()
                    _lastError.value = "스트리밍 TTS 실패 → 기기 음성으로 대신 읽음"
                    speakSystemChunks(VoiceTuning.stripForSystemTts(listOf(pcmText)), null)
                } else {
                    resetCloudFailure()
                }
                liveDoneChars += item.chars
                continue
            }
            if (f == null) {
                if (livePending.decrementAndGet() <= 0 && play.isEmpty) {
                    // 1.0.112 — 마지막 PCM 조각도 세션 트랙 버퍼가 다 빠진 뒤 정리한다
                    drainAndReleasePcmSession()
                    finishLiveSession()
                }
                continue
            }
            // 1.0.78 — 지연 필러(추임새)가 아직 재생 중이면 끝날 때까지만 기다렸다가, 끝나자마자 0ms 에 가깝게 본 답변을 이어 읽는다
            while (fillerPlaying) delay(8L)
            _speaking.value = true
            // 1.0.80 — 라이브 조각도 실제 재생 위치(spokenChars) 기준 자막 동기화가 되도록 글자 수를 넘긴다
            playChunkChars = item.chars
            playBaseChars = liveDoneChars
            try {
                playFile(f, isLast = false, speed = item.speed)
            } finally {
                // 1.0.50 — 재생이 끝나거나 취소·오류로 빠져나가도 임시 오디오 파일을 즉시 삭제한다
                liveFiles.remove(f)
                runCatching { f.delete() }
            }
            liveDoneChars += item.chars
        }
    }

    /**
     * 1.0.47 — 음성 하나를 다 읽을 때까지 기다린다 (스트리밍 문장 순차 재생용).
     * 1.0.48 — 클라우드 TTS(ElevenLabs · Fish · Typecast)는 조각이 들어오는 즉시 프리패치 큐에 넣어
     *            앞 조각 재생이 끝나기를 기다리지 않고 다음 조각을 백그라운드 async 로 미리 내려받는다.
     *            반환은 이 조각의 첫 오디오가 준비(prefetch)될 때까지만 기다린다 → 다음 조각도 곧바로 프리패치.
     */
    suspend fun sayAndWait(text: String, flush: Boolean = true) {
        if (liveCloudEngine() == null) {
            // 기기 TTS · 오프라인 신경망 TTS 는 기존 파이프라인이 순서대로 처리한다
            suspendCancellableCoroutine<Unit> { cont ->
                say(text, flush = flush) { if (cont.isActive) cont.resume(Unit) }
                cont.invokeOnCancellation { runCatching { stop() } }
            }
            return
        }
        // 1.0.48 — 새 스트림의 첫 조각이면 이전 발화를 끊고 새 프리패치 파이프라인을 시작한다
        if (flush) stop()
        // 1.0.49 — 발화 시작 시각은 실제 재생이 시작될 때(playFile/onStart)에만 기록한다
        val piece = LivePiece(text)
        livePending.incrementAndGet()
        ensureLivePipeline().send(piece)
        runCatching { withTimeoutOrNull(15_000L) { piece.firstReady.await() } }
    }

    fun stop() {
        cloudJob?.cancel()
        cloudJob = null
        audioFocusHeld = false
        stopLivePipeline()
        // 1.0.73 — 통화 스트리밍 발화 세션도 함께 정리
        voiceStreamOn = false
        voiceStreamFed = ""
        liveVoiceOnDone = null
        fillerPlaying = false
        _speechEndedAt.value = System.currentTimeMillis()
        _speechStartedAt.value = 0L
        _spokenChars.value = 0
        _speechTotalChars.value = 0
        stopDeviceTick()
        deviceChunks.clear()
        playChunkChars = 0
        playBaseChars = 0
        liveDoneChars = 0
        // 1.0.112 — 발화 세션 트랙·진행률 추적도 즉시 정리한다
        pcmSessionFrames = 0L
        pcmSessionChars = 0
        // 1.0.88 — 진행 중인 PCM 스트림 요청과 AudioTrack 재생을 즉시 정지한다
        runCatching { pcmCall?.cancel() }
        pcmCall = null
        main.post {
            runCatching { player?.stop() }
            player?.release(); player = null
            pcmTrack?.let { runCatching { it.stop() }; runCatching { it.release() } }
            pcmTrack = null
            pcmSessionTrack = null
            stopPcmTick()
            tts?.stop()
            callbacks.clear()
            pending.clear()
            queued = 0
            _speaking.value = false
            // 1.0.112 — 그 사이 새 발화가 포커스를 다시 잡았으면 해제하지 않는다
            if (!audioFocusHeld) abandonAudioFocus()
        }
    }

    // ─────────── ElevenLabs 목록 (설정 화면용) ───────────

    suspend fun elevenVoices(): List<Pair<String, String>> {
        val key = app.secure.get("key_elevenlabs") ?: throw IllegalStateException("ElevenLabs 키가 없습니다")
        val req = Request.Builder().url("https://api.elevenlabs.io/v1/voices").header("xi-api-key", key).get().build()
        return app.http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}: ${text.take(200)}")
            val arr = JSONObject(text).optJSONArray("voices") ?: JSONArray()
            (0 until arr.length()).map { val v = arr.getJSONObject(it); v.optString("voice_id") to v.optString("name") }
        }
    }

    // ─────────── 1.0.25 — Typecast 목소리 목록 (GET /v3/voices?model=…, X-API-KEY) ───────────

    suspend fun typecastVoices(model: String = TypecastTuning.DEFAULT_MODEL): List<TypecastVoice> {
        val key = app.secure.get(TypecastTuning.KEY_NAME)
        if (key.isNullOrBlank()) throw IllegalStateException("Typecast API 키가 없습니다")
        val req = Request.Builder().url(TypecastTuning.voicesUrl(model)).header("X-API-KEY", key).get().build()
        return app.http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Typecast HTTP ${r.code}: ${text.take(200)}")
            TypecastTuning.parseVoices(text)
        }
    }

    // ─────────── 1.0.32 — Fish Audio 목소리 목록 (GET /model?language=ko&sort_by=score&page_size=30&page_number=1) ───────────

    suspend fun fishVoices(language: String = FishTuning.DEFAULT_LANGUAGE, selfOnly: Boolean = false): List<FishVoice> {
        val key = app.secure.get(FishTuning.KEY_NAME)
        val builder = Request.Builder().url(FishTuning.voicesUrl(language = language, selfOnly = selfOnly))
        // Authorization 헤더는 키가 있을 때만 — 없어도 공개 조회는 가능하다
        if (!key.isNullOrBlank()) builder.header("Authorization", FishTuning.bearer(key))
        val req = builder.header("Accept", "application/json").get().build()
        return app.http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Fish Audio HTTP ${r.code}: ${text.take(200)}")
            FishTuning.parseVoices(text)
        }
    }

    suspend fun elevenModels(): List<Pair<String, String>> {
        val key = app.secure.get("key_elevenlabs") ?: throw IllegalStateException("ElevenLabs 키가 없습니다")
        val req = Request.Builder().url("https://api.elevenlabs.io/v1/models").header("xi-api-key", key).get().build()
        return app.http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}: ${text.take(200)}")
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull {
                val m = arr.getJSONObject(it)
                if (!m.optBoolean("can_do_text_to_speech", true)) null else m.optString("model_id") to m.optString("name")
            }
        }
    }
}
