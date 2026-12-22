package com.nexus.agent.ai

import android.util.Base64
import com.nexus.agent.NexusApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random

/**
 * 1.0.26 — 무료 이미지 생성 엔진 2종 + 통합 라우팅.
 *
 * 1) Cloudflare Workers AI (`@cf/black-forest-labs/flux-1-schnell`)
 *    - 키 2개(SecureStore): key_cf_account_id (Account ID), key_cf_api_token (Workers AI API Token)
 *    - POST https://api.cloudflare.com/client/v4/accounts/{accountId}/ai/run/@cf/black-forest-labs/flux-1-schnell
 *    - 헤더 Authorization: Bearer {apiToken}, Content-Type: application/json
 *    - 본문 {"prompt":"...", "num_steps":4, "width":.., "height":..} (512~1024, 비율별)
 *    - 응답 {"result":{"image":"<base64>"}, "success":true}
 *
 * 2) Pollinations Classic (키·가입 불필요)
 *    - GET https://image.pollinations.ai/prompt/{URLEncodedPrompt}?width={w}&height={h}&seed={randomSeed}
 *    - 비율: 1:1→768x768, 3:4→576x768, 4:3→768x576, 9:16→432x768, 16:9→768x432
 *    - 응답: 이미지 바이너리(Content-Type 이 image/… ) → Base64. 402(FREE_LIMIT) 면 Retry-After 로 안내 문구.
 *
 * 이 파일의 [CloudflareImageApi] · [PollinationsApi] · [ImageRouting] 은 Android 의존성이 없는 순수 로직이라
 * 단위 테스트로 그대로 검증한다.
 */

// ─────────────────────────── Cloudflare Workers AI (FLUX.1 schnell) ───────────────────────────

data class ImageEngineOption(val id: String, val label: String, val hint: String)

object CloudflareImageApi {
    const val KEY_ACCOUNT = "key_cf_account_id"
    const val KEY_TOKEN = "key_cf_api_token"
    const val MODEL = "@cf/black-forest-labs/flux-1-schnell"
    const val BASE = "https://api.cloudflare.com/client/v4/accounts"
    const val KEY_URL = "https://dash.cloudflare.com/"
    const val LABEL = "Cloudflare FLUX"
    const val MISSING_KEY_MESSAGE = "Cloudflare Workers AI(Account ID · API Token)가 필요해요"

    /** FLUX.1 schnell 권장 스텝 수 — 1.0.47 이미지 품질 보강: 4 → 8 (최대 8스텝, 디테일·질감 향상) */
    const val NUM_STEPS = 8
    const val DEFAULT_SIZE = 1024
    const val MIN_DIM = 512
    const val MAX_DIM = 1024

    val ASPECT_RATIOS: List<String> = listOf("1:1", "3:4", "4:3", "9:16", "16:9")

    fun validRatio(ratio: String?): String =
        ratio?.trim()?.takeIf { it in ASPECT_RATIOS } ?: "1:1"

    /**
     * aspectRatio 에 맞춘 width×height. 512~1024 범위, 8의 배수(FLUX 요구).
     * 1:1 → 1024x1024, 3:4 → 768x1024, 4:3 → 1024x768, 9:16 → 576x1024, 16:9 → 1024x576
     */
    fun size(ratio: String?): Pair<Int, Int> = when (validRatio(ratio)) {
        "3:4" -> 768 to 1024
        "4:3" -> 1024 to 768
        "9:16" -> 576 to 1024
        "16:9" -> 1024 to 576
        else -> 1024 to 1024
    }

    /** POST 주소. 계정 ID 는 경로에 들어간다. */
    fun endpoint(accountId: String): String =
        "$BASE/${accountId.trim()}/ai/run/$MODEL"

    /** {"prompt":"...", "num_steps":4, "width":.., "height":..} */
    fun requestJson(prompt: String, aspectRatio: String = "1:1"): String {
        val (w, h) = size(aspectRatio)
        return JSONObject()
            .put("prompt", prompt.trim())
            .put("num_steps", NUM_STEPS)
            .put("width", w.coerceIn(MIN_DIM, MAX_DIM))
            .put("height", h.coerceIn(MIN_DIM, MAX_DIM))
            .toString()
    }

    /** Base64 머리글(매직 바이트)로 이미지 MIME 판별 — PNG("iVBOR"), JPEG("/9j/"), WebP("UklGR") */
    fun mimeFromBase64(b64: String): String {
        val s = b64.trim().removePrefix("data:image/png;base64,").removePrefix("data:image/jpeg;base64,")
        return when {
            s.startsWith("/9j/") -> "image/jpeg"
            s.startsWith("iVBOR") -> "image/png"
            s.startsWith("UklGR") -> "image/webp"
            else -> "image/png"
        }
    }

    /** errors[0].message 등 Cloudflare 오류 본문에서 사람이 읽을 메시지를 꺼낸다. */
    fun errorDetail(body: String): String {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return body.trim().take(160)
        val arr = o.optJSONArray("errors")
        val msgs = mutableListOf<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i)?.optString("message").orEmpty().trim()
                if (m.isNotEmpty()) msgs += m
            }
        }
        if (msgs.isEmpty()) {
            val m = o.optString("message").trim().ifBlank { o.optString("detail").trim() }
            if (m.isNotEmpty()) msgs += m
        }
        return msgs.joinToString(" · ").ifBlank { body.trim().take(160) }
    }

    /**
     * 응답 파서: {"result":{"image":"<base64>"}, "success":true}
     * success=false 거나 이미지가 없으면 text 에 오류 사유를 담아 돌려준다.
     */
    fun parseResponse(body: String): NanoBananaResult {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull()
            ?: return NanoBananaResult(text = body.trim().take(160))
        val success = o.optBoolean("success", true)
        val raw = o.optJSONObject("result")?.optString("image").orEmpty().trim()
        val b64 = if (raw.startsWith("data:")) raw.substringAfter(',') else raw
        if (b64.isEmpty() || !success) {
            return NanoBananaResult(text = errorDetail(body))
        }
        return NanoBananaResult(imageB64 = b64, mime = mimeFromBase64(b64), modelUsed = MODEL)
    }

    /** HTTP 오류를 사람이 읽을 수 있는 안내 문장으로 바꾼다. */
    fun errorMessage(code: Int, body: String): String {
        val detail = errorDetail(body)
        return when (code) {
            400 -> "요청 오류: $detail"
            401, 403 -> "Cloudflare 인증 실패 — Account ID 와 Workers AI API Token 을 확인해 주세요. ($detail)"
            402, 429 -> "Cloudflare 무료 한도에 걸렸어요. 잠시 뒤 다시 시도해 주세요. ($detail)"
            404 -> "Cloudflare 모델 또는 계정 주소를 찾을 수 없음: $detail"
            in 500..599 -> "Cloudflare 서버 오류($code): $detail"
            else -> "Cloudflare 오류($code): $detail"
        }
    }
}

