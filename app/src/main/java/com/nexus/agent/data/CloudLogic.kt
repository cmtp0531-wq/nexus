package com.nexus.agent.data

import org.json.JSONArray
import org.json.JSONObject
import com.nexus.agent.sync.AccountInfo
import java.security.MessageDigest
import java.util.Base64
import java.util.Random

/**
 * 구글 로그인 동기화·메일 인증 코드·원격 제어 라우팅의 순수 로직.
 * Android 의존성이 없어 단위 테스트에서 그대로 검증한다. (Firebase 입출력은 FirebaseSync 가 맡는다)
 */

// ─────────────────────────── 1. 설정 스냅샷 & 병합 ───────────────────────────

/**
 * 같은 계정의 기기끼리 동기화하는 설정 전체. 기기 고유값(ID·이름·신뢰 상태)은 넣지 않는다.
 * keys 는 SecureStore 의 "key_*" 값들과 1.0.86 GitHub 전권 에이전트 토큰(github_token)이며, 빈 문자열("")은 삭제 표시(묘비)다.
 * 1.0.86 — [SettingsSync.syncedKeyName] 으로 github_token 도 key_* 와 함께 계정 기기끼리 동기화한다.
 */
data class SettingsSnapshot(
    val agentName: String = Settings.AGENT_NAME_DEFAULT,
    val routingMode: String = "auto",
    val singleModelKey: String = "",
    val chainJson: String = "[]",
    val customProvidersJson: String = "[]",
    val maxSteps: Int = Settings.MAX_STEPS_DEFAULT,
    val sendScreenshot: Boolean = true,
    val settleMs: Int = Settings.SETTLE_MS_DEFAULT,
    val showOverlay: Boolean = true,
    val returnToAppWhenDone: Boolean = false,
    val voiceFeedback: String = "final",
    val continuousVoice: Boolean = false,
    val ttsEngine: String = "system",
    val elevenVoiceId: String = "",
    val elevenModelId: String = "eleven_flash_v2_5",
    val speechRate: Float = 1.05f,
    /** 1.0.29 — 앱 전체 글씨 크기 배율 (0.85~1.45) */
    val fontScale: Float = 1.0f,
    /** 1.0.32 — Fish Audio TTS Voice ID(비우면 기본 목소리) · 모델 ID(기본 s3-pro-free) */
    val fishVoiceId: String = "",
    val fishModel: String = com.nexus.agent.voice.FishTuning.DEFAULT_MODEL,
    /** 1.0.33 — 동영상 생성 엔진(auto | agnes | zhipu) */
    val videoEngine: String = com.nexus.agent.agent.VideoRouting.AUTO,
    /** 1.0.35 — 대화형 이미지 만들기 기본 비율 (1:1 | 3:4 | 4:3 | 9:16 | 16:9) */
    val imageRatio: String = Settings.IMAGE_RATIO_DEFAULT,
    /** 1.0.36 — 분야별 AI 강점 프로필 기반 스마트 모델 자동 배정 (기본 켜짐) */
    val smartRouting: Boolean = Settings.SMART_ROUTING_DEFAULT,
    /** 1.0.36 — 먼저 말 걸기(혼잣말) */
    val proactiveChat: Boolean = Settings.PROACTIVE_CHAT_DEFAULT,
    /** 1.0.116 — 반복 차단 무시 (기본 false) */
    val ignoreToolLoopGuard: Boolean = Settings.IGNORE_TOOL_LOOP_GUARD_DEFAULT,
    /** 1.0.120 — 작업 중 화면 꺼짐 방지 (기본 true) */
    val keepScreenOnDuringTask: Boolean = Settings.KEEP_SCREEN_ON_DURING_TASK_DEFAULT,
    /** 1.0.120 — 작업 중 최저 밝기 · 더 어둡게 (기본 false) */
    val dimScreenDuringTask: Boolean = Settings.DIM_SCREEN_DURING_TASK_DEFAULT,
    /** 1.0.123 — 화면 조작 속도 ↔ 정확도 균형 (0.0~1.0 · 기본 0.7 정확함) */
    val uiControlBalance: Float = Settings.UI_CONTROL_BALANCE_DEFAULT,
    val personalityPreset: String = Settings.PERSONALITY_DEFAULT,
    val personalityCustom: String = "",
    /** 1.0.39 — 앱 테마 모드 (dark | light | system) */
    val themeMode: String = Settings.THEME_DARK,
    /** 제공업체별 모델 목록 캐시 (providerId -> catalog JSON 문자열) */
    val catalogs: Map<String, String> = emptyMap(),
    /** 암호화 키 저장소의 key_* 값들 ("이름" -> 값, "" = 삭제됨) */
    val keys: Map<String, String> = emptyMap(),
    // ───────── 1.0.65 — 계정별로 빠짐없이 저장하는 나머지 설정 ─────────
    val remoteBrowserUrl: String = "",
    val notificationWatch: Boolean = Settings.NOTIFICATION_WATCH_DEFAULT,
    val typecastVoiceId: String = "",
    val typecastVoiceName: String = "",
    val typecastModel: String = com.nexus.agent.voice.TypecastTuning.DEFAULT_MODEL,
    val typecastEmotion: String = com.nexus.agent.voice.TypecastTuning.DEFAULT_EMOTION,
    val codingMode: Boolean = false,
    val deepThink: Boolean = false,
    val writingMode: Boolean = false,
    val searchMode: String = Settings.SEARCH_OFF,
    val imageMode: Boolean = false,
    val learningMode: Boolean = false,
    val videoMode: Boolean = false,
    val videoAspect: String = Settings.VIDEO_ASPECT_DEFAULT,
    val videoSeconds: Int = Settings.VIDEO_SECONDS_DEFAULT,
    val promptAssistEnabled: Boolean = Settings.PROMPT_ASSIST_DEFAULT,
    val imageModel: String = com.nexus.agent.ai.NanoBananaApi.DEFAULT_MODEL,
    val imageEngine: String = com.nexus.agent.ai.ImageRouting.AUTO,
    val systemTtsVoice: String = Settings.SYSTEM_TTS_VOICE_AUTO,
    val biometricLock: Boolean = false,
    val customFaceLockEnabled: Boolean = false,
    val faceSensitivity: String = "normal",
    val offlineNeuralTts: Boolean = false,
    val offlineSpeakerId: Int = Settings.OFFLINE_SPEAKER_DEFAULT,
    val alwaysOnVoice: Boolean = false,
    val wakeDbThreshold: Int = Settings.WAKE_DB_DEFAULT,
    val autoWakeDb: Boolean = Settings.AUTO_WAKE_DB_DEFAULT,
    val floatingCallButton: Boolean = Settings.FLOATING_CALL_BUTTON_DEFAULT,
    /** 1.0.84 — 앱 모양 플로팅 버튼 (계정 동기화) */
    val floatingButtonEnabled: Boolean = Settings.FLOATING_BUTTON_ENABLED_DEFAULT,
    /** 1.0.85 — 시선 마우스 (비표시 전면 카메라 눈동자 시선 + 눈 2번 깜박임 클릭) */
    val gazeCursorEnabled: Boolean = Settings.GAZE_CURSOR_ENABLED_DEFAULT,
    /** 1.0.85 — 5점 시선 보정 JSON (빈 문자열이면 기본 감도) */
    val gazeCalibration: String = "",
    /** 1.0.85 — 고개 미세 보정 비율 (1.0.87 기본 0.20 = 눈동자 80% + 고개 20%, 최대 0.50) */
    val gazeHeadMix: Float = Settings.GAZE_HEAD_MIX_DEFAULT,
    /** 1.0.87 — 시선 클릭 방식: dwell(응시 클릭 · 기본) / mouth(입 벌리기) / blink(눈 2번 깜박임) */
    val gazeClickMode: String = Settings.GAZE_CLICK_MODE_DEFAULT,
    /** 1.0.88 — 공중 손 제스처 (에어 마우스 · 시선 마우스와 별개 토글) */
    val handAirGestureEnabled: Boolean = Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT,
    /** 1.0.90 — 공중 손 제스처 상대 이동 감도 (0.5x~3.0x · 기본 1.5x) */
    val handSensitivity: Float = Settings.HAND_SENSITIVITY_DEFAULT,
    /** 1.0.90 — 나만의 손동작 매핑 JSON (트리거 6종 → 액션 8종) */
    val handGestureMapJson: String = com.nexus.agent.hand.HandGestureMap.DEFAULT_JSON,
    /** 1.0.92 — 사용자 맞춤형 손 모양(커스텀 포즈) 목록 JSON (CustomHandPose 배열) */
    val handCustomPosesJson: String = "[]",
    /** 1.0.94 — 공중 터치패드 스크롤 감도 (0.3×~3.0× · 기본 1.0×) */
    val handScrollSensitivity: Float = Settings.HAND_SCROLL_SENSITIVITY_DEFAULT,
    /** 1.0.94 — 자연스러운 스크롤(터치패드 표준) 토글 */
    val handScrollNatural: Boolean = Settings.HAND_SCROLL_NATURAL_DEFAULT,
    /** 1.0.88 — 채팅 2단 응답(초고속 AI 첫 반응 1줄) 토글 */
    val chatQuickAckEnabled: Boolean = Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT,
    /** 1.0.97 — 카톡식 답장 알림 토글 (기본 켜짐) */
    val replyNotifications: Boolean = Settings.REPLY_NOTIFICATIONS_DEFAULT,
    val wakeWordEnabled: Boolean = Settings.WAKE_WORD_ENABLED_DEFAULT,
    val wakeWord: String = Settings.WAKE_WORD_DEFAULT,
    /** 1.0.81 — 음성인식 맥락 자동 교정 토글 */
    val voiceContextCorrection: Boolean = Settings.VOICE_CONTEXT_CORRECTION_DEFAULT,
    /** 1.0.81 — 호출어 감도 자동 보정 토글 */
    val voiceAutoCalibrate: Boolean = Settings.VOICE_AUTO_CALIBRATE_DEFAULT,
    /** 1.0.81 — 호출어 감도 자동 보정 오프셋 (dB) */
    val wakeCalibrationOffsetDb: Float = Settings.WAKE_CALIBRATION_OFFSET_DEFAULT,
    val voiceOnlyFilterEnabled: Boolean = Settings.VOICE_ONLY_FILTER_DEFAULT,
    val freeTeamRolesJson: String = "",
    /** 1.0.128 — Glide 커서: 재질(glass 기본) · 느낌(smooth 기본) · 크기(1.0 · 0.5~3.0) · 지연 없음 · 클레이 색 */
    val cursorMaterial: String = Settings.CURSOR_MATERIAL_DEFAULT,
    val cursorFeel: String = Settings.CURSOR_FEEL_DEFAULT,
    val cursorScale: Float = Settings.CURSOR_SCALE_DEFAULT,
    val cursorNoDelay: Boolean = Settings.CURSOR_NO_DELAY_DEFAULT,
    val cursorClayColor: String = Settings.CURSOR_CLAY_COLOR_DEFAULT,
) {
    /** 클라우드 문서에 넣을 설정 JSON 문자열 (키는 따로 map 으로 저장) */
    fun settingsJson(): String {
        val cat = JSONObject()
        catalogs.forEach { (id, json) -> cat.put(id, json) }
        return JSONObject()
            .put("agentName", agentName)
            .put("routingMode", routingMode)
            .put("singleModelKey", singleModelKey)
            .put("chain", chainJson)
            .put("customProviders", customProvidersJson)
            .put("maxSteps", maxSteps)
            .put("sendScreenshot", sendScreenshot)
            .put("settleMs", settleMs)
            .put("showOverlay", showOverlay)
            .put("returnToAppWhenDone", returnToAppWhenDone)
            .put("voiceFeedback", voiceFeedback)
            .put("continuousVoice", continuousVoice)
            .put("ttsEngine", ttsEngine)
            .put("elevenVoiceId", elevenVoiceId)
            .put("elevenModelId", elevenModelId)
            .put("speechRate", speechRate.toDouble())
            .put("fontScale", fontScale.toDouble())
            .put("fishVoiceId", fishVoiceId)
            .put("fishModel", fishModel)
            .put("videoEngine", videoEngine)
            .put("imageRatio", imageRatio)
            .put("smartRouting", smartRouting)
            .put("proactiveChat", proactiveChat)
            .put("ignoreToolLoopGuard", ignoreToolLoopGuard)
            .put("keepScreenOnDuringTask", keepScreenOnDuringTask)
            .put("dimScreenDuringTask", dimScreenDuringTask)
            .put("uiControlBalance", uiControlBalance.toDouble())
            .put("personalityPreset", personalityPreset)
            .put("personalityCustom", personalityCustom)
            .put("themeMode", themeMode)
            .put("catalogs", cat)
            .put("remoteBrowserUrl", remoteBrowserUrl)
            .put("notificationWatch", notificationWatch)
            .put("typecastVoiceId", typecastVoiceId)
            .put("typecastVoiceName", typecastVoiceName)
            .put("typecastModel", typecastModel)
            .put("typecastEmotion", typecastEmotion)
            .put("codingMode", codingMode)
            .put("deepThink", deepThink)
            .put("writingMode", writingMode)
            .put("searchMode", searchMode)
            .put("imageMode", imageMode)
            .put("learningMode", learningMode)
            .put("videoMode", videoMode)
            .put("videoAspect", videoAspect)
            .put("videoSeconds", videoSeconds)
            .put("promptAssistEnabled", promptAssistEnabled)
            .put("imageModel", imageModel)
            .put("imageEngine", imageEngine)
            .put("systemTtsVoice", systemTtsVoice)
            .put("biometricLock", biometricLock)
            .put("customFaceLockEnabled", customFaceLockEnabled)
            .put("faceSensitivity", faceSensitivity)
            .put("offlineNeuralTts", offlineNeuralTts)
            .put("offlineSpeakerId", offlineSpeakerId)
            .put("alwaysOnVoice", alwaysOnVoice)
            .put("wakeDbThreshold", wakeDbThreshold)
            .put("autoWakeDb", autoWakeDb)
            .put("floatingCallButton", floatingCallButton)
            .put("floatingButtonEnabled", floatingButtonEnabled)
            .put("gazeCursorEnabled", gazeCursorEnabled)
            .put("gazeCalibration", gazeCalibration)
            .put("gazeHeadMix", gazeHeadMix.toDouble())
            .put("gazeClickMode", gazeClickMode)
            .put("handAirGestureEnabled", handAirGestureEnabled)
            .put("handSensitivity", handSensitivity.toDouble())
            .put("handGestureMapJson", handGestureMapJson)
            .put("handCustomPosesJson", handCustomPosesJson)
            .put("handScrollSensitivity", handScrollSensitivity.toDouble())
            .put("handScrollNatural", handScrollNatural)
            .put("chatQuickAckEnabled", chatQuickAckEnabled)
            .put("replyNotifications", replyNotifications)
            .put("wakeWordEnabled", wakeWordEnabled)
            .put("wakeWord", wakeWord)
            .put("voiceContextCorrection", voiceContextCorrection)
            .put("voiceAutoCalibrate", voiceAutoCalibrate)
            .put("wakeCalibrationOffsetDb", wakeCalibrationOffsetDb.toDouble())
            .put("voiceOnlyFilterEnabled", voiceOnlyFilterEnabled)
            .put("freeTeamRolesJson", freeTeamRolesJson)
            .put("cursorMaterial", cursorMaterial)
            .put("cursorFeel", cursorFeel)
            .put("cursorScale", cursorScale.toDouble())
            .put("cursorNoDelay", cursorNoDelay)
            .put("cursorClayColor", cursorClayColor)
            .toString()
    }

    /** 값 범위를 안전하게 다듬는다 (다른 기기에서 올라온 값이 범위를 벗어나지 않게) */
    fun sanitized(): SettingsSnapshot = copy(
        agentName = Settings.cleanAgentName(agentName),
        maxSteps = Settings.clampMaxSteps(maxSteps),
        settleMs = Settings.clampSettleMs(settleMs),
        speechRate = speechRate.coerceIn(0.5f, 2.0f),
        fontScale = Settings.clampFontScale(fontScale),
        themeMode = Settings.cleanThemeMode(themeMode),
        fishVoiceId = fishVoiceId.trim(),
        fishModel = com.nexus.agent.voice.FishTuning.effectiveModel(fishModel),
        videoEngine = com.nexus.agent.agent.VideoRouting.validEngine(videoEngine),
        imageRatio = Settings.cleanImageRatio(imageRatio),
        chainJson = if (isJsonArray(chainJson)) chainJson else "[]",
        customProvidersJson = if (isJsonArray(customProvidersJson)) customProvidersJson else "[]",
        uiControlBalance = Settings.clampUiControlBalance(uiControlBalance),
        remoteBrowserUrl = Settings.cleanRemoteBrowserUrl(remoteBrowserUrl),
        typecastVoiceId = typecastVoiceId.trim().take(80),
        typecastVoiceName = typecastVoiceName.trim().take(60),
        typecastModel = com.nexus.agent.voice.TypecastTuning.effectiveModel(typecastModel),
        typecastEmotion = com.nexus.agent.voice.TypecastTuning.effectiveEmotion(typecastEmotion),
        searchMode = Settings.cleanSearchMode(searchMode),
        videoAspect = Settings.cleanVideoAspect(videoAspect),
        videoSeconds = Settings.clampVideoSeconds(videoSeconds),
        imageModel = com.nexus.agent.ai.NanoBananaApi.validModel(imageModel),
        imageEngine = com.nexus.agent.ai.ImageRouting.validEngine(imageEngine),
        systemTtsVoice = Settings.cleanSystemTtsVoice(systemTtsVoice),
        faceSensitivity = com.nexus.agent.face.FaceSensitivity.validId(faceSensitivity),
        offlineSpeakerId = Settings.clampOfflineSpeaker(offlineSpeakerId),
        wakeDbThreshold = Settings.clampWakeDb(wakeDbThreshold),
        wakeWord = Settings.cleanWakeWord(wakeWord),
        wakeCalibrationOffsetDb = Settings.clampWakeCalibrationOffset(wakeCalibrationOffsetDb),
        gazeCalibration = Settings.cleanGazeCalibration(gazeCalibration),
        gazeHeadMix = Settings.clampGazeHeadMix(gazeHeadMix),
        gazeClickMode = Settings.cleanGazeClickMode(gazeClickMode),
        handSensitivity = Settings.clampHandSensitivity(handSensitivity),
        handGestureMapJson = Settings.cleanHandGestureMap(handGestureMapJson),
        handCustomPosesJson = Settings.cleanHandCustomPoses(handCustomPosesJson),
        handScrollSensitivity = Settings.clampHandScrollSensitivity(handScrollSensitivity),
        cursorMaterial = Settings.cleanCursorMaterial(cursorMaterial),
        cursorFeel = Settings.cleanCursorFeel(cursorFeel),
        cursorScale = Settings.clampCursorScale(cursorScale),
        cursorClayColor = Settings.cleanCursorClayColor(cursorClayColor),
    )

    companion object {
        fun isJsonArray(raw: String): Boolean = runCatching { JSONArray(raw); true }.getOrDefault(false)

        fun fromSettingsJson(raw: String?, keys: Map<String, String> = emptyMap()): SettingsSnapshot? {
            if (raw.isNullOrBlank()) return null
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val cats = mutableMapOf<String, String>()
            o.optJSONObject("catalogs")?.let { c ->
                c.keys().forEach { k -> c.optString(k).takeIf { it.isNotBlank() }?.let { cats[k] = it } }
            }
            return SettingsSnapshot(
                agentName = Settings.cleanAgentName(o.optString("agentName", Settings.AGENT_NAME_DEFAULT)),
                routingMode = o.optString("routingMode", "auto"),
                singleModelKey = o.optString("singleModelKey", ""),
                chainJson = o.optString("chain", "[]"),
                customProvidersJson = o.optString("customProviders", "[]"),
                maxSteps = o.optInt("maxSteps", Settings.MAX_STEPS_DEFAULT),
                sendScreenshot = o.optBoolean("sendScreenshot", true),
                settleMs = o.optInt("settleMs", Settings.SETTLE_MS_DEFAULT),
                showOverlay = o.optBoolean("showOverlay", true),
                returnToAppWhenDone = o.optBoolean("returnToAppWhenDone", false),
                voiceFeedback = o.optString("voiceFeedback", "final"),
                continuousVoice = o.optBoolean("continuousVoice", false),
                ttsEngine = o.optString("ttsEngine", "system"),
                elevenVoiceId = o.optString("elevenVoiceId", ""),
                elevenModelId = com.nexus.agent.voice.VoiceTuning.effectiveModel(o.optString("elevenModelId", "")),
                speechRate = o.optDouble("speechRate", 1.05).toFloat(),
                fontScale = o.optDouble("fontScale", 1.0).toFloat(),
                fishVoiceId = o.optString("fishVoiceId", ""),
                fishModel = com.nexus.agent.voice.FishTuning.effectiveModel(o.optString("fishModel", "")),
                videoEngine = com.nexus.agent.agent.VideoRouting.validEngine(o.optString("videoEngine", com.nexus.agent.agent.VideoRouting.AUTO)),
                imageRatio = Settings.cleanImageRatio(o.optString("imageRatio", Settings.IMAGE_RATIO_DEFAULT)),
                smartRouting = o.optBoolean("smartRouting", Settings.SMART_ROUTING_DEFAULT),
                proactiveChat = o.optBoolean("proactiveChat", Settings.PROACTIVE_CHAT_DEFAULT),
                ignoreToolLoopGuard = o.optBoolean("ignoreToolLoopGuard", Settings.IGNORE_TOOL_LOOP_GUARD_DEFAULT),
                keepScreenOnDuringTask = o.optBoolean("keepScreenOnDuringTask", Settings.KEEP_SCREEN_ON_DURING_TASK_DEFAULT),
                dimScreenDuringTask = o.optBoolean("dimScreenDuringTask", Settings.DIM_SCREEN_DURING_TASK_DEFAULT),
                uiControlBalance = Settings.clampUiControlBalance(o.optDouble("uiControlBalance", Settings.UI_CONTROL_BALANCE_DEFAULT.toDouble()).toFloat()),
                personalityPreset = o.optString("personalityPreset", Settings.PERSONALITY_DEFAULT),
                personalityCustom = o.optString("personalityCustom", ""),
                themeMode = Settings.cleanThemeMode(o.optString("themeMode", Settings.THEME_DARK)),
                catalogs = cats,
                keys = keys,
                // 1.0.65 — 나머지 설정 (예전 스냅샷에 없으면 기본값)
                remoteBrowserUrl = o.optString("remoteBrowserUrl", ""),
                notificationWatch = o.optBoolean("notificationWatch", Settings.NOTIFICATION_WATCH_DEFAULT),
                typecastVoiceId = o.optString("typecastVoiceId", ""),
                typecastVoiceName = o.optString("typecastVoiceName", ""),
                typecastModel = com.nexus.agent.voice.TypecastTuning.effectiveModel(o.optString("typecastModel", com.nexus.agent.voice.TypecastTuning.DEFAULT_MODEL)),
                typecastEmotion = com.nexus.agent.voice.TypecastTuning.effectiveEmotion(o.optString("typecastEmotion", com.nexus.agent.voice.TypecastTuning.DEFAULT_EMOTION)),
                codingMode = o.optBoolean("codingMode", false),
                deepThink = o.optBoolean("deepThink", false),
                writingMode = o.optBoolean("writingMode", false),
                searchMode = Settings.cleanSearchMode(o.optString("searchMode", Settings.SEARCH_OFF)),
                imageMode = o.optBoolean("imageMode", false),
                learningMode = o.optBoolean("learningMode", false),
                videoMode = o.optBoolean("videoMode", false),
                videoAspect = Settings.cleanVideoAspect(o.optString("videoAspect", Settings.VIDEO_ASPECT_DEFAULT)),
                videoSeconds = Settings.clampVideoSeconds(o.optInt("videoSeconds", Settings.VIDEO_SECONDS_DEFAULT)),
                promptAssistEnabled = o.optBoolean("promptAssistEnabled", Settings.PROMPT_ASSIST_DEFAULT),
                imageModel = com.nexus.agent.ai.NanoBananaApi.validModel(o.optString("imageModel", com.nexus.agent.ai.NanoBananaApi.DEFAULT_MODEL)),
                imageEngine = com.nexus.agent.ai.ImageRouting.validEngine(o.optString("imageEngine", com.nexus.agent.ai.ImageRouting.AUTO)),
                systemTtsVoice = Settings.cleanSystemTtsVoice(o.optString("systemTtsVoice", Settings.SYSTEM_TTS_VOICE_AUTO)),
                biometricLock = o.optBoolean("biometricLock", false),
                customFaceLockEnabled = o.optBoolean("customFaceLockEnabled", false),
                faceSensitivity = com.nexus.agent.face.FaceSensitivity.validId(o.optString("faceSensitivity", "normal")),
                offlineNeuralTts = o.optBoolean("offlineNeuralTts", false),
                offlineSpeakerId = Settings.clampOfflineSpeaker(o.optInt("offlineSpeakerId", Settings.OFFLINE_SPEAKER_DEFAULT)),
                alwaysOnVoice = o.optBoolean("alwaysOnVoice", false),
                wakeDbThreshold = Settings.clampWakeDb(o.optInt("wakeDbThreshold", Settings.WAKE_DB_DEFAULT)),
                autoWakeDb = o.optBoolean("autoWakeDb", Settings.AUTO_WAKE_DB_DEFAULT),
                floatingCallButton = o.optBoolean("floatingCallButton", Settings.FLOATING_CALL_BUTTON_DEFAULT),
                floatingButtonEnabled = o.optBoolean("floatingButtonEnabled", Settings.FLOATING_BUTTON_ENABLED_DEFAULT),
                gazeCursorEnabled = o.optBoolean("gazeCursorEnabled", Settings.GAZE_CURSOR_ENABLED_DEFAULT),
                gazeCalibration = Settings.cleanGazeCalibration(o.optString("gazeCalibration", "")),
                gazeHeadMix = Settings.clampGazeHeadMix(o.optDouble("gazeHeadMix", Settings.GAZE_HEAD_MIX_DEFAULT.toDouble()).toFloat()),
                gazeClickMode = Settings.cleanGazeClickMode(o.optString("gazeClickMode", Settings.GAZE_CLICK_MODE_DEFAULT)),
                handAirGestureEnabled = o.optBoolean("handAirGestureEnabled", Settings.HAND_AIR_GESTURE_ENABLED_DEFAULT),
                handSensitivity = Settings.clampHandSensitivity(o.optDouble("handSensitivity", Settings.HAND_SENSITIVITY_DEFAULT.toDouble()).toFloat()),
                handGestureMapJson = Settings.cleanHandGestureMap(o.optString("handGestureMapJson", com.nexus.agent.hand.HandGestureMap.DEFAULT_JSON)),
                handCustomPosesJson = Settings.cleanHandCustomPoses(o.optString("handCustomPosesJson", "[]")),
                handScrollSensitivity = Settings.clampHandScrollSensitivity(o.optDouble("handScrollSensitivity", Settings.HAND_SCROLL_SENSITIVITY_DEFAULT.toDouble()).toFloat()),
                handScrollNatural = o.optBoolean("handScrollNatural", Settings.HAND_SCROLL_NATURAL_DEFAULT),
                chatQuickAckEnabled = o.optBoolean("chatQuickAckEnabled", Settings.CHAT_QUICK_ACK_ENABLED_DEFAULT),
                replyNotifications = o.optBoolean("replyNotifications", Settings.REPLY_NOTIFICATIONS_DEFAULT),
                wakeWordEnabled = o.optBoolean("wakeWordEnabled", Settings.WAKE_WORD_ENABLED_DEFAULT),
                wakeWord = Settings.cleanWakeWord(o.optString("wakeWord", Settings.WAKE_WORD_DEFAULT)),
                voiceContextCorrection = o.optBoolean("voiceContextCorrection", Settings.VOICE_CONTEXT_CORRECTION_DEFAULT),
                voiceAutoCalibrate = o.optBoolean("voiceAutoCalibrate", Settings.VOICE_AUTO_CALIBRATE_DEFAULT),
                wakeCalibrationOffsetDb = Settings.clampWakeCalibrationOffset(o.optDouble("wakeCalibrationOffsetDb", Settings.WAKE_CALIBRATION_OFFSET_DEFAULT.toDouble()).toFloat()),
                voiceOnlyFilterEnabled = o.optBoolean("voiceOnlyFilterEnabled", Settings.VOICE_ONLY_FILTER_DEFAULT),
                freeTeamRolesJson = o.optString("freeTeamRolesJson", ""),
                cursorMaterial = Settings.cleanCursorMaterial(o.optString("cursorMaterial", Settings.CURSOR_MATERIAL_DEFAULT)),
                cursorFeel = Settings.cleanCursorFeel(o.optString("cursorFeel", Settings.CURSOR_FEEL_DEFAULT)),
                cursorScale = Settings.clampCursorScale(o.optDouble("cursorScale", Settings.CURSOR_SCALE_DEFAULT.toDouble()).toFloat()),
                cursorNoDelay = o.optBoolean("cursorNoDelay", Settings.CURSOR_NO_DELAY_DEFAULT),
                cursorClayColor = Settings.cleanCursorClayColor(o.optString("cursorClayColor", Settings.CURSOR_CLAY_COLOR_DEFAULT)),
            ).sanitized()
        }
    }
}

