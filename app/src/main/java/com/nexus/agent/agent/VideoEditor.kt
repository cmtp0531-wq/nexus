package com.nexus.agent.agent

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

data class VideoMeta(val durationMs: Long, val width: Int, val height: Int, val rotation: Int = 0)

/** 구간 계산·프레임 시각·이름 같은 순수 로직 (단위 테스트 대상) */
object VideoEditMath {

    /** 시작·끝 비율(0~1)을 실제 구간(ms)으로. 최소 300ms 길이를 보장한다. */
    fun trimRange(durationMs: Long, startFrac: Float, endFrac: Float): Pair<Long, Long> {
        if (durationMs <= 0L) return 0L to 0L
        val minLen = minOf(300L, durationMs)
        val a = (durationMs * startFrac.coerceIn(0f, 1f)).toLong()
        val b = (durationMs * endFrac.coerceIn(0f, 1f)).toLong()
        val start = a.coerceIn(0L, (durationMs - minLen).coerceAtLeast(0L))
        val end = b.coerceIn((start + minLen).coerceAtMost(durationMs), durationMs)
        return start to end.coerceAtLeast(start)
    }

    /** 영상에서 대표 프레임을 뽑을 시각(ms) — 시작·중간·끝이 고루 들어가게 */
    fun frameTimesMs(durationMs: Long, count: Int = 4): List<Long> {
        if (durationMs <= 0L) return listOf(0L)
        val n = count.coerceIn(1, 6)
        val fracs = when (n) {
            1 -> listOf(0.25f)
            2 -> listOf(0.25f, 0.75f)
            3 -> listOf(0.12f, 0.5f, 0.88f)
            4 -> listOf(0.08f, 0.33f, 0.62f, 0.9f)
            else -> (0 until n).map { (it + 0.5f) / n }
        }
        return fracs.take(n).map { (durationMs * it).toLong().coerceIn(0L, (durationMs - 50L).coerceAtLeast(0L)) }.distinct()
    }

    /** 0:05 형식 */
    fun timeLabel(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) + 500L) / 1000L
        return "%d:%02d".format(total / 60, total % 60)
    }

    fun trimmedName(original: String): String {
        val stem = original.substringBeforeLast('.', original).ifBlank { "video" }
        val rawExt = original.substringAfterLast('.', "mp4").lowercase()
        val ext = if (rawExt in setOf("mp4", "mov", "mkv", "webm", "m4v")) rawExt else "mp4"
        return "${stem}_trim.$ext"
    }

    fun safeStampPattern(): String = "yyyyMMdd_HHmmss"
}

/**
 * 1.0.23 — 안드로이드 네이티브 영상 편집.
 * MediaMetadataRetriever(정보·프레임) + MediaExtractor/MediaMuxer(구간 자르기·재인코딩 없음).
 */
object VideoEditor {