// ─────────────────────────── Pollinations Classic (키·가입 불필요) ───────────────────────────

object PollinationsApi {
    const val BASE = "https://image.pollinations.ai/prompt"
    const val LABEL = "Pollinations"
    const val FREE_LIMIT = "FREE_LIMIT"
    /** 1.0.29 — 한글을 못 알아듣는 기본 모델 대신 안정적인 Flux 를 고정하고 워터마크 로고를 끈다 */
    const val MODEL = "flux"
    const val NOLOGO = "true"
    /** 1.0.35 — URL 경로가 과해져 414·429가 나지 않도록 프롬프트를 안전하게 자르는 길이 */
    const val MAX_PROMPT_PATH_CHARS = 360
    /** 1.0.35 — 429/402 응답에 Retry-After 가 없을 때 1회 자동 재시도 기본 대기(초) */
    const val RETRY_DEFAULT_SECONDS = 4L
    /** 1.0.35 — 이 시간(초) 이하의 Retry-After 만 1회 자동 재시도한다 */
    const val RETRY_AUTO_MAX_SECONDS = 15L

    val ASPECT_RATIOS: List<String> = listOf("1:1", "3:4", "4:3", "9:16", "16:9")

    fun validRatio(ratio: String?): String =
        ratio?.trim()?.takeIf { it in ASPECT_RATIOS } ?: "1:1"

    /** 1.0.35 — 긴 프롬프트를 URL 경로에 안전한 길이로 자른다 (기본 360자) */
    fun clipPrompt(prompt: String): String {
        val p = prompt.trim()
        if (p.length <= MAX_PROMPT_PATH_CHARS) return p
        val cut = p.take(MAX_PROMPT_PATH_CHARS)
        // 1.0.52 — 묘사가 단어 중간에서 끊기지 않게 마지막 쉼표·마침표에서 자른다
        val at = cut.lastIndexOfAny(charArrayOf(',', '.', ';'))
        return if (at > MAX_PROMPT_PATH_CHARS * 2 / 3) cut.substring(0, at) else cut
    }

    /**
     * 1.0.35 — 429/402 무료 한도 응답에서 1회 자동 재시도할 대기 시간(ms).
     *  - Retry-After 가 없으면 기본 4초
     *  - 0..15초면 그 값(0은 1초), 그보다 길면 바로 안내하고 재시도하지 않는다(null)
     */
    fun autoRetryDelayMs(retryAfter: String?): Long? {
        val sec = retryAfterSeconds(retryAfter) ?: return RETRY_DEFAULT_SECONDS * 1000L
        return if (sec in 0..RETRY_AUTO_MAX_SECONDS) sec.coerceAtLeast(1L) * 1000L else null
    }

    /** 429 또는 402(FREE_LIMIT) 이고 대기가 짧아 1회 자동 재시도할 수 있으면 그 ms, 아니면 null */
    fun retryDelayFor(code: Int, body: String, retryAfter: String?): Long? {
        if (code != 429 && !isFreeLimit(code, body)) return null
        return autoRetryDelayMs(retryAfter)
    }

    /** Pollinations 비율별 크기: 1:1→768x768, 3:4→576x768, 4:3→768x576, 9:16→432x768, 16:9→768x432 */
    fun size(ratio: String?): Pair<Int, Int> = when (validRatio(ratio)) {
        "3:4" -> 576 to 768
        "4:3" -> 768 to 576
        "9:16" -> 432 to 768
        "16:9" -> 768 to 432
        else -> 768 to 768
    }

    /** 프롬프트를 경로용 URL 인코딩(공백은 %20) */
    fun encodePrompt(prompt: String): String =
        URLEncoder.encode(prompt.trim(), "UTF-8").replace("+", "%20")

    /**
     * GET https://image.pollinations.ai/prompt/{URLEncodedPrompt}?width={w}&height={h}&seed={randomSeed}&model=flux&nologo=true
     * 1.0.29 — `model=flux&nologo=true` 를 붙여 안정적인 Flux 모델로 고정하고 로고 워터마크를 없앤다.
     */
    fun endpoint(prompt: String, aspectRatio: String = "1:1", seed: Long = 1L): String {
        val (w, h) = size(aspectRatio)
        return "$BASE/${encodePrompt(clipPrompt(prompt))}?width=$w&height=$h&seed=$seed&model=$MODEL&nologo=$NOLOGO"
    }