object SettingsSync {
    /** 1.0.86 — 계정 동기화에 실리는 키: SecureStore 의 key_* 전부 + GitHub 토큰(github_token). 기기 잠금해제 PIN 은 제외 */
    fun syncedKeyName(name: String): Boolean = SecureStore.syncedKeyName(name)

    /**
     * 로컬과 클라우드 스냅샷을 합친다.
     * - 설정 값: updatedAt 이 더 최신인 쪽이 이긴다 (같으면 클라우드).
     * - 키: 이름별로 더 최신 쪽 값이 이기고, 한쪽에만 있는 키는 유지한다. ""(삭제 표시)도 값처럼 최신 쪽이 이긴다.
     */
    fun merge(local: SettingsSnapshot, localUpdatedAt: Long, cloud: SettingsSnapshot?, cloudUpdatedAt: Long): SettingsSnapshot {
        if (cloud == null) return local
        val cloudNewer = cloudUpdatedAt >= localUpdatedAt
        val newer = if (cloudNewer) cloud else local
        val older = if (cloudNewer) local else cloud
        // 1.0.77 — API 키 안전 병합: newer 의 유효한 값은 항상 이기고, 빈 값("")은 명시적 삭제 표시로 본다.
        //          단, 클라우드에 유효한 키가 하나도 없는데(빈 클라우드) 로컬에 유효한 키가 있고 localUpdatedAt > 0 이면
        //          그 빈 값들은 삭제가 아니라 빈 스냅샷이므로 로컬의 유효한 키를 그대로 보존한다.
        val keys = mergeKeys(local.keys, cloud.keys, cloudNewer, localUpdatedAt)
        val catalogs = older.catalogs.toMutableMap()
        newer.catalogs.forEach { (k, v) -> catalogs[k] = v }
        return newer.copy(keys = keys, catalogs = catalogs).sanitized()
    }

