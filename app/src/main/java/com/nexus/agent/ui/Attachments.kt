package com.nexus.agent.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.nexus.agent.agent.ChatAttachment
import java.io.ByteArrayOutputStream

/**
 * 1.0.22 — 채팅 `＋` 도구 시트의 사진·파일 첨부를 읽어 [ChatAttachment] 로 만든다.
 *  - 사진: 최대 1400px 로 줄여 JPEG(82%) Base64 — 비전 모델에만 전송
 *  - 글 파일: 앞부분 텍스트만 읽어 대화 프롬프트에 붙인다
 */
object AttachmentReader {
    private const val MAX_TEXT_CHARS = 8000
    private const val MAX_IMAGE_SIDE = 1400

    fun fileName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.ifBlank { null } ?: "첨부 파일"
    }

    fun read(context: Context, uri: Uri): ChatAttachment? {
        val name = fileName(context, uri)
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        return runCatching {
            if (mime.startsWith("image/")) {
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
                val b64 = encodeImage(raw) ?: return null
                ChatAttachment(name, mime, imageJpegB64 = b64)
            } else {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                    val buf = CharArray(MAX_TEXT_CHARS)
                    val n = r.read(buf)
                    if (n > 0) String(buf, 0, n) else ""
                }.orEmpty()
                if (text.isBlank()) null else ChatAttachment(name, mime.ifBlank { "text/plain" }, text = text)
            }
        }.getOrNull()
    }

    /** 사진을 너무 크지 않게 줄여 JPEG Base64 로. 디코드 실패 시 원본을 그대로 시도한다. */
    fun encodeImage(raw: ByteArray): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_SIDE || bounds.outHeight / sample > MAX_IMAGE_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