    /** 402 FREE_LIMIT 응답의 Retry-After(초 또는 HTTP-date)를 초 단위로 해석한다. */
    fun retryAfterSeconds(header: String?): Long? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        raw.toLongOrNull()?.let { return it.coerceAtLeast(0) }
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        val t = runCatching { fmt.parse(raw)?.time }.getOrNull() ?: return null
        return ((t - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    }

    /** Retry-After 값을 "N초 뒤 / N분 뒤 / N시간 뒤 / 곧" 으로 바꾼다. */
    fun retryText(retryAfter: String?): String {
        val sec = retryAfterSeconds(retryAfter) ?: return "잠시 뒤"
        return when {
            sec <= 0 -> "곧"
            sec >= 3600 -> "${(sec + 3599) / 3600}시간 뒤"
            sec >= 60 -> "${(sec + 59) / 60}분 뒤"
            else -> "${sec}초 뒤"
        }
    }

    /** 402 이거나 본문에 FREE_LIMIT 이 있으면 무료 한도 초과 */
    fun isFreeLimit(code: Int, body: String): Boolean =
        code == 402 || body.contains(FREE_LIMIT, ignoreCase = true)

    /** 402 FREE_LIMIT 안내 문구 (Retry-After 값을 읽어 언제 다시 시도할지 알려 준다) */
    fun limitMessage(retryAfter: String? = null): String =
        "Pollinations 무료 한도(FREE_LIMIT)에 걸렸어요. ${retryText(retryAfter)} 다시 시도해 주세요."

    fun errorMessage(code: Int, body: String, retryAfter: String? = null): String = when {
        isFreeLimit(code, body) -> limitMessage(retryAfter)
        code == 429 -> "Pollinations 요청이 몰렸어요. ${retryText(retryAfter)} 다시 시도해 주세요."
        code == 400 -> "요청 오류: ${body.trim().take(160)}"
        code in 500..599 -> "Pollinations 서버 오류($code): ${body.trim().take(160)}"
        else -> "Pollinations 오류($code): ${body.trim().take(160)}"
    }

    /** Content-Type 헤더(우선) 또는 매직 바이트로 이미지 MIME 판별 */
    fun mimeOf(contentType: String?, bytes: ByteArray): String {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (ct.startsWith("image/")) return ct
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "image/jpeg"
        if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return "image/png"
        if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF") return "image/webp"
        return "image/jpeg"
    }
}

// ─────────────────────────── 1.0.29 — 한글 이미지 프롬프트 → 영어 프롬프트 ───────────────────────────

/**
 * 1.0.29 — 이미지 프롬프트 번역 도우미.
 *
 * Cloudflare FLUX · Pollinations 는 영어 전용 이미지 모델이라 "고양이 그려줘" 같은 한글을 그대로
 * 보내면 토큰을 못 알아듣고 엉뚱한 그림(사람 등)이 나온다.
 *  - [needsTranslation]: 한글 음절(가-힣) · 자모(ㄱ-ㅎ, ㅏ-ㅣ)가 섞여 있으면 true
 *  - [TRANSLATE_SYSTEM]: 채팅 AI 로 30~80단어 시각적 외형 묘사 영어 이미지·동영상 프롬프트를 만들 때 쓰는 시스템 지시문
 *  - [VISUAL_EXPANSIONS]: LLM 번역이 안 될 때 고유명사(블래키·피카츄 등)를 외형 묘사로 풀어 쓰는 폴백 사전
 *  - [cleanLlmPrompt]/[usableTranslation]: AI 응답에서 머리말·따옴표·코드블록을 걷어 내고 쓸 수 있는지 판별
 *  - [fallbackTranslate]: 채팅 AI 호출이 실패하거나 키가 없을 때의 기본 한글→영어 단어 치환 폴백
 */
object ImagePromptHelper {
    /** 1.0.47 — 이미지 품질 보강: 조명·구도·질감 디테일 키워드 추가 */
    const val QUALITY_SUFFIX = "sharp focus, rich fine texture, detailed materials, cinematic lighting, soft rim light, balanced rule-of-thirds composition, depth of field, volumetric atmosphere, 8k high detail, clear subject"
    const val DEFAULT_PROMPT = "a beautiful detailed illustration, $QUALITY_SUFFIX"
    /** 1.0.33 — 30~80단어 시각 묘사 확장 프롬프트를 담을 수 있게 600자로 확대 */
    const val MAX_PROMPT_CHARS = 1_400
    const val VIDEO_MOTION_SUFFIX = "smooth natural motion, gentle camera movement"

    /**
     * 1.0.33 — 시각적 외형 묘사 확장 시스템 지시문.
     * 블래키·피카츄 같은 고유명사·캐릭터·브랜드·사물은 일반 이미지/동영상 AI(Cloudflare FLUX·Pollinations·Agnes·Zhipu 등)가
     * 이름만으로는 알아듣지 못하므로, 실제 외형(체형·색상·무늬·장신구·표정·자세·배경)을 30~80단어 영어로 풀어 쓰게 한다.
     */
    const val TRANSLATE_SYSTEM = """You are an expert text-to-image/video prompt writer. Convert the user's Korean (or mixed Korean/English) request into ONE line of vivid, accurate English generation prompt, 30 to 80 words long, describing concrete VISUAL APPEARANCE instead of a literal translation.
Rules:
1. Never translate a proper noun (character, Pokemon, anime/game character, brand, product, landmark) by its name alone — generic image/video models such as Cloudflare FLUX, Pollinations, Agnes and Zhipu do not know the name. Unpack it into what it actually looks like: body shape and proportions, colors, patterns and markings, eyes, ears, accessories and clothing, expression, pose, environment and mood. You may keep the name as a hint, but always follow it with the full visual description.
2. Example: 블래키 -> Umbreon-like sleek black fox-like creature with long ears, glowing yellow circular rings on forehead, ears, legs and tail, crimson eyes, dark blue-black fur, standing in a moonlit forest, cinematic lighting, high detail
3. Keep the main subject exactly as requested and preserve every detail (number, color, style, mood, background, composition, motion/camera movement for video). Never replace the subject with something else.
4. Output ONLY the English prompt on a single line — no quotes, no explanation, no Korean, no prefix like "Prompt:".
5. Make the picture rich and beautiful: include lighting (cinematic, golden hour, soft rim light, dramatic glow), composition (close-up, wide shot, centered hero, dynamic angle), and texture/material detail (fluffy, glossy, brushed metal, wet reflections, intricate patterns).
6. The requested medium wins over rule 5: if the user asks for watercolor, flat icon, logo, pixel art, webtoon, sketch, sticker, 3D render or a photo, start with that medium and use only lighting and texture words that fit it. If no style is given, pick the one that suits the subject.
7. The first 300 characters must already contain the subject, its key traits, the action, the setting and the style, in that order of importance; put lighting and mood after that. Some engines cut the rest.
8. State counts, positions and relations explicitly ("two cats, the left one white, the right one black"; "the astronaut is riding the horse"). Say what IS in the picture instead of what is not: turn "no people" into "an empty street".
9. If letters must appear in the picture, keep them exactly as given inside double quotes, even when they are Korean, and say where they are placed.
10. If the input has [이전 이미지] and [수정 지시], write ONE prompt for the complete final picture: keep every subject and detail of the previous picture and apply only the requested change."""