    /**
     * 1.0.77 — API 키 병합 순수 로직.
     *  - newer(최신 스냅샷)의 유효한 값(공백 아님)은 항상 이긴다.
     *  - newer 의 빈 값("")은 명시적 삭제 표시이므로 원칙적으로 이긴다 — 단, 아래 경우에만 로컬 유효 키를 보존한다:
     *    `cloudNewer` 이고 클라우드 키가 전부 비어 있으며(빈 클라우드) 로컬에 유효한 키가 하나 이상 있고 `localUpdatedAt > 0`.
     *    (예전 빈 클라우드 스냅샷이 방금 저장한 로컬 API 키를 덮어쓰는 사고 방지)
     */
    fun mergeKeys(
        local: Map<String, String>,
        cloud: Map<String, String>,
        cloudNewer: Boolean,
        localUpdatedAt: Long,
    ): Map<String, String> {
        val older = if (cloudNewer) local else cloud
        val newer = if (cloudNewer) cloud else local
        val out = older.toMutableMap()
        val cloudHasValidKey = cloud.values.any { it.isNotBlank() }
        val localHasValidKey = local.values.any { it.isNotBlank() }
        val protectLocalKeys = cloudNewer && !cloudHasValidKey && localHasValidKey && localUpdatedAt > 0L
        newer.forEach { (k, v) ->
            if (v.isNotBlank()) {
                out[k] = v
            } else if (protectLocalKeys && !local[k].isNullOrBlank()) {
                out[k] = local[k]!!
            } else {
                out[k] = v
            }
        }
        return out
    }

