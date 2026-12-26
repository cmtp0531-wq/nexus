package com.nexus.agent.agent

import com.nexus.agent.data.LibraryCodec
import org.json.JSONObject
import java.util.Locale

/**
 * 1.0.25 — 채팅 메시지에 붙는 파일 다운로드 첨부 카드의 정보.
 * AI 가 문서(.docx)·텍스트 파일·이미지·동영상을 만들면 보관함 탭에 자동 저장하지 않고
 * 임시(앱 내부 아웃박스) 경로와 함께 이 카드를 채팅에 바로 띄운다.
 * 카드 버튼: [다운로드](Download/NOX) · [열기](FileProvider) · [보관함에 저장](선택)
 */
data class GeneratedFileAttachment(
    val name: String,
    val ext: String,
    val mime: String,
    val sizeBytes: Long,
    /** 앱 내부 아웃박스(filesDir/nexus_outbox/…)의 절대 경로 */
    val path: String,
    /** document | image | video | file */
    val kind: String = "file",
    /** 1.0.81 — 만들자마자 Download/NOX/ 공용 다운로드 폴더에도 저장됐는지 (카드에 "저장됨" 배지·경로 표시) */
    val savedToDownloads: Boolean = false,
) {
    /** 1.0.81 — 공용 다운로드 폴더에 저장된 위치 안내 (저장 전이면 빈 문자열) */
    fun savedLocation(): String = if (savedToDownloads) "Download/NOX/$name" else ""

    fun typeLabel(): String = when (kind) {
        "document" -> "문서"
        "image" -> "이미지"
        "video" -> "동영상"
        else -> "파일"
    }

    fun extLabel(): String = ext.uppercase(Locale.US).ifBlank { "FILE" }

    fun sizeLabel(): String = formatSize(sizeBytes)

    /** 카드 부제: "문서 · DOCX · 12.3 KB" */
    fun metaLine(): String = "${typeLabel()} · ${extLabel()} · ${sizeLabel()}"

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("ext", ext).put("mime", mime).put("size", sizeBytes)
        .put("path", path).put("kind", kind).put("savedToDownloads", savedToDownloads)

    companion object {
        fun create(name: String, mime: String, sizeBytes: Long, path: String, savedToDownloads: Boolean = false): GeneratedFileAttachment {
            val fileName = name.trim().substringAfterLast('/').substringAfterLast('\\')
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            val m = mime.ifBlank { LibraryCodec.mimeFromExt(ext) }
            val kind = LibraryCodec.kindOf(fileName, m).name.lowercase(Locale.US)
            return GeneratedFileAttachment(fileName, ext, m, sizeBytes, path, kind, savedToDownloads)
        }

        fun fromJson(o: JSONObject?): GeneratedFileAttachment? {
            if (o == null) return null
            val path = o.optString("path").trim()
            val name = o.optString("name").trim()
            if (path.isBlank() || name.isBlank()) return null
            return GeneratedFileAttachment(
                name = name,
                ext = o.optString("ext").ifBlank { name.substringAfterLast('.', "").lowercase(Locale.US) },
                mime = o.optString("mime"),
                sizeBytes = o.optLong("size"),
                path = path,
                kind = o.optString("kind").ifBlank { "file" },
                savedToDownloads = o.optBoolean("savedToDownloads", false),
            )
        }

        fun formatSize(bytes: Long): String = when {
            bytes >= 1_048_576 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