    /** 동영상용 — 같은 외형 묘사 규칙에 자연스러운 움직임·카메라 무브를 한 줄 안에 덧붙이게 한다 */
    const val VIDEO_TRANSLATE_SYSTEM = TRANSLATE_SYSTEM +
        "\n11. This is for a short VIDEO of a single continuous shot: choose ONE main action that can really happen within a few seconds, say how it begins and ends, and never list several scenes or cuts. Keep the subject's look constant.\n12. For the VIDEO also describe natural motion and camera movement (for example slow pan, wind in fur, drifting clouds, flowing water) inside the same single line."

    /** 1.0.33 — 고유명사를 실제 외형 묘사로 풀어 쓰는 폴백 시각 사전 (LLM 번역 실패 시에도 일반 엔진에 외형이 전달된다) */
    val VISUAL_EXPANSIONS: List<Pair<String, String>> = listOf(
        "블래키" to "Umbreon-like sleek black fox-like creature with long ears, glowing yellow circular rings on forehead, ears, legs and tail, crimson eyes, dark blue-black fur",
        "블랙키" to "Umbreon-like sleek black fox-like creature with long ears, glowing yellow circular rings on forehead, ears, legs and tail, crimson eyes, dark blue-black fur",
        "umbreon" to "Umbreon-like sleek black fox-like creature with long ears, glowing yellow circular rings on forehead, ears, legs and tail, crimson eyes, dark blue-black fur",
        "피카츄" to "Pikachu-like small chubby yellow mouse creature with red circular cheeks, long ears with black tips, lightning-bolt tail, brown stripes on back, cheerful expression",
        "pikachu" to "Pikachu-like small chubby yellow mouse creature with red circular cheeks, long ears with black tips, lightning-bolt tail, brown stripes on back, cheerful expression",
        "리자몽" to "Charizard-like large orange bipedal dragon with cream belly, big wings with teal undersides, horned head, long flame-tipped tail, fierce expression",
        "이상해씨" to "Bulbasaur-like small teal quadruped creature with darker teal spots, large red eyes, and a green plant bulb on its back",
        "꼬부기" to "Squirtle-like small light-blue bipedal turtle creature with brown shell, curled tail, big dark eyes, cheerful expression",
        "잠만보" to "Snorlax-like huge round dark-teal and cream sleeping creature with closed eyes, small fangs and a big belly",
        "푸린" to "Jigglypuff-like small round pink creature with large teal eyes, pointed cat-like ears and a curl of fur on its forehead",
        "뮤츠" to "Mewtwo-like tall pale-lavender humanoid feline creature with purple eyes and a long purple tail",
    ).sortedByDescending { it.first.length }

    /** 텍스트 안의 고유명사(한글·영문)를 시각적 외형 묘사로 풀어쓴다. 모르는 이름은 그대로 둔다. */
    fun expandProperNouns(text: String): String {
        if (text.isBlank()) return text
        var s = text
        VISUAL_EXPANSIONS.forEach { (name, desc) ->
            s = if (name.any { it in '가'..'힣' }) {
                s.replace(name, " $desc ")
            } else {
                Regex("(?i)(?<![A-Za-z])${Regex.escape(name)}(?![A-Za-z])").replace(s) { " $desc " }
            }
        }
        return SPACES.replace(s, " ").trim()
    }

    /** 한글 음절/자모 포함 여부 */
    fun needsTranslation(prompt: String): Boolean = prompt.replace(Regex("\"[^\"]{1,40}\""), "").any { ch ->
        ch in '가'..'힣' || ch in 'ㄱ'..'ㅎ' || ch in 'ㅏ'..'ㅣ'
    }

    /**
     * 채팅 AI 번역이 안 될 때 쓰는 기본 한글→영어 단어 치환표.
     * 긴 단어가 먼저 바뀌도록 길이 내림차순으로 정리한다(예: 우주복 → spacesuit 가 우주 → space 보다 먼저).
     */
    val DICTIONARY: List<Pair<String, String>> = listOf(
        "블래키" to "umbreon pokemon", "포켓몬" to "pokemon", "피카츄" to "pikachu",
        "우주복" to "spacesuit", "우주인" to "astronaut", "우주" to "outer space",
        "고양이" to "cat", "강아지" to "dog", "드래곤" to "dragon", "공룡" to "dinosaur",
        "자동차" to "car", "비행기" to "airplane", "오토바이" to "motorcycle", "자전거" to "bicycle",
        "로봇" to "robot", "사람" to "person", "여자" to "woman", "남자" to "man",
        "소녀" to "girl", "소년" to "boy", "기사" to "knight", "공주" to "princess",
        "마법사" to "wizard", "외계인" to "alien", "유령" to "ghost", "좀비" to "zombie",
        "해적" to "pirate", "닌자" to "ninja", "사무라이" to "samurai", "왕" to "king",
        "바다" to "ocean", "산" to "mountain", "숲" to "forest", "도시" to "city",
        "하늘" to "sky", "구름" to "cloud", "별" to "stars", "달" to "moon", "해" to "sun",
        "꽃" to "flower", "나무" to "tree", "집" to "house", "성" to "castle", "학교" to "school",
        "고래" to "whale", "상어" to "shark", "사자" to "lion", "호랑이" to "tiger", "곰" to "bear",
        "토끼" to "rabbit", "여우" to "fox", "늑대" to "wolf", "판다" to "panda", "펭귄" to "penguin",
        "새" to "bird", "물고기" to "fish", "거북이" to "turtle", "뱀" to "snake",
        "말" to "horse", "돼지" to "pig", "양" to "sheep", "원숭이" to "monkey", "햄스터" to "hamster",
        "개" to "dog", "용" to "dragon", "음식" to "food", "피자" to "pizza", "케이크" to "cake",
        "커피" to "coffee", "물" to "water", "불" to "fire", "얼음" to "ice", "눈" to "snow",
        "비" to "rain", "기차" to "train", "배" to "ship", "비행" to "flight", "탱크" to "tank",
        "검" to "sword", "방패" to "shield", "왕관" to "crown", "책" to "book",
        "컴퓨터" to "computer", "핸드폰" to "smartphone", "음악" to "music", "피아노" to "piano",
        "기타" to "guitar", "축구" to "soccer", "농구" to "basketball", "야구" to "baseball",
        "귀여운" to "cute", "멋진" to "cool", "빨간" to "red", "파란" to "blue", "초록" to "green",
        "노란" to "yellow", "검은" to "black", "하얀" to "white", "분홍" to "pink", "보라" to "purple",
        "금색" to "golden", "네온" to "neon", "미래" to "futuristic", "고대" to "ancient",
        // 1.0.35 — 연결 동사·수식어: "우주복 입은 고양이" → "wearing spacesuit cat" 처럼 의미 관계를 살린다
        "입은" to "wearing", "입고" to "wearing", "쓴" to "wearing", "씌워" to "wearing", "씌우" to "wearing",
        "신은" to "wearing", "신고" to "wearing", "들고" to "holding", "타고" to "riding",
        "모자" to "hat", "배경" to "background", "노을" to "sunset", "밤" to "night", "우산" to "umbrella",
        "안경" to "glasses", "날개" to "wings", "리본" to "ribbon", "목도리" to "scarf", "장갑" to "gloves",
    ).sortedByDescending { it.first.length }

