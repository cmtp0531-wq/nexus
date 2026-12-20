package com.nexus.agent.ui

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * 1.0.21 — 채팅 안의 코드/아티팩트 카드와 작업공간(코딩 작업실·아티팩트 보관함)을 잇는 다리.
 * 에이전트 답변에 들어 있는 ``` 코드 펜스 를 읽어 Claude Artifact 카드로 바꾸고,
 * 카드를 누르면 그 코드를 기기 안(`filesDir/nexus_artifacts`)에 저장한 뒤
 * 미리보기(아티팩트 보관함) 또는 편집기(코딩 작업실)로 이어 준다.
 */
data class CodeBlock(val lang: String, val code: String)

sealed interface MessagePart {
    data class Text(val text: String) : MessagePart
    data class Code(val block: CodeBlock) : MessagePart
}

/** 작업공간으로 넘기는 초안 — 화면이 새로 만들어질 때 한 번만 꺼내 쓴다. */
data class StudioDraft(val name: String, val source: String, val preview: Boolean)

object StudioHandoff {
    @Volatile
    private var draft: StudioDraft? = null

    fun put(value: StudioDraft) { draft = value }

    /** 화면이 새로 그려질 때 읽기만 한다 (구성이 취소됐다 다시 그려져도 초안을 잃지 않게). */
    fun peek(): StudioDraft? = draft

    /** 화면이 실제로 초안을 받아 간 뒤 지운다. */
    fun clear() { draft = null }
}

/** ```lang ... ``` 코드 블록과 일반 글을 순서대로 나눈다. 닫히지 않은 마지막 블록도 코드로 본다. */
fun splitMessage(text: String): List<MessagePart> {
    val parts = mutableListOf<MessagePart>()
    var idx = 0
    while (idx < text.length) {
        val start = text.indexOf("```", idx)
        if (start < 0) {
            parts += MessagePart.Text(text.substring(idx))
            break
        }
        if (start > idx) parts += MessagePart.Text(text.substring(idx, start))
        val headerEnd = text.indexOf('\n', start + 3)
        if (headerEnd < 0) {
            parts += MessagePart.Text(text.substring(start))
            break
        }
        val lang = text.substring(start + 3, headerEnd).trim().lowercase().take(20)
        val close = text.indexOf("```", headerEnd + 1)
        if (close < 0) {
            parts += MessagePart.Code(CodeBlock(lang, text.substring(headerEnd + 1).trimEnd()))
            break
        }
        parts += MessagePart.Code(CodeBlock(lang, text.substring(headerEnd + 1, close).trimEnd()))
        idx = close + 3
    }
    return parts.filter { it !is MessagePart.Text || it.text.isNotBlank() }
}

private val codeExtMap = mapOf(
    "html" to "html", "htm" to "html", "xhtml" to "html",
    "svg" to "svg",
    // 1.0.34 — JSX/TSX 는 이제 React 아티팩트로 실제 실행한다 (js 로 뭉개지 않는다)
    "js" to "js", "javascript" to "js", "mjs" to "js",
    "jsx" to "jsx", "react" to "jsx",
    "tsx" to "tsx", "react-ts" to "tsx",
    "css" to "css",
    "json" to "json",
    "kotlin" to "kt", "kt" to "kt", "kts" to "kt",
    "python" to "py", "py" to "py",
    "java" to "java",
    "ts" to "ts", "typescript" to "ts",
    "xml" to "xml", "markdown" to "md", "md" to "md",
    "sql" to "sql", "sh" to "sh", "bash" to "sh",
)

/** 코드 블록의 확장자. 언어 표시가 없으면 내용을 보고 HTML/SVG 를 추정한다. */
fun codeExtension(lang: String, code: String): String {
    codeExtMap[lang.trim().lowercase()]?.let { return it }
    val t = code.trimStart().lowercase()
    if (t.startsWith("<!doctype html") || t.startsWith("<html")) return "html"
    if (t.startsWith("<svg")) return "svg"
    return "txt"
}

/** 앱 안에서 바로 실행(미리보기)할 수 있는 아티팩트 종류인지 (1.0.34 — jsx/tsx React 추가) */
fun isPreviewableExt(ext: String): Boolean =
    ext == "html" || ext == "svg" || ext == "js" || ext == "css" || ext == "jsx" || ext == "tsx"

fun artifactKind(lang: String, code: String): String = when (codeExtension(lang, code)) {
    "html" -> "HTML"
    "svg" -> "SVG"
    "js" -> "JavaScript"
    "jsx" -> "React (JSX)"
    "tsx" -> "React (TSX)"
    "css" -> "CSS"
    "json" -> "JSON"
    "kt" -> "Kotlin"
    "py" -> "Python"
    "java" -> "Java"
    "ts" -> "TypeScript"
    "xml" -> "XML"
    "md" -> "Markdown"
    "sql" -> "SQL"
    "sh" -> "Shell"
    else -> lang.trim().uppercase().ifBlank { "코드" }
}

