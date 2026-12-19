package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 라이브러리에 담기는 결과물 종류 */
enum class LibraryKind(val label: String) {
    VIDEO("동영상"), IMAGE("이미지"), DOCUMENT("문서"), FILE("파일")
}

/** 라이브러리에 모이는 것: 사용자가 AI에게 준 자료·첨부 + AI가 만든 코딩 외 결과물(이미지·동영상·문서 등) */
data class LibraryItem(
    val id: Long,
    val kind: LibraryKind,
    val name: String,
    /** nexus_library 폴더 안의 실제 파일 이름 */
    val path: String,
    val source: String,
    val prompt: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val sizeBytes: Long = 0L,
    val mime: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind.name).put("name", name).put("path", path)
        .put("source", source).put("prompt", prompt).put("createdAt", createdAt)
        .put("size", sizeBytes).put("mime", mime)

    companion object {
        fun fromJson(o: JSONObject): LibraryItem? {
            val kind = runCatching { LibraryKind.valueOf(o.optString("kind").uppercase()) }.getOrNull() ?: LibraryKind.FILE
            val path = o.optString("path")
            if (path.isBlank()) return null
            return LibraryItem(
                id = o.optLong("id"),
                kind = kind,
                name = o.optString("name").ifBlank { path },
                path = path,
                source = o.optString("source"),
                prompt = o.optString("prompt"),
                createdAt = o.optLong("createdAt"),
                sizeBytes = o.optLong("size"),
                mime = o.optString("mime"),
            )
        }
    }
}

/**
 * 1.0.23 — 라이브러리와 아티팩트 보관함의 경계를 정하는 순수 로직.
 *  - 아티팩트 보관함(nexus_artifacts): 오직 코딩한 결과물(HTML/CSS/JS/SVG/코드 파일)
 *  - 라이브러리(nexus_library): 사용자가 준 자료·첨부 파일 + AI가 만든 이미지·동영상·문서 등 코딩 외 모든 결과물
 */
object LibraryCodec {
    /** 코딩 결과물(아티팩트 보관함 전용) 확장자 */
    val CODE_EXTS: Set<String> = setOf(
        "html", "htm", "xhtml", "css", "js", "mjs", "cjs", "jsx", "ts", "tsx", "svg", "vue", "svelte",
        "kt", "kts", "java", "py", "rb", "php", "c", "cc", "cpp", "h", "hpp", "cs", "go", "rs", "swift",
        "dart", "sql", "sh", "bash", "zsh", "ps1", "json", "xml", "yaml", "yml", "toml", "gradle",
        "jsx", "scss", "sass", "less",
    )
    val VIDEO_EXTS: Set<String> = setOf("mp4", "mov", "mkv", "webm", "m4v", "3gp", "avi")
    val IMAGE_EXTS: Set<String> = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    val DOC_EXTS: Set<String> = setOf("docx", "doc", "pdf", "pptx", "ppt", "xlsx", "xls", "hwp", "hwpx", "txt", "csv", "rtf", "odt", "md", "markdown")

    fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    /** 코딩 결과물이라 아티팩트 보관함으로 가야 하는 파일인가 */
    fun isCodeArtifact(name: String): Boolean = extOf(name) in CODE_EXTS

    /** 결과물이 어디로 저장되어야 하는지: "artifact"(코딩) 또는 "library"(코딩 외) */
    fun destinationOf(name: String): String = if (isCodeArtifact(name)) "artifact" else "library"

    fun kindOf(name: String, mime: String = ""): LibraryKind {
        val ext = extOf(name)
        val m = mime.lowercase()
        return when {
            ext in VIDEO_EXTS || m.startsWith("video/") -> LibraryKind.VIDEO
            ext in IMAGE_EXTS || m.startsWith("image/") -> LibraryKind.IMAGE
            ext in DOC_EXTS || m.startsWith("text/") || m.contains("word") || m.contains("pdf") ||
                m.contains("sheet") || m.contains("presentation") || m.contains("officedocument") -> LibraryKind.DOCUMENT
            else -> LibraryKind.FILE
        }
    }

    fun mimeFromExt(ext: String): String = when (ext.lowercase()) {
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

    /** 파일 이름으로 쓸 수 있게 안전하게 다듬는다 (경로 기호·공백 제거) */
    fun safeName(raw: String, fallback: String = "file"): String {
        val base = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[^A-Za-z0-9._\\-가-힣]"), "_").trim('.', ' ', '_')
            .replace(Regex("_+"), "_").replace(Regex("_+\\."), ".")
        val name = cleaned.ifBlank { fallback }
        return name.take(80)
    }

    /** 같은 이름이 있으면 name-2.ext, name-3.ext … 로 바꾼다 */
    fun uniqueName(existing: Set<String>, wanted: String): String {
        if (wanted !in existing) return wanted
        val dot = wanted.lastIndexOf('.')
        val stem = if (dot > 0) wanted.substring(0, dot) else wanted
        val ext = if (dot > 0) wanted.substring(dot) else ""
        var i = 2
        while (true) {
            val cand = "$stem-$i$ext"
            if (cand !in existing) return cand
            i++
        }
    }

    fun encode(items: List<LibraryItem>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String): List<LibraryItem> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { LibraryItem.fromJson(it) } }
            .filter { it.id != 0L }
            .sortedByDescending { it.createdAt }
    } catch (e: Exception) {
        emptyList()
    }
}