    /** 요청 문장에서 걷어 낼 말: "그려줘" · "만들어줘" 같은 부탁 표현과 "이미지/그림/사진" */
    private val REQUEST_WORDS = Regex("(그려\\s*줘|그려\\s*주세요|그려\\s*줄래|그려|만들어\\s*줘|만들어\\s*주세요|만들어\\s*줄래|만들어|생성해\\s*줘|생성해\\s*주세요|생성해|보여\\s*줘|보여줘|해\\s*줘|해줘|줄래|부탁해)")
    private val IMAGE_WORDS = Regex("(이미지|그림|사진|일러스트|짤)")
    private val HANGUL_RUN = Regex("[가-힣ㄱ-ㅎㅏ-ㅣ]+")
    private val BRACKETS = Regex("[\\[\\]{}<>]+")
    private val SPACES = Regex("\\s+")
    private val PROMPT_PREFIX = Regex("^(english\\s+)?(image\\s+)?(prompt|translation|output)\\s*[:\\-]\\s*", RegexOption.IGNORE_CASE)

    /**
     * 채팅 AI 호출이 실패했거나 키가 없을 때의 폴백 정리.
     *  1) "그려줘/만들어줘/이미지/그림" 같은 요청 표현 제거
     *  2) 고유명사(블래키 등)는 시각적 외형 묘사로 먼저 풀어쓴다 (VISUAL_EXPANSIONS)
     *  3) 기본 단어 치환표로 고양이→cat, 강아지→dog 등 치환
     *  4) 아직 남은 한글은 영어 전용 모델에 방해만 되므로 제거
     *  결과가 비면 기본 영어 프롬프트를 돌려준다. [forVideo] 면 움직임·카메라 무브 문구를 덧붙인다.
     */
    fun fallbackTranslate(prompt: String, forVideo: Boolean = false): String {
        val raw = prompt.trim()
        if (raw.isEmpty()) return if (forVideo) "$DEFAULT_PROMPT, $VIDEO_MOTION_SUFFIX" else DEFAULT_PROMPT
        var s = REQUEST_WORDS.replace(raw, " ")
        s = IMAGE_WORDS.replace(s, " ")
        s = expandProperNouns(s)
        DICTIONARY.forEach { (ko, en) -> s = s.replace(ko, " $en ") }
        s = HANGUL_RUN.replace(s, " ")
        // 1.0.35 — 후속 수정 블록([이전 이미지]·[수정 지시])의 괄호가 남지 않게 정리
        s = BRACKETS.replace(s, " ")
        s = SPACES.replace(s, " ").trim()
        s = s.trim(',', '.', '!', '?', '~', '-', '_', ' ')
        if (s.isBlank() || s.none { it.isLetter() }) return if (forVideo) "$DEFAULT_PROMPT, $VIDEO_MOTION_SUFFIX" else DEFAULT_PROMPT
        val base = "$s, $QUALITY_SUFFIX"
        return if (forVideo) "$base, $VIDEO_MOTION_SUFFIX" else base
    }

    /** AI 응답 한 줄에서 코드블록·머리말·따옴표를 걷어 낸다 */
    fun cleanLlmPrompt(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        s = s.replace("```", " ")
        val firstLine = s.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        s = PROMPT_PREFIX.replace(firstLine, "").trim()
        s = s.trim('"', '\'', '“', '”', '‘', '’', '`').trim()
        s = SPACES.replace(s, " ").trim()
        if (s.length > MAX_PROMPT_CHARS) s = s.substring(0, MAX_PROMPT_CHARS).trim()
        return s
    }

    /** AI 응답을 이미지 프롬프트로 쓸 수 있으면 정리한 값을, 아니면 null 을 돌려준다 */
    fun usableTranslation(raw: String): String? {
        val c = cleanLlmPrompt(raw)
        return c.takeIf { it.isNotBlank() && !needsTranslation(it) && it.any { ch -> ch.isLetter() } }
    }

    /** 1.0.52 — 짧은 영어 요청("a cat")도 묘사를 풍부하게 해 줄 필요가 있는가 */
    fun isThin(prompt: String): Boolean = prompt.trim().split(SPACES).size < 12

