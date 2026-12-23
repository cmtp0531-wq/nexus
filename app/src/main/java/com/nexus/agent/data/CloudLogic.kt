package com.nexus.agent.data

import org.json.JSONArray
import org.json.JSONObject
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
 * keys 는 SecureStore 의 "key_*" 값들이며, 빈 문자열("")은 삭제 표시(묘비)다.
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
    val personalityPreset: String = Settings.PERSONALITY_DEFAULT,
    val personalityCustom: String = "",
    /** 1.0.39 — 앱 테마 모드 (dark | light | system) */
    val themeMode: String = Settings.THEME_DARK,
    /** 제공업체별 모델 목록 캐시 (providerId -> catalog JSON 문자열) */
    val catalogs: Map<String, String> = emptyMap(),
    /** 암호화 키 저장소의 key_* 값들 ("이름" -> 값, "" = 삭제됨) */
    val keys: Map<String, String> = emptyMap(),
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
            .put("personalityPreset", personalityPreset)
            .put("personalityCustom", personalityCustom)
            .put("themeMode", themeMode)
            .put("catalogs", cat)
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
                personalityPreset = o.optString("personalityPreset", Settings.PERSONALITY_DEFAULT),
                personalityCustom = o.optString("personalityCustom", ""),
                themeMode = Settings.cleanThemeMode(o.optString("themeMode", Settings.THEME_DARK)),
                catalogs = cats,
                keys = keys,
            ).sanitized()
        }
    }
}

object SettingsSync {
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
        val keys = older.keys.toMutableMap()
        newer.keys.forEach { (k, v) -> keys[k] = v }
        val catalogs = older.catalogs.toMutableMap()
        newer.catalogs.forEach { (k, v) -> catalogs[k] = v }
        return newer.copy(keys = keys, catalogs = catalogs).sanitized()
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

    /** 문장에서 기기 이름 + 조사(에서/으로)가 붙은 부분을 찾는다 */
    fun findMention(prompt: String, devices: List<DeviceInfo>): Mention? {
        var best: Mention? = null
        for (d in devices) {
            for (alias in aliasesFor(d, devices)) {
                val m = mentionRegex(alias).find(prompt) ?: continue
                val start = m.groups[2]?.range?.first ?: m.range.first
                val end = m.range.last + 1
                val cand = Mention(d, start, end, alias)
                if (best == null || cand.alias.length > best.alias.length ||
                    (cand.alias.length == best.alias.length && cand.start < best.start)) {
                    best = cand
                }
            }
        }
        return best
    }

    /** 지목한 기기 부분을 뺀 실제 명령 ("휴대폰에서 유튜브 틀어줘" → "유튜브 틀어줘") */
    fun cleanPrompt(prompt: String, m: Mention): String {
        val removed = prompt.substring(0, m.start) + " " + prompt.substring(m.end)
        val cleaned = removed.replace(Regex("\\s+"), " ").trim().trimStart(',', '.', '!', '?').trim()
        return cleaned.ifBlank { prompt.trim() }
    }