    /** 클라우드 문서의 필드(settings 문자열 + keys map)를 스냅샷으로 되돌린다. */
    fun parseCloud(settingsJson: String?, keys: Map<String, String>): SettingsSnapshot? =
        SettingsSnapshot.fromSettingsJson(settingsJson, keys)
}

// ─────────────────────────── 2. 메일 인증 코드 ───────────────────────────

object AuthCodeUtil {
    const val CODE_LENGTH = 6
    const val TTL_MS = 10 * 60_000L

    enum class Verify { OK, WRONG, EXPIRED, INVALID }

    /** 6자리 무작위 숫자 코드 (100000..999999) */
    fun generateCode(random: Random): String = (100000 + random.nextInt(900000)).toString()

    /** 사용자가 입력한 값을 6자리 숫자만 남기도록 다듬는다 */
    fun normalize(input: String): String = input.filter { it.isDigit() }.take(CODE_LENGTH)

    /** 코드 원문은 저장하지 않고 기기 ID를 섞은 SHA-256 해시만 남긴다 */
    fun hashCode(code: String, deviceId: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("nexus-auth:$code:$deviceId".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun verify(input: String, deviceId: String, storedHash: String?, expiresAt: Long, now: Long): Verify {
        val code = normalize(input)
        if (code.length != CODE_LENGTH || storedHash.isNullOrBlank()) return Verify.INVALID
        if (expiresAt <= 0L || now > expiresAt) return Verify.EXPIRED
        val expected = hashCode(code, deviceId)
        val same = MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), storedHash.lowercase().toByteArray(Charsets.UTF_8))
        return if (same) Verify.OK else Verify.WRONG
    }

    /** Gmail API messages.send 에 넣을 RFC 822 메일을 base64url 문자열로 만든다. */
    fun buildGmailRaw(to: String, code: String, deviceName: String, expiresMinutes: Int = 10): String {
        val subject = "[NOX] 원격 제어 인증 코드 $code"
        val body = listOf(
            "NOX 원격 제어 인증 코드",
            "",
            "인증 코드: $code",
            "",
            "기기: $deviceName",
            "이 코드는 ${expiresMinutes}분 동안 한 번만 쓸 수 있습니다.",
            "본인이 요청하지 않았다면 이 메일을 무시하세요.",
        ).joinToString("\n")
        val subjectEnc = Base64.getEncoder().encodeToString(subject.toByteArray(Charsets.UTF_8))
        val bodyB64 = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(body.toByteArray(Charsets.UTF_8))
        val mime = "To: $to\r\n" +
            "Subject: =?UTF-8?B?$subjectEnc?=\r\n" +
            "MIME-Version: 1.0\r\n" +
            "Content-Type: text/plain; charset=UTF-8\r\n" +
            "Content-Transfer-Encoding: BASE64\r\n\r\n" +
            bodyB64
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mime.toByteArray(Charsets.UTF_8))
    }

    /** 테스트·디버그용: buildGmailRaw 결과를 원래 RFC 822 문자열로 되돌린다 */
    fun decodeGmailRaw(raw: String): String =
        String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)

    /** RFC 822 본문(BASE64)을 풀어 사람이 읽는 글로 돌려준다 */
    fun decodeGmailBody(mime: String): String {
        val body = mime.substringAfter("\r\n\r\n", "")
        return String(Base64.getMimeDecoder().decode(body), Charsets.UTF_8)
    }
}

// ─────────────────────────── 3. 원격 제어 라우팅 ───────────────────────────

/** 같은 계정으로 등록된 기기 하나 (Firestore nexus_devices 문서) */
data class DeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android",
    val online: Boolean = false,
    val remoteTrusted: Boolean = false,
    val lastSeen: Long = 0L,
    val model: String = "",
    val uid: String = "",
    val isMe: Boolean = false,
)

/** 원격 명령 하나의 진행 상태 (보내는 쪽 화면·받는 쪽 표시용) */
data class RemoteCommandInfo(
    val id: String = "",
    val targetName: String = "",
    val prompt: String = "",
    val status: String = "pending",
    val progress: String = "",
    val resultText: String = "",
)

sealed class RemoteRoute {
    /** 다른 기기를 지목하지 않았음 — 이 기기에서 평소처럼 실행 */
    object Local : RemoteRoute()

    /** 다른 기기로 원격 명령을 보낸다 */
    data class Send(val target: DeviceInfo, val prompt: String) : RemoteRoute()

    /** 보낼 수 없음 — 이유를 사용자에게 그대로 알려 준다 */
    data class Blocked(val reason: String, val target: DeviceInfo? = null) : RemoteRoute()
}

object RemoteRouter {
    /** 이 시간 안에 heartbeat 가 있으면 온라인으로 본다 */
    const val ONLINE_WINDOW_MS = 2 * 60_000L

    val phoneWords = listOf("휴대폰", "핸드폰", "스마트폰", "폰", "phone")
    val tabletWords = listOf("태블릿", "tablet")

    fun isOnline(d: DeviceInfo, now: Long): Boolean = d.online && d.lastSeen > 0L && now - d.lastSeen <= ONLINE_WINDOW_MS

    fun looksLikePhone(d: DeviceInfo): Boolean {
        val t = (d.deviceName + " " + d.model).lowercase()
        return phoneWords.any { t.contains(it) } ||
            Regex("(^|\\s)sm-[sgafnm]\\d").containsMatchIn(t) || t.contains("pixel")
    }

    fun looksLikeTablet(d: DeviceInfo): Boolean {
        val t = (d.deviceName + " " + d.model).lowercase()
        return tabletWords.any { t.contains(it) } ||
            Regex("(^|\\s)sm-[xte]\\d").containsMatchIn(t)
    }

    /** 이 기기를 부르는 말들: 사용자가 붙인 이름, 모델명, 그리고 종류가 하나뿐이면 '휴대폰'/'태블릿' */
    fun aliasesFor(d: DeviceInfo, all: List<DeviceInfo>): List<String> {
        val out = mutableListOf<String>()
        d.deviceName.trim().takeIf { it.length >= 2 }?.let { out += it }
        d.model.trim().takeIf { it.length >= 2 }?.let { out += it }
        if (looksLikePhone(d) && all.count { looksLikePhone(it) } == 1) out += phoneWords
        if (looksLikeTablet(d) && all.count { looksLikeTablet(it) } == 1) out += tabletWords
        return out.distinctBy { it.lowercase() }
    }

    data class Mention(val device: DeviceInfo, val start: Int, val end: Int, val alias: String)

    private fun mentionRegex(alias: String): Regex =
        Regex("(^|[\\s,.!?])(" + Regex.escape(alias) + ")\\s*(에서|에선|으로|로)(?=\\s|$|[,.!?])", RegexOption.IGNORE_CASE)

    /**
     * 1.0.80 — 조사 없이 문장이 기기 이름으로 시작하는 지목 ("휴대폰 잠금해제 해줘", "핸드폰 열어줘", "태블릿 잠금 화면 열어 줘").
     *  - "아니 핸드폰 잠금해제하라고 했잖아…" 처럼 앞에 짧은 추임새(아니·야·저기·잠깐·그거)가 붙은 경우도 포함한다.
     */
    private val leadIns = "(?:아니(?:야)?|야|아|저기|잠깐|그게|그거|이봐|음)"

    private fun mentionStartRegex(alias: String): Regex =
        Regex("^\\s*(?:" + leadIns + "[\\s,!.?…]*)*(" + Regex.escape(alias) + ")(?=\\s|$|[,.!?])", RegexOption.IGNORE_CASE)

    /** 문장에서 기기 이름 + 조사(에서/으로) 또는 문장 첫머리의 기기 이름을 찾는다 */
    fun findMention(prompt: String, devices: List<DeviceInfo>): Mention? {
        var best: Mention? = null
        for (d in devices) {
            for (alias in aliasesFor(d, devices)) {
                val m = mentionRegex(alias).find(prompt)
                val sm = if (m == null) mentionStartRegex(alias).find(prompt) else null
                if (m == null && sm == null) continue
                val start: Int
                val end: Int
                if (m != null) {
                    start = m.groups[2]?.range?.first ?: m.range.first
                    end = m.range.last + 1
                } else {
                    start = sm!!.groups[1]!!.range.first
                    end = sm.groups[1]!!.range.last + 1
                }
                val cand = Mention(d, start, end, alias)
                if (best == null || cand.alias.length > best.alias.length ||
                    (cand.alias.length == best.alias.length && cand.start < best.start)) {
                    best = cand
                }
            }
        }
        return best
    }

    /**
     * 1.0.80 — 기기·원격 제어 문맥 (기기 종류 + 조작 단어) 인지.
     *  "휴대폰 잠금해제 해줘" · "태블릿 잠금 열어줘" · "기기 잠금해제" 같은 요청을 웹 검색으로 보내지 않게 한다.
     */
    fun isDeviceControlRequest(prompt: String): Boolean {
        val t = prompt.lowercase().trim()
        if (t.isEmpty()) return false
        if (LockUnlockCommandCompat.isUnlock(t)) return true
        val kind = phoneWords.any { t.contains(it) } || tabletWords.any { t.contains(it) } || t.contains("기기")
        if (!kind) return false
        val control = listOf(
            "잠금", "해제", "열어", "열지", "켜", "꺼", "틀어", "실행", "찾아", "보내", "스크린샷", "캡처", "알림",
            "볼륨", "밝기", "와이파이", "블루투스", "위치", "벨", "진동", "재생", "설정", "잠가", "잠궈",
        )
        return control.any { t.contains(it) }
    }

    /** CloudLogic 은 data 패키지라 agent.LockUnlockCommand 를 직접 참조하지 않고 같은 규칙만 쓴다 */
    private object LockUnlockCommandCompat {
        fun isUnlock(text: String): Boolean {
            val t = text.lowercase().trim()
            if (t.isEmpty()) return false
            if (t.contains("잠금해제") || t.contains("잠금 해제") || t.contains("잠금풀") || t.contains("잠금 풀") || t.contains("unlock")) return true
            if (t.contains("화면 열어") || t.contains("화면열어") || t.contains("화면 열기") || t.contains("화면열기")) {
                val other = listOf("설정", "유튜브", "크롬", "카메라", "갤러리", "계정", "앱", "페이지", "사이트", "동기화")
                return other.none { t.contains(it) }
            }
            return false
        }
    }

    /** 1.0.80 — 잠금해제 요청을 원격 대상 기기로 보낼 수 없을 때(미연결·미인증) 보여 줄 안내 */
    const val REMOTE_LOCK_GUIDE =
        "원격 제어할 휴대폰이 아직 같은 계정으로 로그인/인증되지 않았어요. 설정 → 계정·동기화에서 두 기기를 연결하고 잠금해제 PIN을 저장해 주세요."

