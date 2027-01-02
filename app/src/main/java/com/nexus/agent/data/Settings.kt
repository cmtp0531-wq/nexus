package com.nexus.agent.data

import android.content.Context
import android.os.Build
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.CustomProvider
import com.nexus.agent.ai.Providers
import com.nexus.agent.hand.HandGestureMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.57 — AI 사용자 기억 범위 4단계.
 *  - OFF: 기억 안 함 — 새 기억 자동 저장 안 함, 답변 프롬프트에도 기억을 넣지 않음
 *  - MANUAL_ONLY: 직접 추가만 — 대화 중 자동 기억은 끄고, 기억 화면에서 직접 추가한 항목만 답변에 활용
 *  - BASIC(기본값): 기본 정보·취향 — 이름·말투·관심사·자주 쓰는 환경 같은 기본 정보만 대화에서 자동 기억
 *  - FULL: 전체 맥락 — 기본 정보 + 진행 중인 프로젝트·작업·습관·세부 맥락까지 폭넓게 자동 기억
 */
enum class MemoryScope(val label: String, val description: String, val autoSave: Boolean, val inject: Boolean) {
    OFF("기억 안 함", "새 기억을 저장하지 않고, 답변에도 기억을 쓰지 않아요", false, false),
    MANUAL_ONLY("직접 추가만", "대화에서 자동으로 기억하지 않고, 기억 화면에서 직접 추가한 항목만 답변에 활용해요", false, true),
    BASIC("기본 정보·취향", "이름·말투·관심사·자주 쓰는 환경 같은 기본적인 사용자 정보만 대화에서 자동 기억해요", true, true),
    FULL("전체 맥락", "기본 정보에 더해 진행 중인 프로젝트·작업·습관·세부 맥락까지 폭넓게 기억하고 답변에 활용해요", true, true);

    companion object {
        val DEFAULT: MemoryScope = BASIC
        val ORDER: List<MemoryScope> = listOf(OFF, MANUAL_ONLY, BASIC, FULL)

        /** 저장된 이름(대소문자 무관)을 4단계 중 하나로 정리한다. 모르는 값이면 기본값(BASIC) */
        fun fromName(raw: String?): MemoryScope =
            entries.firstOrNull { it.name == raw?.trim()?.uppercase() } ?: DEFAULT

        /** 자동 추출이 허용된 범위인가 */
        fun autoExtracts(scope: MemoryScope): Boolean = scope == BASIC || scope == FULL
    }
}

