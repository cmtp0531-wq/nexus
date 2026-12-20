package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ImageRouter
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/**
 * 1.0.33 — 동영상 생성 라우터 (Agnes 우선 → 503·실패·키 없음 시 무료 Zhipu CogVideoX-Flash 자동 폴백).
 *
 * [VideoRouting] 은 Android 의존성이 없는 순수 로직이라 단위 테스트로 그대로 검증한다.
 */

data class VideoEngineOption(val id: String, val label: String, val hint: String)

object VideoRouting {
    const val AUTO = "auto"
    const val AGNES = "agnes"
    const val ZHIPU = "zhipu"

    const val AUTO_LABEL = "자동 폴백"
    const val AGNES_ONLY_LABEL = "Agnes만"
    const val ZHIPU_ONLY_LABEL = "Zhipu만"
    const val AGNES_LABEL = "Agnes AI"
    const val ZHIPU_LABEL = "Zhipu CogVideoX-Flash"

    /** Agnes 503 재시도 끝에 실패하고 Zhipu 키가 있을 때 안내 */
    const val AGNES_CONGESTED_FALLBACK_MESSAGE = "Agnes 대기열 혼잡(503)으로 무료 Zhipu CogVideoX-Flash로 전환 생성합니다."

    /** Agnes 503 인데 Zhipu 키도 없을 때 안내 */
    const val AGNES_CONGESTED_NO_KEY_MESSAGE =
        "현재 Agnes 무료 대기열이 꽉 찼습니다(503). 잠시 후 다시 시도하거나 설정에서 무료 Zhipu 키를 넣으면 자동 폴백됩니다."

    const val AGNES_FAILED_FALLBACK_MESSAGE = "Agnes 생성에 실패해 무료 Zhipu CogVideoX-Flash로 전환 생성합니다."
    const val NO_AGNES_KEY_FALLBACK_MESSAGE = "Agnes 키가 없어 무료 Zhipu CogVideoX-Flash로 생성합니다."
    const val NO_KEY_MESSAGE = "동영상 API 키가 없어요. 설정에서 Agnes API 키 또는 무료 Zhipu CogVideoX-Flash 키를 넣어 주세요."
    const val NO_ZHIPU_KEY_MESSAGE = "Zhipu API 키가 없어요. 설정의 Zhipu CogVideoX-Flash(무료 폴백) 칸에 키를 넣어 주세요."

    /** 동영상 엔진 선택 옵션 (설정 카드 · 동영상 탭 공용) */
    val OPTIONS: List<VideoEngineOption> = listOf(
        VideoEngineOption(AUTO, AUTO_LABEL, "Agnes 우선 → 503·실패·키 없음이면 무료 Zhipu CogVideoX-Flash로 자동 전환"),
        VideoEngineOption(AGNES, AGNES_ONLY_LABEL, "Agnes AI(agnes-video-2.5-flash)만 사용 · 503이면 자동 재시도 후 실패"),
        VideoEngineOption(ZHIPU, ZHIPU_ONLY_LABEL, "Zhipu CogVideoX-Flash(무료)만 사용"),
    )

    fun validEngine(id: String?): String =
        id?.trim()?.lowercase()?.takeIf { v -> OPTIONS.any { it.id == v } } ?: AUTO

    /** 화면에 보여 줄 엔진 이름 */
    fun engineLabel(id: String?): String = when (validEngine(id)) {
        AGNES -> AGNES_LABEL
        ZHIPU -> ZHIPU_LABEL
        else -> AUTO_LABEL
    }

    /** 옵션 전체 라벨 (자동 폴백 | Agnes만 | Zhipu만) */
    fun optionLabel(id: String?): String =
        OPTIONS.firstOrNull { it.id == validEngine(id) }?.label ?: OPTIONS.first().label

    fun optionHint(id: String?): String =
        OPTIONS.firstOrNull { it.id == validEngine(id) }?.hint ?: OPTIONS.first().hint