    /** 지목한 기기 부분을 뺀 실제 명령 ("휴대폰에서 유튜브 틀어줘" → "유튜브 틀어줘") */
    fun cleanPrompt(prompt: String, m: Mention): String {
        val removed = prompt.substring(0, m.start) + " " + prompt.substring(m.end)
        val cleaned = removed.replace(Regex("\\s+"), " ").trim().trimStart(',', '.', '!', '?').trim()
        return cleaned.ifBlank { prompt.trim() }
    }

    /** 등록된 기기 중에는 없지만 '휴대폰에서'/'태블릿에서' 또는 문장 첫머리 기기명처럼 기기 종류를 지목했는지 */
    fun unregisteredKindMention(prompt: String, devices: List<DeviceInfo>): String? {
        val kinds = listOf("휴대폰" to phoneWords, "태블릿" to tabletWords)
        for ((label, words) in kinds) {
            val any = words.any { w ->
                Regex("(^|[\\s,.!?])" + Regex.escape(w) + "\\s*(에서|에선|으로|로)(?=\\s|$|[,.!?])", RegexOption.IGNORE_CASE).containsMatchIn(prompt) ||
                    Regex("^\\s*(?:" + leadIns + "[\\s,!.?…]*)*" + Regex.escape(w) + "(?=\\s|$|[,.!?])", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
            }
            if (!any) continue
            val hasDevice = devices.any { if (label == "휴대폰") looksLikePhone(it) else looksLikeTablet(it) }
            if (!hasDevice) return label
        }
        return null
    }

    /**
     * 자연어 명령을 원격 제어 경로로 보낼지 결정한다.
     * @param devices nexus_devices 전체 (이 기기 포함)
     * @param myTrusted 이 기기에서 메일 인증을 마쳤는지
     */
    fun resolve(prompt: String, devices: List<DeviceInfo>, myDeviceId: String, myTrusted: Boolean, now: Long): RemoteRoute {
        val text = prompt.trim()
        if (text.isEmpty()) return RemoteRoute.Local
        val list = devices.map { it.copy(isMe = it.deviceId == myDeviceId) }
        val mention = findMention(text, list)
        // 1.0.80 — 잠금해제·원격 기기 조작 요청은 "원격 연결 안내" 문구로 통일 (웹 검색 금지)
        val unlockAsk = LockUnlockCommandCompat.isUnlock(text)
        if (mention != null) {
            val d = mention.device
            if (d.deviceId == myDeviceId) return RemoteRoute.Local
            if (!myTrusted) {
                return RemoteRoute.Blocked(
                    if (unlockAsk) REMOTE_LOCK_GUIDE
                    else "이 기기에서 아직 원격 제어 인증을 안 했어. 설정 → 구글 계정·동기화·원격 제어에서 메일로 받은 6자리 코드를 확인해줘.",
                    d,
                )
            }
            if (!isOnline(d, now)) {
                return RemoteRoute.Blocked(
                    if (unlockAsk) REMOTE_LOCK_GUIDE
                    else "${d.deviceName}이(가) 지금 오프라인 상태야. 그 기기에서 NOX 앱을 열어 두고 같은 구글 계정으로 로그인돼 있어야 해.",
                    d,
                )
            }
            if (!d.remoteTrusted) {
                return RemoteRoute.Blocked(
                    if (unlockAsk) REMOTE_LOCK_GUIDE
                    else "${d.deviceName}에서 원격 제어 인증을 먼저 마쳐야 해. 그 기기에서 메일로 받은 6자리 코드를 확인해줘.",
                    d,
                )
            }
            return RemoteRoute.Send(d, cleanPrompt(text, mention))
        }
        val kind = unregisteredKindMention(text, list)
        if (kind != null) {
            if (unlockAsk) return RemoteRoute.Blocked(REMOTE_LOCK_GUIDE)
            return RemoteRoute.Blocked("같은 계정에 연결된 ${kind}이(가) 없어. 두 기기 모두 NOX에서 같은 구글 계정으로 로그인해줘.")
        }
        return RemoteRoute.Local
    }
}

// ─────────────────────────── 3-B. 1.0.113 — 클라우드 문서 크기 예산 / 복호화 실패 보호 (순수 로직) ───────────────────────────

/**
 * 1.0.113 — Firestore 문서(1MiB) 한도 안에서 `enc_payload`(설정+API 키)와 `enc_extras`(대화 기록·금고·기억 등)를
 * 함께 보관하기 위한 크기 예산.
 *  - 대화 기록이 커져 문서 전체가 1MiB 를 넘으면 **설정·API 키까지 통째로 업로드 실패**해
 *    로그아웃 후 재로그인 때 API 키·모든 설정이 사라지는 사고가 났다(사용자: "또 api키 사라졌잖아").
 *  - 그래서 enc_payload 길이를 먼저 재고, 남은 예산 안에서 대화 기록(history)을 잘라 올린다.
 */
object CloudDocBudget {
    /** Firestore 문서 하드 한도 */
    const val FIRESTORE_DOC_LIMIT = 1_048_576
    /** 필드명·메타·문서 오버헤드를 뺀 암호문 합계 안전 한도 */
    const val SAFE_DOC_CHARS = 940_000
    /** 설정+API 키(enc_payload)가 쓸 수 있는 기본 예약 크기 */
    const val SETTINGS_RESERVE_CHARS = 200_000
    /** 대화 기록 외 extras(금고·기억·프로필·플러그인)가 쓸 기본 예약 바이트 */
    const val DEFAULT_EXTRA_BASE_BYTES = 80_000
    /** 1.0.112 의 기록 상한 (하드 상한으로 유지) */
    const val MAX_HISTORY_BYTES = 700_000

    /** CloudCrypto.encrypt 결과("v1:" + Base64(12 IV + ct + 16 tag)) 길이 */
    fun encryptedChars(plainBytes: Int): Int {
        val raw = plainBytes + 12 + 16
        return 3 + ((raw + 2) / 3) * 4
    }

    /** enc_payload 길이를 뺀 나머지로 enc_extras 에 허용되는 최대 암호문 길이 */
    fun extrasBudgetChars(encPayloadChars: Int): Int = (SAFE_DOC_CHARS - encPayloadChars).coerceAtLeast(0)

    /** enc_extras 평문 JSON(UTF-8)의 최대 바이트 — Base64 팽창(4/3 · IV+tag 28B)을 역산 */
    fun extrasPlainBytes(budgetChars: Int): Int {
        if (budgetChars <= 3) return 0
        val raw = ((budgetChars - 3) / 4) * 3 - 28
        return raw.coerceAtLeast(0)
    }

    /** history JSON 문자열이 extras JSON 안에 들어가며 따옴표 이스케이프로 늘어나는 비율(약 1.2×) 반영 */
    fun escapedBytes(jsonBytes: Int): Int = if (jsonBytes <= 0) 2 else jsonBytes + jsonBytes / 5 + 2

    /**
     * enc_extras 평문에서 history="[]" 기준 [baseBytes] 를 뺀 나머지에 들어가는 history JSON 최대 UTF-8 바이트.
     * 0 이면 기록을 못 싣는다.
     */
    fun historyBytesBudget(baseBytes: Int, plainBudget: Int): Int {
        val remain = plainBudget - baseBytes
        if (remain <= 10) return 0
        val maxEscaped = remain - 3
        if (maxEscaped <= 0) return 0
        return ((maxEscaped * 5) / 6).coerceIn(0, MAX_HISTORY_BYTES)
    }

    /** 설정 예약분 + 기본 extras 를 빼고 남는 기본 history 바이트 상한 (HistoryStore 기본값) */
    fun defaultHistoryBytes(): Int {
        val plain = extrasPlainBytes(SAFE_DOC_CHARS - SETTINGS_RESERVE_CHARS)
        return historyBytesBudget(DEFAULT_EXTRA_BASE_BYTES, plain)
    }

    /** enc_payload + enc_extras 가 안전 한도 안인가 */
    fun fits(encPayloadChars: Int, encExtrasChars: Int): Boolean =
        encPayloadChars + encExtrasChars <= SAFE_DOC_CHARS
}

/**
 * 1.0.113 — 클라우드 설정 문서를 읽었을 때의 상태.
 *  - EMPTY: 문서가 없거나 암호문·평문 설정이 전혀 없다 (새 계정 → 로컬을 올려도 안전)
 *  - VALID: 복호화·파싱 성공
 *  - UNREADABLE: enc_payload/settings 가 있는데 복호화·파싱 실패 — **절대 빈 로컬로 덮어쓰면 안 된다**
 */
object CloudSettingsGuard {
    enum class CloudDocKind { EMPTY, VALID, UNREADABLE }

    const val UNREADABLE_MESSAGE = "클라우드 복호화 실패 — 기존 데이터 보존됨"

    fun classify(exists: Boolean, hasEncPayload: Boolean, hasPlainSettings: Boolean, cloudDecoded: Boolean): CloudDocKind = when {
        !exists -> CloudDocKind.EMPTY
        !hasEncPayload && !hasPlainSettings -> CloudDocKind.EMPTY
        cloudDecoded -> CloudDocKind.VALID
        else -> CloudDocKind.UNREADABLE
    }

    /** 빈 새 계정일 때만 로컬 스냅샷을 올린다 */
    fun shouldPushLocal(kind: CloudDocKind): Boolean = kind == CloudDocKind.EMPTY

    /** 복호화 성공한 문서만 병합·적용한다 */
    fun shouldApplyCloud(kind: CloudDocKind): Boolean = kind == CloudDocKind.VALID

