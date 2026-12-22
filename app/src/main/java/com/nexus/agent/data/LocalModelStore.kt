package com.nexus.agent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.ModelInfo
import com.nexus.agent.ai.Providers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 1.0.40 — 온디바이스 로컬 AI 모델 카탈로그 한 줄 */
data class LocalModelPreset(
    val id: String,
    val label: String,
    val fileName: String,
    /** 직접 내려받는 https 주소. 비어 있으면 [gated] (공식 페이지에서 직접 받아 파일 선택) */
    val url: String,
    val sizeMb: Int,
    val note: String,
    val recommended: Boolean = false,
    val gated: Boolean = false,
    val pageUrl: String = "",
)

/** 1.0.40 — 내려받기 진행 상태 (화면 % 바 표시용) */
data class LocalDownload(
    val presetId: String,
    val fileName: String,
    val bytes: Long,
    val total: Long,
    val status: String,
    val error: String = "",
) {
    val percent: Int get() = if (total > 0) ((bytes * 100L) / total).toInt().coerceIn(0, 100) else 0
    val running: Boolean get() = status == LocalModelStore.STATUS_RUNNING
}

/**
 * 1.0.40 — 태블릿 안에서 돌리는 로컬 AI 모델(.task / .litertlm / .bin) 파일을 관리한다.
 *
 *  - 앱 내부 `filesDir/local_models/` 에 저장한다 (앱 전용이라 다른 앱·파일 관리자 권한 없이 읽는다)
 *  - 추천 경량 모델을 원클릭으로 내려받고(진행률 % · 취소 · 삭제) Hugging Face 에서 직접 받은 파일을
 *    `[파일 선택]`(SAF OpenDocument)으로 가져온다
 *  - 실제 추론은 [com.nexus.agent.ai.LocalLlmClient] 가 MediaPipe tasks-genai 로 한다
 */
class LocalModelStore(context: Context) {
    private val ctx: Context = context.applicationContext

    /** 모델 폴더 — 필요할 때 만들고, 없으면 만든다 */
    val dir: File get() = File(ctx.filesDir, DIR_NAME).also { if (!it.exists()) it.mkdirs() }

    private val _version = MutableStateFlow(0)
    /** 설치된 모델 목록이 바뀔 때마다 1씩 오른다 (화면·카탈로그 캐시 무효화용) */
    val version: StateFlow<Int> = _version

    private val _download = MutableStateFlow<LocalDownload?>(null)
    val download: StateFlow<LocalDownload?> = _download

    @Volatile private var activeCall: Call? = null