    /**
     * 실행 순서.
     * - auto: (Agnes 키 있으면) Agnes → (Zhipu 키 있으면) Zhipu
     * - agnes: Agnes 키가 있을 때만 [Agnes]
     * - zhipu: Zhipu 키가 있을 때만 [Zhipu]
     */
    fun plan(engine: String?, hasAgnes: Boolean, hasZhipu: Boolean): List<String> =
        when (validEngine(engine)) {
            AGNES -> if (hasAgnes) listOf(AGNES) else emptyList()
            ZHIPU -> if (hasZhipu) listOf(ZHIPU) else emptyList()
            else -> buildList {
                if (hasAgnes) add(AGNES)
                if (hasZhipu) add(ZHIPU)
            }
        }

    /** 자동 폴백(auto)에서 Agnes 실패 후 Zhipu 로 넘어갈지 — Agnes만 선택 시에는 폴백하지 않는다 */
    fun shouldFallbackToZhipu(engine: String?, hasZhipu: Boolean): Boolean =
        validEngine(engine) == AUTO && hasZhipu

    /** Agnes 대기열 혼잡(503) 안내 — Zhipu 키 유무에 따라 폴백 안내 또는 키 안내 */
    fun congestionMessage(hasZhipu: Boolean): String =
        if (hasZhipu) AGNES_CONGESTED_FALLBACK_MESSAGE else AGNES_CONGESTED_NO_KEY_MESSAGE

    /** 자동 폴백에서 Zhipu 로 넘어갈 때의 안내 문구 */
    fun fallbackMessage(congested: Boolean, hasAgnesKey: Boolean = true): String = when {
        congested -> AGNES_CONGESTED_FALLBACK_MESSAGE
        !hasAgnesKey -> NO_AGNES_KEY_FALLBACK_MESSAGE
        else -> AGNES_FAILED_FALLBACK_MESSAGE
    }
}

/** 동영상 생성 결과 */
data class VideoGenOutput(
    val file: File,
    val engine: String,
    val engineLabel: String,
    val note: String = "",
)

/**
 * 동영상 생성 통합 진입점. 동영상 탭([com.nexus.agent.ui.VideoScreen])과 채팅 make_video 도구가 이걸 쓴다.
 * - auto(기본): Agnes AI 우선 → 503 재시도 끝에도 실패(또는 다른 실패·키 없음)하고 Zhipu 키가 있으면 자동 폴백
 * - agnes: Agnes AI 만 사용 (503이면 3초→6초→12초 재시도 후 실패)
 * - zhipu: Zhipu CogVideoX-Flash 만 사용
 */