    fun isUnreadable(kind: CloudDocKind): Boolean = kind == CloudDocKind.UNREADABLE
}

// ─────────────────────────── 4. 1.0.56 — 같은 계정 전체 동기화용 추가 데이터 (E2E 암호화 대상) ───────────────────────────

/**
 * 1.0.56 — 설정·API 키 외에 같은 Google 계정끼리 동기화하는 데이터 묶음.
 *  - plugins: 플러그인 켜짐/꺼짐 상태
 *  - vaultJson: 암호화 금고 로그인 항목 (VaultStore.toJson)
 *  - historyJson: 최근 대화방·메시지 (SessionCodec.encode)
 *  - 1.0.57 — memoryJson: 사용자 기억 (MemoryStore.exportJson) · memoryScope: 기억 범위 4단계
 * FirebaseSync 가 이 객체를 JSON 으로 만들어 CloudCrypto(AES-256-GCM)로 암호화해 `enc_extras` 에 올린다.
 */
data class CloudExtras(
    val plugins: Map<String, Boolean> = emptyMap(),
    val pluginsAt: Long = 0L,
    val vaultJson: String = "[]",
    val vaultAt: Long = 0L,
    val historyJson: String = "[]",
    val historyAt: Long = 0L,
    /** 1.0.57 — 사용자 기억 (MemoryItem 배열 JSON) · 마지막 변경 시각 */
    val memoryJson: String = "[]",
    val memoryAt: Long = 0L,
    /** 1.0.57 — 기억 범위 (MemoryScope.name) · 마지막 변경 시각 */
    val memoryScope: String = MemoryScope.BASIC.name,
    val memoryScopeAt: Long = 0L,
    /** 1.0.107 — 채팅방 간 기억 공유 (기본 false = 채팅방 완전 격리). memoryScope 와 같은 시각(memoryScopeAt)으로 LWW 동기화한다 */
    val crossChatMemory: Boolean = false,
    /** 1.0.65 — 자체 얼굴인식 프로필(face_profile.json) · 마지막 변경 시각 */
    val faceProfileJson: String = "",
    val faceProfileAt: Long = 0L,
    /** 1.0.65 — 내 목소리 프로필(voice_profile.json) · 마지막 변경 시각 */
    val voiceProfileJson: String = "",
    val voiceProfileAt: Long = 0L,
    /** 1.0.113 — 삭제된 대화방 묘비(방 id -> 삭제 시각 ms) JSON · 마지막 삭제 시각 */
    val deletedSessionsJson: String = SessionTombstones.EMPTY,
    val deletedSessionsAt: Long = 0L,
) {
    fun toJson(): String {
        val p = JSONObject()
        plugins.forEach { (k, v) -> p.put(k, v) }
        return JSONObject()
            .put("plugins", p)
            .put("pluginsAt", pluginsAt)
            .put("vault", vaultJson)
            .put("vaultAt", vaultAt)
            .put("history", historyJson)
            .put("historyAt", historyAt)
            .put("memory", memoryJson)
            .put("memoryAt", memoryAt)
            .put("memoryScope", memoryScope)
            .put("memoryScopeAt", memoryScopeAt)
            .put("crossChatMemory", crossChatMemory)
            .put("faceProfile", faceProfileJson)
            .put("faceProfileAt", faceProfileAt)
            .put("voiceProfile", voiceProfileJson)
            .put("voiceProfileAt", voiceProfileAt)
            .put("deletedSessions", deletedSessionsJson)
            .put("deletedSessionsAt", deletedSessionsAt)
            .toString()
    }

    companion object {
        fun fromJson(raw: String?): CloudExtras? {
            if (raw.isNullOrBlank()) return null
            val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val plugins = mutableMapOf<String, Boolean>()
            o.optJSONObject("plugins")?.let { p -> p.keys().forEach { k -> plugins[k] = p.optBoolean(k) } }
            return CloudExtras(
                plugins = plugins,
                pluginsAt = o.optLong("pluginsAt", 0L),
                vaultJson = o.optString("vault", "[]").ifBlank { "[]" },
                vaultAt = o.optLong("vaultAt", 0L),
                historyJson = o.optString("history", "[]").ifBlank { "[]" },
                historyAt = o.optLong("historyAt", 0L),
                memoryJson = o.optString("memory", "[]").ifBlank { "[]" },
                memoryAt = o.optLong("memoryAt", 0L),
                memoryScope = MemoryScope.fromName(o.optString("memoryScope", MemoryScope.BASIC.name)).name,
                memoryScopeAt = o.optLong("memoryScopeAt", 0L),
                crossChatMemory = o.optBoolean("crossChatMemory", false),
                faceProfileJson = o.optString("faceProfile", ""),
                faceProfileAt = o.optLong("faceProfileAt", 0L),
                voiceProfileJson = o.optString("voiceProfile", ""),
                voiceProfileAt = o.optLong("voiceProfileAt", 0L),
                // 1.0.113 — 예전 클라우드 문서에 필드가 없어도 기본 "{}" 로 호환한다
                deletedSessionsJson = o.optString("deletedSessions", SessionTombstones.EMPTY).ifBlank { SessionTombstones.EMPTY },
                deletedSessionsAt = o.optLong("deletedSessionsAt", 0L),
            )
        }
    }
}

/**
 * 1.0.112 — 멀티기기 인터넷 채팅 동기화: 같은 대화방 JSON 두 개를 메시지 id 합집합(union)으로 병합한다.
 *  - 어느 한쪽 기기에만 있는 메시지도 절대 잃지 않는다 (두 기기에서 번갈아 대화해도 유실 0).
 *  - 제목·모드 같은 메타는 updatedAt 이 더 최신인 쪽을 쓰되, 사용자가 직접 바꾼 제목(autoTitle=false)은 존중한다.
 *  - 메시지 순서는 time → id 오름차순.
 */
object SessionJsonMerge {
    /** 메시지 식별 키: id 가 있으면 id, 없으면 (role·time·text) 조합 */
    fun messageKey(m: JSONObject): String {
        val id = m.optLong("id", 0L)
        if (id > 0L) return "id:$id"
        return "k:${m.optString("role")}|${m.optLong("time")}|${m.optString("text").hashCode()}"
    }

    private fun messagesOf(o: JSONObject): List<JSONObject> {
        val arr = o.optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** 두 대화방 JSON 을 메시지 합집합으로 병합해 새 JSONObject 로 돌려준다 (입력은 변경하지 않는다) */
    fun merge(a: JSONObject, b: JSONObject): JSONObject {
        val aAt = a.optLong("updatedAt", 0L)
        val bAt = b.optLong("updatedAt", 0L)
        // b(클라우드)가 같거나 더 최신이면 기준으로 삼는다
        val newer = if (bAt >= aAt) b else a
        val older = if (bAt >= aAt) a else b
        val out = JSONObject(newer.toString())
        if (!a.has("messages") && !b.has("messages")) {
            out.put("updatedAt", maxOf(aAt, bAt))
            return out
        }
        val byKey = LinkedHashMap<String, JSONObject>()
        // 오래된 세션 것을 먼저 넣고 최신 세션 것으로 덮어써 같은 메시지 id 는 최신 상태(읽음 등)를 남긴다
        messagesOf(older).forEach { byKey[messageKey(it)] = it }
        messagesOf(newer).forEach { byKey[messageKey(it)] = it }
        val merged = byKey.values.sortedWith(
            compareBy<JSONObject>({ it.optLong("time", 0L) }, { it.optLong("id", 0L) })
        )
        val arr = JSONArray()
        merged.forEach { arr.put(it) }
        out.put("messages", arr)
        out.put("updatedAt", maxOf(aAt, bAt))
        val ca = a.optLong("createdAt", 0L)
        val cb = b.optLong("createdAt", 0L)
        val created = listOf(ca, cb).filter { it > 0L }.minOrNull()
        if (created != null) out.put("createdAt", created)
        // 최신 쪽이 자동 제목이어도 다른 쪽에서 사용자가 직접 바꾼 제목이 있으면 그 제목을 존중한다
        val newerAuto = !newer.has("autoTitle") || newer.optBoolean("autoTitle", true)
        val olderAuto = !older.has("autoTitle") || older.optBoolean("autoTitle", true)
        if (newerAuto && !olderAuto) {
            out.put("title", older.optString("title", ""))
            out.put("autoTitle", false)
        }
        // 롤링 요약은 더 많이 접어 넣은 쪽을 남긴다
        val aSum = a.optInt("summarizedCount", 0)
        val bSum = b.optInt("summarizedCount", 0)
        if (aSum > bSum) {
            out.put("rollingSummary", a.optString("rollingSummary", ""))
            out.put("summarizedCount", aSum)
        }
        return out
    }
}

object ExtrasSync {
    /** 같은 계정의 기기 두 곳의 플러그인 상태를 시간 기준으로 합친다 (더 최근에 바꾼 쪽이 이긴다) */
    fun mergePlugins(local: Map<String, Boolean>, localAt: Long, cloud: Map<String, Boolean>, cloudAt: Long): Map<String, Boolean> {
        if (cloud.isEmpty()) return local
        return if (cloudAt > localAt) cloud else local
    }

    /** 금고는 한 덩어리 LWW (더 최근에 바뀐 쪽이 이긴다). 결과: (JSON, 적용 시각) */
    fun mergeVault(localJson: String, localAt: Long, cloudJson: String, cloudAt: Long): Pair<String, Long> =
        if (cloudJson.isNotBlank() && cloudAt > localAt) cloudJson to cloudAt else localJson to localAt

    /** 1.0.113 — 삭제 묘비를 방 id 별 더 최신 삭제 시각(max) 합집합으로 합친다 */
    fun mergeDeletedSessions(localJson: String?, cloudJson: String?): String =
        SessionTombstones.merge(localJson, cloudJson)

    /** 1.0.113 — 로컬에만 있거나 클라우드보다 더 최신인 삭제 묘비가 있는가 (되돌려 올리기 필요) */
    fun hasLocalOnlyDeletedSessions(localJson: String?, cloudJson: String?): Boolean =
        SessionTombstones.hasLocalOnly(localJson, cloudJson)

    /**
     * 대화방은 방 id 별로 합친다.
     * 1.0.112 — 같은 방을 두 기기에서 번갈아 이어 써도 메시지가 하나도 사라지지 않도록
     *   같은 방은 updatedAt 승자 선택이 아니라 **메시지 id 합집합(union)** 으로 병합한다 (SessionJsonMerge).
     *   최신순 정렬 후 최대 [maxSessions] 개만 유지한다.
     * 1.0.113 — [deletedSessions] 묘비에 덮이고(updatedAt <= deletedAt) 세션은 병합 후 완전히 제외해
     *   지운 대화방이 클라우드 합집합으로 되살아나지 않게 한다.
     */
    fun mergeHistory(localJson: String, cloudJson: String, maxSessions: Int = 50, deletedSessions: Map<Long, Long> = emptyMap()): String {
        fun parseById(raw: String?): LinkedHashMap<Long, JSONObject> {
            val out = LinkedHashMap<Long, JSONObject>()
            if (raw.isNullOrBlank()) return out
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id == 0L) continue
                val prev = out[id]
                if (prev == null || o.optLong("updatedAt", 0L) >= prev.optLong("updatedAt", 0L)) out[id] = o
            }
            return out
        }
        val localById = parseById(localJson)
        val cloudById = parseById(cloudJson)
        val byId = LinkedHashMap<Long, JSONObject>()
        for ((id, l) in localById) {
            val c = cloudById[id]
            byId[id] = when {
                c == null -> l
                l.has("messages") || c.has("messages") -> SessionJsonMerge.merge(l, c)
                c.optLong("updatedAt", 0L) > l.optLong("updatedAt", 0L) -> c
                else -> l
            }
        }
        for ((id, c) in cloudById) if (id !in byId) byId[id] = c
        // 1.0.113 — 묘비에 덮인 방은 양쪽에 있어도 되살리지 않는다 (updatedAt > deletedAt 인 새 활동만 살림)
        val alive = byId.filterValues { o ->
            !SessionTombstones.isDeleted(deletedSessions, o.optLong("id", 0L), o.optLong("updatedAt", 0L))
        }
        val list = alive.values.sortedWith(
            compareByDescending<JSONObject> { it.optLong("updatedAt", 0L) }
                .thenByDescending { it.optLong("createdAt", 0L) }
                .thenByDescending { it.optLong("id", 0L) }
        ).take(maxSessions)
        val out = JSONArray()
        list.forEach { out.put(it) }
        return out.toString()
    }

