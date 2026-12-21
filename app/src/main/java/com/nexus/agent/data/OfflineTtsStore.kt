package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 1.0.42 — 오프라인 신경망 TTS 모델 다운로드 진행 상태 (화면 % 바 표시용) */
data class OfflineTtsDownload(
    val bytes: Long,
    val total: Long,
    val status: String,
    val error: String = "",
) {
    val percent: Int get() = if (total > 0) ((bytes * 100L) / total).toInt().coerceIn(0, 100) else 0
    val running: Boolean get() = status == OfflineTtsStore.STATUS_RUNNING
}

/**
 * 1.0.42 — 다운로드형 오프라인 한국어 신경망 TTS 모델 관리 (Sherpa-ONNX + Supertonic-3 다중 화자).
 *
 *  - 모델: `sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2` (128MB · GitHub Release tts-models)
 *    · 31개 언어 지원(한국어 `ko`), 남/여 10명 화자(voice.bin: F1~F5 = sid 0~4, M5 = sid 5~9)
 *    · int8 ONNX 4종 + tts.json + unicode_indexer.bin + voice.bin = 필수 7파일
 *  - 앱 내부 `filesDir/offline_tts/supertonic-3/` 에 저장한다 (앱 전용, 바깥 저장소 권한 불필요)
 *  - `.part` 임시 파일로 받아 진행률을 흘리고, 받은 뒤 bzip2+tar 를 풀어 필수 7파일만 꺼낸다
 *  - 다운로드가 끝나면 `Settings.offlineNeuralTts = true` 로 자동 활성화한다
 *  - 실제 합성·재생은 [com.nexus.agent.voice.OfflineNeuralTts] 가 Sherpa-ONNX OfflineTts 로 한다
 */
class OfflineTtsStore(context: Context) {
    private val ctx: Context = context.applicationContext

    /** 모델 폴더: filesDir/offline_tts/supertonic-3 */
    val dir: File get() = File(ctx.filesDir, DIR_NAME).also { if (!it.exists()) it.mkdirs() }

    private val _version = MutableStateFlow(0)
    /** 설치 상태·파일 목록이 바뀔 때마다 1씩 오른다 (화면 갱신용) */
    val version: StateFlow<Int> = _version

    private val _download = MutableStateFlow<OfflineTtsDownload?>(null)
    val download: StateFlow<OfflineTtsDownload?> = _download

    @Volatile private var activeCall: Call? = null

    /** 대용량(128MB) 다운로드 전용 — 공용 http 의 callTimeout(120초)에 끊기지 않게 */
    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 필수 7파일이 모두 온전히 있는지 (파일 존재 + 0바이트 초과) */
    fun isInstalled(): Boolean = missingRequiredFiles(dir).isEmpty()

    /** 없는(또는 빈) 필수 파일 이름 목록 */
    fun missingRequiredFiles(): List<String> = missingRequiredFiles(dir)