    /** 등록된 기기 중에는 없지만 '휴대폰에서'/'태블릿에서'처럼 기기 종류를 지목했는지 */
    fun unregisteredKindMention(prompt: String, devices: List<DeviceInfo>): String? {
        val kinds = listOf("휴대폰" to phoneWords, "태블릿" to tabletWords)
        for ((label, words) in kinds) {
            val any = words.any { w ->
                Regex("(^|[\\s,.!?])" + Regex.escape(w) + "\\s*(에서|에선|으로|로)(?=\\s|$|[,.!?])", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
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
        if (mention != null) {
            val d = mention.device
            if (d.deviceId == myDeviceId) return RemoteRoute.Local
            if (!myTrusted) {
                return RemoteRoute.Blocked(
                    "이 기기에서 아직 원격 제어 인증을 안 했어. 설정 → 구글 계정·동기화·원격 제어에서 메일로 받은 6자리 코드를 확인해줘.",
                    d,
                )
            }
            if (!isOnline(d, now)) {
                return RemoteRoute.Blocked(
                    "${d.deviceName}이(가) 지금 오프라인 상태야. 그 기기에서 NOX 앱을 열어 두고 같은 구글 계정으로 로그인돼 있어야 해.",
                    d,
                )
            }
            if (!d.remoteTrusted) {
                return RemoteRoute.Blocked(
                    "${d.deviceName}에서 원격 제어 인증을 먼저 마쳐야 해. 그 기기에서 메일로 받은 6자리 코드를 확인해줘.",
                    d,
                )
            }
            return RemoteRoute.Send(d, cleanPrompt(text, mention))
        }
        val kind = unregisteredKindMention(text, list)
        if (kind != null) {
            return RemoteRoute.Blocked("같은 계정에 연결된 ${kind}이(가) 없어. 두 기기 모두 NOX에서 같은 구글 계정으로 로그인해줘.")
        }
        return RemoteRoute.Local
    }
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
            )
        }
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

    /**
     * 대화방은 방 id 별로 updatedAt 이 더 최신인 쪽을 남기고 합친다 (두 기기에서 대화해도 서로 사라지지 않음).
     * 최신순 정렬 후 최대 [maxSessions] 개만 유지한다.
     */
    fun mergeHistory(localJson: String, cloudJson: String, maxSessions: Int = 50): String {
        val byId = LinkedHashMap<Long, JSONObject>()
        fun addAll(raw: String?) {
            if (raw.isNullOrBlank()) return
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id == 0L) continue
                val prev = byId[id]
                if (prev == null || o.optLong("updatedAt", 0L) > prev.optLong("updatedAt", 0L)) byId[id] = o
            }
        }
        addAll(localJson)
        addAll(cloudJson)
        val list = byId.values.sortedWith(
            compareByDescending<JSONObject> { it.optLong("updatedAt", 0L) }
                .thenByDescending { it.optLong("createdAt", 0L) }
                .thenByDescending { it.optLong("id", 0L) }
        ).take(maxSessions)
        val out = JSONArray()
        list.forEach { out.put(it) }
        return out.toString()
    }

    fun merge(local: CloudExtras, cloud: CloudExtras?): CloudExtras {
        if (cloud == null) return local
        val plugins = mergePlugins(local.plugins, local.pluginsAt, cloud.plugins, cloud.pluginsAt)
        val pluginsAt = maxOf(local.pluginsAt, cloud.pluginsAt)
        val (vaultJson, vaultAt) = mergeVault(local.vaultJson, local.vaultAt, cloud.vaultJson, cloud.vaultAt)
        val historyJson = mergeHistory(local.historyJson, cloud.historyJson)
        val historyAt = maxOf(local.historyAt, cloud.historyAt)
        // 1.0.57 — 기억은 더 최근에 바뀐 쪽을 쓰고, 범위 설정도 더 최근에 바꾼 쪽이 이긴다
        val (memoryJson, memoryAt) = mergeMemory(local.memoryJson, local.memoryAt, cloud.memoryJson, cloud.memoryAt)
        val memoryScope = if (cloud.memoryScopeAt > local.memoryScopeAt) cloud.memoryScope else local.memoryScope
        val memoryScopeAt = maxOf(local.memoryScopeAt, cloud.memoryScopeAt)
        return CloudExtras(
            plugins, pluginsAt, vaultJson, vaultAt, historyJson, historyAt,
            memoryJson, memoryAt, memoryScope, memoryScopeAt,
        )
    }

    /** 1.0.57 — 기억 목록은 한 덩어리 LWW (더 최근에 바뀐 쪽). 결과: (JSON, 적용 시각) */
    fun mergeMemory(localJson: String, localAt: Long, cloudJson: String, cloudAt: Long): Pair<String, Long> =
        if (cloudJson.isNotBlank() && cloudAt > localAt) cloudJson to cloudAt else localJson to localAt
}