    /**
     * 1.0.112 — 병합된 로컬 대화 기록에 클라우드에 아직 없는 세션·메시지·최신 변경이 있는지.
     *  (다른 기기 것만 받고 내 기기에만 있던 메시지는 다시 올려야 다른 기기에도 보인다)
     */
    fun hasLocalOnlyHistory(localJson: String, cloudJson: String): Boolean {
        fun parse(raw: String?): LinkedHashMap<Long, JSONObject> {
            val out = LinkedHashMap<Long, JSONObject>()
            if (raw.isNullOrBlank()) return out
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id != 0L) out[id] = o
            }
            return out
        }
        val local = parse(localJson)
        val cloud = parse(cloudJson)
        if (local.isEmpty()) return false
        if (cloud.isEmpty()) return true
        for ((id, l) in local) {
            val c = cloud[id] ?: return true
            if (l.optLong("updatedAt", 0L) > c.optLong("updatedAt", 0L)) return true
            if (l.optString("title") != c.optString("title")) return true
            val cloudKeys = HashSet<String>()
            val cArr = c.optJSONArray("messages")
            if (cArr != null) for (i in 0 until cArr.length()) {
                cArr.optJSONObject(i)?.let { cloudKeys.add(SessionJsonMerge.messageKey(it)) }
            }
            val lArr = l.optJSONArray("messages")
            if (lArr != null) for (i in 0 until lArr.length()) {
                val m = lArr.optJSONObject(i) ?: continue
                if (SessionJsonMerge.messageKey(m) !in cloudKeys) return true
            }
        }
        return false
    }

    fun merge(local: CloudExtras, cloud: CloudExtras?): CloudExtras {
        if (cloud == null) return local
        val plugins = mergePlugins(local.plugins, local.pluginsAt, cloud.plugins, cloud.pluginsAt)
        val pluginsAt = maxOf(local.pluginsAt, cloud.pluginsAt)
        val (vaultJson, vaultAt) = mergeVault(local.vaultJson, local.vaultAt, cloud.vaultJson, cloud.vaultAt)
        // 1.0.113 — 삭제 묘비를 먼저 합쳐, 그 묘비에 덮인 방은 대화 기록 합집합에서도 제외한다
        val deletedSessionsJson = mergeDeletedSessions(local.deletedSessionsJson, cloud.deletedSessionsJson)
        val deletedSessionsAt = maxOf(local.deletedSessionsAt, cloud.deletedSessionsAt)
        val historyJson = mergeHistory(local.historyJson, cloud.historyJson, deletedSessions = SessionTombstones.parse(deletedSessionsJson))
        val historyAt = maxOf(local.historyAt, cloud.historyAt)
        // 1.0.57 — 기억은 더 최근에 바뀐 쪽을 쓰고, 범위 설정도 더 최근에 바꾼 쪽이 이긴다
        val (memoryJson, memoryAt) = mergeMemory(local.memoryJson, local.memoryAt, cloud.memoryJson, cloud.memoryAt)
        val memoryScope = if (cloud.memoryScopeAt > local.memoryScopeAt) cloud.memoryScope else local.memoryScope
        val memoryScopeAt = maxOf(local.memoryScopeAt, cloud.memoryScopeAt)
        // 1.0.107 — 채팅방 간 기억 공유 설정도 기억 범위와 같은 LWW 시각으로 합친다
        val crossChatMemory = if (cloud.memoryScopeAt > local.memoryScopeAt) cloud.crossChatMemory else local.crossChatMemory
        // 1.0.65 — 얼굴인식 프로필 · 내 목소리 프로필은 한 덩어리 LWW (더 최근에 바꾼 쪽)
        val (faceProfileJson, faceProfileAt) = mergeProfile(local.faceProfileJson, local.faceProfileAt, cloud.faceProfileJson, cloud.faceProfileAt)
        val (voiceProfileJson, voiceProfileAt) = mergeProfile(local.voiceProfileJson, local.voiceProfileAt, cloud.voiceProfileJson, cloud.voiceProfileAt)
        return CloudExtras(
            plugins, pluginsAt, vaultJson, vaultAt, historyJson, historyAt,
            memoryJson, memoryAt, memoryScope, memoryScopeAt, crossChatMemory,
            faceProfileJson, faceProfileAt, voiceProfileJson, voiceProfileAt,
            deletedSessionsJson = deletedSessionsJson, deletedSessionsAt = deletedSessionsAt,
        )
    }

    /** 1.0.65 — 프로필(얼굴 · 목소리)은 한 덩어리 LWW. 결과: (JSON, 적용 시각) */
    fun mergeProfile(localJson: String, localAt: Long, cloudJson: String, cloudAt: Long): Pair<String, Long> =
        if (cloudAt > localAt) cloudJson to cloudAt else localJson to localAt

    /** 1.0.57 — 기억 목록은 한 덩어리 LWW (더 최근에 바뀐 쪽). 결과: (JSON, 적용 시각) */
    fun mergeMemory(localJson: String, localAt: Long, cloudJson: String, cloudAt: Long): Pair<String, Long> =
        if (cloudJson.isNotBlank() && cloudAt > localAt) cloudJson to cloudAt else localJson to localAt
}

// ─────────────────────────── 4-B. 1.0.66 — 클라우드 저장 확인 요약 (순수 로직) ───────────────────────────

/**
 * 1.0.66 — "내 설정이 진짜 클라우드에 저장됐는지" 를 한눈에 보여 주는 요약.
 *  - [SettingsSnapshot] (설정 + API 키) 과 [CloudExtras] (금고 · 기억 · 대화방 · 얼굴/목소리 프로필 · 플러그인) 를
 *    실제로 올리거나 내려받은 직후 그 내용으로 계산한다.
 *  - 로그아웃(게스트) 상태에서는 항상 기본값(모두 0 · synced=false)으로 비워 둔다.
 */
data class SyncSummary(
    /** 계정에 암호화 저장된 설정 문서가 실제로 확인됐는지 */
    val synced: Boolean = false,
    val lastSyncAt: Long = 0L,
    val settingsSaved: Boolean = false,
    val apiKeyCount: Int = 0,
    val faceRegistered: Boolean = false,
    val faceCuts: Int = 0,
    val voiceRegistered: Boolean = false,
    val memoryCount: Int = 0,
    val pluginCount: Int = 0,
    val vaultCount: Int = 0,
    val sessionCount: Int = 0,
    val updatedByDeviceName: String = "",
) {
    companion object {
        /** 저장·복원된 스냅샷과 extras 로 요약을 계산한다. snapshot 이 null 이면 아직 저장된 것이 없다 */
        fun from(
            snapshot: SettingsSnapshot?,
            extras: CloudExtras?,
            syncedAt: Long = 0L,
            synced: Boolean = snapshot != null,
            deviceName: String = "",
        ): SyncSummary {
            val cuts = countFaceCuts(extras?.faceProfileJson)
            return SyncSummary(
                synced = synced && snapshot != null,
                lastSyncAt = syncedAt,
                settingsSaved = snapshot != null,
                apiKeyCount = snapshot?.keys?.count { it.value.isNotBlank() } ?: 0,
                faceRegistered = cuts > 0,
                faceCuts = cuts,
                voiceRegistered = isVoiceRegistered(extras?.voiceProfileJson),
                memoryCount = countArray(extras?.memoryJson),
                pluginCount = extras?.plugins?.count { it.value } ?: 0,
                vaultCount = countArray(extras?.vaultJson),
                sessionCount = countArray(extras?.historyJson),
                updatedByDeviceName = deviceName,
            )
        }

        /** JSON 배열(기억 · 금고 · 대화방)의 항목 수. 비었거나 깨진 값이면 0 */
        fun countArray(raw: String?): Int {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t == "null" || t == "[]") return 0
            return runCatching { JSONArray(t).length() }.getOrDefault(0)
        }

        /** 얼굴인식 프로필 JSON 의 학습 컷 수 (samples 배열 길이). 미등록·깨진 값이면 0 */
        fun countFaceCuts(raw: String?): Int {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t == "null") return 0
            val o = runCatching { JSONObject(t) }.getOrNull() ?: return 0
            val arr = o.optJSONArray("samples") ?: return 0
            var n = 0
            for (i in 0 until arr.length()) if (arr.optJSONObject(i) != null) n++
            return n
        }

        /** 목소리 프로필 JSON 이 실제로 등록된 상태인지 (특징 프레임이 1개 이상) */
        fun isVoiceRegistered(raw: String?): Boolean {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty() || t == "null") return false
            val o = runCatching { JSONObject(t) }.getOrNull() ?: return false
            return o.optInt("frames", 0) > 0
        }
    }
}

/**
 * 1.0.66 — 게스트(미로그인) 상태 격리 판단 (순수 로직).
 *  - 워크챗의 `applyAccountState(GUEST_SCOPE)` 처럼 계정과 게스트를 완전히 분리한다.
 *
 * 1.0.67 — 업데이트 직후 로컬 API 키·설정 증발 수리:
 *  - 1.0.66 은 1.0.65 이하에서 올라온 기기(`legacyUnmigrated`)면 무조건 `purgeLocalAccountData()` 를 돌려
 *    아직 한 번도 로그인한 적 없는 사용자의 로컬 API 키·모든 설정을 날렸다.
 *  - 이제 `legacyUnmigrated` 만으로는 절대 지우지 않는다. **이전에 로그인했던 계정 흔적(`last_account_uid`)이
 *    남아 있는데 현재 로그아웃된 상태**일 때만 정리하고, 로그인해 본 적 없는 사용자는 업데이트해도
 *    기존 로컬 API 키·설정을 그대로 보존한다(UI 만 로그인 전 화면 유지).
 *  - 명시적 `signOut()` · 계정 전환은 [FirebaseSync] 가 직접 정리한다.
 *
 * 1.0.77 — 자동 삭제 영구 폐지:
 *  - 세션 만료(`wasSignedIn && currentUser == null`) · Auth 초기화 지연 순간에도 `purgeLocalAccountData()` 를 돌려
 *    로컬 설정·API 키·금고·기억·얼굴·목소리 프로필을 통째로 지우던 경로를 완전히 제거했다.
 *  - 이제 앱 시작 시 자동 정리는 절대 일어나지 않는다(`shouldPurgeOnStart` 는 항상 false).
 *  - 계정 데이터 정리는 오직 사용자가 명시적으로 `signOut()` 을 호출하거나, **다른 계정**(`lastAccountUid != newAccountUid`)으로
 *    로그인해 `PURGE_PREVIOUS` 가 확정될 때만 일어난다.
 */
object GuestIsolation {
    /** 1회 잔여 데이터 정리 마이그레이션 완료 표시 */
    const val KEY_PURGED_V66 = "guest_purged_v66"
    /** 마지막으로 로그인했던 계정 uid (게스트로 돌아왔을 때 잔여 데이터 판별용) */
    const val KEY_LAST_ACCOUNT_UID = "last_account_uid"