    /** 사진을 직접 고칠 수 있는 엔진(나노바나나)에는 그림 묘사가 아니라 **편집 지시**를 준다 */
    fun editInstruction(request: String): String {
        val ask = request.substringAfter("[수정 지시]", request).trim()
        return "Edit the attached image. Requested change (Korean): $ask\n" +
            "Apply only this change. Keep the same subject identity, face, pose, composition, colors, lighting and art style everywhere else, and blend the edit naturally."
    }
}

// ─────────────────────────── 통합 이미지 라우팅 (자동 폴백) ───────────────────────────

object ImageRouting {
    const val AUTO = "auto"
    const val NANO = "nano"
    const val CLOUDFLARE = "cloudflare"
    const val POLLINATIONS = "pollinations"

    const val NANO_LABEL = "나노바나나"

    /** 이미지 엔진 선택 옵션 (Settings · ImageScreen 공용) */
    val OPTIONS: List<ImageEngineOption> = listOf(
        ImageEngineOption(AUTO, "자동 (나노바나나 → Cloudflare → Pollinations)", "Gemini 키가 없거나 한도(429)면 무료 엔진으로 자동 폴백"),
        ImageEngineOption(NANO, "나노바나나 (Gemini)", "Google Gemini 이미지 모델 — 실패 시 무료 엔진으로 자동 폴백"),
        ImageEngineOption(CLOUDFLARE, "Cloudflare FLUX (무료 ~170장/일)", "Workers AI flux-1-schnell · 하루 무료 뉴런 한도"),
        ImageEngineOption(POLLINATIONS, "Pollinations (키 없이 무료)", "가입·키 없이 바로 생성"),
    )

    fun validEngine(id: String?): String =
        id?.trim()?.takeIf { v -> OPTIONS.any { it.id == v } } ?: AUTO

    /** 화면에 보여 줄 짧은 엔진 이름 (자동 | 나노바나나 | Cloudflare FLUX | Pollinations) */
    fun engineLabel(id: String?): String = when (validEngine(id)) {
        NANO -> NANO_LABEL
        CLOUDFLARE -> CloudflareImageApi.LABEL
        POLLINATIONS -> PollinationsApi.LABEL
        else -> "자동"
    }

    /** 옵션 전체 라벨 (예: "Cloudflare FLUX (무료 ~170장/일)") */
    fun optionLabel(id: String?): String =
        OPTIONS.firstOrNull { it.id == validEngine(id) }?.label ?: OPTIONS.first().label

    /** 저장 파일 이름 접두사 */
    fun filePrefix(engine: String?): String = when (validEngine(engine)) {
        NANO -> NANO_LABEL
        CLOUDFLARE -> "Cloudflare"
        POLLINATIONS -> "Pollinations"
        else -> NANO_LABEL
    }

    /**
     * 실행 순서.
     * - 자동 · 나노바나나: (Gemini 키 있으면) 나노바나나 → (Cloudflare 키 있으면) Cloudflare FLUX → Pollinations(키 없이 무료)
     * - Cloudflare: (Cloudflare 키 있으면) Cloudflare FLUX → Pollinations
     * - Pollinations: Pollinations
     */
    fun plan(engine: String?, hasGemini: Boolean, hasCloudflare: Boolean): List<String> {
        val steps = mutableListOf<String>()
        when (validEngine(engine)) {
            CLOUDFLARE -> {
                if (hasCloudflare) steps += CLOUDFLARE
                steps += POLLINATIONS
            }
            POLLINATIONS -> steps += POLLINATIONS
            else -> { // AUTO · NANO
                if (hasGemini) steps += NANO
                if (hasCloudflare) steps += CLOUDFLARE
                steps += POLLINATIONS
            }
        }
        return steps
    }

    /**
     * 나노바나나 실패를 무료 엔진 폴백으로 넘길지.
     * 키 없음·네트워크 오류(code null), 429(무료 티어 limit:0 포함), 인증/한도/쿼터/서버 오류면 true.
     */
    fun shouldFallbackFromNano(code: Int?, body: String = ""): Boolean {
        if (code == null) return true
        if (code == 429 || code == 401 || code == 403 || code == 404 || code == 408 || code in 500..599) return true
        val l = body.lowercase(Locale.US)
        return l.contains("resource_exhausted") || l.contains("quota") ||
            l.contains("limit\": 0") || l.contains("limit: 0") || l.contains("limit\":0") ||
            l.contains("api_key_invalid") || l.contains("api key not valid") || l.contains("invalid api key") ||
            l.contains("rate limit") || l.contains("exceeded")
    }

    /** Gemini 429 본문이 "무료 티어 한도 0" 인지 (limit: 0 · RESOURCE_EXHAUSTED) */
    fun isFreeTierLimitZero(code: Int, body: String): Boolean {
        if (code != 429) return false
        val l = body.lowercase(Locale.US)
        return (l.contains("limit\": 0") || l.contains("limit: 0") || l.contains("limit\":0") || l.contains("limit:0")) &&
            (l.contains("resource_exhausted") || l.contains("quota") || l.contains("exceeded"))
    }

    /** Cloudflare 실패 시 Pollinations 로 넘어갈지 — 키 없음·한도·인증·서버·네트워크·기타 모두 폴백 */
    fun shouldFallbackFromCloudflare(code: Int?): Boolean = true

    /**
     * 1.0.35 — 어떤 단계가 어떤 예외(일반 IOException·네트워크 오류 포함)로 실패해도
     * 다음 엔진이 남아 있으면 그 엔진으로 폴백한다. 마지막 단계면 null.
     */
    fun nextOnFailure(plan: List<String>, index: Int): String? = plan.getOrNull(index + 1)
}

/** 통합 라우팅 결과 (어느 엔진으로 만들었는지 포함) */
data class ImageGenResult(
    val imageB64: String,
    val mime: String = "image/png",
    val engine: String = ImageRouting.NANO,
    val engineLabel: String = ImageRouting.NANO_LABEL,
    val modelUsed: String = "",
    val text: String = "",
    val note: String = "",
)

// ─────────────────────────── 실제 HTTP 호출 ───────────────────────────

/** Cloudflare Workers AI(FLUX.1 schnell) · Pollinations Classic 실제 HTTP 호출 */
class FreeImageClient(private val app: NexusApp) {
    private val http: OkHttpClient get() = app.http
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun accountId(): String = app.secure.get(CloudflareImageApi.KEY_ACCOUNT).orEmpty().trim()
    fun apiToken(): String = app.secure.get(CloudflareImageApi.KEY_TOKEN).orEmpty().trim()
    fun hasCloudflareAccount(): Boolean = accountId().isNotEmpty()
    fun hasCloudflareToken(): Boolean = apiToken().isNotEmpty()
    fun hasCloudflare(): Boolean = hasCloudflareAccount() && hasCloudflareToken()