    /** 다운로드 전용 클라이언트 — 모델이 1.6GB 라 공용 http 의 callTimeout(120초) 를 쓰면 중간에 끊긴다 */
    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 지금 쓸 수 있는(파일이 존재하고 크기·형식이 맞는) 모델 파일들 */
    fun installedFiles(): List<File> =
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.endsWith(PART_SUFFIX) && isSupportedFile(it.name) && it.length() >= MIN_MODEL_BYTES }
            .sortedBy { it.name }

    fun isInstalled(preset: LocalModelPreset): Boolean {
        val f = File(dir, preset.fileName)
        return f.isFile && f.length() >= MIN_MODEL_BYTES
    }

    fun findInstalled(name: String?): File? {
        val n = name?.trim().orEmpty()
        if (n.isBlank()) return null
        return installedFiles().firstOrNull { it.name == n }
    }

    /** 설정에 저장된 경로 → 이름 순으로 지금 바로 실행할 수 있는 모델 파일을 찾는다. 없으면 null. */
    fun resolveReadyFile(path: String?, name: String?): File? {
        val p = path?.trim().orEmpty()
        if (p.isNotEmpty()) {
            val f = File(p)
            if (f.isFile && f.length() >= MIN_MODEL_BYTES && isSupportedFile(f.name)) return f
        }
        return findInstalled(name) ?: installedFiles().firstOrNull()
    }

    /** 모델 순서 체인·모델 목록에 넣을 ModelInfo 목록 */
    fun modelInfos(): List<ModelInfo> = installedFiles().map { f ->
        ModelInfo(
            id = f.name,
            label = labelFor(f),
            vision = false,
            free = true,
            note = "온디바이스 · ${formatMb(f.length())}",
        )
    }

    fun labelFor(f: File): String =
        CATALOG.firstOrNull { it.fileName == f.name }?.label
            ?: f.name.removeSuffix(".task").removeSuffix(".litertlm").removeSuffix(".bin").take(48)

    /**
     * 추천 모델을 내려받는다. 임시 `.part` 파일에 받은 뒤 완성되면 이름을 바꾼다.
     * 진행 상태는 [download] 로 흘러가고, 성공하면 true.
     */
    suspend fun download(preset: LocalModelPreset): Boolean = withContext(Dispatchers.IO) {
        if (preset.url.isBlank()) return@withContext false
        if (_download.value?.running == true) return@withContext false
        val part = File(dir, preset.fileName + PART_SUFFIX)
        val target = File(dir, preset.fileName)
        val expected = preset.sizeMb.toLong() * 1024L * 1024L
        try {
            runCatching { if (part.exists()) part.delete() }
            val req = Request.Builder()
                .url(preset.url)
                .header("User-Agent", "NOX-Android")
                .build()
            val call = downloadClient.newCall(req)
            activeCall = call
            _download.value = LocalDownload(preset.id, preset.fileName, 0L, expected, STATUS_RUNNING)
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("빈 응답")
                val total = body.contentLength().takeIf { it > 0 } ?: expected
                _download.value = LocalDownload(preset.id, preset.fileName, 0L, total, STATUS_RUNNING)
                var done = 0L
                var lastPush = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastPush > 250) {
                                lastPush = now
                                _download.value = LocalDownload(preset.id, preset.fileName, done, total, STATUS_RUNNING)
                            }
                        }
                        output.flush()
                    }
                }
                _download.value = LocalDownload(preset.id, preset.fileName, done, total, STATUS_RUNNING)
            }
            if (part.length() < MIN_MODEL_BYTES) throw IOException("받은 파일이 너무 작습니다 (${part.length()}바이트)")
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("모델 파일을 저장하지 못했습니다")
            _download.value = LocalDownload(preset.id, preset.fileName, target.length(), target.length(), STATUS_DONE)
            _version.value = _version.value + 1
            true
        } catch (e: CancellationException) {
            runCatching { part.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { part.delete() }
            val cancelled = activeCall?.isCanceled() == true || e.message?.contains("Canceled", ignoreCase = true) == true
            val status = if (cancelled) STATUS_CANCELLED else STATUS_ERROR
            val prev = _download.value
            _download.value = LocalDownload(
                preset.id, preset.fileName, prev?.bytes ?: 0L, prev?.total ?: expected, status,
                if (cancelled) "" else (e.message ?: e.javaClass.simpleName),
            )
            false
        } finally {
            activeCall = null
        }
    }

    fun cancelDownload() {
        runCatching { activeCall?.cancel() }
        val cur = _download.value
        if (cur != null && cur.running) {
            _download.value = cur.copy(status = STATUS_CANCELLED)
        }
    }

    /** 설치된 모델 파일을 지운다. 지금 쓰는 모델이면 Settings 정리까지 함께 한다. */
    fun delete(fileName: String, settings: Settings): Boolean {
        val safe = safeName(fileName)
        if (safe.isBlank()) return false
        val f = File(dir, safe)
        val ok = f.exists() && f.delete()
        if (ok) {
            if (settings.localModelPath == f.absolutePath || settings.localModelName == safe) {
                settings.localModelPath = ""
                settings.localModelName = ""
            }
            removeChainModel(settings, safe)
            _version.value = _version.value + 1
        }
        return ok
    }

    /**
     * 기기에서 고른 파일(SAF content://)을 앱 내부 `filesDir/local_models/` 로 복사한다.
     * 실패하면 null. 성공하면 복사된 File.
     */
    suspend fun importFromUri(uri: Uri): File? = withContext(Dispatchers.IO) {
        val display = queryDisplayName(uri) ?: "local_model_${System.currentTimeMillis()}.task"
        val name = safeName(display)
        if (!isSupportedFile(name)) return@withContext null
        val target = File(dir, name)
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return@withContext null
            input.use { inp -> target.outputStream().use { out -> inp.copyTo(out, 64 * 1024) } }
            if (target.length() < MIN_MODEL_BYTES) {
                target.delete()
                return@withContext null
            }
            _version.value = _version.value + 1
            target
        } catch (e: Exception) {
            runCatching { target.delete() }
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    companion object {
        const val DIR_NAME = "local_models"
        const val PART_SUFFIX = ".part"
        const val MIN_MODEL_BYTES = 1024L * 1024L // 1MB 미만은 깨진 파일로 본다
        val ALLOWED_EXTENSIONS: List<String> = listOf(".task", ".litertlm", ".bin")

        const val STATUS_RUNNING = "running"
        const val STATUS_DONE = "done"
        const val STATUS_ERROR = "error"
        const val STATUS_CANCELLED = "cancelled"

        /**
         * 추천 오픈 모델 카탈로그 (1.0.41 — 기본 추천을 Gemma 4 E2B 로).
         * 1순위 추천은 Hugging Face `litert-community/gemma-4-E2B-it-litert-lm` 의 공개 Gemma 4 E2B
         * (`gemma-4-E2B-it.litertlm`, Apache-2.0, 로그인 없이 다운로드 · HTTP 206 확인, 약 2.3GB).
         * 태블릿 용량이 적을 때를 대비해 Qwen2.5 0.5B / 1.5B / SmolLM 135M 을 대안으로 함께 두고,
         * 라이선스 동의가 필요한 Gemma 3 1B 는 공식 페이지 링크로 안내한다.
         */
        val CATALOG: List<LocalModelPreset> = listOf(
            LocalModelPreset(
                id = "gemma-4-e2b",
                label = "Gemma 4 E2B IT (litertlm)",
                fileName = "gemma-4-E2B-it.litertlm",
                // 1.0.52 — 엔진과 함께 확인한 판으로 고정한다 (main 은 파일이 예고 없이 바뀐다)
                url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
                sizeMb = 2367,
                note = "추천 · Google 공식 Gemma 4 E2B (Apache-2.0) · 한국어·대화 품질 좋음 · 약 2.3GB · Wi‑Fi 에서 받으세요",
                recommended = true,
            ),
            LocalModelPreset(
                id = "qwen25_05b",
                label = "Qwen2.5 0.5B Instruct (Q8)",
                fileName = "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                url = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                sizeMb = 547,
                note = "용량 적은 대안 · 가볍고 빠름 · 한국어 대화 가능 · RAM 약 1GB · 547MB",
            ),
            LocalModelPreset(
                id = "qwen25_15b",
                label = "Qwen2.5 1.5B Instruct (Q8)",
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                sizeMb = 1598,
                note = "더 똑똑한 경량 모델 · 한국어 양호 · RAM 약 2GB · 1.6GB",
            ),
            LocalModelPreset(
                id = "smollm_135m",
                label = "SmolLM 135M Instruct (Q8)",
                fileName = "SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task",
                url = "https://huggingface.co/litert-community/SmolLM-135M-Instruct/resolve/main/SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task",
                sizeMb = 167,
                note = "초소형 테스트용 · 영어 위주 · RAM 약 300MB · 167MB",
            ),
            LocalModelPreset(
                id = "gemma3_1b",
                label = "Gemma 3 1B IT (Q4) — 공식 페이지",
                fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.task",
                url = "",
                sizeMb = 555,
                note = "한국어 양호(555MB) · Hugging Face 로그인 후 라이선스 동의 → 다운로드 → 아래 [파일 선택]으로 불러오기",
                gated = true,
                pageUrl = "https://huggingface.co/litert-community/Gemma3-1B-IT",
            ),
        )

        fun presetById(id: String): LocalModelPreset? = CATALOG.firstOrNull { it.id == id }

        /** 1.0.41 — 카탈로그 별칭 (PRESETS.first() 가 기본 추천 모델) */
        val PRESETS: List<LocalModelPreset> get() = CATALOG

        /** 지원 확장자인지 (.task / .litertlm / .bin) */
        fun isSupportedFile(fileName: String): Boolean {
            val lower = fileName.trim().lowercase()
            return ALLOWED_EXTENSIONS.any { lower.endsWith(it) }
        }

        /** 파일 이름에서 경로 문자·공백 등을 걷어내 안전한 이름으로 만든다. */
        fun safeName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(Regex("[^A-Za-z0-9._\\-]"), "_").trim('.', '_')
            return cleaned.take(120).ifBlank { "model.task" }
        }

        fun formatMb(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) "%.1fGB".format(mb / 1024.0) else "%.0fMB".format(mb)
        }

        /**
         * 모델 경로 검증. 통과하면 null, 문제가 있으면 사용자에게 보여 줄 한국어 이유를 돌려준다.
         * [size] 는 실제 파일 크기(없으면 -1).
         */
        fun validateModel(path: String?, size: Long): String? {
            if (path.isNullOrBlank()) return "온디바이스 모델이 아직 선택되지 않았습니다. 아래에서 모델을 내려받거나 [파일 선택]으로 불러오세요."
            if (size < 0) return "온디바이스 모델 파일을 찾을 수 없습니다: $path"
            if (!isSupportedFile(path)) return "지원하지 않는 모델 파일 형식입니다. .task / .litertlm / .bin 파일을 선택하세요."
            if (size < MIN_MODEL_BYTES) return "모델 파일이 너무 작습니다 (${size}바이트). 내려받다 끊긴 파일은 아닌지 확인하세요."
            return null
        }

        /** 모델을 체인에 추가하고 켠다 (이미 있으면 켜기만). 순수 함수 — 단위 테스트 대상. */
        fun mergedChain(cur: List<ChainItem>, fileName: String): List<ChainItem> {
            if (fileName.isBlank()) return cur
            val exists = cur.any { it.providerId == Providers.LOCAL_ONDEVICE_ID && it.modelId == fileName }
            return if (exists) cur.map {
                if (it.providerId == Providers.LOCAL_ONDEVICE_ID && it.modelId == fileName) it.copy(enabled = true) else it
            } else cur + ChainItem(Providers.LOCAL_ONDEVICE_ID, fileName, vision = false)
        }

        /** 체인에서 온디바이스 모델 항목을 뺀다. 순수 함수 — 단위 테스트 대상. */
        fun removedChain(cur: List<ChainItem>, fileName: String): List<ChainItem> =
            cur.filterNot { it.providerId == Providers.LOCAL_ONDEVICE_ID && it.modelId == fileName }

        /** 모델을 체인에 추가하고 켠다 (이미 있으면 켜기만). */
        fun registerChainModel(settings: Settings, fileName: String) {
            if (fileName.isBlank()) return
            settings.chain = mergedChain(settings.chain, fileName)
        }

        /** 체인·단일 모델 선택에서 온디바이스 모델 항목을 뺀다. */
        fun removeChainModel(settings: Settings, fileName: String) {
            val key = "${Providers.LOCAL_ONDEVICE_ID}/$fileName"
            settings.chain = removedChain(settings.chain, fileName)
            if (settings.singleModelKey == key) settings.singleModelKey = ""
        }
    }
}