    fun meta(file: File): VideoMeta? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (dur <= 0L && w <= 0) null else VideoMeta(dur, w, h, rot)
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    /**
     * 구간 자르기 (재인코딩 없이 스트림 복사).
     * 시작점은 이전 키프레임으로 맞춰지고, 선택 구간 안에 샘플이 있는 트랙만 muxer 에 넣는다.
     */
    @SuppressLint("WrongConstant") // 1.0.94 — MediaExtractor.sampleFlags 를 MediaMuxer 샘플 플래그로 그대로 넘긴다 (SYNC=KEY_FRAME 값 동일)
    fun trim(src: File, dst: File, startMs: Long, endMs: Long): Boolean {
        if (!src.isFile || endMs <= startMs) return false
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        val startUs = startMs.coerceAtLeast(0L) * 1000L
        val endUs = endMs * 1000L
        try {
            extractor.setDataSource(src.absolutePath)
            val count = extractor.trackCount
            if (count <= 0) return false
            val mimes = (0 until count).map { i -> runCatching { extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty() }.getOrDefault("") }
            val candidate = (0 until count).filter { mimes[it].startsWith("video/") || mimes[it].startsWith("audio/") }
            if (candidate.isEmpty()) return false

            // 1차: 구간 안에 샘플이 있는 트랙 찾기
            val hasSample = HashMap<Int, Boolean>()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val probe = ByteBuffer.allocate(1 shl 20)
            while (true) {
                val idx = extractor.sampleTrackIndex
                val tUs = extractor.sampleTime
                if (idx < 0 || tUs < 0) break
                if (tUs > endUs && hasSample.keys.containsAll(candidate.toSet())) break
                if (tUs > endUs + 2_000_000L) break
                if (tUs in startUs..endUs && idx in candidate) hasSample[idx] = true
                if (!extractor.advance()) break
            }
            val chosen = candidate.filter { hasSample[it] == true }
            if (chosen.none { mimes[it].startsWith("video/") }) return false

            // 2차: muxer 준비 후 샘플 복사
            muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val map = HashMap<Int, Int>()
            chosen.forEach { i ->
                extractor.selectTrack(i)
                map[i] = muxer!!.addTrack(extractor.getTrackFormat(i))
            }
            meta(src)?.let { m -> if (m.rotation != 0) runCatching { muxer!!.setOrientationHint(m.rotation) } }
            muxer!!.start()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocate(2 shl 20)
            val info = MediaCodec.BufferInfo()
            var baseUs = -1L
            var written = 0
            while (true) {
                val idx = extractor.sampleTrackIndex
                if (idx < 0) break
                val tUs = extractor.sampleTime
                if (tUs < 0) break
                if (tUs > endUs) break
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                val dstTrack = map[idx]
                if (dstTrack != null && tUs >= startUs) {
                    if (baseUs < 0) baseUs = tUs
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = (tUs - baseUs).coerceAtLeast(0L)
                    info.flags = extractor.sampleFlags
                    muxer!!.writeSampleData(dstTrack, buf, info)
                    written++
                }
                if (!extractor.advance()) break
            }
            muxer!!.stop()
            runCatching { muxer!!.release() }
            muxer = null
            return written > 0 && dst.isFile && dst.length() > 0
        } catch (e: Exception) {
            runCatching { muxer?.release() }
            runCatching { dst.delete() }
            return false
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** 원하는 시각의 프레임 하나를 비트맵으로 (최대 [maxDim]px) */
    fun frameBitmap(file: File, timeMs: Long, maxDim: Int = 1280): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val us = timeMs.coerceAtLeast(0L) * 1000L
            val bmp = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: return null
            val w = bmp.width; val h = bmp.height
            val scale = maxDim.toFloat() / maxOf(w, h).coerceAtLeast(1)
            if (scale >= 1f) bmp else Bitmap.createScaledBitmap(bmp, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true).also { if (it != bmp) bmp.recycle() }
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    fun bitmapJpeg(bmp: Bitmap, quality: Int = 86): ByteArray {
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)
        return bos.toByteArray()
    }

    fun bitmapB64(bmp: Bitmap, quality: Int = 74): String =
        Base64.encodeToString(bitmapJpeg(bmp, quality), Base64.NO_WRAP)

    /** 주요 프레임 [count] 장을 JPEG 파일로 뽑아 [outDir] 에 저장한다. */
    fun extractFrames(file: File, outDir: File, count: Int = 4, maxDim: Int = 1280): List<File> {
        val m = meta(file) ?: return emptyList()
        runCatching { outDir.mkdirs() }
        val stem = file.nameWithoutExtension
        val out = mutableListOf<File>()
        VideoEditMath.frameTimesMs(m.durationMs, count).forEachIndexed { i, t ->
            val bmp = frameBitmap(file, t, maxDim) ?: return@forEachIndexed
            val target = File(outDir, "${stem}_frame${i + 1}.jpg")
            runCatching { target.writeBytes(bitmapJpeg(bmp, 88)) }
            bmp.recycle()
            if (target.isFile) out += target
        }
        return out
    }

    /** 비전 모델 피드백용: 주요 프레임들을 작은 JPEG Base64 로 */
    fun frameJpegsB64(file: File, count: Int = 4, maxDim: Int = 768): List<String> {
        val m = meta(file) ?: return emptyList()
        val out = mutableListOf<String>()
        VideoEditMath.frameTimesMs(m.durationMs, count).forEach { t ->
            val bmp = frameBitmap(file, t, maxDim) ?: return@forEach
            out += bitmapB64(bmp, 74)
            bmp.recycle()
        }
        return out
    }

    /** 다른 앱으로 공유 (FileProvider) */
    fun shareFile(ctx: Context, file: File, mime: String = "video/mp4"): Boolean = runCatching {
        val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, "공유").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    /** 다른 앱으로 열기 (FileProvider) */
    fun openFile(ctx: Context, file: File, mime: String): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    /** Download/NEXUS 로 내보내기 (다른 앱·PC에서도 찾을 수 있게) */
    fun exportToDownloads(ctx: Context, file: File): String = try {
        if (Environment.isExternalStorageManager()) {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NEXUS").apply { mkdirs() }
            val out = File(dir, file.name)
            file.copyTo(out, overwrite = true)
            "저장 완료: ${out.absolutePath}"
        } else {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, LibraryMime.of(file.name))
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NEXUS")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "저장 실패"
            ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            "저장 완료: Download/NEXUS/${file.name}"
        }
    } catch (e: Exception) {
        "저장 실패: ${e.message}"
    }

    /** 비트맵 파일 디코드 (용량이 크면 줄여서) */
    fun decodeBitmap(file: File, maxDim: Int = 1400): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

/** 라이브러리 파일 확장자별 MIME (Android 의존성 없는 작은 도우미) */
object LibraryMime {
    fun of(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "pdf" -> "application/pdf"
        "txt", "md", "csv" -> "text/plain"
        else -> "application/octet-stream"
    }
}