class VideoRouter(
    private val app: NexusApp,
    private val zhipu: ZhipuVideoClient = ZhipuVideoClient(app),
    private val imageRouter: ImageRouter = ImageRouter(app),
) {
    fun hasAgnes(): Boolean = app.agnes.hasKey()
    fun hasZhipu(): Boolean = zhipu.hasKey()

    suspend fun generate(
        req: AgnesVideoRequest,
        dest: File,
        onStatus: (String) -> Unit = {},
    ): VideoGenOutput {
        if (req.prompt.trim().isEmpty()) throw IOException("영상 프롬프트를 입력해 주세요.")
        // 1.0.33 — 고유명사·한글 프롬프트를 시각적 외형 묘사가 담긴 영어로 확장해 Agnes·Zhipu 모두에 전달
        val expanded = imageRouter.translateForVideo(req.prompt)
        val workReq = req.copy(prompt = expanded)
        val chosen = VideoRouting.validEngine(app.settings.videoEngine)
        val hasAgnes = hasAgnes()
        val hasZhipu = hasZhipu()
        val plan = VideoRouting.plan(chosen, hasAgnes, hasZhipu)
        if (plan.isEmpty()) {
            throw IOException(
                when (chosen) {
                    VideoRouting.AGNES -> "Agnes API 키가 연결되지 않았어요. 설정 → API 키의 Agnes 칸에서 연결해 주세요."
                    VideoRouting.ZHIPU -> VideoRouting.NO_ZHIPU_KEY_MESSAGE
                    else -> VideoRouting.NO_KEY_MESSAGE
                }
            )
        }
        val notes = mutableListOf<String>()
        if (chosen == VideoRouting.AUTO && VideoRouting.AGNES !in plan && VideoRouting.ZHIPU in plan) {
            notes += VideoRouting.NO_AGNES_KEY_FALLBACK_MESSAGE
        }
        var lastError: Exception? = null
        for ((idx, step) in plan.withIndex()) {
            val hasNext = idx < plan.lastIndex
            try {
                return when (step) {
                    VideoRouting.AGNES -> generateAgnes(workReq, dest, onStatus, notes.joinToString(" "))
                    else -> generateZhipu(workReq, dest, onStatus, notes.joinToString(" "))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val congested = AgnesApi.isCongestion(e)
                if (step == VideoRouting.AGNES && hasNext && VideoRouting.shouldFallbackToZhipu(chosen, hasZhipu)) {
                    val msg = VideoRouting.fallbackMessage(congested, hasAgnes)
                    notes += msg
                    onStatus(msg)
                    continue
                }
                if (step == VideoRouting.AGNES && congested && !hasZhipu) {
                    throw IOException(VideoRouting.AGNES_CONGESTED_NO_KEY_MESSAGE, e)
                }
                if (notes.isNotEmpty()) {
                    throw IOException("${notes.joinToString(" ")} ${e.message ?: "영상 생성에 실패했어요."}".trim(), e)
                }
                throw e
            }
        }
        throw lastError ?: IOException("영상 생성에 실패했어요.")
    }

    private suspend fun generateAgnes(
        req: AgnesVideoRequest,
        dest: File,
        onStatus: (String) -> Unit,
        note: String,
    ): VideoGenOutput {
        onStatus("Agnes에 영상 작업을 요청하는 중…")
        val task = app.agnes.createVideo(req) { msg -> onStatus(msg) }
        val vid = task.videoId.ifBlank { task.id }
        if (vid.isBlank()) throw IOException("Agnes 영상 작업 ID를 받지 못했어요.")
        onStatus("Agnes 동영상 생성 중… 0%")
        val done = app.agnes.waitForVideo(vid) { t ->
            onStatus(if (t.progress > 0) "Agnes 동영상 생성 중… ${t.progress}%" else "Agnes 동영상 생성 중…")
        }
        if (AgnesApi.isFailed(done.status)) throw IOException(done.error.ifBlank { "Agnes 영상 생성 실패 (${done.status})" })
        val url = done.url.ifBlank { throw IOException("완성된 Agnes 영상 주소가 없어요.") }
        onStatus("완성된 영상을 내려받는 중…")
        app.agnes.download(url, dest)
        return VideoGenOutput(dest, VideoRouting.AGNES, VideoRouting.AGNES_LABEL, note)
    }

    private suspend fun generateZhipu(
        req: AgnesVideoRequest,
        dest: File,
        onStatus: (String) -> Unit,
        note: String,
    ): VideoGenOutput {
        val image = req.firstFrame?.trim()?.takeIf { it.isNotEmpty() }
            ?: req.images.firstOrNull { it.trim().isNotEmpty() }?.trim()
        onStatus("Zhipu CogVideoX-Flash에 영상 작업을 요청하는 중…")
        val id = zhipu.createVideo(req.prompt, image)
        onStatus("Zhipu CogVideoX-Flash 영상 생성 중…")
        val done = zhipu.waitForVideo(id) { t ->
            onStatus("Zhipu CogVideoX-Flash 영상 생성 중…" + if (t.status.isNotBlank()) " ${t.status}" else "")
        }
        if (ZhipuVideoApi.isFailed(done.status)) {
            throw IOException("Zhipu 영상 생성 실패: ${done.error.ifBlank { done.status }}")
        }
        val url = done.url.ifBlank { throw IOException("완성된 Zhipu 영상 주소가 없어요.") }
        onStatus("완성된 영상을 내려받는 중…")
        zhipu.download(url, dest)
        return VideoGenOutput(dest, VideoRouting.ZHIPU, VideoRouting.ZHIPU_LABEL, note)
    }
}
