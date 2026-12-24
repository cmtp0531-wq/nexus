package com.nexus.agent.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.67 — 상시 마이크 대기의 마지막 감지 상태 (호출어 깨우기 진단).
 *
 *  - 마지막으로 큰 소리를 감지한 시각, 그때의 dB, 화자 일치율, 호출어 템플릿 유사도,
 *    깨웠는지/실패했는지(결과)와 사유, 음성인식이 들은 문장을 함께 남긴다.
 *  - 설정 화면의 "상시 마이크 대기" 카드에 작게 표시해 사용자가 왜 깨지지 않았는지 바로 확인할 수 있다.
 */
data class WakeDiagnostics(
    /** 마지막 감지 시각 (epoch millis) */
    val atMillis: Long = 0L,
    /** 감지 당시 음압 (dB) */
    val db: Double = 0.0,
    /** 내 목소리 화자 유사도 0~1 (계산하지 못했으면 null) */
    val speakerSimilarity: Float? = null,
    /** 호출어 음향 템플릿 유사도 0~1 (템플릿이 없거나 계산하지 못했으면 null) */
    val templateSimilarity: Float? = null,
    /** 결과 (WakeDiag.RESULT_*) */
    val result: String = "",
    /** 실패 · 보류 사유 */
    val reason: String = "",
    /** SpeechRecognizer 가 들은 문장 (있으면) */
    val heard: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("atMillis", atMillis)
        .put("db", db)
        .put("speakerSimilarity", speakerSimilarity?.toDouble() ?: JSONObject.NULL)
        .put("templateSimilarity", templateSimilarity?.toDouble() ?: JSONObject.NULL)
        .put("result", result)
        .put("reason", reason)
        .put("heard", heard)

    companion object {
        fun fromJson(o: JSONObject?): WakeDiagnostics? {
            if (o == null) return null
            val at = o.optLong("atMillis", 0L)
            if (at <= 0L) return null
            return WakeDiagnostics(
                atMillis = at,
                db = o.optDouble("db", 0.0),
                speakerSimilarity = if (o.isNull("speakerSimilarity")) null else o.optDouble("speakerSimilarity", 0.0).toFloat(),
                templateSimilarity = if (o.isNull("templateSimilarity")) null else o.optDouble("templateSimilarity", 0.0).toFloat(),
                result = o.optString("result", ""),
                reason = o.optString("reason", ""),
                heard = o.optString("heard", ""),
            )
        }
    }
}

/** 1.0.67 — 마지막 감지 상태 보관소 (앱 프로세스 안에서 서비스 ↔ 설정 화면이 공유) */
object WakeDiag {
    const val RESULT_WOKE_TEMPLATE = "호출어 템플릿으로 즉시 깨움"
    const val RESULT_WOKE_RECOGNIZER = "음성인식 호출어로 깨움"
    const val RESULT_WOKE_SPEAKER = "내 목소리로 깨움"
    const val RESULT_NOT_WAKE = "호출어 아님"
    const val RESULT_OTHER_SPEAKER = "다른 목소리라 무시"
    const val RESULT_RECOGNIZER_FAIL = "호출어 확인 실패"
    const val RESULT_PENDING = "확인 중"

    private val _last = MutableStateFlow<WakeDiagnostics?>(null)
    val last: StateFlow<WakeDiagnostics?> = _last

    fun record(d: WakeDiagnostics) {
        _last.value = d
    }

    fun latest(): WakeDiagnostics? = _last.value

    fun reset() {
        _last.value = null
    }

    /** 화자 · 템플릿 유사도를 0~100% 문자열로 (없으면 "—") */
    fun pct(v: Float?): String = if (v == null) "—" else "${(v * 100f).coerceIn(0f, 100f).toInt()}%"

    /** 설정 화면 카드에 작게 보여 줄 한 줄 요약 */
    fun summary(d: WakeDiagnostics?, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        if (d == null) return "아직 감지 기록이 없어요 · 마이크가 큰 소리를 감지하면 여기에 표시돼요"
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.KOREAN).apply { timeZone = zone }
        val time = runCatching { fmt.format(Date(d.atMillis)) }.getOrDefault("--:--:--")
        val sb = StringBuilder()
        sb.append("마지막 감지 ").append(time)
        sb.append(" · ").append(d.db.toInt()).append("dB")
        sb.append(" · 화자 ").append(pct(d.speakerSimilarity))
        if (d.templateSimilarity != null) sb.append(" · 호출어 ").append(pct(d.templateSimilarity))
        if (d.result.isNotBlank()) sb.append(" · ").append(d.result)
        if (d.reason.isNotBlank()) sb.append(" (").append(d.reason).append(")")
        if (d.heard.isNotBlank()) sb.append(" · 들은 말: \"").append(d.heard.take(30)).append("\"")
        return sb.toString()
    }
}
