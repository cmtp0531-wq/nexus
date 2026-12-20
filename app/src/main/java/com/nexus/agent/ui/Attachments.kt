package com.nexus.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import com.nexus.agent.agent.ChatAttachment
import com.nexus.agent.agent.WebTools
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 1.0.25 — 첨부 제한 해제.
 *  - 텍스트 파일: 8,000자 제한 → 최대 240,000자 까지 읽는다.
 *  - APK · ZIP · AAR · JAR · XAPK : ZipInputStream 으로 내부 구조(엔트리 목록·용량·dex/lib/assets/META-INF·AndroidManifest 추출 문자열)와
 *    텍스트 엔트리 내용을 뽑아 AI 가 실제로 분석할 수 있게 한다.
 *  - DOCX : word/document.xml 본문 텍스트 추출.
 *  - PDF · XLSX · PPTX · 기타 대용량 바이너리 : null 로 튕기지 않고 파일명·용량·추출 가능 텍스트를 담아 정상 첨부한다.
 *  - 이미지 : readBytes() 통째 로딩 대신 openInputStream 스트리밍 inJustDecodeBounds + inSampleSize 로 디코딩해 고화질 사진 OOM 방지.
 */
object AttachmentReader {
    /** 1.0.25 — 텍스트 파일 최대 100만 자까지 읽는다 (사용자 지정) */
    const val MAX_TEXT_CHARS = 1_000_000
    private const val MAX_IMAGE_SIDE = 1600
    private const val MAX_ZIP_LIST = 400
    private const val MAX_ZIP_TEXT_TOTAL = 140_000
    private const val MAX_ZIP_ENTRY_TEXT = 24_000

    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "csv", "json", "xml", "html", "htm", "css", "js", "mjs", "cjs", "jsx", "ts", "tsx",
        "kt", "kts", "java", "py", "rb", "php", "c", "cc", "cpp", "h", "hpp", "cs", "go", "rs", "swift", "dart", "sql",
        "sh", "bash", "zsh", "ps1", "yaml", "yml", "toml", "gradle", "properties", "ini", "cfg", "conf", "log", "srt", "vtt",
        "rtf", "svg", "vue", "svelte", "gitignore", "env",
    )
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val ZIP_EXTS = setOf("apk", "zip", "jar", "aar", "xapk", "apks", "aab", "xlsx", "pptx", "odt", "ods", "odp", "epub")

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

    fun fileSize(context: Context, uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val s = c.getLong(0)
                    if (s > 0) return s
                }
            }
        }
        runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { return it.length } }
        return -1L
    }

    private fun mimeForExt(ext: String): String = when (ext) {
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "pdf" -> "application/pdf"
        "json" -> "application/json"
        "html", "htm" -> "text/html"
        in TEXT_EXTS -> "text/plain"
        in IMAGE_EXTS -> "image/*"
        else -> "application/octet-stream"
    }

    fun read(context: Context, uri: Uri): ChatAttachment? {
        val name = fileName(context, uri)
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return runCatching {
            if (mime.startsWith("image/") || ext in IMAGE_EXTS) {
                val b64 = encodeImage(context, uri)
                if (b64 != null) return@runCatching ChatAttachment(name, mime.ifBlank { mimeForExt(ext) }, imageJpegB64 = b64)
                // 이미지를 못 읽어도 null 로 튕기지 않고 설명 텍스트로 첨부한다
                val size = fileSize(context, uri)
                return@runCatching ChatAttachment(
                    name, mime.ifBlank { mimeForExt(ext) },
                    text = "[첨부 이미지] $name · ${sizeLabel(size)} — 이미지를 디코딩하지 못했어요(형식 ${if (ext.isNotBlank()) ".$ext" else mime.ifBlank { "알 수 없음" }}).",
                )
            }
            val text = extractText(context, uri, name, mime, ext)
            ChatAttachment(name, mime.ifBlank { mimeForExt(ext) }, text = text.take(MAX_TEXT_CHARS))
        }.getOrNull() ?: ChatAttachment(
            name,
            mime.ifBlank { mimeForExt(ext) },
            text = "[첨부 파일] $name · ${sizeLabel(fileSize(context, uri))} — 내용을 읽지 못했지만 첨부되었습니다.",
        )
    }

    /** 확장자·MIME 에 맞는 본문 텍스트 추출 (어떤 형식이어도 설명 문자열은 돌려준다) */
    fun extractText(context: Context, uri: Uri, name: String, mime: String, ext: String): String {
        val size = fileSize(context, uri)
        val header = "[첨부 파일] $name · ${sizeLabel(size)}${if (mime.isNotBlank()) " · $mime" else ""}\n\n"
        return try {
            when {
                ext == "docx" -> header + readDocx(context, uri).ifBlank { "(docx 본문 텍스트를 찾지 못했어요)" }
                ext == "pdf" || mime == "application/pdf" -> header + readPdf(context, uri)
                ext in TEXT_EXTS || mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("javascript") -> {
                    val raw = readTextStream(context, uri, MAX_TEXT_CHARS) ?: "(텍스트를 읽지 못했어요)"
                    val text = if (ext == "html" || ext == "htm" || mime.contains("html")) WebTools.htmlToText(raw) else raw
                    header + text
                }
                ext in ZIP_EXTS || mime.contains("zip") || mime.contains("android.package-archive") || mime.contains("officedocument") || mime.contains("openxmlformats") ->
                    header + readZip(context, uri, name, ext)
                else -> {
                    // 알 수 없는 바이너리도 곧바로 텍스트로 읽히면 읽고, 아니면 파일 정보를 설명으로 남긴다
                    val peek = runCatching { readBytesUpTo(context, uri, 4096) }.getOrNull()
                    val looksText = peek != null && peek.isNotEmpty() && peek.count { it == 0.toByte() } == 0 &&
                        peek.all { b -> val c = b.toInt() and 0xFF; c == 9 || c == 10 || c == 13 || c in 32..126 || c >= 128 }
                    if (looksText) {
                        val full = readTextStream(context, uri, MAX_TEXT_CHARS) ?: ""
                        header + full
                    } else {
                        header + "[바이너리 파일] 텍스트로 바로 추출할 수 없는 형식(${ext.ifBlank { mime.ifBlank { "알 수 없음" } }})입니다. 파일 이름·크기·형식으로 판단하세요."
                    }
                }
            }
        } catch (e: Exception) {
            header + "(내용 추출 오류: ${e.javaClass.simpleName} ${e.message.orEmpty().take(120)})"
        }
    }

    private fun sizeLabel(bytes: Long): String = when {
        bytes < 0 -> "크기 알 수 없음"
        bytes >= 1_048_576 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun readTextStream(context: Context, uri: Uri, maxChars: Int): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { r ->
            val sb = StringBuilder()
            val buf = CharArray(8192)
            while (sb.length < maxChars) {
                val n = r.read(buf, 0, minOf(buf.size, maxChars - sb.length))
                if (n <= 0) break
                sb.append(buf, 0, n)
            }
            sb.toString()
        }
    }.getOrNull()

    private fun readBytesUpTo(context: Context, uri: Uri, max: Int): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (out.size() < max) {
                val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    // ─────────── 이미지: 스트리밍 디코딩으로 OOM 방지 ───────────

    /** URI 이미지를 openInputStream 스트리밍으로 두 번(bounds → 샘플링 디코드) 읽어 JPEG Base64 로 만든다. */
    fun encodeImage(context: Context, uri: Uri, maxDim: Int = MAX_IMAGE_SIDE): String? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp: Bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    /** 1.0.22 호환: 이미 메모리에 올라온 바이트를 줄여 JPEG Base64 로. */
    fun encodeImage(raw: ByteArray): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_SIDE || bounds.outHeight / sample > MAX_IMAGE_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    // ─────────── DOCX ───────────

    /** .docx 의 word/document.xml 에서 본문 텍스트를 꺼낸다. */
    fun readDocx(context: Context, uri: Uri): String {
        val xml = readZipEntryText(context, uri, "word/document.xml", 8_000_000) ?: return ""
        return docxXmlToText(xml)
    }

    /** 순수 로직: WordprocessingML 본문 XML → 평문 (단위 테스트 대상) */
    fun docxXmlToText(xml: String): String {
        var s = xml
        s = s.replace(Regex("(?i)</w:p\\s*>"), "\n")
        s = s.replace(Regex("(?i)<w:tab\\s*/>"), "\t")
        s = s.replace(Regex("(?i)<w:br\\s*/>"), "\n")
        s = s.replace(Regex("(?s)<w:instrText[^>]*>.*?</w:instrText>"), "")
        s = s.replace(Regex("<[^>]+>"), "")
        s = WebTools.decodeEntities(s)
        return s.lines().map { it.trimEnd() }.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    private fun readZipEntryText(context: Context, uri: Uri, entryName: String, maxBytes: Int): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    if (!e.isDirectory && e.name.equals(entryName, ignoreCase = true)) {
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (out.size() < maxBytes) {
                            val n = zip.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        return@use out.toString(Charsets.UTF_8.name())
                    }
                    e = zip.nextEntry
                }
                null
            }
        }
    }.getOrNull()

    // ─────────── APK · ZIP · 대용량 아카이브 ───────────

    private val TEXT_ENTRY_EXTS = setOf(
        "txt", "md", "json", "xml", "html", "htm", "css", "js", "mjs", "ts", "kt", "kts", "java", "py", "gradle", "properties",
        "yml", "yaml", "toml", "cfg", "ini", "csv", "mf", "sf", "rsa", "dsa", "ec", "pro", "svg", "sql", "sh", "log",
    )

    /**
     * ZipInputStream 으로 APK/ZIP 내부를 훑어 ① 구조 요약 ② 핵심 파일 내용 ③ 텍스트 엔트리 내용을 뽑는다.
     * 스트리밍으로 한 번만 읽으며, 엔트리 메타데이터는 최대 MAX_ZIP_LIST 개만 보관한다.
     */
    fun readZip(context: Context, uri: Uri, fileName: String, ext: String): String {
        val entries = mutableListOf<String>()
        var total = 0
        var totalUncompressed = 0L
        val dex = mutableListOf<String>()
        val libs = mutableMapOf<String, Int>()
        val assets = mutableListOf<String>()
        val metaInf = mutableListOf<String>()
        val resFiles = mutableListOf<String>()
        val topLevel = mutableMapOf<String, Int>()
        val textChunks = StringBuilder()
        var manifestBytes: ByteArray? = null
        var resourcesSize = -1L
        var signed = false
        var interestingCount = 0
        val textExts = TEXT_ENTRY_EXTS

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(BufferedInputStream(raw)).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        total++
                        val n = e.name
                        if (!e.isDirectory) {
                            totalUncompressed += e.size.coerceAtLeast(0)
                            val top = n.substringBefore('/')
                            topLevel[top] = (topLevel[top] ?: 0) + 1
                            if (entries.size < MAX_ZIP_LIST) entries += "$n (${sizeLabel(e.size)})"
                            when {
                                n.startsWith("classes") && n.endsWith(".dex") -> dex += "$n (${sizeLabel(e.size)})"
                                n.startsWith("lib/") && n.endsWith(".so") -> {
                                    val abi = n.split('/').getOrNull(1) ?: "?"
                                    libs[abi] = (libs[abi] ?: 0) + 1
                                }
                                n.startsWith("assets/") -> if (assets.size < 80) assets += "$n (${sizeLabel(e.size)})"
                                n.startsWith("META-INF/") -> if (metaInf.size < 40) metaInf += "$n (${sizeLabel(e.size)})"
                                n.startsWith("res/") -> if (resFiles.size < 30) resFiles += "$n (${sizeLabel(e.size)})"
                            }
                            if (n == "AndroidManifest.xml") {
                                signed = signed || metaInf.any { it.endsWith(".RSA") || it.endsWith(".SF") || it.endsWith(".EC") }
                                manifestBytes = readEntryBounded(zip, 4_000_000)
                                interestingCount++
                            } else if (n == "resources.arsc") {
                                resourcesSize = e.size
                                interestingCount++
                            } else if (n == "apktool.yml" || n == "AndroidManifest.xml.txt") {
                                val t = readEntryBoundedText(zip, 60_000)
                                if (t.isNotBlank()) { textChunks.append("### ").append(n).append('\n').append(t).append("\n\n"); interestingCount++ }
                            } else {
                                val entryExt = n.substringAfterLast('.', "").lowercase(Locale.US)
                                val smallEnough = e.size <= 0 || e.size <= MAX_ZIP_ENTRY_TEXT
                                if (entryExt in textExts && smallEnough && textChunks.length < MAX_ZIP_TEXT_TOTAL && interestingCount < 30) {
                                    val t = readEntryBoundedText(zip, MAX_ZIP_ENTRY_TEXT)
                                    if (t.isNotBlank()) {
                                        textChunks.append("### ").append(n).append('\n').append(t.take(MAX_ZIP_ENTRY_TEXT)).append("\n\n")
                                    }
                                    interestingCount++
                                }
                            }
                        }
                        e = zip.nextEntry
                    }
                }
            }
        }

        if (total == 0) return "[아카이브] $fileName — 압축 엔트리를 읽지 못했어요(손상되었거나 ZIP 형식이 아닐 수 있어요)."

        val sb = StringBuilder()
        sb.append("[").append(if (ext == "apk" || ext == "xapk" || ext == "apks") "APK 분석" else "ZIP/아카이브 분석").append("] ").append(fileName).append('\n')
        sb.append("엔트리 ").append(total).append("개 · 압축 전 합계 ").append(sizeLabel(totalUncompressed)).append('\n')
        if (ext == "apk" || manifestBytes != null || dex.isNotEmpty()) {
            sb.append("\n== APK 구조 요약 ==\n")
            sb.append("- AndroidManifest.xml: ").append(if (manifestBytes != null) "있음 (${sizeLabel(manifestBytes!!.size.toLong())}, 바이너리 AXML)" else "없음").append('\n')
            if (resourcesSize >= 0) sb.append("- resources.arsc: ${sizeLabel(resourcesSize)} (리소스 테이블)\n")
            sb.append("- dex: ").append(if (dex.isEmpty()) "없음" else dex.joinToString(", ")).append('\n')
            sb.append("- lib/ ABI: ").append(if (libs.isEmpty()) "없음" else libs.entries.joinToString(", ") { "${it.key} (${it.value}개 .so)" }).append('\n')
            sb.append("- 서명 파일(META-INF RSA/SF/EC): ").append(if (metaInf.any { it.endsWith(".RSA)") || it.endsWith(".SF)") || it.endsWith(".EC)") }) "있음" else "없음(또는 다른 서명 방식)").append('\n')
            if (topLevel.isNotEmpty()) sb.append("- 최상위 구성: ").append(topLevel.entries.sortedByDescending { it.value }.take(12).joinToString(", ") { "${it.key}/ (${it.value})" }).append('\n')
            if (assets.isNotEmpty()) sb.append("\n== assets/ (").append(assets.size).append("개) ==\n").append(assets.joinToString("\n")).append('\n')
            if (metaInf.isNotEmpty()) sb.append("\n== META-INF/ ==\n").append(metaInf.joinToString("\n")).append('\n')
            manifestBytes?.let { bytes ->
                val strings = axmlStrings(bytes)
                if (strings.isNotEmpty()) {
                    sb.append("\n== AndroidManifest.xml 에서 추출한 문자열 (패키지·권한·컴포넌트 단서) ==\n")
                    sb.append(strings.take(160).joinToString("\n")).append('\n')
                }
            }
        }
        sb.append("\n== 파일 목록 (상위 ").append(minOf(entries.size, MAX_ZIP_LIST)).append("개) ==\n")
        sb.append(entries.joinToString("\n")).append('\n')
        if (textChunks.isNotBlank()) {
            sb.append("\n== 텍스트 엔트리 내용 ==\n")
            sb.append(textChunks.toString().take(MAX_ZIP_TEXT_TOTAL))
        }
        return sb.toString().take(MAX_TEXT_CHARS)
    }

    private fun readEntryBounded(zip: ZipInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < maxBytes) {
            val n = zip.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun readEntryBoundedText(zip: ZipInputStream, maxBytes: Int): String {
        val bytes = readEntryBounded(zip, maxBytes)
        return String(bytes, Charsets.UTF_8).replace("\u0000", "")
    }

    /**
     * 바이너리 AndroidManifest.xml(AXML) · 리소스에서 사람이 읽을 수 있는 문자열(UTF-8/UTF-16LE)을 뽑는다.
     * 패키지명·권한(android.permission.*)·액티비티 이름 같은 단서를 얻기 위한 최소 휴리스틱.
     */
    fun axmlStrings(bytes: ByteArray): List<String> {
        val out = LinkedHashSet<String>()
        // UTF-16LE 문자열 풀 (AXML 의 StringPool 은 대개 UTF-16LE)
        var i = 0
        val sb = StringBuilder()
        fun flush() {
            val s = sb.toString().trim()
            if (s.length >= 4 && s.length <= 200 && s.any { it.isLetter() }) out += s
            sb.clear()
        }
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt() and 0xFF
            val code = lo or (hi shl 8)
            val ch = code.toChar()
            if (code == 0x0000) { flush(); i += 2; continue }
            if (ch.isLetterOrDigit() || ch in "._$/:@-()가나다 " || code in 0xAC00..0xD7A3 || code in 0x3131..0x318E) {
                sb.append(ch)
            } else flush()
            i += 2
        }
        flush()
        // UTF-8 연속 문자열(패키지명·권한 등)
        val raw = String(bytes, Charsets.ISO_8859_1)
        Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+){2,}").findAll(raw).forEach { m ->
            val s = m.value.trim('.')
            if (s.length in 4..160) out += s
        }
        return out.filter { s ->
            val l = s.lowercase()
            l.contains("permission") || l.contains("android") || l.contains("activity") || l.contains("service") || l.contains("receiver") ||
                l.contains("provider") || l.contains("application") || l.contains("package") || l.contains("intent") || l.contains("version") ||
                l.contains("manifest") || l.contains("theme") || l.contains("label") || l.contains(".") ||
                s.any { it.code in 0xAC00..0xD7A3 }
        }.distinct().take(220)
    }

    // ─────────── PDF ───────────

    private fun readPdf(context: Context, uri: Uri): String {
        val notes = StringBuilder()
        val fd: ParcelFileDescriptor? = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (fd == null) return "PDF 문서 — 파일을 열지 못했어요."
        runCatching {
            PdfRenderer(fd).use { pdf ->
                val count = pdf.pageCount
                notes.append("PDF 문서 · 전체 ${count}쪽\n")
                // Android 15(API 35)+ 는 PDF 안의 글자를 바로 뽑는다
                if (Build.VERSION.SDK_INT >= 35) {
                    val sb = StringBuilder()
                    val pages = minOf(count, 40)
                    for (i in 0 until pages) {
                        runCatching {
                            pdf.openPage(i).use { page ->
                                val txt = page.textContents.joinToString("\n") { it.text }
                                if (txt.isNotBlank()) sb.append("── ${i + 1}쪽 ──\n").append(txt.trim()).append("\n")
                            }
                        }
                    }
                    if (sb.isNotBlank()) notes.append("\n").append(sb.toString().take(MAX_TEXT_CHARS - 200))
                    else notes.append("(PDF 안에서 글자를 바로 추출하지 못했어요 — 스캔본이거나 이 Android 버전이 글자 추출을 지원하지 않습니다.)")
                } else {
                    notes.append("(이 Android 버전은 PDF 글자 추출을 지원하지 않아 파일 이름·쪽수로만 첨부돼요. 필요하면 PDF 뷰어로 열어 화면을 보거나 페이지 이미지로 판독해야 해요.)")
                }
            }
        }.onFailure { notes.append("PDF 를 읽지 못했어요: ${it.message?.take(120)}") }
        runCatching { fd.close() }
        return notes.toString()
    }
}