private fun htmlTitle(code: String): String? {
    Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(code)
        ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
    Regex("<h1[^>]*>([\\s\\S]*?)</h1>", RegexOption.IGNORE_CASE).find(code)
        ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
    return null
}

private fun slugify(raw: String): String {
    val sb = StringBuilder()
    for (ch in raw.lowercase()) {
        when {
            ch in 'a'..'z' || ch in '0'..'9' -> sb.append(ch)
            ch == ' ' || ch == '-' || ch == '_' || ch == '.' -> sb.append('-')
        }
    }
    return sb.toString().replace(Regex("-+"), "-").trim('-').take(40)
}

/** `<title>`/`<h1>` 에서 이름을 따와 파일 이름을 만든다. */
fun artifactFileName(block: CodeBlock, index: Int): String {
    val ext = codeExtension(block.lang, block.code)
    val base = htmlTitle(block.code)?.let { slugify(it) }?.takeIf { it.isNotBlank() } ?: "artifact"
    val suffix = if (index > 0) "-${index + 1}" else ""
    return "$base$suffix.$ext"
}

/** 사용자가 적은 이름을 안전한 파일 이름으로 다듬는다. */
fun safeArtifactName(raw: String, fallbackExt: String = "html"): String {
    val cleaned = File(raw.trim().ifBlank { "untitled.$fallbackExt" }).name
        .replace(Regex("[^A-Za-z0-9._\\-가-힣]"), "_")
        .trim('.', '_')
    val name = cleaned.ifBlank { "untitled.$fallbackExt" }
    return if (name.contains('.')) name else "$name.$fallbackExt"
}

fun artifactsDir(context: Context): File = File(context.filesDir, "nexus_artifacts").apply { mkdirs() }

/** 1.0.23 — 아티팩트 보관함은 오직 코딩 결과물(HTML/CSS/JS/SVG/코드 파일)만 보여 준다 */
fun listArtifacts(context: Context): List<File> =
    artifactsDir(context).listFiles()?.filter { it.isFile && !it.name.startsWith(".") && com.nexus.agent.data.LibraryCodec.isCodeArtifact(it.name) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()

/** 아티팩트를 기기 안에 저장하고 실제 저장된 파일 이름을 돌려준다. */
fun saveArtifact(context: Context, rawName: String, source: String): String {
    val name = safeArtifactName(rawName)
    runCatching { File(artifactsDir(context), name).writeText(source) }
    return name
}

/**
 * 1.0.34 — 코드 결과물은 아티팩트 보관함으로, 문서 같은 비코딩 결과물은 라이브러리로.
 * 채팅 카드·아티팩트 뷰어·자동화 협업실 모두 이 한 곳을 쓴다.
 */
fun saveArtifactAuto(context: Context, rawName: String, source: String): String {
    val name = safeArtifactName(rawName)
    if (com.nexus.agent.data.LibraryCodec.isCodeArtifact(name)) {
        saveArtifact(context, name, source)
    } else {
        runCatching {
            (context.applicationContext as? com.nexus.agent.NexusApp)?.library
                ?.addBytes(source.toByteArray(Charsets.UTF_8), name, "NOX 문서")
        }
    }
    return name
}

/**
 * 1.0.34 — React / JSX / TSX 코드인지 판별한다 (순수 로직, 단위 테스트 대상).
 * 확장자가 jsx/tsx 이거나, import React · ReactDOM · export default · JSX 태그 문법이 보이면 React 로 본다.
 */
fun isReactArtifact(name: String, code: String): Boolean {
    val lowerName = name.trim().lowercase()
    if (lowerName.endsWith(".jsx") || lowerName.endsWith(".tsx") || lowerName.endsWith(".react")) return true
    val c = code
    if (Regex("""(?:import|from)\s*['\"]react(?:-dom)?(?:/client)?['\"]""").containsMatchIn(c)) return true
    if (c.contains("ReactDOM") || c.contains("React.createElement") || c.contains("createRoot(")) return true
    if (Regex("""\bexport\s+default\s+(?:async\s+)?(?:function|class|const|let|var|\(|[A-Za-z_$])""").containsMatchIn(c)) return true
    // return ( <div ... ) 같은 JSX 반환
    if (Regex("""return\s*\(?\s*<[A-Za-z][\w.]*[\s>/]""").containsMatchIn(c)) return true
    // 컴포넌트 함수 + 대문자/닫힘 태그 조합
    if (Regex("""<[A-Z][A-Za-z0-9]*[\s>]""").containsMatchIn(c) && Regex("""\bfunction\s+[A-Z]\w*\s*\(""").containsMatchIn(c)) return true
    return false
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