/** 라이브러리 저장소: nexus_library 폴더 + library.json 목록 */
class LibraryStore(context: Context) {
    private val dir = File(context.filesDir, "nexus_library").apply { runCatching { mkdirs() } }
    private val file = File(context.filesDir, "library.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<LibraryItem>> = _items

    private fun load(): List<LibraryItem> = runCatching {
        if (!file.exists()) emptyList() else LibraryCodec.decode(file.readText())
    }.getOrDefault(emptyList())

    private fun save() {
        runCatching { file.writeText(LibraryCodec.encode(_items.value)) }
    }

    private fun nextId(): Long = maxOf(System.currentTimeMillis(), (_items.value.maxOfOrNull { it.id } ?: 0L) + 1)

    fun dir(): File = dir

    fun fileOf(item: LibraryItem): File = File(dir, item.path)

    /** nexus_library 에 새로 저장할 고유 파일 */
    fun newFile(name: String): File {
        val safe = LibraryCodec.uniqueName(_items.value.map { it.path }.toSet() + dir.listFiles()?.map { it.name }.orEmpty().toSet(), LibraryCodec.safeName(name))
        return File(dir, safe)
    }

    /**
     * AI가 만든 결과물·가져온 자료를 바이트로 저장한다.
     * 코딩 결과물(HTML/CSS/JS/SVG/코드)은 라이브러리로 오지 않는다(null) — 아티팩트 보관함 전용.
     */
    @Synchronized
    fun addBytes(bytes: ByteArray, displayName: String, source: String, prompt: String = "", mime: String = "", allowAny: Boolean = false): LibraryItem? {
        val safeName = LibraryCodec.safeName(displayName)
        if (!allowAny && LibraryCodec.isCodeArtifact(safeName)) return null
        val target = newFile(safeName)
        runCatching { target.writeBytes(bytes) }.onFailure { return null }
        return registerIn(target, safeName, source, prompt, mime)
    }

    /** 다른 곳에 이미 써 둔 파일을 복사해서 라이브러리에 넣는다. */
    @Synchronized
    fun addFile(src: File, displayName: String, source: String, prompt: String = "", mime: String = "", allowAny: Boolean = false): LibraryItem? {
        if (!src.isFile) return null
        val safeName = LibraryCodec.safeName(displayName.ifBlank { src.name })
        if (!allowAny && LibraryCodec.isCodeArtifact(safeName)) return null
        val target = newFile(safeName)
        runCatching { src.copyTo(target, overwrite = true) }.onFailure { return null }
        return registerIn(target, safeName, source, prompt, mime)
    }

    /**
     * nexus_library 안에 이미 있는 파일(동영상 다운로드, 편집 결과, 프레임)을 등록한다.
     * 폴더 밖의 파일이면 안으로 복사한다.
     */
    @Synchronized
    fun register(file: File, displayName: String, source: String, prompt: String = "", mime: String = ""): LibraryItem? {
        if (!file.isFile) return null
        val safeName = LibraryCodec.safeName(displayName.ifBlank { file.name })
        if (LibraryCodec.isCodeArtifact(safeName)) return null
        if (file.parentFile?.absolutePath == dir.absolutePath) {
            _items.value.firstOrNull { it.path == file.name }?.let { return it }
            return registerIn(file, safeName, source, prompt, mime)
        }
        return addFile(file, safeName, source, prompt, mime)
    }

    private fun registerIn(target: File, displayName: String, source: String, prompt: String, mime: String): LibraryItem {
        val m = mime.ifBlank { LibraryCodec.mimeFromExt(LibraryCodec.extOf(target.name)) }
        val item = LibraryItem(
            id = nextId(),
            kind = LibraryCodec.kindOf(target.name, m),
            name = displayName,
            path = target.name,
            source = source,
            prompt = prompt.take(400),
            createdAt = System.currentTimeMillis(),
            sizeBytes = target.length(),
            mime = m,
        )
        _items.value = (listOf(item) + _items.value).take(400)
        save()
        return item
    }

    @Synchronized
    fun delete(id: Long) {
        val item = _items.value.firstOrNull { it.id == id }
        if (item != null) runCatching { fileOf(item).delete() }
        _items.value = _items.value.filterNot { it.id == id }
        save()
    }

    @Synchronized
    fun clear() {
        _items.value.forEach { runCatching { fileOf(it).delete() } }
        _items.value = emptyList()
        save()
    }

    fun find(id: Long): LibraryItem? = _items.value.firstOrNull { it.id == id }
}
