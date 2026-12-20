package com.nexus.agent.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

/** 1.0.36 — 공개 Gist 생성 결과 */
data class GistCreated(
    val id: String,
    val owner: String,
    val htmlUrl: String,
    val rawUrl: String,
)

/**
 * 1.0.36 — 아티팩트 뷰어의 [다운로드] · [공유(웹 링크 / 파일)] · [GitHub 올리기] 로직.
 *
 * 순수 함수(URL 생성 · Gist 요청 JSON · 응답 파싱 · 파일 이름/MIME)는 단위 테스트로 검증한다.
 *  - GitHub 토큰(key_github)이 있으면 POST https://api.github.com/gists 로 공개 Gist 를 만들고
 *    `https://gist.githack.com/{owner}/{gistId}/raw/{filename}` · `https://gist.github.com/{gistId}` 링크를 만들어
 *    클립보드 복사 + Intent.ACTION_SEND 공유 시트를 띄운다.
 *  - 토큰이 없으면 캐시에 저장한 FileProvider URI 로 파일 공유 시트를 띄우고
 *    "GitHub을 연결하면 바로 열리는 웹 링크로도 공유할 수 있어요"라고 안내한다.
 */
object ArtifactShare {
    const val GIST_API = "https://api.github.com/gists"
    const val GIST_CDN = "https://gist.githack.com"
    const val NO_GITHUB_NOTICE = "GitHub을 연결하면 바로 열리는 웹 링크로도 공유할 수 있어요"

    fun gistPageUrl(gistId: String): String = "https://gist.github.com/${gistId.trim()}"

    /** githack 공개 실행 미리보기 URL */
    fun rawPreviewUrl(owner: String, gistId: String, fileName: String): String =
        "$GIST_CDN/${owner.trim()}/${gistId.trim()}/raw/${fileName.trim()}"

    /** 다운로드·공유에 쓸 안전한 파일 이름 (확장자 보장) */
    fun downloadFileName(name: String, source: String = ""): String {
        val cleaned = name.trim().substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._\\-가-힣]"), "_").trim('.', '_')
        val base = cleaned.ifBlank { "artifact" }
        if (base.contains('.')) return base
        val t = source.trimStart()
        val ext = when {
            t.startsWith("<svg", ignoreCase = true) -> "svg"
            t.contains("<html", ignoreCase = true) || t.startsWith("<!doctype", ignoreCase = true) -> "html"
            else -> "html"
        }
        return "$base.$ext"
    }

    fun mimeFor(fileName: String, source: String = ""): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "svg" -> "image/svg+xml"
        "jsx" -> "text/jsx"
        "tsx" -> "text/tsx"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        else -> if (source.trimStart().startsWith("<svg", ignoreCase = true)) "image/svg+xml" else "text/html"
    }

    /** POST /gists 요청 본문 JSON (public = true) */
    fun buildGistPayloadJson(fileName: String, content: String, description: String = "NOX artifact"): String =
        JSONObject().put("description", description.take(200)).put("public", true)
            .put(
                "files",
                JSONObject().put(fileName.trim(), JSONObject().put("content", content)),
            ).toString()

    /** 공개 Gist API 응답 JSON 파싱 */
    fun parseGistResponse(json: String): GistCreated? = runCatching {
        val o = JSONObject(json)
        val id = o.optString("id").trim()
        if (id.isBlank()) return null
        val owner = o.optJSONObject("owner")?.optString("login")?.trim().orEmpty()
        val html = o.optString("html_url").trim().ifBlank { gistPageUrl(id) }
        val files = o.optJSONObject("files")
        val firstName = files?.keys()?.asSequence()?.firstOrNull().orEmpty()
        val raw = files?.optJSONObject(firstName)?.optString("raw_url").orEmpty()
        GistCreated(id, owner, html, raw)
    }.getOrNull()

    /** 응답에서 실행 가능한 공개 웹 미리보기 URL 을 고른다 (gist.githack 우선, owner 없으면 raw_url) */
    fun previewUrlFrom(gist: GistCreated, fileName: String): String =
        if (gist.owner.isNotBlank()) rawPreviewUrl(gist.owner, gist.id, fileName) else gist.rawUrl

    /** 공유 시트에 넣을 텍스트 (미리보기 URL + Gist 페이지) */
    fun shareMessage(previewUrl: String, gist: GistCreated): String =
        "NOX가 만든 아티팩트예요. 브라우저에서 바로 열어 보세요:\n$previewUrl\n\n코드 보기: ${gist.htmlUrl}"

    /** GitHub 토큰으로 공개 Gist 를 만든다 (IO 스레드에서 호출). 실패하면 null */
    fun createGist(token: String, fileName: String, content: String, client: OkHttpClient): GistCreated? = runCatching {
        val body = buildGistPayloadJson(fileName, content).toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(GIST_API)
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "NOX-Android")
            .post(body).build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) return null
            parseGistResponse(text)
        }
    }.getOrNull()

    /** Download/NOX/ 에 실제 파일 저장 (Android 10+ MediaStore.Downloads) */
    fun saveToDownloads(context: Context, name: String, source: String): String = runCatching {
        val fileName = downloadFileName(name, source)
        val mime = mimeFor(fileName, source)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NOX")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { it.write(source.toByteArray(Charsets.UTF_8)) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return "Download/NOX/에 저장됐어요 ($fileName)"
            }
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NOX").apply { mkdirs() }
        File(dir, fileName).writeText(source)
        "Download/NOX/에 저장됐어요 ($fileName)"
    }.getOrElse { "저장하지 못했어요: ${it.message?.take(80)}" }

    /** 토큰이 없을 때: 캐시에 저장한 파일을 FileProvider URI 로 공유 시트로 띄운다 */
    fun shareAsFile(context: Context, name: String, source: String): Boolean = runCatching {
        val fileName = downloadFileName(name, source)
        val dir = File(context.cacheDir, "artifact_share").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(source)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeFor(fileName, source)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, "아티팩트 공유")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        true
    }.getOrDefault(false)

    /** 웹 미리보기 링크를 클립보드에 복사하고 텍스트 공유 시트를 띄운다 */
    fun shareText(context: Context, text: String, previewUrl: String) {
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("NOX 아티팩트 링크", previewUrl))
        }
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(send, "아티팩트 공유").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
