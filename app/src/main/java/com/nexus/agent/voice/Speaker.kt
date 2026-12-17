package com.nexus.agent.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 음성 출력.
 *  - 기본: 기기 내장 TTS (무료, 오프라인 가능)
 *  - 선택: ElevenLabs (설정에서 키·Voice ID·모델 ID 입력). 실패하면 자동으로 기기 TTS 로 이어서 읽는다.
 */
class Speaker(private val app: NexusApp) {

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = mutableListOf<Pair<String, (() -> Unit)?>>()
    private val callbacks = ConcurrentHashMap<String, () -> Unit>()
    private var player: MediaPlayer? = null
    private var elevenJob: Job? = null
    private var seq = 0

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    private val _listen = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** 대화 모드에서 '다시 들어라' 신호 (화면이 받아서 마이크를 켠다) */
    val listenRequests: SharedFlow<Unit> = _listen

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError

    fun requestListen() { _listen.tryEmit(Unit) }

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.KOREAN
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { _speaking.value = true }
                    override fun onDone(utteranceId: String?) { finished(utteranceId) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { finished(utteranceId) }
                })
                val copy = pending.toList(); pending.clear()
                copy.forEach { (t, cb) -> speakSystem(t, cb) }
            }
        }
    }

    private fun finished(id: String?) {
        _speaking.value = false
        id?.let { callbacks.remove(it) }?.let { cb -> main.post { cb() } }
    }

    fun say(text: String, flush: Boolean = true, onDone: (() -> Unit)? = null) {
        val t = text.replace(Regex("[*#`>_]+"), " ").replace(Regex("https?://\\S+"), "링크").trim()
        if (t.isEmpty()) { onDone?.let { main.post(it) }; return }
        if (flush) stop()
        val s = app.settings
        val key = app.secure.get("key_elevenlabs")
        if (s.ttsEngine == "elevenlabs" && !key.isNullOrBlank() && s.elevenVoiceId.isNotBlank()) {
            speakEleven(t, key, s.elevenVoiceId, s.elevenModelId, onDone)
        } else {
            main.post { speakSystem(t, onDone) }
        }
    }

    private fun speakSystem(text: String, onDone: (() -> Unit)?) {
        ensureTts()
        if (!ttsReady) { pending += text to onDone; return }
        val id = "nexus_${seq++}"
        onDone?.let { callbacks[id] = it }
        tts?.setSpeechRate(app.settings.speechRate)
        // 긴 글은 TTS 한도(약 4000자)에 맞춰 나눠 읽는다
        val chunks = text.chunked(3500)
        chunks.forEachIndexed { i, c ->
            val uid = if (i == chunks.lastIndex) id else "${id}_$i"
            tts?.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, uid)
        }
    }

    private fun speakEleven(text: String, key: String, voiceId: String, modelId: String, onDone: (() -> Unit)?) {
        elevenJob = app.appScope.launch {
            try {
                val body = JSONObject().put("text", text.take(2500)).put("model_id", modelId.ifBlank { "eleven_multilingual_v2" })
                val req = Request.Builder()
                    .url("https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=mp3_44100_128")
                    .header("xi-api-key", key)
                    .header("Accept", "audio/mpeg")
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                val bytes = app.http.newCall(req).await().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("ElevenLabs HTTP ${r.code}: ${r.body?.string()?.take(200)}")
                    r.body?.bytes() ?: ByteArray(0)
                }
                val f = File(app.cacheDir, "tts_${System.currentTimeMillis()}.mp3")
                f.writeBytes(bytes)
                withContext(Dispatchers.Main) {
                    player?.release()
                    player = MediaPlayer().apply {
                        setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        setDataSource(f.absolutePath)
                        setOnCompletionListener { _speaking.value = false; f.delete(); onDone?.invoke() }
                        setOnErrorListener { _, _, _ -> _speaking.value = false; f.delete(); onDone?.invoke(); true }
                        prepare()
                        _speaking.value = true
                        start()
                    }
                }
                _lastError.value = ""
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _lastError.value = "ElevenLabs 실패 → 기기 음성으로 대신 읽음: ${e.message}"
                main.post { speakSystem(text, onDone) }
            }
        }
    }

    fun stop() {
        elevenJob?.cancel()
        main.post {
            runCatching { player?.stop() }
            player?.release(); player = null
            tts?.stop()
            callbacks.clear()
            pending.clear()
            _speaking.value = false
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
