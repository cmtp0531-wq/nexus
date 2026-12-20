package com.nexus.agent.ai

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.nexus.agent.NexusApp
import com.nexus.agent.data.LocalModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1.0.40 — 태블릿 온디바이스 로컬 AI (100% 오프라인).
 *
 * Google MediaPipe `tasks-genai` 의 [LlmInference] 로 기기 안에 저장된 모델 파일
 * (.task / .litertlm / .bin)을 직접 실행한다. 인터넷·API 키 없이 동작한다.
 *
 *  - 모델은 처음 쓸 때 한 번만 불러오고(무거운 초기화) 이후 재사용한다.
 *  - 다른 모델로 바뀌면 이전 엔진을 close() 해 메모리 누수를 막는다.
 *  - 모델이 없거나 파일이 깨졌으면 친절한 한국어 안내([MISSING_MODEL_MESSAGE])가 담긴
 *    [LlmException] 을 던져 라우터가 다음 모델로 넘어가거나 화면에 이유를 보여 줄 수 있게 한다.
 */
class LocalLlmClient(private val app: NexusApp) : LlmClient {

    private val mutex = Mutex()

    @Volatile private var engine: LlmInference? = null
    @Volatile private var loadedPath: String = ""

    /** 지금 설정에 실행 가능한 온디바이스 모델이 있는지 */
    fun isReady(): Boolean =
        app.localModels.resolveReadyFile(app.settings.localModelPath, app.settings.localModelName) != null

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String = withContext(Dispatchers.IO) {
        val file = resolveModelFile(model)
        if (file == null) throw LlmException(ErrType.NO_KEY, MISSING_MODEL_MESSAGE)
        val problem = LocalModelStore.validateModel(file.absolutePath, file.length())
        if (problem != null) throw LlmException(ErrType.NO_KEY, problem)

        mutex.withLock {
            val llm = try {
                ensureEngine(file)
            } catch (e: LlmException) {
                throw e
            } catch (e: Throwable) {
                throw LlmException(ErrType.SERVER, "온디바이스 모델을 불러오지 못했습니다: ${e.message ?: e.javaClass.simpleName}")
            }
            try {
                val prompt = buildPrompt(req.system, req.user, req.json)
                val out = cleanModelText(llm.generateResponse(prompt)).trim()
                if (out.isBlank()) throw LlmException(ErrType.EMPTY, "온디바이스 모델 응답이 비어 있음")
                out
            } catch (e: LlmException) {
                throw e
            } catch (e: Throwable) {
                throw LlmException(ErrType.SERVER, "온디바이스 생성 실패: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> = app.localModels.modelInfos()

    /** 모델 ID(파일 이름) → 설정에 저장된 경로 → 설치된 첫 파일 순으로 실제 파일을 찾는다. */
    private fun resolveModelFile(model: String): File? {
        app.localModels.findInstalled(model)?.let { return it }
        val p = app.settings.localModelPath.trim()
        if (p.isNotEmpty()) {
            val f = File(p)
            if (f.isFile && LocalModelStore.isSupportedFile(f.name)) return f
        }
        return app.localModels.findInstalled(app.settings.localModelName)
            ?: app.localModels.installedFiles().firstOrNull()
    }

    /** 같은 파일이면 캐시된 엔진을 돌려주고, 다른 파일이면 예전 엔진을 닫고 새로 만든다. */
    private fun ensureEngine(file: File): LlmInference {
        val path = file.absolutePath
        engine?.let { old ->
            if (loadedPath == path) return old
            runCatching { old.close() }
            engine = null
            loadedPath = ""
        }
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(path)
            .setMaxTokens(MAX_TOKENS)
            .setMaxTopK(MAX_TOP_K)
            .build()
        val created = LlmInference.createFromOptions(app as Context, options)
        engine = created
        loadedPath = path
        return created
    }

    /** 추론 엔진을 닫아 메모리를 돌려준다 (다른 모델을 고를 때·메모리 부족 시). */
    fun close() {
        val e = engine
        engine = null
        loadedPath = ""
        if (e != null) runCatching { e.close() }
    }

    companion object {
        /** 모델에 넣는 전체 시퀀스(입력+출력) 토큰 상한 — ekv1280 경량 .task 모델에 맞춘 값 */
        const val MAX_TOKENS = 1024
        const val MAX_TOP_K = 40

        /** 프롬프트가 너무 길면 모델이 실패하므로 앞(시스템 지침)·뒤(최신 질문)를 남기고 가운데를 줄인다. */
        const val MAX_PROMPT_CHARS = 2800

        /** 온디바이스 추론은 첫 로드·생성이 느리므로 라우터 타임아웃을 최소 4분으로 늘린다. */
        fun localTimeout(baseMs: Long, floorMs: Long = 240_000L): Long = maxOf(baseMs, floorMs)

        /** 온디바이스 모델이 없거나 잘못됐을 때 화면·라우터에 보여 줄 안내 */
        const val MISSING_MODEL_MESSAGE =
            "온디바이스 로컬 모델이 준비되지 않았습니다. 설정 → AI 엔진 → '온디바이스 로컬 AI'에서 .task 모델을 내려받거나 [파일 선택]으로 불러오세요."

        /** MediaPipe LlmInference 는 system/user 구분 없이 한 프롬프트를 받는다. */
        fun buildPrompt(system: String, user: String, json: Boolean): String {
            val sys = system.trim()
            val u = user.trim()
            val body = when {
                sys.isEmpty() -> u
                u.isEmpty() -> sys
                else -> "$sys\n\n$u"
            }
            val withJson = if (json) {
                if (body.isEmpty()) JSON_ONLY_SUFFIX.trim() else body + "\n\n" + JSON_ONLY_SUFFIX
            } else body
            return clipPrompt(withJson, MAX_PROMPT_CHARS)
        }

        /** 앞 1/3(시스템 지침)와 뒤 2/3(최신 질문·자료)를 남기고 가운데를 줄인다. */
        fun clipPrompt(prompt: String, maxChars: Int = MAX_PROMPT_CHARS): String {
            if (maxChars <= 20 || prompt.length <= maxChars) return prompt
            val head = maxChars / 3
            val tail = maxChars - head - 3
            return prompt.take(head) + "\n…\n" + prompt.takeLast(tail)
        }

        private const val JSON_ONLY_SUFFIX = "[출력 형식] 설명이나 코드 펜스 없이 유효한 JSON 객체 하나만 출력하세요."
    }
}