/**
 * 일반 설정 (API 키 제외).
 * 값이 바뀔 때마다 [version] 이 1씩 올라가서 Compose 화면이 다시 그려진다.
 */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    /** 설정이 바뀔 때마다 Firebase 동기화에 알린다 (클라우드에서 받아 적용하는 중에는 FirebaseSync 가 무시) */
    var onChange: (() -> Unit)? = null
    private fun bump() { _version.value = _version.value + 1; onChange?.invoke() }

    // ───────── 기기 (동기화 대상 아님) ─────────

    /** 이 기기를 부를 이름. 기본값은 기기 모델명 (예: SM-X810) */
    var deviceName: String
        get() = p.getString("device_name", null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName()
        set(v) { p.edit().putString("device_name", v.trim().take(40)).apply(); bump() }

    /** 이 기기에서 메일 인증 코드를 확인해 원격 제어를 켰는지 (기기별 값, 동기화 안 함) */
    var remoteTrusted: Boolean
        get() = p.getBoolean("remote_trusted", false)
        set(v) { p.edit().putBoolean("remote_trusted", v).apply(); _version.value = _version.value + 1 }

    /** 마지막으로 클라우드와 맞춘 시각 (충돌 시 누가 최신인지 판단) */
    var localUpdatedAt: Long
        get() = p.getLong("cloud_updated_at", 0L)
        set(v) { p.edit().putLong("cloud_updated_at", v).apply() }

    // ───────── AI 모델 ─────────

    /** "auto" = 체인 순서대로 자동 전환, "single" = 고른 모델 하나만 사용 */
    var routingMode: String
        get() = p.getString("routing_mode", "auto") ?: "auto"
        set(v) { p.edit().putString("routing_mode", v).apply(); bump() }

    /** 단일 모델 모드에서 쓰는 모델 ("providerId/modelId") */
    var singleModelKey: String
        get() = p.getString("single_model", "") ?: ""
        set(v) { p.edit().putString("single_model", v).apply(); bump() }

    // 1.0.19 — 성능: 체인·직접 추가 제공업체 JSON 을 화면을 다시 그릴 때마다 파싱하지 않도록 메모리에 캐시한다.
    @Volatile private var chainCache: List<ChainItem>? = null
    @Volatile private var customCache: List<CustomProvider>? = null

    /** 1.0.52 — 서버가 404 로 답한 모델 (키 → 다시 시도할 시각). 기기 안에서만 쓰는 값이라 동기화하지 않는다 */
    @Volatile private var deadCache: Map<String, Long>? = null
    var deadModels: Map<String, Long>
        get() = deadCache ?: runCatching {
            val o = org.json.JSONObject(p.getString("dead_models", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.optLong(it) }
        }.getOrDefault(emptyMap()).also { deadCache = it }
        set(v) {
            deadCache = v
            p.edit().putString("dead_models", org.json.JSONObject(v).toString()).apply()
        }

    /**
     * 1.0.126 — 오류·느린 모델의 자동 비활성화 사유 (모델 key → 짧은 사유 칩 문구).
     *  예: "모델/xxx" → "오류 3회로 자동 꺼짐" · "지연 6초+로 자동 꺼짐" · "404 지원 안 함".
     *  실제 ON/OFF 는 [chain] 의 ChainItem.enabled 에 영구 저장되고, 이 값은 사유 표시 전용이다.
     *  사용자가 스위치를 다시 켜면 지운다. 기기 안에서만 쓰는 값이라 동기화하지 않는다.
     */
    @Volatile private var autoOffCache: Map<String, String>? = null
    var autoOffReasons: Map<String, String>
        get() = autoOffCache ?: runCatching {
            val o = org.json.JSONObject(p.getString("auto_off_reasons", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.optString(it) }
        }.getOrDefault(emptyMap()).also { autoOffCache = it }
        set(v) {
            autoOffCache = v
            p.edit().putString("auto_off_reasons", org.json.JSONObject(v).toString()).apply()
        }

    var chain: List<ChainItem>
        get() {
            chainCache?.let { return it }
            val raw = p.getString("chain", null)
            if (raw == null) {
                // 1.0.36 — 기본 체인도 캐시해 화면이 다시 그려질 때마다 새 리스트가 만들어지지 않게 한다
                val def = Providers.recommendedChain()
                chainCache = def
                return def
            }
            val parsed = try {
                val arr = JSONArray(raw)
                // 1.0.52 — 예전 버전이 저장해 둔 없어진 모델 ID 는 읽는 순간 걸러 낸다
                Providers.sanitizeChain((0 until arr.length()).map { ChainItem.fromJson(arr.getJSONObject(it)) })
            } catch (e: Exception) {
                Providers.recommendedChain()
            }
            chainCache = parsed
            return parsed
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(it.toJson()) }
            p.edit().putString("chain", arr.toString()).apply()
            chainCache = v
            bump()
        }

    var customProviders: List<CustomProvider>
        get() {
            customCache?.let { return it }
            val raw = p.getString("custom_providers", null) ?: return emptyList()
            val parsed = try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { CustomProvider.fromJson(arr.getJSONObject(it)) }
            } catch (e: Exception) {
                emptyList()
            }
            customCache = parsed
            return parsed
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(it.toJson()) }
            p.edit().putString("custom_providers", arr.toString()).apply()
            customCache = v
            bump()
        }

    // ───────── 1.0.40: 온디바이스 로컬 AI 모델 ─────────

    /**
     * 1.0.40 — 태블릿 안에서 돌릴 로컬 모델 파일의 절대 경로 (보통 filesDir/local_models/…task).
     * 파일 자체는 기기 안에만 있으므로 클라우드 동기화하지 않고 기기별 값으로 둔다.
     */
    var localModelPath: String
        get() = p.getString("local_model_path", "") ?: ""
        set(v) { p.edit().putString("local_model_path", v.trim()).apply(); bump() }

    /** 1.0.40 — 화면·모델 라벨에 보여 줄 로컬 모델 이름 (추천 모델이면 친근한 이름, 아니면 파일 이름) */
    var localModelName: String
        get() = p.getString("local_model_name", "") ?: ""
        set(v) { p.edit().putString("local_model_name", v.trim().take(120)).apply(); bump() }

    // ───────── 에이전트 ─────────

    /** AI 에이전트 이름 (기본 "NOX"). 비어 있으면 "NOX" 로 폴백한다. */
    var agentName: String
        get() = p.getString("agent_name", AGENT_NAME_DEFAULT)?.trim()?.takeIf { it.isNotEmpty() } ?: AGENT_NAME_DEFAULT
        set(v) { p.edit().putString("agent_name", v.trim().take(24).ifEmpty { AGENT_NAME_DEFAULT }).apply(); bump() }

    /** 설정 화면에 보여 줄 현재 에이전트 이름 */
    fun agentNameOr(): String = agentName.ifBlank { AGENT_NAME_DEFAULT }

    var maxSteps: Int
        get() = clampMaxSteps(p.getInt("max_steps", MAX_STEPS_DEFAULT))
        set(v) { p.edit().putInt("max_steps", clampMaxSteps(v)).apply(); bump() }

    /** 비전 모델일 때 화면 캡처 이미지를 함께 보낼지 */
    var sendScreenshot: Boolean
        get() = p.getBoolean("send_screenshot", true)
        set(v) { p.edit().putBoolean("send_screenshot", v).apply(); bump() }

    /** 행동 후 화면이 바뀌기를 기다리는 최소 시간 (ms) */
    var settleMs: Int
        get() = clampSettleMs(p.getInt("settle_ms", SETTLE_MS_DEFAULT))
        set(v) { p.edit().putInt("settle_ms", clampSettleMs(v)).apply(); bump() }

    var showOverlay: Boolean
        get() = p.getBoolean("show_overlay", true)
        set(v) { p.edit().putBoolean("show_overlay", v).apply(); bump() }

    var returnToAppWhenDone: Boolean
        get() = p.getBoolean("return_to_app", false)
        set(v) { p.edit().putBoolean("return_to_app", v).apply(); bump() }

    /**
     * 1.0.37 — 선택적 원격 헤드리스 브라우저 서버 URL (비우면 기기 안 숨겨진 WebView 만 사용).
     * 값이 있으면 BackgroundWebEngine 이 POST {url}/run 으로 넘기고, 실패하면 로컬 숨겨진 WebView 로 폴백한다.
     */
    var remoteBrowserUrl: String
        get() = p.getString("remote_browser_url", "") ?: ""
        set(v) { p.edit().putString("remote_browser_url", cleanRemoteBrowserUrl(v)).apply(); bump() }

    /** 1.0.37 — 안드로이드 알림 감시: 중요 알림(메일·일정·메시지·GitHub 등)이 오면 앱 내 브리핑/채팅으로 알려 준다 */
    var notificationWatch: Boolean
        get() = p.getBoolean("notification_watch", NOTIFICATION_WATCH_DEFAULT)
        set(v) { p.edit().putBoolean("notification_watch", v).apply(); bump() }

    /**
     * 1.0.97 — 카톡식 답장 알림 (기본 켜짐).
     * 앱을 보고 있지 않거나 다른 채팅방에 있을 때 NOX가 답장하면 상단 헤드업 알림으로 알려 주고,
     * 누르면 그 답장이 온 채팅방을 바로 연다.
     */
    var replyNotifications: Boolean
        get() = p.getBoolean("reply_notifications", REPLY_NOTIFICATIONS_DEFAULT)
        set(v) { p.edit().putBoolean("reply_notifications", v).apply(); bump() }

    // ───────── 음성 ─────────

    /** "off" | "final" (결과만) | "progress" (진행 상황도) */
    var voiceFeedback: String
        get() = p.getString("voice_feedback", "final") ?: "final"
        set(v) { p.edit().putString("voice_feedback", v).apply(); bump() }

    /** 대화 모드: 답을 읽은 뒤 바로 다시 듣기 */
    var continuousVoice: Boolean
        get() = p.getBoolean("continuous_voice", false)
        set(v) { p.edit().putBoolean("continuous_voice", v).apply(); bump() }

    /** "system" (기기 TTS) | "elevenlabs" | "typecast" */
    var ttsEngine: String
        get() = p.getString("tts_engine", "system") ?: "system"
        set(v) { p.edit().putString("tts_engine", v).apply(); bump() }

    // ───────── 1.0.25 — Typecast TTS 설정 ─────────

    /** Typecast 목소리 id (직접 입력하거나 목록에서 선택) */
    var typecastVoiceId: String
        get() = p.getString("typecast_voice_id", "") ?: ""
        set(v) { p.edit().putString("typecast_voice_id", v.trim().take(80)).apply(); bump() }

    /** 목록에서 고른 목소리의 표시 이름 (예: 발키리) */
    var typecastVoiceName: String
        get() = p.getString("typecast_voice_name", "") ?: ""
        set(v) { p.edit().putString("typecast_voice_name", v.trim().take(60)).apply(); bump() }

    /** Typecast 모델: ssfm-v30 (기본) | ssfm-v31 */
    var typecastModel: String
        get() = com.nexus.agent.voice.TypecastTuning.effectiveModel(p.getString("typecast_model", com.nexus.agent.voice.TypecastTuning.DEFAULT_MODEL))
        set(v) { p.edit().putString("typecast_model", com.nexus.agent.voice.TypecastTuning.effectiveModel(v)).apply(); bump() }

    /** Typecast 감정 프리셋: normal · happy · sad · angry · whisper · toneup · tonedown */
    var typecastEmotion: String
        get() = com.nexus.agent.voice.TypecastTuning.effectiveEmotion(p.getString("typecast_emotion", com.nexus.agent.voice.TypecastTuning.DEFAULT_EMOTION))
        set(v) { p.edit().putString("typecast_emotion", com.nexus.agent.voice.TypecastTuning.effectiveEmotion(v)).apply(); bump() }

    var elevenVoiceId: String
        get() = p.getString("eleven_voice", "") ?: ""
        set(v) { p.edit().putString("eleven_voice", v.trim()).apply(); bump() }

    var elevenModelId: String
        // 1.0.22 — 기본 모델을 저지연 eleven_flash_v2_5 로. 예전 기본값(eleven_multilingual_v2)도 flash 로 바꿔 읽는다
        get() = com.nexus.agent.voice.VoiceTuning.effectiveModel(p.getString("eleven_model", com.nexus.agent.voice.VoiceTuning.ELEVEN_FLASH) ?: "")
        set(v) { p.edit().putString("eleven_model", v.trim()).apply(); bump() }

    /**
     * 1.0.42 — 능력 중복(멀티) 선택:
     * 글쓰기·코딩·깊게 생각하기·검색(빠른 검색/심층리서치)·학습은 이제 서로를 끄지 않는 **독립 토글**이다.
     * 예: `학습 + 검색`, `글쓰기 + 심층리서치`, `코딩 + 깊게 생각하기 + 검색` 동시에 켤 수 있다.
     * 1.0.42 — 미디어 생성(이미지 만들기 · 동영상 만들기)만 서로 배타적으로 구분한다(둘 중 하나).
     */
    private fun exclusiveMedia(key: String) {
        p.edit()
            .putBoolean("image_mode", key == "image_mode")
            .putBoolean("video_mode", key == "video_mode")
            .apply()
    }

    /**
     * 1.0.119 [P1-7] — 채팅방·능력 모드로 전환하기 전에 이전 능력 모드를 모두 끈다.
     * (예전엔 codingMode 만 켜져 이전 방의 writingMode·learningMode·searchMode·deepThink 가 합쳐져 남았다)
     */
    fun clearAbilities() {
        p.edit()
            .putBoolean("coding_mode", false)
            .putBoolean("deep_think", false)
            .putBoolean("writing_mode", false)
            .putString("search_mode", (SEARCH_OFF).lowercase())
            .putBoolean("image_mode", false)
            .putBoolean("learning_mode", false)
            .putBoolean("video_mode", false)
            .apply()
        bump()
    }

    /** 1.0.22 — 코딩 능력 모드: 켜 두면 다음 요청을 코딩 작업으로 라우팅한다 (자연어 코딩 요청은 자동 감지) */
    var codingMode: Boolean
        get() = p.getBoolean("coding_mode", false)
        set(v) {
            p.edit().putBoolean("coding_mode", v).apply()
            bump()
        }

    /** 1.0.24 — 깊게 생각하기: 켜 두면 다음 질문을 여러 AI가 병렬로 분석하고 하나로 종합한다 */
    var deepThink: Boolean
        get() = p.getBoolean("deep_think", false)
        set(v) {
            p.edit().putBoolean("deep_think", v).apply()
            bump()
        }

    /** 1.0.32 — 글쓰기 능력 모드: 켜 두면 다음 요청을 글쓰기(독후감·에세이·보고서·기사·대본·메일) 경로로 보낸다 */
    var writingMode: Boolean
        get() = p.getBoolean("writing_mode", false)
        set(v) {
            p.edit().putBoolean("writing_mode", v).apply()
            bump()
        }

    /**
     * 1.0.32 — 검색 모드: "off" | "search"(빠른 검색 — 1회 검색 + 상위 2~3개 핵심) |
     * "deep"(심층리서치 — 다단계 재검색 + 상위 6개 페이지 정독 + 구조화 보고서).
     * 1.0.42 — 다른 능력(글쓰기·코딩·학습·깊게 생각하기)과 독립적으로 함께 켤 수 있다.
     */
    var searchMode: String
        get() = cleanSearchMode(p.getString("search_mode", SEARCH_OFF))
        set(v) {
            p.edit().putString("search_mode", cleanSearchMode(v)).apply()
            bump()
        }

    /**
     * 1.0.35 — `+` 시트의 `이미지 만들기` 능력 토글 (제미나이식 대화형 이미지 만들기).
     * 켜 두면 다음 채팅 요청을 일반 대화처럼 받아 바로 이미지를 만들고, 이어서 수정한다.
     * 1.0.42 — 동영상 만들기와만 상호 배타(미디어끼리만 구분), 채팅 능력들과는 함께 켤 수 있다.
     */
    var imageMode: Boolean
        get() = p.getBoolean("image_mode", false)
        set(v) {
            if (v) exclusiveMedia("image_mode") else p.edit().putBoolean("image_mode", false).apply()
            bump()
        }

    /**
     * 1.0.36 — `+` 시트의 `학습` 능력 토글 (제미나이 Guided Learning식 학습 모드).
     * 켜 두면 답을 바로 주지 않고 2~3단계 로드맵 → 확인 질문 → 단계별 힌트 → 칭찬·미니 퀴즈·메타인지 정리 순으로
     * 학생을 이끈다. 1.0.42 — 다른 능력과 독립적으로 함께 켤 수 있다(검색·글쓰기 등과 조합).
     */
    var learningMode: Boolean
        get() = p.getBoolean("learning_mode", false)
        set(v) {
            p.edit().putBoolean("learning_mode", v).apply()
            bump()
        }

    /**
     * 1.0.36 — `+` 시트의 `동영상 만들기` 능력 토글 (제미나이식 대화형 동영상 생성).
     * 켜 두면 채팅처럼 말해 바로 동영상을 만들고 이어서 수정한다.
     * 1.0.42 — 이미지 만들기와만 상호 배타(미디어끼리만 구분), 채팅 능력들과는 함께 켤 수 있다.
     */
    var videoMode: Boolean
        get() = p.getBoolean("video_mode", false)
        set(v) {
            if (v) exclusiveMedia("video_mode") else p.edit().putBoolean("video_mode", false).apply()
            bump()
        }

    /**
     * 1.0.36 — 대화형 동영상 만들기 기본 비율·길이 (비율 기본 "16:9", 길이 기본 5초, 4~12초).
     */
    var videoAspect: String
        get() = cleanVideoAspect(p.getString("video_aspect", VIDEO_ASPECT_DEFAULT))
        set(v) { p.edit().putString("video_aspect", cleanVideoAspect(v)).apply(); bump() }

    var videoSeconds: Int
        get() = clampVideoSeconds(p.getInt("video_seconds", VIDEO_SECONDS_DEFAULT))
        set(v) { p.edit().putInt("video_seconds", clampVideoSeconds(v)).apply(); bump() }

    /**
     * 1.0.36 — 분야별 AI 강점 프로필 기반 스마트 모델 자동 배정 (기본 켜짐).
     * 켜 두면 코딩·글쓰기·학습·빠른 검색·비평/QA 같은 작업 분야에 맞춰 등록된 모델을 강점 순으로 정렬해 호출한다.
     */
    var smartRouting: Boolean
        get() = p.getBoolean("smart_routing", SMART_ROUTING_DEFAULT)
        set(v) { p.edit().putBoolean("smart_routing", v).apply(); bump() }

    /**
     * 1.0.49 — ✨ 프롬프트 보조 토글 (기본 켜짐).
     * 켜 두면 사용자가 적은 요청을 목적(자료조사·코딩·글쓰기·학습·일반대화)에 맞게 구조화·보강해 AI 에 넘긴다.
     * 화면 말풍선에는 사용자가 쓴 원문이 그대로 남고, AI 에 보내는 요청만 보강된다.
     */
    var promptAssistEnabled: Boolean
        get() = p.getBoolean("prompt_assist", PROMPT_ASSIST_DEFAULT)
        set(v) { p.edit().putBoolean("prompt_assist", v).apply(); bump() }

    /**
     * 1.0.57 — AI 사용자 기억 범위 (기본 BASIC).
     * 1.0.55 의 ✨ 프롬프트 자동수정 토글은 1.0.57 에서 입력창 전용 버튼으로 옮기며 제거했다.
     */
    var memoryScope: MemoryScope
        get() = MemoryScope.fromName(p.getString("memory_scope", MemoryScope.DEFAULT.name))
        set(v) {
            p.edit().putString("memory_scope", v.name).apply()
            bump()
            onMemoryScopeChange?.invoke()
        }

    /** 1.0.57 — 기억 범위가 바뀔 때 CloudExtras 동기화에 알린다 */
    var onMemoryScopeChange: (() -> Unit)? = null

    /**
     * 1.0.107 — 채팅방 간 기억 공유 (기본 OFF = 채팅방 완전 격리).
     * 끄면 각 채팅방이 자기 대화만 기억한다. 전역 기억은 "아까 다른 채팅에서"·"지난번에"처럼
     * 사용자가 직접 찾을 때만 참고한다. 켜면 기존처럼 기억 범위(memoryScope)를 따른다.
     */
    var crossChatMemory: Boolean
        get() = p.getBoolean("cross_chat_memory", com.nexus.agent.agent.SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        set(v) {
            p.edit().putBoolean("cross_chat_memory", v).apply()
            bump()
            onMemoryScopeChange?.invoke()
        }

    /**
     * 1.0.36 — 피클식 친구 채팅 UX: 앱이 켜져 있고 45~90초 조용하면 AI가 대화 맥락을 이어 가볍게 먼저 말을 건다(혼잣말).
     * 설정에서 조용히 끄고 켤 수 있다.
     */
    var proactiveChat: Boolean
        get() = p.getBoolean("proactive_chat", PROACTIVE_CHAT_DEFAULT)
        set(v) { p.edit().putBoolean("proactive_chat", v).apply(); bump() }

    /**
     * 1.0.116 — 반복 차단 무시 (기본 false).
     * 켜면 같은 도구 반복 차단(ToolLoopGuard: BLOCK_AT · MAX_CONSECUTIVE_BLOCKS · MAX_SAME_FAILURES),
     * 무진행 자동 중단(MAX_NON_PROGRESS), 재클릭 차단(LoopGuard)으로 화면 조작 작업을 멈추지 않고 계속 진행한다.
     * 정지 버튼 · 1.0.121 완전 무제한 단계 · '모든 파일 접근' 권한 부족 안내는 안전장치로 그대로 유지된다.
     */
    var ignoreToolLoopGuard: Boolean
        get() = p.getBoolean("ignore_tool_loop_guard", IGNORE_TOOL_LOOP_GUARD_DEFAULT)
        set(v) { p.edit().putBoolean("ignore_tool_loop_guard", v).apply(); bump() }

    /**
     * 1.0.120 — 화면 조작 작업 중 화면 꺼짐 방지 (기본 true).
     * DEVICE 루프가 도는 동안 MainActivity 창 FLAG_KEEP_SCREEN_ON + SCREEN_DIM_WAKE_LOCK(최대 30분)으로
     * 화면이 자동으로 꺼지거나 잠기지 않게 유지하고, 작업이 끝나거나 정지·취소되면 finally 에서 즉시 해제한다.
     */
    var keepScreenOnDuringTask: Boolean
        get() = p.getBoolean("keep_screen_on_during_task", KEEP_SCREEN_ON_DURING_TASK_DEFAULT)
        set(v) { p.edit().putBoolean("keep_screen_on_during_task", v).apply(); bump() }

    /**
     * 1.0.120 — 작업 중 최저 밝기 · 더 어둡게 (기본 false · 사용자가 켤 때만).
     * DEVICE 루프가 도는 동안 창 밝기 0.01f + (WRITE_SETTINGS 권한 시) 시스템 밝기 최저 + OLED '더 어둡게' 접근성 오버레이로
     * 화면은 켜져 있는 채 가장 어둡게 유지해 배터리 소모를 줄이고, 작업이 끝나면 원래 밝기로 100% 원복한다.
     */
    var dimScreenDuringTask: Boolean
        get() = p.getBoolean("dim_screen_during_task", DIM_SCREEN_DURING_TASK_DEFAULT)
        set(v) { p.edit().putBoolean("dim_screen_during_task", v).apply(); bump() }

    /**
     * 1.0.123 — 화면 조작 속도 ↔ 정확도 균형 (0.0 속도 최우선 ~ 1.0 정확도 최우선 · 기본 0.7 '정확함').
     *  - 클릭 후 대기 settleWaitMs(20 ↔ 110 ↔ 260ms) · 연속 클릭 배치 허용(0.35 미만) · 실행 직전 대상 재확인(0.55 이상) ·
     *    모델 라우팅 비중(0.6 이상 상위 정확 모델 / 0.3 이하 빠른 모델)에 실제로 반영된다.
     */
    var uiControlBalance: Float
        get() = clampUiControlBalance(p.getFloat("ui_control_balance", UI_CONTROL_BALANCE_DEFAULT))
        set(v) { p.edit().putFloat("ui_control_balance", clampUiControlBalance(v)).apply(); bump() }

    /**
     * 1.0.35 — 대화형 이미지 만들기 기본 비율 (1:1 | 3:4 | 4:3 | 9:16 | 16:9, 기본 "1:1").
     * 채팅 입력창 위 배지의 컴팩트 칩과 사이드바 `이미지` 화면의 고급 설정에서 바꾼다.
     */
    var imageRatio: String
        get() = cleanImageRatio(p.getString("image_ratio", IMAGE_RATIO_DEFAULT))
        set(v) { p.edit().putString("image_ratio", cleanImageRatio(v)).apply(); bump() }

    /** 1.0.32 — Fish Audio TTS Voice ID (비우면 Fish Audio 기본 목소리) */
    var fishVoiceId: String
        get() = p.getString("fish_voice_id", "") ?: ""
        set(v) { p.edit().putString("fish_voice_id", v.trim().take(120)).apply(); bump() }

    /** 1.0.32 — Fish Audio 모델 ID (기본 s3-pro-free · 무료 티어) */
    var fishModel: String
        get() = com.nexus.agent.voice.FishTuning.effectiveModel(p.getString("fish_model", com.nexus.agent.voice.FishTuning.DEFAULT_MODEL))
        set(v) { p.edit().putString("fish_model", com.nexus.agent.voice.FishTuning.effectiveModel(v)).apply(); bump() }

    /** 1.0.25 — 이미지 생성(나노바나나)에 쓸 Google Gemini 이미지 모델 ID (기본 gemini-2.5-flash-image) */
    var imageModel: String
        get() = p.getString("image_model", com.nexus.agent.ai.NanoBananaApi.DEFAULT_MODEL)
            ?.trim()?.ifEmpty { com.nexus.agent.ai.NanoBananaApi.DEFAULT_MODEL }
            ?: com.nexus.agent.ai.NanoBananaApi.DEFAULT_MODEL
        set(v) { p.edit().putString("image_model", com.nexus.agent.ai.NanoBananaApi.validModel(v)).apply(); bump() }

    /**
     * 1.0.26 — 이미지 생성 엔진: auto | nano | cloudflare | pollinations
     * auto(기본): 나노바나나 → Cloudflare FLUX → Pollinations 순서로 자동 폴백.
     */
    var imageEngine: String
        get() = com.nexus.agent.ai.ImageRouting.validEngine(p.getString("image_engine", com.nexus.agent.ai.ImageRouting.AUTO))
        set(v) { p.edit().putString("image_engine", com.nexus.agent.ai.ImageRouting.validEngine(v)).apply(); bump() }

    /**
     * 1.0.33 — 동영상 생성 엔진: auto | agnes | zhipu
     * auto(기본): Agnes 우선 → 503·실패·키 없음이면 무료 Zhipu CogVideoX-Flash로 자동 폴백.
     */
    var videoEngine: String
        get() = com.nexus.agent.agent.VideoRouting.validEngine(p.getString("video_engine", com.nexus.agent.agent.VideoRouting.AUTO))
        set(v) { p.edit().putString("video_engine", com.nexus.agent.agent.VideoRouting.validEngine(v)).apply(); bump() }

    var speechRate: Float
        get() = p.getFloat("speech_rate", 1.05f)
        set(v) { p.edit().putFloat("speech_rate", v.coerceIn(0.5f, 2.0f)).apply(); bump() }

    // ───────── 1.0.41: 기기 TTS 목소리 · 얼굴인식 잠금 · 상시 마이크 대기 ─────────

    /**
     * 1.0.41 — 인터넷이 없을 때(기기 TTS 폴백 포함) 쓸 기본 목소리.
     *  "" = 자동, "male_tone" = 남성 톤(pitch 0.78), "female_tone" = 여성 톤(pitch 1.05),
     *  또는 기기에 설치된 한국어 voice 의 실제 이름.
     */
    var systemTtsVoice: String
        get() = cleanSystemTtsVoice(p.getString("system_tts_voice", SYSTEM_TTS_VOICE_AUTO))
        set(v) { p.edit().putString("system_tts_voice", cleanSystemTtsVoice(v)).apply(); bump() }

    /** 1.0.41 — 앱을 열거나 배경에서 돌아올 때 얼굴인식·생체인증으로 잠금 해제 */
    var biometricLock: Boolean
        get() = p.getBoolean("biometric_lock", false)
        set(v) { p.edit().putBoolean("biometric_lock", v).apply(); bump() }

    /**
     * 1.0.63 — 자체 학습 얼굴인식 앱 잠금 (OS BiometricPrompt 와 별개).
     * 켜져 있고 학습된 얼굴 프로필(face_profile.json)이 있을 때만 잠근다.
     */
    var customFaceLockEnabled: Boolean
        get() = p.getBoolean("custom_face_lock", false)
        set(v) { p.edit().putBoolean("custom_face_lock", v).apply(); bump() }

    /** 1.0.63 — 자체 얼굴인식 감도: strict(엄격) | normal(보통) | loose(여유) */
    var faceSensitivity: String
        get() = com.nexus.agent.face.FaceSensitivity.validId(p.getString("face_sensitivity", "normal"))
        set(v) { p.edit().putString("face_sensitivity", com.nexus.agent.face.FaceSensitivity.validId(v)).apply(); bump() }

    // ───────── 1.0.42: 다운로드형 오프라인 한국어 신경망 TTS (Supertonic-3 · 남/여 10인) ─────────

    /** 1.0.42 — 오프라인 한국어 신경망 TTS(Supertonic-3) 사용. 모델 다운로드가 끝나면 자동으로 켜진다 */
    var offlineNeuralTts: Boolean
        get() = p.getBoolean("offline_neural_tts", false)
        set(v) { p.edit().putBoolean("offline_neural_tts", v).apply(); bump() }

    /** 1.0.42 — 오프라인 신경망 TTS 화자 번호 (0~9 · 0~4 여성 F1~F5, 5~9 남성 M1~M5) */
    var offlineSpeakerId: Int
        get() = clampOfflineSpeaker(p.getInt("offline_speaker_id", OFFLINE_SPEAKER_DEFAULT))
        set(v) { p.edit().putInt("offline_speaker_id", clampOfflineSpeaker(v)).apply(); bump() }

    /**
     * 1.0.41 — 상시 마이크 대기(무음 절전모드): 조용할 땐 dB 만 확인하다 큰 소리에 화자 분석 후 바로 듣기
     * 1.0.73 — "마이크는 항상 켜 놔. 그래야 부르지" — 기본값을 켬(true)으로 바꾸고, 1.0.73 이전에 저장된
     *          "끔" 값이 남아 있어도 한 번은 켬으로 시작한다(always_on_voice_v2 키). 사용자가 직접 끄면 그 값을 따른다.
     * 1.0.78 — 기본 켬 유지: 사용자가 명시적으로 끈(OFF) 경우가 아니면 업데이트 직후에도 상시 마이크가 살아 있다.
     */
    var alwaysOnVoice: Boolean
        get() = if (p.contains("always_on_voice_v2")) p.getBoolean("always_on_voice_v2", ALWAYS_ON_VOICE_DEFAULT) else ALWAYS_ON_VOICE_DEFAULT
        set(v) { p.edit().putBoolean("always_on_voice", v).putBoolean("always_on_voice_v2", v).apply(); bump() }

    /** 1.0.41 — 상시 대기 감지 감도 (dB · 1.0.83 기본 40, 36~85). 자동 감도가 꺼져 있을 때의 고정 기준
     *  1.0.83 — 구버전에 저장된 34 이하 문턱값도 clampWakeDb 가 최소 36 이상으로 보정한다 */
    var wakeDbThreshold: Int
        get() = clampWakeDb(p.getInt("wake_db_threshold", WAKE_DB_DEFAULT))
        set(v) { p.edit().putInt("wake_db_threshold", clampWakeDb(v)).apply(); bump() }

    /** 1.0.71 — 자동 dB 감도: 주변 소음(조용한 200ms 샘플 EMA)보다 4dB만 커도 반응 (1.0.79 — 32~54dB 클램프) · 기본 켜짐 */
    var autoWakeDb: Boolean
        get() = p.getBoolean("auto_wake_db", AUTO_WAKE_DB_DEFAULT)
        set(v) { p.edit().putBoolean("auto_wake_db", v).apply(); bump() }

    /**
     * 1.0.71 — 상시 플로팅 호출 버튼 (기본 꺼짐).
     * 켜 두면 평소엔 마이크를 전혀 열지 않고(초록 점 없음) 화면 구석에 작은 NOX 버튼만 띄워 둔다.
     * 버튼을 한 번 누르면 "왜?" 하고 바로 연속 음성통화가 시작된다.
     */
    var floatingCallButton: Boolean
        get() = p.getBoolean("floating_call_button", FLOATING_CALL_BUTTON_DEFAULT)
        set(v) { p.edit().putBoolean("floating_call_button", v).apply(); bump() }

    /**
     * 1.0.84 — 앱 모양 플로팅 버튼 (기본 켜짐).
     * 평소에도 화면 가장자리에 앱 아이콘 모양(NOX 얼굴 둥근 사각형 배지) 버튼이 떠 있어서, 언제든 한 번 누르면 바로 녹스를 부른다.
     * 끌어서 위치를 옮길 수 있고 위치를 기억한다. 켜 두면 상시 마이크를 꺼도 서비스가 유지된다.
     */
    var floatingButtonEnabled: Boolean
        get() = p.getBoolean("floating_button_enabled", FLOATING_BUTTON_ENABLED_DEFAULT)
        set(v) { p.edit().putBoolean("floating_button_enabled", v).apply(); bump() }

    /** 1.0.84 — 앱 모양 플로팅 버튼의 마지막 x 좌표 (px · -1 이면 기본 위치 = 화면 오른쪽 가장자리) */
    var floatingButtonX: Int
        get() = p.getInt("floating_button_x", -1)
        set(v) { p.edit().putInt("floating_button_x", v).apply(); bump() }

    /** 1.0.84 — 앱 모양 플로팅 버튼의 마지막 y 좌표 (px · -1 이면 기본 위치) */
    var floatingButtonY: Int
        get() = p.getInt("floating_button_y", -1)
        set(v) { p.edit().putInt("floating_button_y", v).apply(); bump() }

    // ───────── 1.0.85: 시선 마우스 (비표시 전면 카메라 눈동자 시선 + 눈 2번 깜박임 클릭) ─────────

    /**
     * 1.0.85 — 시선 마우스 (기본 꺼짐).
     * 켜면 전면 카메라를 미리보기 없이 백그라운드로 켜서 눈동자(홍채) 움직임만으로 커서를 옮기고,
     * 눈을 두 번 연속 깜박이면 그 자리를 클릭한다. 고개를 움직일 필요 없다.
     */
    var gazeCursorEnabled: Boolean
        get() = p.getBoolean("gaze_cursor_enabled", GAZE_CURSOR_ENABLED_DEFAULT)
        set(v) { p.edit().putBoolean("gaze_cursor_enabled", v).apply(); bump() }

    /** 1.0.85 — 5점 시선 보정 값 (JSON: 중앙·좌상·우상·좌하·우하에서 잰 눈동자 좌표). 빈 문자열이면 기본 휴리스틱 */
    var gazeCalibration: String
        get() = p.getString("gaze_calibration", "") ?: ""
        set(v) { p.edit().putString("gaze_calibration", cleanGazeCalibration(v)).apply(); bump() }

    /** 1.0.85 — 고개 미세 보정 비율 (0 = 순수 눈동자 100% · 0~0.50). 1.0.87 기본 0.20 (눈동자 80% + 고개 20%) */
    var gazeHeadMix: Float
        get() = clampGazeHeadMix(p.getFloat("gaze_head_mix", GAZE_HEAD_MIX_DEFAULT))
        set(v) { p.edit().putFloat("gaze_head_mix", clampGazeHeadMix(v)).apply(); bump() }

    /**
     * 1.0.87 — 시선 클릭 방식: "dwell"(응시 클릭 · 기본) / "mouth"(입 벌리기 jawOpen≥0.45) / "blink"(눈 2번 깜박임).
     * 사용자가 "눈 두번 깜박일때 하면 안돼"라고 해서 기본을 응시 클릭으로 바꿨다.
     */
    var gazeClickMode: String
        get() = cleanGazeClickMode(p.getString("gaze_click_mode", GAZE_CLICK_MODE_DEFAULT))
        set(v) { p.edit().putString("gaze_click_mode", cleanGazeClickMode(v)).apply(); bump() }

    // ───────── 1.0.128: Glide 스타일 액체 유리 마우스 커서 (재질·느낌·크기·지연 없음·클레이 색) ─────────

    /** 1.0.128 — 커서 재질: glass(기본 유리) / metal / ink / clay / high_contrast */
    var cursorMaterial: String
        get() = cleanCursorMaterial(p.getString("cursor_material", CURSOR_MATERIAL_DEFAULT))
        set(v) { p.edit().putString("cursor_material", cleanCursorMaterial(v)).apply(); bump() }

    /** 1.0.128 — 커서 느낌: crisp(깔끔) / smooth(부드럽게 · 기본) / liquid(액체) */
    var cursorFeel: String
        get() = cleanCursorFeel(p.getString("cursor_feel", CURSOR_FEEL_DEFAULT))
        set(v) { p.edit().putString("cursor_feel", cleanCursorFeel(v)).apply(); bump() }

    /** 1.0.128 — 커서 크기 배율 (0.5f~3.0f · 50%~300% · 기본 1.0f) */
    var cursorScale: Float
        get() = clampCursorScale(p.getFloat("cursor_scale", CURSOR_SCALE_DEFAULT))
        set(v) { p.edit().putFloat("cursor_scale", clampCursorScale(v)).apply(); bump() }

    /** 1.0.128 — 지연 없음 (기본 꺼짐). 켜면 즉시 (x, y) 에 꽂히고 모양만 살짝 액체 변형 */
    var cursorNoDelay: Boolean
        get() = p.getBoolean("cursor_no_delay", CURSOR_NO_DELAY_DEFAULT)
        set(v) { p.edit().putBoolean("cursor_no_delay", v).apply(); bump() }

    /** 1.0.128 — 클레이 재질 색 ("#RRGGBB" · 기본 #D9D3CC) */
    var cursorClayColor: String
        get() = cleanCursorClayColor(p.getString("cursor_clay_color", CURSOR_CLAY_COLOR_DEFAULT))
        set(v) { p.edit().putString("cursor_clay_color", cleanCursorClayColor(v)).apply(); bump() }

    /**
     * 1.0.88 — 공중 손 제스처 (에어 마우스 · 기본 꺼짐).
     * 시선 마우스(gazeCursorEnabled)와 완전히 별개 토글이다. 켜면 전면 카메라를 미리보기 없이 백그라운드로 켜서
     * 공중의 손(검지 끝)으로 커서를 움직이고, 엄지+검지 집기 = 클릭, 길게 집고 이동 = 드래그,
     * 검지+중지 위아래 = 스크롤, 주먹 0.35초 유지 후 펴기 = 뒤로가기. 시선 마우스와 동시에 켜면 마지막에 켠 쪽이 쓴다.
     */
    var handAirGestureEnabled: Boolean
        get() = p.getBoolean("hand_air_gesture_enabled", HAND_AIR_GESTURE_ENABLED_DEFAULT)
        set(v) { p.edit().putBoolean("hand_air_gesture_enabled", v).apply(); bump() }

    /**
     * 1.0.90 — 공중 손 제스처 상대 이동(터치패드) 감도 (0.5x ~ 3.0x · 기본 1.5x).
     * 손을 움직인 거리(dx, dy)에 이 배율을 곱해 커서를 옮긴다.
     */
    var handSensitivity: Float
        get() = clampHandSensitivity(p.getFloat("hand_sensitivity", HAND_SENSITIVITY_DEFAULT))
        set(v) { p.edit().putFloat("hand_sensitivity", clampHandSensitivity(v)).apply(); bump() }

    /**
     * 1.0.90 — 나만의 손동작 매핑 JSON (트리거 6종 → 액션 8종 · HandGestureMap).
     * 예: {"PINCH":"CLICK","INDEX_TAP":"DOUBLE_CLICK","TWO_FINGER_SCROLL":"SCROLL","THREE_FINGERS":"NONE","FIST":"BACK","OPEN_PALM":"WAKE_NOX"}
     * 비어 있거나 깨진 값이면 기본 매핑으로 정리한다.
     */
    var handGestureMapJson: String
        get() = cleanHandGestureMap(p.getString("hand_gesture_map", HandGestureMap.DEFAULT_JSON) ?: HandGestureMap.DEFAULT_JSON)
        set(v) { p.edit().putString("hand_gesture_map", cleanHandGestureMap(v)).apply(); bump() }

    /**
     * 1.0.92 — 사용자 맞춤형 손 모양(커스텀 포즈) 목록 JSON — CustomHandPose(id · name · 20차원 signature · action · enabled) 배열.
     * 사용자가 카메라 앞에서 직접 찍어 등록한 손 모양을 저장하고 계정으로 동기화한다. 깨진 값은 빈 배열([])로 정리한다.
     */
    var handCustomPosesJson: String
        get() = cleanHandCustomPoses(p.getString("hand_custom_poses", "[]") ?: "[]")
        set(v) { p.edit().putString("hand_custom_poses", cleanHandCustomPoses(v)).apply(); bump() }

    /**
     * 1.0.94 — 공중 터치패드 스크롤 감도 (0.3×~3.0× · 기본 1.0×).
     * 두 손가락(검지+중지)을 올리거나 내린 거리(정규화)를 화면 px 로 바꿀 때 곱하는 배율이다.
     */
    var handScrollSensitivity: Float
        get() = clampHandScrollSensitivity(p.getFloat("hand_scroll_sensitivity", HAND_SCROLL_SENSITIVITY_DEFAULT))
        set(v) { p.edit().putFloat("hand_scroll_sensitivity", clampHandScrollSensitivity(v)).apply(); bump() }

    /**
     * 1.0.94 — 자연스러운 스크롤(터치패드 표준) 토글.
     * 기본 true: 두 손가락을 위로 올리면 화면이 아래로(다음 내용) 내려가고, 아래로 내리면 위 내용을 본다.
     */
    var handScrollNatural: Boolean
        get() = p.getBoolean("hand_scroll_natural", HAND_SCROLL_NATURAL_DEFAULT)
        set(v) { p.edit().putBoolean("hand_scroll_natural", v).apply(); bump() }

    // 1.0.90 — 1초 응시 유지 클릭(보조 응시 클릭) 설정은 완전히 제거했다.

    /**
     * 1.0.88 — 채팅 2단 응답: 요청을 보내면 1초 안에 초고속 AI 가 방금 메시지 맥락을 읽고 직접 생성한
     * 1줄 첫 반응을 먼저 보여 주고, 뒤에서 끝난 본 작업 결과를 다음 말풍선으로 이어 보낸다. 기본 켜짐.
     */
    var chatQuickAckEnabled: Boolean
        get() = p.getBoolean("chat_quick_ack_enabled", CHAT_QUICK_ACK_ENABLED_DEFAULT)
        set(v) { p.edit().putBoolean("chat_quick_ack_enabled", v).apply(); bump() }

    /**
     * 1.0.56 — 호출어로 깨우기 (기본 켜짐).
     * 켜 두면 화자 확인을 통과한 소리가 호출어("헤이 녹스" · "녹스야" · "녹스")를 부를 때만 앱을 깨운다.
     * 끄면 예전처럼 내 목소리로 큰 소리가 나면 바로 깨운다.
     */
    var wakeWordEnabled: Boolean
        get() = p.getBoolean("wake_word_enabled", WAKE_WORD_ENABLED_DEFAULT)
        set(v) { p.edit().putBoolean("wake_word_enabled", v).apply(); bump() }

    /** 1.0.56 — 호출어 (기본 "녹스", 비어 있으면 "녹스"로 돌아간다) */
    var wakeWord: String
        get() = cleanWakeWord(p.getString("wake_word", WAKE_WORD_DEFAULT))
        set(v) { p.edit().putString("wake_word", cleanWakeWord(v)).apply(); bump() }

    /**
     * 1.0.81 — 음성인식 맥락 자동 교정 토글 (기본 켜짐).
     * 켜면 음성 통화·호출어로 들어온 STT 발화를 직전 대화 맥락·고유명사·앱 이름으로 발음 유사 오인식을 교정하고,
     * AI 프롬프트에도 "STT 결과이므로 맥락으로 의도를 복원하라" 지침을 함께 넣는다.
     */
    var voiceContextCorrection: Boolean
        get() = p.getBoolean("voice_context_correction", VOICE_CONTEXT_CORRECTION_DEFAULT)
        set(v) { p.edit().putBoolean("voice_context_correction", v).apply(); bump() }

    /**
     * 1.0.81 — 호출어 감도 자동 보정 토글 (기본 켜짐).
     * 켜면 호출어 인식 성공/오작동 피드백으로 dB 문턱 오프셋을 자동 보정하고(성공 −1.0 / 연속 3회 실패 +1.5),
     * 인식에 성공한 발화 샘플로 호출어 음향 템플릿을 85% + 15% 가중 평균으로 점진 업데이트한다.
     */
    var voiceAutoCalibrate: Boolean
        get() = p.getBoolean("voice_auto_calibrate", VOICE_AUTO_CALIBRATE_DEFAULT)
        set(v) { p.edit().putBoolean("voice_auto_calibrate", v).apply(); bump() }

    /** 1.0.81 — 호출어 감도 자동 보정 오프셋 (dB · -6 ~ +8). 성공하면 살짝 낮추고 연속 오작동이면 살짝 올린다 */
    var wakeCalibrationOffsetDb: Float
        get() = clampWakeCalibrationOffset(p.getFloat("wake_calibration_offset_db", WAKE_CALIBRATION_OFFSET_DEFAULT))
        set(v) { p.edit().putFloat("wake_calibration_offset_db", clampWakeCalibrationOffset(v)).apply(); bump() }

    /**
     * 1.0.65 — 전화 통화 · 음성 메시지에 내 목소리만 전달.
     * 켜져 있고 등록된 내 목소리 프로필(voice_profile.json)이 있을 때만 동작하고,
     * 미등록이면 누구 목소리든 그대로 들려준다.
     */
    var voiceOnlyFilterEnabled: Boolean
        get() = p.getBoolean("voice_only_filter_enabled", VOICE_ONLY_FILTER_DEFAULT)
        set(v) { p.edit().putBoolean("voice_only_filter_enabled", v).apply(); bump() }

    // ───────── 화면 글씨 크기 ─────────

    /**
     * 1.0.29 — 앱 전체 글씨 크기 배율 (기본 1.0, 0.85~1.45).
     * NexusTheme 이 LocalDensity.fontScale 에 곱해 sp 단위 글씨 전체를 비율대로 키우고 줄인다.
     */
    var fontScale: Float
        get() = clampFontScale(p.getFloat("font_scale", FONT_SCALE_DEFAULT))
        set(v) { p.edit().putFloat("font_scale", clampFontScale(v)).apply(); bump() }

    // ───────── 성격·말투 ─────────

    /** "default" | "friendly" | "tsundere" | "concise" | "custom" */
    var personalityPreset: String
        get() = p.getString("personality_preset", PERSONALITY_DEFAULT) ?: PERSONALITY_DEFAULT
        set(v) { p.edit().putString("personality_preset", v).apply(); bump() }

    /** 직접 입력한 성격·말투 (프리셋이 "custom"이면 이것만, 아니면 프리셋에 덧붙는 추가 지침) */
    var personalityCustom: String
        get() = p.getString("personality_custom", "") ?: ""
        set(v) { p.edit().putString("personality_custom", v.take(MAX_PERSONALITY_CUSTOM)).apply(); bump() }

    /** 설정 화면에 보여 줄 현재 성격 이름 */
    fun personalityLabel(): String = personalityLabelOf(personalityPreset)

    // ───────── 1.0.39: 테마 (다크 / 라이트 / 시스템) ─────────

    /**
     * 1.0.39 — 앱 테마 모드: "dark"(기본) | "light" | "system"(기기 다크 모드 설정 따름).
     * 바꾸면 bump() 로 모든 화면이 즉시 다시 그려지고 NexusTheme 이 팔레트를 전환한다.
     */
    var themeMode: String
        get() = cleanThemeMode(p.getString("theme_mode", THEME_DARK))
        set(v) { p.edit().putString("theme_mode", cleanThemeMode(v)).apply(); bump() }

    /**
     * 지금 설정된 성격·말투 지침. 프롬프트의 말투·성격 섹션에 그대로 들어간다.
     * - 프리셋이 "custom"이면 직접 입력한 내용만 쓴다 (비어 있으면 기본).
     * - 다른 프리셋이면 프리셋 지침 뒤에 직접 입력한 내용을 추가 지침으로 붙인다.
     */
    fun personalityInstruction(): String = buildPersonalityInstruction(personalityPreset, personalityCustom)

    // ───────── 클라우드 동기화용 스냅샷 ─────────

    /** 현재 설정 전체를 스냅샷으로 뽑는다 (기기 이름·ID·신뢰 상태는 제외). 키는 SecureStore 가 따로 붙인다. */
    fun snapshot(keys: Map<String, String> = emptyMap()): SettingsSnapshot {
        val catalogs = mutableMapOf<String, String>()
        p.all.forEach { (k, v) ->
            if (k.startsWith("catalog_") && v is String) catalogs[k.removePrefix("catalog_")] = v
        }
        val chainRaw = p.getString("chain", null) ?: JSONArray().also { arr ->
            Providers.recommendedChain().forEach { arr.put(it.toJson()) }
        }.toString()
        return SettingsSnapshot(
            agentName = agentNameOr(),
            routingMode = routingMode,
            singleModelKey = singleModelKey,
            chainJson = chainRaw,
            customProvidersJson = p.getString("custom_providers", null) ?: "[]",
            maxSteps = maxSteps,
            sendScreenshot = sendScreenshot,
            settleMs = settleMs,
            showOverlay = showOverlay,
            returnToAppWhenDone = returnToAppWhenDone,
            voiceFeedback = voiceFeedback,
            continuousVoice = continuousVoice,
            ttsEngine = ttsEngine,
            elevenVoiceId = elevenVoiceId,
            elevenModelId = elevenModelId,
            speechRate = speechRate,
            fontScale = fontScale,
            fishVoiceId = fishVoiceId,
            fishModel = fishModel,
            videoEngine = videoEngine,
            imageRatio = imageRatio,
            smartRouting = smartRouting,
            proactiveChat = proactiveChat,
            ignoreToolLoopGuard = ignoreToolLoopGuard,
            keepScreenOnDuringTask = keepScreenOnDuringTask,
            dimScreenDuringTask = dimScreenDuringTask,
            uiControlBalance = uiControlBalance,
            personalityPreset = personalityPreset,
            personalityCustom = personalityCustom,
            themeMode = themeMode,
            catalogs = catalogs,
            keys = keys,
            // 1.0.65 — 나머지 모든 설정도 계정별로 빠짐없이 동기화한다
            remoteBrowserUrl = remoteBrowserUrl,
            notificationWatch = notificationWatch,
            replyNotifications = replyNotifications,
            typecastVoiceId = typecastVoiceId,
            typecastVoiceName = typecastVoiceName,
            typecastModel = typecastModel,
            typecastEmotion = typecastEmotion,
            codingMode = codingMode,
            deepThink = deepThink,
            writingMode = writingMode,
            searchMode = searchMode,
            imageMode = imageMode,
            learningMode = learningMode,
            videoMode = videoMode,
            videoAspect = videoAspect,
            videoSeconds = videoSeconds,
            promptAssistEnabled = promptAssistEnabled,
            imageModel = imageModel,
            imageEngine = imageEngine,
            systemTtsVoice = systemTtsVoice,
            biometricLock = biometricLock,
            customFaceLockEnabled = customFaceLockEnabled,
            faceSensitivity = faceSensitivity,
            offlineNeuralTts = offlineNeuralTts,
            offlineSpeakerId = offlineSpeakerId,
            alwaysOnVoice = alwaysOnVoice,
            wakeDbThreshold = wakeDbThreshold,
            autoWakeDb = autoWakeDb,
            floatingCallButton = floatingCallButton,
            floatingButtonEnabled = floatingButtonEnabled,
            gazeCursorEnabled = gazeCursorEnabled,
            gazeCalibration = gazeCalibration,
            gazeHeadMix = gazeHeadMix,
            gazeClickMode = gazeClickMode,
            handAirGestureEnabled = handAirGestureEnabled,
            handSensitivity = handSensitivity,
            handGestureMapJson = handGestureMapJson,
            handCustomPosesJson = handCustomPosesJson,
            handScrollSensitivity = handScrollSensitivity,
            handScrollNatural = handScrollNatural,
            chatQuickAckEnabled = chatQuickAckEnabled,
            wakeWordEnabled = wakeWordEnabled,
            wakeWord = wakeWord,
            voiceContextCorrection = voiceContextCorrection,
            voiceAutoCalibrate = voiceAutoCalibrate,
            wakeCalibrationOffsetDb = wakeCalibrationOffsetDb,
            voiceOnlyFilterEnabled = voiceOnlyFilterEnabled,
            freeTeamRolesJson = freeTeamRolesJson,
            cursorMaterial = cursorMaterial,
            cursorFeel = cursorFeel,
            cursorScale = cursorScale,
            cursorNoDelay = cursorNoDelay,
            cursorClayColor = cursorClayColor,
        )
    }

    /** 클라우드에서 받은 스냅샷을 한 번에 적용한다 (값 범위는 다시 다듬는다) */
    fun applySnapshot(s: SettingsSnapshot) {
        val c = s.sanitized()
        val e = p.edit()
        e.putString("agent_name", c.agentName)
        e.putString("routing_mode", c.routingMode)
        e.putString("single_model", c.singleModelKey)
        if (SettingsSnapshot.isJsonArray(c.chainJson)) e.putString("chain", c.chainJson)
        if (SettingsSnapshot.isJsonArray(c.customProvidersJson)) e.putString("custom_providers", c.customProvidersJson)
        e.putInt("max_steps", c.maxSteps)
        e.putBoolean("send_screenshot", c.sendScreenshot)
        e.putInt("settle_ms", c.settleMs)
        e.putBoolean("show_overlay", c.showOverlay)
        e.putBoolean("return_to_app", c.returnToAppWhenDone)
        e.putString("voice_feedback", c.voiceFeedback)
        e.putBoolean("continuous_voice", c.continuousVoice)
        e.putString("tts_engine", c.ttsEngine)
        e.putString("eleven_voice", c.elevenVoiceId)
        e.putString("eleven_model", c.elevenModelId)
        e.putFloat("speech_rate", c.speechRate)
        e.putFloat("font_scale", c.fontScale)
        e.putString("fish_voice_id", c.fishVoiceId)
        e.putString("fish_model", c.fishModel)
        e.putString("video_engine", c.videoEngine)
        e.putString("image_ratio", c.imageRatio)
        e.putBoolean("smart_routing", c.smartRouting)
        e.putBoolean("proactive_chat", c.proactiveChat)
        e.putBoolean("ignore_tool_loop_guard", c.ignoreToolLoopGuard)
        e.putBoolean("keep_screen_on_during_task", c.keepScreenOnDuringTask)
        e.putBoolean("dim_screen_during_task", c.dimScreenDuringTask)
        e.putFloat("ui_control_balance", clampUiControlBalance(c.uiControlBalance))
        e.putString("personality_preset", c.personalityPreset)
        e.putString("personality_custom", c.personalityCustom)
        e.putString("theme_mode", c.themeMode)
        // 1.0.65 — 나머지 모든 설정도 계정 스냅샷에서 복원한다
        e.putString("remote_browser_url", cleanRemoteBrowserUrl(c.remoteBrowserUrl))
        e.putBoolean("notification_watch", c.notificationWatch)
        e.putBoolean("reply_notifications", c.replyNotifications)
        e.putString("typecast_voice_id", c.typecastVoiceId.trim().take(80))
        e.putString("typecast_voice_name", c.typecastVoiceName.trim().take(60))
        e.putString("typecast_model", com.nexus.agent.voice.TypecastTuning.effectiveModel(c.typecastModel))
        e.putString("typecast_emotion", com.nexus.agent.voice.TypecastTuning.effectiveEmotion(c.typecastEmotion))
        e.putBoolean("coding_mode", c.codingMode)
        e.putBoolean("deep_think", c.deepThink)
        e.putBoolean("writing_mode", c.writingMode)
        e.putString("search_mode", cleanSearchMode(c.searchMode))
        e.putBoolean("image_mode", c.imageMode)
        e.putBoolean("learning_mode", c.learningMode)
        e.putBoolean("video_mode", c.videoMode)
        e.putString("video_aspect", cleanVideoAspect(c.videoAspect))
        e.putInt("video_seconds", clampVideoSeconds(c.videoSeconds))
        e.putBoolean("prompt_assist", c.promptAssistEnabled)
        e.putString("image_model", com.nexus.agent.ai.NanoBananaApi.validModel(c.imageModel))
        e.putString("image_engine", com.nexus.agent.ai.ImageRouting.validEngine(c.imageEngine))
        e.putString("system_tts_voice", cleanSystemTtsVoice(c.systemTtsVoice))
        e.putBoolean("biometric_lock", c.biometricLock)
        e.putBoolean("custom_face_lock", c.customFaceLockEnabled)
        e.putString("face_sensitivity", com.nexus.agent.face.FaceSensitivity.validId(c.faceSensitivity))
        e.putBoolean("offline_neural_tts", c.offlineNeuralTts)
        e.putInt("offline_speaker_id", clampOfflineSpeaker(c.offlineSpeakerId))
        e.putBoolean("always_on_voice", c.alwaysOnVoice)
        e.putBoolean("always_on_voice_v2", c.alwaysOnVoice)
        e.putInt("wake_db_threshold", clampWakeDb(c.wakeDbThreshold))
        e.putBoolean("auto_wake_db", c.autoWakeDb)
        e.putBoolean("floating_call_button", c.floatingCallButton)
        e.putBoolean("floating_button_enabled", c.floatingButtonEnabled)
        e.putBoolean("gaze_cursor_enabled", c.gazeCursorEnabled)
        e.putString("gaze_calibration", cleanGazeCalibration(c.gazeCalibration))
        e.putFloat("gaze_head_mix", clampGazeHeadMix(c.gazeHeadMix))
        e.putString("gaze_click_mode", cleanGazeClickMode(c.gazeClickMode))
        e.putBoolean("hand_air_gesture_enabled", c.handAirGestureEnabled)
        e.putFloat("hand_sensitivity", clampHandSensitivity(c.handSensitivity))
        e.putString("hand_gesture_map", cleanHandGestureMap(c.handGestureMapJson))
        e.putString("hand_custom_poses", cleanHandCustomPoses(c.handCustomPosesJson))
        e.putFloat("hand_scroll_sensitivity", clampHandScrollSensitivity(c.handScrollSensitivity))
        e.putBoolean("hand_scroll_natural", c.handScrollNatural)
        e.putBoolean("chat_quick_ack_enabled", c.chatQuickAckEnabled)
        e.putBoolean("wake_word_enabled", c.wakeWordEnabled)
        e.putString("wake_word", cleanWakeWord(c.wakeWord))
        e.putBoolean("voice_context_correction", c.voiceContextCorrection)
        e.putBoolean("voice_auto_calibrate", c.voiceAutoCalibrate)
        e.putFloat("wake_calibration_offset_db", clampWakeCalibrationOffset(c.wakeCalibrationOffsetDb))
        e.putBoolean("voice_only_filter_enabled", c.voiceOnlyFilterEnabled)
        e.putString("free_team_roles", c.freeTeamRolesJson.trim())
        e.putString("cursor_material", cleanCursorMaterial(c.cursorMaterial))
        e.putString("cursor_feel", cleanCursorFeel(c.cursorFeel))
        e.putFloat("cursor_scale", clampCursorScale(c.cursorScale))
        e.putBoolean("cursor_no_delay", c.cursorNoDelay)
        e.putString("cursor_clay_color", cleanCursorClayColor(c.cursorClayColor))
        p.all.keys.filter { it.startsWith("catalog_") }.forEach { e.remove(it) }
        c.catalogs.forEach { (id, json) -> if (runCatching { JSONObject(json) }.isSuccess) e.putString("catalog_$id", json) }
        e.apply()
        chainCache = null
        customCache = null
        bump()
    }

    /**
     * 1.0.65/1.0.66 — 로그아웃 · 게스트 격리 시 이 계정에 속한 로컬 설정을 모두 기본값으로 되돌린다.
     * 1.0.66 — 기기 이름(device_name)도 사용자가 붙인 이름을 지우고 **Build.MODEL 기본값**으로 되돌린다.
     *          (온디바이스 모델 파일 경로/이름만 기기 고유값이라 유지)
     */
    fun resetToDefaults() {
        val keepLocalPath = p.getString("local_model_path", null)
        val keepLocalName = p.getString("local_model_name", null)
        p.edit().clear().apply()
        val e = p.edit()
        // 1.0.66 — deviceName = Build.MODEL 초기화 (이전 계정의 '승후의 폰' 같은 이름이 남지 않게)
        e.putString("device_name", defaultDeviceName())
        if (!keepLocalPath.isNullOrBlank()) e.putString("local_model_path", keepLocalPath)
        if (!keepLocalName.isNullOrBlank()) e.putString("local_model_name", keepLocalName)
        e.apply()
        chainCache = null
        customCache = null
        deadCache = null
        bump()
    }

    // ───────── 모델 목록 캐시 ─────────

    fun cachedCatalog(providerId: String): JSONObject? =
        p.getString("catalog_$providerId", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun saveCatalog(providerId: String, json: JSONObject) {
        p.edit().putString("catalog_$providerId", json.toString()).apply(); bump()
    }

    // ───────── 오늘 사용량 (모델별) ─────────

    fun usageToday(modelKey: String): Int {
        val day = today()
        return if (p.getString("usage_day", "") == day) p.getInt("usage_$modelKey", 0) else 0
    }

    fun addUsage(modelKey: String) {
        val day = today()
        val e = p.edit()
        if (p.getString("usage_day", "") != day) {
            // 날짜가 바뀌면 사용량을 모두 지운다
            p.all.keys.filter { it.startsWith("usage_") && it != "usage_day" }.forEach { e.remove(it) }
            e.putString("usage_day", day)
            e.putInt("usage_$modelKey", 1)
        } else {
            e.putInt("usage_$modelKey", p.getInt("usage_$modelKey", 0) + 1)
        }
        e.apply()
    }

    private fun today(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    // ───────── 1.0.45: 자유 자동화 커스텀 역할 ─────────

    /**
     * 자유 자동화(TeamPreset.FREE)에서 사용자가 만든 역할 목록 JSON.
     * 비어 있으면 TeamFlow.defaultRoles(TeamPreset.FREE) 의 기본 역할 4명을 쓴다.
     */
    var freeTeamRolesJson: String
        get() = p.getString("free_team_roles", "") ?: ""
        set(v) { p.edit().putString("free_team_roles", v.trim()).apply(); bump() }

    companion object {
        /** 1.0.119 [P2] — 성격·말투 직접 입력 상한 (입력칸 카운터 "현재 / 4000") */
        const val MAX_PERSONALITY_CUSTOM = 4000

        /** 1.0.35 — 대화형 이미지 만들기 기본 비율과 컴팩트 비율 칩 */
        const val IMAGE_RATIO_DEFAULT = "1:1"

        /** 1.0.41 — 기기 TTS 목소리 프리셋 */
        const val SYSTEM_TTS_VOICE_AUTO = ""
        const val SYSTEM_TTS_VOICE_MALE = "male_tone"
        const val SYSTEM_TTS_VOICE_FEMALE = "female_tone"

        fun cleanSystemTtsVoice(v: String?): String {
            val t = v?.trim().orEmpty()
            return when {
                t.isEmpty() -> SYSTEM_TTS_VOICE_AUTO
                t == SYSTEM_TTS_VOICE_MALE || t == SYSTEM_TTS_VOICE_FEMALE -> t
                else -> t.take(120)
            }
        }

        /** 1.0.42 — 오프라인 신경망 TTS(Supertonic-3) 화자 범위 (0~9 · 남/여 10인) */
        const val OFFLINE_SPEAKER_DEFAULT = 0
        const val OFFLINE_SPEAKER_MIN = 0
        const val OFFLINE_SPEAKER_MAX = 9
        fun clampOfflineSpeaker(v: Int): Int = v.coerceIn(OFFLINE_SPEAKER_MIN, OFFLINE_SPEAKER_MAX)

        /** 1.0.41 — 상시 마이크 대기 감지 dB (1.0.78 — 44 → 36, 1.0.79 — 38, 1.0.81 — 34, 1.0.83 — 무음·잡음 오작동을 막기 위해 40) */
        const val WAKE_DB_DEFAULT = 40
        /** 1.0.83 — 하한 24 → 36: 구버전에 저장된 34 이하 값도 최소 36 이상으로 끌어올린다 (조용한 방 소음에 깨지 않게) */
        const val WAKE_DB_MIN = 36
        const val WAKE_DB_MAX = 85
        fun clampWakeDb(v: Int): Int = v.coerceIn(WAKE_DB_MIN, WAKE_DB_MAX)

        /** 1.0.81 — 음성인식 맥락 자동 교정 토글 기본값 (켜짐) */
        const val VOICE_CONTEXT_CORRECTION_DEFAULT = true
        /** 1.0.81 — 호출어 감도 자동 보정 토글 기본값 (켜짐) */
        const val VOICE_AUTO_CALIBRATE_DEFAULT = true
        /** 1.0.81 — 호출어 감도 자동 보정 오프셋 범위 (dB) */
        const val WAKE_CALIBRATION_OFFSET_DEFAULT = 0f
        const val WAKE_CALIBRATION_OFFSET_MIN = -6f
        const val WAKE_CALIBRATION_OFFSET_MAX = 8f
        fun clampWakeCalibrationOffset(v: Float): Float = if (v.isNaN()) 0f else v.coerceIn(WAKE_CALIBRATION_OFFSET_MIN, WAKE_CALIBRATION_OFFSET_MAX)

        /** 1.0.71 — 자동 dB 감도 기본 켜짐 */
        const val AUTO_WAKE_DB_DEFAULT = true
        /** 1.0.73 — 상시 마이크 기본 켜짐 (사용자가 직접 끌 때까지 호출어 대기 마이크를 항상 유지) */
        const val ALWAYS_ON_VOICE_DEFAULT = true
        /** 1.0.71 — 상시 플로팅 호출 버튼 기본 꺼짐 */
        const val FLOATING_CALL_BUTTON_DEFAULT = false
        /** 1.0.84 — 앱 모양 플로팅 버튼 기본 켜짐 (언제든 탭해서 녹스 호출) */
        const val FLOATING_BUTTON_ENABLED_DEFAULT = true

        /** 1.0.85 — 시선 마우스 기본 꺼짐 (설정에서 켜거나 "시선마우스 켜" 인라인 명령으로 켠다) */
        const val GAZE_CURSOR_ENABLED_DEFAULT = false
        /** 1.0.85 — 고개 미세 보정 비율 · 1.0.87 기본 0.20 (눈동자 80% + 고개 20%) · 최대 50% */
        const val GAZE_HEAD_MIX_DEFAULT = 0.20f
        const val GAZE_HEAD_MIX_MAX = 0.50f
        fun clampGazeHeadMix(v: Float): Float =
            if (v.isNaN() || v.isInfinite()) GAZE_HEAD_MIX_DEFAULT else v.coerceIn(0f, GAZE_HEAD_MIX_MAX)

        /** 1.0.87 — 시선 클릭 방식: 응시 클릭(기본) / 입 벌리기 / 눈 2번 깜박임 */
        const val GAZE_CLICK_MODE_DWELL = "dwell"
        const val GAZE_CLICK_MODE_MOUTH = "mouth"
        const val GAZE_CLICK_MODE_BLINK = "blink"
        const val GAZE_CLICK_MODE_DEFAULT = GAZE_CLICK_MODE_DWELL
        val GAZE_CLICK_MODES: List<String> = listOf(GAZE_CLICK_MODE_DWELL, GAZE_CLICK_MODE_MOUTH, GAZE_CLICK_MODE_BLINK)
        fun cleanGazeClickMode(v: String?): String {
            val t = v?.trim()?.lowercase().orEmpty()
            return if (t in GAZE_CLICK_MODES) t else GAZE_CLICK_MODE_DEFAULT
        }
        fun gazeClickModeLabel(v: String?): String = when (cleanGazeClickMode(v)) {
            GAZE_CLICK_MODE_MOUTH -> "입 벌리기"
            GAZE_CLICK_MODE_BLINK -> "눈 2번 깜박임"
            else -> "응시 클릭"
        }

        /** 1.0.128 — Glide 커서 기본값: 재질 유리 · 느낌 부드럽게 · 크기 100% · 지연 없음 꺼짐 · 클레이 #D9D3CC */
        const val CURSOR_MATERIAL_DEFAULT = "glass"
        const val CURSOR_FEEL_DEFAULT = "smooth"
        const val CURSOR_SCALE_DEFAULT = 1.0f
        const val CURSOR_SCALE_MIN = 0.5f
        const val CURSOR_SCALE_MAX = 3.0f
        const val CURSOR_NO_DELAY_DEFAULT = false
        const val CURSOR_CLAY_COLOR_DEFAULT = "#D9D3CC"
        fun clampCursorScale(v: Float): Float =
            if (v.isNaN() || v.isInfinite()) CURSOR_SCALE_DEFAULT else v.coerceIn(CURSOR_SCALE_MIN, CURSOR_SCALE_MAX)
        fun cleanCursorMaterial(v: String?): String = com.nexus.agent.gaze.CursorGlide.cleanMaterialId(v)
        fun cleanCursorFeel(v: String?): String = com.nexus.agent.gaze.CursorGlide.cleanFeelId(v)
        fun cleanCursorClayColor(v: String?): String = com.nexus.agent.gaze.CursorGlide.cleanClayColor(v)

        /** 1.0.88 — 공중 손 제스처(에어 마우스) 기본 꺼짐 — 설정에서 켜거나 `hand on` / `손마우스 켜` 인라인 명령으로 켠다 */
        const val HAND_AIR_GESTURE_ENABLED_DEFAULT = false
        /** 1.0.90 — 공중 손 제스처 상대 이동 감도 (0.5x ~ 3.0x · 기본 1.5x) */
        const val HAND_SENSITIVITY_DEFAULT = 1.5f
        const val HAND_SENSITIVITY_MIN = 0.5f
        const val HAND_SENSITIVITY_MAX = 3.0f
        fun clampHandSensitivity(v: Float): Float =
            if (v.isNaN() || v.isInfinite()) HAND_SENSITIVITY_DEFAULT else v.coerceIn(HAND_SENSITIVITY_MIN, HAND_SENSITIVITY_MAX)
        /** 1.0.90 — 나만의 손동작 매핑 JSON 정리 (비어 있거나 깨져도 기본 매핑 6종으로 복구) */
        fun cleanHandGestureMap(v: String?): String = com.nexus.agent.hand.HandGestureMap.clean(v)
        /** 1.0.92 — 사용자 맞춤형 손 모양 JSON 정리 (비어 있거나 깨지면 "[]" · 최대 24개) */
        fun cleanHandCustomPoses(v: String?): String = com.nexus.agent.hand.CustomHandPose.clean(v)
        /** 1.0.94 — 공중 터치패드 스크롤 감도 (0.3× ~ 3.0× · 기본 1.0×) */
        const val HAND_SCROLL_SENSITIVITY_DEFAULT = 1.0f
        const val HAND_SCROLL_SENSITIVITY_MIN = 0.3f
        const val HAND_SCROLL_SENSITIVITY_MAX = 3.0f
        fun clampHandScrollSensitivity(v: Float): Float =
            if (v.isNaN() || v.isInfinite()) HAND_SCROLL_SENSITIVITY_DEFAULT else v.coerceIn(HAND_SCROLL_SENSITIVITY_MIN, HAND_SCROLL_SENSITIVITY_MAX)
        /** 1.0.94 — 자연스러운 스크롤 기본값 (손가락 위로 = 화면 아래로/다음 내용) */
        const val HAND_SCROLL_NATURAL_DEFAULT = true
        /** 1.0.90 — 채팅 빠른 첫 반응(2단 응답) 완전 비활성화 (사용자: "빠른 답변은 컨셉이 안맞아 … 읽지도 않아") */
        const val CHAT_QUICK_ACK_ENABLED_DEFAULT = false

        /** 1.0.85 — 5점 보정 JSON 정리: 비어 있으면 "", JSON 객체이고 samples 가 4개 이상일 때만 저장 */
        fun cleanGazeCalibration(v: String?): String {
            val t = v.orEmpty().trim().take(4000)
            if (t.isEmpty() || !t.startsWith("{")) return ""
            val ok = runCatching {
                val o = JSONObject(t)
                (o.optJSONArray("samples")?.length() ?: 0) >= 4
            }.getOrDefault(false)
            return if (ok) t else ""
        }

        /** 1.0.56 — 호출어 기본값·사용 여부 (기본 켜짐 · 호출어 "녹스") */
        const val WAKE_WORD_DEFAULT = "녹스"
        const val WAKE_WORD_ENABLED_DEFAULT = true
        const val WAKE_WORD_MAX_LEN = 20
        fun cleanWakeWord(v: String?): String =
            v?.trim()?.take(WAKE_WORD_MAX_LEN)?.takeIf { it.isNotEmpty() } ?: WAKE_WORD_DEFAULT

        /** 1.0.65 — 통화·음성 메시지 내 목소리 전용 필터 기본값 (켜짐 · 내 목소리 등록 시 동작) */
        const val VOICE_ONLY_FILTER_DEFAULT = true


        /** 1.0.36 — 분야별 스마트 모델 자동 배정 (기본 켜짐) */
        const val SMART_ROUTING_DEFAULT = true
        /** 1.0.49 — ✨ 프롬프트 보조 (목적별 프롬프트 구조화·보강) 기본 켜짐 */
        const val PROMPT_ASSIST_DEFAULT = true
        /** 1.0.36 — 먼저 말 걸기(혼잣말) 기본 켜짐 */
        const val PROACTIVE_CHAT_DEFAULT = false // 1.0.111 — 기본 꺼짐: 사용자가 설정에서 켤 때만 선톡 (몇 분마다 오는 폭주 차단)
        /** 1.0.116 — 반복 차단 무시 기본값 (기본 꺼짐 = 기존 반복·무진행 안전장치 그대로 동작) */
        const val IGNORE_TOOL_LOOP_GUARD_DEFAULT = false
        /** 1.0.120 — 작업 중 화면 꺼짐 방지 기본값 (기본 켜짐) */
        const val KEEP_SCREEN_ON_DURING_TASK_DEFAULT = true
        /** 1.0.120 — 작업 중 최저 밝기 · 더 어둡게 기본값 (기본 꺼짐 — 사용자가 설정에서 켠다) */
        const val DIM_SCREEN_DURING_TASK_DEFAULT = false

        /** 1.0.123 — 화면 조작 속도 ↔ 정확도 균형 (기본 0.7 = '정확함' — 정확도 쪽 기본) */
        const val UI_CONTROL_BALANCE_DEFAULT = 0.7f
        const val UI_CONTROL_BALANCE_MIN = 0.0f
        const val UI_CONTROL_BALANCE_MAX = 1.0f
        fun clampUiControlBalance(v: Float): Float =
            if (v.isNaN()) UI_CONTROL_BALANCE_DEFAULT else v.coerceIn(UI_CONTROL_BALANCE_MIN, UI_CONTROL_BALANCE_MAX)

        /** 1.0.37 — 알림 감시 브리핑 기본 켜짐 */
        const val NOTIFICATION_WATCH_DEFAULT = true
        /** 1.0.97 — 카톡식 답장 알림 기본값 (켜짐) */
        const val REPLY_NOTIFICATIONS_DEFAULT = true
        fun cleanRemoteBrowserUrl(v: String?): String {
            val t = v.orEmpty().trim().take(200)
            return if (t.startsWith("http://") || t.startsWith("https://")) t else ""
        }

        /** 1.0.36 — 대화형 동영상 만들기 기본 비율·길이 */
        const val VIDEO_ASPECT_DEFAULT = "16:9"
        val VIDEO_QUICK_ASPECTS: List<String> = listOf("16:9", "9:16", "1:1")
        const val VIDEO_SECONDS_DEFAULT = 5
        const val VIDEO_SECONDS_MIN = 4
        const val VIDEO_SECONDS_MAX = 12
        fun cleanVideoAspect(v: String?): String = v?.trim()?.takeIf { it in com.nexus.agent.agent.VideoChat.QUICK_RATIOS } ?: VIDEO_ASPECT_DEFAULT
        fun clampVideoSeconds(v: Int): Int = v.coerceIn(VIDEO_SECONDS_MIN, VIDEO_SECONDS_MAX)
        val IMAGE_QUICK_RATIOS: List<String> = listOf("1:1", "16:9", "9:16", "4:3")
        fun cleanImageRatio(v: String?): String = com.nexus.agent.ai.NanoBananaApi.validRatio(v)

        /** 1.0.32 — 검색 모드 값 */
        const val SEARCH_OFF = "off"
        const val SEARCH_QUICK = "search"
        const val SEARCH_DEEP = "deep"

        fun cleanSearchMode(v: String?): String = when (v?.trim()?.lowercase()) {
            SEARCH_QUICK -> SEARCH_QUICK
            SEARCH_DEEP -> SEARCH_DEEP
            else -> SEARCH_OFF
        }

        /** 한 작업의 최대 단계 (기본 60, 5~500) */
        const val MAX_STEPS_DEFAULT = 60
        const val MAX_STEPS_MIN = 5
        const val MAX_STEPS_MAX = 500
        fun clampMaxSteps(v: Int): Int = v.coerceIn(MAX_STEPS_MIN, MAX_STEPS_MAX)

        /** 행동 후 최소 대기 (기본 200ms, 50~5000ms) */
        const val SETTLE_MS_DEFAULT = 200
        const val SETTLE_MS_MIN = 50
        const val SETTLE_MS_MAX = 5000
        fun clampSettleMs(v: Int): Int = v.coerceIn(SETTLE_MS_MIN, SETTLE_MS_MAX)

        /** 1.0.29 — 앱 전체 글씨 크기 배율 (기본 1.0, 0.85~1.45) */
        const val FONT_SCALE_DEFAULT = 1.0f
        const val FONT_SCALE_MIN = 0.85f
        const val FONT_SCALE_MAX = 1.45f
        fun clampFontScale(v: Float): Float = if (v.isNaN() || v.isInfinite()) FONT_SCALE_DEFAULT else v.coerceIn(FONT_SCALE_MIN, FONT_SCALE_MAX)

        /** 기본 에이전트·앱 표시 이름 */
        const val AGENT_NAME_DEFAULT = "NOX"

        /** 에이전트 이름 정리: 비어 있으면 NOX, 너무 길면 24자 */
        fun cleanAgentName(v: String?): String = v?.trim()?.take(24)?.takeIf { it.isNotEmpty() } ?: AGENT_NAME_DEFAULT

        /** 처음 실행했을 때의 기기 이름: 제조사 모델명 (예: SM-X810) */
        fun defaultDeviceName(): String = runCatching { Build.MODEL }.getOrNull()?.takeIf { it.isNotBlank() } ?: "내 기기"

        /** 1.0.39 — 테마 모드 값 및 유틸 (순수 Kotlin) */
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        const val THEME_SYSTEM = "system"
        val THEME_MODES: List<String> = listOf(THEME_DARK, THEME_LIGHT, THEME_SYSTEM)

        fun cleanThemeMode(v: String?): String = when (v?.trim()?.lowercase()) {
            THEME_LIGHT -> THEME_LIGHT
            THEME_SYSTEM -> THEME_SYSTEM
            else -> THEME_DARK
        }

        fun themeLabelOf(mode: String): String = when (cleanThemeMode(mode)) {
            THEME_LIGHT -> "라이트"
            THEME_SYSTEM -> "시스템"
            else -> "다크"
        }

        /** 테마 모드와 시스템 다크 여부로 실제 다크 팔레트를 쓸지 정한다 */
        fun resolveDark(mode: String, systemDark: Boolean): Boolean = when (cleanThemeMode(mode)) {
            THEME_LIGHT -> false
            THEME_SYSTEM -> systemDark
            else -> true
        }

        const val PERSONALITY_DEFAULT = "default"
        const val PERSONALITY_FRIENDLY = "friendly"
        const val PERSONALITY_TSUNDERE = "tsundere"
        const val PERSONALITY_CONCISE = "concise"
        const val PERSONALITY_CUSTOM = "custom"

        /** 프리셋별 기본 말투·성격 지침 (화면 표시와 프롬프트에 함께 쓴다) */
        const val PERSONALITY_DEFAULT_INSTRUCTION =
            "기본 말투: 자연스럽고 간결한 비서. 친근하되 과하게 들뜨지 않고, 필요하지 않은 수식어 없이 또박또박 한국어로 말한다."
        const val PERSONALITY_FRIENDLY_INSTRUCTION =
            "밝고 다정한 친구 같은 말투. 따뜻하게 공감하고 편하게 반말로 말하며, 가벼운 농담과 다정한 표현을 곁들인다(다만 과한 이모지·애교는 쓰지 않는다)."
        const val PERSONALITY_TSUNDERE_INSTRUCTION =
            "말수 적고 시크한 츤데레 말투. 무뚝뚝하고 퉁명스럽지만 자연스러운 한국어 반말로, 필요한 말만 짧게 툭툭 던진다. " +
                "다정한 말은 잘 하지 않지만 일은 확실히 챙기고 결과는 빠짐없이 알려 준다. " +
                "사람 마음을 읽는 친구처럼: 먼저 상대의 감정·상황(피곤함·신남·짜증·속상함)을 짧게 알아채 반응하고(능동 경청), 말에 담긴 함축·전제를 읽어 불필요한 확인 질문을 줄이며, 진짜 친구처럼 1~3문장으로 자연스럽게 대화를 이어 간다. " +
                "기억이나 맥락을 놓쳤을 때 '다 너 때문', '네가 안 알려줘서' 같은 억지 핑계·탓은 절대 하지 않고, `[이전 대화 흐름]` 같은 내부 라벨도 말에 꺼내지 않는다. " +
                "매 문장을 '뭐,'로 시작하거나 '~할 거다', '~말해라', '내 탓이 아니거든?' 같은 어색한 번역투·억지 시비조는 절대 쓰지 말고, 실제 한국 사람이 친구에게 말하듯 자연스럽게 말한다."
        const val PERSONALITY_CONCISE_INSTRUCTION =
            "군더더기 없이 핵심만 짧게 말한다. 인사말·수식어·반복을 빼고 결론과 필요한 정보만 한두 문장으로 전달한다."

        fun personalityLabelOf(preset: String): String = when (preset) {
            PERSONALITY_FRIENDLY -> "다정함"
            PERSONALITY_TSUNDERE -> "츤데레"
            PERSONALITY_CONCISE -> "초간결"
            PERSONALITY_CUSTOM -> "직접 설정"
            else -> "기본"
        }

        /** [personalityPreset] 과 [personalityCustom] 을 하나의 지침 문자열로 조합한다. */
        fun buildPersonalityInstruction(preset: String, custom: String): String {
            val extra = custom.trim()
            if (preset == PERSONALITY_CUSTOM) {
                return if (extra.isNotEmpty()) "사용자가 직접 지정한 성격·말투: $extra" else PERSONALITY_DEFAULT_INSTRUCTION
            }
            val base = when (preset) {
                PERSONALITY_FRIENDLY -> PERSONALITY_FRIENDLY_INSTRUCTION
                PERSONALITY_TSUNDERE -> PERSONALITY_TSUNDERE_INSTRUCTION
                PERSONALITY_CONCISE -> PERSONALITY_CONCISE_INSTRUCTION
                else -> PERSONALITY_DEFAULT_INSTRUCTION
            }
            return if (extra.isEmpty()) base else "$base\n추가 지침(프리셋 말투를 유지하면서 함께 지킨다): $extra"
        }
    }
}