    /**
     * 1.0.77 — 앱 시작 시(`auth.currentUser == null`) 자동 정리 여부. **항상 false** (영구 보존 정책).
     *  - 세션 만료 · Auth 초기화 지연 · 재시작 순간에 `lastAccountUid` 만 보고 로컬 설정·API 키를 지우던
     *    1.0.66~76 의 자동 삭제를 완전히 폐지했다.
     *  - 시작 시 자동 삭제는 어떤 조합에서도 일어나지 않는다. 정리는 명시적 `signOut()` 또는
     *    다른 계정 로그인(`SignInLocalAction.PURGE_PREVIOUS`)에서만 한다.
     *  - 파라미터는 기존 호출·테스트 호환용으로 유지한다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldPurgeOnStart(hasAuthUser: Boolean, legacyUnmigrated: Boolean, lastAccountUid: String?): Boolean = false

    /** 1.0.67 — 로그인/가입 직후 로컬 데이터 처리 방식 */
    enum class SignInLocalAction {
        /** 새 빈 계정(cloud == null) — 기존 로컬 API 키·설정을 유지해 그대로 클라우드에 올린다 */
        KEEP_AND_UPLOAD,
        /** 기존 클라우드 계정 — 로컬을 유지한 채 최신 기준으로 병합한다 */
        KEEP_LOCAL,
        /** `lastAccountUid` 가 다른 계정이었을 때만: 이전 계정 데이터를 지운다 */
        PURGE_PREVIOUS,
    }

    /**
     * 1.0.67 — 로그인/회원가입 직후 로컬 데이터를 어떻게 할지 정하는 순수 정책.
     *  - `lastAccountUid` 가 비어 있으면(한 번도 로그인한 적 없는 기기) 절대 지우지 않는다.
     *    새로 가입한 빈 계정이면 로컬에 있던 키·설정을 그대로 올리고, 기존 계정이면 병합한다.
     *  - `lastAccountUid` 가 **다른 계정**이면 그 계정의 잔여 데이터이므로 지운 뒤 새 계정 데이터를 복원한다.
     *  - 같은 계정으로 다시 로그인하면 지우지 않는다.
     */
    fun signInAction(lastAccountUid: String?, newAccountUid: String, cloudEmpty: Boolean): SignInLocalAction = when {
        !lastAccountUid.isNullOrBlank() && lastAccountUid != newAccountUid -> SignInLocalAction.PURGE_PREVIOUS
        cloudEmpty -> SignInLocalAction.KEEP_AND_UPLOAD
        else -> SignInLocalAction.KEEP_LOCAL
    }

    /** 이전에 로그인했던 계정이 지금 로그인하는 계정과 다를 때만 이전 계정 데이터를 지운다 */
    fun signInShouldPurge(lastAccountUid: String?, newAccountUid: String): Boolean =
        !lastAccountUid.isNullOrBlank() && lastAccountUid != newAccountUid
}

// ─────────────────────────── 5. 1.0.65 — 로그아웃 상태 제한 정책 · 이메일 회원가입/로그인 순수 로직 ───────────────────────────

/**
 * 1.0.65 — 계정 귀속 기능 접근 정책.
 *  - 로그인하지 않으면(account == null) **기본 채팅**만 허용하고, 개인 API 키 · 금고 · 플러그인 · 원격 제어 ·
 *    자체 얼굴인식 · 목소리 등록처럼 계정에 묶인 기능은 로그인 안내와 함께 잠근다.
 *  - 기본 채팅 전송은 로그인 없이도 항상 허용된다.
 */
object AccountAccess {
    const val BASIC_CHAT = "basic_chat"
    const val API_KEYS = "api_keys"
    const val VAULT = "vault"
    const val PLUGINS = "plugins"
    const val REMOTE = "remote"
    const val FACE = "face"
    const val VOICE = "voice"
    const val MODELS = "models"
    const val SETTINGS = "settings"
    const val MEMORY = "memory"

    /** 로그인하면 쓸 수 있는 계정 귀속 기능 */
    val ACCOUNT_FEATURES: Set<String> = setOf(API_KEYS, VAULT, PLUGINS, REMOTE, FACE, VOICE, MODELS, SETTINGS, MEMORY)

    /** 로그아웃 상태에서 보여 줄 안내 문구 */
    const val LOGIN_REQUIRED_MESSAGE = "로그인하면 내 API 키·설정·얼굴인식 정보가 계정별로 저장돼요"

    fun isLoggedOutRestricted(account: AccountInfo?): Boolean = account == null

    /** [feature] 를 지금 계정 상태에서 쓸 수 있는가 */
    fun canUse(feature: String, account: AccountInfo?): Boolean = account != null || feature == BASIC_CHAT

    /**
     * 1.0.66 — Face ID · 생체 잠금은 **로그인한 계정이 있을 때만** 허용한다.
     * 게스트(로그아웃 · 첫 실행) 상태에서는 절대 잠금 화면을 띄우지 않는다.
     */
    fun lockAllowed(account: AccountInfo?): Boolean = account != null

    /** 1.0.66 — 계정 설정 허브(상태 카드 · 금고 · API 키 · 바로가기)는 로그인했을 때만 보여 준다 */
    fun showsSettingsHub(account: AccountInfo?): Boolean = account != null

    /** 1.0.66 — 기기 이름 · 기기 ID · 원격 제어 · 클라우드 저장 확인은 로그인했을 때만 보여 준다 */
    fun showsDeviceInfo(account: AccountInfo?): Boolean = account != null

    fun isAccountFeature(feature: String): Boolean = feature in ACCOUNT_FEATURES

    fun featureLabel(feature: String): String = when (feature) {
        API_KEYS, MODELS -> "API 키 · AI 엔진 설정"
        VAULT -> "암호화 로그인 금고"
        PLUGINS -> "플러그인 연동"
        REMOTE -> "원격 제어"
        FACE -> "자체 얼굴인식"
        VOICE -> "내 목소리 등록 · 음성 설정"
        MEMORY -> "기억"
        SETTINGS -> "설정"
        else -> "기본 채팅"
    }
}

/**
 * 1.0.65 — 이메일/비밀번호 회원가입·로그인 입력 검증과 Firebase Auth 오류의 한국어 안내 (순수 Kotlin).
 * Firebase 예외 클래스를 직접 참조하지 않고 클래스 이름·메시지 코드로 판별해 단위 테스트에서 그대로 검증한다.
 */
object EmailAuthPolicy {
    const val MIN_PASSWORD_LENGTH = 6
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    /** 이메일 형식 검사 — 문제가 있으면 안내 문구, 없으면 null */
    fun validateEmail(email: String): String? {
        val e = email.trim()
        if (e.isEmpty()) return "이메일을 입력해 주세요"
        if (!EMAIL_REGEX.matches(e)) return "이메일 형식이 올바르지 않아요"
        return null
    }

    /** 비밀번호 검사 (Firebase 최소 6자) */
    fun validatePassword(password: String): String? {
        if (password.isEmpty()) return "비밀번호를 입력해 주세요"
        if (password.length < MIN_PASSWORD_LENGTH) return "비밀번호는 ${MIN_PASSWORD_LENGTH}자 이상이어야 해요"
        return null
    }

    /** 로그인 입력 검사 */
    fun validateLogin(email: String, password: String): String? =
        validateEmail(email) ?: validatePassword(password)

    /** 회원가입 입력 검사 (닉네임은 선택 · 비밀번호 확인을 넘기면 일치 여부도 본다) */
    fun validateSignUp(email: String, password: String, passwordConfirm: String? = null, displayName: String = ""): String? {
        validateEmail(email)?.let { return it }
        validatePassword(password)?.let { return it }
        if (passwordConfirm != null && passwordConfirm != password) return "비밀번호가 서로 달라요"
        if (displayName.trim().length > 40) return "닉네임은 40자 이내로 적어 주세요"
        return null
    }

    /** Firebase Auth 예외를 사람이 읽기 쉬운 한국어로 바꾼다 */
    fun messageFor(exception: Throwable?): String {
        val name = exception?.javaClass?.simpleName.orEmpty()
        val raw = exception?.message.orEmpty()
        val low = raw.lowercase()
        return when {
            name.contains("WeakPassword") || low.contains("weak_password") || low.contains("weak password") || low.contains("6 characters") ->
                "비밀번호가 너무 약해요. ${MIN_PASSWORD_LENGTH}자 이상으로 다시 정해 주세요"
            name.contains("EmailAlreadyInUse") || name.contains("UserCollision") || low.contains("email-already-in-use") || low.contains("already in use") ->
                "이미 가입된 이메일이에요. 로그인해 주세요"
            name.contains("InvalidEmail") || low.contains("invalid-email") || low.contains("badly formatted") ->
                "이메일 형식이 올바르지 않아요"
            name.contains("InvalidCredential") || low.contains("invalid_login_credentials") || low.contains("invalid credential") || low.contains("password is invalid") ->
                "이메일 또는 비밀번호가 맞지 않아요"
            name.contains("InvalidUser") || low.contains("no user record") || low.contains("user-not-found") ->
                "가입되지 않은 이메일이에요. 회원가입을 먼저 해 주세요"
            // 1.0.66 — 실제 Firebase 영문 원문("This operation is not allowed. … sign-in provider is disabled …")을
            //          놓쳐 160자에서 잘린 채 노출되던 문제를 고쳐, 모든 변형을 간결한 한국어 안내로 바꾼다
            name.contains("OperationNotAllowed") || low.contains("operation-not-allowed") || low.contains("operation_not_allowed") ||
                low.contains("operation not allowed") || low.contains("operation is not allowed") ||
                low.contains("sign-in provider is disabled") || low.contains("sign in provider is disabled") ||
                low.contains("provider is disabled for this firebase") ->
                "이메일 로그인이 아직 켜져 있지 않아요. Firebase 콘솔에서 이메일/비밀번호 로그인을 켜 주세요"
            low.contains("user-disabled") || low.contains("user_disabled") ->
                "이 계정은 사용 중지되었어요"
            low.contains("too-many-requests") || low.contains("too_many_attempts") ->
                "로그인 시도가 너무 많아요. 잠시 뒤에 다시 시도해 주세요"
            name.contains("Network") || low.contains("network error") || low.contains("unable to resolve host") || low.contains("timeout") ->
                "네트워크에 연결할 수 없어요. 인터넷 연결을 확인해 주세요"
            else -> "로그인하지 못했어요. " + briefRaw(raw)
        }
    }

    /** 1.0.66 — 영문 예외 원문을 단어 중간에서 자르지 않도록 첫 문장만 짧게 줄인다 */
    fun briefRaw(raw: String?, maxLen: Int = 100): String {
        val t = raw.orEmpty().lineSequence().firstOrNull().orEmpty().trim()
        if (t.isEmpty()) return "알 수 없는 오류"
        val first = t.substringBefore(". ").trim().ifEmpty { t }
        val sentence = if (first.length <= maxLen) first else first.take(maxLen).substringBeforeLast(' ', first.take(maxLen)).trim()
        val out = if (sentence.length < t.length && !sentence.endsWith(".")) "$sentence…" else sentence
        return out.ifBlank { "알 수 없는 오류" }
    }
}