    /** Cloudflare Workers AI FLUX.1 schnell 로 이미지 생성 */
    suspend fun generateCloudflare(prompt: String, aspectRatio: String = "1:1"): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        val acc = accountId()
        val tok = apiToken()
        if (acc.isEmpty() || tok.isEmpty()) {
            throw IOException("${CloudflareImageApi.MISSING_KEY_MESSAGE}. 설정의 Cloudflare Workers AI 칸에서 연결해 주세요.")
        }
        val request = Request.Builder()
            .url(CloudflareImageApi.endpoint(acc))
            .header("Authorization", "Bearer $tok")
            .header("Content-Type", "application/json")
            .post(CloudflareImageApi.requestJson(prompt, aspectRatio).toRequestBody(jsonType))
            .build()
        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw IOException("Cloudflare 연결 실패: ${e.message}")
        }
        val text = resp.use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException(CloudflareImageApi.errorMessage(r.code, t))
            t
        }
        val parsed = CloudflareImageApi.parseResponse(text)
        if (parsed.imageB64.isBlank()) {
            throw IOException("Cloudflare 이미지를 받지 못했어요: ${parsed.text.ifBlank { "이미지가 응답에 없어요" }.take(200)}")
        }
        return ImageGenResult(
            imageB64 = parsed.imageB64,
            mime = parsed.mime,
            engine = ImageRouting.CLOUDFLARE,
            engineLabel = CloudflareImageApi.LABEL,
            modelUsed = CloudflareImageApi.MODEL,
            text = parsed.text,
        )
    }

    /** Pollinations Classic (키·가입 불필요) 으로 이미지 생성 */
    suspend fun generatePollinations(
        prompt: String,
        aspectRatio: String = "1:1",
        seed: Long = Random.nextLong(1L, 1_000_000_000L),
    ): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        // 1.0.35 — 프롬프트가 길면 URL 경로가 과해지므로 360자로 안전하게 자른다
        val safePrompt = PollinationsApi.clipPrompt(prompt)
        var attempt = 0
        while (true) {
            val request = Request.Builder()
                .url(PollinationsApi.endpoint(safePrompt, aspectRatio, seed))
                .header("Accept", "image/*")
                .get()
                .build()
            val resp = try {
                http.newCall(request).await()
            } catch (e: IOException) {
                throw IOException("Pollinations 연결 실패: ${e.message}")
            }
            if (!resp.isSuccessful) {
                val code = resp.code
                val retryAfter = resp.header("Retry-After")
                val body = resp.use { r -> r.body?.string().orEmpty() }
                // 1.0.35 — 429/402(FREE_LIMIT)는 Retry-After가 짧으면(15초 이하, 없으면 4초) 1회 자동 재시도
                if (attempt == 0) {
                    val waitMs = PollinationsApi.retryDelayFor(code, body, retryAfter)
                    if (waitMs != null) {
                        attempt++
                        delay(waitMs)
                        continue
                    }
                }
                throw IOException(PollinationsApi.errorMessage(code, body, retryAfter))
            }
            val (bytes, contentType) = resp.use { r ->
                val b = r.body?.bytes() ?: ByteArray(0)
                b to r.header("Content-Type")
            }
            if (bytes.isEmpty()) throw IOException("Pollinations 이미지를 받지 못했어요: 빈 응답")
            val mime = PollinationsApi.mimeOf(contentType, bytes)
            return ImageGenResult(
                imageB64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                mime = mime,
                engine = ImageRouting.POLLINATIONS,
                engineLabel = PollinationsApi.LABEL,
                modelUsed = "pollinations-classic",
            )
        }
    }
}

// ─────────────────────────── 통합 라우터: 자동 (나노바나나 → Cloudflare → Pollinations) ───────────────────────────

/**
 * 이미지 생성 통합 진입점. ImageScreen · 채팅 generate_image 모두 이걸 쓴다.
 * 자동/나노바나나 선택 시 Gemini 키가 없거나 429(무료 티어 limit:0) 등으로 실패하면
 * Cloudflare 키가 있으면 Cloudflare FLUX → 없거나 실패하면 Pollinations Classic 으로 자동 폴백해
 * 이미지가 반드시 나오게 한다.
 */