    /**
     * 모델을 내려받아 압축을 풀고 설치한다. 성공하면 true.
     * - `.part` 로 받아 진행률(%)을 [download] 로 흘린다
     * - tar.bz2 안에서 필수 7파일만 표시된 이름으로 꺼낸다 (경로 순회 방지)
     * - 성공하면 [settings] 의 offlineNeuralTts 를 true 로 자동 활성화한다
     */
    suspend fun download(settings: Settings? = null): Boolean = withContext(Dispatchers.IO) {
        if (_download.value?.running == true) return@withContext false
        val root = File(ctx.filesDir, "offline_tts").also { if (!it.exists()) it.mkdirs() }
        val part = File(root, ARCHIVE_NAME + PART_SUFFIX)
        val extractTmp = File(root, "extract_tmp")
        try {
            runCatching { if (part.exists()) part.delete() }
            runCatching { if (extractTmp.exists()) extractTmp.deleteRecursively() }
            val req = Request.Builder().url(MODEL_URL).header("User-Agent", "NOX-Android").build()
            val call = downloadClient.newCall(req)
            activeCall = call
            _download.value = OfflineTtsDownload(0L, EXPECTED_BYTES, STATUS_RUNNING)
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("빈 응답")
                val total = body.contentLength().takeIf { it > 0 } ?: EXPECTED_BYTES
                _download.value = OfflineTtsDownload(0L, total, STATUS_RUNNING)
                var done = 0L
                var lastPush = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastPush > 250) {
                                lastPush = now
                                _download.value = OfflineTtsDownload(done, total, STATUS_RUNNING)
                            }
                        }
                        output.flush()
                    }
                }
                _download.value = OfflineTtsDownload(done, total, STATUS_RUNNING)
            }
            if (part.length() < MIN_ARCHIVE_BYTES) throw IOException("받은 파일이 너무 작습니다 (${part.length()}바이트)")
            // 압축 해제 (bzip2 + tar) — 필수 7파일만 꺼낸다
            _download.value = OfflineTtsDownload(part.length(), part.length(), STATUS_EXTRACTING)
            extractRequired(part, dir, extractTmp)
            val missing = missingRequiredFiles(dir)
            if (missing.isNotEmpty()) throw IOException("압축을 풀었지만 필수 파일이 없습니다: ${missing.joinToString(", ")}")
            runCatching { part.delete() }
            runCatching { extractTmp.deleteRecursively() }
            _download.value = OfflineTtsDownload(1L, 1L, STATUS_DONE)
            settings?.offlineNeuralTts = true
            _version.value = _version.value + 1
            true
        } catch (e: CancellationException) {
            runCatching { part.delete() }
            throw e
        } catch (e: Exception) {
            runCatching { part.delete() }
            runCatching { extractTmp.deleteRecursively() }
            val cancelled = activeCall?.isCanceled() == true || e.message?.contains("Canceled", ignoreCase = true) == true
            val status = if (cancelled) STATUS_CANCELLED else STATUS_ERROR
            val prev = _download.value
            _download.value = OfflineTtsDownload(
                prev?.bytes ?: 0L, prev?.total ?: EXPECTED_BYTES, status,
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
        if (cur != null && cur.running) _download.value = cur.copy(status = STATUS_CANCELLED)
    }

    /** 설치된 모델을 지우고 설정도 정리한다 */
    suspend fun delete(settings: Settings? = null): Boolean = withContext(Dispatchers.IO) {
        val ok = runCatching { dir.exists() && dir.deleteRecursively() }.getOrDefault(false)
        // 폴더 자체는 다시 만들어 둔다
        runCatching { if (!dir.exists()) dir.mkdirs() }
        if (ok) {
            settings?.offlineNeuralTts = false
            _download.value = null
            _version.value = _version.value + 1
        }
        ok
    }

    companion object {
        const val DIR_NAME = "offline_tts/supertonic-3"
        const val ARCHIVE_NAME = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"
        const val PART_SUFFIX = ".part"
        const val MODEL_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"
        /** 실제 크기 128,774,318바이트 (curl HEAD 실측) */
        const val EXPECTED_BYTES = 128_774_318L
        const val MIN_ARCHIVE_BYTES = 100L * 1024L * 1024L

        const val STATUS_RUNNING = "running"
        const val STATUS_EXTRACTING = "extracting"
        const val STATUS_DONE = "done"
        const val STATUS_ERROR = "error"
        const val STATUS_CANCELLED = "cancelled"

        /** Supertonic-3 다중 화자 수 (voice.bin 헤더 ttl_shape[0] = 10) */
        const val SPEAKER_COUNT = 10

        /** 필수 7파일 — 이 파일들이 모두 있어야 오프라인 신경망 TTS 가 동작한다 */
        val REQUIRED_FILES: List<String> = listOf(
            "duration_predictor.int8.onnx",
            "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx",
            "vocoder.int8.onnx",
            "tts.json",
            "unicode_indexer.bin",
            "voice.bin",
        )

        /** [dir] 에서 없는(또는 0바이트인) 필수 파일 목록 (순수 함수 — 단위 테스트 대상) */
        fun missingRequiredFiles(dir: File): List<String> =
            REQUIRED_FILES.filter { name ->
                val f = File(dir, name)
                !f.isFile || f.length() <= 0L
            }

        fun hasRequiredFiles(dir: File): Boolean = missingRequiredFiles(dir).isEmpty()

        fun formatMb(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) "%.1fGB".format(mb / 1024.0) else "%.0fMB".format(mb)
        }

        /** 화자 이름: sid 0~4 = 여성 1~5 (F1~F5), sid 5~9 = 남성 1~5 (M1~M5) */
        fun speakerLabel(sid: Int): String {
            val s = sid.coerceIn(0, SPEAKER_COUNT - 1)
            return if (s < 5) "여성 ${s + 1}" else "남성 ${s - 4}"
        }

        /**
         * tar.bz2 에서 [REQUIRED_FILES] 7개만 꺼내 [targetDir] 에 쓴다.
         * - tar 안의 폴더 구조(sherpa-onnx-supertonic-3-tts-int8-2026-05-11/…)는 무시하고 파일 이름만 쓴다
         * - 목록에 없는 파일은 건너뛰고, 경로 문자(`..`, `/`)가 있어도 파일 이름만 취해 안전하다
         */
        fun extractRequired(archive: File, targetDir: File, tmpDir: File) {
            if (!targetDir.exists()) targetDir.mkdirs()
            if (!tmpDir.exists()) tmpDir.mkdirs()
            val wanted = REQUIRED_FILES.toSet()
            BufferedInputStream(FileInputStream(archive)).use { bis ->
                BZip2CompressorInputStream(bis).use { bz ->
                    TarArchiveInputStream(bz).use { tar ->
                        while (true) {
                            val entry = tar.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val base = entry.name.substringAfterLast('/').substringAfterLast('\\')
                            if (base !in wanted) continue
                            val out = File(targetDir, base)
                            val tmp = File(tmpDir, base + ".part")
                            FileOutputStream(tmp).use { fos ->
                                val buf = ByteArray(256 * 1024)
                                while (true) {
                                    val n = tar.read(buf)
                                    if (n < 0) break
                                    fos.write(buf, 0, n)
                                }
                                fos.flush()
                            }
                            if (out.exists()) out.delete()
                            if (!tmp.renameTo(out)) {
                                tmp.copyTo(out, overwrite = true)
                                tmp.delete()
                            }
                        }
                    }
                }
            }
        }
    }
}
