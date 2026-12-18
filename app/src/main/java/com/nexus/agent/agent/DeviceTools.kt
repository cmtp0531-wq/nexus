package com.nexus.agent.agent

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.LlmRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 앱 실행, 일정, 알람, 파일 같은 직접 실행 도구 */
object DeviceTools {

    data class AppEntry(val label: String, val pkg: String)

    private var appsCache: List<AppEntry> = emptyList()
    private var appsCacheAt = 0L

    fun launchableApps(ctx: Context): List<AppEntry> {
        val now = System.currentTimeMillis()
        if (appsCache.isNotEmpty() && now - appsCacheAt < 60_000) return appsCache
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val list = infos
            .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label }
        appsCache = list; appsCacheAt = now
        return list
    }

    private val aliases: Map<String, List<String>> = mapOf(
        "인터넷" to listOf("com.sec.android.app.sbrowser", "com.android.chrome"),
        "브라우저" to listOf("com.sec.android.app.sbrowser", "com.android.chrome"),
        "삼성인터넷" to listOf("com.sec.android.app.sbrowser"),
        "크롬" to listOf("com.android.chrome"),
        "chrome" to listOf("com.android.chrome"),
        "파일" to listOf("com.sec.android.app.myfiles", "com.google.android.documentsui"),
        "내파일" to listOf("com.sec.android.app.myfiles"),
        "파일관리자" to listOf("com.sec.android.app.myfiles", "com.google.android.documentsui"),
        "캘린더" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "일정" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "달력" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "노트" to listOf("com.samsung.android.app.notes"),
        "메모" to listOf("com.samsung.android.app.notes", "com.google.android.keep"),
        "삼성노트" to listOf("com.samsung.android.app.notes"),
        "설정" to listOf("com.android.settings"),
        "유튜브" to listOf("com.google.android.youtube"),
        "카메라" to listOf("com.sec.android.app.camera"),
        "갤러리" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "사진" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "플레이스토어" to listOf("com.android.vending"),
        "시계" to listOf("com.sec.android.app.clockpackage"),
        "알람" to listOf("com.sec.android.app.clockpackage"),
        "계산기" to listOf("com.sec.android.app.popupcalculator"),
        "지메일" to listOf("com.google.android.gm"),
        "메일" to listOf("com.google.android.gm", "com.samsung.android.email.provider"),
        "문서" to listOf("com.google.android.apps.docs.editors.docs", "com.hancom.office.editor.hidden", "com.microsoft.office.officehubrow"),
        "구글문서" to listOf("com.google.android.apps.docs.editors.docs"),
        "드라이브" to listOf("com.google.android.apps.docs"),
        "지도" to listOf("com.google.android.apps.maps", "net.daum.android.map", "com.nhn.android.nmap"),
        "카카오톡" to listOf("com.kakao.talk"),
        "메시지" to listOf("com.samsung.android.messaging", "com.google.android.apps.messaging"),
    )

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[\\s_\\-·.]"), "")

    /** 빠른 처리용: 이름이 앱과 확실히 맞을 때만 돌려준다 (애매하면 null → AI 에게 맡김). */
    fun findAppStrict(ctx: Context, name: String): AppEntry? {
        val q = norm(name)
        if (q.length < 2) return null
        val apps = launchableApps(ctx)
        return aliases[q]?.firstNotNullOfOrNull { pkg -> apps.firstOrNull { it.pkg == pkg } }
            ?: apps.firstOrNull { norm(it.label) == q }
            ?: apps.filter { norm(it.label).startsWith(q) }.minByOrNull { it.label.length }
    }

    fun openApp(ctx: Context, name: String): Pair<Boolean, String> {
        val apps = launchableApps(ctx)
        val q = norm(name)
        if (q.isEmpty()) return false to "앱 이름이 비어 있습니다."
        val byAlias = aliases[q]?.firstNotNullOfOrNull { pkg -> apps.firstOrNull { it.pkg == pkg } }
        val best = byAlias
            ?: apps.firstOrNull { norm(it.label) == q }
            ?: apps.firstOrNull { it.pkg.equals(name.trim(), ignoreCase = true) }
            ?: apps.filter { norm(it.label).contains(q) }.minByOrNull { it.label.length }
            ?: apps.filter { q.contains(norm(it.label)) && norm(it.label).length >= 2 }.maxByOrNull { it.label.length }
            ?: apps.firstOrNull { it.pkg.lowercase().contains(q) }
        if (best == null) {
            val similar = apps.filter { a -> q.any { ch -> norm(a.label).contains(ch) } }.take(12).joinToString(", ") { it.label }
            return false to "'$name' 앱을 찾지 못했습니다. 비슷한 앱: $similar"
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(best.pkg)
            ?: return false to "${best.label} 앱을 실행할 수 없습니다."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            ctx.startActivity(launch)
            true to "${best.label}(${best.pkg}) 실행"
        } catch (e: Exception) {
            false to "${best.label} 실행 실패: ${e.message}"
        }
    }

    fun openUrl(ctx: Context, url: String): Pair<Boolean, String> {
        val u = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(url)) url else "https://$url"
        return try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "주소 열기: $u"
        } catch (e: Exception) {
            false to "주소를 열 수 없음: ${e.message}"
        }
    }

    /**
     * 앱(유튜브·크롬) 안에서 검색 결과를 바로 연다. 해당 앱이 없으면 기본 브라우저로 같은 주소를 연다.
     * 둘 다 실패하면 false → 호출부가 AI 루프로 넘긴다.
     */
    fun openSearch(ctx: Context, target: FastPath.SearchTarget, query: String): Pair<Boolean, String> {
        val enc = java.net.URLEncoder.encode(query, "UTF-8")
        val (pkg, url) = when (target) {
            FastPath.SearchTarget.YOUTUBE -> "com.google.android.youtube" to "https://www.youtube.com/results?search_query=$enc"
            FastPath.SearchTarget.CHROME -> "com.android.chrome" to "https://www.google.com/search?q=$enc"
        }
        val installed = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        fun fire(withPkg: Boolean): Boolean = try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (withPkg) i.setPackage(pkg)
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
        return when {
            installed && fire(true) -> true to "${target.label}에서 '$query' 검색 실행"
            fire(false) -> true to "기본 브라우저에서 '$query' 검색 실행"
            else -> false to "검색 화면을 열지 못했습니다."
        }
    }

    fun setAlarm(ctx: Context, hour: Int, minute: Int, message: String): Pair<Boolean, String> = try {
        ctx.startActivity(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, message)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true to "알람 설정: %02d:%02d %s".format(hour, minute, message)
    } catch (e: Exception) {
        false to "알람 설정 실패: ${e.message}"
    }

    fun setTimer(ctx: Context, seconds: Int, message: String): Pair<Boolean, String> = try {
        ctx.startActivity(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, message)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true to "타이머 ${seconds}초 시작"
    } catch (e: Exception) {
        false to "타이머 설정 실패: ${e.message}"
    }

    // ─────────── 일정 ───────────

    private fun granted(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    private fun dayStart(spec: String?): Calendar {
        val c = Calendar.getInstance()
        val s = spec?.trim()?.lowercase().orEmpty()
        when (s) {
            "", "today", "오늘" -> {}
            "tomorrow", "내일" -> c.add(Calendar.DAY_OF_MONTH, 1)
            "모레" -> c.add(Calendar.DAY_OF_MONTH, 2)
            "yesterday", "어제" -> c.add(Calendar.DAY_OF_MONTH, -1)
            else -> runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s) }.getOrNull()?.let { c.time = it }
        }
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c
    }

    fun readCalendar(ctx: Context, start: String?, days: Int): Pair<Boolean, String> {
        if (!granted(ctx, Manifest.permission.READ_CALENDAR)) {
            return false to "캘린더 읽기 권한이 없습니다. NEXUS 설정 → 화면 제어 권한에서 캘린더 권한을 켜야 합니다. (대신 캘린더 앱을 열어 화면으로 확인할 수 있음)"
        }
        val begin = dayStart(start).timeInMillis
        val end = begin + days.coerceIn(1, 31) * 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, begin); ContentUris.appendId(it, end)
        }.build()
        val proj = arrayOf(
            CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
        )
        val fmtDay = SimpleDateFormat("MM-dd(E)", Locale.KOREAN)
        val fmtTime = SimpleDateFormat("HH:mm", Locale.KOREAN)
        val lines = mutableListOf<String>()
        ctx.contentResolver.query(uri, proj, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && lines.size < 80) {
                val title = c.getString(0) ?: "(제목 없음)"
                val b = Date(c.getLong(1)); val e = Date(c.getLong(2))
                val allDay = c.getInt(3) == 1
                val loc = c.getString(4).orEmpty()
                lines += "${fmtDay.format(b)} " + (if (allDay) "종일" else "${fmtTime.format(b)}~${fmtTime.format(e)}") +
                    " $title" + (if (loc.isNotBlank()) " @$loc" else "")
            }
        }
        val range = "${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(begin))} 부터 ${days}일"
        return true to if (lines.isEmpty()) "$range: 일정 없음" else "$range 일정:\n" + lines.joinToString("\n")
    }

    private fun parseDateTime(s: String): Pair<Long, Boolean>? {
        val t = s.trim().replace('T', ' ')
        listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd H:mm", "yyyy-MM-dd HH:mm:ss").forEach { f ->
            runCatching { SimpleDateFormat(f, Locale.US).parse(t) }.getOrNull()?.let { return it.time to false }
        }
        runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(t) }.getOrNull()?.let { return it.time to true }
        return null
    }

    fun addEvent(ctx: Context, title: String, start: String, end: String?, location: String, description: String): Pair<Boolean, String> {
        val (startMs, allDayGuess) = parseDateTime(start) ?: return false to "시작 시각 형식이 잘못됨 (예: 2026-12-18 15:00)"
        val endMs = end?.let { parseDateTime(it)?.first } ?: (startMs + if (allDayGuess) 86_400_000L else 3_600_000L)

        if (granted(ctx, Manifest.permission.WRITE_CALENDAR) && granted(ctx, Manifest.permission.READ_CALENDAR)) {
            val calId = pickCalendar(ctx)
            if (calId != null) {
                val v = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DESCRIPTION, description)
                    put(CalendarContract.Events.EVENT_LOCATION, location)
                    if (allDayGuess) {
                        // 종일 일정은 UTC 자정 기준이어야 한다
                        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
                        val local = Calendar.getInstance().apply { timeInMillis = startMs }
                        utc.clear(); utc.set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
                        put(CalendarContract.Events.DTSTART, utc.timeInMillis)
                        put(CalendarContract.Events.DTEND, utc.timeInMillis + 86_400_000L)
                        put(CalendarContract.Events.ALL_DAY, 1)
                        put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                    } else {
                        put(CalendarContract.Events.DTSTART, startMs)
                        put(CalendarContract.Events.DTEND, endMs)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    }
                }
                val uri = runCatching { ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) }.getOrNull()
                if (uri != null) return true to "일정 등록 완료: $title ($start)"
            }
        }
        // 권한이 없으면 캘린더 앱의 새 일정 화면을 채워서 연다 (사용자가 저장)
        return try {
            ctx.startActivity(
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                    .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDayGuess)
                    .putExtra(CalendarContract.Events.TITLE, title)
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                    .putExtra(CalendarContract.Events.DESCRIPTION, description)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true to "캘린더 앱의 새 일정 화면을 채워서 열었습니다. 화면의 '저장' 버튼을 눌러야 등록됩니다."
        } catch (e: Exception) {
            false to "일정 화면을 열 수 없음: ${e.message}"
        }
    }

    private fun pickCalendar(ctx: Context): Long? {
        val proj = arrayOf(
            CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.VISIBLE,
        )
        var best: Long? = null
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val primary = c.getInt(1) == 1
                val access = c.getInt(2)
                val visible = c.getInt(3) == 1
                if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR || !visible) continue
                if (primary) return id
                if (best == null) best = id
            }
        }
        return best
    }

    // ─────────── 파일 ───────────

    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    @Suppress("DEPRECATION")
    private fun resolveFolder(folder: String): File {
        val f = norm(folder)
        val pub = { type: String -> Environment.getExternalStoragePublicDirectory(type) }
        return when (f) {
            "", "download", "downloads", "다운로드" -> pub(Environment.DIRECTORY_DOWNLOADS)
            "documents", "document", "문서" -> pub(Environment.DIRECTORY_DOCUMENTS)
            "pictures", "사진", "그림" -> pub(Environment.DIRECTORY_PICTURES)
            "dcim", "카메라" -> pub(Environment.DIRECTORY_DCIM)
            "music", "음악" -> pub(Environment.DIRECTORY_MUSIC)
            "movies", "동영상" -> pub(Environment.DIRECTORY_MOVIES)
            else -> if (folder.startsWith("/")) File(folder) else File(Environment.getExternalStorageDirectory(), folder)
        }
    }

    fun listFiles(folder: String, ext: String?): Pair<Boolean, String> {
        if (!hasAllFilesAccess()) {
            return false to "'모든 파일 접근' 권한이 없어 파일 목록을 볼 수 없습니다. 사용자가 NEXUS 설정 → 화면 제어 권한에서 권한을 켜야 합니다. (대신 내 파일 앱을 열어 화면으로 볼 수 있음)"
        }
        val dir = resolveFolder(folder)
        if (!dir.isDirectory) return false to "폴더가 없습니다: ${dir.absolutePath}"
        val e = ext?.trim()?.trimStart('.')?.lowercase().orEmpty()
        val files = (dir.listFiles()?.toList() ?: emptyList())
            .flatMap { if (it.isDirectory) (it.listFiles()?.toList() ?: emptyList()) else listOf(it) }
            .filter { it.isFile && (e.isEmpty() || it.extension.lowercase() == e) }
            .sortedByDescending { it.lastModified() }
            .take(25)
        if (files.isEmpty()) return true to "${dir.absolutePath}: 해당 파일 없음"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREAN)
        return true to "${dir.absolutePath} (최근 수정 순)\n" + files.joinToString("\n") {
            "- ${it.absolutePath} · ${fmt.format(Date(it.lastModified()))} · ${it.length() / 1024}KB"
        }
    }

    /** 텍스트 파일은 바로 읽고, PDF 는 글자 추출(Android 15+) 또는 페이지 이미지를 비전 모델로 판독한다. */
    suspend fun readFile(app: NexusApp, path: String, pages: String?): Pair<Boolean, String> {
        if (!hasAllFilesAccess()) return false to "'모든 파일 접근' 권한이 없어 파일을 읽을 수 없습니다."
        val f = File(path)
        if (!f.isFile) return false to "파일이 없습니다: $path"
        val ext = f.extension.lowercase()
        if (ext in listOf("txt", "md", "csv", "json", "log", "xml", "html", "htm", "kt", "java", "py", "js", "ts", "srt")) {
            val t = f.readText().let { if (ext.startsWith("htm")) WebTools.htmlToText(it) else it }
            return true to (if (t.length > 8000) t.take(8000) + "\n…(이하 생략, 총 ${t.length}자)" else t)
        }
        if (ext != "pdf") return false to "읽을 수 없는 형식(.$ext)입니다. 파일을 앱으로 열어 화면으로 확인하세요."

        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        PdfRenderer(pfd).use { pdf ->
            val count = pdf.pageCount
            val (from, to) = parsePages(pages, count)
            // Android 15 이상: PDF 안의 글자를 바로 뽑는다
            if (Build.VERSION.SDK_INT >= 35) {
                val sb = StringBuilder()
                for (i in from..to) {
                    pdf.openPage(i).use { page ->
                        val txt = runCatching { page.textContents.joinToString("\n") { it.text } }.getOrDefault("")
                        sb.append("── ${i + 1}쪽 ──\n").append(txt.trim()).append('\n')
                    }
                }
                val out = sb.toString()
                if (out.replace(Regex("──.*?──|\\s"), "").length > 80) {
                    return true to "PDF ${f.name} (${from + 1}~${to + 1}쪽 / 전체 ${count}쪽)\n" +
                        (if (out.length > 9000) out.take(9000) + "\n…(이하 생략)" else out)
                }
            }
            // 글자를 못 뽑으면(스캔본 등) 페이지를 이미지로 그려서 비전 모델에게 읽힌다
            val images = mutableListOf<String>()
            for (i in from..minOf(to, from + 3)) {
                pdf.openPage(i).use { page ->
                    val w = 1100
                    val h = (w.toFloat() * page.height / page.width).toInt().coerceAtMost(1800)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val bos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                    bmp.recycle()
                    images += Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                }
            }
            val reply = app.router.complete(requireVision = true) {
                LlmRequest(
                    system = "너는 문서 판독기다. 이미지로 받은 PDF 페이지의 내용을 한국어 원문 그대로, 빠짐없이 텍스트로 옮긴다. 표는 줄 단위로 옮긴다.",
                    user = "PDF '${f.name}' 의 ${from + 1}쪽부터 ${from + images.size}쪽까지다. 페이지마다 '── n쪽 ──' 으로 구분해서 내용을 옮겨라.",
                    imagesJpegB64 = images,
                    json = false,
                    maxTokens = 6000,
                )
            }
            return true to "PDF ${f.name} (전체 ${count}쪽, 이미지 판독)\n" + reply.text.take(9000)
        }
    }

    private fun parsePages(spec: String?, count: Int): Pair<Int, Int> {
        val s = spec?.trim().orEmpty()
        val m = Regex("(\\d+)\\s*[-~]\\s*(\\d+)").find(s)
        val (a, b) = when {
            m != null -> m.groupValues[1].toInt() to m.groupValues[2].toInt()
            s.toIntOrNull() != null -> s.toInt() to s.toInt()
            else -> 1 to 4
        }
        val from = (a - 1).coerceIn(0, count - 1)
        val to = (b - 1).coerceIn(from, minOf(count - 1, from + 9))
        return from to to
    }

    /** 결과 문서를 Download/NEXUS 폴더에 저장한다. */
    fun saveFile(ctx: Context, name: String, content: String): Pair<Boolean, String> {
        val safe = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "nexus_${System.currentTimeMillis()}.txt" }
            .let { if (it.contains('.')) it else "$it.txt" }
        return writeBytes(ctx, safe, content.toByteArray(Charsets.UTF_8), ext = safe.substringAfterLast('.', "txt").lowercase())
    }

    /**
     * 표준 OOXML(.docx) 문서를 만들어 Download/NEXUS 폴더에 저장한다.
     * 외부 라이브러리 없이 [DocxBuilder] 가 만든 바이트를 그대로 쓴다.
     * [open] 이 true 면 저장 직후 문서 뷰어(구글 문서·Word·한컴 등)로 바로 연다.
     */
    fun saveDocx(ctx: Context, name: String, title: String, content: String, open: Boolean = false): Pair<Boolean, String> {
        val base = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "nexus_${System.currentTimeMillis()}" }
        val stem = base.substringBeforeLast('.', base).ifBlank { "nexus" }
        val safe = "$stem.docx"
        val docTitle = title.trim().ifBlank { stem }
        val bytes = try {
            DocxBuilder.build(docTitle, content)
        } catch (e: Exception) {
            return false to "DOCX 생성 실패: ${e.message}"
        }
        val saved = writeBytes(ctx, safe, bytes, ext = "docx")
        if (!saved.first || !open) return saved
        val path = saved.second.removePrefix("저장 완료:").trim()
        val (ok, msg) = openFile(ctx, path)
        return saved.first to (saved.second + " · " + msg + if (ok) "" else " (파일 경로: $path)")
    }

    /** 파일 이름에 맞는 MIME 을 돌려준다 (docx 등 MimeTypeMap 이 모르는 형식 포함). */
    private fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "docx" -> DocxBuilder.MIME
        "txt", "md", "log" -> "text/plain"
        "pdf" -> "application/pdf"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "*/*"
    }

    private fun writeBytes(ctx: Context, safe: String, bytes: ByteArray, ext: String): Pair<Boolean, String> {
        if (hasAllFilesAccess()) {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NEXUS")
            dir.mkdirs()
            val f = File(dir, safe)
            return try {
                f.writeBytes(bytes)
                true to "저장 완료: ${f.absolutePath}"
            } catch (e: Exception) {
                false to "저장 실패: ${e.message}"
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safe)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(ext))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NEXUS")
        }
        return try {
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return false to "저장 실패"
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            true to "저장 완료: Download/NEXUS/$safe"
        } catch (e: Exception) {
            false to "저장 실패: ${e.message}"
        }
    }

    /** "저장 완료: /경로/파일.docx" 나 "Download/NEXUS/파일.docx" 같은 경로를 실제 파일로 찾는다. */
    @Suppress("DEPRECATION")
    private fun resolveFile(pathIn: String): File? {
        val p = pathIn.trim().removePrefix("저장 완료:").trim()
        if (p.isEmpty()) return null
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val base = p.substringAfterLast('/')
        val candidates = listOf(
            File(p),
            File(dl, p),
            File(File(dl, "NEXUS"), p),
            File(File(dl, "NEXUS"), base),
            File(dl, base),
        )
        return candidates.firstOrNull { it.isFile }
    }

    /** 저장된 파일을 다른 앱(문서 뷰어 등)으로 연다. FileProvider URI + ACTION_VIEW. */
    fun openFile(ctx: Context, pathIn: String): Pair<Boolean, String> {
        val f = resolveFile(pathIn) ?: return false to "파일을 찾지 못했습니다: $pathIn"
        val ext = f.extension.lowercase()
        val mime = mimeOf(ext)
        return try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            true to "열기: ${f.name}"
        } catch (e: ActivityNotFoundException) {
            false to "이 파일($ext)을 열 수 있는 앱이 없습니다"
        } catch (e: Exception) {
            false to "파일을 열지 못했습니다: ${e.message}"
        }
    }
}