class ImageRouter(
    private val app: NexusApp,
    private val nano: NanoBananaClient = NanoBananaClient(app),
) {
    private val free = FreeImageClient(app)

    companion object {
        /** 1.0.29 — 한글 프롬프트 번역을 기다리는 최대 시간. 넘기면 기본 단어 치환 폴백으로 바로 간다. */
        const val TRANSLATE_TIMEOUT_MS = 15_000L
    }

    fun hasGemini(): Boolean = nano.hasKey()
    fun hasCloudflare(): Boolean = free.hasCloudflare()

    /** 어떤 키도 없이도 Pollinations 로 만들 수 있으니 항상 사용 가능 */
    fun available(): Boolean = true

    /**
     * 1.0.29 — 한글이 섞인 이미지 프롬프트를 영어 이미지 생성 프롬프트로 바꾼다.
     *  - 한글이 없으면 그대로 돌려준다.
     *  - 한글이 있으면 현재 설정된 채팅 AI 모델(app.router)로 1줄짜리 구체적 영어 프롬프트로 번역한다.
     *  - 호출이 실패하거나 키가 없거나 시간이 넘으면 기본 한글→영어 단어 치환 폴백을 쓴다.
     */
    suspend fun translatePromptIfNeeded(prompt: String): String {
        val p = prompt.trim()
        if (p.isEmpty()) return p
        if (!ImagePromptHelper.needsTranslation(p)) return (if (ImagePromptHelper.isThin(p)) translateWithChatAi(p) else null) ?: ImagePromptHelper.expandProperNouns(p)
        return translateWithChatAi(p) ?: ImagePromptHelper.fallbackTranslate(p)
    }

    /**
     * 1.0.33 — 동영상(Agnes·Zhipu) 프롬프트를 시각적 외형 묘사가 담긴 한 줄 영어로 변환한다.
     * 한글·고유명사가 있으면 채팅 AI 로 30~80단어 외형 묘사를 만들고, 실패하면 외형 사전 폴백을 쓴다.
     */
    suspend fun translateForVideo(prompt: String): String {
        val p = prompt.trim()
        if (p.isEmpty()) return p
        if (!ImagePromptHelper.needsTranslation(p)) return (if (ImagePromptHelper.isThin(p)) translateWithChatAi(p, forVideo = true) else null) ?: ImagePromptHelper.expandProperNouns(p)
        return translateWithChatAi(p, forVideo = true) ?: ImagePromptHelper.fallbackTranslate(p, forVideo = true)
    }

    /** 채팅 AI 로 영어 이미지·동영상 프롬프트를 만든다. 실패하면 null (취소는 그대로 전파) */
    private suspend fun translateWithChatAi(prompt: String, forVideo: Boolean = false): String? {
        return try {
            val raw = withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) {
                // 1.0.52 — 앞 모델이 3초 안에 못 주면 다음 모델도 함께 부른다. 번역이 늦어 단어 치환으로 떨어지면 그림이 엉뚱해진다
                app.router.complete(hedgeAfterMs = 3_000L, attemptTimeoutMs = TRANSLATE_TIMEOUT_MS, domain = com.nexus.agent.ai.TaskDomain.WRITING) { _ ->
                    LlmRequest(
                        system = if (forVideo) ImagePromptHelper.VIDEO_TRANSLATE_SYSTEM else ImagePromptHelper.TRANSLATE_SYSTEM,
                        user = prompt,
                        json = false,
                        temperature = 0.2,
                        maxTokens = 700,
                    )
                }.text
            }
            raw?.let { ImagePromptHelper.usableTranslation(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    suspend fun generate(
        prompt: String,
        aspectRatio: String = "1:1",
        model: String = nano.selectedModel(),
        refImages: List<String> = emptyList(),
        engine: String = runCatching { app.settings.imageEngine }.getOrDefault(ImageRouting.AUTO),
    ): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        // 1.0.29 — 한글이 섞여 있으면 엔진 호출 전에 영어 프롬프트로 바꾼다 (고양이 → cat)
        // 1.0.52 — 필요한 엔진에서만 한 번 번역한다 (사진 편집은 번역 없이 편집 지시를 바로 준다)
        var english: String? = null
        suspend fun englishPrompt(): String {
            english?.let { return it }
            val effectivePrompt = translatePromptIfNeeded(prompt)
            return effectivePrompt.also { english = it }
        }
        val chosen = ImageRouting.validEngine(engine)
        val plan = ImageRouting.plan(chosen, hasGemini(), hasCloudflare())
        val notes = mutableListOf<String>()

        if ((chosen == ImageRouting.AUTO || chosen == ImageRouting.NANO) && ImageRouting.NANO !in plan) {
            notes += "Gemini 키가 없어 무료 엔진으로 넘어갔어요."
        }
        if (chosen == ImageRouting.CLOUDFLARE && ImageRouting.CLOUDFLARE !in plan) {
            notes += "Cloudflare 키가 없어 Pollinations로 만들었어요."
        }

        var lastError = "이미지를 만들지 못했어요"
        for ((idx, step) in plan.withIndex()) {
            // 1.0.35 — 다음 엔진이 남아 있으면 어떤 예외든 그 엔진으로 폴백한다
            val next = ImageRouting.nextOnFailure(plan, idx)
            try {
                val res: ImageGenResult = when (step) {
                    ImageRouting.NANO -> {
                        val r = nano.generateImage(if (refImages.isNotEmpty()) ImagePromptHelper.editInstruction(prompt) else englishPrompt(), aspectRatio, model, refImages)
                        ImageGenResult(
                            imageB64 = r.imageB64,
                            mime = r.mime,
                            engine = ImageRouting.NANO,
                            engineLabel = ImageRouting.NANO_LABEL,
                            modelUsed = r.modelUsed.ifBlank { model },
                            text = r.text,
                        )
                    }
                    ImageRouting.CLOUDFLARE -> free.generateCloudflare(englishPrompt(), aspectRatio)
                    else -> free.generatePollinations(englishPrompt(), aspectRatio)
                }
                var note = notes.joinToString(" ")
                if (refImages.isNotEmpty() && step != ImageRouting.NANO) {
                    note = (note + " 참고 이미지 편집은 나노바나나에서만 돼서 글로 새로 만들었어요.").trim()
                }
                return res.copy(note = note.trim())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                // 1.0.35 — 나노바나나가 NanoBananaException이 아닌 일반 IOException·네트워크 예외를 던져도
                // 다음 엔진이 남아 있으면 항상 다음 엔진으로 폴백한다 (예전에는 canFallback=false 로 바로 실패했음)
                if (next == null) {
                    throw IOException(if (plan.size > 1) "이미지를 만들지 못했어요: $lastError" else lastError)
                }
                notes += when (step) {
                    ImageRouting.NANO -> "나노바나나가 실패해서(${shortReason(e)}) ${ImageRouting.engineLabel(next)}로 대신 만들었어요."
                    ImageRouting.CLOUDFLARE -> "Cloudflare FLUX가 실패해서 Pollinations로 대신 만들었어요."
                    else -> ""
                }
            }
        }
        throw IOException("이미지를 만들지 못했어요: $lastError")
    }

    private fun shortReason(e: Exception): String {
        val m = e.message.orEmpty().trim()
        return when {
            m.contains("429") || m.contains("한도") -> "한도 초과"
            m.contains("키") -> "키 없음/인증 실패"
            m.isBlank() -> e.javaClass.simpleName
            else -> m.replace("\n", " ").take(42)
        }
    }
}
